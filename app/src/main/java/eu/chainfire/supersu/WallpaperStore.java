package eu.chainfire.supersu;

import android.content.Context;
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
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fetches and caches Bing Daily Wallpapers (cn.bing.com) at 1280x720 RGB_565 (~1.8MB RAM)
 * for Aerial-TV style cinematic full-screen backdrops, with a deep atmospheric fallback.
 */
public final class WallpaperStore {

    private static final String PREFS = "cm311_wallpaper_prefs";
    private static final String KEY_INDEX = "bing_idx";
    private static final String KEY_TITLE = "bing_title";
    private static final int MAX_BING_DAYS = 6;

    private static Bitmap memoryCache;
    private static int memoryCacheIdx = -1;

    private WallpaperStore() {}

    public static int getCurrentIndex(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_INDEX, 0);
    }

    public static String getCurrentTitle(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TITLE, "");
    }

    public static int nextIndex(Context ctx) {
        int next = (getCurrentIndex(ctx) + 1) % MAX_BING_DAYS;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_INDEX, next).apply();
        return next;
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
        return createCinematicFallback();
    }

    /**
     * Downloads Bing Daily Wallpaper for the current index if missing or older than 12 hours.
     * Safe to run on background IO thread.
     */
    public static Bitmap fetchLatestBingSync(Context ctx, boolean forceRefresh) {
        int idx = getCurrentIndex(ctx);
        File f = getCacheFile(ctx, idx);
        long ageMs = System.currentTimeMillis() - f.lastModified();
        if (!forceRefresh && f.exists() && f.length() > 10 * 1024 && ageMs < 12L * 3600L * 1000L) {
            if (memoryCacheIdx == idx && memoryCache != null && !memoryCache.isRecycled()) return memoryCache;
            Bitmap cached = decodeScaledRgb565(f);
            if (cached != null) {
                memoryCache = cached;
                memoryCacheIdx = idx;
                return cached;
            }
        }
        try {
            String apiUrl = "https://cn.bing.com/HPImageArchive.aspx?format=js&idx=" + idx + "&n=1&mkt=zh-CN";
            String json = httpGetString(apiUrl);
            if (json == null || json.isEmpty()) return loadCachedOrFallback(ctx);

            String urlPath = extractJsonString(json, "url");
            String title = extractJsonString(json, "title");
            if (urlPath == null || urlPath.isEmpty()) return loadCachedOrFallback(ctx);

            // Use 1366x768 or 1920x1080 (Bing default is 1920x1080)
            String imgUrl = urlPath.startsWith("http") ? urlPath : ("https://cn.bing.com" + urlPath);
            if (downloadToFile(imgUrl, f)) {
                if (title != null && !title.isEmpty()) {
                    ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TITLE, title).apply();
                }
                Bitmap bmp = decodeScaledRgb565(f);
                if (bmp != null) {
                    memoryCache = bmp;
                    memoryCacheIdx = idx;
                    return bmp;
                }
            }
        } catch (Exception ignored) {
        }
        return loadCachedOrFallback(ctx);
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
