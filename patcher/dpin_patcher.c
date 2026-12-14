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
} DpinReport;

static void dpin_emit_json(const DpinReport *rep, const char *json_out_path) {
    char esc_reason[1024];
    patcher_json_escape(rep->reason, esc_reason, sizeof(esc_reason));

    char json[4096];
    int n = 0;
    if (rep->ok) {
        if (rep->has_ovr) {
            n = snprintf(
                json, sizeof(json),
                "{\"status\":\"ok\",\"preset\":\"%c\",\"reason\":\"\","
                "\"stock_sha\":\"%s\",\"patched_sha\":\"%s\","
                "\"files\":{"
                "\"fw\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"crc8\":\"0x%02x\"},"
                "\"sm\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"modes\":%u,\"crc64\":\"0x%016" PRIx64 "\"},"
                "\"chi\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"patched_entries\":%u},"
                "\"ovr\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"max_raw_sizes\":%u}"
                "}}\n",
                rep->preset,
                rep->stock_sha, rep->patched_sha,
                rep->fw_stock_sha, rep->fw_patched_sha, rep->fw_size, (unsigned)rep->fw_crc8,
                rep->sm_stock_sha, rep->sm_patched_sha, rep->sm_size, rep->sm_modes, rep->sm_crc64,
                rep->chi_stock_sha, rep->chi_patched_sha, rep->chi_size, rep->chi_entries,
                rep->ovr_stock_sha, rep->ovr_patched_sha, rep->ovr_size, (unsigned)OVR_MAX_RAW_SIZES);
        } else {
            n = snprintf(
                json, sizeof(json),
                "{\"status\":\"ok\",\"preset\":\"%c\",\"reason\":\"\","
                "\"stock_sha\":\"%s\",\"patched_sha\":\"%s\","
                "\"files\":{"
                "\"fw\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"crc8\":\"0x%02x\"},"
                "\"sm\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"modes\":%u,\"crc64\":\"0x%016" PRIx64 "\"},"
                "\"chi\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"patched_entries\":%u}"
                "}}\n",
                rep->preset,
                rep->stock_sha, rep->patched_sha,
                rep->fw_stock_sha, rep->fw_patched_sha, rep->fw_size, (unsigned)rep->fw_crc8,
                rep->sm_stock_sha, rep->sm_patched_sha, rep->sm_size, rep->sm_modes, rep->sm_crc64,
                rep->chi_stock_sha, rep->chi_patched_sha, rep->chi_size, rep->chi_entries);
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
    size_t stock_fw_len = 0, stock_sm_len = 0, stock_chi_len = 0, stock_ovr_len = 0;

    uint8_t *pat_fw = NULL, *pat_sm = NULL, *pat_chi = NULL, *pat_ovr = NULL;
    size_t pat_fw_len = 0, pat_sm_len = 0, pat_chi_len = 0, pat_ovr_len = 0;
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

    sha256_hex(stock_fw, stock_fw_len, rep.fw_stock_sha);
    sha256_hex(stock_sm, stock_sm_len, rep.sm_stock_sha);
    sha256_hex(stock_chi, stock_chi_len, rep.chi_stock_sha);
    if (rep.has_ovr) sha256_hex(stock_ovr, stock_ovr_len, rep.ovr_stock_sha);

    {
        char comb[300];
        int cn = snprintf(comb, sizeof(comb), "%s:%s:%s:%s",
                          rep.fw_stock_sha, rep.sm_stock_sha, rep.chi_stock_sha,
                          rep.has_ovr ? rep.ovr_stock_sha : "");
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

    rep.fw_size = pat_fw_len;
    rep.sm_size = pat_sm_len;
    rep.chi_size = pat_chi_len;
    rep.ovr_size = pat_ovr_len;
    sha256_hex(pat_fw, pat_fw_len, rep.fw_patched_sha);
    sha256_hex(pat_sm, pat_sm_len, rep.sm_patched_sha);
    sha256_hex(pat_chi, pat_chi_len, rep.chi_patched_sha);
    if (rep.has_ovr) sha256_hex(pat_ovr, pat_ovr_len, rep.ovr_patched_sha);

    {
        char comb[300];
        int cn = snprintf(comb, sizeof(comb), "%s:%s:%s:%s",
                          rep.fw_patched_sha, rep.sm_patched_sha, rep.chi_patched_sha,
                          rep.has_ovr ? rep.ovr_patched_sha : "");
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
    free(pat_fw);
    free(pat_sm);
    free(pat_chi);
    free(pat_ovr);
    return rc;
}
