package com.xreal.aurahacks;

import android.app.Dialog;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.util.DisplayMetrics;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;

import java.util.Locale;

/**
 * Android XR SystemUI Quick Settings Tile:
 *  - Shows live wrap strength & supersampling sharpness in Quick Settings.
 *  - Tap opens a movable translucent dark-glass floating sheet offset from center vision
 *    (persisted x/y position, zero app switching).
 */
public class CurvedPanelTileService extends TileService {
    private static final String TAG = "AuraHacks.CurveTile";

    public static void requestRefresh(Context ctx) {
        try {
            TileService.requestListeningState(ctx, new ComponentName(ctx, CurvedPanelTileService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public void onStartListening() {
        super.onStartListening();
        ensureServiceAndRefresh();
        refreshTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        ensureServiceAndRefresh();

        try {
            showSystemQsDialog();
        } catch (Throwable t) {
            Log.w(TAG, "showDialog failed on this XR build; falling back to floating overlay", t);
            Intent i = new Intent(this, AuraService.class);
            i.setAction(AuraService.ACTION_SHOW_CURVE_PANEL);
            startForegroundService(i);
        }
    }

    private void showSystemQsDialog() {
        final Dialog dialog = new Dialog(this, android.R.style.Theme_DeviceDefault_Dialog_NoActionBar);
        final CurvedPanelSheet[] sheetRef = new CurvedPanelSheet[1];
        final Runnable listener = () -> {
            CurvedPanelSheet s = sheetRef[0];
            if (s != null) s.bindState(AuraService.latestPanelState);
            refreshTile();
        };

        CurvedPanelSheet sheet = new CurvedPanelSheet(this, new CurvedPanelSheet.Actions() {
            @Override
            public void onGlobalChanged(int strengthPct, float minAspect, float supersample) {
                AuraService.sendPanelGlobal(CurvedPanelTileService.this, strengthPct, minAspect, supersample);
                refreshTile();
            }

            @Override
            public void onOverrideChanged(String key, int overrideVal) {
                AuraService.sendPanelOverride(CurvedPanelTileService.this, key, overrideVal);
            }

            @Override
            public void onFollowModeChanged(int taskId, int mode) {
                AuraService.sendFollowMode(CurvedPanelTileService.this, taskId, mode);
            }

            @Override
            public void onRefreshRequested() {
                AuraService.requestPanelState(CurvedPanelTileService.this);
            }

            @Override
            public void onCloseRequested() {
                try { dialog.dismiss(); } catch (Throwable ignored) {}
            }
        });
        sheetRef[0] = sheet;

        final int sheetW = dp(470);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        final int screenW = (dm != null && dm.widthPixels > 0) ? dm.widthPixels : 1920;
        final int screenH = (dm != null && dm.heightPixels > 0) ? dm.heightPixels : 1200;
        final int defX = Math.max(dp(16), screenW - sheetW - dp(56));
        final int defY = Math.max(dp(24), Math.round(screenH * 0.20f));
        final int maxX = Math.max(dp(16), screenW - sheetW - dp(16));
        final int maxY = Math.max(dp(24), screenH - dp(320));

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(sheet.buildView());
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d -> {
            AuraService.removePanelListener(listener);
            refreshTile();
        });

        final Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            int savedX = Prefs.getInt(this, Prefs.KEY_CURVED_SHEET_X, -1);
            int savedY = Prefs.getInt(this, Prefs.KEY_CURVED_SHEET_Y, -1);
            lp.dimAmount = 0.0f;
            lp.width = sheetW;
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.TOP | Gravity.START;
            lp.x = Math.max(dp(16), Math.min(maxX, savedX >= 0 ? savedX : defX));
            lp.y = Math.max(dp(24), Math.min(maxY, savedY >= 0 ? savedY : defY));
            w.setAttributes(lp);

            sheet.setDragHandler(new CurvedPanelSheet.DragHandler() {
                @Override
                public void onDragDelta(int dx, int dy) {
                    WindowManager.LayoutParams cur = w.getAttributes();
                    cur.x = Math.max(dp(16), Math.min(maxX, cur.x + dx));
                    cur.y = Math.max(dp(24), Math.min(maxY, cur.y + dy));
                    w.setAttributes(cur);
                }

                @Override
                public void onDragEnd() {
                    WindowManager.LayoutParams cur = w.getAttributes();
                    Prefs.putInt(CurvedPanelTileService.this, Prefs.KEY_CURVED_SHEET_X, cur.x);
                    Prefs.putInt(CurvedPanelTileService.this, Prefs.KEY_CURVED_SHEET_Y, cur.y);
                }

                @Override
                public void onResetPosition() {
                    WindowManager.LayoutParams cur = w.getAttributes();
                    cur.x = Math.max(dp(16), Math.min(maxX, defX));
                    cur.y = Math.max(dp(24), Math.min(maxY, defY));
                    Prefs.putInt(CurvedPanelTileService.this, Prefs.KEY_CURVED_SHEET_X, -1);
                    Prefs.putInt(CurvedPanelTileService.this, Prefs.KEY_CURVED_SHEET_Y, -1);
                    w.setAttributes(cur);
                }
            });
        }

        AuraService.addPanelListener(listener);
        AuraService.requestPanelState(this);
        showDialog(dialog);
    }

    private void ensureServiceAndRefresh() {
        try {
            Intent i = new Intent(this, AuraService.class);
            i.setAction(AuraService.ACTION_PANEL_GET);
            startForegroundService(i);
        } catch (Throwable ignored) {}
    }

    private void refreshTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        PanelState st = AuraService.latestPanelState;
        int str = (st != null) ? st.strengthPct : Prefs.getInt(this, Prefs.KEY_CURVE_STRENGTH, 85);
        float ss = (st != null) ? st.supersample : Prefs.getFloat(this, Prefs.KEY_PANEL_SUPERSAMPLE, 2.0f);
        int ov = (st != null) ? st.savedRules.size() : 0;
        String curveLabel = (str <= 0) ? getString(R.string.tile_curved_flat) : (str + "%");
        String ssLabel = String.format(Locale.US, "%.1f×", ss);
        String sub = (ov > 0)
                ? getString(R.string.tile_curved_overrides, curveLabel, ssLabel, ov)
                : getString(R.string.tile_curved_simple, curveLabel, ssLabel);

        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_tile_curve));
        tile.setLabel(getString(R.string.tile_curved_label));
        tile.setSubtitle(sub);
        tile.setState((str > 0 || ss > 1.05f) ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
