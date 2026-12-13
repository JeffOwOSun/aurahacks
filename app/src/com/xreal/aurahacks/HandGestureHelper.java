package com.xreal.aurahacks;

import android.content.Context;
import android.content.Intent;
import android.provider.Settings;
import android.util.Log;

/**
 * Disables accidental Android XR Hand Gestures while keeping AirMouse / Touchpad
 * active by locking Android XR into InputModeType.MOUSE (4) instead of
 * HMD_FALLBACK (7, which turns the cursor into a head-gaze cursor!).
 *
 * Also disables hand ray, hand tracking preference, pinch confirmation, and
 * framework auto-transitions, backed by an instant ContentObserver anti-hijack
 * watchdog in AuraService.
 */
public final class HandGestureHelper {
    private static final String TAG = "AuraHacks.Hand";
    public static final int MODE_RAYCAST_HANDS = 1;
    public static final int MODE_MOUSE = 4;

    public static boolean isHandGesturesDisabled(Context ctx) {
        if (Prefs.getBool(ctx, Prefs.KEY_HAND_DISABLED, false)) {
            return true;
        }
        try {
            int mode = Settings.System.getInt(ctx.getContentResolver(), "input_pointer", MODE_RAYCAST_HANDS);
            int ray = Settings.System.getInt(ctx.getContentResolver(), "show_hand_ray", 1);
            return mode == MODE_MOUSE && ray == 0;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean setHandGesturesDisabled(Context ctx, boolean disable) {
        try {
            Prefs.putBool(ctx, Prefs.KEY_HAND_DISABLED, disable);
            Intent i = new Intent(ctx, AuraService.class);
            i.setAction(AuraService.ACTION_SET_HAND);
            i.putExtra(AuraService.EXTRA_DISABLE_HAND, disable);
            ctx.startForegroundService(i);
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "Failed to request hand gesture toggle via AuraService", t);
            return false;
        }
    }
}
