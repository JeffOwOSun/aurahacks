/*
 * AuraHacks SpaceFlinger Native Hooks v3.3 (ARM64 freestanding ELF64 extension)
 *
 * Linked directly into appended 16 KB RX PT_LOAD @ VA 0x4d4a000 with 5 KB zero-init
 * RW .bss @ VA 0x4d48c00 (extending stock PT_LOAD[4] p_memsz) in
 * /system_ext/lib64/libspaceflinger_jni_vulkan.so.
 *
 * Runtime Android system properties in `debug.aurahacks.*` (u:object_r:debug_prop:s0,
 * natively readable by com.android.systemui `platform_app` under Enforcing SELinux;
 * persisted across reboots via /data/adb/aurahacks/{panel,hand}.conf + KernelSU boot restore):
 *   debug.aurahacks.panel_ver    (int)   : monotonic config generation counter (bumped on every change)
 *   debug.aurahacks.panel_ss     (float) : 2D precomposition supersampling multiplier (1.0..3.0, default 2.0, max 4096x4096)
 *   debug.aurahacks.curve_str    (float) : global wrap strength % (0 = flat, 100 = eye-centered R == D, up to 150)
 *   debug.aurahacks.curve_asp    (float) : minimum aspect ratio for Auto mode (1.85 = ultrawide, 1.50 = 16:10+, 0 = all)
 *   debug.aurahacks.curve_ov     (str)   : per-window overrides "taskId:strength,taskId:strength,..." (0 = force flat)
 *   debug.aurahacks.curve_ov2    (str)   : optional overflow per-window overrides
 *   debug.aurahacks.hand_muted   (str)   : "1" mutes hand tracking/glow/gnav (locks MOUSE, no HMD head cursor), "0" enables
 *   debug.aurahacks.clap_toggle  (str)   : "1" enables 26-joint 6DoF geometric double-clap (default "0" opt-in), "3" triple
 *   debug.aurahacks.wm_task      (int)   : WiredMirror taskId for USB HID forwarding (UDP 19838)
 *   debug.aurahacks.fov_clamp    (int)   : 1 = real optical FOV soft leash + 2D overshoot self-calibration (default 1)
 *   debug.aurahacks.fov_scale    (int)   : optical FOV clamp scale % (55..115, default 88 of XREAL Aura 58.4x34.7 deg FOV)
 *   debug.aurahacks.laser_mode   (int)   : 1 = unified absolute 3DoF laser pointer + auto-sleep + touch swipe (default 1)
 *   debug.aurahacks.laser_beam   (int)   : 1 = proximal fading 3D Vulkan laser tail via imp::debug_draw::DrawSpace (default 1)
 *   debug.aurahacks.laser_sens   (float) : Angular sensitivity multiplier 0.40..2.50 (default 1.0)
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

/* filament::math::quatf verified from OpenXRPanoramicLayerRenderer::Update @ 0x48728f4: (x, y, z, w) */
typedef struct {
    float x, y, z, w;
} Quat4;

/* Axrif_MouseSourceState exact ABI verified from populateMouseSourceState @ 0x48b03b4
 * and ImpressPoseToAxrifPose @ 0x48b6440 (28-byte Transform pose copied verbatim to +0x04..+0x1f). */
typedef struct {
    uint8_t is_valid;      /* +0x00: 1 when CPM/AXRIF mouse peripheral is active */
    uint8_t pad0[3];       /* +0x01..+0x03 */
    vec3f   position;      /* +0x04..+0x0f: world-space ray origin */
    Quat4   orientation;   /* +0x10..+0x1f: world-space quat (x,y,z,w); local -Z is ray forward */
    uint8_t btn_primary;   /* +0x20 */
    uint8_t btn_secondary; /* +0x21 */
    uint8_t btn_tertiary;  /* +0x22 */
    uint8_t pad1;          /* +0x23 */
    float   scroll_x;      /* +0x24 */
    float   scroll_y;      /* +0x28 */
    uint8_t has_scroll;    /* +0x2c */
    uint8_t pad2[3];       /* +0x2d..+0x2f */
} AxrifMouseSourceState;
_Static_assert(__builtin_offsetof(AxrifMouseSourceState, position) == 0x04, "position offset");
_Static_assert(__builtin_offsetof(AxrifMouseSourceState, orientation) == 0x10, "orientation offset");
_Static_assert(__builtin_offsetof(AxrifMouseSourceState, btn_primary) == 0x20, "btn_primary offset");
_Static_assert(__builtin_offsetof(AxrifMouseSourceState, scroll_x) == 0x24, "scroll_x offset");
_Static_assert(__builtin_offsetof(AxrifMouseSourceState, has_scroll) == 0x2c, "has_scroll offset");

/* Khronos OpenXR XrHandJointLocationEXT (40 bytes) verified in OpenXrHandActions @ 0x4a1d458 */
typedef struct {
    uint64_t flags;   /* +0x00: bit0=ORI_VALID, bit1=POS_VALID */
    Quat4    rot;     /* +0x08..+0x17: (x, y, z, w); local -Y=palm normal, -Z=finger forward */
    vec3f    pos;     /* +0x18..+0x23: world position (m) */
    float    radius;  /* +0x24..+0x27 */
} XrHandJointLocation;
_Static_assert(sizeof(XrHandJointLocation) == 0x28, "XrHandJointLocation must be 40 bytes");
_Static_assert(__builtin_offsetof(XrHandJointLocation, rot) == 0x08, "rot offset");
_Static_assert(__builtin_offsetof(XrHandJointLocation, pos) == 0x18, "pos offset");

#define XR_JOINT_PALM             0
#define XR_JOINT_INDEX_PROXIMAL   7
#define XR_JOINT_INDEX_TIP       10
#define XR_JOINT_MIDDLE_PROXIMAL 12
#define XR_JOINT_MIDDLE_TIP      15
#define XR_JOINT_RING_PROXIMAL   17
#define XR_JOINT_RING_TIP        20
#define XR_LOC_POS_VALID          2ULL
#define XR_LOC_POSE_VALID         3ULL

/* Real XREAL Aura optical frustum tangents from dumpsys cpm (left_fov = +/-0.509374 x +/-0.303251 rad) */
#define OPTICAL_TAN_X 0.55843f
#define OPTICAL_TAN_Y 0.31289f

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
    float cx, cy, cz;
    float hx, hy, hz;
} Box6f;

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

/* Hook 11 (Absolute 3DoF Laser + Real Optical FOV Soft Leash + Auto-Off) + Hook 12 (Proximal Fading Beam) .bss state */
static void *g_cached_base_view;
static uint8_t g_fov_cfg_loaded;
static uint8_t g_fov_clamp_en;
static uint8_t g_laser_en;
static uint8_t g_laser_beam_en;
static float g_fov_scale;
static float g_laser_prop_sens;
static uint64_t g_fov_cfg_poll_ms;
static uint8_t g_mouse_init;
static uint8_t g_mouse_was_clamped;
static uint8_t g_was_laser_live;
static vec3f g_mouse_raw_prev;
static uint64_t g_ext_mouse_ms;
static uint64_t g_last_bump_ms;
static int32_t g_bump_sock_p1; /* 0 = uninit, -1 = disabled, >0 = fd + 1 */

/* Absolute 3DoF Laser Pointer live UDP receiver (127.0.0.1:19839), pose & direct touch-swipe state */
static int32_t g_laser_rx_sock_p1;
static uint8_t g_laser_aligned;
static float g_laser_raw_yaw;
static float g_laser_raw_pitch;
static float g_laser_pkt_sens;
static uint32_t g_laser_pkt_flags;
static uint64_t g_laser_last_rx_ms;
static float g_laser_swipe_dx;
static float g_laser_swipe_dy;
static float g_laser_yaw_off;
static float g_laser_pitch_off;
static vec3f g_last_beam_origin;
static vec3f g_last_beam_dir;
static uint32_t g_last_beam_flags;
static uint64_t g_last_beam_ms;
static uint8_t g_swipe_active;
static float g_swipe_anchor_x;
static float g_swipe_anchor_y;
static uint8_t g_swipe_args[0x68];

/* Hook 13..17 curved resize handle diagnostic bitmask (one-shot per source/reason) */
static uint32_t g_hl_diag_mask;

/* External PLT & local .text symbols resolved via ld.lld --defsym */
extern int plt_property_get(const char *key, char *val);
extern double plt_atof(const char *s);
extern float plt_atan2f(float y, float x);
extern float plt_asinf(float x);
extern float plt_sinf(float x);
extern float plt_cosf(float x);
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
extern Quat4 plt_node_get_world_rot(const NodeHandle *nh);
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
extern void plt_axrif_update_mouse(void *axrif_ctx, AxrifMouseSourceState *mouse_state);
extern void plt_mouse_update_pos_scale(void *mouse_platform, const uint8_t *raycast_state);
extern void plt_drawspace_ctor(void *ds, uint64_t entity, uint32_t duration_frames, uint32_t vertex_space);
extern void plt_drawspace_line(void *ds, const vec3f *p0, const vec3f *p1, const uint8_t rgba[4]);
extern void plt_drawspace_dtor(void *ds);
extern float plt_frametime_get_delta_seconds(const void *ft);
extern void plt_highlight_set_curvature_radius(void *hv, float radius);
extern void plt_highlight_set_highlight_state(void *hv, int state);
extern vec3f plt_node_local_from_world_point(const NodeHandle *nh, const vec3f *world_pt);
extern vec3f plt_node_get_local_pos(const NodeHandle *nh);
extern CompHandle32 plt_node_add_curved_quad_collider(const NodeHandle *nh, const vec2f *size, float *radius);
extern void *plt_get_box_collider_pool(void *comp_mgr);
extern void *plt_get_cqc_pool(void *comp_mgr);
extern void *plt_pool_add(void *pool, NodeHandle nh);
extern void plt_pool_remove(void *pool, uint32_t entity);
extern CompHandle32 plt_setup_box_collider(void *comp_mgr, const CompHandle32 *handle, const Box6f *box);
extern void plt_registry_get_hand_tracking(void); /* indirect x8 return: StatusOr<ref<IOpenXrHandTrackingActions>> */
extern void plt_status_unref(void *status_rep);

/* Forward declarations for shared quaternion/camera math used by both Hook 5 (6DoF Clap) & Hook 11 (3DoF Laser) */
static vec3f vec3_norm(vec3f v);
static Quat4 quat_norm(Quat4 q);
static inline Quat4 quat_conj(Quat4 q);
static vec3f quat_rotate(Quat4 q, vec3f v);
static int get_eye_world_rot(Quat4 *out_q);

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

static int get_eye_world_pos(const NodeHandle *nh, vec3f *out_eye) {
    if (!nh || !nh->node_impl) return 0;
    void *base_view = *(void *const *)nh->node_impl;
    if (!base_view) return 0;
    g_cached_base_view = base_view;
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

    if (!g_cached_base_view) {
        NodeHandle pnh = *(const NodeHandle *)panel_renderer;
        if (pnh.node_impl) {
            g_cached_base_view = *(void *const *)pnh.node_impl;
        }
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
        return 0u; /* Default OFF (opt-in via AuraHacks toggle or xr-panel clap on) */
    }
    if (buf[0] == '0' || buf[0] == 'f' || buf[0] == 'F') {
        return 0u; /* Disabled */
    }
    if (buf[0] == '2' || buf[0] == '3') {
        return 3u; /* Ultra-strict triple-clap */
    }
    return 2u;
}

typedef struct {
    uint64_t status;
    void *ptr;
} StatusOrPtr;

static int get_openxr_hand_joints(const XrHandJointLocation **out_l, const XrHandJointLocation **out_r) {
    void *base_view = g_cached_base_view;
    if (!base_view) return 0;
    void *const *bv_vt = *(void *const *const *)base_view;
    if (!bv_vt) return 0;
    typedef void *(*GetRegFn)(void *);
    GetRegFn get_reg = (GetRegFn)bv_vt[0xf0 / 8];
    if (!get_reg) return 0;
    void *reg = get_reg(base_view);
    if (!reg) return 0;

    StatusOrPtr sr;
    sr.status = 0;
    sr.ptr = 0;
    __asm__ volatile(
        "mov x8, %0\n"
        "mov x0, %1\n"
        "bl plt_registry_get_hand_tracking\n"
        :
        : "r"(&sr), "r"(reg)
        : "x0", "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10",
          "x11", "x12", "x13", "x14", "x15", "x16", "x17", "x30",
          "v0", "v1", "v2", "v3", "v4", "v5", "v6", "v7", "memory"
    );
    if (sr.status != 1ULL) {
        if ((sr.status & 1ULL) == 0ULL && sr.status != 0ULL) {
            plt_status_unref((void *)sr.status);
        }
        return 0;
    }
    void *ht = sr.ptr;
    if (!ht) return 0;
    void *const *ht_vt = *(void *const *const *)ht;
    if (!ht_vt) return 0;
    typedef void *(*GetHandFn)(void *, int);
    GetHandFn get_hand = (GetHandFn)ht_vt[0x18 / 8];
    if (!get_hand) return 0;

    void *ha_l = get_hand(ht, 0);
    void *ha_r = get_hand(ht, 1);
    if (!ha_l || !ha_r) return 0;

    void *const *l_vt = *(void *const *const *)ha_l;
    void *const *r_vt = *(void *const *const *)ha_r;
    if (!l_vt || !r_vt) return 0;
    typedef int (*IsActiveFn)(void *);
    typedef const XrHandJointLocation *const *(*GetVecFn)(void *);
    if (!((IsActiveFn)l_vt[0x10 / 8])(ha_l) || !((IsActiveFn)r_vt[0x10 / 8])(ha_r)) {
        return 0;
    }
    const XrHandJointLocation *const *vl = ((GetVecFn)l_vt[0x18 / 8])(ha_l);
    const XrHandJointLocation *const *vr = ((GetVecFn)r_vt[0x18 / 8])(ha_r);
    if (!vl || !vr || !vl[0] || !vl[1] || !vr[0] || !vr[1]) return 0;
    if ((vl[1] - vl[0]) < 26 || (vr[1] - vr[0]) < 26) return 0;
    *out_l = vl[0];
    *out_r = vr[0];
    return 1;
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

/* Verify index, middle, and ring fingers are extended straight & coplanar with flat palm. */
static int hand_fingers_flat(const XrHandJointLocation *j, vec3f palm_n, vec3f palm_f) {
    static const uint8_t prox_idx[3] = {XR_JOINT_INDEX_PROXIMAL, XR_JOINT_MIDDLE_PROXIMAL, XR_JOINT_RING_PROXIMAL};
    static const uint8_t tip_idx[3]  = {XR_JOINT_INDEX_TIP,      XR_JOINT_MIDDLE_TIP,      XR_JOINT_RING_TIP};
    for (int k = 0; k < 3; ++k) {
        const XrHandJointLocation *jp = &j[prox_idx[k]];
        const XrHandJointLocation *jt = &j[tip_idx[k]];
        if (((jp->flags & XR_LOC_POS_VALID) == 0ULL) || ((jt->flags & XR_LOC_POS_VALID) == 0ULL)) {
            return 0;
        }
        vec3f v = {jt->pos.x - jp->pos.x, jt->pos.y - jp->pos.y, jt->pos.z - jp->pos.z};
        float l2 = vec3_dot(v, v);
        if (l2 < 0.002304f) { /* (0.048 m)^2: curled finger / fist / holding Puck */
            return 0;
        }
        float inv = 1.0f / sqrtf_inline(l2);
        vec3f u = {v.x * inv, v.y * inv, v.z * inv};
        if (vec3_dot(u, palm_f) < 0.60f || fabsf_inline(vec3_dot(u, palm_n)) > 0.50f) {
            return 0;
        }
    }
    return 1;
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
 *
 * v3.2 26-Joint 6DoF Geometric Clap Classifier:
 *   Reads the true 26-joint OpenXR skeleton (XrHandJointLocationEXT[26]) directly from
 *   IOpenXrHandTrackingActions (fixing the v3.0 bug where hands+0x80/0x16C were palm linear
 *   velocities rather than positions!). Enforces full 6DoF clap geometry in HMD eye space:
 *     1. Flat open hands: index/middle/ring fingers extended straight (>=4.8cm) & coplanar with palm, pinch < 0.35.
 *     2. Opposing palm normals (local -Y) in vertical Y-Z contact plane:
 *        nL·nR < -0.55, nL_eye.x > +0.50 (facing right), nR_eye.x < -0.50 (facing left), |n_eye.y| < 0.65.
 *     3. Facing-each-other open stance before closing (rejects typing, back-of-hands, horizontal slaps).
 *     4. Parallel finger axes (fL·fR > +0.50) & aligned fingertip contact (mean tip dist < 7.0cm).
 *     5. Tight eye-space palm contact (d < 5.8cm, |dy| < 5.0cm, |dz| < 5.5cm) + crisp 16.5cm rebound.
 */
__attribute__((section(".text.entry_clap"), used))
void aurahacks_axrif_update_hands(void *axrif_ctx, uint8_t *hands) {
    ClapState *s = &g_clap;
    uint32_t now = (uint32_t)now_monotonic_ms();
    sync_hand_props(s, now);

    if (!s->seen_axrif) {
        s->seen_axrif = 1;
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "AXRIF hands hook v3.2 (6DoF 26-joint clap) active (muted=%d need_claps=%d)",
                      (int)s->hand_muted, (int)s->need_claps);
    }

    const XrHandJointLocation *jL = 0;
    const XrHandJointLocation *jR = 0;
    Quat4 cam_q;
    if (s->need_claps >= 2u && hands && hands[0] && hands[0x04] && hands[0xF0] &&
        get_openxr_hand_joints(&jL, &jR) && get_eye_world_rot(&cam_q) &&
        ((jL[XR_JOINT_PALM].flags & XR_LOC_POSE_VALID) == XR_LOC_POSE_VALID) &&
        ((jR[XR_JOINT_PALM].flags & XR_LOC_POSE_VALID) == XR_LOC_POSE_VALID)) {

        if ((int32_t)(now - s->cooldown_until_ms) < 0) {
            s->stage = 0;
            s->clap_count = 0;
        } else {
            const vec3f local_palm_n = {0.0f, -1.0f, 0.0f}; /* OpenXR XR_EXT_hand_tracking outward palm normal */
            const vec3f local_fwd    = {0.0f,  0.0f, -1.0f}; /* OpenXR distal finger forward axis */
            Quat4 qL = quat_norm(jL[XR_JOINT_PALM].rot);
            Quat4 qR = quat_norm(jR[XR_JOINT_PALM].rot);
            vec3f nL = vec3_norm(quat_rotate(qL, local_palm_n));
            vec3f nR = vec3_norm(quat_rotate(qR, local_palm_n));
            vec3f fL = vec3_norm(quat_rotate(qL, local_fwd));
            vec3f fR = vec3_norm(quat_rotate(qR, local_fwd));

            Quat4 q_eye_inv = quat_conj(cam_q);
            vec3f nL_eye = quat_rotate(q_eye_inv, nL);
            vec3f nR_eye = quat_rotate(q_eye_inv, nR);

            vec3f pL = jL[XR_JOINT_PALM].pos;
            vec3f pR = jR[XR_JOINT_PALM].pos;
            vec3f dp_w = {pR.x - pL.x, pR.y - pL.y, pR.z - pL.z};
            vec3f dp_eye = quat_rotate(q_eye_inv, dp_w);
            float d2 = vec3_dot(dp_eye, dp_eye);

            /* Open stance requires palms ALREADY facing each other across the Y-Z plane (rejects typing!) */
            int facing_open = (nL_eye.x > 0.35f) && (nR_eye.x < -0.35f) && (dp_eye.x > 0.080f);

            const float CLOSE_D2 = 0.003364f; /* (0.058 m)^2 = 5.8 cm bone-center palm contact */
            const float OPEN_D2  = 0.027225f; /* (0.165 m)^2 = 16.5 cm crisp rebound */
            const float FAR_D2   = 0.040000f; /* (0.200 m)^2 = 20.0 cm armed open stance */

            if (d2 > FAR_D2 && facing_open) {
                s->last_far_ms = now;
            }

            uint8_t st = s->stage;
            uint32_t dt = now - s->clap_ms;
            if (st >= 2u && dt > 680u) {
                s->clap_count = 0;
                st = (d2 > FAR_D2 && facing_open) ? 1u : 0u;
            }

            if (st == 0u) {
                if (d2 > FAR_D2 && facing_open) {
                    st = 1u;
                    s->clap_count = 0;
                }
            } else if (st == 2u) {
                if (d2 > OPEN_D2 && facing_open) {
                    s->last_open_ms = now;
                    st = 3u;
                }
            } else if (st == 1u || st == 3u) {
                if (st == 3u && d2 > OPEN_D2 && facing_open) {
                    s->last_open_ms = now;
                } else if (d2 < CLOSE_D2) {
                    float pinch_l = *(const float *)(hands + 0x78);
                    float pinch_r = *(const float *)(hands + 0x164);
                    float n_dot = vec3_dot(nL, nR);
                    float f_dot = vec3_dot(fL, fR);

                    int geom_ok = (pinch_l < 0.35f && pinch_r < 0.35f) &&
                                  (n_dot < -0.55f) &&
                                  (nL_eye.x > 0.50f && nR_eye.x < -0.50f) &&
                                  (fabsf_inline(nL_eye.y) < 0.65f && fabsf_inline(nR_eye.y) < 0.65f) &&
                                  (dp_eye.x > -0.020f) &&
                                  (fabsf_inline(dp_eye.y) < 0.050f && fabsf_inline(dp_eye.z) < 0.055f) &&
                                  (f_dot > 0.50f) &&
                                  hand_fingers_flat(jL, nL, fL) &&
                                  hand_fingers_flat(jR, nR, fR);

                    if (geom_ok) {
                        float d_idx = vec3_dist(jL[XR_JOINT_INDEX_TIP].pos,  jR[XR_JOINT_INDEX_TIP].pos);
                        float d_mid = vec3_dist(jL[XR_JOINT_MIDDLE_TIP].pos, jR[XR_JOINT_MIDDLE_TIP].pos);
                        float d_rng = vec3_dist(jL[XR_JOINT_RING_TIP].pos,   jR[XR_JOINT_RING_TIP].pos);
                        float tip_avg = (d_idx + d_mid + d_rng) * 0.33333334f;
                        if (tip_avg >= 0.070f || d_mid >= 0.072f) {
                            geom_ok = 0;
                        }
                    }

                    uint32_t close_ms = now - ((st == 1u) ? s->last_far_ms : s->last_open_ms);
                    int time_ok = (close_ms <= 320u) && (st == 1u || (dt >= 160u && dt <= 680u));

                    if (geom_ok && time_ok) {
                        if (st == 1u) {
                            s->clap_ms = now;
                            s->clap_count = 1u;
                            st = 2u;
                            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                                          "6DoF Clap 1/%d armed (nLx=%.2f nRx=%.2f nd=%.2f fd=%.2f)",
                                          (int)s->need_claps, (double)nL_eye.x, (double)nR_eye.x,
                                          (double)n_dot, (double)f_dot);
                        } else {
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
                                              "6DoF Clap toggle (%d/%d) -> hand_muted=%d dt=%ums close=%ums",
                                              (int)cnt, (int)s->need_claps, (int)next,
                                              (unsigned)dt, (unsigned)close_ms);
                                emit_clap_event(next, dt, 1u);
                            } else {
                                st = 2u;
                                plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                                              "6DoF Clap %d/%d armed (dt=%ums)",
                                              (int)cnt, (int)s->need_claps, (unsigned)dt);
                            }
                        }
                    } else {
                        st = 0u;
                        s->clap_count = 0;
                    }
                }
            }
            s->stage = st;
        }
    } else if (s->stage >= 2u && (uint32_t)(now - s->clap_ms) > 680u) {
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
 *
 * Also drives v3.3 Direct Touchscreen Finger-Swipe: while the user slides a finger on the Puck
 * touchpad over any native Android window (non-WiredMirror), converts the hover into a genuine
 * 90 Hz SOURCE_TOUCHSCREEN / TOOL_TYPE_FINGER drag (device_type=1, ACTION_DOWN -> ACTION_MOVE ->
 * ACTION_UP) anchored at the laser point so every app gets 1:1 finger tracking, rubber-band
 * overscroll, and native Android VelocityTracker/OverScroller kinetic fling inertia!
 */
static void aurahacks_wm_hover_impl(void *proxy, uint32_t dev_type, const uint8_t *args,
                                    void *add_ptr_fn, const NodeHandle *nh)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_wm_hover"), naked, used))
void aurahacks_wm_input_hover(void) {
    __asm__ volatile(
        "bti c\n"
        "add x4, sp, #0x10\n"
        "mov x3, x8\n"
        "b aurahacks_wm_hover_impl\n"
    );
}

static void aurahacks_wm_hover_impl(void *proxy, uint32_t dev_type, const uint8_t *args,
                                    void *add_ptr_fn, const NodeHandle *nh) {
    typedef void (*AddPtrFn)(void *, uint32_t, const void *);
    AddPtrFn add_ptr = (AddPtrFn)add_ptr_fn;

    if (dev_type == 4u && args && nh) {
        uint64_t now_ms = now_monotonic_ms();
        sync_wm_task_prop(now_ms);
        int is_wm = (g_wm_task_id > 0 && resolve_task_id(nh) == g_wm_task_id);
        int swipe_now = !is_wm && g_laser_en && ((g_laser_pkt_flags & 33u) == 33u) &&
                        (now_ms != 0 && (now_ms - g_laser_last_rx_ms) < 250ULL);

        if (swipe_now) {
            if (!g_swipe_active) {
                for (int i = 0; i < 0x68; ++i) g_swipe_args[i] = args[i];
                g_swipe_anchor_x = *(const float *)(args + 0x10);
                g_swipe_anchor_y = *(const float *)(args + 0x14);
                g_swipe_active = 1;
            }
            /* Keep tracing/event ID fresh while streaming 90 Hz touch-move coordinates */
            *(uint64_t *)(g_swipe_args + 0x28) = *(const uint64_t *)(args + 0x28);
            g_swipe_args[0x04] = 1u; /* is_clicking = 1 (ACTION_DOWN -> ACTION_MOVE) */
            *(uint32_t *)(g_swipe_args + 0x08) = 0u; /* buttons = 0 (real finger touch) */
            *(float *)(g_swipe_args + 0x10) = g_swipe_anchor_x + g_laser_swipe_dx;
            *(float *)(g_swipe_args + 0x14) = g_swipe_anchor_y + g_laser_swipe_dy;
            g_swipe_args[0x18] = 1u; /* is_inside = 1 */
            *(float *)(g_swipe_args + 0x20) = 0.0f;
            *(float *)(g_swipe_args + 0x24) = 0.0f;
            g_swipe_args[0x64] = 0u; /* is_outside = 0 */
            add_ptr(proxy, 1u /* HAND -> SOURCE_TOUCHSCREEN + TOOL_TYPE_FINGER */, g_swipe_args);
            return;
        } else if (g_swipe_active) {
            /* Finger just lifted: dispatch crisp ACTION_UP at final finger position for native fling! */
            *(uint64_t *)(g_swipe_args + 0x28) = *(const uint64_t *)(args + 0x28);
            g_swipe_args[0x04] = 0u; /* is_clicking = 0 -> ACTION_UP */
            *(uint32_t *)(g_swipe_args + 0x08) = 0u;
            *(float *)(g_swipe_args + 0x10) = g_swipe_anchor_x + g_laser_swipe_dx;
            *(float *)(g_swipe_args + 0x14) = g_swipe_anchor_y + g_laser_swipe_dy;
            g_swipe_args[0x18] = 1u;
            g_swipe_args[0x64] = 0u;
            g_swipe_active = 0;
            add_ptr(proxy, 1u, g_swipe_args);
            return;
        }
    }

    add_ptr(proxy, dev_type, args);
    aurahacks_forward_wm_input(nh, dev_type, args, 0u);
}

/* ============================================================================
 * HOOK 11: AxrifInputManager::updateSourceStates @ 0x48af644
 * Replaces `bl Axrif_UpdateMouseSourceState@plt`.
 *
 * Implements v3.3 Unified Absolute 3DoF Laser Pointer:
 *  - Ergonomic waist/hand origin (-0.52m below eyes, +0.26m fwd, +/-0.18m lateral),
 *    6-axis gravity-locked orientation over localhost UDP 19839, real optical FOV soft leash
 *    with 2D yaw + pitch overshoot self-calibration (overshoot == calibration), and
 *    activity-gated auto-off that releases mouse->is_valid back to Hand Tracking!
 *  - On rising edge of optical FOV clamp, fires 4-byte UDP "BUMP" to 127.0.0.1:19840 (0x804D)
 *    so aura_inputd triggers a crisp 8ms PM8550B HV-LRA bump without colliding with WiredMirror
 *    USB HID (UDP 19838).
 * ============================================================================ */

static __attribute__((noinline)) vec3f vec3_norm(vec3f v) {
    float l2 = v.x * v.x + v.y * v.y + v.z * v.z;
    if (l2 < 1e-10f) {
        vec3f fb = {0.0f, 0.0f, -1.0f};
        return fb;
    }
    float inv = 1.0f / sqrtf_inline(l2);
    vec3f o = {v.x * inv, v.y * inv, v.z * inv};
    return o;
}

static __attribute__((noinline)) Quat4 quat_norm(Quat4 q) {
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

static __attribute__((noinline)) vec3f quat_rotate(Quat4 q, vec3f v) {
    float tx = 2.0f * (q.y * v.z - q.z * v.y);
    float ty = 2.0f * (q.z * v.x - q.x * v.z);
    float tz = 2.0f * (q.x * v.y - q.y * v.x);
    vec3f out;
    out.x = v.x + q.w * tx + (q.y * tz - q.z * ty);
    out.y = v.y + q.w * ty + (q.z * tx - q.x * tz);
    out.z = v.z + q.w * tz + (q.x * ty - q.y * tx);
    return out;
}

static inline Quat4 quat_shortest_arc(vec3f a, vec3f b) {
    float d = a.x * b.x + a.y * b.y + a.z * b.z;
    if (d < -0.9999f) {
        /* 180-degree antipodal turn around vertical +Y axis */
        Quat4 flip = {0.0f, 1.0f, 0.0f, 0.0f};
        return flip;
    }
    Quat4 q;
    q.x = a.y * b.z - a.z * b.y;
    q.y = a.z * b.x - a.x * b.z;
    q.z = a.x * b.y - a.y * b.x;
    q.w = 1.0f + d;
    return quat_norm(q);
}

static int get_eye_world_rot(Quat4 *out_q) {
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

typedef struct {
    uint16_t sin_family;
    uint16_t sin_port;
    uint32_t sin_addr;
    uint8_t zero[8];
} SockAddrIn16;

static inline long sys_sendto_nb(int fd, const void *buf, uint64_t len,
                                 int flags, const void *addr, uint32_t addrlen) {
    register long x0 __asm__("x0") = fd;
    register long x1 __asm__("x1") = (long)buf;
    register long x2 __asm__("x2") = (long)len;
    register long x3 __asm__("x3") = flags;
    register long x4 __asm__("x4") = (long)addr;
    register long x5 __asm__("x5") = addrlen;
    register long x8 __asm__("x8") = 206; /* __NR_sendto on aarch64 */
    __asm__ volatile("svc #0"
                     : "+r"(x0)
                     : "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5), "r"(x8)
                     : "memory");
    return x0;
}

static inline long sys_bind_sock(int fd, const void *addr, uint32_t addrlen) {
    register long x0 __asm__("x0") = fd;
    register long x1 __asm__("x1") = (long)addr;
    register long x2 __asm__("x2") = addrlen;
    register long x8 __asm__("x8") = 200; /* __NR_bind on aarch64 */
    __asm__ volatile("svc #0"
                     : "+r"(x0)
                     : "r"(x1), "r"(x2), "r"(x8)
                     : "memory");
    return x0;
}

static inline long sys_recvfrom_nb(int fd, void *buf, uint64_t len, int flags) {
    register long x0 __asm__("x0") = fd;
    register long x1 __asm__("x1") = (long)buf;
    register long x2 __asm__("x2") = (long)len;
    register long x3 __asm__("x3") = flags;
    register long x4 __asm__("x4") = 0;
    register long x5 __asm__("x5") = 0;
    register long x8 __asm__("x8") = 207; /* __NR_recvfrom on aarch64 */
    __asm__ volatile("svc #0"
                     : "+r"(x0)
                     : "r"(x1), "r"(x2), "r"(x3), "r"(x4), "r"(x5), "r"(x8)
                     : "memory");
    return x0;
}

typedef struct {
    uint32_t magic;      /* 0x4C415352 ('LASR') */
    float yaw_rad;
    float pitch_rad;
    float sens;
    uint32_t flags;      /* bit0=active, bit1=right_hand, bit2=show_beam, bit3=dragging, bit4=force_held, bit5=touch_swipe */
    float swipe_dx;      /* direct touchscreen finger swipe X offset (px) */
    float swipe_dy;      /* direct touchscreen finger swipe Y offset (px) */
} LaserPosePkt;

static float wrap_pi(float a) {
    const float PI = 3.14159265f;
    const float TWO_PI = 6.28318531f;
    while (a > PI) a -= TWO_PI;
    while (a < -PI) a += TWO_PI;
    return a;
}

static void poll_laser_udp(uint64_t now_ms) {
    if (g_laser_rx_sock_p1 < 0) return;
    if (g_laser_rx_sock_p1 == 0) {
        int fd = plt_socket(2, 0x80802, 0); /* AF_INET, SOCK_DGRAM|SOCK_NONBLOCK|SOCK_CLOEXEC */
        if (fd < 0) {
            g_laser_rx_sock_p1 = -1;
            return;
        }
        SockAddrIn16 loc;
        loc.sin_family = 2;
        loc.sin_port = 0x7F4Du;         /* htons(19839) */
        loc.sin_addr = 0x0100007Fu;     /* 127.0.0.1 */
        for (int i = 0; i < 8; ++i) loc.zero[i] = 0;
        if (sys_bind_sock(fd, &loc, 16) < 0) {
            plt_close(fd);
            g_laser_rx_sock_p1 = -1;
            return;
        }
        g_laser_rx_sock_p1 = fd + 1;
    }

    LaserPosePkt pkt;
    for (int iter = 0; iter < 16; ++iter) {
        long r = sys_recvfrom_nb(g_laser_rx_sock_p1 - 1, &pkt, sizeof(pkt), 0x40 /* MSG_DONTWAIT */);
        if (r != (long)sizeof(pkt) && r != 20L) break;
        if (pkt.magic != 0x4C415352u) continue;
        g_laser_raw_yaw = pkt.yaw_rad;
        g_laser_raw_pitch = pkt.pitch_rad;
        g_laser_pkt_sens = (pkt.sens >= 0.40f && pkt.sens <= 2.50f) ? pkt.sens : 1.0f;
        g_laser_pkt_flags = (r == (long)sizeof(pkt)) ? pkt.flags : (pkt.flags & ~32u);
        if (r == (long)sizeof(pkt)) {
            if ((pkt.flags & 32u) || pkt.swipe_dx != 0.0f || pkt.swipe_dy != 0.0f) {
                g_laser_swipe_dx = pkt.swipe_dx;
                g_laser_swipe_dy = pkt.swipe_dy;
            }
        }
        g_laser_last_rx_ms = now_ms;
    }
}

static void send_fov_edge_bump_udp(uint64_t now_ms) {
    if (g_bump_sock_p1 < 0) return;
    if (now_ms != 0 && (now_ms - g_last_bump_ms) < 180ULL) return;
    g_last_bump_ms = now_ms;

    if (g_bump_sock_p1 == 0) {
        /* AF_INET=2, SOCK_DGRAM(2) | SOCK_NONBLOCK(0x800) | SOCK_CLOEXEC(0x80000) */
        int fd = plt_socket(2, 0x80802, 0);
        if (fd < 0) {
            g_bump_sock_p1 = -1;
            return;
        }
        g_bump_sock_p1 = fd + 1;
    }

    SockAddrIn16 dst;
    dst.sin_family = 2;             /* AF_INET */
    dst.sin_port = 0x804Du;         /* htons(19840) - avoids WM_UDP_PORT 19838 */
    dst.sin_addr = 0x0100007Fu;     /* 127.0.0.1 */
    for (int i = 0; i < 8; ++i) dst.zero[i] = 0;

    static const char msg[4] = {'B', 'U', 'M', 'P'};
    long rc = sys_sendto_nb(g_bump_sock_p1 - 1, msg, 4, 0x40 /* MSG_DONTWAIT */, &dst, 16);
    if (rc < 0 && rc != -11 /* EAGAIN */ && rc != -111 /* ECONNREFUSED */) {
        g_bump_sock_p1 = -1;
    }
}

static void refresh_fov_props(uint64_t now_ms) {
    if (!g_fov_cfg_loaded || now_ms == 0 || (now_ms - g_fov_cfg_poll_ms) >= 200ULL) {
        g_fov_cfg_poll_ms = now_ms;
        uint32_t en = read_prop_uint("debug.aurahacks.fov_clamp", 1u);
        uint32_t sc = read_prop_uint("debug.aurahacks.fov_scale", 88u);
        uint32_t lm = read_prop_uint("debug.aurahacks.laser_mode", 1u);
        uint32_t lb = read_prop_uint("debug.aurahacks.laser_beam", 1u);
        float ls = read_prop_float("debug.aurahacks.laser_sens", 1.0f);
        if (sc < 55u) sc = 55u;
        if (sc > 115u) sc = 115u;
        if (ls < 0.40f) ls = 0.40f;
        if (ls > 2.50f) ls = 2.50f;
        g_fov_clamp_en = (en != 0u) ? 1u : 0u;
        g_fov_scale = (float)sc * 0.01f;
        g_laser_en = (lm != 0u) ? 1u : 0u;
        g_laser_beam_en = (lb != 0u) ? 1u : 0u;
        g_laser_prop_sens = ls;
        if (!g_fov_cfg_loaded) {
            g_fov_cfg_loaded = 1u;
            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                          "fov_laser v3.3 (AXRIF waist+prox+autosleep) ready: clamp=%u scale=%.2f laser=%u beam=%u",
                          (unsigned)g_fov_clamp_en, (double)g_fov_scale,
                          (unsigned)g_laser_en, (unsigned)g_laser_beam_en);
        }
    }
}

/*
 * HOOK 11: AxrifInputManager::updateSourceStates() @ 0x48af644
 * Replaces `bl Axrif_UpdateMouseSourceState@plt` (runs at 90Hz under CPM XRMouseDevice!).
 * Always binds 127.0.0.1:19839 on first frame so aura_inputd & HIL detect live laser support.
 *
 * v3.3 Unified Absolute 3DoF Laser Pointer:
 *  - Ergonomic waist/hand origin (-0.52m below eyes, +0.26m fwd, +/-0.18m lateral)
 *  - Real optical FOV soft leash with 2D yaw+pitch overshoot self-calibration (overshoot == calibration!)
 *  - Activity-gated Auto-Off: when Puck is flat on desk or stationary (active==0), clears mouse->is_valid
 *    so Hand Tracking (RAYCAST_HANDS) immediately takes over with zero cursor stealing, while still
 *    allowing external BT/USB mice and Puck touchpad clicks/scrolls to pass through!
 */
__attribute__((section(".text.entry_mouse"), used))
void aurahacks_mouse_update_pointer(void *axrif_ctx, AxrifMouseSourceState *mouse) {
    uint64_t now_ms = now_monotonic_ms();
    refresh_fov_props(now_ms);
    /* Always ensure UDP 19839 is bound & drained so aura_inputd sees live AXRIF laser readiness */
    poll_laser_udp(now_ms);

    if (!mouse) {
        g_mouse_init = 0;
        g_mouse_was_clamped = 0;
        g_was_laser_live = 0;
        g_laser_aligned = 0;
        g_last_beam_flags = 0;
        plt_axrif_update_mouse(axrif_ctx, mouse);
        return;
    }

    const vec3f fwd_local = {0.0f, 0.0f, -1.0f};
    vec3f raw_dir = vec3_norm(quat_rotate(quat_norm(mouse->orientation), fwd_local));

    int laser_live = g_laser_en && ((g_laser_pkt_flags & 1u) != 0u) &&
                     (now_ms != 0 && (now_ms - g_laser_last_rx_ms) < 400ULL);

    if (!laser_live) {
        g_laser_aligned = 0;
        g_last_beam_flags = 0;
        g_mouse_was_clamped = 0;

        if (g_laser_en) {
            int ext_act = (mouse->btn_primary || mouse->btn_secondary ||
                           mouse->btn_tertiary || mouse->has_scroll);
            if (!g_was_laser_live && g_mouse_init && mouse->is_valid) {
                float dot_raw = vec3_dot(raw_dir, g_mouse_raw_prev);
                if (dot_raw < 0.99998f) {
                    ext_act = 1;
                }
            }
            if (ext_act) {
                g_ext_mouse_ms = now_ms ? now_ms : 1ULL;
            }
            g_was_laser_live = 0;
            g_mouse_raw_prev = raw_dir;
            g_mouse_init = mouse->is_valid ? 1u : 0u;

            /* Release AXRIF MouseModule when Puck is sleeping/flat so Hand Tracking is never stolen! */
            if (!g_clap.hand_muted &&
                (g_ext_mouse_ms == 0ULL || (now_ms - g_ext_mouse_ms) > 1200ULL)) {
                mouse->is_valid = 0;
            }
        } else {
            g_was_laser_live = 0;
            g_mouse_raw_prev = raw_dir;
            g_mouse_init = mouse->is_valid ? 1u : 0u;
        }
        plt_axrif_update_mouse(axrif_ctx, mouse);
        return;
    }

    Quat4 cam_q;
    if (!get_eye_world_rot(&cam_q)) {
        g_was_laser_live = 0;
        plt_axrif_update_mouse(axrif_ctx, mouse);
        return;
    }

    vec3f eye_pos = mouse->position;
    vec3f cam_fwd = vec3_norm(quat_rotate(cam_q, fwd_local));
    /* Horizontal camera basis for ergonomic waist/hand anchor (-0.52m below eyes, +0.26m fwd, +/-0.18m side) */
    float fh_l2 = cam_fwd.x * cam_fwd.x + cam_fwd.z * cam_fwd.z;
    vec3f fwd_h = {0.0f, 0.0f, -1.0f};
    if (fh_l2 > 1e-4f) {
        float inv = 1.0f / sqrtf_inline(fh_l2);
        fwd_h.x = cam_fwd.x * inv;
        fwd_h.z = cam_fwd.z * inv;
    }
    vec3f right_h = {-fwd_h.z, 0.0f, fwd_h.x};
    float hsign = (g_laser_pkt_flags & 2u) ? 1.0f : -1.0f;

    vec3f puck_origin;
    puck_origin.x = eye_pos.x + right_h.x * (0.18f * hsign) + fwd_h.x * 0.26f;
    puck_origin.y = eye_pos.y - 0.52f;
    puck_origin.z = eye_pos.z + right_h.z * (0.18f * hsign) + fwd_h.z * 0.26f;

    float sens = (g_laser_pkt_sens >= 0.40f) ? g_laser_pkt_sens : g_laser_prop_sens;

    if (!g_laser_aligned) {
        /* Fresh wake alignment: parallax-exact ray from waist anchor through eye center @ 1.5m */
        vec3f target_c;
        target_c.x = eye_pos.x + cam_fwd.x * 1.50f - puck_origin.x;
        target_c.y = eye_pos.y + cam_fwd.y * 1.50f - puck_origin.y;
        target_c.z = eye_pos.z + cam_fwd.z * 1.50f - puck_origin.z;
        vec3f dc = vec3_norm(target_c);
        float cy = plt_atan2f(dc.x, -dc.z);
        float cp_in = dc.y;
        if (cp_in > 0.999f) cp_in = 0.999f;
        if (cp_in < -0.999f) cp_in = -0.999f;
        float cp = plt_asinf(cp_in);
        g_laser_yaw_off = wrap_pi(cy - g_laser_raw_yaw * sens);
        float poff = cp - g_laser_raw_pitch * sens;
        if (poff > 1.05f) poff = 1.05f;
        if (poff < -1.05f) poff = -1.05f;
        g_laser_pitch_off = poff;
        g_laser_aligned = 1;
        g_mouse_was_clamped = 0;
    }

    float wy = wrap_pi(g_laser_raw_yaw * sens + g_laser_yaw_off);
    float wp = g_laser_raw_pitch * sens + g_laser_pitch_off;
    if (wp > 1.35f) wp = 1.35f;
    if (wp < -1.35f) wp = -1.35f;

    float cwp = plt_cosf(wp);
    vec3f d_laser;
    d_laser.x = cwp * plt_sinf(wy);
    d_laser.y = plt_sinf(wp);
    d_laser.z = -cwp * plt_cosf(wy);
    d_laser = vec3_norm(d_laser);

    /* Real optical FOV soft leash with 2D yaw + pitch overshoot self-calibration (overshoot == calibration!) */
    if (g_fov_clamp_en) {
        vec3f tip_rel;
        tip_rel.x = (puck_origin.x + d_laser.x * 1.50f) - eye_pos.x;
        tip_rel.y = (puck_origin.y + d_laser.y * 1.50f) - eye_pos.y;
        tip_rel.z = (puck_origin.z + d_laser.z * 1.50f) - eye_pos.z;
        vec3f d_eye = quat_rotate(quat_conj(cam_q), tip_rel);
        float lim_x = OPTICAL_TAN_X * g_fov_scale;
        float lim_y = OPTICAL_TAN_Y * g_fov_scale;
        int clamped = 0;
        float tx, ty;
        if (d_eye.z < -0.05f) {
            float inv_nz = 1.0f / (-d_eye.z);
            tx = d_eye.x * inv_nz;
            ty = d_eye.y * inv_nz;
            if (tx < -lim_x) { tx = -lim_x; clamped = 1; }
            else if (tx > lim_x) { tx = lim_x; clamped = 1; }
            if (ty < -lim_y) { ty = -lim_y; clamped = 1; }
            else if (ty > lim_y) { ty = lim_y; clamped = 1; }
        } else {
            tx = (d_eye.x >= 0.0f) ? lim_x : -lim_x;
            ty = d_eye.y * 20.0f;
            if (ty < -lim_y) ty = -lim_y;
            else if (ty > lim_y) ty = lim_y;
            clamped = 1;
        }
        if (clamped) {
            vec3f eye_dir_c = vec3_norm((vec3f){tx, ty, -1.0f});
            vec3f w_eye_c = vec3_norm(quat_rotate(cam_q, eye_dir_c));
            vec3f clamped_tip;
            clamped_tip.x = eye_pos.x + w_eye_c.x * 1.50f - puck_origin.x;
            clamped_tip.y = eye_pos.y + w_eye_c.y * 1.50f - puck_origin.y;
            clamped_tip.z = eye_pos.z + w_eye_c.z * 1.50f - puck_origin.z;
            d_laser = vec3_norm(clamped_tip);
            /* Absorb BOTH yaw AND pitch overshoot so reversing wrist detaches immediately in all 4 directions! */
            float new_wy = plt_atan2f(d_laser.x, -d_laser.z);
            float new_p_in = d_laser.y;
            if (new_p_in > 0.999f) new_p_in = 0.999f;
            if (new_p_in < -0.999f) new_p_in = -0.999f;
            float new_wp = plt_asinf(new_p_in);
            g_laser_yaw_off = wrap_pi(new_wy - g_laser_raw_yaw * sens);
            float new_poff = new_wp - g_laser_raw_pitch * sens;
            if (new_poff > 1.05f) new_poff = 1.05f;
            if (new_poff < -1.05f) new_poff = -1.05f;
            g_laser_pitch_off = new_poff;
            if (!g_mouse_was_clamped) {
                send_fov_edge_bump_udp(now_ms);
            }
        }
        g_mouse_was_clamped = (uint8_t)clamped;
    } else {
        g_mouse_was_clamped = 0;
    }

    g_mouse_raw_prev = raw_dir;
    g_mouse_init = 1;
    g_was_laser_live = 1;
    g_last_beam_origin = puck_origin;
    g_last_beam_dir = d_laser;
    g_last_beam_flags = g_laser_pkt_flags;
    g_last_beam_ms = now_ms;

    mouse->is_valid = 1;
    mouse->position = puck_origin;
    mouse->orientation = quat_shortest_arc(fwd_local, d_laser);
    plt_axrif_update_mouse(axrif_ctx, mouse);
}

/* ============================================================================
 * HOOK 12: MousePlatform::Update @ 0x49ce358
 * Replaces `bl MousePlatform::UpdatePositionAndScale(RaycastState const&)@plt`.
 * Draws a hand-tracking-style proximal fading 3D Vulkan laser tail rising from waist/hand
 * height and fading away >= 35 cm BEFORE reaching the screen so window text is never occluded!
 * ============================================================================ */
__attribute__((section(".text.entry_laser"), used))
void aurahacks_mouse_render_laser(void *mouse_platform, const uint8_t *raycast_state) {
    plt_mouse_update_pos_scale(mouse_platform, raycast_state);
    if (!raycast_state || !g_laser_beam_en || ((g_last_beam_flags & 5u) != 5u)) {
        return;
    }
    uint64_t now_ms = now_monotonic_ms();
    if (now_ms != 0 && (now_ms - g_last_beam_ms) > 250ULL) {
        return;
    }

    vec3f origin = g_last_beam_origin;
    vec3f dir = g_last_beam_dir;
    float hit_dist;
    if (raycast_state[0x64]) {
        vec3f hit_pt = {
            *(const float *)(raycast_state + 0x40),
            *(const float *)(raycast_state + 0x44),
            *(const float *)(raycast_state + 0x48)
        };
        hit_dist = vec3_dist(origin, hit_pt);
    } else {
        hit_dist = (raycast_state[0x6c] != 0) ? *(const float *)(raycast_state + 0x68) : 1.50f;
        if (hit_dist < 0.45f) hit_dist = 1.50f;
    }

    /* Proximal tail ONLY: terminate well before panel (<=72% of ray, >=35cm screen gap, <=1.18m max) */
    const float start_t = 0.08f;
    float end_t = hit_dist * 0.72f;
    float gap_t = hit_dist - 0.35f;
    if (gap_t < end_t) end_t = gap_t;
    if (end_t > 1.18f) end_t = 1.18f;
    if (end_t <= start_t + 0.06f) {
        return;
    }

    /* Perpendicular offset basis (0.8mm) for proximal soft volumetric glow that tapers toward screen */
    vec3f up = {0.0f, 1.0f, 0.0f};
    vec3f side;
    side.x = dir.y * up.z - dir.z * up.y;
    side.y = dir.z * up.x - dir.x * up.z;
    side.z = dir.x * up.y - dir.y * up.x;
    side = vec3_norm(side);
    const float rad = 0.0008f;

    uint8_t base_r = 72, base_g = 224, base_b = 255;
    if (g_last_beam_flags & 8u) {
        /* Dragging: vibrant violet-magenta */
        base_r = 224; base_g = 100; base_b = 255;
    } else if (g_last_beam_flags & 16u) {
        /* Level 2 Force-Hold / Roll Zoom: warm amber-gold */
        base_r = 255; base_g = 196; base_b = 64;
    }

    /* 4 sequential fading segments (hand-ray style: bright near hand -> smoothly fades before screen) */
    static const uint8_t seg_scale[4] = {245, 175, 105, 45};
    float step = (end_t - start_t) * 0.25f;

    uint64_t ds_buf[16];
    for (int i = 0; i < 16; ++i) ds_buf[i] = 0;
    plt_drawspace_ctor(ds_buf, 0ULL, 1u, 0u);

    for (int k = 0; k < 4; ++k) {
        float t0 = start_t + step * (float)k;
        float t1 = t0 + step;
        vec3f p0 = {origin.x + dir.x * t0, origin.y + dir.y * t0, origin.z + dir.z * t0};
        vec3f p1 = {origin.x + dir.x * t1, origin.y + dir.y * t1, origin.z + dir.z * t1};
        uint32_t sc = seg_scale[k];
        uint8_t core_c[4] = {
            (uint8_t)((240u * sc) >> 8),
            (uint8_t)((252u * sc) >> 8),
            (uint8_t)((255u * sc) >> 8),
            (uint8_t)sc
        };
        plt_drawspace_line(ds_buf, &p0, &p1, core_c);
        if (k < 2) {
            uint8_t glow_c[4] = {
                (uint8_t)(((uint32_t)base_r * sc) >> 8),
                (uint8_t)(((uint32_t)base_g * sc) >> 8),
                (uint8_t)(((uint32_t)base_b * sc) >> 8),
                (uint8_t)((sc * 210u) >> 8)
            };
            float r = (k == 0) ? rad : (rad * 0.65f);
            vec3f s1 = {p0.x + side.x * r, p0.y + side.y * r, p0.z + side.z * r};
            vec3f e1 = {p1.x + side.x * r, p1.y + side.y * r, p1.z + side.z * r};
            vec3f s2 = {p0.x - side.x * r, p0.y - side.y * r, p0.z - side.z * r};
            vec3f e2 = {p1.x - side.x * r, p1.y - side.y * r, p1.z - side.z * r};
            plt_drawspace_line(ds_buf, &s1, &e1, glow_c);
            plt_drawspace_line(ds_buf, &s2, &e2, glow_c);
        }
    }

    plt_drawspace_dtor(ds_buf);
}

/* ============================================================================
 * Native Curved Resize Handles, Interceptor Collider & Arc-Length Hit-Test
 * (Hooks 13..17)
 *
 * Root causes fixed:
 *   1. Hook 13 (HighlightVisual::Update @ 0x4a306c8) alone may never tick when
 *      HighlightVisual isn't in the active update subset; Hook 14
 *      (ReformController::Update @ 0x4a36bd4) runs every frame on every active
 *      Home Space window and has direct access to space-transform-task-<id>
 *      and HighlightVisual*.
 *   2. ReformHandler::SetOptions @ 0x480fbd0 unconditionally resets curvature to
 *      options.curvature_radius_meters (0.0f) on focus/layout/resize updates;
 *      Hook 15 preserves our live target curvature without flickering.
 *   3. HighlightVisual::UpdatePatchGeometry never updates child node
 *      "Inside Interceptor Box" ([hv + 0x3a8]), leaving it as a flat BoxCollider
 *      protruding horizontally past curved panel edges; sync_interceptor_collider
 *      swaps it between CurvedQuadCollider(kOne2, R_world / int_worldScale.x)
 *      and flat BoxCollider in lockstep with HighlightNode.
 *   4. ReformController::GetCurrentRenderState @ 0x4a36708 and
 *      ReformController::UpdateCursorPosition @ 0x4a35cac compare straight-line
 *      chord X (R*sin(s/R)) against flat arc-length corner thresholds and patch
 *      centers, rejecting curved corner clicks & breaking hover glow; Hooks 16
 *      & 17 unwrap cylinder hit points (x, y, z) -> (hl_pos.x + R*atan2(dx, R-dz),
 *      y, hl_pos.z) so corner hit-testing and glow are exact up to 135 deg wrap.
 * ============================================================================ */

static float sync_interceptor_collider(void *hv, float r_world, float fallback_ru) {
    if (!hv) {
        return 0.0f;
    }
    NodeHandle int_nh = *(const NodeHandle *)((const uint8_t *)hv + 0x3a8);
    if (!int_nh.node_impl || !plt_node_is_valid(&int_nh)) {
        return 0.0f;
    }
    void *base_view = *(void *const *)int_nh.node_impl;
    if (!base_view) {
        return 0.0f;
    }
    void *const *vt = *(void *const *const *)base_view;
    if (!vt) {
        return 0.0f;
    }
    typedef void *(*GetCompMgrFn)(void *);
    GetCompMgrFn get_cm = (GetCompMgrFn)vt[0x58 / 8];
    if (!get_cm) {
        return 0.0f;
    }
    void *comp_mgr = get_cm(base_view);
    if (!comp_mgr) {
        return 0.0f;
    }

    if (r_world > 0.0f) {
        float ru_int = fallback_ru;
        vec3f isc = plt_node_get_world_scale(&int_nh);
        float w_int_world = fabsf_inline(isc.x);
        if (w_int_world >= 0.05f && w_int_world <= 30.0f) {
            ru_int = r_world / w_int_world;
        }
        if (ru_int < 0.25f) {
            ru_int = 0.25f;
        }
        vec2f k_one2 = {1.0f, 1.0f};
        volatile CompHandle32 added = plt_node_add_curved_quad_collider(&int_nh, &k_one2, &ru_int);
        (void)added;
        void *box_pool = plt_get_box_collider_pool(comp_mgr);
        if (box_pool) {
            plt_pool_remove(box_pool, (uint32_t)int_nh.entity);
        }
        return ru_int;
    } else {
        void *box_pool = plt_get_box_collider_pool(comp_mgr);
        if (box_pool) {
            void *comp = plt_pool_add(box_pool, int_nh);
            if (comp) {
                CompHandle32 h;
                h.entity = (uint64_t)(*(const uint32_t *)comp);
                h.pool = *(void *const *)((const uint8_t *)comp + 0x18);
                h.comp_ptr = comp;
                h.gen = (uint64_t)(*(const uint32_t *)((const uint8_t *)comp + 0x10));
                Box6f box = {0.0f, 0.0f, 0.0f, 0.5f, 0.5f, 0.0f};
                volatile CompHandle32 setup_h = plt_setup_box_collider(comp_mgr, &h, &box);
                (void)setup_h;
            }
        }
        void *cqc_pool = plt_get_cqc_pool(comp_mgr);
        if (cqc_pool) {
            plt_pool_remove(cqc_pool, (uint32_t)int_nh.entity);
        }
        return 0.0f;
    }
}

static int compute_highlight_target_r(void *hv, const NodeHandle *id_nh, int src,
                                      int32_t *out_tid, float *out_r_world, float *out_target_r) {
    if (!hv) {
        return 0;
    }
    NodeHandle hl_nh = *(const NodeHandle *)hv;
    if (!hl_nh.node_impl) {
        return 0;
    }

    int32_t tid = TASK_ID_UNKNOWN;
    if (id_nh && id_nh->node_impl) {
        tid = resolve_task_id(id_nh);
    }
    if (tid <= 0) {
        tid = resolve_task_id(&hl_nh);
    }
    if (tid <= 0) {
        uint32_t bit = 1u << (uint32_t)(src & 7);
        if ((g_hl_diag_mask & bit) == 0u) {
            g_hl_diag_mask |= bit;
            uint64_t nlen = 0;
            const char *nm = node_get_name((id_nh && id_nh->node_impl) ? id_nh : &hl_nh, &nlen);
            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                          "hl_diag src=%d no_tid name=%.*s",
                          src, (int)(nlen > 32 ? 32 : nlen), nm ? nm : "<null>");
        }
        return 0;
    }

    /* Match the widest tracked PanelRenderer for this TaskId */
    float r_world = -1.0f;
    float best_w = -1.0f;
    for (int i = 0; i < MAX_TRACKED_PANELS; ++i) {
        if (g_panels[i].valid && g_panels[i].task_id == tid && g_panels[i].w_world > best_w) {
            best_w = g_panels[i].w_world;
            r_world = g_panels[i].built_r_world;
        }
    }
    if (r_world < 0.0f) {
        return 0;
    }

    float target_r = 0.0f;
    if (r_world > 0.0f) {
        vec3f sc = plt_node_get_world_scale(&hl_nh);
        float w_hl_world = fabsf_inline(sc.x);
        if (w_hl_world < 0.05f || w_hl_world > 30.0f) {
            uint32_t bit = 1u << (uint32_t)((src & 7) + 8);
            if ((g_hl_diag_mask & bit) == 0u) {
                g_hl_diag_mask |= bit;
                plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                              "hl_diag src=%d bad_scale task=%d w_hl=%.3f",
                              src, tid, (double)w_hl_world);
            }
            return 0;
        }
        /* HighlightVisual::UpdatePatchGeometry curves a unit [-0.5..0.5] quad scaled by (W_hl, H_hl, W_hl),
         * so its dimensionless radius is R_world / worldScale.x == R_local / W_hl. */
        target_r = r_world / w_hl_world;
        if (target_r < 0.25f) {
            target_r = 0.25f;
        }
    }

    *out_tid = tid;
    *out_r_world = r_world;
    *out_target_r = target_r;
    return 1;
}

static void sync_highlight_curvature(void *hv, const NodeHandle *id_nh, int src) {
    int32_t tid = 0;
    float r_world = 0.0f;
    float target_r = 0.0f;
    if (!compute_highlight_target_r(hv, id_nh, src, &tid, &r_world, &target_r)) {
        return;
    }

    float cur_r = *(const float *)((const uint8_t *)hv + 0x4ec);
    int need_update = 0;
    if (target_r == 0.0f) {
        need_update = (cur_r != 0.0f);
    } else if (cur_r <= 0.0f || fabsf_inline(cur_r - target_r) > (0.012f * target_r)) {
        need_update = 1;
    }

    if (need_update) {
        plt_highlight_set_curvature_radius(hv, target_r);
        float ru_int = sync_interceptor_collider(hv, r_world, target_r);
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "hl_curve src=%d task=%d Rw=%.2fm -> Ru=%.3f (int=%.3f)",
                      src, tid, (double)r_world, (double)target_r, (double)ru_int);
    }
}

/* HOOK 13: HighlightVisual::Update(const imp::FrameTime&) @ 0x4a306c8
 * Replaces `bl imp::FrameTime::GetDeltaSeconds() const@plt` (`x0=FrameTime*`, `x19=HighlightVisual* this`). */
static float aurahacks_highlight_update_impl(const void *frame_time, void *hv)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_highlight"), naked, used))
void aurahacks_highlight_update_hook(void) {
    __asm__ volatile(
        "bti c\n"
        "mov x1, x19\n"
        "b aurahacks_highlight_update_impl\n"
    );
}

static float aurahacks_highlight_update_impl(const void *frame_time, void *hv) {
    float dt = plt_frametime_get_delta_seconds(frame_time);
    if (hv) {
        sync_highlight_curvature(hv, (const NodeHandle *)hv, 1);
    }
    return dt;
}

/* HOOK 14: ReformController::Update(const imp::FrameTime&) @ 0x4a36bd4
 * Replaces `bl HighlightVisual::SetHighlightState(RenderState)@plt`
 * (`x0=HighlightVisual* hv`, `w1=RenderState`, `x20=ReformController* this`). */
static void aurahacks_rc_update_impl(void *hv, int state, void *rc)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_rc_update"), naked, used))
void aurahacks_rc_update_hook(void) {
    __asm__ volatile(
        "bti c\n"
        "mov x2, x20\n"
        "b aurahacks_rc_update_impl\n"
    );
}

static void aurahacks_rc_update_impl(void *hv, int state, void *rc) {
    if (hv && rc) {
        sync_highlight_curvature(hv, (const NodeHandle *)rc, 2);
    }
    plt_highlight_set_highlight_state(hv, state);
}

/* HOOK 15: ReformHandler::SetOptions @ 0x480fbd0
 * Replaces `bl HighlightVisual::SetCurvatureRadiusMeters(float)@plt`
 * (`x0=HighlightVisual* hv`, `s0=options.curvature_radius_meters`, `x19=ReformHandler* this`). */
static void aurahacks_set_options_curve_impl(void *hv, float requested_r, void *rh)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_set_options"), naked, used))
void aurahacks_set_options_curve_hook(void) {
    __asm__ volatile(
        "bti c\n"
        "mov x1, x19\n"
        "b aurahacks_set_options_curve_impl\n"
    );
}

static void aurahacks_set_options_curve_impl(void *hv, float requested_r, void *rh) {
    if (!hv) {
        return;
    }
    int32_t tid = 0;
    float r_world = 0.0f;
    float target_r = 0.0f;
    if (compute_highlight_target_r(hv, (const NodeHandle *)rh, 3, &tid, &r_world, &target_r)) {
        float final_r = (target_r > 0.0f) ? target_r : requested_r;
        float cur_r = *(const float *)((const uint8_t *)hv + 0x4ec);
        int need_update = (final_r == 0.0f)
            ? (cur_r != 0.0f)
            : (cur_r <= 0.0f || fabsf_inline(cur_r - final_r) > (0.012f * final_r));
        if (need_update) {
            plt_highlight_set_curvature_radius(hv, final_r);
            float ru_int = sync_interceptor_collider(hv, (final_r > 0.0f) ? r_world : 0.0f, final_r);
            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                          "hl_curve src=3 task=%d Rw=%.2fm -> Ru=%.3f (int=%.3f)",
                          tid, (double)r_world, (double)final_r, (double)ru_int);
        }
        return;
    }
    plt_highlight_set_curvature_radius(hv, requested_r);
}

/* HOOKS 16 & 17: Cylindrical Arc-Length Unwrap for Resize Corner Hit-Test & Hover Glow
 *   Hook 16: ReformController::GetCurrentRenderState @ 0x4a36708
 *   Hook 17: ReformController::UpdateCursorPosition  @ 0x4a35cac
 * Both replace `bl imp::Node::LocalFromWorldPoint(TVec3<float> const&) const@plt`
 * with identical live caller regs (`x0=&rc_nh`, `x1=&world_pt`, `x19=ReformController* this`). */
static vec3f aurahacks_rc_unwrap_local_point_impl(const NodeHandle *rc_nh, const vec3f *world_pt,
                                                  const void *rc)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_rc_unwrap"), naked, used))
void aurahacks_rc_unwrap_local_point_hook(void) {
    __asm__ volatile(
        "bti c\n"
        "mov x2, x19\n"
        "b aurahacks_rc_unwrap_local_point_impl\n"
    );
}

static vec3f aurahacks_rc_unwrap_local_point_impl(const NodeHandle *rc_nh, const vec3f *world_pt,
                                                  const void *rc) {
    vec3f local_pt = plt_node_local_from_world_point(rc_nh, world_pt);
    if (!rc) {
        return local_pt;
    }
    const uint8_t *hv = *(const uint8_t *const *)((const uint8_t *)rc + 0xb0);
    if (!hv) {
        return local_pt;
    }
    float ru = *(const float *)(hv + 0x4ec);
    if (ru <= 0.0f) {
        return local_pt;
    }
    NodeHandle hl_nh = *(const NodeHandle *)hv;
    if (!hl_nh.node_impl) {
        return local_pt;
    }
    /* HighlightNode localScale.x == W_hl at [node_impl + 0x20] (verified in CursorPatchIntersection @ 0x4a30d70) */
    float w_hl = fabsf_inline(*(const float *)((const uint8_t *)hl_nh.node_impl + 0x20));
    if (w_hl < 0.05f || w_hl > 30.0f) {
        return local_pt;
    }
    float r_local = ru * w_hl;
    vec3f hl_pos = plt_node_get_local_pos(&hl_nh);
    float dx = local_pt.x - hl_pos.x;
    float dz = local_pt.z - hl_pos.z;
    float denom = r_local - dz;
    if (denom > 0.001f) {
        float angle = plt_atan2f(dx, denom);
        if (angle > 1.48f) angle = 1.48f;
        if (angle < -1.48f) angle = -1.48f;
        local_pt.x = hl_pos.x + r_local * angle;
        local_pt.z = hl_pos.z;
        if ((g_hl_diag_mask & (1u << 16)) == 0u) {
            g_hl_diag_mask |= (1u << 16);
            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                          "hl_unwrap Rl=%.2fm chord=%.3f -> arc=%.3f",
                          (double)r_local, (double)dx, (double)(r_local * angle));
        }
    }
    return local_pt;
}
