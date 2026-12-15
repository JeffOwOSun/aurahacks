/*
 * AuraHacks SpaceFlinger Plugin: aura-spatial-mouse (sf_plugin_input.c)
 *
 * Feature 4 — Unified 3DoF Spatial Laser Pointer, Proximal Fading 3D Beam,
 * 90Hz Touchscreen Finger-Swipe, 26-Joint 6DoF Clap Mute, WiredMirror USB HID
 * Pointer Forwarding & Virtual Keyboard Size/Height + Gboard Swype (Hooks 5..12, 18):
 *   Hook 5  (AxrifInputManager::updateSourceStates hands):  26-joint 6DoF double/triple-clap mute
 *   Hook 6  (InputTransitionManager::Update):               MOUSE lock / hand unmute transition
 *   Hook 7  (Hand::Update):                                 hide 3D hand glow when muted
 *   Hook 8  (GestureNavigationInput::updateState):          suppress palm gnav while muted
 *   Hook 9  (InputDispatcher::dispatchOngoingGesture):      Top Pill Direct Drag, Gboard Swype & WiredMirror HID
 *   Hook 10 (InputDispatcher::dispatchWithoutOngoingGesture): Top Pill Direct Drag, 90Hz touch-swipe, VKB Swype & HID
 *   Hook 11 (AxrifInputManager::updateSourceStates mouse):  3DoF waist laser, optical FOV leash & auto-sleep
 *   Hook 12 (MousePlatform::Update):                        proximal fading 3D Vulkan laser beam
 *   Hook 18 (VkbLayoutHelper::ApplyHeadRelativeLayout):     larger/higher/closer Virtual Keyboard transform
 *
 * Strictly zero dependencies on sf_plugin_curved.c; caches g_cached_base_view directly
 * from MousePlatform (Hook 12), HandRenderer (Hook 7), and InputDispatcher NodeHandle
 * (Hooks 9 & 10) so standalone `--enable input` runs 100% independently of `curved`.
 */

#include "sf_core.h"

/* Axrif_MouseSourceState exact ABI verified from populateMouseSourceState
 * and ImpressPoseToAxrifPose (28-byte Transform pose copied verbatim to +0x04..+0x1f). */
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

/* Khronos OpenXR XrHandJointLocationEXT (40 bytes) verified in OpenXrHandActions */
typedef struct {
    uint64_t flags;   /* +0x00: bit0=ORI_VALID, bit1=POS_VALID */
    Quat4    rot;     /* +0x08..+0x17: (x, y, z, w); local -Y=palm normal, -Z=finger forward */
    vec3f    pos;     /* +0x18..+0x23: world position (m) */
    float    radius;  /* +0x24..+0x27 */
} XrHandJointLocation;
_Static_assert(sizeof(XrHandJointLocation) == 0x28, "XrHandJointLocation must be 40 bytes");
_Static_assert(__builtin_offsetof(XrHandJointLocation, rot) == 0x08, "rot offset");
_Static_assert(__builtin_offsetof(XrHandJointLocation, pos) == 0x18, "pos offset");

#define XR_JOINT_PALM                 0
#define XR_JOINT_THUMB_METACARPAL     2
#define XR_JOINT_THUMB_PROXIMAL       3
#define XR_JOINT_THUMB_DISTAL         4
#define XR_JOINT_THUMB_TIP            5
#define XR_JOINT_INDEX_PROXIMAL       7
#define XR_JOINT_INDEX_INTERMEDIATE   8
#define XR_JOINT_INDEX_TIP           10
#define XR_JOINT_MIDDLE_PROXIMAL     12
#define XR_JOINT_MIDDLE_INTERMEDIATE 13
#define XR_JOINT_MIDDLE_TIP          15
#define XR_JOINT_RING_PROXIMAL       17
#define XR_JOINT_RING_TIP            20
#define XR_LOC_POS_VALID              2ULL
#define XR_LOC_POSE_VALID             3ULL

/* Real XREAL Aura optical frustum tangents from dumpsys cpm (left_fov = +/-0.509374 x +/-0.303251 rad) */
#define OPTICAL_TAN_X 0.55843f
#define OPTICAL_TAN_Y 0.31289f

/* External trampolines exclusive to SF_PLUGIN_INPUT */
extern float plt_asinf(float x);
extern void plt_handle_input_mode_changes(void *itm);
extern void plt_hand_set_draw_mode(void *renderer, int draw_mode);
extern int plt_is_gnav_displayed(void *gnav, const void *hand_actions);
extern void plt_axrif_update_hands(void *axrif_ctx, void *hands_state);
extern void plt_axrif_update_mouse(void *axrif_ctx, AxrifMouseSourceState *mouse_state);
extern int plt_socket(int domain, int type, int protocol);
extern int plt_connect(int fd, const void *addr, uint32_t addrlen);
extern long plt_write(int fd, const void *buf, uint64_t count);
extern int plt_close(int fd);
extern void plt_mouse_update_pos_scale(void *mouse_platform, const uint8_t *raycast_state);
extern void plt_drawspace_ctor(void *ds, uint64_t entity, uint32_t duration_frames, uint32_t vertex_space);
extern void plt_drawspace_line(void *ds, const vec3f *p0, const vec3f *p1, const uint8_t rgba[4]);
extern void plt_drawspace_dtor(void *ds);
extern void plt_registry_get_hand_tracking(void); /* indirect x8 return: StatusOr<ref<IOpenXrHandTrackingActions>> */
#ifndef SF_LEGACY_FIXED_VA
extern void plt_vkb_apply_user_offset(void *vkb_helper, ImpTransformF *vkb_trs,
                                      const ImpTransformF *head_trs, const void *scaler);
extern void plt_registry_get_node_registry(void); /* indirect x8 return: StatusOr<ref<NodeRegistry>> */
extern void plt_node_set_enabled(const NodeHandle *nh, int enabled);
#endif

static inline Quat4 quat_shortest_arc(vec3f a, vec3f b);

/* Hook 11 (Absolute 3DoF Laser + Real Optical FOV Soft Leash + Auto-Off) + Hook 12 (Proximal Fading Beam) .bss state */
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

/* Wrist-twist window drag distance (Hook 11) & Reform/Caption/WiredMirror hover detection (Hooks 9, 10, 12 -> UDP 19840) */
static float g_laser_drag_depth;
static float g_drag_depth_off;
static uint64_t g_last_panel_hover_ms;
static uint64_t g_last_caption_hover_ms;
static uint64_t g_last_wm_mouse_hover_ms;
static uint8_t g_wm_cursor_hidden_logged;
static uint8_t g_last_handle_sent;
static uint64_t g_last_handle_tx_ms;

/* Thumb-tucked Direct-Poke Hand Laser Suppression per-hand state (Hook 5) */
static uint8_t g_poke_hide_ray_en;
static uint8_t g_poke_hide_ray_inited;
static uint8_t g_poke_ray_hidden[2];
static uint8_t g_poke_enter_cnt[2];
static uint8_t g_poke_exit_cnt[2];
static uint8_t g_poke_ray_logged;

#ifndef SF_LEGACY_FIXED_VA
/* Virtual Keyboard Size/Height/Depth Boost (Hook 18) & Gboard Swype Glide Typing (Hooks 9 & 10) .bss state */
static uint8_t g_vkb_cfg_loaded;
static uint8_t g_vkb_en;
static uint8_t g_vkb_swype;
static uint8_t g_vkb_logged;
static uint8_t g_vkb_swype_gesture_active;
static uint8_t g_vkb_swype_logged;
static float g_vkb_scale;
static float g_vkb_y_off;
static float g_vkb_z_off;
static uint64_t g_vkb_cfg_poll_ms;
#endif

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
    uint32_t close_enter_ms;
    uint8_t stage;           /* 0=need_far, 1=armed, 2=in_clap, 3=opened */
    uint8_t clap_count;      /* completed crisp claps in current sequence */
    uint8_t need_claps;      /* 0=off, 2=strict double-clap (default), 3=triple-clap */
    uint8_t hand_muted;      /* 0=hands ON, 1=hands MUTED (Puck MOUSE/AirMouse only) */
    uint8_t just_unmuted;    /* 1=force immediate switch back to RAYCAST_HANDS (legacy ITM) */
    uint8_t prop_inited;     /* 0=uninitialized (.bss zero), 1=initialized */
    uint8_t prev_prop_tag;   /* last seen debug.aurahacks.hand_muted (buf[0]^buf[1]) */
    uint8_t seen_axrif;      /* 1=logged startup banner once */
} ClapState;

/* Non-static zero-init RW struct in extended PT_LOAD[3] .bss */
ClapState g_clap;

static int clap_read_prop_raw(const char *key, char *buf) {
    int n = plt_property_get(key, buf);
    return (n > 0 && buf[0] != '\0') ? n : 0;
}

static uint8_t clap_read_need_claps(void) {
    char buf[96];
    if (!clap_read_prop_raw("debug.aurahacks.clap_toggle", buf)) {
        return 2u; /* Default ON: 26-joint 6DoF flat-palm double-clap */
    }
    if (buf[0] == '0' || buf[0] == 'f' || buf[0] == 'F') {
        return 0u; /* Disabled */
    }
    if (buf[0] == '2' || buf[0] == '3') {
        return 3u; /* Ultra-strict triple-clap */
    }
    return 2u;
}

/* Returns bitmask: bit0=left active (>=26 joints), bit1=right active (>=26 joints). */
static int get_openxr_hand_joints(const XrHandJointLocation **out_l, const XrHandJointLocation **out_r) {
    *out_l = 0;
    *out_r = 0;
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

    typedef int (*IsActiveFn)(void *);
    typedef const XrHandJointLocation *const *(*GetVecFn)(void *);
    int mask = 0;

    void *ha_l = get_hand(ht, 0);
    if (ha_l) {
        void *const *l_vt = *(void *const *const *)ha_l;
        if (l_vt && ((IsActiveFn)l_vt[0x10 / 8])(ha_l)) {
            const XrHandJointLocation *const *vl = ((GetVecFn)l_vt[0x18 / 8])(ha_l);
            if (vl && vl[0] && vl[1] && (vl[1] - vl[0]) >= 26) {
                *out_l = vl[0];
                mask |= 1;
            }
        }
    }
    void *ha_r = get_hand(ht, 1);
    if (ha_r) {
        void *const *r_vt = *(void *const *const *)ha_r;
        if (r_vt && ((IsActiveFn)r_vt[0x10 / 8])(ha_r)) {
            const XrHandJointLocation *const *vr = ((GetVecFn)r_vt[0x18 / 8])(ha_r);
            if (vr && vr[0] && vr[1] && (vr[1] - vr[0]) >= 26) {
                *out_r = vr[0];
                mask |= 2;
            }
        }
    }
    return mask;
}

/* Verify >= 2 of 3 (index/middle/ring) fingers are extended & coplanar with flat palm
 * (tolerates single-finger palm-on-palm self-occlusion during clap contact). */
static int hand_fingers_flat(const XrHandJointLocation *j, vec3f palm_n, vec3f palm_f) {
    static const uint8_t prox_idx[3] = {XR_JOINT_INDEX_PROXIMAL, XR_JOINT_MIDDLE_PROXIMAL, XR_JOINT_RING_PROXIMAL};
    static const uint8_t tip_idx[3]  = {XR_JOINT_INDEX_TIP,      XR_JOINT_MIDDLE_TIP,      XR_JOINT_RING_TIP};
    int flat_ok = 0;
    for (int k = 0; k < 3; ++k) {
        const XrHandJointLocation *jp = &j[prox_idx[k]];
        const XrHandJointLocation *jt = &j[tip_idx[k]];
        if (((jp->flags & XR_LOC_POS_VALID) == 0ULL) || ((jt->flags & XR_LOC_POS_VALID) == 0ULL)) {
            continue;
        }
        vec3f v = {jt->pos.x - jp->pos.x, jt->pos.y - jp->pos.y, jt->pos.z - jp->pos.z};
        float l2 = vec3_dot(v, v);
        if (l2 < 0.001764f) { /* (0.042 m)^2: reject curled fist / holding Puck */
            continue;
        }
        float inv = 1.0f / sqrtf_inline(l2);
        vec3f u = {v.x * inv, v.y * inv, v.z * inv};
        if (vec3_dot(u, palm_f) >= 0.48f && fabsf_inline(vec3_dot(u, palm_n)) <= 0.62f) {
            flat_ok++;
        }
    }
    return (flat_ok >= 2);
}

/* Detect Direct-Poke posture (index finger extended straight + thumb tucked inward toward palm/middle).
 * Never triggers while pinching or poised to pinch (open thumb opposing index tip). */
static int is_thumb_tucked_poke(const XrHandJointLocation *j, float pinch_val, int was_hidden) {
    if (!j) return 0;
    if (pinch_val >= (was_hidden ? 0.30f : 0.25f)) {
        return 0;
    }
    static const uint8_t req[8] = {
        XR_JOINT_PALM, XR_JOINT_THUMB_PROXIMAL, XR_JOINT_THUMB_DISTAL, XR_JOINT_THUMB_TIP,
        XR_JOINT_INDEX_PROXIMAL, XR_JOINT_INDEX_INTERMEDIATE, XR_JOINT_INDEX_TIP,
        XR_JOINT_MIDDLE_PROXIMAL
    };
    for (int k = 0; k < 8; ++k) {
        if ((j[req[k]].flags & XR_LOC_POS_VALID) == 0ULL) {
            return 0;
        }
    }

    vec3f p_idx_p = j[XR_JOINT_INDEX_PROXIMAL].pos;
    vec3f p_idx_m = j[XR_JOINT_INDEX_INTERMEDIATE].pos;
    vec3f p_idx_t = j[XR_JOINT_INDEX_TIP].pos;
    float idx_len = vec3_dist(p_idx_t, p_idx_p);
    if (idx_len < (was_hidden ? 0.054f : 0.064f)) {
        return 0;
    }
    vec3f v_ip = vec3_norm((vec3f){p_idx_m.x - p_idx_p.x, p_idx_m.y - p_idx_p.y, p_idx_m.z - p_idx_p.z});
    vec3f v_id = vec3_norm((vec3f){p_idx_t.x - p_idx_m.x, p_idx_t.y - p_idx_m.y, p_idx_t.z - p_idx_m.z});
    float idx_straight = vec3_dot(v_ip, v_id);
    if (idx_straight < (was_hidden ? 0.52f : 0.68f)) {
        return 0;
    }

    vec3f p_th_t = j[XR_JOINT_THUMB_TIP].pos;
    float d_ti = vec3_dist(p_th_t, p_idx_t);
    if (d_ti < (was_hidden ? 0.048f : 0.058f)) {
        return 0; /* Thumb opposing index tip -> pinch-ready, keep laser ON */
    }

    float d_tp  = vec3_dist(p_th_t, j[XR_JOINT_PALM].pos);
    float d_tmp = vec3_dist(p_th_t, j[XR_JOINT_MIDDLE_PROXIMAL].pos);
    float d_tmi = ((j[XR_JOINT_MIDDLE_INTERMEDIATE].flags & XR_LOC_POS_VALID) != 0ULL)
                      ? vec3_dist(p_th_t, j[XR_JOINT_MIDDLE_INTERMEDIATE].pos)
                      : 1.0f;

    vec3f p_th_p = j[XR_JOINT_THUMB_PROXIMAL].pos;
    vec3f p_th_d = j[XR_JOINT_THUMB_DISTAL].pos;
    vec3f v_t1 = vec3_norm((vec3f){p_th_d.x - p_th_p.x, p_th_d.y - p_th_p.y, p_th_d.z - p_th_p.z});
    vec3f v_t2 = vec3_norm((vec3f){p_th_t.x - p_th_d.x, p_th_t.y - p_th_d.y, p_th_t.z - p_th_d.z});
    float th_straight = vec3_dot(v_t1, v_t2);

    if (was_hidden) {
        return (d_tp < 0.075f || d_tmp < 0.066f || d_tmi < 0.058f ||
                (d_tp < 0.082f && th_straight < 0.78f));
    }
    return (d_tp < 0.066f || d_tmp < 0.058f || d_tmi < 0.050f ||
            (d_tp < 0.074f && th_straight < 0.75f));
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
    {
        char prbuf[32];
        g_poke_hide_ray_en = 1u;
        if (clap_read_prop_raw("debug.aurahacks.poke_hide_ray", prbuf)) {
            if (prbuf[0] == '0' || prbuf[0] == 'f' || prbuf[0] == 'F') {
                g_poke_hide_ray_en = 0u;
            }
        }
        g_poke_hide_ray_inited = 1u;
    }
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
 * HOOK 5: AxrifInputManager::updateSourceStates()
 * Replaces `bl Axrif_UpdateHandsSourceState@plt` (x0 = Axrif_Context_t*, x1 = Axrif_HandsSourceState*).
 * 26-Joint 6DoF Geometric Clap Classifier + Hand Mute suppression.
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
    int hand_mask = get_openxr_hand_joints(&jL, &jR);
    int has_cam = (hand_mask != 0) ? get_eye_world_rot(&cam_q) : 0;

    if (s->need_claps >= 2u && hands && hands[0] && hands[0x04] && hands[0xF0] &&
        hand_mask == 3 && has_cam &&
        ((jL[XR_JOINT_PALM].flags & XR_LOC_POSE_VALID) == XR_LOC_POSE_VALID) &&
        ((jR[XR_JOINT_PALM].flags & XR_LOC_POSE_VALID) == XR_LOC_POSE_VALID)) {

        if ((int32_t)(now - s->cooldown_until_ms) < 0) {
            s->stage = 0;
            s->clap_count = 0;
            s->close_enter_ms = 0;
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
            int facing_open   = (nL_eye.x > 0.30f) && (nR_eye.x < -0.30f) && (dp_eye.x > 0.065f);
            int facing_rebound = (nL_eye.x > 0.20f) && (nR_eye.x < -0.20f) && (dp_eye.x > 0.055f);

            const float CLOSE_D2 = 0.005184f; /* (0.072 m)^2 = 7.2 cm palm contact (occlusion tolerant) */
            const float OPEN_D2  = 0.011025f; /* (0.105 m)^2 = 10.5 cm natural double-clap rebound */
            const float FAR_D2   = 0.022500f; /* (0.150 m)^2 = 15.0 cm armed open stance */

            if (d2 > FAR_D2 && facing_open) {
                s->last_far_ms = now;
            }

            uint8_t st = s->stage;
            uint32_t dt = now - s->clap_ms;
            if (st >= 2u && dt > 1050u) {
                s->clap_count = 0;
                s->close_enter_ms = 0;
                st = (d2 > FAR_D2 && facing_open) ? 1u : 0u;
            }

            if (st == 0u) {
                s->close_enter_ms = 0;
                if (d2 > FAR_D2 && facing_open) {
                    st = 1u;
                    s->clap_count = 0;
                }
            } else if (st == 2u) {
                s->close_enter_ms = 0;
                if (d2 > OPEN_D2 && facing_rebound) {
                    s->last_open_ms = now;
                    st = 3u;
                }
            } else if (st == 1u || st == 3u) {
                if (st == 3u && d2 > OPEN_D2 && facing_rebound) {
                    s->last_open_ms = now;
                    s->close_enter_ms = 0;
                } else if (d2 >= CLOSE_D2) {
                    s->close_enter_ms = 0;
                } else {
                    if (s->close_enter_ms == 0u) {
                        s->close_enter_ms = now ? now : 1u;
                    }
                    float pinch_l = *(const float *)(hands + 0x78);
                    float pinch_r = *(const float *)(hands + 0x164);
                    float n_dot = vec3_dot(nL, nR);
                    float f_dot = vec3_dot(fL, fR);

                    int geom_ok = (pinch_l < 0.45f && pinch_r < 0.45f) &&
                                  (n_dot < -0.45f) &&
                                  (nL_eye.x > 0.42f && nR_eye.x < -0.42f) &&
                                  (fabsf_inline(nL_eye.y) < 0.72f && fabsf_inline(nR_eye.y) < 0.72f) &&
                                  (dp_eye.x > -0.025f) &&
                                  (fabsf_inline(dp_eye.y) < 0.068f && fabsf_inline(dp_eye.z) < 0.075f) &&
                                  (f_dot > 0.40f) &&
                                  hand_fingers_flat(jL, nL, fL) &&
                                  hand_fingers_flat(jR, nR, fR);

                    if (geom_ok) {
                        float d_idx = vec3_dist(jL[XR_JOINT_INDEX_TIP].pos,  jR[XR_JOINT_INDEX_TIP].pos);
                        float d_mid = vec3_dist(jL[XR_JOINT_MIDDLE_TIP].pos, jR[XR_JOINT_MIDDLE_TIP].pos);
                        float d_rng = vec3_dist(jL[XR_JOINT_RING_TIP].pos,   jR[XR_JOINT_RING_TIP].pos);
                        float tip_avg = (d_idx + d_mid + d_rng) * 0.33333334f;
                        if (tip_avg >= 0.095f || d_mid >= 0.100f) {
                            geom_ok = 0;
                        }
                    }

                    uint32_t close_ms = now - ((st == 1u) ? s->last_far_ms : s->last_open_ms);
                    int time_ok = (close_ms <= 450u) && (st == 1u || (dt >= 120u && dt <= 1050u));

                    if (geom_ok && time_ok) {
                        s->close_enter_ms = 0;
                        if (st == 1u) {
                            s->clap_ms = now;
                            s->clap_count = 1u;
                            st = 2u;
                            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                                          "6DoF Clap 1/%d armed (nLx=%.2f nRx=%.2f nd=%.2f fd=%.2f)",
                                          (int)s->need_claps, (double)nL_eye.x, (double)nR_eye.x,
                                          (double)n_dot, (double)f_dot);
                            emit_clap_event(s->hand_muted, 0u, 3u); /* subtle haptic tick on Clap 1 */
                        } else {
                            uint8_t cnt = (uint8_t)(s->clap_count + 1u);
                            s->clap_count = cnt;
                            s->clap_ms = now;
                            if (cnt >= s->need_claps) {
                                uint8_t next = (uint8_t)(s->hand_muted ^ 1u);
                                s->hand_muted = next;
                                if (!next) s->just_unmuted = 1;
                                s->cooldown_until_ms = now + 1800u;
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
                                emit_clap_event(s->hand_muted, dt, 3u);
                            }
                        }
                    } else if ((uint32_t)(now - s->close_enter_ms) > 150u) {
                        /* Only abort after 150ms stuck close (immune to 1-frame occlusion jitter!) */
                        st = 0u;
                        s->clap_count = 0;
                        s->close_enter_ms = 0;
                    }
                }
            }
            s->stage = st;
        }
    } else if (s->stage >= 2u && (uint32_t)(now - s->clap_ms) > 1050u) {
        s->stage = 0;
        s->clap_count = 0;
        s->close_enter_ms = 0;
    }

    /* Thumb-tucked Direct-Poke Hand Laser Auto-Off (per hand, independent of mute):
     * When thumb is tucked inward while pointing with index finger, rotate ONLY AXRIF
     * HandState.palm_orientation (+0x68 L / +0x154 R) 135 deg away from head_fwd & head_down
     * so HandRaycastModule::IsHandAvailable returns false (far laser OFF), while keeping
     * HandPokeModule (is_valid + index_tip +0x40/+0x12C) 100% active for direct touch! */
    if (!s->hand_muted && g_poke_hide_ray_en && hands && hands[0] && has_cam && hand_mask != 0) {
        const XrHandJointLocation *j_arr[2] = { jL, jR };
        static const uint32_t valid_off[2] = { 0x04u, 0xF0u };
        static const uint32_t rot_off[2]   = { 0x68u, 0x154u };
        static const uint32_t pinch_off[2] = { 0x78u, 0x164u };
        vec3f v_hide = quat_rotate(cam_q, (vec3f){0.0f, 0.70710678f, 0.70710678f});
        for (int h = 0; h < 2; ++h) {
            if (((hand_mask & (1 << h)) == 0) || !hands[valid_off[h]]) {
                g_poke_ray_hidden[h] = 0u;
                g_poke_enter_cnt[h] = 0u;
                g_poke_exit_cnt[h] = 0u;
                continue;
            }
            float pv = *(const float *)(hands + pinch_off[h]);
            int tucked = is_thumb_tucked_poke(j_arr[h], pv, (int)g_poke_ray_hidden[h]);
            if (!g_poke_ray_hidden[h]) {
                if (tucked) {
                    if (++g_poke_enter_cnt[h] >= 2u) {
                        g_poke_ray_hidden[h] = 1u;
                        g_poke_enter_cnt[h] = 0u;
                        g_poke_exit_cnt[h] = 0u;
                    }
                } else {
                    g_poke_enter_cnt[h] = 0u;
                }
            } else {
                if (!tucked) {
                    if (++g_poke_exit_cnt[h] >= 4u) {
                        g_poke_ray_hidden[h] = 0u;
                        g_poke_exit_cnt[h] = 0u;
                    }
                } else {
                    g_poke_exit_cnt[h] = 0u;
                }
            }
            if (g_poke_ray_hidden[h]) {
                vec3f local_axis = (h == 0) ? (vec3f){1.0f, 0.0f, 0.0f} : (vec3f){-1.0f, 0.0f, 0.0f};
                *(Quat4 *)(hands + rot_off[h]) = quat_shortest_arc(local_axis, v_hide);
                *(float *)(hands + pinch_off[h]) = 0.0f;
                if (!g_poke_ray_logged) {
                    g_poke_ray_logged = 1u;
                    plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                                  "poke_hide_ray v4.0 active: hand=%d thumb-tucked -> ray OFF, direct poke ON", h);
                }
            }
        }
    } else {
        g_poke_ray_hidden[0] = 0u;
        g_poke_ray_hidden[1] = 0u;
        g_poke_enter_cnt[0] = 0u;
        g_poke_enter_cnt[1] = 0u;
        g_poke_exit_cnt[0] = 0u;
        g_poke_exit_cnt[1] = 0u;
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
 * HOOK 6: InputTransitionManager::Update()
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
 * HOOK 7: Hand::Update()
 * Replaces `bl HandRenderer::SetDrawMode@plt`. Hides 3D hand wireframe/glow when muted.
 * Also caches BaseView* from HandRenderer's imp::Component NodeHandle (+0x08 -> node_impl)
 * so standalone `--enable input` works even before mouse or panels tick.
 */
__attribute__((section(".text.entry_handdraw"), used))
void aurahacks_hand_set_draw_mode(void *renderer, int draw_mode) {
    cache_base_view_from_node((const NodeHandle *)renderer);
    if (g_clap.hand_muted) {
        draw_mode = 0; /* HandRendererState::DrawMode::NONE */
    }
    plt_hand_set_draw_mode(renderer, draw_mode);
}

/*
 * HOOK 8: GestureNavigationInput::updateState()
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
    cache_base_view_from_node(nh);
    uint64_t now_ms = now_monotonic_ms();
    int32_t tid = TASK_ID_UNKNOWN;
    int tid_resolved = 0;
    if (device_type == 4u) {
        tid = resolve_task_id(nh);
        tid_resolved = 1;
        if (tid == TASK_ID_CAPTION) {
            g_last_caption_hover_ms = now_ms;
        } else {
            g_last_panel_hover_ms = now_ms;
            g_last_caption_hover_ms = 0ULL;
        }
    }
    sync_wm_task_prop(now_ms);
    if (g_wm_task_id <= 0) return;

    if (!tid_resolved) {
        tid = resolve_task_id(nh);
    }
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

#ifndef SF_LEGACY_FIXED_VA
static void refresh_vkb_props(uint64_t now_ms) {
    if (g_vkb_cfg_loaded && now_ms > 0 && (now_ms - g_vkb_cfg_poll_ms) < 250ULL) {
        return;
    }
    g_vkb_cfg_poll_ms = now_ms ? now_ms : 1ULL;

    uint32_t en = read_prop_uint("debug.aurahacks.vkb_en", 1u);
    uint32_t sw = read_prop_uint("debug.aurahacks.vkb_swype", 1u);
    float sc = read_prop_float("debug.aurahacks.vkb_scale", 1.35f);
    float y_off = read_prop_float("debug.aurahacks.vkb_y_off", 0.10f);
    float z_off = read_prop_float("debug.aurahacks.vkb_z_off", -0.08f);

    if (!(sc >= 0.80f && sc <= 1.80f)) {
        sc = (sc > 1.80f) ? 1.80f : ((sc < 0.80f) ? 0.80f : 1.35f);
    }
    if (!(y_off >= -0.25f && y_off <= 0.35f)) {
        y_off = (y_off > 0.35f) ? 0.35f : ((y_off < -0.25f) ? -0.25f : 0.10f);
    }
    if (!(z_off >= -0.35f && z_off <= 0.35f)) {
        z_off = (z_off > 0.35f) ? 0.35f : ((z_off < -0.35f) ? -0.35f : -0.08f);
    }

    g_vkb_en = (en != 0u) ? 1u : 0u;
    g_vkb_swype = (sw != 0u) ? 1u : 0u;
    g_vkb_scale = sc;
    g_vkb_y_off = y_off;
    g_vkb_z_off = z_off;
    g_vkb_cfg_loaded = 1u;
}

/*
 * Authoritative Virtual Keyboard node check via imp::Registry::Get<NodeRegistry>()
 * (NodeRegistry+0x00 holds the specialNodeType==1 VKB root NodeHandle, verified in
 *  NearFieldInput::findVirtualKeyboardHit & NodeStateManager::MirrorDirtyCpmState).
 */
static int is_vkb_node(const NodeHandle *start_nh) {
    if (!start_nh || !start_nh->node_impl) {
        return 0;
    }
    void *base_view = g_cached_base_view;
    if (!base_view) {
        base_view = *(void *const *)start_nh->node_impl;
        if (!base_view) return 0;
        g_cached_base_view = base_view;
    }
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
        "bl plt_registry_get_node_registry\n"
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
    if (!sr.ptr) return 0;

    NodeHandle vkb_nh = *(const NodeHandle *)sr.ptr;
    if (!vkb_nh.node_impl || !plt_node_is_valid(&vkb_nh)) {
        return 0;
    }

    NodeHandle cur = *start_nh;
    for (int hop = 0; hop < 8; ++hop) {
        if ((uint32_t)cur.entity == (uint32_t)vkb_nh.entity && cur.node_impl == vkb_nh.node_impl) {
            return 1;
        }
        NodeHandle parent = plt_node_get_parent(&cur);
        if (!parent.node_impl || !plt_node_is_valid(&parent)) {
            break;
        }
        cur = parent;
    }
    return 0;
}

/*
 * Top Collapsed Pill Direct Drag (Horizon OS Window Chrome) — Input Side (Hooks 9 & 10)
 * Supports BOTH Hand Pinch (dev_type == 1) and Air Mouse / Mouse (dev_type == 4):
 *   - Quick taps (< 24px and < 0.016 rad ray sweep) pass through untouched so the stock
 *     pill expands and Close/Minimize buttons remain 100% responsive.
 *   - Once drag slop is exceeded, sends one clean outside-release cancel to Caption UI and
 *     streams the live 3D world ray (from XRMotionEvent::Pointer +0x08 origin / +0x24 dir)
 *     + Air Mouse wrist-twist depth offset into shared g_pill_drag for Hook 19 to move the
 *     owning window smoothly via ProposeCpmNodeLocalTransform -> SetPose.
 */
static int extract_pointer_ray(const uint8_t *xr_ptr, uint32_t dev_type,
                               vec3f *out_o, vec3f *out_d) {
    if (xr_ptr) {
        vec3f o = *(const vec3f *)(xr_ptr + 0x08);
        vec3f d = *(const vec3f *)(xr_ptr + 0x24);
        float l2 = vec3_dot(d, d);
        if (l2 > 1e-6f) {
            *out_o = o;
            *out_d = vec3_norm(d);
            return 1;
        }
    }
    if (dev_type == 4u && g_was_laser_live) {
        *out_o = g_last_beam_origin;
        *out_d = vec3_norm(g_last_beam_dir);
        return 1;
    }
    return 0;
}

typedef void (*WmAddPtrFn)(void *, uint32_t, const void *);

static int handle_pill_drag_input(void *proxy, uint32_t dev_type, const uint8_t *args,
                                  WmAddPtrFn add_ptr, const NodeHandle *nh,
                                  const uint8_t *xr_ptr, uint64_t now_ms) {
    if (!g_pill_drag.curved_ready || !args || !nh) {
        return 0;
    }
    if (dev_type != 1u && dev_type != 4u) {
        return 0;
    }

    uint8_t clicking = args[0x04];
    int is_caption = (resolve_task_id(nh) == TASK_ID_CAPTION);

    /* Release on matching device ends active drag or restores quick-tap pass-through */
    if (g_pill_drag.down && g_pill_drag.dev_type == (uint8_t)dev_type && clicking == 0u) {
        int was_dragging = (g_pill_drag.dragging != 0u);
        g_pill_drag.dragging = 0u;
        g_pill_drag.down = 0u;
        g_pill_drag.drag_inited = 0u;
        g_pill_drag.cancel_sent = 0u;
        if (was_dragging) {
            /* Already sent clean outside-cancel to Caption UI when drag began */
            return 1;
        }
        return 0;
    }

    /* If pointer moved onto a non-caption panel before crossing drag slop, disarm cleanly */
    if (!is_caption) {
        if (g_pill_drag.down && !g_pill_drag.dragging && g_pill_drag.dev_type == (uint8_t)dev_type) {
            g_pill_drag.down = 0u;
        }
        return 0;
    }

    if (clicking == 0u) {
        return 0;
    }

    if (dev_type == 4u) {
        g_last_caption_hover_ms = now_ms;
    }

    vec3f ray_o = {0.0f, 0.0f, 0.0f};
    vec3f ray_d = {0.0f, 0.0f, -1.0f};
    int got_ray = extract_pointer_ray(xr_ptr, dev_type, &ray_o, &ray_d);
    float hx = *(const float *)(args + 0x10);
    float hy = *(const float *)(args + 0x14);

    if (!g_pill_drag.down) {
        int32_t owner = resolve_owner_task_id(nh);
        if (owner <= 0) {
            return 0;
        }
        g_pill_drag.down = 1u;
        g_pill_drag.dragging = 0u;
        g_pill_drag.drag_inited = 0u;
        g_pill_drag.cancel_sent = 0u;
        g_pill_drag.dev_type = (uint8_t)dev_type;
        g_pill_drag.owner_tid = owner;
        g_pill_drag.down_ms = now_ms;
        g_pill_drag.last_seen_ms = now_ms;
        g_pill_drag.anchor_x = hx;
        g_pill_drag.anchor_y = hy;
        g_pill_drag.has_ray = (uint8_t)got_ray;
        if (got_ray) {
            g_pill_drag.start_dir = ray_d;
            g_pill_drag.ray_origin = ray_o;
            g_pill_drag.ray_dir = ray_d;
        }
        g_pill_drag.depth_off = (dev_type == 4u) ? g_drag_depth_off : 0.0f;
        /* Pass initial press through so quick taps still open the pill menu */
        return 0;
    }

    if (g_pill_drag.dev_type != (uint8_t)dev_type) {
        return 0;
    }

    g_pill_drag.last_seen_ms = now_ms;
    if (got_ray) {
        g_pill_drag.ray_origin = ray_o;
        g_pill_drag.ray_dir = ray_d;
        g_pill_drag.has_ray = 1u;
    }
    g_pill_drag.depth_off = (dev_type == 4u) ? g_drag_depth_off : 0.0f;

    if (!g_pill_drag.dragging) {
        float dx = hx - g_pill_drag.anchor_x;
        float dy = hy - g_pill_drag.anchor_y;
        float d2 = dx * dx + dy * dy;
        /* 24px 2D slop OR > 0.016 rad (~0.92 deg) 3D ray sweep (cos(0.016) == 0.999872) */
        int px_slop = (d2 >= 576.0f);
        int ray_slop = (got_ray && vec3_dot(g_pill_drag.start_dir, ray_d) < 0.999872f);
        if (!px_slop && !ray_slop) {
            return 0;
        }
        g_pill_drag.dragging = 1u;
        g_pill_drag.drag_inited = 0u;
        if (!g_pill_drag.cancel_sent) {
            uint8_t cancel_args[0x68];
            for (int i = 0; i < 0x68; ++i) cancel_args[i] = args[i];
            cancel_args[0x04] = 0u;                 /* is_clicking = 0 (ACTION_UP) */
            *(uint32_t *)(cancel_args + 0x08) = 0u; /* buttons = 0 */
            cancel_args[0x18] = 0u;                 /* is_inside = 0 */
            cancel_args[0x64] = 1u;                 /* is_outside = 1 -> cancels pill tap cleanly */
            add_ptr(proxy, dev_type, cancel_args);
            g_pill_drag.cancel_sent = 1u;
        }
        if (!g_pill_drag.logged) {
            g_pill_drag.logged = 1u;
            plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                          "pill_drag v4.0 active: task=%d dev=%u",
                          g_pill_drag.owner_tid, dev_type);
        }
        return 1;
    }

    return 1;
}
#endif /* !SF_LEGACY_FIXED_VA */

/*
 * HOOK 9: InputDispatcher::dispatchOngoingGesture (replaces `blr x8` -> addPointer)
 * Caller stack: [sp+0x08] = NodeHandle of hit panel; x0=proxy, w1=device_type, x2=PointerArgs*,
 *               x8=fn, x19=const XRMotionEvent::Pointer*.
 * Drives Top Pill Direct Drag, Gboard Swype finger-glide streaming on VKB + WiredMirror HID.
 */
static void aurahacks_wm_ongoing_impl(void *proxy, uint32_t dev_type, const uint8_t *args,
                                      void *add_ptr_fn, const NodeHandle *nh,
                                      const uint8_t *xr_ptr)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_wm_ongoing"), naked, used))
void aurahacks_wm_input_ongoing(void) {
    __asm__ volatile(
        "bti c\n"
        "add x4, sp, #0x08\n"
        "mov x3, x8\n"
        "mov x5, x19\n"
        "b aurahacks_wm_ongoing_impl\n"
    );
}

static void aurahacks_wm_ongoing_impl(void *proxy, uint32_t dev_type, const uint8_t *args,
                                      void *add_ptr_fn, const NodeHandle *nh,
                                      const uint8_t *xr_ptr) {
    typedef void (*AddPtrFn)(void *, uint32_t, const void *);
    AddPtrFn add_ptr = (AddPtrFn)add_ptr_fn;

    cache_base_view_from_node(nh);

#ifndef SF_LEGACY_FIXED_VA
    uint64_t now_ms = now_monotonic_ms();
    if (handle_pill_drag_input(proxy, dev_type, args, add_ptr, nh, xr_ptr, now_ms)) {
        return;
    }
    if (dev_type == 4u && args && nh) {
        int32_t tid = resolve_task_id(nh);
        sync_wm_task_prop(now_ms);
        if (tid == TASK_ID_CAPTION) {
            g_last_caption_hover_ms = now_ms;
            g_last_wm_mouse_hover_ms = 0ULL;
        } else {
            g_last_panel_hover_ms = now_ms;
            g_last_caption_hover_ms = 0ULL;
            g_last_wm_mouse_hover_ms = (g_wm_task_id > 0 && tid == g_wm_task_id) ? now_ms : 0ULL;
        }
        refresh_vkb_props(now_ms);
        if ((g_vkb_swype || g_vkb_swype_gesture_active) && is_vkb_node(nh)) {
            uint8_t vkb_args[0x68];
            for (int i = 0; i < 0x68; ++i) vkb_args[i] = args[i];
            *(uint32_t *)(vkb_args + 0x08) = 0u; /* pure finger touch (buttons = 0) */
            g_vkb_swype_gesture_active = (args[0x04] != 0u) ? 1u : 0u;
            add_ptr(proxy, 1u /* HAND -> SOURCE_TOUCHSCREEN + TOOL_TYPE_FINGER */, vkb_args);
            aurahacks_forward_wm_input(nh, dev_type, args, 1u);
            return;
        }
    }
#else
    (void)xr_ptr;
#endif

    add_ptr(proxy, dev_type, args);
    aurahacks_forward_wm_input(nh, dev_type, args, 1u);
}

/*
 * HOOK 10: InputDispatcher::dispatchWithoutOngoingGesture (replaces `blr x8` -> addPointer)
 * Caller stack: [sp+0x10] = NodeHandle of hit panel; x0=proxy, w1=device_type, x2=PointerArgs*,
 *               x8=fn, x22=const XRMotionEvent::Pointer*.
 * Drives Top Pill Direct Drag, Direct Touchscreen Finger-Swipe, VKB Swype & WiredMirror HID.
 */
static void aurahacks_wm_hover_impl(void *proxy, uint32_t dev_type, const uint8_t *args,
                                    void *add_ptr_fn, const NodeHandle *nh,
                                    const uint8_t *xr_ptr)
    __attribute__((used, noinline));

__attribute__((section(".text.entry_wm_hover"), naked, used))
void aurahacks_wm_input_hover(void) {
    __asm__ volatile(
        "bti c\n"
        "add x4, sp, #0x10\n"
        "mov x3, x8\n"
        "mov x5, x22\n"
        "b aurahacks_wm_hover_impl\n"
    );
}

static void aurahacks_wm_hover_impl(void *proxy, uint32_t dev_type, const uint8_t *args,
                                    void *add_ptr_fn, const NodeHandle *nh,
                                    const uint8_t *xr_ptr) {
    typedef void (*AddPtrFn)(void *, uint32_t, const void *);
    AddPtrFn add_ptr = (AddPtrFn)add_ptr_fn;

    cache_base_view_from_node(nh);

#ifndef SF_LEGACY_FIXED_VA
    uint64_t hover_now_ms = now_monotonic_ms();
    if (!g_swipe_active &&
        handle_pill_drag_input(proxy, dev_type, args, add_ptr, nh, xr_ptr, hover_now_ms)) {
        return;
    }
#else
    (void)xr_ptr;
#endif

    if (dev_type == 4u && args && nh) {
        uint64_t now_ms = now_monotonic_ms();
        int32_t tid = resolve_task_id(nh);
        if (tid == TASK_ID_CAPTION) {
            g_last_caption_hover_ms = now_ms;
        } else {
            g_last_panel_hover_ms = now_ms;
            g_last_caption_hover_ms = 0ULL;
        }
        sync_wm_task_prop(now_ms);
        int is_wm = (g_wm_task_id > 0 && tid == g_wm_task_id);
        g_last_wm_mouse_hover_ms = is_wm ? now_ms : 0ULL;
#ifndef SF_LEGACY_FIXED_VA
        refresh_vkb_props(now_ms);
        int is_vkb = is_vkb_node(nh);
#else
        int is_vkb = 0;
#endif
        int swipe_now = !is_wm && !is_vkb && tid != TASK_ID_CAPTION && g_laser_en &&
                        ((g_laser_pkt_flags & 33u) == 33u) &&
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
#ifndef SF_LEGACY_FIXED_VA
        if (is_vkb && g_vkb_swype) {
            uint8_t vkb_args[0x68];
            for (int i = 0; i < 0x68; ++i) vkb_args[i] = args[i];
            *(uint32_t *)(vkb_args + 0x08) = 0u; /* pure finger touch (buttons = 0) */
            g_vkb_swype_gesture_active = (args[0x04] != 0u) ? 1u : 0u;
            if (!g_vkb_swype_logged && args[0x04] != 0u) {
                g_vkb_swype_logged = 1u;
                plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                              "vkb_swype v4.0 active: mouse->touch finger glide enabled");
            }
            add_ptr(proxy, 1u /* HAND -> SOURCE_TOUCHSCREEN + TOOL_TYPE_FINGER */, vkb_args);
            aurahacks_forward_wm_input(nh, dev_type, args, 0u);
            return;
        }
#endif
    }

    add_ptr(proxy, dev_type, args);
    aurahacks_forward_wm_input(nh, dev_type, args, 0u);
}

/* ============================================================================
 * HOOK 11: AxrifInputManager::updateSourceStates
 * Replaces `bl Axrif_UpdateMouseSourceState@plt`.
 * Unified Absolute 3DoF Laser Pointer + Real Optical FOV Soft Leash + Auto-Off.
 * ============================================================================ */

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
            if (pkt.flags & 8u) {
                /* During window drag, swipe_dy carries virtual wrist-twist depth offset (meters) */
                float dd = pkt.swipe_dy;
                if (!(dd >= -0.45f)) {
                    dd = (dd < -0.45f) ? -0.45f : 0.0f;
                } else if (dd > 0.65f) {
                    dd = 0.65f;
                }
                g_laser_drag_depth = dd;
            } else {
                g_laser_drag_depth = 0.0f;
                if ((pkt.flags & 32u) || pkt.swipe_dx != 0.0f || pkt.swipe_dy != 0.0f) {
                    g_laser_swipe_dx = pkt.swipe_dx;
                    g_laser_swipe_dy = pkt.swipe_dy;
                }
            }
        } else {
            g_laser_drag_depth = 0.0f;
        }
        g_laser_last_rx_ms = now_ms;
    }
}

static void send_aux_udp_19840(const void *buf, uint32_t len) {
    if (g_bump_sock_p1 < 0) return;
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

    long rc = sys_sendto_nb(g_bump_sock_p1 - 1, buf, (uint64_t)len, 0x40 /* MSG_DONTWAIT */, &dst, 16);
    if (rc < 0 && rc != -11 /* EAGAIN */ && rc != -111 /* ECONNREFUSED */) {
        g_bump_sock_p1 = -1;
    }
}

static void send_fov_edge_bump_udp(uint64_t now_ms) {
    if (g_bump_sock_p1 < 0) return;
    if (now_ms != 0 && (now_ms - g_last_bump_ms) < 180ULL) return;
    g_last_bump_ms = now_ms;

    static const char msg[4] = {'B', 'U', 'M', 'P'};
    send_aux_udp_19840(msg, 4u);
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
 * HOOK 11: AxrifInputManager::updateSourceStates()
 * Replaces `bl Axrif_UpdateMouseSourceState@plt` (runs at 90Hz under CPM XRMouseDevice!).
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
        g_drag_depth_off = 0.0f;
        g_laser_drag_depth = 0.0f;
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
        g_drag_depth_off = 0.0f;
        g_laser_drag_depth = 0.0f;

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

    /* Wrist-twist window drag distance: apply virtual depth translation strictly collinear
     * along d_laser AFTER optical FOV clamp so aim angle & FOV leash never shift. */
    vec3f beam_origin = puck_origin;
    if (g_laser_pkt_flags & 8u) {
        g_drag_depth_off += (g_laser_drag_depth - g_drag_depth_off) * 0.35f;
    } else {
        g_drag_depth_off *= 0.85f;
        if (fabsf_inline(g_drag_depth_off) < 0.001f) {
            g_drag_depth_off = 0.0f;
        }
    }
    if (g_drag_depth_off != 0.0f) {
        puck_origin.x += d_laser.x * g_drag_depth_off;
        puck_origin.y += d_laser.y * g_drag_depth_off;
        puck_origin.z += d_laser.z * g_drag_depth_off;
    }

    g_mouse_raw_prev = raw_dir;
    g_mouse_init = 1;
    g_was_laser_live = 1;
    g_last_beam_origin = beam_origin;
    g_last_beam_dir = d_laser;
    g_last_beam_flags = g_laser_pkt_flags;
    g_last_beam_ms = now_ms;

    mouse->is_valid = 1;
    mouse->position = puck_origin;
    mouse->orientation = quat_shortest_arc(fwd_local, d_laser);
    plt_axrif_update_mouse(axrif_ctx, mouse);
}

/* ============================================================================
 * HOOK 12: MousePlatform::Update
 * Replaces `bl MousePlatform::UpdatePositionAndScale(RaycastState const&)@plt`.
 * Caches BaseView* from MousePlatform's imp::Component NodeHandle (+0x08 -> node_impl),
 * notifies aura_inputd (UDP 19840 "HNDL") when hovering non-2D-panel reform drag/resize handles,
 * and renders the proximal fading 3D Vulkan laser tail (>= 35 cm clear screen gap).
 * ============================================================================ */
__attribute__((section(".text.entry_laser"), used))
void aurahacks_mouse_render_laser(void *mouse_platform, const uint8_t *raycast_state) {
    cache_base_view_from_node((const NodeHandle *)mouse_platform);
    plt_mouse_update_pos_scale(mouse_platform, raycast_state);
    if (!raycast_state) {
        return;
    }
    uint64_t now_ms = now_monotonic_ms();
    int on_caption = (g_last_caption_hover_ms != 0ULL &&
                      now_ms >= g_last_caption_hover_ms &&
                      (now_ms - g_last_caption_hover_ms) <= 120ULL);
    int on_reform  = (raycast_state[0x64] != 0u &&
                      (g_last_panel_hover_ms == 0ULL ||
                       (now_ms >= g_last_panel_hover_ms &&
                        (now_ms - g_last_panel_hover_ms) > 75ULL)));

#ifndef SF_LEGACY_FIXED_VA
    /* Hide SpaceFlinger's static Android cursor while hovering WiredMirror content surface
     * (the streamed Mac desktop already draws its own native cursor!). Leaving WiredMirror
     * or hovering its caption/resize chrome restores the Android cursor on the very next frame. */
    int on_wm_surface = (g_wm_task_id > 0 &&
                         g_last_wm_mouse_hover_ms != 0ULL &&
                         now_ms >= g_last_wm_mouse_hover_ms &&
                         (now_ms - g_last_wm_mouse_hover_ms) <= 120ULL &&
                         !on_caption && !on_reform);
    if (on_wm_surface && mouse_platform) {
        NodeHandle cursor_nh = *(const NodeHandle *)((const uint8_t *)mouse_platform + 0x28);
        if (cursor_nh.node_impl && plt_node_is_valid(&cursor_nh)) {
            plt_node_set_enabled(&cursor_nh, 0);
            if (!g_wm_cursor_hidden_logged) {
                g_wm_cursor_hidden_logged = 1u;
                plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                              "wm_cursor_hide v4.0 active: static Android cursor hidden on WiredMirror task=%d",
                              g_wm_task_id);
            }
        }
    }
#endif

    int laser_live = ((g_last_beam_flags & 1u) != 0u) &&
                     (now_ms != 0 && (now_ms - g_last_beam_ms) <= 250ULL);

    if (laser_live) {
        uint8_t on_handle = (on_caption || on_reform) ? 1u : 0u;
        if (on_handle != g_last_handle_sent ||
            (on_handle != 0u && (now_ms - g_last_handle_tx_ms) >= 250ULL)) {
            uint8_t hmsg[5];
            hmsg[0] = 'H';
            hmsg[1] = 'N';
            hmsg[2] = 'D';
            hmsg[3] = 'L';
            hmsg[4] = on_handle;
            send_aux_udp_19840(hmsg, 5u);
            g_last_handle_sent = on_handle;
            g_last_handle_tx_ms = now_ms;
        }
    } else if (g_last_handle_sent != 0u) {
        uint8_t hmsg[5];
        hmsg[0] = 'H';
        hmsg[1] = 'N';
        hmsg[2] = 'D';
        hmsg[3] = 'L';
        hmsg[4] = 0u;
        send_aux_udp_19840(hmsg, 5u);
        g_last_handle_sent = 0u;
        g_last_handle_tx_ms = now_ms;
    }

    if (!g_laser_beam_en || ((g_last_beam_flags & 5u) != 5u) || !laser_live) {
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

#ifndef SF_LEGACY_FIXED_VA
/* ============================================================================
 * HOOK 18: VkbLayoutHelper::ApplyHeadRelativeLayout
 * Replaces unique `bl VkbLayoutHelper::ApplyUserOffsetIfValid@plt`.
 * Scales up, lifts, and pulls closer the Virtual Keyboard in real-time via
 * `debug.aurahacks.{vkb_en, vkb_scale, vkb_y_off, vkb_z_off}`.
 * ============================================================================ */
__attribute__((section(".text.entry_vkb_layout"), used))
void aurahacks_vkb_apply_layout(void *vkb_helper, ImpTransformF *vkb_trs,
                                const ImpTransformF *head_trs, const void *scaler) {
    plt_vkb_apply_user_offset(vkb_helper, vkb_trs, head_trs, scaler);
    if (!vkb_trs) {
        return;
    }

    refresh_vkb_props(now_monotonic_ms());
    if (!g_vkb_en) {
        return;
    }

    /* Pull closer / push farther along head->VKB ray (clamped to [0.28m, 3.00m]) */
    if (head_trs && g_vkb_z_off != 0.0f) {
        float dx = vkb_trs->translation.x - head_trs->translation.x;
        float dy = vkb_trs->translation.y - head_trs->translation.y;
        float dz = vkb_trs->translation.z - head_trs->translation.z;
        float d2 = dx * dx + dy * dy + dz * dz;
        if (d2 > 1e-4f) {
            float dist = sqrtf_inline(d2);
            float new_dist = dist + g_vkb_z_off;
            if (new_dist < 0.28f) new_dist = 0.28f;
            if (new_dist > 3.00f) new_dist = 3.00f;
            float ratio = new_dist / dist;
            vkb_trs->translation.x = head_trs->translation.x + dx * ratio;
            vkb_trs->translation.y = head_trs->translation.y + dy * ratio;
            vkb_trs->translation.z = head_trs->translation.z + dz * ratio;
        }
    }

    /* Exact world-vertical lift (meters) */
    vkb_trs->translation.y += g_vkb_y_off;

    /* Scale VKB panel (fed directly into SystemPanelAnimator::ForceSetDistanceScaleMultiplier) */
    vkb_trs->scale.x *= g_vkb_scale;
    vkb_trs->scale.y *= g_vkb_scale;
    vkb_trs->scale.z *= g_vkb_scale;

    if (!g_vkb_logged) {
        g_vkb_logged = 1u;
        plt_log_print(ANDROID_LOG_INFO, "AuraHacksSF",
                      "vkb_layout v4.0 active: scale=%.2fx y_off=%+.2fm z_off=%+.2fm swype=%u",
                      (double)g_vkb_scale, (double)g_vkb_y_off, (double)g_vkb_z_off,
                      (unsigned)g_vkb_swype);
    }
}
#endif /* !SF_LEGACY_FIXED_VA */
