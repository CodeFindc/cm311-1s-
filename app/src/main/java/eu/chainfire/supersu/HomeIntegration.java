package eu.chainfire.supersu;

import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.provider.Settings;

/** Home selection on the CM311 firmware that routes HOME through the EPG launcher. */
final class HomeIntegration {
    private static final String HOME = "eu.chainfire.supersu";
    private static final String ORIGINAL = "com.dangbei.tvlauncher";
    private static final String PREF = "home_integration";

    static boolean supported(Context ctx) {
        return "CM311-1s-ZG".equalsIgnoreCase(Build.MODEL)
                && ctx.getPackageManager().getLaunchIntentForPackage(ORIGINAL) != null;
    }

    static boolean enabled(Context ctx) {
        return ctx.getSharedPreferences(PREF, 0).getBoolean("enabled", false);
    }

    static void systemPicker(Context ctx) {
        try {
            ctx.startActivity(new Intent(Settings.ACTION_HOME_SETTINGS));
        } catch (RuntimeException e) {
            ctx.startActivity(Intent.createChooser(new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME), "选择默认桌面"));
        }
    }

    private static final String[] DANGBEI_BG_COMPONENTS = {
            "com.dangbei.tvlauncher/.receiver.BootReceiver",
            "com.dangbei.tvlauncher/com.umeng.message.SystemReceiver",
            "com.dangbei.tvlauncher/com.umeng.message.ElectionReceiver",
            "com.dangbei.tvlauncher/com.umeng.message.MessageReceiver",
            "com.dangbei.tvlauncher/com.umeng.message.RegistrationReceiver",
            "com.dangbei.tvlauncher/com.umeng.message.UmengMessageIntentReceiverService"
    };

    /**
     * Suppresses or restores com.dangbei.tvlauncher background wakeups without removing the app,
     * so switching back to Dangbei remains instant and seamless.
     */
    static String buildDangbeiBackgroundCommand(boolean suppress) {
        StringBuilder sb = new StringBuilder();
        String op = suppress ? "disable" : "default-state";
        for (int i = 0; i < DANGBEI_BG_COMPONENTS.length; i++) {
            if (i > 0) sb.append("; ");
            sb.append("pm ").append(op).append(" --user 0 ").append(DANGBEI_BG_COMPONENTS[i]).append(" >/dev/null 2>&1");
        }
        if (suppress) {
            sb.append("; cmd appops set ").append(ORIGINAL).append(" RUN_IN_BACKGROUND ignore >/dev/null 2>&1");
            sb.append("; cmd appops set ").append(ORIGINAL).append(" RUN_ANY_IN_BACKGROUND ignore >/dev/null 2>&1");
            sb.append("; am force-stop ").append(ORIGINAL).append(" >/dev/null 2>&1");
        } else {
            sb.append("; cmd appops set ").append(ORIGINAL).append(" RUN_IN_BACKGROUND allow >/dev/null 2>&1");
            sb.append("; cmd appops set ").append(ORIGINAL).append(" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1");
            sb.append("; pm enable --user 0 ").append(ORIGINAL).append(" >/dev/null 2>&1");
        }
        return sb.toString();
    }

    // Only fixed, known components. Neither launcher is disabled or removed.
    static synchronized boolean select(Context ctx, boolean ours, boolean boot) {
        if (!supported(ctx) || (boot && !enabled(ctx))) return false;
        String pkg = ours ? HOME : ORIGINAL;
        String name = pkg + (ours ? ".MainActivity" : ".activity.SplashActivity");
        String command = "old=$(getprop epg.launcher.packagename); "
                + "case $old in " + HOME + "|" + ORIGINAL + ") ;; *) exit 2;; esac; "
                + "prev=$(getprop epg.launcher.classname); "
                + "setprop epg.launcher.classname " + name + " && "
                + "setprop epg.launcher.packagename " + pkg + " && "
                + "test $(getprop epg.launcher.classname) = " + name + " && "
                + "test $(getprop epg.launcher.packagename) = " + pkg
                + " || { setprop epg.launcher.classname \"$prev\"; setprop epg.launcher.packagename \"$old\"; exit 3; }";
        if (ours) {
            command += "; " + buildDangbeiBackgroundCommand(true);
        } else if (!boot) {
            command += "; " + buildDangbeiBackgroundCommand(false);
        }
        if (RootPolicyManager.execRoot(command, 6000).exitCode != 0) return false;
        if (!boot) {
            ctx.getSharedPreferences(PREF, 0).edit().putBoolean("enabled", ours).commit();
            RootPolicyManager.execRoot("pm set-home-activity --user 0 " + pkg + "/" + name, 4000);
        }
        return true;
    }

    static void noteVisible(Context ctx) {
        if (Build.VERSION.SDK_INT < 24 || !enabled(ctx)) return;
        int count = Settings.Global.getInt(ctx.getContentResolver(), "boot_count", -1);
        if (count >= 0) ctx.getSharedPreferences(PREF, 0).edit().putInt("visible_boot", count).apply();
    }

    static synchronized void boot(Context ctx) {
        if (!enabled(ctx)) return;
        int count = Settings.Global.getInt(ctx.getContentResolver(), "boot_count", -1);
        boolean seen = count >= 0 && ctx.getSharedPreferences(PREF, 0).getInt("visible_boot", -1) == count;
        boolean applied = select(ctx, true, true);
        ctx.getSharedPreferences(PREF, 0).edit().putBoolean("last_boot", applied).apply();
        if (applied && !seen) ctx.startActivity(new Intent(ctx, MainActivity.class)
                .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
    }
}
