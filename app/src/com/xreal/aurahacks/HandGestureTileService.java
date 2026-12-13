package com.xreal.aurahacks;

import android.graphics.drawable.Icon;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/**
 * Quick Settings Tile: One-tap toggle to disable/enable hand tracking gestures.
 * Active state = Hand gestures DISABLED (safe for folding laundry / watching videos!).
 */
public class HandGestureTileService extends TileService {

    private final Handler handler = new Handler(Looper.getMainLooper());

    @Override
    public void onStartListening() {
        super.onStartListening();
        refreshTile(HandGestureHelper.isHandGesturesDisabled(this));
    }

    @Override
    public void onClick() {
        super.onClick();
        if (!AuraService.isDaemonConnected) {
            Toast.makeText(this, "请先确保 aura_inputd 守护进程已启动", Toast.LENGTH_SHORT).show();
        }
        boolean currentlyDisabled = HandGestureHelper.isHandGesturesDisabled(this);
        boolean nextDisable = !currentlyDisabled;
        boolean ok = HandGestureHelper.setHandGesturesDisabled(this, nextDisable);
        if (ok) {
            refreshTile(nextDisable);
            Toast.makeText(this,
                    nextDisable ? "手势已关闭 · 锁定空鼠/触控模式" : "手势识别已恢复",
                    Toast.LENGTH_SHORT).show();
            handler.postDelayed(() -> refreshTile(HandGestureHelper.isHandGesturesDisabled(this)), 500);
        }
    }

    private void refreshTile(boolean disabled) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_tile_hand));
        tile.setLabel(disabled ? "手势已关" : "手势已开");
        tile.setSubtitle(disabled ? "空鼠锁定防误触" : "点击关闭手势");
        tile.setState(disabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
