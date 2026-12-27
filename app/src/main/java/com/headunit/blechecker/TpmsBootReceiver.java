package com.headunit.blechecker;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Starts TPMS background monitoring automatically when the car headunit boots
 * if the user has enabled "Auto Start on Boot".
 */
public class TpmsBootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        TpmsStore store = TpmsStore.getInstance(context);
        store.load();
        if (store.alertsMutedUntilBoot) {
            store.setAlertsMutedUntilBoot(false);
        }
        if (store.autoStartOnBoot) {
            TpmsMonitorService.startMonitoring(context);
        }
    }
}
