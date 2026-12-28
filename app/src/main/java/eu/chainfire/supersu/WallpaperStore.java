package eu.chainfire.supersu;

import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RadialGradient;
import android.graphics.Shader;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches and caches the latest 8 Bing Daily Wallpapers (cn.bing.com) at 1280x720 RGB_565
 * (~1.8MB RAM) for Aerial-TV style multi-image rotation, with incremental URL-change updates
 * and a deep atmospheric offline fallback.
 */
public final class WallpaperStore {

    private static final String PREFS = "cm311_wallpaper_prefs";
    private static final String KEY_INDEX = "bing_idx";
    private static final String KEY_TITLE = "bing_title";
    private static final String KEY_POOL_COUNT = "bing_pool_count";
    private static final String KEY_LAST_SYNC_MS = "bing_last_sync_ms";
    private static final String KEY_LAST_SYNC_DAY = "bing_last_sync_day";
    private static final String KEY_URL_PREFIX = "bing_url_";
    private static final String KEY_TITLE_PREFIX = "bing_title_";

    public static final int MAX_BING_DAYS = 8;
    private static final long POOL_SYNC_INTERVAL_MS = 6L * 3600L * 1000L;

    public static final class BingEntry {
        public final String url;
        public final String title;

        public BingEntry(String url, String title) {
            this.url = url;
            this.title = title;
        }
    }

    private static Bitmap memoryCache;
    private static int memoryCacheIdx = -1;

    private WallpaperStore() {}

    public static int getPoolCount(Context ctx) {
        int count = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_POOL_COUNT, MAX_BING_DAYS);
        return Math.max(1, Math.min(MAX_BING_DAYS, count));
    }

    public static int getCurrentIndex(Context ctx) {
        int count = getPoolCount(ctx);
        int idx = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_INDEX, 0);
        return ((idx % count) + count) % count;
    }

    public static String getCurrentTitle(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int idx = getCurrentIndex(ctx);
        String t = sp.getString(KEY_TITLE_PREFIX + idx, "");
        if (t != null && !t.isEmpty()) return t;
        return sp.getString(KEY_TITLE, "");
    }

    public static int nextIndex(Context ctx) {
        int count = getPoolCount(ctx);
        int next = (getCurrentIndex(ctx) + 1) % count;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_INDEX, next).apply();
        return next;
    }

    public static void setCurrentIndex(Context ctx, int idx) {
        int count = getPoolCount(ctx);
        int clean = ((idx % count) + count) % count;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_INDEX, clean).apply();
    }

    public static boolean isPoolStale(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long lastSync = sp.getLong(KEY_LAST_SYNC_MS, 0L);
        if (lastSync <= 0L) return true;
        if (System.currentTimeMillis() - lastSync >= POOL_SYNC_INTERVAL_MS) return true;
        String today = new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date());
        String lastDay = sp.getString(KEY_LAST_SYNC_DAY, "");
        return !today.equals(lastDay);
    }

    public static void trimMemory() {
        memoryCache = null;
        memoryCacheIdx = -1;
    }

    private static File getCacheFile(Context ctx, int idx) {
        File dir = new File(ctx.getCacheDir(), "wallpapers");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, "bing_" + idx + ".jpg");
    }

    public static Bitmap loadCachedOrFallback(Context ctx) {
        int idx = getCurrentIndex(ctx);
        if (memoryCache != null && !memoryCache.isRecycled() && memoryCacheIdx == idx) {
            return memoryCache;
        }
        File f = getCacheFile(ctx, idx);
        if (f.exists() && f.length() > 10 * 1024) {
            Bitmap bmp = decodeScaledRgb565(f);
            if (bmp != null) {
                memoryCache = bmp;
                memoryCacheIdx = idx;
                return bmp;
            }
        }
        // Try any other already-cached slot before falling back to synthetic gradient
        int count = getPoolCount(ctx);
        for (int i = 0; i < count; i++) {
            File alt = getCacheFile(ctx, i);
            if (alt.exists() && alt.length() > 10 * 1024) {
                Bitmap bmp = decodeScaledRgb565(alt);
                if (bmp != null) {
                    memoryCache = bmp;
                    memoryCacheIdx = i;
                    return bmp;
                }
            }
        }
        return createCinematicFallback();
    }

    /**
     * Syncs the latest 8 Bing Daily Wallpapers when stale or forced, ensures the active slot
     * is downloaded and decoded immediately, and updates stored titles/URLs incrementally.
     * Safe to run on background IO thread.
     */
    public static Bitmap fetchLatestBingSync(Context ctx, boolean forceRefresh) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int idx = getCurrentIndex(ctx);
        File f = getCacheFile(ctx, idx);
        boolean needPoolSync = forceRefresh || isPoolStale(ctx) || !f.exists() || f.length() <= 10 * 1024;

        if (!needPoolSync) {
            if (memoryCacheIdx == idx && memoryCache != null && !memoryCache.isRecycled()) {
                return memoryCache;
            }
            Bitmap cached = decodeScaledRgb565(f);
            if (cached != null) {
                memoryCache = cached;
                memoryCacheIdx = idx;
                return cached;
            }
        }

        if (forceRefresh || isPoolStale(ctx) || sp.getString(KEY_URL_PREFIX + idx, "").isEmpty()) {
            syncPoolMetadata(ctx, forceRefresh);
            idx = getCurrentIndex(ctx);
            f = getCacheFile(ctx, idx);
        }

        String targetUrl = sp.getString(KEY_URL_PREFIX + idx, "");
        if (targetUrl != null && !targetUrl.isEmpty() && (forceRefresh || !f.exists() || f.length() <= 10 * 1024)) {
            try {
                if (downloadToFile(targetUrl, f)) {
                    Bitmap bmp = decodeScaledRgb565(f);
                    if (bmp != null) {
                        memoryCache = bmp;
                        memoryCacheIdx = idx;
                        return bmp;
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // Decode newly cached or existing slot
        if (f.exists() && f.length() > 10 * 1024) {
            Bitmap bmp = decodeScaledRgb565(f);
            if (bmp != null) {
                memoryCache = bmp;
                memoryCacheIdx = idx;
                return bmp;
            }
        }
        return loadCachedOrFallback(ctx);
    }

    /**
     * Background-prefetches any remaining uncached or updated slots (0..poolCount-1)
     * so subsequent multi-image rotations switch instantaneously from local cache.
     */
    public static int prefetchRemainingPoolSync(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        int count = getPoolCount(ctx);
        int downloaded = 0;
        for (int i = 0; i < count; i++) {
            String url = sp.getString(KEY_URL_PREFIX + i, "");
            if (url == null || url.isEmpty()) continue;
            File f = getCacheFile(ctx, i);
            if (f.exists() && f.length() > 10 * 1024) continue;
            try {
                if (downloadToFile(url, f)) {
                    downloaded++;
                }
            } catch (Exception ignored) {
            }
        }
        return downloaded;
    }

    private static void syncPoolMetadata(Context ctx, boolean resetToNewest) {
        try {
            String apiUrl = "https://cn.bing.com/HPImageArchive.aspx?format=js&idx=0&n=" + MAX_BING_DAYS + "&mkt=zh-CN";
            String json = httpGetString(apiUrl);
            List<BingEntry> entries = parseBingEntries(json);
            if (entries.isEmpty()) return;

            SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
            String prevFirstUrl = sp.getString(KEY_URL_PREFIX + 0, "");
            boolean hasNewToday = !entries.get(0).url.equals(prevFirstUrl);

            SharedPreferences.Editor ed = sp.edit();
            int count = Math.min(MAX_BING_DAYS, entries.size());
            ed.putInt(KEY_POOL_COUNT, count);
            for (int i = 0; i < count; i++) {
                BingEntry e = entries.get(i);
                String oldUrl = sp.getString(KEY_URL_PREFIX + i, "");
                if (!e.url.equals(oldUrl)) {
                    // Mark slot dirty by removing stale file so it re-downloads the fresh image
                    File f = getCacheFile(ctx, i);
                    if (f.exists()) f.delete();
                    if (memoryCacheIdx == i) trimMemory();
                }
                ed.putString(KEY_URL_PREFIX + i, e.url);
                ed.putString(KEY_TITLE_PREFIX + i, e.title);
            }
            if (!entries.get(0).title.isEmpty()) {
                ed.putString(KEY_TITLE, entries.get(0).title);
            }
            if (resetToNewest || hasNewToday) {
                ed.putInt(KEY_INDEX, 0);
            }
            ed.putLong(KEY_LAST_SYNC_MS, System.currentTimeMillis());
            ed.putString(KEY_LAST_SYNC_DAY, new SimpleDateFormat("yyyyMMdd", Locale.US).format(new Date()));
            ed.apply();
        } catch (Exception ignored) {
        }
    }

    /**
     * Parses Bing HPImageArchive JSON into up to MAX_BING_DAYS normalized image entries.
     * Pure Java (no android.org.json dependency) for desktop unit testing.
     */
    public static List<BingEntry> parseBingEntries(String json) {
        List<BingEntry> list = new ArrayList<>();
        if (json == null || json.isEmpty()) return list;
        int imagesPos = json.indexOf("\"images\"");
        if (imagesPos < 0) return list;
        int arrStart = json.indexOf('[', imagesPos);
        if (arrStart < 0) return list;

        // Walk each top-level object inside the "images" array
        int depth = 0;
        int objStart = -1;
        boolean inStr = false;
        boolean escape = false;
        for (int i = arrStart + 1; i < json.length(); i++) {
            char c = json.charAt(i);
            if (inStr) {
                if (escape) {
                    escape = false;
                } else if (c == '\\') {
                    escape = true;
                } else if (c == '"') {
                    inStr = false;
                }
                continue;
            }
            if (c == '"') {
                inStr = true;
            } else if (c == '{') {
                if (depth == 0) objStart = i;
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0 && objStart >= 0) {
                    String obj = json.substring(objStart, i + 1);
                    String urlPath = extractJsonString(obj, "url");
                    String title = extractJsonString(obj, "title");
                    if (urlPath != null && !urlPath.isEmpty()) {
                        String fullUrl = urlPath.startsWith("http") ? urlPath : ("https://cn.bing.com" + urlPath);
                        list.add(new BingEntry(fullUrl, title == null ? "" : title));
                        if (list.size() >= MAX_BING_DAYS) break;
                    }
                    objStart = -1;
                }
            } else if (c == ']' && depth == 0) {
                break;
            }
        }
        return list;
    }

    private static Bitmap decodeScaledRgb565(File file) {
        try {
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            int sample = 1;
            while (opts.outWidth / sample > 1280) {
                sample *= 2;
            }
            opts.inJustDecodeBounds = false;
            opts.inSampleSize = sample;
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            opts.inMutable = true;
            Bitmap bmp = BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
            if (bmp != null) {
                bakeVignette(bmp);
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Bakes the top/bottom readability vignette directly into the cached RGB_565 wallpaper
     * bitmap once on a background thread, removing an entire full-screen 1080p overdraw layer
     * from Mali-450's per-frame render pass.
     */
    public static void bakeVignette(Bitmap bmp) {
        if (bmp == null || !bmp.isMutable()) return;
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.DITHER_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, bmp.getHeight(),
                new int[]{0xC0051022, 0x30091220, 0x0E091220, 0xB8061020, 0xF0050D1C},
                new float[]{0f, 0.25f, 0.50f, 0.78f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, bmp.getWidth(), bmp.getHeight(), p);
    }

    private static String httpGetString(String urlStr) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(8000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 9; CM311-1s)");
        try {
            if (conn.getResponseCode() != 200) return null;
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(), StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    sb.append(line);
                }
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    private static boolean downloadToFile(String urlStr, File out) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        conn.setConnectTimeout(8000);
        conn.setReadTimeout(12000);
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 9; CM311-1s)");
        File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
        try {
            if (conn.getResponseCode() != 200) return false;
            try (InputStream in = conn.getInputStream();
                 FileOutputStream fos = new FileOutputStream(tmp)) {
                byte[] buf = new byte[32768];
                int n;
                while ((n = in.read(buf)) > 0) {
                    fos.write(buf, 0, n);
                }
                fos.flush();
            }
            if (out.exists()) out.delete();
            return tmp.renameTo(out);
        } finally {
            conn.disconnect();
            if (tmp.exists()) tmp.delete();
        }
    }

    private static String extractJsonString(String json, String key) {
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"([^\"]+)\"").matcher(json);
        if (m.find()) {
            return m.group(1).replace("\\/", "/");
        }
        return null;
    }

    /**
     * Deep twilight ocean-and-sky fallback when offline.
     */
    private static Bitmap createCinematicFallback() {
        int w = 640, h = 360;
        Bitmap bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565);
        Canvas c = new Canvas(bmp);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0, 0, 0, h,
                new int[]{0xFF0B1C3A, 0xFF1A3A63, 0xFF1F2B47, 0xFF09111F},
                new float[]{0f, 0.45f, 0.72f, 1f}, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w * 0.72f, h * 0.34f, w * 0.55f,
                0x554791DB, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        p.setShader(new RadialGradient(w * 0.25f, h * 0.65f, w * 0.45f,
                0x388B5CF6, Color.TRANSPARENT, Shader.TileMode.CLAMP));
        c.drawRect(0, 0, w, h, p);
        bakeVignette(bmp);
        return bmp;
    }
}
