package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;

import java.util.List;

/**
 * Manages click-through spatial floating HUD overlays on Android XR.
 *
 * Uses a SINGLE full-FOV (1920x1200) TYPE_ACCESSIBILITY_OVERLAY window hosting a
 * FrameLayout container so Touchpad indicator, HUD v1.5 circular rings / status banners,
 * and optional Viewport Bounds render simultaneously at exact FOV positions and release
 * cleanly when hidden so MIRROR_ACCESSIBILITY_OVERLAY re-anchors to current 6DoF head pose.
 */
public class OverlayManager {
    private static final String TAG = "AuraHacks.Overlay";
    private final Context appCtx;
    private final Handler main = new Handler(Looper.getMainLooper());

    private FrameLayout rootContainer;
    private TouchpadOverlayView touchpadView;
    private TempleHudView templeHudView;
    private ViewportBoundsOverlayView boundsView;

    private WindowManager activeWm;
    private boolean rootAttached = false;
    private boolean rootUsedA11y = false;

    private boolean overlayEnabled = true;
    private boolean alwaysVisible = false;
    private float overlayAlpha = 0.58f;
    private int overlayXPct = 50;
    private int overlayYPct = 82;
    private int edgeDeadzonePct = 10;
    private boolean showBounds = false;

    private boolean tpVisible = false;
    private boolean hudVisible = false;

    private final Runnable hideTpRunnable = () -> {
        if (!alwaysVisible) {
            tpVisible = false;
            syncWindowState();
        }
    };

    private final Runnable hideHudRunnable = () -> {
        hudVisible = false;
        syncWindowState();
    };

    public OverlayManager(Context ctx) {
        this.appCtx = ctx.getApplicationContext();
        this.overlayEnabled = Prefs.getBool(this.appCtx, Prefs.KEY_SHOW_OVERLAY, true);
        this.alwaysVisible = Prefs.getBool(this.appCtx, Prefs.KEY_OVERLAY_ALWAYS, false);
        int defaultX = Prefs.getBool(this.appCtx, Prefs.KEY_OVERLAY_CENTER, true) ? 50 : 82;
        this.overlayXPct = Prefs.getInt(this.appCtx, Prefs.KEY_OVERLAY_X_PCT, defaultX);
        this.overlayYPct = Prefs.getInt(this.appCtx, Prefs.KEY_OVERLAY_Y_PCT, 82);
        this.overlayAlpha = Prefs.getInt(this.appCtx, Prefs.KEY_OVERLAY_ALPHA, 58) / 100f;
        this.edgeDeadzonePct = Prefs.getInt(this.appCtx, Prefs.KEY_EDGE_DEADZONE, 10);
        this.showBounds = Prefs.getBool(this.appCtx, Prefs.KEY_SHOW_BOUNDS, false);
        this.tpVisible = this.overlayEnabled && this.alwaysVisible;
        main.post(this::initViews);
    }

    public static boolean isUsingHeadFollowLayer() {
        return AuraAccessibilityService.getInstance() != null;
    }

    private Context pickWindowContext() {
        AuraAccessibilityService a11y = AuraAccessibilityService.getInstance();
        return (a11y != null) ? a11y : appCtx;
    }

    private WindowManager.LayoutParams buildRootLayoutParams(boolean useA11y) {
        int type = useA11y
                ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY;
        int flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;

        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                type,
                flags,
                PixelFormat.TRANSLUCENT
        );
        lp.alpha = useA11y ? 1.0f : 0.79f;
        lp.gravity = Gravity.TOP | Gravity.START;
        return lp;
    }

    private void initViews() {
        if (rootContainer != null) return;
        rootContainer = new FrameLayout(appCtx);

        boundsView = new ViewportBoundsOverlayView(appCtx);
        boundsView.setAlpha(0.86f);
        boundsView.setVisibility(View.INVISIBLE);
        rootContainer.addView(boundsView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        touchpadView = new TouchpadOverlayView(appCtx);
        touchpadView.setTargetAlpha(clampAlpha(overlayAlpha));
        touchpadView.setPositionPct(overlayXPct, overlayYPct);
        touchpadView.setEdgeDeadzonePct(edgeDeadzonePct);
        touchpadView.setAirMouseState(Prefs.getBool(appCtx, Prefs.KEY_AIR_MOUSE, true));
        touchpadView.setOverlayConfig(overlayEnabled, true);
        touchpadView.setVisibility(View.INVISIBLE);
        rootContainer.addView(touchpadView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        templeHudView = new TempleHudView(appCtx);
        templeHudView.setAlpha(0.95f);
        templeHudView.setVisibility(View.INVISIBLE);
        rootContainer.addView(templeHudView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        syncWindowState();
    }

    private float clampAlpha(float a) {
        return Math.max(0.20f, Math.min(0.95f, a));
    }

    private void syncWindowState() {
        if (rootContainer == null) initViews();

        boolean showTp = overlayEnabled && (tpVisible || alwaysVisible);
        boolean showHud = hudVisible;
        boolean showBnd = showBounds;
        boolean anyVisible = showTp || showHud || showBnd;

        boundsView.setVisibility(showBnd ? View.VISIBLE : View.INVISIBLE);
        touchpadView.setVisibility(showTp ? View.VISIBLE : View.INVISIBLE);
        if (showTp) {
            touchpadView.animate().cancel();
            touchpadView.setAlpha(clampAlpha(overlayAlpha));
            touchpadView.invalidate();
        }
        templeHudView.setVisibility(showHud ? View.VISIBLE : View.INVISIBLE);
        if (showHud) {
            templeHudView.animate().cancel();
            templeHudView.setAlpha(0.95f);
            templeHudView.invalidate();
        }

        if (!anyVisible) {
            removeRootWindow();
            return;
        }

        boolean wantA11y = (AuraAccessibilityService.getInstance() != null);
        if (!wantA11y && !Settings.canDrawOverlays(appCtx)) return;

        if (rootAttached && rootUsedA11y != wantA11y) {
            removeRootWindow();
        }
        if (rootAttached) return;

        try {
            Context wctx = pickWindowContext();
            WindowManager wm = (WindowManager) wctx.getSystemService(Context.WINDOW_SERVICE);
            wm.addView(rootContainer, buildRootLayoutParams(wantA11y));
            activeWm = wm;
            rootAttached = true;
            rootUsedA11y = wantA11y;
            Log.i(TAG, "Attached unified HUD container via "
                    + (wantA11y ? "TYPE_ACCESSIBILITY_OVERLAY" : "TYPE_APPLICATION_OVERLAY")
                    + " (tp=" + showTp + ", hud=" + showHud + ", bounds=" + showBnd + ")");
        } catch (Throwable t) {
            Log.e(TAG, "addView(rootContainer) failed", t);
        }
    }

    private void removeRootWindow() {
        if (!rootAttached) return;
        try {
            if (activeWm != null && rootContainer != null) {
                activeWm.removeViewImmediate(rootContainer);
            }
        } catch (Throwable ignored) {}
        activeWm = null;
        rootAttached = false;
    }

    public void attachIfAllowed() {
        main.post(this::syncWindowState);
    }

    public void onAccessibilityStateChanged() {
        main.post(() -> {
            if (rootAttached) {
                removeRootWindow();
            }
            syncWindowState();
        });
    }

    public void onLocaleChanged() {
        main.post(() -> {
            if (touchpadView != null) touchpadView.invalidate();
            if (templeHudView != null) templeHudView.invalidate();
            if (boundsView != null) boundsView.invalidate();
        });
    }

    public void detach() {
        main.post(() -> {
            main.removeCallbacks(hideTpRunnable);
            main.removeCallbacks(hideHudRunnable);
            tpVisible = false;
            hudVisible = false;
            removeRootWindow();
        });
    }

    public void updateOverlayConfig(boolean show, boolean always, int xPct, int alphaPct,
                                    int yPct, int edgeDzPct, boolean boundsOn) {
        main.post(() -> {
            this.overlayEnabled = show;
            this.alwaysVisible = always;
            this.overlayXPct = Math.max(15, Math.min(85, xPct));
            this.overlayAlpha = clampAlpha(alphaPct / 100f);
            this.overlayYPct = Math.max(15, Math.min(92, yPct));
            this.edgeDeadzonePct = Math.max(0, Math.min(24, edgeDzPct));
            this.showBounds = boundsOn;

            if (rootContainer == null) initViews();
            touchpadView.setPositionPct(this.overlayXPct, this.overlayYPct);
            touchpadView.setTargetAlpha(overlayAlpha);
            touchpadView.setEdgeDeadzonePct(this.edgeDeadzonePct);
            touchpadView.setOverlayConfig(show, always);

            main.removeCallbacks(hideTpRunnable);
            if (!show) {
                tpVisible = false;
            } else if (always) {
                tpVisible = true;
            }
            syncWindowState();
        });
    }

    public void updateAirMouseVisual(boolean on) {
        main.post(() -> {
            if (touchpadView != null) {
                touchpadView.setAirMouseState(on);
            }
        });
    }

    public void updateInputV2Visual(boolean v2, boolean rightHanded, boolean walkSleeping) {
        main.post(() -> {
            if (touchpadView != null) {
                touchpadView.setInputV2Config(v2, rightHanded);
                touchpadView.setWalkSleeping(walkSleeping);
            }
        });
    }

    public void updateViewportBounds(int cx, int cy, int vpW, int vpH, int clampMask, boolean clampOn) {
        main.post(() -> {
            if (!showBounds) return;
            if (rootContainer == null) initViews();
            boundsView.updateState(cx, cy, vpW, vpH, clampMask, clampOn);
            syncWindowState();
        });
    }

    public void previewTouchpad() {
        main.post(() -> {
            if (!overlayEnabled) return;
            main.removeCallbacks(hideTpRunnable);
            tpVisible = true;
            syncWindowState();
            if (touchpadView != null) {
                touchpadView.showGesture(0, appCtx.getString(R.string.toast_pad_ready));
                touchpadView.setAlpha(overlayAlpha);
            }
            if (!alwaysVisible) {
                main.postDelayed(hideTpRunnable, 2800L);
            }
        });
    }

    public void updateTouchFrame(int state, boolean dragging, int lpPct, boolean airOn, List<TouchpadOverlayView.Finger> fingers) {
        main.post(() -> {
            if (!overlayEnabled) return;
            main.removeCallbacks(hideTpRunnable);
            if (!fingers.isEmpty()) {
                tpVisible = true;
                syncWindowState();
            } else if (!alwaysVisible) {
                main.postDelayed(hideTpRunnable, 1300L);
            }
            if (touchpadView != null) {
                touchpadView.updateTouchFrame(state, dragging, lpPct, airOn, fingers);
                touchpadView.setAlpha(overlayAlpha);
            }
        });
    }

    public void showGesture(int gestId, String rawLabel) {
        final String localized = UiLabels.formatGestureLabel(gestId, rawLabel, LocaleHelper.getActiveLocale(appCtx));
        main.post(() -> {
            if (!overlayEnabled) return;
            main.removeCallbacks(hideTpRunnable);
            tpVisible = true;
            syncWindowState();
            if (touchpadView != null) {
                touchpadView.showGesture(gestId, localized);
                touchpadView.setAlpha(overlayAlpha);
            }
            if (!alwaysVisible) {
                main.postDelayed(hideTpRunnable, 1400L);
            }
        });
    }

    public boolean isTempleHudVisible() {
        return hudVisible;
    }

    public void showTempleHud(int mode, int brightPct, int dimIdx, int dimLvls, int volPct) {
        main.post(() -> {
            main.removeCallbacks(hideHudRunnable);
            hudVisible = true;
            syncWindowState();
            if (templeHudView != null) {
                templeHudView.showHud(mode, brightPct, dimIdx, dimLvls, volPct);
                templeHudView.setAlpha(0.95f);
            }
            main.postDelayed(hideHudRunnable, 3400L);
        });
    }

    public boolean canShowOverlay() {
        return (AuraAccessibilityService.getInstance() != null) || Settings.canDrawOverlays(appCtx);
    }

    public void showTempleBanner(String msg) {
        showTempleBanner(msg, "", R.drawable.ic_hud_pointer, TempleHudView.ACCENT_SKY);
    }

    public void showTempleBanner(String title, String subtitle, int iconRes, int accentColor) {
        main.post(() -> {
            main.removeCallbacks(hideHudRunnable);
            hudVisible = true;
            syncWindowState();
            if (templeHudView != null) {
                templeHudView.showBanner(title, subtitle, iconRes, accentColor, 2200L);
                templeHudView.setAlpha(0.95f);
            }
            main.postDelayed(hideHudRunnable, 2500L);
        });
    }

    public void showHandMuteToast(boolean muted, boolean fromClap) {
        final String title = appCtx.getString(
                muted ? R.string.toast_hand_muted_title : R.string.toast_hand_resumed_title);
        final String subtitle = appCtx.getString(
                muted ? R.string.toast_hand_muted_sub : R.string.toast_hand_resumed_sub);
        final int iconRes = muted ? R.drawable.ic_hud_hand_off : R.drawable.ic_hud_hand_on;
        final int accent = muted ? TempleHudView.ACCENT_CORAL : TempleHudView.ACCENT_GREEN;
        main.post(() -> {
            main.removeCallbacks(hideHudRunnable);
            hudVisible = true;
            syncWindowState();
            if (templeHudView != null) {
                templeHudView.showBanner(title, subtitle, iconRes, accent, 2400L);
                templeHudView.setAlpha(0.95f);
            }
            main.postDelayed(hideHudRunnable, 2750L);
        });
    }
}
