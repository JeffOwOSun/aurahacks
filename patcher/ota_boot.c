#define _POSIX_C_SOURCE 200809L
#include "patcher.h"

#include <ctype.h>
#include <dirent.h>
#include <limits.h>
#include <stdbool.h>
#include <time.h>

#ifdef __linux__
#include <linux/fs.h>
#include <sys/ioctl.h>
#endif

#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#define BOOT_MAGIC "ANDROID!"
#define BOOT_MAGIC_SIZE 8u
#define BOOT_PAGE_SIZE 4096u
#define BOOT_HDR_V4_MIN_SIZE 1584u
#define BOOT_CMDLINE_OFF 44u
#define BOOT_CMDLINE_SIZE 1536u
#define BOOT_SIG_SIZE_OFF 1580u
#define BOOT_MAX_COMPONENT_SIZE (256u * 1024u * 1024u)

#define DEFAULT_META_PATH "/data/ota_package/metadata"
#define DEFAULT_UE_LOG_DIR "/data/misc/update_engine_log"
#define DEFAULT_PATCH_STATUS_PATH "/data/adb/aurahacks/patch_status.json"
#define DEFAULT_PREPARED_JSON_PATH "/data/adb/aurahacks/ota_prepared.json"
#define DEFAULT_BACKUP_DIR "/data/adb/aurahacks/backups"

static uint64_t ota_align4096_u64(uint64_t n) {
    return (n + (uint64_t)(BOOT_PAGE_SIZE - 1u)) & ~(uint64_t)(BOOT_PAGE_SIZE - 1u);
}

static uint64_t ota_rd64be(const uint8_t *p) {
    return ((uint64_t)p[0] << 56) | ((uint64_t)p[1] << 48)
         | ((uint64_t)p[2] << 40) | ((uint64_t)p[3] << 32)
         | ((uint64_t)p[4] << 24) | ((uint64_t)p[5] << 16)
         | ((uint64_t)p[6] << 8)  | ((uint64_t)p[7]);
}

/* =========================================================================
 * Streaming SHA-256 (for multi-tens-of-MB boot partitions without RAM spikes)
 * ========================================================================= */

typedef struct {
    uint32_t h[8];
    uint64_t total_len;
    uint8_t buf[64];
    size_t buf_len;
} OtaSha256;

static void ota_sha256_init(OtaSha256 *ctx) {
    ctx->h[0] = 0x6a09e667u;
    ctx->h[1] = 0xbb67ae85u;
    ctx->h[2] = 0x3c6ef372u;
    ctx->h[3] = 0xa54ff53au;
    ctx->h[4] = 0x510e527fu;
    ctx->h[5] = 0x9b05688cu;
    ctx->h[6] = 0x1f83d9abu;
    ctx->h[7] = 0x5be0cd19u;
    ctx->total_len = 0;
    ctx->buf_len = 0;
}

static void ota_sha256_compress(OtaSha256 *ctx, const uint8_t block[64]) {
    static const uint32_t K[64] = {
        0x428a2f98u, 0x71374491u, 0xb5c0fbcfu, 0xe9b5dba5u,
        0x3956c25bu, 0x59f111f1u, 0x923f82a4u, 0xab1c5ed5u,
        0xd807aa98u, 0x12835b01u, 0x243185beu, 0x550c7dc3u,
        0x72be5d74u, 0x80deb1feu, 0x9bdc06a7u, 0xc19bf174u,
        0xe49b69c1u, 0xefbe4786u, 0x0fc19dc6u, 0x240ca1ccu,
        0x2de92c6fu, 0x4a7484aau, 0x5cb0a9dcu, 0x76f988dau,
        0x983e5152u, 0xa831c66du, 0xb00327c8u, 0xbf597fc7u,
        0xc6e00bf3u, 0xd5a79147u, 0x06ca6351u, 0x14292967u,
        0x27b70a85u, 0x2e1b2138u, 0x4d2c6dfcu, 0x53380d13u,
        0x650a7354u, 0x766a0abbu, 0x81c2c92eu, 0x92722c85u,
        0xa2bfe8a1u, 0xa81a664bu, 0xc24b8b70u, 0xc76c51a3u,
        0xd192e819u, 0xd6990624u, 0xf40e3585u, 0x106aa070u,
        0x19a4c116u, 0x1e376c08u, 0x2748774cu, 0x34b0bcb5u,
        0x391c0cb3u, 0x4ed8aa4au, 0x5b9cca4fu, 0x682e6ff3u,
        0x748f82eeu, 0x78a5636fu, 0x84c87814u, 0x8cc70208u,
        0x90befffau, 0xa4506cebu, 0xbef9a3f7u, 0xc67178f2u
    };
    uint32_t w[64];
    for (int i = 0; i < 16; i++) {
        w[i] = ((uint32_t)block[i * 4] << 24)
             | ((uint32_t)block[i * 4 + 1] << 16)
             | ((uint32_t)block[i * 4 + 2] << 8)
             | ((uint32_t)block[i * 4 + 3]);
    }
    for (int i = 16; i < 64; i++) {
        uint32_t s0 = patcher_rotr32(w[i - 15], 7) ^ patcher_rotr32(w[i - 15], 18) ^ (w[i - 15] >> 3);
        uint32_t s1 = patcher_rotr32(w[i - 2], 17) ^ patcher_rotr32(w[i - 2], 19) ^ (w[i - 2] >> 10);
        w[i] = w[i - 16] + s0 + w[i - 7] + s1;
    }
    uint32_t a = ctx->h[0], b = ctx->h[1], c = ctx->h[2], d = ctx->h[3];
    uint32_t e = ctx->h[4], f = ctx->h[5], g = ctx->h[6], hh = ctx->h[7];
    for (int i = 0; i < 64; i++) {
        uint32_t S1 = patcher_rotr32(e, 6) ^ patcher_rotr32(e, 11) ^ patcher_rotr32(e, 25);
        uint32_t ch = (e & f) ^ ((~e) & g);
        uint32_t t1 = hh + S1 + ch + K[i] + w[i];
        uint32_t S0 = patcher_rotr32(a, 2) ^ patcher_rotr32(a, 13) ^ patcher_rotr32(a, 22);
        uint32_t maj = (a & b) ^ (a & c) ^ (b & c);
        uint32_t t2 = S0 + maj;
        hh = g;
        g = f;
        f = e;
        e = d + t1;
        d = c;
        c = b;
        b = a;
        a = t1 + t2;
    }
    ctx->h[0] += a; ctx->h[1] += b; ctx->h[2] += c; ctx->h[3] += d;
    ctx->h[4] += e; ctx->h[5] += f; ctx->h[6] += g; ctx->h[7] += hh;
}

static void ota_sha256_update(OtaSha256 *ctx, const uint8_t *data, size_t len) {
    ctx->total_len += (uint64_t)len;
    size_t off = 0;
    if (ctx->buf_len > 0) {
        size_t need = 64u - ctx->buf_len;
        size_t take = len < need ? len : need;
        memcpy(ctx->buf + ctx->buf_len, data, take);
        ctx->buf_len += take;
        off += take;
        if (ctx->buf_len == 64u) {
            ota_sha256_compress(ctx, ctx->buf);
            ctx->buf_len = 0;
        }
    }
    while (off + 64u <= len) {
        ota_sha256_compress(ctx, data + off);
        off += 64u;
    }
    if (off < len) {
        ctx->buf_len = len - off;
        memcpy(ctx->buf, data + off, ctx->buf_len);
    }
}

static void ota_sha256_final_hex(OtaSha256 *ctx, char hex65[65]) {
    uint64_t bit_len = ctx->total_len * 8u;
    ctx->buf[ctx->buf_len++] = 0x80u;
    if (ctx->buf_len > 56u) {
        memset(ctx->buf + ctx->buf_len, 0, 64u - ctx->buf_len);
        ota_sha256_compress(ctx, ctx->buf);
        ctx->buf_len = 0;
    }
    memset(ctx->buf + ctx->buf_len, 0, 56u - ctx->buf_len);
    for (int i = 0; i < 8; i++) {
        ctx->buf[56 + i] = (uint8_t)((bit_len >> (56 - 8 * i)) & 0xffu);
    }
    ota_sha256_compress(ctx, ctx->buf);
    uint8_t digest[32];
    for (int i = 0; i < 8; i++) {
        digest[i * 4]     = (uint8_t)((ctx->h[i] >> 24) & 0xffu);
        digest[i * 4 + 1] = (uint8_t)((ctx->h[i] >> 16) & 0xffu);
        digest[i * 4 + 2] = (uint8_t)((ctx->h[i] >> 8) & 0xffu);
        digest[i * 4 + 3] = (uint8_t)(ctx->h[i] & 0xffu);
    }
    sha256_to_hex(digest, hex65);
}

/* =========================================================================
 * Low-level I/O & Android system property helpers
 * ========================================================================= */

static int get_fd_size(int fd, uint64_t *out_size, int *out_is_blk) {
    struct stat st;
    if (fstat(fd, &st) < 0) return -1;
    if (S_ISBLK(st.st_mode)) {
        if (out_is_blk) *out_is_blk = 1;
#ifdef __linux__
        uint64_t sz = 0;
        if (ioctl(fd, BLKGETSIZE64, &sz) == 0 && sz > 0) {
            *out_size = sz;
            return 0;
        }
#endif
        off_t cur = lseek(fd, 0, SEEK_CUR);
        off_t end = lseek(fd, 0, SEEK_END);
        if (cur >= 0) (void)lseek(fd, cur, SEEK_SET);
        if (end < 0) return -1;
        *out_size = (uint64_t)end;
        return 0;
    }
    if (out_is_blk) *out_is_blk = 0;
    if (st.st_size < 0) return -1;
    *out_size = (uint64_t)st.st_size;
    return 0;
}

static int read_exact_at(int fd, uint64_t off, uint8_t *buf, size_t len) {
    if (lseek(fd, (off_t)off, SEEK_SET) < 0) return -1;
    size_t got = 0;
    while (got < len) {
        ssize_t n = read(fd, buf + got, len - got);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        if (n == 0) return -1;
        got += (size_t)n;
    }
    return 0;
}

static int write_all(int fd, const uint8_t *buf, size_t len) {
    size_t off = 0;
    while (off < len) {
        ssize_t n = write(fd, buf + off, len - off);
        if (n < 0) {
            if (errno == EINTR) continue;
            return -1;
        }
        off += (size_t)n;
    }
    return 0;
}

#ifdef __ANDROID__
typedef struct {
    char *out;
    size_t cap;
} PropReadCtx;

static void android_prop_cb(void *cookie, const char *name, const char *value, uint32_t serial) {
    (void)name;
    (void)serial;
    PropReadCtx *ctx = (PropReadCtx *)cookie;
    if (!ctx || !ctx->out || ctx->cap == 0 || !value) return;
    snprintf(ctx->out, ctx->cap, "%s", value);
}
#endif

static void get_android_prop(const char *key, char *out, size_t out_cap) {
    if (!out || out_cap == 0) return;
    out[0] = '\0';
    if (!key || !*key) return;
#ifdef __ANDROID__
    const prop_info *pi = __system_property_find(key);
    if (pi) {
        PropReadCtx ctx;
        ctx.out = out;
        ctx.cap = out_cap;
        __system_property_read_callback(pi, android_prop_cb, &ctx);
    }
#else
    (void)key;
#endif
}

static int resolve_boot_block_path(const char *slot_suffix, char *out, size_t out_cap) {
    if (!slot_suffix || !slot_suffix[0]) return -1;
    const char *prefixes[] = {
        "/dev/block/by-name/boot",
        "/dev/block/bootdevice/by-name/boot",
        "/dev/block/platform/soc/1d84000.ufshc/by-name/boot"
    };
    for (size_t i = 0; i < sizeof(prefixes) / sizeof(prefixes[0]); i++) {
        int n = snprintf(out, out_cap, "%s%s", prefixes[i], slot_suffix);
        if (n > 0 && (size_t)n < out_cap && access(out, R_OK) == 0) {
            return 0;
        }
    }
    /* Return primary path even if inaccessible so diagnostics show it */
    snprintf(out, out_cap, "/dev/block/by-name/boot%s", slot_suffix);
    return -1;
}

/* =========================================================================
 * Boot Image v4 parser + KMI / KernelSU / F_HID detector
 * ========================================================================= */

typedef struct {
    int valid;
    int is_blk;
    uint64_t total_size;
    uint32_t kernel_size;
    uint32_t ramdisk_size;
    uint32_t os_version_raw;
    uint32_t header_size;
    uint32_t header_version;
    uint32_t signature_size;
    char os_version[32];
    char patch_level[16];
    char kmi[64];
    char banner[192];
    int has_ksu;
    int has_hid;
    char error[160];
} BootInfo;

static const uint8_t *ota_memmem(const uint8_t *hay, size_t hay_len,
                                 const uint8_t *needle, size_t needle_len) {
    if (needle_len == 0) return hay;
    if (hay_len < needle_len) return NULL;
    uint8_t first = needle[0];
    size_t limit = hay_len - needle_len;
    for (size_t i = 0; i <= limit; i++) {
        if (hay[i] == first && memcmp(hay + i, needle, needle_len) == 0) {
            return hay + i;
        }
    }
    return NULL;
}

/*
 * Parse Android GKI KMI prefix from a "Linux version <rel> ..." banner.
 * Examples:
 *   "Linux version 6.1.162-android14-11-maybe-dirty (...)" -> "6.1.162-android14-11"
 *   "Linux version 6.1.162-android14-11-g12345-ab999 (...)" -> "6.1.162-android14-11"
 *   "Linux version 6.6.30-android15-8-4k (...)"             -> "6.6.30-android15-8"
 *   "Linux version 6.1.162-custom (...)"                    -> "6.1.162-custom"
 */
static int extract_kmi_from_banner(const char *banner, char *out_kmi, size_t out_cap) {
    if (!banner || !out_kmi || out_cap == 0) return -1;
    const char *prefix = "Linux version ";
    size_t plen = strlen(prefix);
    if (strncmp(banner, prefix, plen) != 0) return -1;
    const char *p = banner + plen;
    if (!isdigit((unsigned char)*p)) return -1;

    /* Extract the first whitespace-delimited release token */
    const char *end = p;
    while (*end && *end != ' ' && *end != '\t' && *end != '\r' && *end != '\n') {
        end++;
    }
    size_t tok_len = (size_t)(end - p);
    if (tok_len < 3u || tok_len >= out_cap) return -1;

    /* Prefer canonical GKI KMI prefix: <ver>-android<NN>-<NN> */
    const char *andr = NULL;
    for (const char *q = p; q + 8 <= end; q++) {
        if (memcmp(q, "-android", 8) == 0) {
            andr = q;
            break;
        }
    }
    if (andr) {
        const char *q = andr + 8;
        if (q < end && isdigit((unsigned char)*q)) {
            while (q < end && isdigit((unsigned char)*q)) q++;
            if (q < end && *q == '-') {
                q++;
                if (q < end && isdigit((unsigned char)*q)) {
                    while (q < end && isdigit((unsigned char)*q)) q++;
                    size_t kmi_len = (size_t)(q - p);
                    if (kmi_len < out_cap) {
                        memcpy(out_kmi, p, kmi_len);
                        out_kmi[kmi_len] = '\0';
                        return 1; /* canonical Android GKI KMI */
                    }
                }
            }
        }
    }

    memcpy(out_kmi, p, tok_len);
    out_kmi[tok_len] = '\0';
    return 0; /* non-GKI token fallback */
}

static void decode_os_version(uint32_t os_ver, char out_ver[32], char out_patch[16]) {
    out_ver[0] = '\0';
    out_patch[0] = '\0';
    uint32_t ver_bits = os_ver >> 11;
    uint32_t patch_bits = os_ver & 0x7ffu;
    if (ver_bits != 0) {
        unsigned major = (ver_bits >> 14) & 0x7fu;
        unsigned minor = (ver_bits >> 7) & 0x7fu;
        unsigned patch = ver_bits & 0x7fu;
        snprintf(out_ver, 32, "%u.%u.%u", major, minor, patch);
    }
    if (patch_bits != 0) {
        unsigned year = 2000u + ((patch_bits >> 4) & 0x7fu);
        unsigned month = patch_bits & 0x0fu;
        if (month >= 1u && month <= 12u) {
            snprintf(out_patch, 16, "%04u-%02u", year, month);
        }
    }
}

static int inspect_boot_image(const char *path, BootInfo *info) {
    memset(info, 0, sizeof(*info));
    if (!path || !path[0]) {
        snprintf(info->error, sizeof(info->error), "boot path not set");
        return -1;
    }

    int fd = open(path, O_RDONLY);
    if (fd < 0) {
        snprintf(info->error, sizeof(info->error), "open failed (%s): %s", path, strerror(errno));
        return -1;
    }

    if (get_fd_size(fd, &info->total_size, &info->is_blk) < 0) {
        snprintf(info->error, sizeof(info->error), "size probe failed: %s", strerror(errno));
        close(fd);
        return -1;
    }
    if (info->total_size < BOOT_PAGE_SIZE) {
        snprintf(info->error, sizeof(info->error), "boot image too small (%llu B)",
                 (unsigned long long)info->total_size);
        close(fd);
        return -1;
    }

    uint8_t hdr[BOOT_PAGE_SIZE];
    if (read_exact_at(fd, 0, hdr, sizeof(hdr)) < 0) {
        snprintf(info->error, sizeof(info->error), "failed to read 4096B boot header");
        close(fd);
        return -1;
    }

    if (memcmp(hdr, BOOT_MAGIC, BOOT_MAGIC_SIZE) != 0) {
        snprintf(info->error, sizeof(info->error), "missing ANDROID! magic");
        close(fd);
        return -1;
    }

    info->kernel_size = patcher_rd32le(hdr + 8);
    info->ramdisk_size = patcher_rd32le(hdr + 12);
    info->os_version_raw = patcher_rd32le(hdr + 16);
    info->header_size = patcher_rd32le(hdr + 20);
    info->header_version = patcher_rd32le(hdr + 40);
    info->signature_size = patcher_rd32le(hdr + BOOT_SIG_SIZE_OFF);

    if (info->header_version != 4u) {
        snprintf(info->error, sizeof(info->error), "unsupported boot header_version=%u (need 4)",
                 info->header_version);
        close(fd);
        return -1;
    }
    if (info->header_size < BOOT_HDR_V4_MIN_SIZE || info->header_size > BOOT_PAGE_SIZE) {
        snprintf(info->error, sizeof(info->error), "invalid v4 header_size=%u", info->header_size);
        close(fd);
        return -1;
    }
    if (info->kernel_size == 0 || info->kernel_size > BOOT_MAX_COMPONENT_SIZE ||
        info->ramdisk_size > BOOT_MAX_COMPONENT_SIZE) {
        snprintf(info->error, sizeof(info->error), "invalid kernel_size=%u or ramdisk_size=%u",
                 info->kernel_size, info->ramdisk_size);
        close(fd);
        return -1;
    }

    uint64_t required = (uint64_t)BOOT_PAGE_SIZE
                      + ota_align4096_u64(info->kernel_size)
                      + ota_align4096_u64(info->ramdisk_size);
    /* Allow unpadded trailing bytes on synthetic files as long as raw payload fits */
    uint64_t min_required = (uint64_t)BOOT_PAGE_SIZE + (uint64_t)info->kernel_size;
    if (info->ramdisk_size > 0) {
        min_required = (uint64_t)BOOT_PAGE_SIZE
                     + ota_align4096_u64(info->kernel_size)
                     + (uint64_t)info->ramdisk_size;
    }
    (void)required;
    if (info->total_size < min_required) {
        snprintf(info->error, sizeof(info->error), "truncated boot image (%llu < %llu)",
                 (unsigned long long)info->total_size, (unsigned long long)min_required);
        close(fd);
        return -1;
    }

    decode_os_version(info->os_version_raw, info->os_version, info->patch_level);

    /* Stream-scan kernel image for Linux version KMI, KernelSU markers, and USB F_HID markers */
    const size_t chunk_sz = 256u * 1024u;
    const size_t overlap = 256u;
    uint8_t *buf = (uint8_t *)malloc(chunk_sz + overlap);
    if (!buf) {
        snprintf(info->error, sizeof(info->error), "out of memory");
        close(fd);
        return -1;
    }

    if (lseek(fd, (off_t)BOOT_PAGE_SIZE, SEEK_SET) < 0) {
        snprintf(info->error, sizeof(info->error), "seek to kernel failed");
        free(buf);
        close(fd);
        return -1;
    }

    size_t remaining = info->kernel_size;
    size_t carry = 0;
    int found_canonical_kmi = 0;

    static const char *ksu_markers[] = {
        "kernelsu.allow_shell",
        "KernelSU:",
        "ksu_init_symbol_resolver",
        "ksu_hook_setresuid",
        "KernelSU",
        "kernelsu"
    };
    static const char *hid_markers[] = {
        "hidg_bind",
        "hidg%d",
        "CONFIG_USB_CONFIGFS_F_HID=y",
        "usb_f_hid"
    };

    while (remaining > 0) {
        size_t to_read = remaining < chunk_sz ? remaining : chunk_sz;
        size_t got = 0;
        while (got < to_read) {
            ssize_t n = read(fd, buf + carry + got, to_read - got);
            if (n < 0) {
                if (errno == EINTR) continue;
                snprintf(info->error, sizeof(info->error), "kernel read error: %s", strerror(errno));
                free(buf);
                close(fd);
                return -1;
            }
            if (n == 0) break;
            got += (size_t)n;
        }
        if (got == 0) break;
        remaining -= got;
        size_t win_len = carry + got;

        /* Scan for "Linux version " */
        if (!found_canonical_kmi) {
            size_t pos = 0;
            while (pos < win_len) {
                const uint8_t *hit = ota_memmem(buf + pos, win_len - pos,
                                                (const uint8_t *)"Linux version ", 14u);
                if (!hit) break;
                size_t hit_off = (size_t)(hit - buf);
                size_t avail = win_len - hit_off;
                /* If hit is near end of chunk and more data remains, defer to next window */
                if (avail < 128u && remaining > 0) break;
                size_t max_copy = avail < sizeof(info->banner) - 1u ? avail : sizeof(info->banner) - 1u;
                char candidate[sizeof(info->banner)];
                size_t clen = 0;
                while (clen < max_copy && hit[clen] != '\0' && hit[clen] != '\n' && hit[clen] != '\r') {
                    candidate[clen] = (char)hit[clen];
                    clen++;
                }
                candidate[clen] = '\0';
                char kmi_cand[sizeof(info->kmi)];
                int rc = extract_kmi_from_banner(candidate, kmi_cand, sizeof(kmi_cand));
                if (rc >= 0) {
                    if (rc == 1 || info->kmi[0] == '\0') {
                        snprintf(info->kmi, sizeof(info->kmi), "%s", kmi_cand);
                        snprintf(info->banner, sizeof(info->banner), "%s", candidate);
                    }
                    if (rc == 1) {
                        found_canonical_kmi = 1;
                        break;
                    }
                }
                pos = hit_off + 14u;
            }
        }

        if (!info->has_ksu) {
            for (size_t i = 0; i < sizeof(ksu_markers) / sizeof(ksu_markers[0]); i++) {
                size_t mlen = strlen(ksu_markers[i]);
                if (ota_memmem(buf, win_len, (const uint8_t *)ksu_markers[i], mlen) != NULL) {
                    info->has_ksu = 1;
                    break;
                }
            }
        }

        if (!info->has_hid) {
            for (size_t i = 0; i < sizeof(hid_markers) / sizeof(hid_markers[0]); i++) {
                size_t mlen = strlen(hid_markers[i]);
                if (ota_memmem(buf, win_len, (const uint8_t *)hid_markers[i], mlen) != NULL) {
                    info->has_hid = 1;
                    break;
                }
            }
        }

        carry = win_len > overlap ? overlap : win_len;
        memmove(buf, buf + win_len - carry, carry);
    }

    free(buf);
    close(fd);
    info->valid = 1;
    return 0;
}

/* =========================================================================
 * Metadata, update_engine_log, patch_status.json, and ota_prepared.json parsers
 * ========================================================================= */

static void trim_line(char *s) {
    size_t len = strlen(s);
    while (len > 0 && (s[len - 1] == '\r' || s[len - 1] == '\n' ||
                       s[len - 1] == ' ' || s[len - 1] == '\t')) {
        s[--len] = '\0';
    }
}

/* Extract build ID from Android fingerprint: brand/prod/dev:ver/BUILD_ID/inc:type/tags */
static void extract_build_id_from_fp(const char *fp, char *out, size_t out_cap) {
    out[0] = '\0';
    if (!fp || !fp[0]) return;
    const char *colon = strchr(fp, ':');
    if (!colon) {
        snprintf(out, out_cap, "%s", fp);
        return;
    }
    const char *s1 = strchr(colon + 1, '/');
    if (!s1) return;
    s1++;
    const char *s2 = strchr(s1, '/');
    size_t len = s2 ? (size_t)(s2 - s1) : strlen(s1);
    if (len == 0) return;
    if (len >= out_cap) len = out_cap - 1u;
    memcpy(out, s1, len);
    out[len] = '\0';
}

typedef struct {
    int present;
    char post_build[512];
    char post_build_id[128];
    char post_incremental[128];
    char post_patch_level[32];
} OtaMeta;

static void parse_ota_metadata(const char *path, OtaMeta *meta) {
    memset(meta, 0, sizeof(*meta));
    if (!path || !path[0]) return;
    uint8_t *raw = NULL;
    size_t len = 0;
    if (read_entire_file(path, &raw, &len) < 0) return;
    meta->present = 1;

    char *p = (char *)raw;
    while (*p) {
        char *nl = strchr(p, '\n');
        if (nl) *nl = '\0';
        trim_line(p);
        char *eq = strchr(p, '=');
        if (eq) {
            *eq = '\0';
            const char *k = p;
            const char *v = eq + 1;
            if (strcmp(k, "post-build") == 0) {
                snprintf(meta->post_build, sizeof(meta->post_build), "%s", v);
                extract_build_id_from_fp(v, meta->post_build_id, sizeof(meta->post_build_id));
            } else if (strcmp(k, "post-build-incremental") == 0) {
                snprintf(meta->post_incremental, sizeof(meta->post_incremental), "%s", v);
            } else if (strcmp(k, "post-security-patch-level") == 0) {
                /* Convert YYYY-MM-DD -> YYYY-MM if needed */
                if (strlen(v) >= 7u && v[4] == '-') {
                    snprintf(meta->post_patch_level, sizeof(meta->post_patch_level), "%.7s", v);
                } else {
                    snprintf(meta->post_patch_level, sizeof(meta->post_patch_level), "%s", v);
                }
            } else if (strcmp(k, "staged-build") == 0 || strcmp(k, "post-build-id") == 0) {
                snprintf(meta->post_build_id, sizeof(meta->post_build_id), "%s", v);
            }
        }
        if (!nl) break;
        p = nl + 1;
    }
    free(raw);
}

typedef struct {
    int waiting_reboot;
    char detected_build[128];
} UpdateEngineLogInfo;

static void parse_update_engine_logs(const char *dir_path, UpdateEngineLogInfo *out) {
    memset(out, 0, sizeof(*out));
    if (!dir_path || !dir_path[0]) return;
    DIR *d = opendir(dir_path);
    if (!d) return;

    char latest_name[512];
    latest_name[0] = '\0';
    struct dirent *ent;
    while ((ent = readdir(d)) != NULL) {
        if (ent->d_name[0] == '.') continue;
        if (strncmp(ent->d_name, "update_engine", 13) != 0) continue;
        if (latest_name[0] == '\0' || strcmp(ent->d_name, latest_name) > 0) {
            snprintf(latest_name, sizeof(latest_name), "%s", ent->d_name);
        }
    }
    closedir(d);

    if (!latest_name[0]) return;

    char full_path[4096];
    int n = snprintf(full_path, sizeof(full_path), "%s/%s", dir_path, latest_name);
    if (n <= 0 || (size_t)n >= sizeof(full_path)) return;

    uint8_t *raw = NULL;
    size_t len = 0;
    if (read_entire_file(full_path, &raw, &len) < 0) return;

    const char *text = (const char *)raw;
    if (strstr(text, "Update successfully applied, waiting to reboot") != NULL ||
        strstr(text, "UPDATED_NEED_REBOOT") != NULL ||
        strstr(text, "OnUpdateStatusUpdate: status=6") != NULL) {
        out->waiting_reboot = 1;
    }

    const char *pb = strstr(text, "post-build=");
    if (pb) {
        pb += 11;
        char fp[256];
        size_t i = 0;
        while (pb[i] && pb[i] != '\n' && pb[i] != '\r' && pb[i] != ' ' &&
               pb[i] != ',' && pb[i] != '"' && i + 1u < sizeof(fp)) {
            fp[i] = pb[i];
            i++;
        }
        fp[i] = '\0';
        extract_build_id_from_fp(fp, out->detected_build, sizeof(out->detected_build));
    }

    free(raw);
}

/* Tiny zero-dependency JSON field extractors for our own ota_prepared.json */
static int json_get_string(const char *json, const char *key, char *out, size_t out_cap) {
    out[0] = '\0';
    if (!json || !key) return -1;
    char pat[128];
    int pn = snprintf(pat, sizeof(pat), "\"%s\"", key);
    if (pn <= 0 || (size_t)pn >= sizeof(pat)) return -1;

    const char *p = strstr(json, pat);
    if (!p) return -1;
    p += (size_t)pn;
    while (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n') p++;
    if (*p != ':') return -1;
    p++;
    while (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n') p++;
    if (*p != '"') return -1;
    p++;

    size_t o = 0;
    while (*p && *p != '"') {
        if (*p == '\\' && p[1]) {
            p++;
            char c = *p;
            if (c == 'n') c = '\n';
            else if (c == 'r') c = '\r';
            else if (c == 't') c = '\t';
            if (o + 1u < out_cap) out[o++] = c;
            p++;
        } else {
            if (o + 1u < out_cap) out[o++] = *p;
            p++;
        }
    }
    out[o] = '\0';
    return (*p == '"') ? 0 : -1;
}

static int json_get_bool(const char *json, const char *key, int *out_val) {
    *out_val = 0;
    if (!json || !key) return -1;
    char pat[128];
    int pn = snprintf(pat, sizeof(pat), "\"%s\"", key);
    if (pn <= 0 || (size_t)pn >= sizeof(pat)) return -1;
    const char *p = strstr(json, pat);
    if (!p) return -1;
    p += (size_t)pn;
    while (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n') p++;
    if (*p != ':') return -1;
    p++;
    while (*p == ' ' || *p == '\t' || *p == '\r' || *p == '\n') p++;
    if (strncmp(p, "true", 4) == 0) {
        *out_val = 1;
        return 0;
    }
    if (strncmp(p, "false", 5) == 0) {
        *out_val = 0;
        return 0;
    }
    return -1;
}

typedef struct {
    int present;
    int ok;
    char target_slot[16];
    char staged_build[128];
    char backup_path[512];
    char written_sha256[80];
} PreparedInfo;

static void parse_prepared_json(const char *path, PreparedInfo *out) {
    memset(out, 0, sizeof(*out));
    if (!path || !path[0]) return;
    uint8_t *raw = NULL;
    size_t len = 0;
    if (read_entire_file(path, &raw, &len) < 0) return;
    out->present = 1;
    (void)json_get_bool((const char *)raw, "ok", &out->ok);
    (void)json_get_string((const char *)raw, "target_slot", out->target_slot, sizeof(out->target_slot));
    (void)json_get_string((const char *)raw, "staged_build", out->staged_build, sizeof(out->staged_build));
    (void)json_get_string((const char *)raw, "backup_path", out->backup_path, sizeof(out->backup_path));
    (void)json_get_string((const char *)raw, "written_sha256", out->written_sha256, sizeof(out->written_sha256));
    free(raw);
}

static char *load_patch_status_json_singleline(const char *path) {
    const char *fallback =
        "{\"build_fp\":\"\","
        "\"sf\":{\"status\":\"unknown\",\"reason\":\"patch_status.json missing\",\"stock_sha\":\"\",\"patched_sha\":\"\",\"build_fp\":\"\"},"
        "\"dpin\":{\"status\":\"unknown\",\"reason\":\"patch_status.json missing\",\"stock_sha\":\"\",\"patched_sha\":\"\",\"build_fp\":\"\"},"
        "\"hz\":{\"status\":\"unknown\",\"reason\":\"patch_status.json missing\",\"stock_sha\":\"\",\"patched_sha\":\"\",\"build_fp\":\"\"}}";

    uint8_t *raw = NULL;
    size_t len = 0;
    if (!path || read_entire_file(path, &raw, &len) < 0 || len == 0) {
        free(raw);
        return strdup(fallback);
    }

    /* Trim leading/trailing whitespace and flatten newlines to guarantee single-line JSON */
    size_t start = 0;
    while (start < len && isspace((unsigned char)raw[start])) start++;
    size_t end = len;
    while (end > start && isspace((unsigned char)raw[end - 1])) end--;

    if (end <= start || raw[start] != '{' || raw[end - 1] != '}') {
        free(raw);
        return strdup(fallback);
    }

    char *flat = (char *)malloc((end - start) + 1u);
    if (!flat) {
        free(raw);
        return strdup(fallback);
    }
    size_t o = 0;
    for (size_t i = start; i < end; i++) {
        unsigned char c = raw[i];
        if (c == '\r' || c == '\n') continue;
        flat[o++] = (char)c;
    }
    flat[o] = '\0';
    free(raw);
    return flat;
}

/* =========================================================================
 * Slot & staged-OTA determination shared between ota-status and ota-prepare
 * ========================================================================= */

static void compute_slots(const char *active_in, char active_slot[16], char inactive_slot[16]) {
    active_slot[0] = '\0';
    inactive_slot[0] = '\0';
    if (!active_in || !active_in[0]) return;
    if (strcmp(active_in, "_a") == 0 || strcmp(active_in, "a") == 0) {
        snprintf(active_slot, 16, "_a");
        snprintf(inactive_slot, 16, "_b");
    } else if (strcmp(active_in, "_b") == 0 || strcmp(active_in, "b") == 0) {
        snprintf(active_slot, 16, "_b");
        snprintf(inactive_slot, 16, "_a");
    } else {
        snprintf(active_slot, 16, "%s", active_in);
    }
}

static void sanitize_filename_part(const char *in, char *out, size_t out_cap) {
    size_t o = 0;
    if (in) {
        for (const char *p = in; *p && o + 1u < out_cap; p++) {
            unsigned char c = (unsigned char)*p;
            if (isalnum(c) || c == '.' || c == '-' || c == '_') {
                out[o++] = (char)c;
            } else {
                out[o++] = '_';
            }
        }
    }
    out[o] = '\0';
    if (o == 0) {
        snprintf(out, out_cap, "unknown");
    }
}

static void detect_staged_ota(const BootInfo *active, const BootInfo *inactive,
                              const OtaMeta *meta, const UpdateEngineLogInfo *uelog,
                              const char *current_fp, const char *current_build,
                              int *out_staged, char staged_build[128]) {
    *out_staged = 0;
    staged_build[0] = '\0';

    /* 1. Check /data/ota_package/metadata */
    int meta_is_new = 0;
    if (meta->present) {
        if (meta->post_build[0] != '\0') {
            if (current_fp[0] == '\0' || strcmp(meta->post_build, current_fp) != 0) {
                meta_is_new = 1;
            }
        } else if (meta->post_build_id[0] != '\0') {
            if (current_build[0] == '\0' || strcmp(meta->post_build_id, current_build) != 0) {
                meta_is_new = 1;
            }
        }
        if (meta_is_new) {
            *out_staged = 1;
            if (meta->post_build_id[0] != '\0') {
                snprintf(staged_build, 128, "%s", meta->post_build_id);
            } else if (meta->post_incremental[0] != '\0') {
                snprintf(staged_build, 128, "%s", meta->post_incremental);
            } else if (meta->post_patch_level[0] != '\0') {
                snprintf(staged_build, 128, "OTA-%s", meta->post_patch_level);
            }
        }
    }

    /* 2. Check /data/misc/update_engine_log */
    if (uelog->waiting_reboot) {
        *out_staged = 1;
        if (staged_build[0] == '\0' && uelog->detected_build[0] != '\0') {
            snprintf(staged_build, 128, "%s", uelog->detected_build);
        }
    }

    /* 3. Compare boot_<inactive> vs boot_<active> os_version / patch_level */
    if (active->valid && inactive->valid) {
        int inactive_newer = 0;
        if (inactive->patch_level[0] != '\0' && active->patch_level[0] != '\0' &&
            strcmp(inactive->patch_level, active->patch_level) > 0) {
            inactive_newer = 1;
        }
        if (inactive->os_version[0] != '\0' && active->os_version[0] != '\0' &&
            strcmp(inactive->os_version, active->os_version) > 0) {
            inactive_newer = 1;
        }
        if (inactive_newer) {
            *out_staged = 1;
            if (staged_build[0] == '\0') {
                if (inactive->patch_level[0] != '\0') {
                    snprintf(staged_build, 128, "OTA-%s", inactive->patch_level);
                } else {
                    snprintf(staged_build, 128, "OTA-%s", inactive->os_version);
                }
            }
        }
    }

    if (*out_staged && staged_build[0] == '\0') {
        if (inactive->valid && inactive->patch_level[0] != '\0') {
            snprintf(staged_build, 128, "OTA-%s", inactive->patch_level);
        } else {
            snprintf(staged_build, 128, "staged-ota");
        }
    }
}

/* =========================================================================
 * cmd_ota_status
 * ========================================================================= */

int cmd_ota_status(int argc, char **argv) {
    const char *mock_active_boot = NULL;
    const char *mock_inactive_boot = NULL;
    const char *meta_path = DEFAULT_META_PATH;
    const char *ue_log_dir = DEFAULT_UE_LOG_DIR;
    const char *patch_status_path = DEFAULT_PATCH_STATUS_PATH;
    const char *prepared_json_path = DEFAULT_PREPARED_JSON_PATH;
    const char *mock_slot = NULL;
    const char *mock_build = NULL;
    const char *mock_fp = NULL;

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--mock-active-boot") == 0 && i + 1 < argc) {
            mock_active_boot = argv[++i];
        } else if (strcmp(argv[i], "--mock-inactive-boot") == 0 && i + 1 < argc) {
            mock_inactive_boot = argv[++i];
        } else if (strcmp(argv[i], "--mock-meta") == 0 && i + 1 < argc) {
            meta_path = argv[++i];
        } else if (strcmp(argv[i], "--mock-ue-log-dir") == 0 && i + 1 < argc) {
            ue_log_dir = argv[++i];
        } else if (strcmp(argv[i], "--mock-patch-status") == 0 && i + 1 < argc) {
            patch_status_path = argv[++i];
        } else if (strcmp(argv[i], "--mock-prepared-json") == 0 && i + 1 < argc) {
            prepared_json_path = argv[++i];
        } else if (strcmp(argv[i], "--mock-slot") == 0 && i + 1 < argc) {
            mock_slot = argv[++i];
        } else if (strcmp(argv[i], "--mock-build") == 0 && i + 1 < argc) {
            mock_build = argv[++i];
        } else if (strcmp(argv[i], "--mock-fp") == 0 && i + 1 < argc) {
            mock_fp = argv[++i];
        } else if (strcmp(argv[i], "--help") == 0 || strcmp(argv[i], "-h") == 0) {
            fprintf(stderr,
                    "Usage: aurahacks-patcher ota-status [--mock-active-boot PATH] "
                    "[--mock-inactive-boot PATH] [--mock-meta PATH] [--mock-ue-log-dir DIR] "
                    "[--mock-patch-status PATH] [--mock-prepared-json PATH] "
                    "[--mock-slot _a|_b] [--mock-build ID] [--mock-fp FP]\n");
            return 0;
        }
    }

    char raw_slot[32];
    char current_build[128];
    char current_fp[512];

    if (mock_slot) {
        snprintf(raw_slot, sizeof(raw_slot), "%s", mock_slot);
    } else {
        get_android_prop("ro.boot.slot_suffix", raw_slot, sizeof(raw_slot));
    }
    if (mock_build) {
        snprintf(current_build, sizeof(current_build), "%s", mock_build);
    } else {
        get_android_prop("ro.build.display.id", current_build, sizeof(current_build));
    }
    if (mock_fp) {
        snprintf(current_fp, sizeof(current_fp), "%s", mock_fp);
    } else {
        get_android_prop("ro.build.fingerprint", current_fp, sizeof(current_fp));
    }

    char active_slot[16];
    char inactive_slot[16];
    compute_slots(raw_slot, active_slot, inactive_slot);

    char active_boot_path[512];
    char inactive_boot_path[512];
    active_boot_path[0] = '\0';
    inactive_boot_path[0] = '\0';

    if (mock_active_boot) {
        snprintf(active_boot_path, sizeof(active_boot_path), "%s", mock_active_boot);
    } else if (active_slot[0]) {
        (void)resolve_boot_block_path(active_slot, active_boot_path, sizeof(active_boot_path));
    }
    if (mock_inactive_boot) {
        snprintf(inactive_boot_path, sizeof(inactive_boot_path), "%s", mock_inactive_boot);
    } else if (inactive_slot[0]) {
        (void)resolve_boot_block_path(inactive_slot, inactive_boot_path, sizeof(inactive_boot_path));
    }

    BootInfo active_info, inactive_info;
    (void)inspect_boot_image(active_boot_path, &active_info);
    (void)inspect_boot_image(inactive_boot_path, &inactive_info);

    OtaMeta meta;
    parse_ota_metadata(meta_path, &meta);

    UpdateEngineLogInfo uelog;
    parse_update_engine_logs(ue_log_dir, &uelog);

    int ota_staged = 0;
    char staged_build[128];
    detect_staged_ota(&active_info, &inactive_info, &meta, &uelog,
                      current_fp, current_build, &ota_staged, staged_build);

    int kmi_compatible = 0;
    if (active_info.valid && inactive_info.valid &&
        active_info.kmi[0] != '\0' && inactive_info.kmi[0] != '\0' &&
        strcmp(active_info.kmi, inactive_info.kmi) == 0) {
        kmi_compatible = 1;
    }

    PreparedInfo prep;
    parse_prepared_json(prepared_json_path, &prep);

    int prepared = 0;
    const char *out_prep_slot = "";
    const char *out_prep_build = "";
    const char *out_backup_path = "";

    int prep_matches_slot = (prep.present && prep.ok &&
                             inactive_slot[0] != '\0' &&
                             strcmp(prep.target_slot, inactive_slot) == 0);
    int prep_matches_build = (staged_build[0] == '\0' ||
                              prep.staged_build[0] == '\0' ||
                              strcmp(prep.staged_build, staged_build) == 0);

    if (prep_matches_slot && prep_matches_build &&
        (!inactive_info.valid || inactive_info.has_ksu)) {
        prepared = 1;
        out_prep_slot = prep.target_slot;
        out_prep_build = prep.staged_build;
        out_backup_path = prep.backup_path;
    } else if (ota_staged && inactive_info.valid && inactive_info.has_ksu) {
        prepared = 1;
        out_prep_slot = inactive_slot;
        out_prep_build = staged_build;
        if (prep_matches_slot) {
            out_backup_path = prep.backup_path;
        }
    }

    char *patch_status_json = load_patch_status_json_singleline(patch_status_path);

    char e_active_slot[64], e_inactive_slot[64];
    char e_cur_build[256], e_cur_fp[1024];
    char e_act_os[64], e_act_pl[64], e_act_kmi[128];
    char e_staged_build[256], e_inact_os[64], e_inact_pl[64], e_inact_kmi[128];
    char e_prep_slot[64], e_prep_build[256], e_backup_path[1024];

    patcher_json_escape(active_slot, e_active_slot, sizeof(e_active_slot));
    patcher_json_escape(inactive_slot, e_inactive_slot, sizeof(e_inactive_slot));
    patcher_json_escape(current_build, e_cur_build, sizeof(e_cur_build));
    patcher_json_escape(current_fp, e_cur_fp, sizeof(e_cur_fp));
    patcher_json_escape(active_info.os_version, e_act_os, sizeof(e_act_os));
    patcher_json_escape(active_info.patch_level, e_act_pl, sizeof(e_act_pl));
    patcher_json_escape(active_info.kmi, e_act_kmi, sizeof(e_act_kmi));
    patcher_json_escape(staged_build, e_staged_build, sizeof(e_staged_build));
    patcher_json_escape(inactive_info.os_version, e_inact_os, sizeof(e_inact_os));
    patcher_json_escape(inactive_info.patch_level, e_inact_pl, sizeof(e_inact_pl));
    patcher_json_escape(inactive_info.kmi, e_inact_kmi, sizeof(e_inact_kmi));
    patcher_json_escape(out_prep_slot, e_prep_slot, sizeof(e_prep_slot));
    patcher_json_escape(out_prep_build, e_prep_build, sizeof(e_prep_build));
    patcher_json_escape(out_backup_path, e_backup_path, sizeof(e_backup_path));

    printf(
        "{\"patcher_installed\":true,"
        "\"active_slot\":\"%s\","
        "\"inactive_slot\":\"%s\","
        "\"current_build\":\"%s\","
        "\"current_fp\":\"%s\","
        "\"active_os_version\":\"%s\","
        "\"active_patch_level\":\"%s\","
        "\"active_kmi\":\"%s\","
        "\"active_has_ksu\":%s,"
        "\"active_has_hid\":%s,"
        "\"ota_staged\":%s,"
        "\"staged_build\":\"%s\","
        "\"inactive_os_version\":\"%s\","
        "\"inactive_patch_level\":\"%s\","
        "\"inactive_kmi\":\"%s\","
        "\"inactive_has_ksu\":%s,"
        "\"kmi_compatible\":%s,"
        "\"prepared\":%s,"
        "\"prepared_slot\":\"%s\","
        "\"prepared_build\":\"%s\","
        "\"backup_path\":\"%s\","
        "\"patch_status\":%s}\n",
        e_active_slot,
        e_inactive_slot,
        e_cur_build,
        e_cur_fp,
        e_act_os,
        e_act_pl,
        e_act_kmi,
        active_info.has_ksu ? "true" : "false",
        active_info.has_hid ? "true" : "false",
        ota_staged ? "true" : "false",
        e_staged_build,
        e_inact_os,
        e_inact_pl,
        e_inact_kmi,
        inactive_info.has_ksu ? "true" : "false",
        kmi_compatible ? "true" : "false",
        prepared ? "true" : "false",
        e_prep_slot,
        e_prep_build,
        e_backup_path,
        patch_status_json
    );
    fflush(stdout);
    free(patch_status_json);
    return 0;
}

/* =========================================================================
 * cmd_ota_prepare: KMI-safe inactive-slot Boot Image v4 Root preserver
 * ========================================================================= */

static void emit_prepare_result(int ok, const char *reason, const char *target_slot,
                                const char *staged_build, const char *kmi,
                                const char *backup_path, const char *written_sha) {
    char e_reason[512], e_slot[64], e_build[256], e_kmi[128], e_bak[1024], e_sha[128];
    patcher_json_escape(reason ? reason : "", e_reason, sizeof(e_reason));
    patcher_json_escape(target_slot ? target_slot : "", e_slot, sizeof(e_slot));
    patcher_json_escape(staged_build ? staged_build : "", e_build, sizeof(e_build));
    patcher_json_escape(kmi ? kmi : "", e_kmi, sizeof(e_kmi));
    patcher_json_escape(backup_path ? backup_path : "", e_bak, sizeof(e_bak));
    patcher_json_escape(written_sha ? written_sha : "", e_sha, sizeof(e_sha));

    printf(
        "{\"ok\":%s,"
        "\"reason\":\"%s\","
        "\"target_slot\":\"%s\","
        "\"staged_build\":\"%s\","
        "\"kmi\":\"%s\","
        "\"backup_path\":\"%s\","
        "\"written_sha256\":\"%s\"}\n",
        ok ? "true" : "false",
        e_reason,
        e_slot,
        e_build,
        e_kmi,
        e_bak,
        e_sha
    );
    fflush(stdout);
}

static int backup_boot_if_missing(const char *src_path, const char *backup_path,
                                  uint64_t expected_size, char *err, size_t err_cap) {
    struct stat st;
    if (stat(backup_path, &st) == 0 && S_ISREG(st.st_mode) && st.st_size > 0) {
        /* Never overwrite original unmodified stock backup */
        return 0;
    }

    const char *slash = strrchr(backup_path, '/');
    if (slash && slash > backup_path) {
        size_t dlen = (size_t)(slash - backup_path);
        if (dlen < 4096u) {
            char dir[4096];
            memcpy(dir, backup_path, dlen);
            dir[dlen] = '\0';
            if (patcher_mkdir_p(dir, 0755) < 0) {
                snprintf(err, err_cap, "mkdir backup dir failed: %s", strerror(errno));
                return -1;
            }
        }
    }

    char tmp_path[4096];
    int pn = snprintf(tmp_path, sizeof(tmp_path), "%s.tmp.%ld", backup_path, (long)getpid());
    if (pn <= 0 || (size_t)pn >= sizeof(tmp_path)) {
        snprintf(err, err_cap, "backup path too long");
        return -1;
    }

    int in_fd = open(src_path, O_RDONLY);
    if (in_fd < 0) {
        snprintf(err, err_cap, "open inactive boot for backup failed: %s", strerror(errno));
        return -1;
    }
    int out_fd = open(tmp_path, O_WRONLY | O_CREAT | O_TRUNC, 0600);
    if (out_fd < 0) {
        snprintf(err, err_cap, "create backup file failed: %s", strerror(errno));
        close(in_fd);
        return -1;
    }

    const size_t io_sz = 512u * 1024u;
    uint8_t *buf = (uint8_t *)malloc(io_sz);
    if (!buf) {
        snprintf(err, err_cap, "out of memory during backup");
        close(in_fd);
        close(out_fd);
        unlink(tmp_path);
        return -1;
    }

    uint64_t copied = 0;
    while (copied < expected_size) {
        uint64_t rem = expected_size - copied;
        size_t want = rem < io_sz ? (size_t)rem : io_sz;
        ssize_t n = read(in_fd, buf, want);
        if (n < 0) {
            if (errno == EINTR) continue;
            snprintf(err, err_cap, "backup read failed: %s", strerror(errno));
            free(buf);
            close(in_fd);
            close(out_fd);
            unlink(tmp_path);
            return -1;
        }
        if (n == 0) break;
        if (write_all(out_fd, buf, (size_t)n) < 0) {
            snprintf(err, err_cap, "backup write failed: %s", strerror(errno));
            free(buf);
            close(in_fd);
            close(out_fd);
            unlink(tmp_path);
            return -1;
        }
        copied += (uint64_t)n;
    }

    free(buf);
    close(in_fd);

    if (copied != expected_size) {
        snprintf(err, err_cap, "incomplete backup (%llu != %llu)",
                 (unsigned long long)copied, (unsigned long long)expected_size);
        close(out_fd);
        unlink(tmp_path);
        return -1;
    }
    if (fsync(out_fd) < 0 || close(out_fd) < 0) {
        snprintf(err, err_cap, "backup fsync/close failed: %s", strerror(errno));
        unlink(tmp_path);
        return -1;
    }
    if (rename(tmp_path, backup_path) < 0) {
        snprintf(err, err_cap, "backup rename failed: %s", strerror(errno));
        unlink(tmp_path);
        return -1;
    }
    return 0;
}

static int stream_copy_range_aligned4k_hash(int src_fd, uint64_t src_off, uint64_t raw_len,
                                            int dst_fd, OtaSha256 *sha, uint8_t *io_buf, size_t io_sz) {
    if (raw_len == 0) return 0;
    /* io_sz must be a multiple of BOOT_PAGE_SIZE so every write() is 4 KiB UFS sector-aligned */
    size_t aligned_io = io_sz & ~(size_t)(BOOT_PAGE_SIZE - 1u);
    if (aligned_io < BOOT_PAGE_SIZE) {
        errno = EINVAL;
        return -1;
    }
    if (lseek(src_fd, (off_t)src_off, SEEK_SET) < 0) return -1;
    uint64_t rem = raw_len;
    while (rem > 0) {
        size_t want = rem < aligned_io ? (size_t)rem : aligned_io;
        size_t got = 0;
        while (got < want) {
            ssize_t n = read(src_fd, io_buf + got, want - got);
            if (n < 0) {
                if (errno == EINTR) continue;
                return -1;
            }
            if (n == 0) {
                errno = EIO;
                return -1;
            }
            got += (size_t)n;
        }
        rem -= (uint64_t)got;
        size_t wlen = got;
        if (rem == 0) {
            size_t padded = (size_t)ota_align4096_u64((uint64_t)got);
            if (padded > got) {
                memset(io_buf + got, 0, padded - got);
                wlen = padded;
            }
        }
        if (write_all(dst_fd, io_buf, wlen) < 0) return -1;
        ota_sha256_update(sha, io_buf, wlen);
    }
    return 0;
}

static int stream_write_zeros_hash(uint64_t len, int dst_fd, OtaSha256 *sha,
                                   uint8_t *zero_buf, size_t zero_sz) {
    uint64_t rem = len;
    while (rem > 0) {
        size_t chunk = rem < zero_sz ? (size_t)rem : zero_sz;
        if (write_all(dst_fd, zero_buf, chunk) < 0) return -1;
        ota_sha256_update(sha, zero_buf, chunk);
        rem -= chunk;
    }
    return 0;
}

static int hash_file_prefix(const char *path, uint64_t len, char out_hex[65]) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;
    const size_t io_sz = 512u * 1024u;
    uint8_t *buf = (uint8_t *)malloc(io_sz);
    if (!buf) {
        close(fd);
        return -1;
    }
    OtaSha256 sha;
    ota_sha256_init(&sha);
    uint64_t rem = len;
    while (rem > 0) {
        size_t want = rem < io_sz ? (size_t)rem : io_sz;
        ssize_t n = read(fd, buf, want);
        if (n < 0) {
            if (errno == EINTR) continue;
            free(buf);
            close(fd);
            return -1;
        }
        if (n == 0) {
            free(buf);
            close(fd);
            return -1;
        }
        ota_sha256_update(&sha, buf, (size_t)n);
        rem -= (uint64_t)n;
    }
    ota_sha256_final_hex(&sha, out_hex);
    free(buf);
    close(fd);
    return 0;
}

int cmd_ota_prepare(int argc, char **argv) {
    const char *mock_active_boot = NULL;
    const char *mock_inactive_boot = NULL;
    const char *out_boot_override = NULL;
    const char *meta_path = DEFAULT_META_PATH;
    const char *ue_log_dir = DEFAULT_UE_LOG_DIR;
    const char *prepared_json_path = DEFAULT_PREPARED_JSON_PATH;
    const char *backup_dir = DEFAULT_BACKUP_DIR;
    const char *mock_slot = NULL;
    const char *mock_build = NULL;
    const char *mock_fp = NULL;
    int force = 0;
    uint64_t pad_size_override = 0;

    for (int i = 1; i < argc; i++) {
        if (strcmp(argv[i], "--mock-active-boot") == 0 && i + 1 < argc) {
            mock_active_boot = argv[++i];
        } else if (strcmp(argv[i], "--mock-inactive-boot") == 0 && i + 1 < argc) {
            mock_inactive_boot = argv[++i];
        } else if (strcmp(argv[i], "--out-boot") == 0 && i + 1 < argc) {
            out_boot_override = argv[++i];
        } else if (strcmp(argv[i], "--mock-meta") == 0 && i + 1 < argc) {
            meta_path = argv[++i];
        } else if (strcmp(argv[i], "--mock-ue-log-dir") == 0 && i + 1 < argc) {
            ue_log_dir = argv[++i];
        } else if (strcmp(argv[i], "--mock-prepared-json") == 0 && i + 1 < argc) {
            prepared_json_path = argv[++i];
        } else if (strcmp(argv[i], "--mock-backup-dir") == 0 && i + 1 < argc) {
            backup_dir = argv[++i];
        } else if (strcmp(argv[i], "--mock-slot") == 0 && i + 1 < argc) {
            mock_slot = argv[++i];
        } else if (strcmp(argv[i], "--mock-build") == 0 && i + 1 < argc) {
            mock_build = argv[++i];
        } else if (strcmp(argv[i], "--mock-fp") == 0 && i + 1 < argc) {
            mock_fp = argv[++i];
        } else if (strcmp(argv[i], "--pad-size") == 0 && i + 1 < argc) {
            pad_size_override = strtoull(argv[++i], NULL, 0);
        } else if (strcmp(argv[i], "--force") == 0) {
            force = 1;
        } else if (strcmp(argv[i], "--help") == 0 || strcmp(argv[i], "-h") == 0) {
            fprintf(stderr,
                    "Usage: aurahacks-patcher ota-prepare [--force] [--out-boot PATH] "
                    "[--mock-active-boot PATH] [--mock-inactive-boot PATH] "
                    "[--mock-meta PATH] [--mock-ue-log-dir DIR] [--mock-backup-dir DIR] "
                    "[--mock-prepared-json PATH] [--mock-slot _a|_b] [--pad-size BYTES]\n");
            return 0;
        }
    }

    char raw_slot[32], current_build[128], current_fp[512];
    if (mock_slot) {
        snprintf(raw_slot, sizeof(raw_slot), "%s", mock_slot);
    } else {
        get_android_prop("ro.boot.slot_suffix", raw_slot, sizeof(raw_slot));
    }
    if (mock_build) {
        snprintf(current_build, sizeof(current_build), "%s", mock_build);
    } else {
        get_android_prop("ro.build.display.id", current_build, sizeof(current_build));
    }
    if (mock_fp) {
        snprintf(current_fp, sizeof(current_fp), "%s", mock_fp);
    } else {
        get_android_prop("ro.build.fingerprint", current_fp, sizeof(current_fp));
    }

    char active_slot[16], inactive_slot[16];
    compute_slots(raw_slot, active_slot, inactive_slot);
    if (!active_slot[0] || !inactive_slot[0]) {
        emit_prepare_result(0, "unable to determine active/inactive A/B slot",
                            inactive_slot, "", "", "", "");
        return 1;
    }

    char active_boot_path[512], inactive_boot_path[512];
    if (mock_active_boot) {
        snprintf(active_boot_path, sizeof(active_boot_path), "%s", mock_active_boot);
    } else {
        (void)resolve_boot_block_path(active_slot, active_boot_path, sizeof(active_boot_path));
    }
    if (mock_inactive_boot) {
        snprintf(inactive_boot_path, sizeof(inactive_boot_path), "%s", mock_inactive_boot);
    } else {
        (void)resolve_boot_block_path(inactive_slot, inactive_boot_path, sizeof(inactive_boot_path));
    }
    const char *target_boot_path = out_boot_override ? out_boot_override : inactive_boot_path;

    /* 1. Inspect both boot_active and boot_inactive */
    BootInfo active_info, inactive_info;
    if (inspect_boot_image(active_boot_path, &active_info) < 0) {
        char msg[256];
        snprintf(msg, sizeof(msg), "active boot invalid: %s", active_info.error);
        emit_prepare_result(0, msg, inactive_slot, "", "", "", "");
        return 1;
    }
    if (inspect_boot_image(inactive_boot_path, &inactive_info) < 0) {
        char msg[256];
        snprintf(msg, sizeof(msg), "inactive boot invalid: %s", inactive_info.error);
        emit_prepare_result(0, msg, inactive_slot, "", active_info.kmi, "", "");
        return 1;
    }

    OtaMeta meta;
    parse_ota_metadata(meta_path, &meta);
    UpdateEngineLogInfo uelog;
    parse_update_engine_logs(ue_log_dir, &uelog);

    int ota_staged = 0;
    char staged_build[128];
    detect_staged_ota(&active_info, &inactive_info, &meta, &uelog,
                      current_fp, current_build, &ota_staged, staged_build);
    if (staged_build[0] == '\0') {
        if (inactive_info.patch_level[0] != '\0') {
            snprintf(staged_build, sizeof(staged_build), "OTA-%s", inactive_info.patch_level);
        } else {
            snprintf(staged_build, sizeof(staged_build), "slot%s", inactive_slot);
        }
    }

    /* 2. Fail-closed KernelSU verification on active kernel */
    if (!active_info.has_ksu) {
        emit_prepare_result(0, "active kernel does not contain KernelSU marker (refusing to flash)",
                            inactive_slot, staged_build, active_info.kmi, "", "");
        return 1;
    }

    /* 3. Fail-closed KMI verification unless --force */
    if (active_info.kmi[0] == '\0' || inactive_info.kmi[0] == '\0') {
        if (!force) {
            char msg[256];
            snprintf(msg, sizeof(msg), "unable to extract KMI string (active='%s', inactive='%s')",
                     active_info.kmi, inactive_info.kmi);
            emit_prepare_result(0, msg, inactive_slot, staged_build, active_info.kmi, "", "");
            return 1;
        }
    } else if (strcmp(active_info.kmi, inactive_info.kmi) != 0 && !force) {
        char msg[256];
        snprintf(msg, sizeof(msg), "KMI mismatch: active='%s' != inactive='%s' (use --force to override)",
                 active_info.kmi, inactive_info.kmi);
        emit_prepare_result(0, msg, inactive_slot, staged_build, active_info.kmi, "", "");
        return 1;
    }

    /* 4. Compute clean repacked Boot Image v4 layout (strips signature & stale AVB footer) */
    uint64_t new_kernel_aligned = ota_align4096_u64(active_info.kernel_size);
    uint64_t new_ramdisk_aligned = ota_align4096_u64(inactive_info.ramdisk_size);
    uint64_t new_v4_size = (uint64_t)BOOT_PAGE_SIZE + new_kernel_aligned + new_ramdisk_aligned;

    /* Determine target type and partition size limit */
    int target_is_blk = 0;
    uint64_t target_capacity = 0;
    struct stat target_st;
    if (stat(target_boot_path, &target_st) == 0 && S_ISBLK(target_st.st_mode)) {
        int probe_fd = open(target_boot_path, O_RDONLY);
        if (probe_fd < 0 || get_fd_size(probe_fd, &target_capacity, &target_is_blk) < 0) {
            if (probe_fd >= 0) close(probe_fd);
            emit_prepare_result(0, "failed to query target block partition size",
                                inactive_slot, staged_build, active_info.kmi, "", "");
            return 1;
        }
        close(probe_fd);
        if (new_v4_size > target_capacity) {
            char msg[256];
            snprintf(msg, sizeof(msg), "repacked boot (%llu B) exceeds partition capacity (%llu B)",
                     (unsigned long long)new_v4_size, (unsigned long long)target_capacity);
            emit_prepare_result(0, msg, inactive_slot, staged_build, active_info.kmi, "", "");
            return 1;
        }
    } else if (!out_boot_override && inactive_info.is_blk) {
        target_is_blk = 1;
        target_capacity = inactive_info.total_size;
        if (new_v4_size > target_capacity) {
            char msg[256];
            snprintf(msg, sizeof(msg), "repacked boot (%llu B) exceeds inactive partition (%llu B)",
                     (unsigned long long)new_v4_size, (unsigned long long)target_capacity);
            emit_prepare_result(0, msg, inactive_slot, staged_build, active_info.kmi, "", "");
            return 1;
        }
    }

    uint64_t total_write_size = new_v4_size;
    if (target_is_blk && target_capacity > total_write_size) {
        total_write_size = target_capacity;
    } else if (!target_is_blk && pad_size_override > 0) {
        if (pad_size_override < new_v4_size) {
            emit_prepare_result(0, "--pad-size is smaller than repacked v4 image",
                                inactive_slot, staged_build, active_info.kmi, "", "");
            return 1;
        }
        total_write_size = pad_size_override;
    }

    /* 5. Back up unmodified boot_<inactive> (never overwrite existing stock backup) */
    const char *slot_name = (inactive_slot[0] == '_') ? (inactive_slot + 1) : inactive_slot;
    char safe_build[128];
    sanitize_filename_part(staged_build, safe_build, sizeof(safe_build));
    char backup_path[512];
    snprintf(backup_path, sizeof(backup_path), "%s/boot_%s_%s.img",
             backup_dir, slot_name, safe_build);

    char bak_err[256];
    bak_err[0] = '\0';
    if (backup_boot_if_missing(inactive_boot_path, backup_path,
                               inactive_info.total_size, bak_err, sizeof(bak_err)) < 0) {
        emit_prepare_result(0, bak_err, inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    /* 6. Read inactive v4 header from unmodified backup (safe even if overwriting in-place
     *    or re-running ota-prepare idempotently on an already-prepared slot!) */
    uint8_t new_hdr[BOOT_PAGE_SIZE];
    int bak_fd = open(backup_path, O_RDONLY);
    if (bak_fd < 0) {
        emit_prepare_result(0, "failed to open verified backup for repack",
                            inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }
    if (read_exact_at(bak_fd, 0, new_hdr, sizeof(new_hdr)) < 0 ||
        memcmp(new_hdr, BOOT_MAGIC, BOOT_MAGIC_SIZE) != 0 ||
        patcher_rd32le(new_hdr + 40) != 4u) {
        close(bak_fd);
        emit_prepare_result(0, "failed to read valid v4 header from backup",
                            inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    uint32_t bak_kernel_size = patcher_rd32le(new_hdr + 8);
    uint32_t bak_ramdisk_size = patcher_rd32le(new_hdr + 12);
    uint64_t bak_ramdisk_off = (uint64_t)BOOT_PAGE_SIZE + ota_align4096_u64(bak_kernel_size);
    uint64_t bak_v4_end = bak_ramdisk_off + ota_align4096_u64(bak_ramdisk_size);

    uint64_t bak_size = 0;
    if (get_fd_size(bak_fd, &bak_size, NULL) < 0) {
        close(bak_fd);
        emit_prepare_result(0, "failed to stat verified backup for AVB inspection",
                            inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    /* Inspect stock backup for Qualcomm ABL-required AVB0 vbmeta block + AVBf footer.
     * Standard AOSP AvbFooter (64 B at partition end, big-endian):
     *   [0..3]   magic "AVBf"
     *   [4..7]   version_major (uint32 BE)
     *   [8..11]  version_minor (uint32 BE)
     *   [12..19] original_image_size (uint64 BE)
     *   [20..27] vbmeta_offset (uint64 BE)
     *   [28..35] vbmeta_size (uint64 BE)
     *   [36..63] reserved[28]
     */
    int has_avbf_footer = 0;
    uint8_t avbf_footer[64];
    int has_avb0 = 0;
    uint8_t *avb0_buf = NULL;
    uint64_t avb_orig_off = 0;
    uint64_t avb_alloc_sz = 0;

    if (bak_size >= (uint64_t)BOOT_PAGE_SIZE + 64u &&
        read_exact_at(bak_fd, bak_size - 64u, avbf_footer, sizeof(avbf_footer)) == 0 &&
        memcmp(avbf_footer, "AVBf", 4u) == 0) {
        uint64_t f_vbmeta_off = ota_rd64be(avbf_footer + 20);
        uint64_t f_vbmeta_sz = ota_rd64be(avbf_footer + 28);
        uint64_t footer_limit = bak_size - 64u;
        if (f_vbmeta_sz > 0u && f_vbmeta_sz <= 65536u &&
            f_vbmeta_off >= (uint64_t)BOOT_PAGE_SIZE &&
            (f_vbmeta_off % (uint64_t)BOOT_PAGE_SIZE) == 0u &&
            f_vbmeta_off <= footer_limit &&
            f_vbmeta_sz <= footer_limit - f_vbmeta_off) {
            uint64_t alloc = ota_align4096_u64(f_vbmeta_sz);
            uint64_t read_sz = (alloc <= footer_limit - f_vbmeta_off) ? alloc : f_vbmeta_sz;
            uint8_t *cand = (uint8_t *)calloc(1u, (size_t)alloc);
            if (!cand) {
                close(bak_fd);
                emit_prepare_result(0, "out of memory reading stock AVB0 vbmeta",
                                    inactive_slot, staged_build, active_info.kmi, backup_path, "");
                return 1;
            }
            if (read_exact_at(bak_fd, f_vbmeta_off, cand, (size_t)read_sz) == 0 &&
                memcmp(cand, "AVB0", 4u) == 0) {
                avb0_buf = cand;
                has_avb0 = 1;
                has_avbf_footer = 1;
                avb_orig_off = f_vbmeta_off;
                avb_alloc_sz = alloc;
            } else {
                free(cand);
            }
        }
    }

    /* Fallback for non-padded images carrying an AVB0 page right after v4 payload (no AVBf) */
    if (!has_avb0 && bak_size >= bak_v4_end + (uint64_t)BOOT_PAGE_SIZE) {
        uint8_t *cand = (uint8_t *)malloc(BOOT_PAGE_SIZE);
        if (!cand) {
            close(bak_fd);
            emit_prepare_result(0, "out of memory probing stock AVB0 page",
                                inactive_slot, staged_build, active_info.kmi, backup_path, "");
            return 1;
        }
        if (read_exact_at(bak_fd, bak_v4_end, cand, BOOT_PAGE_SIZE) == 0 &&
            memcmp(cand, "AVB0", 4u) == 0) {
            avb0_buf = cand;
            has_avb0 = 1;
            avb_orig_off = bak_v4_end;
            avb_alloc_sz = (uint64_t)BOOT_PAGE_SIZE;
        } else {
            free(cand);
        }
    }

    /* Recompute v4 size against backup's authoritative ramdisk_size */
    new_ramdisk_aligned = ota_align4096_u64(bak_ramdisk_size);
    new_v4_size = (uint64_t)BOOT_PAGE_SIZE + new_kernel_aligned + new_ramdisk_aligned;

    /* Fail-closed invariant (mirrors package_boot.py computed <= FIXED_VBMETA):
     * never allow active kernel + ramdisk to overrun stock's AVB0 vbmeta offset. */
    if (has_avb0 && new_v4_size > avb_orig_off) {
        char msg[256];
        snprintf(msg, sizeof(msg),
                 "repacked boot v4 payload (0x%llx B) exceeds stock AVB0 vbmeta offset (0x%llx)",
                 (unsigned long long)new_v4_size, (unsigned long long)avb_orig_off);
        free(avb0_buf);
        close(bak_fd);
        emit_prepare_result(0, msg, inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    uint64_t min_write_size = new_v4_size;
    if (has_avb0) {
        uint64_t avb_end = avb_orig_off + avb_alloc_sz;
        min_write_size = has_avbf_footer ? (avb_end + 64u) : avb_end;
    }

    if (target_is_blk && min_write_size > target_capacity) {
        free(avb0_buf);
        close(bak_fd);
        emit_prepare_result(0, "repacked boot + AVB metadata exceeds partition capacity",
                            inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    total_write_size = min_write_size;
    if (target_is_blk && target_capacity > total_write_size) {
        total_write_size = target_capacity;
    } else if (!target_is_blk && pad_size_override > 0) {
        if (pad_size_override < min_write_size) {
            free(avb0_buf);
            close(bak_fd);
            emit_prepare_result(0, "--pad-size is smaller than repacked v4 + AVB layout",
                                inactive_slot, staged_build, active_info.kmi, backup_path, "");
            return 1;
        }
        total_write_size = pad_size_override;
    } else if (!target_is_blk && has_avbf_footer && bak_size >= min_write_size) {
        /* Preserve full stock partition image size in dry-run file mode so AVBf stays at EOF-64 */
        total_write_size = bak_size;
    }

    /* Preserve inactive boot's os_version/patch_level, ramdisk_size, header_size,
     * reserved, header_version==4, cmdline; update kernel_size & zero signature_size. */
    patcher_wr32le(new_hdr + 8, active_info.kernel_size);
    patcher_wr32le(new_hdr + BOOT_SIG_SIZE_OFF, 0u);
    if (BOOT_HDR_V4_MIN_SIZE < BOOT_PAGE_SIZE) {
        memset(new_hdr + BOOT_HDR_V4_MIN_SIZE, 0, BOOT_PAGE_SIZE - BOOT_HDR_V4_MIN_SIZE);
    }

    /* Ensure parent directory exists for regular file target */
    char write_path[4096];
    int use_tmp_rename = 0;
    if (!target_is_blk) {
        const char *slash = strrchr(target_boot_path, '/');
        if (slash && slash > target_boot_path) {
            size_t dlen = (size_t)(slash - target_boot_path);
            if (dlen < 4096u) {
                char dir[4096];
                memcpy(dir, target_boot_path, dlen);
                dir[dlen] = '\0';
                (void)patcher_mkdir_p(dir, 0755);
            }
        }
        int wn = snprintf(write_path, sizeof(write_path), "%s.tmp.%ld",
                          target_boot_path, (long)getpid());
        if (wn <= 0 || (size_t)wn >= sizeof(write_path)) {
            free(avb0_buf);
            close(bak_fd);
            emit_prepare_result(0, "output boot path too long",
                                inactive_slot, staged_build, active_info.kmi, backup_path, "");
            return 1;
        }
        use_tmp_rename = 1;
    } else {
        snprintf(write_path, sizeof(write_path), "%s", target_boot_path);
    }

    int act_fd = open(active_boot_path, O_RDONLY);
    if (act_fd < 0) {
        free(avb0_buf);
        close(bak_fd);
        emit_prepare_result(0, "failed to open active boot for kernel extraction",
                            inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    /* On Android A/B devices (e.g. axrpuck), update_engine marks boot_<inactive> read-only
     * via BLKROSET=1, which causes open(O_RDWR) to fail with EROFS until cleared on an O_RDONLY fd. */
    int blk_was_ro = 0;
    int blk_cleared_ro = 0;
#ifdef __linux__
    if (target_is_blk) {
        int ro_fd = open(write_path, O_RDONLY);
        if (ro_fd >= 0) {
            if (ioctl(ro_fd, BLKROGET, &blk_was_ro) == 0 && blk_was_ro != 0) {
                int ro_zero = 0;
                if (ioctl(ro_fd, BLKROSET, &ro_zero) < 0) {
                    int saved = errno;
                    close(ro_fd);
                    free(avb0_buf);
                    close(act_fd);
                    close(bak_fd);
                    char msg[256];
                    snprintf(msg, sizeof(msg),
                             "failed to clear BLKROSET on %s: %s",
                             write_path, strerror(saved));
                    emit_prepare_result(0, msg, inactive_slot, staged_build,
                                        active_info.kmi, backup_path, "");
                    return 1;
                }
                blk_cleared_ro = 1;
            }
            close(ro_fd);
        }
    }
#endif

    int out_fd = target_is_blk
        ? open(write_path, O_RDWR)
        : open(write_path, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (out_fd < 0) {
        int saved = errno;
#ifdef __linux__
        if (blk_cleared_ro) {
            int ro_fd = open(write_path, O_RDONLY);
            if (ro_fd >= 0) {
                (void)ioctl(ro_fd, BLKROSET, &blk_was_ro);
                close(ro_fd);
            }
        }
#endif
        char msg[256];
        snprintf(msg, sizeof(msg), "failed to open target boot for writing: %s", strerror(saved));
        free(avb0_buf);
        close(act_fd);
        close(bak_fd);
        emit_prepare_result(0, msg, inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    const size_t io_sz = 512u * 1024u;
    uint8_t *io_buf = (uint8_t *)malloc(io_sz);
    uint8_t *zero_buf = (uint8_t *)calloc(1u, io_sz);
    if (!io_buf || !zero_buf) {
        free(io_buf);
        free(zero_buf);
        free(avb0_buf);
#ifdef __linux__
        if (blk_cleared_ro) (void)ioctl(out_fd, BLKROSET, &blk_was_ro);
#endif
        close(out_fd);
        close(act_fd);
        close(bak_fd);
        if (use_tmp_rename) unlink(write_path);
        emit_prepare_result(0, "out of memory during repack",
                            inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    OtaSha256 write_sha;
    ota_sha256_init(&write_sha);
    int werr = 0;
    int write_errno = 0;
    const char *wstep = "";

    /* (a) 4096-byte v4 header */
    if (write_all(out_fd, new_hdr, sizeof(new_hdr)) < 0) {
        werr = 1; write_errno = errno; wstep = "header";
    } else {
        ota_sha256_update(&write_sha, new_hdr, sizeof(new_hdr));
    }

    /* (b) Active KSU kernel + 4 KiB sector-aligned zero-pad */
    if (!werr && stream_copy_range_aligned4k_hash(act_fd, BOOT_PAGE_SIZE, active_info.kernel_size,
                                                  out_fd, &write_sha, io_buf, io_sz) < 0) {
        werr = 1; write_errno = errno; wstep = "kernel";
    }

    /* (c) Inactive ramdisk (preserved verbatim from backup) + 4 KiB sector-aligned zero-pad */
    if (!werr && bak_ramdisk_size > 0) {
        if (stream_copy_range_aligned4k_hash(bak_fd, bak_ramdisk_off, bak_ramdisk_size,
                                             out_fd, &write_sha, io_buf, io_sz) < 0) {
            werr = 1; write_errno = errno; wstep = "ramdisk";
        }
    }

    /* (d) Preserve Qualcomm ABL AVB0 vbmeta (at BOTH computed_vbmeta AND orig_vbmeta_off)
     *     and verbatim 64-byte AVBf footer at total_write_size - 64 (4 KiB sector-aligned). */
    uint64_t cursor = new_v4_size;
    if (!werr && has_avb0) {
        if (avb_orig_off == cursor) {
            if (write_all(out_fd, avb0_buf, (size_t)avb_alloc_sz) < 0) {
                werr = 1; write_errno = errno; wstep = "avb0_orig";
            } else {
                ota_sha256_update(&write_sha, avb0_buf, (size_t)avb_alloc_sz);
                cursor += avb_alloc_sz;
            }
        } else {
            /* Write computed copy at new_v4_size unless it would collide with avb_orig_off */
            if (avb_orig_off >= cursor + avb_alloc_sz) {
                if (write_all(out_fd, avb0_buf, (size_t)avb_alloc_sz) < 0) {
                    werr = 1; write_errno = errno; wstep = "avb0_computed";
                } else {
                    ota_sha256_update(&write_sha, avb0_buf, (size_t)avb_alloc_sz);
                    cursor += avb_alloc_sz;
                }
            }
            if (!werr && avb_orig_off > cursor) {
                if (stream_write_zeros_hash(avb_orig_off - cursor, out_fd, &write_sha, zero_buf, io_sz) < 0) {
                    werr = 1; write_errno = errno; wstep = "avb0_gap";
                } else {
                    cursor = avb_orig_off;
                }
            }
            if (!werr) {
                if (write_all(out_fd, avb0_buf, (size_t)avb_alloc_sz) < 0) {
                    werr = 1; write_errno = errno; wstep = "avb0_orig";
                } else {
                    ota_sha256_update(&write_sha, avb0_buf, (size_t)avb_alloc_sz);
                    cursor += avb_alloc_sz;
                }
            }
        }
    }

    if (!werr && has_avbf_footer && total_write_size >= cursor + 64u) {
        if (total_write_size >= (uint64_t)BOOT_PAGE_SIZE &&
            (total_write_size % (uint64_t)BOOT_PAGE_SIZE) == 0u &&
            cursor <= total_write_size - (uint64_t)BOOT_PAGE_SIZE) {
            /* Write final 4 KiB page containing AVBf at offset +4032 so every UFS write is 4K-aligned */
            uint64_t last_page_off = total_write_size - (uint64_t)BOOT_PAGE_SIZE;
            if (last_page_off > cursor) {
                if (stream_write_zeros_hash(last_page_off - cursor, out_fd, &write_sha, zero_buf, io_sz) < 0) {
                    werr = 1; write_errno = errno; wstep = "avbf_gap";
                } else {
                    cursor = last_page_off;
                }
            }
            if (!werr) {
                uint8_t tail_page[BOOT_PAGE_SIZE];
                memset(tail_page, 0, sizeof(tail_page));
                memcpy(tail_page + (BOOT_PAGE_SIZE - sizeof(avbf_footer)), avbf_footer, sizeof(avbf_footer));
                if (write_all(out_fd, tail_page, sizeof(tail_page)) < 0) {
                    werr = 1; write_errno = errno; wstep = "avbf_page";
                } else {
                    ota_sha256_update(&write_sha, tail_page, sizeof(tail_page));
                    cursor += sizeof(tail_page);
                }
            }
        } else {
            uint64_t footer_off = total_write_size - 64u;
            if (footer_off > cursor) {
                if (stream_write_zeros_hash(footer_off - cursor, out_fd, &write_sha, zero_buf, io_sz) < 0) {
                    werr = 1; write_errno = errno; wstep = "avbf_gap";
                } else {
                    cursor = footer_off;
                }
            }
            if (!werr) {
                if (write_all(out_fd, avbf_footer, sizeof(avbf_footer)) < 0) {
                    werr = 1; write_errno = errno; wstep = "avbf_footer";
                } else {
                    ota_sha256_update(&write_sha, avbf_footer, sizeof(avbf_footer));
                    cursor += sizeof(avbf_footer);
                }
            }
        }
    }

    if (!werr && total_write_size > cursor) {
        if (stream_write_zeros_hash(total_write_size - cursor, out_fd, &write_sha, zero_buf, io_sz) < 0) {
            werr = 1; write_errno = errno; wstep = "tail_zeros";
        }
    }

    if (!werr && fsync(out_fd) < 0) {
        werr = 1; write_errno = errno; wstep = "fsync";
    }

#ifdef __linux__
    if (blk_cleared_ro) {
        (void)ioctl(out_fd, BLKROSET, &blk_was_ro);
    }
#endif
    (void)blk_was_ro;
    (void)blk_cleared_ro;

    free(io_buf);
    free(zero_buf);
    free(avb0_buf);
    close(act_fd);
    close(bak_fd);
    if (close(out_fd) < 0 && !werr) {
        werr = 1; write_errno = errno; wstep = "close";
    }

    if (werr) {
        if (use_tmp_rename) unlink(write_path);
        char msg[256];
        snprintf(msg, sizeof(msg),
                 "failed while writing repacked boot image (step=%s, errno=%d: %s)",
                 wstep, write_errno, strerror(write_errno));
        emit_prepare_result(0, msg, inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    if (use_tmp_rename && rename(write_path, target_boot_path) < 0) {
        unlink(write_path);
        emit_prepare_result(0, "failed to rename repacked boot image",
                            inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }

    char expected_sha[65], readback_sha[65];
    ota_sha256_final_hex(&write_sha, expected_sha);

    /* 7. Read back from target and verify SHA-256 matches byte-for-byte */
    if (hash_file_prefix(target_boot_path, total_write_size, readback_sha) < 0) {
        emit_prepare_result(0, "failed to read back target boot image for SHA-256 verification",
                            inactive_slot, staged_build, active_info.kmi, backup_path, "");
        return 1;
    }
    if (strcmp(expected_sha, readback_sha) != 0) {
        emit_prepare_result(0, "readback SHA-256 mismatch after writing boot image",
                            inactive_slot, staged_build, active_info.kmi, backup_path, readback_sha);
        return 1;
    }

    /* 8. Persist /data/adb/aurahacks/ota_prepared.json */
    char e_act[64], e_tgt[64], e_bld[256], e_kmi[128], e_bak[1024];
    patcher_json_escape(active_slot, e_act, sizeof(e_act));
    patcher_json_escape(inactive_slot, e_tgt, sizeof(e_tgt));
    patcher_json_escape(staged_build, e_bld, sizeof(e_bld));
    patcher_json_escape(active_info.kmi, e_kmi, sizeof(e_kmi));
    patcher_json_escape(backup_path, e_bak, sizeof(e_bak));

    char prep_json[2048];
    int jn = snprintf(
        prep_json, sizeof(prep_json),
        "{\"ok\":true,\"reason\":\"\",\"active_slot\":\"%s\",\"target_slot\":\"%s\","
        "\"staged_build\":\"%s\",\"kmi\":\"%s\",\"backup_path\":\"%s\","
        "\"written_sha256\":\"%s\",\"timestamp\":%lld}\n",
        e_act, e_tgt, e_bld, e_kmi, e_bak, readback_sha, (long long)time(NULL)
    );
    if (jn <= 0 || (size_t)jn >= sizeof(prep_json) ||
        write_file_atomic(prepared_json_path, (const uint8_t *)prep_json, (size_t)jn, 0644) < 0) {
        emit_prepare_result(0, "boot image verified, but failed to persist ota_prepared.json",
                            inactive_slot, staged_build, active_info.kmi, backup_path, readback_sha);
        return 1;
    }

    emit_prepare_result(1, "", inactive_slot, staged_build, active_info.kmi, backup_path, readback_sha);
    return 0;
}
