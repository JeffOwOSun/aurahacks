package com.xreal.aurahacks;

import android.content.Context;
import android.graphics.PixelFormat;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;

/**
 * Interactive translucent floating overlay host (TYPE_APPLICATION_OVERLAY) for CurvedPanelSheet.
 * Used as a direct overlay panel (does not switch away from active Home Space windows) when launched
 * from MainActivity, via ADB/service intent, or as fallback from Quick Settings TileService.
 */
public final class CurvedPanelOverlayHost {
    private static final String TAG = "AuraHacks.CurveOverlay";

    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private View overlayView;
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

    public void show() {
        main.post(() -> {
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
                    public void onRefreshRequested() {
                        AuraService.requestPanelState(ctx);
                    }

                    @Override
                    public void onCloseRequested() {
                        hide();
                    }
                });
                overlayView = sheet.buildView();

                WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                        dp(470),
                        WindowManager.LayoutParams.WRAP_CONTENT,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
                                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                        PixelFormat.TRANSLUCENT
                );
                lp.gravity = Gravity.CENTER;
                lp.dimAmount = 0.0f;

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
                Log.i(TAG, "Attached translucent CurvedPanelOverlayHost");
            } catch (Throwable t) {
                Log.e(TAG, "Failed to attach CurvedPanelOverlayHost", t);
                hide();
            }
        });
    }

    public void hide() {
        main.post(() -> {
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
            sheet = null;
            wm = null;
        });
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, ctx.getResources().getDisplayMetrics()));
    }
}
