#include "patcher.h"

#include <ctype.h>
#include <inttypes.h>
#include <stdarg.h>
#include <stdbool.h>

/* =========================================================================
 * Constants matching dpin_ultrawide/build_dpin_ultrawide.py
 * ========================================================================= */

#define STOCK_FW_SIZE            34307u
#define STOCK_FW_CRC8            0x02u
#define LT7911_FW_VER_OFFSET     0x1000u
#define LT7911_EDID_OFFSET       0x153Eu
#define LT7911_EDID_SIZE         256u
#define LT7911_LANE_PATCH_OFFSET 0x37F5u
#define LT7911_LANE_PATCH_LEN    34u

#define STOCK_SM_SIZE            7773u
#define STOCK_SM_CRC64           0xBCC288A9ED803687ULL
#define SM_HDR_S4_END            0x0138u
#define SM_S3_END                0x0F30u
#define SM_S2_END                0x0F68u
#define SM_S1_END                0x1E55u
#define SM_S3_STOCK_ENTRIES      298u
#define SM_RES_REC_SIZE          348u
#define SM_SC_REC_SIZE           132u
#define SM_REG_REC_SIZE          44u
#define SM_EXTRA_SC_REG_SIZE     (SM_SC_REC_SIZE + SM_REG_REC_SIZE)
#define SM_TMPL_RES_OFF          0x0392u
#define SM_TMPL_SC_OFF           0x07A6u
#define SM_TMPL_REG_OFF          0x082Eu
#define SM_TAIL_START_OFF        0x09BEu

#define CHI_NEW_MAX_WIDTH        8192u
#define OVR_MAX_RAW_SIZES        8u

static const uint8_t STOCK_LT7911_2LANE_SEQ[LT7911_LANE_PATCH_LEN] = {
    0x90, 0x03, 0xbc, 0x74, 0x14, 0xf0, 0xa3, 0x74, 0x02, 0xf0, 0x90, 0x03,
    0xb6, 0x14, 0xf0, 0xa3, 0xf0, 0xa3, 0xf0, 0x7e, 0x00, 0x7f, 0x45, 0x7d,
    0x00, 0x7b, 0x00, 0x7a, 0x00, 0x79, 0x22, 0x02, 0x0a, 0xea
};

static const uint8_t PATCH_LT7911_4LANE_SEQ[LT7911_LANE_PATCH_LEN] = {
    0x90, 0x03, 0xb6, 0x74, 0x01, 0xf0, 0xa3, 0xf0, 0xa3, 0xf0, 0x90, 0x03,
    0xbc, 0x74, 0x14, 0xf0, 0xa3, 0x74, 0x04, 0xf0, 0xe4, 0xfe, 0xfd, 0xfb,
    0xfa, 0x7f, 0x45, 0x79, 0x22, 0x02, 0x0a, 0xea, 0x00, 0x00
};

static const uint32_t SM_ROOT_SHIFT_OFFS[] = {
    0x130, 0x13C, 0x148, 0x150, 0x158, 0x160, 0x168, 0x170, 0x178,
    0x188, 0x190, 0x19C, 0x1A4, 0x1AC, 0x1B4, 0x1C0, 0x1CC, 0x1D8,
    0x1E0, 0x1E8, 0x1F0, 0x1F8, 0x200, 0x208, 0x210, 0x21C, 0x240,
    0x26C, 0x274, 0x294, 0x29C, 0x2A4, 0x2AC, 0x2B4, 0x2BC, 0x2DC
};

static const uint32_t SM_MODE_RES_ID_OFFS[] = {
    0x008, 0x010, 0x020, 0x028, 0x054, 0x060, 0x068, 0x078, 0x080, 0x088,
    0x090, 0x098, 0x0A0, 0x0A8, 0x0B4, 0x0D0, 0x0D8, 0x0E0, 0x0E8, 0x0F0,
    0x0F8, 0x100, 0x108, 0x110, 0x118, 0x120, 0x128, 0x130, 0x138, 0x140,
    0x148, 0x150, 0x158
};

static const uint32_t SM_MODE_SC_ID_OFFS[] = {
    0x08, 0x10, 0x1C, 0x38, 0x44, 0x50, 0x58, 0x60, 0x68, 0x70, 0x78, 0x80
};

static const uint32_t SM_MODE_REG_ID_OFFS[] = {
    0x08, 0x14, 0x28
};

typedef struct {
    uint32_t llpc;
    uint32_t fll;
    uint32_t hblk;
    uint32_t vblk;
    uint32_t opclk;
    uint32_t settle;
    uint32_t rdi_w;
    uint32_t rdi_h;
    double fps;
} SmModeCfg;

/* =========================================================================
 * Low-level helpers
 * ========================================================================= */

static void dpin_set_err(char *err, size_t err_cap, const char *fmt, ...) {
    if (!err || err_cap == 0) return;
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(err, err_cap, fmt, ap);
    va_end(ap);
}

static void wr_f64le(uint8_t *p, double v) {
    uint64_t u = 0;
    memcpy(&u, &v, sizeof(u));
    patcher_wr64le(p, u);
}

static uint8_t edid_block_checksum(const uint8_t block[128]) {
    uint32_t sum = 0;
    for (size_t i = 0; i < 127; i++) sum += block[i];
    return (uint8_t)((256u - (sum & 0xFFu)) & 0xFFu);
}

static bool edid_block_valid(const uint8_t block[128]) {
    uint32_t sum = 0;
    for (size_t i = 0; i < 128; i++) sum += block[i];
    return (sum & 0xFFu) == 0;
}

static void make_dtd(uint8_t out[18],
                     uint32_t pclk_10khz,
                     uint32_t hact, uint32_t hblk, uint32_t hfp, uint32_t hsync,
                     uint32_t vact, uint32_t vblk, uint32_t vfp, uint32_t vsync,
                     uint32_t w_mm, uint32_t h_mm, uint8_t flags) {
    memset(out, 0, 18);
    out[0] = (uint8_t)(pclk_10khz & 0xFFu);
    out[1] = (uint8_t)((pclk_10khz >> 8) & 0xFFu);
    out[2] = (uint8_t)(hact & 0xFFu);
    out[3] = (uint8_t)(hblk & 0xFFu);
    out[4] = (uint8_t)(((hact >> 8) << 4) | ((hblk >> 8) & 0x0Fu));
    out[5] = (uint8_t)(vact & 0xFFu);
    out[6] = (uint8_t)(vblk & 0xFFu);
    out[7] = (uint8_t)(((vact >> 8) << 4) | ((vblk >> 8) & 0x0Fu));
    out[8] = (uint8_t)(hfp & 0xFFu);
    out[9] = (uint8_t)(hsync & 0xFFu);
    out[10] = (uint8_t)(((vfp & 0x0Fu) << 4) | (vsync & 0x0Fu));
    out[11] = (uint8_t)(
        (((hfp >> 8) & 0x03u) << 6) |
        (((hsync >> 8) & 0x03u) << 4) |
        (((vfp >> 4) & 0x03u) << 2) |
        ((vsync >> 4) & 0x03u));
    out[12] = (uint8_t)(w_mm & 0xFFu);
    out[13] = (uint8_t)(h_mm & 0xFFu);
    out[14] = (uint8_t)(((w_mm >> 8) << 4) | ((h_mm >> 8) & 0x0Fu));
    out[15] = 0;
    out[16] = 0;
    out[17] = flags;
}

static void make_range_limits(uint8_t out[18],
                              uint8_t vmin, uint8_t vmax,
                              uint8_t hmin_khz, uint8_t hmax_khz,
                              uint32_t max_pclk_mhz) {
    out[0] = 0x00; out[1] = 0x00; out[2] = 0x00; out[3] = 0xFD; out[4] = 0x00;
    out[5] = vmin;
    out[6] = vmax;
    out[7] = hmin_khz;
    out[8] = hmax_khz;
    out[9] = (uint8_t)(max_pclk_mhz / 10u);
    out[10] = 0x00;
    out[11] = 0x0A;
    for (int i = 12; i < 18; i++) out[i] = ' ';
}

static void make_monitor_name(uint8_t out[18], const char *name) {
    out[0] = 0x00; out[1] = 0x00; out[2] = 0x00; out[3] = 0xFC; out[4] = 0x00;
    size_t nlen = strlen(name);
    if (nlen > 13u) nlen = 13u;
    size_t i = 0;
    for (; i < nlen; i++) out[5 + i] = (uint8_t)name[i];
    if (i < 13u) out[5 + i++] = '\n';
    for (; i < 13u; i++) out[5 + i] = ' ';
}

/* Exact driver CRC-8 (poly=0x31) over 0xFF-padded 65,535 bytes (dpin_cci_util.ko). */
static uint8_t crc8_lt7911(const uint8_t *data, size_t len) {
    uint8_t tbl[256];
    for (uint32_t i = 0; i < 256u; i++) {
        uint8_t c = (uint8_t)i;
        for (int b = 0; b < 8; b++) {
            c = (c & 0x80u) ? (uint8_t)((c << 1) ^ 0x31u) : (uint8_t)(c << 1);
        }
        tbl[i] = c;
    }
    uint8_t crc = 0;
    size_t limit = len < 0xFFFFu ? len : 0xFFFFu;
    for (size_t i = 0; i < limit; i++) {
        crc = tbl[crc ^ data[i]];
    }
    for (size_t i = limit; i < 0xFFFFu; i++) {
        crc = tbl[crc ^ 0xFFu];
    }
    return crc;
}

/* Exact Qualcomm CamX ParserCRC64::Validate */
static uint64_t parser_crc64(const uint8_t *buf, size_t len) {
    if (len < 8u) return 0;
    uint64_t tbl[256];
    for (uint32_t i = 0; i < 256u; i++) {
        uint64_t c = (uint64_t)i;
        for (int b = 0; b < 8; b++) {
            c = (c & 1ULL) ? ((c >> 1) ^ 0x42F0E1EBA9EA3693ULL) : (c >> 1);
        }
        tbl[i] = c;
    }
    size_t payload_len = len - 8u;
    uint64_t crc = 0xFFFFFFFFFFFFFFFFULL;
    for (size_t i = 0; i < payload_len; i++) {
        crc = tbl[(crc ^ buf[i]) & 0xFFu] ^ (crc >> 8);
    }
    uint8_t len_le[4];
    patcher_wr32le(len_le, (uint32_t)payload_len);
    for (int i = 0; i < 4; i++) {
        crc = tbl[(crc ^ len_le[i]) & 0xFFu] ^ (crc >> 8);
    }
    return ~crc;
}

/* =========================================================================
 * 1. Patch LT7911UXC Firmware
 * ========================================================================= */

static int patch_lt7911_fw(const uint8_t *stock_fw, size_t stock_len,
                           char preset, bool verify_stock_crc,
                           uint8_t **out_fw, size_t *out_len, uint8_t *out_crc8,
                           char *err, size_t err_cap) {
    *out_fw = NULL;
    *out_len = 0;

    if (stock_len != STOCK_FW_SIZE) {
        dpin_set_err(err, err_cap, "lt7911_fw.bin unexpected size %zu (expected %u)",
                     stock_len, STOCK_FW_SIZE);
        return -1;
    }
    static const uint8_t expected_ver[4] = {0x04, 0x02, 0x01, 0x00};
    if (memcmp(stock_fw + LT7911_FW_VER_OFFSET, expected_ver, 4) != 0) {
        dpin_set_err(err, err_cap, "lt7911_fw.bin unexpected FW version bytes at 0x1000");
        return -1;
    }
    uint8_t stock_crc = crc8_lt7911(stock_fw, stock_len);
    if (verify_stock_crc && stock_crc != STOCK_FW_CRC8) {
        dpin_set_err(err, err_cap,
                     "lt7911_fw.bin CRC-8 mismatch (got 0x%02x, expected stock 0x%02x; refuse to double-patch)",
                     stock_crc, STOCK_FW_CRC8);
        return -1;
    }

    const uint8_t *stock_edid = stock_fw + LT7911_EDID_OFFSET;
    static const uint8_t edid_hdr[8] = {0x00, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0x00};
    if (memcmp(stock_edid, edid_hdr, 8) != 0) {
        dpin_set_err(err, err_cap, "lt7911_fw.bin missing EDID header at 0x153E");
        return -1;
    }
    if (!edid_block_valid(stock_edid) || !edid_block_valid(stock_edid + 128)) {
        dpin_set_err(err, err_cap, "lt7911_fw.bin stock EDID checksum invalid");
        return -1;
    }

    uint8_t dtd_3440x1440_60[18], dtd_2560x1080_60[18], dtd_3840x1080_60[18];
    uint8_t dtd_1920x1080_90[18], dtd_3840x2160_60[18], dtd_2560x1600_60[18];
    uint8_t dtd_1920x1200_90[18], dtd_3440x1440_90[18];

    make_dtd(dtd_3440x1440_60, 31990, 3440, 160, 48, 32, 1440, 41, 3, 10,  797, 334, 0x1A);
    make_dtd(dtd_2560x1080_60, 18127, 2560, 160, 48, 32, 1080, 31, 3, 10,  673, 284, 0x1A);
    make_dtd(dtd_3840x1080_60, 26664, 3840, 160, 48, 32, 1080, 31, 3, 10, 1193, 336, 0x1A);
    make_dtd(dtd_1920x1080_90, 21060, 1920, 160, 48, 32, 1080, 45, 3,  5,  597, 336, 0x1A);
    make_dtd(dtd_3840x2160_60, 53325, 3840, 160, 48, 32, 2160, 62, 3,  5,  597, 336, 0x1A);
    make_dtd(dtd_2560x1600_60, 26863, 2560, 160, 48, 32, 1600, 46, 3,  6,  640, 400, 0x1A);
    make_dtd(dtd_1920x1200_90, 23438, 1920, 160, 48, 32, 1200, 52, 3,  6,  640, 400, 0x1A);
    make_dtd(dtd_3440x1440_90, 48700, 3440, 160, 48, 32, 1440, 63, 3, 10,  797, 334, 0x1A);

    uint8_t edid[LT7911_EDID_SIZE];
    memcpy(edid, stock_edid, LT7911_EDID_SIZE);

    uint8_t *patched = (uint8_t *)malloc(stock_len);
    if (!patched) {
        dpin_set_err(err, err_cap, "out of memory allocating patched lt7911_fw.bin");
        return -1;
    }
    memcpy(patched, stock_fw, stock_len);

    if (preset == 'C') {
        if (memcmp(patched + LT7911_LANE_PATCH_OFFSET, STOCK_LT7911_2LANE_SEQ,
                   LT7911_LANE_PATCH_LEN) != 0) {
            free(patched);
            dpin_set_err(err, err_cap,
                         "lt7911_fw.bin 2-lane init signature mismatch at 0x%04x",
                         LT7911_LANE_PATCH_OFFSET);
            return -1;
        }
        memcpy(patched + LT7911_LANE_PATCH_OFFSET, PATCH_LT7911_4LANE_SEQ,
               LT7911_LANE_PATCH_LEN);

        edid[21] = 64;
        edid[22] = 40;
        static const uint8_t std_timings[16] = {
            0xD1, 0x00, 0xD1, 0xC0,
            0x01, 0x01, 0x01, 0x01, 0x01, 0x01,
            0x01, 0x01, 0x01, 0x01, 0x01, 0x01
        };
        memcpy(edid + 38, std_timings, 16);
        memcpy(edid + 54, dtd_2560x1600_60, 18);
        memcpy(edid + 72, dtd_3440x1440_60, 18);
        make_range_limits(edid + 90, 48, 95, 30, 145, 550);
        make_monitor_name(edid + 108, "AXR Puck UW");
        edid[126] = 1;
        edid[127] = edid_block_checksum(edid);

        if (stock_edid[130] != 20) {
            free(patched);
            dpin_set_err(err, err_cap,
                         "lt7911_fw.bin expected stock CEA dtd_start=20, got %u",
                         (unsigned)stock_edid[130]);
            return -1;
        }
        uint8_t cea_tail_blocks[14];
        memcpy(cea_tail_blocks, stock_edid + 134, 14);
        static const uint8_t vdb[3] = {0x42, 0x10, 0x5F};
        const uint8_t dtd_start = 21; /* 4 + 3 + 14 */

        edid[128] = 0x02;
        edid[129] = 0x03;
        edid[130] = dtd_start;
        edid[131] = (uint8_t)(stock_edid[131] & 0xF0u);
        memcpy(edid + 132, vdb, 3);
        memcpy(edid + 135, cea_tail_blocks, 14);

        size_t pos = 128u + dtd_start; /* 149 */
        const uint8_t *cea_dtds[5] = {
            dtd_3840x2160_60,
            dtd_3840x1080_60,
            dtd_1920x1200_90,
            dtd_1920x1080_90,
            dtd_3440x1440_90
        };
        for (size_t i = 0; i < 5; i++) {
            memcpy(edid + pos, cea_dtds[i], 18);
            pos += 18;
        }
        memset(edid + pos, 0, 255u - pos);
        edid[255] = edid_block_checksum(edid + 128);
    } else {
        /* Preset A or B (2-lane HBR2, EDID-only) */
        const uint8_t *stock_1080p60 = stock_edid + 54;
        const uint8_t *stock_1080p72 = stock_edid + 72;
        if (preset == 'B') {
            edid[21] = 80;
            edid[22] = 33;
            memcpy(edid + 54, dtd_3440x1440_60, 18);
        } else {
            edid[21] = 67;
            edid[22] = 28;
            memcpy(edid + 54, dtd_2560x1080_60, 18);
        }
        memcpy(edid + 72, dtd_3840x1080_60, 18);
        make_range_limits(edid + 90, 48, 95, 30, 110, 350);
        make_monitor_name(edid + 108, "AXR Puck UW");
        edid[126] = 1;
        edid[127] = edid_block_checksum(edid);

        if (edid[130] != 20) {
            free(patched);
            dpin_set_err(err, err_cap,
                         "lt7911_fw.bin expected stock CEA dtd_start=20, got %u",
                         (unsigned)edid[130]);
            return -1;
        }
        size_t pos = 128u + 20u;
        memcpy(edid + pos, dtd_1920x1080_90, 18); pos += 18;
        memcpy(edid + pos, stock_1080p72, 18);    pos += 18;
        memcpy(edid + pos, stock_1080p60, 18);    pos += 18;
        memset(edid + pos, 0, 255u - pos);
        edid[255] = edid_block_checksum(edid + 128);
    }

    if (!edid_block_valid(edid) || !edid_block_valid(edid + 128)) {
        free(patched);
        dpin_set_err(err, err_cap, "post-patch EDID checksum self-check failed");
        return -1;
    }

    memcpy(patched + LT7911_EDID_OFFSET, edid, LT7911_EDID_SIZE);
    *out_fw = patched;
    *out_len = stock_len;
    if (out_crc8) *out_crc8 = crc8_lt7911(patched, stock_len);
    return 0;
}

/* =========================================================================
 * 2. Build Patched CamX SensorModule
 * ========================================================================= */

static int shift_tail_id(uint8_t *tail_blob, size_t tail_len,
                         uint32_t orig_s1_off, uint32_t rel_off,
                         uint32_t id_delta, char *err, size_t err_cap) {
    if (orig_s1_off < SM_TAIL_START_OFF) {
        dpin_set_err(err, err_cap, "internal error: subblock offset < 0x9BE");
        return -1;
    }
    size_t pos = (size_t)(orig_s1_off - SM_TAIL_START_OFF) + (size_t)rel_off;
    if (pos + 4u > tail_len) {
        dpin_set_err(err, err_cap, "sensormodule subblock offset out of bounds (0x%zx)", pos);
        return -1;
    }
    uint32_t v = patcher_rd32le(tail_blob + pos);
    if (v < 0xA8u || v >= SM_S3_STOCK_ENTRIES) {
        dpin_set_err(err, err_cap,
                     "sensormodule unexpected subblock ID 0x%x at S1+0x%x+0x%x",
                     v, orig_s1_off, rel_off);
        return -1;
    }
    patcher_wr32le(tail_blob + pos, v + id_delta);
    return 0;
}

static int expand_sensormodule_c(const uint8_t *stock_sm, size_t stock_len,
                                 const SmModeCfg *modes, size_t num_modes,
                                 uint32_t max_w, uint32_t max_h,
                                 uint8_t **out_sm, size_t *out_len, uint64_t *out_crc64,
                                 char *err, size_t err_cap) {
    if (stock_len != STOCK_SM_SIZE || num_modes < 3u) {
        dpin_set_err(err, err_cap, "invalid sensormodule input size %zu or mode count %zu",
                     stock_len, num_modes);
        return -1;
    }

    size_t extra = num_modes - 3u;
    uint32_t id_delta = (uint32_t)(extra * 48u);

    const uint8_t *s3_raw = stock_sm + SM_HDR_S4_END;
    const uint8_t *s2_raw = stock_sm + SM_S3_END;
    const size_t s2_len = SM_S2_END - SM_S3_END;
    const uint8_t *s1_raw = stock_sm + SM_S2_END;
    const size_t s1_raw_len = SM_S1_END - SM_S2_END;

    const uint8_t *tmpl_res = s1_raw + SM_TMPL_RES_OFF;
    const uint8_t *tmpl_sc  = s1_raw + SM_TMPL_SC_OFF;
    const uint8_t *tmpl_reg = s1_raw + SM_TMPL_REG_OFF;

    size_t s1_head_len = SM_TMPL_RES_OFF;
    size_t res_blob_len = num_modes * SM_RES_REC_SIZE;
    size_t mid_blob_len = SM_TAIL_START_OFF - SM_TMPL_SC_OFF;
    size_t extra_sc_len = extra * SM_EXTRA_SC_REG_SIZE;
    size_t tail_blob_len = s1_raw_len - SM_TAIL_START_OFF;
    size_t new_s1_len = s1_head_len + res_blob_len + mid_blob_len + extra_sc_len + tail_blob_len;
    if (new_s1_len != s1_raw_len + extra * (SM_RES_REC_SIZE + SM_EXTRA_SC_REG_SIZE)) {
        dpin_set_err(err, err_cap, "internal sensormodule S1 size calculation mismatch");
        return -1;
    }

    size_t new_s3_entries = SM_S3_STOCK_ENTRIES + extra * 48u;
    size_t new_s3_len = new_s3_entries * 12u;
    size_t total_len = SM_HDR_S4_END + new_s3_len + s2_len + new_s1_len + 8u;

    uint8_t *out = (uint8_t *)calloc(1, total_len);
    uint32_t *extra_sc_offs = extra ? (uint32_t *)calloc(extra, sizeof(uint32_t)) : NULL;
    uint32_t *extra_reg_offs = extra ? (uint32_t *)calloc(extra, sizeof(uint32_t)) : NULL;
    if (!out || (extra && (!extra_sc_offs || !extra_reg_offs))) {
        free(out);
        free(extra_sc_offs);
        free(extra_reg_offs);
        dpin_set_err(err, err_cap, "out of memory expanding sensormodule");
        return -1;
    }

    /* Copy header + S4 */
    memcpy(out, stock_sm, SM_HDR_S4_END);

    /* Destination pointers in final buffer */
    uint8_t *dst_s3 = out + SM_HDR_S4_END;
    uint8_t *dst_s2 = dst_s3 + new_s3_len;
    uint8_t *dst_s1 = dst_s2 + s2_len;
    memcpy(dst_s2, s2_raw, s2_len);

    /* 1. Build Section 1 */
    uint8_t *s1_head = dst_s1;
    uint8_t *res_blob = s1_head + s1_head_len;
    uint8_t *mid_blob = res_blob + res_blob_len;
    uint8_t *extra_sc_blob = mid_blob + mid_blob_len;
    uint8_t *tail_blob = extra_sc_blob + extra_sc_len;

    memcpy(s1_head, s1_raw, s1_head_len);
    patcher_wr32le(s1_head + (0x11B4u - SM_S2_END), max_w);
    patcher_wr32le(s1_head + (0x11B4u - SM_S2_END) + 4u, max_h);
    patcher_wr32le(s1_head + (0x12F2u - SM_S2_END), (uint32_t)num_modes);

    if (id_delta > 0u) {
        size_t nroot = sizeof(SM_ROOT_SHIFT_OFFS) / sizeof(SM_ROOT_SHIFT_OFFS[0]);
        for (size_t i = 0; i < nroot; i++) {
            uint32_t o = SM_ROOT_SHIFT_OFFS[i];
            uint32_t v = patcher_rd32le(s1_head + o);
            if (v < 0xA8u || v >= SM_S3_STOCK_ENTRIES) {
                dpin_set_err(err, err_cap, "sensormodule unexpected root ID 0x%x @ S1+0x%x", v, o);
                goto fail;
            }
            patcher_wr32le(s1_head + o, v + id_delta);
        }
    }

    for (size_t m = 0; m < num_modes; m++) {
        uint8_t *rec = res_blob + m * SM_RES_REC_SIZE;
        memcpy(rec, tmpl_res, SM_RES_REC_SIZE);
        if (m > 0u) {
            size_t nres = sizeof(SM_MODE_RES_ID_OFFS) / sizeof(SM_MODE_RES_ID_OFFS[0]);
            for (size_t i = 0; i < nres; i++) {
                uint32_t o = SM_MODE_RES_ID_OFFS[i];
                patcher_wr32le(rec + o, patcher_rd32le(rec + o) + (uint32_t)(m * 48u));
            }
        }
        patcher_wr32le(rec + 0x2Cu, modes[m].llpc);
        patcher_wr32le(rec + 0x30u, modes[m].fll);
        patcher_wr32le(rec + 0x34u, modes[m].hblk);
        patcher_wr32le(rec + 0x38u, modes[m].vblk);
        patcher_wr32le(rec + 0x3Cu, modes[m].opclk);
        wr_f64le(rec + 0x48u, modes[m].fps);
        patcher_wr32le(rec + 0x6Cu, modes[m].settle);
    }

    memcpy(mid_blob, s1_raw + SM_TMPL_SC_OFF, mid_blob_len);
    static const uint32_t mid_sc_rel[3] = {
        0x00u,
        0x085Eu - SM_TMPL_SC_OFF,
        0x090Eu - SM_TMPL_SC_OFF
    };
    for (size_t m = 0; m < 3u; m++) {
        patcher_wr32le(mid_blob + mid_sc_rel[m] + 0x2Cu, modes[m].rdi_w);
        patcher_wr32le(mid_blob + mid_sc_rel[m] + 0x30u, modes[m].rdi_h);
    }

    uint32_t cur_s1_off = SM_TAIL_START_OFF + (uint32_t)(extra * SM_RES_REC_SIZE);
    for (size_t k = 0; k < extra; k++) {
        size_t m = 3u + k;
        uint8_t *sc = extra_sc_blob + k * SM_EXTRA_SC_REG_SIZE;
        uint8_t *reg = sc + SM_SC_REC_SIZE;

        memcpy(sc, tmpl_sc, SM_SC_REC_SIZE);
        size_t nsc = sizeof(SM_MODE_SC_ID_OFFS) / sizeof(SM_MODE_SC_ID_OFFS[0]);
        for (size_t i = 0; i < nsc; i++) {
            uint32_t o = SM_MODE_SC_ID_OFFS[i];
            patcher_wr32le(sc + o, patcher_rd32le(sc + o) + (uint32_t)(m * 48u));
        }
        patcher_wr32le(sc + 0x2Cu, modes[m].rdi_w);
        patcher_wr32le(sc + 0x30u, modes[m].rdi_h);

        memcpy(reg, tmpl_reg, SM_REG_REC_SIZE);
        size_t nreg = sizeof(SM_MODE_REG_ID_OFFS) / sizeof(SM_MODE_REG_ID_OFFS[0]);
        for (size_t i = 0; i < nreg; i++) {
            uint32_t o = SM_MODE_REG_ID_OFFS[i];
            patcher_wr32le(reg + o, patcher_rd32le(reg + o) + (uint32_t)(m * 48u));
        }

        extra_sc_offs[k] = cur_s1_off;
        extra_reg_offs[k] = cur_s1_off + SM_SC_REC_SIZE;
        cur_s1_off += SM_EXTRA_SC_REG_SIZE;
    }

    memcpy(tail_blob, s1_raw + SM_TAIL_START_OFF, tail_blob_len);
    if (id_delta > 0u) {
        static const uint32_t reg_tri[3] = {0x08u, 0x14u, 0x28u};
        for (uint32_t i = 0; i < 8u; i++) {
            for (size_t j = 0; j < 3u; j++) {
                if (shift_tail_id(tail_blob, tail_blob_len, 0x09BFu, i * 44u + reg_tri[j], id_delta, err, err_cap) < 0) goto fail;
            }
        }
        for (uint32_t i = 0; i < 6u; i++) {
            for (size_t j = 0; j < 3u; j++) {
                if (shift_tail_id(tail_blob, tail_blob_len, 0x0B27u, i * 44u + reg_tri[j], id_delta, err, err_cap) < 0) goto fail;
            }
        }
        static const uint32_t single_reg_blocks[4] = {0x0C2Fu, 0x0C5Fu, 0x0C9Fu, 0x0CDFu};
        for (size_t b = 0; b < 4u; b++) {
            for (size_t j = 0; j < 3u; j++) {
                if (shift_tail_id(tail_blob, tail_blob_len, single_reg_blocks[b], reg_tri[j], id_delta, err, err_cap) < 0) goto fail;
            }
        }
        if (shift_tail_id(tail_blob, tail_blob_len, 0x0C8Bu, 0x10u, id_delta, err, err_cap) < 0) goto fail;
        if (shift_tail_id(tail_blob, tail_blob_len, 0x0CCBu, 0x10u, id_delta, err, err_cap) < 0) goto fail;

        static const uint32_t d1f_offs[6] = {0x08u, 0x10u, 0x18u, 0x20u, 0x2Cu, 0x3Cu};
        for (size_t j = 0; j < 6u; j++) {
            if (shift_tail_id(tail_blob, tail_blob_len, 0x0D1Fu, d1f_offs[j], id_delta, err, err_cap) < 0) goto fail;
        }
        static const uint32_t d83_offs[24] = {
            0x0Au, 0x12u, 0x1Au, 0x22u, 0x2Au, 0x32u, 0x3Au, 0x42u,
            0x4Au, 0x52u, 0x5Au, 0x62u, 0x6Au, 0x7Au, 0x82u, 0x8Au,
            0x96u, 0x9Eu, 0xA6u, 0xE2u, 0xEAu, 0xF2u, 0xFAu, 0x102u
        };
        for (size_t j = 0; j < 24u; j++) {
            if (shift_tail_id(tail_blob, tail_blob_len, 0x0D83u, d83_offs[j], id_delta, err, err_cap) < 0) goto fail;
        }
        static const uint32_t tail_hdr_blocks[7] = {
            0x0E89u, 0x0EA3u, 0x0EABu, 0x0EB3u, 0x0EBBu, 0x0EC3u, 0x0EE5u
        };
        for (size_t b = 0; b < 7u; b++) {
            if (shift_tail_id(tail_blob, tail_blob_len, tail_hdr_blocks[b], 0x04u, id_delta, err, err_cap) < 0) goto fail;
        }
    }

    /* 2. Build Section 3 */
    size_t eidx = 0;
    for (uint32_t i = 0; i < 0xA8u; i++) {
        uint32_t off = patcher_rd32le(s3_raw + i * 12u);
        uint32_t sz  = patcher_rd32le(s3_raw + i * 12u + 4u);
        uint32_t ref = patcher_rd32le(s3_raw + i * 12u + 8u);
        if (i == 0x18u) {
            sz = (uint32_t)(SM_RES_REC_SIZE * num_modes);
        } else if (off >= SM_TMPL_SC_OFF) {
            off += (uint32_t)(extra * SM_RES_REC_SIZE);
        }
        patcher_wr32le(dst_s3 + eidx * 12u,      off);
        patcher_wr32le(dst_s3 + eidx * 12u + 4u, sz);
        patcher_wr32le(dst_s3 + eidx * 12u + 8u, ref);
        eidx++;
    }

    for (size_t k = 0; k < extra; k++) {
        uint32_t m_idx = (uint32_t)(3u + k);
        uint32_t base_id = 0x18u + m_idx * 48u;
        for (uint32_t j = 0; j < 48u; j++) {
            uint32_t off = patcher_rd32le(s3_raw + (0x78u + j) * 12u);
            uint32_t sz  = patcher_rd32le(s3_raw + (0x78u + j) * 12u + 4u);
            uint32_t ref = patcher_rd32le(s3_raw + (0x78u + j) * 12u + 8u);
            if (j == 0x03u) {
                off = extra_sc_offs[k];
                sz = SM_SC_REC_SIZE;
                ref = base_id + 0x03u;
            } else if (j == 0x1Bu) {
                off = extra_reg_offs[k];
                sz = SM_REG_REC_SIZE;
                ref = base_id + 0x1Bu;
            } else if (off >= SM_TMPL_SC_OFF) {
                off += (uint32_t)(extra * SM_RES_REC_SIZE);
            }
            patcher_wr32le(dst_s3 + eidx * 12u,      off);
            patcher_wr32le(dst_s3 + eidx * 12u + 4u, sz);
            patcher_wr32le(dst_s3 + eidx * 12u + 8u, ref);
            eidx++;
        }
    }

    for (uint32_t i = 0xA8u; i < SM_S3_STOCK_ENTRIES; i++) {
        uint32_t off = patcher_rd32le(s3_raw + i * 12u);
        uint32_t sz  = patcher_rd32le(s3_raw + i * 12u + 4u);
        uint32_t ref = patcher_rd32le(s3_raw + i * 12u + 8u);
        if (off >= SM_TAIL_START_OFF) {
            off += (uint32_t)(extra * (SM_RES_REC_SIZE + SM_EXTRA_SC_REG_SIZE));
        } else if (off >= SM_TMPL_SC_OFF) {
            off += (uint32_t)(extra * SM_RES_REC_SIZE);
        }
        if (ref >= 0xA8u) {
            ref += id_delta;
        }
        patcher_wr32le(dst_s3 + eidx * 12u,      off);
        patcher_wr32le(dst_s3 + eidx * 12u + 4u, sz);
        patcher_wr32le(dst_s3 + eidx * 12u + 8u, ref);
        eidx++;
    }

    /* 3. Update header directory offsets & sizes */
    uint32_t s2_new_off = (uint32_t)(SM_HDR_S4_END + new_s3_len);
    uint32_t s1_new_off = (uint32_t)(s2_new_off + s2_len);
    uint32_t payload_sz = (uint32_t)(s1_new_off + new_s1_len);
    patcher_wr32le(out + 0x1Cu, payload_sz);
    patcher_wr32le(out + 0xBCu, (uint32_t)new_s3_len);
    patcher_wr32le(out + 0xC4u, s2_new_off);
    patcher_wr32le(out + 0xD0u, s1_new_off);
    patcher_wr32le(out + 0xD4u, (uint32_t)new_s1_len);

    uint64_t crc = parser_crc64(out, total_len);
    patcher_wr64le(out + total_len - 8u, crc);
    if (parser_crc64(out, total_len) != crc) {
        dpin_set_err(err, err_cap, "post-patch sensormodule ParserCRC64 self-check failed");
        goto fail;
    }

    free(extra_sc_offs);
    free(extra_reg_offs);
    *out_sm = out;
    *out_len = total_len;
    if (out_crc64) *out_crc64 = crc;
    return 0;

fail:
    free(out);
    free(extra_sc_offs);
    free(extra_reg_offs);
    return -1;
}

static int patch_sensormodule(const uint8_t *stock_sm, size_t stock_len,
                              char preset, bool verify_stock_crc,
                              uint8_t **out_sm, size_t *out_len,
                              uint32_t *out_modes, uint64_t *out_crc64,
                              char *err, size_t err_cap) {
    *out_sm = NULL;
    *out_len = 0;

    if (stock_len != STOCK_SM_SIZE) {
        dpin_set_err(err, err_cap, "sensormodule unexpected size %zu (expected %u)",
                     stock_len, STOCK_SM_SIZE);
        return -1;
    }
    uint64_t stored_crc = patcher_rd64le(stock_sm + SM_S1_END);
    uint64_t calc_crc = parser_crc64(stock_sm, stock_len);
    if (stored_crc != calc_crc) {
        dpin_set_err(err, err_cap,
                     "sensormodule input CRC-64 self-check failed (stored=0x%016" PRIx64 " calc=0x%016" PRIx64 ")",
                     stored_crc, calc_crc);
        return -1;
    }
    if (verify_stock_crc && stored_crc != STOCK_SM_CRC64) {
        dpin_set_err(err, err_cap,
                     "sensormodule CRC-64 mismatch (got 0x%016" PRIx64 ", expected stock 0x%016" PRIx64 "; refuse to double-patch)",
                     stored_crc, (uint64_t)STOCK_SM_CRC64);
        return -1;
    }

    if (patcher_rd32le(stock_sm + 0x11B4u) != 3840u || patcher_rd32le(stock_sm + 0x11B8u) != 1080u ||
        patcher_rd32le(stock_sm + 0x173Au) != 3840u || patcher_rd32le(stock_sm + 0x173Eu) != 1080u ||
        patcher_rd32le(stock_sm + 0x17F2u) != 2560u || patcher_rd32le(stock_sm + 0x17F6u) != 720u  ||
        patcher_rd32le(stock_sm + 0x18A2u) != 1440u || patcher_rd32le(stock_sm + 0x18A6u) != 480u) {
        dpin_set_err(err, err_cap, "sensormodule stock resolution anchors mismatch");
        return -1;
    }

    if (preset == 'C') {
        static const SmModeCfg c_modes[6] = {
            {2200, 1125, 220, 45,  470000000u, 22, 3840, 1080, 30.0},
            {3600, 1481, 160, 41, 1050000000u, 22, 6880, 1440, 30.0},
            {4000, 1111, 160, 31,  580000000u, 22, 7680, 1080, 30.0},
            {2080, 1252, 160, 52,  540000000u, 22, 3840, 1200, 30.0},
            {2720, 1646, 160, 46,  580000000u, 22, 5120, 1600, 30.0},
            {4000, 2222, 160, 62, 1150000000u, 22, 7680, 2160, 30.0},
        };
        if (out_modes) *out_modes = 6u;
        return expand_sensormodule_c(stock_sm, stock_len, c_modes, 6u, 7680u, 2160u,
                                     out_sm, out_len, out_crc64, err, err_cap);
    }

    /* Preset A / B (3-mode in-place) */
    uint8_t *buf = (uint8_t *)malloc(stock_len);
    if (!buf) {
        dpin_set_err(err, err_cap, "out of memory allocating 3-mode sensormodule");
        return -1;
    }
    memcpy(buf, stock_sm, stock_len);

    uint32_t m1_rdi_w = (preset == 'B') ? 6880u : 5120u;
    uint32_t m1_rdi_h = (preset == 'B') ? 1440u : 1080u;
    uint32_t m1_llpc  = (preset == 'B') ? 3600u : 2720u;
    uint32_t m1_fll   = (preset == 'B') ? 1481u : 1111u;
    uint32_t m1_hblk  = 160u;
    uint32_t m1_vblk  = (preset == 'B') ? 41u : 31u;
    uint32_t m1_opclk = (preset == 'B') ? 680000000u : 410000000u;
    uint32_t m1_max_h = (preset == 'B') ? 1440u : 1080u;

    patcher_wr32le(buf + 0x11B4u, 7680u);
    patcher_wr32le(buf + 0x11B8u, m1_max_h);
    patcher_wr32le(buf + 0x1336u, 470000000u);
    patcher_wr32le(buf + 0x1482u, m1_llpc);
    patcher_wr32le(buf + 0x1486u, m1_fll);
    patcher_wr32le(buf + 0x148Au, m1_hblk);
    patcher_wr32le(buf + 0x148Eu, m1_vblk);
    patcher_wr32le(buf + 0x1492u, m1_opclk);
    patcher_wr32le(buf + 0x14C2u, 22u);
    patcher_wr32le(buf + 0x17F2u, m1_rdi_w);
    patcher_wr32le(buf + 0x17F6u, m1_rdi_h);
    patcher_wr32le(buf + 0x15DEu, 4000u);
    patcher_wr32le(buf + 0x15E2u, 1111u);
    patcher_wr32le(buf + 0x15E6u, 160u);
    patcher_wr32le(buf + 0x15EAu, 31u);
    patcher_wr32le(buf + 0x15EEu, 574000000u);
    patcher_wr32le(buf + 0x161Eu, 22u);
    patcher_wr32le(buf + 0x18A2u, 7680u);
    patcher_wr32le(buf + 0x18A6u, 1080u);

    uint64_t new_crc = parser_crc64(buf, stock_len);
    patcher_wr64le(buf + SM_S1_END, new_crc);
    if (parser_crc64(buf, stock_len) != new_crc) {
        free(buf);
        dpin_set_err(err, err_cap, "post-patch 3-mode sensormodule CRC-64 failed");
        return -1;
    }

    *out_sm = buf;
    *out_len = stock_len;
    if (out_modes) *out_modes = 3u;
    if (out_crc64) *out_crc64 = new_crc;
    return 0;
}

/* =========================================================================
 * 3. Patch CHI UsecaseSelector (.data TargetRange maxWidth -> 8192)
 * ========================================================================= */

static int patch_chi_selector(const uint8_t *raw, size_t len, uint32_t new_max_width,
                              uint8_t **out_chi, size_t *out_len, uint32_t *out_count,
                              char *err, size_t err_cap) {
    *out_chi = NULL;
    *out_len = 0;

    if (len < 64u || raw[0] != 0x7Fu || raw[1] != 'E' || raw[2] != 'L' || raw[3] != 'F' ||
        raw[4] != 2u || raw[5] != 1u) {
        dpin_set_err(err, err_cap, "chiusecaseselector.so is not a valid 64-bit LE ELF");
        return -1;
    }

    uint64_t e_shoff = patcher_rd64le(raw + 40u);
    uint16_t e_shentsize = patcher_rd16le(raw + 58u);
    uint16_t e_shnum = patcher_rd16le(raw + 60u);
    uint16_t e_shstrndx = patcher_rd16le(raw + 62u);

    if (e_shentsize < 64u || e_shnum == 0u || e_shstrndx >= e_shnum ||
        e_shoff > len || (uint64_t)e_shnum * (uint64_t)e_shentsize > len - e_shoff) {
        dpin_set_err(err, err_cap, "chiusecaseselector.so ELF section header table out of bounds");
        return -1;
    }

    uint64_t shstr_hdr = e_shoff + (uint64_t)e_shstrndx * (uint64_t)e_shentsize;
    uint64_t shstr_off = patcher_rd64le(raw + shstr_hdr + 24u);
    uint64_t shstr_sz  = patcher_rd64le(raw + shstr_hdr + 32u);
    if (shstr_off > len || shstr_sz > len - shstr_off) {
        dpin_set_err(err, err_cap, "chiusecaseselector.so .shstrtab out of bounds");
        return -1;
    }

    const uint8_t *shstr = raw + shstr_off;
    uint64_t data_off = 0, data_sz = 0;

    for (uint16_t i = 0; i < e_shnum; i++) {
        uint64_t off = e_shoff + (uint64_t)i * (uint64_t)e_shentsize;
        uint32_t sh_name = patcher_rd32le(raw + off);
        uint64_t sh_offset = patcher_rd64le(raw + off + 24u);
        uint64_t sh_size = patcher_rd64le(raw + off + 32u);
        if (sh_name < shstr_sz) {
            size_t rem = (size_t)(shstr_sz - sh_name);
            const char *name = (const char *)(shstr + sh_name);
            if (rem >= 6u && memcmp(name, ".data", 6u) == 0) {
                data_off = sh_offset;
                data_sz = sh_size;
                break;
            }
        }
    }

    if (data_off == 0u || data_sz < 16u || data_off > len || data_sz > len - data_off) {
        dpin_set_err(err, err_cap, "could not locate valid ELF .data section in chiusecaseselector.so");
        return -1;
    }

    uint8_t *patched = (uint8_t *)malloc(len);
    if (!patched) {
        dpin_set_err(err, err_cap, "out of memory allocating patched chiusecaseselector.so");
        return -1;
    }
    memcpy(patched, raw, len);

    uint32_t count = 0;
    for (uint64_t a = data_off + 8u; a < data_off + data_sz - 8u; a += 4u) {
        uint32_t minw = patcher_rd32le(raw + a - 8u);
        uint32_t minh = patcher_rd32le(raw + a - 4u);
        uint32_t maxw = patcher_rd32le(raw + a);
        uint32_t maxh = patcher_rd32le(raw + a + 4u);
        if (minw == 0u && minh == 0u &&
            maxw >= 4096u && maxw <= 7999u &&
            maxh >= 2160u && maxh <= 6500u) {
            patcher_wr32le(patched + a, new_max_width);
            count++;
        }
    }

    if (count == 0u) {
        free(patched);
        dpin_set_err(err, err_cap,
                     "found 0 TargetRange maxWidth entries to patch in chiusecaseselector.so (already patched?)");
        return -1;
    }

    *out_chi = patched;
    *out_len = len;
    if (out_count) *out_count = count;
    return 0;
}

/* =========================================================================
 * 4. Patch CamX Overrides (maxRAWSizes=8, preserving all upstream lines)
 *    Exact parity with Python re.sub(r"^\s*maxRAWSizes\s*=\s*\d+", ...)
 * ========================================================================= */

static bool is_py_ws(uint8_t c) {
    return c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\v' || c == '\f';
}

static int patch_camx_overrides(const uint8_t *raw, size_t len, uint32_t max_raw_sizes,
                                uint8_t **out_ovr, size_t *out_len,
                                char *err, size_t err_cap) {
    *out_ovr = NULL;
    *out_len = 0;

    /* Universal newline normalization (matches Python open(mode="r") + newline="\n") */
    uint8_t *norm = (uint8_t *)malloc(len + 1u);
    if (!norm) {
        dpin_set_err(err, err_cap, "out of memory normalizing camxoverridesettings.txt");
        return -1;
    }
    size_t nlen = 0;
    for (size_t i = 0; i < len; i++) {
        if (raw[i] == '\r') {
            norm[nlen++] = '\n';
            if (i + 1u < len && raw[i + 1u] == '\n') i++;
        } else {
            norm[nlen++] = raw[i];
        }
    }
    norm[nlen] = '\0';

    bool has_key = false;
    bool has_digit_match = false;
    size_t match_start = 0;
    size_t match_end = 0;

    static const char key[] = "maxRAWSizes";
    const size_t key_len = sizeof(key) - 1u;

    for (size_t pos = 0; pos <= nlen; pos++) {
        if (pos > 0u && norm[pos - 1u] != '\n') continue;
        size_t p = pos;
        while (p < nlen && is_py_ws(norm[p])) p++;
        if (p + key_len <= nlen && memcmp(norm + p, key, key_len) == 0) {
            p += key_len;
            while (p < nlen && is_py_ws(norm[p])) p++;
            if (p < nlen && norm[p] == '=') {
                has_key = true;
                size_t q = p + 1u;
                while (q < nlen && is_py_ws(norm[q])) q++;
                size_t dstart = q;
                while (q < nlen && norm[q] >= '0' && norm[q] <= '9') q++;
                if (q > dstart) {
                    has_digit_match = true;
                    match_start = pos;
                    match_end = q;
                    break;
                }
            }
        }
    }

    char repl[64];
    int rlen_i = snprintf(repl, sizeof(repl), "maxRAWSizes=%u", max_raw_sizes);
    if (rlen_i <= 0 || (size_t)rlen_i >= sizeof(repl)) {
        free(norm);
        dpin_set_err(err, err_cap, "internal error formatting maxRAWSizes");
        return -1;
    }
    size_t rlen = (size_t)rlen_i;

    uint8_t *out = NULL;
    size_t olen = 0;

    if (has_key) {
        if (has_digit_match) {
            olen = match_start + rlen + (nlen - match_end);
            out = (uint8_t *)malloc(olen + 1u);
            if (!out) {
                free(norm);
                dpin_set_err(err, err_cap, "out of memory writing patched camxoverridesettings.txt");
                return -1;
            }
            memcpy(out, norm, match_start);
            memcpy(out + match_start, repl, rlen);
            memcpy(out + match_start + rlen, norm + match_end, nlen - match_end);
            out[olen] = '\0';
        } else {
            olen = nlen;
            out = norm;
            norm = NULL;
        }
    } else {
        bool need_sep = (nlen > 0u && norm[nlen - 1u] != '\n');
        olen = nlen + (need_sep ? 1u : 0u) + rlen + 1u;
        out = (uint8_t *)malloc(olen + 1u);
        if (!out) {
            free(norm);
            dpin_set_err(err, err_cap, "out of memory appending camxoverridesettings.txt");
            return -1;
        }
        size_t o = 0;
        memcpy(out + o, norm, nlen); o += nlen;
        if (need_sep) out[o++] = '\n';
        memcpy(out + o, repl, rlen); o += rlen;
        out[o++] = '\n';
        out[o] = '\0';
    }

    free(norm);
    *out_ovr = out;
    *out_len = olen;
    return 0;
}

/* =========================================================================
 * Checksum helpers (IEEE CRC-32, Adler-32, SHA-1) for ELF/ZIP/DEX patching
 * ========================================================================= */

static uint32_t patcher_crc32_ieee(const uint8_t *data, size_t len) {
    uint32_t crc = 0xFFFFFFFFu;
    for (size_t i = 0; i < len; i++) {
        crc ^= (uint32_t)data[i];
        for (int b = 0; b < 8; b++) {
            uint32_t mask = (uint32_t)-(int32_t)(crc & 1u);
            crc = (crc >> 1) ^ (0xEDB88320u & mask);
        }
    }
    return ~crc;
}

static uint32_t patcher_adler32(const uint8_t *data, size_t len) {
    uint32_t a = 1u, b = 0u;
    for (size_t i = 0; i < len; i++) {
        a = (a + data[i]) % 65521u;
        b = (b + a) % 65521u;
    }
    return (b << 16) | a;
}

static uint32_t patcher_rotl32(uint32_t x, unsigned n) {
    return (x << n) | (x >> (32u - n));
}

static void patcher_sha1(const uint8_t *data, size_t len, uint8_t out20[20]) {
    uint32_t h0 = 0x67452301u, h1 = 0xEFCDAB89u, h2 = 0x98BADCFEu,
             h3 = 0x10325476u, h4 = 0xC3D2E1F0u;
    uint64_t bit_len = (uint64_t)len * 8u;
    size_t padded = ((len + 9u + 63u) / 64u) * 64u;
    size_t full_blocks = len / 64u;

    for (size_t blk = 0; blk < padded / 64u; blk++) {
        uint8_t tail[64];
        const uint8_t *block;
        if (blk < full_blocks) {
            block = data + blk * 64u;
        } else {
            memset(tail, 0, sizeof(tail));
            size_t base = blk * 64u;
            if (base < len) {
                size_t rem = len - base;
                memcpy(tail, data + base, rem);
                tail[rem] = 0x80u;
            } else if (base == len) {
                tail[0] = 0x80u;
            }
            if (blk == (padded / 64u) - 1u) {
                for (int i = 0; i < 8; i++) {
                    tail[56 + i] = (uint8_t)((bit_len >> (56 - 8 * i)) & 0xFFu);
                }
            }
            block = tail;
        }

        uint32_t w[80];
        for (int i = 0; i < 16; i++) {
            w[i] = ((uint32_t)block[i * 4] << 24)
                 | ((uint32_t)block[i * 4 + 1] << 16)
                 | ((uint32_t)block[i * 4 + 2] << 8)
                 | ((uint32_t)block[i * 4 + 3]);
        }
        for (int i = 16; i < 80; i++) {
            w[i] = patcher_rotl32(w[i - 3] ^ w[i - 8] ^ w[i - 14] ^ w[i - 16], 1u);
        }

        uint32_t a = h0, b = h1, c = h2, d = h3, e = h4;
        for (int i = 0; i < 80; i++) {
            uint32_t f, k;
            if (i < 20)      { f = (b & c) | ((~b) & d); k = 0x5A827999u; }
            else if (i < 40) { f = b ^ c ^ d;            k = 0x6ED9EBA1u; }
            else if (i < 60) { f = (b & c) | (b & d) | (c & d); k = 0x8F1BBCDCu; }
            else             { f = b ^ c ^ d;            k = 0xCA62C1D6u; }
            uint32_t t = patcher_rotl32(a, 5u) + f + e + k + w[i];
            e = d; d = c; c = patcher_rotl32(b, 30u); b = a; a = t;
        }
        h0 += a; h1 += b; h2 += c; h3 += d; h4 += e;
    }

    uint32_t hs[5] = { h0, h1, h2, h3, h4 };
    for (int i = 0; i < 5; i++) {
        out20[i * 4]     = (uint8_t)((hs[i] >> 24) & 0xFFu);
        out20[i * 4 + 1] = (uint8_t)((hs[i] >> 16) & 0xFFu);
        out20[i * 4 + 2] = (uint8_t)((hs[i] >> 8) & 0xFFu);
        out20[i * 4 + 3] = (uint8_t)(hs[i] & 0xFFu);
    }
}

static bool buf_contains_bytes(const uint8_t *hay, size_t hay_len,
                               const uint8_t *ndl, size_t ndl_len) {
    if (ndl_len == 0u) return true;
    if (hay_len < ndl_len) return false;
    for (size_t i = 0; i <= hay_len - ndl_len; i++) {
        if (hay[i] == ndl[0] && memcmp(hay + i, ndl, ndl_len) == 0) return true;
    }
    return false;
}

static int32_t arm64_sign_extend_19(uint32_t insn) {
    uint32_t v = (insn >> 5) & 0x7FFFFu;
    return (v & 0x40000u) ? (int32_t)(v | 0xFFF80000u) : (int32_t)v;
}

/* =========================================================================
 * 5. Patch com.qti.chi.override.so (Dec 14 OTA CbYCrY_422_I -> RAW8 32:9 fix)
 *
 * Google's Dec 14 OTA wrapper converts CbYCrY_422_I (0x120) streams of size
 * WxH into RAW8 (0x123) 2*WxH, EXCEPT it skips conversion if the sensor ALSO
 * advertises an exact-width WxH mode:
 *   cmp  wA, wB, lsl #1     ; mode.w == 2 * stream.w -> hasDoubleWidth
 *   cset wC, eq
 *   cmp  wA, wB             ; mode.w == 1 * stream.w -> hasExactWidth
 *   cset wD, eq
 *   ...
 *   cmp  wE, #1             ; if (!hasDoubleWidth) skip
 *   b.ne skip_target
 *   cbnz wF, skip_target    ; BUG: if (hasExactWidth) skip! -> breaks 3840x1080
 *                           ; because Preset C defines BOTH 3840x1080 (Mode 0)
 *                           ; and 7680x1080 (Mode 2).
 *
 * Patching that unique `cbnz wF, skip_target` to `NOP` (0xD503201F) lets
 * 3840x1080 convert cleanly to RAW8 7680x1080 without failing configureStreams
 * with -38 (ENOSYS). On older/newer OTAs without "Configuring CbYCrY_422_I",
 * this step skips cleanly so boot never fails.
 * ========================================================================= */

static int patch_chi_override(const uint8_t *raw, size_t len,
                              uint8_t **out_buf, size_t *out_len,
                              uint64_t *out_patch_off, bool *out_skipped,
                              bool *out_already_patched,
                              char *err, size_t err_cap) {
    *out_buf = NULL;
    *out_len = 0;
    if (out_patch_off) *out_patch_off = 0;
    if (out_skipped) *out_skipped = false;
    if (out_already_patched) *out_already_patched = false;

    if (len < 64u || raw[0] != 0x7Fu || raw[1] != 'E' || raw[2] != 'L' || raw[3] != 'F' ||
        raw[4] != 2u || raw[5] != 1u) {
        dpin_set_err(err, err_cap, "com.qti.chi.override.so is not a valid 64-bit LE ELF");
        return -1;
    }

    static const uint8_t ANCHOR[] = "Configuring CbYCrY_422_I";
    if (!buf_contains_bytes(raw, len, ANCHOR, sizeof(ANCHOR) - 1u)) {
        if (out_skipped) *out_skipped = true;
        return 0;
    }

    /* Collect executable scan ranges from PT_LOAD PF_X segments (works even if stripped) */
    uint64_t e_phoff = patcher_rd64le(raw + 32u);
    uint16_t e_phentsize = patcher_rd16le(raw + 54u);
    uint16_t e_phnum = patcher_rd16le(raw + 56u);
    if (e_phentsize < 56u || e_phnum == 0u || e_phoff > len ||
        (uint64_t)e_phnum * (uint64_t)e_phentsize > len - e_phoff) {
        dpin_set_err(err, err_cap, "com.qti.chi.override.so ELF program header table out of bounds");
        return -1;
    }

    uint32_t match_count = 0;
    uint64_t match_off = 0;
    bool already_nop = false;

    for (uint16_t p = 0; p < e_phnum; p++) {
        uint64_t ph = e_phoff + (uint64_t)p * (uint64_t)e_phentsize;
        uint32_t p_type  = patcher_rd32le(raw + ph + 0u);
        uint32_t p_flags = patcher_rd32le(raw + ph + 4u);
        uint64_t p_off   = patcher_rd64le(raw + ph + 8u);
        uint64_t p_fsz   = patcher_rd64le(raw + ph + 32u);
        if (p_type != 1u || (p_flags & 1u) == 0u) continue; /* PT_LOAD && PF_X */
        if (p_off > len || p_fsz > len - p_off || p_fsz < 48u) continue;

        uint64_t start = (p_off + 3u) & ~(uint64_t)3u;
        uint64_t end   = (p_off + p_fsz) & ~(uint64_t)3u;
        if (end < start + 48u) continue;

        uint64_t n_insns = (end - start) / 4u;
        for (uint64_t i = 0; i + 12u <= n_insns; i++) {
            uint32_t i0 = patcher_rd32le(raw + start + (i + 0u) * 4u);
            if ((i0 & 0xFFE0FC1Fu) != 0x6B00041Fu) continue; /* cmp wA, wB, lsl #1 */
            uint32_t i1 = patcher_rd32le(raw + start + (i + 1u) * 4u);
            if ((i1 & 0xFFFFFFE0u) != 0x1A9F17E0u) continue; /* cset wC, eq */
            uint32_t i2 = patcher_rd32le(raw + start + (i + 2u) * 4u);
            if ((i2 & 0xFFE0FC1Fu) != 0x6B00001Fu) continue; /* cmp wA, wB */
            if ((i0 & 0x001F03E0u) != (i2 & 0x001F03E0u)) continue; /* same Rn & Rm */
            uint32_t i3 = patcher_rd32le(raw + start + (i + 3u) * 4u);
            if ((i3 & 0xFFFFFFE0u) != 0x1A9F17E0u) continue; /* cset wD, eq */

            for (uint64_t k = 4u; k <= 9u && i + k + 2u < n_insns; k++) {
                uint32_t c0 = patcher_rd32le(raw + start + (i + k + 0u) * 4u);
                if ((c0 & 0xFFFFFC1Fu) != 0x7100041Fu) continue; /* cmp wE, #1 */
                uint32_t c1 = patcher_rd32le(raw + start + (i + k + 1u) * 4u);
                if ((c1 & 0xFF00001Fu) != 0x54000001u) continue; /* b.ne target */
                uint32_t c2 = patcher_rd32le(raw + start + (i + k + 2u) * 4u);

                bool is_cbnz = false;
                if ((c2 & 0xFF000000u) == 0x35000000u) {
                    int64_t t1 = (int64_t)(i + k + 1u) + (int64_t)arm64_sign_extend_19(c1);
                    int64_t t2 = (int64_t)(i + k + 2u) + (int64_t)arm64_sign_extend_19(c2);
                    if (t1 == t2) is_cbnz = true;
                }
                bool is_nop = (c2 == 0xD503201Fu);
                if (is_cbnz || is_nop) {
                    match_count++;
                    match_off = start + (i + k + 2u) * 4u;
                    already_nop = is_nop;
                    break;
                }
            }
        }
    }

    if (match_count != 1u) {
        dpin_set_err(err, err_cap,
                     "com.qti.chi.override.so CbYCrY_422_I guard structural scan found %u matches (expected 1)",
                     match_count);
        return -1;
    }

    uint8_t *patched = (uint8_t *)malloc(len);
    if (!patched) {
        dpin_set_err(err, err_cap, "out of memory allocating patched com.qti.chi.override.so");
        return -1;
    }
    memcpy(patched, raw, len);
    if (!already_nop) {
        patcher_wr32le(patched + match_off, 0xD503201Fu); /* NOP */
    }

    *out_buf = patched;
    *out_len = len;
    if (out_patch_off) *out_patch_off = match_off;
    if (out_already_patched) *out_already_patched = already_nop;
    return 0;
}

/* =========================================================================
 * 6. Patch com.android.extensions.xr.jar (WiredMirrorGen3 aspect-ratio unlock)
 *
 * Dec 14 OTA WiredMirrorGen3 v773 hardcodes 1.77778f (16:9) in PreviewViewModel
 * and calls XrExtensions.setPreferredAspectRatio(activity, 1.77778f, exec, cb),
 * locking its HSM task to 16:9 (black bars on 16:10, letterboxing 21:9/32:9).
 *
 * Inside /system_ext/framework/com.android.extensions.xr.jar (unsigned, STORED
 * classes.dex), android.extensions.xr.XrExtensions.setPreferredAspectRatio has
 * >= 18 code units of debugLogApi prologue immediately before
 * Objects.requireNonNull(activity). We replace that prologue in-place (zero
 * DEX size change, zero string/method table edits, 100% dynamic symbol lookup):
 *
 *   Objects.requireNonNull(activity);
 *   if (Objects.hash(new Object[]{ activity.getPackageName() }) == 0x19121340) {
 *       preferredRatio = 0.0f; // -> AspectRatioConfig.CLEARED
 *   }
 *
 * Only com.google.android.apps.vr.wiredmirror matches 0x19121340; every other
 * XR app runs the original aspect-ratio logic untouched.
 * ========================================================================= */

#define WIREDMIRROR_OBJECTS_HASH 0x19121340u

static bool dex_read_uleb128(const uint8_t *buf, size_t len, size_t *pos, uint32_t *out) {
    uint32_t res = 0;
    unsigned shift = 0;
    for (int i = 0; i < 5; i++) {
        if (*pos >= len) return false;
        uint8_t b = buf[(*pos)++];
        res |= (uint32_t)(b & 0x7Fu) << shift;
        if ((b & 0x80u) == 0u) {
            *out = res;
            return true;
        }
        shift += 7u;
    }
    return false;
}

typedef struct {
    const uint8_t *buf;
    size_t len;
    uint32_t str_sz, str_off;
    uint32_t type_sz, type_off;
    uint32_t proto_sz, proto_off;
    uint32_t meth_sz, meth_off;
    uint32_t cls_sz, cls_off;
} DexView;

static const char *dex_get_string(const DexView *d, uint32_t idx, size_t *out_blen) {
    if (idx >= d->str_sz) return NULL;
    uint64_t off_pos = (uint64_t)d->str_off + (uint64_t)idx * 4u;
    if (off_pos + 4u > d->len) return NULL;
    size_t s_off = (size_t)patcher_rd32le(d->buf + off_pos);
    uint32_t utf16_len = 0;
    if (!dex_read_uleb128(d->buf, d->len, &s_off, &utf16_len)) return NULL;
    (void)utf16_len;
    size_t end = s_off;
    while (end < d->len && d->buf[end] != 0u) end++;
    if (end >= d->len) return NULL;
    if (out_blen) *out_blen = end - s_off;
    return (const char *)(d->buf + s_off);
}

static const char *dex_get_type(const DexView *d, uint32_t type_idx) {
    if (type_idx >= d->type_sz) return NULL;
    uint64_t pos = (uint64_t)d->type_off + (uint64_t)type_idx * 4u;
    if (pos + 4u > d->len) return NULL;
    return dex_get_string(d, patcher_rd32le(d->buf + pos), NULL);
}

static bool dex_proto_matches(const DexView *d, uint32_t proto_idx,
                              const char *want_ret,
                              const char *const *want_params, uint32_t want_nparams) {
    if (proto_idx >= d->proto_sz) return false;
    uint64_t pos = (uint64_t)d->proto_off + (uint64_t)proto_idx * 12u;
    if (pos + 12u > d->len) return false;
    uint32_t ret_idx = patcher_rd32le(d->buf + pos + 4u);
    uint32_t params_off = patcher_rd32le(d->buf + pos + 8u);
    const char *ret = dex_get_type(d, ret_idx);
    if (!ret || strcmp(ret, want_ret) != 0) return false;
    if (params_off == 0u) return want_nparams == 0u;
    if ((uint64_t)params_off + 4u > d->len) return false;
    uint32_t nparams = patcher_rd32le(d->buf + params_off);
    if (nparams != want_nparams) return false;
    if ((uint64_t)params_off + 4u + (uint64_t)nparams * 2u > d->len) return false;
    for (uint32_t i = 0; i < nparams; i++) {
        uint16_t tidx = patcher_rd16le(d->buf + params_off + 4u + i * 2u);
        const char *pt = dex_get_type(d, tidx);
        if (!pt || strcmp(pt, want_params[i]) != 0) return false;
    }
    return true;
}

static int32_t dex_find_type(const DexView *d, const char *desc) {
    for (uint32_t i = 0; i < d->type_sz; i++) {
        const char *t = dex_get_type(d, i);
        if (t && strcmp(t, desc) == 0) return (int32_t)i;
    }
    return -1;
}

static int32_t dex_find_method(const DexView *d, const char *cls_desc,
                               const char *meth_name, const char *ret_desc,
                               const char *const *params, uint32_t nparams) {
    for (uint32_t i = 0; i < d->meth_sz; i++) {
        uint64_t pos = (uint64_t)d->meth_off + (uint64_t)i * 8u;
        if (pos + 8u > d->len) break;
        uint16_t cidx = patcher_rd16le(d->buf + pos + 0u);
        uint16_t pidx = patcher_rd16le(d->buf + pos + 2u);
        uint32_t nidx = patcher_rd32le(d->buf + pos + 4u);
        const char *mn = dex_get_string(d, nidx, NULL);
        if (!mn || strcmp(mn, meth_name) != 0) continue;
        const char *cn = dex_get_type(d, cidx);
        if (!cn || strcmp(cn, cls_desc) != 0) continue;
        if (dex_proto_matches(d, pidx, ret_desc, params, nparams)) {
            return (int32_t)i;
        }
    }
    return -1;
}

static int patch_xr_extensions_jar(const uint8_t *raw, size_t len,
                                   uint8_t **out_buf, size_t *out_len,
                                   uint32_t *out_code_off, bool *out_already_patched,
                                   char *err, size_t err_cap) {
    *out_buf = NULL;
    *out_len = 0;
    if (out_code_off) *out_code_off = 0;
    if (out_already_patched) *out_already_patched = false;

    if (len < 22u) {
        dpin_set_err(err, err_cap, "com.android.extensions.xr.jar too small (%zu bytes)", len);
        return -1;
    }

    /* Locate ZIP End-of-Central-Directory (0x06054B50) */
    size_t min_eocd = (len > 65557u) ? (len - 65557u) : 0u;
    size_t eocd_off = (size_t)-1;
    for (size_t p = len - 22u; ; p--) {
        if (patcher_rd32le(raw + p) == 0x06054B50u) {
            uint16_t comm_len = patcher_rd16le(raw + p + 20u);
            if (p + 22u + (size_t)comm_len == len) {
                eocd_off = p;
                break;
            }
        }
        if (p == min_eocd) break;
    }
    if (eocd_off == (size_t)-1) {
        dpin_set_err(err, err_cap, "com.android.extensions.xr.jar missing valid ZIP EOCD");
        return -1;
    }

    uint16_t cd_entries = patcher_rd16le(raw + eocd_off + 10u);
    uint32_t cd_size    = patcher_rd32le(raw + eocd_off + 12u);
    uint32_t cd_off     = patcher_rd32le(raw + eocd_off + 16u);
    if ((uint64_t)cd_off + (uint64_t)cd_size > len) {
        dpin_set_err(err, err_cap, "com.android.extensions.xr.jar ZIP central directory out of bounds");
        return -1;
    }

    /* Find classes.dex in Central Directory */
    size_t cd_crc_off = 0, lfh_crc_off = 0, dex_off = 0, dex_len = 0;
    bool found_dex = false;
    size_t cur = cd_off;
    for (uint16_t e = 0; e < cd_entries && cur + 46u <= (size_t)cd_off + (size_t)cd_size; e++) {
        if (patcher_rd32le(raw + cur) != 0x02014B50u) break;
        uint16_t method   = patcher_rd16le(raw + cur + 10u);
        uint32_t comp_sz  = patcher_rd32le(raw + cur + 20u);
        uint32_t uncomp   = patcher_rd32le(raw + cur + 24u);
        uint16_t nlen     = patcher_rd16le(raw + cur + 28u);
        uint16_t xlen     = patcher_rd16le(raw + cur + 30u);
        uint16_t clen     = patcher_rd16le(raw + cur + 32u);
        uint32_t lfh_off  = patcher_rd32le(raw + cur + 42u);
        if (cur + 46u + nlen + xlen + clen > len) break;
        if (nlen == 11u && memcmp(raw + cur + 46u, "classes.dex", 11u) == 0) {
            if (method != 0u || comp_sz != uncomp) {
                dpin_set_err(err, err_cap,
                             "com.android.extensions.xr.jar classes.dex is compressed (method=%u); expected STORED",
                             (unsigned)method);
                return -1;
            }
            if ((uint64_t)lfh_off + 30u > len || patcher_rd32le(raw + lfh_off) != 0x04034B50u) {
                dpin_set_err(err, err_cap, "com.android.extensions.xr.jar invalid classes.dex local header");
                return -1;
            }
            uint16_t lf_nlen = patcher_rd16le(raw + lfh_off + 26u);
            uint16_t lf_xlen = patcher_rd16le(raw + lfh_off + 28u);
            uint64_t doff = (uint64_t)lfh_off + 30u + lf_nlen + lf_xlen;
            if (doff + uncomp > len) {
                dpin_set_err(err, err_cap, "com.android.extensions.xr.jar classes.dex data out of bounds");
                return -1;
            }
            cd_crc_off = cur + 16u;
            lfh_crc_off = (size_t)lfh_off + 14u;
            dex_off = (size_t)doff;
            dex_len = (size_t)uncomp;
            found_dex = true;
            break;
        }
        cur += 46u + nlen + xlen + clen;
    }

    if (!found_dex || dex_len < 112u) {
        dpin_set_err(err, err_cap, "com.android.extensions.xr.jar does not contain a valid STORED classes.dex");
        return -1;
    }

    const uint8_t *dex = raw + dex_off;
    if (memcmp(dex, "dex\n", 4u) != 0 || dex[7] != 0u ||
        patcher_rd32le(dex + 32u) != (uint32_t)dex_len ||
        patcher_rd32le(dex + 40u) != 0x12345678u) {
        dpin_set_err(err, err_cap, "com.android.extensions.xr.jar classes.dex header invalid");
        return -1;
    }

    DexView dv;
    dv.buf       = dex;
    dv.len       = dex_len;
    dv.str_sz    = patcher_rd32le(dex + 56u);
    dv.str_off   = patcher_rd32le(dex + 60u);
    dv.type_sz   = patcher_rd32le(dex + 64u);
    dv.type_off  = patcher_rd32le(dex + 68u);
    dv.proto_sz  = patcher_rd32le(dex + 72u);
    dv.proto_off = patcher_rd32le(dex + 76u);
    dv.meth_sz   = patcher_rd32le(dex + 88u);
    dv.meth_off  = patcher_rd32le(dex + 92u);
    dv.cls_sz    = patcher_rd32le(dex + 96u);
    dv.cls_off   = patcher_rd32le(dex + 100u);

    static const char *const P_OBJ[]     = { "Ljava/lang/Object;" };
    static const char *const P_OBJ_ARR[] = { "[Ljava/lang/Object;" };
    static const char *const P_SET_AR[]  = {
        "Landroid/app/Activity;",
        "F",
        "Ljava/util/concurrent/Executor;",
        "Landroid/extensions/xr/function/Consumer;"
    };

    int32_t t_obj_arr     = dex_find_type(&dv, "[Ljava/lang/Object;");
    int32_t m_req_nonnull = dex_find_method(&dv, "Ljava/util/Objects;", "requireNonNull",
                                            "Ljava/lang/Object;", P_OBJ, 1u);
    int32_t m_get_pkg     = dex_find_method(&dv, "Landroid/content/Context;", "getPackageName",
                                            "Ljava/lang/String;", NULL, 0u);
    int32_t m_obj_hash    = dex_find_method(&dv, "Ljava/util/Objects;", "hash",
                                            "I", P_OBJ_ARR, 1u);
    int32_t m_target      = dex_find_method(&dv, "Landroid/extensions/xr/XrExtensions;",
                                            "setPreferredAspectRatio", "V", P_SET_AR, 4u);

    if (t_obj_arr < 0 || t_obj_arr > 0xFFFF ||
        m_req_nonnull < 0 || m_req_nonnull > 0xFFFF ||
        m_get_pkg < 0 || m_get_pkg > 0xFFFF ||
        m_obj_hash < 0 || m_obj_hash > 0xFFFF ||
        m_target < 0) {
        dpin_set_err(err, err_cap,
                     "com.android.extensions.xr.jar missing required DEX symbols "
                     "(t_obj_arr=%d req=%d getpkg=%d hash=%d target=%d)",
                     t_obj_arr, m_req_nonnull, m_get_pkg, m_obj_hash, m_target);
        return -1;
    }

    /* Locate XrExtensions class_def -> class_data_item -> setPreferredAspectRatio code_off */
    uint32_t code_off = 0;
    for (uint32_t c = 0; c < dv.cls_sz; c++) {
        uint64_t cpos = (uint64_t)dv.cls_off + (uint64_t)c * 32u;
        if (cpos + 32u > dex_len) break;
        uint32_t cls_tidx = patcher_rd32le(dex + cpos + 0u);
        const char *cname = dex_get_type(&dv, cls_tidx);
        if (!cname || strcmp(cname, "Landroid/extensions/xr/XrExtensions;") != 0) continue;
        uint32_t cdata_off = patcher_rd32le(dex + cpos + 24u);
        if (cdata_off == 0u || cdata_off >= dex_len) break;

        size_t p = (size_t)cdata_off;
        uint32_t sf_cnt = 0, if_cnt = 0, dm_cnt = 0, vm_cnt = 0;
        if (!dex_read_uleb128(dex, dex_len, &p, &sf_cnt) ||
            !dex_read_uleb128(dex, dex_len, &p, &if_cnt) ||
            !dex_read_uleb128(dex, dex_len, &p, &dm_cnt) ||
            !dex_read_uleb128(dex, dex_len, &p, &vm_cnt)) break;

        uint32_t tmp = 0;
        for (uint32_t i = 0; i < sf_cnt + if_cnt; i++) {
            if (!dex_read_uleb128(dex, dex_len, &p, &tmp) ||
                !dex_read_uleb128(dex, dex_len, &p, &tmp)) { p = dex_len; break; }
        }
        for (uint32_t i = 0; i < dm_cnt; i++) {
            if (!dex_read_uleb128(dex, dex_len, &p, &tmp) ||
                !dex_read_uleb128(dex, dex_len, &p, &tmp) ||
                !dex_read_uleb128(dex, dex_len, &p, &tmp)) { p = dex_len; break; }
        }
        uint32_t mid = 0;
        for (uint32_t i = 0; i < vm_cnt; i++) {
            uint32_t diff = 0, acc = 0, coff = 0;
            if (!dex_read_uleb128(dex, dex_len, &p, &diff) ||
                !dex_read_uleb128(dex, dex_len, &p, &acc) ||
                !dex_read_uleb128(dex, dex_len, &p, &coff)) break;
            (void)acc;
            mid += diff;
            if (mid == (uint32_t)m_target) {
                code_off = coff;
                break;
            }
        }
        break;
    }

    if (code_off == 0u || (uint64_t)code_off + 16u > dex_len) {
        dpin_set_err(err, err_cap, "failed to locate code_item for XrExtensions.setPreferredAspectRatio");
        return -1;
    }

    uint16_t regs_sz    = patcher_rd16le(dex + code_off + 0u);
    uint16_t ins_sz     = patcher_rd16le(dex + code_off + 2u);
    uint16_t tries_sz   = patcher_rd16le(dex + code_off + 6u);
    uint32_t insns_sz   = patcher_rd32le(dex + code_off + 12u);
    uint64_t insns_off  = (uint64_t)code_off + 16u;
    if (insns_off + (uint64_t)insns_sz * 2u > dex_len) {
        dpin_set_err(err, err_cap, "setPreferredAspectRatio code_item instructions out of bounds");
        return -1;
    }
    if (regs_sz < 8u || ins_sz != 5u || tries_sz != 0u || insns_sz < 27u) {
        dpin_set_err(err, err_cap,
                     "unexpected setPreferredAspectRatio shape (regs=%u ins=%u tries=%u insns=%u)",
                     (unsigned)regs_sz, (unsigned)ins_sz, (unsigned)tries_sz, insns_sz);
        return -1;
    }

    uint16_t reg_act = (uint16_t)(regs_sz - 4u); /* Activity parameter */
    uint16_t reg_rat = (uint16_t)(regs_sz - 3u); /* float preferredRatio parameter */
    if (reg_act > 15u || reg_rat > 15u) {
        dpin_set_err(err, err_cap, "setPreferredAspectRatio parameter regs > 15 (%u, %u)",
                     (unsigned)reg_act, (unsigned)reg_rat);
        return -1;
    }

    const uint8_t *insns = dex + insns_off;

    /* Check idempotency: already patched? */
    bool is_already = (
        patcher_rd16le(insns + 0u * 2u) == 0x1071u &&
        patcher_rd16le(insns + 1u * 2u) == (uint16_t)m_req_nonnull &&
        patcher_rd16le(insns + 2u * 2u) == reg_act &&
        patcher_rd16le(insns + 3u * 2u) == 0x106Eu &&
        patcher_rd16le(insns + 4u * 2u) == (uint16_t)m_get_pkg &&
        patcher_rd16le(insns + 5u * 2u) == reg_act &&
        patcher_rd16le(insns + 15u * 2u) == 0x0114u &&
        patcher_rd16le(insns + 16u * 2u) == (uint16_t)(WIREDMIRROR_OBJECTS_HASH & 0xFFFFu) &&
        patcher_rd16le(insns + 17u * 2u) == (uint16_t)(WIREDMIRROR_OBJECTS_HASH >> 16)
    );

    uint32_t req_pos = 0;
    if (!is_already) {
        bool found_req = false;
        for (uint32_t u = 0; u + 3u <= insns_sz; u++) {
            if (patcher_rd16le(insns + (u + 0u) * 2u) == 0x1071u &&
                patcher_rd16le(insns + (u + 1u) * 2u) == (uint16_t)m_req_nonnull &&
                patcher_rd16le(insns + (u + 2u) * 2u) == reg_act) {
                req_pos = u;
                found_req = true;
                break;
            }
        }
        if (!found_req || req_pos < 18u || req_pos + 3u > insns_sz) {
            dpin_set_err(err, err_cap,
                         "setPreferredAspectRatio requireNonNull(activity) anchor not found at >=18 (found=%d pos=%u)",
                         found_req ? 1 : 0, req_pos);
            return -1;
        }
    }

    uint8_t *patched = (uint8_t *)malloc(len);
    if (!patched) {
        dpin_set_err(err, err_cap, "out of memory allocating patched com.android.extensions.xr.jar");
        return -1;
    }
    memcpy(patched, raw, len);

    if (!is_already) {
        uint8_t *pdex = patched + dex_off;
        uint8_t *pins = pdex + insns_off;
        uint16_t branch_rel = (uint16_t)((req_pos + 3u) - 18u); /* target = instruction right after original requireNonNull(activity) */
        const uint16_t seq[21] = {
            0x1071u, (uint16_t)m_req_nonnull, reg_act,                         /* 00..02: invoke-static {reg_act}, Objects.requireNonNull */
            0x106Eu, (uint16_t)m_get_pkg,     reg_act,                         /* 03..05: invoke-virtual {reg_act}, Context.getPackageName */
            0x000Cu,                                                           /* 06:     move-result-object v0 */
            0x1024u, (uint16_t)t_obj_arr,     0x0000u,                         /* 07..09: filled-new-array {v0}, [Ljava/lang/Object; */
            0x000Cu,                                                           /* 0a:     move-result-object v0 */
            0x1071u, (uint16_t)m_obj_hash,    0x0000u,                         /* 0b..0d: invoke-static {v0}, Objects.hash */
            0x000Au,                                                           /* 0e:     move-result v0 */
            0x0114u, (uint16_t)(WIREDMIRROR_OBJECTS_HASH & 0xFFFFu),
                     (uint16_t)(WIREDMIRROR_OBJECTS_HASH >> 16),               /* 0f..11: const v1, 0x19121340 */
            0x1033u, branch_rel,                                               /* 12..13: if-ne v0, v1, +(req_pos+3 - 0x12) */
            (uint16_t)(0x0012u | (uint16_t)(reg_rat << 8))                     /* 14:     const/4 reg_rat, #0 (0.0f -> CLEARED) */
        };
        for (uint32_t u = 0; u < 21u; u++) {
            patcher_wr16le(pins + u * 2u, seq[u]);
        }
        for (uint32_t u = 21u; u < req_pos + 3u; u++) {
            patcher_wr16le(pins + u * 2u, 0x0000u); /* nop */
        }

        /* Recompute DEX SHA-1 (bytes 12..32 over 32..dex_len) and Adler-32 (bytes 8..12 over 12..dex_len) */
        patcher_sha1(pdex + 32u, dex_len - 32u, pdex + 12u);
        uint32_t adler = patcher_adler32(pdex + 12u, dex_len - 12u);
        patcher_wr32le(pdex + 8u, adler);

        /* Recompute ZIP CRC-32 in both Local File Header and Central Directory */
        uint32_t zcrc = patcher_crc32_ieee(pdex, dex_len);
        patcher_wr32le(patched + lfh_crc_off, zcrc);
        patcher_wr32le(patched + cd_crc_off, zcrc);
    }

    *out_buf = patched;
    *out_len = len;
    if (out_code_off) *out_code_off = code_off;
    if (out_already_patched) *out_already_patched = is_already;
    return 0;
}

int dpin_patch_chi_override_buf(const uint8_t *raw, size_t len,
                                uint8_t **out_buf, size_t *out_len,
                                uint64_t *out_patch_off, int *out_skipped,
                                int *out_already_patched,
                                char *err, size_t err_cap) {
    bool skipped = false, already = false;
    int rc = patch_chi_override(raw, len, out_buf, out_len, out_patch_off,
                                &skipped, &already, err, err_cap);
    if (out_skipped) *out_skipped = skipped ? 1 : 0;
    if (out_already_patched) *out_already_patched = already ? 1 : 0;
    return rc;
}

int dpin_patch_xr_extensions_jar_buf(const uint8_t *raw, size_t len,
                                     uint8_t **out_buf, size_t *out_len,
                                     uint32_t *out_code_off, int *out_already_patched,
                                     char *err, size_t err_cap) {
    bool already = false;
    int rc = patch_xr_extensions_jar(raw, len, out_buf, out_len, out_code_off,
                                     &already, err, err_cap);
    if (out_already_patched) *out_already_patched = already ? 1 : 0;
    return rc;
}

/* =========================================================================
 * JSON Reporting + CLI Entry Point
 * ========================================================================= */

typedef struct {
    bool ok;
    char preset;
    char reason[512];
    char stock_sha[65];
    char patched_sha[65];

    char fw_stock_sha[65], fw_patched_sha[65];
    size_t fw_size;
    uint8_t fw_crc8;

    char sm_stock_sha[65], sm_patched_sha[65];
    size_t sm_size;
    uint32_t sm_modes;
    uint64_t sm_crc64;

    char chi_stock_sha[65], chi_patched_sha[65];
    size_t chi_size;
    uint32_t chi_entries;

    bool has_ovr;
    char ovr_stock_sha[65], ovr_patched_sha[65];
    size_t ovr_size;

    bool has_chi_ovr;
    bool chi_ovr_skipped;
    bool chi_ovr_already;
    char chi_ovr_stock_sha[65], chi_ovr_patched_sha[65];
    size_t chi_ovr_size;
    uint64_t chi_ovr_off;

    bool has_xr_ext;
    bool xr_ext_already;
    char xr_ext_stock_sha[65], xr_ext_patched_sha[65];
    size_t xr_ext_size;
    uint32_t xr_ext_code_off;
} DpinReport;

static void dpin_emit_json(const DpinReport *rep, const char *json_out_path) {
    char esc_reason[1024];
    patcher_json_escape(rep->reason, esc_reason, sizeof(esc_reason));

    char json[6144];
    int n = 0;
    if (rep->ok) {
        n += snprintf(
            json + n, sizeof(json) - (size_t)n,
            "{\"status\":\"ok\",\"preset\":\"%c\",\"reason\":\"\","
            "\"stock_sha\":\"%s\",\"patched_sha\":\"%s\","
            "\"files\":{"
            "\"fw\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"crc8\":\"0x%02x\"},"
            "\"sm\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"modes\":%u,\"crc64\":\"0x%016" PRIx64 "\"},"
            "\"chi\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"patched_entries\":%u}",
            rep->preset,
            rep->stock_sha, rep->patched_sha,
            rep->fw_stock_sha, rep->fw_patched_sha, rep->fw_size, (unsigned)rep->fw_crc8,
            rep->sm_stock_sha, rep->sm_patched_sha, rep->sm_size, rep->sm_modes, rep->sm_crc64,
            rep->chi_stock_sha, rep->chi_patched_sha, rep->chi_size, rep->chi_entries);
        if (rep->has_ovr && n > 0 && (size_t)n < sizeof(json)) {
            n += snprintf(
                json + n, sizeof(json) - (size_t)n,
                ",\"ovr\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"max_raw_sizes\":%u}",
                rep->ovr_stock_sha, rep->ovr_patched_sha, rep->ovr_size, (unsigned)OVR_MAX_RAW_SIZES);
        }
        if (rep->has_chi_ovr && n > 0 && (size_t)n < sizeof(json)) {
            n += snprintf(
                json + n, sizeof(json) - (size_t)n,
                ",\"chi_override\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,"
                "\"patch_off\":%" PRIu64 ",\"skipped\":%s,\"already_patched\":%s}",
                rep->chi_ovr_stock_sha, rep->chi_ovr_patched_sha, rep->chi_ovr_size,
                rep->chi_ovr_off,
                rep->chi_ovr_skipped ? "true" : "false",
                rep->chi_ovr_already ? "true" : "false");
        }
        if (rep->has_xr_ext && n > 0 && (size_t)n < sizeof(json)) {
            n += snprintf(
                json + n, sizeof(json) - (size_t)n,
                ",\"xr_ext\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,"
                "\"code_off\":%u,\"already_patched\":%s}",
                rep->xr_ext_stock_sha, rep->xr_ext_patched_sha, rep->xr_ext_size,
                rep->xr_ext_code_off,
                rep->xr_ext_already ? "true" : "false");
        }
        if (n > 0 && (size_t)n < sizeof(json)) {
            n += snprintf(json + n, sizeof(json) - (size_t)n, "}}\n");
        }
    } else {
        n = snprintf(
            json, sizeof(json),
            "{\"status\":\"failed\",\"preset\":\"%c\",\"reason\":\"%s\","
            "\"stock_sha\":\"%s\",\"patched_sha\":\"\"}\n",
            rep->preset, esc_reason, rep->stock_sha);
    }

    if (n > 0 && (size_t)n < sizeof(json)) {
        fputs(json, stdout);
        if (json_out_path && *json_out_path) {
            (void)write_file_atomic(json_out_path, (const uint8_t *)json, (size_t)n, 0644);
        }
    }
}

static int join_out_path(char *dst, size_t dst_cap, const char *dir, const char *name) {
    size_t dlen = strlen(dir);
    while (dlen > 1u && dir[dlen - 1u] == '/') dlen--;
    int n = snprintf(dst, dst_cap, "%.*s/%s", (int)dlen, dir, name);
    return (n > 0 && (size_t)n < dst_cap) ? 0 : -1;
}

int cmd_dpin(int argc, char **argv) {
    const char *in_fw = NULL;
    const char *in_sm = NULL;
    const char *in_chi = NULL;
    const char *in_ovr = NULL;
    const char *in_chi_ovr = NULL;
    const char *in_xr_ext = NULL;
    const char *out_dir = NULL;
    const char *json_out = NULL;
    char preset = 'C';

    DpinReport rep;
    memset(&rep, 0, sizeof(rep));
    rep.preset = preset;

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--preset") == 0 && i + 1 < argc) {
            const char *p = argv[++i];
            if (strlen(p) != 1u) {
                dpin_set_err(rep.reason, sizeof(rep.reason), "invalid --preset '%s' (expected A, B, or C)", p);
                dpin_emit_json(&rep, json_out);
                return 1;
            }
            preset = (char)toupper((unsigned char)p[0]);
            rep.preset = preset;
        } else if (strcmp(argv[i], "--in-fw") == 0 && i + 1 < argc) {
            in_fw = argv[++i];
        } else if (strcmp(argv[i], "--in-sm") == 0 && i + 1 < argc) {
            in_sm = argv[++i];
        } else if (strcmp(argv[i], "--in-chi") == 0 && i + 1 < argc) {
            in_chi = argv[++i];
        } else if (strcmp(argv[i], "--in-ovr") == 0 && i + 1 < argc) {
            in_ovr = argv[++i];
        } else if (strcmp(argv[i], "--in-chi-override") == 0 && i + 1 < argc) {
            in_chi_ovr = argv[++i];
        } else if (strcmp(argv[i], "--in-xr-ext") == 0 && i + 1 < argc) {
            in_xr_ext = argv[++i];
        } else if (strcmp(argv[i], "--out-dir") == 0 && i + 1 < argc) {
            out_dir = argv[++i];
        } else if (strcmp(argv[i], "--json-out") == 0 && i + 1 < argc) {
            json_out = argv[++i];
        } else {
            dpin_set_err(rep.reason, sizeof(rep.reason), "unknown or incomplete argument: %s", argv[i]);
            dpin_emit_json(&rep, json_out);
            return 1;
        }
    }

    if (preset != 'A' && preset != 'B' && preset != 'C') {
        dpin_set_err(rep.reason, sizeof(rep.reason), "invalid preset '%c' (expected A, B, or C)", preset);
        dpin_emit_json(&rep, json_out);
        return 1;
    }
    if (!in_fw || !in_sm || !in_chi || !out_dir || (preset == 'C' && !in_ovr)) {
        dpin_set_err(rep.reason, sizeof(rep.reason),
                     "missing required arguments (--in-fw, --in-sm, --in-chi, --out-dir%s)",
                     preset == 'C' ? ", --in-ovr" : "");
        dpin_emit_json(&rep, json_out);
        return 1;
    }

    uint8_t *stock_fw = NULL, *stock_sm = NULL, *stock_chi = NULL, *stock_ovr = NULL;
    uint8_t *stock_chi_ovr = NULL, *stock_xr_ext = NULL;
    size_t stock_fw_len = 0, stock_sm_len = 0, stock_chi_len = 0, stock_ovr_len = 0;
    size_t stock_chi_ovr_len = 0, stock_xr_ext_len = 0;

    uint8_t *pat_fw = NULL, *pat_sm = NULL, *pat_chi = NULL, *pat_ovr = NULL;
    uint8_t *pat_chi_ovr = NULL, *pat_xr_ext = NULL;
    size_t pat_fw_len = 0, pat_sm_len = 0, pat_chi_len = 0, pat_ovr_len = 0;
    size_t pat_chi_ovr_len = 0, pat_xr_ext_len = 0;
    int rc = 1;

    if (read_entire_file(in_fw, &stock_fw, &stock_fw_len) < 0) {
        dpin_set_err(rep.reason, sizeof(rep.reason), "failed to read --in-fw (%s): %s", in_fw, strerror(errno));
        goto cleanup;
    }
    if (read_entire_file(in_sm, &stock_sm, &stock_sm_len) < 0) {
        dpin_set_err(rep.reason, sizeof(rep.reason), "failed to read --in-sm (%s): %s", in_sm, strerror(errno));
        goto cleanup;
    }
    if (read_entire_file(in_chi, &stock_chi, &stock_chi_len) < 0) {
        dpin_set_err(rep.reason, sizeof(rep.reason), "failed to read --in-chi (%s): %s", in_chi, strerror(errno));
        goto cleanup;
    }
    if (in_ovr && *in_ovr) {
        if (read_entire_file(in_ovr, &stock_ovr, &stock_ovr_len) < 0) {
            dpin_set_err(rep.reason, sizeof(rep.reason), "failed to read --in-ovr (%s): %s", in_ovr, strerror(errno));
            goto cleanup;
        }
        rep.has_ovr = true;
    }
    if (in_chi_ovr && *in_chi_ovr) {
        if (read_entire_file(in_chi_ovr, &stock_chi_ovr, &stock_chi_ovr_len) < 0) {
            dpin_set_err(rep.reason, sizeof(rep.reason), "failed to read --in-chi-override (%s): %s", in_chi_ovr, strerror(errno));
            goto cleanup;
        }
        rep.has_chi_ovr = true;
    }
    if (in_xr_ext && *in_xr_ext) {
        if (read_entire_file(in_xr_ext, &stock_xr_ext, &stock_xr_ext_len) < 0) {
            dpin_set_err(rep.reason, sizeof(rep.reason), "failed to read --in-xr-ext (%s): %s", in_xr_ext, strerror(errno));
            goto cleanup;
        }
        rep.has_xr_ext = true;
    }

    sha256_hex(stock_fw, stock_fw_len, rep.fw_stock_sha);
    sha256_hex(stock_sm, stock_sm_len, rep.sm_stock_sha);
    sha256_hex(stock_chi, stock_chi_len, rep.chi_stock_sha);
    if (rep.has_ovr) sha256_hex(stock_ovr, stock_ovr_len, rep.ovr_stock_sha);
    if (rep.has_chi_ovr) sha256_hex(stock_chi_ovr, stock_chi_ovr_len, rep.chi_ovr_stock_sha);
    if (rep.has_xr_ext) sha256_hex(stock_xr_ext, stock_xr_ext_len, rep.xr_ext_stock_sha);

    {
        char comb[512];
        int cn = snprintf(comb, sizeof(comb), "%s:%s:%s:%s:%s:%s",
                          rep.fw_stock_sha, rep.sm_stock_sha, rep.chi_stock_sha,
                          rep.has_ovr ? rep.ovr_stock_sha : "",
                          rep.has_chi_ovr ? rep.chi_ovr_stock_sha : "",
                          rep.has_xr_ext ? rep.xr_ext_stock_sha : "");
        sha256_hex((const uint8_t *)comb, (size_t)cn, rep.stock_sha);
    }

    /* Patch all components in memory first (fail-closed: zero partial writes on error) */
    if (patch_lt7911_fw(stock_fw, stock_fw_len, preset, true,
                        &pat_fw, &pat_fw_len, &rep.fw_crc8,
                        rep.reason, sizeof(rep.reason)) < 0) {
        goto cleanup;
    }
    if (patch_sensormodule(stock_sm, stock_sm_len, preset, true,
                           &pat_sm, &pat_sm_len, &rep.sm_modes, &rep.sm_crc64,
                           rep.reason, sizeof(rep.reason)) < 0) {
        goto cleanup;
    }
    if (patch_chi_selector(stock_chi, stock_chi_len, CHI_NEW_MAX_WIDTH,
                           &pat_chi, &pat_chi_len, &rep.chi_entries,
                           rep.reason, sizeof(rep.reason)) < 0) {
        goto cleanup;
    }
    if (rep.has_ovr) {
        if (patch_camx_overrides(stock_ovr, stock_ovr_len, OVR_MAX_RAW_SIZES,
                                 &pat_ovr, &pat_ovr_len,
                                 rep.reason, sizeof(rep.reason)) < 0) {
            goto cleanup;
        }
    }
    if (rep.has_chi_ovr) {
        if (patch_chi_override(stock_chi_ovr, stock_chi_ovr_len,
                               &pat_chi_ovr, &pat_chi_ovr_len,
                               &rep.chi_ovr_off, &rep.chi_ovr_skipped, &rep.chi_ovr_already,
                               rep.reason, sizeof(rep.reason)) < 0) {
            goto cleanup;
        }
    }
    if (rep.has_xr_ext) {
        if (patch_xr_extensions_jar(stock_xr_ext, stock_xr_ext_len,
                                    &pat_xr_ext, &pat_xr_ext_len,
                                    &rep.xr_ext_code_off, &rep.xr_ext_already,
                                    rep.reason, sizeof(rep.reason)) < 0) {
            goto cleanup;
        }
    }

    if (patcher_mkdir_p(out_dir, 0755) < 0) {
        dpin_set_err(rep.reason, sizeof(rep.reason), "failed to create --out-dir (%s): %s", out_dir, strerror(errno));
        goto cleanup;
    }

    char out_path[4096];
    if (join_out_path(out_path, sizeof(out_path), out_dir, "lt7911_fw.bin") < 0 ||
        write_file_atomic(out_path, pat_fw, pat_fw_len, 0644) < 0) {
        dpin_set_err(rep.reason, sizeof(rep.reason), "failed to write lt7911_fw.bin: %s", strerror(errno));
        goto cleanup;
    }
    if (join_out_path(out_path, sizeof(out_path), out_dir, "com.qti.sensormodule.longxunlt7911uxc.bin") < 0 ||
        write_file_atomic(out_path, pat_sm, pat_sm_len, 0644) < 0) {
        dpin_set_err(rep.reason, sizeof(rep.reason), "failed to write sensormodule: %s", strerror(errno));
        goto cleanup;
    }
    if (join_out_path(out_path, sizeof(out_path), out_dir, "com.qti.chiusecaseselector.so") < 0 ||
        write_file_atomic(out_path, pat_chi, pat_chi_len, 0644) < 0) {
        dpin_set_err(rep.reason, sizeof(rep.reason), "failed to write chiusecaseselector.so: %s", strerror(errno));
        goto cleanup;
    }
    if (rep.has_ovr) {
        if (join_out_path(out_path, sizeof(out_path), out_dir, "camxoverridesettings.txt") < 0 ||
            write_file_atomic(out_path, pat_ovr, pat_ovr_len, 0644) < 0) {
            dpin_set_err(rep.reason, sizeof(rep.reason), "failed to write camxoverridesettings.txt: %s", strerror(errno));
            goto cleanup;
        }
    }
    if (rep.has_chi_ovr && !rep.chi_ovr_skipped && pat_chi_ovr) {
        if (join_out_path(out_path, sizeof(out_path), out_dir, "com.qti.chi.override.so") < 0 ||
            write_file_atomic(out_path, pat_chi_ovr, pat_chi_ovr_len, 0644) < 0) {
            dpin_set_err(rep.reason, sizeof(rep.reason), "failed to write com.qti.chi.override.so: %s", strerror(errno));
            goto cleanup;
        }
    }
    if (rep.has_xr_ext && pat_xr_ext) {
        if (join_out_path(out_path, sizeof(out_path), out_dir, "com.android.extensions.xr.jar") < 0 ||
            write_file_atomic(out_path, pat_xr_ext, pat_xr_ext_len, 0644) < 0) {
            dpin_set_err(rep.reason, sizeof(rep.reason), "failed to write com.android.extensions.xr.jar: %s", strerror(errno));
            goto cleanup;
        }
    }

    rep.fw_size = pat_fw_len;
    rep.sm_size = pat_sm_len;
    rep.chi_size = pat_chi_len;
    rep.ovr_size = pat_ovr_len;
    rep.chi_ovr_size = pat_chi_ovr_len;
    rep.xr_ext_size = pat_xr_ext_len;
    sha256_hex(pat_fw, pat_fw_len, rep.fw_patched_sha);
    sha256_hex(pat_sm, pat_sm_len, rep.sm_patched_sha);
    sha256_hex(pat_chi, pat_chi_len, rep.chi_patched_sha);
    if (rep.has_ovr) sha256_hex(pat_ovr, pat_ovr_len, rep.ovr_patched_sha);
    if (rep.has_chi_ovr && !rep.chi_ovr_skipped && pat_chi_ovr) {
        sha256_hex(pat_chi_ovr, pat_chi_ovr_len, rep.chi_ovr_patched_sha);
    }
    if (rep.has_xr_ext && pat_xr_ext) {
        sha256_hex(pat_xr_ext, pat_xr_ext_len, rep.xr_ext_patched_sha);
    }

    {
        char comb[512];
        int cn = snprintf(comb, sizeof(comb), "%s:%s:%s:%s:%s:%s",
                          rep.fw_patched_sha, rep.sm_patched_sha, rep.chi_patched_sha,
                          rep.has_ovr ? rep.ovr_patched_sha : "",
                          (rep.has_chi_ovr && !rep.chi_ovr_skipped) ? rep.chi_ovr_patched_sha : "",
                          rep.has_xr_ext ? rep.xr_ext_patched_sha : "");
        sha256_hex((const uint8_t *)comb, (size_t)cn, rep.patched_sha);
    }

    rep.ok = true;
    rc = 0;

cleanup:
    dpin_emit_json(&rep, json_out);
    free(stock_fw);
    free(stock_sm);
    free(stock_chi);
    free(stock_ovr);
    free(stock_chi_ovr);
    free(stock_xr_ext);
    free(pat_fw);
    free(pat_sm);
    free(pat_chi);
    free(pat_ovr);
    free(pat_chi_ovr);
    free(pat_xr_ext);
    return rc;
}
