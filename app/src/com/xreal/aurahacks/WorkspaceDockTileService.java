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
        Intent launch = new Intent(this, WorkspaceDockActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        PendingIntent pi = PendingIntent.getActivity(
                this,
                2025,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
        );
        try {
            startActivityAndCollapse(pi);
        } catch (Throwable ignored) {}
    }

    private void updateTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        int followCount = AuraService.getActiveFollowCount();
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_xr_dock));
        tile.setLabel(getString(R.string.tile_dock_label));
        tile.setSubtitle(followCount > 0
                ? getString(R.string.dock_tiled_count, AuraService.lastTiledCount > 0 ? AuraService.lastTiledCount : followCount)
                : getString(R.string.tile_dock_sub));
        tile.setState(followCount > 0 ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
