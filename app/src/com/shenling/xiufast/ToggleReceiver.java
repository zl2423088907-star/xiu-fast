package com.shenling.xiufast;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;

/**
 * Widget toggle entry. Non-exported: only this app's PendingIntent can
 * reach it. Replaces the old MainActivity TOGGLE_CONNECT intent, which
 * onCreate replayed after rotation/process recreation (auto-disconnect)
 * and any app could forge.
 */
public class ToggleReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (BoxVpnService.connState == 3) return; // stop/restart in flight
        if (BoxVpnService.running || BoxVpnService.starting) {
            Intent i = new Intent(context, BoxVpnService.class).setAction("STOP");
            context.startService(i);
            return;
        }
        if (VpnService.prepare(context) != null || !CoreConfig.writeConfig(context)) {
            Intent i = new Intent(context, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            context.startActivity(i);
            return;
        }
        Intent i = new Intent(context, BoxVpnService.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i);
        else context.startService(i);
    }
}
