#include "patcher.h"

#include <inttypes.h>
#include <stdarg.h>
#include <stdbool.h>

/* =========================================================================
 * Signatures matching 60_90_unlock (chooseRateAdjustmentConfig + 72.0f clamp)
 * ========================================================================= */

#define SF_H1_LEN        36u
#define SF_H1_MID_OFF    12u
#define SF_H1_MID_LEN    20u
#define SF_H2_LEN        8u
#define SF_H2_EXT_LEN    12u
#define SF_EXPECTED_DISP 236u
#define LIBSF_SIG_LEN    16u

static const uint8_t SF_H1_STOCK[SF_H1_LEN] = {
    0x68, 0x16, 0x41, 0x39, 0x62, 0x0a, 0x41, 0x39,
    0x28, 0x08, 0x00, 0x35, 0x68, 0x42, 0x40, 0x39,
    0xe8, 0x07, 0x00, 0x34, 0x68, 0xb2, 0x44, 0x39,
    0xa8, 0x07, 0x00, 0x35, 0x5f, 0x20, 0x01, 0x71,
    0xa0, 0x07, 0x00, 0x54
};

static const uint8_t SF_H1_V1[SF_H1_LEN] = {
    0x68, 0x16, 0x41, 0x39, 0x62, 0x0a, 0x41, 0x39,
    0x41, 0x00, 0x00, 0x14, 0x68, 0x42, 0x40, 0x39,
    0xe8, 0x07, 0x00, 0x34, 0x68, 0xb2, 0x44, 0x39,
    0xa8, 0x07, 0x00, 0x35, 0x5f, 0x20, 0x01, 0x71,
    0xa0, 0x07, 0x00, 0x54
};

static const uint8_t SF_H1_V2[SF_H1_LEN] = {
    0x68, 0x16, 0x41, 0x39, 0x62, 0x0a, 0x41, 0x39,
    0x28, 0x08, 0x00, 0x35, 0x68, 0x42, 0x40, 0x39,
    0xe8, 0x07, 0x00, 0x34, 0x68, 0xb2, 0x44, 0x39,
    0xa8, 0x07, 0x00, 0x35, 0x5f, 0x20, 0x01, 0x71,
    0x69, 0x07, 0x00, 0x54
};

/* Shared 20-byte core at H1 + 12 across STOCK, V1, V2 */
static const uint8_t SF_H1_MID[SF_H1_MID_LEN] = {
    0x68, 0x42, 0x40, 0x39, 0xe8, 0x07, 0x00, 0x34,
    0x68, 0xb2, 0x44, 0x39, 0xa8, 0x07, 0x00, 0x35,
    0x5f, 0x20, 0x01, 0x71
};

static const uint8_t SF_H2_STOCK[SF_H2_LEN] = {
    0x5f, 0xf4, 0x00, 0x71, 0x63, 0x00, 0x00, 0x54
};

static const uint8_t SF_H2_V2[SF_H2_LEN] = {
    0x5f, 0xf0, 0x00, 0x71, 0x63, 0x00, 0x00, 0x54
};

static const uint8_t SF_H2_STOCK_EXT[SF_H2_EXT_LEN] = {
    0x5f, 0xf4, 0x00, 0x71, 0x63, 0x00, 0x00, 0x54,
    0xe1, 0x03, 0x13, 0xaa
};

static const uint8_t SF_H2_V2_EXT[SF_H2_EXT_LEN] = {
    0x5f, 0xf0, 0x00, 0x71, 0x63, 0x00, 0x00, 0x54,
    0xe1, 0x03, 0x13, 0xaa
};

static const uint8_t LIBSF_STOCK[LIBSF_SIG_LEN] = {
    0x01, 0x04, 0x00, 0x34, 0x0f, 0x52, 0xa8, 0x52,
    0xe4, 0x01, 0x27, 0x1e, 0x0f, 0x65, 0x8d, 0x52
};

static const uint8_t LIBSF_V2[LIBSF_SIG_LEN] = {
    0x01, 0x04, 0x00, 0x34, 0x0f, 0x4c, 0xa8, 0x52,
    0xe4, 0x01, 0x27, 0x1e, 0x0f, 0x65, 0x8d, 0x52
};

static void hz_set_err(char *err, size_t err_cap, const char *fmt, ...) {
    if (!err || err_cap == 0) return;
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(err, err_cap, fmt, ap);
    va_end(ap);
}

static bool buf_contains(const uint8_t *hay, size_t hay_len, const char *needle) {
    size_t nlen = strlen(needle);
    if (nlen == 0u || nlen > hay_len) return false;
    const uint8_t *p = hay;
    size_t rem = hay_len;
    while (rem >= nlen) {
        const uint8_t *hit = (const uint8_t *)memchr(p, (unsigned char)needle[0], rem - nlen + 1u);
        if (!hit) return false;
        if (memcmp(hit, needle, nlen) == 0) return true;
        rem -= (size_t)(hit - p) + 1u;
        p = hit + 1u;
    }
    return false;
}

/* =========================================================================
 * 1. Patch runtime_policy_config.json (idempotent)
 * ========================================================================= */

static int patch_policy_json(const uint8_t *raw, size_t len,
                             uint8_t **out_buf, size_t *out_len, bool *already_patched,
                             char *err, size_t err_cap) {
    *out_buf = NULL;
    *out_len = 0;
    *already_patched = false;

    if (buf_contains(raw, len, "\"refreshRateAdjustment\"")) {
        uint8_t *copy = (uint8_t *)malloc(len + 1u);
        if (!copy) {
            hz_set_err(err, err_cap, "out of memory copying runtime_policy_config.json");
            return -1;
        }
        memcpy(copy, raw, len);
        copy[len] = '\0';
        *out_buf = copy;
        *out_len = len;
        *already_patched = true;
        return 0;
    }

    /* Locate first line containing "enableByDefault" */
    size_t line_start = 0;
    size_t insert_at = 0;
    bool found = false;
    bool line_has_nl = false;

    while (line_start < len) {
        const uint8_t *nl = (const uint8_t *)memchr(raw + line_start, '\n', len - line_start);
        size_t line_end = nl ? (size_t)(nl - raw) : len;
        size_t line_len = line_end - line_start;
        if (buf_contains(raw + line_start, line_len, "\"enableByDefault\"")) {
            found = true;
            line_has_nl = (nl != NULL);
            insert_at = line_has_nl ? (line_end + 1u) : line_end;
            break;
        }
        line_start = nl ? (line_end + 1u) : len;
    }

    if (!found) {
        hz_set_err(err, err_cap,
                   "runtime_policy_config.json missing \"enableByDefault\" anchor");
        return -1;
    }

    static const char inject[] =
        "    \"refreshRateAdjustment\": {\n"
        "      \"enabled\": true\n"
        "    },\n";
    const size_t inject_len = sizeof(inject) - 1u;
    const size_t extra_nl = line_has_nl ? 0u : 1u;
    const size_t new_len = len + extra_nl + inject_len;

    uint8_t *out = (uint8_t *)malloc(new_len + 1u);
    if (!out) {
        hz_set_err(err, err_cap, "out of memory patching runtime_policy_config.json");
        return -1;
    }

    size_t o = 0;
    memcpy(out + o, raw, insert_at);
    o += insert_at;
    if (extra_nl) out[o++] = '\n';
    memcpy(out + o, inject, inject_len);
    o += inject_len;
    if (insert_at < len) {
        memcpy(out + o, raw + insert_at, len - insert_at);
        o += (len - insert_at);
    }
    out[o] = '\0';

    if (!buf_contains(out, o, "\"refreshRateAdjustment\"")) {
        free(out);
        hz_set_err(err, err_cap, "runtime_policy_config.json post-patch verification failed");
        return -1;
    }

    *out_buf = out;
    *out_len = o;
    return 0;
}

/* =========================================================================
 * 2. Patch /system/bin/surfaceflinger (idempotent, fail-closed)
 * ========================================================================= */

static int patch_surfaceflinger_bin(const uint8_t *raw, size_t len,
                                    uint8_t **out_buf, size_t *out_len,
                                    size_t *out_off1, size_t *out_off2,
                                    bool *already_patched,
                                    char *err, size_t err_cap) {
    *out_buf = NULL;
    *out_len = 0;
    *out_off1 = 0;
    *out_off2 = 0;
    *already_patched = false;

    if (len < SF_H1_LEN + SF_EXPECTED_DISP + SF_H2_LEN) {
        hz_set_err(err, err_cap, "surfaceflinger binary too small (%zu B)", len);
        return -1;
    }

    /* Scan entire binary for shared H1_MID core and validate full 36-byte H1 */
    size_t match_count = 0;
    size_t off1 = 0;
    int h1_kind = -1; /* 0=stock, 1=v1, 2=v2 */

    size_t pos = SF_H1_MID_OFF;
    while (pos + SF_H1_LEN - SF_H1_MID_OFF <= len) {
        const uint8_t *hit = (const uint8_t *)memchr(
            raw + pos, SF_H1_MID[0], (len - (SF_H1_LEN - SF_H1_MID_OFF)) - pos + 1u);
        if (!hit) break;
        size_t hit_off = (size_t)(hit - raw);
        if (memcmp(hit, SF_H1_MID, SF_H1_MID_LEN) == 0) {
            size_t cand = hit_off - SF_H1_MID_OFF;
            int kind = -1;
            if (memcmp(raw + cand, SF_H1_STOCK, SF_H1_LEN) == 0) {
                kind = 0;
            } else if (memcmp(raw + cand, SF_H1_V1, SF_H1_LEN) == 0) {
                kind = 1;
            } else if (memcmp(raw + cand, SF_H1_V2, SF_H1_LEN) == 0) {
                kind = 2;
            }
            if (kind >= 0) {
                match_count++;
                off1 = cand;
                h1_kind = kind;
            }
        }
        pos = hit_off + 1u;
    }

    if (match_count == 0u) {
        hz_set_err(err, err_cap,
                   "could not locate chooseRateAdjustmentConfig H1 signature in surfaceflinger");
        return -1;
    }
    if (match_count > 1u) {
        hz_set_err(err, err_cap,
                   "ambiguous surfaceflinger: found %zu H1 signature matches", match_count);
        return -1;
    }

    /* Locate H2 and strictly enforce OFF2 - (OFF1 + 32) == 236 */
    size_t expected_off2 = off1 + 32u + SF_EXPECTED_DISP;
    size_t off2 = 0;
    int h2_kind = -1; /* 0=stock, 2=v2 */
    bool found_h2 = false;

    if (expected_off2 + SF_H2_LEN <= len) {
        if (memcmp(raw + expected_off2, SF_H2_STOCK, SF_H2_LEN) == 0) {
            off2 = expected_off2;
            h2_kind = 0;
            found_h2 = true;
        } else if (memcmp(raw + expected_off2, SF_H2_V2, SF_H2_LEN) == 0) {
            off2 = expected_off2;
            h2_kind = 2;
            found_h2 = true;
        }
    }

    if (!found_h2) {
        /* Search nearby for extended 12-byte H2 so we can report exact displacement mismatch */
        size_t win_start = off1 + SF_H1_LEN;
        size_t win_end = (off1 + 4096u < len) ? (off1 + 4096u) : len;
        for (size_t p = win_start; p + SF_H2_EXT_LEN <= win_end; p++) {
            if (memcmp(raw + p, SF_H2_STOCK_EXT, SF_H2_EXT_LEN) == 0 ||
                memcmp(raw + p, SF_H2_V2_EXT, SF_H2_EXT_LEN) == 0) {
                int64_t delta = (int64_t)p - (int64_t)(off1 + 32u);
                hz_set_err(err, err_cap,
                           "surfaceflinger unexpected branch displacement (%" PRId64 " != %u) between %zu and %zu",
                           delta, (unsigned)SF_EXPECTED_DISP, off1 + 32u, p);
                return -1;
            }
        }
        hz_set_err(err, err_cap,
                   "could not locate chooseRateAdjustmentConfig H2 signature at expected offset %zu (off1=%zu)",
                   expected_off2, off1);
        return -1;
    }

    if (off2 - (off1 + 32u) != SF_EXPECTED_DISP) {
        hz_set_err(err, err_cap, "surfaceflinger branch displacement mismatch");
        return -1;
    }

    uint8_t *patched = (uint8_t *)malloc(len);
    if (!patched) {
        hz_set_err(err, err_cap, "out of memory copying surfaceflinger");
        return -1;
    }
    memcpy(patched, raw, len);

    if (h1_kind == 2 && h2_kind == 2) {
        *already_patched = true;
    } else {
        if (h1_kind == 1) {
            /* Restore v1 -> stock branch at +8 before applying v2 */
            static const uint8_t restore_v1[4] = {0x28, 0x08, 0x00, 0x35};
            memcpy(patched + off1 + 8u, restore_v1, 4u);
        }
        static const uint8_t patch_h1[4] = {0x69, 0x07, 0x00, 0x54};
        static const uint8_t patch_h2[4] = {0x5f, 0xf0, 0x00, 0x71};
        memcpy(patched + off1 + 32u, patch_h1, 4u);
        memcpy(patched + off2, patch_h2, 4u);
    }

    /* Post-patch verification */
    if (memcmp(patched + off1, SF_H1_V2, SF_H1_LEN) != 0 ||
        memcmp(patched + off2, SF_H2_V2, SF_H2_LEN) != 0) {
        free(patched);
        hz_set_err(err, err_cap, "surfaceflinger post-patch verification failed");
        return -1;
    }

    *out_buf = patched;
    *out_len = len;
    *out_off1 = off1;
    *out_off2 = off2;
    return 0;
}

/* =========================================================================
 * 3. Patch /system/lib64/libsurfaceflinger.so (72.0f -> 56.0f floor)
 * ========================================================================= */

static int patch_libsurfaceflinger_so(const uint8_t *raw, size_t len,
                                      uint8_t **out_buf, size_t *out_len,
                                      size_t *out_off, bool *already_patched,
                                      char *err, size_t err_cap) {
    *out_buf = NULL;
    *out_len = 0;
    *out_off = 0;
    *already_patched = false;

    if (len < LIBSF_SIG_LEN) {
        hz_set_err(err, err_cap, "libsurfaceflinger.so too small (%zu B)", len);
        return -1;
    }

    size_t match_count = 0;
    size_t found_off = 0;
    int kind = -1; /* 0=stock, 2=v2 */

    size_t pos = 0;
    while (pos + LIBSF_SIG_LEN <= len) {
        const uint8_t *hit = (const uint8_t *)memchr(
            raw + pos, LIBSF_STOCK[0], (len - LIBSF_SIG_LEN) - pos + 1u);
        if (!hit) break;
        size_t cand = (size_t)(hit - raw);
        if (memcmp(hit, LIBSF_STOCK, LIBSF_SIG_LEN) == 0) {
            match_count++;
            found_off = cand;
            kind = 0;
        } else if (memcmp(hit, LIBSF_V2, LIBSF_SIG_LEN) == 0) {
            match_count++;
            found_off = cand;
            kind = 2;
        }
        pos = cand + 1u;
    }

    if (match_count == 0u) {
        hz_set_err(err, err_cap,
                   "could not locate 72.0f clamp signature in libsurfaceflinger.so");
        return -1;
    }
    if (match_count > 1u) {
        hz_set_err(err, err_cap,
                   "ambiguous libsurfaceflinger.so: found %zu clamp signature matches", match_count);
        return -1;
    }

    uint8_t *patched = (uint8_t *)malloc(len);
    if (!patched) {
        hz_set_err(err, err_cap, "out of memory copying libsurfaceflinger.so");
        return -1;
    }
    memcpy(patched, raw, len);

    if (kind == 2) {
        *already_patched = true;
    } else {
        static const uint8_t patch_56f[4] = {0x0f, 0x4c, 0xa8, 0x52};
        memcpy(patched + found_off + 4u, patch_56f, 4u);
    }

    if (memcmp(patched + found_off, LIBSF_V2, LIBSF_SIG_LEN) != 0) {
        free(patched);
        hz_set_err(err, err_cap, "libsurfaceflinger.so post-patch verification failed");
        return -1;
    }

    *out_buf = patched;
    *out_len = len;
    *out_off = found_off;
    return 0;
}

/* =========================================================================
 * JSON Reporting + CLI Entry Point
 * ========================================================================= */

typedef struct {
    bool ok;
    bool already_patched;
    char reason[512];
    char stock_sha[65];
    char patched_sha[65];

    char pol_stock_sha[65], pol_patched_sha[65];
    size_t pol_size;
    bool pol_already;

    char sf_stock_sha[65], sf_patched_sha[65];
    size_t sf_size;
    size_t sf_off1, sf_off2;
    bool sf_already;

    char lib_stock_sha[65], lib_patched_sha[65];
    size_t lib_size;
    size_t lib_off;
    bool lib_already;
} HzReport;

static void hz_emit_json(const HzReport *rep, const char *json_out_path) {
    char esc_reason[1024];
    patcher_json_escape(rep->reason, esc_reason, sizeof(esc_reason));

    char json[4096];
    int n = 0;
    if (rep->ok) {
        n = snprintf(
            json, sizeof(json),
            "{\"status\":\"ok\",\"reason\":\"\",\"already_patched\":%s,"
            "\"stock_sha\":\"%s\",\"patched_sha\":\"%s\","
            "\"files\":{"
            "\"policy\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"already_patched\":%s},"
            "\"sf\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"off1\":%zu,\"off2\":%zu,\"already_patched\":%s},"
            "\"libsf\":{\"stock_sha\":\"%s\",\"patched_sha\":\"%s\",\"size\":%zu,\"off\":%zu,\"already_patched\":%s}"
            "}}\n",
            rep->already_patched ? "true" : "false",
            rep->stock_sha, rep->patched_sha,
            rep->pol_stock_sha, rep->pol_patched_sha, rep->pol_size, rep->pol_already ? "true" : "false",
            rep->sf_stock_sha, rep->sf_patched_sha, rep->sf_size, rep->sf_off1, rep->sf_off2, rep->sf_already ? "true" : "false",
            rep->lib_stock_sha, rep->lib_patched_sha, rep->lib_size, rep->lib_off, rep->lib_already ? "true" : "false");
    } else {
        n = snprintf(
            json, sizeof(json),
            "{\"status\":\"failed\",\"reason\":\"%s\","
            "\"stock_sha\":\"%s\",\"patched_sha\":\"\"}\n",
            esc_reason, rep->stock_sha);
    }

    if (n > 0 && (size_t)n < sizeof(json)) {
        fputs(json, stdout);
        if (json_out_path && *json_out_path) {
            (void)write_file_atomic(json_out_path, (const uint8_t *)json, (size_t)n, 0644);
        }
    }
}

static int hz_join_path(char *dst, size_t dst_cap, const char *dir, const char *name) {
    size_t dlen = strlen(dir);
    while (dlen > 1u && dir[dlen - 1u] == '/') dlen--;
    int n = snprintf(dst, dst_cap, "%.*s/%s", (int)dlen, dir, name);
    return (n > 0 && (size_t)n < dst_cap) ? 0 : -1;
}

int cmd_hz(int argc, char **argv) {
    const char *in_sf = NULL;
    const char *in_libsf = NULL;
    const char *in_policy = NULL;
    const char *out_dir = NULL;
    const char *json_out = NULL;

    HzReport rep;
    memset(&rep, 0, sizeof(rep));

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--in-sf") == 0 && i + 1 < argc) {
            in_sf = argv[++i];
        } else if (strcmp(argv[i], "--in-libsf") == 0 && i + 1 < argc) {
            in_libsf = argv[++i];
        } else if (strcmp(argv[i], "--in-policy") == 0 && i + 1 < argc) {
            in_policy = argv[++i];
        } else if (strcmp(argv[i], "--out-dir") == 0 && i + 1 < argc) {
            out_dir = argv[++i];
        } else if (strcmp(argv[i], "--json-out") == 0 && i + 1 < argc) {
            json_out = argv[++i];
        } else {
            hz_set_err(rep.reason, sizeof(rep.reason), "unknown or incomplete argument: %s", argv[i]);
            hz_emit_json(&rep, json_out);
            return 1;
        }
    }

    if (!in_sf || !in_libsf || !in_policy || !out_dir) {
        hz_set_err(rep.reason, sizeof(rep.reason),
                   "missing required arguments (--in-sf, --in-libsf, --in-policy, --out-dir)");
        hz_emit_json(&rep, json_out);
        return 1;
    }

    uint8_t *stock_pol = NULL, *stock_sf = NULL, *stock_lib = NULL;
    size_t stock_pol_len = 0, stock_sf_len = 0, stock_lib_len = 0;

    uint8_t *pat_pol = NULL, *pat_sf = NULL, *pat_lib = NULL;
    size_t pat_pol_len = 0, pat_sf_len = 0, pat_lib_len = 0;
    int rc = 1;

    if (read_entire_file(in_policy, &stock_pol, &stock_pol_len) < 0) {
        hz_set_err(rep.reason, sizeof(rep.reason), "failed to read --in-policy (%s): %s", in_policy, strerror(errno));
        goto cleanup;
    }
    if (read_entire_file(in_sf, &stock_sf, &stock_sf_len) < 0) {
        hz_set_err(rep.reason, sizeof(rep.reason), "failed to read --in-sf (%s): %s", in_sf, strerror(errno));
        goto cleanup;
    }
    if (read_entire_file(in_libsf, &stock_lib, &stock_lib_len) < 0) {
        hz_set_err(rep.reason, sizeof(rep.reason), "failed to read --in-libsf (%s): %s", in_libsf, strerror(errno));
        goto cleanup;
    }

    sha256_hex(stock_pol, stock_pol_len, rep.pol_stock_sha);
    sha256_hex(stock_sf, stock_sf_len, rep.sf_stock_sha);
    sha256_hex(stock_lib, stock_lib_len, rep.lib_stock_sha);

    {
        char comb[256];
        int cn = snprintf(comb, sizeof(comb), "%s:%s:%s",
                          rep.pol_stock_sha, rep.sf_stock_sha, rep.lib_stock_sha);
        sha256_hex((const uint8_t *)comb, (size_t)cn, rep.stock_sha);
    }

    /* Patch all 3 components in memory before writing anything (fail-closed) */
    if (patch_policy_json(stock_pol, stock_pol_len,
                          &pat_pol, &pat_pol_len, &rep.pol_already,
                          rep.reason, sizeof(rep.reason)) < 0) {
        goto cleanup;
    }
    if (patch_surfaceflinger_bin(stock_sf, stock_sf_len,
                                 &pat_sf, &pat_sf_len, &rep.sf_off1, &rep.sf_off2, &rep.sf_already,
                                 rep.reason, sizeof(rep.reason)) < 0) {
        goto cleanup;
    }
    if (patch_libsurfaceflinger_so(stock_lib, stock_lib_len,
                                   &pat_lib, &pat_lib_len, &rep.lib_off, &rep.lib_already,
                                   rep.reason, sizeof(rep.reason)) < 0) {
        goto cleanup;
    }

    if (patcher_mkdir_p(out_dir, 0755) < 0) {
        hz_set_err(rep.reason, sizeof(rep.reason), "failed to create --out-dir (%s): %s", out_dir, strerror(errno));
        goto cleanup;
    }

    char out_path[4096];
    if (hz_join_path(out_path, sizeof(out_path), out_dir, "runtime_policy_config.json") < 0 ||
        write_file_atomic(out_path, pat_pol, pat_pol_len, 0644) < 0) {
        hz_set_err(rep.reason, sizeof(rep.reason), "failed to write runtime_policy_config.json: %s", strerror(errno));
        goto cleanup;
    }
    if (hz_join_path(out_path, sizeof(out_path), out_dir, "surfaceflinger") < 0 ||
        write_file_atomic(out_path, pat_sf, pat_sf_len, 0755) < 0) {
        hz_set_err(rep.reason, sizeof(rep.reason), "failed to write surfaceflinger: %s", strerror(errno));
        goto cleanup;
    }
    if (hz_join_path(out_path, sizeof(out_path), out_dir, "libsurfaceflinger.so") < 0 ||
        write_file_atomic(out_path, pat_lib, pat_lib_len, 0644) < 0) {
        hz_set_err(rep.reason, sizeof(rep.reason), "failed to write libsurfaceflinger.so: %s", strerror(errno));
        goto cleanup;
    }

    rep.pol_size = pat_pol_len;
    rep.sf_size = pat_sf_len;
    rep.lib_size = pat_lib_len;
    sha256_hex(pat_pol, pat_pol_len, rep.pol_patched_sha);
    sha256_hex(pat_sf, pat_sf_len, rep.sf_patched_sha);
    sha256_hex(pat_lib, pat_lib_len, rep.lib_patched_sha);

    {
        char comb[256];
        int cn = snprintf(comb, sizeof(comb), "%s:%s:%s",
                          rep.pol_patched_sha, rep.sf_patched_sha, rep.lib_patched_sha);
        sha256_hex((const uint8_t *)comb, (size_t)cn, rep.patched_sha);
    }

    rep.already_patched = rep.pol_already && rep.sf_already && rep.lib_already;
    rep.ok = true;
    rc = 0;

cleanup:
    hz_emit_json(&rep, json_out);
    free(stock_pol);
    free(stock_sf);
    free(stock_lib);
    free(pat_pol);
    free(pat_sf);
    free(pat_lib);
    return rc;
}
