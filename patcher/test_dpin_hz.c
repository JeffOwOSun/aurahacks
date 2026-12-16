#include "patcher.h"

#include <assert.h>
#include <stdbool.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/time.h>

static int g_pass = 0;
static int g_fail = 0;

#define CHECK(cond, msg) do { \
    if (cond) { \
        g_pass++; \
    } else { \
        fprintf(stderr, "[FAIL] %s:%d: %s\n", __FILE__, __LINE__, (msg)); \
        g_fail++; \
    } \
} while (0)

static double now_ms(void) {
    struct timeval tv;
    gettimeofday(&tv, NULL);
    return (double)tv.tv_sec * 1000.0 + (double)tv.tv_usec / 1000.0;
}

static bool file_exists(const char *path) {
    struct stat st;
    return stat(path, &st) == 0;
}

static void rm_tree_files(const char *dir) {
    static const char *names[] = {
        "lt7911_fw.bin",
        "com.qti.sensormodule.longxunlt7911uxc.bin",
        "com.qti.chiusecaseselector.so",
        "camxoverridesettings.txt",
        "surfaceflinger",
        "libsurfaceflinger.so",
        "runtime_policy_config.json",
        "dpin.json",
        "hz.json",
        "hz2.json",
        "fail.json"
    };
    char p[1024];
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); i++) {
        snprintf(p, sizeof(p), "%s/%s", dir, names[i]);
        unlink(p);
    }
}

static void write_synth_hz_inputs(const char *dir,
                                  int sf_variant,  /* 0=stock, 1=v1, 2=v2, 3=bad_disp, 4=missing, 5=dup */
                                  int lib_variant, /* 0=stock, 1=v2, 2=missing, 3=dup */
                                  int pol_variant) /* 0=stock, 1=already, 2=missing_anchor */
{
    static const uint8_t H1_STOCK[36] = {
        0x68,0x16,0x41,0x39,0x62,0x0a,0x41,0x39,0x28,0x08,0x00,0x35,
        0x68,0x42,0x40,0x39,0xe8,0x07,0x00,0x34,0x68,0xb2,0x44,0x39,
        0xa8,0x07,0x00,0x35,0x5f,0x20,0x01,0x71,0xa0,0x07,0x00,0x54
    };
    static const uint8_t H1_V1[36] = {
        0x68,0x16,0x41,0x39,0x62,0x0a,0x41,0x39,0x41,0x00,0x00,0x14,
        0x68,0x42,0x40,0x39,0xe8,0x07,0x00,0x34,0x68,0xb2,0x44,0x39,
        0xa8,0x07,0x00,0x35,0x5f,0x20,0x01,0x71,0xa0,0x07,0x00,0x54
    };
    static const uint8_t H1_V2[36] = {
        0x68,0x16,0x41,0x39,0x62,0x0a,0x41,0x39,0x28,0x08,0x00,0x35,
        0x68,0x42,0x40,0x39,0xe8,0x07,0x00,0x34,0x68,0xb2,0x44,0x39,
        0xa8,0x07,0x00,0x35,0x5f,0x20,0x01,0x71,0x69,0x07,0x00,0x54
    };
    static const uint8_t H2_STOCK_EXT[12] = {
        0x5f,0xf4,0x00,0x71,0x63,0x00,0x00,0x54,0xe1,0x03,0x13,0xaa
    };
    static const uint8_t H2_V2_EXT[12] = {
        0x5f,0xf0,0x00,0x71,0x63,0x00,0x00,0x54,0xe1,0x03,0x13,0xaa
    };
    static const uint8_t LIB_STOCK[16] = {
        0x01,0x04,0x00,0x34,0x0f,0x52,0xa8,0x52,0xe4,0x01,0x27,0x1e,0x0f,0x65,0x8d,0x52
    };
    static const uint8_t LIB_V2[16] = {
        0x01,0x04,0x00,0x34,0x0f,0x4c,0xa8,0x52,0xe4,0x01,0x27,0x1e,0x0f,0x65,0x8d,0x52
    };

    char path[1024];
    uint8_t sf[2048];
    memset(sf, 0xAA, sizeof(sf));
    if (sf_variant == 0) {
        memcpy(sf + 128, H1_STOCK, 36);
        memcpy(sf + 128 + 32 + 236, H2_STOCK_EXT, 12);
    } else if (sf_variant == 1) {
        memcpy(sf + 128, H1_V1, 36);
        memcpy(sf + 128 + 32 + 236, H2_STOCK_EXT, 12);
    } else if (sf_variant == 2) {
        memcpy(sf + 128, H1_V2, 36);
        memcpy(sf + 128 + 32 + 236, H2_V2_EXT, 12);
    } else if (sf_variant == 3) {
        memcpy(sf + 128, H1_STOCK, 36);
        memcpy(sf + 128 + 32 + 240, H2_STOCK_EXT, 12); /* wrong displacement 240 != 236 */
    } else if (sf_variant == 5) {
        memcpy(sf + 128, H1_STOCK, 36);
        memcpy(sf + 128 + 32 + 236, H2_STOCK_EXT, 12);
        memcpy(sf + 900, H1_STOCK, 36);
    }
    snprintf(path, sizeof(path), "%s/in_sf", dir);
    assert(write_file_atomic(path, sf, sizeof(sf), 0644) == 0);

    uint8_t lib[1024];
    memset(lib, 0xBB, sizeof(lib));
    if (lib_variant == 0) {
        memcpy(lib + 256, LIB_STOCK, 16);
    } else if (lib_variant == 1) {
        memcpy(lib + 256, LIB_V2, 16);
    } else if (lib_variant == 3) {
        memcpy(lib + 256, LIB_STOCK, 16);
        memcpy(lib + 512, LIB_STOCK, 16);
    }
    snprintf(path, sizeof(path), "%s/in_libsf", dir);
    assert(write_file_atomic(path, lib, sizeof(lib), 0644) == 0);

    const char *pol = NULL;
    if (pol_variant == 0) {
        pol = "{\n  \"policies\" : {\n    \"enableByDefault\" : false,\n    \"cpuAppPerformance\": {\n      \"enabled\":true\n    }\n  }\n}\n";
    } else if (pol_variant == 1) {
        pol = "{\n  \"policies\" : {\n    \"enableByDefault\" : false,\n    \"refreshRateAdjustment\": {\n      \"enabled\": true\n    },\n    \"cpuAppPerformance\": {\n      \"enabled\":true\n    }\n  }\n}\n";
    } else {
        pol = "{\n  \"policies\" : {\n    \"cpuAppPerformance\": {\n      \"enabled\":true\n    }\n  }\n}\n";
    }
    snprintf(path, sizeof(path), "%s/in_policy.json", dir);
    assert(write_file_atomic(path, (const uint8_t *)pol, strlen(pol), 0644) == 0);
}

static void test_hz_synthetic(const char *base_tmp) {
    char in_dir[512], out_dir[512], out_dir2[512];
    char p_sf[600], p_lib[600], p_pol[600], p_json[600];
    snprintf(in_dir, sizeof(in_dir), "%s/synth_hz_in", base_tmp);
    snprintf(out_dir, sizeof(out_dir), "%s/synth_hz_out", base_tmp);
    snprintf(out_dir2, sizeof(out_dir2), "%s/synth_hz_out2", base_tmp);
    assert(patcher_mkdir_p(in_dir, 0755) == 0);
    assert(patcher_mkdir_p(out_dir, 0755) == 0);
    assert(patcher_mkdir_p(out_dir2, 0755) == 0);

    snprintf(p_sf, sizeof(p_sf), "%s/in_sf", in_dir);
    snprintf(p_lib, sizeof(p_lib), "%s/in_libsf", in_dir);
    snprintf(p_pol, sizeof(p_pol), "%s/in_policy.json", in_dir);
    snprintf(p_json, sizeof(p_json), "%s/hz.json", out_dir);

    /* 1. Stock -> v2 + idempotency */
    rm_tree_files(out_dir);
    write_synth_hz_inputs(in_dir, 0, 0, 0);
    char *argv_ok[] = {
        "hz", "--in-sf", p_sf, "--in-libsf", p_lib,
        "--in-policy", p_pol, "--out-dir", out_dir, "--json-out", p_json
    };
    CHECK(cmd_hz(11, argv_ok) == 0, "synth hz stock patch succeeds");

    uint8_t *jbuf = NULL;
    size_t jlen = 0;
    CHECK(read_entire_file(p_json, &jbuf, &jlen) == 0, "synth hz json written");
    CHECK(jbuf && strstr((const char *)jbuf, "\"status\":\"ok\"") != NULL, "synth hz json status=ok");
    CHECK(jbuf && strstr((const char *)jbuf, "\"already_patched\":false") != NULL, "synth hz first run not already_patched");
    free(jbuf);

    /* Run 2nd time on patched outputs -> idempotent! */
    char p_sf1[600], p_lib1[600], p_pol1[600], p_json2[600];
    snprintf(p_sf1, sizeof(p_sf1), "%s/surfaceflinger", out_dir);
    snprintf(p_lib1, sizeof(p_lib1), "%s/libsurfaceflinger.so", out_dir);
    snprintf(p_pol1, sizeof(p_pol1), "%s/runtime_policy_config.json", out_dir);
    snprintf(p_json2, sizeof(p_json2), "%s/hz2.json", out_dir2);
    rm_tree_files(out_dir2);

    char *argv_idem[] = {
        "hz", "--in-sf", p_sf1, "--in-libsf", p_lib1,
        "--in-policy", p_pol1, "--out-dir", out_dir2, "--json-out", p_json2
    };
    CHECK(cmd_hz(11, argv_idem) == 0, "synth hz 2nd run idempotent succeeds");

    CHECK(read_entire_file(p_json2, &jbuf, &jlen) == 0, "synth hz2 json written");
    CHECK(jbuf && strstr((const char *)jbuf, "\"already_patched\":true") != NULL, "synth hz 2nd run reports already_patched=true");
    free(jbuf);

    char sha1[65], sha2[65];
    char p_sf2[600], p_lib2[600], p_pol2[600];
    snprintf(p_sf2, sizeof(p_sf2), "%s/surfaceflinger", out_dir2);
    snprintf(p_lib2, sizeof(p_lib2), "%s/libsurfaceflinger.so", out_dir2);
    snprintf(p_pol2, sizeof(p_pol2), "%s/runtime_policy_config.json", out_dir2);

    CHECK(sha256_file_hex(p_sf1, sha1) == 0 && sha256_file_hex(p_sf2, sha2) == 0 && strcmp(sha1, sha2) == 0,
          "synth hz surfaceflinger 2nd run byte-identical");
    CHECK(sha256_file_hex(p_lib1, sha1) == 0 && sha256_file_hex(p_lib2, sha2) == 0 && strcmp(sha1, sha2) == 0,
          "synth hz libsurfaceflinger.so 2nd run byte-identical");
    CHECK(sha256_file_hex(p_pol1, sha1) == 0 && sha256_file_hex(p_pol2, sha2) == 0 && strcmp(sha1, sha2) == 0,
          "synth hz policy 2nd run byte-identical");

    /* 2. Upgrade from v1 -> v2 produces identical sf as stock -> v2 */
    char v1_sha[65], stock_v2_sha[65];
    CHECK(sha256_file_hex(p_sf1, stock_v2_sha) == 0, "read stock->v2 sf sha");
    rm_tree_files(out_dir2);
    write_synth_hz_inputs(in_dir, 1, 0, 0);
    char *argv_v1[] = {
        "hz", "--in-sf", p_sf, "--in-libsf", p_lib,
        "--in-policy", p_pol, "--out-dir", out_dir2, "--json-out", p_json2
    };
    CHECK(cmd_hz(11, argv_v1) == 0, "synth hz v1->v2 upgrade succeeds");
    CHECK(sha256_file_hex(p_sf2, v1_sha) == 0 && strcmp(v1_sha, stock_v2_sha) == 0,
          "synth hz v1->v2 produces exact same bytes as stock->v2");

    /* 3. Fail-closed: wrong displacement (240 != 236) -> no partial outputs */
    rm_tree_files(out_dir2);
    write_synth_hz_inputs(in_dir, 3, 0, 0);
    CHECK(cmd_hz(11, argv_v1) != 0, "synth hz bad displacement fails closed");
    CHECK(!file_exists(p_sf2) && !file_exists(p_lib2) && !file_exists(p_pol2),
          "synth hz fail-closed writes zero partial files");
    CHECK(read_entire_file(p_json2, &jbuf, &jlen) == 0 &&
          strstr((const char *)jbuf, "240 != 236") != NULL,
          "synth hz bad displacement reports exact delta in json");
    free(jbuf);

    /* 4. Fail-closed: missing H1, dup H1, missing libsf, dup libsf, missing policy anchor */
    rm_tree_files(out_dir2);
    write_synth_hz_inputs(in_dir, 4, 0, 0);
    CHECK(cmd_hz(11, argv_v1) != 0, "synth hz missing H1 fails closed");

    rm_tree_files(out_dir2);
    write_synth_hz_inputs(in_dir, 5, 0, 0);
    CHECK(cmd_hz(11, argv_v1) != 0, "synth hz duplicate H1 fails closed");

    rm_tree_files(out_dir2);
    write_synth_hz_inputs(in_dir, 0, 2, 0);
    CHECK(cmd_hz(11, argv_v1) != 0, "synth hz missing libsf sig fails closed");

    rm_tree_files(out_dir2);
    write_synth_hz_inputs(in_dir, 0, 3, 0);
    CHECK(cmd_hz(11, argv_v1) != 0, "synth hz duplicate libsf sig fails closed");

    rm_tree_files(out_dir2);
    write_synth_hz_inputs(in_dir, 0, 0, 2);
    CHECK(cmd_hz(11, argv_v1) != 0, "synth hz missing policy anchor fails closed");
}

static void test_dpin_fail_closed_synthetic(const char *base_tmp) {
    char in_dir[512], out_dir[512];
    char p_fw[600], p_sm[600], p_chi[600], p_ovr[600], p_json[600];
    snprintf(in_dir, sizeof(in_dir), "%s/synth_dpin_in", base_tmp);
    snprintf(out_dir, sizeof(out_dir), "%s/synth_dpin_out", base_tmp);
    assert(patcher_mkdir_p(in_dir, 0755) == 0);
    assert(patcher_mkdir_p(out_dir, 0755) == 0);
    rm_tree_files(out_dir);

    snprintf(p_fw, sizeof(p_fw), "%s/fw.bin", in_dir);
    snprintf(p_sm, sizeof(p_sm), "%s/sm.bin", in_dir);
    snprintf(p_chi, sizeof(p_chi), "%s/chi.so", in_dir);
    snprintf(p_ovr, sizeof(p_ovr), "%s/ovr.txt", in_dir);
    snprintf(p_json, sizeof(p_json), "%s/fail.json", out_dir);

    uint8_t dummy[64];
    memset(dummy, 0, sizeof(dummy));
    assert(write_file_atomic(p_fw, dummy, sizeof(dummy), 0644) == 0);
    assert(write_file_atomic(p_sm, dummy, sizeof(dummy), 0644) == 0);
    assert(write_file_atomic(p_chi, dummy, sizeof(dummy), 0644) == 0);
    assert(write_file_atomic(p_ovr, (const uint8_t *)"baseRequestQueueDepth=5\n", 24, 0644) == 0);

    char *argv_bad[] = {
        "dpin", "--preset", "C",
        "--in-fw", p_fw, "--in-sm", p_sm, "--in-chi", p_chi, "--in-ovr", p_ovr,
        "--out-dir", out_dir, "--json-out", p_json
    };
    CHECK(cmd_dpin(15, argv_bad) != 0, "synth dpin bad fw size fails closed");

    char out_fw[600];
    snprintf(out_fw, sizeof(out_fw), "%s/lt7911_fw.bin", out_dir);
    CHECK(!file_exists(out_fw), "synth dpin fail-closed writes no output files");

    uint8_t *jbuf = NULL;
    size_t jlen = 0;
    CHECK(read_entire_file(p_json, &jbuf, &jlen) == 0 &&
          strstr((const char *)jbuf, "\"status\":\"failed\"") != NULL,
          "synth dpin fail-closed writes failed json");
    free(jbuf);
}

static size_t build_synth_chi_override_elf(uint8_t *buf, size_t cap,
                                           bool with_anchor, int num_seqs) {
    assert(cap >= 4096u);
    memset(buf, 0, 4096u);
    /* Minimal 64-bit LE ELF header + 1 PT_LOAD PF_X segment covering [0..4096) */
    buf[0] = 0x7Fu; buf[1] = 'E'; buf[2] = 'L'; buf[3] = 'F';
    buf[4] = 2u; buf[5] = 1u; buf[6] = 1u;
    patcher_wr16le(buf + 16u, 3u);   /* ET_DYN */
    patcher_wr16le(buf + 18u, 183u); /* EM_AARCH64 */
    patcher_wr32le(buf + 20u, 1u);
    patcher_wr64le(buf + 32u, 64u);  /* e_phoff */
    patcher_wr16le(buf + 52u, 64u);  /* e_ehsize */
    patcher_wr16le(buf + 54u, 56u);  /* e_phentsize */
    patcher_wr16le(buf + 56u, 1u);   /* e_phnum */

    /* Program header 0 at offset 64 */
    patcher_wr32le(buf + 64u + 0u, 1u);    /* PT_LOAD */
    patcher_wr32le(buf + 64u + 4u, 5u);    /* PF_R | PF_X */
    patcher_wr64le(buf + 64u + 8u, 0u);    /* p_offset */
    patcher_wr64le(buf + 64u + 32u, 4096u);/* p_filesz */
    patcher_wr64le(buf + 64u + 40u, 4096u);/* p_memsz */

    /* Exact Dec 14 OTA ARM64 instruction sequence (10 insns, 40 bytes) */
    static const uint32_t SEQ[10] = {
        0x6B10041Fu, /* 0x1b0118: cmp  w0, w16, lsl #1 */
        0x1A9F17E1u, /* 0x1b011c: cset w1, eq */
        0x6B10001Fu, /* 0x1b0120: cmp  w0, w16 */
        0x1A9F17E2u, /* 0x1b0124: cset w2, eq */
        0x2A010129u, /* 0x1b0128: orr  w9, w9, w1 */
        0x2A02014Au, /* 0x1b012c: orr  w10, w10, w2 */
        0x17FFFFF1u, /* 0x1b0130: b    loop */
        0x7100053Fu, /* 0x1b0134: cmp  w9, #1 */
        0x54FFF9A1u, /* 0x1b0138: b.ne skip (-51 insns) */
        0x35FFF98Au  /* 0x1b013c: cbnz w10, skip (-52 insns -> SAME target!) */
    };
    for (int s = 0; s < num_seqs; s++) {
        size_t base = 0x200u + (size_t)s * 0x100u;
        for (size_t k = 0; k < 10u; k++) {
            patcher_wr32le(buf + base + k * 4u, SEQ[k]);
        }
    }
    if (with_anchor) {
        const char *msg = "Configuring CbYCrY_422_I stream %p %ux%u as RAW8 %ux%u";
        memcpy(buf + 0x800u, msg, strlen(msg) + 1u);
    }
    return 4096u;
}

static void test_chi_override_synthetic(void) {
    uint8_t elf[4096];
    uint8_t *out = NULL, *out2 = NULL;
    size_t out_len = 0, out2_len = 0;
    uint64_t off = 0, off2 = 0;
    int skipped = 0, already = 0;
    char err[256];

    /* 1. Stock Dec 14 OTA pattern -> patches cbnz to NOP (0xD503201F) */
    size_t n = build_synth_chi_override_elf(elf, sizeof(elf), true, 1);
    CHECK(dpin_patch_chi_override_buf(elf, n, &out, &out_len, &off, &skipped, &already, err, sizeof(err)) == 0,
          "synth chi.override.so stock patch succeeds");
    CHECK(skipped == 0 && already == 0 && out != NULL && out_len == n,
          "synth chi.override.so reports patched (not skipped/already)");
    CHECK(off == 0x200u + 9u * 4u, "synth chi.override.so exact cbnz offset");
    CHECK(out && patcher_rd32le(out + off) == 0xD503201Fu, "synth chi.override.so patched cbnz -> NOP");

    /* 2. Idempotent re-run */
    CHECK(dpin_patch_chi_override_buf(out, out_len, &out2, &out2_len, &off2, &skipped, &already, err, sizeof(err)) == 0,
          "synth chi.override.so 2nd run idempotent succeeds");
    CHECK(skipped == 0 && already == 1 && off2 == off && out2_len == out_len &&
          memcmp(out, out2, out_len) == 0,
          "synth chi.override.so 2nd run byte-identical");
    free(out);
    free(out2);

    /* 3. Pre-Dec-14 OTA without anchor string -> skips cleanly */
    n = build_synth_chi_override_elf(elf, sizeof(elf), false, 0);
    CHECK(dpin_patch_chi_override_buf(elf, n, &out, &out_len, &off, &skipped, &already, err, sizeof(err)) == 0,
          "synth chi.override.so without anchor skips cleanly");
    CHECK(skipped == 1 && out == NULL, "synth chi.override.so skipped=1 and out=NULL");

    /* 4. Fail-closed: anchor present, 0 matches */
    n = build_synth_chi_override_elf(elf, sizeof(elf), true, 0);
    CHECK(dpin_patch_chi_override_buf(elf, n, &out, &out_len, &off, &skipped, &already, err, sizeof(err)) != 0,
          "synth chi.override.so anchor with 0 matches fails closed");

    /* 5. Fail-closed: anchor present, 2 duplicate matches */
    n = build_synth_chi_override_elf(elf, sizeof(elf), true, 2);
    CHECK(dpin_patch_chi_override_buf(elf, n, &out, &out_len, &off, &skipped, &already, err, sizeof(err)) != 0,
          "synth chi.override.so anchor with 2 matches fails closed");
}

static size_t wr_uleb(uint8_t *dst, uint32_t v) {
    size_t n = 0;
    do {
        uint8_t b = (uint8_t)(v & 0x7Fu);
        v >>= 7;
        if (v) b |= 0x80u;
        dst[n++] = b;
    } while (v);
    return n;
}

static size_t build_synth_xr_ext_jar(uint8_t *jar, size_t cap, bool valid_anchor) {
    /* Minimal valid STORED ZIP wrapping a minimal valid DEX with all 5 symbols */
    static const char *const STRS[] = {
        "F",
        "I",
        "Landroid/app/Activity;",
        "Landroid/content/Context;",
        "Landroid/extensions/xr/XrExtensions;",
        "Landroid/extensions/xr/function/Consumer;",
        "Ljava/lang/Object;",
        "Ljava/lang/String;",
        "Ljava/util/Objects;",
        "Ljava/util/concurrent/Executor;",
        "V",
        "[Ljava/lang/Object;",
        "getPackageName",
        "hash",
        "requireNonNull",
        "setPreferredAspectRatio"
    };
    const uint32_t nstr = (uint32_t)(sizeof(STRS) / sizeof(STRS[0]));
    /* type_ids map 1:1 to STRS[0..11] */
    const uint32_t ntype = 12u;

    uint8_t dex[4096];
    memset(dex, 0, sizeof(dex));
    memcpy(dex, "dex\n035\0", 8u);
    patcher_wr32le(dex + 36u, 112u);        /* header_size */
    patcher_wr32le(dex + 40u, 0x12345678u); /* endian_tag */

    uint32_t str_ids_off   = 112u;
    uint32_t type_ids_off  = str_ids_off + nstr * 4u;
    uint32_t proto_ids_off = type_ids_off + ntype * 4u;
    uint32_t meth_ids_off  = proto_ids_off + 4u * 12u;
    uint32_t cls_defs_off  = meth_ids_off + 4u * 8u;
    uint32_t data_pos      = (cls_defs_off + 32u + 3u) & ~3u;

    /* Strings */
    for (uint32_t i = 0; i < nstr; i++) {
        patcher_wr32le(dex + str_ids_off + i * 4u, data_pos);
        size_t slen = strlen(STRS[i]);
        data_pos += (uint32_t)wr_uleb(dex + data_pos, (uint32_t)slen);
        memcpy(dex + data_pos, STRS[i], slen + 1u);
        data_pos += (uint32_t)(slen + 1u);
    }
    /* Types */
    for (uint32_t i = 0; i < ntype; i++) {
        patcher_wr32le(dex + type_ids_off + i * 4u, i);
    }
    data_pos = (data_pos + 3u) & ~3u;

    /* Type lists for protos */
    /* proto 0: (Ljava/lang/Object;)Ljava/lang/Object; */
    uint32_t tl0 = data_pos;
    patcher_wr32le(dex + data_pos, 1u); data_pos += 4u;
    patcher_wr16le(dex + data_pos, 6u); data_pos += 2u; /* Object */
    data_pos = (data_pos + 3u) & ~3u;

    /* proto 1: ()Ljava/lang/String; -> no params */
    /* proto 2: ([Ljava/lang/Object;)I */
    uint32_t tl2 = data_pos;
    patcher_wr32le(dex + data_pos, 1u); data_pos += 4u;
    patcher_wr16le(dex + data_pos, 11u); data_pos += 2u; /* [Object */
    data_pos = (data_pos + 3u) & ~3u;

    /* proto 3: (Activity, F, Executor, Consumer)V */
    uint32_t tl3 = data_pos;
    patcher_wr32le(dex + data_pos, 4u); data_pos += 4u;
    patcher_wr16le(dex + data_pos, 2u); data_pos += 2u; /* Activity */
    patcher_wr16le(dex + data_pos, 0u); data_pos += 2u; /* F */
    patcher_wr16le(dex + data_pos, 9u); data_pos += 2u; /* Executor */
    patcher_wr16le(dex + data_pos, 5u); data_pos += 2u; /* Consumer */
    data_pos = (data_pos + 3u) & ~3u;

    /* Protos (shorty_idx unused by lookup, set to 0) */
    patcher_wr32le(dex + proto_ids_off + 0u * 12u + 4u, 6u); patcher_wr32le(dex + proto_ids_off + 0u * 12u + 8u, tl0);
    patcher_wr32le(dex + proto_ids_off + 1u * 12u + 4u, 7u); patcher_wr32le(dex + proto_ids_off + 1u * 12u + 8u, 0u);
    patcher_wr32le(dex + proto_ids_off + 2u * 12u + 4u, 1u); patcher_wr32le(dex + proto_ids_off + 2u * 12u + 8u, tl2);
    patcher_wr32le(dex + proto_ids_off + 3u * 12u + 4u, 10u); patcher_wr32le(dex + proto_ids_off + 3u * 12u + 8u, tl3);

    /* Methods:
     * 0: Objects.requireNonNull(Object)Object (cls=8, proto=0, name=14)
     * 1: Context.getPackageName()String       (cls=3, proto=1, name=12)
     * 2: Objects.hash([Object)I               (cls=8, proto=2, name=13)
     * 3: XrExtensions.setPreferredAspectRatio (cls=4, proto=3, name=15)
     */
    patcher_wr16le(dex + meth_ids_off + 0u * 8u + 0u, 8u); patcher_wr16le(dex + meth_ids_off + 0u * 8u + 2u, 0u); patcher_wr32le(dex + meth_ids_off + 0u * 8u + 4u, 14u);
    patcher_wr16le(dex + meth_ids_off + 1u * 8u + 0u, 3u); patcher_wr16le(dex + meth_ids_off + 1u * 8u + 2u, 1u); patcher_wr32le(dex + meth_ids_off + 1u * 8u + 4u, 12u);
    patcher_wr16le(dex + meth_ids_off + 2u * 8u + 0u, 8u); patcher_wr16le(dex + meth_ids_off + 2u * 8u + 2u, 2u); patcher_wr32le(dex + meth_ids_off + 2u * 8u + 4u, 13u);
    patcher_wr16le(dex + meth_ids_off + 3u * 8u + 0u, 4u); patcher_wr16le(dex + meth_ids_off + 3u * 8u + 2u, 3u); patcher_wr32le(dex + meth_ids_off + 3u * 8u + 4u, 15u);

    /* code_item for setPreferredAspectRatio: 8 regs, 5 ins, 0 tries, 32 insns */
    uint32_t code_off = data_pos;
    patcher_wr16le(dex + code_off + 0u, 8u);  /* registers_size */
    patcher_wr16le(dex + code_off + 2u, 5u);  /* ins_size */
    patcher_wr16le(dex + code_off + 4u, 5u);  /* outs_size */
    patcher_wr16le(dex + code_off + 6u, 0u);  /* tries_size */
    patcher_wr32le(dex + code_off + 12u, 32u);/* insns_size */
    /* 00..11: 18 NOPs simulating debugLogApi; 12..14: invoke-static {v4}, requireNonNull */
    if (valid_anchor) {
        patcher_wr16le(dex + code_off + 16u + 18u * 2u, 0x1071u);
        patcher_wr16le(dex + code_off + 16u + 19u * 2u, 0u); /* meth 0 */
        patcher_wr16le(dex + code_off + 16u + 20u * 2u, 4u); /* v4 */
    }
    patcher_wr16le(dex + code_off + 16u + 31u * 2u, 0x000Eu); /* return-void */
    data_pos = code_off + 16u + 32u * 2u;

    /* class_data_item */
    uint32_t cdata_off = data_pos;
    data_pos += (uint32_t)wr_uleb(dex + data_pos, 0u); /* static_fields */
    data_pos += (uint32_t)wr_uleb(dex + data_pos, 0u); /* instance_fields */
    data_pos += (uint32_t)wr_uleb(dex + data_pos, 0u); /* direct_methods */
    data_pos += (uint32_t)wr_uleb(dex + data_pos, 1u); /* virtual_methods */
    data_pos += (uint32_t)wr_uleb(dex + data_pos, 3u); /* method_idx_diff = 3 */
    data_pos += (uint32_t)wr_uleb(dex + data_pos, 1u); /* ACC_PUBLIC */
    data_pos += (uint32_t)wr_uleb(dex + data_pos, code_off);
    data_pos = (data_pos + 3u) & ~3u;

    /* class_def 0: XrExtensions (type=4) */
    patcher_wr32le(dex + cls_defs_off + 0u, 4u);
    patcher_wr32le(dex + cls_defs_off + 24u, cdata_off);

    uint32_t dex_sz = data_pos;
    patcher_wr32le(dex + 32u, dex_sz);
    patcher_wr32le(dex + 56u, nstr);  patcher_wr32le(dex + 60u, str_ids_off);
    patcher_wr32le(dex + 64u, ntype); patcher_wr32le(dex + 68u, type_ids_off);
    patcher_wr32le(dex + 72u, 4u);    patcher_wr32le(dex + 76u, proto_ids_off);
    patcher_wr32le(dex + 88u, 4u);    patcher_wr32le(dex + 92u, meth_ids_off);
    patcher_wr32le(dex + 96u, 1u);    patcher_wr32le(dex + 100u, cls_defs_off);

    /* Wrap dex into a minimal STORED ZIP */
    const char *fname = "classes.dex";
    uint16_t fnlen = 11u;
    size_t pos = 0;
    assert(cap >= 30u + fnlen + dex_sz + 46u + fnlen + 22u);

    /* Local File Header */
    patcher_wr32le(jar + pos + 0u, 0x04034B50u);
    patcher_wr16le(jar + pos + 4u, 20u);
    patcher_wr16le(jar + pos + 8u, 0u); /* STORED */
    patcher_wr32le(jar + pos + 18u, dex_sz);
    patcher_wr32le(jar + pos + 22u, dex_sz);
    patcher_wr16le(jar + pos + 26u, fnlen);
    memcpy(jar + pos + 30u, fname, fnlen);
    pos += 30u + fnlen;
    memcpy(jar + pos, dex, dex_sz);
    pos += dex_sz;

    /* Central Directory */
    uint32_t cd_off = (uint32_t)pos;
    patcher_wr32le(jar + pos + 0u, 0x02014B50u);
    patcher_wr16le(jar + pos + 4u, 20u);
    patcher_wr16le(jar + pos + 6u, 20u);
    patcher_wr16le(jar + pos + 10u, 0u); /* STORED */
    patcher_wr32le(jar + pos + 20u, dex_sz);
    patcher_wr32le(jar + pos + 24u, dex_sz);
    patcher_wr16le(jar + pos + 28u, fnlen);
    patcher_wr32le(jar + pos + 42u, 0u); /* lfh_off */
    memcpy(jar + pos + 46u, fname, fnlen);
    pos += 46u + fnlen;
    uint32_t cd_sz = (uint32_t)(pos - cd_off);

    /* EOCD */
    patcher_wr32le(jar + pos + 0u, 0x06054B50u);
    patcher_wr16le(jar + pos + 8u, 1u);
    patcher_wr16le(jar + pos + 10u, 1u);
    patcher_wr32le(jar + pos + 12u, cd_sz);
    patcher_wr32le(jar + pos + 16u, cd_off);
    pos += 22u;
    return pos;
}

static void test_xr_extensions_jar_synthetic(void) {
    uint8_t jar[8192];
    uint8_t *out = NULL, *out2 = NULL;
    size_t out_len = 0, out2_len = 0;
    uint32_t coff = 0, coff2 = 0;
    int already = 0;
    char err[256];

    /* 1. Valid synthetic JAR -> patches in-place */
    size_t n = build_synth_xr_ext_jar(jar, sizeof(jar), true);
    CHECK(dpin_patch_xr_extensions_jar_buf(jar, n, &out, &out_len, &coff, &already, err, sizeof(err)) == 0,
          "synth xr_ext.jar stock patch succeeds");
    CHECK(already == 0 && out != NULL && out_len == n && coff > 0u,
          "synth xr_ext.jar preserves size and returns code_off");

    /* Verify exact emitted opcodes inside patched DEX */
    const uint8_t *pdex = out + 30u + 11u;
    const uint8_t *pins = pdex + coff + 16u;
    CHECK(patcher_rd16le(pins + 0u * 2u) == 0x1071u && patcher_rd16le(pins + 2u * 2u) == 4u,
          "synth xr_ext.jar emits requireNonNull(v4) at 00");
    CHECK(patcher_rd16le(pins + 3u * 2u) == 0x106Eu && patcher_rd16le(pins + 5u * 2u) == 4u,
          "synth xr_ext.jar emits getPackageName(v4) at 03");
    CHECK(patcher_rd16le(pins + 15u * 2u) == 0x0114u &&
          patcher_rd16le(pins + 16u * 2u) == 0x1340u &&
          patcher_rd16le(pins + 17u * 2u) == 0x1912u,
          "synth xr_ext.jar emits WIREDMIRROR_OBJECTS_HASH 0x19121340 at 0f");
    CHECK(patcher_rd16le(pins + 18u * 2u) == 0x1033u && patcher_rd16le(pins + 19u * 2u) == 3u,
          "synth xr_ext.jar emits if-ne v0, v1, +3 at 12");
    CHECK(patcher_rd16le(pins + 20u * 2u) == 0x0512u,
          "synth xr_ext.jar emits const/4 v5, #0 (0.0f -> CLEARED) at 14");

    /* Verify LFH and CD CRC-32 match and are non-zero */
    uint32_t lfh_crc = patcher_rd32le(out + 14u);
    uint32_t cd_off = patcher_rd32le(out + out_len - 6u);
    uint32_t cd_crc = patcher_rd32le(out + cd_off + 16u);
    CHECK(lfh_crc != 0u && lfh_crc == cd_crc, "synth xr_ext.jar LFH and CD CRC-32 updated identically");

    /* 2. Idempotent 2nd run */
    CHECK(dpin_patch_xr_extensions_jar_buf(out, out_len, &out2, &out2_len, &coff2, &already, err, sizeof(err)) == 0,
          "synth xr_ext.jar 2nd run idempotent succeeds");
    CHECK(already == 1 && coff2 == coff && out2_len == out_len &&
          memcmp(out, out2, out_len) == 0,
          "synth xr_ext.jar 2nd run byte-identical");
    free(out);
    free(out2);

    /* 3. Missing requireNonNull anchor -> fails closed */
    n = build_synth_xr_ext_jar(jar, sizeof(jar), false);
    CHECK(dpin_patch_xr_extensions_jar_buf(jar, n, &out, &out_len, &coff, &already, err, sizeof(err)) != 0,
          "synth xr_ext.jar missing anchor fails closed");
}

static void test_real_ota(const char *ota_dir, const char *ref_dir, const char *base_tmp) {
    char in_fw[1024], in_sm[1024], in_chi[1024], in_ovr[1024];
    char in_sf[1024], in_libsf[1024], in_pol[1024];
    snprintf(in_fw, sizeof(in_fw), "%s/vendor__firmware__lt7911_fw.bin", ota_dir);
    snprintf(in_sm, sizeof(in_sm), "%s/vendor__lib64__camera__com.qti.sensormodule.longxunlt7911uxc.bin", ota_dir);
    snprintf(in_chi, sizeof(in_chi), "%s/vendor__lib64__com.qti.chiusecaseselector.so", ota_dir);
    snprintf(in_ovr, sizeof(in_ovr), "%s/vendor__etc__camera__camxoverridesettings.txt", ota_dir);
    snprintf(in_sf, sizeof(in_sf), "%s/system__system__bin__surfaceflinger", ota_dir);
    snprintf(in_libsf, sizeof(in_libsf), "%s/system__system__lib64__libsurfaceflinger.so", ota_dir);
    snprintf(in_pol, sizeof(in_pol), "%s/product__etc__xr__runtime_policy_config.json", ota_dir);

    /* ---- DP-In Preset C on Dec 14 OTA ---- */
    char dpin_out[512], dpin_json[600];
    snprintf(dpin_out, sizeof(dpin_out), "%s/ota_dpin_out", base_tmp);
    snprintf(dpin_json, sizeof(dpin_json), "%s/dpin.json", dpin_out);
    assert(patcher_mkdir_p(dpin_out, 0755) == 0);
    rm_tree_files(dpin_out);

    char *argv_dpin[] = {
        "dpin", "--preset", "C",
        "--in-fw", in_fw, "--in-sm", in_sm, "--in-chi", in_chi, "--in-ovr", in_ovr,
        "--out-dir", dpin_out, "--json-out", dpin_json
    };
    double t0 = now_ms();
    int rc = cmd_dpin(15, argv_dpin);
    double dt_dpin = now_ms() - t0;
    fprintf(stderr, "[TIMING] cmd_dpin(Preset C) on Dec OTA: %.2f ms\n", dt_dpin);
    CHECK(rc == 0, "OTA cmd_dpin Preset C succeeds");

    char out_fw[600], out_sm[600], out_chi[600], out_ovr[600];
    snprintf(out_fw, sizeof(out_fw), "%s/lt7911_fw.bin", dpin_out);
    snprintf(out_sm, sizeof(out_sm), "%s/com.qti.sensormodule.longxunlt7911uxc.bin", dpin_out);
    snprintf(out_chi, sizeof(out_chi), "%s/com.qti.chiusecaseselector.so", dpin_out);
    snprintf(out_ovr, sizeof(out_ovr), "%s/camxoverridesettings.txt", dpin_out);

    char sha_fw[65], sha_sm[65], sha_chi[65], sha_ovr[65];
    CHECK(sha256_file_hex(out_fw, sha_fw) == 0, "hash out_fw");
    CHECK(sha256_file_hex(out_sm, sha_sm) == 0, "hash out_sm");
    CHECK(sha256_file_hex(out_chi, sha_chi) == 0, "hash out_chi");
    CHECK(sha256_file_hex(out_ovr, sha_ovr) == 0, "hash out_ovr");

    fprintf(stderr, "[SHA256] FW : %s\n", sha_fw);
    fprintf(stderr, "[SHA256] SM : %s\n", sha_sm);
    fprintf(stderr, "[SHA256] CHI: %s\n", sha_chi);
    fprintf(stderr, "[SHA256] OVR: %s\n", sha_ovr);

    /* Verify camxoverridesettings.txt preserves baseRequestQueueDepth=5 and sets maxRAWSizes=8 */
    uint8_t *ovr_buf = NULL;
    size_t ovr_len = 0;
    CHECK(read_entire_file(out_ovr, &ovr_buf, &ovr_len) == 0, "read out_ovr");
    CHECK(ovr_buf && strstr((const char *)ovr_buf, "maxRAWSizes=8") != NULL, "ovr sets maxRAWSizes=8");
    CHECK(ovr_buf && strstr((const char *)ovr_buf, "baseRequestQueueDepth=5") != NULL,
          "ovr preserves Dec OTA baseRequestQueueDepth=5");
    free(ovr_buf);

    /* Compare byte-for-byte SHA-256 against Python reference build_dpin_ultrawide.py --preset C */
    if (ref_dir && *ref_dir) {
        char ref_fw[1024], ref_sm[1024], ref_chi[1024], ref_ovr[1024];
        char rsha_fw[65], rsha_sm[65], rsha_chi[65], rsha_ovr[65];
        snprintf(ref_fw, sizeof(ref_fw), "%s/lt7911_fw_ultrawide.bin", ref_dir);
        snprintf(ref_sm, sizeof(ref_sm), "%s/com.qti.sensormodule.longxunlt7911uxc_ultrawide.bin", ref_dir);
        snprintf(ref_chi, sizeof(ref_chi), "%s/com.qti.chiusecaseselector_uw.so", ref_dir);
        snprintf(ref_ovr, sizeof(ref_ovr), "%s/camxoverridesettings_uw.txt", ref_dir);

        CHECK(sha256_file_hex(ref_fw, rsha_fw) == 0 && strcmp(sha_fw, rsha_fw) == 0,
              "PARITY: lt7911_fw.bin SHA-256 matches build_dpin_ultrawide.py --preset C");
        CHECK(sha256_file_hex(ref_sm, rsha_sm) == 0 && strcmp(sha_sm, rsha_sm) == 0,
              "PARITY: sensormodule.bin SHA-256 matches build_dpin_ultrawide.py --preset C");
        CHECK(sha256_file_hex(ref_chi, rsha_chi) == 0 && strcmp(sha_chi, rsha_chi) == 0,
              "PARITY: chiusecaseselector.so SHA-256 matches build_dpin_ultrawide.py --preset C");
        CHECK(sha256_file_hex(ref_ovr, rsha_ovr) == 0 && strcmp(sha_ovr, rsha_ovr) == 0,
              "PARITY: camxoverridesettings.txt SHA-256 matches build_dpin_ultrawide.py --preset C");
    }

    /* Double-patch refusal test on already-patched DP-In files */
    char dpin_out2[512], dpin_fail[600];
    snprintf(dpin_out2, sizeof(dpin_out2), "%s/ota_dpin_out2", base_tmp);
    snprintf(dpin_fail, sizeof(dpin_fail), "%s/fail.json", dpin_out2);
    assert(patcher_mkdir_p(dpin_out2, 0755) == 0);
    rm_tree_files(dpin_out2);
    char *argv_double[] = {
        "dpin", "--preset", "C",
        "--in-fw", out_fw, "--in-sm", out_sm, "--in-chi", out_chi, "--in-ovr", out_ovr,
        "--out-dir", dpin_out2, "--json-out", dpin_fail
    };
    CHECK(cmd_dpin(15, argv_double) != 0, "OTA cmd_dpin refuses double-patching already-patched firmware");

    /* ---- 60/72/90Hz on Dec 14 OTA ---- */
    char hz_out[512], hz_out2[512], hz_json[600], hz_json2[600];
    snprintf(hz_out, sizeof(hz_out), "%s/ota_hz_out", base_tmp);
    snprintf(hz_out2, sizeof(hz_out2), "%s/ota_hz_out2", base_tmp);
    snprintf(hz_json, sizeof(hz_json), "%s/hz.json", hz_out);
    snprintf(hz_json2, sizeof(hz_json2), "%s/hz2.json", hz_out2);
    assert(patcher_mkdir_p(hz_out, 0755) == 0);
    assert(patcher_mkdir_p(hz_out2, 0755) == 0);
    rm_tree_files(hz_out);
    rm_tree_files(hz_out2);

    char *argv_hz[] = {
        "hz", "--in-sf", in_sf, "--in-libsf", in_libsf,
        "--in-policy", in_pol, "--out-dir", hz_out, "--json-out", hz_json
    };
    t0 = now_ms();
    rc = cmd_hz(11, argv_hz);
    double dt_hz = now_ms() - t0;
    fprintf(stderr, "[TIMING] cmd_hz on Dec OTA: %.2f ms\n", dt_hz);
    CHECK(rc == 0, "OTA cmd_hz succeeds on Dec OTA binaries");

    uint8_t *jbuf = NULL;
    size_t jlen = 0;
    CHECK(read_entire_file(hz_json, &jbuf, &jlen) == 0, "OTA hz json read");
    CHECK(jbuf && strstr((const char *)jbuf, "\"status\":\"ok\"") != NULL, "OTA hz status=ok");
    CHECK(jbuf && strstr((const char *)jbuf, "\"already_patched\":false") != NULL, "OTA hz 1st run already_patched=false");
    CHECK(jbuf && strstr((const char *)jbuf, "\"off1\":3649284") != NULL, "OTA hz sf off1==3649284");
    CHECK(jbuf && strstr((const char *)jbuf, "\"off2\":3649552") != NULL, "OTA hz sf off2==3649552");
    CHECK(jbuf && strstr((const char *)jbuf, "\"off\":3330456") != NULL, "OTA hz libsf off==3330456");
    free(jbuf);

    /* Idempotency on Dec OTA: run cmd_hz again on patched outputs */
    char hz_sf1[600], hz_lib1[600], hz_pol1[600];
    char hz_sf2[600], hz_lib2[600], hz_pol2[600];
    snprintf(hz_sf1, sizeof(hz_sf1), "%s/surfaceflinger", hz_out);
    snprintf(hz_lib1, sizeof(hz_lib1), "%s/libsurfaceflinger.so", hz_out);
    snprintf(hz_pol1, sizeof(hz_pol1), "%s/runtime_policy_config.json", hz_out);
    snprintf(hz_sf2, sizeof(hz_sf2), "%s/surfaceflinger", hz_out2);
    snprintf(hz_lib2, sizeof(hz_lib2), "%s/libsurfaceflinger.so", hz_out2);
    snprintf(hz_pol2, sizeof(hz_pol2), "%s/runtime_policy_config.json", hz_out2);

    char *argv_hz2[] = {
        "hz", "--in-sf", hz_sf1, "--in-libsf", hz_lib1,
        "--in-policy", hz_pol1, "--out-dir", hz_out2, "--json-out", hz_json2
    };
    CHECK(cmd_hz(11, argv_hz2) == 0, "OTA cmd_hz 2nd run idempotent succeeds");

    CHECK(read_entire_file(hz_json2, &jbuf, &jlen) == 0, "OTA hz2 json read");
    CHECK(jbuf && strstr((const char *)jbuf, "\"already_patched\":true") != NULL,
          "OTA hz 2nd run reports already_patched=true");
    free(jbuf);

    char h1[65], h2[65];
    CHECK(sha256_file_hex(hz_sf1, h1) == 0 && sha256_file_hex(hz_sf2, h2) == 0 && strcmp(h1, h2) == 0,
          "OTA hz surfaceflinger 2nd run byte-identical");
    CHECK(sha256_file_hex(hz_lib1, h1) == 0 && sha256_file_hex(hz_lib2, h2) == 0 && strcmp(h1, h2) == 0,
          "OTA hz libsurfaceflinger.so 2nd run byte-identical");
    CHECK(sha256_file_hex(hz_pol1, h1) == 0 && sha256_file_hex(hz_pol2, h2) == 0 && strcmp(h1, h2) == 0,
          "OTA hz runtime_policy_config.json 2nd run byte-identical");
}

int main(int argc, char **argv) {
    const char *ota_dir = getenv("AURAHACKS_OTA_DIR");
    const char *ref_dir = getenv("AURAHACKS_DPIN_REF_DIR");
    const char *tmp_dir = "/tmp/aurahacks_test_dpin_hz";

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--ota-dir") == 0 && i + 1 < argc) {
            ota_dir = argv[++i];
        } else if (strcmp(argv[i], "--ref-dir") == 0 && i + 1 < argc) {
            ref_dir = argv[++i];
        } else if (strcmp(argv[i], "--tmp-dir") == 0 && i + 1 < argc) {
            tmp_dir = argv[++i];
        }
    }

    assert(patcher_mkdir_p(tmp_dir, 0755) == 0);

    test_hz_synthetic(tmp_dir);
    test_dpin_fail_closed_synthetic(tmp_dir);
    test_chi_override_synthetic();
    test_xr_extensions_jar_synthetic();

    if (ota_dir && *ota_dir) {
        test_real_ota(ota_dir, ref_dir, tmp_dir);
    } else {
        fprintf(stderr, "[INFO] Skipping real OTA parity test (pass --ota-dir <dir> [--ref-dir <dir>])\n");
    }

    fprintf(stderr, "\n=== test_dpin_hz summary: %d passed, %d failed ===\n", g_pass, g_fail);
    return g_fail == 0 ? 0 : 1;
}
