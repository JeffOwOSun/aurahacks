package com.xreal.aurahacks;

import android.content.Context;
import android.content.SharedPreferences;

public final class Prefs {
    private static final String NAME = "aura_hacks_prefs";

    public static final String KEY_HAND_DISABLED = "hand_gestures_disabled";

    public static final String KEY_AIR_MOUSE = "air_mouse_enabled";
    public static final String KEY_AIR_SENS = "air_mouse_sens";
    public static final String KEY_TOUCH_CLUTCH = "air_mouse_touch_clutch";
    public static final String KEY_INVERT_X = "air_mouse_invert_x";
    public static final String KEY_INVERT_Y = "air_mouse_invert_y";
    public static final String KEY_AUTO_SLEEP = "air_mouse_auto_sleep";
    public static final String KEY_SHOW_BOUNDS = "air_mouse_show_bounds";
    public static final String KEY_MULTI_AUDIO = "multi_audio_focus";
    public static final String KEY_BYPASS_CHARGING = "bypass_charging_enabled";
    public static final String KEY_BYPASS_LIMIT = "bypass_charging_limit";
    public static final String KEY_REFRESH_MODE = "refresh_rate_mode";
    public static final String KEY_HZ_BOOT_LOCK = "refresh_rate_boot_lock";

    public static final String KEY_CUSTOM_PAD = "custom_pad_enabled";
    public static final String KEY_SHOW_OVERLAY = "touchpad_overlay_enabled";
    public static final String KEY_OVERLAY_ALWAYS = "touchpad_overlay_always";
    public static final String KEY_OVERLAY_CENTER = "touchpad_overlay_center";
    public static final String KEY_OVERLAY_ALPHA = "touchpad_overlay_alpha";
    public static final String KEY_OVERLAY_X_PCT = "touchpad_overlay_x_pct";
    public static final String KEY_OVERLAY_Y_PCT = "touchpad_overlay_y_pct";
    public static final String KEY_PAD_SENS = "pad_sens";
    public static final String KEY_SCROLL_SENS = "scroll_sens";
    public static final String KEY_INVERT_SCROLL = "invert_scroll";
    public static final String KEY_SCROLL_INERTIA = "scroll_inertia";
    public static final String KEY_EDGE_DEADZONE = "palm_edge_deadzone";
    public static final String KEY_PALM_MAJOR = "palm_max_major";
    public static final String KEY_PALM_PRESSURE = "palm_min_pressure";
    public static final String KEY_LONG_PRESS_MS = "long_press_ms";

    public static final String KEY_TEMPLE_HUD = "temple_hud_enabled";
    public static final String KEY_DIMMING_LEVELS = "dimming_levels";
    public static final String KEY_DIMMING_INDEX = "dimming_index";

    public static final String KEY_CURVE_STRENGTH = "sf_curve_strength";
    public static final String KEY_CURVE_MIN_ASPECT = "sf_curve_min_aspect";
    public static final String KEY_PANEL_SUPERSAMPLE = "sf_panel_supersample";
    public static final String KEY_CURVED_SHEET_X = "curved_sheet_x";
    public static final String KEY_CURVED_SHEET_Y = "curved_sheet_y";

    // Bilingual app language preference ("system" | "en" | "zh-CN")
    public static final String KEY_APP_LANGUAGE = "app_language";

    public static final String KEY_WM_HID_ENABLED = "wm_hid_enabled";
    public static final String KEY_WM_HID_MODE = "wm_hid_mode"; // 0=absolute, 1=relative

    // Input v2 + LRA Haptics + Real Optical FOV Soft Leash + 3DoF Absolute Laser Pointer
    public static final String KEY_INPUT_V2 = "input_v2_enabled";
    public static final String KEY_RIGHT_HANDED = "input_right_handed";
    public static final String KEY_HAPTICS_ENABLED = "lra_haptics_enabled";
    public static final String KEY_HAPTICS_STRENGTH = "lra_haptics_strength";
    public static final String KEY_FORCE_PRESS = "force_press_enabled";
    public static final String KEY_FORCE_THRESH = "force_press_thresh";
    public static final String KEY_ROLL_ZOOM = "roll_zoom_enabled";
    public static final String KEY_WALK_SLEEP = "walk_vertical_sleep";
    public static final String KEY_SF_FOV_CLAMP = "sf_fov_clamp_enabled";
    public static final String KEY_SF_FOV_SCALE = "sf_fov_clamp_scale";
    public static final String KEY_LASER_MODE = "laser_pointer_absolute_mode";
    public static final String KEY_LASER_BEAM = "laser_pointer_3d_beam";
    public static final String KEY_CLAP_TOGGLE = "sf_clap_toggle";

    // Virtual Keyboard (VKB) comfort size/height/distance & Gboard Swype glide typing
    public static final String KEY_VKB_BOOST = "vkb_boost_enabled";
    public static final String KEY_VKB_SCALE = "vkb_scale_pct";
    public static final String KEY_VKB_Y_CM = "vkb_y_lift_cm";
    public static final String KEY_VKB_Z_CM = "vkb_z_offset_cm";
    public static final String KEY_VKB_SWYPE = "vkb_swype_enabled";

    // Spatial Window Tiling Option A defaults
    public static final String KEY_TILE_PRESET = "tile_preset";
    public static final String KEY_TILE_DIST_CM = "tile_dist_cm";
    public static final String KEY_TILE_GAP_CM = "tile_gap_cm";
    public static final String KEY_TILE_WRAP_PCT = "tile_wrap_pct";

    // Near-Field 2-Finger Direct Poke comfort settings
    public static final String KEY_POKE_EN = "near_poke_enabled";
    public static final String KEY_POKE_MIN_DIST_CM = "near_poke_min_dist_cm";
    public static final String KEY_POKE_HOVER_CM = "near_poke_hover_cm";
    public static final String KEY_POKE_TOUCH_MM = "near_poke_touch_mm";

    // Direct Spatial Snapping & Near Arm's-Reach 3-Panel Carry-Along Snapping Ring
    public static final String KEY_RING_EN = "snap_ring_enabled";
    public static final String KEY_RING_DIST_CM = "snap_ring_dist_cm";
    public static final String KEY_SNAP_EN = "snap_far_enabled";
    public static final String KEY_SNAP_GAP_CM = "snap_gap_cm";

    // Onboarding Quick Start dismissal
    public static final String KEY_QUICK_START_DISMISSED = "quick_start_dismissed";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(NAME, Context.MODE_PRIVATE);
    }

    public static boolean getBool(Context c, String k, boolean def) {
        return sp(c).getBoolean(k, def);
    }

    public static void putBool(Context c, String k, boolean v) {
        sp(c).edit().putBoolean(k, v).apply();
    }

    public static int getInt(Context c, String k, int def) {
        return sp(c).getInt(k, def);
    }

    public static void putInt(Context c, String k, int v) {
        sp(c).edit().putInt(k, v).apply();
    }

    public static float getFloat(Context c, String k, float def) {
        return sp(c).getFloat(k, def);
    }

    public static void putFloat(Context c, String k, float v) {
        sp(c).edit().putFloat(k, v).apply();
    }

    public static String getString(Context c, String k, String def) {
        return sp(c).getString(k, def);
    }

    public static void putString(Context c, String k, String v) {
        sp(c).edit().putString(k, v).apply();
    }
}
