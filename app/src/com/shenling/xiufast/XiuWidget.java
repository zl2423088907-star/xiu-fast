package com.shenling.xiufast;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.widget.RemoteViews;

/** Home-screen widget: connection state + current node, tap to toggle. */
public class XiuWidget extends AppWidgetProvider {
    @Override
    public void onUpdate(Context context, AppWidgetManager manager, int[] appWidgetIds) {
        for (int id : appWidgetIds) {
            manager.updateAppWidget(id, buildViews(context));
        }
    }

    private RemoteViews buildViews(Context context) {
        SharedPreferences prefs = context.getSharedPreferences("xiufast", Context.MODE_PRIVATE);
        boolean running = BoxVpnService.connState == 2 || BoxVpnService.connState == 1;
        String node = prefs.getString("selected_name", "");
        RemoteViews views = new RemoteViews(context.getPackageName(), R.layout.widget_xiu);
        views.setTextViewText(R.id.widget_status, running ? "已连接" : "未连接");
        views.setTextViewText(R.id.widget_node, node.length() > 0 ? node : "还没有节点");
        views.setTextViewText(R.id.widget_action, running ? "点按断开" : "点按连接");
        // non-exported receiver: no intent replay on Activity recreation,
        // no other app can forge a toggle
        Intent intent = new Intent(context, ToggleReceiver.class);
        intent.setAction("com.shenling.xiufast.TOGGLE_CONNECT");
        PendingIntent pi = PendingIntent.getBroadcast(context, 7, intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        views.setOnClickPendingIntent(R.id.widget_root, pi);
        return views;
    }

    public static void updateAll(Context context) {
        try {
            AppWidgetManager manager = AppWidgetManager.getInstance(context);
            int[] ids = manager.getAppWidgetIds(new ComponentName(context, XiuWidget.class));
            XiuWidget widget = new XiuWidget();
            for (int id : ids) {
                manager.updateAppWidget(id, widget.buildViews(context));
            }
        } catch (Exception ignored) {}
    }
}
