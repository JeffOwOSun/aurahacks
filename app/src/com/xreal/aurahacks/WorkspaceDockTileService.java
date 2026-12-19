package com.xreal.aurahacks;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Android XR Quick Settings Tile that launches the Near Body-Anchored Workspace Control Dock
 * in one tap for Spatial Window Tiling and Follow Mode management.
 */
public class WorkspaceDockTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        updateTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        AuraService.sendRingCmd(this, "SHOW", 0);
        updateTile();
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        int ringCount = AuraService.getActiveRingCount();
        int followCount = AuraService.getActiveFollowCount();
        int active = Math.max(ringCount, followCount);
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_xr_dock));
        tile.setLabel(getString(R.string.snap_ring_en_title));
        tile.setSubtitle(ringCount > 0
                ? getString(R.string.dock_tiled_count, ringCount)
                : getString(R.string.snap_btn_preview_ring));
        tile.setState(active > 0 ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
