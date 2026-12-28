package eu.chainfire.supersu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Starts the WLAN file transfer & DLNA cast background service on boot.
 */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        if (HomeIntegration.enabled(context)) {
            PendingResult pending = goAsync();
            Context app = context.getApplicationContext();
            new Thread(() -> {
                try { HomeIntegration.boot(app); }
                finally { pending.finish(); }
            }, "HomeSelection").start();
        }
        PerfOptimizer.applyBootOptimizationsAsync(context);
        if (!UiTheme.isAutoStartEnabled(context)) {
            return;
        }
        Intent svc = new Intent(context, TvManagerService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(svc);
        } else {
            context.startService(svc);
        }
    }
}
