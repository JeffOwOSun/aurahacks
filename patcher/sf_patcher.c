/*
 * AuraHacks v4.0 Pure-C On-Device SpaceFlinger ELF64 ARM64 Patcher
 *
 * Dynamically resolves required external callees (.plt stubs via ADRP+LDR GOT
 * -> .rela.plt -> .dynsym plus local .dynsym functions) and locates hook sites
 * inside exported .dynsym parent functions with ZERO hardcoded virtual addresses,
 * verifies per-plugin struct-offset & calling-convention ABI invariants, refuses
 * double-patching, supports decoupled plugins (`--enable curved|input|curved,input`)
 * with automatic single-plugin fail-closed fallback, and emits a clean 4KB-aligned
 * RX PT_LOAD cave + zero-initialized .bss extension.
 */

#include "patcher.h"
#include "../spaceflinger_mods/sf_pic_manifest.h"

#include <stdarg.h>
#include <stdbool.h>
#include <time.h>

/* =========================================================================
 * ELF64 Constants & Structures (zero external <elf.h> dependency for macOS)
 * ========================================================================= */

#define ELF_PT_LOAD         1u
#define ELF_PT_DYNAMIC      2u
#define ELF_PT_NOTE         4u
#define ELF_PT_GNU_PROPERTY 0x6474e553u

#define ELF_PF_X            1u
#define ELF_PF_W            2u
#define ELF_PF_R            4u

#define ELF_SHT_STRTAB      3u
#define ELF_SHT_RELA        4u
#define ELF_SHT_DYNSYM      11u

#define ELF_DT_NULL         0
#define ELF_DT_PLTRELSZ     2
#define ELF_DT_HASH         4
#define ELF_DT_STRTAB       5
#define ELF_DT_SYMTAB       6
#define ELF_DT_STRSZ        10
#define ELF_DT_SYMENT       11
#define ELF_DT_JMPREL       23
#define ELF_DT_GNU_HASH     0x6ffffef5LL

#define ELF_EM_AARCH64      183u
#define MAX_PHDRS           64u

typedef struct {
    uint32_t p_type;
    uint32_t p_flags;
    uint64_t p_offset;
    uint64_t p_vaddr;
    uint64_t p_paddr;
    uint64_t p_filesz;
    uint64_t p_memsz;
    uint64_t p_align;
} Elf64Phdr;

/* Open-addressing hash map: string key -> uint64_t value (+ size) */
typedef struct {
    const char *key;
    uint64_t val;
    uint64_t size;
    uint64_t hash;
} StrMapSlot;

typedef struct {
    StrMapSlot *slots;
    size_t cap; /* power of 2 */
    size_t count;
} StrMap;

/* Open-addressing hash map: uint64_t key (GOT VA) -> const char * (symbol name) */
typedef struct {
    uint64_t key;
    const char *val;
    uint8_t used;
} U64MapSlot;

typedef struct {
    U64MapSlot *slots;
    size_t cap; /* power of 2 */
    size_t count;
} U64Map;

typedef struct {
    uint8_t *buf;
    size_t len;
    uint64_t e_phoff;
    uint16_t e_phentsize;
    uint16_t e_phnum;
    uint64_t e_shoff;
    uint16_t e_shentsize;
    uint16_t e_shnum;
    uint16_t e_shstrndx;
    Elf64Phdr phdrs[MAX_PHDRS];

    uint64_t dynsym_off, dynsym_size, dynsym_ent;
    uint64_t dynstr_off, dynstr_size;
    uint64_t relaplt_off, relaplt_size, relaplt_ent;
    uint64_t plt_va, plt_off, plt_size;
    bool has_plt_section;

    StrMap dynsym_map;   /* defined symbol name -> (st_value, st_size) */
    U64Map got_to_sym;   /* rela.plt r_offset -> symbol name */
    StrMap plt_map;      /* symbol name -> .plt stub VA */
} ElfCtx;

typedef struct {
    uint8_t bit;         /* SF_PLUGIN_CURVED or SF_PLUGIN_INPUT */
    const char *name;    /* "curved" or "input" */
    bool requested;
    bool ok;
    int callees_resolved;
    int hooks_matched;
    int hooks_patched;
    int abi_checks;
    bool abi_passed;
    char reason[384];
} PluginEval;

/* =========================================================================
 * Hash Map Helpers
 * ========================================================================= */

static uint64_t fnv1a_str(const char *s) {
    uint64_t h = 14695981039346656037ULL;
    for (const unsigned char *p = (const unsigned char *)s; *p; p++) {
        h ^= (uint64_t)*p;
        h *= 1099511628211ULL;
    }
    return h ? h : 1ULL;
}

static size_t next_pow2(size_t n) {
    size_t p = 64u;
    while (p < n) p <<= 1;
    return p;
}

static bool strmap_init(StrMap *m, size_t expected) {
    memset(m, 0, sizeof(*m));
    m->cap = next_pow2(expected * 2u + 16u);
    m->slots = (StrMapSlot *)calloc(m->cap, sizeof(StrMapSlot));
    return m->slots != NULL;
}

static void strmap_free(StrMap *m) {
    free(m->slots);
    memset(m, 0, sizeof(*m));
}

static bool strmap_grow(StrMap *m) {
    size_t new_cap = m->cap * 2u;
    StrMapSlot *ns = (StrMapSlot *)calloc(new_cap, sizeof(StrMapSlot));
    if (!ns) return false;
    size_t mask = new_cap - 1u;
    for (size_t i = 0; i < m->cap; i++) {
        if (!m->slots[i].key) continue;
        size_t idx = (size_t)m->slots[i].hash & mask;
        while (ns[idx].key) idx = (idx + 1u) & mask;
        ns[idx] = m->slots[i];
    }
    free(m->slots);
    m->slots = ns;
    m->cap = new_cap;
    return true;
}

static bool strmap_put(StrMap *m, const char *key, uint64_t val, uint64_t size) {
    if ((m->count + 1u) * 10u >= m->cap * 7u) {
        if (!strmap_grow(m)) return false;
    }
    uint64_t h = fnv1a_str(key);
    size_t mask = m->cap - 1u;
    size_t idx = (size_t)h & mask;
    while (m->slots[idx].key) {
        if (m->slots[idx].hash == h && strcmp(m->slots[idx].key, key) == 0) {
            return true; /* keep first defined entry */
        }
        idx = (idx + 1u) & mask;
    }
    m->slots[idx].key = key;
    m->slots[idx].val = val;
    m->slots[idx].size = size;
    m->slots[idx].hash = h;
    m->count++;
    return true;
}

static const StrMapSlot *strmap_get(const StrMap *m, const char *key) {
    if (!m->slots || !key) return NULL;
    uint64_t h = fnv1a_str(key);
    size_t mask = m->cap - 1u;
    size_t idx = (size_t)h & mask;
    while (m->slots[idx].key) {
        if (m->slots[idx].hash == h && strcmp(m->slots[idx].key, key) == 0) {
            return &m->slots[idx];
        }
        idx = (idx + 1u) & mask;
    }
    return NULL;
}

/*
 * Wildcard fallback for Abseil inline-namespace version tags (`absl12lts_YYYYMMDD`).
 * Only matches if the prefix before `absl12lts_` and suffix after `absl12lts_XXXXXXXX`
 * match EXACTLY ONE entry in the map (never ambiguous).
 */
static const StrMapSlot *strmap_get_absl_fallback(const StrMap *m, const char *key) {
    const StrMapSlot *exact = strmap_get(m, key);
    if (exact) return exact;

    const char *tag = strstr(key, "absl12lts_");
    if (!tag) return NULL;
    const char *after = tag + 10; /* past "absl12lts_" */
    while (*after >= '0' && *after <= '9') after++;
    size_t prefix_len = (size_t)(tag - key) + 10u; /* include "absl12lts_" */
    size_t suffix_len = strlen(after);

    const StrMapSlot *found = NULL;
    size_t matches = 0;
    for (size_t i = 0; i < m->cap; i++) {
        const char *k = m->slots[i].key;
        if (!k) continue;
        if (strncmp(k, key, prefix_len) != 0) continue;
        const char *p = k + prefix_len;
        if (*p < '0' || *p > '9') continue;
        while (*p >= '0' && *p <= '9') p++;
        if (strlen(p) == suffix_len && strcmp(p, after) == 0) {
            found = &m->slots[i];
            matches++;
        }
    }
    return (matches == 1u) ? found : NULL;
}

static bool u64map_init(U64Map *m, size_t expected) {
    memset(m, 0, sizeof(*m));
    m->cap = next_pow2(expected * 2u + 16u);
    m->slots = (U64MapSlot *)calloc(m->cap, sizeof(U64MapSlot));
    return m->slots != NULL;
}

static void u64map_free(U64Map *m) {
    free(m->slots);
    memset(m, 0, sizeof(*m));
}

static uint64_t hash_u64(uint64_t x) {
    x ^= x >> 30;
    x *= 0xbf58476d1ce4e5b9ULL;
    x ^= x >> 27;
    x *= 0x94d049bb133111ebULL;
    x ^= x >> 31;
    return x;
}

static bool u64map_put(U64Map *m, uint64_t key, const char *val) {
    if ((m->count + 1u) * 10u >= m->cap * 7u) {
        size_t new_cap = m->cap * 2u;
        U64MapSlot *ns = (U64MapSlot *)calloc(new_cap, sizeof(U64MapSlot));
        if (!ns) return false;
        size_t mask = new_cap - 1u;
        for (size_t i = 0; i < m->cap; i++) {
            if (!m->slots[i].used) continue;
            size_t idx = (size_t)hash_u64(m->slots[i].key) & mask;
            while (ns[idx].used) idx = (idx + 1u) & mask;
            ns[idx] = m->slots[i];
        }
        free(m->slots);
        m->slots = ns;
        m->cap = new_cap;
    }
    size_t mask = m->cap - 1u;
    size_t idx = (size_t)hash_u64(key) & mask;
    while (m->slots[idx].used) {
        if (m->slots[idx].key == key) {
            m->slots[idx].val = val;
            return true;
        }
        idx = (idx + 1u) & mask;
    }
    m->slots[idx].key = key;
    m->slots[idx].val = val;
    m->slots[idx].used = 1;
    m->count++;
    return true;
}

static const char *u64map_get(const U64Map *m, uint64_t key) {
    if (!m->slots) return NULL;
    size_t mask = m->cap - 1u;
    size_t idx = (size_t)hash_u64(key) & mask;
    while (m->slots[idx].used) {
        if (m->slots[idx].key == key) return m->slots[idx].val;
        idx = (idx + 1u) & mask;
    }
    return NULL;
}

/* =========================================================================
 * ARM64 Encoding / Decoding Helpers
 * ========================================================================= */

static inline uint64_t align_up64(uint64_t v, uint64_t a) {
    return (v + a - 1u) & ~(a - 1u);
}

static bool encode_branch26(uint32_t opcode_base, uint64_t pc, uint64_t target, uint32_t *out) {
    int64_t diff = (int64_t)target - (int64_t)pc;
    if ((diff & 3LL) != 0) return false;
    if (diff < -(1LL << 27) || diff >= (1LL << 27)) return false;
    *out = opcode_base | (((uint32_t)(diff >> 2)) & 0x03FFFFFFu);
    return true;
}

static bool encode_b(uint64_t pc, uint64_t target, uint32_t *out) {
    return encode_branch26(0x14000000u, pc, target, out);
}

static bool encode_bl(uint64_t pc, uint64_t target, uint32_t *out) {
    return encode_branch26(0x94000000u, pc, target, out);
}

static bool decode_bl_target(uint64_t pc, uint32_t insn, uint64_t *out_target) {
    if ((insn & 0xFC000000u) != 0x94000000u) return false;
    int32_t imm26 = (int32_t)(insn & 0x03FFFFFFu);
    if (imm26 & (1 << 25)) imm26 |= (int32_t)0xFC000000u;
    *out_target = (uint64_t)((int64_t)pc + ((int64_t)imm26 << 2));
    return true;
}

static bool decode_plt_adrp_ldr(uint64_t pc, uint32_t i0, uint32_t i1, uint64_t *out_got_va) {
    /* ADRP x16, #page */
    if ((i0 & 0x9F00001Fu) != 0x90000010u) return false;
    /* LDR x17, [x16, #pimm] */
    if ((i1 & 0xFFC003FFu) != 0xF9400211u) return false;
    uint32_t immlo = (i0 >> 29) & 0x3u;
    uint32_t immhi = (i0 >> 5) & 0x7FFFFu;
    int64_t imm21 = (int64_t)((immhi << 2) | immlo);
    if (imm21 & (1LL << 20)) imm21 -= (1LL << 21);
    uint64_t page = (pc & ~0xFFFULL) + (uint64_t)(imm21 << 12);
    uint64_t imm12_scaled = (uint64_t)(((i1 >> 10) & 0xFFFu) * 8u);
    *out_got_va = page + imm12_scaled;
    return true;
}

static inline int32_t sign_ext9(uint32_t v) {
    v &= 0x1FFu;
    return (v & 0x100u) ? (int32_t)(v | 0xFFFFFE00u) : (int32_t)v;
}

static inline int32_t sign_ext7(uint32_t v) {
    v &= 0x7Fu;
    return (v & 0x40u) ? (int32_t)(v | 0xFFFFFF80u) : (int32_t)v;
}

/* =========================================================================
 * ELF64 Parsing & Symbol/PLT Resolution
 * ========================================================================= */

static void set_err(char *err, size_t err_cap, const char *fmt, ...) {
    if (!err || err_cap == 0) return;
    va_list ap;
    va_start(ap, fmt);
    vsnprintf(err, err_cap, fmt, ap);
    va_end(ap);
}

static bool va_to_file_off(const ElfCtx *e, uint64_t va, uint64_t *out_off) {
    for (uint16_t i = 0; i < e->e_phnum; i++) {
        const Elf64Phdr *ph = &e->phdrs[i];
        if (ph->p_type != ELF_PT_LOAD) continue;
        if (va >= ph->p_vaddr && va < ph->p_vaddr + ph->p_filesz) {
            uint64_t off = ph->p_offset + (va - ph->p_vaddr);
            if (off < e->len) {
                *out_off = off;
                return true;
            }
        }
    }
    return false;
}

static bool read_insn_at_va(const ElfCtx *e, uint64_t va, uint32_t *out_insn) {
    uint64_t off = 0;
    if (!va_to_file_off(e, va, &off) || off + 4u > e->len) return false;
    *out_insn = patcher_rd32le(e->buf + off);
    return true;
}

static void elf_free(ElfCtx *e) {
    strmap_free(&e->dynsym_map);
    u64map_free(&e->got_to_sym);
    strmap_free(&e->plt_map);
}

static bool elf_parse_headers_and_tables(ElfCtx *e, char *err, size_t err_cap) {
    if (e->len < 64u) {
        set_err(err, err_cap, "input file too small (%zu bytes)", e->len);
        return false;
    }
    if (memcmp(e->buf, "\x7f""ELF", 4) != 0 || e->buf[4] != 2 || e->buf[5] != 1) {
        set_err(err, err_cap, "expected 64-bit little-endian ELF");
        return false;
    }
    uint16_t e_machine = patcher_rd16le(e->buf + 18);
    if (e_machine != ELF_EM_AARCH64) {
        set_err(err, err_cap, "unexpected ELF machine=%u (expected EM_AARCH64=183)", e_machine);
        return false;
    }

    e->e_phoff     = patcher_rd64le(e->buf + 32);
    e->e_shoff     = patcher_rd64le(e->buf + 40);
    e->e_phentsize = patcher_rd16le(e->buf + 54);
    e->e_phnum     = patcher_rd16le(e->buf + 56);
    e->e_shentsize = patcher_rd16le(e->buf + 58);
    e->e_shnum     = patcher_rd16le(e->buf + 60);
    e->e_shstrndx  = patcher_rd16le(e->buf + 62);

    if (e->e_phentsize != 56u || e->e_phnum == 0 || e->e_phnum > MAX_PHDRS) {
        set_err(err, err_cap, "invalid ELF PHDR table (entsize=%u, num=%u)",
                e->e_phentsize, e->e_phnum);
        return false;
    }
    if (e->e_phoff + (uint64_t)e->e_phnum * 56u > e->len) {
        set_err(err, err_cap, "ELF PHDR table out of bounds");
        return false;
    }

    for (uint16_t i = 0; i < e->e_phnum; i++) {
        const uint8_t *p = e->buf + e->e_phoff + (uint64_t)i * 56u;
        e->phdrs[i].p_type   = patcher_rd32le(p + 0);
        e->phdrs[i].p_flags  = patcher_rd32le(p + 4);
        e->phdrs[i].p_offset = patcher_rd64le(p + 8);
        e->phdrs[i].p_vaddr  = patcher_rd64le(p + 16);
        e->phdrs[i].p_paddr  = patcher_rd64le(p + 24);
        e->phdrs[i].p_filesz = patcher_rd64le(p + 32);
        e->phdrs[i].p_memsz  = patcher_rd64le(p + 40);
        e->phdrs[i].p_align  = patcher_rd64le(p + 48);
    }

    /* Primary path: parse section headers (.dynsym, .dynstr, .rela.plt, .plt) */
    if (e->e_shoff != 0 && e->e_shentsize == 64u && e->e_shnum > 0 &&
        e->e_shstrndx < e->e_shnum &&
        e->e_shoff + (uint64_t)e->e_shnum * 64u <= e->len) {
        const uint8_t *shstr_hdr = e->buf + e->e_shoff + (uint64_t)e->e_shstrndx * 64u;
        uint64_t shstr_off = patcher_rd64le(shstr_hdr + 24);
        uint64_t shstr_sz  = patcher_rd64le(shstr_hdr + 32);

        if (shstr_off + shstr_sz <= e->len) {
            for (uint16_t i = 0; i < e->e_shnum; i++) {
                const uint8_t *sh = e->buf + e->e_shoff + (uint64_t)i * 64u;
                uint32_t sh_name    = patcher_rd32le(sh + 0);
                uint32_t sh_type    = patcher_rd32le(sh + 4);
                uint64_t sh_addr    = patcher_rd64le(sh + 16);
                uint64_t sh_offset  = patcher_rd64le(sh + 24);
                uint64_t sh_size    = patcher_rd64le(sh + 32);
                uint64_t sh_entsize = patcher_rd64le(sh + 56);
                if (sh_name >= shstr_sz) continue;
                const char *sname = (const char *)(e->buf + shstr_off + sh_name);
                if (sh_type == ELF_SHT_DYNSYM && strcmp(sname, ".dynsym") == 0) {
                    e->dynsym_off = sh_offset;
                    e->dynsym_size = sh_size;
                    e->dynsym_ent = sh_entsize ? sh_entsize : 24u;
                } else if (sh_type == ELF_SHT_STRTAB && strcmp(sname, ".dynstr") == 0) {
                    e->dynstr_off = sh_offset;
                    e->dynstr_size = sh_size;
                } else if (sh_type == ELF_SHT_RELA && strcmp(sname, ".rela.plt") == 0) {
                    e->relaplt_off = sh_offset;
                    e->relaplt_size = sh_size;
                    e->relaplt_ent = sh_entsize ? sh_entsize : 24u;
                } else if (strcmp(sname, ".plt") == 0) {
                    e->plt_va = sh_addr;
                    e->plt_off = sh_offset;
                    e->plt_size = sh_size;
                    e->has_plt_section = true;
                }
            }
        }
    }

    /* Fallback path: PT_DYNAMIC (DT_SYMTAB / DT_STRTAB / DT_JMPREL / DT_GNU_HASH) */
    if (e->dynsym_size == 0 || e->dynstr_size == 0 || e->relaplt_size == 0) {
        const Elf64Phdr *dyn = NULL;
        for (uint16_t i = 0; i < e->e_phnum; i++) {
            if (e->phdrs[i].p_type == ELF_PT_DYNAMIC) {
                dyn = &e->phdrs[i];
                break;
            }
        }
        if (dyn && dyn->p_offset + dyn->p_filesz <= e->len) {
            uint64_t dt_symtab = 0, dt_strtab = 0, dt_strsz = 0, dt_syment = 24;
            uint64_t dt_jmprel = 0, dt_pltrelsz = 0, dt_hash = 0, dt_gnu_hash = 0;
            for (uint64_t off = 0; off + 16u <= dyn->p_filesz; off += 16u) {
                int64_t tag = (int64_t)patcher_rd64le(e->buf + dyn->p_offset + off);
                uint64_t val = patcher_rd64le(e->buf + dyn->p_offset + off + 8u);
                if (tag == ELF_DT_NULL) break;
                switch (tag) {
                    case ELF_DT_SYMTAB:   dt_symtab = val; break;
                    case ELF_DT_STRTAB:   dt_strtab = val; break;
                    case ELF_DT_STRSZ:    dt_strsz = val; break;
                    case ELF_DT_SYMENT:   dt_syment = val; break;
                    case ELF_DT_JMPREL:   dt_jmprel = val; break;
                    case ELF_DT_PLTRELSZ: dt_pltrelsz = val; break;
                    case ELF_DT_HASH:     dt_hash = val; break;
                    case ELF_DT_GNU_HASH: dt_gnu_hash = val; break;
                    default: break;
                }
            }
            if (e->dynstr_size == 0 && dt_strtab && dt_strsz) {
                uint64_t foff = 0;
                if (va_to_file_off(e, dt_strtab, &foff) && foff + dt_strsz <= e->len) {
                    e->dynstr_off = foff;
                    e->dynstr_size = dt_strsz;
                }
            }
            if (e->relaplt_size == 0 && dt_jmprel && dt_pltrelsz) {
                uint64_t foff = 0;
                if (va_to_file_off(e, dt_jmprel, &foff) && foff + dt_pltrelsz <= e->len) {
                    e->relaplt_off = foff;
                    e->relaplt_size = dt_pltrelsz;
                    e->relaplt_ent = 24u;
                }
            }
            if (e->dynsym_size == 0 && dt_symtab && dt_syment == 24u) {
                uint64_t sym_off = 0;
                if (va_to_file_off(e, dt_symtab, &sym_off)) {
                    uint64_t nsyms = 0;
                    if (dt_hash) {
                        uint64_t hoff = 0;
                        if (va_to_file_off(e, dt_hash, &hoff) && hoff + 8u <= e->len) {
                            nsyms = patcher_rd32le(e->buf + hoff + 4u);
                        }
                    } else if (dt_gnu_hash) {
                        uint64_t ghoff = 0;
                        if (va_to_file_off(e, dt_gnu_hash, &ghoff) && ghoff + 16u <= e->len) {
                            uint32_t nbuckets = patcher_rd32le(e->buf + ghoff + 0);
                            uint32_t symoffset = patcher_rd32le(e->buf + ghoff + 4);
                            uint32_t bloom_sz = patcher_rd32le(e->buf + ghoff + 8);
                            uint64_t buckets_off = ghoff + 16u + (uint64_t)bloom_sz * 8u;
                            uint64_t chains_off = buckets_off + (uint64_t)nbuckets * 4u;
                            if (chains_off <= e->len) {
                                uint32_t max_sym = symoffset;
                                for (uint32_t b = 0; b < nbuckets; b++) {
                                    uint32_t sidx = patcher_rd32le(e->buf + buckets_off + (uint64_t)b * 4u);
                                    if (sidx > max_sym) max_sym = sidx;
                                }
                                if (max_sym >= symoffset) {
                                    uint64_t ci = chains_off + (uint64_t)(max_sym - symoffset) * 4u;
                                    while (ci + 4u <= e->len) {
                                        uint32_t chain = patcher_rd32le(e->buf + ci);
                                        max_sym++;
                                        if (chain & 1u) break;
                                        ci += 4u;
                                    }
                                }
                                nsyms = max_sym;
                            }
                        }
                    }
                    if (nsyms == 0 && e->dynstr_off > sym_off) {
                        nsyms = (e->dynstr_off - sym_off) / 24u;
                    }
                    if (nsyms > 0 && sym_off + nsyms * 24u <= e->len) {
                        e->dynsym_off = sym_off;
                        e->dynsym_size = nsyms * 24u;
                        e->dynsym_ent = 24u;
                    }
                }
            }
        }
    }

    if (e->dynsym_size == 0 || e->dynstr_size == 0 || e->relaplt_size == 0) {
        set_err(err, err_cap, "missing dynamic symbol/relocation tables (.dynsym/.dynstr/.rela.plt)");
        return false;
    }
    if (e->dynsym_off + e->dynsym_size > e->len ||
        e->dynstr_off + e->dynstr_size > e->len ||
        e->relaplt_off + e->relaplt_size > e->len) {
        set_err(err, err_cap, "dynamic tables exceed ELF file size");
        return false;
    }

    /* Index .dynsym */
    size_t nsyms = (size_t)(e->dynsym_size / e->dynsym_ent);
    size_t nrelas = (size_t)(e->relaplt_size / e->relaplt_ent);
    if (!strmap_init(&e->dynsym_map, nsyms) ||
        !u64map_init(&e->got_to_sym, nrelas) ||
        !strmap_init(&e->plt_map, nrelas)) {
        set_err(err, err_cap, "out of memory allocating symbol hash tables");
        return false;
    }

    const char *dynstr = (const char *)(e->buf + e->dynstr_off);
    for (size_t i = 0; i < nsyms; i++) {
        const uint8_t *sym = e->buf + e->dynsym_off + i * e->dynsym_ent;
        uint32_t st_name  = patcher_rd32le(sym + 0);
        uint64_t st_value = patcher_rd64le(sym + 8);
        uint64_t st_size  = patcher_rd64le(sym + 16);
        if (st_name >= e->dynstr_size || st_value == 0) continue;
        const char *name = dynstr + st_name;
        if (!*name) continue;
        if (!strmap_put(&e->dynsym_map, name, st_value, st_size)) {
            set_err(err, err_cap, "out of memory indexing .dynsym");
            return false;
        }
    }

    /* Index .rela.plt: GOT slot VA -> symbol name */
    for (size_t i = 0; i < nrelas; i++) {
        const uint8_t *r = e->buf + e->relaplt_off + i * e->relaplt_ent;
        uint64_t r_offset = patcher_rd64le(r + 0);
        uint64_t r_info   = patcher_rd64le(r + 8);
        uint32_t sym_idx  = (uint32_t)(r_info >> 32);
        if ((size_t)sym_idx >= nsyms) continue;
        const uint8_t *sym = e->buf + e->dynsym_off + (size_t)sym_idx * e->dynsym_ent;
        uint32_t st_name = patcher_rd32le(sym + 0);
        if (st_name >= e->dynstr_size) continue;
        const char *name = dynstr + st_name;
        if (!*name) continue;
        if (!u64map_put(&e->got_to_sym, r_offset, name)) {
            set_err(err, err_cap, "out of memory indexing .rela.plt");
            return false;
        }
    }

    /* Scan .plt (or RX PT_LOAD fallback if section headers stripped) for ADRP+LDR stubs */
    uint64_t scan_va = 0, scan_off = 0, scan_sz = 0, start_pos = 0;
    if (e->has_plt_section && e->plt_off + e->plt_size <= e->len && e->plt_size >= 48u) {
        scan_va = e->plt_va;
        scan_off = e->plt_off;
        scan_sz = e->plt_size;
        start_pos = 32u; /* skip PLT0 header */
    } else {
        for (uint16_t i = 0; i < e->e_phnum; i++) {
            if (e->phdrs[i].p_type == ELF_PT_LOAD && (e->phdrs[i].p_flags & ELF_PF_X)) {
                scan_va = e->phdrs[i].p_vaddr;
                scan_off = e->phdrs[i].p_offset;
                scan_sz = e->phdrs[i].p_filesz;
                start_pos = 0u;
                break;
            }
        }
    }
    if (scan_sz < 16u || scan_off + scan_sz > e->len) {
        set_err(err, err_cap, "could not locate executable .plt region");
        return false;
    }

    const uint8_t *pbase = e->buf + scan_off;
    for (uint64_t pos = start_pos; pos + 16u <= scan_sz; pos += 4u) {
        uint32_t i0 = patcher_rd32le(pbase + pos);
        uint32_t i1 = patcher_rd32le(pbase + pos + 4u);
        uint64_t got_va = 0;
        if (!decode_plt_adrp_ldr(scan_va + pos, i0, i1, &got_va)) continue;

        /* Confirm PLT stub ends with ADD x16 + BR x17 */
        uint32_t i2 = patcher_rd32le(pbase + pos + 8u);
        uint32_t i3 = patcher_rd32le(pbase + pos + 12u);
        if ((i2 & 0xFFC003FFu) != 0x91000210u || i3 != 0xD61F0220u) continue;

        const char *sym_name = u64map_get(&e->got_to_sym, got_va);
        if (!sym_name) continue;

        uint64_t stub_va = scan_va + pos;
        if (pos >= 4u) {
            uint32_t prev = patcher_rd32le(pbase + pos - 4u);
            if (prev == 0xD503245Fu || prev == 0xD50324DFu) { /* bti c / bti jc */
                stub_va -= 4u;
            }
        }
        if (!strmap_put(&e->plt_map, sym_name, stub_va, 0)) {
            set_err(err, err_cap, "out of memory indexing .plt stubs");
            return false;
        }
    }

    if (e->plt_map.count == 0) {
        set_err(err, err_cap, "decoded 0 PLT stubs from ELF");
        return false;
    }
    return true;
}

/* =========================================================================
 * Dynamic 20-Hook Matcher
 * ========================================================================= */

typedef enum {
    HM_PRECOMP_CLAMP = 0,
    HM_BL_UNIQUE,
    HM_BL_NEXT_CBZ_X0,
    HM_BL_PREV_MOV_W1_NONZERO,
    HM_BLR_X8_ONGOING,
    HM_BLR_X8_HOVER
} HookMatchKind;

typedef struct {
    enum SfHookId id;
    const char *parent_sym;
    HookMatchKind kind;
    const char *target_plt_sym; /* NULL for PRECOMP / BLR_X8 */
} HookSpec;

static const HookSpec kHookSpecs[SF_PIC_NUM_ENTRIES] = {
    {
        SF_HOOK_PRECOMP,
        "_ZN12spaceflinger28PrecompositedPanelController6UpdateERKN3imp9FrameTimeE",
        HM_PRECOMP_CLAMP,
        NULL
    },
    {
        SF_HOOK_MESH,
        "_ZN12spaceflinger13PanelRenderer10UpdateMeshEi",
        HM_BL_UNIQUE,
        "_ZN12spaceflinger20CreateSplitPanelMeshERN3imp11MeshFactoryERKNS_20SplitPanelMeshConfigE"
    },
    {
        SF_HOOK_COLLIDER,
        "_ZN12spaceflinger13PanelCollider15HasIntersectionERKN7android4LineEbPfS5_PNS1_7details5TVec3IfEES9_Pb",
        HM_BL_UNIQUE,
        "_ZN7android23hasRayInputIntersectionERKNS_4LineERKNS_7details6TMat44IfEERKNS3_5TVec3IfEEfbPfSC_PS9_SD_"
    },
    {
        SF_HOOK_UPDATE,
        "_ZN12spaceflinger13PanelRenderer6UpdateERKN3imp9FrameTimeE",
        HM_BL_NEXT_CBZ_X0,
        "_ZNK3imp12MeshRenderer17GetPrimitiveCountEv"
    },
    {
        SF_HOOK_CLAP,
        "_ZN12spaceflinger17AxrifInputManager18updateSourceStatesERKNSt3__16vectorIN3imp16InputActionEventENS1_9allocatorIS4_EEEE",
        HM_BL_UNIQUE,
        "Axrif_UpdateHandsSourceState"
    },
    {
        SF_HOOK_INPUT,
        "_ZN12spaceflinger22InputTransitionManager6UpdateERKNSt3__16vectorIN3imp16InputActionEventENS1_9allocatorIS4_EEEERNS2_IPNS_11InputDeviceENS5_ISB_EEEE",
        HM_BL_UNIQUE,
        "_ZN12spaceflinger22InputTransitionManager22HandleInputModeChangesEv"
    },
    {
        SF_HOOK_HANDDRAW,
        "_ZN2ix6moohan5sysui4Hand6UpdateERKN3imp9FrameTimeE",
        HM_BL_PREV_MOV_W1_NONZERO,
        "_ZN2ix6moohan5sysui12HandRenderer11SetDrawModeENS1_17HandRendererState8DrawModeE"
    },
    {
        SF_HOOK_GNAV,
        "_ZN12spaceflinger22GestureNavigationInput11updateStateEv",
        HM_BL_UNIQUE,
        "_ZN12spaceflinger22GestureNavigationInput18getIsGnavDisplayedERKN2ix6moohan5sysui26IOpenXrHandTrackingActions11HandActionsE"
    },
    {
        SF_HOOK_WM_ONGOING,
        "_ZN12spaceflinger15InputDispatcher22dispatchOngoingGestureERKN7android13XRMotionEvent7PointerENS1_3gui17XRInputDeviceTypeERKNS_9TargetHitESA_NS1_20MotionClassificationE",
        HM_BLR_X8_ONGOING,
        "_ZN12spaceflinger10getCpmNodeERKNS_9TargetHitE"
    },
    {
        SF_HOOK_WM_HOVER,
        "_ZN12spaceflinger15InputDispatcher29dispatchWithoutOngoingGestureERKN7android13XRMotionEvent7PointerENS1_3gui17XRInputDeviceTypeEbRKNS_9TargetHitENS1_20MotionClassificationE",
        HM_BLR_X8_HOVER,
        NULL
    },
    {
        SF_HOOK_MOUSE,
        "_ZN12spaceflinger17AxrifInputManager18updateSourceStatesERKNSt3__16vectorIN3imp16InputActionEventENS1_9allocatorIS4_EEEE",
        HM_BL_UNIQUE,
        "Axrif_UpdateMouseSourceState"
    },
    {
        SF_HOOK_LASER,
        "_ZN2ix6moohan5sysui13MousePlatform6UpdateERKN3imp9FrameTimeE",
        HM_BL_UNIQUE,
        "_ZN2ix6moohan5sysui13MousePlatform22UpdatePositionAndScaleERKNS1_12InputActions12RaycastStateE"
    },
    {
        SF_HOOK_HIGHLIGHT,
        "_ZN2ix6moohan5sysui15HighlightVisual6UpdateERKN3imp9FrameTimeE",
        HM_BL_UNIQUE,
        "_ZNK3imp9FrameTime15GetDeltaSecondsEv"
    },
    {
        SF_HOOK_RC_UPDATE,
        "_ZN2ix6moohan5sysui16ReformController6UpdateERKN3imp9FrameTimeE",
        HM_BL_UNIQUE,
        "_ZN2ix6moohan5sysui15HighlightVisual17SetHighlightStateENS1_20HighlightVisualState11RenderStateE"
    },
    {
        SF_HOOK_SET_OPTIONS,
        "_ZN12spaceflinger13ReformHandler10SetOptionsERKN7android3gui11NodeUpdates13ReformOptionsE",
        HM_BL_UNIQUE,
        "_ZN2ix6moohan5sysui15HighlightVisual24SetCurvatureRadiusMetersEf"
    },
    {
        SF_HOOK_RC_STATE,
        "_ZN2ix6moohan5sysui16ReformController21GetCurrentRenderStateERKNSt3__18optionalIN3imp13GenericRayHitIfEEEE",
        HM_BL_UNIQUE,
        "_ZNK3imp4Node19LocalFromWorldPointERKN8filament4math7details5TVec3IfEE"
    },
    {
        SF_HOOK_RC_CURSOR,
        "_ZN2ix6moohan5sysui16ReformController20UpdateCursorPositionERKNSt3__18optionalIN3imp13GenericRayHitIfEEEE",
        HM_BL_UNIQUE,
        "_ZNK3imp4Node19LocalFromWorldPointERKN8filament4math7details5TVec3IfEE"
    },
    {
        SF_HOOK_VKB_LAYOUT,
        "_ZN2ix6moohan5sysui15VkbLayoutHelper23ApplyHeadRelativeLayoutERKN7android3gui11NodeUpdates22TransformUpdateRequestERKN8filament4math7details5TVec3IfEEN3imp10NodeHandleE",
        HM_BL_UNIQUE,
        "_ZN2ix6moohan5sysui15VkbLayoutHelper22ApplyUserOffsetIfValidERN3imp9TransformIfffEERKS5_RKNS3_15ComponentHandleINS1_18NodeDistanceScalerEEE"
    },
    {
        SF_HOOK_REFORM_UPDATE,
        "_ZN12spaceflinger13ReformHandler6UpdateERKN3imp9FrameTimeE",
        HM_BL_UNIQUE,
        "_ZN12spaceflinger13ReformHandler34MaybeUpdatePositionFromWallPinningERKN3imp9FrameTimeE"
    },
    {
        SF_HOOK_FREEFORM_MIN_DIST,
        "_ZN2ix6moohan5sysui19FreeformPositioning23ComputeUpdatedMoveStateERKN3imp10GenericRayIfEES7_RKNS2_9MoveStateE",
        HM_BL_UNIQUE,
        "_ZNK2ix6moohan5sysui19FreeformPositioning39ComputeRayDepthTranslationMetersInSceneERKN3imp10GenericRayIfEES7_RKN8filament4math7details6TMat44IfEESE_"
    }
};

static bool find_hook_site(const ElfCtx *e, const HookSpec *spec,
                           uint64_t *out_hook_va, char *err, size_t err_cap) {
    const StrMapSlot *fn = strmap_get_absl_fallback(&e->dynsym_map, spec->parent_sym);
    if (!fn || fn->val == 0 || fn->size < 8u) {
        set_err(err, err_cap, "hook %s: parent symbol not found in .dynsym (%s)",
                SF_HOOK_IDS[spec->id], spec->parent_sym);
        return false;
    }

    uint64_t fn_va = fn->val;
    uint64_t fn_sz = fn->size;
    uint64_t fn_off = 0;
    if (!va_to_file_off(e, fn_va, &fn_off) || fn_off + fn_sz > e->len) {
        set_err(err, err_cap, "hook %s: parent function 0x%llx+0x%llx outside file",
                SF_HOOK_IDS[spec->id], (unsigned long long)fn_va, (unsigned long long)fn_sz);
        return false;
    }

    uint64_t target_plt_va = 0;
    if (spec->target_plt_sym) {
        const StrMapSlot *plt = strmap_get_absl_fallback(&e->plt_map, spec->target_plt_sym);
        if (!plt) {
            set_err(err, err_cap, "hook %s: target PLT symbol not found (%s)",
                    SF_HOOK_IDS[spec->id], spec->target_plt_sym);
            return false;
        }
        target_plt_va = plt->val;
    }

    const uint8_t *code = e->buf + fn_off;
    uint64_t matched_va = 0;
    int match_count = 0;

    for (uint64_t off = 0; off + 4u <= fn_sz; off += 4u) {
        uint64_t pc = fn_va + off;
        uint32_t insn = patcher_rd32le(code + off);
        bool hit = false;

        switch (spec->kind) {
            case HM_PRECOMP_CLAMP:
                if (off + 24u <= fn_sz && insn == 0x7140067Fu) {
                    uint32_t i1 = patcher_rd32le(code + off + 4u);
                    uint32_t i2 = patcher_rd32le(code + off + 8u);
                    uint32_t i3 = patcher_rd32le(code + off + 12u);
                    uint32_t i4 = patcher_rd32le(code + off + 16u);
                    uint32_t i5 = patcher_rd32le(code + off + 20u);
                    /* cmp w19,#0x1000; b.gt; cmp w22,#0x1000; b.ge; mov w23,w22; mov w24,w19 */
                    if ((i1 & 0xFF00001Fu) == 0x5400000Cu &&
                        i2 == 0x714006DFu &&
                        (i3 & 0xFF00001Fu) == 0x5400000Au &&
                        i4 == 0x2A1603F7u &&
                        i5 == 0x2A1303F8u) {
                        hit = true;
                    }
                }
                break;

            case HM_BL_UNIQUE: {
                uint64_t bl_t = 0;
                if (decode_bl_target(pc, insn, &bl_t) && bl_t == target_plt_va) {
                    hit = true;
                }
                break;
            }

            case HM_BL_NEXT_CBZ_X0: {
                uint64_t bl_t = 0;
                if (off + 8u <= fn_sz && decode_bl_target(pc, insn, &bl_t) && bl_t == target_plt_va) {
                    uint32_t next = patcher_rd32le(code + off + 4u);
                    if ((next & 0xFF00001Fu) == 0xB4000000u) { /* cbz x0, ... */
                        hit = true;
                    }
                }
                break;
            }

            case HM_BL_PREV_MOV_W1_NONZERO: {
                uint64_t bl_t = 0;
                if (off >= 4u && decode_bl_target(pc, insn, &bl_t) && bl_t == target_plt_va) {
                    uint32_t prev = patcher_rd32le(code + off - 4u);
                    /* mov w1, w<rm> where rm != wzr (31) */
                    if ((prev & 0xFFE0FFFFu) == 0x2A0003E1u && prev != 0x2A1F03E1u) {
                        hit = true;
                    }
                }
                break;
            }

            case HM_BLR_X8_ONGOING:
                if (insn == 0xD63F0100u && off >= 8u && off + 12u <= fn_sz) {
                    uint32_t m2 = patcher_rd32le(code + off - 8u);
                    uint32_t m1 = patcher_rd32le(code + off - 4u);
                    uint32_t rn = (m2 >> 5) & 31u;
                    /* ldr x8, [x<rn>] (vtable ptr); ldr x8, [x8, #0x18] (addPointer slot) */
                    if ((m2 & 0xFFFFFC1Fu) == 0xF9400008u && rn != 0u && rn != 8u && rn != 31u &&
                        m1 == 0xF9400D08u) {
                        bool has_cpm = false;
                        for (uint64_t k = 4u; k <= 16u && off + k + 4u <= fn_sz; k += 4u) {
                            uint64_t t = 0;
                            if (decode_bl_target(pc + k, patcher_rd32le(code + off + k), &t) &&
                                t == target_plt_va) {
                                has_cpm = true;
                                break;
                            }
                        }
                        if (has_cpm) hit = true;
                    }
                }
                break;

            case HM_BLR_X8_HOVER:
                if (insn == 0xD63F0100u && off >= 8u && off + 8u <= fn_sz) {
                    uint32_t m2 = patcher_rd32le(code + off - 8u);
                    uint32_t m1 = patcher_rd32le(code + off - 4u);
                    uint32_t p1 = patcher_rd32le(code + off + 4u);
                    uint32_t rn = (m2 >> 5) & 31u;
                    /* ldr x8, [x<rn>]; ldr x8, [x8, #0x18]; next insn is NOT `mov x1, x0` */
                    if ((m2 & 0xFFFFFC1Fu) == 0xF9400008u && rn != 0u && rn != 8u && rn != 31u &&
                        m1 == 0xF9400D08u && p1 != 0xAA0003E1u) {
                        bool has_w1 = false;
                        uint64_t back_lim = (off >= 36u) ? 36u : off;
                        for (uint64_t k = 8u; k <= back_lim; k += 4u) {
                            uint32_t bi = patcher_rd32le(code + off - k);
                            if ((bi & 0xFFE0FFFFu) == 0x2A0003E1u) {
                                has_w1 = true;
                                break;
                            }
                        }
                        if (has_w1) hit = true;
                    }
                }
                break;
        }

        if (hit) {
            matched_va = pc;
            match_count++;
        }
    }

    if (match_count != 1) {
        set_err(err, err_cap, "hook %s: expected 1 match in %s, found %d",
                SF_HOOK_IDS[spec->id], spec->parent_sym, match_count);
        return false;
    }

    *out_hook_va = matched_va;
    return true;
}

/* =========================================================================
 * Per-Plugin ABI Struct-Offset & Calling-Convention Sanity Verifiers
 *   - SF_PLUGIN_CURVED: 11 invariants
 *   - SF_PLUGIN_INPUT :  5 invariants
 * ========================================================================= */

static bool fn_code_range(const ElfCtx *e, const char *sym,
                          const uint8_t **out_code, uint64_t *out_sz,
                          char *err, size_t err_cap, const char *tag) {
    const StrMapSlot *fn = strmap_get_absl_fallback(&e->dynsym_map, sym);
    if (!fn || fn->val == 0 || fn->size < 8u) {
        set_err(err, err_cap, "abi[%s]: symbol missing (%s)", tag, sym);
        return false;
    }
    uint64_t foff = 0;
    if (!va_to_file_off(e, fn->val, &foff) || foff + fn->size > e->len) {
        set_err(err, err_cap, "abi[%s]: symbol range outside file (%s)", tag, sym);
        return false;
    }
    *out_code = e->buf + foff;
    *out_sz = fn->size;
    return true;
}

static bool scan_prologue_mov_x_from_x(const uint8_t *code, uint64_t sz,
                                       uint32_t expect_rd, uint32_t src_rm) {
    uint64_t lim = sz < 0x80u ? sz : 0x80u;
    uint32_t target = 0xAA0003E0u | ((src_rm & 31u) << 16) | (expect_rd & 31u);
    for (uint64_t off = 0; off + 4u <= lim; off += 4u) {
        if (patcher_rd32le(code + off) == target) return true;
    }
    return false;
}

static int find_prologue_saved_reg_for_x(const uint8_t *code, uint64_t sz, uint32_t src_rm) {
    uint64_t lim = sz < 0x80u ? sz : 0x80u;
    uint32_t mask = 0xFFFFFFE0u;
    uint32_t base = 0xAA0003E0u | ((src_rm & 31u) << 16);
    for (uint64_t off = 0; off + 4u <= lim; off += 4u) {
        uint32_t insn = patcher_rd32le(code + off);
        if ((insn & mask) == base) {
            uint32_t rd = insn & 31u;
            if (rd >= 19u && rd <= 28u) return (int)rd;
        }
    }
    return -1;
}

static bool has_store_at_reg_off(const uint8_t *code, uint64_t sz,
                                 uint32_t rn, int32_t want_off) {
    for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
        uint32_t insn = patcher_rd32le(code + off);
        uint32_t irn = (insn >> 5) & 31u;
        if (irn != rn) continue;

        uint32_t top = insn & 0xFFC00000u;
        if (top == 0x39000000u && (int32_t)((insn >> 10) & 0xFFFu) == want_off) return true;
        if ((top == 0xB9000000u || top == 0xBD000000u) &&
            (int32_t)(((insn >> 10) & 0xFFFu) * 4u) == want_off) return true;
        if ((top == 0xF9000000u || top == 0xFD000000u) &&
            (int32_t)(((insn >> 10) & 0xFFFu) * 8u) == want_off) return true;
        if (top == 0x3D800000u &&
            (int32_t)(((insn >> 10) & 0xFFFu) * 16u) == want_off) return true;
        if ((top == 0x29000000u || top == 0x2D000000u) &&
            sign_ext7((insn >> 15) & 0x7Fu) * 4 == want_off) return true;
        uint32_t utop = insn & 0xFFE00C00u;
        if ((utop == 0x38000000u || utop == 0xB8000000u || utop == 0xF8000000u ||
             utop == 0xBC000000u || utop == 0xFC000000u || utop == 0x3C800000u) &&
            sign_ext9((insn >> 12) & 0x1FFu) == want_off) return true;
    }
    return false;
}

static bool has_load_at_reg_off(const uint8_t *code, uint64_t sz,
                                uint32_t rn, int32_t want_off) {
    for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
        uint32_t insn = patcher_rd32le(code + off);
        uint32_t irn = (insn >> 5) & 31u;
        if (irn != rn) continue;

        uint32_t top = insn & 0xFFC00000u;
        if (top == 0x39400000u && (int32_t)((insn >> 10) & 0xFFFu) == want_off) return true;
        if ((top == 0xB9400000u || top == 0xBD400000u) &&
            (int32_t)(((insn >> 10) & 0xFFFu) * 4u) == want_off) return true;
        if ((top == 0xF9400000u || top == 0xFD400000u) &&
            (int32_t)(((insn >> 10) & 0xFFFu) * 8u) == want_off) return true;
        if (top == 0x3DC00000u &&
            (int32_t)(((insn >> 10) & 0xFFFu) * 16u) == want_off) return true;
        uint32_t utop = insn & 0xFFE00C00u;
        if ((utop == 0x38400000u || utop == 0xB8400000u || utop == 0xF8400000u ||
             utop == 0xBC400000u || utop == 0xFC400000u || utop == 0x3CC00000u) &&
            sign_ext9((insn >> 12) & 0x1FFu) == want_off) return true;
    }
    return false;
}

static bool verify_abi_curved(const ElfCtx *e, int *out_passed,
                              char *err, size_t err_cap) {
    int passed = 0;
    const uint8_t *code = NULL;
    uint64_t sz = 0;

    /* C1. PanelRenderer+0x1b4 (w_m/h_m) + HOOK_MESH caller regs (x20=this, w19=submesh_idx) */
    if (!fn_code_range(e, "_ZN12spaceflinger13PanelRenderer10UpdateMeshEi",
                       &code, &sz, err, err_cap, "PanelRenderer+0x1b4")) return false;
    {
        bool has_x20 = scan_prologue_mov_x_from_x(code, sz, 20u, 0u);
        bool has_w19 = false;
        for (uint64_t off = 0; off + 4u <= (sz < 0x80u ? sz : 0x80u); off += 4u) {
            if (patcher_rd32le(code + off) == 0x2A0103F3u) { /* mov w19, w1 */
                has_w19 = true;
                break;
            }
        }
        bool has_1b4 = has_load_at_reg_off(code, sz, 20u, 0x1b4) ||
                       has_load_at_reg_off(code, sz, 0u, 0x1b4);
        if (!has_1b4) {
            for (uint64_t off = 0; off + 4u <= sz && !has_1b4; off += 4u) {
                uint32_t insn = patcher_rd32le(code + off);
                if ((insn & 0xFFC00000u) == 0x91000000u) {
                    uint32_t rn = (insn >> 5) & 31u;
                    uint32_t rd = insn & 31u;
                    int32_t imm_a = (int32_t)((insn >> 10) & 0xFFFu);
                    if ((rn == 20u || rn == 0u) && imm_a > 0 && imm_a < 0x1b4) {
                        if (has_load_at_reg_off(code + off, sz - off, rd, 0x1b4 - imm_a)) {
                            has_1b4 = true;
                        }
                    }
                }
            }
        }
        if (!has_x20 || !has_w19 || !has_1b4) {
            set_err(err, err_cap, "abi[PanelRenderer+0x1b4]: failed (x20=%d w19=%d off1b4=%d)",
                    has_x20, has_w19, has_1b4);
            return false;
        }
        passed++;
    }

    /* C2. HighlightVisual+0x4ec (curvature_radius_meters) read & write */
    if (!fn_code_range(e, "_ZN2ix6moohan5sysui15HighlightVisual24SetCurvatureRadiusMetersEf",
                       &code, &sz, err, err_cap, "HighlightVisual+0x4ec")) return false;
    {
        bool rd_4ec = false, wr_4ec = false;
        for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
            uint32_t insn = patcher_rd32le(code + off);
            if ((insn & 0xFFFFFFE0u) == 0xBD44EC00u) rd_4ec = true;
            if (insn == 0xBD04EC00u) wr_4ec = true;
        }
        if (!rd_4ec || !wr_4ec) {
            set_err(err, err_cap, "abi[HighlightVisual+0x4ec]: failed (ldr=%d str=%d)",
                    rd_4ec, wr_4ec);
            return false;
        }
        passed++;
    }

    /* C3. HighlightVisual+0x3a8 (Inside Interceptor Box NodeHandle) */
    if (!fn_code_range(e, "_ZN2ix6moohan5sysui15HighlightVisual5SetupERKN8filament4math7details5TVec2IfEENSt3__18optionalIfEESC_bbf",
                       &code, &sz, err, err_cap, "HighlightVisual+0x3a8")) return false;
    {
        int this_reg = find_prologue_saved_reg_for_x(code, sz, 0u);
        bool has_3a8 = false;
        for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
            uint32_t insn = patcher_rd32le(code + off);
            uint32_t rn = (insn >> 5) & 31u;
            if (this_reg >= 0 && rn != (uint32_t)this_reg) continue;
            if (((insn & 0xFFC00000u) == 0xF9000000u || (insn & 0xFFC00000u) == 0xF9400000u) &&
                (((insn >> 10) & 0xFFFu) * 8u) == 0x3a8u) {
                has_3a8 = true;
                break;
            }
            if ((insn & 0xFFC00000u) == 0x91000000u && ((insn >> 10) & 0xFFFu) == 0x3a8u) {
                has_3a8 = true;
                break;
            }
        }
        if (!has_3a8) {
            set_err(err, err_cap, "abi[HighlightVisual+0x3a8]: interceptor NodeHandle offset not found");
            return false;
        }
        passed++;
    }

    /* C4. ReformController+0xb0 (HighlightVisual*) + HOOK_RC_UPDATE x20=this */
    if (!fn_code_range(e, "_ZN2ix6moohan5sysui16ReformController6UpdateERKN3imp9FrameTimeE",
                       &code, &sz, err, err_cap, "ReformController+0xb0")) return false;
    {
        bool has_x20 = scan_prologue_mov_x_from_x(code, sz, 20u, 0u);
        bool has_b0 = has_load_at_reg_off(code, sz, 0u, 0xb0) ||
                      has_load_at_reg_off(code, sz, 20u, 0xb0);
        if (!has_x20 || !has_b0) {
            set_err(err, err_cap, "abi[ReformController+0xb0]: failed (x20=%d off_b0=%d)",
                    has_x20, has_b0);
            return false;
        }
        passed++;
    }

    /* C5. NodeImpl+0x20 (localScale.x) in HighlightVisual::CursorPatchIntersection */
    if (!fn_code_range(e, "_ZN2ix6moohan5sysui15HighlightVisual23CursorPatchIntersectionEPNS2_5PatchE",
                       &code, &sz, err, err_cap, "NodeImpl+0x20")) return false;
    {
        bool has_20 = false;
        for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
            uint32_t insn = patcher_rd32le(code + off);
            uint32_t rn = (insn >> 5) & 31u;
            if (rn == 31u) continue;
            if ((insn & 0xFFC00000u) == 0xFD400000u && (((insn >> 10) & 0xFFFu) * 8u) == 0x20u) {
                has_20 = true;
                break;
            }
            if ((insn & 0xFFC00000u) == 0xBD400000u && (((insn >> 10) & 0xFFFu) * 4u) == 0x20u) {
                has_20 = true;
                break;
            }
        }
        if (!has_20) {
            set_err(err, err_cap, "abi[NodeImpl+0x20]: localScale.x load at +0x20 not found");
            return false;
        }
        passed++;
    }

    /* C6. HOOK_COLLIDER caller reg x23=this */
    if (!fn_code_range(e, "_ZN12spaceflinger13PanelCollider15HasIntersectionERKN7android4LineEbPfS5_PNS1_7details5TVec3IfEES9_Pb",
                       &code, &sz, err, err_cap, "PanelCollider_x23")) return false;
    if (!scan_prologue_mov_x_from_x(code, sz, 23u, 0u)) {
        set_err(err, err_cap, "abi[PanelCollider_x23]: mov x23, x0 missing");
        return false;
    }
    passed++;

    /* C7. HOOK_UPDATE caller reg x19=this */
    if (!fn_code_range(e, "_ZN12spaceflinger13PanelRenderer6UpdateERKN3imp9FrameTimeE",
                       &code, &sz, err, err_cap, "PanelRendererUpdate_x19")) return false;
    if (!scan_prologue_mov_x_from_x(code, sz, 19u, 0u)) {
        set_err(err, err_cap, "abi[PanelRendererUpdate_x19]: mov x19, x0 missing");
        return false;
    }
    passed++;

    /* C8. HOOK_HIGHLIGHT / HOOK_SET_OPTIONS / HOOK_RC_STATE / HOOK_RC_CURSOR x19=this */
    {
        static const char *const kX19Syms[] = {
            "_ZN2ix6moohan5sysui15HighlightVisual6UpdateERKN3imp9FrameTimeE",
            "_ZN12spaceflinger13ReformHandler10SetOptionsERKN7android3gui11NodeUpdates13ReformOptionsE",
            "_ZN2ix6moohan5sysui16ReformController21GetCurrentRenderStateERKNSt3__18optionalIN3imp13GenericRayHitIfEEEE",
            "_ZN2ix6moohan5sysui16ReformController20UpdateCursorPositionERKNSt3__18optionalIN3imp13GenericRayHitIfEEEE"
        };
        for (size_t i = 0; i < sizeof(kX19Syms) / sizeof(kX19Syms[0]); i++) {
            if (!fn_code_range(e, kX19Syms[i], &code, &sz, err, err_cap, "x19_this")) return false;
            if (!scan_prologue_mov_x_from_x(code, sz, 19u, 0u)) {
                set_err(err, err_cap, "abi[x19_this]: mov x19, x0 missing in %s", kX19Syms[i]);
                return false;
            }
        }
        passed++;
    }

    /* C9. HOOK_REFORM_UPDATE + FollowMode ABI: SetOptions x20=opts, ReformOptions+0x50 -> ReformHandler+0x200, Update x19=this & FollowMode handle +0x88/+0x90 */
    if (!fn_code_range(e, "_ZN12spaceflinger13ReformHandler10SetOptionsERKN7android3gui11NodeUpdates13ReformOptionsE",
                       &code, &sz, err, err_cap, "ReformHandler_FollowMode")) return false;
    {
        bool has_x20_opts = scan_prologue_mov_x_from_x(code, sz, 20u, 1u);
        bool wr_200 = has_store_at_reg_off(code, sz, 19u, 0x200);
        bool rd_200 = has_load_at_reg_off(code, sz, 19u, 0x200);
        bool rd_opt_50 = false;
        for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
            uint32_t insn = patcher_rd32le(code + off);
            /* Normal ldr w/x [x<rn>, #0x50] OR pre-indexed ldr w [x<rn>, #0x50]! */
            uint32_t rn = (insn >> 5) & 31u;
            if (rn == 31u || rn == 19u) continue;
            if ((insn & 0xFFC00000u) == 0xB9400000u && (((insn >> 10) & 0xFFFu) * 4u) == 0x50u) {
                rd_opt_50 = true;
                break;
            }
            if ((insn & 0xFFE00C00u) == 0xB8400C00u && sign_ext9((insn >> 12) & 0x1FFu) == 0x50) {
                rd_opt_50 = true;
                break;
            }
        }
        if (!has_x20_opts || !wr_200 || !rd_200 || !rd_opt_50) {
            set_err(err, err_cap, "abi[ReformHandler_FollowMode]: failed (x20=%d wr200=%d rd200=%d opt50=%d)",
                    has_x20_opts, wr_200, rd_200, rd_opt_50);
            return false;
        }
        if (!fn_code_range(e, "_ZN12spaceflinger13ReformHandler6UpdateERKN3imp9FrameTimeE",
                           &code, &sz, err, err_cap, "ReformHandler_FollowMode")) return false;
        bool upd_x19 = scan_prologue_mov_x_from_x(code, sz, 19u, 0u);
        bool upd_88  = has_load_at_reg_off(code, sz, 19u, 0x88);
        bool upd_90  = has_load_at_reg_off(code, sz, 19u, 0x90);
        if (!upd_x19 || !upd_88 || !upd_90) {
            set_err(err, err_cap, "abi[ReformHandler_FollowMode]: ReformHandler::Update failed (x19=%d off88=%d off90=%d)",
                    upd_x19, upd_88, upd_90);
            return false;
        }
        passed++;
    }

    /* C10. Spatial Tiling & Pill-Drag Pose ABI: ProposeCpmNodeLocalTransform (x8 indirect ret, +0x38) & SetPose (+0x28, Transform +0x00/+0x08/+0x0c) */
    if (!fn_code_range(e, "_ZN12spaceflinger13ReformHandler28ProposeCpmNodeLocalTransformERKN8filament4math7details6TMat44IfEE",
                       &code, &sz, err, err_cap, "ReformHandler_Pose")) return false;
    {
        bool has_x8_ret = find_prologue_saved_reg_for_x(code, sz, 8u) >= 0;
        bool has_cst_38 = has_load_at_reg_off(code, sz, 0u, 0x38);
        if (!has_x8_ret || !has_cst_38) {
            set_err(err, err_cap, "abi[ReformHandler_Pose]: ProposeCpmNodeLocalTransform failed (x8=%d off38=%d)",
                    has_x8_ret, has_cst_38);
            return false;
        }
    }
    if (!fn_code_range(e, "_ZN12spaceflinger13ReformHandler7SetPoseERKN3imp9TransformIfffEE",
                       &code, &sz, err, err_cap, "ReformHandler_Pose")) return false;
    {
        int trs_reg = find_prologue_saved_reg_for_x(code, sz, 1u);
        bool has_node_28 = has_load_at_reg_off(code, sz, 0u, 0x28);
        bool rd_00 = has_load_at_reg_off(code, sz, 1u, 0x00) ||
                     (trs_reg >= 0 && has_load_at_reg_off(code, sz, (uint32_t)trs_reg, 0x00));
        bool rd_08 = has_load_at_reg_off(code, sz, 1u, 0x08) ||
                     (trs_reg >= 0 && has_load_at_reg_off(code, sz, (uint32_t)trs_reg, 0x08));
        bool has_rot_0c = false;
        for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
            uint32_t insn = patcher_rd32le(code + off);
            if ((insn & 0xFFC00000u) == 0x91000000u && ((insn >> 10) & 0xFFFu) == 0x0cu) {
                uint32_t rn = (insn >> 5) & 31u;
                if (rn == 1u || (trs_reg >= 0 && rn == (uint32_t)trs_reg)) {
                    has_rot_0c = true;
                    break;
                }
            }
        }
        if (!has_node_28 || !rd_00 || !rd_08 || !has_rot_0c) {
            set_err(err, err_cap, "abi[ReformHandler_Pose]: SetPose failed (node28=%d rd00=%d rd08=%d rot0c=%d)",
                    has_node_28, rd_00, rd_08, has_rot_0c);
            return false;
        }
        passed++;
    }

    /* C11. Near-Field Direct Poke ABI: FreeformPositioning (+0x40 saddle_curve.min_dist, +0x80 min_distance_, +0x84 max_distance_, x0=this at Hook 20 BL) & ReformOptions (+0x48/+0x4c) */
    {
        static const char *kCmsSym =
            "_ZN2ix6moohan5sysui19FreeformPositioning23ComputeUpdatedMoveStateERKN3imp10GenericRayIfEES7_RKNS2_9MoveStateE";
        static const char *kRayDepthSym =
            "_ZNK2ix6moohan5sysui19FreeformPositioning39ComputeRayDepthTranslationMetersInSceneERKN3imp10GenericRayIfEES7_RKN8filament4math7details6TMat44IfEESE_";
        if (!fn_code_range(e, kCmsSym, &code, &sz, err, err_cap, "FreeformPositioning_MinDist")) return false;
        const StrMapSlot *fn_cms = strmap_get_absl_fallback(&e->dynsym_map, kCmsSym);
        const StrMapSlot *plt_ray = strmap_get_absl_fallback(&e->plt_map, kRayDepthSym);
        int ffp_reg = find_prologue_saved_reg_for_x(code, sz, 0u);
        bool rd_40 = (ffp_reg >= 0) && has_load_at_reg_off(code, sz, (uint32_t)ffp_reg, 0x40);
        bool rd_80 = (ffp_reg >= 0) && has_load_at_reg_off(code, sz, (uint32_t)ffp_reg, 0x80);
        bool rd_84 = (ffp_reg >= 0) && has_load_at_reg_off(code, sz, (uint32_t)ffp_reg, 0x84);
        bool call_x0_this = false;
        if (fn_cms && plt_ray && ffp_reg >= 0) {
            uint32_t mov_x0_ffp = 0xAA0003E0u | (((uint32_t)ffp_reg & 31u) << 16);
            for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
                uint64_t bl_t = 0;
                if (decode_bl_target(fn_cms->val + off, patcher_rd32le(code + off), &bl_t) &&
                    bl_t == plt_ray->val) {
                    uint64_t back_lim = (off >= 24u) ? 24u : off;
                    for (uint64_t k = 4u; k <= back_lim; k += 4u) {
                        if (patcher_rd32le(code + off - k) == mov_x0_ffp) {
                            call_x0_this = true;
                            break;
                        }
                    }
                    break;
                }
            }
        }
        if (ffp_reg < 0 || !rd_40 || !rd_80 || !rd_84 || !call_x0_this) {
            set_err(err, err_cap,
                    "abi[FreeformPositioning_MinDist]: ComputeUpdatedMoveState failed (reg=%d rd40=%d rd80=%d rd84=%d x0this=%d)",
                    ffp_reg, rd_40, rd_80, rd_84, call_x0_this);
            return false;
        }

        if (!fn_code_range(e, "_ZN2ix6moohan5sysui19FreeformPositioning22SetDistanceConstraintsEff",
                           &code, &sz, err, err_cap, "FreeformPositioning_MinDist")) return false;
        int sdc_reg = find_prologue_saved_reg_for_x(code, sz, 0u);
        bool wr_80 = (sdc_reg >= 0) && has_store_at_reg_off(code, sz, (uint32_t)sdc_reg, 0x80);
        bool wr_84 = (sdc_reg >= 0) && has_store_at_reg_off(code, sz, (uint32_t)sdc_reg, 0x84);
        if (sdc_reg < 0 || !wr_80 || !wr_84) {
            set_err(err, err_cap,
                    "abi[FreeformPositioning_MinDist]: SetDistanceConstraints failed (reg=%d wr80=%d wr84=%d)",
                    sdc_reg, wr_80, wr_84);
            return false;
        }

        if (!fn_code_range(e, "_ZN12spaceflinger13ReformHandler10SetOptionsERKN7android3gui11NodeUpdates13ReformOptionsE",
                           &code, &sz, err, err_cap, "FreeformPositioning_MinDist")) return false;
        bool opt_48 = has_load_at_reg_off(code, sz, 20u, 0x48);
        bool opt_4c = has_load_at_reg_off(code, sz, 20u, 0x4c);
        bool ffp_50 = has_load_at_reg_off(code, sz, 19u, 0x50);
        if (!opt_48 || !opt_4c || !ffp_50) {
            set_err(err, err_cap,
                    "abi[FreeformPositioning_MinDist]: ReformHandler::SetOptions failed (opt48=%d opt4c=%d ffp50=%d)",
                    opt_48, opt_4c, ffp_50);
            return false;
        }
        passed++;
    }

    if (out_passed) *out_passed = passed;
    return true;
}

static bool verify_abi_input(const ElfCtx *e, int *out_passed,
                             char *err, size_t err_cap) {
    int passed = 0;
    const uint8_t *code = NULL;
    uint64_t sz = 0;

    /* I1. AxrifMouseSourceState offsets (+0x00, +0x04, +0x10, +0x20, +0x24, +0x2c) */
    if (!fn_code_range(e, "_ZNK12spaceflinger17AxrifInputManager24populateMouseSourceStateERKN3imp16InputActionEventER22Axrif_MouseSourceState",
                       &code, &sz, err, err_cap, "AxrifMouseSourceState")) return false;
    {
        int dst_reg = find_prologue_saved_reg_for_x(code, sz, 2u);
        if (dst_reg < 0) {
            set_err(err, err_cap, "abi[AxrifMouseSourceState]: could not find saved x2 register");
            return false;
        }
        static const int32_t kMouseOffs[] = {0x00, 0x04, 0x10, 0x20, 0x24, 0x2c};
        for (size_t i = 0; i < sizeof(kMouseOffs) / sizeof(kMouseOffs[0]); i++) {
            if (!has_store_at_reg_off(code, sz, (uint32_t)dst_reg, kMouseOffs[i]) &&
                !has_store_at_reg_off(code, sz, 2u, kMouseOffs[i])) {
                set_err(err, err_cap,
                        "abi[AxrifMouseSourceState]: missing store at offset +0x%x (reg x%d)",
                        kMouseOffs[i], dst_reg);
                return false;
            }
        }
        passed++;
    }

    /* I2. PointerArgs offsets (+0x04, +0x08, +0x10, +0x18, +0x20, +0x28, +0x64) */
    if (!fn_code_range(e, "_ZN12spaceflinger17InputFlingerProxy10addPointerEN7android3gui17XRInputDeviceTypeERKNS_18IInputFlingerProxy11PointerArgsE",
                       &code, &sz, err, err_cap, "PointerArgs")) return false;
    {
        int args_reg = find_prologue_saved_reg_for_x(code, sz, 2u);
        if (args_reg < 0) {
            set_err(err, err_cap, "abi[PointerArgs]: could not find saved x2 register");
            return false;
        }
        static const int32_t kPtrOffs[] = {0x04, 0x08, 0x10, 0x18, 0x20, 0x28, 0x64};
        for (size_t i = 0; i < sizeof(kPtrOffs) / sizeof(kPtrOffs[0]); i++) {
            if (!has_load_at_reg_off(code, sz, (uint32_t)args_reg, kPtrOffs[i]) &&
                !has_load_at_reg_off(code, sz, 2u, kPtrOffs[i])) {
                set_err(err, err_cap,
                        "abi[PointerArgs]: missing load at offset +0x%x (reg x%d/x2)",
                        kPtrOffs[i], args_reg);
                return false;
            }
        }
        passed++;
    }

    /* I3. HOOK_WM_ONGOING stack NodeHandle at [sp+0x08] (`stp x0, x1, [sp, #0x8]`) + x19=Pointer* */
    if (!fn_code_range(e, "_ZN12spaceflinger15InputDispatcher22dispatchOngoingGestureERKN7android13XRMotionEvent7PointerENS1_3gui17XRInputDeviceTypeERKNS_9TargetHitESA_NS1_20MotionClassificationE",
                       &code, &sz, err, err_cap, "WM_ONGOING_sp08")) return false;
    {
        bool found = false;
        for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
            if (patcher_rd32le(code + off) == 0xA90087E0u) {
                found = true;
                break;
            }
        }
        bool has_ptr_x19 = scan_prologue_mov_x_from_x(code, sz, 19u, 1u);
        if (!found || !has_ptr_x19) {
            set_err(err, err_cap, "abi[WM_ONGOING_sp08]: failed (sp08=%d x19_ptr=%d)",
                    found, has_ptr_x19);
            return false;
        }
        passed++;
    }

    /* I4. HOOK_WM_HOVER stack NodeHandle at [sp+0x10] (`stp x0, x1, [sp, #0x10]`) + x22=Pointer* */
    if (!fn_code_range(e, "_ZN12spaceflinger15InputDispatcher29dispatchWithoutOngoingGestureERKN7android13XRMotionEvent7PointerENS1_3gui17XRInputDeviceTypeEbRKNS_9TargetHitENS1_20MotionClassificationE",
                       &code, &sz, err, err_cap, "WM_HOVER_sp10")) return false;
    {
        bool found = false;
        for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
            if (patcher_rd32le(code + off) == 0xA90107E0u) {
                found = true;
                break;
            }
        }
        bool has_ptr_x22 = scan_prologue_mov_x_from_x(code, sz, 22u, 1u);
        if (!found || !has_ptr_x22) {
            set_err(err, err_cap, "abi[WM_HOVER_sp10]: failed (sp10=%d x22_ptr=%d)",
                    found, has_ptr_x22);
            return false;
        }
        passed++;
    }

    /* I5. HOOK_VKB_LAYOUT ABI: imp::Transform<float> (+0x00 translation, +0x08 z, +0x0c rotation) in ApplyUserOffsetIfValid */
    if (!fn_code_range(e, "_ZN2ix6moohan5sysui15VkbLayoutHelper22ApplyUserOffsetIfValidERN3imp9TransformIfffEERKS5_RKNS3_15ComponentHandleINS1_18NodeDistanceScalerEEE",
                       &code, &sz, err, err_cap, "VkbLayoutHelper_Transform")) return false;
    {
        int trs_reg = find_prologue_saved_reg_for_x(code, sz, 1u);
        bool rd_00 = has_load_at_reg_off(code, sz, 1u, 0x00) ||
                     (trs_reg >= 0 && has_load_at_reg_off(code, sz, (uint32_t)trs_reg, 0x00));
        bool rd_08 = has_load_at_reg_off(code, sz, 1u, 0x08) ||
                     (trs_reg >= 0 && has_load_at_reg_off(code, sz, (uint32_t)trs_reg, 0x08));
        bool has_rot_0c = false;
        for (uint64_t off = 0; off + 4u <= sz; off += 4u) {
            uint32_t insn = patcher_rd32le(code + off);
            /* add x<rd>, x1/x<trs>, #0xc */
            if ((insn & 0xFFC00000u) == 0x91000000u && ((insn >> 10) & 0xFFFu) == 0x0cu) {
                uint32_t rn = (insn >> 5) & 31u;
                if (rn == 1u || (trs_reg >= 0 && rn == (uint32_t)trs_reg)) {
                    has_rot_0c = true;
                    break;
                }
            }
        }
        if (!rd_00 || !rd_08 || !has_rot_0c) {
            set_err(err, err_cap, "abi[VkbLayoutHelper_Transform]: failed (rd00=%d rd08=%d rot0c=%d)",
                    rd_00, rd_08, has_rot_0c);
            return false;
        }
        passed++;
    }

    if (out_passed) *out_passed = passed;
    return true;
}

static void evaluate_plugin(const ElfCtx *e,
                            const SfPicHeader *hdr,
                            uint64_t cave_va,
                            PluginEval *pe,
                            uint64_t resolved_tramps[SF_PIC_NUM_TRAMPS],
                            uint64_t hook_vas[SF_PIC_NUM_ENTRIES]) {
    if (!pe->requested) {
        pe->ok = false;
        return;
    }

    /* 1. Resolve all callees needed by this plugin */
    for (uint32_t i = 0; i < SF_PIC_NUM_TRAMPS; i++) {
        if ((SF_TRAMP_PLUGINS[i] & pe->bit) == 0u) continue;
        const char *sym = SF_TRAMP_SYMBOLS[i];
        const StrMapSlot *found = SF_TRAMP_IS_LOCAL[i]
            ? strmap_get_absl_fallback(&e->dynsym_map, sym)
            : strmap_get_absl_fallback(&e->plt_map, sym);
        if (!found || found->val == 0) {
            set_err(pe->reason, sizeof(pe->reason), "unresolved callee [%u] %s (%s)",
                    i, SF_TRAMP_C_NAMES[i], sym);
            pe->ok = false;
            return;
        }
        uint64_t slot_va = cave_va + (uint64_t)hdr->tramp_offset + (uint64_t)i * 4u;
        uint32_t b_chk = 0;
        if (!encode_b(slot_va, found->val, &b_chk)) {
            set_err(pe->reason, sizeof(pe->reason),
                    "trampoline [%u] %s out of +/-128MB range (0x%llx -> 0x%llx)",
                    i, SF_TRAMP_C_NAMES[i],
                    (unsigned long long)slot_va, (unsigned long long)found->val);
            pe->ok = false;
            return;
        }
        resolved_tramps[i] = found->val;
        pe->callees_resolved++;
    }

    /* 2. Locate all hooks owned by this plugin */
    for (uint32_t i = 0; i < SF_PIC_NUM_ENTRIES; i++) {
        if (SF_HOOK_PLUGIN[i] != pe->bit) continue;
        if (!find_hook_site(e, &kHookSpecs[i], &hook_vas[i], pe->reason, sizeof(pe->reason))) {
            pe->ok = false;
            return;
        }
        pe->hooks_matched++;
    }

    /* 3. Verify all ABI invariants owned by this plugin */
    bool abi_ok = (pe->bit == SF_PLUGIN_CURVED)
        ? verify_abi_curved(e, &pe->abi_checks, pe->reason, sizeof(pe->reason))
        : verify_abi_input(e, &pe->abi_checks, pe->reason, sizeof(pe->reason));
    if (!abi_ok) {
        pe->abi_passed = false;
        pe->ok = false;
        return;
    }

    pe->abi_passed = true;
    pe->ok = true;
}

/* =========================================================================
 * Plugin Mask Parsing & JSON Diagnostics
 * ========================================================================= */

static bool parse_enable_mask(const char *arg, uint8_t *out_mask) {
    if (!arg || !*arg) return false;
    uint8_t mask = 0u;
    const char *p = arg;
    while (*p) {
        while (*p == ',' || *p == ' ') p++;
        if (!*p) break;
        const char *start = p;
        while (*p && *p != ',' && *p != ' ') p++;
        size_t len = (size_t)(p - start);
        if (len == 6u && strncmp(start, "curved", 6u) == 0) {
            mask |= SF_PLUGIN_CURVED;
        } else if (len == 5u && strncmp(start, "input", 5u) == 0) {
            mask |= SF_PLUGIN_INPUT;
        } else if (len == 3u && strncmp(start, "all", 3u) == 0) {
            mask |= SF_PLUGIN_ALL;
        } else {
            return false;
        }
    }
    if (mask == 0u) return false;
    *out_mask = mask;
    return true;
}

static const char *mask_to_str(uint8_t mask) {
    if (mask == SF_PLUGIN_ALL) return "curved,input";
    if (mask == SF_PLUGIN_CURVED) return "curved";
    if (mask == SF_PLUGIN_INPUT) return "input";
    return "none";
}

static const char *plugin_status_str(const PluginEval *pe) {
    if (!pe->requested) return "disabled";
    return pe->ok ? "ok" : "failed";
}

static void write_sf_json(const char *json_out,
                          const char *status,
                          const char *reason,
                          uint8_t req_mask,
                          uint8_t active_mask,
                          const char *stock_sha,
                          const char *patched_sha,
                          uint64_t bss_va,
                          uint64_t cave_va,
                          int callees_resolved,
                          int hooks_patched,
                          int abi_checks,
                          bool abi_passed,
                          double elapsed_ms,
                          const PluginEval *curved,
                          const PluginEval *input) {
    char esc_reason[512], esc_c_reason[512], esc_i_reason[512];
    patcher_json_escape(reason ? reason : "", esc_reason, sizeof(esc_reason));
    patcher_json_escape(curved ? curved->reason : "", esc_c_reason, sizeof(esc_c_reason));
    patcher_json_escape(input ? input->reason : "", esc_i_reason, sizeof(esc_i_reason));

    /* NOTE: Keep top-level keys BEFORE `"curved":{...}` and `"input":{...}` so
     * lightweight shell parsers (`suite/post-fs-data.sh` json_top_field / json_nested_field)
     * extract both top-level and nested fields deterministically without jq. */
    char json[4096];
    int n = snprintf(
        json, sizeof(json),
        "{\"status\":\"%s\",\"reason\":\"%s\",\"enabled\":\"%s\",\"active\":\"%s\","
        "\"stock_sha\":\"%s\",\"patched_sha\":\"%s\","
        "\"bss_va\":\"0x%llx\",\"cave_va\":\"0x%llx\","
        "\"callees_resolved\":%d,\"hooks_patched\":%d,"
        "\"abi_checks\":%d,\"abi_checks_passed\":%s,\"elapsed_ms\":%.1f,"
        "\"curved\":{\"status\":\"%s\",\"reason\":\"%s\",\"hooks_patched\":%d,\"abi_checks\":%d,\"abi_checks_passed\":%s},"
        "\"input\":{\"status\":\"%s\",\"reason\":\"%s\",\"hooks_patched\":%d,\"abi_checks\":%d,\"abi_checks_passed\":%s}}\n",
        status, esc_reason,
        mask_to_str(req_mask), mask_to_str(active_mask),
        stock_sha ? stock_sha : "",
        patched_sha ? patched_sha : "",
        (unsigned long long)bss_va,
        (unsigned long long)cave_va,
        callees_resolved, hooks_patched,
        abi_checks, abi_passed ? "true" : "false",
        elapsed_ms,
        plugin_status_str(curved), esc_c_reason,
        curved ? curved->hooks_patched : 0,
        curved ? curved->abi_checks : 0,
        (curved && curved->abi_passed) ? "true" : "false",
        plugin_status_str(input), esc_i_reason,
        input ? input->hooks_patched : 0,
        input ? input->abi_checks : 0,
        (input && input->abi_passed) ? "true" : "false");

    if (n > 0) {
        if (json_out && *json_out) {
            (void)write_file_atomic(json_out, (const uint8_t *)json, (size_t)n, 0644);
        }
        fputs(json, stdout);
    }
}

static double elapsed_since_ms(struct timespec t0) {
    struct timespec t1;
    clock_gettime(CLOCK_MONOTONIC, &t1);
    return (double)(t1.tv_sec - t0.tv_sec) * 1e3 + (double)(t1.tv_nsec - t0.tv_nsec) * 1e-6;
}

static void print_sf_usage(void) {
    fprintf(stderr,
            "Usage: aurahacks-patcher sf --in|--in-so <stock.so> --hooks|--pic <sf_hooks_pic.bin> "
            "[--enable curved|input|curved,input] [--out|--out-so <patched.so>] "
            "[--json-out <status.json>] [--verify-only]\n");
}

int cmd_sf(int argc, char **argv) {
    struct timespec t0;
    clock_gettime(CLOCK_MONOTONIC, &t0);

    const char *in_path = NULL;
    const char *hooks_path = NULL;
    const char *out_path = NULL;
    const char *json_out = NULL;
    uint8_t req_mask = SF_PLUGIN_ALL;
    bool verify_only = false;

    for (int i = 1; i < argc; i++) {
        if ((strcmp(argv[i], "--in") == 0 || strcmp(argv[i], "--in-so") == 0) && i + 1 < argc) {
            in_path = argv[++i];
        } else if ((strcmp(argv[i], "--hooks") == 0 || strcmp(argv[i], "--pic") == 0) && i + 1 < argc) {
            hooks_path = argv[++i];
        } else if ((strcmp(argv[i], "--out") == 0 || strcmp(argv[i], "--out-so") == 0) && i + 1 < argc) {
            out_path = argv[++i];
        } else if (strcmp(argv[i], "--enable") == 0 && i + 1 < argc) {
            if (!parse_enable_mask(argv[++i], &req_mask)) {
                fprintf(stderr, "sf: invalid --enable value (expected curved, input, or curved,input)\n");
                return 2;
            }
        } else if (strcmp(argv[i], "--json-out") == 0 && i + 1 < argc) {
            json_out = argv[++i];
        } else if (strcmp(argv[i], "--verify-only") == 0) {
            verify_only = true;
        } else if (strcmp(argv[i], "-h") == 0 || strcmp(argv[i], "--help") == 0) {
            print_sf_usage();
            return 0;
        } else {
            fprintf(stderr, "sf: unknown argument: %s\n", argv[i]);
            print_sf_usage();
            return 2;
        }
    }

    if (!in_path || !hooks_path || (!out_path && !verify_only)) {
        print_sf_usage();
        return 2;
    }

    char err[512] = {0};
    char stock_sha[65] = {0};
    char patched_sha[65] = {0};
    uint64_t bss_va = 0, cave_va = 0;
    uint8_t active_mask = 0u;
    int callees_resolved = 0;
    int hooks_patched = 0;
    int abi_checks = 0;
    bool abi_passed = false;

    PluginEval curved_ev, input_ev;
    memset(&curved_ev, 0, sizeof(curved_ev));
    memset(&input_ev, 0, sizeof(input_ev));
    curved_ev.bit = SF_PLUGIN_CURVED;
    curved_ev.name = "curved";
    curved_ev.requested = (req_mask & SF_PLUGIN_CURVED) != 0u;
    input_ev.bit = SF_PLUGIN_INPUT;
    input_ev.name = "input";
    input_ev.requested = (req_mask & SF_PLUGIN_INPUT) != 0u;

    uint8_t *hooks_buf = NULL;
    size_t hooks_len = 0;
    ElfCtx elf;
    memset(&elf, 0, sizeof(elf));

    /* 1. Read and validate sf_hooks_pic.bin header */
    if (read_entire_file(hooks_path, &hooks_buf, &hooks_len) != 0) {
        set_err(err, sizeof(err), "failed to read hooks blob %s: %s", hooks_path, strerror(errno));
        goto fail_global;
    }
    if (hooks_len < sizeof(SfPicHeader)) {
        set_err(err, sizeof(err), "hooks blob too small (%zu < %zu)", hooks_len, sizeof(SfPicHeader));
        goto fail_global;
    }

    SfPicHeader hdr;
    hdr.magic           = patcher_rd32le(hooks_buf + 0);
    hdr.version         = patcher_rd32le(hooks_buf + 4);
    hdr.bss_delta       = patcher_rd32le(hooks_buf + 8);
    hdr.cave_alloc_size = patcher_rd32le(hooks_buf + 12);
    hdr.tramp_offset    = patcher_rd32le(hooks_buf + 16);
    hdr.num_tramps      = patcher_rd32le(hooks_buf + 20);
    hdr.num_entries     = patcher_rd32le(hooks_buf + 24);
    hdr.blob_size       = patcher_rd32le(hooks_buf + 28);
    for (uint32_t i = 0; i < SF_PIC_NUM_ENTRIES; i++) {
        hdr.entry_offsets[i] = patcher_rd32le(hooks_buf + 32u + i * 4u);
    }

    if (hdr.magic != SF_PIC_MAGIC || hdr.version != SF_PIC_VERSION) {
        set_err(err, sizeof(err), "invalid PIC header magic=0x%08x ver=%u", hdr.magic, hdr.version);
        goto fail_global;
    }
    if (hdr.bss_delta < 0x1000u || (hdr.bss_delta & 0xFFFu) != 0 ||
        hdr.cave_alloc_size < hooks_len || (hdr.cave_alloc_size & 0xFFFu) != 0 ||
        hdr.cave_alloc_size > 0x100000u ||
        hdr.blob_size != hooks_len ||
        hdr.num_tramps != SF_PIC_NUM_TRAMPS ||
        hdr.num_entries != SF_PIC_NUM_ENTRIES ||
        (size_t)hdr.tramp_offset + (size_t)hdr.num_tramps * 4u > hooks_len) {
        set_err(err, sizeof(err), "inconsistent PIC header fields (blob=%u len=%zu tramps=%u entries=%u)",
                hdr.blob_size, hooks_len, hdr.num_tramps, hdr.num_entries);
        goto fail_global;
    }
    for (uint32_t i = 0; i < hdr.num_entries; i++) {
        if (hdr.entry_offsets[i] < hdr.tramp_offset + hdr.num_tramps * 4u ||
            hdr.entry_offsets[i] + 4u > hooks_len ||
            (hdr.entry_offsets[i] & 3u) != 0) {
            set_err(err, sizeof(err), "invalid PIC entry_offsets[%u]=0x%x", i, hdr.entry_offsets[i]);
            goto fail_global;
        }
    }

    /* 2. Read target SpaceFlinger ELF and hash stock bytes */
    if (read_entire_file(in_path, &elf.buf, &elf.len) != 0) {
        set_err(err, sizeof(err), "failed to read stock ELF %s: %s", in_path, strerror(errno));
        goto fail_global;
    }
    sha256_hex(elf.buf, elf.len, stock_sha);

    if (!elf_parse_headers_and_tables(&elf, err, sizeof(err))) {
        goto fail_global;
    }

    /* 3. Locate last RW PT_LOAD, refuse double-patch, compute dynamic bss_va/cave_va */
    int last_rw_idx = -1;
    uint64_t max_load_end = 0;
    for (uint16_t i = 0; i < elf.e_phnum; i++) {
        const Elf64Phdr *ph = &elf.phdrs[i];
        if (ph->p_type != ELF_PT_LOAD) continue;
        uint64_t seg_end = ph->p_vaddr + ph->p_memsz;
        if (seg_end > max_load_end) max_load_end = seg_end;

        if ((ph->p_flags & (ELF_PF_R | ELF_PF_W)) == (ELF_PF_R | ELF_PF_W)) {
            if (last_rw_idx < 0 || ph->p_vaddr > elf.phdrs[last_rw_idx].p_vaddr) {
                last_rw_idx = (int)i;
            }
        }
    }
    if (last_rw_idx < 0) {
        set_err(err, sizeof(err), "could not locate RW PT_LOAD segment");
        goto fail_global;
    }

    /* Double-patch guard */
    for (uint16_t i = 0; i < elf.e_phnum; i++) {
        const Elf64Phdr *ph = &elf.phdrs[i];
        if (ph->p_type != ELF_PT_LOAD) continue;
        if ((ph->p_flags & ELF_PF_X) && ph->p_vaddr >= elf.phdrs[last_rw_idx].p_vaddr) {
            set_err(err, sizeof(err),
                    "already_patched: ELF already has RX PT_LOAD @ 0x%llx above RW segment",
                    (unsigned long long)ph->p_vaddr);
            goto fail_global;
        }
        if ((ph->p_flags & ELF_PF_X) && ph->p_offset + 4u <= elf.len &&
            patcher_rd32le(elf.buf + ph->p_offset) == SF_PIC_MAGIC) {
            set_err(err, sizeof(err),
                    "already_patched: ELF already contains SFP4 cave @ 0x%llx",
                    (unsigned long long)ph->p_vaddr);
            goto fail_global;
        }
    }

    /* Locate duplicate PT_NOTE PHDR */
    int dup_note_idx = -1;
    for (uint16_t i = 0; i < elf.e_phnum && dup_note_idx < 0; i++) {
        if (elf.phdrs[i].p_type != ELF_PT_NOTE) continue;
        for (uint16_t j = 0; j < elf.e_phnum; j++) {
            if (j == i) continue;
            if (elf.phdrs[j].p_type == ELF_PT_GNU_PROPERTY &&
                elf.phdrs[j].p_vaddr == elf.phdrs[i].p_vaddr &&
                elf.phdrs[j].p_filesz == elf.phdrs[i].p_filesz) {
                dup_note_idx = (int)i;
                break;
            }
        }
    }
    if (dup_note_idx < 0) {
        for (uint16_t i = 0; i < elf.e_phnum; i++) {
            if (elf.phdrs[i].p_type == ELF_PT_NOTE &&
                elf.phdrs[i].p_vaddr == 0x318u && elf.phdrs[i].p_filesz == 0x20u) {
                dup_note_idx = (int)i;
                break;
            }
        }
    }
    if (dup_note_idx < 0) {
        set_err(err, sizeof(err), "could not locate duplicate PT_NOTE PHDR slot to repurpose");
        goto fail_global;
    }

    uint64_t rw_end = elf.phdrs[last_rw_idx].p_vaddr + elf.phdrs[last_rw_idx].p_memsz;
    bss_va = align_up64(rw_end, 0x1000u);
    cave_va = bss_va + hdr.bss_delta;
    if (cave_va < max_load_end) {
        set_err(err, sizeof(err), "computed cave_va 0x%llx overlaps existing PT_LOAD end 0x%llx",
                (unsigned long long)cave_va, (unsigned long long)max_load_end);
        goto fail_global;
    }

    /* 4. Evaluate each requested plugin independently (supports single-plugin fallback!) */
    uint64_t resolved_tramps[SF_PIC_NUM_TRAMPS];
    uint64_t hook_vas[SF_PIC_NUM_ENTRIES];
    memset(resolved_tramps, 0, sizeof(resolved_tramps));
    memset(hook_vas, 0, sizeof(hook_vas));

    evaluate_plugin(&elf, &hdr, cave_va, &curved_ev, resolved_tramps, hook_vas);
    evaluate_plugin(&elf, &hdr, cave_va, &input_ev, resolved_tramps, hook_vas);

    active_mask = (uint8_t)((curved_ev.ok ? SF_PLUGIN_CURVED : 0u) |
                            (input_ev.ok  ? SF_PLUGIN_INPUT  : 0u));

    if (active_mask == 0u) {
        if (curved_ev.requested && input_ev.requested) {
            set_err(err, sizeof(err), "curved: %s; input: %s", curved_ev.reason, input_ev.reason);
        } else if (curved_ev.requested) {
            set_err(err, sizeof(err), "%s", curved_ev.reason);
        } else {
            set_err(err, sizeof(err), "%s", input_ev.reason);
        }
        goto fail_after_eval;
    }

    abi_checks = (curved_ev.ok ? curved_ev.abi_checks : 0) +
                 (input_ev.ok  ? input_ev.abi_checks  : 0);
    abi_passed = (active_mask == req_mask);

    /* 5. Write ONLY trampolines needed by active_mask into the PIC cave */
    for (uint32_t i = 0; i < SF_PIC_NUM_TRAMPS; i++) {
        if ((SF_TRAMP_PLUGINS[i] & active_mask) == 0u) continue;
        uint64_t slot_va = cave_va + (uint64_t)hdr.tramp_offset + (uint64_t)i * 4u;
        uint32_t b_insn = 0;
        if (!encode_b(slot_va, resolved_tramps[i], &b_insn)) {
            set_err(err, sizeof(err), "trampoline [%u] out of range", i);
            goto fail_global;
        }
        patcher_wr32le(hooks_buf + hdr.tramp_offset + i * 4u, b_insn);
        callees_resolved++;
    }

    const char *top_status = (active_mask == req_mask) ? "ok" : "partial";
    if (active_mask != req_mask) {
        if (!curved_ev.ok && input_ev.ok) {
            set_err(err, sizeof(err), "fallback to input (curved failed: %s)", curved_ev.reason);
        } else if (curved_ev.ok && !input_ev.ok) {
            set_err(err, sizeof(err), "fallback to curved (input failed: %s)", input_ev.reason);
        }
    }

    if (verify_only) {
        if (curved_ev.ok) curved_ev.hooks_patched = curved_ev.hooks_matched;
        if (input_ev.ok)  input_ev.hooks_patched  = input_ev.hooks_matched;
        hooks_patched = curved_ev.hooks_patched + input_ev.hooks_patched;
        write_sf_json(json_out, top_status, err[0] ? err : "verified",
                      req_mask, active_mask, stock_sha, "",
                      bss_va, cave_va, callees_resolved, hooks_patched,
                      abi_checks, abi_passed, elapsed_since_ms(t0),
                      &curved_ev, &input_ev);
        elf_free(&elf);
        free(elf.buf);
        free(hooks_buf);
        return 0;
    }

    /* 6. Apply PHDR updates & append page-aligned RX PT_LOAD cave */
    elf.phdrs[last_rw_idx].p_memsz = cave_va - elf.phdrs[last_rw_idx].p_vaddr;

    uint64_t cave_file_off = align_up64((uint64_t)elf.len, 0x1000u);
    size_t new_len = (size_t)(cave_file_off + hdr.cave_alloc_size);
    uint8_t *out_buf = (uint8_t *)realloc(elf.buf, new_len);
    if (!out_buf) {
        set_err(err, sizeof(err), "out of memory resizing output ELF to %zu bytes", new_len);
        goto fail_global;
    }
    elf.buf = out_buf;
    if (cave_file_off > (uint64_t)elf.len) {
        memset(elf.buf + elf.len, 0, (size_t)(cave_file_off - (uint64_t)elf.len));
    }
    memcpy(elf.buf + cave_file_off, hooks_buf, hooks_len);
    if (hdr.cave_alloc_size > hooks_len) {
        memset(elf.buf + cave_file_off + hooks_len, 0, hdr.cave_alloc_size - hooks_len);
    }
    elf.len = new_len;

    Elf64Phdr new_rx;
    new_rx.p_type   = ELF_PT_LOAD;
    new_rx.p_flags  = ELF_PF_R | ELF_PF_X;
    new_rx.p_offset = cave_file_off;
    new_rx.p_vaddr  = cave_va;
    new_rx.p_paddr  = cave_va;
    new_rx.p_filesz = hdr.cave_alloc_size;
    new_rx.p_memsz  = hdr.cave_alloc_size;
    new_rx.p_align  = 0x1000u;

    Elf64Phdr updated[MAX_PHDRS];
    uint16_t tmp_n = 0;
    int last_load_pos = -1;
    for (uint16_t i = 0; i < elf.e_phnum; i++) {
        if ((int)i == dup_note_idx) continue;
        if (elf.phdrs[i].p_type == ELF_PT_LOAD) last_load_pos = (int)tmp_n;
        updated[tmp_n++] = elf.phdrs[i];
    }
    if (last_load_pos < 0 || tmp_n + 1u != elf.e_phnum) {
        set_err(err, sizeof(err), "internal PHDR reorder invariant failed");
        goto fail_global;
    }
    for (int i = (int)tmp_n; i > last_load_pos + 1; i--) {
        updated[i] = updated[i - 1];
    }
    updated[last_load_pos + 1] = new_rx;

    uint64_t prev_va = 0;
    bool have_load = false;
    for (uint16_t i = 0; i < elf.e_phnum; i++) {
        if (updated[i].p_type == ELF_PT_LOAD) {
            if (have_load && updated[i].p_vaddr <= prev_va) {
                set_err(err, sizeof(err), "PT_LOAD vaddr ordering violation");
                goto fail_global;
            }
            prev_va = updated[i].p_vaddr;
            have_load = true;
        }
    }

    for (uint16_t i = 0; i < elf.e_phnum; i++) {
        uint8_t *p = elf.buf + elf.e_phoff + (uint64_t)i * 56u;
        patcher_wr32le(p + 0,  updated[i].p_type);
        patcher_wr32le(p + 4,  updated[i].p_flags);
        patcher_wr64le(p + 8,  updated[i].p_offset);
        patcher_wr64le(p + 16, updated[i].p_vaddr);
        patcher_wr64le(p + 24, updated[i].p_paddr);
        patcher_wr64le(p + 32, updated[i].p_filesz);
        patcher_wr64le(p + 40, updated[i].p_memsz);
        patcher_wr64le(p + 48, updated[i].p_align);
    }

    /* 7. Patch ONLY hooks belonging to active_mask */
    for (uint32_t i = 0; i < SF_PIC_NUM_ENTRIES; i++) {
        if ((SF_HOOK_PLUGIN[i] & active_mask) == 0u) continue;
        uint64_t hva = hook_vas[i];
        uint64_t hoff = 0;
        if (!va_to_file_off(&elf, hva, &hoff)) {
            set_err(err, sizeof(err), "hook %s VA 0x%llx unmapped",
                    SF_HOOK_IDS[i], (unsigned long long)hva);
            goto fail_global;
        }
        uint64_t entry_va = cave_va + (uint64_t)hdr.entry_offsets[i];

        if (i == SF_HOOK_PRECOMP) {
            uint32_t bl_precomp = 0;
            if (!encode_bl(hva + 8u, entry_va, &bl_precomp)) {
                set_err(err, sizeof(err), "HOOK_PRECOMP BL out of range");
                goto fail_global;
            }
            patcher_wr32le(elf.buf + hoff + 0u,  0x2A1303E0u); /* mov w0, w19 */
            patcher_wr32le(elf.buf + hoff + 4u,  0x2A1603E1u); /* mov w1, w22 */
            patcher_wr32le(elf.buf + hoff + 8u,  bl_precomp);  /* bl aurahacks_calc_precomp_size */
            patcher_wr32le(elf.buf + hoff + 12u, 0x2A0003F8u); /* mov w24, w0 */
            patcher_wr32le(elf.buf + hoff + 16u, 0xD360FC17u); /* lsr x23, x0, #32 */
            patcher_wr32le(elf.buf + hoff + 20u, 0xD503201Fu); /* nop */
        } else {
            uint32_t bl_insn = 0;
            if (!encode_bl(hva, entry_va, &bl_insn)) {
                set_err(err, sizeof(err), "hook %s BL out of range (0x%llx -> 0x%llx)",
                        SF_HOOK_IDS[i], (unsigned long long)hva, (unsigned long long)entry_va);
                goto fail_global;
            }
            patcher_wr32le(elf.buf + hoff, bl_insn);
        }

        uint32_t chk = 0;
        if (!read_insn_at_va(&elf, hva, &chk)) {
            set_err(err, sizeof(err), "post-patch readback failed for %s", SF_HOOK_IDS[i]);
            goto fail_global;
        }
        if (SF_HOOK_PLUGIN[i] == SF_PLUGIN_CURVED) curved_ev.hooks_patched++;
        if (SF_HOOK_PLUGIN[i] == SF_PLUGIN_INPUT)  input_ev.hooks_patched++;
        hooks_patched++;
    }

    sha256_hex(elf.buf, elf.len, patched_sha);

    if (write_file_atomic(out_path, elf.buf, elf.len, 0644) != 0) {
        set_err(err, sizeof(err), "failed to write output ELF %s: %s", out_path, strerror(errno));
        goto fail_global;
    }

    write_sf_json(json_out, top_status, err,
                  req_mask, active_mask, stock_sha, patched_sha,
                  bss_va, cave_va, callees_resolved, hooks_patched,
                  abi_checks, abi_passed, elapsed_since_ms(t0),
                  &curved_ev, &input_ev);

    elf_free(&elf);
    free(elf.buf);
    free(hooks_buf);
    return 0;

fail_global:
    if (curved_ev.requested) {
        curved_ev.ok = false;
        curved_ev.abi_passed = false;
        curved_ev.hooks_patched = 0;
        if (!curved_ev.reason[0]) set_err(curved_ev.reason, sizeof(curved_ev.reason), "%s", err);
    }
    if (input_ev.requested) {
        input_ev.ok = false;
        input_ev.abi_passed = false;
        input_ev.hooks_patched = 0;
        if (!input_ev.reason[0]) set_err(input_ev.reason, sizeof(input_ev.reason), "%s", err);
    }
fail_after_eval:
    write_sf_json(json_out, "failed", err[0] ? err : "unknown error",
                  req_mask, 0u, stock_sha, "", bss_va, cave_va,
                  callees_resolved, 0, abi_checks, false,
                  elapsed_since_ms(t0), &curved_ev, &input_ev);
    fprintf(stderr, "aurahacks-patcher sf ERROR: %s\n", err[0] ? err : "unknown error");
    elf_free(&elf);
    free(elf.buf);
    free(hooks_buf);
    return 1;
}
