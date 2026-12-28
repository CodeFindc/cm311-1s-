package eu.chainfire.supersu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Receives native access audit broadcasts sent by SuperSU v2.04 (/system/bin/su).
 */
public class NativeAccessReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context context, Intent intent) {
        if (intent == null || context == null) {
            return;
        }
        final String appName = intent.getStringExtra("su_appname");
        final int fromUid = intent.getIntExtra("su_fromuid", -1);
        final int access = intent.getIntExtra("su_access", RootPolicyManager.ACCESS_DENY);
        final String cmd = intent.getStringExtra("su_cmd");
        final Context appCtx = context.getApplicationContext() != null ? context.getApplicationContext() : context;
        final PendingResult pending = goAsync();

        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    RootPolicyManager.appendAuditLog(appCtx, appName, fromUid, access, cmd);
                    Intent notify = new Intent(RootPolicyManager.ACTION_AUDIT_UPDATED);
                    notify.setPackage(appCtx.getPackageName());
                    appCtx.sendBroadcast(notify);
                } finally {
                    if (pending != null) {
                        pending.finish();
                    }
                }
            }
        }, "SuAuditWriter");
        worker.setDaemon(true);
        worker.start();
    }
}
