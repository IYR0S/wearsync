package com.qinchat.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Restarts VoicemailMonitorService automatically on device boot so incoming MWI / relay checks
 * continue working seamlessly.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent != null && Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            VoicemailMonitorService.ensureRunning(context);
        }
    }
}
