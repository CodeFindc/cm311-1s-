package eu.chainfire.supersu;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.util.LruCache;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * High-performance launcher app repository with bounded icon LruCache
 * and pinned favorites persistence (designed for 2GB RAM Android TV boxes).
 */
public final class LauncherAppStore {

    private static final String PREFS = "cm311_launcher_prefs";
    private static final String KEY_PINNED = "pinned_packages";
    private static final int ICON_PX = 112;

    // Max ~3MB memory budget for downscaled pre-rounded 112x112 app icons (~49KB each -> ~60 icons)
    private static final LruCache<String, Bitmap> ICON_CACHE = new LruCache<String, Bitmap>(3 * 1024) {
        @Override
        protected int sizeOf(String key, Bitmap value) {
            return Math.max(1, value.getByteCount() / 1024);
        }
    };

    private static final java.util.Map<String, Integer> COLOR_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static final class AppItem {
        public final String packageName;
        public final String activityName;
        public final String label;
        public final boolean pinned;

        public AppItem(String packageName, String activityName, String label, boolean pinned) {
            this.packageName = packageName;
            this.activityName = activityName;
            this.label = label;
            this.pinned = pinned;
        }
    }

    private LauncherAppStore() {}

    public static void trimMemory() {
        ICON_CACHE.evictAll();
    }

    public static Bitmap getCachedIcon(String pkg) {
        return ICON_CACHE.get(pkg);
    }

    public static int getCachedAccentColor(String pkg, int fallback) {
        Integer c = COLOR_CACHE.get(pkg);
        return c != null ? c : fallback;
    }

    public static Bitmap loadIconSync(Context ctx, String pkg) {
        Bitmap cached = ICON_CACHE.get(pkg);
        if (cached != null && !cached.isRecycled()) {
            return cached;
        }
        try {
            PackageManager pm = ctx.getPackageManager();
            Drawable d = pm.getApplicationIcon(pkg);
            Bitmap bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888);
            Canvas c = new Canvas(bmp);
            // Pre-clip to rounded squircle off-thread so GPU never runs per-frame clipToOutline masks.
            android.graphics.Path clip = new android.graphics.Path();
            float r = ICON_PX * 0.21f;
            clip.addRoundRect(new android.graphics.RectF(0, 0, ICON_PX, ICON_PX), r, r, android.graphics.Path.Direction.CW);
            c.clipPath(clip);
            int w = d.getIntrinsicWidth(), h = d.getIntrinsicHeight();
            if (w <= 0 || h <= 0) w = h = ICON_PX;
            float scale = (float) ICON_PX / Math.max(w, h);
            int dx = (ICON_PX - Math.round(w * scale)) / 2;
            int dy = (ICON_PX - Math.round(h * scale)) / 2;
            d.setBounds(dx, dy, ICON_PX - dx, ICON_PX - dy);
            d.draw(c);
            ICON_CACHE.put(pkg, bmp);
            if (!COLOR_CACHE.containsKey(pkg)) {
                COLOR_CACHE.put(pkg, extractVibrantColor(bmp));
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Samples the icon to find a clean, non-neutral dominant color for subtle tvOS-style tile tinting.
     */
    private static int extractVibrantColor(Bitmap bmp) {
        int w = bmp.getWidth();
        int h = bmp.getHeight();
        long rSum = 0, gSum = 0, bSum = 0, count = 0;
        float[] hsv = new float[3];
        for (int y = 8; y < h - 8; y += 6) {
            for (int x = 8; x < w - 8; x += 6) {
                int px = bmp.getPixel(x, y);
                int a = (px >>> 24) & 0xFF;
                if (a < 180) continue;
                int r = (px >>> 16) & 0xFF;
                int g = (px >>> 8) & 0xFF;
                int b = px & 0xFF;
                android.graphics.Color.RGBToHSV(r, g, b, hsv);
                if (hsv[1] > 0.22f && hsv[2] > 0.22f && hsv[2] < 0.96f) {
                    rSum += r;
                    gSum += g;
                    bSum += b;
                    count++;
                }
            }
        }
        if (count == 0) {
            return 0xFF3B82F6;
        }
        return android.graphics.Color.rgb((int) (rSum / count), (int) (gSum / count), (int) (bSum / count));
    }

    public static List<String> getPinnedPackages(Context ctx) {
        String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PINNED, null);
        List<String> out = new ArrayList<>();
        if (raw == null) {
            return out;
        }
        for (String p : raw.split(",")) {
            String t = p.trim();
            if (!t.isEmpty() && !out.contains(t)) {
                out.add(t);
            }
        }
        return out;
    }

    public static void setPinnedPackages(Context ctx, List<String> pkgs) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pkgs.size(); i++) {
            if (i > 0) sb.append(',');
            sb.append(pkgs.get(i));
        }
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_PINNED, sb.toString()).apply();
    }

    public static boolean togglePin(Context ctx, String pkg) {
        List<String> list = getPinnedPackages(ctx);
        boolean nowPinned;
        if (list.contains(pkg)) {
            list.remove(pkg);
            nowPinned = false;
        } else {
            list.add(pkg);
            nowPinned = true;
        }
        setPinnedPackages(ctx, list);
        return nowPinned;
    }

    public static List<AppItem> loadLaunchableApps(Context ctx) {
        PackageManager pm = ctx.getPackageManager();
        String selfPkg = ctx.getPackageName();
        Set<String> seen = new LinkedHashSet<>();
        List<ResolveInfo> resolved = new ArrayList<>();

        // Query both LEANBACK_LAUNCHER (TV apps) and standard LAUNCHER
        Intent tvIntent = new Intent(Intent.ACTION_MAIN, null);
        tvIntent.addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER);
        List<ResolveInfo> tvList = pm.queryIntentActivities(tvIntent, 0);
        if (tvList != null) resolved.addAll(tvList);

        Intent stdIntent = new Intent(Intent.ACTION_MAIN, null);
        stdIntent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> stdList = pm.queryIntentActivities(stdIntent, 0);
        if (stdList != null) resolved.addAll(stdList);

        List<String> pinned = getPinnedPackages(ctx);
        boolean autoInitPins = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_PINNED, null) == null;

        List<AppItem> result = new ArrayList<>();
        for (ResolveInfo ri : resolved) {
            if (ri.activityInfo == null) continue;
            String pkg = ri.activityInfo.packageName;
            if (selfPkg.equals(pkg) || "com.dangbei.tvlauncher".equals(pkg) || seen.contains(pkg)) {
                continue;
            }
            seen.add(pkg);
            CharSequence cs = ri.loadLabel(pm);
            String label = cs != null ? cs.toString().trim() : pkg;
            if (label.isEmpty()) label = pkg;
            boolean isPin = pinned.contains(pkg);
            result.add(new AppItem(pkg, ri.activityInfo.name, label, isPin));
        }

        Collections.sort(result, new Comparator<AppItem>() {
            @Override
            public int compare(AppItem a, AppItem b) {
                return a.label.compareToIgnoreCase(b.label);
            }
        });

        // First run: auto-pin up to 6 most useful user apps for a clean tvOS Dock out of the box
        if (autoInitPins && !result.isEmpty()) {
            List<String> defaults = new ArrayList<>();
            for (AppItem item : result) {
                if (defaults.size() >= 6) break;
                if (!item.packageName.startsWith("com.android.")) {
                    defaults.add(item.packageName);
                }
            }
            setPinnedPackages(ctx, defaults);
            List<AppItem> updated = new ArrayList<>(result.size());
            for (AppItem item : result) {
                updated.add(new AppItem(item.packageName, item.activityName, item.label, defaults.contains(item.packageName)));
            }
            return updated;
        }
        return result;
    }
}
