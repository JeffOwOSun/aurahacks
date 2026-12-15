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
            Toast.makeText(this, getString(R.string.tile_hand_daemon_needed), Toast.LENGTH_SHORT).show();
        }
        boolean currentlyDisabled = HandGestureHelper.isHandGesturesDisabled(this);
        boolean nextDisable = !currentlyDisabled;
        boolean ok = HandGestureHelper.setHandGesturesDisabled(this, nextDisable);
        if (ok) {
            refreshTile(nextDisable);
            Toast.makeText(this,
                    getString(nextDisable ? R.string.tile_hand_toast_off : R.string.tile_hand_toast_on),
                    Toast.LENGTH_SHORT).show();
            handler.postDelayed(() -> refreshTile(HandGestureHelper.isHandGesturesDisabled(this)), 500);
        }
    }

    private void refreshTile(boolean disabled) {
        Tile tile = getQsTile();
        if (tile == null) return;
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_tile_hand));
        tile.setLabel(getString(disabled ? R.string.tile_hand_off : R.string.tile_hand_on));
        tile.setSubtitle(getString(disabled ? R.string.tile_hand_sub_off : R.string.tile_hand_sub_on));
        tile.setState(disabled ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
