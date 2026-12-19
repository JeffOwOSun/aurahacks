/*
 * aura_inputd.c - Native Android XR Puck input daemon for XREAL Aura
 *
 * Runs under adb shell (uid=2000, groups=input,uhid). No root required.
 * Features:
 *  1. Exclusively grabs IQS9150 touchpad when custom_pad_enabled=1:
 *     - Palm rejection (touch_major & pressure filtering)
 *     - Bottom-left corner: Left Click (or press-drag)
 *     - Bottom-right corner: Right Click
 *     - Right edge strip: Vertical Scrollbar (smooth hi-res wheel)
 *     - Long press (>= 420ms stationary): Right Click (replaces stock long-press drag)
 *     - Tap-then-tap-and-hold: Drag (works seamlessly with Air Mouse + touchpad!)
 *     - Double-tap quick release: Double Click
 *     - 1-finger move in main area: fine cursor move; 2-finger swipe: V/H scroll
 *     - Streams live multitouch finger coordinates + gesture events to Android Overlay!
 *  2. Accepts 200Hz Air Mouse gyro delta packets from AuraService over localhost TCP
 *     and injects native kernel EV_REL mouse events via /dev/uinput.
 *  3. Exclusively grabs frames-virtual-keyboard when temple_hud_enabled=1:
 *     - Short-press MACRO_1 (code 353): cycles XREAL 3-mode HUD (Brightness/Dimming/Volume)
 *     - Long-press MACRO_1 (>= 550ms): forwards native Recenter to virtual frames keyboard
 *     - VOLUME_UP (225) / VOLUME_DOWN (224): adjusts active HUD mode (with auto-repeat)
 *     - MACRO_2 (139): forwarded 1:1 natively (All Apps / Camera / Gemini)
 *     - Supports injecting dimming step pulses via virtual 0x18d1:0x9410 keyboard.
 */

#define _GNU_SOURCE
#include <arpa/inet.h>
#include <ctype.h>
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <linux/input.h>
#include <linux/uinput.h>
#include <math.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <poll.h>
#include <pthread.h>
#include <signal.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/ioctl.h>
#include <sys/socket.h>
#include <sys/stat.h>
#include <sys/system_properties.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define SERVER_PORT 19837
#define BUMP_UDP_PORT 19840
#define LASER_UDP_PORT 19839
#define MAX_SLOTS 7
#define TP_MAX_X 1440.0f
#define TP_MAX_Y 2880.0f

// Frame virtual keyboard evdev keycodes (from Vendor_18d1_Product_9410.kl)
#define EV_FRAME_MACRO_2    139  // KEY_MENU -> MACRO_2 (Home)
#define EV_FRAME_VOL_DOWN   224  // KEY_BRIGHTNESSDOWN -> VOLUME_DOWN
#define EV_FRAME_VOL_UP     225  // KEY_BRIGHTNESSUP -> VOLUME_UP
#define EV_FRAME_MACRO_1    353  // KEY_SELECT -> MACRO_1 (Small X button)

// Gesture constants sent to overlay
#define GEST_NONE               0
#define GEST_LEFT_CLICK         1
#define GEST_RIGHT_CLICK        2
#define GEST_DOUBLE_CLICK       3
#define GEST_LONG_PRESS_RIGHT   4
#define GEST_DRAG_START         5
#define GEST_DRAG_END           6
#define GEST_SIDE_SCROLL        7
#define GEST_TWO_FINGER_SCROLL  8
#define GEST_PALM_REJECT        9
#define GEST_BOTTOM_LEFT_CLICK  10
#define GEST_BOTTOM_RIGHT_CLICK 11
#define GEST_BOTTOM_HSCROLL     12
#define GEST_RECENTER_CURSOR    13
#define GEST_AIR_MOUSE_TOGGLE   14
#define GEST_V2_SCROLL          15
#define GEST_FORCE_RIGHT_CLICK  16
#define GEST_FORCE_RECENTER     17
#define GEST_ROLL_ZOOM          18
#define GEST_WALK_SLEEP         19
#define GEST_WALK_WAKE          20

// Qualcomm PM8550B HV-LRA hardware primitives (verified from vendor.qti.hardware.vibrator.impl.so)
#define LRA_PRIM_CLICK       1
#define LRA_PRIM_THUD        2
#define LRA_PRIM_SPIN        3
#define LRA_PRIM_QUICK_RISE  4
#define LRA_PRIM_SLOW_RISE   5
#define LRA_PRIM_QUICK_FALL  6
#define LRA_PRIM_TICK        7
#define LRA_PRIM_LOW_TICK    8

// Semantic haptic events processed on dedicated non-blocking LRA worker thread
typedef enum {
    HAP_NONE = 0,
    HAP_CLICK,
    HAP_THUD,
    HAP_FORCE_RELEASE,
    HAP_DRAG_LOCK,
    HAP_DRAG_DROP,
    HAP_SCROLL_TICK,
    HAP_ZOOM_TICK,
    HAP_EDGE_BUMP,
    HAP_RECENTER,
    HAP_SLEEP,
    HAP_WAKE,
    HAP_TEST_DEMO,
} HapticKind;

// Clamp edge bitmask for visual viewport boundary overlay
#define CLAMP_LEFT   1
#define CLAMP_RIGHT  2
#define CLAMP_TOP    4
#define CLAMP_BOTTOM 8

static volatile sig_atomic_t g_running = 1;

static void handle_sig(int sig) {
    (void)sig;
    g_running = 0;
}

static int64_t now_ms(void) {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000LL + ts.tv_nsec / 1000000LL;
}

// Config (updatable live from Android app)
typedef struct {
    int custom_pad_enabled;      // 1 = grab IQS9150 & run custom gestures
    int input_v2;                // 1 = zone-free orthogonal Input v2 + Z-axis pressure; 0 = legacy zones
    int right_handed;            // 1 = right-weighted palm deadzone; 0 = left-handed mirror
    int air_mouse_enabled;       // 1 = accept GYRO packets
    int air_mouse_touch_clutch;  // 1 = air mouse only moves while >=1 valid finger on pad
    int temple_hud_enabled;      // 1 = grab frames-virtual-keyboard for 3-mode HUD
    int edge_deadzone;           // outer edge palm rejection margin in % (0..24, default 10)
    int palm_max_major;          // backup flat-palm major threshold (default 115)
    int palm_min_pressure;       // default 300 (0..65535)
    int long_press_ms;           // fallback long-press right-click when force_press disabled (default 420)
    float pad_sensitivity;       // default 1.15
    float scroll_sensitivity;    // default 1.0
    int invert_scroll;           // default 0 (natural vs traditional)
    int scroll_inertia;          // 1 = smooth kinetic fling momentum on release
    int viewport_clamp;          // 1 = fallback software REL clamp when SpaceFlinger FOV hook inactive
    int viewport_w;              // virtual viewport width in REL_X counts
    int viewport_h;              // virtual viewport height in REL_Y counts
    int head_follow_mode;        // 0 = off (world space)
    int haptics_enabled;         // 1 = direct PM8550B 233Hz HV-LRA tactile feedback
    int haptics_strength;        // 10..100% (default 75)
    int force_press_enabled;     // 1 = Z-axis pressure Level 2 (Instant Right-Click / Roll Crown Zoom)
    int force_abs_thresh;        // IQS9150 ABS_MT_PRESSURE threshold (default 3200, tunable live)
    float force_ratio;           // relative jump over touch baseline (default 1.32)
    int roll_zoom_enabled;       // 1 = Force-Hold + Wrist Roll -> Ratcheting Ctrl+Wheel Zoom
    int sf_fov_clamp;            // 1 = SpaceFlinger real optical FOV soft leash + 2D overshoot calibration
    int sf_fov_scale;            // 55..115% of optical FOV (default 88%)
    int laser_mode;              // 1 = True Absolute 3DoF Laser Pointer (GameRotationVector -> SpaceFlinger)
    int laser_beam;              // 1 = Render proximal hand-ray style fading 3D Vulkan laser beam
    float laser_sens;            // 3DoF laser angular scale (default 1.0 = exact 1:1 physical wrist angle)
} Config;

static Config g_cfg = {
    .custom_pad_enabled = 1,
    .input_v2 = 1,
    .right_handed = 1,
    .air_mouse_enabled = 1,
    .air_mouse_touch_clutch = 0,
    .temple_hud_enabled = 1,
    .edge_deadzone = 10,
    .palm_max_major = 115,
    .palm_min_pressure = 300,
    .long_press_ms = 420,
    .pad_sensitivity = 1.15f,
    .scroll_sensitivity = 1.0f,
    .invert_scroll = 0,
    .scroll_inertia = 1,
    .viewport_clamp = 1,
    .viewport_w = 2640,
    .viewport_h = 1620,
    .head_follow_mode = 0,
    .haptics_enabled = 1,
    .haptics_strength = 75,
    .force_press_enabled = 1,
    .force_abs_thresh = 3200,
    .force_ratio = 1.32f,
    .roll_zoom_enabled = 1,
    .sf_fov_clamp = 1,
    .sf_fov_scale = 88,
    .laser_mode = 1,
    .laser_beam = 1,
    .laser_sens = 1.0f,
};

// SpaceFlinger Hook 11/12 detection & activity-gated auto-sleep state
static bool g_sf_fov_hook_active = false;
static bool g_walk_sleeping = false;
static int64_t g_tap_freeze_until_ms = 0;

// ---------------- Direct Kernel PM8550B HV-LRA Haptic Engine (/dev/input/eventX) ----------------

typedef struct {
    HapticKind kind;
    float scale; // 0.1..1.0
} HapticReq;

#define HAP_QUEUE_CAP 12
static pthread_mutex_t g_hap_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_hap_cv = PTHREAD_COND_INITIALIZER;
static HapticReq g_hap_q[HAP_QUEUE_CAP];
static int g_hap_head = 0;
static int g_hap_tail = 0;
static int g_hap_count = 0;
static int g_lra_fd = -1;
static int64_t g_last_scroll_hap_ms = 0;
static int64_t g_last_edge_hap_ms = 0;

static int find_lra_haptics_device(void) {
    char path[64], name[128];
    for (int i = 0; i < 32; i++) {
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDWR | O_CLOEXEC);
        if (fd < 0) continue;
        memset(name, 0, sizeof(name));
        if (ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name) >= 0) {
            if (strstr(name, "qcom-hv-haptics") != NULL || strstr(name, "haptics") != NULL) {
                fprintf(stderr, "[aura_inputd] Found HV-LRA '%s' at %s\n", name, path);
                return fd;
            }
        }
        close(fd);
    }
    return -1;
}

static void lra_play_primitive_blocking(int fd, int prim_id, float scale) {
    if (fd < 0) return;
    float master = (float)g_cfg.haptics_strength / 100.0f;
    if (master < 0.05f) master = 0.05f;
    if (master > 1.0f) master = 1.0f;
    float eff_scale = scale * master;
    if (eff_scale < 0.05f) eff_scale = 0.05f;
    if (eff_scale > 1.0f) eff_scale = 1.0f;

    int amp_byte = (int)lroundf(eff_scale * 255.0f);
    if (amp_byte < 1) amp_byte = 1;
    if (amp_byte > 255) amp_byte = 255;
    int16_t mag = (int16_t)(0x3FFF + (amp_byte * 0x4000) / 255);
    int16_t custom[6] = { (int16_t)(prim_id | 0x8000), 0, 0, 0, 0, 0 };

    struct ff_effect eff;
    memset(&eff, 0, sizeof(eff));
    eff.type = FF_PERIODIC;
    eff.id = -1;
    eff.replay.length = 0;
    eff.replay.delay = 0;
    eff.u.periodic.waveform = FF_CUSTOM;
    eff.u.periodic.magnitude = mag;
    eff.u.periodic.custom_len = 6;
    eff.u.periodic.custom_data = custom;

    if (ioctl(fd, EVIOCSFF, &eff) < 0) {
        return;
    }
    struct input_event play;
    memset(&play, 0, sizeof(play));
    play.type = EV_FF;
    play.code = (uint16_t)eff.id;
    play.value = 1;
    ssize_t w = write(fd, &play, sizeof(play));
    (void)w;

    // Wait for hardware 8ms LRA waveform to finish cleanly before freeing the FF slot
    int wait_ms = (eff.replay.length > 0 && eff.replay.length < 80) ? (eff.replay.length + 6) : 14;
    usleep((useconds_t)(wait_ms * 1000));
    ioctl(fd, EVIOCRMFF, eff.id);
}

static void haptic_enqueue(HapticKind kind, float scale) {
    if (!g_cfg.haptics_enabled || g_lra_fd < 0 || kind == HAP_NONE) return;
    pthread_mutex_lock(&g_hap_mu);
    // Drop/coalesce noisy ticks if queue already has pending events so latency stays sub-ms
    if ((kind == HAP_SCROLL_TICK || kind == HAP_EDGE_BUMP) && g_hap_count >= 2) {
        pthread_mutex_unlock(&g_hap_mu);
        return;
    }
    if (g_hap_count >= HAP_QUEUE_CAP) {
        // Evict oldest item
        g_hap_head = (g_hap_head + 1) % HAP_QUEUE_CAP;
        g_hap_count--;
    }
    g_hap_q[g_hap_tail].kind = kind;
    g_hap_q[g_hap_tail].scale = scale;
    g_hap_tail = (g_hap_tail + 1) % HAP_QUEUE_CAP;
    g_hap_count++;
    pthread_cond_signal(&g_hap_cv);
    pthread_mutex_unlock(&g_hap_mu);
}

static void *haptic_worker_main(void *arg) {
    (void)arg;
    while (g_running) {
        pthread_mutex_lock(&g_hap_mu);
        while (g_running && g_hap_count == 0) {
            struct timespec ts;
            clock_gettime(CLOCK_REALTIME, &ts);
            ts.tv_sec += 1;
            pthread_cond_timedwait(&g_hap_cv, &g_hap_mu, &ts);
        }
        if (!g_running) {
            pthread_mutex_unlock(&g_hap_mu);
            break;
        }
        HapticReq req = g_hap_q[g_hap_head];
        g_hap_head = (g_hap_head + 1) % HAP_QUEUE_CAP;
        g_hap_count--;
        pthread_mutex_unlock(&g_hap_mu);

        if (g_lra_fd < 0) continue;
        switch (req.kind) {
            case HAP_CLICK:
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_CLICK, req.scale);
                break;
            case HAP_THUD:
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_THUD, req.scale);
                break;
            case HAP_FORCE_RELEASE:
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_CLICK, req.scale);
                break;
            case HAP_DRAG_LOCK:
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_QUICK_RISE, req.scale);
                break;
            case HAP_DRAG_DROP:
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_QUICK_FALL, req.scale);
                break;
            case HAP_SCROLL_TICK:
            case HAP_ZOOM_TICK:
            case HAP_EDGE_BUMP:
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_LOW_TICK, req.scale);
                break;
            case HAP_RECENTER:
                // Signature double-pulse: crisp QUICK_RISE -> 42ms -> CLICK
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_QUICK_RISE, 0.85f);
                usleep(42000);
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_CLICK, 0.90f);
                break;
            case HAP_SLEEP:
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_QUICK_FALL, 0.70f);
                break;
            case HAP_WAKE:
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_QUICK_RISE, 0.78f);
                break;
            case HAP_TEST_DEMO:
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_LOW_TICK, 0.45f);
                usleep(75000);
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_CLICK, 0.70f);
                usleep(95000);
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_THUD, 0.90f);
                usleep(115000);
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_QUICK_RISE, 0.85f);
                usleep(42000);
                lra_play_primitive_blocking(g_lra_fd, LRA_PRIM_CLICK, 0.90f);
                break;
            default:
                break;
        }
    }
    return NULL;
}

static bool detect_sf_laser_udp_bound(void) {
    FILE *fp = fopen("/proc/net/udp", "r");
    if (!fp) return false;
    char line[256];
    bool found = false;
    while (fgets(line, sizeof(line), fp)) {
        // Local address column ends with ":4D7F" (19839)
        if (strstr(line, ":4D7F ") != NULL) {
            found = true;
            break;
        }
    }
    fclose(fp);
    return found;
}

static int read_module_version_code(const char *prop_path) {
    FILE *mp = fopen(prop_path, "r");
    if (!mp) return 0;
    int vcode = 0;
    char line[256];
    while (fgets(line, sizeof(line), mp)) {
        if (strncmp(line, "versionCode=", 12) == 0) {
            vcode = atoi(line + 12);
            break;
        }
    }
    fclose(mp);
    return vcode;
}

static int detect_sf_mod_version(void) {
    bool mounted = false;
    FILE *fp = fopen("/proc/mounts", "r");
    if (fp) {
        char line[512];
        while (fgets(line, sizeof(line), fp)) {
            if (strstr(line, "libspaceflinger_jni_vulkan.so") != NULL) {
                mounted = true;
                break;
            }
        }
        fclose(fp);
    }
    if (!mounted) return 0;
    static const char *const kModProps[] = {
        "/data/adb/modules/aurahacks_suite/module.prop",
        "/data/adb/modules/xreal_aurahacks_suite/module.prop",
        "/data/adb/modules/aura_spatial_mouse/module.prop",
        "/data/adb/modules/aura_curved_panels/module.prop",
        "/data/adb/modules/xreal_spaceflinger_mods/module.prop",
    };
    for (size_t i = 0; i < sizeof(kModProps) / sizeof(kModProps[0]); i++) {
        int vc = read_module_version_code(kModProps[i]);
        if (vc > 0) return vc;
    }
    if (access("/data/adb/aurahacks/aurahacks-patcher", X_OK) == 0 ||
        access("/data/adb/aurahacks/patch_status.json", R_OK) == 0) {
        return 400;
    }
    return 0;
}

static bool detect_sf_fov_hook_active(void) {
    return detect_sf_mod_version() >= 300;
}

static bool detect_sf_laser_capable(void) {
    // SpaceFlinger v3.2+ (versionCode >= 320) hooks AXRIF directly and binds UDP 19839
    // on the first OpenXR frame once the glasses turn ON. Accept v3.2+ even while the
    // display is asleep at boot/restart so laser_mode=1 is never downgraded to 0!
    return detect_sf_laser_udp_bound() || (detect_sf_mod_version() >= 320);
}

static void panel_prop_set(const char *key, const char *val);

static void sync_sf_fov_props(void) {
    char s_en[8], s_sc[16], s_lm[8], s_lb[8], s_rh[8], s_ls[16];
    snprintf(s_en, sizeof(s_en), "%d", g_cfg.sf_fov_clamp ? 1 : 0);
    snprintf(s_sc, sizeof(s_sc), "%d", g_cfg.sf_fov_scale);
    snprintf(s_lm, sizeof(s_lm), "%d", g_cfg.laser_mode ? 1 : 0);
    snprintf(s_lb, sizeof(s_lb), "%d", g_cfg.laser_beam ? 1 : 0);
    snprintf(s_rh, sizeof(s_rh), "%d", g_cfg.right_handed ? 1 : 0);
    snprintf(s_ls, sizeof(s_ls), "%.2f", g_cfg.laser_sens);
    panel_prop_set("debug.aurahacks.fov_clamp", s_en);
    panel_prop_set("debug.aurahacks.fov_scale", s_sc);
    panel_prop_set("debug.aurahacks.laser_mode", s_lm);
    panel_prop_set("debug.aurahacks.laser_beam", s_lb);
    panel_prop_set("debug.aurahacks.laser_hand", s_rh);
    panel_prop_set("debug.aurahacks.laser_sens", s_ls);
}

// 28-byte wire packet sent over loopback UDP 127.0.0.1:19839 to SpaceFlinger Hook 10/11/12
typedef struct {
    uint32_t magic;      // 0x4C415352 ('LASR')
    float yaw_rad;       // absolute Puck horizontal yaw (+right)
    float pitch_rad;     // absolute gravity-locked Puck pitch (+up)
    float sens;          // angular multiplier (1.0 = true 1:1 physical wrist angle)
    uint32_t flags;      // bit0=active, bit1=right_hand, bit2=show_beam, bit3=dragging, bit4=force_held, bit5=touch_swipe
    float swipe_dx;      // direct touchscreen finger-swipe X offset (px)
    float swipe_dy;      // direct touchscreen finger-swipe Y offset (px)
} LaserPosePkt;

static int g_laser_udp_fd = -1;
static int g_laser_wake_sign = 1;
static bool g_laser_active_state = false;
static float g_last_laser_yaw = 0.0f;
static float g_last_laser_pitch = 0.0f;
static bool g_touch_swipe_active = false;
static int g_touch_swipe_start_x = 0;
static int g_touch_swipe_start_y = 0;
static float g_touch_swipe_dx = 0.0f;
static float g_touch_swipe_dy = 0.0f;
static float g_drag_depth_m = 0.0f;
static int g_drag_roll_dead_mdeg = 0;
static int g_drag_tick_acc_mdeg = 0;
static bool g_on_reform_handle = false;
static int64_t g_on_reform_handle_ms = 0;
static float g_aim_lock_yaw = 0.0f;
static float g_aim_lock_pitch = 0.0f;
static int64_t g_aim_lock_state_ms = 0;
static bool g_aim_lock_broken = false;
static void send_laser_pose_udp(float yaw_rad, float pitch_rad, bool active, bool wake_mouse);
static bool is_hovering_wired_mirror(int64_t now);
static void wm_hid_emit_right_click(void);
static void wm_hid_emit_scroll(int sv, int sh, int64_t now);

static float wrap_pi_f(float a) {
    while (a > 3.14159265f) a -= 6.28318531f;
    while (a < -3.14159265f) a += 6.28318531f;
    return a;
}

static bool is_on_reform_handle(int64_t now) {
    return g_on_reform_handle && g_on_reform_handle_ms > 0 && (now - g_on_reform_handle_ms) < 400;
}

// Hand-gesture suppression lock state (keeps MOUSE mode continuously armed against idle hand takeover)
static bool g_hand_disabled = false;
static int64_t g_last_mouse_ev_ms = 0;
static int g_keepalive_phase = 0;

// Virtual viewport cursor position for over-tilt clamping & calibration
static float g_cur_x = 0.0f;
static float g_cur_y = 0.0f;
static int g_clamp_mask = 0;
static int64_t g_last_vp_send_ms = 0;

static void send_client_line(const char *line);

static void send_viewport_frame(int64_t now, bool force) {
    if (!force && (now - g_last_vp_send_ms) < 16) return; // ~60Hz cap
    g_last_vp_send_ms = now;
    char buf[160];
    snprintf(buf, sizeof(buf), "V %d %d %d %d %d %d\n",
             (int)lroundf(g_cur_x), (int)lroundf(g_cur_y),
             g_cfg.viewport_w, g_cfg.viewport_h,
             g_clamp_mask, g_cfg.viewport_clamp ? 1 : 0);
    send_client_line(buf);
}

// Uinput fds
static int g_umouse_fd = -1;
static int g_ukbd_fd = -1;
static int g_uzoom_fd = -1;      // Dedicated clean uinput keyboard for KEY_LEFTCTRL (Roll Crown Zoom)

// Input device fds
static int g_tp_fd = -1;
static int g_kb_fd = -1;
static bool g_tp_grabbed = false;
static bool g_kb_grabbed = false;

// Client TCP socket & SpaceFlinger edge-bump UDP socket
static int g_srv_fd = -1;
static int g_cli_fd = -1;
static int g_bump_fd = -1;

static void uinput_emit(int fd, uint16_t type, uint16_t code, int32_t val) {
    if (fd < 0) return;
    struct input_event ev;
    memset(&ev, 0, sizeof(ev));
    ev.type = type;
    ev.code = code;
    ev.value = val;
    ssize_t r = write(fd, &ev, sizeof(ev));
    (void)r;
}

static void uinput_sync(int fd) {
    uinput_emit(fd, EV_SYN, SYN_REPORT, 0);
}

static void mouse_move_raw(int dx, int dy) {
    if (dx == 0 && dy == 0) return;
    if (dx != 0) uinput_emit(g_umouse_fd, EV_REL, REL_X, dx);
    if (dy != 0) uinput_emit(g_umouse_fd, EV_REL, REL_Y, dy);
    uinput_sync(g_umouse_fd);
    g_last_mouse_ev_ms = now_ms();
}

static void mouse_move(int dx, int dy) {
    if (dx == 0 && dy == 0) return;
    int64_t now = now_ms();
    // When SpaceFlinger Hook 5 real optical FOV soft leash is active, pass raw deltas through
    // so SpaceFlinger's exact 6DoF-immune frustum clamp handles overshoot discard & edge bumps!
    bool use_soft_clamp = (g_cfg.viewport_clamp != 0) && !(g_cfg.sf_fov_clamp && g_sf_fov_hook_active);
    if (use_soft_clamp) {
        float half_w = (float)g_cfg.viewport_w * 0.5f;
        float half_h = (float)g_cfg.viewport_h * 0.5f;
        float nx = g_cur_x + (float)dx;
        float ny = g_cur_y + (float)dy;
        int mask = 0;
        if (nx <= -half_w) { nx = -half_w; mask |= CLAMP_LEFT; }
        if (nx >=  half_w) { nx =  half_w; mask |= CLAMP_RIGHT; }
        if (ny <= -half_h) { ny = -half_h; mask |= CLAMP_TOP; }
        if (ny >=  half_h) { ny =  half_h; mask |= CLAMP_BOTTOM; }
        int prev_mask = g_clamp_mask;
        g_clamp_mask = mask;
        if (mask != 0 && prev_mask == 0 && (now - g_last_edge_hap_ms) >= 180) {
            g_last_edge_hap_ms = now;
            haptic_enqueue(HAP_EDGE_BUMP, 0.30f);
        }
        int ex = (int)lroundf(nx - g_cur_x);
        int ey = (int)lroundf(ny - g_cur_y);
        g_cur_x += (float)ex;
        g_cur_y += (float)ey;
        if (ex != 0 || ey != 0) {
            mouse_move_raw(ex, ey);
        }
        send_viewport_frame(now, mask != 0);
    } else {
        g_cur_x += (float)dx;
        g_cur_y += (float)dy;
        g_clamp_mask = 0;
        mouse_move_raw(dx, dy);
        send_viewport_frame(now, false);
    }
}

static void handle_head_delta(int hdx, int hdy) {
    if (hdx == 0 && hdy == 0) return;
    if (g_cfg.head_follow_mode == 0) return;
    int64_t now = now_ms();
    if (g_cfg.head_follow_mode == 1) {
        // 1:1 Eye-locked mode: carry world-space XR mouse cursor along with head rotation!
        // Virtual eye-space position (g_cur_x, g_cur_y) remains unchanged relative to eyes!
        mouse_move_raw(hdx, hdy);
    } else if (g_cfg.head_follow_mode == 2) {
        // Edge-drag mode: cursor stays steady in world while inside eye box;
        // once head turns far enough to touch edge, drag cursor along with eye boundary!
        float half_w = (float)g_cfg.viewport_w * 0.5f;
        float half_h = (float)g_cfg.viewport_h * 0.5f;
        float nx = g_cur_x - (float)hdx;
        float ny = g_cur_y - (float)hdy;
        int drag_x = 0, drag_y = 0;
        int mask = 0;
        if (nx < -half_w) { drag_x = (int)lroundf(-half_w - nx); nx = -half_w; mask |= CLAMP_LEFT; }
        if (nx >  half_w) { drag_x = (int)lroundf( half_w - nx); nx =  half_w; mask |= CLAMP_RIGHT; }
        if (ny < -half_h) { drag_y = (int)lroundf(-half_h - ny); ny = -half_h; mask |= CLAMP_TOP; }
        if (ny >  half_h) { drag_y = (int)lroundf( half_h - ny); ny =  half_h; mask |= CLAMP_BOTTOM; }
        g_cur_x = nx;
        g_cur_y = ny;
        g_clamp_mask = mask;
        if (drag_x != 0 || drag_y != 0) {
            mouse_move_raw(drag_x, drag_y);
        }
        send_viewport_frame(now, mask != 0);
    }
}

static void run_shell_bg(const char *cmd) {
    pid_t pid = fork();
    if (pid == 0) {
        pid_t gp = fork();
        if (gp == 0) {
            int dn = open("/dev/null", O_RDWR);
            if (dn >= 0) {
                dup2(dn, 0);
                dup2(dn, 1);
                dup2(dn, 2);
                if (dn > 2) close(dn);
            }
            execl("/system/bin/sh", "sh", "-c", cmd, (char *)NULL);
            _exit(127);
        }
        _exit(0);
    } else if (pid > 0) {
        int st = 0;
        while (waitpid(pid, &st, 0) < 0 && errno == EINTR) {}
    }
}

static void mouse_button(uint16_t btn, int down) {
    uinput_emit(g_umouse_fd, EV_KEY, btn, down ? 1 : 0);
    uinput_sync(g_umouse_fd);
    g_last_mouse_ev_ms = now_ms();
}

static void mouse_click(uint16_t btn) {
    mouse_button(btn, 1);
    usleep(28000);
    mouse_button(btn, 0);
}

static void emit_right_click(int64_t now) {
    if (is_hovering_wired_mirror(now)) {
        // Send Report ID 2 right-click directly to /dev/hidg0 (skip uinput BTN_RIGHT so
        // Android never converts Right-Click into KEYCODE_BACK that closes WiredMirror!)
        wm_hid_emit_right_click();
        return;
    }
    mouse_button(BTN_RIGHT, 1);
    usleep(36000);
    mouse_button(BTN_RIGHT, 0);
}

static void mouse_wheel_ex(int v_hi, int h_hi, bool emit_haptic, float speed_hint) {
    if (v_hi == 0 && h_hi == 0) return;
    static int v_acc = 0, h_acc = 0;
    static int hap_acc = 0;
    if (v_hi != 0) {
        uinput_emit(g_umouse_fd, EV_REL, REL_WHEEL_HI_RES, v_hi);
        v_acc += v_hi;
        while (v_acc >= 120) {
            uinput_emit(g_umouse_fd, EV_REL, REL_WHEEL, 1);
            v_acc -= 120;
        }
        while (v_acc <= -120) {
            uinput_emit(g_umouse_fd, EV_REL, REL_WHEEL, -1);
            v_acc += 120;
        }
    }
    if (h_hi != 0) {
        uinput_emit(g_umouse_fd, EV_REL, REL_HWHEEL_HI_RES, h_hi);
        h_acc += h_hi;
        while (h_acc >= 120) {
            uinput_emit(g_umouse_fd, EV_REL, REL_HWHEEL, 1);
            h_acc -= 120;
        }
        while (h_acc <= -120) {
            uinput_emit(g_umouse_fd, EV_REL, REL_HWHEEL, -1);
            h_acc += 120;
        }
    }
    uinput_sync(g_umouse_fd);
    int64_t now = now_ms();
    g_last_mouse_ev_ms = now;

    if (is_hovering_wired_mirror(now)) {
        static int wm_v_acc = 0, wm_h_acc = 0;
        wm_v_acc += v_hi;
        wm_h_acc += h_hi;
        int sv = wm_v_acc / 40;
        int sh = wm_h_acc / 40;
        if (sv != 0 || sh != 0) {
            wm_v_acc -= sv * 40;
            wm_h_acc -= sh * 40;
            if (sv > 127) sv = 127; else if (sv < -127) sv = -127;
            if (sh > 127) sh = 127; else if (sh < -127) sh = -127;
            wm_hid_emit_scroll(sv, sh, now);
        }
    }

    if (emit_haptic) {
        hap_acc += abs(v_hi) + abs(h_hi);
        if (hap_acc >= 90 && (now - g_last_scroll_hap_ms) >= 30) {
            hap_acc = 0;
            g_last_scroll_hap_ms = now;
            float sc = 0.22f + speed_hint * 0.26f;
            if (sc < 0.18f) sc = 0.18f;
            if (sc > 0.50f) sc = 0.50f;
            haptic_enqueue(HAP_SCROLL_TICK, sc);
        }
    }
}

static void mouse_wheel(int v_hi, int h_hi) {
    mouse_wheel_ex(v_hi, h_hi, true, 0.55f);
}

static bool g_zoom_ctrl_held = false;

static void set_zoom_ctrl(bool down) {
    if (g_zoom_ctrl_held == down) return;
    g_zoom_ctrl_held = down;
    if (g_uzoom_fd >= 0) {
        uinput_emit(g_uzoom_fd, EV_KEY, KEY_LEFTCTRL, down ? 1 : 0);
        uinput_sync(g_uzoom_fd);
    }
}

static void emit_zoom_step(int dir) {
    if (dir == 0) return;
    set_zoom_ctrl(true);
    // Crisp 1-detent Ctrl + Wheel step (works in Chrome, Desktop/WiredMirror, Android XR apps)
    uinput_emit(g_umouse_fd, EV_REL, REL_WHEEL, dir > 0 ? 1 : -1);
    uinput_emit(g_umouse_fd, EV_REL, REL_WHEEL_HI_RES, dir > 0 ? 120 : -120);
    uinput_sync(g_umouse_fd);
    g_last_mouse_ev_ms = now_ms();
    haptic_enqueue(HAP_ZOOM_TICK, 0.45f);
}

static void ukbd_key(uint16_t code, int val) {
    uinput_emit(g_ukbd_fd, EV_KEY, code, val);
    uinput_sync(g_ukbd_fd);
}

static int setup_uinput_mouse(void) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        perror("open /dev/uinput (mouse)");
        return -1;
    }
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_KEYBIT, BTN_LEFT);
    ioctl(fd, UI_SET_KEYBIT, BTN_RIGHT);
    ioctl(fd, UI_SET_KEYBIT, BTN_MIDDLE);

    ioctl(fd, UI_SET_EVBIT, EV_REL);
    ioctl(fd, UI_SET_RELBIT, REL_X);
    ioctl(fd, UI_SET_RELBIT, REL_Y);
    ioctl(fd, UI_SET_RELBIT, REL_WHEEL);
    ioctl(fd, UI_SET_RELBIT, REL_HWHEEL);
    ioctl(fd, UI_SET_RELBIT, REL_WHEEL_HI_RES);
    ioctl(fd, UI_SET_RELBIT, REL_HWHEEL_HI_RES);

    struct uinput_setup us;
    memset(&us, 0, sizeof(us));
    us.id.bustype = BUS_USB;
    us.id.vendor = 0x18d1;
    us.id.product = 0x9499;
    us.id.version = 1;
    snprintf(us.name, sizeof(us.name), "AuraHacks AirMouse");

    if (ioctl(fd, UI_DEV_SETUP, &us) < 0 || ioctl(fd, UI_DEV_CREATE) < 0) {
        perror("UI_DEV_CREATE mouse");
        close(fd);
        return -1;
    }
    return fd;
}

static int setup_uinput_kbd(void) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        perror("open /dev/uinput (kbd)");
        return -1;
    }
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_KEYBIT, EV_FRAME_MACRO_1);
    ioctl(fd, UI_SET_KEYBIT, EV_FRAME_MACRO_2);
    ioctl(fd, UI_SET_KEYBIT, EV_FRAME_VOL_UP);
    ioctl(fd, UI_SET_KEYBIT, EV_FRAME_VOL_DOWN);
    ioctl(fd, UI_SET_KEYBIT, KEY_VOLUMEUP);
    ioctl(fd, UI_SET_KEYBIT, KEY_VOLUMEDOWN);

    // Match Vendor_18d1_Product_9410.kl so Android maps 353->MACRO_1, 139->MACRO_2, 224/225->VOL
    struct uinput_setup us;
    memset(&us, 0, sizeof(us));
    us.id.bustype = BUS_USB;
    us.id.vendor = 0x18d1;
    us.id.product = 0x9410;
    us.id.version = 1;
    snprintf(us.name, sizeof(us.name), "AuraHacks FramesBridge");

    if (ioctl(fd, UI_DEV_SETUP, &us) < 0 || ioctl(fd, UI_DEV_CREATE) < 0) {
        perror("UI_DEV_CREATE kbd");
        close(fd);
        return -1;
    }
    return fd;
}

static int setup_uinput_zoom_kbd(void) {
    int fd = open("/dev/uinput", O_WRONLY | O_NONBLOCK);
    if (fd < 0) {
        perror("open /dev/uinput (zoom_kbd)");
        return -1;
    }
    ioctl(fd, UI_SET_EVBIT, EV_KEY);
    ioctl(fd, UI_SET_KEYBIT, KEY_LEFTCTRL);
    ioctl(fd, UI_SET_KEYBIT, KEY_EQUAL);
    ioctl(fd, UI_SET_KEYBIT, KEY_MINUS);

    struct uinput_setup us;
    memset(&us, 0, sizeof(us));
    us.id.bustype = BUS_USB;
    us.id.vendor = 0x18d1;
    us.id.product = 0x949a;
    us.id.version = 1;
    snprintf(us.name, sizeof(us.name), "AuraHacks ZoomMod");

    if (ioctl(fd, UI_DEV_SETUP, &us) < 0 || ioctl(fd, UI_DEV_CREATE) < 0) {
        perror("UI_DEV_CREATE zoom_kbd");
        close(fd);
        return -1;
    }
    return fd;
}

static int find_input_device(const char *target_name) {
    char path[64], name[128];
    for (int i = 0; i < 32; i++) {
        snprintf(path, sizeof(path), "/dev/input/event%d", i);
        int fd = open(path, O_RDONLY | O_NONBLOCK);
        if (fd < 0) continue;
        memset(name, 0, sizeof(name));
        if (ioctl(fd, EVIOCGNAME(sizeof(name) - 1), name) >= 0) {
            if (strcmp(name, target_name) == 0) {
                fprintf(stderr, "[aura_inputd] Found '%s' at %s\n", target_name, path);
                return fd;
            }
        }
        close(fd);
    }
    return -1;
}

static void update_grabs(void) {
    if (g_tp_fd >= 0) {
        bool want = (g_cfg.custom_pad_enabled != 0);
        if (want && !g_tp_grabbed) {
            if (ioctl(g_tp_fd, EVIOCGRAB, 1) == 0) {
                g_tp_grabbed = true;
                fprintf(stderr, "[aura_inputd] Grabbed IQS9150 touchpad\n");
            }
        } else if (!want && g_tp_grabbed) {
            ioctl(g_tp_fd, EVIOCGRAB, 0);
            g_tp_grabbed = false;
            fprintf(stderr, "[aura_inputd] Released IQS9150 touchpad\n");
        }
    }
    if (g_kb_fd >= 0) {
        bool want = (g_cfg.temple_hud_enabled != 0);
        if (want && !g_kb_grabbed) {
            if (ioctl(g_kb_fd, EVIOCGRAB, 1) == 0) {
                g_kb_grabbed = true;
                fprintf(stderr, "[aura_inputd] Grabbed frames-virtual-keyboard\n");
            }
        } else if (!want && g_kb_grabbed) {
            ioctl(g_kb_fd, EVIOCGRAB, 0);
            g_kb_grabbed = false;
            fprintf(stderr, "[aura_inputd] Released frames-virtual-keyboard\n");
        }
    }
}

static pthread_mutex_t g_cli_mu = PTHREAD_MUTEX_INITIALIZER;

static void send_client_line(const char *line) {
    pthread_mutex_lock(&g_cli_mu);
    if (g_cli_fd >= 0) {
        size_t len = strlen(line);
        ssize_t w = send(g_cli_fd, line, len, MSG_NOSIGNAL | MSG_DONTWAIT);
        if (w < 0 && errno != EAGAIN && errno != EWOULDBLOCK) {
            close(g_cli_fd);
            g_cli_fd = -1;
        }
    }
    pthread_mutex_unlock(&g_cli_mu);
}

static void send_client_line_reliable(const char *line) {
    size_t len = strlen(line);
    size_t sent = 0;
    int retries = 0;
    while (sent < len && retries < 100) {
        pthread_mutex_lock(&g_cli_mu);
        if (g_cli_fd < 0) {
            pthread_mutex_unlock(&g_cli_mu);
            return;
        }
        ssize_t w = send(g_cli_fd, line + sent, len - sent, MSG_NOSIGNAL | MSG_DONTWAIT);
        if (w > 0) {
            sent += (size_t)w;
            while (sent < len && retries < 100) {
                usleep(1000);
                retries++;
                w = send(g_cli_fd, line + sent, len - sent, MSG_NOSIGNAL | MSG_DONTWAIT);
                if (w > 0) {
                    sent += (size_t)w;
                } else if (w < 0 && (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR)) {
                    continue;
                } else {
                    close(g_cli_fd);
                    g_cli_fd = -1;
                    break;
                }
            }
            pthread_mutex_unlock(&g_cli_mu);
            return;
        }
        if (w < 0 && (errno == EAGAIN || errno == EWOULDBLOCK || errno == EINTR)) {
            pthread_mutex_unlock(&g_cli_mu);
            usleep(2000);
            retries++;
            continue;
        }
        close(g_cli_fd);
        g_cli_fd = -1;
        pthread_mutex_unlock(&g_cli_mu);
        return;
    }
}

static void send_gesture_event(int gest_id, const char *label) {
    char buf[128];
    snprintf(buf, sizeof(buf), "G %d %s\n", gest_id, label);
    send_client_line(buf);
}

// ---------------- Touchpad State Machine ----------------

typedef struct {
    int tracking_id;
    int x;
    int y;
    int start_x;
    int start_y;
    int last_x;
    int last_y;
    int pressure;
    int max_pressure;
    int major;
    int64_t down_time;
    bool active;
    bool just_down;
    bool is_palm;
} Slot;

typedef enum {
    TP_IDLE = 0,
    TP_SINGLE_CANDIDATE,     // 1 finger down in main area (could be tap, force-click, or slide)
    TP_BOTTOM_LEFT,          // 1 finger down in bottom-left zone (legacy)
    TP_BOTTOM_RIGHT,         // 1 finger down in bottom-right zone (legacy)
    TP_SIDE_SCROLL,          // 1 finger down in right side scrollbar (legacy)
    TP_MOVE,                 // 1 finger moving cursor in main area
    TP_LONG_PRESS_FIRED,     // one-shot action fired; ignore until lift
    TP_DOUBLE_TAP_CANDIDATE, // 2nd tap landed within window -> drag on move/hold, or double-click on quick lift
    TP_DRAGGING,             // BTN_LEFT held down! Air mouse & pad both drag!
    TP_TWO_FINGER_SCROLL,    // 2 fingers scrolling
    TP_BOTTOM_HSCROLL,       // 1 finger horizontal scroll along very bottom strip (legacy)
    TP_AIR_TOGGLE,           // 1 finger down in top-left Air Mouse toggle zone (legacy)
    TP_V2_SCROLL,            // Input v2: 1-finger direct 2D V+H scroll while Air Mouse ON
    TP_FORCE_HELD,           // Input v2: Level 2 Z-axis Force-Click held (cursor frozen)
    TP_FORCE_ZOOM,           // Input v2: Level 2 Force-Hold + Wrist Roll Digital Crown Zoom
    TP_FORCE_RELEASED,       // Input v2: lightened from Level 2 back to Level 1 (ratchet-ready, no click on lift)
} TpState;

static Slot g_slots[MAX_SLOTS];
static int g_cur_slot = 0;
static TpState g_tp_state = TP_IDLE;
static int g_primary_slot = -1;
static bool g_left_btn_held = false;
static int64_t g_state_start_ms = 0;

// Pending single tap (waiting briefly to distinguish single-tap vs tap-then-tap-and-drag)
static bool g_pending_tap = false;
static int64_t g_pending_tap_time = 0;
static int g_pending_tap_x = 0;
static int g_pending_tap_y = 0;
static int64_t g_last_tap_time = 0;
static int g_last_tap_x = 0;
static int g_last_tap_y = 0;
static bool g_double_tap_first_fired = false;

// Input v2 Level 2 Z-axis Force-Press & Ratcheting Wrist Roll Zoom state
static float g_force_base = 0.0f;
static int g_force_base_n = 0;
static int64_t g_force_over_since_ms = 0;
static int64_t g_force_enter_ms = 0;
static int g_force_enter_thresh = 3200;
static int g_roll_acc_mdeg = 0;
static bool g_two_tap_armed = false;
static int64_t g_two_down_ms = 0;
static float g_two_start_x = 0.0f, g_two_start_y = 0.0f;

// Fractional accumulators for smooth cursor & scrolling
static float g_move_acc_x = 0.0f, g_move_acc_y = 0.0f;
static float g_scroll_acc_v = 0.0f, g_scroll_acc_h = 0.0f;
static float g_two_last_x = 0.0f, g_two_last_y = 0.0f;
static int g_cand_air_dx = 0, g_cand_air_dy = 0;

// Kinetic scroll inertia (fling momentum)
static float g_fling_vel_v = 0.0f;
static float g_fling_vel_h = 0.0f;
static float g_fling_acc_v = 0.0f;
static float g_fling_acc_h = 0.0f;
static bool g_fling_active = false;
static int64_t g_last_scroll_move_ms = 0;
static int64_t g_prev_scroll_sample_ms = 0;

static int64_t g_last_overlay_send_ms = 0;

static void stop_scroll_fling(void) {
    g_fling_active = false;
    g_fling_vel_v = 0.0f;
    g_fling_vel_h = 0.0f;
    g_fling_acc_v = 0.0f;
    g_fling_acc_h = 0.0f;
}

static void record_scroll_velocity(int64_t now, float dv, float dh) {
    if (dv == 0.0f && dh == 0.0f) return;
    int64_t dt = (g_prev_scroll_sample_ms > 0) ? (now - g_prev_scroll_sample_ms) : 16;
    if (dt < 4) dt = 4;
    if (dt > 80) dt = 16;
    g_prev_scroll_sample_ms = now;
    g_last_scroll_move_ms = now;

    // Normalize instantaneous velocity to hi-res wheel units per 16ms frame
    float scale = 16.0f / (float)dt;
    float inst_v = dv * scale;
    float inst_h = dh * scale;
    if (inst_v > 260.0f) inst_v = 260.0f;
    if (inst_v < -260.0f) inst_v = -260.0f;
    if (inst_h > 260.0f) inst_h = 260.0f;
    if (inst_h < -260.0f) inst_h = -260.0f;

    g_fling_vel_v = 0.55f * g_fling_vel_v + 0.45f * inst_v;
    g_fling_vel_h = 0.55f * g_fling_vel_h + 0.45f * inst_h;
}

static void release_drag_if_held(void) {
    g_drag_depth_m = 0.0f;
    g_drag_roll_dead_mdeg = 0;
    g_drag_tick_acc_mdeg = 0;
    if (g_left_btn_held) {
        mouse_button(BTN_LEFT, 0);
        g_left_btn_held = false;
        haptic_enqueue(HAP_DRAG_DROP, 0.55f);
        send_gesture_event(GEST_DRAG_END, "拖动结束");
        if (g_laser_active_state && g_cfg.laser_mode) {
            send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, true, false);
        }
    }
    if (g_zoom_ctrl_held) {
        set_zoom_ctrl(false);
    }
}

static void get_deadzone_margins(float *dz_l, float *dz_r, float *dz_y) {
    float d = (g_cfg.edge_deadzone > 0) ? (g_cfg.edge_deadzone / 100.0f) : 0.0f;
    if (d > 0.25f) d = 0.25f;
    if (g_cfg.input_v2) {
        // Ergonomic handed palm deadzone: wider on the thumb-base (thenar) side, narrow on reach side
        if (g_cfg.right_handed) {
            *dz_r = d;
            *dz_l = d * 0.35f;
        } else {
            *dz_l = d;
            *dz_r = d * 0.35f;
        }
        *dz_y = d * 0.45f;
    } else {
        *dz_l = d;
        *dz_r = d * 0.50f;
        *dz_y = d * 0.45f;
    }
}

static int current_force_thresh(void) {
    int eff = g_cfg.force_abs_thresh;
    if (eff < 600) eff = 600;
    if (g_force_base > 200.0f) {
        int rel = (int)(g_force_base * g_cfg.force_ratio);
        int max_rel = eff + 600;
        if (rel > max_rel) rel = max_rel;
        if (rel > eff) eff = rel;
    }
    return eff;
}

static void send_touch_overlay_frame(int64_t now, bool force);

static void enter_dragging(int64_t now, const char *label) {
    g_pending_tap = false;
    g_last_tap_time = 0;
    g_double_tap_first_fired = false;
    g_drag_depth_m = 0.0f;
    g_drag_roll_dead_mdeg = 0;
    g_drag_tick_acc_mdeg = 0;
    mouse_button(BTN_LEFT, 1);
    g_left_btn_held = true;
    g_tp_state = TP_DRAGGING;
    haptic_enqueue(HAP_DRAG_LOCK, 0.72f);
    send_gesture_event(GEST_DRAG_START, label);
    send_touch_overlay_frame(now, true);
    if (g_laser_active_state && g_cfg.laser_mode) {
        send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, true, false);
    }
}

static void enter_force_held(int64_t now, int thresh) {
    g_last_tap_time = 0;
    g_tp_state = TP_FORCE_HELD;
    g_force_enter_ms = now;
    g_force_enter_thresh = thresh;
    g_force_over_since_ms = 0;
    g_roll_acc_mdeg = 0;
    haptic_enqueue(HAP_THUD, 0.85f);
    send_touch_overlay_frame(now, true);
}

static void finish_force_level2(int64_t now, bool finger_still_down) {
    bool was_zoom = (g_tp_state == TP_FORCE_ZOOM);
    if (g_zoom_ctrl_held) {
        set_zoom_ctrl(false);
    }
    if (was_zoom) {
        haptic_enqueue(HAP_FORCE_RELEASE, 0.35f);
    } else {
        // Instant 0ms Right Click on Level 2 Force-Click (no double-force recenter delay!)
        emit_right_click(now);
        send_gesture_event(GEST_FORCE_RIGHT_CLICK, "重压右键");
        if (finger_still_down) {
            haptic_enqueue(HAP_FORCE_RELEASE, 0.35f);
        }
    }
    g_force_over_since_ms = 0;
    g_roll_acc_mdeg = 0;
    g_tp_state = finger_still_down ? TP_FORCE_RELEASED : TP_IDLE;
    send_touch_overlay_frame(now, true);
}

static bool is_in_edge_deadzone(int x, int y) {
    if (g_cfg.edge_deadzone <= 0) return false;
    float dz_l, dz_r, dz_y;
    get_deadzone_margins(&dz_l, &dz_r, &dz_y);
    float nx = x / TP_MAX_X;
    float ny = y / TP_MAX_Y;
    return (nx < dz_l || nx > (1.0f - dz_r) || ny < dz_y || ny > (1.0f - dz_y));
}

static bool is_in_air_toggle(int x, int y) {
    float dz_l, dz_r, dz_y;
    get_deadzone_margins(&dz_l, &dz_r, &dz_y);
    float nx = x / TP_MAX_X;
    float ny = y / TP_MAX_Y;
    return (nx >= dz_l && nx <= (dz_l + 0.38f) && ny >= dz_y && ny <= (dz_y + 0.13f));
}

static bool is_in_bottom_hscroll(int x, int y) {
    (void)x;
    float dz_l, dz_r, dz_y;
    get_deadzone_margins(&dz_l, &dz_r, &dz_y);
    float ny = y / TP_MAX_Y;
    return (ny >= (1.0f - dz_y - 0.13f) && ny <= (1.0f - dz_y));
}

static bool is_in_side_scroll(int x, int y) {
    // Full-height right vertical scrollbar just inside right edge deadzone!
    float dz_l, dz_r, dz_y;
    get_deadzone_margins(&dz_l, &dz_r, &dz_y);
    float nx = x / TP_MAX_X;
    float ny = y / TP_MAX_Y;
    float hscroll_top = 1.0f - dz_y - 0.13f;
    return (nx >= (1.0f - dz_r - 0.18f) && nx <= (1.0f - dz_r) && ny >= dz_y && ny < hscroll_top);
}

static int count_valid_fingers(int *first_idx, int *second_idx) {
    int cnt = 0;
    if (first_idx) *first_idx = -1;
    if (second_idx) *second_idx = -1;
    for (int i = 0; i < MAX_SLOTS; i++) {
        if (g_slots[i].active && !g_slots[i].is_palm) {
            if (cnt == 0 && first_idx) *first_idx = i;
            else if (cnt == 1 && second_idx) *second_idx = i;
            cnt++;
        }
    }
    return cnt;
}

static void send_touch_overlay_frame(int64_t now, bool force) {
    if (g_cli_fd < 0) return;
    if (!force && (now - g_last_overlay_send_ms) < 16) return; // ~60Hz cap
    g_last_overlay_send_ms = now;

    // Compute progress ring (0..100):
    // In Input v2 with Force-Press: live Z-axis pressure progress toward Force-Click threshold!
    // Otherwise: long-press progress ring.
    int lp_pct = 0;
    if (g_cfg.input_v2 && g_cfg.force_press_enabled) {
        if (g_tp_state == TP_FORCE_HELD || g_tp_state == TP_FORCE_ZOOM) {
            lp_pct = 100;
        } else if ((g_tp_state == TP_SINGLE_CANDIDATE || g_tp_state == TP_FORCE_RELEASED) &&
                   g_primary_slot >= 0 && g_slots[g_primary_slot].active) {
            int eff = current_force_thresh();
            if (eff > 0) {
                lp_pct = (g_slots[g_primary_slot].pressure * 100) / eff;
                if (lp_pct < 0) lp_pct = 0;
                if (lp_pct > 100) lp_pct = 100;
            }
        }
    } else if (g_tp_state == TP_SINGLE_CANDIDATE) {
        int64_t elapsed = now - g_state_start_ms;
        if (elapsed > 100 && g_cfg.long_press_ms > 100) {
            lp_pct = (int)((elapsed - 100) * 100 / (g_cfg.long_press_ms - 100));
            if (lp_pct < 0) lp_pct = 0;
            if (lp_pct > 100) lp_pct = 100;
        }
    }

    char buf[512];
    int pos = snprintf(buf, sizeof(buf), "T %d %d %d %d",
                       (int)g_tp_state, g_left_btn_held ? 1 : 0, lp_pct,
                       g_cfg.air_mouse_enabled ? 1 : 0);
    int n_active = 0;
    for (int i = 0; i < MAX_SLOTS; i++) {
        if (g_slots[i].active) n_active++;
    }
    pos += snprintf(buf + pos, sizeof(buf) - pos, " %d", n_active);
    for (int i = 0; i < MAX_SLOTS; i++) {
        if (g_slots[i].active) {
            pos += snprintf(buf + pos, sizeof(buf) - pos, " %d,%d,%d,%d,%d,%d",
                            i, g_slots[i].x, g_slots[i].y, g_slots[i].pressure,
                            g_slots[i].major, g_slots[i].is_palm ? 1 : 0);
        }
    }
    pos += snprintf(buf + pos, sizeof(buf) - pos, "\n");
    send_client_line(buf);
}

static void process_tp_syn(int64_t now) {
    // Walking / Vertical Auto-Sleep lock: ignore all pocket/walking touches completely!
    if (g_walk_sleeping) {
        for (int i = 0; i < MAX_SLOTS; i++) {
            g_slots[i].just_down = false;
        }
        return;
    }

    // 0. Initialize start/last coordinates cleanly on newly pressed slots + Edge Palm Deadzone!
    for (int i = 0; i < MAX_SLOTS; i++) {
        if (g_slots[i].active && g_slots[i].just_down) {
            g_slots[i].start_x = g_slots[i].last_x = g_slots[i].x;
            g_slots[i].start_y = g_slots[i].last_y = g_slots[i].y;
            g_slots[i].just_down = false;
            if (is_in_edge_deadzone(g_slots[i].x, g_slots[i].y)) {
                g_slots[i].is_palm = true;
                send_gesture_event(GEST_PALM_REJECT, "边缘防误触");
            }
        }
    }

    // 1. Backup flat-palm rejection on large center slaps or >= 4 simultaneous contacts
    int total_raw = 0;
    for (int i = 0; i < MAX_SLOTS; i++) {
        if (g_slots[i].active) total_raw++;
    }
    for (int i = 0; i < MAX_SLOTS; i++) {
        if (!g_slots[i].active || g_slots[i].is_palm) continue;
        if (g_slots[i].major > g_cfg.palm_max_major || total_raw >= 4) {
            g_slots[i].is_palm = true;
            send_gesture_event(GEST_PALM_REJECT, "掌心防误触");
        }
    }

    int f1 = -1, f2 = -1;
    int n_valid = count_valid_fingers(&f1, &f2);

    // 2. Transitions when all valid fingers lifted
    if (n_valid == 0) {
        if (g_tp_state == TP_AIR_TOGGLE) {
            g_cfg.air_mouse_enabled = g_cfg.air_mouse_enabled ? 0 : 1;
            fprintf(stderr, "[aura_inputd] Top-left toggle -> air_mouse=%d\n", g_cfg.air_mouse_enabled);
            haptic_enqueue(HAP_CLICK, 0.70f);
            send_client_line(g_cfg.air_mouse_enabled ? "AIR_STATE 1\n" : "AIR_STATE 0\n");
            send_gesture_event(GEST_AIR_MOUSE_TOGGLE,
                               g_cfg.air_mouse_enabled ? "空鼠已开启" : "空鼠已关闭");
        } else if (g_tp_state == TP_FORCE_HELD || g_tp_state == TP_FORCE_ZOOM) {
            finish_force_level2(now, false);
        } else if (g_tp_state == TP_FORCE_RELEASED) {
            // Lightened after force action; clean exit with no stray click
        } else if (g_tp_state == TP_SINGLE_CANDIDATE) {
            Slot *s = (g_primary_slot >= 0) ? &g_slots[g_primary_slot] : NULL;
            int64_t dur = now - g_state_start_ms;
            if (dur < 280 && s && s->max_pressure >= g_cfg.palm_min_pressure) {
                // Zero-latency crisp tactile click feedback on tap lift; 180ms single-click window
                // plus 320ms double-tap-and-hold memory cleanly separates tap vs drag!
                haptic_enqueue(HAP_CLICK, 0.65f);
                g_pending_tap = true;
                g_pending_tap_time = now;
                g_pending_tap_x = s->x;
                g_pending_tap_y = s->y;
                g_last_tap_time = now;
                g_last_tap_x = s->x;
                g_last_tap_y = s->y;
            }
        } else if (g_tp_state == TP_DOUBLE_TAP_CANDIDATE) {
            haptic_enqueue(HAP_CLICK, 0.75f);
            if (!g_double_tap_first_fired) {
                mouse_click(BTN_LEFT);
                usleep(35000);
            }
            mouse_click(BTN_LEFT);
            g_double_tap_first_fired = false;
            g_last_tap_time = 0;
            send_gesture_event(GEST_DOUBLE_CLICK, "双击");
        } else if (g_tp_state == TP_DRAGGING) {
            release_drag_if_held();
        } else if (g_tp_state == TP_TWO_FINGER_SCROLL && g_two_tap_armed && (now - g_two_down_ms) < 340) {
            // Quick 2-finger tap -> Right Click (widened 340ms / 95px tolerance)
            g_two_tap_armed = false;
            stop_scroll_fling();
            haptic_enqueue(HAP_THUD, 0.78f);
            emit_right_click(now);
            send_gesture_event(GEST_RIGHT_CLICK, "双指右键");
        } else if (g_tp_state == TP_V2_SCROLL || g_tp_state == TP_SIDE_SCROLL ||
                   g_tp_state == TP_BOTTOM_HSCROLL || g_tp_state == TP_TWO_FINGER_SCROLL) {
            if (g_touch_swipe_active) {
                // End 90Hz native touchscreen finger-swipe cleanly -> ACTION_UP triggers native Android fling!
                // Keep final (g_touch_swipe_dx, g_touch_swipe_dy) intact until next swipe starts so
                // subsequent 200Hz "L" pose frames never overwrite the release point before 90Hz ACTION_UP!
                g_touch_swipe_active = false;
                send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, g_laser_active_state, false);
                stop_scroll_fling();
            } else if (g_cfg.scroll_inertia && (now - g_last_scroll_move_ms) <= 85 &&
                       (fabsf(g_fling_vel_v) >= 6.5f || fabsf(g_fling_vel_h) >= 6.5f)) {
                g_fling_active = true;
                g_fling_acc_v = 0.0f;
                g_fling_acc_h = 0.0f;
            } else {
                stop_scroll_fling();
            }
        }

        g_tp_state = TP_IDLE;
        g_primary_slot = -1;
        g_two_tap_armed = false;
        g_force_over_since_ms = 0;
        g_prev_scroll_sample_ms = 0;
        g_cand_air_dx = g_cand_air_dy = 0;
        g_move_acc_x = g_move_acc_y = 0.0f;
        g_scroll_acc_v = g_scroll_acc_h = 0.0f;
        send_touch_overlay_frame(now, true);
        return;
    }

    // 3. Two valid fingers -> 2-finger tap = Right Click (or 2-finger scroll fallback)
    if (n_valid >= 2 && g_tp_state != TP_DRAGGING && g_tp_state != TP_FORCE_ZOOM) {
        float cx = 0.5f * (g_slots[f1].x + g_slots[f2].x);
        float cy = 0.5f * (g_slots[f1].y + g_slots[f2].y);
        if (g_tp_state != TP_TWO_FINGER_SCROLL) {
            g_pending_tap = false;
            g_last_tap_time = 0;
            g_tp_state = TP_TWO_FINGER_SCROLL;
            g_two_last_x = cx;
            g_two_last_y = cy;
            g_two_start_x = cx;
            g_two_start_y = cy;
            g_two_down_ms = now;
            g_two_tap_armed = true;
            g_scroll_acc_v = g_scroll_acc_h = 0.0f;
        } else {
            float dx = cx - g_two_last_x;
            float dy = cy - g_two_last_y;
            g_two_last_x = cx;
            g_two_last_y = cy;
            if (hypotf(cx - g_two_start_x, cy - g_two_start_y) > 95.0f) {
                if (g_two_tap_armed) {
                    g_two_tap_armed = false;
                    send_gesture_event(GEST_TWO_FINGER_SCROLL, "双指滚动");
                }
                float sign = g_cfg.invert_scroll ? -1.0f : 1.0f;
                float dv = dy * 0.45f * g_cfg.scroll_sensitivity * sign;
                float dh = -dx * 0.45f * g_cfg.scroll_sensitivity * sign;
                record_scroll_velocity(now, dv, dh);
                g_scroll_acc_v += dv;
                g_scroll_acc_h += dh;
                int vi = (int)g_scroll_acc_v;
                int hi = (int)g_scroll_acc_h;
                if (vi != 0 || hi != 0) {
                    g_scroll_acc_v -= vi;
                    g_scroll_acc_h -= hi;
                    mouse_wheel(vi, hi);
                }
            }
        }
        send_touch_overlay_frame(now, false);
        return;
    }

    // 4. Single valid finger
    Slot *s = &g_slots[f1];
    int dx_raw = s->x - s->last_x;
    int dy_raw = s->y - s->last_y;
    s->last_x = s->x;
    s->last_y = s->y;

    if (g_tp_state == TP_IDLE) {
        // Instant touch-brake: touching pad anywhere immediately stops kinetic scroll coasting!
        stop_scroll_fling();
        g_prev_scroll_sample_ms = now;
        g_primary_slot = f1;
        g_state_start_ms = now;
        s->start_x = s->x;
        s->start_y = s->y;
        g_move_acc_x = g_move_acc_y = 0.0f;
        g_scroll_acc_v = g_scroll_acc_h = 0.0f;
        g_cand_air_dx = g_cand_air_dy = 0;

        // 60ms Click-Stabilization Air Mouse freeze on touchdown
        if (g_cfg.input_v2 && g_cfg.air_mouse_enabled) {
            g_tap_freeze_until_ms = now + 60;
        }

        // Initialize Z-axis pressure baseline (clamped so an immediate hard stab still triggers!)
        int cap_base = (int)(g_cfg.force_abs_thresh * 0.72f);
        g_force_base = (float)((s->pressure > cap_base) ? cap_base : s->pressure);
        g_force_base_n = 1;
        g_force_over_since_ms = 0;

        if (!g_cfg.input_v2) {
            // Legacy spatial zone layout
            if (is_in_air_toggle(s->x, s->y)) {
                g_pending_tap = false;
                g_tp_state = TP_AIR_TOGGLE;
                send_touch_overlay_frame(now, true);
                return;
            } else if (is_in_bottom_hscroll(s->x, s->y)) {
                g_pending_tap = false;
                g_tp_state = TP_BOTTOM_HSCROLL;
                send_gesture_event(GEST_BOTTOM_HSCROLL, "底部左右滑");
                send_touch_overlay_frame(now, true);
                return;
            } else if (is_in_side_scroll(s->x, s->y)) {
                g_pending_tap = false;
                g_tp_state = TP_SIDE_SCROLL;
                send_gesture_event(GEST_SIDE_SCROLL, "侧边上下滑");
                send_touch_overlay_frame(now, true);
                return;
            }
        }

        bool within_double_win = (g_pending_tap && (now - g_pending_tap_time) <= 320) ||
                                 (!g_pending_tap && g_last_tap_time > 0 && (now - g_last_tap_time) <= 320);
        int ref_x = g_pending_tap ? g_pending_tap_x : g_last_tap_x;
        int ref_y = g_pending_tap ? g_pending_tap_y : g_last_tap_y;
        if (within_double_win) {
            int dist_x = abs(s->x - ref_x);
            int dist_y = abs(s->y - ref_y);
            if (dist_x < 350 && dist_y < 450) {
                g_double_tap_first_fired = !g_pending_tap;
                g_pending_tap = false;
                g_last_tap_time = 0;
                g_tp_state = TP_DOUBLE_TAP_CANDIDATE;
            } else {
                if (g_pending_tap) {
                    g_pending_tap = false;
                    mouse_click(BTN_LEFT);
                    send_gesture_event(GEST_LEFT_CLICK, "左键单击");
                }
                g_last_tap_time = 0;
                g_tp_state = TP_SINGLE_CANDIDATE;
            }
        } else {
            if (g_pending_tap) {
                g_pending_tap = false;
                mouse_click(BTN_LEFT);
                send_gesture_event(GEST_LEFT_CLICK, "左键单击");
            }
            g_last_tap_time = 0;
            g_tp_state = TP_SINGLE_CANDIDATE;
        }
        // Pin Smart Tap & Double-Tap Aim-Lock right at touchdown pose!
        g_aim_lock_yaw = g_last_laser_yaw;
        g_aim_lock_pitch = g_last_laser_pitch;
        g_aim_lock_state_ms = g_state_start_ms;
        g_aim_lock_broken = false;
        send_touch_overlay_frame(now, true);
        return;
    }

    // Active single-finger states
    int total_dx = abs(s->x - s->start_x);
    int total_dy = abs(s->y - s->start_y);
    int total_dist = (int)hypotf((float)total_dx, (float)total_dy);

    switch (g_tp_state) {
        case TP_SIDE_SCROLL: {
            float sign = g_cfg.invert_scroll ? -1.0f : 1.0f;
            float dv = dy_raw * 0.55f * g_cfg.scroll_sensitivity * sign;
            record_scroll_velocity(now, dv, 0.0f);
            g_scroll_acc_v += dv;
            int vi = (int)g_scroll_acc_v;
            if (vi != 0) {
                g_scroll_acc_v -= vi;
                mouse_wheel(vi, 0);
            }
            break;
        }

        case TP_AIR_TOGGLE:
            if (total_dist > 65) {
                g_tp_state = TP_MOVE;
                send_touch_overlay_frame(now, true);
                return;
            }
            break;

        case TP_BOTTOM_HSCROLL: {
            float sign = g_cfg.invert_scroll ? -1.0f : 1.0f;
            float dh = -dx_raw * 0.55f * g_cfg.scroll_sensitivity * sign;
            record_scroll_velocity(now, 0.0f, dh);
            g_scroll_acc_h += dh;
            int hi = (int)g_scroll_acc_h;
            if (hi != 0) {
                g_scroll_acc_h -= hi;
                mouse_wheel(0, hi);
            }
            break;
        }

        case TP_V2_SCROLL: {
            if (g_touch_swipe_active) {
                // Direct 1:1 Touchscreen Finger-Swipe (90Hz SOURCE_TOUCHSCREEN / TOOL_TYPE_FINGER via SpaceFlinger Hook 10)
                float sign = g_cfg.invert_scroll ? -1.0f : 1.0f;
                float scale = 0.65f * g_cfg.scroll_sensitivity;
                g_touch_swipe_dx = (float)(s->x - g_touch_swipe_start_x) * scale * sign;
                g_touch_swipe_dy = (float)(s->y - g_touch_swipe_start_y) * scale * sign;
                send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, true, false);
            } else {
                // WiredMirror Mac desktop / non-SpaceFlinger fallback: smooth wheel scroll
                float sign = g_cfg.invert_scroll ? -1.0f : 1.0f;
                float dv = dy_raw * 0.48f * g_cfg.scroll_sensitivity * sign;
                float dh = -dx_raw * 0.48f * g_cfg.scroll_sensitivity * sign;
                record_scroll_velocity(now, dv, dh);
                g_scroll_acc_v += dv;
                g_scroll_acc_h += dh;
                int vi = (int)g_scroll_acc_v;
                int hi = (int)g_scroll_acc_h;
                if (vi != 0 || hi != 0) {
                    g_scroll_acc_v -= vi;
                    g_scroll_acc_h -= hi;
                    float spd = fminf(1.0f, hypotf((float)vi, (float)hi) / 48.0f);
                    mouse_wheel_ex(vi, hi, true, spd);
                }
            }
            break;
        }

        case TP_FORCE_HELD:
        case TP_FORCE_ZOOM: {
            // Hysteresis exit when thumb pressure lightens back to Level 1 (< 68% of enter threshold)
            int rel_thresh = (int)(g_force_enter_thresh * 0.68f);
            if ((now - g_force_enter_ms) >= 50 && s->pressure > 0 && s->pressure < rel_thresh) {
                finish_force_level2(now, true);
                return;
            }
            break;
        }

        case TP_FORCE_RELEASED: {
            // Allow ratcheting: pressing firm again re-enters Level 2 cleanly!
            if (g_cfg.input_v2 && g_cfg.force_press_enabled) {
                int eff = current_force_thresh();
                if (s->pressure >= eff) {
                    if (g_force_over_since_ms == 0) g_force_over_since_ms = now;
                    if ((now - g_force_over_since_ms) >= 35) {
                        enter_force_held(now, eff);
                        return;
                    }
                } else {
                    g_force_over_since_ms = 0;
                }
            }
            break;
        }

        case TP_SINGLE_CANDIDATE: {
            int64_t elapsed = now - g_state_start_ms;
            // Sample light-touch pressure baseline over first 35ms (capped below force threshold)
            if (g_cfg.input_v2 && g_cfg.force_press_enabled && elapsed <= 35 && g_force_base_n < 8) {
                int cap_b = (int)(g_cfg.force_abs_thresh * 0.72f);
                int sp = (s->pressure > cap_b) ? cap_b : s->pressure;
                g_force_base = (g_force_base * g_force_base_n + (float)sp) / (float)(g_force_base_n + 1);
                g_force_base_n++;
            }

            // Input v2 Level 2: Z-axis Firm Press (stationary, sustained >= 35ms -> Force-Click / Roll Zoom!)
            if (g_cfg.input_v2 && g_cfg.force_press_enabled && total_dist < 54) {
                int eff = current_force_thresh();
                if (s->pressure >= eff && elapsed >= 20) {
                    if (g_force_over_since_ms == 0) g_force_over_since_ms = now;
                    if ((now - g_force_over_since_ms) >= 35) {
                        enter_force_held(now, eff);
                        return;
                    }
                } else {
                    g_force_over_since_ms = 0;
                }
            }

            // 1-Touch Window Drag/Resize Handle: grab immediately on slight finger move (>22)
            // without requiring a double-tap, while preserving quick <110ms stationary taps on x/-!
            if (is_on_reform_handle(now) && total_dist > 22) {
                g_force_over_since_ms = 0;
                enter_dragging(now, "手柄拖动中");
                return;
            }

            int move_thresh = g_cfg.input_v2 ? 46 : 55;
            if (total_dist > move_thresh) {
                g_force_over_since_ms = 0;
                if (g_cfg.input_v2 && g_cfg.air_mouse_enabled) {
                    g_tp_state = TP_V2_SCROLL;
                    if (g_cfg.laser_mode && g_sf_fov_hook_active && !is_hovering_wired_mirror(now)) {
                        // Native 90Hz Touchscreen Finger-Swipe directly on the aimed Android window!
                        g_touch_swipe_active = true;
                        g_touch_swipe_start_x = s->x;
                        g_touch_swipe_start_y = s->y;
                        g_touch_swipe_dx = 0.0f;
                        g_touch_swipe_dy = 0.0f;
                        send_gesture_event(GEST_V2_SCROLL, "触控滑屏");
                        send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, true, false);
                    } else {
                        g_touch_swipe_active = false;
                        send_gesture_event(GEST_V2_SCROLL, "2D 滚动");
                        float sign = g_cfg.invert_scroll ? -1.0f : 1.0f;
                        float dv = dy_raw * 0.48f * g_cfg.scroll_sensitivity * sign;
                        float dh = -dx_raw * 0.48f * g_cfg.scroll_sensitivity * sign;
                        record_scroll_velocity(now, dv, dh);
                        g_scroll_acc_v += dv;
                        g_scroll_acc_h += dh;
                        int vi = (int)g_scroll_acc_v;
                        int hi = (int)g_scroll_acc_h;
                        if (vi != 0 || hi != 0) {
                            g_scroll_acc_v -= vi;
                            g_scroll_acc_h -= hi;
                            mouse_wheel_ex(vi, hi, true, 0.45f);
                        }
                    }
                    send_touch_overlay_frame(now, true);
                    return;
                }
                // Classic trackpad cursor move (Air Mouse OFF or legacy mode)
                g_tp_state = TP_MOVE;
                if (g_cand_air_dx != 0 || g_cand_air_dy != 0) {
                    mouse_move(g_cand_air_dx, g_cand_air_dy);
                    g_cand_air_dx = g_cand_air_dy = 0;
                }
                float scale = 0.65f * g_cfg.pad_sensitivity;
                g_move_acc_x += dx_raw * scale;
                g_move_acc_y += dy_raw * scale;
                int mx = (int)g_move_acc_x;
                int my = (int)g_move_acc_y;
                if (mx != 0 || my != 0) {
                    g_move_acc_x -= mx;
                    g_move_acc_y -= my;
                    mouse_move(mx, my);
                }
                send_touch_overlay_frame(now, true);
                return;
            }
            break;
        }

        case TP_DOUBLE_TAP_CANDIDATE:
            // Move slightly OR hold >= 80ms -> engage DRAG (BTN_LEFT down)!
            if (total_dist > 28 || (now - g_state_start_ms) >= 80) {
                enter_dragging(now, "点按拖动中");
            }
            break;

        case TP_MOVE:
        case TP_DRAGGING: {
            float scale = 0.65f * g_cfg.pad_sensitivity;
            g_move_acc_x += dx_raw * scale;
            g_move_acc_y += dy_raw * scale;
            int mx = (int)g_move_acc_x;
            int my = (int)g_move_acc_y;
            if (mx != 0 || my != 0) {
                g_move_acc_x -= mx;
                g_move_acc_y -= my;
                mouse_move(mx, my);
            }
            break;
        }

        default:
            break;
    }

    send_touch_overlay_frame(now, false);
}

static void handle_tp_event(const struct input_event *ev, int64_t now) {
    if (ev->type == EV_ABS) {
        if (ev->code == ABS_MT_SLOT) {
            if (ev->value >= 0 && ev->value < MAX_SLOTS) g_cur_slot = ev->value;
        } else {
            Slot *s = &g_slots[g_cur_slot];
            switch (ev->code) {
                case ABS_MT_TRACKING_ID:
                    s->tracking_id = ev->value;
                    if (ev->value >= 0) {
                        s->active = true;
                        s->just_down = true;
                        s->is_palm = false;
                        s->down_time = now;
                        s->pressure = 0;
                        s->max_pressure = 0;
                        s->major = 0;
                    } else {
                        s->active = false;
                        s->just_down = false;
                        s->is_palm = false;
                    }
                    break;
                case ABS_MT_POSITION_X:
                    s->x = ev->value;
                    break;
                case ABS_MT_POSITION_Y:
                    s->y = ev->value;
                    break;
                case ABS_MT_PRESSURE:
                    s->pressure = ev->value;
                    if (ev->value > s->max_pressure) s->max_pressure = ev->value;
                    break;
                case ABS_MT_TOUCH_MAJOR:
                    s->major = ev->value;
                    break;
            }
        }
    } else if (ev->type == EV_SYN && ev->code == SYN_REPORT) {
        process_tp_syn(now);
    }
}

// ---------------- Temple Button State Machine (frames-virtual-keyboard) ----------------

static bool g_macro1_down = false;
static bool g_macro1_forwarded_long = false;
static int64_t g_macro1_down_ms = 0;

static int g_vol_held_dir = 0; // +1 for UP, -1 for DOWN, 0 none
static int64_t g_vol_next_repeat_ms = 0;

static void handle_kb_event(const struct input_event *ev, int64_t now) {
    if (ev->type != EV_KEY) return;

    // If Android HUD app isn't connected, pass everything straight through safely!
    if (g_cli_fd < 0) {
        ukbd_key(ev->code, ev->value);
        return;
    }

    if (ev->code == EV_FRAME_MACRO_2) {
        // Home button: always pass through untouched
        ukbd_key(ev->code, ev->value);
        return;
    }

    if (ev->code == EV_FRAME_MACRO_1) {
        if (ev->value == 1) {
            g_macro1_down = true;
            g_macro1_forwarded_long = false;
            g_macro1_down_ms = now;
        } else if (ev->value == 0) {
            if (g_macro1_down) {
                if (g_macro1_forwarded_long) {
                    // Finish forwarded long-press (Recenter)
                    ukbd_key(EV_FRAME_MACRO_1, 0);
                } else {
                    // Short press -> cycle 3-mode XREAL HUD!
                    fprintf(stderr, "[aura_inputd] Temple MACRO_1 short -> K CYCLE\n");
                    send_client_line("K CYCLE\n");
                }
            }
            g_macro1_down = false;
            g_macro1_forwarded_long = false;
        }
        return;
    }

    if (ev->code == EV_FRAME_VOL_UP || ev->code == KEY_VOLUMEUP) {
        if (ev->value == 1) {
            fprintf(stderr, "[aura_inputd] Temple VOL_UP -> K UP\n");
            send_client_line("K UP\n");
            g_vol_held_dir = 1;
            g_vol_next_repeat_ms = now + 380;
        } else if (ev->value == 0) {
            if (g_vol_held_dir == 1) g_vol_held_dir = 0;
        }
        return;
    }

    if (ev->code == EV_FRAME_VOL_DOWN || ev->code == KEY_VOLUMEDOWN) {
        if (ev->value == 1) {
            fprintf(stderr, "[aura_inputd] Temple VOL_DOWN -> K DOWN\n");
            send_client_line("K DOWN\n");
            g_vol_held_dir = -1;
            g_vol_next_repeat_ms = now + 380;
        } else if (ev->value == 0) {
            if (g_vol_held_dir == -1) g_vol_held_dir = 0;
        }
        return;
    }

    // Any other key: pass through
    ukbd_key(ev->code, ev->value);
}

// ---------------- Periodic Timers ----------------

static void tick_timers(int64_t now) {
    // 1. Pending single-tap expiration -> fire left click (snappy 180ms window)
    if (g_pending_tap && (now - g_pending_tap_time) >= 180) {
        g_pending_tap = false;
        mouse_click(BTN_LEFT);
        send_gesture_event(GEST_LEFT_CLICK, "左键单击");
    }

    // 2. Stationary Force-Click sustain check (IQS9150 may pause SYN reports when thumb is completely still!)
    if (!g_walk_sleeping && g_cfg.input_v2 && g_cfg.force_press_enabled &&
        (g_tp_state == TP_SINGLE_CANDIDATE || g_tp_state == TP_FORCE_RELEASED) &&
        g_primary_slot >= 0 && g_slots[g_primary_slot].active) {
        Slot *s = &g_slots[g_primary_slot];
        int dist = (int)hypotf((float)(s->x - s->start_x), (float)(s->y - s->start_y));
        int eff = current_force_thresh();
        if (dist < 54 && s->pressure >= eff && (now - g_state_start_ms) >= 20) {
            if (g_force_over_since_ms == 0) g_force_over_since_ms = now;
            if ((now - g_force_over_since_ms) >= 35) {
                enter_force_held(now, eff);
            }
        }
    }

    // 2a. 1-Touch Window Drag/Resize Handle hold (>= 110ms) -> engage drag immediately!
    if (!g_walk_sleeping && g_tp_state == TP_SINGLE_CANDIDATE &&
        is_on_reform_handle(now) && (now - g_state_start_ms) >= 110) {
        g_force_over_since_ms = 0;
        enter_dragging(now, "手柄拖动中");
    }

    // 2b. Stationary Long-press in main area -> Right Click (works alongside Force-Press!)
    if (!g_walk_sleeping && g_tp_state == TP_SINGLE_CANDIDATE &&
        g_primary_slot >= 0 && g_slots[g_primary_slot].active) {
        Slot *s = &g_slots[g_primary_slot];
        int dist = (int)hypotf((float)(s->x - s->start_x), (float)(s->y - s->start_y));
        int64_t elapsed = now - g_state_start_ms;
        if (dist < 54 && elapsed >= g_cfg.long_press_ms) {
            emit_right_click(now);
            haptic_enqueue(HAP_THUD, 0.80f);
            g_tp_state = TP_LONG_PRESS_FIRED;
            send_gesture_event(GEST_LONG_PRESS_RIGHT, "长按右键");
            send_touch_overlay_frame(now, true);
        } else if (elapsed > 100) {
            send_touch_overlay_frame(now, false);
        }
    }

    // 3. Double-tap hold timeout -> engage drag even if finger hasn't moved yet (80ms)
    if (g_tp_state == TP_DOUBLE_TAP_CANDIDATE && (now - g_state_start_ms) >= 80) {
        enter_dragging(now, "点按拖动中");
    }

    // 4. Temple MACRO_1 long press (>= 550ms) -> forward to system for Recenter
    if (g_macro1_down && !g_macro1_forwarded_long && (now - g_macro1_down_ms) >= 550) {
        g_macro1_forwarded_long = true;
        g_cur_x = 0.0f;
        g_cur_y = 0.0f;
        ukbd_key(EV_FRAME_MACRO_1, 1);
        haptic_enqueue(HAP_RECENTER, 0.85f);
        fprintf(stderr, "[aura_inputd] Temple MACRO_1 long -> RECENTER\n");
        send_client_line("K RECENTER\n");
    }

    // 5. Temple +/- hold repeat
    if (g_vol_held_dir != 0 && now >= g_vol_next_repeat_ms) {
        send_client_line(g_vol_held_dir > 0 ? "K UP\n" : "K DOWN\n");
        g_vol_next_repeat_ms = now + 170;
    }

    // 6. Smooth 62.5Hz Kinetic Scroll Inertia (Fling Momentum + speed-scaled LRA flywheel ticks!)
    static int64_t s_last_fling_tick = 0;
    if (g_fling_active && (now - s_last_fling_tick) >= 14) {
        s_last_fling_tick = now;
        g_fling_acc_v += g_fling_vel_v;
        g_fling_acc_h += g_fling_vel_h;
        int vi = (int)g_fling_acc_v;
        int hi = (int)g_fling_acc_h;
        if (vi != 0 || hi != 0) {
            g_fling_acc_v -= vi;
            g_fling_acc_h -= hi;
            float spd = fminf(1.0f, hypotf(g_fling_vel_v, g_fling_vel_h) / 55.0f);
            mouse_wheel_ex(vi, hi, true, spd * 0.75f);
        }
        // Smooth natural friction (~0.925 per 16ms frame)
        g_fling_vel_v *= 0.925f;
        g_fling_vel_h *= 0.925f;
        if (fabsf(g_fling_vel_v) < 1.4f) g_fling_vel_v = 0.0f;
        if (fabsf(g_fling_vel_h) < 1.4f) g_fling_vel_h = 0.0f;
        if (g_fling_vel_v == 0.0f && g_fling_vel_h == 0.0f) {
            g_fling_active = false;
        }
    }

    // 7. Hand-Gesture Lock Keepalive: prevents Android XR's ~4.5s/8.7s mouse-idle timer
    //    from reverting input_pointer=4 (MOUSE) back to 1 (RAYCAST_HANDS)!
    //    Emits a zero-net-displacement (+1 / -1) pulse across adjacent ticks.
    if (g_hand_disabled) {
        if (g_keepalive_phase == 1) {
            g_keepalive_phase = 0;
            uinput_emit(g_umouse_fd, EV_REL, REL_X, -1);
            uinput_sync(g_umouse_fd);
            g_last_mouse_ev_ms = now;
        } else if ((now - g_last_mouse_ev_ms) >= 550) {
            g_keepalive_phase = 1;
            uinput_emit(g_umouse_fd, EV_REL, REL_X, 1);
            uinput_sync(g_umouse_fd);
            g_last_mouse_ev_ms = now;
        }
    } else {
        g_keepalive_phase = 0;
    }
}

// ---------------- Client Command Parser ----------------

static char g_rx_buf[4096];
static size_t g_rx_len = 0;

static bool write_sysfs_str(const char *path, const char *val) {
    int fd = open(path, O_WRONLY);
    if (fd < 0) return false;
    size_t len = strlen(val);
    ssize_t w = write(fd, val, len);
    close(fd);
    return w == (ssize_t)len;
}

static bool read_sysfs_str(const char *path, char *buf, size_t cap) {
    int fd = open(path, O_RDONLY);
    if (fd < 0) return false;
    ssize_t r = read(fd, buf, cap - 1);
    close(fd);
    if (r < 0) return false;
    buf[r] = '\0';
    while (r > 0 && (buf[r - 1] == '\n' || buf[r - 1] == '\r' || buf[r - 1] == ' ')) {
        buf[--r] = '\0';
    }
    return true;
}

static void send_battery_status(void) {
    char cap[16] = "?", status[32] = "Unknown", bcur[32] = "0", ucur[32] = "0";
    char temp[16] = "0", en[16] = "0", endt[16] = "80";
    read_sysfs_str("/sys/class/power_supply/battery/capacity", cap, sizeof(cap));
    read_sysfs_str("/sys/class/power_supply/battery/status", status, sizeof(status));
    read_sysfs_str("/sys/class/power_supply/battery/current_now", bcur, sizeof(bcur));
    read_sysfs_str("/sys/class/power_supply/usb-2/current_now", ucur, sizeof(ucur));
    read_sysfs_str("/sys/class/power_supply/battery/temp", temp, sizeof(temp));
    read_sysfs_str("/sys/class/qcom-battery/charge_control_en", en, sizeof(en));
    read_sysfs_str("/sys/class/power_supply/battery/charge_control_end_threshold", endt, sizeof(endt));
    // Replace any spaces inside status (e.g. "Not charging") with underscores for single-token parsing
    for (char *p = status; *p; p++) {
        if (*p == ' ') *p = '_';
    }
    int batt_ma = atoi(bcur) / 1000;
    int usb_ma = atoi(ucur) / 1000;
    char out[256];
    snprintf(out, sizeof(out), "BATT_STAT %s %s %d %d %s %s %s\n",
             cap, status, batt_ma, usb_ma, temp, en, endt);
    send_client_line(out);
}

static void apply_bypass_charging(int enable, int end_pct) {
    if (end_pct < 50) end_pct = 50;
    if (end_pct > 95) end_pct = 95;
    int start_pct = end_pct - 10;
    if (start_pct < 40) start_pct = 40;

    char start_s[16], end_s[16];
    snprintf(start_s, sizeof(start_s), "%d", start_pct);
    snprintf(end_s, sizeof(end_s), "%d", end_pct);

    bool ok = true;
    if (enable) {
        // True Qualcomm PMIC GLINK hardware bypass: stop battery charging at >= end_pct
        // while keeping external USB-C power feeding VPH_PWR directly, plus gentle 500mA cap below threshold.
        ok &= write_sysfs_str("/sys/class/power_supply/battery/charge_control_start_threshold", start_s);
        ok &= write_sysfs_str("/sys/class/power_supply/battery/charge_control_end_threshold", end_s);
        ok &= write_sysfs_str("/sys/class/qcom-battery/charge_control_en", "1");
        write_sysfs_str("/sys/class/qcom-battery/restrict_cur", "500000");
        write_sysfs_str("/sys/class/qcom-battery/restrict_chg", "1");
    } else {
        ok &= write_sysfs_str("/sys/class/qcom-battery/charge_control_en", "0");
        write_sysfs_str("/sys/class/qcom-battery/restrict_chg", "0");
    }

    // Persist preference for KernelSU /data/adb/service.d/99_aurahacks.sh boot auto-apply
    FILE *fp = fopen("/data/adb/aurahacks/bypass.conf", "w");
    if (fp) {
        fprintf(fp, "%d %d\n", enable ? 1 : 0, end_pct);
        fclose(fp);
    }
    fprintf(stderr, "[aura_inputd] BYPASS en=%d end=%d%% start=%d%% ok=%d\n",
            enable, end_pct, start_pct, ok ? 1 : 0);
    send_battery_status();
}

// ---------------- SpaceFlinger v2.0 Panel Curvature & Per-Window Override Engine ----------------

#define PANEL_CONF_DIR  "/data/adb/aurahacks"
#define PANEL_CONF_FILE "/data/adb/aurahacks/panel.conf"
#define PANEL_OV_FILE   "/data/adb/aurahacks/panel_overrides.conf"
#define VKB_CONF_FILE       "/data/adb/aurahacks/vkb.conf"
#define WORKSPACE_CONF_FILE "/data/adb/aurahacks/workspace.conf"
#define POKE_CONF_FILE      "/data/adb/aurahacks/poke.conf"
#define SNAPPING_CONF_FILE  "/data/adb/aurahacks/snapping.conf"
#define MAX_PANEL_RULES 48
#define MAX_PANEL_TASKS 32
#define MAX_FOLLOW_TASKS 8

typedef struct {
    int task_id;
    int mode; // 0 = fixed, 1 = follow, 2 = mini_body_anchored
} FollowTaskEntry;

static pthread_mutex_t g_vkb_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_vkb_en = 1;
static int g_vkb_scale_pct = 135;
static int g_vkb_y_cm = 10;
static int g_vkb_z_cm = -8;
static int g_vkb_swype = 1;

static pthread_mutex_t g_poke_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_poke_en = 1;
static int g_poke_min_dist_cm = 32;
static int g_poke_hover_cm = 9;
static int g_poke_touch_mm = 8;

static pthread_mutex_t g_snap_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_ring_en = 1;
static int g_ring_dist_cm = 46;    // [34..72]
static int g_snap_en = 1;
static int g_snap_gap_cm = 3;      // [1..8]
static unsigned int g_ring_cmd_seq = 0;
static int g_ring_tids[3] = {0, 0, 0};

static pthread_mutex_t g_follow_mu = PTHREAD_MUTEX_INITIALIZER;
static FollowTaskEntry g_follow_tasks[MAX_FOLLOW_TASKS];
static int g_follow_task_count = 0;
static char g_last_follow_csv[96] = "";

static pthread_mutex_t g_tile_mu = PTHREAD_MUTEX_INITIALIZER;
static int g_tile_preset = 2;      // 1=1+1, 2=1+2 Focus, 3=3-Up, 4=2x2, 5=1+2V
static int g_tile_dist_cm = 165;   // [100..240]
static int g_tile_gap_cm = 3;      // [1..10]
static int g_tile_wrap_pct = 85;   // [0..100]
static int g_tile_last_count = 0;
static unsigned int g_tile_seq = 0;
static char g_last_tiled_csv[64] = "";

typedef struct {
    char key[128]; // package name or "task:<id>"
    int strength;  // 0 = force flat, 1..150 = custom wrap %
} PanelRule;

typedef struct {
    int task_id;
    int focused;
    int visible;
    int left;
    int top;
    int w;
    int h;
    int override_val; // -1 = auto, 0 = flat, 1..150 = custom
    char pkg[128];
} PanelTaskInfo;

// ---------------- WiredMirror Desktop Control via USB HID (/dev/hidg0) ----------------
#define WM_UDP_PORT     19838
#define WM_PKT_MAGIC    0x41555241u
#define CLAP_PKT_MAGIC  0x434C4150u  // "CLAP" (SpaceFlinger hand mute/unmute toast event)
#define WM_HID_CONF     "/data/adb/aurahacks/wm_hid.conf"

typedef struct {
    uint32_t magic;
    int32_t  task_id;
    uint32_t device_type;
    int32_t  pointer_type;
    uint32_t buttons;
    uint32_t flags;       // bit0=is_clicking, bit1=is_inside, bit2=ongoing
    float    hit_x;
    float    hit_y;
    float    scroll_x;
    float    scroll_y;
} WmInputPacket;

typedef struct {
    uint32_t magic;       // CLAP_PKT_MAGIC ("CLAP")
    uint32_t hand_muted;  // 0 = ON, 1 = MUTED
    uint32_t dt_ms;       // inter-clap interval ms (0 for prop/CLI)
    uint32_t source;      // 1 = clap gesture, 2 = prop/CLI
} ClapEventPacket;

static pthread_mutex_t g_wm_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t g_hidg_mu = PTHREAD_MUTEX_INITIALIZER;
static int   g_wm_hid_enabled = 0;   // 1 = forward WiredMirror raycast/mouse to /dev/hidg0
static int   g_wm_hid_mode    = 0;   // 0 = Absolute (exact air-tap/click), 1 = Relative
static int   g_wm_task_id     = 0;   // live WiredMirrorGen3 taskId (0 = not visible)
static int   g_wm_last_prop_tid = -1;
static float g_wm_ox = 0.0f, g_wm_oy = 32.0f, g_wm_w = 1920.0f, g_wm_h = 1080.0f;
static float g_wm_rx0 = 0.0f, g_wm_ry0 = 0.0f, g_wm_rx1 = 1.0f, g_wm_ry1 = 1.0f;
static float g_wm_last_log_w = 0.0f, g_wm_last_log_h = 0.0f;
static bool  g_wm_logged_pkt = false;

// Pure-Puck zero-host-software optical display auto-calibration state
#define WM_CAL_IDLE       0
#define WM_CAL_RUNNING    1
#define WM_CAL_AUTO_OK    2
#define WM_CAL_MANUAL_OK  3
#define WM_CAL_NEED_RETRY 4

static int   g_wm_cal_state = WM_CAL_IDLE;
static float g_wm_cal_w = 0.0f, g_wm_cal_h = 0.0f;
static volatile int g_wm_cal_busy = 0;
static int64_t g_wm_last_cal_try_ms = 0;
static pthread_mutex_t g_wm_cal_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t  g_wm_cal_cv = PTHREAD_COND_INITIALIZER;
static bool g_wm_cal_req = false;
static bool g_wm_cal_force = false;
static void trigger_wm_hid_calibrate(bool force);
static int   g_wm_udp_fd = -1;
static int   g_hidg_fd   = -1;
static uint8_t  g_wm_last_btns = 0;
static float    g_wm_prev_hx   = -1.0f;
static float    g_wm_prev_hy   = -1.0f;
static float    g_wm_acc_sv    = 0.0f;
static float    g_wm_acc_sh    = 0.0f;
static int64_t  g_wm_last_pkt_ms = 0;
static int64_t  g_wm_last_direct_scroll_ms = 0;

// 2-Collection Composite USB HID Descriptor (133 bytes, ZERO duplicate Button/Wheel usages!):
//   Collection 1 — Report ID 1 (8B): Absolute Pointer ONLY (1B pad, Abs X/Y 0..32767, 2B pad)
//   Collection 2 — Report ID 2 (8B): Relative Mouse + Buttons + Scroll (5 buttons, Rel X/Y, VScroll, HScroll)
// Keeping buttons & wheels exclusively in Collection 2 ensures macOS IOHIDFamily counts
// HIDPointerButtonCount = 5 (never 10!) and delivers 100% of clicks & scrolls cleanly.
static const uint8_t kWmHidReportDesc[] = {
    // Top-Level Application Collection 1: Report ID 1 (Absolute Pointer position only)
    0x05, 0x01, 0x09, 0x02, 0xA1, 0x01,
    0x85, 0x01, 0x09, 0x01, 0xA1, 0x00,
    0x75, 0x08, 0x95, 0x01, 0x81, 0x03,
    0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x15, 0x00, 0x26, 0xFF, 0x7F, 0x35, 0x00, 0x46, 0xFF, 0x7F,
    0x75, 0x10, 0x95, 0x02, 0x81, 0x02,
    0x75, 0x08, 0x95, 0x02, 0x81, 0x03,
    0xC0, 0xC0,
    // Top-Level Application Collection 2: Report ID 2 (Buttons + Relative X/Y + VScroll + HScroll)
    0x05, 0x01, 0x09, 0x02, 0xA1, 0x01,
    0x85, 0x02, 0x09, 0x01, 0xA1, 0x00,
    0x35, 0x00, 0x45, 0x00,
    0x05, 0x09, 0x19, 0x01, 0x29, 0x05, 0x15, 0x00, 0x25, 0x01, 0x95, 0x05, 0x75, 0x01, 0x81, 0x02,
    0x95, 0x01, 0x75, 0x03, 0x81, 0x03,
    0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x16, 0x01, 0x80, 0x26, 0xFF, 0x7F,
    0x75, 0x10, 0x95, 0x02, 0x81, 0x06,
    0x09, 0x38, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x01, 0x81, 0x06,
    0x05, 0x0C, 0x0A, 0x38, 0x02, 0x15, 0x81, 0x25, 0x7F, 0x75, 0x08, 0x95, 0x01, 0x81, 0x06,
    0xC0, 0xC0
};

static bool write_bin_file(const char *path, const void *data, size_t len) {
    int fd = open(path, O_WRONLY | O_TRUNC);
    if (fd < 0) return false;
    ssize_t w = write(fd, data, len);
    close(fd);
    return w == (ssize_t)len;
}

static bool write_str_file(const char *path, const char *s) {
    return write_bin_file(path, s, strlen(s));
}

static void save_wm_hid_conf(void) {
    mkdir(PANEL_CONF_DIR, 0755);
    FILE *fp = fopen(WM_HID_CONF, "w");
    if (!fp) return;
    pthread_mutex_lock(&g_wm_mu);
    fprintf(fp, "enabled=%d\nmode=%d\nrect=%.5f %.5f %.5f %.5f\ncal_state=%d\ncal_wh=%.0f %.0f\n",
            g_wm_hid_enabled, g_wm_hid_mode, g_wm_rx0, g_wm_ry0, g_wm_rx1, g_wm_ry1,
            (g_wm_cal_state == WM_CAL_AUTO_OK || g_wm_cal_state == WM_CAL_MANUAL_OK) ? g_wm_cal_state : WM_CAL_IDLE,
            g_wm_cal_w, g_wm_cal_h);
    pthread_mutex_unlock(&g_wm_mu);
    fclose(fp);
}

static void load_wm_hid_conf(void) {
    FILE *fp = fopen(WM_HID_CONF, "r");
    if (!fp) return;
    char line[160];
    pthread_mutex_lock(&g_wm_mu);
    while (fgets(line, sizeof(line), fp)) {
        if (strncmp(line, "enabled=", 8) == 0) g_wm_hid_enabled = atoi(line + 8) ? 1 : 0;
        else if (strncmp(line, "mode=", 5) == 0) g_wm_hid_mode = atoi(line + 5) ? 1 : 0;
        else if (strncmp(line, "rect=", 5) == 0) {
            float x0, y0, x1, y1;
            if (sscanf(line + 5, "%f %f %f %f", &x0, &y0, &x1, &y1) == 4 && x1 > x0 && y1 > y0) {
                g_wm_rx0 = x0; g_wm_ry0 = y0; g_wm_rx1 = x1; g_wm_ry1 = y1;
            }
        } else if (strncmp(line, "cal_state=", 10) == 0) {
            int cs = atoi(line + 10);
            if (cs == WM_CAL_AUTO_OK || cs == WM_CAL_MANUAL_OK) g_wm_cal_state = cs;
        } else if (strncmp(line, "cal_wh=", 7) == 0) {
            float cw = 0.0f, ch = 0.0f;
            if (sscanf(line + 7, "%f %f", &cw, &ch) == 2 && cw > 10.0f && ch > 10.0f) {
                g_wm_cal_w = cw; g_wm_cal_h = ch;
            }
        }
    }
    pthread_mutex_unlock(&g_wm_mu);
    fclose(fp);
}

static bool ensure_usb_hid_gadget_attached(bool attach) {
    const char *g = "/config/usb_gadget/g1";
    const char *fn_dir = "/config/usb_gadget/g1/functions/hid.usb0";
    const char *link_path = "/config/usb_gadget/g1/configs/b.1/function1";
    const char *udc_path = "/config/usb_gadget/g1/UDC";

    struct stat st;
    bool already_linked = (lstat(link_path, &st) == 0);
    if (attach && already_linked && access("/dev/hidg0", F_OK) == 0) {
        uint8_t cur_desc[sizeof(kWmHidReportDesc) + 1];
        int rfd = open("/config/usb_gadget/g1/functions/hid.usb0/report_desc", O_RDONLY);
        if (rfd >= 0) {
            ssize_t r = read(rfd, cur_desc, sizeof(cur_desc));
            close(rfd);
            if (r == (ssize_t)sizeof(kWmHidReportDesc) &&
                memcmp(cur_desc, kWmHidReportDesc, sizeof(kWmHidReportDesc)) == 0) {
                return true;
            }
            fprintf(stderr, "[aura_inputd] USB HID report_desc stale (%zd vs %zu B) -> rebinding UDC\n",
                    r, sizeof(kWmHidReportDesc));
        }
    }
    if (!attach && !already_linked) {
        return true;
    }

    char udc_name[64] = "";
    read_sysfs_str(udc_path, udc_name, sizeof(udc_name));
    if (!udc_name[0]) snprintf(udc_name, sizeof(udc_name), "a400000.dwc3");

    pthread_mutex_lock(&g_hidg_mu);
    if (g_hidg_fd >= 0) {
        close(g_hidg_fd);
        g_hidg_fd = -1;
    }
    pthread_mutex_unlock(&g_hidg_mu);

    // Briefly unbind UDC to attach/detach hid.usb0 cleanly alongside ffs.adb
    write_str_file(udc_path, "\n");
    usleep(80000);

    if (attach) {
        // Must unlink hid.usb0 BEFORE updating ConfigFS f_hid attributes (report_desc returns -EBUSY while refcnt > 0!)
        unlink(link_path);
        mkdir(fn_dir, 0755);
        write_str_file("/config/usb_gadget/g1/functions/hid.usb0/protocol", "0");
        write_str_file("/config/usb_gadget/g1/functions/hid.usb0/subclass", "0");
        write_str_file("/config/usb_gadget/g1/functions/hid.usb0/report_length", "8");
        write_str_file("/config/usb_gadget/g1/functions/hid.usb0/no_out_endpoint", "1");
        if (!write_bin_file("/config/usb_gadget/g1/functions/hid.usb0/report_desc",
                            kWmHidReportDesc, sizeof(kWmHidReportDesc))) {
            fprintf(stderr, "[aura_inputd] write hid.usb0/report_desc failed: %s\n", strerror(errno));
        }
        if (symlink(fn_dir, link_path) != 0) {
            fprintf(stderr, "[aura_inputd] symlink hid.usb0 failed: %s\n", strerror(errno));
        }
    } else {
        unlink(link_path);
    }

    (void)g;
    write_str_file(udc_path, udc_name);
    usleep(120000);
    bool ok = attach ? (access("/dev/hidg0", F_OK) == 0) : true;
    fprintf(stderr, "[aura_inputd] USB HID gadget attach=%d udc=%s ok=%d\n", attach ? 1 : 0, udc_name, ok ? 1 : 0);
    return ok;
}

static void send_wm_hid_status(void) {
    char out[224];
    int hidg_ok = (access("/dev/hidg0", F_OK) == 0) ? 1 : 0;
    pthread_mutex_lock(&g_wm_mu);
    snprintf(out, sizeof(out), "WM_HID_STAT %d %d %d %d %.4f %.4f %.4f %.4f %d\n",
             g_wm_hid_enabled, hidg_ok, g_wm_task_id, g_wm_hid_mode,
             g_wm_rx0, g_wm_ry0, g_wm_rx1, g_wm_ry1, g_wm_cal_state);
    pthread_mutex_unlock(&g_wm_mu);
    send_client_line(out);
}

static bool write_hidg_report_ex(const uint8_t rep[8], int max_wait_ms) {
    pthread_mutex_lock(&g_hidg_mu);
    if (g_hidg_fd < 0) {
        g_hidg_fd = open("/dev/hidg0", O_WRONLY | O_NONBLOCK);
        if (g_hidg_fd < 0) {
            pthread_mutex_unlock(&g_hidg_mu);
            return false;
        }
    }
    int64_t deadline = (max_wait_ms > 0) ? (now_ms() + max_wait_ms) : 0;
    for (;;) {
        ssize_t w = write(g_hidg_fd, rep, 8);
        if (w == 8) {
            pthread_mutex_unlock(&g_hidg_mu);
            return true;
        }
        if (w < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) {
            if (max_wait_ms <= 0) {
                pthread_mutex_unlock(&g_hidg_mu);
                return false;
            }
            int64_t rem = deadline - now_ms();
            if (rem <= 0) {
                pthread_mutex_unlock(&g_hidg_mu);
                return false;
            }
            struct pollfd pfd = { .fd = g_hidg_fd, .events = POLLOUT, .revents = 0 };
            int pr = poll(&pfd, 1, (int)rem);
            if (pr <= 0 || (pfd.revents & (POLLERR | POLLHUP | POLLNVAL))) {
                pthread_mutex_unlock(&g_hidg_mu);
                return false;
            }
            continue;
        }
        // ESHUTDOWN when cable unplugged or awaiting host enumeration; close & retry next event
        close(g_hidg_fd);
        g_hidg_fd = -1;
        pthread_mutex_unlock(&g_hidg_mu);
        return false;
    }
}

static bool write_hidg_report(const uint8_t rep[8]) {
    return write_hidg_report_ex(rep, 0);
}

static void wm_hid_emit_right_click(void) {
    uint8_t down[8] = { 2, 0x02u, 0, 0, 0, 0, 0, 0 };
    uint8_t up[8]   = { 2, 0x00u, 0, 0, 0, 0, 0, 0 };
    write_hidg_report_ex(down, 30);
    usleep(36000);
    write_hidg_report_ex(up, 30);
    g_wm_last_btns = 0;
    g_wm_last_pkt_ms = now_ms();
}

static void wm_hid_emit_scroll(int sv, int sh, int64_t now) {
    uint8_t rep[8] = {
        2, g_wm_last_btns, 0, 0, 0, 0,
        (uint8_t)(int8_t)sv, (uint8_t)(int8_t)sh
    };
    write_hidg_report_ex(rep, 20);
    g_wm_last_direct_scroll_ms = now;
}

static void handle_wm_udp_packet(const WmInputPacket *pkt, int64_t now) {
    if (g_wm_cal_busy) return;

    pthread_mutex_lock(&g_wm_mu);
    int en = g_wm_hid_enabled;
    int mode = g_wm_hid_mode;
    int cal_st = g_wm_cal_state;
    float ox = g_wm_ox, oy = g_wm_oy, ww = g_wm_w, wh = g_wm_h;
    float rx0 = g_wm_rx0, ry0 = g_wm_ry0, rx1 = g_wm_rx1, ry1 = g_wm_ry1;
    pthread_mutex_unlock(&g_wm_mu);

    if (!en || ww < 10.0f || wh < 10.0f) return;

    // Auto-lock to the exact screen displayed inside WiredMirrorGen3 only after sustained
    // real hover (>= 15 consecutive frames) if not yet calibrated; NEVER interrupt active
    // clicking/dragging or brief transient hover / probes, and back off retries to 45s.
    static int s_wm_hover_streak = 0;
    bool is_clicking = ((pkt->buttons & 7u) != 0u) || ((pkt->flags & 1u) != 0u);
    if (!is_clicking && g_wm_last_pkt_ms > 0 && (now - g_wm_last_pkt_ms) <= 120) {
        if (s_wm_hover_streak < 100) s_wm_hover_streak++;
    } else {
        s_wm_hover_streak = 0;
    }
    if (!is_clicking && s_wm_hover_streak >= 15 && mode == 0 &&
        (cal_st == WM_CAL_IDLE || cal_st == WM_CAL_NEED_RETRY) &&
        (now - g_wm_last_cal_try_ms) >= 45000) {
        g_wm_last_cal_try_ms = now;
        s_wm_hover_streak = 0;
        trigger_wm_hid_calibrate(false);
    }

    uint8_t btns = 0;
    if (pkt->buttons & 1u) btns |= 0x01u; // Left
    if (pkt->buttons & 2u) btns |= 0x02u; // Right
    if (pkt->buttons & 4u) btns |= 0x04u; // Middle
    if ((pkt->flags & 1u) && btns == 0) btns |= 0x01u; // Air-tap pinch -> Left click/drag

    // Accumulate scroll wheel (SpaceFlinger scroll_y > 0 = scroll up).
    // Skip echo from SpaceFlinger for 120ms when mouse_wheel_ex() already emitted direct HID scroll.
    int sv = 0, sh = 0;
    if ((now - g_wm_last_direct_scroll_ms) >= 120) {
        g_wm_acc_sv += pkt->scroll_y * 2.5f;
        g_wm_acc_sh += pkt->scroll_x * 2.5f;
        sv = (int)truncf(g_wm_acc_sv);
        sh = (int)truncf(g_wm_acc_sh);
        g_wm_acc_sv -= (float)sv;
        g_wm_acc_sh -= (float)sh;
        if (sv > 127) sv = 127; else if (sv < -127) sv = -127;
        if (sh > 127) sh = 127; else if (sh < -127) sh = -127;
    }

    uint8_t prev_btns = g_wm_last_btns;
    uint8_t rep[8] = {0};
    bool wrote = false;
    if (mode == 0) {
        // Collection 1 (Report ID 1): Absolute Pointer position ONLY — zero button/scroll collision!
        float u = (pkt->hit_x - ox) / ww;
        float v = (pkt->hit_y - oy) / wh;
        if (u < 0.0f) u = 0.0f; else if (u > 1.0f) u = 1.0f;
        if (v < 0.0f) v = 0.0f; else if (v > 1.0f) v = 1.0f;
        float mx = rx0 + u * (rx1 - rx0);
        float my = ry0 + v * (ry1 - ry0);
        if (mx < 0.0f) mx = 0.0f; else if (mx > 1.0f) mx = 1.0f;
        if (my < 0.0f) my = 0.0f; else if (my > 1.0f) my = 1.0f;
        uint16_t ax = (uint16_t)lroundf(mx * 32767.0f);
        uint16_t ay = (uint16_t)lroundf(my * 32767.0f);

        rep[0] = 1;
        rep[1] = 0;
        rep[2] = (uint8_t)(ax & 0xFFu);
        rep[3] = (uint8_t)((ax >> 8) & 0xFFu);
        rep[4] = (uint8_t)(ay & 0xFFu);
        rep[5] = (uint8_t)((ay >> 8) & 0xFFu);
        rep[6] = 0;
        rep[7] = 0;
        if (!g_wm_logged_pkt) {
            g_wm_logged_pkt = true;
            fprintf(stderr, "[aura_inputd] WM_HID first pkt: hit=(%.1f,%.1f) frame=(%.0f,%.0f %.0fx%.0f) uv=(%.3f,%.3f) hid=(%.3f,%.3f) btn=0x%x\n",
                    pkt->hit_x, pkt->hit_y, ox, oy, ww, wh, u, v, mx, my, btns);
        }
        wrote = write_hidg_report(rep);
        // Collection 2 (Report ID 2): Wait up to 30ms for f_hid POLLOUT after Report ID 1
        // so Linux f_hid's single in-flight USB request NEVER drops a click/release with EAGAIN!
        if (btns != prev_btns || sv != 0 || sh != 0) {
            uint8_t rep2[8] = {
                2, btns, 0, 0, 0, 0,
                (uint8_t)(int8_t)sv, (uint8_t)(int8_t)sh
            };
            bool wrote2 = write_hidg_report_ex(rep2, (btns != prev_btns) ? 30 : 15);
            wrote = wrote2;
        }
    } else {
        // Collection 2 (Report ID 2): Relative Mouse + Buttons + Scroll
        int16_t dx = 0, dy = 0;
        if (g_wm_prev_hx >= 0.0f && (now - g_wm_last_pkt_ms) < 250) {
            float fdx = (pkt->hit_x - g_wm_prev_hx) * 1.0f;
            float fdy = (pkt->hit_y - g_wm_prev_hy) * 1.0f;
            if (fdx > 3000.0f) fdx = 3000.0f; else if (fdx < -3000.0f) fdx = -3000.0f;
            if (fdy > 3000.0f) fdy = 3000.0f; else if (fdy < -3000.0f) fdy = -3000.0f;
            dx = (int16_t)lroundf(fdx);
            dy = (int16_t)lroundf(fdy);
        }
        g_wm_prev_hx = pkt->hit_x;
        g_wm_prev_hy = pkt->hit_y;

        rep[0] = 2;
        rep[1] = btns;
        rep[2] = (uint8_t)(dx & 0xFF);
        rep[3] = (uint8_t)((dx >> 8) & 0xFF);
        rep[4] = (uint8_t)(dy & 0xFF);
        rep[5] = (uint8_t)((dy >> 8) & 0xFF);
        rep[6] = (uint8_t)(int8_t)sv;
        rep[7] = (uint8_t)(int8_t)sh;
        wrote = write_hidg_report_ex(rep, (btns != prev_btns) ? 30 : 0);
    }

    g_wm_last_btns = btns;
    g_wm_last_pkt_ms = now;
    static int s_wm_btn_logs = 0;
    if (btns != prev_btns && s_wm_btn_logs < 20) {
        s_wm_btn_logs++;
        fprintf(stderr, "[aura_inputd] WM_HID btn 0x%x->0x%x dev=%u ptr=%d raw_btn=0x%x flg=0x%x wrote=%d\n",
                prev_btns, btns, pkt->device_type, pkt->pointer_type,
                pkt->buttons, pkt->flags, wrote ? 1 : 0);
    }
}

static void handle_clap_udp_packet(const ClapEventPacket *ev) {
    if (ev->source == 3u) {
        // Clap 1/2 armed confirmation tick — tactile cue even while hands are muted
        haptic_enqueue(HAP_SCROLL_TICK, 0.45f);
        return;
    }
    int muted = ev->hand_muted ? 1 : 0;
    if (ev->source == 1u) {
        haptic_enqueue(HAP_CLICK, 0.85f);
    }
    fprintf(stderr, "[aura_inputd] SpaceFlinger hand_muted=%d dt=%ums src=%u\n",
            muted, ev->dt_ms, ev->source);
    char out[96];
    snprintf(out, sizeof(out), "CLAP_MUTE %d %u %u\n", muted, ev->dt_ms, ev->source);
    send_client_line(out);
}

// ---------------- Live Hardware Refresh-Rate Watchdog (60/72/90Hz) ----------------

#define HZ_CONF_FILE "/data/adb/aurahacks/hz.conf"
#define HZ_BOOT_LOCK_FILE "/data/adb/aurahacks/hz_boot_lock"
#define HZ_STATE_DIR "/dev/.xr_60_90_unlock_state"
#define HZ_MANUAL_FILE "/dev/.xr_60_90_unlock_state/manual_hz"

static pthread_mutex_t g_hz_mu = PTHREAD_MUTEX_INITIALIZER;
static char  g_hz_target[16] = "auto";
static float g_hz_live = 0.0f;
static int   g_hz_force_check = 0;
static int   g_hz_boot_lock = 1;

static bool is_valid_hz_mode(const char *m) {
    return m && (strcmp(m, "auto") == 0 || strcmp(m, "60") == 0 ||
                 strcmp(m, "72") == 0 || strcmp(m, "90") == 0);
}

static bool hz_module_enabled(void) {
    if (access("/data/adb/aurahacks/disable_hz", F_OK) == 0) return false;
    FILE *fp = fopen("/data/adb/aurahacks/modules.conf", "r");
    if (!fp) return true;
    char line[128];
    bool en = true;
    while (fgets(line, sizeof(line), fp)) {
        if (strncmp(line, "enable_hz=0", 11) == 0) {
            en = false;
            break;
        }
    }
    fclose(fp);
    return en;
}

static void load_hz_conf(void) {
    int boot_lock = 1;
    FILE *bfp = fopen(HZ_BOOT_LOCK_FILE, "r");
    if (bfp) {
        int v = 1;
        if (fscanf(bfp, "%d", &v) == 1) boot_lock = (v != 0) ? 1 : 0;
        fclose(bfp);
    }
    char mode[16] = "";
    if (boot_lock) {
        FILE *fp = fopen(HZ_CONF_FILE, "r");
        if (fp) {
            if (fscanf(fp, "%15s", mode) != 1) mode[0] = '\0';
            fclose(fp);
        }
    }
    if (!is_valid_hz_mode(mode)) {
        FILE *fp = fopen(HZ_MANUAL_FILE, "r");
        if (fp) {
            if (fscanf(fp, "%15s", mode) != 1) mode[0] = '\0';
            fclose(fp);
        }
    }
    if (!is_valid_hz_mode(mode)) {
        snprintf(mode, sizeof(mode), "auto");
    }
    pthread_mutex_lock(&g_hz_mu);
    g_hz_boot_lock = boot_lock;
    snprintf(g_hz_target, sizeof(g_hz_target), "%s", mode);
    pthread_mutex_unlock(&g_hz_mu);
}

static void write_hz_conf_file(const char *mode) {
    char tmp[128];
    snprintf(tmp, sizeof(tmp), "%s.tmp", HZ_CONF_FILE);
    FILE *fp = fopen(tmp, "w");
    if (fp) {
        fprintf(fp, "%s\n", mode);
        fclose(fp);
        rename(tmp, HZ_CONF_FILE);
    }
}

static void save_hz_conf(const char *mode) {
    if (!is_valid_hz_mode(mode)) return;
    mkdir("/data/adb/aurahacks", 0755);
    mkdir(HZ_STATE_DIR, 0755);
    pthread_mutex_lock(&g_hz_mu);
    int boot_lock = g_hz_boot_lock;
    pthread_mutex_unlock(&g_hz_mu);
    write_hz_conf_file(boot_lock ? mode : "auto");
    if (strcmp(mode, "auto") == 0) {
        unlink(HZ_MANUAL_FILE);
    } else {
        FILE *fp = fopen(HZ_MANUAL_FILE, "w");
        if (fp) {
            fprintf(fp, "%s\n", mode);
            fclose(fp);
        }
    }
}

static float query_cpm_hz_live(void) {
    FILE *fp = popen("service call cpm 47 2>/dev/null", "r");
    if (!fp) return 0.0f;
    char line[256];
    float hz = 0.0f;
    while (fgets(line, sizeof(line), fp)) {
        char *p = strstr(line, "Parcel(");
        if (!p) continue;
        p += 7;
        while (*p) {
            while (*p == ' ' || *p == '\t') p++;
            unsigned int word = 0;
            int hex_cnt = 0;
            while (hex_cnt < 8 && isxdigit((unsigned char)p[hex_cnt])) hex_cnt++;
            if (hex_cnt == 8 && (p[8] == ' ' || p[8] == '\t' || p[8] == ')' || p[8] == '\'' || p[8] == '\0')) {
                sscanf(p, "%8x", &word);
                if (word != 0u) {
                    float f = 0.0f;
                    memcpy(&f, &word, sizeof(f));
                    if (f >= 24.0f && f <= 240.0f) {
                        hz = f;
                        break;
                    }
                }
                p += 8;
            } else {
                while (*p && *p != ' ' && *p != '\t') p++;
            }
        }
        if (hz > 0.0f) break;
    }
    pclose(fp);
    return hz;
}

/* Locale-independent hardware display readout (matches XREAL 1 Ultra / 3840 x 1200 in any UI language). */
static void query_live_display_hz(float *out_hz, bool *out_screen_on) {
    float disp_hz = 0.0f;
    bool screen_on = false;
    bool found_disp = false;
    FILE *fp = popen("dumpsys display 2>/dev/null", "r");
    if (fp) {
        char line[4096];
        while (fgets(line, sizeof(line), fp)) {
            if (strstr(line, "DisplayDeviceInfo{") == NULL) continue;
            if (strstr(line, "XREAL") == NULL && strstr(line, "3840 x 1200") == NULL &&
                strstr(line, "type EXTERNAL") == NULL) {
                continue;
            }
            found_disp = true;
            char *rp = strstr(line, "renderFrameRate ");
            if (rp) {
                float f = 0.0f;
                if (sscanf(rp, "renderFrameRate %f", &f) == 1 && f >= 24.0f && f <= 240.0f) {
                    disp_hz = f;
                }
            }
            if (strstr(line, "state ON") != NULL || strstr(line, "committedState ON") != NULL) {
                screen_on = true;
            }
            break;
        }
        pclose(fp);
    }
    if (disp_hz <= 0.0f) {
        disp_hz = query_cpm_hz_live();
        if (!found_disp && disp_hz > 0.0f) screen_on = true;
    }
    if (out_hz) *out_hz = disp_hz;
    if (out_screen_on) *out_screen_on = screen_on;
}

static void send_hz_state(void) {
    char target[16];
    float live;
    pthread_mutex_lock(&g_hz_mu);
    snprintf(target, sizeof(target), "%s", g_hz_target);
    live = g_hz_live;
    pthread_mutex_unlock(&g_hz_mu);
    char out[64];
    if (live > 10.0f) {
        snprintf(out, sizeof(out), "HZ_STATE %s %.1f\n", target, live);
    } else {
        snprintf(out, sizeof(out), "HZ_STATE %s 0\n", target);
    }
    send_client_line(out);
}

static void enforce_hz_target_cpm(const char *mode, bool nudge_reset) {
    char cmd[256];
    if (strcmp(mode, "auto") == 0) {
        snprintf(cmd, sizeof(cmd),
                 "service call cpm 49 f 0 >/dev/null 2>&1; "
                 "if [ -x /data/adb/ksu/bin/xr-dpin-watch ]; then /data/adb/ksu/bin/xr-dpin-watch --reapply >/dev/null 2>&1; "
                 "else service call cpm 53 i32 0 >/dev/null 2>&1; fi");
        system(cmd);
        return;
    }
    if (nudge_reset) {
        // CPM sometimes caches the previous target after unlock/SystemUI restart and ignores a duplicate call;
        // briefly nudge via 0 (auto) or alternate rate before locking target Hz.
        const char *alt = (strcmp(mode, "60") == 0) ? "72" : "60";
        snprintf(cmd, sizeof(cmd),
                 "service call cpm 53 i32 0 >/dev/null 2>&1; "
                 "service call cpm 49 f %s >/dev/null 2>&1; "
                 "sleep 0.2; "
                 "service call cpm 49 f %s >/dev/null 2>&1",
                 alt, mode);
    } else {
        snprintf(cmd, sizeof(cmd),
                 "service call cpm 53 i32 0 >/dev/null 2>&1; "
                 "service call cpm 49 f %s >/dev/null 2>&1",
                 mode);
    }
    system(cmd);
}

static void *hz_watchdog_worker_main(void *arg) {
    (void)arg;
    load_hz_conf();
    bool prev_screen_on = false;
    float last_sent_live = -1.0f;
    char last_sent_target[16] = "";
    int64_t last_poll_ms = 0;
    int64_t last_reapply_ms = 0;

    usleep(800000); // let boot/startup settle 800ms
    while (g_running) {
        int force = 0;
        char target[16];
        pthread_mutex_lock(&g_hz_mu);
        force = g_hz_force_check;
        g_hz_force_check = 0;
        snprintf(target, sizeof(target), "%s", g_hz_target);
        pthread_mutex_unlock(&g_hz_mu);

        int64_t now = now_ms();
        if (force || last_poll_ms == 0 || (now - last_poll_ms) >= 3000) {
            last_poll_ms = now;
            if (force == 2) {
                // Explicit user command: apply immediately (no extra wait)
                enforce_hz_target_cpm(target, false);
                usleep(450000);
            }
            float live_hz = 0.0f;
            bool screen_on = false;
            query_live_display_hz(&live_hz, &screen_on);

            bool woke_up = (screen_on && !prev_screen_on);
            prev_screen_on = screen_on;

            if (hz_module_enabled() && screen_on && strcmp(target, "auto") != 0) {
                float target_f = (float)atoi(target);
                if (target_f >= 50.0f && live_hz > 10.0f && fabsf(live_hz - target_f) > 1.5f) {
                    if (force || woke_up || (now - last_reapply_ms) >= 5000) {
                        last_reapply_ms = now;
                        fprintf(stderr, "[aura_inputd] HZ_WATCHDOG drift live=%.1fHz != target=%sHz (woke=%d force=%d) -> enforcing\n",
                                live_hz, target, woke_up ? 1 : 0, force);
                        enforce_hz_target_cpm(target, false);
                        usleep(450000);
                        query_live_display_hz(&live_hz, &screen_on);
                        if (screen_on && live_hz > 10.0f && fabsf(live_hz - target_f) > 1.5f) {
                            fprintf(stderr, "[aura_inputd] HZ_WATCHDOG still %.1fHz -> applying reset nudge to %sHz\n",
                                    live_hz, target);
                            enforce_hz_target_cpm(target, true);
                            usleep(450000);
                            query_live_display_hz(&live_hz, &screen_on);
                        }
                        fprintf(stderr, "[aura_inputd] HZ_WATCHDOG verified live=%.1fHz (target=%sHz)\n",
                                live_hz, target);
                    }
                }
            }

            pthread_mutex_lock(&g_hz_mu);
            g_hz_live = live_hz;
            pthread_mutex_unlock(&g_hz_mu);

            if (force || fabsf(live_hz - last_sent_live) > 0.5f || strcmp(target, last_sent_target) != 0) {
                last_sent_live = live_hz;
                snprintf(last_sent_target, sizeof(last_sent_target), "%s", target);
                send_hz_state();
            }
        }
        usleep(200000); // 200ms responsive sleep for user HZ switches
    }
    return NULL;
}

static void tick_wm_hid_watchdog(int64_t now) {
    if (g_wm_last_btns != 0 && (now - g_wm_last_pkt_ms) >= 160) {
        // Safety auto-release always via Report ID 2 (button collection)
        uint8_t rep[8] = { 2, 0, 0, 0, 0, 0, 0, 0 };
        g_wm_last_btns = 0;
        write_hidg_report_ex(rep, 30);
    }
}

static int setup_wm_udp_server(void) {
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) return -1;
    int one = 1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons(WM_UDP_PORT);
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        perror("bind wm_udp");
        close(fd);
        return -1;
    }
    fcntl(fd, F_SETFL, O_NONBLOCK);
    return fd;
}

static pthread_mutex_t g_panel_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t g_panel_cv = PTHREAD_COND_INITIALIZER;
static bool g_panel_need_send = false;
static bool g_panel_need_sync = false;
static bool g_panel_force_bump = false;
static char g_last_ov1[96] = "";
static char g_last_ov2[96] = "";

static int panel_prop_get(const char *key, char *buf, size_t cap) {
    char tmp[PROP_VALUE_MAX];
    int n = __system_property_get(key, tmp);
    if (n <= 0) {
        if (cap > 0) buf[0] = '\0';
        return 0;
    }
    snprintf(buf, cap, "%s", tmp);
    return n;
}

static void panel_prop_set(const char *key, const char *val) {
    if (__system_property_set(key, val) != 0) {
        // Fallback if property service transiently busy
        char cmd[256];
        snprintf(cmd, sizeof(cmd), "setprop '%s' '%s'", key, val);
        run_shell_bg(cmd);
    }
}

static unsigned int panel_bump_ver(void) {
    char buf[32];
    unsigned int v = 1;
    if (panel_prop_get("debug.aurahacks.panel_ver", buf, sizeof(buf)) > 0) {
        unsigned long parsed = strtoul(buf, NULL, 10);
        if (parsed > 0 && parsed < 0x7fffffffUL) v = (unsigned int)parsed;
    }
    v++;
    snprintf(buf, sizeof(buf), "%u", v);
    panel_prop_set("debug.aurahacks.panel_ver", buf);
    return v;
}

static int load_panel_rules(PanelRule *rules, int max_rules) {
    FILE *fp = fopen(PANEL_OV_FILE, "r");
    if (!fp) return 0;
    int count = 0;
    char line[256];
    while (count < max_rules && fgets(line, sizeof(line), fp)) {
        char *eq = strchr(line, '=');
        if (!eq) continue;
        *eq = '\0';
        char *k = line;
        char *v = eq + 1;
        while (*k == ' ' || *k == '\t') k++;
        size_t kl = strlen(k);
        while (kl > 0 && (k[kl - 1] == ' ' || k[kl - 1] == '\r' || k[kl - 1] == '\n')) k[--kl] = '\0';
        if (kl == 0 || k[0] == '#') continue;
        int sval = atoi(v);
        if (sval < 0) sval = 0;
        if (sval > 150) sval = 150;
        snprintf(rules[count].key, sizeof(rules[count].key), "%s", k);
        rules[count].strength = sval;
        count++;
    }
    fclose(fp);
    return count;
}

static int find_rule_strength(const PanelRule *rules, int count, const char *pkg, int task_id) {
    if (pkg && pkg[0]) {
        for (int i = 0; i < count; i++) {
            if (strcmp(rules[i].key, pkg) == 0) return rules[i].strength;
        }
    }
    if (task_id > 0) {
        char tkey[32];
        snprintf(tkey, sizeof(tkey), "task:%d", task_id);
        for (int i = 0; i < count; i++) {
            if (strcmp(rules[i].key, tkey) == 0) return rules[i].strength;
        }
    }
    return -1;
}

static bool save_panel_rule_change(const char *key, const char *mode) {
    if (!key || !key[0]) return false;
    // Sanitize key: allow alphanumeric, '.', '_', '-', ':' only
    for (const char *p = key; *p; p++) {
        char c = *p;
        if (!((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
              (c >= '0' && c <= '9') || c == '.' || c == '_' || c == '-' || c == ':')) {
            return false;
        }
    }
    mkdir(PANEL_CONF_DIR, 0755);
    PanelRule rules[MAX_PANEL_RULES];
    int count = load_panel_rules(rules, MAX_PANEL_RULES);

    bool remove_rule = (strcmp(mode, "auto") == 0 || strcmp(mode, "clear") == 0 || strcmp(mode, "-1") == 0);
    int new_val = 0;
    if (!remove_rule) {
        if (strcmp(mode, "flat") == 0 || strcmp(mode, "off") == 0) {
            new_val = 0;
        } else {
            new_val = atoi(mode);
            if (new_val < 0) new_val = 0;
            if (new_val > 150) new_val = 150;
        }
    }

    int out_count = 0;
    PanelRule out[MAX_PANEL_RULES];
    bool replaced = false;
    for (int i = 0; i < count; i++) {
        if (strcmp(rules[i].key, key) == 0) {
            if (!remove_rule && !replaced && out_count < MAX_PANEL_RULES) {
                snprintf(out[out_count].key, sizeof(out[out_count].key), "%s", key);
                out[out_count].strength = new_val;
                out_count++;
                replaced = true;
            }
        } else if (out_count < MAX_PANEL_RULES) {
            out[out_count++] = rules[i];
        }
    }
    if (!remove_rule && !replaced && out_count < MAX_PANEL_RULES) {
        snprintf(out[out_count].key, sizeof(out[out_count].key), "%s", key);
        out[out_count].strength = new_val;
        out_count++;
    }

    char tmp_path[128];
    snprintf(tmp_path, sizeof(tmp_path), "%s.tmp", PANEL_OV_FILE);
    FILE *fp = fopen(tmp_path, "w");
    if (!fp) return false;
    for (int i = 0; i < out_count; i++) {
        fprintf(fp, "%s=%d\n", out[i].key, out[i].strength);
    }
    fclose(fp);
    rename(tmp_path, PANEL_OV_FILE);
    return true;
}

static void save_panel_global_conf(int strength, float min_aspect, float supersample) {
    mkdir(PANEL_CONF_DIR, 0755);
    char tmp_path[128];
    snprintf(tmp_path, sizeof(tmp_path), "%s.tmp", PANEL_CONF_FILE);
    FILE *fp = fopen(tmp_path, "w");
    if (!fp) return;
    fprintf(fp, "strength=%d\nmin_aspect=%.2f\nsupersample=%.2f\n",
            strength, min_aspect, supersample);
    fclose(fp);
    rename(tmp_path, PANEL_CONF_FILE);
}

static void restore_panel_global_conf_on_boot(void) {
    char buf[32];
    if (panel_prop_get("debug.aurahacks.panel_ver", buf, sizeof(buf)) > 0) {
        return; // Already restored by KernelSU post-fs-data.sh
    }
    int strength = 85;
    float min_aspect = 1.50f;
    float supersample = 2.0f;
    FILE *fp = fopen(PANEL_CONF_FILE, "r");
    if (fp) {
        char line[128];
        while (fgets(line, sizeof(line), fp)) {
            if (strncmp(line, "strength=", 9) == 0) strength = atoi(line + 9);
            else if (strncmp(line, "min_aspect=", 11) == 0) min_aspect = (float)atof(line + 11);
            else if (strncmp(line, "supersample=", 12) == 0) supersample = (float)atof(line + 12);
        }
        fclose(fp);
    }
    if (strength < 0) strength = 0;
    if (strength > 150) strength = 150;
    if (min_aspect < 0.0f) min_aspect = 0.0f;
    if (supersample < 1.0f) supersample = 1.0f;
    if (supersample > 3.0f) supersample = 3.0f;

    char s1[16], s2[16], s3[16];
    snprintf(s1, sizeof(s1), "%d", strength);
    snprintf(s2, sizeof(s2), "%.2f", min_aspect);
    snprintf(s3, sizeof(s3), "%.2f", supersample);
    panel_prop_set("debug.aurahacks.curve_str", s1);
    panel_prop_set("debug.aurahacks.curve_asp", s2);
    panel_prop_set("debug.aurahacks.panel_ss", s3);
    panel_prop_set("debug.aurahacks.panel_ver", "1");
}

// ---------------- Virtual Keyboard (VKB) Comfort & Per-Task Follow Mode ----------------

static int clamp_int_range(int v, int lo, int hi) {
    if (v < lo) return lo;
    if (v > hi) return hi;
    return v;
}

static void save_vkb_conf(int en, int scale_pct, int y_cm, int z_cm, int swype) {
    mkdir(PANEL_CONF_DIR, 0755);
    char tmp_path[128];
    snprintf(tmp_path, sizeof(tmp_path), "%s.tmp", VKB_CONF_FILE);
    FILE *fp = fopen(tmp_path, "w");
    if (!fp) return;
    fprintf(fp, "en=%d\nscale=%d\ny_cm=%d\nz_cm=%d\nswype=%d\n",
            en, scale_pct, y_cm, z_cm, swype);
    fclose(fp);
    rename(tmp_path, VKB_CONF_FILE);
}

static void apply_vkb_props(int en, int scale_pct, int y_cm, int z_cm, int swype) {
    char s_scale[16], s_y[16], s_z[16];
    snprintf(s_scale, sizeof(s_scale), "%.2f", scale_pct / 100.0f);
    snprintf(s_y, sizeof(s_y), "%.3f", y_cm / 100.0f);
    snprintf(s_z, sizeof(s_z), "%.3f", z_cm / 100.0f);

    panel_prop_set("debug.aurahacks.vkb_en", en ? "1" : "0");
    panel_prop_set("debug.aurahacks.vkb_scale", s_scale);
    panel_prop_set("debug.aurahacks.vkb_y_off", s_y);
    panel_prop_set("debug.aurahacks.vkb_z_off", s_z);
    panel_prop_set("debug.aurahacks.vkb_swype", swype ? "1" : "0");

    if (en) {
        panel_prop_set("persist.ix.moohan.sysui.distance_scaler.vkb_near_scale_override", "0.0");
        panel_prop_set("persist.ix.moohan.sysui.vkb.panel_gap_degrees", "0.5");
        panel_prop_set("persist.ix.moohan.sysui.vkb.max_below_panel_top_degrees", "18.0");
        panel_prop_set("persist.ix.moohan.sysui.mini_mode_controller.target.default_distance", "0.65");
        panel_prop_set("persist.ix.moohan.sysui.mini_mode_controller.target.min_distance", "0.38");
    } else {
        panel_prop_set("persist.ix.moohan.sysui.distance_scaler.vkb_near_scale_override", "-1.0");
        panel_prop_set("persist.ix.moohan.sysui.vkb.panel_gap_degrees", "2.6");
        panel_prop_set("persist.ix.moohan.sysui.vkb.max_below_panel_top_degrees", "28.0");
    }
}

static void send_vkb_stat(void) {
    int en, sc, yc, zc, sw;
    pthread_mutex_lock(&g_vkb_mu);
    en = g_vkb_en;
    sc = g_vkb_scale_pct;
    yc = g_vkb_y_cm;
    zc = g_vkb_z_cm;
    sw = g_vkb_swype;
    pthread_mutex_unlock(&g_vkb_mu);
    char line[96];
    snprintf(line, sizeof(line), "VKB_STAT %d %d %d %d %d\n", en, sc, yc, zc, sw);
    send_client_line(line);
}

static void load_and_apply_vkb_conf(void) {
    int en = 1, sc = 135, yc = 10, zc = -8, sw = 1;
    FILE *fp = fopen(VKB_CONF_FILE, "r");
    if (fp) {
        char line[128];
        while (fgets(line, sizeof(line), fp)) {
            if (strncmp(line, "en=", 3) == 0) en = atoi(line + 3) != 0 ? 1 : 0;
            else if (strncmp(line, "scale=", 6) == 0) sc = atoi(line + 6);
            else if (strncmp(line, "y_cm=", 5) == 0) yc = atoi(line + 5);
            else if (strncmp(line, "z_cm=", 5) == 0) zc = atoi(line + 5);
            else if (strncmp(line, "swype=", 6) == 0) sw = atoi(line + 6) != 0 ? 1 : 0;
        }
        fclose(fp);
    }
    sc = clamp_int_range(sc, 80, 180);
    yc = clamp_int_range(yc, -25, 35);
    zc = clamp_int_range(zc, -35, 35);

    pthread_mutex_lock(&g_vkb_mu);
    g_vkb_en = en;
    g_vkb_scale_pct = sc;
    g_vkb_y_cm = yc;
    g_vkb_z_cm = zc;
    g_vkb_swype = sw;
    pthread_mutex_unlock(&g_vkb_mu);

    apply_vkb_props(en, sc, yc, zc, sw);
}

static void follow_serialize_locked(char *out, size_t cap) {
    if (cap == 0) return;
    out[0] = '\0';
    size_t used = 0;
    for (int i = 0; i < g_follow_task_count; i++) {
        if (g_follow_tasks[i].task_id <= 0 || g_follow_tasks[i].mode <= 0) continue;
        char pair[24];
        int n = snprintf(pair, sizeof(pair), "%s%d:%d",
                         (used > 0) ? "," : "",
                         g_follow_tasks[i].task_id,
                         g_follow_tasks[i].mode);
        if (n <= 0) continue;
        if (used + (size_t)n >= cap || used + (size_t)n > 90) break;
        memcpy(out + used, pair, (size_t)n);
        used += (size_t)n;
        out[used] = '\0';
    }
}

static bool follow_has_active_tasks(void) {
    pthread_mutex_lock(&g_follow_mu);
    bool active = (g_follow_task_count > 0);
    pthread_mutex_unlock(&g_follow_mu);
    return active;
}

static void follow_sync_prop_and_maybe_send(bool send_to_client, bool force_prop) {
    char csv[96] = "";
    bool need_set = false;
    pthread_mutex_lock(&g_follow_mu);
    follow_serialize_locked(csv, sizeof(csv));
    if (force_prop || strcmp(csv, g_last_follow_csv) != 0) {
        snprintf(g_last_follow_csv, sizeof(g_last_follow_csv), "%s", csv);
        need_set = true;
    }
    pthread_mutex_unlock(&g_follow_mu);

    if (need_set) {
        panel_prop_set("debug.aurahacks.follow_tasks", csv);
    }
    if (send_to_client) {
        char line[128];
        snprintf(line, sizeof(line), "FOLLOW_STAT %s\n", csv);
        send_client_line(line);
    }
}

static void follow_set_task(int task_id, int mode) {
    if (task_id <= 0) return;
    mode = clamp_int_range(mode, 0, 2);
    pthread_mutex_lock(&g_follow_mu);
    int idx = -1;
    for (int i = 0; i < g_follow_task_count; i++) {
        if (g_follow_tasks[i].task_id == task_id) {
            idx = i;
            break;
        }
    }
    if (mode == 0) {
        if (idx >= 0) {
            for (int i = idx; i + 1 < g_follow_task_count; i++) {
                g_follow_tasks[i] = g_follow_tasks[i + 1];
            }
            g_follow_task_count--;
        }
    } else if (idx >= 0) {
        g_follow_tasks[idx].mode = mode;
    } else {
        if (g_follow_task_count >= MAX_FOLLOW_TASKS) {
            for (int i = 0; i + 1 < MAX_FOLLOW_TASKS; i++) {
                g_follow_tasks[i] = g_follow_tasks[i + 1];
            }
            g_follow_task_count = MAX_FOLLOW_TASKS - 1;
        }
        g_follow_tasks[g_follow_task_count].task_id = task_id;
        g_follow_tasks[g_follow_task_count].mode = mode;
        g_follow_task_count++;
    }
    pthread_mutex_unlock(&g_follow_mu);

    fprintf(stderr, "[aura_inputd] FOLLOW_SET task=%d mode=%d\n", task_id, mode);
    follow_sync_prop_and_maybe_send(true, true);
}

static void follow_prune_dead_tasks(const PanelTaskInfo *tasks, int task_count, bool notify_if_pruned) {
    bool pruned = false;
    pthread_mutex_lock(&g_follow_mu);
    int out_n = 0;
    for (int i = 0; i < g_follow_task_count; i++) {
        bool alive = false;
        for (int j = 0; j < task_count; j++) {
            if (tasks[j].task_id == g_follow_tasks[i].task_id) {
                alive = true;
                break;
            }
        }
        if (alive) {
            g_follow_tasks[out_n++] = g_follow_tasks[i];
        } else {
            pruned = true;
        }
    }
    g_follow_task_count = out_n;
    pthread_mutex_unlock(&g_follow_mu);

    if (pruned) {
        follow_sync_prop_and_maybe_send(notify_if_pruned, false);
    }
}

static bool follow_is_task_followed(int task_id) {
    if (task_id <= 0) return false;
    bool found = false;
    pthread_mutex_lock(&g_follow_mu);
    for (int i = 0; i < g_follow_task_count; i++) {
        if (g_follow_tasks[i].task_id == task_id && g_follow_tasks[i].mode > 0) {
            found = true;
            break;
        }
    }
    pthread_mutex_unlock(&g_follow_mu);
    return found;
}

// ---------------- Spatial Window Tiling Option A Engine (workspace.conf + tile_cmd) ----------------

static void save_workspace_conf(int preset, int dist_cm, int gap_cm, int wrap_pct) {
    mkdir(PANEL_CONF_DIR, 0755);
    char tmp_path[128];
    snprintf(tmp_path, sizeof(tmp_path), "%s.tmp", WORKSPACE_CONF_FILE);
    FILE *fp = fopen(tmp_path, "w");
    if (!fp) return;
    fprintf(fp, "preset=%d\ndist_cm=%d\ngap_cm=%d\nwrap_pct=%d\n",
            preset, dist_cm, gap_cm, wrap_pct);
    fclose(fp);
    rename(tmp_path, WORKSPACE_CONF_FILE);
}

static void load_workspace_conf(void) {
    int preset = 2, dist_cm = 165, gap_cm = 3, wrap_pct = 85;
    FILE *fp = fopen(WORKSPACE_CONF_FILE, "r");
    if (fp) {
        char line[128];
        while (fgets(line, sizeof(line), fp)) {
            if (strncmp(line, "preset=", 7) == 0) preset = atoi(line + 7);
            else if (strncmp(line, "dist_cm=", 8) == 0) dist_cm = atoi(line + 8);
            else if (strncmp(line, "gap_cm=", 7) == 0) gap_cm = atoi(line + 7);
            else if (strncmp(line, "wrap_pct=", 9) == 0) wrap_pct = atoi(line + 9);
        }
        fclose(fp);
    }
    preset = clamp_int_range(preset, 1, 5);
    dist_cm = clamp_int_range(dist_cm, 100, 240);
    gap_cm = clamp_int_range(gap_cm, 1, 10);
    wrap_pct = clamp_int_range(wrap_pct, 0, 100);

    pthread_mutex_lock(&g_tile_mu);
    g_tile_preset = preset;
    g_tile_dist_cm = dist_cm;
    g_tile_gap_cm = gap_cm;
    g_tile_wrap_pct = wrap_pct;
    g_tile_last_count = 0;
    g_last_tiled_csv[0] = '\0';
    pthread_mutex_unlock(&g_tile_mu);
    panel_prop_set("debug.aurahacks.tile_cmd", "");
}

static void send_tile_stat(void) {
    int preset, dist_cm, gap_cm, wrap_pct, count;
    pthread_mutex_lock(&g_tile_mu);
    preset = g_tile_preset;
    dist_cm = g_tile_dist_cm;
    gap_cm = g_tile_gap_cm;
    wrap_pct = g_tile_wrap_pct;
    count = g_tile_last_count;
    pthread_mutex_unlock(&g_tile_mu);
    char line[96];
    snprintf(line, sizeof(line), "TILE_STAT %d %d %d %d %d\n",
             preset, dist_cm, gap_cm, wrap_pct, count);
    send_client_line(line);
}

typedef struct {
    int preset;
    int dist_cm;
    int gap_cm;
    int wrap_pct;
    int exclude_tid;
} TileApplyReq;

static int query_home_space_tasks(PanelTaskInfo *tasks, int max_tasks,
                                  const PanelRule *rules, int rule_count);

static void *tile_apply_worker(void *arg) {
    TileApplyReq *req = (TileApplyReq *)arg;
    if (!req) return NULL;
    int preset = clamp_int_range(req->preset, 1, 5);
    int dist_cm = clamp_int_range(req->dist_cm, 100, 240);
    int gap_cm = clamp_int_range(req->gap_cm, 1, 10);
    int wrap_pct = clamp_int_range(req->wrap_pct, 0, 100);
    int exclude_tid = req->exclude_tid;
    free(req);

    PanelTaskInfo tasks[MAX_PANEL_TASKS];
    int n = query_home_space_tasks(tasks, MAX_PANEL_TASKS, NULL, 0);

    // Collect visible Home Space tasks, skipping exclude_tid & body-anchored Follow windows
    PanelTaskInfo eligible[MAX_PANEL_TASKS];
    int elig_n = 0;
    bool has_other_app = false;
    for (int i = 0; i < n && elig_n < MAX_PANEL_TASKS; i++) {
        if (!tasks[i].visible || tasks[i].task_id <= 0) continue;
        if (exclude_tid > 0 && tasks[i].task_id == exclude_tid) continue;
        if (follow_is_task_followed(tasks[i].task_id)) continue;
        if (strcmp(tasks[i].pkg, "com.xreal.aurahacks") != 0) {
            has_other_app = true;
        }
        eligible[elig_n++] = tasks[i];
    }

    // If any non-AuraHacks workspace app is open, exclude AuraHacks windows from tiling
    PanelTaskInfo ordered[MAX_PANEL_TASKS];
    int ord_n = 0;
    for (int i = 0; i < elig_n; i++) {
        if (has_other_app && strcmp(eligible[i].pkg, "com.xreal.aurahacks") == 0) continue;
        ordered[ord_n++] = eligible[i];
    }

    // Smart Hero Ordering: spotlight Mac WiredMirrorGen3 at slot 0 whenever visible
    int wm_idx = -1;
    for (int i = 0; i < ord_n; i++) {
        if (strcmp(ordered[i].pkg, "com.google.android.apps.vr.wiredmirror") == 0) {
            wm_idx = i;
            break;
        }
    }
    if (wm_idx > 0) {
        PanelTaskInfo hero = ordered[wm_idx];
        for (int i = wm_idx; i > 0; i--) {
            ordered[i] = ordered[i - 1];
        }
        ordered[0] = hero;
    }

    int take = ord_n > 4 ? 4 : ord_n;
    char tids_csv[64] = "";
    size_t used = 0;
    for (int i = 0; i < take; i++) {
        char piece[16];
        int pn = snprintf(piece, sizeof(piece), "%s%d", (i > 0) ? "," : "", ordered[i].task_id);
        if (pn <= 0 || used + (size_t)pn >= sizeof(tids_csv)) break;
        memcpy(tids_csv + used, piece, (size_t)pn);
        used += (size_t)pn;
        tids_csv[used] = '\0';
    }

    unsigned int seq = 0;
    pthread_mutex_lock(&g_tile_mu);
    g_tile_preset = preset;
    g_tile_dist_cm = dist_cm;
    g_tile_gap_cm = gap_cm;
    g_tile_wrap_pct = wrap_pct;
    g_tile_last_count = take;
    snprintf(g_last_tiled_csv, sizeof(g_last_tiled_csv), "%s", tids_csv);
    if (take > 0) seq = ++g_tile_seq;
    pthread_mutex_unlock(&g_tile_mu);

    save_workspace_conf(preset, dist_cm, gap_cm, wrap_pct);
    if (take > 0) {
        char prop_val[92];
        snprintf(prop_val, sizeof(prop_val), "%u:%d:%d:%d:%d:%s",
                 seq, preset, dist_cm, gap_cm, wrap_pct, tids_csv);
        panel_prop_set("debug.aurahacks.tile_cmd", prop_val);
        haptic_enqueue(HAP_CLICK, 0.75f);
    }
    fprintf(stderr, "[aura_inputd] TILE_APPLY seq=%u preset=%d dist=%dcm gap=%dcm wrap=%d%% n=%d tids=%s\n",
            seq, preset, dist_cm, gap_cm, wrap_pct, take, tids_csv);
    send_tile_stat();
    return NULL;
}

static void handle_tile_group(int dyaw_mrad, int dpitch_mrad, int ddist_cm) {
    dyaw_mrad = clamp_int_range(dyaw_mrad, -3142, 3142);
    dpitch_mrad = clamp_int_range(dpitch_mrad, -1000, 1000);
    ddist_cm = clamp_int_range(ddist_cm, -140, 140);

    char tids_csv[64] = "";
    int preset = 2, dist_cm = 165, gap_cm = 3, wrap_pct = 85;
    int actual_ddist = 0;
    unsigned int seq = 0;

    pthread_mutex_lock(&g_tile_mu);
    if (g_last_tiled_csv[0] != '\0') {
        int next_dist = clamp_int_range(g_tile_dist_cm + ddist_cm, 100, 240);
        actual_ddist = next_dist - g_tile_dist_cm;
        g_tile_dist_cm = next_dist;
        preset = g_tile_preset;
        dist_cm = g_tile_dist_cm;
        gap_cm = g_tile_gap_cm;
        wrap_pct = g_tile_wrap_pct;
        snprintf(tids_csv, sizeof(tids_csv), "%s", g_last_tiled_csv);
        seq = ++g_tile_seq;
    }
    pthread_mutex_unlock(&g_tile_mu);

    if (tids_csv[0] != '\0') {
        save_workspace_conf(preset, dist_cm, gap_cm, wrap_pct);
        char prop_val[92];
        snprintf(prop_val, sizeof(prop_val), "%u:G:%d:%d:%d:%s",
                 seq, dyaw_mrad, dpitch_mrad, actual_ddist, tids_csv);
        panel_prop_set("debug.aurahacks.tile_cmd", prop_val);
        haptic_enqueue(HAP_CLICK, 0.55f);
        fprintf(stderr, "[aura_inputd] TILE_GROUP seq=%u dyaw=%d dpitch=%d ddist=%d dist=%dcm tids=%s\n",
                seq, dyaw_mrad, dpitch_mrad, actual_ddist, dist_cm, tids_csv);
    }
    send_tile_stat();
}

static void handle_tile_near(int task_id, int dist_cm) {
    if (task_id <= 0) return;
    dist_cm = clamp_int_range(dist_cm, 32, 65);
    unsigned int seq = 0;
    pthread_mutex_lock(&g_tile_mu);
    seq = ++g_tile_seq;
    pthread_mutex_unlock(&g_tile_mu);

    char prop_val[64];
    snprintf(prop_val, sizeof(prop_val), "%u:N:%d:%d", seq, dist_cm, task_id);
    panel_prop_set("debug.aurahacks.tile_cmd", prop_val);
    haptic_enqueue(HAP_CLICK, 0.70f);
    fprintf(stderr, "[aura_inputd] TILE_NEAR seq=%u task=%d dist=%dcm\n", seq, task_id, dist_cm);

    char reply[64];
    snprintf(reply, sizeof(reply), "TILE_NEAR_OK %d %d\n", task_id, dist_cm);
    send_client_line(reply);
}

// ---------------- Near-Field 2-Finger Direct Poke Config (poke.conf) ----------------

static void save_poke_conf(int en, int min_dist_cm, int hover_cm, int touch_mm) {
    mkdir(PANEL_CONF_DIR, 0755);
    char tmp_path[128];
    snprintf(tmp_path, sizeof(tmp_path), "%s.tmp", POKE_CONF_FILE);
    FILE *fp = fopen(tmp_path, "w");
    if (!fp) return;
    fprintf(fp, "en=%d\nmin_dist_cm=%d\nhover_cm=%d\ntouch_mm=%d\n",
            en, min_dist_cm, hover_cm, touch_mm);
    fclose(fp);
    rename(tmp_path, POKE_CONF_FILE);
}

static void apply_poke_props(int en, int min_dist_cm, int hover_cm, int touch_mm) {
    char s_dist[16], s_hover[16], s_touch[16];
    snprintf(s_dist, sizeof(s_dist), "%.2f", min_dist_cm / 100.0f);
    snprintf(s_hover, sizeof(s_hover), "%.3f", hover_cm / 100.0f);
    snprintf(s_touch, sizeof(s_touch), "%.4f", touch_mm / 1000.0f);

    panel_prop_set("debug.aurahacks.near_poke_en", en ? "1" : "0");
    panel_prop_set("debug.aurahacks.near_min_dist", s_dist);

    if (en) {
        panel_prop_set("persist.axrif.hand_poke.hover_enter_range", s_hover);
        panel_prop_set("persist.axrif.hand_poke.hover_exit_range", "0.220");
        panel_prop_set("persist.axrif.hand_poke.front_touch_collision_range", s_touch);
        panel_prop_set("persist.axrif.hand_poke.back_touch_collision_range", "0.100");
        panel_prop_set("persist.ix.moohan.sysui.freeform.saddle_curve_min_dist", s_dist);
        panel_prop_set("persist.xr.sysui.transform_updater.spatial_continuity_min_distance", "0.30");
        panel_prop_set("persist.spaceflinger.panel.near_fade_alpha.distance", "0.18");
    } else {
        panel_prop_set("persist.axrif.hand_poke.hover_enter_range", "0.05");
        panel_prop_set("persist.axrif.hand_poke.hover_exit_range", "0.21");
        panel_prop_set("persist.axrif.hand_poke.front_touch_collision_range", "0.002");
        panel_prop_set("persist.axrif.hand_poke.back_touch_collision_range", "0.10");
        panel_prop_set("persist.ix.moohan.sysui.freeform.saddle_curve_min_dist", "0.75");
        panel_prop_set("persist.xr.sysui.transform_updater.spatial_continuity_min_distance", "0.75");
        panel_prop_set("persist.spaceflinger.panel.near_fade_alpha.distance", "0.35");
    }
}

static void send_poke_stat(void) {
    int en, md, hv, tm;
    pthread_mutex_lock(&g_poke_mu);
    en = g_poke_en;
    md = g_poke_min_dist_cm;
    hv = g_poke_hover_cm;
    tm = g_poke_touch_mm;
    pthread_mutex_unlock(&g_poke_mu);
    char line[96];
    snprintf(line, sizeof(line), "POKE_STAT %d %d %d %d\n", en, md, hv, tm);
    send_client_line(line);
}

static void load_and_apply_poke_conf(void) {
    int en = 1, md = 32, hv = 9, tm = 8;
    FILE *fp = fopen(POKE_CONF_FILE, "r");
    if (fp) {
        char line[128];
        while (fgets(line, sizeof(line), fp)) {
            if (strncmp(line, "en=", 3) == 0) en = atoi(line + 3) != 0 ? 1 : 0;
            else if (strncmp(line, "min_dist_cm=", 12) == 0) md = atoi(line + 12);
            else if (strncmp(line, "hover_cm=", 9) == 0) hv = atoi(line + 9);
            else if (strncmp(line, "touch_mm=", 9) == 0) tm = atoi(line + 9);
        }
        fclose(fp);
    }
    md = clamp_int_range(md, 25, 75);
    hv = clamp_int_range(hv, 5, 14);
    tm = clamp_int_range(tm, 2, 16);

    pthread_mutex_lock(&g_poke_mu);
    g_poke_en = en;
    g_poke_min_dist_cm = md;
    g_poke_hover_cm = hv;
    g_poke_touch_mm = tm;
    pthread_mutex_unlock(&g_poke_mu);

    apply_poke_props(en, md, hv, tm);
}

// ---------------- Direct Spatial Snapping & 3-Panel Carry-Along Ring (snapping.conf) ----------------

static void save_snapping_conf(int ring_en, int ring_dist_cm, int snap_en, int snap_gap_cm) {
    mkdir(PANEL_CONF_DIR, 0755);
    char tmp_path[128];
    snprintf(tmp_path, sizeof(tmp_path), "%s.tmp", SNAPPING_CONF_FILE);
    FILE *fp = fopen(tmp_path, "w");
    if (!fp) return;
    fprintf(fp, "ring_en=%d\nring_dist_cm=%d\nsnap_en=%d\nsnap_gap_cm=%d\n",
            ring_en, ring_dist_cm, snap_en, snap_gap_cm);
    fclose(fp);
    rename(tmp_path, SNAPPING_CONF_FILE);
}

static void apply_snapping_props(int ring_en, int ring_dist_cm, int snap_en, int snap_gap_cm) {
    char s_rdist[16], s_gap[16];
    snprintf(s_rdist, sizeof(s_rdist), "%d", ring_dist_cm);
    snprintf(s_gap, sizeof(s_gap), "%d", snap_gap_cm);
    panel_prop_set("debug.aurahacks.ring_en", ring_en ? "1" : "0");
    panel_prop_set("debug.aurahacks.ring_dist_cm", s_rdist);
    panel_prop_set("debug.aurahacks.snap_en", snap_en ? "1" : "0");
    panel_prop_set("debug.aurahacks.snap_gap_cm", s_gap);
}

static void send_snap_stat(void) {
    int ren, rdist, sen, gap, t0, t1, t2;
    pthread_mutex_lock(&g_snap_mu);
    ren = g_ring_en;
    rdist = g_ring_dist_cm;
    sen = g_snap_en;
    gap = g_snap_gap_cm;
    t0 = g_ring_tids[0];
    t1 = g_ring_tids[1];
    t2 = g_ring_tids[2];
    pthread_mutex_unlock(&g_snap_mu);
    char line[128];
    snprintf(line, sizeof(line), "SNAP_STAT %d %d %d %d %d,%d,%d\n",
             ren, rdist, sen, gap, t0, t1, t2);
    send_client_line(line);
}

static void sync_ring_tids_from_logcat(void) {
    FILE *fp = popen("logcat -d -s AuraHacksSF:I -t 80 2>/dev/null", "r");
    if (!fp) return;
    int found = 0, lt0 = 0, lt1 = 0, lt2 = 0;
    char line[256];
    while (fgets(line, sizeof(line), fp)) {
        char *p = strstr(line, "ring_state:");
        if (!p) continue;
        int cnt = 0, a = 0, b = 0, c = 0;
        if (sscanf(p, "ring_state: count=%d tids=%d,%d,%d", &cnt, &a, &b, &c) == 4) {
            lt0 = (cnt > 0 && a > 0) ? a : 0;
            lt1 = (cnt > 1 && b > 0) ? b : 0;
            lt2 = (cnt > 2 && c > 0) ? c : 0;
            found = 1;
        }
    }
    pclose(fp);
    if (found) {
        pthread_mutex_lock(&g_snap_mu);
        g_ring_tids[0] = lt0;
        g_ring_tids[1] = lt1;
        g_ring_tids[2] = lt2;
        pthread_mutex_unlock(&g_snap_mu);
    }
}

static void *snap_get_worker(void *arg) {
    (void)arg;
    sync_ring_tids_from_logcat();
    send_snap_stat();
    return NULL;
}

static void load_and_apply_snapping_conf(void) {
    int ring_en = 1, ring_dist_cm = 46, snap_en = 1, snap_gap_cm = 3;
    FILE *fp = fopen(SNAPPING_CONF_FILE, "r");
    if (fp) {
        char line[128];
        while (fgets(line, sizeof(line), fp)) {
            if (strncmp(line, "ring_en=", 8) == 0) ring_en = atoi(line + 8) != 0 ? 1 : 0;
            else if (strncmp(line, "ring_dist_cm=", 13) == 0) ring_dist_cm = atoi(line + 13);
            else if (strncmp(line, "snap_en=", 8) == 0) snap_en = atoi(line + 8) != 0 ? 1 : 0;
            else if (strncmp(line, "snap_gap_cm=", 12) == 0) snap_gap_cm = atoi(line + 12);
        }
        fclose(fp);
    }
    ring_dist_cm = clamp_int_range(ring_dist_cm, 34, 72);
    snap_gap_cm = clamp_int_range(snap_gap_cm, 1, 8);

    pthread_mutex_lock(&g_snap_mu);
    g_ring_en = ring_en;
    g_ring_dist_cm = ring_dist_cm;
    g_snap_en = snap_en;
    g_snap_gap_cm = snap_gap_cm;
    g_ring_tids[0] = g_ring_tids[1] = g_ring_tids[2] = 0;
    pthread_mutex_unlock(&g_snap_mu);

    panel_prop_set("debug.aurahacks.ring_cmd", "");
    apply_snapping_props(ring_en, ring_dist_cm, snap_en, snap_gap_cm);
}

static void handle_ring_cmd(const char *action, int tid) {
    unsigned int seq = 0;
    char prop_val[64] = "";

    pthread_mutex_lock(&g_snap_mu);
    seq = ++g_ring_cmd_seq;
    if (strcmp(action, "SHOW") == 0) {
        snprintf(prop_val, sizeof(prop_val), "%u:SHOW", seq);
    } else if (strcmp(action, "CLEAR") == 0) {
        snprintf(prop_val, sizeof(prop_val), "%u:CLEAR", seq);
        g_ring_tids[0] = g_ring_tids[1] = g_ring_tids[2] = 0;
    } else if (strcmp(action, "RECENTER") == 0) {
        snprintf(prop_val, sizeof(prop_val), "%u:RECENTER", seq);
    } else if (strcmp(action, "ADD") == 0 && tid > 0) {
        snprintf(prop_val, sizeof(prop_val), "%u:ADD:%d", seq, tid);
        int dup = 0;
        for (int i = 0; i < 3; i++) {
            if (g_ring_tids[i] == tid) { dup = 1; break; }
        }
        if (!dup) {
            if (g_ring_tids[0] <= 0) g_ring_tids[0] = tid;
            else if (g_ring_tids[1] <= 0) g_ring_tids[1] = tid;
            else g_ring_tids[2] = tid;
        }
    } else if (strcmp(action, "REM") == 0 && tid > 0) {
        snprintf(prop_val, sizeof(prop_val), "%u:REM:%d", seq, tid);
        int out[3] = {0, 0, 0}, n = 0;
        for (int i = 0; i < 3; i++) {
            if (g_ring_tids[i] > 0 && g_ring_tids[i] != tid) out[n++] = g_ring_tids[i];
        }
        g_ring_tids[0] = out[0]; g_ring_tids[1] = out[1]; g_ring_tids[2] = out[2];
    }
    pthread_mutex_unlock(&g_snap_mu);

    if (prop_val[0] != '\0') {
        panel_prop_set("debug.aurahacks.ring_cmd", prop_val);
        haptic_enqueue(HAP_CLICK, 0.70f);
        fprintf(stderr, "[aura_inputd] RING_CMD %s\n", prop_val);
    }
    send_snap_stat();
}

static int query_home_space_tasks(PanelTaskInfo *tasks, int max_tasks,
                                  const PanelRule *rules, int rule_count) {
    FILE *fp = popen("am stack list 2>/dev/null", "r");
    if (!fp) return 0;
    int count = 0;
    bool cur_is_home_space = false;
    bool first_visible_assigned = false;
    char line[1024];

    while (fgets(line, sizeof(line), fp)) {
        if (strstr(line, "RootTask id=") != NULL) {
            cur_is_home_space = false;
        }
        if (strstr(line, "mComputedXrDesktopMode=home space") != NULL) {
            cur_is_home_space = true;
        }
        char *tp = strstr(line, "taskId=");
        if (tp && count < max_tasks) {
            int tid = 0;
            char pkg[128] = "";
            if (sscanf(tp, "taskId=%d: %127[^/ \t\r\n]", &tid, pkg) == 2 && tid > 0) {
                if (strcmp(pkg, "com.android.systemui") == 0) continue;
                int l = 0, t = 0, r = 0, b = 0;
                char *bp = strstr(tp, "bounds=[");
                if (bp) sscanf(bp, "bounds=[%d,%d][%d,%d]", &l, &t, &r, &b);
                int vis = (strstr(tp, "visible=true") != NULL) ? 1 : 0;
                if (!cur_is_home_space && !vis) continue;

                PanelTaskInfo *ti = &tasks[count++];
                memset(ti, 0, sizeof(*ti));
                ti->task_id = tid;
                ti->visible = vis;
                ti->focused = (vis && !first_visible_assigned) ? 1 : 0;
                if (ti->focused) first_visible_assigned = true;
                ti->left = l;
                ti->top = t;
                ti->w = (r > l) ? (r - l) : 0;
                ti->h = (b > t) ? (b - t) : 0;
                snprintf(ti->pkg, sizeof(ti->pkg), "%s", pkg);
                ti->override_val = find_rule_strength(rules, rule_count, pkg, tid);
            }
        }
    }
    pclose(fp);
    return count;
}

static void sync_and_maybe_send_panel_state(bool send_to_client, bool force_bump) {
    PanelRule rules[MAX_PANEL_RULES];
    int rule_count = load_panel_rules(rules, MAX_PANEL_RULES);
    PanelTaskInfo tasks[MAX_PANEL_TASKS];
    int task_count = query_home_space_tasks(tasks, MAX_PANEL_TASKS, rules, rule_count);
    follow_prune_dead_tasks(tasks, task_count, !send_to_client);

    char ov1[96] = "";
    char ov2[96] = "";
    for (int i = 0; i < task_count; i++) {
        if (tasks[i].override_val < 0) continue;
        char pair[32];
        snprintf(pair, sizeof(pair), "%d:%d", tasks[i].task_id, tasks[i].override_val);
        size_t plen = strlen(pair);
        if (ov1[0] == '\0') {
            snprintf(ov1, sizeof(ov1), "%s", pair);
        } else if (strlen(ov1) + 1 + plen <= 90) {
            strcat(ov1, ",");
            strcat(ov1, pair);
        } else if (ov2[0] == '\0') {
            snprintf(ov2, sizeof(ov2), "%s", pair);
        } else if (strlen(ov2) + 1 + plen <= 90) {
            strcat(ov2, ",");
            strcat(ov2, pair);
        }
    }

    bool changed = (strcmp(ov1, g_last_ov1) != 0) || (strcmp(ov2, g_last_ov2) != 0);
    if (changed || force_bump) {
        snprintf(g_last_ov1, sizeof(g_last_ov1), "%s", ov1);
        snprintf(g_last_ov2, sizeof(g_last_ov2), "%s", ov2);
        panel_prop_set("debug.aurahacks.curve_ov", ov1);
        panel_prop_set("debug.aurahacks.curve_ov2", ov2);
        panel_bump_ver();
    }

    // Track live WiredMirrorGen3 taskId & Display-0 frame for SpaceFlinger USB HID forwarding.
    // InputFlingerProxy::addPointer passes Display-0 coordinates inside task bounds [left..right, top..bottom].
    int wm_tid = 0;
    float wm_ox = 0.0f, wm_oy = 32.0f, wm_w = 1920.0f, wm_h = 1080.0f;
    for (int i = 0; i < task_count; i++) {
        if (tasks[i].visible && strcmp(tasks[i].pkg, "com.google.android.apps.vr.wiredmirror") == 0 &&
            tasks[i].w > 0 && tasks[i].h > 0) {
            wm_tid = tasks[i].task_id;
            wm_ox = (float)tasks[i].left;
            wm_oy = (float)tasks[i].top;
            wm_w = (float)tasks[i].w;
            wm_h = (float)tasks[i].h;
            break;
        }
    }
    pthread_mutex_lock(&g_wm_mu);
    g_wm_task_id = wm_tid;
    bool need_auto_cal = false;
    if (wm_tid > 0) {
        g_wm_ox = wm_ox;
        g_wm_oy = wm_oy;
        g_wm_w = wm_w;
        g_wm_h = wm_h;
        if (g_wm_hid_enabled && g_wm_hid_mode == 0) {
            bool size_changed = (g_wm_cal_w > 10.0f && g_wm_cal_h > 10.0f) &&
                                (fabsf(wm_w - g_wm_cal_w) > 12.0f || fabsf(wm_h - g_wm_cal_h) > 12.0f);
            if (size_changed && g_wm_cal_state == WM_CAL_AUTO_OK) {
                g_wm_cal_state = WM_CAL_IDLE;
            }
            if (g_wm_cal_state == WM_CAL_IDLE) {
                need_auto_cal = true;
            }
        }
    }
    int want_prop_tid = (g_wm_hid_enabled && wm_tid > 0) ? wm_tid : 0;
    pthread_mutex_unlock(&g_wm_mu);
    bool frame_resized = (want_prop_tid > 0) &&
                         (fabsf(wm_w - g_wm_last_log_w) > 10.0f || fabsf(wm_h - g_wm_last_log_h) > 10.0f);
    if (want_prop_tid != g_wm_last_prop_tid || frame_resized) {
        if (want_prop_tid != g_wm_last_prop_tid) {
            g_wm_last_prop_tid = want_prop_tid;
            char tbuf[16];
            snprintf(tbuf, sizeof(tbuf), "%d", want_prop_tid);
            panel_prop_set("debug.aurahacks.wm_task", tbuf);
        }
        g_wm_last_log_w = wm_w;
        g_wm_last_log_h = wm_h;
        fprintf(stderr, "[aura_inputd] WiredMirror HID target task=%d frame=(%.0f,%.0f %.0fx%.0f)\n",
                want_prop_tid, wm_ox, wm_oy, wm_w, wm_h);
    }
    if (need_auto_cal) {
        trigger_wm_hid_calibrate(false);
    }

    if (send_to_client) {
        char ver[32] = "1", str_s[32] = "85", asp_s[32] = "1.50", ss_s[32] = "2.0";
        panel_prop_get("debug.aurahacks.panel_ver", ver, sizeof(ver));
        panel_prop_get("debug.aurahacks.curve_str", str_s, sizeof(str_s));
        panel_prop_get("debug.aurahacks.curve_asp", asp_s, sizeof(asp_s));
        panel_prop_get("debug.aurahacks.panel_ss", ss_s, sizeof(ss_s));
        if (!ver[0]) snprintf(ver, sizeof(ver), "1");
        if (!str_s[0]) snprintf(str_s, sizeof(str_s), "85");
        if (!asp_s[0]) snprintf(asp_s, sizeof(asp_s), "1.50");
        if (!ss_s[0]) snprintf(ss_s, sizeof(ss_s), "2.0");

        char line[320];
        snprintf(line, sizeof(line), "PANEL_BEGIN %s %s %s %s\n", ver, str_s, asp_s, ss_s);
        send_client_line(line);

        for (int i = 0; i < rule_count; i++) {
            snprintf(line, sizeof(line), "PANEL_RULE %s %d\n", rules[i].key, rules[i].strength);
            send_client_line(line);
        }
        for (int i = 0; i < task_count; i++) {
            snprintf(line, sizeof(line), "PANEL_TASK %d %d %d %d %d %d %s\n",
                     tasks[i].task_id, tasks[i].focused, tasks[i].visible,
                     tasks[i].w, tasks[i].h, tasks[i].override_val, tasks[i].pkg);
            send_client_line(line);
        }
        send_client_line("PANEL_END\n");
        follow_sync_prop_and_maybe_send(true, false);
    }
}

static void trigger_panel_worker(bool send_to_client, bool force_bump) {
    pthread_mutex_lock(&g_panel_mu);
    if (send_to_client) g_panel_need_send = true;
    if (force_bump) g_panel_force_bump = true;
    g_panel_need_sync = true;
    pthread_cond_signal(&g_panel_cv);
    pthread_mutex_unlock(&g_panel_mu);
}

static void *panel_worker_main(void *arg) {
    (void)arg;
    restore_panel_global_conf_on_boot();
    sync_and_maybe_send_panel_state(false, false);

    while (g_running) {
        pthread_mutex_lock(&g_panel_mu);
        if (!g_panel_need_sync) {
            struct timespec ts;
            clock_gettime(CLOCK_REALTIME, &ts);
            ts.tv_sec += 3;
            pthread_cond_timedwait(&g_panel_cv, &g_panel_mu, &ts);
        }
        bool do_send = g_panel_need_send;
        bool do_sync = g_panel_need_sync;
        bool do_bump = g_panel_force_bump;
        g_panel_need_send = false;
        g_panel_need_sync = false;
        g_panel_force_bump = false;
        pthread_mutex_unlock(&g_panel_mu);

        if (!g_running) break;

        if (do_send || do_sync) {
            sync_and_maybe_send_panel_state(do_send, do_bump);
        } else {
            // Periodic auto-sync when saved per-window rules, Follow Mode, OR WiredMirror USB HID forwarding is active
            struct stat st;
            bool need_poll = (g_wm_hid_enabled != 0)
                             || follow_has_active_tasks()
                             || (stat(PANEL_OV_FILE, &st) == 0 && st.st_size > 0);
            if (need_poll) {
                sync_and_maybe_send_panel_state(false, false);
            }
        }
    }
    return NULL;
}

// ---------------- Pure-Puck Zero-Host-Software Optical Display Lock ----------------
// Automatically maps USB HID Absolute [0..32767] strictly onto THE display shown inside
// WiredMirrorGen3 (even on multi-monitor Macs/PCs/corporate laptops with zero host software).
// Uses 3-frame video-immune temporal cursor isolation (|F1-F0|>=26 && |F1-F2|>=26 && |F0-F2|<=14)
// + 2D prefix-sum cluster detection + 2-point affine solve + closed-loop verification.

typedef struct {
    int x0, y0, x1, y1;
} WmCalRect;

typedef struct {
    int wm_l, wm_t, wm_w, wm_h;
    WmCalRect vis;
    WmCalRect occ[8];
    int occ_count;
} WmCalMask;

static bool wm_cal_point_allowed(const WmCalMask *m, int x, int y) {
    if (x < m->vis.x0 || x >= m->vis.x1 || y < m->vis.y0 || y >= m->vis.y1) return false;
    for (int i = 0; i < m->occ_count; i++) {
        if (x >= m->occ[i].x0 && x < m->occ[i].x1 && y >= m->occ[i].y0 && y < m->occ[i].y1) {
            return false;
        }
    }
    return true;
}

static bool wm_cal_send_abs(float hx, float hy) {
    if (hx < 0.0f) hx = 0.0f; else if (hx > 1.0f) hx = 1.0f;
    if (hy < 0.0f) hy = 0.0f; else if (hy > 1.0f) hy = 1.0f;
    uint16_t ax = (uint16_t)lroundf(hx * 32767.0f);
    uint16_t ay = (uint16_t)lroundf(hy * 32767.0f);
    uint8_t rep[8] = {
        1, 0,
        (uint8_t)(ax & 0xFFu), (uint8_t)((ax >> 8) & 0xFFu),
        (uint8_t)(ay & 0xFFu), (uint8_t)((ay >> 8) & 0xFFu),
        0, 0
    };
    return write_hidg_report(rep);
}

static bool wm_cal_capture_luma(uint8_t *luma, int cap_w, int cap_h, int *out_w, int *out_h) {
    FILE *fp = popen("screencap -d 4630946706660803329 2>/dev/null", "r");
    if (!fp) return false;
    uint32_t hdr[4] = {0, 0, 0, 0};
    if (fread(hdr, sizeof(uint32_t), 4, fp) != 4) {
        pclose(fp);
        return false;
    }
    int w = (int)hdr[0];
    int h = (int)hdr[1];
    if (w <= 0 || h <= 0 || w > cap_w || h > cap_h) {
        pclose(fp);
        return false;
    }
    uint8_t *row = (uint8_t *)malloc((size_t)w * 4u);
    if (!row) {
        pclose(fp);
        return false;
    }
    bool ok = true;
    for (int y = 0; y < h; y++) {
        if (fread(row, 4u, (size_t)w, fp) != (size_t)w) {
            ok = false;
            break;
        }
        uint8_t *dst = luma + (size_t)y * (size_t)w;
        for (int x = 0; x < w; x++) {
            const uint8_t *px = row + (size_t)x * 4u;
            dst[x] = (uint8_t)((px[0] + (px[1] << 1) + px[2]) >> 2);
        }
    }
    free(row);
    pclose(fp);
    if (!ok) return false;
    *out_w = w;
    *out_h = h;
    return true;
}

static bool wm_cal_detect_cursor_mid_thresh(const uint8_t *f_prev, const uint8_t *f_mid, const uint8_t *f_next,
                                            int w, int h, const WmCalMask *mask,
                                            int min_score, int min_hits,
                                            float *out_px, float *out_py, int *out_score) {
    int gw = w / 2;
    int gh = h / 2;
    int32_t *sat = (int32_t *)calloc((size_t)(gw + 1) * (size_t)(gh + 1), sizeof(int32_t));
    if (!sat) return false;

    int stride = gw + 1;
    for (int gy = 0; gy < gh; gy++) {
        int y0 = gy * 2;
        int32_t row_sum = 0;
        int32_t *cur_row = sat + (size_t)(gy + 1) * (size_t)stride;
        int32_t *prv_row = sat + (size_t)gy * (size_t)stride;
        for (int gx = 0; gx < gw; gx++) {
            int x0 = gx * 2;
            int cnt = 0;
            if (wm_cal_point_allowed(mask, x0, y0)) {
                for (int dy = 0; dy < 2; dy++) {
                    size_t base = (size_t)(y0 + dy) * (size_t)w + (size_t)x0;
                    for (int dx = 0; dx < 2; dx++) {
                        size_t idx = base + (size_t)dx;
                        int a = (int)f_prev[idx];
                        int b = (int)f_mid[idx];
                        int c = (int)f_next[idx];
                        int d1 = b > a ? (b - a) : (a - b);
                        int d2 = b > c ? (b - c) : (c - b);
                        int d02 = a > c ? (a - c) : (c - a);
                        if (d1 >= 26 && d2 >= 26 && d02 <= 14) {
                            cnt++;
                        }
                    }
                }
            }
            row_sum += cnt;
            cur_row[gx + 1] = prv_row[gx + 1] + row_sum;
        }
    }

    // 24x24 cells in 2x-downsampled grid = 48x48 full-res window
    const int box = 24;
    int best_cnt = 0, best_gx = -1, best_gy = -1;
    for (int gy = 0; gy <= gh - box; gy += 2) {
        const int32_t *r0 = sat + (size_t)gy * (size_t)stride;
        const int32_t *r1 = sat + (size_t)(gy + box) * (size_t)stride;
        for (int gx = 0; gx <= gw - box; gx += 2) {
            int sum = r1[gx + box] - r1[gx] - r0[gx + box] + r0[gx];
            if (sum > best_cnt) {
                best_cnt = sum;
                best_gx = gx;
                best_gy = gy;
            }
        }
    }

    // Check second-best peak > 64px away to ensure clean single cursor silhouette (not screen flicker)
    int second_cnt = 0;
    if (best_cnt >= min_score) {
        for (int gy = 0; gy <= gh - box; gy += 4) {
            const int32_t *r0 = sat + (size_t)gy * (size_t)stride;
            const int32_t *r1 = sat + (size_t)(gy + box) * (size_t)stride;
            for (int gx = 0; gx <= gw - box; gx += 4) {
                if (abs(gx - best_gx) <= 32 && abs(gy - best_gy) <= 32) continue;
                int sum = r1[gx + box] - r1[gx] - r0[gx + box] + r0[gx];
                if (sum > second_cnt) second_cnt = sum;
            }
        }
    }
    free(sat);

    if (out_score) *out_score = best_cnt;
    if (best_cnt < min_score || best_cnt < (second_cnt * 2 + 5)) {
        return false;
    }

    // Refine full-resolution bounding box inside winning 56x56 patch
    int rx0 = best_gx * 2 - 4; if (rx0 < 0) rx0 = 0;
    int ry0 = best_gy * 2 - 4; if (ry0 < 0) ry0 = 0;
    int rx1 = best_gx * 2 + box * 2 + 4; if (rx1 > w) rx1 = w;
    int ry1 = best_gy * 2 + box * 2 + 4; if (ry1 > h) ry1 = h;

    int min_x = w, max_x = -1, min_y = h, max_y = -1;
    int hits = 0;
    for (int y = ry0; y < ry1; y++) {
        size_t row_off = (size_t)y * (size_t)w;
        for (int x = rx0; x < rx1; x++) {
            if (!wm_cal_point_allowed(mask, x, y)) continue;
            size_t idx = row_off + (size_t)x;
            int a = (int)f_prev[idx];
            int b = (int)f_mid[idx];
            int c = (int)f_next[idx];
            int d1 = b > a ? (b - a) : (a - b);
            int d2 = b > c ? (b - c) : (c - b);
            int d02 = a > c ? (a - c) : (c - a);
            if (d1 >= 26 && d2 >= 26 && d02 <= 14) {
                if (x < min_x) min_x = x;
                if (x > max_x) max_x = x;
                if (y < min_y) min_y = y;
                if (y > max_y) max_y = y;
                hits++;
            }
        }
    }
    if (hits < min_hits || (max_x - min_x) > 56 || (max_y - min_y) > 56) {
        return false;
    }
    // Arrow hotspot sits at top-left tip (+2px inside antialiased outline)
    *out_px = (float)min_x + 2.0f;
    *out_py = (float)min_y + 2.0f;
    return true;
}

static bool wm_cal_detect_cursor_mid(const uint8_t *f_prev, const uint8_t *f_mid, const uint8_t *f_next,
                                     int w, int h, const WmCalMask *mask,
                                     float *out_px, float *out_py, int *out_score) {
    return wm_cal_detect_cursor_mid_thresh(f_prev, f_mid, f_next, w, h, mask, 16, 14,
                                           out_px, out_py, out_score);
}

static bool wm_cal_build_mask(WmCalMask *m) {
    memset(m, 0, sizeof(*m));
    PanelTaskInfo tasks[MAX_PANEL_TASKS];
    int n = query_home_space_tasks(tasks, MAX_PANEL_TASKS, NULL, 0);
    int wm_idx = -1;
    for (int i = 0; i < n; i++) {
        if (tasks[i].visible && strcmp(tasks[i].pkg, "com.google.android.apps.vr.wiredmirror") == 0 &&
            tasks[i].w > 100 && tasks[i].h > 100) {
            wm_idx = i;
            break;
        }
    }
    if (wm_idx < 0) return false;

    m->wm_l = tasks[wm_idx].left;
    m->wm_t = tasks[wm_idx].top;
    m->wm_w = tasks[wm_idx].w;
    m->wm_h = tasks[wm_idx].h;

    int vx0 = m->wm_l + 8; if (vx0 < 8) vx0 = 8;
    int vy0 = m->wm_t + 8; if (vy0 < 40) vy0 = 40;
    int vx1 = m->wm_l + m->wm_w - 8; if (vx1 > 1912) vx1 = 1912;
    int vy1 = m->wm_t + m->wm_h - 8; if (vy1 > 1192) vy1 = 1192;
    if (vx1 - vx0 < 200 || vy1 - vy0 < 150) return false;
    m->vis = (WmCalRect){ vx0, vy0, vx1, vy1 };

    // Exclude any higher-Z visible windows covering WiredMirror on Display 1
    for (int i = 0; i < wm_idx && m->occ_count < 8; i++) {
        if (!tasks[i].visible || tasks[i].w <= 0 || tasks[i].h <= 0) continue;
        m->occ[m->occ_count++] = (WmCalRect){
            tasks[i].left - 10, tasks[i].top - 10,
            tasks[i].left + tasks[i].w + 10, tasks[i].top + tasks[i].h + 10
        };
    }

    // Verify enough unobstructed pixels remain
    int free_samples = 0;
    for (int y = vy0; y < vy1; y += 16) {
        for (int x = vx0; x < vx1; x += 16) {
            if (wm_cal_point_allowed(m, x, y)) free_samples++;
        }
    }
    return (free_samples >= 120); // >= ~30,000 unobstructed px
}

static bool run_wm_hid_auto_calibrate(void) {
    pthread_mutex_lock(&g_wm_mu);
    int en = g_wm_hid_enabled;
    int mode = g_wm_hid_mode;
    pthread_mutex_unlock(&g_wm_mu);
    if (!en || mode != 0) return false;
    if (access("/dev/hidg0", F_OK) != 0) return false;

    WmCalMask mask;
    if (!wm_cal_build_mask(&mask)) {
        fprintf(stderr, "[aura_inputd] WM_CAL skipped: WiredMirror not visible/unobstructed on Display 1\n");
        pthread_mutex_lock(&g_wm_mu);
        g_wm_cal_state = WM_CAL_NEED_RETRY;
        pthread_mutex_unlock(&g_wm_mu);
        send_wm_hid_status();
        return false;
    }

    pthread_mutex_lock(&g_wm_mu);
    g_wm_cal_state = WM_CAL_RUNNING;
    pthread_mutex_unlock(&g_wm_mu);
    send_wm_hid_status();

    const int CAP_W = 1920, CAP_H = 1200;
    size_t fbytes = (size_t)CAP_W * (size_t)CAP_H;
    uint8_t *frames[3] = {
        (uint8_t *)malloc(fbytes),
        (uint8_t *)malloc(fbytes),
        (uint8_t *)malloc(fbytes),
    };
    if (!frames[0] || !frames[1] || !frames[2]) {
        free(frames[0]); free(frames[1]); free(frames[2]);
        return false;
    }

    g_wm_cal_busy = 1;
    bool calibrated = false;
    int fw = 0, fh = 0;

    // Smart ordered probe grid covering single-screen, MacBook-left/right, 3-monitor, stacked,
    // and right-strip unobstructed areas even while AuraHacks is open on the left.
    static const float kScanPts[][2] = {
        {0.48f, 0.28f},
        {0.70f, 0.28f},
        {0.22f, 0.28f},
        {0.58f, 0.50f},
        {0.82f, 0.45f},
        {0.25f, 0.52f},
        {0.35f, 0.16f},
        {0.66f, 0.72f},
        {0.14f, 0.22f},
    };
    const int n_scan = (int)(sizeof(kScanPts) / sizeof(kScanPts[0]));
    const float park_x = 0.002f, park_y = 0.002f;

    float hx_a = 0.0f, hy_a = 0.0f, px_a = 0.0f, py_a = 0.0f;
    bool found_a = false;

    // Frame 0: parked at top-left corner
    if (wm_cal_send_abs(park_x, park_y)) {
        usleep(55000);
        if (wm_cal_capture_luma(frames[0], CAP_W, CAP_H, &fw, &fh)) {
            int cur_idx = 1;
            int prev_idx = 0;
            bool have_mid = false;
            float mid_hx = 0.0f, mid_hy = 0.0f;
            int mid_idx = 0;

            for (int i = 0; i <= n_scan && g_running; i++) {
                float tx = (i < n_scan) ? kScanPts[i][0] : park_x;
                float ty = (i < n_scan) ? kScanPts[i][1] : park_y;
                if (!wm_cal_send_abs(tx, ty)) break;
                usleep(55000);
                if (!wm_cal_capture_luma(frames[cur_idx], CAP_W, CAP_H, &fw, &fh)) break;

                if (have_mid) {
                    int sc = 0;
                    float dx = 0.0f, dy = 0.0f;
                    if (wm_cal_detect_cursor_mid(frames[prev_idx], frames[mid_idx], frames[cur_idx],
                                                 fw, fh, &mask, &dx, &dy, &sc)) {
                        hx_a = mid_hx; hy_a = mid_hy;
                        px_a = dx; py_a = dy;
                        found_a = true;
                        fprintf(stderr, "[aura_inputd] WM_CAL hit A: hid=(%.3f,%.3f) -> px=(%.1f,%.1f) score=%d\n",
                                hx_a, hy_a, px_a, py_a, sc);
                        break;
                    }
                    prev_idx = mid_idx;
                }
                mid_idx = cur_idx;
                mid_hx = tx;
                mid_hy = ty;
                have_mid = true;
                cur_idx = (cur_idx + 1) % 3;
                if (cur_idx == prev_idx) cur_idx = (cur_idx + 1) % 3;
            }
        }
    }

    if (found_a && g_running) {
        // Try up to 6 distinct Point B offsets toward unobstructed visible area using a fast
        // sliding 3-frame ring buffer so a single I-beam/dark region never stalls calibration!
        float vis_cx = 0.5f * (float)(mask.vis.x0 + mask.vis.x1);
        float vis_cy = 0.5f * (float)(mask.vis.y0 + mask.vis.y1);
        float sx_dir = (px_a < vis_cx) ? 1.0f : -1.0f;
        float sy_dir = (py_a < vis_cy) ? 1.0f : -1.0f;
        static const float kBRel[][2] = {
            { 0.14f,  0.12f},
            { 0.20f, -0.10f},
            { 0.28f,  0.08f},
            {-0.12f,  0.14f},
            { 0.12f, -0.16f},
            { 0.24f,  0.18f},
        };
        float cand_b[6][2];
        int n_cand_b = 0;
        for (int k = 0; k < 6; k++) {
            float bx = hx_a + sx_dir * kBRel[k][0];
            float by = hy_a + sy_dir * kBRel[k][1];
            if (bx < 0.04f || bx > 0.96f) bx = hx_a - sx_dir * kBRel[k][0];
            if (by < 0.04f || by > 0.96f) by = hy_a - sy_dir * kBRel[k][1];
            if (bx < 0.04f || bx > 0.96f || by < 0.04f || by > 0.96f) continue;
            if (fabsf(bx - hx_a) < 0.06f || fabsf(by - hy_a) < 0.06f) continue;
            cand_b[n_cand_b][0] = bx;
            cand_b[n_cand_b][1] = by;
            n_cand_b++;
        }

        bool found_b = false;
        float hx_b = 0.0f, hy_b = 0.0f;
        float px_b = 0.0f, py_b = 0.0f;
        if (n_cand_b > 0 && wm_cal_send_abs(park_x, park_y)) {
            usleep(55000);
            if (wm_cal_capture_luma(frames[0], CAP_W, CAP_H, &fw, &fh)) {
                int cur_idx = 1;
                int prev_idx = 0;
                int mid_idx = 0;
                bool have_mid = false;
                float mid_hx = 0.0f, mid_hy = 0.0f;

                for (int i = 0; i <= n_cand_b && g_running; i++) {
                    float tx = (i < n_cand_b) ? cand_b[i][0] : park_x;
                    float ty = (i < n_cand_b) ? cand_b[i][1] : park_y;
                    if (!wm_cal_send_abs(tx, ty)) break;
                    usleep(55000);
                    if (!wm_cal_capture_luma(frames[cur_idx], CAP_W, CAP_H, &fw, &fh)) break;

                    if (have_mid) {
                        int sc_b = 0;
                        float dx = 0.0f, dy = 0.0f;
                        if (wm_cal_detect_cursor_mid_thresh(frames[prev_idx], frames[mid_idx], frames[cur_idx],
                                                            fw, fh, &mask, 10, 8, &dx, &dy, &sc_b)) {
                            float du_chk = (dx - px_a) / (float)mask.wm_w;
                            float dv_chk = (dy - py_a) / (float)mask.wm_h;
                            if (fabsf(du_chk) >= 0.03f && fabsf(dv_chk) >= 0.03f) {
                                hx_b = mid_hx; hy_b = mid_hy;
                                px_b = dx; py_b = dy;
                                found_b = true;
                                fprintf(stderr, "[aura_inputd] WM_CAL hit B: hid=(%.3f,%.3f) -> px=(%.1f,%.1f) score=%d\n",
                                        hx_b, hy_b, px_b, py_b, sc_b);
                                break;
                            }
                        }
                        prev_idx = mid_idx;
                    }
                    mid_idx = cur_idx;
                    mid_hx = tx;
                    mid_hy = ty;
                    have_mid = true;
                    cur_idx = (cur_idx + 1) % 3;
                    if (cur_idx == prev_idx) cur_idx = (cur_idx + 1) % 3;
                }
            }
        }

        if (found_b) {
            float u_a = (px_a - (float)mask.wm_l) / (float)mask.wm_w;
            float v_a = (py_a - (float)mask.wm_t) / (float)mask.wm_h;
            float u_b = (px_b - (float)mask.wm_l) / (float)mask.wm_w;
            float v_b = (py_b - (float)mask.wm_t) / (float)mask.wm_h;
            float du = u_b - u_a;
            float dv = v_b - v_a;
            if (fabsf(du) >= 0.03f && fabsf(dv) >= 0.03f) {
                float sx = (hx_b - hx_a) / du;
                float sy = (hy_b - hy_a) / dv;
                float rx0 = hx_a - u_a * sx;
                float rx1 = rx0 + sx;
                float ry0 = hy_a - v_a * sy;
                float ry1 = ry0 + sy;

                if (sx >= 0.12f && sx <= 1.35f && sy >= 0.12f && sy <= 1.35f &&
                    rx0 >= -0.12f && rx1 <= 1.12f && ry0 >= -0.12f && ry1 <= 1.12f) {
                    if (rx0 < 0.0f) rx0 = 0.0f;
                    if (ry0 < 0.0f) ry0 = 0.0f;
                    if (rx1 > 1.0f) rx1 = 1.0f;
                    if (ry1 > 1.0f) ry1 = 1.0f;

                    // 1-shot closed-loop verification & residual refinement at midpoint
                    float u_v = 0.5f * (u_a + u_b);
                    float v_v = 0.5f * (v_a + v_b);
                    float hx_v = rx0 + u_v * (rx1 - rx0);
                    float hy_v = ry0 + v_v * (ry1 - ry0);
                    if (wm_cal_send_abs(park_x, park_y)) {
                        usleep(55000);
                        if (wm_cal_capture_luma(frames[2], CAP_W, CAP_H, &fw, &fh) &&
                            wm_cal_send_abs(hx_v, hy_v)) {
                            usleep(55000);
                            if (wm_cal_capture_luma(frames[1], CAP_W, CAP_H, &fw, &fh) &&
                                wm_cal_send_abs(park_x, park_y)) {
                                usleep(55000);
                                if (wm_cal_capture_luma(frames[0], CAP_W, CAP_H, &fw, &fh)) {
                                    float px_v = 0.0f, py_v = 0.0f;
                                    if (wm_cal_detect_cursor_mid_thresh(frames[2], frames[1], frames[0],
                                                                        fw, fh, &mask, 10, 8, &px_v, &py_v, NULL)) {
                                        float u_got = (px_v - (float)mask.wm_l) / (float)mask.wm_w;
                                        float v_got = (py_v - (float)mask.wm_t) / (float)mask.wm_h;
                                        float err_u = u_v - u_got;
                                        float err_v = v_v - v_got;
                                        if (fabsf(err_u) < 0.05f && fabsf(err_v) < 0.05f) {
                                            float shift_x = err_u * (rx1 - rx0);
                                            float shift_y = err_v * (ry1 - ry0);
                                            rx0 += shift_x; rx1 += shift_x;
                                            ry0 += shift_y; ry1 += shift_y;
                                            if (rx0 < 0.0f) rx0 = 0.0f;
                                            if (ry0 < 0.0f) ry0 = 0.0f;
                                            if (rx1 > 1.0f) rx1 = 1.0f;
                                            if (ry1 > 1.0f) ry1 = 1.0f;
                                            calibrated = true;
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (!calibrated && rx1 > rx0 + 0.08f && ry1 > ry0 + 0.08f) {
                        // Accept direct 2-point solve if verification probe was transiently covered
                        calibrated = true;
                    }
                    if (calibrated) {
                        // Park cursor cleanly at center of locked screen
                        wm_cal_send_abs(0.5f * (rx0 + rx1), 0.5f * (ry0 + ry1));
                        pthread_mutex_lock(&g_wm_mu);
                        g_wm_rx0 = rx0; g_wm_ry0 = ry0; g_wm_rx1 = rx1; g_wm_ry1 = ry1;
                        g_wm_cal_w = (float)mask.wm_w;
                        g_wm_cal_h = (float)mask.wm_h;
                        g_wm_cal_state = WM_CAL_AUTO_OK;
                        pthread_mutex_unlock(&g_wm_mu);
                        save_wm_hid_conf();
                        fprintf(stderr, "[aura_inputd] WM_CAL LOCKED DISPLAY -> [%.4f, %.4f]..[%.4f, %.4f] (wm=%dx%d)\n",
                                rx0, ry0, rx1, ry1, mask.wm_w, mask.wm_h);
                        send_client_line("K BANNER ✓ 投屏光标已自动锁定当前屏幕\n");
                    }
                }
            }
        }
    }

    if (!calibrated) {
        fprintf(stderr, "[aura_inputd] WM_CAL did not lock yet (found_a=%d)\n", found_a ? 1 : 0);
        pthread_mutex_lock(&g_wm_mu);
        if (g_wm_cal_state == WM_CAL_RUNNING) {
            g_wm_cal_state = WM_CAL_NEED_RETRY;
        }
        pthread_mutex_unlock(&g_wm_mu);
    }

    g_wm_cal_busy = 0;
    g_wm_last_cal_try_ms = now_ms();
    free(frames[0]); free(frames[1]); free(frames[2]);
    send_wm_hid_status();
    return calibrated;
}

static void trigger_wm_hid_calibrate(bool force) {
    pthread_mutex_lock(&g_wm_cal_mu);
    g_wm_cal_req = true;
    if (force) g_wm_cal_force = true;
    pthread_cond_signal(&g_wm_cal_cv);
    pthread_mutex_unlock(&g_wm_cal_mu);
}

static void *wm_cal_worker_main(void *arg) {
    (void)arg;
    while (g_running) {
        pthread_mutex_lock(&g_wm_cal_mu);
        while (g_running && !g_wm_cal_req) {
            pthread_cond_wait(&g_wm_cal_cv, &g_wm_cal_mu);
        }
        bool force = g_wm_cal_force;
        g_wm_cal_req = false;
        g_wm_cal_force = false;
        pthread_mutex_unlock(&g_wm_cal_mu);
        if (!g_running) break;

        if (!force) {
            // Brief settle for USB HID gadget enumeration / display mode switch
            usleep(600000);
        }
        run_wm_hid_auto_calibrate();
    }
    return NULL;
}

// ---------------- Native 5-Level Bidirectional Electrochromic Dimming ----------------
// XREAL Aura hardware exposes 5 electrochromic levels (0..4 => 10%/30%/50%/70%/90% dimming).
// Calling SystemUI's PassthroughBroadcastReceiver drives CPM's smooth hardware ramp AND keeps
// the native Android XR Quick Settings dimmer slider 100% synchronized in both directions.
static pthread_mutex_t g_dim_mu = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t  g_dim_cv = PTHREAD_COND_INITIALIZER;
static int  g_dim_step_queue = 0;   // queued bidirectional steps (+N darker, -N clearer)
static int  g_dim_target_set = -1;  // -1 = none, 0..4 = direct absolute target
static bool g_dim_query_req  = false;

static int query_cpm_dimming_index(void) {
    FILE *fp = popen("dumpsys cpm 2>/dev/null | grep -m1 'Global Dimming Level'", "r");
    if (!fp) return -1;
    char buf[192] = {0};
    int idx = -1;
    if (fgets(buf, sizeof(buf), fp)) {
        char *colon = strchr(buf, ':');
        if (colon) {
            float lvl = strtof(colon + 1, NULL);
            // Map continuous CPM Global Dimming Level (0.0/0.1, 0.3, 0.5, 0.7, 0.9) -> nearest 0..4
            static const float kLevels[5] = { 0.10f, 0.30f, 0.50f, 0.70f, 0.90f };
            float best_d = 99.0f;
            int best_i = 0;
            for (int i = 0; i < 5; i++) {
                float d = fabsf(lvl - kLevels[i]);
                if (d < best_d) {
                    best_d = d;
                    best_i = i;
                }
            }
            idx = best_i;
        }
    }
    pclose(fp);
    return idx;
}

static void enqueue_dim_step(int delta) {
    if (delta == 0) return;
    pthread_mutex_lock(&g_dim_mu);
    g_dim_target_set = -1;
    g_dim_step_queue += delta;
    if (g_dim_step_queue > 4) g_dim_step_queue = 4;
    if (g_dim_step_queue < -4) g_dim_step_queue = -4;
    pthread_cond_signal(&g_dim_cv);
    pthread_mutex_unlock(&g_dim_mu);
}

static void enqueue_dim_set(int idx) {
    if (idx < 0) idx = 0;
    if (idx > 4) idx = 4;
    pthread_mutex_lock(&g_dim_mu);
    g_dim_step_queue = 0;
    g_dim_target_set = idx;
    pthread_cond_signal(&g_dim_cv);
    pthread_mutex_unlock(&g_dim_mu);
}

static void enqueue_dim_query(void) {
    pthread_mutex_lock(&g_dim_mu);
    g_dim_query_req = true;
    pthread_cond_signal(&g_dim_cv);
    pthread_mutex_unlock(&g_dim_mu);
}

static void *dim_worker_main(void *arg) {
    (void)arg;
    static const float kOpacity[5] = { 1.0f, 0.7f, 0.5f, 0.3f, 0.1f };
    bool need_settle_sync = false;

    while (g_running) {
        pthread_mutex_lock(&g_dim_mu);
        if (g_dim_step_queue == 0 && g_dim_target_set < 0 && !g_dim_query_req) {
            if (need_settle_sync) {
                struct timespec ts;
                clock_gettime(CLOCK_REALTIME, &ts);
                ts.tv_nsec += 450000000L;
                if (ts.tv_nsec >= 1000000000L) {
                    ts.tv_sec += 1;
                    ts.tv_nsec -= 1000000000L;
                }
                pthread_cond_timedwait(&g_dim_cv, &g_dim_mu, &ts);
            } else {
                pthread_cond_wait(&g_dim_cv, &g_dim_mu);
            }
        }
        int step = 0;
        int set_idx = -1;
        bool do_query = false;
        if (g_dim_target_set >= 0) {
            set_idx = g_dim_target_set;
            g_dim_target_set = -1;
            g_dim_step_queue = 0;
            g_dim_query_req = false;
        } else if (g_dim_step_queue != 0) {
            step = (g_dim_step_queue > 0) ? 1 : -1;
            g_dim_step_queue -= step;
            g_dim_query_req = false;
        } else if (g_dim_query_req) {
            do_query = true;
            g_dim_query_req = false;
        } else if (need_settle_sync) {
            do_query = true;
            need_settle_sync = false;
        }
        pthread_mutex_unlock(&g_dim_mu);

        if (!g_running) break;

        if (set_idx >= 0) {
            char cmd[256];
            snprintf(cmd, sizeof(cmd),
                     "am broadcast -a com.android.systemui.xr.SET_PASSTHROUGH_DIMMING_ALPHA "
                     "--ef com.android.systemui.xr.PASSTHROUGH_OPACITY %.1f >/dev/null 2>&1",
                     kOpacity[set_idx]);
            system(cmd);
            need_settle_sync = true;
        } else if (step != 0) {
            const char *act = (step > 0)
                ? "com.android.systemui.xr.INCREASE_PASSTHROUGH_DIMMING"
                : "com.android.systemui.xr.DECREASE_PASSTHROUGH_DIMMING";
            char cmd[256];
            snprintf(cmd, sizeof(cmd),
                     "am broadcast -a %s "
                     "--ez com.android.systemui.xr.SHOULD_CYCLE_PASSTHROUGH_DIMMING false >/dev/null 2>&1",
                     act);
            system(cmd);
            need_settle_sync = true;
        } else if (do_query) {
            int idx = query_cpm_dimming_index();
            if (idx >= 0) {
                char out[64];
                snprintf(out, sizeof(out), "DIM_STATE %d 5\n", idx);
                send_client_line(out);
            }
        }
    }
    return NULL;
}

static bool is_hovering_wired_mirror(int64_t now) {
    pthread_mutex_lock(&g_wm_mu);
    bool inside = (g_wm_hid_enabled != 0 && g_wm_task_id > 0 && (now - g_wm_last_pkt_ms) < 250);
    pthread_mutex_unlock(&g_wm_mu);
    return inside;
}

static void send_laser_pose_udp(float yaw_rad, float pitch_rad, bool active, bool wake_mouse) {
    if (g_laser_udp_fd < 0) return;
    LaserPosePkt pkt;
    pkt.magic = 0x4C415352u;
    pkt.yaw_rad = yaw_rad;
    pkt.pitch_rad = pitch_rad;
    pkt.sens = g_cfg.laser_sens;
    uint32_t fl = 0;
    if (active && g_cfg.laser_mode && g_cfg.air_mouse_enabled && !g_walk_sleeping) fl |= 1u;
    if (g_cfg.right_handed) fl |= 2u;
    if (g_cfg.laser_beam) fl |= 4u;
    if (g_left_btn_held) fl |= 8u;
    if (g_tp_state == TP_FORCE_HELD || g_tp_state == TP_FORCE_ZOOM) fl |= 16u;
    if (g_touch_swipe_active && (fl & 1u)) fl |= 32u;
    pkt.flags = fl;
    pkt.swipe_dx = g_left_btn_held ? 0.0f : g_touch_swipe_dx;
    pkt.swipe_dy = g_left_btn_held ? g_drag_depth_m : g_touch_swipe_dy;
    struct sockaddr_in dst;
    memset(&dst, 0, sizeof(dst));
    dst.sin_family = AF_INET;
    dst.sin_port = htons(LASER_UDP_PORT);
    dst.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    ssize_t r = sendto(g_laser_udp_fd, &pkt, sizeof(pkt), MSG_DONTWAIT,
                       (struct sockaddr *)&dst, sizeof(dst));
    (void)r;
    static bool s_have_prev_laser = false;
    static bool s_was_active_wake = false;
    static float s_prev_laser_yaw = 0.0f, s_prev_laser_pitch = 0.0f;
    static int64_t s_last_wake_ms = 0;
    if (!active) {
        s_was_active_wake = false;
    }
    bool laser_moved = (!s_have_prev_laser) ||
                       (fabsf(yaw_rad - s_prev_laser_yaw) > 0.012f) ||
                       (fabsf(pitch_rad - s_prev_laser_pitch) > 0.012f);
    if (laser_moved) {
        s_have_prev_laser = true;
        s_prev_laser_yaw = yaw_rad;
        s_prev_laser_pitch = pitch_rad;
    }
    if (wake_mouse && active && g_cfg.laser_mode) {
        int64_t t_now = now_ms();
        bool rising = !s_was_active_wake;
        // Emit 1 wake pulse on pickup (inactive->active) and at most once per 2000ms
        // while wrist actively moves (>0.7 deg). AXRIF mouse timeout is 5-8s, so this
        // keeps MOUSE mode alive without 60Hz +-1 uinput spam that fights hand tracking!
        if (rising || (laser_moved && (t_now - s_last_wake_ms) >= 2000)) {
            s_was_active_wake = true;
            s_last_wake_ms = t_now;
            g_laser_wake_sign = -g_laser_wake_sign;
            uinput_emit(g_umouse_fd, EV_REL, REL_X, g_laser_wake_sign);
            uinput_sync(g_umouse_fd);
            g_last_mouse_ev_ms = t_now;
        }
    }
}

// ---------------- OTA Guardian & Self-Update Worker Engine ----------------

#define OTA_PATCHER_BIN   "/data/adb/aurahacks/aurahacks-patcher"
#define OTA_KSUD_BIN      "/data/adb/ksud"
#define DPIN_EDID_BIN     "/data/adb/ksu/bin/dpin-edid"
#define DPIN_STREAM_INFO  "/sys/devices/platform/soc/soc:lt7911uxc/lt7911_stream_info"
#define DPIN_DISABLE_FLAG "/data/adb/aurahacks/disable_dpin"
#define DPIN_FLASHED_FLAG "/data/adb/aurahacks/dpin_edid_flashed"
#define UPD_PREFIX_TMP    "/data/local/tmp/aurahacks_upd_"
#define UPD_PREFIX_CACHE  "/data/user/0/com.xreal.aurahacks/cache/"
#define UPD_STAGE_APK     "/data/local/tmp/aurahacks_upd_stage.apk"

static pthread_mutex_t g_ota_mu = PTHREAD_MUTEX_INITIALIZER;
static bool g_ota_status_busy = false;
static bool g_ota_prepare_busy = false;
static bool g_self_update_busy = false;
static bool g_dpin_status_busy = false;
static bool g_dpin_switch_busy = false;

static bool spawn_detached_worker(void *(*fn)(void *), void *arg) {
    pthread_attr_t attr;
    if (pthread_attr_init(&attr) != 0) return false;
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    pthread_t tid;
    int rc = pthread_create(&tid, &attr, fn, arg);
    pthread_attr_destroy(&attr);
    return rc == 0;
}

static void ota_sanitize_single_line(char *s) {
    if (!s) return;
    for (char *p = s; *p; p++) {
        if (*p == '\r' || *p == '\n' || *p == '\t') *p = ' ';
    }
    size_t len = strlen(s);
    while (len > 0 && s[len - 1] == ' ') {
        s[--len] = '\0';
    }
    size_t lead = 0;
    while (s[lead] == ' ') lead++;
    if (lead > 0) {
        memmove(s, s + lead, len - lead + 1);
    }
}

static void ota_json_escape(const char *in, char *out, size_t out_cap) {
    if (!out || out_cap == 0) return;
    size_t o = 0;
    if (!in) {
        out[0] = '\0';
        return;
    }
    for (const unsigned char *p = (const unsigned char *)in; *p && o + 2 < out_cap; p++) {
        unsigned char c = *p;
        if (c == '"' || c == '\\') {
            if (o + 3 >= out_cap) break;
            out[o++] = '\\';
            out[o++] = (char)c;
        } else if (c < 0x20) {
            out[o++] = ' ';
        } else {
            out[o++] = (char)c;
        }
    }
    out[o] = '\0';
}

static int run_execv_capture(char *const argv[], char *out, size_t out_cap,
                             bool merge_stderr, int *exit_code) {
    if (out && out_cap > 0) out[0] = '\0';
    if (exit_code) *exit_code = -1;

    int pfd[2];
    if (pipe(pfd) != 0) return -1;
    fcntl(pfd[0], F_SETFD, FD_CLOEXEC);
    fcntl(pfd[1], F_SETFD, FD_CLOEXEC);

    pid_t pid = fork();
    if (pid < 0) {
        close(pfd[0]);
        close(pfd[1]);
        return -1;
    }
    if (pid == 0) {
        close(pfd[0]);
        int dn = open("/dev/null", O_RDWR);
        if (dn >= 0) {
            dup2(dn, STDIN_FILENO);
            if (!merge_stderr) dup2(dn, STDERR_FILENO);
            if (dn > 2) close(dn);
        }
        dup2(pfd[1], STDOUT_FILENO);
        if (merge_stderr) dup2(pfd[1], STDERR_FILENO);
        close(pfd[1]);
        execv(argv[0], argv);
        _exit(127);
    }

    close(pfd[1]);
    size_t used = 0;
    char discard[256];
    for (;;) {
        ssize_t r;
        if (out && out_cap > 1 && used < out_cap - 1) {
            r = read(pfd[0], out + used, (out_cap - 1) - used);
            if (r > 0) used += (size_t)r;
        } else {
            r = read(pfd[0], discard, sizeof(discard));
        }
        if (r == 0) break;
        if (r < 0) {
            if (errno == EINTR) continue;
            break;
        }
    }
    close(pfd[0]);
    if (out && out_cap > 0) out[used] = '\0';

    int st = 0;
    while (waitpid(pid, &st, 0) < 0) {
        if (errno != EINTR) break;
    }
    if (exit_code) {
        if (WIFEXITED(st)) *exit_code = WEXITSTATUS(st);
        else if (WIFSIGNALED(st)) *exit_code = 128 + WTERMSIG(st);
        else *exit_code = 1;
    }
    return 0;
}

static void run_ota_status_sync_and_send(void) {
    if (access(OTA_PATCHER_BIN, X_OK) != 0) {
        char slot[32] = "", build[128] = "", fp[192] = "";
        char slot_e[64], build_e[256], fp_e[384];
        panel_prop_get("ro.boot.slot_suffix", slot, sizeof(slot));
        panel_prop_get("ro.build.display.id", build, sizeof(build));
        panel_prop_get("ro.build.fingerprint", fp, sizeof(fp));
        ota_json_escape(slot, slot_e, sizeof(slot_e));
        ota_json_escape(build, build_e, sizeof(build_e));
        ota_json_escape(fp, fp_e, sizeof(fp_e));
        bool has_ksu = (access(OTA_KSUD_BIN, X_OK) == 0);
        bool has_hid = (access("/dev/hidg0", F_OK) == 0 ||
                        access("/config/usb_gadget/g1", F_OK) == 0);
        char line[1024];
        snprintf(line, sizeof(line),
                 "OTA_JSON {\"patcher_installed\":false,\"active_slot\":\"%s\","
                 "\"current_build\":\"%s\",\"current_fp\":\"%s\","
                 "\"active_has_ksu\":%s,\"active_has_hid\":%s}\n",
                 slot_e, build_e, fp_e,
                 has_ksu ? "true" : "false", has_hid ? "true" : "false");
        send_client_line_reliable(line);
        return;
    }

    char *argv[] = { (char *)OTA_PATCHER_BIN, (char *)"ota-status", NULL };
    char json[8192];
    int ec = -1;
    int r = run_execv_capture(argv, json, sizeof(json), false, &ec);
    ota_sanitize_single_line(json);

    char line[8320];
    if (r == 0 && json[0] == '{') {
        snprintf(line, sizeof(line), "OTA_JSON %s\n", json);
    } else {
        snprintf(line, sizeof(line),
                 "OTA_JSON {\"patcher_installed\":true,\"error\":\"ota-status exit=%d\"}\n", ec);
    }
    send_client_line_reliable(line);
}

static void *ota_status_worker(void *arg) {
    (void)arg;
    run_ota_status_sync_and_send();
    pthread_mutex_lock(&g_ota_mu);
    g_ota_status_busy = false;
    pthread_mutex_unlock(&g_ota_mu);
    return NULL;
}

static void *ota_prepare_worker(void *arg) {
    (void)arg;
    if (access(OTA_PATCHER_BIN, X_OK) != 0) {
        send_client_line_reliable(
            "OTA_PREP_RES 0 {\"ok\":false,\"reason\":\"aurahacks-patcher not installed\"}\n");
        pthread_mutex_lock(&g_ota_mu);
        g_ota_prepare_busy = false;
        pthread_mutex_unlock(&g_ota_mu);
        return NULL;
    }

    char *argv[] = { (char *)OTA_PATCHER_BIN, (char *)"ota-prepare", NULL };
    char json[4096];
    int ec = -1;
    int r = run_execv_capture(argv, json, sizeof(json), false, &ec);
    ota_sanitize_single_line(json);
    int ok = (r == 0 && ec == 0) ? 1 : 0;

    char line[4256];
    if (json[0] == '{') {
        snprintf(line, sizeof(line), "OTA_PREP_RES %d %s\n", ok, json);
    } else {
        char esc[512];
        ota_json_escape(json[0] ? json : "ota-prepare returned invalid output", esc, sizeof(esc));
        snprintf(line, sizeof(line),
                 "OTA_PREP_RES 0 {\"ok\":false,\"reason\":\"%s\"}\n", esc);
    }
    fprintf(stderr, "[aura_inputd] OTA_PREPARE done ok=%d ec=%d\n", ok, ec);
    send_client_line_reliable(line);

    // Refresh full OTA status right away so UI unlocks Reboot button when prepared=true
    run_ota_status_sync_and_send();

    pthread_mutex_lock(&g_ota_mu);
    g_ota_prepare_busy = false;
    pthread_mutex_unlock(&g_ota_mu);
    return NULL;
}

static void *ota_reboot_worker(void *arg) {
    (void)arg;
    fprintf(stderr, "[aura_inputd] OTA_REBOOT executing svc power reboot\n");
    usleep(120000);
    char *argv1[] = { (char *)"/system/bin/svc", (char *)"power", (char *)"reboot", NULL };
    char out[256];
    int ec = -1;
    run_execv_capture(argv1, out, sizeof(out), true, &ec);
    if (ec != 0) {
        char *argv2[] = { (char *)"/system/bin/reboot", NULL };
        run_execv_capture(argv2, out, sizeof(out), true, &ec);
    }
    return NULL;
}

static bool has_allowed_upd_prefix(const char *path) {
    return strncmp(path, UPD_PREFIX_TMP, strlen(UPD_PREFIX_TMP)) == 0 ||
           strncmp(path, UPD_PREFIX_CACHE, strlen(UPD_PREFIX_CACHE)) == 0;
}

static bool is_safe_update_path(const char *path, const char *required_ext) {
    if (!path || !path[0]) return false;
    size_t len = strlen(path);
    if (len == 0 || len >= 256) return false;
    if (!has_allowed_upd_prefix(path)) return false;
    if (strstr(path, "..") != NULL || strstr(path, "//") != NULL) return false;
    for (size_t i = 0; i < len; i++) {
        char c = path[i];
        bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                  (c >= '0' && c <= '9') || c == '/' || c == '.' ||
                  c == '_' || c == '-';
        if (!ok) return false;
    }
    if (required_ext) {
        size_t elen = strlen(required_ext);
        if (len <= elen || strcmp(path + len - elen, required_ext) != 0) return false;
    }
    struct stat st;
    if (lstat(path, &st) != 0 || !S_ISREG(st.st_mode)) return false;
    char resolved[PATH_MAX];
    if (!realpath(path, resolved)) return false;
    if (!has_allowed_upd_prefix(resolved)) return false;
    return true;
}

static bool stage_file_to_tmp(const char *src_path, const char *dst_path) {
    int in_fd = open(src_path, O_RDONLY | O_NOFOLLOW | O_CLOEXEC);
    if (in_fd < 0) return false;
    unlink(dst_path);
    int out_fd = open(dst_path, O_WRONLY | O_CREAT | O_EXCL | O_NOFOLLOW | O_CLOEXEC, 0644);
    if (out_fd < 0) {
        close(in_fd);
        return false;
    }
    uint8_t buf[16384];
    bool ok = true;
    for (;;) {
        ssize_t r = read(in_fd, buf, sizeof(buf));
        if (r == 0) break;
        if (r < 0) {
            if (errno == EINTR) continue;
            ok = false;
            break;
        }
        size_t off = 0;
        while (off < (size_t)r) {
            ssize_t w = write(out_fd, buf + off, (size_t)r - off);
            if (w < 0) {
                if (errno == EINTR) continue;
                ok = false;
                break;
            }
            off += (size_t)w;
        }
        if (!ok) break;
    }
    if (ok) fchmod(out_fd, 0644);
    close(out_fd);
    close(in_fd);
    if (!ok) unlink(dst_path);
    return ok;
}

typedef struct {
    char zip_path[256];
    char apk_path[256];
} SelfUpdateArgs;

static void *self_update_worker(void *arg) {
    SelfUpdateArgs *args = (SelfUpdateArgs *)arg;
    bool has_zip = (strcmp(args->zip_path, "-") != 0 && strcmp(args->zip_path, "none") != 0);
    bool has_apk = (strcmp(args->apk_path, "-") != 0 && strcmp(args->apk_path, "none") != 0);
    char msg[512] = "";
    int ok = 0;

    if (!has_zip && !has_apk) {
        snprintf(msg, sizeof(msg), "未指定更新包路径");
        goto done;
    }
    if (has_zip && !is_safe_update_path(args->zip_path, ".zip")) {
        snprintf(msg, sizeof(msg), "Suite ZIP 路径校验失败（非安全路径或文件不存在）");
        goto done;
    }
    if (has_apk && !is_safe_update_path(args->apk_path, ".apk")) {
        snprintf(msg, sizeof(msg), "APK 路径校验失败（非安全路径或文件不存在）");
        goto done;
    }

    if (has_zip) {
        if (access(OTA_KSUD_BIN, X_OK) != 0) {
            snprintf(msg, sizeof(msg), "ERR_NO_KSUD");
            goto done;
        }
        send_client_line_reliable("UPDATE_PROGRESS STAGE_SUITE\n");
        char *argv[] = { (char *)OTA_KSUD_BIN, (char *)"module", (char *)"install", args->zip_path, NULL };
        char out[1024];
        int ec = -1;
        int r = run_execv_capture(argv, out, sizeof(out), true, &ec);
        ota_sanitize_single_line(out);
        fprintf(stderr, "[aura_inputd] SELF_UPDATE ksud module install r=%d ec=%d out=%.160s\n", r, ec, out);
        if (r != 0 || ec != 0) {
            snprintf(msg, sizeof(msg), "ERR_KSUD_FAIL %d %.180s", ec, out);
            goto done;
        }
    }

    if (has_apk) {
        const char *install_target = args->apk_path;
        bool staged = false;
        if (strncmp(args->apk_path, UPD_PREFIX_CACHE, strlen(UPD_PREFIX_CACHE)) == 0) {
            if (!stage_file_to_tmp(args->apk_path, UPD_STAGE_APK)) {
                snprintf(msg, sizeof(msg), "ERR_STAGE_APK");
                goto done;
            }
            install_target = UPD_STAGE_APK;
            staged = true;
        }
        send_client_line_reliable("UPDATE_PROGRESS STAGE_APK\n");
        char *argv[] = { (char *)"/system/bin/pm", (char *)"install", (char *)"-r", (char *)install_target, NULL };
        char out[1024];
        int ec = -1;
        int r = run_execv_capture(argv, out, sizeof(out), true, &ec);
        if (staged) unlink(UPD_STAGE_APK);
        ota_sanitize_single_line(out);
        fprintf(stderr, "[aura_inputd] SELF_UPDATE pm install r=%d ec=%d out=%.160s\n", r, ec, out);
        if (r != 0 || ec != 0 || strstr(out, "Success") == NULL) {
            snprintf(msg, sizeof(msg), "ERR_PM_FAIL %d %.180s", ec, out);
            goto done;
        }
    }

    ok = 1;
    if (has_zip && has_apk) {
        snprintf(msg, sizeof(msg), "OK_BOTH");
    } else if (has_zip) {
        snprintf(msg, sizeof(msg), "OK_SUITE");
    } else {
        snprintf(msg, sizeof(msg), "OK_APK");
    }

done:
    ota_sanitize_single_line(msg);
    char reply[600];
    snprintf(reply, sizeof(reply), "UPDATE_RES %d %s\n", ok, msg);
    send_client_line_reliable(reply);
    free(args);
    pthread_mutex_lock(&g_ota_mu);
    g_self_update_busy = false;
    pthread_mutex_unlock(&g_ota_mu);
    return NULL;
}

static void run_dpin_status_and_send(void) {
    int width = 0, height = 0, fps = 0;
    FILE *sf = fopen(DPIN_STREAM_INFO, "r");
    if (sf) {
        char line[128];
        while (fgets(line, sizeof(line), sf)) {
            if (strncmp(line, "WIDTH=", 6) == 0) width = atoi(line + 6);
            else if (strncmp(line, "HEIGHT=", 7) == 0) height = atoi(line + 7);
            else if (strncmp(line, "FPS=", 4) == 0) fps = atoi(line + 4);
        }
        fclose(sf);
    }
    int connected = (width > 0 && height > 0) ? 1 : 0;

    bool mount_ok = false;
    if (access(DPIN_DISABLE_FLAG, F_OK) != 0) {
        FILE *mp = fopen("/proc/mounts", "r");
        if (mp) {
            char line[512];
            while (fgets(line, sizeof(line), mp)) {
                if (strstr(line, "lt7911_fw.bin") != NULL ||
                    strstr(line, "com.qti.sensormodule.longxunlt7911uxc.bin") != NULL) {
                    mount_ok = true;
                    break;
                }
            }
            fclose(mp);
        }
    }
    bool hw_flashed = (access(DPIN_FLASHED_FLAG, F_OK) == 0) ||
                      (connected && (width > 1920 || height > 1080 || fps > 65));
    bool enhanced = mount_ok && hw_flashed;
    int can_switch = (access(DPIN_EDID_BIN, X_OK) == 0) ? 1 : 0;
    char reply[160];
    snprintf(reply, sizeof(reply), "DPIN_STAT %d %d %d %d %s %d\n",
             connected, width, height, fps, enhanced ? "enhanced" : "stock", can_switch);
    send_client_line_reliable(reply);
}

static void *dpin_status_worker(void *arg) {
    (void)arg;
    run_dpin_status_and_send();
    pthread_mutex_lock(&g_ota_mu);
    g_dpin_status_busy = false;
    pthread_mutex_unlock(&g_ota_mu);
    return NULL;
}

static void *dpin_switch_worker(void *arg) {
    int want_enhanced = *(int *)arg;
    free(arg);

    char msg[320] = "";
    int ok = 0;
    if (access(DPIN_EDID_BIN, X_OK) != 0) {
        snprintf(msg, sizeof(msg), "ERR_NO_TOOL");
        goto done;
    }
    if (want_enhanced) {
        unlink(DPIN_DISABLE_FLAG);
    }
    {
        char *sub = want_enhanced ? (char *)"flash-uw" : (char *)"restore-stock";
        char *argv[] = { (char *)DPIN_EDID_BIN, sub, NULL };
        char out[1024];
        int ec = -1;
        int r = run_execv_capture(argv, out, sizeof(out), true, &ec);
        ota_sanitize_single_line(out);
        fprintf(stderr, "[aura_inputd] DPIN_EDID_SWITCH %s r=%d ec=%d\n", sub, r, ec);
        if (r == 0 && ec == 0) {
            ok = 1;
            if (want_enhanced) {
                mkdir("/data/adb/aurahacks", 0755);
                FILE *ff = fopen(DPIN_FLASHED_FLAG, "w");
                if (ff) {
                    fprintf(ff, "1\n");
                    fclose(ff);
                }
            } else {
                unlink(DPIN_FLASHED_FLAG);
            }
            snprintf(msg, sizeof(msg), "%s", want_enhanced ? "OK_ENHANCED" : "OK_STOCK");
        } else {
            snprintf(msg, sizeof(msg), "ERR_UNPLUG_CABLE");
        }
    }

done:
    ota_sanitize_single_line(msg);
    char reply[400];
    snprintf(reply, sizeof(reply), "DPIN_SWITCH_RES %d %s\n", ok, msg);
    send_client_line_reliable(reply);
    run_dpin_status_and_send();
    pthread_mutex_lock(&g_ota_mu);
    g_dpin_switch_busy = false;
    pthread_mutex_unlock(&g_ota_mu);
    return NULL;
}

static void handle_client_command(const char *line) {
    // High-frequency Air Mouse gyro delta: "M <dx> <dy>"
    if (line[0] == 'M' && line[1] == ' ') {
        if (!g_cfg.air_mouse_enabled || g_walk_sleeping) return;
        if (g_cfg.air_mouse_touch_clutch && count_valid_fingers(NULL, NULL) == 0) return;
        // Freeze cursor completely during Level 2 Force-Click or Roll Crown Zoom!
        if (g_tp_state == TP_FORCE_HELD || g_tp_state == TP_FORCE_ZOOM) return;
        int dx = 0, dy = 0;
        if (sscanf(line + 2, "%d %d", &dx, &dy) == 2) {
            int64_t now = now_ms();
            if (g_cfg.input_v2) {
                if (g_tp_state == TP_DOUBLE_TAP_CANDIDATE) {
                    g_cand_air_dx += dx;
                    g_cand_air_dy += dy;
                    if (hypotf((float)g_cand_air_dx, (float)g_cand_air_dy) >= 24.0f) {
                        enter_dragging(now, "空鼠拖动中");
                        mouse_move(g_cand_air_dx, g_cand_air_dy);
                        g_cand_air_dx = g_cand_air_dy = 0;
                    }
                    return;
                }
                // 60ms click-stabilization freeze: absorb small tap-impact wrist jitter on touchdown
                if (now < g_tap_freeze_until_ms && (abs(dx) + abs(dy)) < 18) {
                    return;
                }
                mouse_move(dx, dy);
            } else {
                if (g_tp_state == TP_SINGLE_CANDIDATE && !g_cfg.air_mouse_touch_clutch) {
                    g_cand_air_dx += dx;
                    g_cand_air_dy += dy;
                    if (hypotf((float)g_cand_air_dx, (float)g_cand_air_dy) >= 55.0f) {
                        enter_dragging(now, "空鼠拖动中");
                        mouse_move(g_cand_air_dx, g_cand_air_dy);
                        g_cand_air_dx = g_cand_air_dy = 0;
                    }
                } else {
                    mouse_move(dx, dy);
                }
            }
        }
        return;
    }

    // Activity-gated Laser Wake / Sleep transitions from AuraService
    if (strncmp(line, "L_WAKE", 6) == 0) {
        if (!g_laser_active_state && g_cfg.air_mouse_enabled && g_cfg.laser_mode && !g_walk_sleeping) {
            g_laser_active_state = true;
            // Single clean wake nudge on SLEEP -> ACTIVE so CPM XRMouseDevice activates within 1 frame
            g_laser_wake_sign = -g_laser_wake_sign;
            uinput_emit(g_umouse_fd, EV_REL, REL_X, g_laser_wake_sign);
            uinput_sync(g_umouse_fd);
            g_last_mouse_ev_ms = now_ms();
        }
        return;
    }
    if (strncmp(line, "L_SLEEP", 7) == 0) {
        g_laser_active_state = false;
        g_on_reform_handle = false;
        g_on_reform_handle_ms = 0;
        if (g_touch_swipe_active) {
            g_touch_swipe_active = false;
            g_touch_swipe_dx = 0.0f;
            g_touch_swipe_dy = 0.0f;
        }
        send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, false, false);
        return;
    }

    // High-frequency Absolute 3DoF Laser Pointer pose:
    //   "LU <yaw_urad> <pitch_urad>" (micro-radians, 1e-6 rad — zero quantization)
    //   "L <yaw_mrad> <pitch_mrad>"  (legacy milli-radians, 1e-3 rad)
    {
        bool is_lu = (line[0] == 'L' && line[1] == 'U' && line[2] == ' ');
        bool is_l  = (line[0] == 'L' && line[1] == ' ');
        if (is_lu || is_l) {
            if (!g_cfg.air_mouse_enabled || !g_cfg.laser_mode || g_walk_sleeping) return;
            if (g_cfg.air_mouse_touch_clutch && count_valid_fingers(NULL, NULL) == 0) return;
            // Freeze laser aim cleanly during Level 2 Force-Click / Roll Crown Zoom while keeping beam alive!
            if (g_tp_state == TP_FORCE_HELD || g_tp_state == TP_FORCE_ZOOM) {
                send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, true, false);
                return;
            }
            int64_t now = now_ms();
            int y_raw = 0, p_raw = 0;
            if (sscanf(line + (is_lu ? 3 : 2), "%d %d", &y_raw, &p_raw) == 2) {
                float scale = is_lu ? 1e-6f : 1e-3f;
                float yaw_rad = (float)y_raw * scale;
                float pitch_rad = (float)p_raw * scale;
                g_laser_active_state = true;
                if (g_touch_swipe_active) {
                    // Keep laser aim frozen while finger is actively swiping the window!
                    send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, true, false);
                    return;
                }

                // Smart Tap & Double-Tap Aim-Lock: eliminate thumb-press pitch dip on small buttons & handles!
                if (g_tp_state == TP_SINGLE_CANDIDATE) {
                    if (g_aim_lock_state_ms != g_state_start_ms) {
                        g_aim_lock_yaw = g_last_laser_yaw;
                        g_aim_lock_pitch = g_last_laser_pitch;
                        g_aim_lock_state_ms = g_state_start_ms;
                        g_aim_lock_broken = false;
                    }
                    if (!g_aim_lock_broken && (now - g_state_start_ms) <= 220) {
                        float d_ang = hypotf(wrap_pi_f(yaw_rad - g_aim_lock_yaw),
                                             pitch_rad - g_aim_lock_pitch);
                        if (d_ang <= 0.035f) {
                            send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, true, false);
                            return;
                        }
                        g_aim_lock_broken = true;
                        // If user touched a reform handle and immediately swept wrist (>2 deg), grab it first!
                        if (is_on_reform_handle(now)) {
                            enter_dragging(now, "手柄拖动中");
                        }
                    }
                } else if (g_tp_state == TP_DOUBLE_TAP_CANDIDATE) {
                    if (g_aim_lock_state_ms != g_state_start_ms) {
                        g_aim_lock_yaw = g_last_laser_yaw;
                        g_aim_lock_pitch = g_last_laser_pitch;
                        g_aim_lock_state_ms = g_state_start_ms;
                        g_aim_lock_broken = false;
                    }
                    float d_ang = hypotf(wrap_pi_f(yaw_rad - g_aim_lock_yaw),
                                         pitch_rad - g_aim_lock_pitch);
                    if (d_ang >= 0.010f) {
                        // Press BTN_LEFT while aim is still pinned at anchor, then follow wrist into drag!
                        enter_dragging(now, "激光拖动中");
                    } else if ((now - g_state_start_ms) <= 180) {
                        send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, true, false);
                        return;
                    }
                }

                g_last_laser_yaw = yaw_rad;
                g_last_laser_pitch = pitch_rad;
                send_laser_pose_udp(yaw_rad, pitch_rad, true, true);
            }
            return;
        }
    }

    // High-frequency Puck Wrist Roll delta (milli-degrees): "R <droll_mdeg>"
    // 1) During TP_DRAGGING: Wrist-Twist controls dragged window distance (works regardless of roll_zoom_enabled!).
    // 2) During TP_FORCE_HELD / TP_FORCE_ZOOM: Ratcheting Digital Crown Zoom (Ctrl + Wheel).
    if (line[0] == 'R' && line[1] == ' ') {
        if (g_walk_sleeping) return;
        int droll = atoi(line + 2);
        if (droll == 0) return;

        if (g_tp_state == TP_DRAGGING) {
            int eff_mdeg = 0;
            if (abs(g_drag_roll_dead_mdeg) < 4000) {
                g_drag_roll_dead_mdeg += droll;
                if (g_drag_roll_dead_mdeg >= 4000) {
                    eff_mdeg = g_drag_roll_dead_mdeg - 4000;
                    g_drag_roll_dead_mdeg = 4000;
                } else if (g_drag_roll_dead_mdeg <= -4000) {
                    eff_mdeg = g_drag_roll_dead_mdeg + 4000;
                    g_drag_roll_dead_mdeg = -4000;
                }
            } else {
                eff_mdeg = droll;
            }
            if (eff_mdeg != 0) {
                float prev_depth = g_drag_depth_m;
                float next_depth = prev_depth + ((float)eff_mdeg * 0.001f) * 0.0055f;
                if (next_depth < -0.45f) next_depth = -0.45f;
                if (next_depth >  0.65f) next_depth =  0.65f;
                g_drag_depth_m = next_depth;
                if (next_depth != prev_depth) {
                    g_drag_tick_acc_mdeg += eff_mdeg;
                    if (abs(g_drag_tick_acc_mdeg) >= 10000) {
                        g_drag_tick_acc_mdeg %= 10000;
                        haptic_enqueue(HAP_ZOOM_TICK, 0.32f);
                    }
                    send_laser_pose_udp(g_last_laser_yaw, g_last_laser_pitch, true, false);
                }
            }
            return;
        }

        if (!g_cfg.input_v2 || !g_cfg.roll_zoom_enabled) return;
        if (g_tp_state != TP_FORCE_HELD && g_tp_state != TP_FORCE_ZOOM) return;
        g_roll_acc_mdeg += droll;
        if (g_tp_state == TP_FORCE_HELD) {
            if (abs(g_roll_acc_mdeg) >= 8000) { // 8-deg intentional roll deadzone
                g_tp_state = TP_FORCE_ZOOM;
                int dir = (g_roll_acc_mdeg > 0) ? 1 : -1;
                g_roll_acc_mdeg -= dir * 8000;
                emit_zoom_step(dir);
                send_gesture_event(GEST_ROLL_ZOOM, "旋腕缩放表冠");
                send_touch_overlay_frame(now_ms(), true);
            }
        } else if (g_tp_state == TP_FORCE_ZOOM) {
            while (g_roll_acc_mdeg >= 5000) { // 5-deg per mechanical zoom detent
                g_roll_acc_mdeg -= 5000;
                emit_zoom_step(1);
            }
            while (g_roll_acc_mdeg <= -5000) {
                g_roll_acc_mdeg += 5000;
                emit_zoom_step(-1);
            }
        }
        return;
    }

    // Walking / Vertical Auto-Sleep Lock from AuraService gravity + proximity state machine
    if (strncmp(line, "WALK_SLEEP ", 11) == 0) {
        bool want = (atoi(line + 11) != 0);
        if (want != g_walk_sleeping) {
            g_walk_sleeping = want;
            int64_t now = now_ms();
            if (want) {
                release_drag_if_held();
                stop_scroll_fling();
                g_pending_tap = false;
                g_last_tap_time = 0;
                g_on_reform_handle = false;
                g_on_reform_handle_ms = 0;
                g_touch_swipe_active = false;
                g_laser_active_state = false;
                g_tp_state = TP_IDLE;
                g_primary_slot = -1;
                haptic_enqueue(HAP_SLEEP, 0.70f);
                send_laser_pose_udp(0.0f, 0.0f, false, false);
                send_gesture_event(GEST_WALK_SLEEP, "竖持休眠锁定");
                send_touch_overlay_frame(now, true);
                fprintf(stderr, "[aura_inputd] WALK_SLEEP ON (air mouse + pad locked)\n");
            } else {
                haptic_enqueue(HAP_WAKE, 0.78f);
                send_gesture_event(GEST_WALK_WAKE, "抬手唤醒");
                send_touch_overlay_frame(now, true);
                fprintf(stderr, "[aura_inputd] WALK_SLEEP OFF (awake)\n");
            }
        }
        return;
    }

    // Direct LRA Haptic trigger from UI (e.g. "HAPTIC test", "HAPTIC click", "HAPTIC recenter")
    if (strncmp(line, "HAPTIC ", 7) == 0) {
        const char *arg = line + 7;
        if (strncmp(arg, "test", 4) == 0) haptic_enqueue(HAP_TEST_DEMO, 1.0f);
        else if (strncmp(arg, "click", 5) == 0) haptic_enqueue(HAP_CLICK, 0.75f);
        else if (strncmp(arg, "thud", 4) == 0) haptic_enqueue(HAP_THUD, 0.85f);
        else if (strncmp(arg, "recenter", 8) == 0) haptic_enqueue(HAP_RECENTER, 0.90f);
        else if (strncmp(arg, "tick", 4) == 0) haptic_enqueue(HAP_SCROLL_TICK, 0.45f);
        return;
    }

    // High-frequency Glasses Head IMU rotation delta: "H <hdx> <hdy>"
    if (line[0] == 'H' && line[1] == ' ') {
        int hdx = 0, hdy = 0;
        if (sscanf(line + 2, "%d %d", &hdx, &hdy) == 2) {
            handle_head_delta(hdx, hdy);
        }
        return;
    }

    // WiredMirror Desktop Control via USB HID (/dev/hidg0)
    if (strncmp(line, "WM_HID_QUERY", 12) == 0) {
        send_wm_hid_status();
        return;
    }
    if (strncmp(line, "WM_HID_MODE ", 12) == 0) {
        int m = atoi(line + 12) ? 1 : 0;
        bool need_cal = false;
        pthread_mutex_lock(&g_wm_mu);
        g_wm_hid_mode = m;
        g_wm_prev_hx = -1.0f;
        g_wm_prev_hy = -1.0f;
        if (m == 0 && g_wm_hid_enabled && g_wm_cal_state != WM_CAL_AUTO_OK && g_wm_cal_state != WM_CAL_MANUAL_OK) {
            need_cal = true;
        }
        pthread_mutex_unlock(&g_wm_mu);
        save_wm_hid_conf();
        if (need_cal) trigger_wm_hid_calibrate(false);
        send_wm_hid_status();
        return;
    }
    if (strncmp(line, "WM_HID_CAL", 10) == 0) {
        pthread_mutex_lock(&g_wm_mu);
        g_wm_cal_state = WM_CAL_IDLE;
        pthread_mutex_unlock(&g_wm_mu);
        trigger_wm_hid_calibrate(true);
        return;
    }
    if (strncmp(line, "WM_HID_RECT ", 12) == 0) {
        float x0 = 0.0f, y0 = 0.0f, x1 = 1.0f, y1 = 1.0f;
        if (sscanf(line + 12, "%f %f %f %f", &x0, &y0, &x1, &y1) == 4 && x1 > x0 && y1 > y0) {
            pthread_mutex_lock(&g_wm_mu);
            g_wm_rx0 = x0; g_wm_ry0 = y0; g_wm_rx1 = x1; g_wm_ry1 = y1;
            g_wm_cal_state = WM_CAL_MANUAL_OK;
            g_wm_cal_w = g_wm_w;
            g_wm_cal_h = g_wm_h;
            pthread_mutex_unlock(&g_wm_mu);
            save_wm_hid_conf();
            send_wm_hid_status();
        }
        return;
    }
    if (strncmp(line, "WM_HID ", 7) == 0) {
        int en = atoi(line + 7) ? 1 : 0;
        pthread_mutex_lock(&g_wm_mu);
        bool was_en = (g_wm_hid_enabled != 0);
        g_wm_hid_enabled = en;
        if (en && !was_en && g_wm_cal_state != WM_CAL_MANUAL_OK) {
            g_wm_cal_state = WM_CAL_IDLE;
        }
        pthread_mutex_unlock(&g_wm_mu);
        save_wm_hid_conf();
        if (en) {
            ensure_usb_hid_gadget_attached(true);
            if (!was_en && g_wm_hid_mode == 0) {
                trigger_wm_hid_calibrate(false);
            }
        } else {
            g_wm_last_prop_tid = 0;
            panel_prop_set("debug.aurahacks.wm_task", "0");
            if (g_wm_last_btns != 0) {
                uint8_t zero[8] = { 2, 0, 0, 0, 0, 0, 0, 0 };
                g_wm_last_btns = 0;
                write_hidg_report_ex(zero, 30);
            }
        }
        trigger_panel_worker(false, false);
        send_wm_hid_status();
        return;
    }

    // Native 5-level bidirectional electrochromic dimming via SystemUI PassthroughDimmerManager
    if (strncmp(line, "DIM_STEP ", 9) == 0) {
        int delta = atoi(line + 9);
        enqueue_dim_step(delta >= 0 ? 1 : -1);
        return;
    }
    if (strncmp(line, "DIM_SET ", 8) == 0) {
        int idx = atoi(line + 8);
        enqueue_dim_set(idx);
        return;
    }
    if (strncmp(line, "DIM_QUERY", 9) == 0) {
        enqueue_dim_query();
        return;
    }
    // Legacy compatibility: "DIM <taps>" (1 = darker, >1 = clearer)
    if (strncmp(line, "DIM ", 4) == 0) {
        int taps = atoi(line + 4);
        enqueue_dim_step((taps <= 1) ? 1 : -1);
        return;
    }

    // Hand-tracking disable via MOUSE lock + continuous keepalive: "HAND <1=disable|0=enable>"
    if (strncmp(line, "HAND ", 5) == 0) {
        int disable = atoi(line + 5) != 0;
        g_hand_disabled = (disable != 0);
        g_keepalive_phase = 0;
        fprintf(stderr, "[aura_inputd] HAND %d (Mouse-Lock + Keepalive)\n", disable);
        const char *cmd = disable
            ? "settings put system input_pointer 4; "
              "settings put system show_hand_ray 0; "
              "settings put system hand_tracking_enabled 0; "
              "settings put system pointer_pinch_confirmation_enabled 0; "
              "settings put system auto_switch_hand_controllers 0; "
              "settings put system multimodal_transition_sensitivity 0; "
              "settings put secure is_double_pinch_to_select_enabled 0; "
              "device_config put com_android_xr com.android.xr.flags.disable_input_transitions_framework true"
            : "settings put system show_hand_ray 1; "
              "settings put system hand_tracking_enabled 1; "
              "settings put system pointer_pinch_confirmation_enabled 1; "
              "settings put system auto_switch_hand_controllers 1; "
              "settings put system multimodal_transition_sensitivity 1; "
              "settings put secure is_double_pinch_to_select_enabled 1; "
              "device_config delete com_android_xr com.android.xr.flags.disable_input_transitions_framework; "
              "settings put system input_pointer 1";
        run_shell_bg(cmd);
        if (disable) {
            mouse_move_raw(1, 0);
            mouse_move_raw(-1, 0);
        }
        send_client_line(disable ? "HAND_STATE 1\n" : "HAND_STATE 0\n");
        return;
    }

    // Fast watchdog re-lock back to MOUSE (4) if hands attempt to hijack focus
    if (strncmp(line, "LOCK_MOUSE", 10) == 0) {
        run_shell_bg("settings put system input_pointer 4");
        mouse_move_raw(1, 0);
        mouse_move_raw(-1, 0);
        return;
    }

    // Full 3-layer simultaneous multi-video playback & mixed audio
    // (System Multi Audio Focus + Multi-Offload + Chrome AudioFocusEnforcement bypass)
    if (strncmp(line, "MULTI_AUDIO ", 12) == 0) {
        int en = atoi(line + 12) != 0;
        fprintf(stderr, "[aura_inputd] MULTI_AUDIO %d\n", en);
        const char *cmd = en
            ? "settings put system multi_audio_focus_enabled 1; "
              "service call audio 153 i32 1; "
              "/data/adb/ksu/bin/resetprop vendor.audio.offload.multiple.enabled true 2>/dev/null; "
              "printf '%s\\n' '_ --disable-features=AudioFocusEnforcement,RequestSystemAudioFocus,AudioFocusSessionGrouping --enable-features=AndroidEnableBackgroundMediaLargeFormFactors' > /data/local/tmp/chrome-command-line; "
              "chmod 644 /data/local/tmp/chrome-command-line; "
              "chcon u:object_r:shell_data_file:s0 /data/local/tmp/chrome-command-line 2>/dev/null"
            : "settings put system multi_audio_focus_enabled 0; "
              "service call audio 153 i32 0; "
              "rm -f /data/local/tmp/chrome-command-line";
        run_shell_bg(cmd);
        return;
    }

    // Root hardware bypass charging control: "BYPASS <0|1> <end_pct>"
    if (strncmp(line, "BYPASS ", 7) == 0) {
        int en = 0, end_pct = 80;
        sscanf(line + 7, "%d %d", &en, &end_pct);
        apply_bypass_charging(en != 0, end_pct);
        return;
    }

    if (strncmp(line, "BATT_QUERY", 10) == 0) {
        send_battery_status();
        return;
    }

    // SpaceFlinger v2.0 live panel controls (zero-fork property updates + async task sync)
    if (strncmp(line, "PANEL_GET", 9) == 0) {
        trigger_panel_worker(true, false);
        return;
    }
    if (strncmp(line, "PANEL_SYNC", 10) == 0) {
        trigger_panel_worker(false, false);
        return;
    }
    if (strncmp(line, "PANEL_SET ", 10) == 0) {
        int str_pct = 85;
        float min_asp = 1.50f, ss = 2.0f;
        if (sscanf(line + 10, "%d %f %f", &str_pct, &min_asp, &ss) == 3) {
            if (str_pct < 0) str_pct = 0;
            if (str_pct > 150) str_pct = 150;
            if (min_asp < 0.0f) min_asp = 0.0f;
            if (min_asp > 5.0f) min_asp = 5.0f;
            if (ss < 1.0f) ss = 1.0f;
            if (ss > 3.0f) ss = 3.0f;
            char s1[16], s2[16], s3[16];
            snprintf(s1, sizeof(s1), "%d", str_pct);
            snprintf(s2, sizeof(s2), "%.2f", min_asp);
            snprintf(s3, sizeof(s3), "%.2f", ss);
            panel_prop_set("debug.aurahacks.curve_str", s1);
            panel_prop_set("debug.aurahacks.curve_asp", s2);
            panel_prop_set("debug.aurahacks.panel_ss", s3);
            unsigned int v = panel_bump_ver();
            save_panel_global_conf(str_pct, min_asp, ss);
            char ack[48];
            snprintf(ack, sizeof(ack), "PANEL_ACK %u\n", v);
            send_client_line(ack);
        }
        return;
    }
    if (strncmp(line, "PANEL_OV ", 9) == 0) {
        char key[128] = "", mode[32] = "";
        if (sscanf(line + 9, "%127s %31s", key, mode) == 2) {
            if (save_panel_rule_change(key, mode)) {
                fprintf(stderr, "[aura_inputd] PANEL_OV %s -> %s\n", key, mode);
                trigger_panel_worker(true, true);
            }
        }
        return;
    }

    // Virtual Keyboard comfort size/height/distance & Gboard Swype:
    // "VKB_CFG <en> <scale_pct> <y_cm> <z_cm> <swype>"
    if (strncmp(line, "VKB_CFG ", 8) == 0) {
        int en = 1, sc = 135, yc = 10, zc = -8, sw = 1;
        if (sscanf(line + 8, "%d %d %d %d %d", &en, &sc, &yc, &zc, &sw) == 5) {
            en = (en != 0) ? 1 : 0;
            sw = (sw != 0) ? 1 : 0;
            sc = clamp_int_range(sc, 80, 180);
            yc = clamp_int_range(yc, -25, 35);
            zc = clamp_int_range(zc, -35, 35);
            pthread_mutex_lock(&g_vkb_mu);
            g_vkb_en = en;
            g_vkb_scale_pct = sc;
            g_vkb_y_cm = yc;
            g_vkb_z_cm = zc;
            g_vkb_swype = sw;
            pthread_mutex_unlock(&g_vkb_mu);
            apply_vkb_props(en, sc, yc, zc, sw);
            save_vkb_conf(en, sc, yc, zc, sw);
            fprintf(stderr, "[aura_inputd] VKB_CFG en=%d scale=%d%% y=%dcm z=%dcm swype=%d\n",
                    en, sc, yc, zc, sw);
            send_vkb_stat();
        }
        return;
    }
    if (strcmp(line, "VKB_GET") == 0) {
        send_vkb_stat();
        return;
    }

    // Runtime per-task Body-Anchored Follow Mode:
    // "FOLLOW_SET <taskId> <0|1|2>" / "FOLLOW_GET"
    if (strncmp(line, "FOLLOW_SET ", 11) == 0) {
        int tid = 0, mode = 0;
        if (sscanf(line + 11, "%d %d", &tid, &mode) == 2 && tid > 0) {
            follow_set_task(tid, mode);
        }
        return;
    }
    if (strcmp(line, "FOLLOW_GET") == 0) {
        follow_sync_prop_and_maybe_send(true, false);
        return;
    }

    // Spatial Window Tiling Option A:
    // "TILE_APPLY <preset> <dist_cm> <gap_cm> <wrap_pct> [exclude_tid]"
    // "TILE_GROUP <dyaw_mrad> <dpitch_mrad> <ddist_cm>"
    // "TILE_GET"
    if (strncmp(line, "TILE_APPLY ", 11) == 0) {
        int preset = 2, dist_cm = 165, gap_cm = 3, wrap_pct = 85, exclude_tid = 0;
        int parsed = sscanf(line + 11, "%d %d %d %d %d",
                            &preset, &dist_cm, &gap_cm, &wrap_pct, &exclude_tid);
        if (parsed >= 4) {
            TileApplyReq *req = (TileApplyReq *)malloc(sizeof(TileApplyReq));
            if (req) {
                req->preset = preset;
                req->dist_cm = dist_cm;
                req->gap_cm = gap_cm;
                req->wrap_pct = wrap_pct;
                req->exclude_tid = (parsed >= 5) ? exclude_tid : 0;
                if (!spawn_detached_worker(tile_apply_worker, req)) {
                    free(req);
                }
            }
        }
        return;
    }
    if (strncmp(line, "TILE_GROUP ", 11) == 0) {
        int dyaw = 0, dpitch = 0, ddist = 0;
        if (sscanf(line + 11, "%d %d %d", &dyaw, &dpitch, &ddist) == 3) {
            handle_tile_group(dyaw, dpitch, ddist);
        }
        return;
    }
    if (strcmp(line, "TILE_GET") == 0) {
        send_tile_stat();
        return;
    }
    if (strncmp(line, "TILE_NEAR ", 10) == 0) {
        int tid = 0, dist_cm = 45;
        int parsed = sscanf(line + 10, "%d %d", &tid, &dist_cm);
        if (parsed >= 1 && tid > 0) {
            handle_tile_near(tid, (parsed >= 2) ? dist_cm : 45);
        }
        return;
    }

    // Near-Field 2-Finger Direct Poke config:
    // "POKE_CFG <en> <min_dist_cm> <hover_cm> <touch_mm>" / "POKE_GET"
    if (strncmp(line, "POKE_CFG ", 9) == 0) {
        int en = 1, md = 32, hv = 9, tm = 8;
        if (sscanf(line + 9, "%d %d %d %d", &en, &md, &hv, &tm) == 4) {
            en = (en != 0) ? 1 : 0;
            md = clamp_int_range(md, 25, 75);
            hv = clamp_int_range(hv, 5, 14);
            tm = clamp_int_range(tm, 2, 16);
            pthread_mutex_lock(&g_poke_mu);
            g_poke_en = en;
            g_poke_min_dist_cm = md;
            g_poke_hover_cm = hv;
            g_poke_touch_mm = tm;
            pthread_mutex_unlock(&g_poke_mu);
            apply_poke_props(en, md, hv, tm);
            save_poke_conf(en, md, hv, tm);
            fprintf(stderr, "[aura_inputd] POKE_CFG en=%d min_dist=%dcm hover=%dcm touch=%dmm\n",
                    en, md, hv, tm);
            send_poke_stat();
        }
        return;
    }
    if (strcmp(line, "POKE_GET") == 0) {
        send_poke_stat();
        return;
    }

    // Direct Spatial Snapping & Near 3-Panel Carry-Along Snapping Ring:
    // "SNAP_CFG <ring_en> <ring_dist_cm> <snap_en> <snap_gap_cm>"
    // "SNAP_GET" / "RING_GET"
    // "RING_CMD <SHOW|CLEAR|RECENTER|ADD|REM> [tid]"
    if (strncmp(line, "SNAP_CFG ", 9) == 0) {
        int ren = 1, rdist = 46, sen = 1, gap = 3;
        if (sscanf(line + 9, "%d %d %d %d", &ren, &rdist, &sen, &gap) == 4) {
            ren = (ren != 0) ? 1 : 0;
            sen = (sen != 0) ? 1 : 0;
            rdist = clamp_int_range(rdist, 34, 72);
            gap = clamp_int_range(gap, 1, 8);
            pthread_mutex_lock(&g_snap_mu);
            g_ring_en = ren;
            g_ring_dist_cm = rdist;
            g_snap_en = sen;
            g_snap_gap_cm = gap;
            if (!ren) { g_ring_tids[0] = g_ring_tids[1] = g_ring_tids[2] = 0; }
            pthread_mutex_unlock(&g_snap_mu);
            apply_snapping_props(ren, rdist, sen, gap);
            save_snapping_conf(ren, rdist, sen, gap);
            fprintf(stderr, "[aura_inputd] SNAP_CFG ring=%d R=%dcm snap=%d gap=%dcm\n",
                    ren, rdist, sen, gap);
            send_snap_stat();
        }
        return;
    }
    if (strcmp(line, "SNAP_GET") == 0 || strcmp(line, "RING_GET") == 0) {
        if (!spawn_detached_worker(snap_get_worker, NULL)) {
            send_snap_stat();
        }
        return;
    }
    if (strncmp(line, "RING_CMD ", 9) == 0) {
        char act[16] = "";
        int tid = 0;
        int parsed = sscanf(line + 9, "%15s %d", act, &tid);
        if (parsed >= 1) {
            handle_ring_cmd(act, (parsed >= 2) ? tid : 0);
        }
        return;
    }

    // Root 60/72/90Hz refresh rate switcher + live hardware readout: "HZ <auto|60|72|90>" / "HZ_GET"
    if (strcmp(line, "HZ_GET") == 0) {
        pthread_mutex_lock(&g_hz_mu);
        if (g_hz_force_check == 0) g_hz_force_check = 1;
        pthread_mutex_unlock(&g_hz_mu);
        send_hz_state();
        return;
    }
    if (strncmp(line, "HZ ", 3) == 0) {
        char mode[16] = "auto";
        if (sscanf(line + 3, "%15s", mode) == 1) {
            if (is_valid_hz_mode(mode)) {
                fprintf(stderr, "[aura_inputd] HZ %s\n", mode);
                save_hz_conf(mode);
                pthread_mutex_lock(&g_hz_mu);
                snprintf(g_hz_target, sizeof(g_hz_target), "%s", mode);
                g_hz_force_check = 2; // apply & verify live hardware Hz in watchdog worker
                pthread_mutex_unlock(&g_hz_mu);
                send_hz_state();
            }
        }
        return;
    }

    // Config update: "CFG key val"
    if (strncmp(line, "CFG ", 4) == 0) {
        char key[64];
        float val = 0.0f;
        if (sscanf(line + 4, "%63s %f", key, &val) == 2) {
            if (strcmp(key, "custom_pad") == 0) {
                g_cfg.custom_pad_enabled = (int)val;
                if (!g_cfg.custom_pad_enabled) release_drag_if_held();
                update_grabs();
            } else if (strcmp(key, "air_mouse") == 0) {
                g_cfg.air_mouse_enabled = (int)val;
                send_touch_overlay_frame(now_ms(), true);
            } else if (strcmp(key, "touch_clutch") == 0) {
                g_cfg.air_mouse_touch_clutch = (int)val;
            } else if (strcmp(key, "temple_hud") == 0) {
                g_cfg.temple_hud_enabled = (int)val;
                update_grabs();
            } else if (strcmp(key, "edge_deadzone") == 0) {
                int dz = (int)val;
                if (dz < 0) dz = 0;
                if (dz > 24) dz = 24;
                g_cfg.edge_deadzone = dz;
            } else if (strcmp(key, "palm_major") == 0) {
                g_cfg.palm_max_major = (int)val;
            } else if (strcmp(key, "palm_pressure") == 0) {
                g_cfg.palm_min_pressure = (int)val;
            } else if (strcmp(key, "long_press_ms") == 0) {
                g_cfg.long_press_ms = (int)val;
            } else if (strcmp(key, "pad_sens") == 0) {
                g_cfg.pad_sensitivity = val;
            } else if (strcmp(key, "scroll_sens") == 0) {
                g_cfg.scroll_sensitivity = val;
            } else if (strcmp(key, "invert_scroll") == 0) {
                g_cfg.invert_scroll = (int)val;
            } else if (strcmp(key, "scroll_inertia") == 0) {
                g_cfg.scroll_inertia = (int)val;
                if (!g_cfg.scroll_inertia) stop_scroll_fling();
            } else if (strcmp(key, "head_follow") == 0) {
                g_cfg.head_follow_mode = (int)val;
            } else if (strcmp(key, "input_v2") == 0) {
                g_cfg.input_v2 = (int)val != 0 ? 1 : 0;
                send_touch_overlay_frame(now_ms(), true);
            } else if (strcmp(key, "right_handed") == 0) {
                g_cfg.right_handed = (int)val != 0 ? 1 : 0;
                sync_sf_fov_props();
                send_touch_overlay_frame(now_ms(), true);
            } else if (strcmp(key, "laser_mode") == 0) {
                int req = (int)val != 0 ? 1 : 0;
                if (req && !detect_sf_laser_capable()) {
                    fprintf(stderr, "[aura_inputd] laser_mode requested but SpaceFlinger v3.2+ AXRIF hook not active -> disabling laser_mode\n");
                    g_cfg.laser_mode = 0;
                    g_cfg.laser_beam = 0;
                    send_laser_pose_udp(0.0f, 0.0f, false, false);
                    sync_sf_fov_props();
                    send_client_line("LASER_UNAVAIL\n");
                } else {
                    g_cfg.laser_mode = req;
                    if (!g_cfg.laser_mode) send_laser_pose_udp(0.0f, 0.0f, false, false);
                    sync_sf_fov_props();
                }
            } else if (strcmp(key, "laser_beam") == 0) {
                g_cfg.laser_beam = (int)val != 0 ? 1 : 0;
                sync_sf_fov_props();
            } else if (strcmp(key, "laser_sens") == 0) {
                if (val >= 0.40f && val <= 2.50f) g_cfg.laser_sens = val;
                sync_sf_fov_props();
            } else if (strcmp(key, "clap_toggle") == 0) {
                int ct = ((int)val != 0) ? 1 : 0;
                panel_prop_set("debug.aurahacks.clap_toggle", ct ? "1" : "0");
                char hm[16] = "0";
                panel_prop_get("debug.aurahacks.hand_muted", hm, sizeof(hm));
                int hm_i = (hm[0] == '1') ? 1 : 0;
                mkdir(PANEL_CONF_DIR, 0755);
                FILE *hf = fopen("/data/adb/aurahacks/hand.conf", "w");
                if (hf) {
                    fprintf(hf, "hand_muted=%d\nclap_toggle=%d\n", hm_i, ct);
                    fclose(hf);
                }
            } else if (strcmp(key, "hz_boot_lock") == 0) {
                int lock = ((int)val != 0) ? 1 : 0;
                char cur_target[16];
                pthread_mutex_lock(&g_hz_mu);
                g_hz_boot_lock = lock;
                snprintf(cur_target, sizeof(cur_target), "%s", g_hz_target);
                pthread_mutex_unlock(&g_hz_mu);
                mkdir("/data/adb/aurahacks", 0755);
                FILE *bf = fopen(HZ_BOOT_LOCK_FILE, "w");
                if (bf) {
                    fprintf(bf, "%d\n", lock);
                    fclose(bf);
                }
                write_hz_conf_file(lock ? cur_target : "auto");
            } else if (strcmp(key, "haptics_enabled") == 0) {
                g_cfg.haptics_enabled = (int)val != 0 ? 1 : 0;
            } else if (strcmp(key, "haptics_strength") == 0) {
                int s = (int)val;
                if (s < 10) s = 10;
                if (s > 100) s = 100;
                g_cfg.haptics_strength = s;
            } else if (strcmp(key, "force_press") == 0) {
                g_cfg.force_press_enabled = (int)val != 0 ? 1 : 0;
            } else if (strcmp(key, "force_thresh") == 0) {
                int t = (int)val;
                if (t < 600) t = 600;
                if (t > 30000) t = 30000;
                g_cfg.force_abs_thresh = t;
            } else if (strcmp(key, "force_ratio") == 0) {
                if (val >= 1.10f && val <= 3.50f) g_cfg.force_ratio = val;
            } else if (strcmp(key, "roll_zoom") == 0) {
                g_cfg.roll_zoom_enabled = (int)val != 0 ? 1 : 0;
            } else if (strcmp(key, "sf_fov_clamp") == 0) {
                g_cfg.sf_fov_clamp = (int)val != 0 ? 1 : 0;
                g_sf_fov_hook_active = detect_sf_fov_hook_active();
                sync_sf_fov_props();
            } else if (strcmp(key, "sf_fov_scale") == 0) {
                int sc = (int)val;
                if (sc < 55) sc = 55;
                if (sc > 115) sc = 115;
                g_cfg.sf_fov_scale = sc;
                sync_sf_fov_props();
            } else if (strcmp(key, "viewport_clamp") == 0) {
                g_cfg.viewport_clamp = (int)val;
                g_cur_x = 0.0f;
                g_cur_y = 0.0f;
                g_clamp_mask = 0;
                send_viewport_frame(now_ms(), true);
            } else if (strcmp(key, "viewport_w") == 0) {
                if (val >= 600.0f && val <= 4500.0f) g_cfg.viewport_w = (int)val;
                send_viewport_frame(now_ms(), true);
            } else if (strcmp(key, "viewport_h") == 0) {
                if (val >= 400.0f && val <= 3000.0f) g_cfg.viewport_h = (int)val;
                send_viewport_frame(now_ms(), true);
            }
        }
        return;
    }

    if (strcmp(line, "DPIN_EDID_STATUS") == 0) {
        bool start = false;
        pthread_mutex_lock(&g_ota_mu);
        if (!g_dpin_status_busy) {
            g_dpin_status_busy = true;
            start = true;
        }
        pthread_mutex_unlock(&g_ota_mu);
        if (start && !spawn_detached_worker(dpin_status_worker, NULL)) {
            pthread_mutex_lock(&g_ota_mu);
            g_dpin_status_busy = false;
            pthread_mutex_unlock(&g_ota_mu);
        }
        return;
    }

    if (strncmp(line, "DPIN_EDID_SWITCH ", 17) == 0) {
        const char *mode = line + 17;
        int want_enhanced = -1;
        if (strcmp(mode, "enhanced") == 0) want_enhanced = 1;
        else if (strcmp(mode, "stock") == 0) want_enhanced = 0;
        if (want_enhanced < 0) {
            send_client_line_reliable("DPIN_SWITCH_RES 0 ERR_INVALID_MODE\n");
            return;
        }
        bool start = false;
        pthread_mutex_lock(&g_ota_mu);
        if (!g_dpin_switch_busy) {
            g_dpin_switch_busy = true;
            start = true;
        }
        pthread_mutex_unlock(&g_ota_mu);
        if (!start) {
            send_client_line_reliable("DPIN_SWITCH_RES 0 ERR_BUSY\n");
            return;
        }
        int *arg = (int *)malloc(sizeof(int));
        if (!arg) {
            pthread_mutex_lock(&g_ota_mu);
            g_dpin_switch_busy = false;
            pthread_mutex_unlock(&g_ota_mu);
            send_client_line_reliable("DPIN_SWITCH_RES 0 ERR_OOM\n");
            return;
        }
        *arg = want_enhanced;
        if (!spawn_detached_worker(dpin_switch_worker, arg)) {
            free(arg);
            pthread_mutex_lock(&g_ota_mu);
            g_dpin_switch_busy = false;
            pthread_mutex_unlock(&g_ota_mu);
            send_client_line_reliable("DPIN_SWITCH_RES 0 ERR_SPAWN\n");
        }
        return;
    }

    if (strcmp(line, "OTA_STATUS") == 0) {
        bool start = false;
        pthread_mutex_lock(&g_ota_mu);
        if (!g_ota_status_busy) {
            g_ota_status_busy = true;
            start = true;
        }
        pthread_mutex_unlock(&g_ota_mu);
        if (start && !spawn_detached_worker(ota_status_worker, NULL)) {
            pthread_mutex_lock(&g_ota_mu);
            g_ota_status_busy = false;
            pthread_mutex_unlock(&g_ota_mu);
        }
        return;
    }

    if (strcmp(line, "OTA_PREPARE") == 0) {
        bool start = false;
        pthread_mutex_lock(&g_ota_mu);
        if (!g_ota_prepare_busy) {
            g_ota_prepare_busy = true;
            start = true;
        }
        pthread_mutex_unlock(&g_ota_mu);
        if (!start) {
            send_client_line_reliable(
                "OTA_PREP_RES 0 {\"ok\":false,\"reason\":\"ota-prepare already in progress\"}\n");
            return;
        }
        if (!spawn_detached_worker(ota_prepare_worker, NULL)) {
            pthread_mutex_lock(&g_ota_mu);
            g_ota_prepare_busy = false;
            pthread_mutex_unlock(&g_ota_mu);
            send_client_line_reliable(
                "OTA_PREP_RES 0 {\"ok\":false,\"reason\":\"failed to spawn worker thread\"}\n");
        }
        return;
    }

    if (strcmp(line, "OTA_REBOOT") == 0) {
        spawn_detached_worker(ota_reboot_worker, NULL);
        return;
    }

    if (strncmp(line, "SELF_UPDATE ", 12) == 0) {
        char zip_p[256] = "", apk_p[256] = "", extra[8] = "";
        int n = sscanf(line + 12, "%255s %255s %7s", zip_p, apk_p, extra);
        if (n != 2) {
            send_client_line_reliable("UPDATE_RES 0 invalid SELF_UPDATE syntax\n");
            return;
        }
        bool start = false;
        pthread_mutex_lock(&g_ota_mu);
        if (!g_self_update_busy) {
            g_self_update_busy = true;
            start = true;
        }
        pthread_mutex_unlock(&g_ota_mu);
        if (!start) {
            send_client_line_reliable("UPDATE_RES 0 ERR_BUSY\n");
            return;
        }
        SelfUpdateArgs *args = (SelfUpdateArgs *)calloc(1, sizeof(SelfUpdateArgs));
        if (!args) {
            pthread_mutex_lock(&g_ota_mu);
            g_self_update_busy = false;
            pthread_mutex_unlock(&g_ota_mu);
            send_client_line_reliable("UPDATE_RES 0 out of memory\n");
            return;
        }
        snprintf(args->zip_path, sizeof(args->zip_path), "%s", zip_p);
        snprintf(args->apk_path, sizeof(args->apk_path), "%s", apk_p);
        if (!spawn_detached_worker(self_update_worker, args)) {
            free(args);
            pthread_mutex_lock(&g_ota_mu);
            g_self_update_busy = false;
            pthread_mutex_unlock(&g_ota_mu);
            send_client_line_reliable("UPDATE_RES 0 failed to spawn update worker\n");
        }
        return;
    }

    if (strncmp(line, "PING", 4) == 0) {
        send_client_line("PONG\n");
    }
}

static void read_client_socket(void) {
    ssize_t n = recv(g_cli_fd, g_rx_buf + g_rx_len, sizeof(g_rx_buf) - 1 - g_rx_len, MSG_DONTWAIT);
    if (n <= 0) {
        if (n < 0 && (errno == EAGAIN || errno == EWOULDBLOCK)) return;
        fprintf(stderr, "[aura_inputd] Client disconnected\n");
        close(g_cli_fd);
        g_cli_fd = -1;
        g_rx_len = 0;
        return;
    }
    g_rx_len += (size_t)n;
    g_rx_buf[g_rx_len] = '\0';

    char *start = g_rx_buf;
    char *nl;
    while ((nl = strchr(start, '\n')) != NULL) {
        *nl = '\0';
        if (nl > start && *(nl - 1) == '\r') *(nl - 1) = '\0';
        if (*start != '\0') handle_client_command(start);
        start = nl + 1;
    }
    size_t rem = g_rx_len - (size_t)(start - g_rx_buf);
    if (rem > 0 && start != g_rx_buf) memmove(g_rx_buf, start, rem);
    g_rx_len = rem;
}

static int setup_tcp_server(void) {
    int fd = socket(AF_INET, SOCK_STREAM, 0);
    if (fd < 0) return -1;
    int one = 1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons(SERVER_PORT);
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0 || listen(fd, 2) < 0) {
        perror("bind/listen");
        close(fd);
        return -1;
    }
    fcntl(fd, F_SETFL, O_NONBLOCK);
    return fd;
}

static int setup_bump_udp_server(void) {
    int fd = socket(AF_INET, SOCK_DGRAM, 0);
    if (fd < 0) return -1;
    int one = 1;
    setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
    struct sockaddr_in addr;
    memset(&addr, 0, sizeof(addr));
    addr.sin_family = AF_INET;
    addr.sin_port = htons(BUMP_UDP_PORT);
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (bind(fd, (struct sockaddr *)&addr, sizeof(addr)) < 0) {
        perror("bind bump udp");
        close(fd);
        return -1;
    }
    fcntl(fd, F_SETFL, O_NONBLOCK);
    return fd;
}

int main(void) {
    signal(SIGINT, handle_sig);
    signal(SIGTERM, handle_sig);
    signal(SIGPIPE, SIG_IGN);

    g_umouse_fd = setup_uinput_mouse();
    g_ukbd_fd = setup_uinput_kbd();
    g_uzoom_fd = setup_uinput_zoom_kbd();
    g_srv_fd = setup_tcp_server();
    g_wm_udp_fd = setup_wm_udp_server();
    load_wm_hid_conf();
    load_and_apply_vkb_conf();
    load_workspace_conf();
    load_and_apply_poke_conf();
    load_and_apply_snapping_conf();
    panel_prop_set("debug.aurahacks.follow_tasks", "");
    if (g_wm_hid_enabled) {
        ensure_usb_hid_gadget_attached(true);
    }
    g_bump_fd = setup_bump_udp_server();
    g_laser_udp_fd = socket(AF_INET, SOCK_DGRAM | SOCK_NONBLOCK | SOCK_CLOEXEC, 0);
    if (g_umouse_fd < 0 || g_ukbd_fd < 0 || g_srv_fd < 0) {
        fprintf(stderr, "[aura_inputd] Init failed\n");
        return 1;
    }

    g_lra_fd = find_lra_haptics_device();
    g_sf_fov_hook_active = detect_sf_fov_hook_active();
    if (g_cfg.laser_mode && !detect_sf_laser_capable()) {
        g_cfg.laser_mode = 0;
        g_cfg.laser_beam = 0;
    }
    sync_sf_fov_props();

    g_tp_fd = find_input_device("IQS9150");
    g_kb_fd = find_input_device("frames-virtual-keyboard");
    update_grabs();

    fprintf(stderr, "[aura_inputd] Ready on 127.0.0.1:%d (tp=%d kb=%d lra=%d zoom=%d bump=%d sf_fov=%d)\n",
            SERVER_PORT, g_tp_fd, g_kb_fd, g_lra_fd, g_uzoom_fd, g_bump_fd, g_sf_fov_hook_active ? 1 : 0);

    pthread_t panel_tid;
    if (pthread_create(&panel_tid, NULL, panel_worker_main, NULL) == 0) {
        pthread_detach(panel_tid);
    }
    pthread_t dim_tid;
    if (pthread_create(&dim_tid, NULL, dim_worker_main, NULL) == 0) {
        pthread_detach(dim_tid);
    }
    pthread_t hap_tid;
    if (g_lra_fd >= 0 && pthread_create(&hap_tid, NULL, haptic_worker_main, NULL) == 0) {
        pthread_detach(hap_tid);
    }
    pthread_t wm_cal_tid;
    if (pthread_create(&wm_cal_tid, NULL, wm_cal_worker_main, NULL) == 0) {
        pthread_detach(wm_cal_tid);
    }
    pthread_t hz_wd_tid;
    if (pthread_create(&hz_wd_tid, NULL, hz_watchdog_worker_main, NULL) == 0) {
        pthread_detach(hz_wd_tid);
    }

    int64_t last_rescan = now_ms();

    while (g_running) {
        struct pollfd pfds[6];
        int nfds = 0;
        int idx_srv = -1, idx_cli = -1, idx_tp = -1, idx_kb = -1, idx_wm = -1, idx_bump = -1;

        idx_srv = nfds;
        pfds[nfds++] = (struct pollfd){ .fd = g_srv_fd, .events = POLLIN };
        if (g_cli_fd >= 0) {
            idx_cli = nfds;
            pfds[nfds++] = (struct pollfd){ .fd = g_cli_fd, .events = POLLIN };
        }
        if (g_wm_udp_fd >= 0) {
            idx_wm = nfds;
            pfds[nfds++] = (struct pollfd){ .fd = g_wm_udp_fd, .events = POLLIN };
        }
        if (g_tp_fd >= 0) {
            idx_tp = nfds;
            pfds[nfds++] = (struct pollfd){ .fd = g_tp_fd, .events = POLLIN };
        }
        if (g_kb_fd >= 0) {
            idx_kb = nfds;
            pfds[nfds++] = (struct pollfd){ .fd = g_kb_fd, .events = POLLIN };
        }
        if (g_bump_fd >= 0) {
            idx_bump = nfds;
            pfds[nfds++] = (struct pollfd){ .fd = g_bump_fd, .events = POLLIN };
        }

        int ret = poll(pfds, nfds, 16); // 16ms tick for smooth timers
        int64_t now = now_ms();

        if (ret > 0) {
            if (idx_srv >= 0 && (pfds[idx_srv].revents & POLLIN)) {
                int cfd = accept(g_srv_fd, NULL, NULL);
                if (cfd >= 0) {
                    int one = 1;
                    setsockopt(cfd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
                    fcntl(cfd, F_SETFL, O_NONBLOCK);
                    if (g_cli_fd >= 0) close(g_cli_fd);
                    g_cli_fd = cfd;
                    g_rx_len = 0;
                    fprintf(stderr, "[aura_inputd] Client connected\n");
                    char hello[64];
                    snprintf(hello, sizeof(hello), "HELLO 2 %d %d\n",
                             g_lra_fd >= 0 ? 1 : 0, g_sf_fov_hook_active ? 1 : 0);
                    send_client_line(hello);
                    send_hz_state();
                    send_viewport_frame(now, true);
                }
            }
            if (idx_bump >= 0 && (pfds[idx_bump].revents & POLLIN)) {
                uint8_t bbuf[32];
                ssize_t br;
                while ((br = recv(g_bump_fd, bbuf, sizeof(bbuf), MSG_DONTWAIT)) > 0) {
                    if (br >= 5 && memcmp(bbuf, "HNDL", 4) == 0) {
                        g_on_reform_handle = (bbuf[4] != 0);
                        g_on_reform_handle_ms = g_on_reform_handle ? now : 0;
                    } else if (br >= 4 && memcmp(bbuf, "BUMP", 4) == 0) {
                        if (!g_walk_sleeping && (now - g_last_edge_hap_ms) >= 160) {
                            g_last_edge_hap_ms = now;
                            haptic_enqueue(HAP_EDGE_BUMP, 0.30f);
                        }
                    }
                }
            }
            if (idx_cli >= 0 && (pfds[idx_cli].revents & (POLLIN | POLLHUP | POLLERR))) {
                read_client_socket();
            }
            if (idx_wm >= 0 && (pfds[idx_wm].revents & POLLIN)) {
                union {
                    WmInputPacket   wm;
                    ClapEventPacket clap;
                    uint8_t         raw[64];
                } upkt;
                for (int burst = 0; burst < 16; burst++) {
                    ssize_t r = recv(g_wm_udp_fd, &upkt, sizeof(upkt), MSG_DONTWAIT);
                    if (r <= 0) break;
                    if (r == (ssize_t)sizeof(WmInputPacket) && upkt.wm.magic == WM_PKT_MAGIC) {
                        handle_wm_udp_packet(&upkt.wm, now);
                    } else if (r == (ssize_t)sizeof(ClapEventPacket) && upkt.clap.magic == CLAP_PKT_MAGIC) {
                        handle_clap_udp_packet(&upkt.clap);
                    }
                }
            }
            if (idx_tp >= 0 && (pfds[idx_tp].revents & (POLLIN | POLLHUP | POLLERR))) {
                struct input_event evs[32];
                ssize_t r = read(g_tp_fd, evs, sizeof(evs));
                if (r > 0) {
                    int count = (int)(r / sizeof(struct input_event));
                    for (int i = 0; i < count; i++) handle_tp_event(&evs[i], now);
                } else if (r == 0 || (r < 0 && errno != EAGAIN && errno != EINTR)) {
                    close(g_tp_fd);
                    g_tp_fd = -1;
                    g_tp_grabbed = false;
                }
            }
            if (idx_kb >= 0 && (pfds[idx_kb].revents & (POLLIN | POLLHUP | POLLERR))) {
                struct input_event evs[16];
                ssize_t r = read(g_kb_fd, evs, sizeof(evs));
                if (r > 0) {
                    int count = (int)(r / sizeof(struct input_event));
                    for (int i = 0; i < count; i++) handle_kb_event(&evs[i], now);
                } else if (r == 0 || (r < 0 && errno != EAGAIN && errno != EINTR)) {
                    close(g_kb_fd);
                    g_kb_fd = -1;
                    g_kb_grabbed = false;
                }
            }
        }

        tick_timers(now);
        tick_wm_hid_watchdog(now);

        // Rescan every 2s if either device is missing (e.g., glasses unplugged/replugged)
        if ((g_tp_fd < 0 || g_kb_fd < 0) && (now - last_rescan) >= 2000) {
            last_rescan = now;
            if (g_tp_fd < 0) g_tp_fd = find_input_device("IQS9150");
            if (g_kb_fd < 0) g_kb_fd = find_input_device("frames-virtual-keyboard");
            update_grabs();
        }
    }

    // Clean teardown: always release grabs and buttons
    release_drag_if_held();
    if (g_tp_fd >= 0) {
        if (g_tp_grabbed) ioctl(g_tp_fd, EVIOCGRAB, 0);
        close(g_tp_fd);
    }
    if (g_kb_fd >= 0) {
        if (g_kb_grabbed) ioctl(g_kb_fd, EVIOCGRAB, 0);
        close(g_kb_fd);
    }
    if (g_umouse_fd >= 0) { ioctl(g_umouse_fd, UI_DEV_DESTROY); close(g_umouse_fd); }
    if (g_ukbd_fd >= 0) { ioctl(g_ukbd_fd, UI_DEV_DESTROY); close(g_ukbd_fd); }
    if (g_uzoom_fd >= 0) { ioctl(g_uzoom_fd, UI_DEV_DESTROY); close(g_uzoom_fd); }
    if (g_lra_fd >= 0) close(g_lra_fd);
    if (g_bump_fd >= 0) close(g_bump_fd);
    if (g_laser_udp_fd >= 0) close(g_laser_udp_fd);
    if (g_cli_fd >= 0) close(g_cli_fd);
    if (g_srv_fd >= 0) close(g_srv_fd);
    if (g_wm_udp_fd >= 0) close(g_wm_udp_fd);
    if (g_hidg_fd >= 0) close(g_hidg_fd);
    fprintf(stderr, "[aura_inputd] Exited cleanly\n");
    return 0;
}
