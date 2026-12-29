package eu.chainfire.supersu;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;

/**
 * Dual Design-System Engine supporting Miuix (HyperOS) & Material (Material Design 3)
 * across both Light and Dark themes, tailored for Android TV D-pad navigation.
 */
public final class UiTheme {

    public static final int STYLE_MIUIX = 0;
    public static final int STYLE_MATERIAL = 1;

    public static final int MODE_DARK = 0;
    public static final int MODE_LIGHT = 1;

    public static final int THEME_MIUIX_DARK = 0;
    public static final int THEME_MIUIX_LIGHT = 1;
    public static final int THEME_MATERIAL_DARK = 2;
    public static final int THEME_MATERIAL_LIGHT = 3;

    public static final int FONT_STANDARD = 0;   // 1.00x
    public static final int FONT_LARGE = 1;      // 1.15x
    public static final int FONT_XLARGE = 2;     // 1.30x

    private static final String PREFS = "cm311_ui_prefs";
    private static final String KEY_STYLE = "ui_style_id";
    private static final String KEY_MODE = "ui_mode_id";
    private static final String KEY_THEME_LEGACY = "theme_id";
    private static final String KEY_FONT = "font_size_id";
    private static final String KEY_AUTO_START = "auto_start_service";
    private static final String KEY_BOOT_PERF_TUNE = "boot_perf_tune";
    private static final String KEY_AUTO_ART_COMPILE = "auto_art_compile";

    public static final class Palette {
        public final int id;
        public final int styleId;
        public final int modeId;
        public final boolean isDark;
        public final String name;
        public final String desc;
        public final int bgStart;
        public final int bgMid;
        public final int bgEnd;
        public final int glow1;
        public final int glow2;
        public final int sidebarFill;
        public final int workspaceFill;
        public final int cardFill;
        public final int cardElevatedFill;
        public final int itemFocusFill;
        public final int itemSelectedFill;
        public final int borderColor;
        public final int dividerColor;
        public final int btnFill;
        public final int btnFocusFill;
        public final int onFocusBtnText;
        public final int accent;
        public final int accentSoft;
        public final int navSelectedFill;
        public final int navSelectedText;
        public final int textPrimary;
        public final int textSecondary;
        public final int textTertiary;
        public final int positive;
        public final int positiveSoft;
        public final int warning;
        public final int danger;
        public final int dangerSoft;

        Palette(int id, int styleId, int modeId, String name, String desc,
                int bgStart, int bgMid, int bgEnd, int glow1, int glow2,
                int sidebarFill, int workspaceFill, int cardFill, int cardElevatedFill,
                int itemFocusFill, int itemSelectedFill, int borderColor, int dividerColor,
                int btnFill, int btnFocusFill, int onFocusBtnText,
                int accent, int accentSoft, int navSelectedFill, int navSelectedText,
                int textPrimary, int textSecondary, int textTertiary,
                int positive, int positiveSoft, int warning, int danger, int dangerSoft) {
            this.id = id;
            this.styleId = styleId;
            this.modeId = modeId;
            this.isDark = (modeId == MODE_DARK);
            this.name = name;
            this.desc = desc;
            this.bgStart = bgStart;
            this.bgMid = bgMid;
            this.bgEnd = bgEnd;
            this.glow1 = glow1;
            this.glow2 = glow2;
            this.sidebarFill = sidebarFill;
            this.workspaceFill = workspaceFill;
            this.cardFill = cardFill;
            this.cardElevatedFill = cardElevatedFill;
            this.itemFocusFill = itemFocusFill;
            this.itemSelectedFill = itemSelectedFill;
            this.borderColor = borderColor;
            this.dividerColor = dividerColor;
            this.btnFill = btnFill;
            this.btnFocusFill = btnFocusFill;
            this.onFocusBtnText = onFocusBtnText;
            this.accent = accent;
            this.accentSoft = accentSoft;
            this.navSelectedFill = navSelectedFill;
            this.navSelectedText = navSelectedText;
            this.textPrimary = textPrimary;
            this.textSecondary = textSecondary;
            this.textTertiary = textTertiary;
            this.positive = positive;
            this.positiveSoft = positiveSoft;
            this.warning = warning;
            this.danger = danger;
            this.dangerSoft = dangerSoft;
        }

        public boolean isMiuix() {
            return styleId == STYLE_MIUIX;
        }

        public boolean isMaterial() {
            return styleId == STYLE_MATERIAL;
        }
    }

    public static final Palette[] PALETTES = new Palette[]{
            // 0: Miuix Dark (HyperOS Deep Obsidian)
            new Palette(
                    THEME_MIUIX_DARK, STYLE_MIUIX, MODE_DARK,
                    "Miuix · 深色", "HyperOS 纯黑深邃底色 · 温润大圆角分组卡片",
                    0xFF091221, 0xFF121F32, 0xFF172438,
                    0x242997FF, 0x165E5CE6,
                    0xE6101B2C, 0xDF0C1523, 0xED1D2B40, 0xFF293A51,
                    0xFF354D69, 0xFF253B56, 0x26FFFFFF, 0x22FFFFFF,
                    0xFF2C3C53, 0xFFF6FAFF, 0xFF101B2C,
                    0xFFA8D7FF, 0x304FA8FF, 0x3359AEFF, 0xFFB3DCFF,
                    0xFFF5F8FF, 0xFFCBD7E6, 0xFFA2B6CB,
                    0xFF74E2AF, 0x2632D79B, 0xFFFFC46A, 0xFFFF948E, 0x26FF453A
            ),
            // 1: Miuix Light (HyperOS Daylight Soft Gray & Pure White Cards)
            new Palette(
                    THEME_MIUIX_LIGHT, STYLE_MIUIX, MODE_LIGHT,
                    "Miuix · 浅色", "HyperOS 柔和冷灰画布 · 纯白圆润分组卡片",
                    0xFFF2F3F7, 0xFFF5F6FA, 0xFFECEFF5,
                    0x1E0D84FF, 0x1438BDF8,
                    0xFFFFFFFF, 0xFFF5F6FA, 0xFFFFFFFF, 0xFFEDF0F6,
                    0xFFE4F0FF, 0xFFEAF3FF, 0x12000000, 0x10000000,
                    0xFFEBEFF5, 0xFF0D84FF, 0xFFFFFFFF,
                    0xFF0D84FF, 0x1C0D84FF, 0x1E0D84FF, 0xFF0068D6,
                    0xFF14161C, 0xFF505969, 0xFF646B78,
                    0xFF18A042, 0x1F18A042, 0xFFD97706, 0xFFE03126, 0x1FE03126
            ),
            // 2: Material Dark (Material Design 3 Tonal Dark Surface)
            new Palette(
                    THEME_MATERIAL_DARK, STYLE_MATERIAL, MODE_DARK,
                    "Material · 深色", "Material You 3 动态色调暗色层阶 · 胶囊导航栏",
                    0xFF111318, 0xFF13161C, 0xFF161920,
                    0x1FA8C7FA, 0x147FCFFF,
                    0xFF191C22, 0xFF14171D, 0xFF1E2229, 0xFF282C35,
                    0xFF23324A, 0xFF284777, 0xFF3E424D, 0xFF2C303A,
                    0xFF282F3D, 0xFFA8C7FA, 0xFF062E6F,
                    0xFFA8C7FA, 0xFF284777, 0xFF284777, 0xFFD8E2FF,
                    0xFFE2E2E9, 0xFFC4C6D0, 0xFF8E9099,
                    0xFF6DD58C, 0x266DD58C, 0xFFFFB951, 0xFFFFB4AB, 0x3393000A
            ),
            // 3: Material Light (Material Design 3 Tonal Light Surface)
            new Palette(
                    THEME_MATERIAL_LIGHT, STYLE_MATERIAL, MODE_LIGHT,
                    "Material · 浅色", "Material You 3 清透靛蓝色调表面 · 胶囊导航栏",
                    0xFFF8F9FF, 0xFFF3F5FC, 0xFFECEFFA,
                    0x1A0B57D0, 0x124285F4,
                    0xFFEEF1FA, 0xFFF6F7FD, 0xFFFFFFFF, 0xFFE4E8F5,
                    0xFFDCE5FF, 0xFFD8E2FF, 0xFFC4C6D0, 0xFFDADDE8,
                    0xFFE1E6F4, 0xFF0B57D0, 0xFFFFFFFF,
                    0xFF0B57D0, 0xFFD8E2FF, 0xFFD8E2FF, 0xFF041E49,
                    0xFF191C20, 0xFF44474E, 0xFF74777F,
                    0xFF146C2E, 0x1C146C2E, 0xFFB25E02, 0xFFBA1A1A, 0x1CBA1A1A
            )
    };

    private UiTheme() {}

    public static Palette resolvePalette(int styleId, int modeId) {
        int s = (styleId == STYLE_MATERIAL) ? STYLE_MATERIAL : STYLE_MIUIX;
        int m = (modeId == MODE_LIGHT) ? MODE_LIGHT : MODE_DARK;
        return PALETTES[s * 2 + m];
    }

    public static int getStyleId(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (sp.contains(KEY_STYLE)) {
            int s = sp.getInt(KEY_STYLE, STYLE_MIUIX);
            return (s == STYLE_MATERIAL) ? STYLE_MATERIAL : STYLE_MIUIX;
        }
        return STYLE_MIUIX;
    }

    public static void setStyleId(Context ctx, int styleId) {
        int clean = (styleId == STYLE_MATERIAL) ? STYLE_MATERIAL : STYLE_MIUIX;
        int mode = getModeId(ctx);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_STYLE, clean)
                .putInt(KEY_THEME_LEGACY, clean * 2 + mode)
                .apply();
    }

    public static int getModeId(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (sp.contains(KEY_MODE)) {
            int m = sp.getInt(KEY_MODE, MODE_DARK);
            return (m == MODE_LIGHT) ? MODE_LIGHT : MODE_DARK;
        }
        // Migrate legacy light themes (3 or 4) to MODE_LIGHT seamlessly
        int legacy = sp.getInt(KEY_THEME_LEGACY, 0);
        return (legacy >= 3) ? MODE_LIGHT : MODE_DARK;
    }

    public static void setModeId(Context ctx, int modeId) {
        int clean = (modeId == MODE_LIGHT) ? MODE_LIGHT : MODE_DARK;
        int style = getStyleId(ctx);
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_MODE, clean)
                .putInt(KEY_THEME_LEGACY, style * 2 + clean)
                .apply();
    }

    public static boolean isDarkMode(Context ctx) {
        return getModeId(ctx) == MODE_DARK;
    }

    public static void toggleDarkMode(Context ctx) {
        setModeId(ctx, isDarkMode(ctx) ? MODE_LIGHT : MODE_DARK);
    }

    public static void toggleStyle(Context ctx) {
        setStyleId(ctx, getStyleId(ctx) == STYLE_MIUIX ? STYLE_MATERIAL : STYLE_MIUIX);
    }

    public static int getThemeId(Context ctx) {
        return getStyleId(ctx) * 2 + getModeId(ctx);
    }

    public static void setThemeId(Context ctx, int themeId) {
        int clamped = (themeId >= 0 && themeId < PALETTES.length) ? themeId : THEME_MIUIX_DARK;
        Palette p = PALETTES[clamped];
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_STYLE, p.styleId)
                .putInt(KEY_MODE, p.modeId)
                .putInt(KEY_THEME_LEGACY, clamped)
                .apply();
    }

    public static Palette getPalette(Context ctx) {
        return resolvePalette(getStyleId(ctx), getModeId(ctx));
    }

    public static String getStyleName(int styleId) {
        return styleId == STYLE_MATERIAL ? "Material" : "Miuix";
    }

    public static String getStyleDesc(int styleId) {
        return styleId == STYLE_MATERIAL
                ? "Google Material Design 3 · 色调层阶与胶囊导航"
                : "Xiaomi HyperOS Miuix · 大圆角分组卡片与留白美学";
    }

    public static String getModeName(int modeId) {
        return modeId == MODE_LIGHT ? "浅色" : "深色";
    }

    public static String getModeDesc(int modeId) {
        return modeId == MODE_LIGHT
                ? "明亮通透 · 适合白天客厅高对比阅读"
                : "深邃护眼 · 适合电视暗光环境零眩光";
    }

    public static int getFontSizeId(Context ctx) {
        int id = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_FONT, FONT_STANDARD);
        return (id >= 0 && id <= FONT_XLARGE) ? id : FONT_STANDARD;
    }

    public static void setFontSizeId(Context ctx, int id) {
        int clean = (id >= 0 && id <= FONT_XLARGE) ? id : FONT_STANDARD;
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_FONT, clean).apply();
    }

    public static float getFontScale(int fontSizeId) {
        if (fontSizeId == FONT_LARGE) return 1.15f;
        if (fontSizeId == FONT_XLARGE) return 1.30f;
        return 1.0f;
    }

    public static String getFontSizeName(int fontSizeId) {
        if (fontSizeId == FONT_LARGE) return "大号（客厅推荐）";
        if (fontSizeId == FONT_XLARGE) return "超大（长辈友好）";
        return "标准";
    }

    public static boolean isAutoStartEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_START, true);
    }

    public static void setAutoStartEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_START, enabled).apply();
    }

    public static boolean isBootPerfTuneEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_BOOT_PERF_TUNE, false);
    }

    public static void setBootPerfTuneEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_BOOT_PERF_TUNE, enabled).apply();
    }

    public static boolean isAutoArtCompileEnabled(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_ART_COMPILE, true);
    }

    public static void setAutoArtCompileEnabled(Context ctx, boolean enabled) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_AUTO_ART_COMPILE, enabled).apply();
    }

    private static int cachedWallpaperTheme = -1;
    private static android.graphics.Bitmap cachedWallpaperBmp = null;

    /**
     * Pre-renders a rich atmospheric tvOS/macOS gradient wallpaper into a 480x270 RGB_565 bitmap (~259KB)
     * so Mali-450 composites it in 1 GPU texture pass at steady 60fps.
     */
    public static Drawable createWallpaperDrawable(final Palette p) {
        if (cachedWallpaperTheme != p.id || cachedWallpaperBmp == null || cachedWallpaperBmp.isRecycled()) {
            int w = 480;
            int h = 270;
            android.graphics.Bitmap bmp = android.graphics.Bitmap.createBitmap(
                    w, h, android.graphics.Bitmap.Config.RGB_565);
            Canvas canvas = new Canvas(bmp);
            GradientDrawable base = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR,
                    new int[]{p.bgStart, p.bgMid, p.bgEnd});
            base.setBounds(0, 0, w, h);
            base.draw(canvas);
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            int orb1 = p.isDark ? 0x3A2997FF : 0x2E38BDF8;
            int orb2 = p.isDark ? 0x2E818CF8 : 0x26A78BFA;
            int orb3 = p.isDark ? 0x222DD4BF : 0x1F60A5FA;
            paint.setShader(new RadialGradient(
                    w * 0.78f, h * 0.16f, w * 0.56f,
                    orb1, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, paint);
            paint.setShader(new RadialGradient(
                    w * 0.16f, h * 0.86f, w * 0.52f,
                    orb2, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, paint);
            paint.setShader(new RadialGradient(
                    w * 0.50f, h * 0.45f, w * 0.44f,
                    orb3, Color.TRANSPARENT, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, paint);
            cachedWallpaperBmp = bmp;
            cachedWallpaperTheme = p.id;
        }
        android.graphics.drawable.BitmapDrawable bd = new android.graphics.drawable.BitmapDrawable(cachedWallpaperBmp);
        bd.setFilterBitmap(true);
        return bd;
    }

    public static Drawable createSidebarDrawable(Palette p, float density) {
        int radius = dp(density, p.isMiuix() ? 22 : 24);
        int stroke = dp(density, 1);
        return createShape(p.sidebarFill, radius, stroke, p.borderColor);
    }

    private static final android.graphics.Bitmap[] cachedScenes = new android.graphics.Bitmap[4];

    public static GradientDrawable sceneGradient(int index) {
        int[] colors = index == 1 ? new int[]{0xFF13213E,0xFF265876,0xFF338D91}
                : index == 2 ? new int[]{0xFF211F43,0xFF86516C,0xFFDB9060}
                : new int[]{0xFF060914,0xFF152038,0xFF282148};
        return new GradientDrawable(GradientDrawable.Orientation.BL_TR, colors);
    }

    /**
     * Pre-renders scene gradients with baked vignette into a compact 480x270 RGB_565 bitmap
     * so solid-scene wallpapers also need zero extra overdraw layers on Mali-450.
     */
    public static Drawable sceneWallpaperDrawable(int index) {
        int idx = (index >= 1 && index <= 3) ? index : 3;
        android.graphics.Bitmap bmp = cachedScenes[idx];
        if (bmp == null || bmp.isRecycled()) {
            bmp = android.graphics.Bitmap.createBitmap(480, 270, android.graphics.Bitmap.Config.RGB_565);
            Canvas c = new Canvas(bmp);
            GradientDrawable gd = sceneGradient(idx);
            gd.setBounds(0, 0, 480, 270);
            gd.draw(c);
            WallpaperStore.bakeVignette(bmp);
            cachedScenes[idx] = bmp;
        }
        android.graphics.drawable.BitmapDrawable bd = new android.graphics.drawable.BitmapDrawable(bmp);
        bd.setFilterBitmap(true);
        return bd;
    }

    public static Drawable createWorkspaceDrawable(Palette p, float density) {
        int radius = dp(density, p.isMiuix() ? 22 : 24);
        int stroke = dp(density, 1);
        return createShape(p.workspaceFill, radius, stroke, p.borderColor);
    }

    public static Drawable createStaticCard(Palette p, float density, boolean elevated) {
        int radius = dp(density, p.isMiuix() ? 20 : 16);
        int stroke = p.isMiuix() ? (p.isDark ? dp(density, 1) : 0) : dp(density, 1);
        int fill = elevated ? p.cardElevatedFill : p.cardFill;
        return createShape(fill, radius, stroke, p.borderColor);
    }

    public static Drawable createStaticGlass(Palette p, int fillColor, int radiusPx, int borderPx) {
        return createShape(fillColor, radiusPx, borderPx, p.borderColor);
    }

    public static Drawable createFocusableCard(Palette p, float density) {
        int radius = dp(density, p.isMiuix() ? 18 : 16);
        int normalStroke = dp(density, 1);
        int focusStroke = dp(density, 2);

        GradientDrawable focused = createShape(p.itemFocusFill, radius, focusStroke, p.isDark ? 0xF2FFFFFF : p.accent);
        GradientDrawable selected = createShape(p.itemSelectedFill, radius, normalStroke, p.isDark ? 0x6692CCFF : p.accent);
        GradientDrawable normal = createShape(p.cardFill, radius, normalStroke, p.borderColor);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_selected}, selected);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public static Drawable createFocusableGlass(Palette p, int radiusPx, int borderPx, int focusBorderPx) {
        GradientDrawable focused = createShape(p.itemFocusFill, radiusPx, focusBorderPx, p.accent);
        GradientDrawable selected = createShape(p.itemSelectedFill, radiusPx, Math.max(1, borderPx + 1), p.accent);
        GradientDrawable normal = createShape(p.cardFill, radiusPx, borderPx, p.borderColor);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_selected}, selected);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public static Drawable createNavButtonDrawable(Palette p, float density) {
        int radius = dp(density, p.isMaterial() ? 26 : 14);
        GradientDrawable focused = createShape(p.btnFocusFill, radius, 0, Color.TRANSPARENT);
        GradientDrawable selected = createShape(p.navSelectedFill, radius, 0, Color.TRANSPARENT);
        GradientDrawable normal = createShape(Color.TRANSPARENT, radius, 0, Color.TRANSPARENT);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_selected}, selected);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public static ColorStateList createNavTextColors(Palette p) {
        return new ColorStateList(
                new int[][]{
                        new int[]{android.R.attr.state_focused},
                        new int[]{android.R.attr.state_selected},
                        new int[]{}
                },
                new int[]{
                        p.onFocusBtnText,
                        p.navSelectedText,
                        p.textSecondary
                }
        );
    }

    public static Drawable createActionButtonDrawable(Palette p, float density, boolean tonalAccent) {
        int radius = dp(density, p.isMaterial() ? 22 : 14);
        int normalFill = tonalAccent
                ? (p.isDark ? 0x4A3A8BFF : 0x240D84FF)
                : (p.isDark ? 0xFF233246 : p.btnFill);
        int normalStroke = tonalAccent
                ? dp(density, 1)
                : (p.isDark ? dp(density, 1) : (p.isMaterial() ? dp(density, 1) : 0));
        int normalBorder = tonalAccent
                ? (p.isDark ? 0x997CC4FF : 0x800D84FF)
                : (p.isDark ? 0x2BFFFFFF : p.borderColor);

        GradientDrawable focused = createShape(p.btnFocusFill, radius, dp(density, 2), p.isDark ? Color.WHITE : p.accent);
        GradientDrawable selected = createShape(p.navSelectedFill, radius, dp(density, 2), p.accent);
        GradientDrawable normal = createShape(normalFill, radius, normalStroke, normalBorder);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{android.R.attr.state_selected}, selected);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public static Drawable createQuietDangerButtonDrawable(Palette p, float density) {
        int radius = dp(density, p.isMaterial() ? 22 : 14);
        GradientDrawable focused = createShape(p.isDark ? 0xFFFEE2E2 : p.danger, radius, dp(density, 2), p.danger);
        GradientDrawable normal = createShape(
                p.isDark ? 0x24FF453A : 0x16E03126, radius, dp(density, 1),
                p.isDark ? 0x66FF8B84 : 0x66E03126);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public static ColorStateList createQuietDangerTextColors(Palette p) {
        return new ColorStateList(
                new int[][]{
                        new int[]{android.R.attr.state_focused},
                        new int[]{}
                },
                new int[]{
                        p.isDark ? 0xFF7F1D1D : Color.WHITE,
                        p.danger
                }
        );
    }

    public static ColorStateList createActionButtonTextColors(Palette p, boolean tonalAccent) {
        int defColor = tonalAccent
                ? (p.isDark ? 0xFFE3F2FF : p.navSelectedText)
                : p.textPrimary;
        return new ColorStateList(
                new int[][]{
                        new int[]{android.R.attr.state_focused},
                        new int[]{android.R.attr.state_selected},
                        new int[]{}
                },
                new int[]{
                        p.onFocusBtnText,
                        p.navSelectedText,
                        defColor
                }
        );
    }

    public static Drawable createPillButton(Palette p, int radiusPx, int borderPx, int focusBorderPx) {
        GradientDrawable focused = createShape(p.btnFocusFill, radiusPx, focusBorderPx, p.accent);
        GradientDrawable normal = createShape(p.btnFill, radiusPx, borderPx, p.borderColor);
        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    public static Drawable createBadgeDrawable(int fillColor, int radiusPx) {
        return createShape(fillColor, radiusPx, 0, Color.TRANSPARENT);
    }

    public static Drawable createOsdCapsuleDrawable(Palette p, float density) {
        int radius = dp(density, p.isMaterial() ? 24 : 18);
        int bg = p.isDark ? 0xE6161922 : 0xF0FFFFFF;
        return createShape(bg, radius, dp(density, 1), p.borderColor);
    }

    public static Drawable createCircleDot(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(color);
        return d;
    }

    private static GradientDrawable createShape(int fillColor, int radiusPx, int strokePx, int strokeColor) {
        GradientDrawable gd = new GradientDrawable();
        gd.setShape(GradientDrawable.RECTANGLE);
        gd.setCornerRadius(radiusPx);
        gd.setColor(fillColor);
        if (strokePx > 0) {
            gd.setStroke(strokePx, strokeColor);
        }
        return gd;
    }

    private static int dp(float density, int v) {
        return Math.round(v * density);
    }

    public static void attachTvFocusScale(final View view) {
        attachTvFocusScale(view, 1.016f);
    }

    public static void attachTvFocusScale(final View view, final float focusScale) {
        view.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                float target = hasFocus ? focusScale : 1.0f;
                v.animate().cancel();
                v.animate().scaleX(target).scaleY(target).setDuration(130).start();
            }
        });
    }
}
