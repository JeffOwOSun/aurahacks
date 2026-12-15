#define _POSIX_C_SOURCE 200809L
#include "patcher.h"

#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

/* Captures stdout of a cmd_* invocation into an allocated NUL-terminated string. */
static int run_capture(int (*fn)(int, char **), int argc, char **argv, char **out_str) {
    char tmp_path[256];
    snprintf(tmp_path, sizeof(tmp_path), "/tmp/test_ota_cap_%ld.txt", (long)getpid());
    int saved_fd = dup(STDOUT_FILENO);
    assert(saved_fd >= 0);

    int cap_fd = open(tmp_path, O_RDWR | O_CREAT | O_TRUNC, 0600);
    assert(cap_fd >= 0);
    fflush(stdout);
    assert(dup2(cap_fd, STDOUT_FILENO) >= 0);
    close(cap_fd);

    int rc = fn(argc, argv);
    fflush(stdout);

    assert(dup2(saved_fd, STDOUT_FILENO) >= 0);
    close(saved_fd);

    uint8_t *buf = NULL;
    size_t len = 0;
    assert(read_entire_file(tmp_path, &buf, &len) == 0);
    unlink(tmp_path);
    *out_str = (char *)buf;
    return rc;
}

static uint32_t encode_os_version(unsigned major, unsigned minor, unsigned patch,
                                  unsigned year, unsigned month) {
    uint32_t ver = ((major & 0x7fu) << 14) | ((minor & 0x7fu) << 7) | (patch & 0x7fu);
    uint32_t pl = (((year - 2000u) & 0x7fu) << 4) | (month & 0x0fu);
    return (ver << 11) | pl;
}

static size_t align4k(size_t n) {
    return (n + 4095u) & ~(size_t)4095u;
}

static void make_synth_boot_v4(const char *path,
                               uint32_t header_version,
                               uint32_t os_ver,
                               const char *cmdline,
                               const char *kernel_text,
                               size_t kernel_extra_pad,
                               const char *ramdisk_text,
                               uint32_t sig_size,
                               int append_stale_avb) {
    size_t ktext_len = strlen(kernel_text) + 1u;
    size_t ksize = ktext_len + kernel_extra_pad;
    size_t rsize = ramdisk_text ? strlen(ramdisk_text) : 0u;

    size_t kaligned = align4k(ksize);
    size_t raligned = align4k(rsize);
    size_t saligned = align4k(sig_size);
    size_t avb_extra = append_stale_avb ? 8192u : 0u;
    size_t total = 4096u + kaligned + raligned + saligned + avb_extra;

    uint8_t *img = (uint8_t *)calloc(1u, total);
    assert(img != NULL);

    memcpy(img, "ANDROID!", 8u);
    patcher_wr32le(img + 8, (uint32_t)ksize);
    patcher_wr32le(img + 12, (uint32_t)rsize);
    patcher_wr32le(img + 16, os_ver);
    patcher_wr32le(img + 20, 1584u);
    patcher_wr32le(img + 40, header_version);
    if (cmdline) {
        strncpy((char *)(img + 44), cmdline, 1535u);
    }
    patcher_wr32le(img + 1580, sig_size);

    /* Fake ARM64 Image header + embedded kernel strings */
    img[4096] = 'M';
    img[4097] = 'Z';
    memcpy(img + 4096 + 64, kernel_text, ktext_len);

    if (rsize > 0) {
        memcpy(img + 4096u + kaligned, ramdisk_text, rsize);
    }
    if (sig_size > 0) {
        memset(img + 4096u + kaligned + raligned, 0x5Au, sig_size);
    }
    if (append_stale_avb) {
        size_t avb_off = 4096u + kaligned + raligned + saligned;
        memcpy(img + avb_off, "AVB0", 4u);
        memcpy(img + total - 64u, "AVBf", 4u);
    }

    assert(write_file_atomic(path, img, total, 0644) == 0);
    free(img);
}

static void wr32be(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)((v >> 24) & 0xffu);
    p[1] = (uint8_t)((v >> 16) & 0xffu);
    p[2] = (uint8_t)((v >> 8) & 0xffu);
    p[3] = (uint8_t)(v & 0xffu);
}

static void wr64be(uint8_t *p, uint64_t v) {
    wr32be(p, (uint32_t)(v >> 32));
    wr32be(p + 4, (uint32_t)(v & 0xffffffffu));
}

static void make_synth_axrpuck_avb_boot_v4(const char *path,
                                           uint32_t os_ver,
                                           const char *cmdline,
                                           const char *kernel_text,
                                           size_t kernel_extra_pad,
                                           size_t total_part_size,
                                           int include_avbf,
                                           uint8_t out_avb0_page[4096],
                                           uint8_t out_avbf[64],
                                           size_t *out_vbmeta_off) {
    size_t ktext_len = strlen(kernel_text) + 1u;
    size_t ksize = ktext_len + kernel_extra_pad;
    size_t kaligned = align4k(ksize);
    size_t vbmeta_off = 4096u + kaligned;
    size_t vbmeta_sz = 0x09C0u; /* matches real axrpuck boot_a/boot_b */
    assert(total_part_size >= vbmeta_off + 4096u + (include_avbf ? 64u : 0u));

    uint8_t *img = (uint8_t *)calloc(1u, total_part_size);
    assert(img != NULL);

    memcpy(img, "ANDROID!", 8u);
    patcher_wr32le(img + 8, (uint32_t)ksize);
    patcher_wr32le(img + 12, 0u);
    patcher_wr32le(img + 16, os_ver);
    patcher_wr32le(img + 20, 1584u);
    patcher_wr32le(img + 40, 4u);
    if (cmdline) {
        strncpy((char *)(img + 44), cmdline, 1535u);
    }
    patcher_wr32le(img + 1580, 0u);

    img[4096] = 'M';
    img[4097] = 'Z';
    memcpy(img + 4096 + 64, kernel_text, ktext_len);

    /* Construct recognizable 4 KiB AVB0 vbmeta block */
    uint8_t avb0[4096];
    memset(avb0, 0, sizeof(avb0));
    memcpy(avb0, "AVB0", 4u);
    wr32be(avb0 + 4, 1u); /* avb_version_major */
    wr32be(avb0 + 8, 2u); /* avb_version_minor */
    wr64be(avb0 + 12, 0x240u); /* auth_data_block_size */
    wr64be(avb0 + 20, 0x680u); /* aux_data_block_size */
    for (size_t i = 256u; i < vbmeta_sz; i++) {
        avb0[i] = (uint8_t)((i * 37u + 0xA5u) & 0xffu);
    }
    memcpy(img + vbmeta_off, avb0, sizeof(avb0));
    if (out_avb0_page) memcpy(out_avb0_page, avb0, sizeof(avb0));

    uint8_t avbf[64];
    memset(avbf, 0, sizeof(avbf));
    if (include_avbf) {
        memcpy(avbf, "AVBf", 4u);
        wr32be(avbf + 4, 1u);                 /* version_major */
        wr32be(avbf + 8, 0u);                 /* version_minor */
        wr64be(avbf + 12, (uint64_t)vbmeta_off); /* original_image_size */
        wr64be(avbf + 20, (uint64_t)vbmeta_off); /* vbmeta_offset */
        wr64be(avbf + 28, (uint64_t)vbmeta_sz);  /* vbmeta_size */
        memcpy(img + total_part_size - 64u, avbf, sizeof(avbf));
    }
    if (out_avbf) memcpy(out_avbf, avbf, sizeof(avbf));
    if (out_vbmeta_off) *out_vbmeta_off = vbmeta_off;

    assert(write_file_atomic(path, img, total_part_size, 0644) == 0);
    free(img);
}

static void assert_single_line_json(const char *s) {
    assert(s != NULL);
    size_t len = strlen(s);
    assert(len > 2u);
    assert(s[0] == '{');
    assert(s[len - 1] == '\n');
    assert(s[len - 2] == '}');
    for (size_t i = 0; i < len - 1; i++) {
        assert(s[i] != '\n');
    }
}

static void assert_contains(const char *hay, const char *needle) {
    if (!strstr(hay, needle)) {
        fprintf(stderr, "ASSERTION FAILED: expected substring:\n  %s\nin output:\n  %s\n",
                needle, hay);
        exit(1);
    }
}

int main(void) {
    char base[128];
    snprintf(base, sizeof(base), "/tmp/test_ota_boot_%ld", (long)getpid());
    assert(patcher_mkdir_p(base, 0755) == 0);

    char active_boot[256], inactive_boot[256], bad_kmi_boot[256], noksu_boot[256], v3_boot[256];
    char out_boot[256], out_boot_pad[256], out_boot_fail[256];
    char meta_path[256], ue_dir[256], ue_log[256], ps_path[256], prep_path[256], bak_dir[256];

    snprintf(active_boot, sizeof(active_boot), "%s/boot_b_active.img", base);
    snprintf(inactive_boot, sizeof(inactive_boot), "%s/boot_a_ota_2026_11.img", base);
    snprintf(bad_kmi_boot, sizeof(bad_kmi_boot), "%s/boot_a_kmi_mismatch.img", base);
    snprintf(noksu_boot, sizeof(noksu_boot), "%s/boot_b_noksu.img", base);
    snprintf(v3_boot, sizeof(v3_boot), "%s/boot_v3.img", base);
    snprintf(out_boot, sizeof(out_boot), "%s/out_boot_a.img", base);
    snprintf(out_boot_pad, sizeof(out_boot_pad), "%s/out_boot_a_pad.img", base);
    snprintf(out_boot_fail, sizeof(out_boot_fail), "%s/out_boot_fail.img", base);
    snprintf(meta_path, sizeof(meta_path), "%s/metadata", base);
    snprintf(ue_dir, sizeof(ue_dir), "%s/ue_logs", base);
    snprintf(ue_log, sizeof(ue_log), "%s/ue_logs/update_engine.20261214-083000", base);
    snprintf(ps_path, sizeof(ps_path), "%s/patch_status.json", base);
    snprintf(prep_path, sizeof(prep_path), "%s/ota_prepared.json", base);
    snprintf(bak_dir, sizeof(bak_dir), "%s/backups", base);

    const char *cur_fp = "google/axrpuck/axrpuck:14/UXP4.261012.001.O5/100001:user/release-keys";
    const char *ota_fp = "google/axrpuck/axrpuck:14/UXP4.261122.001.O5/100002:user/release-keys";
    const char *ramdisk_payload = "SYNTHETIC_AXRPUCK_RAMDISK_PAYLOAD_V4_0123456789";
    const char *ota_cmdline = "console=ttyMSM0,115200n8 androidboot.hardware=axrpuck";

    make_synth_boot_v4(
        active_boot, 4u, encode_os_version(14, 0, 0, 2026, 10),
        "console=ttyMSM0",
        "Linux version 6.1.162-android14-11-maybe-dirty (root@builder) #1 SMP PREEMPT\n"
        "KernelSU: heads_addr 0x0\nkernelsu.allow_shell\nhidg_bind\nhidg%d\n",
        1300u, NULL, 0u, 1
    );
    make_synth_boot_v4(
        inactive_boot, 4u, encode_os_version(14, 0, 0, 2026, 11),
        ota_cmdline,
        "Linux version 6.1.162-android14-11-gdeadbeef-ab12345 (build-user@build-host) #1 SMP\n"
        "stock_kernel_only_no_root\n",
        5000u, ramdisk_payload, 512u, 0
    );
    make_synth_boot_v4(
        bad_kmi_boot, 4u, encode_os_version(15, 0, 0, 2027, 1),
        ota_cmdline,
        "Linux version 6.6.30-android15-8-ab99999 (build-user@build-host) #1 SMP\n",
        4096u, NULL, 0u, 1
    );
    make_synth_boot_v4(
        noksu_boot, 4u, encode_os_version(14, 0, 0, 2026, 10),
        "console=ttyMSM0",
        "Linux version 6.1.162-android14-11-g111111 (build-user@build-host) #1 SMP\n",
        1024u, NULL, 0u, 0
    );
    make_synth_boot_v4(
        v3_boot, 3u, encode_os_version(14, 0, 0, 2026, 11),
        "console=ttyMSM0",
        "Linux version 6.1.162-android14-11-maybe-dirty\n",
        1024u, NULL, 0u, 0
    );

    char meta_txt[512];
    snprintf(meta_txt, sizeof(meta_txt),
             "ota-type=AB\npost-build=%s\npost-security-patch-level=2026-11-05\n", ota_fp);
    assert(write_file_atomic(meta_path, (const uint8_t *)meta_txt, strlen(meta_txt), 0644) == 0);

    const char *ps_txt =
        "{\"build_fp\":\"google/axrpuck/axrpuck:14/UXP4.261012.001.O5/100001:user/release-keys\","
        "\"sf\":{\"status\":\"ok\",\"reason\":\"\",\"stock_sha\":\"aaa\",\"patched_sha\":\"bbb\",\"build_fp\":\"fp1\"},"
        "\"dpin\":{\"status\":\"cached\",\"reason\":\"\",\"stock_sha\":\"ccc\",\"patched_sha\":\"ddd\",\"build_fp\":\"fp1\"},"
        "\"hz\":{\"status\":\"ok\",\"reason\":\"\",\"stock_sha\":\"eee\",\"patched_sha\":\"fff\",\"build_fp\":\"fp1\"}}";
    assert(write_file_atomic(ps_path, (const uint8_t *)ps_txt, strlen(ps_txt), 0644) == 0);

    assert(patcher_mkdir_p(ue_dir, 0755) == 0);
    const char *ue_txt = "[1214/083000:INFO] Update successfully applied, waiting to reboot\n";
    assert(write_file_atomic(ue_log, (const uint8_t *)ue_txt, strlen(ue_txt), 0644) == 0);

    /* === TEST 1: ota-status with staged 2026-11 OTA === */
    printf("[1/12] Testing ota-status on staged 2026-11 synthetic v4 OTA...\n");
    {
        char *argv[] = {
            "ota-status",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", inactive_boot,
            "--mock-meta", meta_path,
            "--mock-ue-log-dir", ue_dir,
            "--mock-patch-status", ps_path,
            "--mock-prepared-json", prep_path
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_status, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_single_line_json(out);
        assert_contains(out, "\"patcher_installed\":true");
        assert_contains(out, "\"active_slot\":\"_b\"");
        assert_contains(out, "\"inactive_slot\":\"_a\"");
        assert_contains(out, "\"active_patch_level\":\"2026-10\"");
        assert_contains(out, "\"inactive_patch_level\":\"2026-11\"");
        assert_contains(out, "\"active_kmi\":\"6.1.162-android14-11\"");
        assert_contains(out, "\"inactive_kmi\":\"6.1.162-android14-11\"");
        assert_contains(out, "\"active_has_ksu\":true");
        assert_contains(out, "\"active_has_hid\":true");
        assert_contains(out, "\"inactive_has_ksu\":false");
        assert_contains(out, "\"kmi_compatible\":true");
        assert_contains(out, "\"ota_staged\":true");
        assert_contains(out, "\"staged_build\":\"UXP4.261122.001.O5\"");
        assert_contains(out, "\"prepared\":false");
        assert_contains(out, "\"dpin\":{\"status\":\"cached\"");
        free(out);
    }

    /* === TEST 2: ota-prepare KMI match success + header/ramdisk/AVB/backup/SHA256 verify === */
    printf("[2/12] Testing ota-prepare KMI match repack, backup preservation, and readback SHA-256...\n");
    char expected_bak[512];
    snprintf(expected_bak, sizeof(expected_bak), "%s/boot_a_UXP4.261122.001.O5.img", bak_dir);
    char orig_bak_sha[65], out_sha_run1[65];
    {
        char *argv[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", inactive_boot,
            "--mock-meta", meta_path,
            "--mock-ue-log-dir", ue_dir,
            "--mock-backup-dir", bak_dir,
            "--mock-prepared-json", prep_path,
            "--out-boot", out_boot
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_single_line_json(out);
        assert_contains(out, "\"ok\":true");
        assert_contains(out, "\"target_slot\":\"_a\"");
        assert_contains(out, "\"staged_build\":\"UXP4.261122.001.O5\"");
        assert_contains(out, "\"kmi\":\"6.1.162-android14-11\"");
        assert_contains(out, expected_bak);

        /* Verify written_sha256 matches actual file */
        assert(sha256_file_hex(out_boot, out_sha_run1) == 0);
        assert_contains(out, out_sha_run1);
        free(out);

        /* Verify unmodified backup matches original inactive_boot byte-for-byte */
        char inact_sha[65];
        assert(sha256_file_hex(inactive_boot, inact_sha) == 0);
        assert(sha256_file_hex(expected_bak, orig_bak_sha) == 0);
        assert(strcmp(inact_sha, orig_bak_sha) == 0);

        /* Inspect repacked boot image byte layout directly */
        uint8_t *rep = NULL, *act = NULL;
        size_t rep_len = 0, act_len = 0;
        assert(read_entire_file(out_boot, &rep, &rep_len) == 0);
        assert(read_entire_file(active_boot, &act, &act_len) == 0);

        uint32_t act_ks = patcher_rd32le(act + 8);
        assert(memcmp(rep, "ANDROID!", 8u) == 0);
        assert(patcher_rd32le(rep + 8) == act_ks);
        assert(patcher_rd32le(rep + 12) == (uint32_t)strlen(ramdisk_payload));
        assert(patcher_rd32le(rep + 16) == encode_os_version(14, 0, 0, 2026, 11));
        assert(patcher_rd32le(rep + 40) == 4u);
        assert(patcher_rd32le(rep + 1580) == 0u); /* signature stripped */
        assert(strcmp((const char *)(rep + 44), ota_cmdline) == 0);

        /* Active kernel preserved byte-for-byte */
        assert(memcmp(rep + 4096u, act + 4096u, act_ks) == 0);

        /* Inactive ramdisk preserved byte-for-byte right after page-aligned active kernel */
        size_t r_off = 4096u + align4k(act_ks);
        assert(memcmp(rep + r_off, ramdisk_payload, strlen(ramdisk_payload)) == 0);

        /* Stale AVB0 / AVBf footers completely stripped */
        size_t expected_len = 4096u + align4k(act_ks) + align4k(strlen(ramdisk_payload));
        assert(rep_len == expected_len);
        for (size_t i = 0; i + 4u <= rep_len; i++) {
            assert(memcmp(rep + i, "AVB0", 4u) != 0);
            assert(memcmp(rep + i, "AVBf", 4u) != 0);
        }

        free(rep);
        free(act);
    }

    /* === TEST 3: Idempotent re-run preserves original stock backup & ramdisk === */
    printf("[3/12] Testing idempotent second ota-prepare preserves original stock backup...\n");
    {
        char *argv[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", out_boot, /* already patched! */
            "--mock-meta", meta_path,
            "--mock-ue-log-dir", ue_dir,
            "--mock-backup-dir", bak_dir,
            "--mock-prepared-json", prep_path,
            "--out-boot", out_boot
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_contains(out, "\"ok\":true");
        free(out);

        char bak_sha_after[65], out_sha_run2[65];
        assert(sha256_file_hex(expected_bak, bak_sha_after) == 0);
        assert(strcmp(orig_bak_sha, bak_sha_after) == 0);
        assert(sha256_file_hex(out_boot, out_sha_run2) == 0);
        assert(strcmp(out_sha_run1, out_sha_run2) == 0);
    }

    /* === TEST 4: ota-status reflects prepared=true, then post-reboot resets cleanly === */
    printf("[4/12] Testing ota-status prepared=true and post-reboot slot-flip cleanup...\n");
    {
        char *argv[] = {
            "ota-status",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", out_boot,
            "--mock-meta", meta_path,
            "--mock-ue-log-dir", ue_dir,
            "--mock-patch-status", ps_path,
            "--mock-prepared-json", prep_path
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_status, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_single_line_json(out);
        assert_contains(out, "\"inactive_has_ksu\":true");
        assert_contains(out, "\"prepared\":true");
        assert_contains(out, "\"prepared_slot\":\"_a\"");
        assert_contains(out, "\"prepared_build\":\"UXP4.261122.001.O5\"");
        free(out);
    }
    {
        /* Simulate post-reboot into slot _a (no new UE reboot flag, current_fp == ota_fp) */
        char empty_ue[256];
        snprintf(empty_ue, sizeof(empty_ue), "%s/empty_ue", base);
        assert(patcher_mkdir_p(empty_ue, 0755) == 0);
        char *argv[] = {
            "ota-status",
            "--mock-slot", "_a",
            "--mock-build", "UXP4.261122.001.O5",
            "--mock-fp", (char *)ota_fp,
            "--mock-active-boot", out_boot,
            "--mock-inactive-boot", active_boot,
            "--mock-meta", meta_path,
            "--mock-ue-log-dir", empty_ue,
            "--mock-patch-status", ps_path,
            "--mock-prepared-json", prep_path
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_status, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_single_line_json(out);
        assert_contains(out, "\"active_slot\":\"_a\"");
        assert_contains(out, "\"active_patch_level\":\"2026-11\"");
        assert_contains(out, "\"ota_staged\":false");
        assert_contains(out, "\"prepared\":false");
        assert_contains(out, "\"prepared_slot\":\"\"");
        free(out);
    }

    /* === TEST 5: KMI mismatch FAIL-CLOSED + --force override === */
    printf("[5/12] Testing KMI mismatch fail-closed and --force override...\n");
    {
        unlink(out_boot_fail);
        char *argv[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", bad_kmi_boot,
            "--mock-backup-dir", bak_dir,
            "--mock-prepared-json", prep_path,
            "--out-boot", out_boot_fail
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc != 0);
        assert_single_line_json(out);
        assert_contains(out, "\"ok\":false");
        assert_contains(out, "KMI mismatch");
        assert(access(out_boot_fail, F_OK) != 0);
        free(out);
    }
    {
        char *argv[] = {
            "ota-prepare",
            "--force",
            "--mock-slot", "_b",
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", bad_kmi_boot,
            "--mock-backup-dir", bak_dir,
            "--mock-prepared-json", prep_path,
            "--out-boot", out_boot_fail
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_contains(out, "\"ok\":true");
        assert(access(out_boot_fail, F_OK) == 0);
        unlink(out_boot_fail);
        free(out);
    }

    /* === TEST 6: Missing KernelSU marker FAIL-CLOSED (even with --force) === */
    printf("[6/12] Testing missing KernelSU marker fail-closed...\n");
    {
        char *argv[] = {
            "ota-prepare",
            "--force",
            "--mock-slot", "_b",
            "--mock-active-boot", noksu_boot,
            "--mock-inactive-boot", inactive_boot,
            "--mock-backup-dir", bak_dir,
            "--mock-prepared-json", prep_path,
            "--out-boot", out_boot_fail
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc != 0);
        assert_single_line_json(out);
        assert_contains(out, "\"ok\":false");
        assert_contains(out, "KernelSU");
        assert(access(out_boot_fail, F_OK) != 0);
        free(out);
    }

    /* === TEST 7: Unsupported header v3 fail-closed + --pad-size partition zero-padding === */
    printf("[7/12] Testing non-v4 fail-closed and fixed --pad-size zero-padding...\n");
    {
        char *argv[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", v3_boot,
            "--mock-backup-dir", bak_dir,
            "--mock-prepared-json", prep_path,
            "--out-boot", out_boot_fail
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc != 0);
        assert_contains(out, "\"ok\":false");
        assert_contains(out, "header_version=3");
        free(out);
    }
    {
        char *argv[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", inactive_boot,
            "--mock-backup-dir", bak_dir,
            "--mock-prepared-json", prep_path,
            "--pad-size", "65536",
            "--out-boot", out_boot_pad
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_contains(out, "\"ok\":true");
        struct stat st;
        assert(stat(out_boot_pad, &st) == 0);
        assert(st.st_size == 65536);
        char pad_sha[65];
        assert(sha256_file_hex(out_boot_pad, pad_sha) == 0);
        assert_contains(out, pad_sha);
        free(out);
    }

    /* === TEST 8: update_engine_log-only OTA detection (same patch level) + missing patch_status fallback === */
    printf("[8/12] Testing update_engine_log-only OTA detection and missing patch_status.json fallback...\n");
    {
        char same_pl_boot[256], missing_meta[256], missing_ps[256];
        snprintf(same_pl_boot, sizeof(same_pl_boot), "%s/boot_same_pl.img", base);
        snprintf(missing_meta, sizeof(missing_meta), "%s/no_meta", base);
        snprintf(missing_ps, sizeof(missing_ps), "%s/no_ps.json", base);
        make_synth_boot_v4(
            same_pl_boot, 4u, encode_os_version(14, 0, 0, 2026, 10),
            ota_cmdline,
            "Linux version 6.1.162-android14-11-ghotfix (build-user@build-host) #1 SMP\n",
            2048u, NULL, 0u, 0
        );
        char *argv[] = {
            "ota-status",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", same_pl_boot,
            "--mock-meta", missing_meta,
            "--mock-ue-log-dir", ue_dir,
            "--mock-patch-status", missing_ps,
            "--mock-prepared-json", missing_meta
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_status, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_single_line_json(out);
        assert_contains(out, "\"ota_staged\":true");
        assert_contains(out, "\"prepared\":false");
        assert_contains(out, "\"sf\":{\"status\":\"unknown\"");
        free(out);
    }

    /* === TEST 9: Real kernel_build/boot-ksu-avb.img header/KMI/KSU/HID parse + repack === */
    const char *real_boot = getenv("AURAHACKS_REAL_BOOT_IMG");
    if (!real_boot && access("kernel_build/boot-ksu-avb.img", R_OK) == 0) {
        real_boot = "kernel_build/boot-ksu-avb.img";
    }
    if (real_boot && access(real_boot, R_OK) == 0) {
        printf("[9/12] Testing real axrpuck boot-ksu-avb.img header, KMI, KernelSU, F_HID & repack...\n");
        char *argv[] = {
            "ota-status",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-active-boot", (char *)real_boot,
            "--mock-inactive-boot", inactive_boot,
            "--mock-meta", meta_path,
            "--mock-patch-status", ps_path
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_status, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_single_line_json(out);
        assert_contains(out, "\"active_os_version\":\"14.0.0\"");
        assert_contains(out, "\"active_patch_level\":\"2026-08\"");
        assert_contains(out, "\"active_kmi\":\"6.1.162-android14-11\"");
        assert_contains(out, "\"active_has_ksu\":true");
        assert_contains(out, "\"active_has_hid\":true");
        assert_contains(out, "\"kmi_compatible\":true");
        free(out);

        /* Also verify real 35 MB kernel extraction + repack into 2026-11 inactive boot */
        char real_out[256], real_bak[256], real_prep[256];
        snprintf(real_out, sizeof(real_out), "%s/real_repacked.img", base);
        snprintf(real_bak, sizeof(real_bak), "%s/real_backups", base);
        snprintf(real_prep, sizeof(real_prep), "%s/real_prep.json", base);
        char *pargv[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", (char *)real_boot,
            "--mock-inactive-boot", inactive_boot,
            "--mock-meta", meta_path,
            "--mock-backup-dir", real_bak,
            "--mock-prepared-json", real_prep,
            "--out-boot", real_out
        };
        char *pout = NULL;
        rc = run_capture(cmd_ota_prepare, (int)(sizeof(pargv) / sizeof(pargv[0])), pargv, &pout);
        assert(rc == 0);
        assert_single_line_json(pout);
        assert_contains(pout, "\"ok\":true");
        assert_contains(pout, "\"kmi\":\"6.1.162-android14-11\"");
        free(pout);
        unlink(real_out);
    } else {
        printf("[9/12] Skipping real boot-ksu-avb.img check (blob not present in clean checkout).\n");
    }

    /* === TEST 10: Exact axrpuck Qualcomm ABL AVB0 dual-write + verbatim AVBf preservation === */
    printf("[10/12] Testing axrpuck AVB0 dual-write (computed + orig) and verbatim AVBf footer...\n");
    {
        char avb_inact[256], avb_out[256], avb_bak[256], avb_prep[256];
        snprintf(avb_inact, sizeof(avb_inact), "%s/boot_a_axrpuck_avb.img", base);
        snprintf(avb_out, sizeof(avb_out), "%s/out_boot_a_axrpuck_avb.img", base);
        snprintf(avb_bak, sizeof(avb_bak), "%s/avb_backups", base);
        snprintf(avb_prep, sizeof(avb_prep), "%s/avb_prep.json", base);

        uint8_t stock_avb0[4096], stock_avbf[64];
        size_t orig_vbmeta_off = 0;
        const size_t part_sz = 128u * 1024u;
        make_synth_axrpuck_avb_boot_v4(
            avb_inact, encode_os_version(14, 0, 0, 2026, 11), ota_cmdline,
            "Linux version 6.1.162-android14-11-gdec14ota-ab999 (build-user@build-host) #1 SMP\n",
            32768u, part_sz, 1, stock_avb0, stock_avbf, &orig_vbmeta_off
        );

        char *argv[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", avb_inact,
            "--mock-meta", meta_path,
            "--mock-backup-dir", avb_bak,
            "--mock-prepared-json", avb_prep,
            "--out-boot", avb_out
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_single_line_json(out);
        assert_contains(out, "\"ok\":true");

        char sha_run1[65];
        assert(sha256_file_hex(avb_out, sha_run1) == 0);
        assert_contains(out, sha_run1);
        free(out);

        uint8_t *rep = NULL, *act = NULL;
        size_t rep_len = 0, act_len = 0;
        assert(read_entire_file(avb_out, &rep, &rep_len) == 0);
        assert(read_entire_file(active_boot, &act, &act_len) == 0);

        uint32_t act_ks = patcher_rd32le(act + 8);
        size_t computed_vbmeta = 4096u + align4k(act_ks);
        assert(computed_vbmeta + 4096u <= orig_vbmeta_off);
        assert(rep_len == part_sz);

        /* Header preserves inactive 2026-11 os_version + updates kernel_size to active */
        assert(memcmp(rep, "ANDROID!", 8u) == 0);
        assert(patcher_rd32le(rep + 8) == act_ks);
        assert(patcher_rd32le(rep + 16) == encode_os_version(14, 0, 0, 2026, 11));
        assert(strcmp((const char *)(rep + 44), ota_cmdline) == 0);

        /* Active kernel preserved verbatim */
        assert(memcmp(rep + 4096u, act + 4096u, act_ks) == 0);

        /* AVB0 present byte-for-byte at BOTH computed_vbmeta AND orig_vbmeta_off */
        assert(memcmp(rep + computed_vbmeta, stock_avb0, 4096u) == 0);
        assert(memcmp(rep + orig_vbmeta_off, stock_avb0, 4096u) == 0);

        /* Clean zeros between the two AVB0 blocks and before AVBf footer */
        for (size_t i = computed_vbmeta + 4096u; i < orig_vbmeta_off; i++) {
            assert(rep[i] == 0u);
        }
        for (size_t i = orig_vbmeta_off + 4096u; i < part_sz - 64u; i++) {
            assert(rep[i] == 0u);
        }

        /* 64-byte AVBf footer preserved verbatim at EOF - 64 */
        assert(memcmp(rep + part_sz - 64u, stock_avbf, 64u) == 0);

        free(rep);
        free(act);

        /* Re-run idempotently against already-repacked output -> identical SHA-256 */
        char *argv2[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", avb_out,
            "--mock-meta", meta_path,
            "--mock-backup-dir", avb_bak,
            "--mock-prepared-json", avb_prep,
            "--out-boot", avb_out
        };
        char *out2 = NULL;
        rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv2) / sizeof(argv2[0])), argv2, &out2);
        assert(rc == 0);
        assert_contains(out2, sha_run1);
        free(out2);
    }

    /* === TEST 11: AVB0 fallback without AVBf footer (package_boot.py non-padded image) === */
    printf("[11/12] Testing AVB0-only fallback (no AVBf footer)...\n");
    {
        char avb_inact[256], avb_out[256], avb_bak[256], avb_prep[256];
        snprintf(avb_inact, sizeof(avb_inact), "%s/boot_a_avb0_only.img", base);
        snprintf(avb_out, sizeof(avb_out), "%s/out_boot_a_avb0_only.img", base);
        snprintf(avb_bak, sizeof(avb_bak), "%s/avb0_only_backups", base);
        snprintf(avb_prep, sizeof(avb_prep), "%s/avb0_only_prep.json", base);

        uint8_t stock_avb0[4096];
        size_t orig_vbmeta_off = 0;
        /* Exact non-padded size: 4096 hdr + 36864 kern + 4096 avb0 = 45056 */
        make_synth_axrpuck_avb_boot_v4(
            avb_inact, encode_os_version(14, 0, 0, 2026, 11), ota_cmdline,
            "Linux version 6.1.162-android14-11-gdec14ota-ab999 (build-user@build-host) #1 SMP\n",
            32768u, 45056u, 0, stock_avb0, NULL, &orig_vbmeta_off
        );

        char *argv[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", active_boot,
            "--mock-inactive-boot", avb_inact,
            "--mock-meta", meta_path,
            "--mock-backup-dir", avb_bak,
            "--mock-prepared-json", avb_prep,
            "--out-boot", avb_out
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc == 0);
        assert_contains(out, "\"ok\":true");
        free(out);

        uint8_t *rep = NULL, *act = NULL;
        size_t rep_len = 0, act_len = 0;
        assert(read_entire_file(avb_out, &rep, &rep_len) == 0);
        assert(read_entire_file(active_boot, &act, &act_len) == 0);
        size_t computed_vbmeta = 4096u + align4k(patcher_rd32le(act + 8));

        assert(rep_len == orig_vbmeta_off + 4096u);
        assert(memcmp(rep + computed_vbmeta, stock_avb0, 4096u) == 0);
        assert(memcmp(rep + orig_vbmeta_off, stock_avb0, 4096u) == 0);
        free(rep);
        free(act);
    }

    /* === TEST 12: Fail-closed when active kernel exceeds stock AVB0 vbmeta offset === */
    printf("[12/12] Testing fail-closed when active kernel exceeds stock AVB0 vbmeta offset...\n");
    {
        char big_act[256], small_inact[256], avb_fail_out[256], avb_bak[256], avb_prep[256];
        snprintf(big_act, sizeof(big_act), "%s/boot_b_big_ksu.img", base);
        snprintf(small_inact, sizeof(small_inact), "%s/boot_a_small_avb.img", base);
        snprintf(avb_fail_out, sizeof(avb_fail_out), "%s/out_boot_avb_overflow.img", base);
        snprintf(avb_bak, sizeof(avb_bak), "%s/avb_overflow_backups", base);
        snprintf(avb_prep, sizeof(avb_prep), "%s/avb_overflow_prep.json", base);

        make_synth_boot_v4(
            big_act, 4u, encode_os_version(14, 0, 0, 2026, 10), "console=ttyMSM0",
            "Linux version 6.1.162-android14-11-maybe-dirty\nKernelSU:\nhidg_bind\n",
            40000u, NULL, 0u, 0
        );
        make_synth_axrpuck_avb_boot_v4(
            small_inact, encode_os_version(14, 0, 0, 2026, 11), ota_cmdline,
            "Linux version 6.1.162-android14-11-gstock\n",
            8192u, 65536u, 1, NULL, NULL, NULL
        );

        unlink(avb_fail_out);
        char *argv[] = {
            "ota-prepare",
            "--mock-slot", "_b",
            "--mock-build", "UXP4.261012.001.O5",
            "--mock-fp", (char *)cur_fp,
            "--mock-active-boot", big_act,
            "--mock-inactive-boot", small_inact,
            "--mock-meta", meta_path,
            "--mock-backup-dir", avb_bak,
            "--mock-prepared-json", avb_prep,
            "--out-boot", avb_fail_out
        };
        char *out = NULL;
        int rc = run_capture(cmd_ota_prepare, (int)(sizeof(argv) / sizeof(argv[0])), argv, &out);
        assert(rc != 0);
        assert_single_line_json(out);
        assert_contains(out, "\"ok\":false");
        assert_contains(out, "AVB0 vbmeta offset");
        assert(access(avb_fail_out, F_OK) != 0);
        free(out);
    }

    printf("ALL_OTA_BOOT_TESTS_PASSED\n");
    return 0;
}
