/*
 * AuraHacks SpaceFlinger Native Hooks v4.0 — Shared Core (sf_core.h)
 *
 * Shared freestanding ARM64 types, PIC binary header & 58-slot trampoline table,
 * shared BaseView cache, shared quaternion/camera/Pill-Drag state, and shared
 * property/time/NodeHandle helpers used by BOTH:
 *   - sf_plugin_curved.c (Feature 3: aura-curved-panels + Follow Mode + Tiling/Pill-Drag + Near-Field Direct Poke, Hooks 1-4, 13-17, 19-20)
 *   - sf_plugin_input.c  (Feature 4: aura-spatial-mouse + VKB/Swype + Pill-Drag, Hooks 5-12, 18)
 */

#ifndef SF_CORE_H
#define SF_CORE_H

#include <stdint.h>

#ifndef SF_LEGACY_FIXED_VA
#define SF_PIC_FREESTANDING 1
#include "sf_pic_manifest.h"

/*
 * 128-byte PIC ABI header at exact offset 0x0000 of sf_hooks_pic.bin.
 * `blob_size` and `entry_offsets[20]` are stamped post-link by compile_sf_hooks_pic().
 */
__attribute__((section(".text.pic_header"), used, aligned(4)))
const SfPicHeader sf_pic_header = {
    .magic = SF_PIC_MAGIC,
    .version = SF_PIC_VERSION,
    .bss_delta = SF_PIC_BSS_DELTA,
    .cave_alloc_size = SF_PIC_CAVE_ALLOC_SIZE,
    .tramp_offset = SF_PIC_TRAMP_OFFSET,
    .num_tramps = SF_PIC_NUM_TRAMPS,
    .num_entries = SF_PIC_NUM_ENTRIES,
    .blob_size = 0u,
    .entry_offsets = {0u},
    .reserved = {0u},
};

/*
 * 58 x 4-byte ARM64 trampoline table at exact offset 0x0080 (.text.plt_tramp).
 * Each slot holds `udf #0` (0x00000000) in the precompiled blob and is overwritten
 * at on-device patch time with `b <resolved_target_va>` (100% ASLR- & BTI-safe).
 */
#define SF_EMIT_TRAMP_STUB(id, c_sym, elf_sym, is_local, pmask) \
    ".globl " #c_sym "\n"                                       \
    ".type " #c_sym ", %function\n"                             \
    #c_sym ":\n"                                                \
    "udf #0\n"                                                  \
    ".size " #c_sym ", 4\n"

__asm__(
    ".section .text.plt_tramp, \"ax\", %progbits\n"
    ".balign 4\n"
    SF_PIC_TRAMP_LIST(SF_EMIT_TRAMP_STUB)
    ".previous\n"
);

#undef SF_EMIT_TRAMP_STUB
#endif /* !SF_LEGACY_FIXED_VA */

#define CLOCK_MONOTONIC   1
#define ANDROID_LOG_DEBUG 3
#define ANDROID_LOG_INFO  4

#define TASK_ID_UNKNOWN   (-1)
#define TASK_ID_CAPTION   (-2)

typedef struct {
    float x, y;
} vec2f;

typedef struct {
    float x, y, z;
} vec3f;

/* filament::math::quatf verified from OpenXRPanoramicLayerRenderer::Update: (x, y, z, w) */
typedef struct {
    float x, y, z, w;
} Quat4;

/* imp::Transform<float> (40 bytes) verified from VkbLayoutHelper::ApplyHeadRelativeLayout */
typedef struct {
    vec3f translation; /* +0x00..+0x0b */
    Quat4 rotation;    /* +0x0c..+0x1b */
    vec3f scale;       /* +0x1c..+0x27 */
} ImpTransformF;
_Static_assert(sizeof(ImpTransformF) == 0x28, "ImpTransformF must be 40 bytes");
_Static_assert(__builtin_offsetof(ImpTransformF, scale) == 0x1c, "ImpTransformF scale offset");

/* absl::StatusOr<std::reference_wrapper<T>> indirect x8 return ABI */
typedef struct {
    uint64_t status;
    void *ptr;
} StatusOrPtr;

typedef struct {
    uint64_t entity;
    void *node_impl;
} NodeHandle;

typedef struct {
    uint64_t entity;
    void *pool;
    void *comp_ptr;
    uint64_t gen;
} CompHandle32;

typedef struct {
    int64_t tv_sec;
    int64_t tv_nsec;
} Timespec64;

/* Shared zero-initialized imp::BaseView* cache populated by BOTH curved & input hooks
 * so `--enable input` works 100% standalone even when `curved` is disabled. */
static void *g_cached_base_view;

#ifndef SF_LEGACY_FIXED_VA
/*
 * Shared zero-initialized Top Collapsed Pill Direct Drag state (Hooks 9/10 -> Hook 19).
 * `curved_ready` is stamped to 1 by Hook 19 so `--enable input` standalone never swallows
 * Caption clicks when `curved` is disabled.
 */
typedef struct {
    uint8_t  curved_ready;  /* 1 when sf_plugin_curved.c Hook 19 is active */
    uint8_t  down;          /* 1 while pointer pressed on a Caption* top pill */
    uint8_t  dragging;      /* 1 once slop exceeded -> active 3D direct drag */
    uint8_t  drag_inited;   /* 1 once Hook 19 captured initial grab geometry */
    uint8_t  cancel_sent;   /* 1 once synthetic outside-release sent to Caption UI */
    uint8_t  dev_type;      /* 1=HAND, 4=MOUSE */
    uint8_t  has_ray;       /* 1 when ray_origin/ray_dir are valid */
    uint8_t  logged;        /* one-shot diagnostic flag */
    int32_t  owner_tid;     /* owning window TaskId (>0) */
    uint64_t down_ms;       /* press start timestamp */
    uint64_t last_seen_ms;  /* last pointer update timestamp (220ms safety watchdog) */
    float    anchor_x;      /* initial 2D hit_x (px) */
    float    anchor_y;      /* initial 2D hit_y (px) */
    vec3f    start_dir;     /* initial 3D ray unit direction at press start */
    vec3f    ray_origin;    /* live 3D world ray origin */
    vec3f    ray_dir;       /* live 3D world ray unit direction */
    float    depth_off;     /* live Air Mouse wrist-twist depth push/pull (m) */
} SfPillDragState;

static SfPillDragState g_pill_drag;
#endif /* !SF_LEGACY_FIXED_VA */

/* Shared external PLT trampolines (SF_PLUGIN_ALL: called by both curved and input plugins) */
extern int plt_property_get(const char *key, char *val);
extern double plt_atof(const char *s);
extern float plt_atan2f(float y, float x);
extern float plt_sinf(float x);
extern float plt_cosf(float x);
extern NodeHandle plt_node_get_parent(const NodeHandle *nh);
extern int plt_node_is_valid(const NodeHandle *nh);
extern Quat4 plt_node_get_world_rot(const NodeHandle *nh);
extern CompHandle32 plt_camera_mgr_get_camera(void *cam_mgr);
extern int plt_clock_gettime(int clk_id, Timespec64 *tp);
extern int plt_log_print(int prio, const char *tag, const char *fmt, ...);
extern void plt_status_unref(void *status_rep);
extern void plt_drawspace_ctor(void *ds, uint64_t entity, uint32_t duration_frames, uint32_t vertex_space);
extern void plt_drawspace_line(void *ds, const vec3f *p0, const vec3f *p1, const uint8_t rgba[4]);
extern void plt_drawspace_dtor(void *ds);

static inline float fabsf_inline(float v) {
    return v < 0.0f ? -v : v;
}

static inline float sqrtf_inline(float v) {
    float out;
    __asm__("fsqrt %s0, %s1" : "=w"(out) : "w"(v));
    return out;
}

static inline void cache_base_view_from_node(const NodeHandle *nh) {
    if (!g_cached_base_view && nh && nh->node_impl) {
        g_cached_base_view = *(void *const *)nh->node_impl;
    }
}

static inline float vec3_dot(vec3f a, vec3f b) {
    return a.x * b.x + a.y * b.y + a.z * b.z;
}

static inline float vec3_dist(vec3f a, vec3f b) {
    float dx = a.x - b.x;
    float dy = a.y - b.y;
    float dz = a.z - b.z;
    return sqrtf_inline(dx * dx + dy * dy + dz * dz);
}

static __attribute__((noinline, unused)) vec3f vec3_norm(vec3f v) {
    float l2 = v.x * v.x + v.y * v.y + v.z * v.z;
    if (l2 < 1e-10f) {
        vec3f fb = {0.0f, 0.0f, -1.0f};
        return fb;
    }
    float inv = 1.0f / sqrtf_inline(l2);
    vec3f o = {v.x * inv, v.y * inv, v.z * inv};
    return o;
}

static __attribute__((noinline, unused)) Quat4 quat_norm(Quat4 q) {
    float l2 = q.x * q.x + q.y * q.y + q.z * q.z + q.w * q.w;
    if (l2 < 1e-10f) {
        Quat4 id = {0.0f, 0.0f, 0.0f, 1.0f};
        return id;
    }
    float inv = 1.0f / sqrtf_inline(l2);
    Quat4 o = {q.x * inv, q.y * inv, q.z * inv, q.w * inv};
    return o;
}

static inline Quat4 quat_conj(Quat4 q) {
    Quat4 c = {-q.x, -q.y, -q.z, q.w};
    return c;
}

static __attribute__((noinline, unused)) vec3f quat_rotate(Quat4 q, vec3f v) {
    float tx = 2.0f * (q.y * v.z - q.z * v.y);
    float ty = 2.0f * (q.z * v.x - q.x * v.z);
    float tz = 2.0f * (q.x * v.y - q.y * v.x);
    vec3f out;
    out.x = v.x + q.w * tx + (q.y * tz - q.z * ty);
    out.y = v.y + q.w * ty + (q.z * tx - q.x * tz);
    out.z = v.z + q.w * tz + (q.x * ty - q.y * tx);
    return out;
}

static __attribute__((unused)) int get_eye_world_rot(Quat4 *out_q) {
    void *base_view = g_cached_base_view;
    if (!base_view) return 0;
    void *const *vtable = *(void *const *const *)base_view;
    if (!vtable) return 0;
    typedef void *(*GetCamMgrFn)(void *);
    GetCamMgrFn get_cm = (GetCamMgrFn)vtable[0x70 / 8];
    if (!get_cm) return 0;
    void *cam_mgr = get_cm(base_view);
    if (!cam_mgr) return 0;
    CompHandle32 cam_h = plt_camera_mgr_get_camera(cam_mgr);
    if (!cam_h.comp_ptr) return 0;
    NodeHandle cam_nh = *(const NodeHandle *)cam_h.comp_ptr;
    if (!cam_nh.node_impl) return 0;
    *out_q = quat_norm(plt_node_get_world_rot(&cam_nh));
    return 1;
}

static uint64_t now_monotonic_ms(void) {
    Timespec64 ts;
    ts.tv_sec = 0;
    ts.tv_nsec = 0;
    if (plt_clock_gettime(CLOCK_MONOTONIC, &ts) != 0) {
        return 0;
    }
    return (uint64_t)ts.tv_sec * 1000ULL + (uint64_t)(ts.tv_nsec / 1000000LL);
}

static float read_prop_float(const char *key, float def_val) {
    char buf[96];
    int n = plt_property_get(key, buf);
    if (n <= 0 || buf[0] == '\0') {
        return def_val;
    }
    return (float)plt_atof(buf);
}

static uint32_t read_prop_uint(const char *key, uint32_t def_val) {
    char buf[96];
    int n = plt_property_get(key, buf);
    if (n <= 0 || buf[0] == '\0') {
        return def_val;
    }
    uint32_t v = 0;
    int has_digit = 0;
    for (int i = 0; i < n && buf[i] != '\0'; ++i) {
        char c = buf[i];
        if (c >= '0' && c <= '9') {
            v = v * 10u + (uint32_t)(c - '0');
            has_digit = 1;
        } else {
            break;
        }
    }
    return has_digit ? v : def_val;
}

/* Read libc++ std::string at imp::NodeImpl + 0x50 */
static const char *node_get_name(const NodeHandle *nh, uint64_t *out_len) {
    if (!nh || !nh->node_impl) {
        *out_len = 0;
        return 0;
    }
    const uint8_t *s = (const uint8_t *)nh->node_impl + 0x50;
    uint8_t b0 = s[0];
    if ((b0 & 1u) == 0u) {
        *out_len = (uint64_t)(b0 >> 1);
        return (const char *)(s + 1);
    }
    *out_len = *(const uint64_t *)(s + 8);
    return *(const char *const *)(s + 16);
}

static int starts_with(const char *s, uint64_t len, const char *prefix, uint64_t plen) {
    if (!s || len < plen) return 0;
    for (uint64_t i = 0; i < plen; ++i) {
        if (s[i] != prefix[i]) return 0;
    }
    return 1;
}

static int32_t parse_decimal_suffix(const char *s, uint64_t len, uint64_t off) {
    if (!s || off >= len) return TASK_ID_UNKNOWN;
    int32_t v = 0;
    int has = 0;
    for (uint64_t i = off; i < len; ++i) {
        char c = s[i];
        if (c >= '0' && c <= '9') {
            v = v * 10 + (int32_t)(c - '0');
            has = 1;
        } else {
            break;
        }
    }
    return (has && v > 0) ? v : TASK_ID_UNKNOWN;
}

static int32_t parse_task_id_from_name(const char *name, uint64_t len) {
    if (!name || len == 0) return TASK_ID_UNKNOWN;
    if (starts_with(name, len, "Caption", 7)) {
        return TASK_ID_CAPTION;
    }
    if (starts_with(name, len, "window-task-", 12)) {
        return parse_decimal_suffix(name, len, 12);
    }
    if (starts_with(name, len, "space-transform-task-", 21)) {
        return parse_decimal_suffix(name, len, 21);
    }
    if (starts_with(name, len, "space-root-task-", 16)) {
        return parse_decimal_suffix(name, len, 16);
    }
    return TASK_ID_UNKNOWN;
}

static int32_t resolve_task_id(const NodeHandle *start_nh) {
    if (!start_nh || !start_nh->node_impl) return TASK_ID_UNKNOWN;
    NodeHandle cur = *start_nh;
    for (int hop = 0; hop < 8; ++hop) {
        uint64_t nlen = 0;
        const char *name = node_get_name(&cur, &nlen);
        int32_t tid = parse_task_id_from_name(name, nlen);
        if (tid == TASK_ID_CAPTION && hop == 0) {
            return TASK_ID_CAPTION;
        }
        if (tid > 0) {
            return tid;
        }
        NodeHandle parent = plt_node_get_parent(&cur);
        if (!parent.node_impl || !plt_node_is_valid(&parent)) {
            break;
        }
        cur = parent;
    }
    return TASK_ID_UNKNOWN;
}

/* Walk past Caption* child nodes to recover the owning Home Space window TaskId (>0). */
static __attribute__((unused)) int32_t resolve_owner_task_id(const NodeHandle *start_nh) {
    if (!start_nh || !start_nh->node_impl) return TASK_ID_UNKNOWN;
    NodeHandle cur = *start_nh;
    for (int hop = 0; hop < 8; ++hop) {
        uint64_t nlen = 0;
        const char *name = node_get_name(&cur, &nlen);
        int32_t tid = parse_task_id_from_name(name, nlen);
        if (tid > 0) {
            return tid;
        }
        NodeHandle parent = plt_node_get_parent(&cur);
        if (!parent.node_impl || !plt_node_is_valid(&parent)) {
            break;
        }
        cur = parent;
    }
    return TASK_ID_UNKNOWN;
}

#endif /* SF_CORE_H */
