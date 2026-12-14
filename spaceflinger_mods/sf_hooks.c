/*
 * AuraHacks SpaceFlinger Native Hooks v2.1 (ARM64 freestanding ELF64 extension)
 *
 * Linked directly into appended 16 KB RX PT_LOAD @ VA 0x4d4a000 with 5 KB zero-init
 * RW .bss @ VA 0x4d48c00 (extending stock PT_LOAD[4] p_memsz) in
 * /system_ext/lib64/libspaceflinger_jni_vulkan.so.
 *
 * Runtime Android system properties in `debug.aurahacks.*` (u:object_r:debug_prop:s0,
 * natively readable by com.android.systemui `platform_app` under Enforcing SELinux;
 * persisted across reboots via /data/adb/aurahacks/{panel,hand}.conf + KernelSU boot restore):
 *   debug.aurahacks.panel_ver   (int)   : monotonic config generation counter (bumped on every change)
 *   debug.aurahacks.panel_ss    (float) : 2D precomposition supersampling multiplier (1.0..3.0, default 2.0, max 4096x4096)
 *   debug.aurahacks.curve_str   (float) : global wrap strength % (0 = flat, 100 = eye-centered R == D, up to 150)
 *   debug.aurahacks.curve_asp   (float) : minimum aspect ratio for Auto mode (1.85 = ultrawide, 1.50 = 16:10+, 0 = all)
 *   debug.aurahacks.curve_ov    (str)   : per-window overrides "taskId:strength,taskId:strength,..." (0 = force flat)
 *   debug.aurahacks.curve_ov2   (str)   : optional overflow per-window overrides
 *   debug.aurahacks.hand_muted  (str)   : "1" mutes hand tracking/glow/gnav (locks MOUSE, no HMD head cursor), "0" enables
 *   debug.aurahacks.clap_toggle (str)   : "1" enables 3D two-hand double-clap toggle (default), "0" disables
 */

#include <stdint.h>

#define MAX_OVERRIDES      32
#define MAX_TRACKED_PANELS 32

#define CLOCK_MONOTONIC    1
#define ANDROID_LOG_DEBUG  3
#define ANDROID_LOG_INFO   4

/* Adaptive curvature geometry constants */
#define MIN_WORLD_W_M      0.40f
#define FULL_WORLD_W_M     1.05f
#define MIN_WORLD_H_M      0.14f
#define MIN_DIST_M         0.45f
#define MAX_DIST_M         6.00f
#define DEFAULT_DIST_M     1.50f
#define MIN_RADIUS_M       0.35f
#define MAX_RADIUS_M       35.0f
/* Max total horizontal arc angle = 135 deg = 2.3561945 rad -> R_min = W / 2.3561945 */
#define MAX_ARC_RAD        2.3561945f

#define POLL_INTERVAL_MS        50ULL
#define DEPTH_CHECK_INTERVAL_MS 120ULL

#define TASK_ID_UNKNOWN   (-1)
#define TASK_ID_CAPTION   (-2)

typedef struct {
    float x, y;
} vec2f;

typedef struct {
    float x, y, z;
} vec3f;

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

typedef struct {
    float w_m;
    float h_m;
    uint32_t pad0[4];
    uint8_t has_cutout_and_odd;
    uint8_t is_odd;
    uint16_t pad1;
    float corner_u;
    float corner_v;
} SplitPanelMeshConfig;

/* Exact imp::CreateQuadSettings layout verified from OpenXRSurfaceRenderer::UpdateMesh(int) */
typedef struct {
    float size_x;          /* +0x00 */
    float size_y;          /* +0x04 */
    float center_x;        /* +0x08 */
    float center_y;        /* +0x0c */
    float z;               /* +0x10 */
    uint8_t flip_uv;       /* +0x14 */
    uint8_t pad15[3];      /* +0x15..0x17 */
    float radius;          /* +0x18 */
    uint8_t has_radius;    /* +0x1c */
    uint8_t pad1d[3];      /* +0x1d..0x1f */
    float corner_radius;   /* +0x20 */
    uint8_t has_corner;    /* +0x24 */
    uint8_t pad25[11];     /* +0x25..0x2f */
    uint32_t resolution;   /* +0x30 */
    uint8_t rest[0x3c];    /* +0x34..0x6f (total 0x70 bytes) */
} CreateQuadSettings;
_Static_assert(sizeof(CreateQuadSettings) == 0x70, "CreateQuadSettings must be 0x70 bytes");

typedef struct {
    int32_t task_id;
    float strength_pct; /* 0.0 = force flat, 1..150 = custom wrap % */
} OverrideEntry;

typedef struct {
    uint32_t entity_id;
    int32_t task_id;
    float built_r_local;
    float built_r_world;
    float w_world;
    float h_world;
    vec3f built_pos;
    uint32_t last_ver;
    uint8_t valid;
    uint8_t pad[3];
    uint64_t last_check_ms;
} PanelCacheEntry;

/* Zero-initialized RW state in extended PT_LOAD[4] .bss @ 0x4d48c00 */
static uint8_t g_cfg_loaded;
static uint32_t g_cfg_ver;
static float g_supersample;
static float g_strength_pct;
static float g_min_aspect;
static uint64_t g_last_poll_ms;
static int32_t g_override_count;
static OverrideEntry g_overrides[MAX_OVERRIDES];
static PanelCacheEntry g_panels[MAX_TRACKED_PANELS];
static uint32_t g_panel_evict_cursor;

/* External PLT & local .text symbols resolved via ld.lld --defsym */
extern int plt_property_get(const char *key, char *val);
extern double plt_atof(const char *s);
extern void plt_create_split_panel_mesh(void *factory, const SplitPanelMeshConfig *cfg);
extern void plt_create_panel(void *factory, const CreateQuadSettings *settings,
                             float sx, float sy, float sz, int storage_mode);
extern int plt_has_ray_input_intersection(const void *ray, const void *world_tr,
                                          const vec3f *scale, float curvature,
                                          int arg3, float *out_u, float *out_v,
                                          void *out_pos, void *out_norm);
extern NodeHandle plt_node_get_parent(const NodeHandle *nh);
extern int plt_node_is_valid(const NodeHandle *nh);
extern vec3f plt_node_get_world_pos(const NodeHandle *nh);
extern vec3f plt_node_get_world_scale(const NodeHandle *nh);
extern CompHandle32 plt_camera_mgr_get_camera(void *cam_mgr);
extern uint64_t plt_mesh_get_prim_count(void *mesh_renderer);
extern int plt_clock_gettime(int clk_id, Timespec64 *tp);
extern int plt_log_print(int prio, const char *tag, const char *fmt, ...);
extern void fn_panel_update_mesh_all(void *panel_renderer);
extern void plt_handle_input_mode_changes(void *itm);
extern void plt_hand_set_draw_mode(void *renderer, int draw_mode);
extern int plt_is_gnav_displayed(void *gnav, const void *hand_actions);
extern int plt_socket(int domain, int type, int protocol);
extern int plt_connect(int fd, const void *addr, uint32_t addrlen);
extern long plt_write(int fd, const void *buf, uint64_t count);
extern int plt_close(int fd);
extern void plt_axrif_update_hands(void *axrif_ctx, void *hands_state);

static inline float fabsf_inline(float v) {
    return v < 0.0f ? -v : v;
}

static inline float sqrtf_inline(float v) {
    float out;
    __asm__("fsqrt %s0, %s1" : "=w"(out) : "w"(v));
    return out;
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

static void parse_overrides_str(const char *s) {
    if (!s || !s[0]) return;
    int i = 0;
    while (s[i] != '\0' && g_override_count < MAX_OVERRIDES) {
        while (s[i] == ',' || s[i] == ';' || s[i] == ' ') ++i;
        if (s[i] == '\0') break;

        int32_t tid = 0;
        int has_tid = 0;
        while (s[i] >= '0' && s[i] <= '9') {
            tid = tid * 10 + (int32_t)(s[i] - '0');
            has_tid = 1;
            ++i;
        }
        if (!has_tid || (s[i] != ':' && s[i] != '=')) {
            while (s[i] != '\0' && s[i] != ',' && s[i] != ';') ++i;
            continue;
        }
        ++i; /* skip ':' or '=' */

        float val = 0.0f;
        int has_val = 0;
        while (s[i] >= '0' && s[i] <= '9') {
            val = val * 10.0f + (float)(s[i] - '0');
            has_val = 1;
            ++i;
        }
        if (s[i] == '.') {
            ++i;
            float frac = 0.1f;
            while (s[i] >= '0' && s[i] <= '9') {
                val += (float)(s[i] - '0') * frac;
                frac *= 0.1f;
                has_val = 1;
                ++i;
            }
        }
        if (has_val && tid > 0) {
            if (val < 0.0f) val = 0.0f;
            if (val > 150.0f) val = 150.0f;
            /* Update existing entry or append */
            int updated = 0;
            for (int k = 0; k < g_override_count; ++k) {
                if (g_overrides[k].task_id == tid) {
                    g_overrides[k].strength_pct = val;
                    updated = 1;
                    break;
                }
            }
            if (!updated && g_override_count < MAX_OVERRIDES) {
                g_overrides[g_override_count].task_id = tid;
                g_overrides[g_override_count].strength_pct = val;
                g_override_count++;
            }
        }
        while (s[i] != '\0' && s[i] != ',' && s[i] != ';') ++i;
    }
}

static void reload_config_now(uint32_t ver) {
    float ss = read_prop_float("debug.aurahacks.panel_ss", 2.0f);
    if (ss < 1.0f) ss = 1.0f;
    if (ss > 3.0f) ss = 3.0f;

    float str = read_prop_float("debug.aurahacks.curve_str", 85.0f);
    if (str < 0.0f) str = 0.0f;
    if (str > 150.0f) str = 150.0f;

    float asp = read_prop_float("debug.aurahacks.curve_asp", 1.50f);
    if (asp < 0.0f) asp = 0.0f;
    if (asp > 5.0f) asp = 5.0f;

    g_supersample = ss;
    g_strength_pct = str;
    g_min_aspect = asp;
    g_override_count = 0;

    char ov1[96];
    if (plt_property_get("debug.aurahacks.curve_ov", ov1) > 0) {
        parse_overrides_str(ov1);
    }
    char ov2[96];
    if (plt_property_get("debug.aurahacks.curve_ov2", ov2) > 0) {
        parse_overrides_str(ov2);
    }

    g_cfg_ver = ver;
    g_cfg_loaded = 1;

    plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                  "cfg v%u: str=%.0f%% asp=%.2f ss=%.2fx ov=%d",
                  ver, (double)str, (double)asp, (double)ss, g_override_count);
}

static void ensure_config_fresh(uint64_t now_ms) {
    if (!g_cfg_loaded) {
        uint32_t ver = read_prop_uint("debug.aurahacks.panel_ver", 1u);
        g_last_poll_ms = now_ms;
        reload_config_now(ver);
        return;
    }
    if (now_ms > 0 && (now_ms - g_last_poll_ms) < POLL_INTERVAL_MS) {
        return;
    }
    g_last_poll_ms = now_ms;
    uint32_t ver = read_prop_uint("debug.aurahacks.panel_ver", 1u);
    if (ver != g_cfg_ver) {
        reload_config_now(ver);
    }
}

/* Read libc++ std::string at imp::NodeImpl + 0x50 (verified from PanelRenderer::Update @ 0x495b1b4) */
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
    for (int hop = 0; hop < 6; ++hop) {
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

static int get_eye_world_pos(const NodeHandle *nh, vec3f *out_eye) {
    if (!nh || !nh->node_impl) return 0;
    void *base_view = *(void *const *)nh->node_impl;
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
    *out_eye = plt_node_get_world_pos(&cam_nh);
    return 1;
}

static float compute_view_distance(const NodeHandle *nh) {
    if (!nh || !nh->node_impl) return DEFAULT_DIST_M;
    vec3f p = plt_node_get_world_pos(nh);
    vec3f e;
    if (!get_eye_world_pos(nh, &e)) {
        return DEFAULT_DIST_M;
    }
    float dx = p.x - e.x;
    float dy = p.y - e.y;
    float dz = p.z - e.z;
    float d2 = dx * dx + dy * dy + dz * dz;
    if (d2 < 0.01f) {
        return DEFAULT_DIST_M;
    }
    float d = sqrtf_inline(d2);
    if (d < MIN_DIST_M) d = MIN_DIST_M;
    if (d > MAX_DIST_M) d = MAX_DIST_M;
    return d;
}

static int lookup_override(int32_t task_id, float *out_strength) {
    if (task_id <= 0) return 0;
    for (int i = 0; i < g_override_count; ++i) {
        if (g_overrides[i].task_id == task_id) {
            *out_strength = g_overrides[i].strength_pct;
            return 1;
        }
    }
    return 0;
}

/*
 * Adaptive curvature model (World Space):
 *   strength_pct in [0, 150]:
 *     0%   -> flat (returns 0.0f)
 *     100% -> equidistant wrap centered at viewer's eyes (R_world == D)
 *     150% -> strong immersive wrap (R_world == D / 1.5)
 *   Smoothstep width fade-in across W_world in [0.40m, 1.05m] so narrow dialogs stay gentle/flat.
 *   Max total horizontal wrap angle clamped at 135 deg (R_world >= W_world / 2.356).
 */
static float compute_world_radius(int32_t task_id, float w_world, float h_world, float dist_m) {
    if (task_id == TASK_ID_CAPTION) {
        return 0.0f;
    }
    if (w_world < MIN_WORLD_W_M || h_world < MIN_WORLD_H_M) {
        return 0.0f;
    }

    float strength = g_strength_pct;
    int is_override = lookup_override(task_id, &strength);
    if (is_override) {
        if (strength <= 0.5f) {
            return 0.0f; /* Force Flat override */
        }
    } else {
        if (strength <= 0.5f) {
            return 0.0f;
        }
        if (g_min_aspect > 0.0f && (w_world / h_world) < g_min_aspect) {
            return 0.0f;
        }
    }

    if (dist_m < MIN_DIST_M) dist_m = MIN_DIST_M;
    if (dist_m > MAX_DIST_M) dist_m = MAX_DIST_M;

    /* Smoothstep fade-in by physical world width */
    float t = (w_world - MIN_WORLD_W_M) / (FULL_WORLD_W_M - MIN_WORLD_W_M);
    if (t < 0.0f) t = 0.0f;
    if (t > 1.0f) t = 1.0f;
    float fw = t * t * (3.0f - 2.0f * t);
    if (is_override) {
        /* Explicit per-window custom curve stays responsive even on medium-narrow windows */
        fw = 0.35f + 0.65f * fw;
    }

    float eff = (strength * 0.01f) * fw;
    if (eff < 0.01f) {
        return 0.0f;
    }

    float r_world = dist_m / eff;
    float r_min = w_world / MAX_ARC_RAD;
    if (r_min < MIN_RADIUS_M) r_min = MIN_RADIUS_M;
    if (r_world < r_min) {
        r_world = r_min;
    }
    if (r_world > MAX_RADIUS_M) {
        return 0.0f;
    }
    return r_world;
}

static PanelCacheEntry *find_or_alloc_panel_slot(uint32_t entity_id) {
    for (int i = 0; i < MAX_TRACKED_PANELS; ++i) {
        if (g_panels[i].valid && g_panels[i].entity_id == entity_id) {
            return &g_panels[i];
        }
    }
    for (int i = 0; i < MAX_TRACKED_PANELS; ++i) {
        if (!g_panels[i].valid) {
            g_panels[i].entity_id = entity_id;
            return &g_panels[i];
        }
    }
    uint32_t idx = g_panel_evict_cursor++ % MAX_TRACKED_PANELS;
    g_panels[idx].valid = 0;
    g_panels[idx].entity_id = entity_id;
    return &g_panels[idx];
}

static float compute_panel_radii(const void *panel_renderer, float w_m, float h_m,
                                 int32_t *out_task_id, float *out_w_world, float *out_h_world,
                                 float *out_dist_m, float *out_scale, float *out_r_world,
                                 vec3f *out_panel_pos) {
    NodeHandle nh = *(const NodeHandle *)panel_renderer;
    int32_t tid = resolve_task_id(&nh);
    vec3f p = plt_node_get_world_pos(&nh);
    vec3f sc = plt_node_get_world_scale(&nh);
    float s = fabsf_inline(sc.x);
    if (s < 0.05f || s > 20.0f) s = 1.0f;

    float w_world = w_m * s;
    float h_world = h_m * s;
    float dist_m = compute_view_distance(&nh);
    float r_world = compute_world_radius(tid, w_world, h_world, dist_m);
    float r_local = (r_world > 0.0f) ? (r_world / s) : 0.0f;

    if (out_task_id) *out_task_id = tid;
    if (out_w_world) *out_w_world = w_world;
    if (out_h_world) *out_h_world = h_world;
    if (out_dist_m) *out_dist_m = dist_m;
    if (out_scale) *out_scale = s;
    if (out_r_world) *out_r_world = r_world;
    if (out_panel_pos) *out_panel_pos = p;
    return r_local;
}

/*
 * HOOK 1: PrecompositedPanelController::Update @ 0x486dd10
 * Computes supersampled precomposition output buffer size (clamped to 4096x4096).
 */
__attribute__((section(".text.entry_precomp"), used))
uint64_t aurahacks_calc_precomp_size(int w, int h) {
    if (w <= 0 || h <= 0) {
        return 0;
    }
    ensure_config_fresh(now_monotonic_ms());
    float mult = g_supersample;
    if (mult < 1.0f) mult = 1.0f;
    if (mult > 3.0f) mult = 3.0f;

    float fw = (float)w * mult;
    float fh = (float)h * mult;
    if (fw > 4096.0f || fh > 4096.0f) {
        float sx = 4096.0f / fw;
        float sy = 4096.0f / fh;
        float s = (sx < sy) ? sx : sy;
        fw *= s;
        fh *= s;
    }
    uint32_t ow = (uint32_t)(int)fw;
    uint32_t oh = (uint32_t)(int)fh;
    return ((uint64_t)oh << 32) | (uint64_t)ow;
}

/*
 * HOOK 2: PanelRenderer::UpdateMesh(int) @ 0x495cc20 (replaces `bl CreateSplitPanelMesh@plt`)
 * Live caller regs at 0x495cc20: x0=factory, x1=cfg, x8=indirect_ret, x20=PanelRenderer* this, w19=submesh_idx.
 */
static void aurahacks_panel_update_mesh_impl(void *factory, const SplitPanelMeshConfig *cfg,
                                             void *saved_x8, void *panel_renderer, int submesh_idx)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_mesh"), naked, used))
void aurahacks_panel_update_mesh(void) {
    __asm__ volatile(
        "bti c\n"
        "mov x2, x8\n"
        "mov x3, x20\n"
        "mov w4, w19\n"
        "b aurahacks_panel_update_mesh_impl\n"
    );
}

static void aurahacks_panel_update_mesh_impl(void *factory, const SplitPanelMeshConfig *cfg,
                                             void *saved_x8, void *panel_renderer, int submesh_idx) {
    uint64_t now_ms = now_monotonic_ms();
    ensure_config_fresh(now_ms);

    int32_t tid = TASK_ID_UNKNOWN;
    float w_world = 0.0f, h_world = 0.0f, dist_m = DEFAULT_DIST_M, scale = 1.0f, r_world = 0.0f;
    vec3f panel_pos = {0.0f, 0.0f, 0.0f};
    float r_local = compute_panel_radii(panel_renderer, cfg->w_m, cfg->h_m,
                                        &tid, &w_world, &h_world, &dist_m, &scale, &r_world,
                                        &panel_pos);

    if (submesh_idx == 0 && panel_renderer) {
        uint32_t eid = *(const uint32_t *)panel_renderer;
        PanelCacheEntry *slot = find_or_alloc_panel_slot(eid);
        float prev_rw = slot->valid ? slot->built_r_world : -1.0f;
        slot->task_id = tid;
        slot->built_r_local = r_local;
        slot->built_r_world = r_world;
        slot->w_world = w_world;
        slot->h_world = h_world;
        slot->built_pos = panel_pos;
        slot->last_ver = g_cfg_ver;
        slot->last_check_ms = now_ms;
        slot->valid = 1;

        if (fabsf_inline(prev_rw - r_world) > 0.03f && w_world >= MIN_WORLD_W_M) {
            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                          "mesh task=%d W=%.2fm H=%.2fm D=%.2fm S=%.2f -> Rw=%.2fm Rl=%.2fm",
                          tid, (double)w_world, (double)h_world, (double)dist_m,
                          (double)scale, (double)r_world, (double)r_local);
        }
    }

    if (r_local <= 0.0f) {
        __asm__ volatile(
            "mov x8, %0\n"
            "mov x0, %1\n"
            "mov x1, %2\n"
            "bl plt_create_split_panel_mesh\n"
            :
            : "r"(saved_x8), "r"(factory), "r"(cfg)
            : "x0", "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10",
              "x11", "x12", "x13", "x14", "x15", "x16", "x17", "x30",
              "v0", "v1", "v2", "v3", "v4", "v5", "v6", "v7", "memory"
        );
        return;
    }

    CreateQuadSettings qs;
    uint8_t *p = (uint8_t *)&qs;
    for (int i = 0; i < (int)sizeof(CreateQuadSettings); ++i) {
        p[i] = 0;
    }

    int draw_full = (cfg->corner_u > 0.0f) ? (cfg->is_odd != 0) : (cfg->is_odd == 0);
    if (draw_full) {
        qs.size_x = cfg->w_m;
        qs.size_y = cfg->h_m;
        qs.flip_uv = 1;
        qs.radius = r_local;
        qs.has_radius = 1;
        qs.resolution = 100;
    } else {
        qs.size_x = 0.0001f;
        qs.size_y = 0.0001f;
        qs.z = -0.001f;
        qs.flip_uv = 1;
        qs.resolution = 2;
    }

    __asm__ volatile(
        "mov x8, %0\n"
        "mov x0, %1\n"
        "mov x1, %2\n"
        "fmov s0, #1.0\n"
        "fmov s1, #1.0\n"
        "fmov s2, #1.0\n"
        "mov w2, #1\n"
        "bl plt_create_panel\n"
        :
        : "r"(saved_x8), "r"(factory), "r"(&qs)
        : "x0", "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10",
          "x11", "x12", "x13", "x14", "x15", "x16", "x17", "x30",
          "v0", "v1", "v2", "v3", "v4", "v5", "v6", "v7", "memory"
    );
}

/*
 * HOOK 3: PanelCollider::HasIntersection @ 0x48eefe8 (replaces `bl hasRayInputIntersection@plt`)
 * Live caller reg x23 = PanelCollider* this; x0..x7 + s0 = args to hasRayInputIntersection.
 * Preserves all 8 integer args verbatim and tail-calls plt_has_ray_input_intersection with exact curvature = 1/R_world.
 */
static float aurahacks_collider_curvature(const void *collider, const vec3f *scale, float curvature)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_collider"), naked, used))
void aurahacks_ray_intersect(void) {
    __asm__ volatile(
        "bti c\n"
        "stp x29, x30, [sp, #-0x50]!\n"
        "stp x0, x1, [sp, #0x10]\n"
        "stp x2, x3, [sp, #0x20]\n"
        "stp x4, x5, [sp, #0x30]\n"
        "stp x6, x7, [sp, #0x40]\n"
        "mov x0, x23\n"
        "mov x1, x2\n"
        "bl aurahacks_collider_curvature\n"
        "ldp x6, x7, [sp, #0x40]\n"
        "ldp x4, x5, [sp, #0x30]\n"
        "ldp x2, x3, [sp, #0x20]\n"
        "ldp x0, x1, [sp, #0x10]\n"
        "ldp x29, x30, [sp], #0x50\n"
        "b plt_has_ray_input_intersection\n"
    );
}

static float aurahacks_collider_curvature(const void *collider, const vec3f *scale, float curvature) {
    if (curvature != 0.0f || !scale || !collider) {
        return curvature;
    }

    /* PanelCollider's node worldScale is HALF-EXTENTS (W_world/2, H_world/2, 0.5*S) */
    float w_world = 2.0f * fabsf_inline(scale->x);
    float h_world = 2.0f * fabsf_inline(scale->y);
    if (w_world < MIN_WORLD_W_M || h_world < MIN_WORLD_H_M) {
        return 0.0f;
    }

    ensure_config_fresh(now_monotonic_ms());

    NodeHandle nh = *(const NodeHandle *)collider;
    int32_t tid = resolve_task_id(&nh);
    if (tid == TASK_ID_CAPTION) {
        return 0.0f;
    }

    /* Prefer bit-exact R_world cached by PanelRenderer::UpdateMesh for this Task */
    if (tid > 0) {
        for (int i = 0; i < MAX_TRACKED_PANELS; ++i) {
            if (g_panels[i].valid && g_panels[i].task_id == tid) {
                float cw = g_panels[i].w_world;
                float max_w = (cw > w_world) ? cw : w_world;
                if (max_w > 0.01f && fabsf_inline(cw - w_world) <= 0.22f * max_w) {
                    float rw = g_panels[i].built_r_world;
                    return (rw > 0.0f) ? (1.0f / rw) : 0.0f;
                }
            }
        }
    }

    /* Fallback: compute directly using identical world-space adaptive model */
    float dist_m = compute_view_distance(&nh);
    float r_world = compute_world_radius(tid, w_world, h_world, dist_m);
    return (r_world > 0.0f) ? (1.0f / r_world) : 0.0f;
}

/*
 * HOOK 4: PanelRenderer::Update(const FrameTime&) @ 0x495b6d4
 * Replaces `bl MeshRenderer::GetPrimitiveCount@plt` (x0 = MeshRenderer*, x19 = PanelRenderer* this).
 * Live hot-reloads any panel whose config version changed or whose adaptive depth/scale drifted > 2.5%.
 */
static uint64_t aurahacks_panel_update_impl(void *mesh_renderer, void *panel_renderer)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_update"), naked, used))
void aurahacks_panel_update_hook(void) {
    __asm__ volatile(
        "bti c\n"
        "mov x1, x19\n"
        "b aurahacks_panel_update_impl\n"
    );
}

static uint64_t aurahacks_panel_update_impl(void *mesh_renderer, void *panel_renderer) {
    if (!mesh_renderer) {
        return 0;
    }
    uint64_t prims = plt_mesh_get_prim_count(mesh_renderer);
    if (prims == 0 || !panel_renderer) {
        return prims;
    }

    uint64_t now_ms = now_monotonic_ms();
    ensure_config_fresh(now_ms);

    float w_m = *(const float *)((const uint8_t *)panel_renderer + 0x1b4);
    float h_m = *(const float *)((const uint8_t *)panel_renderer + 0x1b8);
    if (w_m < 0.20f || h_m < 0.10f) {
        return prims;
    }

    uint32_t eid = *(const uint32_t *)panel_renderer;
    PanelCacheEntry *slot = find_or_alloc_panel_slot(eid);
    int ver_changed = (!slot->valid) || (slot->last_ver != g_cfg_ver);
    int depth_due = (now_ms == 0) || ((now_ms - slot->last_check_ms) >= DEPTH_CHECK_INTERVAL_MS);

    if (!ver_changed && !depth_due) {
        return prims;
    }

    /*
     * Only rebuild adaptive curvature when config changed, panel first appeared,
     * OR the panel ITSELF moved (>5 cm, e.g. dragged/recentered) or resized (>2.5%).
     * Do NOT rebuild on 6DoF head translation while the panel is stationary —
     * rebuilding 100-seg Vulkan meshes on every 3cm head lean causes severe Z-axis stutter!
     */
    if (!ver_changed && slot->valid) {
        NodeHandle nh = *(const NodeHandle *)panel_renderer;
        vec3f cur_pos = plt_node_get_world_pos(&nh);
        vec3f sc = plt_node_get_world_scale(&nh);
        float s = fabsf_inline(sc.x);
        if (s < 0.05f || s > 20.0f) s = 1.0f;
        float cur_w = w_m * s;
        float cur_h = h_m * s;
        float dx = cur_pos.x - slot->built_pos.x;
        float dy = cur_pos.y - slot->built_pos.y;
        float dz = cur_pos.z - slot->built_pos.z;
        float moved2 = dx * dx + dy * dy + dz * dz;
        float max_w = (cur_w > slot->w_world) ? cur_w : slot->w_world;
        float max_h = (cur_h > slot->h_world) ? cur_h : slot->h_world;
        int panel_moved = (moved2 > 0.0025f); /* > 5 cm */
        int panel_resized = (max_w > 0.01f && fabsf_inline(cur_w - slot->w_world) > 0.025f * max_w) ||
                            (max_h > 0.01f && fabsf_inline(cur_h - slot->h_world) > 0.025f * max_h);
        if (!panel_moved && !panel_resized) {
            slot->last_check_ms = now_ms;
            return prims;
        }
    }

    int32_t tid = TASK_ID_UNKNOWN;
    float w_world = 0.0f, h_world = 0.0f, dist_m = DEFAULT_DIST_M, scale = 1.0f, r_world = 0.0f;
    vec3f panel_pos = {0.0f, 0.0f, 0.0f};
    float r_local = compute_panel_radii(panel_renderer, w_m, h_m,
                                        &tid, &w_world, &h_world, &dist_m, &scale, &r_world,
                                        &panel_pos);

    int need_rebuild = 0;
    if (!slot->valid) {
        if (r_local > 0.0f) {
            need_rebuild = 1;
        } else {
            slot->task_id = tid;
            slot->built_r_local = 0.0f;
            slot->built_r_world = 0.0f;
            slot->w_world = w_world;
            slot->h_world = h_world;
            slot->built_pos = panel_pos;
            slot->last_ver = g_cfg_ver;
            slot->last_check_ms = now_ms;
            slot->valid = 1;
        }
    } else {
        int was_curved = (slot->built_r_local > 0.0f);
        int now_curved = (r_local > 0.0f);
        if (was_curved != now_curved) {
            need_rebuild = 1;
        } else if (now_curved) {
            float max_r = (r_local > slot->built_r_local) ? r_local : slot->built_r_local;
            float rel = fabsf_inline(r_local - slot->built_r_local) / max_r;
            float thresh = ver_changed ? 0.005f : 0.025f;
            if (rel > thresh) {
                need_rebuild = 1;
            }
        }
        slot->last_ver = g_cfg_ver;
        slot->last_check_ms = now_ms;
        slot->task_id = tid;
        slot->w_world = w_world;
        slot->h_world = h_world;
        slot->built_pos = panel_pos;
        if (!need_rebuild) {
            slot->built_r_world = (slot->built_r_local > 0.0f) ? (slot->built_r_local * scale) : 0.0f;
        }
    }

    if (need_rebuild) {
        fn_panel_update_mesh_all(panel_renderer);
    }

    return prims;
}

/* ============================================================================
 * 3D Two-Hand Strict Double/Triple-Clap Hand Tracking Mute/Unmute (Hooks 5..8)
 * ============================================================================ */

#define CLAP_PKT_MAGIC 0x434C4150u /* "CLAP" */

typedef struct {
    uint32_t magic;      /* CLAP_PKT_MAGIC */
    uint32_t hand_muted; /* 0=ON, 1=MUTED */
    uint32_t dt_ms;      /* inter-clap interval ms (0 for prop/CLI) */
    uint32_t source;     /* 1=clap gesture, 2=prop/CLI */
} ClapEventPacket;

static void wm_send_udp_raw(const void *buf, uint32_t len);

static void emit_clap_event(uint8_t hand_muted, uint32_t dt_ms, uint32_t source) {
    ClapEventPacket ev;
    ev.magic = CLAP_PKT_MAGIC;
    ev.hand_muted = (uint32_t)(hand_muted ? 1u : 0u);
    ev.dt_ms = dt_ms;
    ev.source = source;
    wm_send_udp_raw(&ev, (uint32_t)sizeof(ev));
}

typedef struct {
    uint32_t last_far_ms;
    uint32_t last_open_ms;
    uint32_t clap_ms;
    uint32_t cooldown_until_ms;
    uint32_t last_prop_ms;
    uint8_t stage;           /* 0=need_far, 1=armed, 2=in_clap, 3=opened */
    uint8_t clap_count;      /* completed crisp claps in current sequence */
    uint8_t need_claps;      /* 0=off, 2=strict double-clap (default), 3=triple-clap */
    uint8_t hand_muted;      /* 0=hands ON, 1=hands MUTED (Puck MOUSE/AirMouse only) */
    uint8_t just_unmuted;    /* 1=force immediate switch back to RAYCAST_HANDS (legacy ITM) */
    uint8_t prop_inited;     /* 0=uninitialized (.bss zero), 1=initialized */
    uint8_t prev_prop_tag;   /* last seen debug.aurahacks.hand_muted (buf[0]^buf[1]) */
    uint8_t seen_axrif;      /* 1=logged startup banner once */
} ClapState;

/* Non-static zero-init RW struct in extended PT_LOAD[4] .bss @ 0x4d48c00 */
ClapState g_clap;

static int clap_read_prop_raw(const char *key, char *buf) {
    int n = plt_property_get(key, buf);
    return (n > 0 && buf[0] != '\0') ? n : 0;
}

static uint8_t clap_read_need_claps(void) {
    char buf[96];
    if (!clap_read_prop_raw("debug.aurahacks.clap_toggle", buf)) {
        return 2u; /* Default: strict 2-clap */
    }
    if (buf[0] == '0' || buf[0] == 'f' || buf[0] == 'F') {
        return 0u; /* Disabled */
    }
    if (buf[0] == '2' || buf[0] == '3') {
        return 3u; /* Ultra-strict triple-clap */
    }
    return 2u;
}

static void sync_hand_props(ClapState *s, uint32_t now) {
    if (s->prop_inited && (uint32_t)(now - s->last_prop_ms) < 250u) {
        return;
    }
    s->last_prop_ms = now;
    char mbuf[96];
    uint8_t pm = 0;
    uint8_t tag = 0;
    if (clap_read_prop_raw("debug.aurahacks.hand_muted", mbuf)) {
        pm = (mbuf[0] == '1' || mbuf[0] == 't' || mbuf[0] == 'T') ? 1u : 0u;
        tag = (uint8_t)(mbuf[0] ^ mbuf[1]);
    }
    s->need_claps = clap_read_need_claps();
    if (!s->prop_inited) {
        s->prop_inited = 1;
        s->prev_prop_tag = tag;
        s->hand_muted = pm;
    } else if (tag != s->prev_prop_tag) {
        s->prev_prop_tag = tag;
        if (s->hand_muted && !pm) {
            s->just_unmuted = 1;
        }
        s->hand_muted = pm;
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF", "hand prop -> muted=%d need_claps=%d",
                      (int)pm, (int)s->need_claps);
        emit_clap_event(pm, 0u, 2u);
    }
}

/*
 * HOOK 5: AxrifInputManager::updateSourceStates() @ 0x48af638
 * Replaces `bl Axrif_UpdateHandsSourceState@plt` (x0 = Axrif_Context_t*, x1 = Axrif_HandsSourceState*).
 * Exact Axrif_HandsSourceState ABI verified in populateHandsSourceState (0x48afe48) and
 * libinteraction_framework_plugin.so::Axrif_UpdateHandsSourceState (0x13d08):
 *   +0x000: uint8_t is_valid
 *   +0x004: uint8_t left.is_tracked        +0x078: float left.pinch/grasp  +0x080: vec3f left.palm  +0x08c: left.surface_touch
 *   +0x0f0: uint8_t right.is_tracked       +0x164: float right.pinch/grasp +0x16c: vec3f right.palm +0x178: right.surface_touch
 */
__attribute__((section(".text.entry_clap"), used))
void aurahacks_axrif_update_hands(void *axrif_ctx, uint8_t *hands) {
    ClapState *s = &g_clap;
    uint32_t now = (uint32_t)now_monotonic_ms();
    sync_hand_props(s, now);

    if (!s->seen_axrif) {
        s->seen_axrif = 1;
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "AXRIF hands hook active (muted=%d need_claps=%d)",
                      (int)s->hand_muted, (int)s->need_claps);
    }

    if (s->need_claps >= 2u && hands && hands[0] && hands[0x04] && hands[0xF0]) {
        const float *lp = (const float *)(hands + 0x80);
        const float *rp = (const float *)(hands + 0x16C);
        float l2 = lp[0] * lp[0] + lp[1] * lp[1] + lp[2] * lp[2];
        float r2 = rp[0] * rp[0] + rp[1] * rp[1] + rp[2] * rp[2];

        if (l2 > 1e-6f && r2 > 1e-6f) {
            if ((int32_t)(now - s->cooldown_until_ms) < 0) {
                s->stage = 0;
                s->clap_count = 0;
            } else {
                float dx = lp[0] - rp[0];
                float dy = lp[1] - rp[1];
                float dz = lp[2] - rp[2];
                float d2 = dx * dx + dy * dy + dz * dz;
                float ady = fabsf_inline(dy);

                /* Strict physical clap thresholds (10cm rebound hysteresis + fast closing stroke
                 * + vertical palm alignment) to prevent typing, Puck-holding, and folding triggers. */
                const float CLOSE_D2 = 0.006084f; /* (0.078 m)^2 = 7.8 cm */
                const float OPEN_D2  = 0.030625f; /* (0.175 m)^2 = 17.5 cm */
                const float FAR_D2   = 0.040000f; /* (0.200 m)^2 = 20.0 cm */
                const float MAX_DY   = 0.070f;    /* 7.0 cm max vertical offset at impact */

                if (d2 > FAR_D2) {
                    s->last_far_ms = now;
                }

                uint8_t st = s->stage;
                uint32_t dt = now - s->clap_ms;
                if (st >= 2u && dt > 650u) {
                    s->clap_count = 0;
                    st = (d2 > FAR_D2) ? 1u : 0u;
                }

                if (st == 0u) {
                    if (d2 > FAR_D2) {
                        st = 1u;
                        s->clap_count = 0;
                    }
                } else if (st == 1u) {
                    if (d2 < CLOSE_D2) {
                        if (ady < MAX_DY && (uint32_t)(now - s->last_far_ms) <= 300u) {
                            s->clap_ms = now;
                            s->clap_count = 1u;
                            st = 2u;
                            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                                          "Clap 1/%d armed (muted=%d)",
                                          (int)s->need_claps, (int)s->hand_muted);
                        } else {
                            st = 0u;
                            s->clap_count = 0;
                        }
                    }
                } else if (st == 2u) {
                    if (d2 > OPEN_D2) {
                        s->last_open_ms = now;
                        st = 3u;
                    }
                } else if (st == 3u) {
                    if (d2 > OPEN_D2) {
                        s->last_open_ms = now;
                    } else if (d2 < CLOSE_D2) {
                        uint32_t close_ms = now - s->last_open_ms;
                        if (dt >= 180u && dt <= 650u && close_ms <= 300u && ady < MAX_DY) {
                            uint8_t cnt = (uint8_t)(s->clap_count + 1u);
                            s->clap_count = cnt;
                            s->clap_ms = now;
                            if (cnt >= s->need_claps) {
                                uint8_t next = (uint8_t)(s->hand_muted ^ 1u);
                                s->hand_muted = next;
                                if (!next) s->just_unmuted = 1;
                                s->cooldown_until_ms = now + 2000u;
                                st = 0u;
                                s->clap_count = 0;
                                plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                                              "Clap toggle (%d/%d) -> hand_muted=%d dt=%ums close=%ums",
                                              (int)cnt, (int)s->need_claps, (int)next,
                                              (unsigned)dt, (unsigned)close_ms);
                                emit_clap_event(next, dt, 1u);
                            } else {
                                st = 2u;
                                plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                                              "Clap %d/%d armed (dt=%ums)",
                                              (int)cnt, (int)s->need_claps, (unsigned)dt);
                            }
                        } else {
                            st = 0u;
                            s->clap_count = 0;
                        }
                    }
                }
                s->stage = st;
            }
        }
    } else if (s->stage >= 2u && (uint32_t)(now - s->clap_ms) > 650u) {
        s->stage = 0;
        s->clap_count = 0;
    }

    /* When muted, suppress all hand ray/pinch/poke/gaze-pinch/surface-touch inputs into AXRIF.
     * MouseModule stays active and never falls back to HMD head-gaze cursor. */
    if (s->hand_muted && hands) {
        hands[0x00] = 0;
        hands[0x04] = 0;
        hands[0x8C] = 0;
        hands[0xF0] = 0;
        hands[0x178] = 0;
        *(uint64_t *)(hands + 0x78) = 0;
        *(uint64_t *)(hands + 0x164) = 0;
    }

    plt_axrif_update_hands(axrif_ctx, hands);
}

/*
 * HOOK 6: InputTransitionManager::Update() @ 0x48de6b8
 * Replaces `bl HandleInputModeChanges@plt`.
 * Locks InputModeType to MOUSE (4) when muted (never HMD_FALLBACK head cursor),
 * preserving CONTROLLER (2) / SURFACE_TOUCH (12), and immediately restores RAYCAST_HANDS (1) on unmute.
 */
__attribute__((section(".text.entry_input"), used))
void aurahacks_handle_input_mode(uint8_t *itm) {
    ClapState *s = &g_clap;
    plt_handle_input_mode_changes(itm);
    sync_hand_props(s, (uint32_t)now_monotonic_ms());

    uint32_t *cur_mode = (uint32_t *)(itm + 0x04);
    uint8_t *changed = (uint8_t *)(itm + 0x29);
    uint32_t m = *cur_mode;

    if (s->hand_muted) {
        if (m != 4u && m != 2u && m != 12u) {
            *cur_mode = 4u; /* InputModeType::MOUSE */
            *changed = 1u;
        }
    } else if (s->just_unmuted) {
        s->just_unmuted = 0;
        if (m == 4u || m == 7u) {
            *cur_mode = 1u; /* InputModeType::RAYCAST_HANDS */
            *changed = 1u;
        }
    }
}

/*
 * HOOK 7: Hand::Update() @ 0x4aa91f0
 * Replaces `bl HandRenderer::SetDrawMode@plt`. Hides 3D hand wireframe/glow when muted.
 */
__attribute__((section(".text.entry_handdraw"), used))
void aurahacks_hand_set_draw_mode(void *renderer, int draw_mode) {
    if (g_clap.hand_muted) {
        draw_mode = 0; /* HandRendererState::DrawMode::NONE */
    }
    plt_hand_set_draw_mode(renderer, draw_mode);
}

/*
 * HOOK 8: GestureNavigationInput::updateState() @ 0x4900928
 * Replaces `bl GestureNavigationInput::getIsGnavDisplayed@plt`.
 * Suppresses palm-facing Home/Back gesture navigation icon & pinch while muted.
 */
__attribute__((section(".text.entry_gnav"), used))
int aurahacks_is_gnav_displayed(void *gnav, const void *hand_actions) {
    if (g_clap.hand_muted) {
        return 0;
    }
    return plt_is_gnav_displayed(gnav, hand_actions);
}

/* ============================================================================
 * WiredMirror Desktop Input Forwarding (Hooks 9..10 -> aura_inputd UDP 19838)
 *
 * Captures raycast hover, air-tap pinch click/drag, Puck mouse left/right/middle
 * click/drag, and scroll events targeting WiredMirrorGen3 (`debug.aurahacks.wm_task`)
 * directly from SpaceFlinger's InputDispatcher (curved-panel-exact pixel coords)
 * and forwards a 40-byte non-blocking UDP packet to aura_inputd -> USB HID (/dev/hidg0).
 * ============================================================================ */

#define WM_AF_INET       2
#define WM_SOCK_DGRAM    2
#define WM_SOCK_NONBLOCK 0x00000800
#define WM_SOCK_CLOEXEC  0x00080000
#define WM_UDP_PORT_BE   0x7E4Du      /* htons(19838) = 0x4D7E -> LE u16 0x7E4D */
#define WM_LOOPBACK_BE   0x0100007Fu  /* htonl(127.0.0.1) */
#define WM_PKT_MAGIC     0x41555241u  /* "AURA" */

typedef struct {
    uint16_t sin_family;
    uint16_t sin_port;
    uint32_t sin_addr;
    uint8_t  sin_zero[8];
} WmSockAddrIn;

typedef struct {
    uint32_t magic;
    int32_t  task_id;
    uint32_t device_type;
    int32_t  pointer_type;
    uint32_t buttons;
    uint32_t flags;       /* bit0=is_clicking, bit1=is_inside, bit2=ongoing */
    float    hit_x;
    float    hit_y;
    float    scroll_x;
    float    scroll_y;
} WmInputPacket;

static int32_t  g_wm_task_id;        /* 0 = disabled / not running */
static int32_t  g_wm_udp_fd_plus1;   /* 0 = closed, >0 = fd + 1 */
static uint64_t g_wm_last_prop_ms;
static uint8_t  g_wm_logged_first;

static void sync_wm_task_prop(uint64_t now_ms) {
    if (g_wm_last_prop_ms != 0 && now_ms > 0 && (now_ms - g_wm_last_prop_ms) < 250ULL) {
        return;
    }
    g_wm_last_prop_ms = now_ms ? now_ms : 1ULL;
    g_wm_task_id = (int32_t)read_prop_uint("debug.aurahacks.wm_task", 0u);
}

static void wm_send_udp_raw(const void *buf, uint32_t len) {
    int fd = g_wm_udp_fd_plus1 - 1;
    if (fd < 0) {
        fd = plt_socket(WM_AF_INET, WM_SOCK_DGRAM | WM_SOCK_NONBLOCK | WM_SOCK_CLOEXEC, 0);
        if (fd < 0) return;
        WmSockAddrIn addr;
        addr.sin_family = WM_AF_INET;
        addr.sin_port = WM_UDP_PORT_BE;
        addr.sin_addr = WM_LOOPBACK_BE;
        for (int i = 0; i < 8; ++i) addr.sin_zero[i] = 0;
        if (plt_connect(fd, &addr, (uint32_t)sizeof(addr)) != 0) {
            plt_close(fd);
            return;
        }
        g_wm_udp_fd_plus1 = fd + 1;
    }
    if (plt_write(fd, buf, (uint64_t)len) < 0) {
        /* Connected UDP sockets report stale ICMP ECONNREFUSED after daemon restarts;
         * the first write clears sk_err so one immediate retry guarantees delivery. */
        (void)plt_write(fd, buf, (uint64_t)len);
    }
}

static void wm_send_udp(const WmInputPacket *pkt) {
    wm_send_udp_raw(pkt, (uint32_t)sizeof(*pkt));
}

static void aurahacks_forward_wm_input(const NodeHandle *nh, uint32_t device_type,
                                       const uint8_t *args, uint32_t ongoing)
    __attribute__((used, noinline));

static void aurahacks_forward_wm_input(const NodeHandle *nh, uint32_t device_type,
                                       const uint8_t *args, uint32_t ongoing) {
    if (!nh || !args) return;
    uint64_t now_ms = now_monotonic_ms();
    sync_wm_task_prop(now_ms);
    if (g_wm_task_id <= 0) return;

    int32_t tid = resolve_task_id(nh);
    if (tid != g_wm_task_id) return;

    WmInputPacket pkt;
    pkt.magic        = WM_PKT_MAGIC;
    pkt.task_id      = tid;
    pkt.device_type  = device_type;
    pkt.pointer_type = *(const int32_t *)(args + 0x00);
    uint8_t clicking = *(const uint8_t *)(args + 0x04);
    pkt.buttons      = *(const uint32_t *)(args + 0x08);
    pkt.hit_x        = *(const float *)(args + 0x10);
    pkt.hit_y        = *(const float *)(args + 0x14);
    uint8_t inside   = *(const uint8_t *)(args + 0x18);
    pkt.scroll_x     = *(const float *)(args + 0x20);
    pkt.scroll_y     = *(const float *)(args + 0x24);
    pkt.flags        = (clicking ? 1u : 0u) | (inside ? 2u : 0u) | (ongoing ? 4u : 0u);

    if (!g_wm_logged_first) {
        g_wm_logged_first = 1;
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "wm_hid first hit: task=%d dev=%u ptr=%d px=(%.1f,%.1f) btn=%u flg=%u",
                      tid, device_type, pkt.pointer_type,
                      (double)pkt.hit_x, (double)pkt.hit_y, pkt.buttons, pkt.flags);
    }
    wm_send_udp(&pkt);
}

/*
 * HOOK 9: InputDispatcher::dispatchOngoingGesture @ 0x48c13a8 (replaces `blr x8` -> addPointer)
 * Caller stack: [sp+0x08] = NodeHandle of hit panel; x0=proxy, w1=device_type, x2=PointerArgs*, x8=fn.
 */
__attribute__((section(".text.entry_wm_ongoing"), naked, used))
void aurahacks_wm_input_ongoing(void) {
    __asm__ volatile(
        "bti c\n"
        "add x9, sp, #0x08\n"
        "stp x29, x30, [sp, #-0x40]!\n"
        "stp x0, x1, [sp, #0x10]\n"
        "stp x2, x8, [sp, #0x20]\n"
        "str x9, [sp, #0x30]\n"
        "blr x8\n"
        "ldr x0, [sp, #0x30]\n"
        "ldr w1, [sp, #0x18]\n"
        "ldr x2, [sp, #0x20]\n"
        "mov w3, #1\n"
        "bl aurahacks_forward_wm_input\n"
        "ldp x29, x30, [sp], #0x40\n"
        "ret\n"
    );
}

/*
 * HOOK 10: InputDispatcher::dispatchWithoutOngoingGesture @ 0x48c1930 (replaces `blr x8` -> addPointer)
 * Caller stack: [sp+0x10] = NodeHandle of hit panel; x0=proxy, w1=device_type, x2=PointerArgs*, x8=fn.
 */
__attribute__((section(".text.entry_wm_hover"), naked, used))
void aurahacks_wm_input_hover(void) {
    __asm__ volatile(
        "bti c\n"
        "add x9, sp, #0x10\n"
        "stp x29, x30, [sp, #-0x40]!\n"
        "stp x0, x1, [sp, #0x10]\n"
        "stp x2, x8, [sp, #0x20]\n"
        "str x9, [sp, #0x30]\n"
        "blr x8\n"
        "ldr x0, [sp, #0x30]\n"
        "ldr w1, [sp, #0x18]\n"
        "ldr x2, [sp, #0x20]\n"
        "mov w3, #0\n"
        "bl aurahacks_forward_wm_input\n"
        "ldp x29, x30, [sp], #0x40\n"
        "ret\n"
    );
}
