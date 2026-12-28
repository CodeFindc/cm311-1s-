package eu.chainfire.supersu;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;

/**
 * Automatically compiles newly installed or updated apps with ART AOT 'speed' mode
 * in the background so fresh installs launch and scroll without JIT stalls.
 */
public class PackageOptimizeReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(final Context context, Intent intent) {
        if (context == null || intent == null) {
            return;
        }
        String action = intent.getAction();
        if (!Intent.ACTION_PACKAGE_ADDED.equals(action)
                && !Intent.ACTION_PACKAGE_REPLACED.equals(action)) {
            return;
        }
        // Avoid compiling twice during an update (PACKAGE_ADDED with EXTRA_REPLACING=true
        // is immediately followed by PACKAGE_REPLACED).
        if (Intent.ACTION_PACKAGE_ADDED.equals(action)
                && intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) {
            return;
        }
        if (!UiTheme.isAutoArtCompileEnabled(context)) {
            return;
        }
        Uri data = intent.getData();
        if (data == null) {
            return;
        }
        final String pkg = data.getSchemeSpecificPart();
        if (pkg == null || pkg.isEmpty() || context.getPackageName().equals(pkg)) {
            return;
        }
        final PendingResult pending = goAsync();
        PerfOptimizer.compileSinglePackageAsync(context.getApplicationContext(), pkg, new Runnable() {
            @Override
            public void run() {
                if (pending != null) {
                    try {
                        pending.finish();
                    } catch (Exception ignored) {
                    }
                }
            }
        });
    }
}
