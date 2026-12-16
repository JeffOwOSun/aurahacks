#ifndef AURAHACKS_PATCHER_H
#define AURAHACKS_PATCHER_H

#include <errno.h>
#include <fcntl.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>
#if defined(__aarch64__) && defined(__ARM_FEATURE_CRYPTO)
#include <arm_neon.h>
#endif

#define AURAHACKS_PATCHER_VERSION "4.0.0"

/*
 * Subcommand dispatch signatures.
 * Convention: argv[0] is the subcommand name (e.g. "sf", "dpin", "hz",
 * "ota-status", "ota-prepare", "all"), and argv[1..argc-1] are its flags.
 * Return 0 on success, non-zero on failure.
 */
int cmd_sf(int argc, char **argv);
int cmd_dpin(int argc, char **argv);
int cmd_hz(int argc, char **argv);
int cmd_ota_status(int argc, char **argv);
int cmd_ota_prepare(int argc, char **argv);
int cmd_all(int argc, char **argv);

/* Direct buffer entrypoints for unit testing Dec 14 OTA WiredMirror fixes */
int dpin_patch_chi_override_buf(const uint8_t *raw, size_t len,
                                uint8_t **out_buf, size_t *out_len,
                                uint64_t *out_patch_off, int *out_skipped,
                                int *out_already_patched,
                                char *err, size_t err_cap);
int dpin_patch_xr_extensions_jar_buf(const uint8_t *raw, size_t len,
                                     uint8_t **out_buf, size_t *out_len,
                                     uint32_t *out_code_off, int *out_already_patched,
                                     char *err, size_t err_cap);

/* =========================================================================
 * Shared zero-dependency utilities (static inline so standalone unit tests
 * can compile any single *_patcher.c / ota_boot.c without linking main.c).
 * ========================================================================= */

static inline uint32_t patcher_rotr32(uint32_t x, unsigned n) {
    return (x >> n) | (x << (32u - n));
}

static inline uint16_t patcher_rd16le(const uint8_t *p) {
    return (uint16_t)p[0] | ((uint16_t)p[1] << 8);
}

static inline uint32_t patcher_rd32le(const uint8_t *p) {
    return (uint32_t)p[0]
         | ((uint32_t)p[1] << 8)
         | ((uint32_t)p[2] << 16)
         | ((uint32_t)p[3] << 24);
}

static inline uint64_t patcher_rd64le(const uint8_t *p) {
    return (uint64_t)patcher_rd32le(p)
         | ((uint64_t)patcher_rd32le(p + 4) << 32);
}

static inline void patcher_wr16le(uint8_t *p, uint16_t v) {
    p[0] = (uint8_t)(v & 0xffu);
    p[1] = (uint8_t)((v >> 8) & 0xffu);
}

static inline void patcher_wr32le(uint8_t *p, uint32_t v) {
    p[0] = (uint8_t)(v & 0xffu);
    p[1] = (uint8_t)((v >> 8) & 0xffu);
    p[2] = (uint8_t)((v >> 16) & 0xffu);
    p[3] = (uint8_t)((v >> 24) & 0xffu);
}

static inline void patcher_wr64le(uint8_t *p, uint64_t v) {
    patcher_wr32le(p, (uint32_t)(v & 0xffffffffu));
    patcher_wr32le(p + 4, (uint32_t)(v >> 32));
}

static inline void sha256_buf(const uint8_t *data, size_t len, uint8_t out32[32]) {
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
    uint32_t h[8] = {
        0x6a09e667u, 0xbb67ae85u, 0x3c6ef372u, 0xa54ff53au,
        0x510e527fu, 0x9b05688cu, 0x1f83d9abu, 0x5be0cd19u
    };

    uint64_t bit_len = (uint64_t)len * 8u;
    size_t padded_len = ((len + 9u + 63u) / 64u) * 64u;
    size_t full_blocks = len / 64u;

    for (size_t blk = 0; blk < padded_len / 64u; blk++) {
        uint8_t tail_block[64];
        const uint8_t *block;
        if (blk < full_blocks) {
            block = data + blk * 64u;
        } else {
            memset(tail_block, 0, sizeof(tail_block));
            size_t base = blk * 64u;
            if (base < len) {
                size_t rem = len - base;
                memcpy(tail_block, data + base, rem);
                tail_block[rem] = 0x80u;
            } else if (base == len) {
                tail_block[0] = 0x80u;
            }
            if (blk == (padded_len / 64u) - 1u) {
                for (int i = 0; i < 8; i++) {
                    tail_block[56 + i] = (uint8_t)((bit_len >> (56 - 8 * i)) & 0xffu);
                }
            }
            block = tail_block;
        }

        uint32_t w[64];
#if defined(__aarch64__) && defined(__ARM_FEATURE_CRYPTO)
        (void)w;
        uint32x4_t st0 = vld1q_u32(h);
        uint32x4_t st1 = vld1q_u32(h + 4);
        uint32x4_t abcd = st0;
        uint32x4_t efgh = st1;

        uint32x4_t m0 = vreinterpretq_u32_u8(vrev32q_u8(vld1q_u8(block + 0)));
        uint32x4_t m1 = vreinterpretq_u32_u8(vrev32q_u8(vld1q_u8(block + 16)));
        uint32x4_t m2 = vreinterpretq_u32_u8(vrev32q_u8(vld1q_u8(block + 32)));
        uint32x4_t m3 = vreinterpretq_u32_u8(vrev32q_u8(vld1q_u8(block + 48)));

        uint32x4_t tmp, kvec;
#define PATCHER_SHA256_4RNDS(kidx, mv) do { \
            kvec = vaddq_u32((mv), vld1q_u32(K + (kidx))); \
            tmp = abcd; \
            abcd = vsha256hq_u32(abcd, efgh, kvec); \
            efgh = vsha256h2q_u32(efgh, tmp, kvec); \
        } while (0)
#define PATCHER_SHA256_SCHED(a, b, c, d) do { \
            (a) = vsha256su0q_u32((a), (b)); \
            (a) = vsha256su1q_u32((a), (c), (d)); \
        } while (0)

        PATCHER_SHA256_4RNDS(0,  m0); PATCHER_SHA256_SCHED(m0, m1, m2, m3);
        PATCHER_SHA256_4RNDS(4,  m1); PATCHER_SHA256_SCHED(m1, m2, m3, m0);
        PATCHER_SHA256_4RNDS(8,  m2); PATCHER_SHA256_SCHED(m2, m3, m0, m1);
        PATCHER_SHA256_4RNDS(12, m3); PATCHER_SHA256_SCHED(m3, m0, m1, m2);

        PATCHER_SHA256_4RNDS(16, m0); PATCHER_SHA256_SCHED(m0, m1, m2, m3);
        PATCHER_SHA256_4RNDS(20, m1); PATCHER_SHA256_SCHED(m1, m2, m3, m0);
        PATCHER_SHA256_4RNDS(24, m2); PATCHER_SHA256_SCHED(m2, m3, m0, m1);
        PATCHER_SHA256_4RNDS(28, m3); PATCHER_SHA256_SCHED(m3, m0, m1, m2);

        PATCHER_SHA256_4RNDS(32, m0); PATCHER_SHA256_SCHED(m0, m1, m2, m3);
        PATCHER_SHA256_4RNDS(36, m1); PATCHER_SHA256_SCHED(m1, m2, m3, m0);
        PATCHER_SHA256_4RNDS(40, m2); PATCHER_SHA256_SCHED(m2, m3, m0, m1);
        PATCHER_SHA256_4RNDS(44, m3); PATCHER_SHA256_SCHED(m3, m0, m1, m2);

        PATCHER_SHA256_4RNDS(48, m0);
        PATCHER_SHA256_4RNDS(52, m1);
        PATCHER_SHA256_4RNDS(56, m2);
        PATCHER_SHA256_4RNDS(60, m3);

#undef PATCHER_SHA256_4RNDS
#undef PATCHER_SHA256_SCHED

        vst1q_u32(h,     vaddq_u32(st0, abcd));
        vst1q_u32(h + 4, vaddq_u32(st1, efgh));
#else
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

        uint32_t a = h[0], b = h[1], c = h[2], d = h[3];
        uint32_t e = h[4], f = h[5], g = h[6], hh = h[7];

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

        h[0] += a; h[1] += b; h[2] += c; h[3] += d;
        h[4] += e; h[5] += f; h[6] += g; h[7] += hh;
#endif
    }

    for (int i = 0; i < 8; i++) {
        out32[i * 4]     = (uint8_t)((h[i] >> 24) & 0xffu);
        out32[i * 4 + 1] = (uint8_t)((h[i] >> 16) & 0xffu);
        out32[i * 4 + 2] = (uint8_t)((h[i] >> 8) & 0xffu);
        out32[i * 4 + 3] = (uint8_t)(h[i] & 0xffu);
    }
}

static inline void sha256_to_hex(const uint8_t digest[32], char hex65[65]) {
    static const char hx[] = "0123456789abcdef";
    for (int i = 0; i < 32; i++) {
        hex65[i * 2]     = hx[(digest[i] >> 4) & 0xfu];
        hex65[i * 2 + 1] = hx[digest[i] & 0xfu];
    }
    hex65[64] = '\0';
}

static inline void sha256_hex(const uint8_t *data, size_t len, char hex65[65]) {
    uint8_t digest[32];
    sha256_buf(data, len, digest);
    sha256_to_hex(digest, hex65);
}

/*
 * Reads an entire file into a heap-allocated buffer (always NUL-terminated at
 * buf[len] for convenience with text files). Caller frees *out_buf.
 * Returns 0 on success, -1 on error (errno preserved).
 */
static inline int read_entire_file(const char *path, uint8_t **out_buf, size_t *out_len) {
    if (!path || !out_buf || !out_len) {
        errno = EINVAL;
        return -1;
    }
    *out_buf = NULL;
    *out_len = 0;

    int fd = open(path, O_RDONLY);
    if (fd < 0) return -1;

    struct stat st;
    if (fstat(fd, &st) < 0) {
        int saved = errno;
        close(fd);
        errno = saved;
        return -1;
    }

    size_t cap = (S_ISREG(st.st_mode) && st.st_size > 0) ? (size_t)st.st_size : 4096u;
    uint8_t *buf = (uint8_t *)malloc(cap + 1u);
    if (!buf) {
        close(fd);
        errno = ENOMEM;
        return -1;
    }

    size_t total = 0;
    for (;;) {
        if (total == cap) {
            size_t new_cap = cap < 4096u ? 4096u : cap * 2u;
            uint8_t *nb = (uint8_t *)realloc(buf, new_cap + 1u);
            if (!nb) {
                free(buf);
                close(fd);
                errno = ENOMEM;
                return -1;
            }
            buf = nb;
            cap = new_cap;
        }
        ssize_t n = read(fd, buf + total, cap - total);
        if (n < 0) {
            if (errno == EINTR) continue;
            int saved = errno;
            free(buf);
            close(fd);
            errno = saved;
            return -1;
        }
        if (n == 0) break;
        total += (size_t)n;
    }

    close(fd);
    buf[total] = '\0';
    *out_buf = buf;
    *out_len = total;
    return 0;
}

static inline int patcher_mkdir_p(const char *dir, mode_t mode) {
    if (!dir || !*dir) return -1;
    size_t len = strlen(dir);
    if (len >= 4096u) {
        errno = ENAMETOOLONG;
        return -1;
    }
    char tmp[4096];
    memcpy(tmp, dir, len + 1u);
    while (len > 1u && tmp[len - 1u] == '/') {
        tmp[--len] = '\0';
    }
    for (char *p = tmp + 1; *p; p++) {
        if (*p == '/') {
            *p = '\0';
            if (mkdir(tmp, mode) < 0 && errno != EEXIST) return -1;
            *p = '/';
        }
    }
    if (mkdir(tmp, mode) < 0 && errno != EEXIST) return -1;
    return 0;
}

/*
 * Atomically writes buf[0..len) to path via a sibling temp file, fsync, chmod,
 * and rename. Creates parent directories if needed.
 * Returns 0 on success, -1 on error.
 */
static inline int write_file_atomic(const char *path, const uint8_t *buf, size_t len, mode_t mode) {
    if (!path || (!buf && len > 0)) {
        errno = EINVAL;
        return -1;
    }
    const char *slash = strrchr(path, '/');
    if (slash && slash > path) {
        size_t dlen = (size_t)(slash - path);
        if (dlen < 4096u) {
            char dir[4096];
            memcpy(dir, path, dlen);
            dir[dlen] = '\0';
            if (patcher_mkdir_p(dir, 0755) < 0) return -1;
        }
    }

    char tmp_path[4096];
    int pn = snprintf(tmp_path, sizeof(tmp_path), "%s.tmp.%ld", path, (long)getpid());
    if (pn < 0 || (size_t)pn >= sizeof(tmp_path)) {
        errno = ENAMETOOLONG;
        return -1;
    }

    int fd = open(tmp_path, O_WRONLY | O_CREAT | O_TRUNC, mode);
    if (fd < 0) return -1;

    size_t written = 0;
    while (written < len) {
        ssize_t n = write(fd, buf + written, len - written);
        if (n < 0) {
            if (errno == EINTR) continue;
            int saved = errno;
            close(fd);
            unlink(tmp_path);
            errno = saved;
            return -1;
        }
        written += (size_t)n;
    }

    if (fsync(fd) < 0) {
        int saved = errno;
        close(fd);
        unlink(tmp_path);
        errno = saved;
        return -1;
    }
    if (fchmod(fd, mode) < 0) {
        int saved = errno;
        close(fd);
        unlink(tmp_path);
        errno = saved;
        return -1;
    }
    if (close(fd) < 0) {
        int saved = errno;
        unlink(tmp_path);
        errno = saved;
        return -1;
    }
    if (rename(tmp_path, path) < 0) {
        int saved = errno;
        unlink(tmp_path);
        errno = saved;
        return -1;
    }
    return 0;
}

static inline int sha256_file_hex(const char *path, char hex65[65]) {
    uint8_t *buf = NULL;
    size_t len = 0;
    if (read_entire_file(path, &buf, &len) < 0) return -1;
    sha256_hex(buf, len, hex65);
    free(buf);
    return 0;
}

/*
 * Escapes an arbitrary C string for safe inclusion inside JSON double quotes.
 */
static inline void patcher_json_escape(const char *in, char *out, size_t out_cap) {
    if (!out || out_cap == 0) return;
    if (!in) {
        out[0] = '\0';
        return;
    }
    size_t o = 0;
    for (const unsigned char *p = (const unsigned char *)in; *p && o + 1 < out_cap; p++) {
        unsigned char c = *p;
        if (c == '"' || c == '\\') {
            if (o + 2 >= out_cap) break;
            out[o++] = '\\';
            out[o++] = (char)c;
        } else if (c == '\n') {
            if (o + 2 >= out_cap) break;
            out[o++] = '\\';
            out[o++] = 'n';
        } else if (c == '\r') {
            if (o + 2 >= out_cap) break;
            out[o++] = '\\';
            out[o++] = 'r';
        } else if (c == '\t') {
            if (o + 2 >= out_cap) break;
            out[o++] = '\\';
            out[o++] = 't';
        } else if (c < 0x20u) {
            if (o + 6 >= out_cap) break;
            o += (size_t)snprintf(out + o, out_cap - o, "\\u%04x", (unsigned)c);
        } else {
            out[o++] = (char)c;
        }
    }
    out[o] = '\0';
}

#endif /* AURAHACKS_PATCHER_H */
