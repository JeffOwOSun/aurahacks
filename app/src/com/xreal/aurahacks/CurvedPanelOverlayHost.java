package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * Interactive translucent, freely movable floating overlay host (TYPE_APPLICATION_OVERLAY)
 * for CurvedPanelSheet.
 *
 * Defaults to a comfortable right-offset placement (never blocking the center of vision!)
 * and persists user-dragged (x, y) coordinates clamped cleanly within screen bounds.
 */
public final class CurvedPanelOverlayHost {
    private static final String TAG = "AuraHacks.CurveOverlay";

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View overlayView;
    private WindowManager.LayoutParams layoutParams;
    private CurvedPanelSheet sheet;
    private Runnable stateListener;
    private boolean attached = false;

    public CurvedPanelOverlayHost(Context ctx) {
        this.ctx = ctx.getApplicationContext();
    }

    public boolean isShowing() {
        return attached;
    }

    public void toggle() {
        main.post(() -> {
            if (attached) hide();
            else show();
        });
    }

    public void refreshLocale() {
        main.post(() -> {
            if (attached) {
                hideInternal();
                showInternal();
            }
        });
    }

    public void show() {
        main.post(this::showInternal);
    }

    private void showInternal() {
        if (attached) {
            if (sheet != null) sheet.bindState(AuraService.latestPanelState);
            AuraService.requestPanelState(ctx);
            return;
        }
        if (!Settings.canDrawOverlays(ctx)) {
            Log.w(TAG, "SYSTEM_ALERT_WINDOW not granted; cannot attach curved panel overlay");
            return;
        }
        try {
            wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            sheet = new CurvedPanelSheet(ctx, new CurvedPanelSheet.Actions() {
                @Override
                public void onGlobalChanged(int strengthPct, float minAspect, float supersample) {
                    AuraService.sendPanelGlobal(ctx, strengthPct, minAspect, supersample);
                }

                @Override
                public void onOverrideChanged(String key, int overrideVal) {
                    AuraService.sendPanelOverride(ctx, key, overrideVal);
                }

                @Override
                public void onFollowModeChanged(int taskId, int mode) {
                    AuraService.sendFollowMode(ctx, taskId, mode);
                }

                @Override
                public void onRefreshRequested() {
                    AuraService.requestPanelState(ctx);
                }

                @Override
                public void onCloseRequested() {
                    hide();
                }
            });

            final int sheetW = dp(470);
            final int[] defPos = computeDefaultOffset(sheetW);
            int savedX = Prefs.getInt(ctx, Prefs.KEY_CURVED_SHEET_X, -1);
            int savedY = Prefs.getInt(ctx, Prefs.KEY_CURVED_SHEET_Y, -1);

            WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                    sheetW,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                            | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                            | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                    PixelFormat.TRANSLUCENT
            );
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = clampX(savedX >= 0 ? savedX : defPos[0], sheetW);
            lp.y = clampY(savedY >= 0 ? savedY : defPos[1], dp(440));
            lp.dimAmount = 0.0f;
            layoutParams = lp;

            sheet.setDragHandler(new CurvedPanelSheet.DragHandler() {
                @Override
                public void onDragDelta(int dx, int dy) {
                    if (!attached || wm == null || overlayView == null || layoutParams == null) return;
                    int curH = Math.max(dp(300), overlayView.getHeight());
                    layoutParams.x = clampX(layoutParams.x + dx, sheetW);
                    layoutParams.y = clampY(layoutParams.y + dy, curH);
                    try {
                        wm.updateViewLayout(overlayView, layoutParams);
                    } catch (Throwable ignored) {}
                }

                @Override
                public void onDragEnd() {
                    if (layoutParams == null) return;
                    Prefs.putInt(ctx, Prefs.KEY_CURVED_SHEET_X, layoutParams.x);
                    Prefs.putInt(ctx, Prefs.KEY_CURVED_SHEET_Y, layoutParams.y);
                }

                @Override
                public void onResetPosition() {
                    if (!attached || wm == null || overlayView == null || layoutParams == null) return;
                    int[] d = computeDefaultOffset(sheetW);
                    layoutParams.x = d[0];
                    layoutParams.y = d[1];
                    Prefs.putInt(ctx, Prefs.KEY_CURVED_SHEET_X, -1);
                    Prefs.putInt(ctx, Prefs.KEY_CURVED_SHEET_Y, -1);
                    try {
                        wm.updateViewLayout(overlayView, layoutParams);
                    } catch (Throwable ignored) {}
                }
            });

            overlayView = sheet.buildView();
            overlayView.setOnTouchListener((v, ev) -> {
                if (ev.getAction() == MotionEvent.ACTION_OUTSIDE) {
                    hide();
                    return true;
                }
                return false;
            });

            stateListener = () -> {
                if (sheet != null) sheet.bindState(AuraService.latestPanelState);
            };
            AuraService.addPanelListener(stateListener);
            wm.addView(overlayView, lp);
            attached = true;
            AuraService.requestPanelState(ctx);
            Log.i(TAG, "Attached movable CurvedPanelOverlayHost at (" + lp.x + "," + lp.y + ")");
        } catch (Throwable t) {
            Log.e(TAG, "Failed to attach CurvedPanelOverlayHost", t);
            hideInternal();
        }
    }

    public void hide() {
        main.post(this::hideInternal);
    }

    private void hideInternal() {
        if (stateListener != null) {
            AuraService.removePanelListener(stateListener);
            stateListener = null;
        }
        if (attached && wm != null && overlayView != null) {
            try {
                wm.removeViewImmediate(overlayView);
            } catch (Throwable ignored) {}
        }
        attached = false;
        overlayView = null;
        layoutParams = null;
        sheet = null;
        wm = null;
    }

    private int[] screenSize() {
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        int sw = (dm != null && dm.widthPixels > 0) ? dm.widthPixels : 1920;
        int sh = (dm != null && dm.heightPixels > 0) ? dm.heightPixels : 1200;
        return new int[]{ sw, sh };
    }

    private int[] computeDefaultOffset(int sheetW) {
        int[] ss = screenSize();
        // Lower-right / right-periphery placement so center of vision stays completely clear
        int x = Math.max(dp(20), ss[0] - sheetW - dp(56));
        int y = Math.max(dp(48), Math.round(ss[1] * 0.20f));
        return new int[]{ clampX(x, sheetW), clampY(y, dp(440)) };
    }

    private int clampX(int x, int sheetW) {
        int[] ss = screenSize();
        int minX = dp(16);
        int maxX = Math.max(minX, ss[0] - sheetW - dp(16));
        return Math.max(minX, Math.min(maxX, x));
    }

    private int clampY(int y, int sheetH) {
        int[] ss = screenSize();
        int minY = dp(24);
        int maxY = Math.max(minY, ss[1] - Math.min(sheetH, ss[1] - dp(80)) - dp(24));
        return Math.max(minY, Math.min(maxY, y));
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }
}
