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
    public static final String KEY_VIEWPORT_CLAMP = "air_mouse_viewport_clamp";
    public static final String KEY_VIEWPORT_SCALE = "air_mouse_viewport_scale";
    public static final String KEY_SHOW_BOUNDS = "air_mouse_show_bounds";
    public static final String KEY_HEAD_FOLLOW = "air_mouse_head_follow";
    public static final String KEY_SHAKE_RECENTER = "air_mouse_shake_recenter";
    public static final String KEY_PUCK_BTN_RECENTER = "puck_btn_recenter";
    public static final String KEY_FLIP_PAUSE = "air_mouse_flip_pause";
    public static final String KEY_STABILITY = "air_mouse_stability";
    public static final String KEY_MULTI_AUDIO = "multi_audio_focus";
    public static final String KEY_BYPASS_CHARGING = "bypass_charging_enabled";
    public static final String KEY_BYPASS_LIMIT = "bypass_charging_limit";
    public static final String KEY_REFRESH_MODE = "refresh_rate_mode";

    public static final String KEY_CUSTOM_PAD = "custom_pad_enabled";
    public static final String KEY_SHOW_OVERLAY = "touchpad_overlay_enabled";
    public static final String KEY_OVERLAY_ALWAYS = "touchpad_overlay_always";
    public static final String KEY_OVERLAY_CENTER = "touchpad_overlay_center";
    public static final String KEY_OVERLAY_ALPHA = "touchpad_overlay_alpha";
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
