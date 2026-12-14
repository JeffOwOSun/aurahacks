package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.Color;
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
 * FrameLayout container so:
 *  1. SpaceFlinger's MIRROR_ACCESSIBILITY_OVERLAY (which mirrors one accessibility
 *     window at a time and auto-centers small sub-windows) ALWAYS renders Touchpad,
 *     Temple HUD, and optional Viewport Bounds simultaneously at exact FOV positions
 *     (Touchpad at the bottom of vision, Temple HUD at the top of vision).
 *  2. When ALL child layers are hidden, the container window is completely removed
 *     from WindowManager so MIRROR_ACCESSIBILITY_OVERLAY empties and cleanly re-anchors
 *     to the user's current 6DoF head position on the next touch!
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
    private boolean centerPosition = true;
    private float overlayAlpha = 0.58f;
    private int overlayYPct = 78;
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
        this.centerPosition = Prefs.getBool(this.appCtx, Prefs.KEY_OVERLAY_CENTER, true);
        this.overlayAlpha = Prefs.getInt(this.appCtx, Prefs.KEY_OVERLAY_ALPHA, 58) / 100f;
        this.overlayYPct = Prefs.getInt(this.appCtx, Prefs.KEY_OVERLAY_Y_PCT, 78);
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
        touchpadView.setCenterPosition(centerPosition);
        touchpadView.setBottomYPct(overlayYPct);
        touchpadView.setEdgeDeadzonePct(edgeDeadzonePct);
        touchpadView.setAirMouseState(Prefs.getBool(appCtx, Prefs.KEY_AIR_MOUSE, true));
        touchpadView.setOverlayConfig(overlayEnabled, true);
        touchpadView.setVisibility(View.INVISIBLE);
        rootContainer.addView(touchpadView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        templeHudView = new TempleHudView(appCtx);
        templeHudView.setAlpha(0.92f);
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

        // Use INVISIBLE instead of GONE so all 3 child views always retain 1920x1200 layout bounds!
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
            templeHudView.setAlpha(0.92f);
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

    public void detach() {
        main.post(() -> {
            main.removeCallbacks(hideTpRunnable);
            main.removeCallbacks(hideHudRunnable);
            tpVisible = false;
            hudVisible = false;
            removeRootWindow();
        });
    }

    public void updateOverlayConfig(boolean show, boolean always, boolean center, int alphaPct,
                                    int yPct, int edgeDzPct, boolean boundsOn) {
        main.post(() -> {
            this.overlayEnabled = show;
            this.alwaysVisible = always;
            this.centerPosition = center;
            this.overlayAlpha = clampAlpha(alphaPct / 100f);
            this.overlayYPct = Math.max(55, Math.min(96, yPct));
            this.edgeDeadzonePct = Math.max(0, Math.min(24, edgeDzPct));
            this.showBounds = boundsOn;

            if (rootContainer == null) initViews();
            touchpadView.setCenterPosition(center);
            touchpadView.setTargetAlpha(overlayAlpha);
            touchpadView.setBottomYPct(this.overlayYPct);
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
                touchpadView.showGesture(0, "触控板浮窗已就绪 ✓");
                touchpadView.setAlpha(overlayAlpha);
            }
            if (!alwaysVisible) {
                main.postDelayed(hideTpRunnable, 2800);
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
                main.postDelayed(hideTpRunnable, 1300);
            }
            if (touchpadView != null) {
                touchpadView.updateTouchFrame(state, dragging, lpPct, airOn, fingers);
                touchpadView.setAlpha(overlayAlpha);
            }
        });
    }

    public void showGesture(int gestId, String label) {
        main.post(() -> {
            if (!overlayEnabled) return;
            main.removeCallbacks(hideTpRunnable);
            tpVisible = true;
            syncWindowState();
            if (touchpadView != null) {
                touchpadView.showGesture(gestId, label);
                touchpadView.setAlpha(overlayAlpha);
            }
            if (!alwaysVisible) {
                main.postDelayed(hideTpRunnable, 1400);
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
                templeHudView.setAlpha(0.92f);
            }
            main.postDelayed(hideHudRunnable, 3400);
        });
    }

    public boolean canShowOverlay() {
        return (AuraAccessibilityService.getInstance() != null) || Settings.canDrawOverlays(appCtx);
    }

    public void showTempleBanner(String msg) {
        main.post(() -> {
            main.removeCallbacks(hideHudRunnable);
            hudVisible = true;
            syncWindowState();
            if (templeHudView != null) {
                templeHudView.showBanner(msg);
                templeHudView.setAlpha(0.92f);
            }
            main.postDelayed(hideHudRunnable, 2100);
        });
    }

    public void showHandMuteToast(boolean muted, boolean fromClap) {
        final String title = muted
                ? (fromClap ? "👏 手势追踪已关闭" : "✋ 手势追踪已关闭")
                : (fromClap ? "👏 手势追踪已开启" : "✋ 手势追踪已开启");
        final String subtitle = muted
                ? "再次双击拍手可恢复 · 仅保留触摸板 / 空鼠"
                : "手势射线与捏合交互已恢复";
        final int accent = muted
                ? Color.argb(225, 255, 183, 77)
                : Color.argb(225, 79, 224, 196);
        main.post(() -> {
            main.removeCallbacks(hideHudRunnable);
            hudVisible = true;
            syncWindowState();
            if (templeHudView != null) {
                templeHudView.showBanner(title, subtitle, accent, 2400L);
                templeHudView.setAlpha(0.95f);
            }
            main.postDelayed(hideHudRunnable, 2750L);
        });
    }
}
