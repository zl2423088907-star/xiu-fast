package com.shenling.xiufast;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

public class FastTileService extends TileService {
    @Override
    public void onStartListening() {
        updateTile();
    }

    private void updateTile() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setState(BoxVpnService.connState != 0 ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        t.setLabel("xiu fast");
        if (Build.VERSION.SDK_INT >= 29) t.setSubtitle(BoxVpnService.status);
        t.updateTile();
    }

    @Override
    public void onClick() {
        if (BoxVpnService.connState == 3) { updateTile(); return; }
        if (BoxVpnService.running || BoxVpnService.starting) {
            Intent i = new Intent(this, BoxVpnService.class).setAction("STOP");
            startService(i);
        } else {
            if (VpnService.prepare(this) != null || !CoreConfig.writeConfig(this)) {
                Intent i = new Intent(this, MainActivity.class);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivityAndCollapse(i);
                return;
            }
            Intent i = new Intent(this, BoxVpnService.class);
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        }
        updateTile();
    }
}

