package com.saif.earpiece;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

public final class StopReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        try {
            if (RouteService.ACTION_PAUSE.equals(action)) {
                context.startForegroundService(new Intent(context, RouteService.class)
                        .setAction(RouteService.ACTION_PAUSE)
                        .putExtra(RouteService.EXTRA_PAUSE_MS, 120000L));
                return;
            }
        } catch (Throwable t) {
        }
        try {
            context.stopService(new Intent(context, RouteService.class));
        } catch (Throwable t) {
        }
    }
}
