package com.aissistant.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Handles inline pairing replies and action buttons from the Wireless Debugging
 * setup notification while AI-ssistant runs behind Developer Options.
 */
public final class WirelessAdbReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        PendingResult pr = goAsync();
        WirelessAdbHelper.get().handleNotificationIntent(context, intent, pr);
    }
}
