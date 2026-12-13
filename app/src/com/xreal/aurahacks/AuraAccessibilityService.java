package com.xreal.aurahacks;

import android.accessibilityservice.AccessibilityService;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/**
 * Minimal zero-overhead AccessibilityService used exclusively to host
 * TYPE_ACCESSIBILITY_OVERLAY (2032) spatial HUD windows.
 *
 * On Android XR (XREAL Aura), MIRROR_APPLICATION_OVERLAY (2038) is world-locked
 * with no head-follow and horizon-clamped (maxHeadDownDegrees=5 deg), whereas
 * MIRROR_ACCESSIBILITY_OVERLAY (2032) renders at 0.68m with followModeFlags=1
 * so both the Touchpad Visualizer and XREAL 3-Mode Temple HUD stay right in
 * front of the user's gaze at all times.
 */
public class AuraAccessibilityService extends AccessibilityService {
    private static final String TAG = "AuraHacks.A11y";
    private static volatile AuraAccessibilityService instance;
    public static volatile Runnable onConnectionChanged;

    public static AuraAccessibilityService getInstance() {
        return instance;
    }

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Log.i(TAG, "AuraAccessibilityService connected (MIRROR_ACCESSIBILITY_OVERLAY ready)");
        Runnable cb = onConnectionChanged;
        if (cb != null) cb.run();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        // Intentionally empty: zero event subscription, zero overhead.
    }

    @Override
    public void onInterrupt() {
        // No-op.
    }

    @Override
    public void onDestroy() {
        if (instance == this) instance = null;
        Log.i(TAG, "AuraAccessibilityService disconnected");
        Runnable cb = onConnectionChanged;
        if (cb != null) cb.run();
        super.onDestroy();
    }
}
