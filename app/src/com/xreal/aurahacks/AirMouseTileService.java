package com.xreal.aurahacks;

import android.content.Intent;
import android.graphics.drawable.Icon;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/**
 * Quick Settings Tile: One-tap toggle for Puck Air Mouse & Custom Touchpad.
 */
public class AirMouseTileService extends TileService {

    @Override
    public void onStartListening() {
        super.onStartListening();
        refreshTile();
    }

    @Override
    public void onClick() {
        super.onClick();
        boolean cur = Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true);
        boolean next = !cur;
        Prefs.putBool(this, Prefs.KEY_AIR_MOUSE, next);
        Prefs.putBool(this, Prefs.KEY_CUSTOM_PAD, next);
        Intent i = new Intent(this, AuraService.class);
        i.setAction(AuraService.ACTION_SYNC_CONFIG);
        startForegroundService(i);
        Toast.makeText(this, next ? "空鼠与增强触控板已开启" : "已恢复原生触控板", Toast.LENGTH_SHORT).show();
        refreshTile();
    }

    private void refreshTile() {
        Tile tile = getQsTile();
        if (tile == null) return;
        boolean on = Prefs.getBool(this, Prefs.KEY_AIR_MOUSE, true);
        tile.setIcon(Icon.createWithResource(this, R.drawable.ic_tile_airmouse));
        tile.setLabel("空鼠增强");
        tile.setSubtitle(on ? "三轴空鼠+自定义" : "原生模式");
        tile.setState(on ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        tile.updateTile();
    }
}
