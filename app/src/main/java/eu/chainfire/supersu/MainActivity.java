package eu.chainfire.supersu;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Aerial-inspired Apple tvOS Launcher for CM311-1s:
 * - Full-bleed Bing Daily cinematic wallpaper (1280x720 RGB_565 cached locally, ~1.8MB)
 * - Upper-left pure white Apple tvOS hero clock + date + subtle ambient telemetry
 * - Upper-right minimalist Control Center trigger (opens translucent glass overlay)
 * - Lower-screen floating Liquid Glass Dock (top 5 favorite apps, 16:9 vivid tiles, zero text clutter)
 * - Scroll down smoothly to reveal the full 5-column app grid underneath
 * - Long-press OK / MENU key for Pin / Force-Stop / Switch Wallpaper / Default Home
 */
public class MainActivity extends Activity {

    private static final int GRID_COLS = 5;
    private int gridColumns = GRID_COLS;
    private int dockReturnColumn;

    private int mapColumn(int col, int from, int to) {
        return from <= 1 ? 0 : Math.round(col * (to - 1f) / (from - 1));
    }

    private int gridHeight() {
        return dp(gridColumns == 3 ? 156 : gridColumns == 4 ? 128 : 102);
    }

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newFixedThreadPool(2);

    private float density = 1.0f;
    private float fontScale = 1.0f;
    private int appliedFontId = -1;

    private ImageView wallpaperView;
    private LinearLayout ambient;
    private TextView ambientTime, ambientDate;
    private int wakingKey = -1;
    private boolean resumed;
    private boolean serviceRequested;
    private final Runnable idle = () -> {
        if (resumed && hasWindowFocus() && !panelVisible()) showClock();
    };

    private void scheduleClock() {
        mainHandler.removeCallbacks(idle);
        int min = getPreferences(MODE_PRIVATE).getInt("idleMinutes", 0);
        if (min > 0 && resumed && ambient != null && !ambient.isShown())
            mainHandler.postDelayed(idle, min * 60000L);
    }

    private int rotateMinutes() {
        return getPreferences(MODE_PRIVATE).getInt("wallpaperRotateMinutes", 5);
    }

    private String rotateLabel(int minutes) {
        if (minutes <= 0) return "关闭";
        if (minutes == 60) return "1 小时";
        return minutes + " 分钟";
    }

    private final Runnable rotatePhoto = new Runnable() {
        @Override
        public void run() {
            if (!resumed || !hasWindowFocus() || scene() != 0 || previewing || isFinishing() || isDestroyed()) {
                return;
            }
            WallpaperStore.nextIndex(MainActivity.this);
            loadWallpaperAsync(false, true);
            scheduleWallpaperRotate();
        }
    };

    private void scheduleWallpaperRotate() {
        mainHandler.removeCallbacks(rotatePhoto);
        int min = rotateMinutes();
        if (min > 0 && resumed && hasWindowFocus() && scene() == 0) {
            mainHandler.postDelayed(rotatePhoto, min * 60000L);
        }
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused) {
            scheduleClock();
            scheduleWallpaperRotate();
            if (!serviceRequested && resumed) {
                serviceRequested = true;
                startBackgroundService();
            }
        } else {
            mainHandler.removeCallbacks(idle);
            mainHandler.removeCallbacks(rotatePhoto);
        }
    }

    @Override protected void onPause() {
        resumed = false;
        mainHandler.removeCallbacks(idle);
        mainHandler.removeCallbacks(rotatePhoto);
        mainHandler.removeCallbacks(refreshPhoto);
        if (ambient != null && ambient.isShown()) hideClock();
        wakingKey = -1;
        super.onPause();
    }

    private void showClock() {
        mainHandler.removeCallbacks(idle);
        desktop.setAlpha(0f);
        ambient.setVisibility(View.VISIBLE);
        ambient.setAlpha(0f);
        ambient.animate().alpha(1).setDuration(320).start();
        updateClock();
    }

    private void hideClock() {
        ambient.animate().cancel();
        ambient.setVisibility(View.GONE);
        desktop.setAlpha(1f);
        scheduleClock();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        if (code == wakingKey) {
            if (event.getAction() == KeyEvent.ACTION_UP) wakingKey = -1;
            return true;
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN) {
            if (ambient != null && ambient.isShown() && code != KeyEvent.KEYCODE_VOLUME_UP
                    && code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_MUTE) {
                wakingKey = code;
                hideClock();
                return true;
            }
            scheduleClock();
        }
        return super.dispatchKeyEvent(event);
    }

    private void addClock(FrameLayout root) {
        ambient = new LinearLayout(this);
        ambient.setGravity(Gravity.CENTER);
        ambient.setOrientation(LinearLayout.VERTICAL);
        ambient.setBackgroundColor(0x8A050C18);
        ambientTime = new TextView(this);
        ambientTime.setTextSize(126);
        ambientTime.setTextColor(Color.WHITE);
        ambientTime.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        ambientTime.setIncludeFontPadding(false);
        ambient.addView(ambientTime, new LinearLayout.LayoutParams(-2, -2));
        ambientDate = new TextView(this);
        ambientDate.setTextSize(22);
        ambientDate.setLetterSpacing(.08f);
        ambientDate.setTextColor(0xE6FFFFFF);
        ambient.addView(ambientDate, new LinearLayout.LayoutParams(-2, -2));
        ambient.setOnClickListener(v -> hideClock());
        ambient.setVisibility(View.GONE);
        root.addView(ambient, new FrameLayout.LayoutParams(-1, -1));
    }

    private int scene() {
        return getPreferences(MODE_PRIVATE).getInt("scene", 0);
    }

    private void drawScene(int index) {
        if (index == 0) {
            wallpaperView.setImageBitmap(photo);
        } else {
            wallpaperView.setImageDrawable(UiTheme.sceneWallpaperDrawable(index));
        }
        updateClock();
    }

    private Bitmap photo;
    private boolean previewing;
    private void wallpaperCenter() {
        String[] titles = {"必应风景", "深海青", "暮光橙", "午夜蓝"};
        int current = scene();
        String[] rows = {
                titles[0], titles[1], titles[2], titles[3],
                "下一张必应风景",
                "更新最新必应图库",
                "壁纸轮播    " + rotateLabel(rotateMinutes()),
                "立即显示时钟",
                "自动时钟    " + idleLabel(getPreferences(MODE_PRIVATE).getInt("idleMinutes", 0))
        };
        rows[current] += "    ·    当前";
        previewing = true;
        menu("壁纸与时钟", rows, current, (d, choice) -> {
            if (choice == 7) { showClock(); return; }
            if (choice == 8) {
                int[] minutes = {0, 1, 5, 15};
                int selected = java.util.Arrays.binarySearch(minutes, getPreferences(MODE_PRIVATE).getInt("idleMinutes", 0));
                menu("桌面静置后显示时钟", new String[]{"关闭", "1 分钟", "5 分钟", "15 分钟"},
                        Math.max(0, selected), (dialog, pos) -> {
                    getPreferences(MODE_PRIVATE).edit().putInt("idleMinutes", minutes[pos]).apply();
                    scheduleClock();
                    toast("自动时钟 · " + idleLabel(minutes[pos]));
                });
                return;
            }
            if (choice == 6) {
                int[] minutes = {0, 1, 5, 15, 60};
                int selected = java.util.Arrays.binarySearch(minutes, rotateMinutes());
                menu("必应壁纸自动轮播间隔", new String[]{"关闭", "1 分钟", "5 分钟", "15 分钟", "1 小时"},
                        Math.max(0, selected), (dialog, pos) -> {
                    getPreferences(MODE_PRIVATE).edit().putInt("wallpaperRotateMinutes", minutes[pos]).apply();
                    scheduleWallpaperRotate();
                    toast("壁纸轮播 · " + rotateLabel(minutes[pos]));
                });
                return;
            }
            int next = (choice == 4 || choice == 5) ? 0 : choice;
            getPreferences(MODE_PRIVATE).edit().putInt("scene", next).apply();
            drawScene(next);
            scheduleWallpaperRotate();
            if (choice == 4) {
                WallpaperStore.nextIndex(this);
                toast("正在切换下一张壁纸…");
                loadWallpaperAsync(false, true);
            } else if (choice == 5) {
                toast("正在更新最新必应图库…");
                loadWallpaperAsync(true, true);
            }
        }, true);
    }

    private String idleLabel(int minutes) {
        return minutes == 0 ? "关闭" : minutes + " 分钟";
    }

    private void styleIcon(ImageView icon) {
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
    }

    private TextView dateTv;
    private TextView clockTv;

    private LinearLayout dockRow;
    private LinearLayout extraGrid;
    private LinearLayout extraSection;
    private View firstDockTile;
    private ScrollView desktop;
    private TextView selection;
    private final ArrayList<View> tiles = new ArrayList<>();
    private int dockSize, lastColumn, generation;
    private View firstPanelAction;
    private TextView dockHint;
    private List<LauncherAppStore.AppItem> displayed = new ArrayList<>();
    private String restorePackage;
    private final Runnable fadeHint = () -> {
        if (dockHint == null) return;
        if (this.compactMotion) dockHint.setAlpha(0f);
        else dockHint.animate().alpha(0f).setDuration(220).start();
    };

    private void hintBriefly() {
        mainHandler.removeCallbacks(fadeHint);
        dockHint.animate().cancel();
        if (compactMotion) dockHint.setAlpha(1f);
        else if (dockHint.getAlpha() < 1f) dockHint.animate().alpha(1f).setDuration(120).start();
        mainHandler.postDelayed(fadeHint, 4500);
    }

    private void showSelection(View tile, String name) {
        selection.setText(name);
        selection.setAlpha(1f);
        Runnable position = () -> {
            if (!tile.hasFocus() || tile.getWidth() == 0) return;
            View parent = (View) selection.getParent();
            int avail = parent != null ? parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight() : 0;
            if (avail <= 0) return;
            float pillW = selection.getWidth();
            if (pillW <= 0) {
                selection.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
                pillW = selection.getMeasuredWidth();
            }
            int[] xy = new int[2];
            int[] origin = new int[2];
            tile.getLocationInWindow(xy);
            dockRow.getLocationInWindow(origin);
            float center = xy[0] - origin[0] + tile.getWidth() / 2f + dp(22);
            float half = pillW / 2f;
            float clamped = Math.max(half, Math.min(avail - half, center));
            selection.setTranslationX(clamped - avail / 2f);
        };
        if (tile.getWidth() > 0 && selection.getWidth() > 0) position.run();
        else selection.post(position);
        hintBriefly();
    }
    private int preferredColumn;
    private View panelOrigin;
    private android.animation.ObjectAnimator movement;

    private void reveal(View target) {
        if (desktop.getHeight() == 0) {
            desktop.post(() -> { if (target.hasFocus()) reveal(target); });
            return;
        }
        int y = 0;
        if (tiles.indexOf(target) >= dockSize) {
            View row = (View)target.getParent();
            int origin = extraSection.getTop();
            int top = origin + extraGrid.getTop() + row.getTop();
            int bottom = top + row.getHeight() + dp(32);
            y = Math.max(origin, Math.min(desktop.getScrollY(), top - dp(28)));
            y = Math.max(y, bottom - desktop.getHeight());
            if (row == extraGrid.getChildAt(0)) y = origin;
        }
        if (movement != null) movement.cancel();
        if (desktop.getScrollY() == y) return;
        movement = android.animation.ObjectAnimator.ofInt(desktop, "scrollY", y);
        movement.setDuration(compactMotion ? 125 : 175);
        movement.setInterpolator(new android.view.animation.DecelerateInterpolator());
        movement.start();
    }

    private void homeRow() {
        if (tiles.isEmpty()) return;
        View target = tiles.get(Math.min(lastColumn, Math.max(0, dockSize - 1)));
        target.requestFocus();
        reveal(target);
    }

    private boolean navigate(View v, int key, KeyEvent event) {
        if (event.getAction() != KeyEvent.ACTION_DOWN || tiles.isEmpty()) return false;
        if (event.isLongPress() && focusedApp != null && tiles.contains(v)
                && (key == KeyEvent.KEYCODE_DPAD_CENTER || key == KeyEvent.KEYCODE_ENTER
                || key == KeyEvent.KEYCODE_NUMPAD_ENTER)) {
            v.cancelLongPress();
            v.setPressed(false);
            return v.performLongClick();
        }
        int i = tiles.indexOf(v);
        if (v == topControlBtn || v == transferShortcut || v == perfShortcut) {
            if (key == KeyEvent.KEYCODE_DPAD_LEFT && v != transferShortcut)
                (v == topControlBtn ? perfShortcut : transferShortcut).requestFocus();
            if (key == KeyEvent.KEYCODE_DPAD_RIGHT && v != topControlBtn)
                (v == transferShortcut ? perfShortcut : topControlBtn).requestFocus();
            if (key == KeyEvent.KEYCODE_DPAD_DOWN) homeRow();
            return key >= KeyEvent.KEYCODE_DPAD_UP && key <= KeyEvent.KEYCODE_DPAD_RIGHT;
        }
        if (i < 0) return false;
        boolean dock = i < dockSize;
        int col = dock ? i : (i - dockSize) % gridColumns;
        int next = i;
        switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT:
                if (col > 0) next--;
                break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                if (col < (dock ? dockSize : gridColumns) - 1 && i + 1 < (dock ? dockSize : tiles.size())) next++;
                break;
            case KeyEvent.KEYCODE_DPAD_UP:
                if (dock) topControlBtn.requestFocus();
                else if (i < dockSize + gridColumns) {
                    lastColumn = Math.min(dockReturnColumn, dockSize - 1);
                    homeRow();
                } else next = i - col - gridColumns + preferredColumn;
                break;
            case KeyEvent.KEYCODE_DPAD_DOWN:
                int start = dock ? dockSize : i - col + gridColumns;
                if (start < tiles.size()) next = Math.min(start +
                        (dock ? mapColumn(col, dockSize, gridColumns) : col), tiles.size() - 1);
                break;
            default: return false;
        }
        if (next != i) {
            if (dock && key == KeyEvent.KEYCODE_DPAD_DOWN) {
                dockReturnColumn = col;
                preferredColumn = (next - dockSize) % gridColumns;
            } else if (!dock && (key == KeyEvent.KEYCODE_DPAD_LEFT || key == KeyEvent.KEYCODE_DPAD_RIGHT)) {
                preferredColumn = (next - dockSize) % gridColumns;
                dockReturnColumn = mapColumn(preferredColumn, gridColumns, dockSize);
            }
            tiles.get(next).requestFocus();
        }
        return true;
    }
    private View topControlBtn, transferShortcut, perfShortcut;
    private FrameLayout overlayScrim;
    private boolean compactMotion;
    private boolean panelVisible() {
        return overlayScrim != null && overlayScrim.isShown();
    }
    private TextView overlayClockTv;
    private TextView overlayDateTv;
    private TextView overlayVolTv;
    private View overlayVolFill;
    private TextView overlayWallpaperMetaTv;
    private TextView extraCountTv;
    private TextView overlayStatusTv;
    private ImageView overlayNetIconView;
    private NetworkIcon overlayNetIcon;
    private ImageView heroNetIconView;
    private NetworkIcon heroNetIcon;
    private final java.util.concurrent.atomic.AtomicBoolean netRefreshInFlight = new java.util.concurrent.atomic.AtomicBoolean(false);
    private volatile NetworkIcon.Status lastNetStatus;
    private volatile String lastLocalIp = "";
    private LauncherAppStore.AppItem focusedApp;
    private boolean receiversRegistered = false;

    private final BroadcastReceiver systemReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || isFinishing()) return;
            String act = intent.getAction();
            if (Intent.ACTION_TIME_TICK.equals(act) || Intent.ACTION_TIME_CHANGED.equals(act)) {
                updateClock();
            } else if (android.net.ConnectivityManager.CONNECTIVITY_ACTION.equals(act)
                    || android.net.wifi.WifiManager.RSSI_CHANGED_ACTION.equals(act)) {
                updateNetworkIcons();
            } else if (Intent.ACTION_PACKAGE_ADDED.equals(act)
                    || Intent.ACTION_PACKAGE_REMOVED.equals(act)
                    || Intent.ACTION_PACKAGE_CHANGED.equals(act)) {
                reloadAppsAsync();
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        density = getResources().getDisplayMetrics().density;

        compactMotion = "CM311-1s-ZG".equalsIgnoreCase(Build.MODEL)
                || ((android.app.ActivityManager)getSystemService(ACTIVITY_SERVICE)).isLowRamDevice();
        ioPool.execute(() -> {
            Bitmap cached = WallpaperStore.loadCachedOrFallback(this);
            mainHandler.post(() -> {
                if (isDestroyed() || isFinishing() || photo != null) return;
                photo = cached;
                if (scene() == 0 && !previewing) drawScene(0);
            });
        });
        reloadAppsAsync();
        if (!RootPolicyManager.getConfigFile(this).exists()) {
            RootPolicyManager.savePolicy(this, RootPolicyManager.loadPolicy(this));
        }
        // Keep libpcapcmcc / perfprofd stopped and Dangbei idle when our launcher is active.
        ioPool.execute(() -> {
            String cmd = PerfOptimizer.buildProbeDisableCommands();
            if (HomeIntegration.enabled(this)) {
                cmd += "; if pidof com.dangbei.tvlauncher >/dev/null 2>&1; then "
                        + HomeIntegration.buildDangbeiBackgroundCommand(true) + "; fi";
            }
            RootPolicyManager.execRoot(cmd, 6000);
        });
        buildAerialUi();
        registerSystemReceivers();
        mainHandler.postDelayed(refreshPhoto, 2500);

    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (!Intent.ACTION_MAIN.equals(intent.getAction())) return;
        if (ambient.isShown()) hideClock();
        if (panelVisible()) hideControlOverlay();
        if (activeMenu != null) activeMenu.dismiss();
        homeRow();
        scheduleClock();
    }

    private android.app.Dialog activeMenu;

    @Override
    protected void onResume() {
        super.onResume();
        HomeIntegration.noteVisible(this);
        resumed = true;
        scheduleClock();
        scheduleWallpaperRotate();
        int curFont = UiTheme.getFontSizeId(this);
        if (curFont != appliedFontId) {
            buildAerialUi();
            loadWallpaperAsync(false, false);
            reloadAppsAsync();
        } else if (scene() == 0 && WallpaperStore.isPoolStale(this)) {
            mainHandler.removeCallbacks(refreshPhoto);
            mainHandler.postDelayed(refreshPhoto, 1500);
        }
        updateClock();

    }

    @Override
    public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            LauncherAppStore.trimMemory();
            WallpaperStore.trimMemory();
        }
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacks(refreshPhoto);
        mainHandler.removeCallbacks(rotatePhoto);
        mainHandler.removeCallbacks(fadeHint);
        if (movement != null) movement.cancel();
        if (receiversRegistered) {
            try {
                unregisterReceiver(systemReceiver);
            } catch (Exception ignored) {
            }
            receiversRegistered = false;
        }
        ioPool.shutdownNow();
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (overlayScrim != null && overlayScrim.getVisibility() == View.VISIBLE) {
            hideControlOverlay();
            return;
        }
        homeRow();
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        if (keyCode == KeyEvent.KEYCODE_MENU) {
            if (event.getRepeatCount() > 0) return true;
            if (overlayScrim != null && overlayScrim.getVisibility() == View.VISIBLE) {
                hideControlOverlay();
                return true;
            }
            if (focusedApp != null) {
                showAppActionDialog(focusedApp);
                return true;
            }
            showControlOverlay();
            return true;
        }
        return super.onKeyDown(keyCode, event);
    }

    private void startBackgroundService() {
        Intent svc = new Intent(this, TvManagerService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
    }

    private void registerSystemReceivers() {
        if (receiversRegistered) return;
        IntentFilter timeFilter = new IntentFilter();
        timeFilter.addAction(Intent.ACTION_TIME_TICK);
        timeFilter.addAction(Intent.ACTION_TIME_CHANGED);
        timeFilter.addAction(android.net.ConnectivityManager.CONNECTIVITY_ACTION);
        timeFilter.addAction(android.net.wifi.WifiManager.RSSI_CHANGED_ACTION);
        registerReceiver(systemReceiver, timeFilter);

        IntentFilter pkgFilter = new IntentFilter();
        pkgFilter.addAction(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pkgFilter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pkgFilter.addDataScheme("package");
        registerReceiver(systemReceiver, pkgFilter);
        receiversRegistered = true;
    }

    private void buildAerialUi() {
        appliedFontId = UiTheme.getFontSizeId(this);
        fontScale = UiTheme.getFontScale(appliedFontId);
        int screenH = getResources().getDisplayMetrics().heightPixels;

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(0xFF0F172A);

        // Layer 1: Full-bleed cinematic wallpaper (vignette is baked off-thread into the RGB_565 bitmap)
        wallpaperView = new ImageView(this);
        wallpaperView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        root.addView(wallpaperView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Layer 2: Scrollable Aerial viewport (Hero screen = exact full screen height, Extra apps below)
        if (movement != null) movement.cancel();
        ScrollView scroll = desktop = new ScrollView(this) {
            @Override protected int computeScrollDeltaToGetChildRectOnScreen(android.graphics.Rect rect) {
                return 0; // Focus transitions use full rows and preserve the clock on the first screen.
            }
        };
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        scroll.setClipChildren(false);
        scroll.setClipToPadding(false);

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setClipChildren(false);
        page.setClipToPadding(false);

        // === HERO FIRST SCREEN (exact 100% TV height: Clock top-left, Control icon top-right, Glass Dock at bottom) ===
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(44), dp(34), dp(44), dp(32));
        hero.setClipChildren(false);
        hero.setClipToPadding(false);

        // Top row: Clock + Control Center icon
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout clockCol = new LinearLayout(this);
        clockCol.setOrientation(LinearLayout.VERTICAL);

        dateTv = new TextView(this);
        dateTv.setTextColor(0xE8FFFFFF);
        dateTv.setTextSize(sp(15));
        dateTv.setLetterSpacing(0.03f);
        clockCol.addView(dateTv);

        clockTv = new TextView(this);
        clockTv.setTextColor(Color.WHITE);
        clockTv.setTypeface(Typeface.create("sans-serif-light", Typeface.NORMAL));
        clockTv.setTextSize(sp(74));
        clockTv.setIncludeFontPadding(false);
        clockCol.addView(clockTv);

        topRow.addView(clockCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Top-right minimalist Control Center trigger (like Aerial's top-right toggle)
        topRow.setClipChildren(false);
        LinearLayout netChip = new LinearLayout(this);
        netChip.setGravity(Gravity.CENTER);
        netChip.setPadding(dp(11), dp(10), dp(11), dp(10));
        GradientDrawable netBg = new GradientDrawable();
        netBg.setCornerRadius(dp(24));
        netBg.setColor(0x7A0C1626);
        netBg.setStroke(dp(1), 0x33FFFFFF);
        netChip.setBackground(netBg);
        heroNetIcon = new NetworkIcon(dp(20), Color.WHITE);
        heroNetIconView = new ImageView(this);
        heroNetIconView.setImageDrawable(heroNetIcon);
        netChip.addView(heroNetIconView, new LinearLayout.LayoutParams(dp(20), dp(20)));
        LinearLayout.LayoutParams netLp = new LinearLayout.LayoutParams(-2, -2);
        netLp.rightMargin = dp(10);
        topRow.addView(netChip, netLp);

        transferShortcut = buildTopControlTrigger(3, "传文件", ControlCenterActivity.TAB_TRANSFER);
        perfShortcut = buildTopControlTrigger(5, "性能", ControlCenterActivity.TAB_SECURITY);
        for (View chip : new View[]{transferShortcut, perfShortcut}) {
            chip.setOnKeyListener(this::navigate);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(12);
            topRow.addView(chip, lp);
        }
        topControlBtn = buildTopControlTrigger(6, "控制中心", -1);
        topControlBtn.setOnKeyListener(this::navigate);
        topRow.addView(topControlBtn);

        hero.addView(topRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Flexible breathing space showcasing the full-screen Bing wallpaper
        View skySpacer = new View(this);
        hero.addView(skySpacer, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Bottom Liquid Glass Dock Bar (Aerial signature translucent capsule holding 5 primary tiles)
        selection = new TextView(this);
        selection.setSingleLine(true);
        selection.setEllipsize(TextUtils.TruncateAt.END);
        selection.setTextColor(Color.WHITE);
        selection.setTextSize(sp(19));
        selection.setGravity(Gravity.CENTER);
        selection.setTypeface(Typeface.DEFAULT_BOLD);
        selection.setBackground(UiTheme.createBadgeDrawable(0xB8091220, dp(20)));
        selection.setPadding(dp(20), dp(6), dp(20), dp(6));
        LinearLayout.LayoutParams selLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        selLp.gravity = Gravity.CENTER_HORIZONTAL;
        hero.addView(selection, selLp);
        View labelGap = new View(this);
        hero.addView(labelGap, new LinearLayout.LayoutParams(-1, dp(14)));
        LinearLayout glassDock = new LinearLayout(this);
        glassDock.setOrientation(LinearLayout.VERTICAL);
        glassDock.setPadding(dp(24), dp(20), dp(24), dp(20));
        glassDock.setClipChildren(false);
        glassDock.setClipToPadding(false);
        GradientDrawable dockBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0x7A243449, 0xB80A1220});
        dockBg.setCornerRadius(dp(34));
        dockBg.setStroke(dp(1), 0x38FFFFFF);
        glassDock.setBackground(dockBg);

        dockRow = new LinearLayout(this);
        dockRow.setOrientation(LinearLayout.HORIZONTAL);
        dockRow.setGravity(Gravity.CENTER_VERTICAL);
        dockRow.setClipChildren(false);
        dockRow.setClipToPadding(false);
        glassDock.addView(dockRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        hero.addView(glassDock, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView hint = dockHint = new TextView(this);
        hint.setText("↓  全部应用    ·    长按确认键整理");
        hint.setTextSize(sp(13));
        hint.setLetterSpacing(0.04f);
        hint.setTextColor(0xC9FFFFFF);
        hint.setGravity(Gravity.CENTER);
        hint.setPadding(0, dp(12), 0, 0);
        hero.addView(hint);
        page.addView(hero, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, screenH));

        // === BELOW-THE-FOLD: Remaining Apps Grid (translucent frosted scrim over live wallpaper) ===
        extraSection = new LinearLayout(this);
        extraSection.setOrientation(LinearLayout.VERTICAL);
        extraSection.setPadding(dp(64), dp(46), dp(64), dp(42));
        extraSection.setMinimumHeight(screenH);
        GradientDrawable extraBg = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                new int[]{0xB807101E, 0xE8060C17});
        extraSection.setBackground(extraBg);

        LinearLayout extraHeader = new LinearLayout(this);
        extraHeader.setOrientation(LinearLayout.HORIZONTAL);
        extraHeader.setGravity(Gravity.CENTER_VERTICAL);
        extraHeader.setPadding(0, 0, 0, dp(30));

        TextView library = new TextView(this);
        library.setText("更多应用");
        library.setTextSize(sp(28));
        library.setTextColor(Color.WHITE);
        library.setTypeface(Typeface.DEFAULT_BOLD);
        extraHeader.addView(library);

        extraCountTv = new TextView(this);
        extraCountTv.setTextSize(sp(13));
        extraCountTv.setTextColor(0xCCF0F6FF);
        extraCountTv.setBackground(UiTheme.createBadgeDrawable(0x26FFFFFF, dp(12)));
        extraCountTv.setPadding(dp(11), dp(4), dp(11), dp(4));
        LinearLayout.LayoutParams eclp = new LinearLayout.LayoutParams(-2, -2);
        eclp.leftMargin = dp(14);
        extraHeader.addView(extraCountTv, eclp);

        View extraSpacer = new View(this);
        extraHeader.addView(extraSpacer, new LinearLayout.LayoutParams(0, 1, 1f));

        TextView backHint = new TextView(this);
        backHint.setText("↑  返回桌面");
        backHint.setTextSize(sp(13));
        backHint.setTextColor(0xAAFFFFFF);
        extraHeader.addView(backHint);
        extraSection.addView(extraHeader);
        extraSection.setClipChildren(false);
        extraSection.setClipToPadding(false);

        extraGrid = new LinearLayout(this);
        extraGrid.setOrientation(LinearLayout.VERTICAL);
        extraGrid.setClipChildren(false);
        extraGrid.setClipToPadding(false);
        extraSection.addView(extraGrid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        page.addView(extraSection, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        scroll.addView(page);
        root.addView(scroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        // Layer 4: Aerial-style Floating Glass Control Center Overlay (hidden until triggered)
        overlayScrim = null;

        addClock(root);
        drawScene(scene());
        // Give cached content a short chance to join the first frame without blocking input.
        root.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            private long deadline;
            @Override public boolean onPreDraw() {
                if (deadline == 0) deadline = android.os.SystemClock.uptimeMillis() + 80;
                boolean ready = firstDockTile != null && (photo != null || scene() != 0);
                if (!ready && android.os.SystemClock.uptimeMillis() < deadline) {
                    root.postInvalidateOnAnimation();
                    return false;
                }
                root.getViewTreeObserver().removeOnPreDrawListener(this);
                android.util.Log.i("CM311Frame", "first draw dock=" + (firstDockTile != null)
                        + " photo=" + (photo != null));
                return true;
            }
        });
        setContentView(root);
    }

    private View buildTopControlTrigger(int kind, String title, int tab) {
        final LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(16), dp(10), dp(16), dp(10));
        pill.setFocusable(true);
        pill.setClickable(true);

        GradientDrawable normal = new GradientDrawable();
        normal.setCornerRadius(dp(24));
        normal.setColor(0x7A0C1626);
        normal.setStroke(dp(1), 0x33FFFFFF);

        GradientDrawable focused = new GradientDrawable();
        focused.setCornerRadius(dp(24));
        focused.setColor(0xF5FFFFFF);
        focused.setStroke(dp(1.5f), Color.WHITE);

        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, focused);
        bg.addState(new int[]{}, normal);
        pill.setBackground(bg);

        final RailIcon iconNormal = new RailIcon(kind, dp(20), Color.WHITE);
        final RailIcon iconFocused = new RailIcon(kind, dp(20), 0xFF0F172A);
        final ImageView iv = new ImageView(this);
        iv.setImageDrawable(iconNormal);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(20), dp(20));
        ilp.rightMargin = dp(8);
        pill.addView(iv, ilp);

        final TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(sp(14));
        pill.addView(tv);

        pill.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                if (hasFocus) selection.setAlpha(0f);
                float s = hasFocus ? 1.07f : 1.0f;
                v.animate().cancel();
                if (compactMotion) {
                    v.setScaleX(s);
                    v.setScaleY(s);
                } else {
                    v.animate().scaleX(s).scaleY(s).setDuration(110).start();
                }
                tv.setTextColor(hasFocus ? 0xFF0F172A : Color.WHITE);
                iv.setImageDrawable(hasFocus ? iconFocused : iconNormal);
                if (hasFocus) {
                    focusedApp = null;
                    reveal(v);
                }
            }
        });
        pill.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (tab < 0) showControlOverlay();
                else openControlCenter(tab);
            }
        });
        return pill;
    }

    private FrameLayout buildControlCenterOverlay() {
        FrameLayout scrim = new FrameLayout(this);
        scrim.setBackgroundColor(0x66000000);
        scrim.setClickable(true);
        scrim.setFocusable(false);
        scrim.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideControlOverlay();
            }
        });

        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(22), dp(24), dp(22));
        GradientDrawable panelBg = new GradientDrawable();
        panelBg.setCornerRadius(dp(26));
        panelBg.setColor(0xF21A2332);
        panel.setClickable(true);
        panel.setFocusable(false);
        panelBg.setStroke(dp(1), 0x45FFFFFF);
        panel.setBackground(panelBg);

        overlayClockTv = new TextView(this);
        overlayClockTv.setTextColor(Color.WHITE);
        overlayClockTv.setTypeface(Typeface.DEFAULT_BOLD);
        overlayClockTv.setTextSize(sp(28));
        panel.addView(overlayClockTv);

        overlayDateTv = new TextView(this);
        overlayDateTv.setTextColor(0xB3FFFFFF);
        overlayDateTv.setTextSize(sp(13));
        overlayDateTv.setPadding(0, dp(2), 0, dp(18));
        panel.addView(overlayDateTv);

        // 3 circular quick tiles (Transfer, Cast, Settings) just like Aerial Control Center
        LinearLayout iconRow = new LinearLayout(this);
        iconRow.setOrientation(LinearLayout.HORIZONTAL);
        iconRow.setGravity(Gravity.CENTER);
        iconRow.setPadding(0, 0, 0, dp(18));
        iconRow.setClipChildren(false);
        iconRow.setClipToPadding(false);
        iconRow.addView(firstPanelAction = makeOverlayCircleAction(3, "传文件", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideControlOverlay();
                openControlCenter(ControlCenterActivity.TAB_TRANSFER);
            }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        iconRow.addView(makeOverlayCircleAction(4, "投屏", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideControlOverlay();
                openControlCenter(ControlCenterActivity.TAB_CAST);
            }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        iconRow.addView(makeOverlayCircleAction(5, "性能", v -> {
            hideControlOverlay();
            openControlCenter(ControlCenterActivity.TAB_SECURITY);
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        iconRow.addView(makeOverlayCircleAction(6, "设置", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideControlOverlay();
                openControlCenter(ControlCenterActivity.TAB_SETTINGS);
            }
        }), new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        panel.addView(iconRow);

        View panelDiv = new View(this);
        panelDiv.setBackgroundColor(0x1FFFFFFF);
        LinearLayout.LayoutParams pdlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        pdlp.bottomMargin = dp(16);
        panel.addView(panelDiv, pdlp);

        // Volume quick row with live horizontal meter
        LinearLayout volRow = makeOverlayRow();
        volRow.setOrientation(LinearLayout.VERTICAL);
        LinearLayout volTop = new LinearLayout(this);
        volTop.setOrientation(LinearLayout.HORIZONTAL);
        volTop.setGravity(Gravity.CENTER_VERTICAL);
        overlayVolTv = new TextView(this);
        overlayVolTv.setTextColor(Color.WHITE);
        overlayVolTv.setTextSize(sp(14));
        volTop.addView(overlayVolTv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView volHint = new TextView(this);
        volHint.setText("左右键调节");
        volHint.setTextColor(0x99FFFFFF);
        volHint.setTextSize(sp(12));
        volTop.addView(volHint);
        volRow.addView(volTop, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        android.widget.FrameLayout volTrack = new android.widget.FrameLayout(this);
        volTrack.setBackground(UiTheme.createBadgeDrawable(0x28FFFFFF, dp(4)));
        overlayVolFill = new View(this);
        overlayVolFill.setBackground(UiTheme.createBadgeDrawable(0xFF7EC8FF, dp(4)));
        volTrack.addView(overlayVolFill, new android.widget.FrameLayout.LayoutParams(0, dp(6)));
        LinearLayout.LayoutParams vtlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6));
        vtlp.topMargin = dp(9);
        volRow.addView(volTrack, vtlp);

        volRow.setOnKeyListener(new View.OnKeyListener() {
            @Override
            public boolean onKey(View v, int keyCode, KeyEvent event) {
                if (event.getAction() != KeyEvent.ACTION_DOWN) return false;
                AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                if (am == null) return false;
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0);
                    updateOverlayStatus();
                    return true;
                } else if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) {
                    am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0);
                    updateOverlayStatus();
                    return true;
                }
                return false;
            }
        });
        panel.addView(volRow);

        // Switch Bing Daily Wallpaper (with subtle current photo name)
        LinearLayout wallRow = makeOverlayRow();
        TextView wallTitle = new TextView(this);
        wallTitle.setText("壁纸与时钟");
        wallTitle.setTextColor(Color.WHITE);
        wallTitle.setTextSize(sp(14));
        wallRow.addView(wallTitle, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        overlayWallpaperMetaTv = new TextView(this);
        overlayWallpaperMetaTv.setTextColor(0x99FFFFFF);
        overlayWallpaperMetaTv.setTextSize(sp(12));
        overlayWallpaperMetaTv.setSingleLine(true);
        overlayWallpaperMetaTv.setEllipsize(TextUtils.TruncateAt.END);
        overlayWallpaperMetaTv.setMaxWidth(dp(150));
        overlayWallpaperMetaTv.setPadding(0, 0, dp(8), 0);
        wallRow.addView(overlayWallpaperMetaTv);
        TextView wallArrow = new TextView(this);
        wallArrow.setText("›");
        wallArrow.setTextColor(0x99FFFFFF);
        wallArrow.setTextSize(sp(16));
        wallRow.addView(wallArrow);
        wallRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideControlOverlay();
                wallpaperCenter();
            }
        });
        panel.addView(wallRow);

        // Root & Performance Manager
        panel.addView(makeOverlayTextAction("权限管理与审计", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideControlOverlay();
                openControlCenter(ControlCenterActivity.TAB_ROOT);
            }
        }));

        // One-click clean memory
        panel.addView(makeOverlayTextAction("一键清理后台内存", new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                hideControlOverlay();
                ioPool.execute(new Runnable() {
                    @Override
                    public void run() {
                        RootPolicyManager.execRoot("am kill-all; sync; echo 3 > /proc/sys/vm/drop_caches");
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                toast("后台内存已释放");

                            }
                        });
                    }
                });
            }
        }));

        LinearLayout overlayFoot = new LinearLayout(this);
        overlayFoot.setOrientation(LinearLayout.HORIZONTAL);
        overlayFoot.setGravity(Gravity.CENTER_VERTICAL);
        overlayFoot.setPadding(dp(4), dp(12), 0, 0);
        overlayNetIcon = new NetworkIcon(dp(16), 0xB3FFFFFF);
        overlayNetIconView = new ImageView(this);
        overlayNetIconView.setImageDrawable(overlayNetIcon);
        LinearLayout.LayoutParams onilp = new LinearLayout.LayoutParams(dp(16), dp(16));
        onilp.rightMargin = dp(8);
        overlayFoot.addView(overlayNetIconView, onilp);
        overlayStatusTv = new TextView(this);
        overlayStatusTv.setTextColor(0xB3FFFFFF);
        overlayStatusTv.setTextSize(sp(12));
        overlayFoot.addView(overlayStatusTv);
        panel.addView(overlayFoot);

        FrameLayout.LayoutParams plp = new FrameLayout.LayoutParams(dp(390), FrameLayout.LayoutParams.WRAP_CONTENT);
        plp.gravity = Gravity.TOP | Gravity.END;
        plp.topMargin = dp(28);
        plp.rightMargin = dp(36);
        scrim.addView(panel, plp);
        return scrim;
    }

    private View makeOverlayCircleAction(final int iconKind, String label, View.OnClickListener listener) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setFocusable(true);
        wrap.setClickable(true);

        final LinearLayout circle = new LinearLayout(this);
        circle.setGravity(Gravity.CENTER);
        GradientDrawable n = new GradientDrawable();
        n.setShape(GradientDrawable.OVAL);
        n.setColor(0x28FFFFFF);
        GradientDrawable f = new GradientDrawable();
        f.setShape(GradientDrawable.OVAL);
        f.setColor(Color.WHITE);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_selected}, f);
        bg.addState(new int[]{}, n);
        circle.setBackground(bg);

        final RailIcon iconNormal = new RailIcon(iconKind, dp(22), Color.WHITE);
        final RailIcon iconFocused = new RailIcon(iconKind, dp(22), 0xFF0F172A);
        final ImageView iv = new ImageView(this);
        iv.setImageDrawable(iconNormal);
        circle.addView(iv, new LinearLayout.LayoutParams(dp(22), dp(22)));

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(dp(54), dp(54));
        clp.bottomMargin = dp(6);
        wrap.addView(circle, clp);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(0xE6FFFFFF);
        tv.setGravity(Gravity.CENTER);
        tv.setTextSize(sp(14));
        wrap.addView(tv);

        wrap.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                circle.setSelected(hasFocus);
                float s = hasFocus ? 1.10f : 1.0f;
                circle.animate().cancel();
                if (compactMotion) {
                    circle.setScaleX(s);
                    circle.setScaleY(s);
                } else {
                    circle.animate().scaleX(s).scaleY(s).setDuration(100).start();
                }
                iv.setImageDrawable(hasFocus ? iconFocused : iconNormal);
            }
        });
        wrap.setOnClickListener(listener);
        return wrap;
    }

    private LinearLayout makeOverlayRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(11), dp(14), dp(11));
        row.setFocusable(true);
        row.setClickable(true);

        GradientDrawable n = new GradientDrawable();
        n.setCornerRadius(dp(14));
        n.setColor(0x1CFFFFFF);
        GradientDrawable f = new GradientDrawable();
        f.setCornerRadius(dp(14));
        f.setColor(0x3DFFFFFF);
        f.setStroke(dp(1.5f), Color.WHITE);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, f);
        bg.addState(new int[]{}, n);
        row.setBackground(bg);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private View makeOverlayTextAction(String title, View.OnClickListener listener) {
        LinearLayout row = makeOverlayRow();
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(Color.WHITE);
        tv.setTextSize(sp(14));
        row.addView(tv, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = new TextView(this);
        arrow.setText("›");
        arrow.setTextColor(0x99FFFFFF);
        arrow.setTextSize(sp(16));
        row.addView(arrow);
        row.setOnClickListener(listener);
        return row;
    }

    private void showControlOverlay() {
        if (overlayScrim == null) {
            overlayScrim = buildControlCenterOverlay();
            ((FrameLayout)desktop.getParent()).addView(overlayScrim, new FrameLayout.LayoutParams(-1, -1));
        }
        panelOrigin = getCurrentFocus();
        updateOverlayStatus();
        desktop.setDescendantFocusability(android.view.ViewGroup.FOCUS_BLOCK_DESCENDANTS);
        desktop.setFocusable(false);
        overlayScrim.setVisibility(View.VISIBLE);
        mainHandler.removeCallbacks(fadeHint);
        dockHint.animate().cancel();
        dockHint.setAlpha(0f);
        desktop.animate().alpha(.36f).setDuration(160).start();
        View panel = overlayScrim.getChildAt(0);
        panel.setAlpha(0f);
        panel.setTranslationX(dp(24));
        panel.animate().alpha(1f).translationX(0).setDuration(160).start();
        firstPanelAction.requestFocus();
        panel.post(() -> {
            if (overlayScrim.isShown() && !panel.hasFocus()) firstPanelAction.requestFocus();
        });
    }

    private void hideControlOverlay() {
        desktop.setDescendantFocusability(android.view.ViewGroup.FOCUS_AFTER_DESCENDANTS);
        desktop.animate().cancel();
        desktop.setAlpha(1f);
        overlayScrim.setVisibility(View.GONE);
        if (panelOrigin == null || !panelOrigin.isAttachedToWindow() || !panelOrigin.requestFocus()) homeRow();
    }

    private void updateOverlayStatus() {
        Date now = new Date();
        if (overlayClockTv != null) {
            overlayClockTv.setText(new SimpleDateFormat("HH:mm", Locale.US).format(now));
        }
        if (overlayDateTv != null) {
            overlayDateTv.setText(new SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(now));
        }
        if (overlayVolTv != null) {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            int cur = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : 0;
            int max = am != null ? Math.max(1, am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)) : 15;
            overlayVolTv.setText("媒体音量  " + cur + " / " + max);
            if (overlayVolFill != null) {
                final float ratio = Math.min(1f, Math.max(0f, (float) cur / max));
                final View parent = (View) overlayVolFill.getParent();
                Runnable applyWidth = () -> {
                    if (parent == null || overlayVolFill == null) return;
                    int total = parent.getWidth();
                    if (total > 0) {
                        android.view.ViewGroup.LayoutParams lp = overlayVolFill.getLayoutParams();
                        lp.width = Math.max(cur > 0 ? dp(6) : 0, Math.round(total * ratio));
                        overlayVolFill.setLayoutParams(lp);
                    }
                };
                if (parent != null && parent.getWidth() > 0) applyWidth.run();
                else if (parent != null) parent.post(applyWidth);
            }
        }
        if (overlayWallpaperMetaTv != null) {
            String[] names = {"必应风景", "深海青", "暮光橙", "午夜蓝"};
            int sc = scene();
            if (sc == 0) {
                String bt = WallpaperStore.getCurrentTitle(this);
                overlayWallpaperMetaTv.setText(bt == null || bt.isEmpty() ? names[0] : bt);
            } else {
                overlayWallpaperMetaTv.setText(names[Math.min(names.length - 1, Math.max(0, sc))]);
            }
        }
        updateNetworkIcons();
    }

    private void applyNetworkIconsUi(NetworkIcon.Status st, String ip) {
        if (st == null || isFinishing() || isDestroyed()) return;
        int heroColor = st.isConnected() ? Color.WHITE : 0xFFFFB469;
        if (heroNetIcon != null) {
            heroNetIcon.update(st, heroColor);
        }
        if (overlayNetIcon != null) {
            overlayNetIcon.update(st, st.isConnected() ? 0xFF74E2AF : 0xFFFFB469);
        }
        if (overlayStatusTv != null) {
            overlayStatusTv.setText(!st.isConnected() || ip == null || ip.startsWith("127.") || "0.0.0.0".equals(ip)
                    ? "未连接局域网"
                    : (st.label + "   ·   " + ip));
        }
    }

    private void updateNetworkIcons() {
        NetworkIcon.Status cached = lastNetStatus;
        if (cached != null) {
            applyNetworkIconsUi(cached, lastLocalIp);
        }
        if (!netRefreshInFlight.compareAndSet(false, true)) return;
        ioPool.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    final NetworkIcon.Status st = NetworkIcon.queryStatus(MainActivity.this);
                    final String ip = st.isConnected() ? RootPolicyManager.getLocalIpv4() : "";
                    lastNetStatus = st;
                    lastLocalIp = ip;
                    mainHandler.post(new Runnable() {
                        @Override
                        public void run() {
                            applyNetworkIconsUi(st, ip);
                        }
                    });
                } catch (Exception ignored) {
                } finally {
                    netRefreshInFlight.set(false);
                }
            }
        });
    }

    private void updateClock() {
        if (clockTv == null || dateTv == null) return;
        updateNetworkIcons();
        Date now = new Date();
        clockTv.setText(new SimpleDateFormat("HH:mm", Locale.US).format(now));
        String baseDate = new SimpleDateFormat("M月d日 EEEE", Locale.CHINA).format(now);
        if (scene() == 0) {
            String title = WallpaperStore.getCurrentTitle(this);
            dateTv.setText(title == null || title.isEmpty() ? baseDate : (baseDate + "   ·   " + title));
        } else {
            dateTv.setText(baseDate);
        }
        if (ambient != null && ambient.isShown()) {
            ambientTime.setText(clockTv.getText());
            ambientDate.setText(dateTv.getText());
            int step = (int)(now.getTime() / 60000L % 4);
            ambientTime.setTranslationX(dp(step < 2 ? -18 : 18));
            ambientDate.setTranslationX(ambientTime.getTranslationX());
            ambientTime.setTranslationY(dp(step % 2 == 0 ? -14 : 14));
            ambientDate.setTranslationY(ambientTime.getTranslationY());
        }
        if (overlayScrim != null && overlayScrim.isShown()) updateOverlayStatus();
    }

    private final Runnable refreshPhoto = () -> loadWallpaperAsync(false, true);

    private void applyPhotoSmoothly(final Bitmap bmp, final boolean animateSwap) {
        if (wallpaperView == null || bmp == null || isFinishing() || isDestroyed()) return;
        boolean hadPhoto = (photo != null);
        photo = bmp;
        if (previewing || scene() != 0) return;
        if (!animateSwap || !hadPhoto) {
            drawScene(0);
            return;
        }
        wallpaperView.animate().cancel();
        wallpaperView.animate().alpha(0.76f).setDuration(150).withEndAction(() -> {
            if (wallpaperView == null || isFinishing() || isDestroyed()) return;
            if (!previewing && scene() == 0) drawScene(0);
            wallpaperView.animate().alpha(1f).setDuration(260).start();
        }).start();
    }

    private void loadWallpaperAsync(final boolean forceRefresh, final boolean animateSwap) {
        ioPool.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bmp = WallpaperStore.fetchLatestBingSync(MainActivity.this, forceRefresh);
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (wallpaperView != null && bmp != null && bmp != photo && !isFinishing() && !isDestroyed()) {
                            applyPhotoSmoothly(bmp, animateSwap);
                        }
                    }
                });
                // Quietly cache the rest of the latest 8-photo Bing pool for instant zero-lag rotations
                if (resumed && !isFinishing() && !isDestroyed()) {
                    WallpaperStore.prefetchRemainingPoolSync(MainActivity.this);
                }
            }
        });
    }

    private void reloadAppsAsync() {
        final int request = ++generation;
        ioPool.execute(new Runnable() {
            @Override
            public void run() {
                final List<LauncherAppStore.AppItem> all = LauncherAppStore.loadLaunchableApps(MainActivity.this);
                final List<LauncherAppStore.AppItem> ordered = new ArrayList<>(all.size());
                // Preserve the original alphabetical layout until the first manual edit.
                List<String> pins = LauncherAppStore.getPinnedPackages(MainActivity.this);
                if (getPreferences(MODE_PRIVATE).getBoolean("manualDock", false)) {
                    for (String pkg : pins) {
                        for (LauncherAppStore.AppItem app : all) {
                            if (pkg.equals(app.packageName)) { ordered.add(app); break; }
                        }
                    }
                } else {
                    for (LauncherAppStore.AppItem app : all) if (app.pinned) ordered.add(app);
                }
                for (LauncherAppStore.AppItem app : all) if (!ordered.contains(app)) ordered.add(app);
                for (int i = 0; i < Math.min(GRID_COLS, ordered.size()); i++) {
                    LauncherAppStore.loadIconSync(MainActivity.this, ordered.get(i).packageName);
                }
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (!isFinishing() && !isDestroyed() && request == generation) {
                            renderAerialApps(ordered);
                        }
                    }
                });
            }
        });
    }

    private void renderAerialApps(List<LauncherAppStore.AppItem> ordered) {
        displayed = ordered;
        View previous = getCurrentFocus();
        Object saved = restorePackage != null ? restorePackage : previous == null ? null : previous.getTag();
        restorePackage = null;
        int oldIndex = tiles.indexOf(previous);
        tiles.clear();
        focusedApp = null;
        dockRow.removeAllViews();
        extraGrid.removeAllViews();
        firstDockTile = null;

        // First 5 apps sit cleanly on the bottom Liquid Glass Dock (no labels inside hero view)
        int dockCount = Math.min(GRID_COLS, ordered.size());
        dockSize = dockCount;
        dockRow.setWeightSum(GRID_COLS);
        extraSection.setVisibility(dockCount == 0 ? View.GONE : View.VISIBLE);
        dockHint.setVisibility(dockCount == 0 ? View.INVISIBLE : View.VISIBLE);
        if (dockCount == 0) {
            View manager = buildManagerTile();
            dockRow.addView(manager, new LinearLayout.LayoutParams(0, -2, 1f));
            tiles.add(manager);
            firstDockTile = manager;
            dockSize = 1;
            selection.setText("管家中心");
        }
        for (int i = 0; i < dockCount; i++) {
            View tile = buildAerialTile(ordered.get(i), true);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < dockCount - 1) lp.rightMargin = dp(18);
            dockRow.addView(tile, lp);
            tiles.add(tile);
            if (firstDockTile == null) firstDockTile = tile;
        }

        // Remaining apps + Control Center tile live cleanly below the fold
        List<LauncherAppStore.AppItem> rest = new ArrayList<>();
        for (int i = dockCount; i < ordered.size(); i++) {
            rest.add(ordered.get(i));
        }

        int totalExtra = dockCount == 0 ? 0 : rest.size() + 1;
        // Keep small libraries balanced with crisp ~2:1 card proportions instead of overly wide slabs.
        gridColumns = totalExtra <= 3 || totalExtra == 6 ? 3 :
                totalExtra == 4 || totalExtra == 7 || totalExtra == 8 || totalExtra == 11 || totalExtra == 12 ? 4 : 5;
        int sidePad = gridColumns == 3 ? dp(128) : dp(64);
        extraSection.setPadding(sidePad, dp(48), sidePad, dp(42));
        if (extraCountTv != null) {
            extraCountTv.setText(totalExtra + " 项");
        }
        LinearLayout row = null;
        for (int i = 0; i < totalExtra; i++) {
            if (i % gridColumns == 0) {
                row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setClipChildren(false);
                row.setClipToPadding(false);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(22);
                extraGrid.addView(row, rlp);
            }
            View tile = (i < rest.size()) ? buildAerialTile(rest.get(i), false) : buildManagerTile();
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i % gridColumns < gridColumns - 1) clp.rightMargin = dp(26);
            row.addView(tile, clp);
            tiles.add(tile);
            if (firstDockTile == null) firstDockTile = tile;
        }
        if (row != null && totalExtra % gridColumns != 0) {
            int pad = gridColumns - (totalExtra % gridColumns);
            for (int p = 0; p < pad; p++) {
                View spacer = new View(this);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, dp(10), 1f);
                if (p < pad - 1) slp.rightMargin = dp(26);
                row.addView(spacer, slp);
            }
        }
        View restore = firstDockTile;
        if (oldIndex >= 0) restore = tiles.get(Math.min(oldIndex, tiles.size() - 1));
        for (View tile : tiles) {
            tile.setOnKeyListener(this::navigate);
            if (saved != null && saved.equals(tile.getTag())) restore = tile;
        }
        if (panelVisible() || previous == transferShortcut || previous == perfShortcut ||
                (previous == topControlBtn && selection.length() > 0 && oldIndex < 0 && dockCount > 0)) return;
        if (restore != null && tiles.indexOf(restore) >= dockSize)
            preferredColumn = (tiles.indexOf(restore) - dockSize) % gridColumns;
        dockReturnColumn = mapColumn(preferredColumn, gridColumns, dockSize);
        if (restore != null) restore.requestFocus();
    }

    /**
     * Aerial-style 16:9 vivid Squircle Tile:
     * - Rich icon-extracted gradient background (just like tvOS / Aerial's full-bleed color tiles)
     * - Dock tiles hide labels for pure icon-first aesthetics; below-the-fold tiles show crisp white names
     */
    private View buildAerialTile(final LauncherAppStore.AppItem item, final boolean isDock) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setClipChildren(false);
        wrap.setFocusable(true);
        wrap.setClickable(true);

        wrap.setTag(item.packageName);
        wrap.setContentDescription(item.label);
        int vibrant = LauncherAppStore.getCachedAccentColor(item.packageName, 0xFF2563EB);
        final LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER);
        card.setBackground(createAerialTileDrawable(vibrant));

        ImageView icon = new ImageView(this);
        Bitmap bmp = LauncherAppStore.getCachedIcon(item.packageName);
        if (bmp != null) {
            icon.setImageBitmap(bmp);
        } else {
            icon.setImageResource(android.R.drawable.sym_def_app_icon);
            // The initial scan can exceed the icon LRU on larger libraries.
            ioPool.execute(() -> {
                Bitmap loaded = LauncherAppStore.loadIconSync(MainActivity.this, item.packageName);
                if (loaded != null) mainHandler.post(() -> {
                    if (isDestroyed() || !tiles.contains(wrap)) return;
                    icon.setImageBitmap(loaded);
                    card.setBackground(createAerialTileDrawable(
                            LauncherAppStore.getCachedAccentColor(item.packageName, 0xFF2563EB)));
                });
            });
        }
        styleIcon(icon);
        int iconDim = isDock ? dp(76) : Math.min(dp(96), Math.round(gridHeight() * .64f));
        card.addView(icon, new LinearLayout.LayoutParams(iconDim, iconDim));

        wrap.addView(card, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, isDock ? dp(116) : gridHeight()));

        final TextView label;
        if (!isDock) {
            label = new TextView(this);
            label.setText(item.label);
            label.setTextColor(0xCCFFFFFF);
            label.setTextSize(sp(17));
            label.setSingleLine(true);
            label.setEllipsize(TextUtils.TruncateAt.END);
            label.setGravity(Gravity.CENTER);
            label.setPadding(dp(4), dp(8), dp(4), 0);
            wrap.addView(label);
        } else {
            label = null;
        }

        wrap.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                card.setSelected(hasFocus);
                float scale = hasFocus ? (isDock ? 1.06f : 1.045f) : 1.0f;
                card.animate().cancel();
                if (compactMotion || !v.isLaidOut()) {
                    card.setScaleX(scale);
                    card.setScaleY(scale);
                } else {
                    card.animate().scaleX(scale).scaleY(scale).setDuration(hasFocus ? 105 : 85)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
                }
                if (label != null) {
                    label.setTextColor(hasFocus ? Color.WHITE : 0xCCFFFFFF);
                    label.setTypeface(hasFocus ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                }
                if (hasFocus) {
                    focusedApp = item;
                    if (isDock) {
                        lastColumn = Math.max(0, tiles.indexOf(v));
                        showSelection(v, item.label);
                    }
                    reveal(v);
                }
            }
        });
        wrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                launchApp(item);
            }
        });
        wrap.setOnLongClickListener(new View.OnLongClickListener() {
            @Override
            public boolean onLongClick(View v) {
                showAppActionDialog(item);
                return true;
            }
        });
        return wrap;
    }

    private View buildManagerTile() {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);
        wrap.setGravity(Gravity.CENTER_HORIZONTAL);
        wrap.setClipChildren(false);
        wrap.setFocusable(true);
        wrap.setClickable(true);

        final LinearLayout card = new LinearLayout(this);
        card.setGravity(Gravity.CENTER);
        card.setBackground(createAerialTileDrawable(0xFF0284C7));
        ImageView icon = new ImageView(this);
        wrap.setTag("manager");
        icon.setImageResource(R.drawable.ic_launcher);
        styleIcon(icon);
        int size = Math.min(dp(88), Math.round(gridHeight() * .6f));
        card.addView(icon, new LinearLayout.LayoutParams(size, size));
        wrap.addView(card, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, gridHeight()));

        final TextView label = new TextView(this);
        label.setText("管家中心");
        label.setTextColor(0xCCFFFFFF);
        label.setTextSize(sp(17));
        label.setGravity(Gravity.CENTER);
        label.setPadding(dp(4), dp(8), dp(4), 0);
        wrap.addView(label);

        wrap.setOnFocusChangeListener(new View.OnFocusChangeListener() {
            @Override
            public void onFocusChange(View v, boolean hasFocus) {
                card.setSelected(hasFocus);
                float scale = hasFocus ? 1.045f : 1f;
                card.animate().cancel();
                if (compactMotion || !v.isLaidOut()) {
                    card.setScaleX(scale);
                    card.setScaleY(scale);
                } else {
                    card.animate().scaleX(scale).scaleY(scale).setDuration(hasFocus ? 105 : 85)
                            .setInterpolator(new android.view.animation.DecelerateInterpolator()).start();
                }
                label.setTextColor(hasFocus ? Color.WHITE : 0xCCFFFFFF);
                label.setTypeface(hasFocus ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                if (hasFocus) {
                    focusedApp = null;
                    reveal(v);
                }
            }
        });
        wrap.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                openControlCenter(ControlCenterActivity.TAB_HOME);
            }
        });
        return wrap;
    }

    /**
     * Rich Aerial-style tile gradient derived from the app's dominant color.
     */
    private StateListDrawable createAerialTileDrawable(int rgb) {
        int r = Color.red(rgb);
        int g = Color.green(rgb);
        int b = Color.blue(rgb);

        // Mix the sampled icon hue with a common blue-black base to keep pale icons legible.
        int top = Color.rgb(28 + r * 54 / 100, 39 + g * 54 / 100, 56 + b * 54 / 100);
        int bottom = Color.rgb(11 + r / 5, 18 + g / 5, 32 + b / 5);
        int lit = Color.rgb(39 + r * 77 / 100, 52 + g * 76 / 100, 68 + b * 72 / 100);
        GradientDrawable normal = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{top, bottom});
        normal.setCornerRadius(dp(22));
        normal.setStroke(dp(1), 0x38FFFFFF);
        GradientDrawable focused = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{lit, top, bottom});
        focused.setCornerRadius(dp(22));
        focused.setStroke(dp(2.5f), 0xF5FFFFFF);

        StateListDrawable sld = new StateListDrawable();
        sld.addState(new int[]{android.R.attr.state_selected}, focused);
        sld.addState(new int[]{android.R.attr.state_focused}, focused);
        sld.addState(new int[]{}, normal);
        return sld;
    }

    private void launchApp(LauncherAppStore.AppItem item) {
        try {
            Intent intent = getPackageManager().getLeanbackLaunchIntentForPackage(item.packageName);
            if (intent == null) {
                intent = getPackageManager().getLaunchIntentForPackage(item.packageName);
            }
            if (intent == null) {
                intent = new Intent(Intent.ACTION_MAIN);
                intent.setComponent(new ComponentName(item.packageName, item.activityName));
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (Exception e) {
            toast("无法启动 " + item.label);
        }
    }

    private void menu(String title, String[] entries, int initial, android.content.DialogInterface.OnClickListener action) {
        menu(title, entries, initial, action, false);
    }

    private void menu(String title, String[] entries, int initial, android.content.DialogInterface.OnClickListener action, boolean preview) {
        android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(18), dp(22), dp(16));
        GradientDrawable surface = new GradientDrawable();
        surface.setCornerRadius(dp(26));
        surface.setColor(0xFC141F30);
        surface.setStroke(dp(1), 0x42FFFFFF);
        box.setBackground(surface);
        TextView heading = new TextView(this);
        heading.setText(title);
        heading.setMaxLines(2);
        heading.setEllipsize(TextUtils.TruncateAt.END);
        heading.setTextSize(sp(22));
        heading.setTextColor(Color.WHITE);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setPadding(dp(10), dp(4), dp(10), dp(18));
        box.addView(heading);
        for (int i = 0; i < entries.length; i++) {
            final int index = i;
            TextView row = new TextView(this);
            row.setText(entries[i]);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setTextSize(sp(16));
            row.setPadding(dp(18), dp(12), dp(18), dp(12));
            row.setTextColor(0xFFE6EBF4);
            row.setFocusable(true);
            row.setBackground(UiTheme.createBadgeDrawable(0x14FFFFFF, dp(14)));
            row.setOnFocusChangeListener((v, focused) -> {
                if (preview && focused) drawScene(index < 4 ? index : scene());
                row.setTextColor(focused ? 0xFF101C30 : 0xFFE6EBF4);
                row.setBackground(UiTheme.createBadgeDrawable(focused ? Color.WHITE : 0x14FFFFFF, dp(14)));
            });
            row.setOnClickListener(v -> {
                dialog.dismiss();
                action.onClick(dialog, index);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = dp(7);
            box.addView(row, lp);
        }
        ScrollView container = new ScrollView(this);
        container.addView(box);
        dialog.setContentView(container);
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.getWindow().setDimAmount(.55f);
        if (preview) {
            dialog.getWindow().setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            android.view.WindowManager.LayoutParams attrs = dialog.getWindow().getAttributes();
            attrs.x = dp(40);
            dialog.getWindow().setAttributes(attrs);
            dialog.getWindow().setDimAmount(.14f);
            dialog.setOnDismissListener(d -> {
                previewing = false;
                drawScene(scene());
            });
        }
        dialog.show();
        dialog.getWindow().setLayout(Math.min(dp(464), getResources().getDisplayMetrics().widthPixels - dp(64)), -2);
        box.getChildAt(initial + 1).requestFocus();
    }

    private void chooseDockPosition(LauncherAppStore.AppItem item) {
        List<LauncherAppStore.AppItem> snapshot = displayed;
        int source = snapshot.indexOf(item);
        if (source < 0) { toast("应用列表已更新，请重新选择"); return; }
        int count = Math.min(GRID_COLS, snapshot.size());
        String[] slots = new String[count];
        ArrayList<String> order = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            LauncherAppStore.AppItem app = snapshot.get(i);
            order.add(app.packageName);
            slots[i] = "0" + (i + 1) + "      " + (i == source ? "当前位置  ·  " : "") + app.label;
        }
        menu(item.label + "  ·  交换首页位置", slots, source < count ? source : 0, (d, target) -> {
            if (snapshot != displayed) { toast("应用列表已更新，请重新选择"); return; }
            if (source == target) return;
            if (source < count) java.util.Collections.swap(order, source, target);
            else order.set(target, item.packageName);
            LauncherAppStore.setPinnedPackages(this, order);
            getPreferences(MODE_PRIVATE).edit().putBoolean("manualDock", true).apply();
            restorePackage = item.packageName;
            reloadAppsAsync();
        });
    }

    private void showAppActionDialog(final LauncherAppStore.AppItem item) {
        final List<LauncherAppStore.AppItem> snapshot = displayed;
        int slot = snapshot.indexOf(item);
        boolean removable = slot >= 0 && slot < GRID_COLS && snapshot.size() > GRID_COLS;
        String[] actions = removable
                ? new String[]{"调整首页位置", "应用信息", "壁纸与时钟", "停止应用", "选择默认桌面", "移至更多应用"}
                : new String[]{"调整首页位置", "应用信息", "壁纸与时钟", "停止应用", "选择默认桌面"};
        menu(item.label, actions, 0, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which == 0) {
                    chooseDockPosition(item);
                } else if (which == 5) {
                    if (displayed != snapshot) { toast("应用列表已更新，请重新选择"); return; }
                    ArrayList<String> order = new ArrayList<>();
                    for (int i = 0; i < GRID_COLS; i++)
                        order.add(snapshot.get(i == slot ? GRID_COLS : i).packageName);
                    LauncherAppStore.setPinnedPackages(MainActivity.this, order);
                    getPreferences(MODE_PRIVATE).edit().putBoolean("manualDock", true).apply();
                    restorePackage = order.get(slot);
                    toast("已移至更多应用");
                    reloadAppsAsync();
                } else if (which == 3) {
                    menu("停止 " + item.label + "？", new String[]{"取消", "确认停止"}, 0, (d, choice) -> {
                        if (choice != 1) return;
                        ioPool.execute(() -> {
                            RootPolicyManager.CommandResult result =
                                    RootPolicyManager.execRoot("am force-stop " + item.packageName);
                            mainHandler.post(() -> toast(result.exitCode == 0 ?
                                    "已停止 " + item.label : "停止失败"));
                        });
                    });
                        } else if (which == 2) {
                    wallpaperCenter();
                } else if (which == 1) {
                            try {
                                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                                i.setData(Uri.parse("package:" + item.packageName));
                                startActivity(i);
                            } catch (Exception e) {
                                toast("无法打开应用详情");
                            }
                        } else if (which == 4) {
                            openControlCenter(ControlCenterActivity.TAB_SETTINGS);
                        }
                    }
        });
    }

    private void openControlCenter(int tab) {
        Intent i = new Intent(this, ControlCenterActivity.class);
        i.putExtra(ControlCenterActivity.EXTRA_TAB, tab);
        i.putExtra("scene", scene());
        startActivity(i);
    }



    private float sp(float base) {
        return base * fontScale;
    }

    private int dp(float v) {
        return Math.round(v * density);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
