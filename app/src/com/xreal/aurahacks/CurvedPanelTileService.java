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
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Window;
import android.view.WindowManager;

/**
 * Android XR SystemUI Quick Settings Tile:
 *  - Shows live wrap strength & supersampling sharpness in Quick Settings alongside Wi-Fi / BT / Recenter.
 *  - Tap opens a translucent frosted-glass floating overlay sheet directly over Home Space
 *    (zero app switching) with live 0%~150% wrap slider, per-window overrides, and 4K supersampling.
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

        // Present translucent floating panel without switching away from the user's current Home Space apps.
        // Prefer TileService.showDialog() (native SystemUI QS floating panel); fallback cleanly to AuraService overlay.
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
            public void onRefreshRequested() {
                AuraService.requestPanelState(CurvedPanelTileService.this);
            }

            @Override
            public void onCloseRequested() {
                try { dialog.dismiss(); } catch (Throwable ignored) {}
            }
        });
        sheetRef[0] = sheet;

        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        dialog.setContentView(sheet.buildView());
        dialog.setCanceledOnTouchOutside(true);
        dialog.setOnDismissListener(d -> {
            AuraService.removePanelListener(listener);
            refreshTile();
        });

        Window w = dialog.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            WindowManager.LayoutParams lp = w.getAttributes();
            lp.dimAmount = 0.0f;
            lp.width = dp(470);
            lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
            lp.gravity = Gravity.CENTER;
            w.setAttributes(lp);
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
        String sub = (st != null) ? st.tileSubtitle()
                : ((str <= 0 ? "平面" : (str + "%")) + " · " + String.format(java.util.Locale.US, "%.1f×", ss));

        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_tile_curve));
        tile.setLabel("曲面与锐度");
        tile.setSubtitle(sub);
        tile.setState((str > 0 || ss > 1.05f) ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
