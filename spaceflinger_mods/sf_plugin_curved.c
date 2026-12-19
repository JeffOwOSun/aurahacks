/*
 * AuraHacks SpaceFlinger Plugin: aura-curved-panels (sf_plugin_curved.c)
 *
 * Feature 3 — Adaptive Curved Panels, 2x-4K Precomposition Supersampling,
 * Native Curved Resize Handles, Body-Anchored Follow Mode, Spatial Window Tiling,
 * Top Collapsed Pill Direct Drag & Near-Field 2-Finger Direct Poke Unlock (Hooks 1..4, 13..17, 19..20):
 *   Hook 1  (PrecompositedPanelController::Update): 1.0x..3.0x supersampling (clamped 4096x4096)
 *   Hook 2  (PanelRenderer::UpdateMesh(int)):       100-seg adaptive cylindrical mesh
 *   Hook 3  (PanelCollider::HasIntersection):       exact curved raycast collider (1/R_world)
 *   Hook 4  (PanelRenderer::Update):                live hot-reload & movement/resize adaptation
 *   Hook 13 (HighlightVisual::Update):              curved resize-frame radius sync
 *   Hook 14 (ReformController::Update):             active-window highlight curvature sync
 *   Hook 15 (ReformHandler::SetOptions):            preserve curved radius & capture ReformOptions
 *   Hook 16 (ReformController::GetCurrentRenderState): cylindrical arc-length corner hit-test unwrap
 *   Hook 17 (ReformController::UpdateCursorPosition):  cylindrical arc-length hover glow unwrap
 *   Hook 19 (ReformHandler::Update):                live Follow Mode, Spatial Tiling, Bring-Near & Pill Direct Drag
 *   Hook 20 (FreeformPositioning::ComputeUpdatedMoveState): arm's-reach near-field pull distance unlock
 *
 * Strictly zero dependencies on sf_plugin_input.c; only uses sf_core.h and
 * SF_PLUGIN_CURVED / SF_PLUGIN_ALL trampolines.
 */

#include "sf_core.h"

#define MAX_OVERRIDES      32
#define MAX_TRACKED_PANELS 32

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

/* Zero-initialized RW state in extended PT_LOAD[3] .bss (private to aura-curved-panels) */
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

/* Hook 13..17 curved resize handle diagnostic bitmask (one-shot per source/reason) */
static uint32_t g_hl_diag_mask;

#ifndef SF_LEGACY_FIXED_VA
#define MAX_FOLLOW_RULES   8
#define MAX_REFORM_SLOTS   16
#define REFORM_OPTS_BYTES  0x98
#define FOLLOW_POLL_MS     250ULL

typedef struct {
    int32_t task_id;
    uint8_t mode; /* 0=off, 1=Follow (AdjustMode), 2=Body-Anchored MiniMode */
    uint8_t pad[3];
} FollowRule;

typedef struct {
    void *rh;
    uint64_t last_seen_ms;
    uint32_t entity_id;
    int32_t task_id;
    uint8_t saved_opts[REFORM_OPTS_BYTES];
    uint8_t valid;
    uint8_t has_opts;
    uint8_t applied_follow;
    uint8_t aurahacks_owned_follow; /* 1 ONLY when AuraHacks Follow enabled this slot */
    uint8_t was_moving;             /* previous tick move state (native or top-pill drag) */
    uint8_t was_resizing;           /* previous tick resize state (auto-reflow trigger) */
    uint8_t pad2[2];
} ReformFollowSlot;

/* Per-task Body-Anchored Follow Mode .bss state (Hooks 15 & 19) */
static FollowRule g_follow_rules[MAX_FOLLOW_RULES];
static int32_t g_follow_rule_count;
static uint64_t g_follow_poll_ms;
static uint8_t g_follow_polled;
static uint8_t g_in_follow_apply;
static uint8_t g_follow_globals_ready;
static uint8_t g_follow_logged;
static uint64_t g_follow_globals_buf[16]; /* 128 B (>= 0x70 B FollowMode::Globals) */
static ReformFollowSlot g_reform_slots[MAX_REFORM_SLOTS];

/* Direct Spatial Snapping & Near Arm's-Reach 3-Panel Carry-Along Snapping Ring (.bss) */
#define SNAP_CFG_POLL_MS        150ULL
#define MAX_RING_SLOTS          3
#define MAX_SNAP_CLUSTERS       2
#define MAX_CLUSTER_WINS        4
#define RING_DEFAULT_DIST_M     0.46f
#define RING_MIN_DIST_M         0.34f
#define RING_MAX_DIST_M         0.72f
#define RING_Y_OFFSET_M        (-0.08f)
#define RING_YAW_DEADZONE_RAD   0.78539816f /* +-45 deg look-around deadzone */
#define RING_MAX_HALF_ARC_RAD   1.16f       /* +-66.5 deg max arc span */
#define SF_PI                   3.14159265f
#define SF_TWO_PI               6.28318530f

#define SNAP_SIDE_NONE          0
#define SNAP_SIDE_LEFT          1
#define SNAP_SIDE_RIGHT         2
#define SNAP_SIDE_TOP           3
#define SNAP_SIDE_BOTTOM        4

#define SNAP_PREVIEW_NONE       0
#define SNAP_PREVIEW_RING_HINT  1
#define SNAP_PREVIEW_RING_LOCK  2
#define SNAP_PREVIEW_FAR        3

typedef struct {
    uint8_t  anchor_inited;
    uint8_t  count;             /* 0..3 docked panels (left-to-right order) */
    uint8_t  logged_init;
    uint8_t  pad;
    int32_t  tids[MAX_RING_SLOTS];
    vec3f    anchor_pos;
    float    anchor_yaw;
    uint64_t preview_until_ms;  /* > now_ms -> render full bright 3-slot Soft Mint guide */
    uint64_t last_follow_ms;
} NearRingState;

typedef struct {
    int32_t tid;
    int8_t  col;
    int8_t  row;
    uint8_t pad[2];
    float   last_w;
    float   last_h;
} SnapMember;

typedef struct {
    uint8_t    valid;
    uint8_t    count;           /* 2..4 windows */
    uint8_t    pad[2];
    vec3f      anchor_head_pos;
    float      anchor_yaw;
    float      dist_m;
    float      base_y;
    SnapMember members[MAX_CLUSTER_WINS];
} SnapCluster;

typedef struct {
    uint8_t  mode;              /* SNAP_PREVIEW_* */
    uint8_t  side;              /* SNAP_SIDE_* (far) or ring visual slot 0..2 (near) */
    uint8_t  pad[2];
    int32_t  drag_tid;
    int32_t  target_tid;
    uint64_t updated_ms;
    vec3f    ghost_pos;
    vec3f    ghost_right;
    vec3f    ghost_up;
    float    ghost_w;
    float    ghost_h;
    vec3f    seam_p0;
    vec3f    seam_p1;
} SnapDragPreview;

static uint8_t         g_snap_cfg_loaded;
static uint8_t         g_ring_en;           /* default 1 */
static uint8_t         g_snap_en;           /* default 1 */
static uint8_t         g_snap_pad;
static float           g_ring_dist_m;       /* configured slider radius [0.34..0.72] */
static float           g_ring_live_dist_m;  /* live radius (tracks slider or wrist-twist) */
static float           g_snap_gap_m;        /* default 0.03f */
static uint64_t        g_snap_cfg_poll_ms;
static uint32_t        g_last_ring_cmd_seq;
static uint64_t        g_ring_cmd_poll_ms;
static NearRingState   g_near_ring;
static SnapCluster     g_snap_clusters[MAX_SNAP_CLUSTERS];
static SnapDragPreview g_snap_preview;
static void           *g_frame_leader_rh;
static uint64_t        g_frame_tick_ms;
static uint64_t        g_cluster_reflow_ms;

/* Spatial Window Tiling Option A (Hook 19, debug.aurahacks.tile_cmd) .bss state */
#define TILE_POLL_MS       120ULL
#define MAX_TILE_TASKS     4

typedef struct {
    uint8_t valid;
    uint8_t pad[3];
    int32_t preset;
    float   dist_m;
    float   gap_m;
    float   wrap_frac;
    vec3f   anchor_head_pos;
    float   anchor_yaw;
    float   pitch_y_off;
    int32_t count;
    int32_t tids[MAX_TILE_TASKS];
} TileClusterState;

static TileClusterState g_tile_cluster;
static uint32_t g_last_tile_seq;
static uint64_t g_tile_poll_ms;

/* Top Collapsed Pill Direct Drag (Hook 19 pose driver) .bss state */
static float g_pdrag_dist;
static float g_pdrag_y_off;
static float g_pdrag_lat_off;
static float g_pdrag_base_depth_off;

/* Near-Field 2-Finger Direct Poke Unlock (Hooks 15, 19, 20) .bss state */
#define NEAR_POKE_DEFAULT_MIN_M 0.32f
#define NEAR_POKE_CLAMP_LO_M    0.25f
#define NEAR_POKE_CLAMP_HI_M    0.75f
#define NEAR_BRING_COS_10DEG    0.98480775f
#define NEAR_BRING_SIN_10DEG    0.17364818f
static uint8_t  g_near_poke_polled;
static uint8_t  g_near_poke_en;      /* default 1 when prop unset; 0 = stock */
static uint8_t  g_near_poke_logged;
static float    g_near_min_dist;     /* default 0.32f, clamped [0.25f, 0.75f] */
static uint64_t g_near_poke_poll_ms;
#endif /* !SF_LEGACY_FIXED_VA */

/* External trampolines exclusive to SF_PLUGIN_CURVED */
extern void plt_create_split_panel_mesh(void *factory, const SplitPanelMeshConfig *cfg);
extern void plt_create_panel(void *factory, const CreateQuadSettings *settings,
                             float sx, float sy, float sz, int storage_mode);
extern int plt_has_ray_input_intersection(const void *ray, const void *world_tr,
                                          const vec3f *scale, float curvature,
                                          int arg3, float *out_u, float *out_v,
                                          void *out_pos, void *out_norm);
extern vec3f plt_node_get_world_pos(const NodeHandle *nh);
extern vec3f plt_node_get_world_scale(const NodeHandle *nh);
extern uint64_t plt_mesh_get_prim_count(void *mesh_renderer);
extern void fn_panel_update_mesh_all(void *panel_renderer);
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
#ifndef SF_LEGACY_FIXED_VA
extern void plt_reform_wall_pinning(void *rh, const void *ft);
extern void plt_reform_set_options(void *rh, const void *opts);
extern void plt_registry_get_follow_globals(void); /* indirect x8 return: StatusOr<ref<FollowMode::Globals>> */
extern void fn_follow_create_globals(void);        /* indirect x8 return: 0x70-byte FollowMode::Globals */
extern void *plt_get_follow_mode_pool(void *comp_mgr);
extern void plt_follow_mode_setup(void *fm_comp, const void *globals);
extern void plt_pool_post_setup(void *pool, void *comp, int is_active);
extern void fn_reform_propose_local_trs(void); /* indirect x8 return: ImpTransformF (40B) */
extern void plt_reform_set_pose(void *rh, const ImpTransformF *local_trs);
extern float plt_compute_ray_depth(void *ffp, const void *r1, const void *r2,
                                   const void *m1, const void *m2);
#endif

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
 * HOOK 1: PrecompositedPanelController::Update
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
 * HOOK 2: PanelRenderer::UpdateMesh(int) (replaces `bl CreateSplitPanelMesh@plt`)
 * Live caller regs: x0=factory, x1=cfg, x8=indirect_ret, x20=PanelRenderer* this, w19=submesh_idx.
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
 * HOOK 3: PanelCollider::HasIntersection (replaces `bl hasRayInputIntersection@plt`)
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
 * HOOK 4: PanelRenderer::Update(const FrameTime&)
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

    cache_base_view_from_node((const NodeHandle *)panel_renderer);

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
 * Native Curved Resize Handles, Interceptor Collider & Arc-Length Hit-Test
 * (Hooks 13..17)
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

/* HOOK 13: HighlightVisual::Update(const imp::FrameTime&)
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

/* HOOK 14: ReformController::Update(const imp::FrameTime&)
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

#ifndef SF_LEGACY_FIXED_VA
/* ============================================================================
 * Per-Task Body-Anchored Follow / MiniMode Engine (Hooks 15 & 19)
 * ============================================================================ */

static void parse_follow_tasks_str(const char *s) {
    g_follow_rule_count = 0;
    if (!s || !s[0]) return;
    int i = 0;
    while (s[i] != '\0') {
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
        ++i;

        uint32_t mode = 0;
        int has_mode = 0;
        while (s[i] >= '0' && s[i] <= '9') {
            mode = mode * 10u + (uint32_t)(s[i] - '0');
            has_mode = 1;
            ++i;
        }
        if (has_mode && tid > 0 && mode <= 2u) {
            int updated = 0;
            for (int k = 0; k < g_follow_rule_count; ++k) {
                if (g_follow_rules[k].task_id == tid) {
                    g_follow_rules[k].mode = (uint8_t)mode;
                    updated = 1;
                    break;
                }
            }
            if (!updated && mode > 0u && g_follow_rule_count < MAX_FOLLOW_RULES) {
                g_follow_rules[g_follow_rule_count].task_id = tid;
                g_follow_rules[g_follow_rule_count].mode = (uint8_t)mode;
                g_follow_rule_count++;
            }
        }
        while (s[i] != '\0' && s[i] != ',' && s[i] != ';') ++i;
    }
}

static void refresh_follow_rules(uint64_t now_ms) {
    if (g_follow_polled && now_ms > 0 && (now_ms - g_follow_poll_ms) < FOLLOW_POLL_MS) {
        return;
    }
    g_follow_poll_ms = now_ms ? now_ms : 1ULL;
    g_follow_polled = 1u;

    char buf[96];
    int n = plt_property_get("debug.aurahacks.follow_tasks", buf);
    if (n <= 0 || buf[0] == '\0') {
        g_follow_rule_count = 0;
        return;
    }
    parse_follow_tasks_str(buf);
}

static void refresh_near_poke_cfg(uint64_t now_ms) {
    if (g_near_poke_polled && now_ms > 0 && (now_ms - g_near_poke_poll_ms) < FOLLOW_POLL_MS) {
        return;
    }
    g_near_poke_poll_ms = now_ms ? now_ms : 1ULL;
    g_near_poke_polled = 1u;

    uint8_t en = 1u;
    char buf[32];
    int n = plt_property_get("debug.aurahacks.near_poke_en", buf);
    if (n > 0 && (buf[0] == '0' || buf[0] == 'f' || buf[0] == 'F')) {
        en = 0u;
    }

    float md = read_prop_float("debug.aurahacks.near_min_dist", NEAR_POKE_DEFAULT_MIN_M);
    if (md != md) {
        md = NEAR_POKE_DEFAULT_MIN_M;
    } else if (md < NEAR_POKE_CLAMP_LO_M) {
        md = NEAR_POKE_CLAMP_LO_M;
    } else if (md > NEAR_POKE_CLAMP_HI_M) {
        md = NEAR_POKE_CLAMP_HI_M;
    }

    g_near_poke_en = en;
    g_near_min_dist = md;
}

static uint8_t lookup_desired_follow(int32_t task_id) {
    if (task_id <= 0) return 0u;
    for (int i = 0; i < g_follow_rule_count; ++i) {
        if (g_follow_rules[i].task_id == task_id) {
            return g_follow_rules[i].mode;
        }
    }
    return 0u;
}

static ReformFollowSlot *find_or_alloc_reform_slot(void *rh, uint32_t entity_id, uint64_t now_ms) {
    if (!rh) return 0;
    for (int i = 0; i < MAX_REFORM_SLOTS; ++i) {
        if (g_reform_slots[i].valid && g_reform_slots[i].rh == rh) {
            if (g_reform_slots[i].entity_id != entity_id) {
                g_reform_slots[i].entity_id = entity_id;
                g_reform_slots[i].task_id = TASK_ID_UNKNOWN;
                g_reform_slots[i].has_opts = 0u;
                g_reform_slots[i].applied_follow = 0u;
                g_reform_slots[i].aurahacks_owned_follow = 0u;
                g_reform_slots[i].was_moving = 0u;
                g_reform_slots[i].was_resizing = 0u;
            }
            g_reform_slots[i].last_seen_ms = now_ms;
            return &g_reform_slots[i];
        }
    }
    int victim = -1;
    uint64_t oldest_ms = ~0ULL;
    for (int i = 0; i < MAX_REFORM_SLOTS; ++i) {
        if (!g_reform_slots[i].valid) {
            victim = i;
            break;
        }
        if (g_reform_slots[i].last_seen_ms < oldest_ms) {
            oldest_ms = g_reform_slots[i].last_seen_ms;
            victim = i;
        }
    }
    if (victim < 0) victim = 0;
    ReformFollowSlot *slot = &g_reform_slots[victim];
    slot->rh = rh;
    slot->entity_id = entity_id;
    slot->task_id = TASK_ID_UNKNOWN;
    slot->last_seen_ms = now_ms;
    slot->valid = 1u;
    slot->has_opts = 0u;
    slot->applied_follow = 0u;
    slot->aurahacks_owned_follow = 0u;
    slot->was_moving = 0u;
    slot->was_resizing = 0u;
    return slot;
}

/*
 * Crash-proof FollowMode component attachment:
 *   1. If ReformHandler already holds a FollowMode ComponentHandle ([rh+0x90] != NULL), reuse it.
 *   2. Otherwise resolve FollowMode::Globals from imp::Registry (if registered by boot flag), or
 *      lazily synthesize a persistent 112-byte Globals struct via FollowMode::CreateGlobals(View&).
 *   3. Attach FollowMode via ComponentPool::Add + Setup + PostSetup and populate [rh+0x80..0x9b]
 *      identically to ReformHandler::SetOptions, bypassing both the stock CachedBoolFlag gate and
 *      the fatal absl::StatusOr::Crash() when Globals is unregistered.
 */
static int ensure_follow_mode_attached(void *rh) {
    if (!rh) return 0;
    if (*(void *const *)((const uint8_t *)rh + 0x90) != 0) {
        return 1;
    }

    NodeHandle rh_nh = *(const NodeHandle *)rh;
    if (!rh_nh.node_impl || !plt_node_is_valid(&rh_nh)) {
        return 0;
    }
    void *base_view = *(void *const *)rh_nh.node_impl;
    if (!base_view) return 0;
    g_cached_base_view = base_view;
    void *const *bv_vt = *(void *const *const *)base_view;
    if (!bv_vt) return 0;

    const void *globals_ptr = 0;
    typedef void *(*GetRegFn)(void *);
    GetRegFn get_reg = (GetRegFn)bv_vt[0xf0 / 8];
    if (get_reg) {
        void *reg = get_reg(base_view);
        if (reg) {
            StatusOrPtr sr;
            sr.status = 0;
            sr.ptr = 0;
            __asm__ volatile(
                "mov x8, %0\n"
                "mov x0, %1\n"
                "bl plt_registry_get_follow_globals\n"
                :
                : "r"(&sr), "r"(reg)
                : "x0", "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10",
                  "x11", "x12", "x13", "x14", "x15", "x16", "x17", "x30",
                  "v0", "v1", "v2", "v3", "v4", "v5", "v6", "v7", "memory"
            );
            if (sr.status == 1ULL && sr.ptr != 0) {
                globals_ptr = sr.ptr;
            } else if ((sr.status & 1ULL) == 0ULL && sr.status != 0ULL) {
                plt_status_unref((void *)sr.status);
            }
        }
    }

    if (!globals_ptr) {
        if (!g_follow_globals_ready) {
            for (int i = 0; i < 16; ++i) g_follow_globals_buf[i] = 0ULL;
            __asm__ volatile(
                "mov x8, %0\n"
                "mov x0, %1\n"
                "bl fn_follow_create_globals\n"
                :
                : "r"(g_follow_globals_buf), "r"(base_view)
                : "x0", "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10",
                  "x11", "x12", "x13", "x14", "x15", "x16", "x17", "x30",
                  "v0", "v1", "v2", "v3", "v4", "v5", "v6", "v7", "memory"
            );
            g_follow_globals_ready = 1u;
            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                          "follow_mode: created FollowMode::Globals via CreateGlobals");
        }
        globals_ptr = (const void *)g_follow_globals_buf;
    }

    typedef void *(*GetCompMgrFn)(void *);
    GetCompMgrFn get_cm = (GetCompMgrFn)bv_vt[0x58 / 8];
    if (!get_cm) return 0;
    void *comp_mgr = get_cm(base_view);
    if (!comp_mgr) return 0;

    void *fm_pool = plt_get_follow_mode_pool(comp_mgr);
    if (!fm_pool) return 0;

    plt_pool_remove(fm_pool, (uint32_t)rh_nh.entity);
    void *fm_comp = plt_pool_add(fm_pool, rh_nh);
    if (!fm_comp) return 0;

    plt_follow_mode_setup(fm_comp, globals_ptr);
    plt_pool_post_setup(fm_pool, fm_comp, 1);

    uint8_t *rh_b = (uint8_t *)rh;
    *(uint32_t *)(rh_b + 0x80) = *(const uint32_t *)fm_comp;
    *(uint32_t *)(rh_b + 0x84) = 0u;
    *(void **)(rh_b + 0x88) = *(void *const *)((const uint8_t *)fm_comp + 0x18);
    *(void **)(rh_b + 0x90) = fm_comp;
    *(uint32_t *)(rh_b + 0x98) = *(const uint32_t *)((const uint8_t *)fm_comp + 0x10);
    return 1;
}

static void detach_follow_mode_component(void *rh) {
    if (!rh) return;
    NodeHandle rh_nh = *(const NodeHandle *)rh;
    if (!rh_nh.node_impl || !plt_node_is_valid(&rh_nh)) return;
    void *base_view = *(void *const *)rh_nh.node_impl;
    if (!base_view) return;
    void *const *bv_vt = *(void *const *const *)base_view;
    if (!bv_vt) return;
    typedef void *(*GetCompMgrFn)(void *);
    GetCompMgrFn get_cm = (GetCompMgrFn)bv_vt[0x58 / 8];
    if (!get_cm) return;
    void *comp_mgr = get_cm(base_view);
    if (!comp_mgr) return;
    void *fm_pool = plt_get_follow_mode_pool(comp_mgr);
    if (!fm_pool) return;
    plt_pool_remove(fm_pool, (uint32_t)rh_nh.entity);
}

static void apply_follow_to_slot(ReformFollowSlot *slot, uint8_t desired_mode) {
    if (!slot || !slot->rh || !slot->has_opts || g_in_follow_apply) {
        return;
    }
    if (desired_mode > 0u && !ensure_follow_mode_attached(slot->rh)) {
        return;
    }

    uint64_t opts_u64[(REFORM_OPTS_BYTES + 7) / 8];
    uint8_t *opts_copy = (uint8_t *)opts_u64;
    for (int i = 0; i < REFORM_OPTS_BYTES; ++i) {
        opts_copy[i] = slot->saved_opts[i];
    }
    refresh_near_poke_cfg(now_monotonic_ms());
    if (g_near_poke_en) {
        float cur_min = *(const float *)(opts_copy + 0x48);
        if (cur_min > g_near_min_dist && cur_min < 5.0f) {
            *(float *)(opts_copy + 0x48) = g_near_min_dist;
        }
    }
    *(uint32_t *)(opts_copy + 0x50) = (uint32_t)desired_mode;
    if (desired_mode > 0u) {
        /* Preserve comfortable viewing distance for AdjustMode when stock ReformOptions had 0.0m */
        float follow_min = g_near_poke_en ? g_near_min_dist : 0.45f;
        float cur_dist = *(const float *)(opts_copy + 0x54);
        if (!(cur_dist >= follow_min && cur_dist <= 5.0f)) {
            NodeHandle rh_nh = *(const NodeHandle *)slot->rh;
            *(float *)(opts_copy + 0x54) = compute_view_distance(&rh_nh);
        }
    }

    uint8_t prev = slot->applied_follow;
    g_in_follow_apply = 1u;
    plt_reform_set_options(slot->rh, opts_copy);
    g_in_follow_apply = 0u;

    if (desired_mode == 0u) {
        detach_follow_mode_component(slot->rh);
    }
    slot->applied_follow = desired_mode;
    static uint64_t s_last_follow_log_ms;
    static int32_t  s_last_follow_log_tid;
    static uint8_t  s_last_follow_log_mode;
    uint64_t log_now = now_monotonic_ms();
    if (slot->task_id != s_last_follow_log_tid ||
        desired_mode != s_last_follow_log_mode ||
        (log_now - s_last_follow_log_ms) >= 3000ULL) {
        s_last_follow_log_ms = log_now;
        s_last_follow_log_tid = slot->task_id;
        s_last_follow_log_mode = desired_mode;
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "follow_mode: task=%d mode=%u->%u",
                      slot->task_id, (unsigned)prev, (unsigned)desired_mode);
    }
}
#endif /* !SF_LEGACY_FIXED_VA */

/* HOOK 15: ReformHandler::SetOptions
 * Replaces `bl HighlightVisual::SetCurvatureRadiusMeters(float)@plt`
 * (`x0=HighlightVisual* hv`, `s0=options.curvature_radius_meters`,
 *  `x19=ReformHandler* this`, `x20=const ReformOptions* opts`). */
static void aurahacks_set_options_curve_impl(void *hv, float requested_r, void *rh,
                                             const uint8_t *opts)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_set_options"), naked, used))
void aurahacks_set_options_curve_hook(void) {
    __asm__ volatile(
        "bti c\n"
        "mov x1, x19\n"
        "mov x2, x20\n"
        "b aurahacks_set_options_curve_impl\n"
    );
}

static void aurahacks_set_options_curve_impl(void *hv, float requested_r, void *rh,
                                             const uint8_t *opts) {
#ifndef SF_LEGACY_FIXED_VA
    if (rh && opts) {
        NodeHandle rh_nh = *(const NodeHandle *)rh;
        cache_base_view_from_node(&rh_nh);
        uint64_t now_ms = now_monotonic_ms();
        refresh_near_poke_cfg(now_ms);
        uint32_t eid = (uint32_t)rh_nh.entity;
        ReformFollowSlot *slot = find_or_alloc_reform_slot(rh, eid, now_ms);
        if (slot) {
            if (slot->task_id <= 0 && rh_nh.node_impl) {
                slot->task_id = resolve_task_id(&rh_nh);
            }
            uint8_t cur_mode = (uint8_t)((*(const uint32_t *)(opts + 0x50)) & 3u);
            if (!g_in_follow_apply) {
                for (int i = 0; i < REFORM_OPTS_BYTES; ++i) {
                    slot->saved_opts[i] = opts[i];
                }
                slot->has_opts = 1u;
                if (cur_mode == 0u && lookup_desired_follow(slot->task_id) == 0u) {
                    slot->aurahacks_owned_follow = 0u;
                }
            }
            slot->applied_follow = cur_mode;
        }
    }
#else
    (void)opts;
#endif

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
 *   Hook 16: ReformController::GetCurrentRenderState
 *   Hook 17: ReformController::UpdateCursorPosition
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
    /* HighlightNode localScale.x == W_hl at [node_impl + 0x20] */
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

#ifndef SF_LEGACY_FIXED_VA
/* ============================================================================
 * Authoritative World Pose Setter, Spatial Window Tiling Option A &
 * Top Collapsed Pill Direct Drag (Hook 19)
 * ============================================================================ */

static int set_reform_handler_world_pose(void *rh, vec3f world_pos,
                                         vec3f right_v, vec3f up_v, vec3f back_v) {
    if (!rh) return 0;
    NodeHandle rh_nh = *(const NodeHandle *)rh;
    if (!rh_nh.node_impl || !plt_node_is_valid(&rh_nh)) {
        return 0;
    }

    /* Preserve exact current world scale so tiling & pill-drag never squash window sizes */
    vec3f sc = plt_node_get_world_scale(&rh_nh);
    float sx = fabsf_inline(sc.x);
    float sy = fabsf_inline(sc.y);
    float sz = fabsf_inline(sc.z);
    if (sx < 0.05f || sx > 20.0f) sx = 1.0f;
    if (sy < 0.05f || sy > 20.0f) sy = 1.0f;
    if (sz < 0.05f || sz > 20.0f) sz = 1.0f;

    /* Column-major filament::math::mat4f: col0=right*sx, col1=up*sy, col2=back*sz, col3=(pos,1) */
    float mat[16];
    mat[0]  = right_v.x * sx; mat[1]  = right_v.y * sx; mat[2]  = right_v.z * sx; mat[3]  = 0.0f;
    mat[4]  = up_v.x * sy;    mat[5]  = up_v.y * sy;    mat[6]  = up_v.z * sy;    mat[7]  = 0.0f;
    mat[8]  = back_v.x * sz;  mat[9]  = back_v.y * sz;  mat[10] = back_v.z * sz;  mat[11] = 0.0f;
    mat[12] = world_pos.x;    mat[13] = world_pos.y;    mat[14] = world_pos.z;    mat[15] = 1.0f;

    ImpTransformF local_trs;
    __asm__ volatile(
        "mov x8, %0\n"
        "mov x0, %1\n"
        "mov x1, %2\n"
        "bl fn_reform_propose_local_trs\n"
        :
        : "r"(&local_trs), "r"(rh), "r"(mat)
        : "x0", "x1", "x2", "x3", "x4", "x5", "x6", "x7", "x8", "x9", "x10",
          "x11", "x12", "x13", "x14", "x15", "x16", "x17", "x30",
          "v0", "v1", "v2", "v3", "v4", "v5", "v6", "v7", "memory"
    );
    plt_reform_set_pose(rh, &local_trs);
    return 1;
}

static void lookup_task_world_dims(int32_t tid, float *out_w, float *out_h) {
    float best_w = 0.0f;
    float best_h = 0.0f;
    if (tid > 0) {
        for (int i = 0; i < MAX_TRACKED_PANELS; ++i) {
            if (g_panels[i].valid && g_panels[i].task_id == tid && g_panels[i].w_world > best_w) {
                best_w = g_panels[i].w_world;
                best_h = g_panels[i].h_world;
            }
        }
    }
    if (best_w >= 0.25f && best_h >= 0.14f) {
        *out_w = best_w;
        *out_h = best_h;
    } else {
        *out_w = 0.90f;
        *out_h = 0.56f;
    }
}

static int get_head_world_pose_yaw(const NodeHandle *any_nh, vec3f *out_pos, float *out_yaw) {
    if (!get_eye_world_pos(any_nh, out_pos)) {
        return 0;
    }
    Quat4 cam_q;
    if (!get_eye_world_rot(&cam_q)) {
        *out_yaw = 0.0f;
        return 1;
    }
    const vec3f fwd_local = {0.0f, 0.0f, -1.0f};
    vec3f cam_fwd = quat_rotate(cam_q, fwd_local);
    float fh2 = cam_fwd.x * cam_fwd.x + cam_fwd.z * cam_fwd.z;
    if (fh2 > 1e-4f) {
        *out_yaw = plt_atan2f(cam_fwd.x, -cam_fwd.z);
    } else {
        *out_yaw = 0.0f;
    }
    return 1;
}

static ReformFollowSlot *find_live_reform_slot_by_tid(int32_t tid, uint64_t now_ms) {
    if (tid <= 0) return 0;
    ReformFollowSlot *best = 0;
    uint64_t best_ms = 0ULL;
    for (int i = 0; i < MAX_REFORM_SLOTS; ++i) {
        ReformFollowSlot *s = &g_reform_slots[i];
        if (!s->valid || !s->rh || s->task_id != tid) {
            continue;
        }
        if (now_ms > 0 && s->last_seen_ms > 0 && (now_ms - s->last_seen_ms) > 1500ULL) {
            continue;
        }
        if (!best || s->last_seen_ms >= best_ms) {
            best = s;
            best_ms = s->last_seen_ms;
        }
    }
    return best;
}

static int parse_signed_int_token(const char *s, int *pos, int32_t *out_val) {
    int i = *pos;
    int neg = 0;
    if (s[i] == '-') {
        neg = 1;
        ++i;
    } else if (s[i] == '+') {
        ++i;
    }
    int32_t v = 0;
    int has = 0;
    while (s[i] >= '0' && s[i] <= '9') {
        v = v * 10 + (int32_t)(s[i] - '0');
        has = 1;
        ++i;
    }
    if (!has) return 0;
    *pos = i;
    *out_val = neg ? -v : v;
    return 1;
}

static int parse_csv_tids(const char *s, int pos, int32_t out_tids[MAX_TILE_TASKS]) {
    int cnt = 0;
    while (s[pos] != '\0' && cnt < MAX_TILE_TASKS) {
        while (s[pos] == ',' || s[pos] == ' ' || s[pos] == ':') ++pos;
        if (s[pos] == '\0') break;
        int32_t tid = 0;
        if (!parse_signed_int_token(s, &pos, &tid)) {
            while (s[pos] != '\0' && s[pos] != ',') ++pos;
            continue;
        }
        if (tid > 0) {
            int dup = 0;
            for (int k = 0; k < cnt; ++k) {
                if (out_tids[k] == tid) { dup = 1; break; }
            }
            if (!dup) {
                out_tids[cnt++] = tid;
            }
        }
    }
    return cnt;
}

/*
 * Compute flush, zero-overlap (x_arc, y_off) centers for all 5 Option A tiling presets:
 *   1 = 1+1 Side-by-Side
 *   2 = 1+2 Focus Cockpit (slot 0 dead-center hero, slot 1 left wing, slot 2 right wing)
 *   3 = 3-Up Panorama Row (contiguous left-to-right centered row)
 *   4 = 2x2 Cinema Grid
 *   5 = 1+2V Hero + Vertical Right Stack
 */
static void compute_tile_preset_slots(int32_t preset, int n,
                                      const float W[MAX_TILE_TASKS],
                                      const float H[MAX_TILE_TASKS],
                                      float gap,
                                      float out_x[MAX_TILE_TASKS],
                                      float out_y[MAX_TILE_TASKS]) {
    for (int i = 0; i < n; ++i) {
        out_x[i] = 0.0f;
        out_y[i] = 0.0f;
    }
    if (n <= 1) {
        return;
    }

    if (preset == 2) {
        /* 1+2 Focus Cockpit: slot 0 centered hero, slot 1 left, slot 2 right, optional slot 3 top */
        if (n == 2) {
            out_x[0] = 0.0f;
            out_x[1] = 0.5f * W[0] + gap + 0.5f * W[1];
            return;
        }
        out_x[0] = 0.0f;
        out_x[1] = -(0.5f * W[0] + gap + 0.5f * W[1]);
        out_x[2] = +(0.5f * W[0] + gap + 0.5f * W[2]);
        if (n >= 4) {
            float max_base_h = H[0];
            if (W[3] > W[0]) {
                if (H[1] > max_base_h) max_base_h = H[1];
                if (H[2] > max_base_h) max_base_h = H[2];
            }
            out_x[3] = 0.0f;
            out_y[3] = 0.5f * max_base_h + gap + 0.5f * H[3];
        }
        return;
    }

    if (preset == 4 && n >= 3) {
        /* 2x2 Cinema Grid: top row [0, 1], bottom row [2] or [2, 3] */
        float top_h = (H[0] > H[1]) ? H[0] : H[1];
        float bot_h = (n >= 4) ? ((H[2] > H[3]) ? H[2] : H[3]) : H[2];
        float y_top = +0.5f * (bot_h + gap);
        float y_bot = -0.5f * (top_h + gap);
        float t_top = W[0] + gap + W[1];
        out_x[0] = -0.5f * t_top + 0.5f * W[0];
        out_x[1] = +0.5f * t_top - 0.5f * W[1];
        out_y[0] = y_top;
        out_y[1] = y_top;
        if (n == 3) {
            out_x[2] = 0.0f;
            out_y[2] = y_bot;
        } else {
            float t_bot = W[2] + gap + W[3];
            out_x[2] = -0.5f * t_bot + 0.5f * W[2];
            out_x[3] = +0.5f * t_bot - 0.5f * W[3];
            out_y[2] = y_bot;
            out_y[3] = y_bot;
        }
        return;
    }

    if (preset == 5 && n >= 3) {
        /* 1+2V Hero + Stacked Side: slot 0 hero, slots [1, 2] stacked right, optional slot 3 left */
        float w_stack = (W[1] > W[2]) ? W[1] : W[2];
        float y_top = +0.5f * (H[2] + gap);
        float y_bot = -0.5f * (H[1] + gap);
        if (n == 3) {
            float tot = W[0] + gap + w_stack;
            out_x[0] = -0.5f * tot + 0.5f * W[0];
            float stack_left = out_x[0] + 0.5f * W[0] + gap;
            out_x[1] = stack_left + 0.5f * W[1];
            out_x[2] = stack_left + 0.5f * W[2];
            out_y[1] = y_top;
            out_y[2] = y_bot;
        } else {
            float tot = W[3] + gap + W[0] + gap + w_stack;
            out_x[3] = -0.5f * tot + 0.5f * W[3];
            out_x[0] = out_x[3] + 0.5f * W[3] + gap + 0.5f * W[0];
            float stack_left = out_x[0] + 0.5f * W[0] + gap;
            out_x[1] = stack_left + 0.5f * W[1];
            out_x[2] = stack_left + 0.5f * W[2];
            out_y[1] = y_top;
            out_y[2] = y_bot;
        }
        return;
    }

    /* Preset 1 (1+1 Side-by-Side) & Preset 3 (3-Up Panorama Row) & fallback: centered horizontal row */
    float tot_w = gap * (float)(n - 1);
    for (int i = 0; i < n; ++i) {
        tot_w += W[i];
    }
    float cursor = -0.5f * tot_w;
    for (int i = 0; i < n; ++i) {
        out_x[i] = cursor + 0.5f * W[i];
        cursor += W[i] + gap;
    }
}

static int apply_tile_cluster(uint64_t now_ms) {
    if (!g_tile_cluster.valid || g_tile_cluster.count <= 0) {
        return 0;
    }

    /* Resolve live non-followed ReformHandlers for listed task IDs */
    ReformFollowSlot *slots[MAX_TILE_TASKS];
    float W[MAX_TILE_TASKS];
    float H[MAX_TILE_TASKS];
    int n = 0;
    for (int i = 0; i < g_tile_cluster.count && n < MAX_TILE_TASKS; ++i) {
        int32_t tid = g_tile_cluster.tids[i];
        if (lookup_desired_follow(tid) != 0u) {
            continue; /* Body-Anchored Follow windows stay untouched */
        }
        ReformFollowSlot *s = find_live_reform_slot_by_tid(tid, now_ms);
        if (!s || !s->rh || s->applied_follow != 0u) {
            continue;
        }
        slots[n] = s;
        lookup_task_world_dims(tid, &W[n], &H[n]);
        n++;
    }
    if (n <= 0) {
        return 0;
    }

    float xs[MAX_TILE_TASKS];
    float ys[MAX_TILE_TASKS];
    compute_tile_preset_slots(g_tile_cluster.preset, n, W, H, g_tile_cluster.gap_m, xs, ys);

    float cy = plt_cosf(g_tile_cluster.anchor_yaw);
    float sy = plt_sinf(g_tile_cluster.anchor_yaw);
    vec3f fwd_h   = { sy, 0.0f, -cy };
    vec3f right_h = { cy, 0.0f,  sy };
    vec3f up_w    = { 0.0f, 1.0f, 0.0f };

    float R = g_tile_cluster.dist_m;
    float w_frac = g_tile_cluster.wrap_frac;
    vec3f head = g_tile_cluster.anchor_head_pos;

    int moved = 0;
    for (int i = 0; i < n; ++i) {
        float x_arc = xs[i];
        float y_val = ys[i] + g_tile_cluster.pitch_y_off;
        float lateral = x_arc;
        float forward = R;
        float alpha = 0.0f;

        if (w_frac > 0.005f) {
            float r_eff = R / w_frac;
            alpha = x_arc / r_eff;
            if (alpha > 1.25f) alpha = 1.25f;
            if (alpha < -1.25f) alpha = -1.25f;
            float ca = plt_cosf(alpha);
            float sa = plt_sinf(alpha);
            lateral = r_eff * sa;
            forward = R - r_eff * (1.0f - ca);
        }

        float ca = plt_cosf(alpha);
        float sa = plt_sinf(alpha);
        vec3f pos = {
            head.x + fwd_h.x * forward + right_h.x * lateral,
            head.y + y_val,
            head.z + fwd_h.z * forward + right_h.z * lateral
        };
        vec3f p_right = {
            right_h.x * ca - fwd_h.x * sa,
            0.0f,
            right_h.z * ca - fwd_h.z * sa
        };
        vec3f p_back = {
            -(fwd_h.x * ca + right_h.x * sa),
            0.0f,
            -(fwd_h.z * ca + right_h.z * sa)
        };
        if (set_reform_handler_world_pose(slots[i]->rh, pos, p_right, up_w, p_back)) {
            moved++;
        }
    }
    return moved;
}

static void poll_and_execute_tile_cmd(uint64_t now_ms, const NodeHandle *any_nh) {
    if (g_tile_poll_ms != 0ULL && now_ms > 0 && (now_ms - g_tile_poll_ms) < TILE_POLL_MS) {
        return;
    }
    g_tile_poll_ms = now_ms ? now_ms : 1ULL;

    char buf[96];
    int len = plt_property_get("debug.aurahacks.tile_cmd", buf);
    if (len <= 0 || buf[0] == '\0') {
        return;
    }

    int p = 0;
    int32_t seq_i = 0;
    if (!parse_signed_int_token(buf, &p, &seq_i) || seq_i <= 0 || buf[p] != ':') {
        return;
    }
    uint32_t seq = (uint32_t)seq_i;
    if (seq == g_last_tile_seq) {
        return;
    }
    g_last_tile_seq = seq;
    ++p; /* skip ':' */

    if (buf[p] == 'N' && buf[p + 1] == ':') {
        /* Format 3: <seq>:N:<dist_cm>:<tid> — 1-Tap "Bring to arm's reach" (ergonomic 10 deg upward pitch) */
        p += 2;
        int32_t dist_cm = 45, tid = 0;
        if (!parse_signed_int_token(buf, &p, &dist_cm) || buf[p] != ':') return;
        ++p;
        if (!parse_signed_int_token(buf, &p, &tid) || tid <= 0) return;

        if (dist_cm <= 0) dist_cm = 45;
        if (dist_cm < 32) dist_cm = 32;
        if (dist_cm > 65) dist_cm = 65;
        float dist_m = (float)dist_cm * 0.01f;

        ReformFollowSlot *s = find_live_reform_slot_by_tid(tid, now_ms);
        vec3f hp = {0.0f, 0.0f, 0.0f};
        float hy = 0.0f;
        int moved = 0;
        if (s && s->rh && get_head_world_pose_yaw(any_nh, &hp, &hy)) {
            float cy = plt_cosf(hy);
            float sy = plt_sinf(hy);
            vec3f fwd_h   = { sy, 0.0f, -cy };
            vec3f right_h = { cy, 0.0f,  sy };
            vec3f pos = {
                hp.x + fwd_h.x * dist_m,
                hp.y - 0.08f,
                hp.z + fwd_h.z * dist_m
            };
            /* Tilt top away from user by ~10 deg so front normal (+back) points slightly up toward eyes */
            vec3f p_up = {
                fwd_h.x * NEAR_BRING_SIN_10DEG,
                NEAR_BRING_COS_10DEG,
                fwd_h.z * NEAR_BRING_SIN_10DEG
            };
            vec3f p_back = {
                -fwd_h.x * NEAR_BRING_COS_10DEG,
                NEAR_BRING_SIN_10DEG,
                -fwd_h.z * NEAR_BRING_COS_10DEG
            };
            moved = set_reform_handler_world_pose(s->rh, pos, right_h, p_up, p_back);
        }
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "tile seq=%u near tid=%d R=%.2fm ok=%d",
                      seq, tid, (double)dist_m, moved);
        return;
    }

    if (buf[p] == 'G' && buf[p + 1] == ':') {
        /* Format 2: <seq>:G:<dyaw_mrad>:<dpitch_mrad>:<ddist_cm>:<tid0>,<tid1>,... */
        p += 2;
        int32_t dyaw_mrad = 0, dpitch_mrad = 0, ddist_cm = 0;
        if (!parse_signed_int_token(buf, &p, &dyaw_mrad) || buf[p] != ':') return;
        ++p;
        if (!parse_signed_int_token(buf, &p, &dpitch_mrad) || buf[p] != ':') return;
        ++p;
        if (!parse_signed_int_token(buf, &p, &ddist_cm)) return;
        if (buf[p] == ':') ++p;

        int32_t tids[MAX_TILE_TASKS];
        int n_tids = parse_csv_tids(buf, p, tids);

        if (!g_tile_cluster.valid) {
            vec3f hp = {0.0f, 0.0f, 0.0f};
            float hy = 0.0f;
            if (!get_head_world_pose_yaw(any_nh, &hp, &hy)) return;
            g_tile_cluster.valid = 1u;
            g_tile_cluster.preset = 2;
            g_tile_cluster.dist_m = 1.65f;
            g_tile_cluster.gap_m = 0.03f;
            g_tile_cluster.wrap_frac = 0.85f;
            g_tile_cluster.anchor_head_pos = hp;
            g_tile_cluster.anchor_yaw = hy;
            g_tile_cluster.pitch_y_off = 0.0f;
        }
        if (n_tids > 0) {
            g_tile_cluster.count = n_tids;
            for (int i = 0; i < n_tids; ++i) g_tile_cluster.tids[i] = tids[i];
        }
        if (dyaw_mrad == 0 && dpitch_mrad == 0 && ddist_cm == 0) {
            /* Re-center cluster cleanly in front of current head pose */
            vec3f hp = {0.0f, 0.0f, 0.0f};
            float hy = 0.0f;
            if (get_head_world_pose_yaw(any_nh, &hp, &hy)) {
                g_tile_cluster.anchor_head_pos = hp;
                g_tile_cluster.anchor_yaw = hy;
                g_tile_cluster.pitch_y_off = 0.0f;
            }
        } else {
            g_tile_cluster.anchor_yaw += (float)dyaw_mrad * 0.001f;
            float new_r = g_tile_cluster.dist_m + (float)ddist_cm * 0.01f;
            if (new_r < 1.00f) new_r = 1.00f;
            if (new_r > 2.40f) new_r = 2.40f;
            g_tile_cluster.dist_m = new_r;
            float new_py = g_tile_cluster.pitch_y_off + ((float)dpitch_mrad * 0.001f) * new_r;
            if (new_py < -0.65f) new_py = -0.65f;
            if (new_py > 0.65f) new_py = 0.65f;
            g_tile_cluster.pitch_y_off = new_py;
        }

        int moved = apply_tile_cluster(now_ms);
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "tile seq=%u group n=%d R=%.2fm dy=%d dp=%d dd=%d",
                      seq, moved, (double)g_tile_cluster.dist_m,
                      dyaw_mrad, dpitch_mrad, ddist_cm);
        return;
    }

    /* Format 1: <seq>:<preset>:<dist_cm>:<gap_cm>:<wrap_pct>:<tid0>,<tid1>,... */
    int32_t preset = 2, dist_cm = 165, gap_cm = 3, wrap_pct = 85;
    if (!parse_signed_int_token(buf, &p, &preset) || buf[p] != ':') return;
    ++p;
    if (!parse_signed_int_token(buf, &p, &dist_cm) || buf[p] != ':') return;
    ++p;
    if (!parse_signed_int_token(buf, &p, &gap_cm) || buf[p] != ':') return;
    ++p;
    if (!parse_signed_int_token(buf, &p, &wrap_pct) || buf[p] != ':') return;
    ++p;

    if (preset < 1) preset = 1;
    if (preset > 5) preset = 5;
    if (dist_cm < 100) dist_cm = 100;
    if (dist_cm > 240) dist_cm = 240;
    if (gap_cm < 1) gap_cm = 1;
    if (gap_cm > 10) gap_cm = 10;
    if (wrap_pct < 0) wrap_pct = 0;
    if (wrap_pct > 100) wrap_pct = 100;

    int32_t tids[MAX_TILE_TASKS];
    int n_tids = parse_csv_tids(buf, p, tids);
    if (n_tids <= 0) {
        return;
    }

    vec3f hp = {0.0f, 0.0f, 0.0f};
    float hy = 0.0f;
    if (!get_head_world_pose_yaw(any_nh, &hp, &hy)) {
        return;
    }

    g_tile_cluster.valid = 1u;
    g_tile_cluster.preset = preset;
    g_tile_cluster.dist_m = (float)dist_cm * 0.01f;
    g_tile_cluster.gap_m = (float)gap_cm * 0.01f;
    g_tile_cluster.wrap_frac = (float)wrap_pct * 0.01f;
    g_tile_cluster.anchor_head_pos = hp;
    g_tile_cluster.anchor_yaw = hy;
    g_tile_cluster.pitch_y_off = 0.0f;
    g_tile_cluster.count = n_tids;
    for (int i = 0; i < n_tids; ++i) {
        g_tile_cluster.tids[i] = tids[i];
    }

    int moved = apply_tile_cluster(now_ms);
    plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                  "tile seq=%u preset=%d n=%d R=%.2fm wrap=%d%%",
                  seq, preset, moved, (double)g_tile_cluster.dist_m, wrap_pct);
}

static void step_pill_direct_drag(void *rh, const NodeHandle *rh_nh, int32_t tid, uint64_t now_ms) {
    g_pill_drag.curved_ready = 1u;
    if (!g_pill_drag.dragging) {
        return;
    }
    if (now_ms > 0 && g_pill_drag.last_seen_ms > 0 &&
        (now_ms - g_pill_drag.last_seen_ms) > 220ULL) {
        g_pill_drag.dragging = 0u;
        g_pill_drag.down = 0u;
        g_pill_drag.drag_inited = 0u;
        g_pill_drag.cancel_sent = 0u;
        return;
    }
    if (!g_pill_drag.has_ray || tid <= 0 || tid != g_pill_drag.owner_tid) {
        return;
    }

    vec3f head_pos;
    if (!get_eye_world_pos(rh_nh, &head_pos)) {
        return;
    }
    vec3f ray_o = g_pill_drag.ray_origin;
    vec3f ray_d = vec3_norm(g_pill_drag.ray_dir);
    vec3f up_w = {0.0f, 1.0f, 0.0f};

    float min_drag_d = g_near_poke_en ? g_near_min_dist : 0.45f;
    if (!g_pill_drag.drag_inited) {
        vec3f win_pos = plt_node_get_world_pos(rh_nh);
        vec3f rel = { win_pos.x - ray_o.x, win_pos.y - ray_o.y, win_pos.z - ray_o.z };
        float t_ray = vec3_dot(rel, ray_d);
        if (t_ray < min_drag_d) t_ray = min_drag_d;
        if (t_ray > 4.50f) t_ray = 4.50f;
        vec3f grab_pt = {
            ray_o.x + ray_d.x * t_ray,
            ray_o.y + ray_d.y * t_ray,
            ray_o.z + ray_d.z * t_ray
        };
        vec3f to_head0 = { head_pos.x - grab_pt.x, 0.0f, head_pos.z - grab_pt.z };
        vec3f back0 = vec3_norm(to_head0);
        vec3f right0 = { back0.z, 0.0f, -back0.x };
        vec3f delta = { win_pos.x - grab_pt.x, win_pos.y - grab_pt.y, win_pos.z - grab_pt.z };
        g_pdrag_dist = t_ray;
        g_pdrag_y_off = delta.y;
        g_pdrag_lat_off = vec3_dot(delta, right0);
        g_pdrag_base_depth_off = g_pill_drag.depth_off;
        g_pill_drag.drag_inited = 1u;
    }

    float d = g_pdrag_dist + (g_pill_drag.depth_off - g_pdrag_base_depth_off);
    if (d < min_drag_d) d = min_drag_d;
    if (d > 4.50f) d = 4.50f;

    vec3f target_grab = {
        ray_o.x + ray_d.x * d,
        ray_o.y + ray_d.y * d,
        ray_o.z + ray_d.z * d
    };
    vec3f to_head = { head_pos.x - target_grab.x, 0.0f, head_pos.z - target_grab.z };
    float th2 = to_head.x * to_head.x + to_head.z * to_head.z;
    vec3f back_v = { 0.0f, 0.0f, 1.0f };
    if (th2 > 1e-4f) {
        float inv = 1.0f / sqrtf_inline(th2);
        back_v.x = to_head.x * inv;
        back_v.z = to_head.z * inv;
    }
    vec3f right_v = { back_v.z, 0.0f, -back_v.x };
    vec3f target_pos = {
        target_grab.x + right_v.x * g_pdrag_lat_off,
        target_grab.y + g_pdrag_y_off,
        target_grab.z + right_v.z * g_pdrag_lat_off
    };

    (void)set_reform_handler_world_pose(rh, target_pos, right_v, up_w, back_v);
}

/* ============================================================================
 * Direct Spatial Snapping & Near Arm's-Reach 3-Panel Carry-Along Snapping Ring
 * (Hook 19 + Native 3D Vulkan DrawSpace Guides)
 * ============================================================================ */

static float wrap_angle_rad(float a) {
    while (a > SF_PI)  a -= SF_TWO_PI;
    while (a < -SF_PI) a += SF_TWO_PI;
    return a;
}

static int is_slot_followed(const ReformFollowSlot *slot) {
    if (!slot || !slot->rh) return 0;
    uint32_t rh_fm = *(const uint32_t *)((const uint8_t *)slot->rh + 0x200);
    return (rh_fm != 0u) || (slot->applied_follow != 0u) || (lookup_desired_follow(slot->task_id) != 0u);
}

static void query_slot_reform_activity(const ReformFollowSlot *slot, int *out_moving, int *out_resizing) {
    int mv = 0, rs = 0;
    if (slot && slot->rh) {
        uint32_t r_type  = *(const uint32_t *)((const uint8_t *)slot->rh + 0x2b0); /* 1=MOVE, 2=RESIZE */
        uint32_t r_phase = *(const uint32_t *)((const uint8_t *)slot->rh + 0x2b4); /* 1=START, 2=ONGOING */
        int pill_mv = (g_pill_drag.dragging && slot->task_id > 0 && g_pill_drag.owner_tid == slot->task_id);
        mv = ((r_type == 1u) && (r_phase == 1u || r_phase == 2u)) || pill_mv;
        rs = ((r_type == 2u) && (r_phase == 1u || r_phase == 2u)) && !pill_mv;
    }
    *out_moving = mv;
    *out_resizing = rs;
}

static float ring_enter_dist_m(void) {
    float d = g_ring_live_dist_m + 0.14f;
    return (d > 0.68f) ? d : 0.68f;
}

static float ring_exit_dist_m(void) {
    return ring_enter_dist_m() + 0.10f;
}

static void near_ring_log_state(void) {
    int32_t t0 = (g_near_ring.count > 0) ? g_near_ring.tids[0] : 0;
    int32_t t1 = (g_near_ring.count > 1) ? g_near_ring.tids[1] : 0;
    int32_t t2 = (g_near_ring.count > 2) ? g_near_ring.tids[2] : 0;
    plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                  "ring_state: count=%u tids=%d,%d,%d R=%.2fm",
                  (unsigned)g_near_ring.count, t0, t1, t2, (double)g_ring_live_dist_m);
}

static int near_ring_index_of(int32_t tid) {
    if (tid <= 0) return -1;
    for (int i = 0; i < (int)g_near_ring.count && i < MAX_RING_SLOTS; ++i) {
        if (g_near_ring.tids[i] == tid) return i;
    }
    return -1;
}

static void near_ring_remove_tid(int32_t tid) {
    int idx = near_ring_index_of(tid);
    if (idx < 0) return;
    for (int i = idx; i + 1 < (int)g_near_ring.count; ++i) {
        g_near_ring.tids[i] = g_near_ring.tids[i + 1];
    }
    g_near_ring.count--;
    g_near_ring.tids[g_near_ring.count] = 0;
    if (g_near_ring.count == 0u) {
        g_near_ring.anchor_inited = 0u;
    }
    near_ring_log_state();
}

static void snap_cluster_remove_tid(int32_t tid, uint64_t now_ms);

static void near_ring_upsert_tid(int32_t tid, int target_idx, vec3f head_pos, float head_yaw,
                                 uint64_t now_ms) {
    if (tid <= 0) return;
    snap_cluster_remove_tid(tid, now_ms);

    int existing = near_ring_index_of(tid);
    if (existing >= 0) {
        if (target_idx < 0) target_idx = 0;
        if (target_idx >= (int)g_near_ring.count) target_idx = (int)g_near_ring.count - 1;
        if (target_idx != existing) {
            for (int i = existing; i + 1 < (int)g_near_ring.count; ++i) {
                g_near_ring.tids[i] = g_near_ring.tids[i + 1];
            }
            for (int i = (int)g_near_ring.count - 1; i > target_idx; --i) {
                g_near_ring.tids[i] = g_near_ring.tids[i - 1];
            }
            g_near_ring.tids[target_idx] = tid;
            near_ring_log_state();
        }
        return;
    }

    if (g_near_ring.count == 0u || !g_near_ring.anchor_inited) {
        g_near_ring.anchor_pos = head_pos;
        g_near_ring.anchor_yaw = head_yaw;
        g_near_ring.anchor_inited = 1u;
        g_near_ring.last_follow_ms = now_ms;
    }

    if (g_near_ring.count < MAX_RING_SLOTS) {
        if (target_idx < 0) target_idx = 0;
        if (target_idx > (int)g_near_ring.count) target_idx = (int)g_near_ring.count;
        for (int i = (int)g_near_ring.count; i > target_idx; --i) {
            g_near_ring.tids[i] = g_near_ring.tids[i - 1];
        }
        g_near_ring.tids[target_idx] = tid;
        g_near_ring.count++;
    } else {
        if (target_idx < 0) target_idx = 0;
        if (target_idx >= MAX_RING_SLOTS) target_idx = MAX_RING_SLOTS - 1;
        g_near_ring.tids[target_idx] = tid;
    }
    near_ring_log_state();
}

static void refresh_snapping_cfg(uint64_t now_ms) {
    if (g_snap_cfg_loaded && now_ms > 0 && (now_ms - g_snap_cfg_poll_ms) < SNAP_CFG_POLL_MS) {
        return;
    }
    g_snap_cfg_poll_ms = now_ms ? now_ms : 1ULL;

    uint8_t ring_en = 1u;
    uint8_t snap_en = 1u;
    char buf[32];
    if (plt_property_get("debug.aurahacks.ring_en", buf) > 0 &&
        (buf[0] == '0' || buf[0] == 'f' || buf[0] == 'F')) {
        ring_en = 0u;
    }
    if (plt_property_get("debug.aurahacks.snap_en", buf) > 0 &&
        (buf[0] == '0' || buf[0] == 'f' || buf[0] == 'F')) {
        snap_en = 0u;
    }

    float r_cm = read_prop_float("debug.aurahacks.ring_dist_cm", 46.0f);
    if (!(r_cm >= 34.0f && r_cm <= 72.0f)) {
        r_cm = (r_cm > 72.0f) ? 72.0f : ((r_cm < 34.0f) ? 34.0f : 46.0f);
    }
    float r_m = r_cm * 0.01f;

    float gap_cm = read_prop_float("debug.aurahacks.snap_gap_cm", 3.0f);
    if (!(gap_cm >= 1.0f && gap_cm <= 8.0f)) {
        gap_cm = (gap_cm > 8.0f) ? 8.0f : ((gap_cm < 1.0f) ? 1.0f : 3.0f);
    }
    float gap_m = gap_cm * 0.01f;

    if (!g_snap_cfg_loaded) {
        g_ring_dist_m = r_m;
        g_ring_live_dist_m = r_m;
    } else if (fabsf_inline(r_m - g_ring_dist_m) > 0.005f) {
        g_ring_dist_m = r_m;
        g_ring_live_dist_m = r_m;
        g_near_ring.preview_until_ms = now_ms + 2800ULL;
    }

    g_ring_en = ring_en;
    g_snap_en = snap_en;
    g_snap_gap_m = gap_m;
    g_snap_cfg_loaded = 1u;

    if (!g_ring_en && g_near_ring.count > 0u) {
        g_near_ring.count = 0u;
        g_near_ring.anchor_inited = 0u;
        g_near_ring.tids[0] = g_near_ring.tids[1] = g_near_ring.tids[2] = 0;
        near_ring_log_state();
    }
}

static __attribute__((noinline)) void apply_near_ring_poses(uint64_t now_ms) {
    if (!g_ring_en || g_near_ring.count == 0u || !g_near_ring.anchor_inited) {
        return;
    }

    /* Prune closed or native-followed tasks before laying out active panels */
    int changed = 0;
    int out_n = 0;
    ReformFollowSlot *slots[MAX_RING_SLOTS];
    int32_t kept[MAX_RING_SLOTS];
    for (int i = 0; i < (int)g_near_ring.count && i < MAX_RING_SLOTS; ++i) {
        int32_t tid = g_near_ring.tids[i];
        ReformFollowSlot *s = find_live_reform_slot_by_tid(tid, now_ms);
        if (!s || !s->rh || is_slot_followed(s)) {
            changed = 1;
            continue;
        }
        kept[out_n] = tid;
        slots[out_n] = s;
        out_n++;
    }
    if (changed) {
        g_near_ring.count = (uint8_t)out_n;
        for (int i = 0; i < MAX_RING_SLOTS; ++i) {
            g_near_ring.tids[i] = (i < out_n) ? kept[i] : 0;
        }
        if (out_n == 0) {
            g_near_ring.anchor_inited = 0u;
        }
        near_ring_log_state();
    }
    if (out_n <= 0) {
        return;
    }

    float R = g_ring_live_dist_m;
    if (R < RING_MIN_DIST_M) R = RING_MIN_DIST_M;
    if (R > RING_MAX_DIST_M) R = RING_MAX_DIST_M;

    float W_eff[MAX_RING_SLOTS];
    float w_cap = R * 0.92f;
    float gap = g_snap_gap_m;
    float tot_w = gap * (float)(out_n - 1);
    for (int i = 0; i < out_n; ++i) {
        float w = 0.0f, h = 0.0f;
        lookup_task_world_dims(kept[i], &w, &h);
        if (w < 0.24f) w = 0.24f;
        if (w > w_cap) w = w_cap;
        W_eff[i] = w;
        tot_w += w;
    }

    float alpha[MAX_RING_SLOTS];
    float cursor = -0.5f * tot_w;
    float max_abs_a = 0.0f;
    for (int i = 0; i < out_n; ++i) {
        float x_arc = cursor + 0.5f * W_eff[i];
        cursor += W_eff[i] + gap;
        alpha[i] = x_arc / R;
        float aa = fabsf_inline(alpha[i]);
        if (aa > max_abs_a) max_abs_a = aa;
    }
    if (max_abs_a > RING_MAX_HALF_ARC_RAD) {
        float scale = RING_MAX_HALF_ARC_RAD / max_abs_a;
        for (int i = 0; i < out_n; ++i) alpha[i] *= scale;
    }

    float cy = plt_cosf(g_near_ring.anchor_yaw);
    float sy = plt_sinf(g_near_ring.anchor_yaw);
    vec3f fwd_h   = { sy, 0.0f, -cy };
    vec3f right_h = { cy, 0.0f,  sy };
    vec3f anchor  = g_near_ring.anchor_pos;

    for (int i = 0; i < out_n; ++i) {
        int mv = 0, rs = 0;
        query_slot_reform_activity(slots[i], &mv, &rs);
        if (mv || rs) continue;

        float ca = plt_cosf(alpha[i]);
        float sa = plt_sinf(alpha[i]);
        vec3f fwd_i = {
            fwd_h.x * ca + right_h.x * sa,
            0.0f,
            fwd_h.z * ca + right_h.z * sa
        };
        vec3f right_i = {
            right_h.x * ca - fwd_h.x * sa,
            0.0f,
            right_h.z * ca - fwd_h.z * sa
        };
        vec3f pos = {
            anchor.x + fwd_i.x * R,
            anchor.y + RING_Y_OFFSET_M,
            anchor.z + fwd_i.z * R
        };
        vec3f p_up = {
            fwd_i.x * NEAR_BRING_SIN_10DEG,
            NEAR_BRING_COS_10DEG,
            fwd_i.z * NEAR_BRING_SIN_10DEG
        };
        vec3f p_back = {
            -fwd_i.x * NEAR_BRING_COS_10DEG,
            NEAR_BRING_SIN_10DEG,
            -fwd_i.z * NEAR_BRING_COS_10DEG
        };
        (void)set_reform_handler_world_pose(slots[i]->rh, pos, right_i, p_up, p_back);
    }
}

static __attribute__((noinline)) void apply_snap_cluster(SnapCluster *cl, uint64_t now_ms, int32_t skip_tid) {
    if (!cl || !cl->valid || cl->count < 2u) return;

    /* Compact occupied columns to 0..num_cols-1 left-to-right */
    int8_t unique_cols[MAX_CLUSTER_WINS];
    int num_cols = 0;
    for (int i = 0; i < (int)cl->count; ++i) {
        int8_t c = cl->members[i].col;
        int seen = 0;
        for (int k = 0; k < num_cols; ++k) {
            if (unique_cols[k] == c) { seen = 1; break; }
        }
        if (!seen && num_cols < MAX_CLUSTER_WINS) {
            unique_cols[num_cols++] = c;
        }
    }
    for (int a = 0; a < num_cols; ++a) {
        for (int b = a + 1; b < num_cols; ++b) {
            if (unique_cols[b] < unique_cols[a]) {
                int8_t tmp = unique_cols[a];
                unique_cols[a] = unique_cols[b];
                unique_cols[b] = tmp;
            }
        }
    }
    for (int i = 0; i < (int)cl->count; ++i) {
        for (int k = 0; k < num_cols; ++k) {
            if (cl->members[i].col == unique_cols[k]) {
                cl->members[i].col = (int8_t)k;
                break;
            }
        }
    }

    float W[MAX_CLUSTER_WINS];
    float H[MAX_CLUSTER_WINS];
    float col_w[MAX_CLUSTER_WINS];
    for (int c = 0; c < num_cols; ++c) col_w[c] = 0.0f;
    for (int i = 0; i < (int)cl->count; ++i) {
        lookup_task_world_dims(cl->members[i].tid, &W[i], &H[i]);
        cl->members[i].last_w = W[i];
        cl->members[i].last_h = H[i];
        int c = cl->members[i].col;
        if (c >= 0 && c < num_cols && W[i] > col_w[c]) {
            col_w[c] = W[i];
        }
    }

    float gap = g_snap_gap_m;
    float tot_w = gap * (float)(num_cols - 1);
    for (int c = 0; c < num_cols; ++c) tot_w += col_w[c];

    float col_x[MAX_CLUSTER_WINS];
    float cursor = -0.5f * tot_w;
    for (int c = 0; c < num_cols; ++c) {
        col_x[c] = cursor + 0.5f * col_w[c];
        cursor += col_w[c] + gap;
    }

    float cy = plt_cosf(cl->anchor_yaw);
    float sy = plt_sinf(cl->anchor_yaw);
    vec3f fwd_h   = { sy, 0.0f, -cy };
    vec3f right_h = { cy, 0.0f,  sy };
    vec3f up_w    = { 0.0f, 1.0f, 0.0f };
    float R = cl->dist_m;
    if (R < 0.85f) R = 0.85f;
    if (R > 3.20f) R = 3.20f;
    float r_eff = R / 0.85f;

    for (int i = 0; i < (int)cl->count; ++i) {
        int32_t tid = cl->members[i].tid;
        if (tid == skip_tid) continue;
        ReformFollowSlot *s = find_live_reform_slot_by_tid(tid, now_ms);
        if (!s || !s->rh || is_slot_followed(s)) continue;
        int mv = 0, rs = 0;
        query_slot_reform_activity(s, &mv, &rs);
        if (mv || rs) continue;

        int c = cl->members[i].col;
        float x_arc = col_x[c];

        /* Vertical stacking within column (supports 1 or 2 stacked windows flush) */
        int peer = -1;
        for (int j = 0; j < (int)cl->count; ++j) {
            if (j != i && cl->members[j].col == c) {
                peer = j;
                break;
            }
        }
        float y_off = 0.0f;
        if (peer >= 0) {
            float h_tot = H[i] + gap + H[peer];
            int is_upper = (cl->members[i].row > cl->members[peer].row) ||
                           (cl->members[i].row == cl->members[peer].row && i > peer);
            y_off = is_upper ? (+0.5f * h_tot - 0.5f * H[i]) : (-0.5f * h_tot + 0.5f * H[i]);
        }

        float alpha = x_arc / r_eff;
        if (alpha > 1.25f) alpha = 1.25f;
        if (alpha < -1.25f) alpha = -1.25f;
        float ca = plt_cosf(alpha);
        float sa = plt_sinf(alpha);
        float lateral = r_eff * sa;
        float forward = R - r_eff * (1.0f - ca);

        vec3f pos = {
            cl->anchor_head_pos.x + fwd_h.x * forward + right_h.x * lateral,
            cl->base_y + y_off,
            cl->anchor_head_pos.z + fwd_h.z * forward + right_h.z * lateral
        };
        vec3f p_right = {
            right_h.x * ca - fwd_h.x * sa,
            0.0f,
            right_h.z * ca - fwd_h.z * sa
        };
        vec3f p_back = {
            -(fwd_h.x * ca + right_h.x * sa),
            0.0f,
            -(fwd_h.z * ca + right_h.z * sa)
        };
        (void)set_reform_handler_world_pose(s->rh, pos, p_right, up_w, p_back);
    }
}

static SnapCluster *find_snap_cluster_of(int32_t tid, int *out_member_idx) {
    if (tid <= 0) return 0;
    for (int ci = 0; ci < MAX_SNAP_CLUSTERS; ++ci) {
        SnapCluster *cl = &g_snap_clusters[ci];
        if (!cl->valid) continue;
        for (int i = 0; i < (int)cl->count; ++i) {
            if (cl->members[i].tid == tid) {
                if (out_member_idx) *out_member_idx = i;
                return cl;
            }
        }
    }
    return 0;
}

static void snap_cluster_remove_tid(int32_t tid, uint64_t now_ms) {
    int midx = -1;
    SnapCluster *cl = find_snap_cluster_of(tid, &midx);
    if (!cl || midx < 0) return;
    for (int i = midx; i + 1 < (int)cl->count; ++i) {
        cl->members[i] = cl->members[i + 1];
    }
    cl->count--;
    if (cl->count < 2u) {
        cl->valid = 0u;
        cl->count = 0u;
    } else {
        apply_snap_cluster(cl, now_ms, -1);
    }
}

static __attribute__((noinline)) void commit_far_snap(int32_t drag_tid, int32_t target_tid, uint8_t side,
                            vec3f head_pos, uint64_t now_ms) {
    if (drag_tid <= 0 || target_tid <= 0 || drag_tid == target_tid) return;
    near_ring_remove_tid(drag_tid);
    snap_cluster_remove_tid(drag_tid, now_ms);

    int t_idx = -1;
    SnapCluster *cl = find_snap_cluster_of(target_tid, &t_idx);
    if (cl && cl->count >= MAX_CLUSTER_WINS) {
        return;
    }
    if (!cl) {
        for (int ci = 0; ci < MAX_SNAP_CLUSTERS; ++ci) {
            if (!g_snap_clusters[ci].valid) {
                cl = &g_snap_clusters[ci];
                break;
            }
        }
        if (!cl) cl = &g_snap_clusters[0];

        ReformFollowSlot *ts = find_live_reform_slot_by_tid(target_tid, now_ms);
        if (!ts || !ts->rh) return;
        NodeHandle t_nh = *(const NodeHandle *)ts->rh;
        vec3f t_pos = plt_node_get_world_pos(&t_nh);
        float dx = t_pos.x - head_pos.x;
        float dz = t_pos.z - head_pos.z;
        float dist = sqrtf_inline(dx * dx + dz * dz);
        if (dist < 0.90f) dist = 0.90f;
        if (dist > 3.00f) dist = 3.00f;

        cl->valid = 1u;
        cl->count = 1u;
        cl->anchor_head_pos = head_pos;
        cl->anchor_yaw = plt_atan2f(dx, -dz);
        cl->dist_m = dist;
        cl->base_y = t_pos.y;
        cl->members[0].tid = target_tid;
        cl->members[0].col = 0;
        cl->members[0].row = 0;
        lookup_task_world_dims(target_tid, &cl->members[0].last_w, &cl->members[0].last_h);
        t_idx = 0;
    }

    int8_t t_col = cl->members[t_idx].col;
    int8_t t_row = cl->members[t_idx].row;
    int8_t new_col = t_col;
    int8_t new_row = t_row;

    if (side == SNAP_SIDE_LEFT) {
        for (int i = 0; i < (int)cl->count; ++i) {
            if (cl->members[i].col >= t_col) cl->members[i].col++;
        }
        new_col = t_col;
        new_row = 0;
    } else if (side == SNAP_SIDE_RIGHT) {
        for (int i = 0; i < (int)cl->count; ++i) {
            if (cl->members[i].col > t_col) cl->members[i].col++;
        }
        new_col = (int8_t)(t_col + 1);
        new_row = 0;
    } else if (side == SNAP_SIDE_TOP) {
        new_col = t_col;
        new_row = (int8_t)(t_row + 1);
    } else if (side == SNAP_SIDE_BOTTOM) {
        new_col = t_col;
        new_row = (int8_t)(t_row - 1);
    }

    int n = (int)cl->count;
    cl->members[n].tid = drag_tid;
    cl->members[n].col = new_col;
    cl->members[n].row = new_row;
    lookup_task_world_dims(drag_tid, &cl->members[n].last_w, &cl->members[n].last_h);
    cl->count++;

    apply_snap_cluster(cl, now_ms, -1);
    plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                  "far_snap: tid=%d -> target=%d side=%u cluster_n=%u R=%.2fm",
                  drag_tid, target_tid, (unsigned)side, (unsigned)cl->count, (double)cl->dist_m);
}

static __attribute__((noinline)) void evaluate_drag_snapping(ReformFollowSlot *slot, const NodeHandle *rh_nh,
                                   int is_moving, int just_released, uint64_t now_ms) {
    if (!slot || slot->task_id <= 0 || is_slot_followed(slot)) {
        return;
    }
    if (!is_moving && !just_released) {
        return;
    }

    vec3f head_pos = {0.0f, 0.0f, 0.0f};
    float head_yaw = 0.0f;
    if (!get_head_world_pose_yaw(rh_nh, &head_pos, &head_yaw)) {
        return;
    }

    int32_t tid = slot->task_id;
    vec3f win_pos = plt_node_get_world_pos(rh_nh);
    float d_dx = win_pos.x - head_pos.x;
    float d_dz = win_pos.z - head_pos.z;
    float d_xz = sqrtf_inline(d_dx * d_dx + d_dz * d_dz);
    float win_yaw = plt_atan2f(d_dx, -d_dz);

    int in_ring = (near_ring_index_of(tid) >= 0);
    float enter_d = ring_enter_dist_m();
    float exit_d = ring_exit_dist_m();
    float lock_d = in_ring ? exit_d : enter_d;

    /* 1. Near Arm's-Reach 3-Panel Carry-Along Snapping Ring */
    if (g_ring_en) {
        float ref_yaw = (g_near_ring.count > 0u && g_near_ring.anchor_inited)
                        ? g_near_ring.anchor_yaw : head_yaw;
        float rel_yaw = wrap_angle_rad(win_yaw - ref_yaw);
        uint8_t vslot = (rel_yaw < -0.22f) ? 0u : ((rel_yaw > 0.22f) ? 2u : 1u);

        if (is_moving) {
            if (d_xz <= lock_d) {
                /* Optional wrist-twist live ring radius adjustment while dragging on ring */
                if (in_ring && g_pill_drag.dragging && g_pill_drag.owner_tid == tid &&
                    fabsf_inline(g_pill_drag.depth_off - g_pdrag_base_depth_off) > 0.03f &&
                    d_xz >= RING_MIN_DIST_M && d_xz <= RING_MAX_DIST_M) {
                    g_ring_live_dist_m = d_xz;
                }
                g_snap_preview.mode = SNAP_PREVIEW_RING_LOCK;
                g_snap_preview.side = vslot;
                g_snap_preview.drag_tid = tid;
                g_snap_preview.target_tid = 0;
                g_snap_preview.updated_ms = now_ms;
                return;
            }
            if (d_xz <= enter_d + 0.16f) {
                g_snap_preview.mode = SNAP_PREVIEW_RING_HINT;
                g_snap_preview.side = vslot;
                g_snap_preview.drag_tid = tid;
                g_snap_preview.target_tid = 0;
                g_snap_preview.updated_ms = now_ms;
                return;
            }
        } else if (just_released) {
            if (d_xz <= lock_d) {
                int ins_idx = 0;
                if (in_ring) {
                    ins_idx = (g_near_ring.count <= 1u) ? 0
                            : ((g_near_ring.count == 2u) ? ((rel_yaw < 0.0f) ? 0 : 1) : (int)vslot);
                } else if (g_near_ring.count == 0u) {
                    ins_idx = 0;
                } else if (g_near_ring.count == 1u) {
                    ins_idx = (rel_yaw < 0.0f) ? 0 : 1;
                } else if (g_near_ring.count == 2u) {
                    ins_idx = (rel_yaw < -0.20f) ? 0 : ((rel_yaw > 0.20f) ? 2 : 1);
                } else {
                    ins_idx = (int)vslot;
                }
                near_ring_upsert_tid(tid, ins_idx, head_pos, head_yaw, now_ms);
                g_near_ring.preview_until_ms = now_ms + 900ULL;
                g_snap_preview.mode = SNAP_PREVIEW_NONE;
                apply_near_ring_poses(now_ms);
                return;
            }
            if (in_ring) {
                near_ring_remove_tid(tid);
                apply_near_ring_poses(now_ms);
            }
        }
    }

    /* 2. Far-Wall Direct Edge-to-Edge Spatial Snapping */
    if (!g_snap_en) {
        if (just_released) g_snap_preview.mode = SNAP_PREVIEW_NONE;
        return;
    }

    float w_d = 0.0f, h_d = 0.0f;
    lookup_task_world_dims(tid, &w_d, &h_d);
    float gap = g_snap_gap_m;

    int32_t best_tid = 0;
    uint8_t best_side = SNAP_SIDE_NONE;
    float best_err = 0.26f;
    vec3f best_gpos = {0.0f, 0.0f, 0.0f};
    vec3f best_gright = {1.0f, 0.0f, 0.0f};
    vec3f best_gup = {0.0f, 1.0f, 0.0f};
    vec3f best_s0 = {0.0f, 0.0f, 0.0f};
    vec3f best_s1 = {0.0f, 0.0f, 0.0f};

    for (int i = 0; i < MAX_REFORM_SLOTS; ++i) {
        ReformFollowSlot *ts = &g_reform_slots[i];
        if (!ts->valid || !ts->rh || ts->task_id <= 0 || ts->task_id == tid) continue;
        if (now_ms > 0 && ts->last_seen_ms > 0 && (now_ms - ts->last_seen_ms) > 1500ULL) continue;
        if (near_ring_index_of(ts->task_id) >= 0 || is_slot_followed(ts)) continue;

        NodeHandle t_nh = *(const NodeHandle *)ts->rh;
        if (!t_nh.node_impl || !plt_node_is_valid(&t_nh)) continue;

        vec3f t_pos = plt_node_get_world_pos(&t_nh);
        vec3f to_head = { head_pos.x - t_pos.x, 0.0f, head_pos.z - t_pos.z };
        float th2 = to_head.x * to_head.x + to_head.z * to_head.z;
        if (th2 < 0.25f) continue; /* skip targets within 0.5m of head */
        float inv_th = 1.0f / sqrtf_inline(th2);
        vec3f t_back  = { to_head.x * inv_th, 0.0f, to_head.z * inv_th };
        vec3f t_right = { t_back.z, 0.0f, -t_back.x };
        vec3f t_up    = { 0.0f, 1.0f, 0.0f };

        vec3f rel = { win_pos.x - t_pos.x, win_pos.y - t_pos.y, win_pos.z - t_pos.z };
        float dz = vec3_dot(rel, t_back);
        if (fabsf_inline(dz) > 0.50f) continue;
        float dx = vec3_dot(rel, t_right);
        float dy = rel.y;

        float w_t = 0.0f, h_t = 0.0f;
        lookup_task_world_dims(ts->task_id, &w_t, &h_t);

        float tx_list[4] = {
            -(0.5f * w_t + gap + 0.5f * w_d),
            +(0.5f * w_t + gap + 0.5f * w_d),
            0.0f,
            0.0f
        };
        float ty_list[4] = {
            0.0f,
            0.0f,
            +(0.5f * h_t + gap + 0.5f * h_d),
            -(0.5f * h_t + gap + 0.5f * h_d)
        };
        uint8_t s_list[4] = { SNAP_SIDE_LEFT, SNAP_SIDE_RIGHT, SNAP_SIDE_TOP, SNAP_SIDE_BOTTOM };

        for (int k = 0; k < 4; ++k) {
            float ex = dx - tx_list[k];
            float ey = dy - ty_list[k];
            float err = sqrtf_inline(ex * ex + ey * ey);
            if (err < best_err) {
                best_err = err;
                best_tid = ts->task_id;
                best_side = s_list[k];
                best_gright = t_right;
                best_gup = t_up;
                best_gpos.x = t_pos.x + t_right.x * tx_list[k];
                best_gpos.y = t_pos.y + ty_list[k];
                best_gpos.z = t_pos.z + t_right.z * tx_list[k];
                if (k == 0 || k == 1) {
                    float sx_edge = (k == 0) ? -(0.5f * w_t + 0.5f * gap) : +(0.5f * w_t + 0.5f * gap);
                    float hh = 0.5f * ((h_t < h_d) ? h_t : h_d);
                    best_s0.x = t_pos.x + t_right.x * sx_edge; best_s0.y = t_pos.y - hh; best_s0.z = t_pos.z + t_right.z * sx_edge;
                    best_s1.x = t_pos.x + t_right.x * sx_edge; best_s1.y = t_pos.y + hh; best_s1.z = t_pos.z + t_right.z * sx_edge;
                } else {
                    float sy_edge = (k == 2) ? +(0.5f * h_t + 0.5f * gap) : -(0.5f * h_t + 0.5f * gap);
                    float hw = 0.5f * ((w_t < w_d) ? w_t : w_d);
                    best_s0.x = t_pos.x - t_right.x * hw; best_s0.y = t_pos.y + sy_edge; best_s0.z = t_pos.z - t_right.z * hw;
                    best_s1.x = t_pos.x + t_right.x * hw; best_s1.y = t_pos.y + sy_edge; best_s1.z = t_pos.z + t_right.z * hw;
                }
            }
        }
    }

    if (is_moving) {
        if (best_tid > 0 && best_side != SNAP_SIDE_NONE) {
            g_snap_preview.mode = SNAP_PREVIEW_FAR;
            g_snap_preview.side = best_side;
            g_snap_preview.drag_tid = tid;
            g_snap_preview.target_tid = best_tid;
            g_snap_preview.updated_ms = now_ms;
            g_snap_preview.ghost_pos = best_gpos;
            g_snap_preview.ghost_right = best_gright;
            g_snap_preview.ghost_up = best_gup;
            g_snap_preview.ghost_w = w_d;
            g_snap_preview.ghost_h = h_d;
            g_snap_preview.seam_p0 = best_s0;
            g_snap_preview.seam_p1 = best_s1;
        } else if (g_snap_preview.drag_tid == tid) {
            g_snap_preview.mode = SNAP_PREVIEW_NONE;
        }
    } else if (just_released) {
        g_snap_preview.mode = SNAP_PREVIEW_NONE;
        if (best_tid > 0 && best_side != SNAP_SIDE_NONE) {
            commit_far_snap(tid, best_tid, best_side, head_pos, now_ms);
        } else if (find_snap_cluster_of(tid, 0) != 0) {
            snap_cluster_remove_tid(tid, now_ms);
            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF", "far_snap: tid=%d detached", tid);
        }
    }
}

static void poll_and_execute_ring_cmd(uint64_t now_ms, const NodeHandle *any_nh) {
    if (g_ring_cmd_poll_ms != 0ULL && now_ms > 0 && (now_ms - g_ring_cmd_poll_ms) < 100ULL) {
        return;
    }
    g_ring_cmd_poll_ms = now_ms ? now_ms : 1ULL;

    char buf[96];
    int len = plt_property_get("debug.aurahacks.ring_cmd", buf);
    if (len <= 0 || buf[0] == '\0') return;

    int p = 0;
    int32_t seq_i = 0;
    if (!parse_signed_int_token(buf, &p, &seq_i) || seq_i <= 0 || buf[p] != ':') {
        return;
    }
    uint32_t seq = (uint32_t)seq_i;
    if (seq == g_last_ring_cmd_seq) return;
    g_last_ring_cmd_seq = seq;
    ++p;

    vec3f hp = {0.0f, 0.0f, 0.0f};
    float hy = 0.0f;
    int have_head = get_head_world_pose_yaw(any_nh, &hp, &hy);

    if (buf[p] == 'S' && buf[p + 1] == 'H') {
        /* <seq>:SHOW — display 3D Soft Mint 3-slot Carry-Along Ring guide for 4.5s */
        if (have_head && g_near_ring.count == 0u) {
            g_near_ring.anchor_pos = hp;
            g_near_ring.anchor_yaw = hy;
            g_near_ring.anchor_inited = 1u;
        }
        g_near_ring.preview_until_ms = now_ms + 4500ULL;
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "ring_cmd seq=%u SHOW R=%.2fm count=%u",
                      seq, (double)g_ring_live_dist_m, (unsigned)g_near_ring.count);
        return;
    }
    if (buf[p] == 'C' && buf[p + 1] == 'L') {
        /* <seq>:CLEAR — release all windows from Carry-Along Ring */
        g_near_ring.count = 0u;
        g_near_ring.anchor_inited = 0u;
        g_near_ring.tids[0] = g_near_ring.tids[1] = g_near_ring.tids[2] = 0;
        near_ring_log_state();
        return;
    }
    if (buf[p] == 'R' && buf[p + 1] == 'E' && buf[p + 2] == 'C') {
        /* <seq>:RECENTER — recenter Carry-Along Ring straight ahead */
        if (have_head) {
            g_near_ring.anchor_pos = hp;
            g_near_ring.anchor_yaw = hy;
            g_near_ring.anchor_inited = 1u;
            g_near_ring.preview_until_ms = now_ms + 1800ULL;
            apply_near_ring_poses(now_ms);
        }
        return;
    }
    if (buf[p] == 'A' && buf[p + 1] == 'D' && buf[p + 2] == 'D' && buf[p + 3] == ':') {
        /* <seq>:ADD:<tid> */
        p += 4;
        int32_t tid = 0;
        if (parse_signed_int_token(buf, &p, &tid) && tid > 0 && have_head) {
            near_ring_upsert_tid(tid, (int)g_near_ring.count, hp, hy, now_ms);
            g_near_ring.preview_until_ms = now_ms + 2200ULL;
            apply_near_ring_poses(now_ms);
        }
        return;
    }
    if (buf[p] == 'R' && buf[p + 1] == 'E' && buf[p + 2] == 'M' && buf[p + 3] == ':') {
        /* <seq>:REM:<tid> */
        p += 4;
        int32_t tid = 0;
        if (parse_signed_int_token(buf, &p, &tid) && tid > 0) {
            near_ring_remove_tid(tid);
            apply_near_ring_poses(now_ms);
        }
        return;
    }
}

static __attribute__((noinline)) void draw_arc_polyline(void *ds_buf, vec3f anchor, vec3f fwd_h, vec3f right_h,
                              float R, float y_val, float a0, float a1, int segs,
                              const uint8_t rgba[4]) {
    if (segs < 2) segs = 2;
    float da = (a1 - a0) / (float)segs;
    float c0 = plt_cosf(a0);
    float s0 = plt_sinf(a0);
    vec3f prev = {
        anchor.x + (fwd_h.x * c0 + right_h.x * s0) * R,
        y_val,
        anchor.z + (fwd_h.z * c0 + right_h.z * s0) * R
    };
    for (int k = 1; k <= segs; ++k) {
        float a = a0 + da * (float)k;
        float ca = plt_cosf(a);
        float sa = plt_sinf(a);
        vec3f cur = {
            anchor.x + (fwd_h.x * ca + right_h.x * sa) * R,
            y_val,
            anchor.z + (fwd_h.z * ca + right_h.z * sa) * R
        };
        plt_drawspace_line(ds_buf, &prev, &cur, rgba);
        prev = cur;
    }
}

static __attribute__((noinline)) void draw_snapping_guides_3d(vec3f head_pos, float head_yaw, uint64_t now_ms) {
    int preview_fresh = (g_snap_preview.mode != SNAP_PREVIEW_NONE &&
                         now_ms >= g_snap_preview.updated_ms &&
                         (now_ms - g_snap_preview.updated_ms) < 120ULL);
    int show_ring_full = g_ring_en && (
        (preview_fresh && (g_snap_preview.mode == SNAP_PREVIEW_RING_LOCK ||
                           g_snap_preview.mode == SNAP_PREVIEW_RING_HINT)) ||
        (now_ms < g_near_ring.preview_until_ms)
    );
    int show_ring_ambient = g_ring_en && !show_ring_full && g_near_ring.count > 0u && g_near_ring.anchor_inited;
    int show_far_ghost = g_snap_en && preview_fresh && (g_snap_preview.mode == SNAP_PREVIEW_FAR);

    if (!show_ring_full && !show_ring_ambient && !show_far_ghost) {
        return;
    }

    uint64_t ds_buf[16];
    for (int i = 0; i < 16; ++i) ds_buf[i] = 0ULL;
    plt_drawspace_ctor(ds_buf, 0ULL, 1u, 0u);

    if (show_ring_full || show_ring_ambient) {
        vec3f anchor = (g_near_ring.anchor_inited && (g_near_ring.count > 0u || now_ms < g_near_ring.preview_until_ms))
                       ? g_near_ring.anchor_pos : head_pos;
        float ryaw = (g_near_ring.anchor_inited && (g_near_ring.count > 0u || now_ms < g_near_ring.preview_until_ms))
                     ? g_near_ring.anchor_yaw : head_yaw;
        float cy = plt_cosf(ryaw);
        float sy = plt_sinf(ryaw);
        vec3f fwd_h   = { sy, 0.0f, -cy };
        vec3f right_h = { cy, 0.0f,  sy };
        float R = g_ring_live_dist_m;
        float y_mid = anchor.y + RING_Y_OFFSET_M;

        if (show_ring_full) {
            int is_hint = (preview_fresh && g_snap_preview.mode == SNAP_PREVIEW_RING_HINT &&
                           !(now_ms < g_near_ring.preview_until_ms));
            uint8_t rail_c[4] = { 129, 201, 149, is_hint ? 110 : 230 }; /* Soft Mint #81C995 */
            float y_top = y_mid + 0.135f;
            float y_bot = y_mid - 0.135f;
            draw_arc_polyline(ds_buf, anchor, fwd_h, right_h, R, y_top, -1.08f, +1.08f, 24, rail_c);
            draw_arc_polyline(ds_buf, anchor, fwd_h, right_h, R, y_bot, -1.08f, +1.08f, 24, rail_c);

            /* 4 vertical slot dividers demarcating Left / Center / Right slots */
            float ticks[4] = { -1.08f, -0.36f, +0.36f, +1.08f };
            for (int k = 0; k < 4; ++k) {
                float ca = plt_cosf(ticks[k]);
                float sa = plt_sinf(ticks[k]);
                vec3f p0 = { anchor.x + (fwd_h.x * ca + right_h.x * sa) * R, y_bot,
                             anchor.z + (fwd_h.z * ca + right_h.z * sa) * R };
                vec3f p1 = { p0.x, y_top, p0.z };
                plt_drawspace_line(ds_buf, &p0, &p1, rail_c);
            }

            /* Bright glowing double highlight on locked target slot */
            if (preview_fresh && g_snap_preview.mode == SNAP_PREVIEW_RING_LOCK) {
                int s = (int)g_snap_preview.side;
                if (s < 0) s = 0;
                if (s > 2) s = 2;
                float a0 = ticks[s] + 0.03f;
                float a1 = ticks[s + 1] - 0.03f;
                uint8_t hi_c[4] = { 184, 248, 202, 255 };
                draw_arc_polyline(ds_buf, anchor, fwd_h, right_h, R - 0.004f, y_top - 0.008f, a0, a1, 10, hi_c);
                draw_arc_polyline(ds_buf, anchor, fwd_h, right_h, R - 0.004f, y_bot + 0.008f, a0, a1, 10, hi_c);
                float edges[2] = { a0, a1 };
                for (int e = 0; e < 2; ++e) {
                    float ca = plt_cosf(edges[e]);
                    float sa = plt_sinf(edges[e]);
                    vec3f p0 = { anchor.x + (fwd_h.x * ca + right_h.x * sa) * (R - 0.004f), y_bot + 0.008f,
                                 anchor.z + (fwd_h.z * ca + right_h.z * sa) * (R - 0.004f) };
                    vec3f p1 = { p0.x, y_top - 0.008f, p0.z };
                    plt_drawspace_line(ds_buf, &p0, &p1, hi_c);
                }
            }
        } else {
            /* Subtle ambient carry-along indicator rail beneath docked panels */
            float span = (g_near_ring.count == 1u) ? 0.34f : ((g_near_ring.count == 2u) ? 0.68f : 1.02f);
            uint8_t amb_c[4] = { 129, 201, 149, 130 };
            draw_arc_polyline(ds_buf, anchor, fwd_h, right_h, R, y_mid - 0.21f, -span, +span, 14, amb_c);
        }
    }

    if (show_far_ghost) {
        /* XR Sky Blue (#A8C7FA) 3D rectangular ghost frame + bright magnetic snap seam */
        uint8_t sky_c[4]  = { 168, 199, 250, 235 };
        uint8_t seam_c[4] = { 222, 236, 255, 255 };
        vec3f c = g_snap_preview.ghost_pos;
        vec3f rx = { g_snap_preview.ghost_right.x * (0.5f * g_snap_preview.ghost_w),
                     0.0f,
                     g_snap_preview.ghost_right.z * (0.5f * g_snap_preview.ghost_w) };
        float hy_h = 0.5f * g_snap_preview.ghost_h;
        vec3f tl = { c.x - rx.x, c.y + hy_h, c.z - rx.z };
        vec3f tr = { c.x + rx.x, c.y + hy_h, c.z + rx.z };
        vec3f br = { c.x + rx.x, c.y - hy_h, c.z + rx.z };
        vec3f bl = { c.x - rx.x, c.y - hy_h, c.z - rx.z };
        plt_drawspace_line(ds_buf, &tl, &tr, sky_c);
        plt_drawspace_line(ds_buf, &tr, &br, sky_c);
        plt_drawspace_line(ds_buf, &br, &bl, sky_c);
        plt_drawspace_line(ds_buf, &bl, &tl, sky_c);
        plt_drawspace_line(ds_buf, &g_snap_preview.seam_p0, &g_snap_preview.seam_p1, seam_c);
    }

    plt_drawspace_dtor(ds_buf);
}

static void step_snapping_frame_once(void *rh, const NodeHandle *rh_nh, uint64_t now_ms) {
    if (g_frame_leader_rh != 0 && g_frame_leader_rh != rh &&
        now_ms >= g_frame_tick_ms && (now_ms - g_frame_tick_ms) < 25ULL) {
        return;
    }
    g_frame_leader_rh = rh;
    uint64_t prev_ms = g_frame_tick_ms;
    g_frame_tick_ms = now_ms;

    float dt_s = (prev_ms > 0ULL && now_ms > prev_ms) ? ((float)(now_ms - prev_ms) * 0.001f) : 0.011f;
    if (dt_s < 0.004f) dt_s = 0.004f;
    if (dt_s > 0.050f) dt_s = 0.050f;

    vec3f head_pos = {0.0f, 0.0f, 0.0f};
    float head_yaw = 0.0f;
    if (!get_head_world_pose_yaw(rh_nh, &head_pos, &head_yaw)) {
        return;
    }

    /* 1. Body-Anchored Smooth Follow for Near 3-Panel Carry-Along Ring */
    if (g_ring_en && g_near_ring.count > 0u) {
        if (!g_near_ring.anchor_inited) {
            g_near_ring.anchor_pos = head_pos;
            g_near_ring.anchor_yaw = head_yaw;
            g_near_ring.anchor_inited = 1u;
        } else {
            vec3f dp = {
                head_pos.x - g_near_ring.anchor_pos.x,
                head_pos.y - g_near_ring.anchor_pos.y,
                head_pos.z - g_near_ring.anchor_pos.z
            };
            float dist_xz = sqrtf_inline(dp.x * dp.x + dp.z * dp.z);
            if (dist_xz > 0.03f || fabsf_inline(dp.y) > 0.04f) {
                float k_pos = dt_s * 5.5f;
                if (k_pos > 0.25f) k_pos = 0.25f;
                g_near_ring.anchor_pos.x += dp.x * k_pos;
                g_near_ring.anchor_pos.y += dp.y * k_pos;
                g_near_ring.anchor_pos.z += dp.z * k_pos;
            }
            float dyaw = wrap_angle_rad(head_yaw - g_near_ring.anchor_yaw);
            float excess = 0.0f;
            if (dyaw > RING_YAW_DEADZONE_RAD)       excess = dyaw - RING_YAW_DEADZONE_RAD;
            else if (dyaw < -RING_YAW_DEADZONE_RAD) excess = dyaw + RING_YAW_DEADZONE_RAD;
            if (excess != 0.0f) {
                float k_yaw = dt_s * 4.5f;
                if (k_yaw > 0.22f) k_yaw = 0.22f;
                g_near_ring.anchor_yaw = wrap_angle_rad(g_near_ring.anchor_yaw + excess * k_yaw);
            }
        }
        apply_near_ring_poses(now_ms);
    }

    /* 2. Far-Wall Cluster Live Auto-Reflow on Individual Window Resize (every 60ms) */
    if (g_snap_en && (g_cluster_reflow_ms == 0ULL || (now_ms - g_cluster_reflow_ms) >= 60ULL)) {
        g_cluster_reflow_ms = now_ms ? now_ms : 1ULL;
        for (int ci = 0; ci < MAX_SNAP_CLUSTERS; ++ci) {
            SnapCluster *cl = &g_snap_clusters[ci];
            if (!cl->valid) continue;

            int need_reflow = 0;
            int out_n = 0;
            for (int i = 0; i < (int)cl->count; ++i) {
                int32_t tid = cl->members[i].tid;
                ReformFollowSlot *s = find_live_reform_slot_by_tid(tid, now_ms);
                if (!s || !s->rh || near_ring_index_of(tid) >= 0 || is_slot_followed(s)) {
                    need_reflow = 1;
                    continue;
                }
                float w = 0.0f, h = 0.0f;
                lookup_task_world_dims(tid, &w, &h);
                if (fabsf_inline(w - cl->members[i].last_w) > 0.015f ||
                    fabsf_inline(h - cl->members[i].last_h) > 0.015f) {
                    need_reflow = 1;
                }
                if (out_n != i) cl->members[out_n] = cl->members[i];
                out_n++;
            }
            cl->count = (uint8_t)out_n;
            if (cl->count < 2u) {
                cl->valid = 0u;
                cl->count = 0u;
            } else if (need_reflow) {
                apply_snap_cluster(cl, now_ms, -1);
            }
        }
    }

    /* 3. Render Native 3D Vulkan Snapping Guides (Soft Mint Ring / XR Sky Blue Ghost) */
    draw_snapping_guides_3d(head_pos, head_yaw, now_ms);
}

/* HOOK 19: ReformHandler::Update(const imp::FrameTime&)
 * Replaces unique `bl ReformHandler::MaybeUpdatePositionFromWallPinning@plt`
 * at the very top of ReformHandler::Update (before FollowMode::MaybeComputeNewState runs).
 * Drives live Follow Mode (100% hands-off for native Android XR Follow Mode!),
 * Near Arm's-Reach 3-Panel Carry-Along Snapping Ring, Far-Wall Direct Spatial Snapping,
 * Top Pill Direct Drag & legacy tile_cmd! */
__attribute__((section(".text.entry_reform_update"), used))
void aurahacks_reform_update_hook(void *rh, const void *frame_time) {
    plt_reform_wall_pinning(rh, frame_time);
    if (!rh || g_in_follow_apply) {
        return;
    }

    NodeHandle rh_nh = *(const NodeHandle *)rh;
    if (!rh_nh.node_impl || !plt_node_is_valid(&rh_nh)) {
        return;
    }
    cache_base_view_from_node(&rh_nh);

    uint64_t now_ms = now_monotonic_ms();
    refresh_follow_rules(now_ms);
    refresh_near_poke_cfg(now_ms);
    refresh_snapping_cfg(now_ms);

    if (!g_follow_logged) {
        g_follow_logged = 1u;
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "follow_mode+snapping v4.0 active (rules=%d ring=%u R=%.2fm snap=%u)",
                      g_follow_rule_count, (unsigned)g_ring_en,
                      (double)g_ring_live_dist_m, (unsigned)g_snap_en);
    }

    uint32_t eid = (uint32_t)rh_nh.entity;
    ReformFollowSlot *slot = find_or_alloc_reform_slot(rh, eid, now_ms);
    if (slot) {
        if (slot->task_id <= 0) {
            slot->task_id = resolve_task_id(&rh_nh);
        }
        /* Fix native Follow Mode regression: ONLY touch FollowMode when AuraHacks owns it! */
        if (slot->has_opts && slot->task_id > 0) {
            uint8_t desired = lookup_desired_follow(slot->task_id);
            if (desired > 0u) {
                int needs_attach = (*(void *const *)((const uint8_t *)rh + 0x90) == 0);
                if (desired != slot->applied_follow || needs_attach) {
                    apply_follow_to_slot(slot, desired);
                }
                slot->aurahacks_owned_follow = 1u;
            } else if (slot->aurahacks_owned_follow) {
                apply_follow_to_slot(slot, 0u);
                slot->aurahacks_owned_follow = 0u;
            }
        }

        step_pill_direct_drag(rh, &rh_nh, slot->task_id, now_ms);

        int is_moving = 0, is_resizing = 0;
        query_slot_reform_activity(slot, &is_moving, &is_resizing);
        int just_released_move = (slot->was_moving != 0u && !is_moving);
        int just_ended_resize  = (slot->was_resizing != 0u && !is_resizing);
        slot->was_moving = (uint8_t)(is_moving ? 1u : 0u);
        slot->was_resizing = (uint8_t)(is_resizing ? 1u : 0u);

        evaluate_drag_snapping(slot, &rh_nh, is_moving, just_released_move, now_ms);

        if (just_ended_resize && slot->task_id > 0) {
            SnapCluster *cl = find_snap_cluster_of(slot->task_id, 0);
            if (cl) {
                apply_snap_cluster(cl, now_ms, -1);
            } else if (near_ring_index_of(slot->task_id) >= 0) {
                apply_near_ring_poses(now_ms);
            }
        }
    }

    poll_and_execute_ring_cmd(now_ms, &rh_nh);
    poll_and_execute_tile_cmd(now_ms, &rh_nh);
    step_snapping_frame_once(rh, &rh_nh, now_ms);
}

/* HOOK 20: FreeformPositioning::ComputeUpdatedMoveState
 * Replaces unique `bl FreeformPositioning::ComputeRayDepthTranslationMetersInScene@plt`.
 * Exact AAPCS64 ABI: x0 = FreeformPositioning* this, x1..x4 = const refs, returns float in s0.
 * Lowers min_distance_ (+0x80) and saddle_curve.min_dist (+0x40) to near_min_dist while
 * never raising smaller limits (e.g. VKB 0.18m). */
__attribute__((section(".text.entry_freeform_min_dist"), used))
float aurahacks_freeform_compute_depth(void *ffp, const void *r1, const void *r2,
                                       const void *m1, const void *m2) {
    refresh_near_poke_cfg(now_monotonic_ms());
    if (g_near_poke_en && ffp) {
        float limit = g_near_min_dist;
        float *p_min = (float *)((uint8_t *)ffp + 0x80);
        float *p_smin = (float *)((uint8_t *)ffp + 0x40);
        float cur_min = *p_min;
        float cur_smin = *p_smin;
        int clamped = 0;
        if (cur_min > limit && cur_min < 5.0f) {
            *p_min = limit;
            clamped = 1;
        }
        if (cur_smin > limit && cur_smin < 5.0f) {
            *p_smin = limit;
            clamped = 1;
        }
        if (clamped && !g_near_poke_logged) {
            g_near_poke_logged = 1u;
            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                          "near_poke v4.0 unlock active: min=%.2fm->%.2fm saddle=%.2fm->%.2fm",
                          (double)cur_min, (double)*p_min,
                          (double)cur_smin, (double)*p_smin);
        }
    }
    return plt_compute_ray_depth(ffp, r1, r2, m1, m2);
}
#endif /* !SF_LEGACY_FIXED_VA */
