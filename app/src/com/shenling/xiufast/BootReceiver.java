package com.shenling.xiufast;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.VpnService;
import android.os.Build;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        if (!CoreConfig.prefs(context).getBoolean("boot_start", false)) return;
        if (VpnService.prepare(context) != null) return;
        if (!CoreConfig.writeConfig(context)) return;
        Intent i = new Intent(context, BoxVpnService.class);
        if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i);
        else context.startService(i);
    }
}
