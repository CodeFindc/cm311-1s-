package eu.chainfire.supersu;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Dual-Design (Miuix & Material Design 3) + Light/Dark Theme Android TV Manager:
 * 1. Root Permission Manager (SuperSU v2.04 supersu.cfg) with KPI overview & in-place toggle
 * 2. Root Audit Logs with structured status badges & timestamps
 * 3. WLAN File Transfer & One-Click APK Installer (HTTP :8899 + QR Code)
 * 4. WLAN DLNA Wireless Cast (SSDP :1900 + SOAP :8900) two-column dashboard
 * 5. System Security & Safe Tuning 2x3 Metrics Dashboard
 * 6. Settings Center (Miuix / Material Design Style + Light / Dark Theme + Font Scale)
 */
public class ControlCenterActivity extends Activity {

    public static final String EXTRA_TAB = "extra_tab";
    public static final int TAB_HOME = 0, TAB_ROOT = 1, TAB_AUDIT = 2, TAB_TRANSFER = 3,
            TAB_CAST = 4, TAB_SECURITY = 5, TAB_SETTINGS = 6;
    private static final String[] TAB_TITLES = {
            "设备总览", "权限管理", "审计日志", "无线传输", "无线投屏", "性能与安全", "系统设置"
    };
    private static final String[] TAB_SUBTITLES = {
            "CM311-1S  ·  设备状态与快捷操作", "选择应用，按确认键切换 Root 授权",
            "查看最近的 Root 权限请求", "在同一局域网内发送文件",
            "从手机或电脑播放到电视", "查看运行指标，按需调整系统参数",
            "外观、字体与后台服务"
    };

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService ioPool = Executors.newSingleThreadExecutor();
    private final ExecutorService statusPool = Executors.newSingleThreadExecutor();
    private final java.util.concurrent.atomic.AtomicBoolean statusRefreshInFlight = new java.util.concurrent.atomic.AtomicBoolean(false);

    private LinearLayout contentContainer;
    private ScrollView contentScroll;
    private TextView headerTitle;
    private TextView headerSubtitle;
    private TextView headerStatus;
    private Button[] navButtons;
    private int[] navButtonIds;
    private int currentTab = TAB_HOME;
    private int pendingFocusTab = -1;
    private boolean showSystemApps = false;
    private RootPolicyManager.PolicyConfig policyConfig;
    private UiTheme.Palette palette;
    private float fontScale = 1.0f;
    private Bitmap currentQrBitmap;
    private ImageView currentQrView;
    private boolean receiverRegistered = false;

    private final Runnable switchTabRunnable = new Runnable() {
        @Override
        public void run() {
            if (pendingFocusTab >= 0 && pendingFocusTab != currentTab && !isUiUnavailable()) {
                renderTab(pendingFocusTab);
            }
        }
    };

    private final BroadcastReceiver refreshReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null || isUiUnavailable()) return;
            String act = intent.getAction();
            if (RootPolicyManager.ACTION_AUDIT_UPDATED.equals(act) && currentTab == TAB_AUDIT) {
                renderTab(TAB_AUDIT);
            } else if (TvManagerService.ACTION_FILES_UPDATED.equals(act) && currentTab == TAB_TRANSFER) {
                renderTab(TAB_TRANSFER);
            } else if (PerfOptimizer.ACTION_ART_OPTIMIZED.equals(act) && currentTab == TAB_SECURITY) {
                renderTab(TAB_SECURITY);
            }
        }
    };

    private int entryTab;
    private boolean advanced;
    private int fileFilter;
    private android.app.Dialog scanDialog;

    private boolean desktopStyle() {
        return getPreferences(MODE_PRIVATE).getBoolean("desktopStyle", true);
    }

    private int requestedTab(Intent intent) {
        int tab = intent.getIntExtra(EXTRA_TAB, TAB_HOME);
        return tab >= 0 && tab < TAB_TITLES.length ? tab : TAB_HOME;
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        entryTab = requestedTab(intent);
        rebuildEntireUi(entryTab, null);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        policyConfig = RootPolicyManager.loadPolicy(this);
        RootPolicyManager.savePolicy(this, policyConfig);

        startBackgroundService();
        entryTab = requestedTab(getIntent());
        rebuildEntireUi(entryTab, null);

        IntentFilter filter = new IntentFilter();
        filter.addAction(RootPolicyManager.ACTION_AUDIT_UPDATED);
        filter.addAction(TvManagerService.ACTION_FILES_UPDATED);
        filter.addAction(PerfOptimizer.ACTION_ART_OPTIMIZED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(refreshReceiver, filter, 0x4);
        } else {
            registerReceiver(refreshReceiver, filter);
        }
        receiverRegistered = true;
    }

    @Override
    protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        if (receiverRegistered) {
            try {
                unregisterReceiver(refreshReceiver);
            } catch (Exception ignored) {
            }
            receiverRegistered = false;
        }
        clearContentContainer();
        ioPool.shutdownNow();
        statusPool.shutdownNow();
        super.onDestroy();
    }

    private final int[] offsets = new int[TAB_TITLES.length];
    private final Object[] bookmarks = new Object[TAB_TITLES.length];
    private TextView serviceLabel, serviceDetail, ram, disk, uptime, castState;
    private Gauge ramFree, diskFree;
    private View serviceDot;
    private NetworkIcon headerNetIcon;
    private String address = "";
    private boolean transferReady;
    private TextView taskStatus;
    private boolean busy;
    private String taskMessage = "";

    @Override protected void onResume() {
        super.onResume();
        refresh.run();
    }

    @Override protected void onPause() {
        mainHandler.removeCallbacks(refresh);
        mainHandler.removeCallbacks(switchTabRunnable);
        super.onPause();
    }

    private final Runnable refresh = new Runnable() {
        public void run() {
            if (isUiUnavailable()) return;
            if (!statusRefreshInFlight.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(this);
                mainHandler.postDelayed(this, 5000);
                return;
            }
            statusPool.execute(new Runnable() {
                @Override
                public void run() {
                    try {
                        final String ip = RootPolicyManager.getLocalIpv4();
                        final NetworkIcon.Status netSt = NetworkIcon.queryStatus(ControlCenterActivity.this);
                        mainHandler.post(new Runnable() {
                            @Override
                            public void run() {
                                if (isUiUnavailable()) return;
                                TvManagerService svc = TvManagerService.getInstance();
                                boolean connected = !ip.startsWith("127.") && !ip.equals("0.0.0.0");
                                boolean http = svc != null && svc.isHttpRunning();
                                boolean cast = svc != null && svc.isDlnaRunning();
                                boolean changed = !address.equals(ip) || transferReady != (connected && http);
                                address = ip;
                                transferReady = connected && http;
                                headerStatus.setText(connected ? ip : "未连接网络");
                                if (headerNetIcon != null) {
                                    headerNetIcon.update(netSt, connected ? palette.positive : palette.warning);
                                }
                                serviceLabel.setText(!connected ? "网络未连接" : http && cast ? "服务正常" :
                                        http || cast ? "部分服务可用" : "服务未就绪");
                                serviceDot.setBackground(UiTheme.createCircleDot(connected && http && cast ?
                                        palette.positive : palette.warning));
                                serviceDetail.setText("传输 " + (http ? "运行" : "停止") + " · 投屏 " + (cast ? "运行" : "停止"));
                                if (changed && scanDialog != null) scanDialog.dismiss();
                                if (currentTab == TAB_TRANSFER && changed) renderTab(TAB_TRANSFER);
                                if (currentTab == TAB_CAST && castState != null) castState.setText(!connected ? "请先连接局域网" :
                                        cast ? "投屏服务已就绪" : "投屏服务未运行");
                                if (currentTab == TAB_HOME) updateMetrics();
                                mainHandler.removeCallbacks(refresh);
                                mainHandler.postDelayed(refresh, 5000);
                            }
                        });
                    } catch (Exception ignored) {
                    } finally {
                        statusRefreshInFlight.set(false);
                    }
                }
            });
        }
    };

    private void updateMetrics() {
        android.app.ActivityManager.MemoryInfo info = new android.app.ActivityManager.MemoryInfo();
        ((android.app.ActivityManager)getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(info);
        ram.setText(gigabytes(info.availMem));
        File storage = getFilesDir();
        long free = storage.getUsableSpace();
        disk.setText(gigabytes(free));
        ramFree.set(info.availMem, Math.max(1L, info.totalMem), palette.navSelectedText);
        diskFree.set(free, Math.max(1L, storage.getTotalSpace()), palette.positive);
        long minutes = android.os.SystemClock.elapsedRealtime() / 60000;
        uptime.setText(String.format(Locale.US, "%d:%02d", minutes / 60, minutes % 60));
    }

    private String gigabytes(long n) {
        return String.format(Locale.US, "%.2f GB", n / 1073741824.0);
    }

    private Gauge meter(TextView value) {
        Gauge bar = new Gauge();
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, dp(8));
        lp.topMargin = dp(8);
        ((LinearLayout)value.getParent()).addView(bar, lp);
        return bar;
    }

    private void renderHome() {
        ram = new TextView(this);
        disk = new TextView(this);
        uptime = new TextView(this);
        LinearLayout stats = new LinearLayout(this);
        stats.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout ramCard = makeKpiCardWithRef("可用内存", "", palette.navSelectedText, "", ram);
        LinearLayout diskCard = makeKpiCardWithRef("剩余存储", "", palette.textPrimary, "", disk);
        LinearLayout upCard = makeKpiCardWithRef("本次运行 · 时:分", "", palette.textPrimary, "", uptime);
        LinearLayout.LayoutParams ramLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        ramLp.rightMargin = dp(12);
        LinearLayout.LayoutParams diskLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        diskLp.rightMargin = dp(12);
        stats.addView(ramCard, ramLp);
        stats.addView(diskCard, diskLp);
        stats.addView(upCard, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        for (TextView t : new TextView[]{ram, disk, uptime}) {
            t.setTextSize(sp(28));
            ((View)t.getParent()).setPadding(dp(20), dp(18), dp(20), dp(18));
        }
        ramFree = meter(ram);
        diskFree = meter(disk);
        TextView since = makeSubText("自开机起运行稳定");
        since.setTextSize(sp(12.5f));
        since.setPadding(0, dp(4), 0, 0);
        upCard.addView(since, new LinearLayout.LayoutParams(-1, -2));
        stats.setPadding(0, 0, 0, dp(16));
        contentContainer.addView(stats);
        updateMetrics();
        contentContainer.addView(makeSectionHeader("常用功能"));
        int[] targets = {TAB_TRANSFER, TAB_CAST, TAB_SECURITY, TAB_ROOT};
        String[] hints = {"扫码发送安装包或视频", "查看投屏名称与连接方法", "检查温度、解码和网络", "查看应用授权与默认策略"};
        LinearLayout pair = null;
        for (int i = 0; i < targets.length; i++) {
            final int dest = targets[i];
            if (i % 2 == 0) {
                pair = new LinearLayout(this);
                pair.setClipChildren(false);
                pair.setClipToPadding(false);
                pair.setPadding(0, dp(4), 0, dp(8));
                contentContainer.addView(pair);
            }
            LinearLayout card = makeCardRow();
            card.setPadding(dp(22), dp(26), dp(20), dp(26));
            ImageView icon = new ImageView(this);
            icon.setImageDrawable(new RailIcon(dest, dp(30), palette.navSelectedText));
            icon.setPadding(dp(12), dp(12), dp(12), dp(12));
            icon.setBackground(UiTheme.createBadgeDrawable(palette.accentSoft, dp(16)));
            card.addView(icon);
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.setPadding(dp(16), 0, dp(8), 0);
            labels.addView(makePrimaryText(TAB_TITLES[dest], 19, true));
            TextView h = makeSubText(hints[i]);
            h.setPadding(0, dp(3), 0, 0);
            labels.addView(h);
            card.addView(labels, weightLp(1, 0));
            TextView chev = new TextView(this);
            chev.setText("›");
            chev.setTextColor(palette.textTertiary);
            chev.setTextSize(sp(24));
            card.addView(chev);
            card.setOnClickListener(v -> enter(dest));
            pair.addView(card, weightLp(1, i % 2 == 0 ? dp(14) : 0));
        }

    }

    private void enter(int tab) {
        mainHandler.removeCallbacks(switchTabRunnable);
        if (tab != currentTab) renderTab(tab);
        View target = bookmarks[tab] == null ? null : contentContainer.findViewWithTag(bookmarks[tab]);
        if (target != null && target.requestFocus()) return;
        for (View item : contentContainer.getFocusables(View.FOCUS_DOWN)) {
            if (item.requestFocus()) break;
        }
    }

    @Override public void onBackPressed() {
        if (currentTab == TAB_SECURITY && advanced && contentContainer.hasFocus()) {
            View toggle = contentContainer.findViewWithTag("advanced");
            toggle.requestFocus();
            toggle.performClick();
            return;
        }
        if (!navButtons[currentTab].hasFocus()) navButtons[currentTab].requestFocus();
        else if (currentTab == entryTab) finish();
        else if (currentTab != TAB_HOME) {
            navButtons[TAB_HOME].requestFocus();
            mainHandler.removeCallbacks(switchTabRunnable);
            renderTab(TAB_HOME);
        }
        else super.onBackPressed();
    }

    private void confirm(String title, String message, Runnable action) {
        android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_Material_Dialog_NoActionBar);
        LinearLayout panel = makeInfoCard(true);
        panel.setPadding(dp(26), dp(24), dp(26), dp(24));
        panel.addView(makePrimaryText(title, 21, true));
        TextView description = makePrimaryText(message, 15, false);
        description.setTextColor(palette.textSecondary);
        description.setPadding(0, dp(12), 0, dp(22));
        panel.addView(description);
        LinearLayout actions = new LinearLayout(this);
        actions.setClipChildren(false);
        Button cancel = makeActionButton("取消", false, v -> dialog.dismiss());
        actions.addView(cancel, weightLp(1, dp(16)));
        actions.addView(makeActionButton("确认", true, v -> {
            dialog.dismiss();
            action.run();
        }), weightLp(1, 0));
        panel.addView(actions);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        dialog.setContentView(scroll);
        dialog.getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        dialog.getWindow().setDimAmount(.65f);
        dialog.show();
        dialog.getWindow().setLayout(Math.min(dp(560), getResources().getDisplayMetrics().widthPixels - dp(80)), -2);
        cancel.requestFocus();
    }

    private void startBackgroundService() {
        Intent svc = new Intent(this, TvManagerService.class);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(svc);
        } else {
            startService(svc);
        }
    }

    private void syncSystemWindowColors() {
        Window window = getWindow();
        if (window == null) return;
        window.getDecorView().setBackgroundColor(palette.bgStart);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            window.setStatusBarColor(palette.bgStart);
            window.setNavigationBarColor(palette.bgEnd);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            int vis = window.getDecorView().getSystemUiVisibility();
            if (palette.isDark) {
                vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            window.getDecorView().setSystemUiVisibility(vis);
        }
    }

    private void rebuildEntireUi(int targetTab, final String focusTagAfterBuild) {
        mainHandler.removeCallbacks(switchTabRunnable);
        if (navButtons != null) {
            for (Button b : navButtons) {
                if (b != null) b.animate().cancel();
            }
        }
        clearContentContainer();
        palette = desktopStyle() ? UiTheme.PALETTES[UiTheme.THEME_MIUIX_DARK] : UiTheme.getPalette(this);
        fontScale = UiTheme.getFontScale(UiTheme.getFontSizeId(this));
        syncSystemWindowColors();
        buildRootLayout();
        renderTab(targetTab);
        if (focusTagAfterBuild != null && contentContainer != null) {
            View target = contentContainer.findViewWithTag(focusTagAfterBuild);
            if (target != null) {
                target.requestFocus();
                return;
            }
        }
        if (navButtons != null && targetTab >= 0 && targetTab < navButtons.length) {
            navButtons[targetTab].requestFocus();
        }
    }

    private void buildRootLayout() {
        float density = getResources().getDisplayMetrics().density;
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        if (desktopStyle()) {
            int scene = getIntent().getIntExtra("scene", 0);
            if (scene == 0) {
                android.graphics.drawable.BitmapDrawable bg = new android.graphics.drawable.BitmapDrawable(
                        getResources(), WallpaperStore.loadCachedOrFallback(this));
                bg.setGravity(Gravity.FILL);
                bg.setColorFilter(0xAC071220, android.graphics.PorterDuff.Mode.SRC_ATOP);
                root.setBackground(bg);
            } else root.setBackground(UiTheme.sceneGradient(scene));
        } else root.setBackground(UiTheme.createWallpaperDrawable(palette));
        root.setPadding(dp(32), dp(26), dp(32), dp(26));

        // Left Navigation Rail / Sidebar
        LinearLayout sidebar = new LinearLayout(this);
        sidebar.setOrientation(LinearLayout.VERTICAL);
        sidebar.setBackground(UiTheme.createSidebarDrawable(palette, density));
        sidebar.setPadding(dp(14), dp(16), dp(14), dp(14));
        LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(dp(236), LinearLayout.LayoutParams.MATCH_PARENT);
        sideLp.rightMargin = dp(16);
        root.addView(sidebar, sideLp);

        // Brand Header Row
        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandRow.setPadding(dp(6), dp(2), dp(6), dp(2));

        TextView logoBadge = new TextView(this);
        logoBadge.setText("TV");
        logoBadge.setTextColor(palette.onFocusBtnText);
        logoBadge.setTypeface(Typeface.DEFAULT_BOLD);
        logoBadge.setTextSize(sp(12f));
        logoBadge.setGravity(Gravity.CENTER);
        logoBadge.setBackground(UiTheme.createBadgeDrawable(palette.btnFocusFill, dp(10)));
        LinearLayout.LayoutParams logoLp = new LinearLayout.LayoutParams(dp(32), dp(32));
        logoLp.rightMargin = dp(10);
        brandRow.addView(logoBadge, logoLp);

        LinearLayout brandTextCol = new LinearLayout(this);
        brandTextCol.setOrientation(LinearLayout.VERTICAL);
        TextView brand = new TextView(this);
        brand.setText("CM311 管家");
        brand.setTextColor(palette.textPrimary);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brand.setTextSize(sp(17.5f));
        brand.setSingleLine(true);
        brandTextCol.addView(brand);

        brandRow.addView(brandTextCol);
        sidebar.addView(brandRow);

        View navTopDivider = makeDivider();
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        divLp.topMargin = dp(12);
        divLp.bottomMargin = dp(10);
        sidebar.addView(navTopDivider, divLp);

        // Scrollable Nav Items so XLARGE font never overflows on 720p screens
        ScrollView navScroll = new ScrollView(this);
        navScroll.setVerticalScrollBarEnabled(false);
        LinearLayout navList = new LinearLayout(this);
        navList.setOrientation(LinearLayout.VERTICAL);

        navButtons = new Button[TAB_TITLES.length];
        navButtonIds = new int[TAB_TITLES.length];
        for (int i = 0; i < TAB_TITLES.length; i++) {
            final int tabIdx = i;
            Button btn = new Button(this);
            int id = View.generateViewId();
            btn.setId(id);
            navButtonIds[i] = id;
            btn.setText(TAB_TITLES[i]);
            android.content.res.ColorStateList colors = UiTheme.createNavTextColors(palette);
            btn.setTextColor(colors);
            btn.setCompoundDrawablesWithIntrinsicBounds(new RailIcon(i, dp(21), colors), null, null, null);
            btn.setCompoundDrawablePadding(dp(11));
            btn.setTextSize(sp(16f));
            btn.setAllCaps(false);
            btn.setSingleLine(true);
            btn.setEllipsize(TextUtils.TruncateAt.END);
            btn.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
            btn.setPadding(dp(16), dp(11), dp(14), dp(11));
            btn.setBackground(UiTheme.createNavButtonDrawable(palette, density));
            btn.setFocusable(true);
            btn.setOnFocusChangeListener(new View.OnFocusChangeListener() {
                @Override
                public void onFocusChange(View v, boolean hasFocus) {
                    float target = hasFocus ? 1.03f : 1f;
                    v.animate().cancel();
                    v.animate().scaleX(target).scaleY(target).setDuration(125).start();
                    mainHandler.removeCallbacks(switchTabRunnable);
                    if (hasFocus && currentTab != tabIdx) {
                        pendingFocusTab = tabIdx;
                        mainHandler.removeCallbacks(switchTabRunnable);
                        mainHandler.postDelayed(switchTabRunnable, 160);
                    }
                }
            });
            btn.setOnKeyListener((v, key, event) -> {
                if (key == android.view.KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (event.getAction() == 0 && event.getRepeatCount() == 0) finish();
                    return true;
                }
                if (key != android.view.KeyEvent.KEYCODE_DPAD_RIGHT) return false;
                if (event.getAction() == 0 && event.getRepeatCount() == 0) enter(tabIdx);
                return true;
            });
            btn.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    enter(tabIdx);
                }
            });
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.bottomMargin = dp(6);
            navList.addView(btn, blp);
            navButtons[i] = btn;
        }
        navScroll.addView(navList);
        sidebar.addView(navScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        // Sidebar Footer Service Card
        LinearLayout footCard = new LinearLayout(this);
        footCard.setOrientation(LinearLayout.VERTICAL);
        footCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        footCard.setBackground(UiTheme.createStaticCard(palette, density, true));

        LinearLayout footRow = new LinearLayout(this);
        footRow.setOrientation(LinearLayout.HORIZONTAL);
        footRow.setGravity(Gravity.CENTER_VERTICAL);
        View dot = serviceDot = new View(this);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotLp.rightMargin = dp(7);
        footRow.addView(dot, dotLp);
        TextView footTitle = serviceLabel = makePrimaryText("正在检查", 14, true);
        footRow.addView(footTitle);
        footCard.addView(footRow);

        TextView footPorts = serviceDetail = makeTertiaryText("", 12);
        footPorts.setPadding(0, dp(3), 0, 0);
        footCard.addView(footPorts);
        sidebar.addView(footCard, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // Right Workspace
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setBackground(UiTheme.createWorkspaceDrawable(palette, density));
        right.setPadding(dp(24), dp(18), dp(24), dp(16));
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        root.addView(right, rightLp);

        // Top Header with Subtitle & Quick Style/Mode Pills
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(0, 0, 0, dp(14));

        LinearLayout titleCol = new LinearLayout(this);
        titleCol.setOrientation(LinearLayout.VERTICAL);
        headerTitle = new TextView(this);
        headerTitle.setTextColor(palette.textPrimary);
        headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headerTitle.setTextSize(sp(25));
        headerTitle.setSingleLine(true);
        titleCol.addView(headerTitle);

        headerSubtitle = new TextView(this);
        headerSubtitle.setTextColor(palette.textSecondary);
        headerSubtitle.setTextSize(sp(13.5f));
        headerSubtitle.setSingleLine(true);
        headerSubtitle.setEllipsize(TextUtils.TruncateAt.END);
        headerSubtitle.setPadding(0, dp(2), 0, 0);
        titleCol.addView(headerSubtitle);
        header.addView(titleCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        // Quick Style Toggle Button (Miuix <-> Material)
        Button appearance = makeCompactHeaderPill(desktopStyle() ? "桌面外观" : "独立主题", v -> {
            getPreferences(MODE_PRIVATE).edit().putBoolean("desktopStyle", !desktopStyle()).apply();
            rebuildEntireUi(currentTab, null);
        });
        header.addView(appearance, marginRight(dp(10)));

        // WLAN IP Pill
        LinearLayout ipPill = new LinearLayout(this);
        ipPill.setOrientation(LinearLayout.HORIZONTAL);
        ipPill.setGravity(Gravity.CENTER_VERTICAL);
        ipPill.setPadding(dp(12), dp(7), dp(12), dp(7));
        ipPill.setBackground(UiTheme.createStaticCard(palette, density, true));
        ImageView liveNet = new ImageView(this);
        headerNetIcon = new NetworkIcon(dp(18), palette.positive);
        headerNetIcon.update(NetworkIcon.queryStatus(this),
                address.isEmpty() || address.startsWith("127.") ? palette.warning : palette.positive);
        liveNet.setImageDrawable(headerNetIcon);
        LinearLayout.LayoutParams ldp = new LinearLayout.LayoutParams(dp(18), dp(18));
        ldp.rightMargin = dp(8);
        ipPill.addView(liveNet, ldp);

        headerStatus = new TextView(this);
        headerStatus.setTextColor(palette.textPrimary);
        headerStatus.setTextSize(sp(12f));
        headerStatus.setText(address.isEmpty() || address.startsWith("127.") ? "未连接网络" : address);
        ipPill.addView(headerStatus);
        header.addView(ipPill);

        right.addView(header);

        contentScroll = new ScrollView(this);
        contentScroll.setFillViewport(true);
        contentScroll.setClipToPadding(false);
        contentScroll.setVerticalScrollBarEnabled(false);
        contentContainer = new LinearLayout(this);
        contentContainer.setOrientation(LinearLayout.VERTICAL);
        contentContainer.setPadding(dp(10), dp(5), dp(10), dp(14));
        contentContainer.setClipChildren(false);
        contentContainer.setClipToPadding(false);
        contentContainer.getViewTreeObserver().addOnGlobalFocusChangeListener((old, next) -> {
            if (next != null && next.getTag() != null && contentContainer.findFocus() == next)
                bookmarks[currentTab] = next.getTag();
        });
        contentScroll.addView(contentContainer, new ScrollView.LayoutParams(
                ScrollView.LayoutParams.MATCH_PARENT, ScrollView.LayoutParams.WRAP_CONTENT));
        right.addView(contentScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);
    }

    private static final class PaletteInfo {
        final String label;
        PaletteInfo(String label) { this.label = label; }
    }

    private PaletteInfo describeCurrentTheme() {
        UiTheme.Palette p = UiTheme.getPalette(this);
        return new PaletteInfo(p.name);
    }

    private void renderTab(int tab) {
        boolean switching = tab != currentTab;
        boolean restore = tab == currentTab && contentContainer.hasFocus();
        offsets[currentTab] = contentScroll.getScrollY();
        currentTab = tab;
        pendingFocusTab = tab;
        for (int i = 0; i < navButtons.length; i++) {
            navButtons[i].setSelected(i == tab);
            navButtons[i].setTypeface(i == tab ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        }
        headerTitle.setText(TAB_TITLES[tab]);
        headerSubtitle.setText(TAB_SUBTITLES[tab]);
        headerStatus.setText(address.isEmpty() || address.startsWith("127.") ? "未连接网络" : address);
        clearContentContainer();
        contentScroll.scrollTo(0, 0);
        switch (tab) {
            case TAB_HOME:
                renderHome();
                break;
            case TAB_ROOT:
                renderRootTab();
                break;
            case TAB_AUDIT:
                renderAuditTab();
                break;
            case TAB_TRANSFER:
                renderTransferTab();
                break;
            case TAB_CAST:
                renderCastTab();
                break;
            case TAB_SECURITY:
                renderSecurityTab();
                break;
            case TAB_SETTINGS:
                renderSettingsTab();
                break;
        }
        bindLeftFocusToActiveNav(contentContainer);
        int index = 0;
        for (View child : contentContainer.getFocusables(View.FOCUS_DOWN)) {
            if (child.getTag() == null) child.setTag("control-" + index);
            index++;
        }
        final int y = offsets[tab];
        contentScroll.post(() -> {
            if (currentTab == tab && !contentContainer.hasFocus()) contentScroll.scrollTo(0, y);
        });
        if (switching) {
            contentContainer.animate().cancel();
            contentContainer.setAlpha(.65f);
            contentContainer.setTranslationX(dp(10));
            contentContainer.animate().alpha(1f).translationX(0).setDuration(145).start();
        }
        if (restore) enter(tab);
    }

    private void bindLeftFocusToActiveNav(View root) {
        if (root == null || navButtonIds == null || currentTab < 0 || currentTab >= navButtonIds.length) {
            return;
        }
        int activeNavId = navButtonIds[currentTab];
        if (root instanceof LinearLayout) {
            LinearLayout ll = (LinearLayout) root;
            boolean isHorizontal = ll.getOrientation() == LinearLayout.HORIZONTAL;
            if (isHorizontal) {
                ll.setClipChildren(false);
                ll.setClipToPadding(false);
            }
            boolean firstFocusable = true;
            int count = ll.getChildCount();
            for (int i = 0; i < count; i++) {
                View child = ll.getChildAt(i);
                if (isHorizontal) {
                    if (firstFocusable && child.hasFocusable() && child.getVisibility() == View.VISIBLE) {
                        firstFocusable = false;
                        if (child.isFocusable()) {
                            child.setNextFocusLeftId(activeNavId);
                        } else {
                            bindLeftFocusToActiveNav(child);
                        }
                    }
                } else {
                    if (child.isFocusable()) {
                        child.setNextFocusLeftId(activeNavId);
                    } else {
                        bindLeftFocusToActiveNav(child);
                    }
                }
            }
        } else if (root instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) root;
            for (int i = 0; i < vg.getChildCount(); i++) {
                bindLeftFocusToActiveNav(vg.getChildAt(i));
            }
        }
    }

    private void renderRootTab() {
        policyConfig = RootPolicyManager.loadPolicy(this);
        final List<RootPolicyManager.AppPolicyEntry> apps =
                RootPolicyManager.listManagedApps(this, policyConfig, showSystemApps);

        int grantedCount = 0;
        for (RootPolicyManager.AppPolicyEntry a : apps) {
            if (a.access == RootPolicyManager.ACCESS_GRANT) grantedCount++;
        }

        // 3-Column Overview Strip
        LinearLayout kpiRow = new LinearLayout(this);
        kpiRow.setOrientation(LinearLayout.HORIZONTAL);
        kpiRow.setPadding(0, 0, 0, dp(12));

        final boolean defGrant = policyConfig.defaultAccess == RootPolicyManager.ACCESS_GRANT;
        kpiRow.addView(makeKpiCard("全局默认策略",
                defGrant ? "自动放行" : "默认拒绝",
                defGrant ? palette.warning : palette.positive,
                defGrant ? "新请求将直接授予 su" : "推荐 · 仅白名单应用可提权"), weightLp(1f, dp(10)));

        final TextView grantedValTv = new TextView(this);
        LinearLayout grantedCard = makeKpiCardWithRef("显式允许应用",
                grantedCount + " 个",
                palette.accent,
                "独立配置 UID 放行规则", grantedValTv);
        kpiRow.addView(grantedCard, weightLp(1f, dp(10)));

        kpiRow.addView(makeKpiCard("当前展示应用",
                apps.size() + " 项",
                palette.textPrimary,
                showSystemApps ? "包含系统内置组件" : "仅展示第三方安装应用"), weightLp(1f, 0));
        contentContainer.addView(kpiRow);

        // Action Toolbar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, 0, 0, dp(12));

        String defBtnLabel = defGrant ? "切换默认策略为：拒绝" : "切换默认策略为：放行";
        Button defBtn = makeActionButton(defBtnLabel, true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Runnable toggle = () -> {
                policyConfig.defaultAccess = (policyConfig.defaultAccess == RootPolicyManager.ACCESS_GRANT)
                        ? RootPolicyManager.ACCESS_DENY : RootPolicyManager.ACCESS_GRANT;
                RootPolicyManager.savePolicy(ControlCenterActivity.this, policyConfig);
                toast("已更新全局默认策略");
                renderTab(TAB_ROOT);
                };
                if (defGrant) toggle.run();
                else confirm("允许默认 Root 授权？", "未单独配置的应用将自动获得 Root 权限。", toggle);
            }
        });
        bar.addView(defBtn, marginRight(dp(10)));

        Button sysBtn = makeActionButton(showSystemApps ? "隐藏系统应用" : "显示系统应用", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showSystemApps = !showSystemApps;
                renderTab(TAB_ROOT);
            }
        });
        bar.addView(sysBtn);
        contentContainer.addView(bar);

        if (apps.isEmpty()) {
            LinearLayout empty = makeInfoCard(false);
            empty.addView(makeSubText("当前过滤条件下暂无第三方应用，可点击上方【显示系统应用】查看全部包名。"));
            contentContainer.addView(empty);
            return;
        }

        for (final RootPolicyManager.AppPolicyEntry app : apps) {
            final LinearLayout row = makeCardRow();
            row.setPadding(dp(14), dp(10), dp(14), dp(10));
            LinearLayout.LayoutParams rlp = (LinearLayout.LayoutParams) row.getLayoutParams();
            rlp.bottomMargin = dp(6);
            row.setLayoutParams(rlp);
            row.setTag("pkg:" + app.packageName);

            // Monogram Avatar Circle
            String initial = (app.label != null && !app.label.isEmpty())
                    ? app.label.substring(0, 1).toUpperCase(Locale.US) : "A";
            TextView avatar = new TextView(this);
            avatar.setText(initial);
            avatar.setTextColor(palette.navSelectedText);
            avatar.setTypeface(Typeface.DEFAULT_BOLD);
            avatar.setTextSize(sp(14f));
            avatar.setGravity(Gravity.CENTER);
            avatar.setBackground(UiTheme.createBadgeDrawable(palette.accentSoft, dp(palette.isMaterial() ? 20 : 12)));
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            avLp.rightMargin = dp(14);
            Bitmap cached = LauncherAppStore.getCachedIcon(app.packageName);
            if (cached != null && !cached.isRecycled()) {
                ImageView icon = new ImageView(this);
                icon.setImageBitmap(cached);
                icon.setOutlineProvider(new android.view.ViewOutlineProvider() {
                    public void getOutline(View view, android.graphics.Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), dp(9));
                    }
                });
                icon.setClipToOutline(true);
                row.addView(icon, avLp);
            } else row.addView(avatar, avLp);

            LinearLayout leftCol = new LinearLayout(this);
            leftCol.setOrientation(LinearLayout.VERTICAL);
            TextView title = makePrimaryText(app.label + (app.isSystem ? "  ·  系统" : ""), 15f, true);
            TextView pkg = makeTertiaryText(app.packageName + "   (UID " + app.uid + ")", 11.5f);
            pkg.setPadding(0, dp(2), 0, 0);
            leftCol.addView(title);
            leftCol.addView(pkg);
            row.addView(leftCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            final TextView badge = new TextView(this);
            badge.setTextSize(sp(12.5f));
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setPadding(dp(12), dp(5), dp(12), dp(5));
            applyAccessBadgeStyle(badge, app.access);
            row.addView(badge);

            // In-place toggle preserves D-pad focus & scroll position
            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    if (app.access < 0) {
                        app.access = RootPolicyManager.ACCESS_GRANT;
                        policyConfig.uidAccess.put(app.uid, RootPolicyManager.ACCESS_GRANT);
                    } else if (app.access == RootPolicyManager.ACCESS_GRANT) {
                        app.access = RootPolicyManager.ACCESS_DENY;
                        policyConfig.uidAccess.put(app.uid, RootPolicyManager.ACCESS_DENY);
                    } else {
                        app.access = -1;
                        policyConfig.uidAccess.remove(app.uid);
                    }
                    applyAccessBadgeStyle(badge, app.access);
                    int newGranted = 0;
                    for (RootPolicyManager.AppPolicyEntry item : apps) {
                        if (item.access == RootPolicyManager.ACCESS_GRANT) newGranted++;
                    }
                    grantedValTv.setText(newGranted + " 个");
                    ioPool.execute(new Runnable() {
                        @Override
                        public void run() {
                            RootPolicyManager.savePolicy(ControlCenterActivity.this, policyConfig);
                        }
                    });
                }
            });
            contentContainer.addView(row);
        }
    }

    private void applyAccessBadgeStyle(TextView badge, int access) {
        int r = dp(palette.isMaterial() ? 16 : 10);
        if (access == RootPolicyManager.ACCESS_GRANT) {
            badge.setText("已允许");
            badge.setTextColor(palette.positive);
            badge.setBackground(UiTheme.createBadgeDrawable(palette.positiveSoft, r));
        } else if (access == RootPolicyManager.ACCESS_DENY) {
            badge.setText("已拒绝");
            badge.setTextColor(palette.danger);
            badge.setBackground(UiTheme.createBadgeDrawable(palette.dangerSoft, r));
        } else {
            boolean defGrant = policyConfig != null && policyConfig.defaultAccess == RootPolicyManager.ACCESS_GRANT;
            badge.setText(defGrant ? "跟随默认 · 放行" : "跟随默认 · 拒绝");
            badge.setTextColor(palette.textSecondary);
            badge.setBackground(UiTheme.createBadgeDrawable(palette.cardElevatedFill, r));
        }
    }

    private int auditFilter, auditPage;
    private static final int PAGE_SIZE = 20;

    private void changeAuditPage(int next) {
        auditPage = next;
        bookmarks[TAB_AUDIT] = "audit-first";
        renderTab(TAB_AUDIT);
        contentScroll.scrollTo(0, 0);
    }

    private void renderAuditTab() {
        String[] choices = {"全部", "允许", "拒绝", "询问"};
        List<String> logs = new java.util.ArrayList<>();
        for (String line : RootPolicyManager.readAuditLogs(this)) {
            String body = line.substring(line.indexOf('|') + 1).trim();
            int status = body.startsWith("[允许]") ? 1 : body.startsWith("[拒绝]") ? 2 : 3;
            if (auditFilter == 0 || auditFilter == status) logs.add(line);
        }
        int pages = Math.max(1, (logs.size() + PAGE_SIZE - 1) / PAGE_SIZE);
        auditPage = Math.min(auditPage, pages - 1);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, 0, 0, dp(12));
        Button filter = makeActionButton("筛选 · " + choices[auditFilter], true, v -> {
            auditFilter = (auditFilter + 1) % choices.length;
            auditPage = 0;
            renderTab(TAB_AUDIT);
        });
        filter.setTag("audit-filter");
        bar.addView(filter, marginRight(dp(12)));
        bar.addView(makeActionButton("刷新", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                auditPage = 0;
                renderTab(TAB_AUDIT);
            }
        }), marginRight(dp(10)));
        bar.addView(makeActionButton("清空全部日志", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirm("清空全部日志？", "所有审计记录将被删除，无法恢复。", () -> {
                RootPolicyManager.clearAuditLogs(ControlCenterActivity.this);
                toast("审计日志已清空");
                renderTab(TAB_AUDIT);
                });
            }
        }), marginRight(dp(14)));
        bar.addView(makeSubText(logs.size() + " 条  ·  " + (auditPage + 1) + " / " + pages + " 页"), weightLp(1, 0));
        if (auditPage > 0) bar.addView(makeActionButton("上一页", false,
                v -> changeAuditPage(auditPage - 1)), marginRight(dp(10)));
        if (auditPage + 1 < pages) bar.addView(makeActionButton("下一页", false,
                v -> changeAuditPage(auditPage + 1)));
        contentContainer.addView(bar);

        if (logs.isEmpty()) {
            LinearLayout empty = makeInfoCard(false);
            empty.addView(makePrimaryText("暂无匹配的请求", 16f, true));
            TextView sub = makeSubText("可切换筛选条件，或等待新的 Root 请求。");
            sub.setPadding(0, dp(4), 0, 0);
            empty.addView(sub);
            contentContainer.addView(empty);
            return;
        }

        int first = auditPage * PAGE_SIZE;
        for (int i = first; i < Math.min(first + PAGE_SIZE, logs.size()); i++) {
            String raw = logs.get(i);
            LinearLayout row = makeCardRow();
            row.setTag(i == first ? "audit-first" : "audit-" + i);
            row.setOnKeyListener((v, key, event) -> {
                if (key != android.view.KeyEvent.KEYCODE_DPAD_RIGHT || pages < 2) return false;
                if (event.getAction() == 0 && event.getRepeatCount() == 0)
                    changeAuditPage((auditPage + 1) % pages);
                return true;
            });
            // Expected format: MM-dd HH:mm:ss | [状态] app (uid=...) -> cmd
            String timePart = "";
            String bodyPart = raw;
            int pipe = raw.indexOf('|');
            if (pipe > 0) {
                timePart = raw.substring(0, pipe).trim();
                bodyPart = raw.substring(pipe + 1).trim();
            }
            boolean denied = bodyPart.startsWith("[拒绝]");
            boolean granted = bodyPart.startsWith("[允许]");
            String statusLabel = granted ? "允许" : (denied ? "拒绝" : "询问");
            if (bodyPart.startsWith("[")) {
                int close = bodyPart.indexOf(']');
                if (close > 0 && close + 1 < bodyPart.length()) {
                    bodyPart = bodyPart.substring(close + 1).trim();
                }
            }
            String actor = bodyPart;
            String cmdText = "";
            int arrow = bodyPart.indexOf("->");
            if (arrow > 0) {
                actor = bodyPart.substring(0, arrow).trim();
                cmdText = bodyPart.substring(arrow + 2).trim();
            }

            TextView statusPill = new TextView(this);
            statusPill.setText(statusLabel);
            statusPill.setTextSize(sp(12f));
            statusPill.setTypeface(Typeface.DEFAULT_BOLD);
            statusPill.setPadding(dp(10), dp(4), dp(10), dp(4));
            statusPill.setTextColor(denied ? palette.danger : (granted ? palette.positive : palette.warning));
            statusPill.setBackground(UiTheme.createBadgeDrawable(
                    denied ? palette.dangerSoft : (granted ? palette.positiveSoft : palette.cardElevatedFill),
                    dp(palette.isMaterial() ? 14 : 8)));
            LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            spLp.rightMargin = dp(12);
            row.addView(statusPill, spLp);

            LinearLayout midCol = new LinearLayout(this);
            midCol.setOrientation(LinearLayout.VERTICAL);
            midCol.addView(makePrimaryText(actor, 14f, true));
            if (!cmdText.isEmpty()) {
                TextView cmdTv = makeTertiaryText("命令: " + cmdText, 11.5f);
                cmdTv.setMaxLines(1);
                cmdTv.setEllipsize(TextUtils.TruncateAt.END);
                row.setOnClickListener(v -> {
                    boolean expand = cmdTv.getMaxLines() == 1;
                    cmdTv.setEllipsize(expand ? null : TextUtils.TruncateAt.END);
                    cmdTv.setMaxLines(expand ? Integer.MAX_VALUE : 1);
                    cmdTv.setTextColor(expand ? palette.textPrimary : palette.textTertiary);
                });
                cmdTv.setTypeface(Typeface.MONOSPACE);
                cmdTv.setPadding(0, dp(2), 0, 0);
                midCol.addView(cmdTv);
            }
            row.addView(midCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            if (!timePart.isEmpty()) {
                TextView tsTv = makeTertiaryText(timePart, 11.5f);
                row.addView(tsTv);
            }
            contentContainer.addView(row);
        }
        if (auditPage + 1 < pages)
            contentContainer.addView(makeActionButton("下一页", false, v -> changeAuditPage(auditPage + 1)));
    }

    private final class Gauge extends View {
        private final android.graphics.Paint paint = new android.graphics.Paint(1);
        private float fraction;
        boolean thermal;
        private int tint;
        Gauge() { super(ControlCenterActivity.this); }
        void set(long value, long total, int color) {
            fraction = total <= 0 ? 0 : Math.min(1f, Math.max(0f, (float)value / total));
            tint = color;
            invalidate();
        }
        @Override protected void onDraw(android.graphics.Canvas canvas) {
            int h = getHeight();
            paint.setColor(palette.isDark ? 0x33FFFFFF : 0x26000000);
            canvas.drawRoundRect(0, 0, getWidth(), h, h/2f, h/2f, paint);
            paint.setColor(tint);
            canvas.drawRoundRect(0, 0, getWidth()*fraction, h, h/2f, h/2f, paint);
            if (thermal) {
                paint.setColor(palette.warning);
                float x = getWidth() * .75f;
                canvas.drawRect(x - dp(1), 0, x + dp(1), h, paint);
            }
        }
    }

    private final class UploadStrip extends LinearLayout implements Runnable {
        final TextView name = makePrimaryText("", 15, true);
        final TextView detail = makeSubText("");
        final Gauge gauge = new Gauge();
        final boolean dark;
        UploadStrip(boolean fullscreen) {
            super(ControlCenterActivity.this);
            dark = fullscreen || palette.isDark;
            setOrientation(VERTICAL);
            name.setSingleLine();
            name.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            name.setTextColor(dark ? Color.WHITE : palette.textPrimary);
            detail.setTextColor(dark ? 0xFFE1EEFF : palette.textSecondary);
            setPadding(0, dp(8), 0, dp(4));
            addView(name);
            LinearLayout.LayoutParams track = new LinearLayout.LayoutParams(-1, dp(7));
            track.setMargins(0, dp(6), 0, dp(6));
            addView(gauge, track);
            addView(detail);
        }
        @Override protected void onWindowVisibilityChanged(int visibility) {
            super.onWindowVisibilityChanged(visibility);
            removeCallbacks(this);
            if (visibility == VISIBLE && isAttachedToWindow()) run();
        }
        @Override protected void onDetachedFromWindow() {
            removeCallbacks(this);
            super.onDetachedFromWindow();
        }
        public void run() {
            HttpTransferServer.Transfer[] tasks = HttpTransferServer.transfers();
            setVisibility(tasks.length == 0 ? GONE : VISIBLE);
            if (tasks.length != 0) {
                long bytes = 0, total = 0;
                double rate = 0;
                boolean known = true;
                long now = System.nanoTime();
                for (HttpTransferServer.Transfer t : tasks) {
                    long n = t.bytes;
                    bytes += n;
                    total += t.expected;
                    known &= t.expected > 0;
                    rate += n / Math.max(.05, (now - t.started) / 1e9);
                }
                HttpTransferServer.Transfer t = tasks[0];
                boolean done = t.finished != 0;
                String state = done ? (t.saved ? "已接收" : "接收失败") :
                        tasks.length == 1 && t.syncing ? "保存中" : "接收中";
                name.setText(state + "   ·   " + (tasks.length > 1 ? tasks.length + " 个文件" : t.name));
                gauge.setVisibility(known || done ? VISIBLE : GONE);
                gauge.set(done && t.saved ? 1 : bytes, done && t.saved ? 1 : total,
                        done ? (t.saved ? 0xFF55D9AA : 0xFFFF756F) : dark ? 0xFF80CAFF : palette.accent);
                String summary = formatSize(bytes);
                if (!done) {
                    if (known) summary = Math.min(99, (int)(bytes * 100.0 / total)) + "%    " + summary;
                    summary += "    均速 " + formatSize((long)rate) + "/s";
                    if (known && rate > 0 && total > bytes && tasks.length == 1)
                        summary += "    约 " + Math.max(1L, (long)Math.ceil((total - bytes) / rate)) + " 秒";
                } else if (t.saved) summary = "100%    " + summary;
                else summary = "已中断   ·   " + summary + "   ·   请重新发送";
                detail.setText(summary);
            }
            postDelayed(this, tasks.length == 0 ? 600 : 250);
        }
    }

    private void plot(TextView value, long amount, long total, int color) {
        Gauge bar = (Gauge)value.getTag();
        if (bar == null) return;
        bar.setVisibility(total > 0 && amount >= 0 ? View.VISIBLE : View.INVISIBLE);
        bar.set(amount, total, color);
    }

    private void showScan(String url) {
        int size = (int)(getResources().getDisplayMetrics().heightPixels * .60f);
        Bitmap bitmap = renderQrBitmap(url, size);
        if (bitmap == null) { toast("二维码生成失败，请使用浏览器地址"); return; }
        android.app.Dialog dialog = new android.app.Dialog(this, android.R.style.Theme_Material_NoActionBar_Fullscreen);
        scanDialog = dialog;
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER);
        body.setBackgroundColor(0xFF0D1726);
        ImageView code = new ImageView(this);
        code.setImageBitmap(bitmap);
        code.setBackgroundColor(Color.WHITE);
        body.addView(code, new LinearLayout.LayoutParams(size, size));
        TextView label = makePrimaryText(url, 22, true);
        label.setTextColor(Color.WHITE);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, dp(14), 0, dp(6));
        body.addView(label);
        TextView hint = makeSubText("同一局域网内扫码   ·   按确认或返回键关闭");
        hint.setTextColor(0xFFCAD8EE);
        hint.setGravity(Gravity.CENTER);
        body.addView(hint);
        body.addView(new UploadStrip(true), new LinearLayout.LayoutParams(
                (int)(getResources().getDisplayMetrics().widthPixels * .66f), -2));
        body.setFocusable(true);
        body.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(body);
        dialog.setOnDismissListener(d -> { code.setImageDrawable(null); scanDialog = null; });
        dialog.show();
        body.requestFocus();
    }

    private void renderTransferTab() {
        String url = transferReady ? "http://" + address + ":" + HttpTransferServer.DEFAULT_PORT : "等待网络与传输服务";
        File dir = TvManagerService.getTransferDir(this);

        // Widescreen Split Hero Card
        LinearLayout heroCard = makeInfoCard(false);
        heroCard.setOrientation(LinearLayout.HORIZONTAL);
        heroCard.setGravity(Gravity.CENTER_VERTICAL);

        ImageView qrView = new ImageView(this);
        Bitmap qrBmp = transferReady ? renderQrBitmap(url, dp(204)) : null;
        if (qrBmp != null) {
            qrView.setImageBitmap(qrBmp);
            currentQrBitmap = qrBmp;
            currentQrView = qrView;
        }
        qrView.setPadding(dp(8), dp(8), dp(8), dp(8));
        qrView.setBackground(UiTheme.createBadgeDrawable(Color.WHITE, dp(14)));
        qrView.setVisibility(qrBmp == null ? View.GONE : View.VISIBLE);
        LinearLayout.LayoutParams qlp = new LinearLayout.LayoutParams(dp(220), dp(220));
        qlp.rightMargin = dp(22);
        heroCard.addView(qrView, qlp);

        LinearLayout info = new LinearLayout(this);
        info.setOrientation(LinearLayout.VERTICAL);
        info.addView(makePrimaryText(transferReady ? "扫码传文件" : "等待连接", 21, true));
        info.addView(makeSubText(transferReady ? "手机扫码，或在电脑浏览器输入下方地址" : "请检查局域网连接和传输服务"));

        TextView addrTv = new TextView(this);
        addrTv.setText(url);
        addrTv.setTextColor(palette.accent);
        addrTv.setTypeface(Typeface.DEFAULT_BOLD);
        addrTv.setTextSize(sp(23f));
        addrTv.setPadding(0, dp(4), 0, dp(4));
        info.addView(addrTv);

        info.addView(makeTertiaryText("支持安装包和视频   ·   可用空间 " + gigabytes(dir.getUsableSpace()), 13));
        info.addView(new UploadStrip(false));

        LinearLayout heroActions = new LinearLayout(this);
        heroActions.setOrientation(LinearLayout.HORIZONTAL);
        heroActions.setPadding(0, dp(10), 0, 0);
        if (qrBmp != null) {
            Button zoom = makeActionButton("放大二维码", true, v -> showScan(url));
            zoom.setTag("zoom");
            heroActions.addView(zoom, marginRight(dp(12)));
        }
        heroActions.addView(makeActionButton("刷新列表", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                renderTab(TAB_TRANSFER);
            }
        }));
        info.addView(heroActions);

        heroCard.addView(info, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        contentContainer.addView(heroCard);

        File[] files = dir.listFiles();
        int validCount = 0;
        if (files != null) {
            Arrays.sort(files, new Comparator<File>() {
                @Override
                public int compare(File a, File b) {
                    return Long.compare(b.lastModified(), a.lastModified());
                }
            });
            for (File f : files) {
                if (f.isFile() && !f.getName().startsWith(".")) validCount++;
            }
        }

        LinearLayout filterBar = new LinearLayout(this);
        filterBar.setPadding(dp(4), dp(14), dp(4), dp(14));
        String[] kinds = {"全部  " + validCount, "安装包", "视频", "其他"};
        for (int i = 0; i < kinds.length; i++) {
            final int type = i;
            Button option = makeActionButton((type == fileFilter ? "✓  " : "") + kinds[i], type == fileFilter, v -> {
                fileFilter = type;
                renderTab(TAB_TRANSFER);
            });
            option.setTag("filter" + type);
            filterBar.addView(option, weightLp(1, i == 3 ? 0 : dp(12)));
        }
        contentContainer.addView(filterBar);
        int beforeFiles = contentContainer.getChildCount();

        if (validCount == 0 || files == null) {
            LinearLayout empty = makeInfoCard(false);
            empty.setPadding(dp(24), dp(22), dp(24), dp(22));
            empty.addView(makePrimaryText("还没有收到文件", 16f, true));
            TextView tip = makeSubText("传输完成后，安装包与视频会自动显示在这里");
            tip.setPadding(0, dp(4), 0, dp(16));
            empty.addView(tip);
            LinearLayout guide = new LinearLayout(this);
            guide.setOrientation(LinearLayout.HORIZONTAL);
            String[] gSteps = {"1. 手机与电视连同一 Wi-Fi", "2. 扫码上传 APK 或视频", "3. 按确认键安装或播放"};
            for (int g = 0; g < gSteps.length; g++) {
                TextView st = new TextView(this);
                st.setText(gSteps[g]);
                st.setTextColor(palette.textSecondary);
                st.setTextSize(sp(12.5f));
                st.setPadding(dp(12), dp(9), dp(12), dp(9));
                st.setGravity(Gravity.CENTER);
                st.setBackground(UiTheme.createBadgeDrawable(
                        palette.isDark ? 0x1AFFFFFF : 0x0F000000, dp(12)));
                guide.addView(st, weightLp(1f, g < 2 ? dp(10) : 0));
            }
            empty.addView(guide);
            contentContainer.addView(empty);
            return;
        }

        for (final File f : files) {
            if (!f.isFile() || f.getName().startsWith(".")) continue;
            final boolean isApk = f.getName().toLowerCase(Locale.US).endsWith(".apk");
            final boolean isVideo = HttpTransferServer.isVideoFile(f.getName());
            if (fileFilter != 0 && fileFilter != (isApk ? 1 : isVideo ? 2 : 3)) continue;
            LinearLayout row = makeCardRow();
            row.setTag("file:" + f.getAbsolutePath());

            TextView typeTag = new TextView(this);
            typeTag.setText(isApk ? "APK" : (isVideo ? "视频" : "文件"));
            typeTag.setTextSize(sp(11f));
            typeTag.setTypeface(Typeface.DEFAULT_BOLD);
            typeTag.setGravity(Gravity.CENTER);
            typeTag.setTextColor(isApk ? palette.positive : (isVideo ? palette.navSelectedText : palette.textSecondary));
            typeTag.setBackground(UiTheme.createBadgeDrawable(
                    isApk ? palette.positiveSoft : (isVideo ? palette.accentSoft : palette.cardElevatedFill),
                    dp(palette.isMaterial() ? 14 : 10)));
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(dp(54), dp(34));
            tlp.rightMargin = dp(14);
            row.addView(typeTag, tlp);

            LinearLayout leftCol = new LinearLayout(this);
            leftCol.setOrientation(LinearLayout.VERTICAL);
            TextView filename = makePrimaryText(f.getName(), 16, true);
            filename.setSingleLine(true);
            filename.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            leftCol.addView(filename);
            leftCol.addView(makeTertiaryText(formatSize(f.length())
                    + (isApk ? "  ·  确认后安装" : (isVideo ? "  ·  按确认键播放" : "")), 12f));
            row.addView(leftCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView act = new TextView(this);
            act.setText(isApk ? "安装" : (isVideo ? "全屏播放" : "查看路径"));
            act.setTextColor(isApk ? palette.positive : (isVideo ? palette.accent : palette.textSecondary));
            act.setTypeface(Typeface.DEFAULT_BOLD);
            act.setTextSize(sp(13f));
            act.setPadding(dp(12), dp(5), dp(12), dp(5));
            act.setBackground(UiTheme.createBadgeDrawable(
                    isApk ? palette.positiveSoft : (isVideo ? palette.accentSoft : palette.cardElevatedFill),
                    dp(palette.isMaterial() ? 16 : 10)));
            row.addView(act);

            row.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                        if (isApk) {
                            confirm("安装应用？", f.getName() + "\n请确认文件来源可信。", () -> {
                        toast("正在后台安装 " + f.getName() + " ...");
                        ioPool.execute(new Runnable() {
                            @Override
                            public void run() {
                                TvManagerService svc = TvManagerService.getInstance();
                                final String msg = svc != null ? svc.installApk(f) : "服务未启动";
                                mainHandler.post(new Runnable() {
                                    @Override
                                    public void run() {
                                        if (isUiUnavailable()) return;
                                        toast(msg);
                                    }
                                });
                            }
                        });
                            });
                    } else if (isVideo) {
                        TvManagerService svc = TvManagerService.getInstance();
                        if (svc != null) {
                            svc.launchCastPlayer("file://" + f.getAbsolutePath(), f.getName());
                        }
                    } else {
                        toast("文件路径: " + f.getAbsolutePath());
                    }
                }
            });
            contentContainer.addView(row);
        }
        if (contentContainer.getChildCount() == beforeFiles)
            contentContainer.addView(makeSubText("这个分类下还没有文件。"));
    }

    private void renderCastTab() {
        TvManagerService svc = TvManagerService.getInstance();
        boolean dlnaOn = svc != null && svc.isDlnaRunning();
        String ip = RootPolicyManager.getLocalIpv4();

        // Two-Column Widescreen Layout (4:6 Golden Ratio)
        LinearLayout twoCol = new LinearLayout(this);
        twoCol.setOrientation(LinearLayout.HORIZONTAL);

        // Left Card: Renderer Live Status & Direct URL Cast
        LinearLayout leftCard = makeInfoCard(false);
        leftCard.setPadding(dp(26), dp(30), dp(26), dp(30));
        leftCard.addView(makeTertiaryText("投屏设备名称", 14));
        TextView devName = makePrimaryText("CM311 TV 投屏", 24f, true);
        devName.setPadding(0, dp(4), 0, dp(8));
        leftCard.addView(devName);

        TextView statusBadge = castState = new TextView(this);
        statusBadge.setText(ip.startsWith("127.") ? "请先连接局域网" : dlnaOn ? "投屏服务已就绪" : "投屏服务未运行");
        statusBadge.setTextColor(palette.navSelectedText);
        statusBadge.setTypeface(Typeface.DEFAULT_BOLD);
        statusBadge.setTextSize(sp(13f));
        statusBadge.setPadding(dp(12), dp(6), dp(12), dp(6));
        statusBadge.setBackground(UiTheme.createBadgeDrawable(
                palette.accentSoft,
                dp(palette.isMaterial() ? 16 : 10)));
        leftCard.addView(statusBadge, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        TextView endpoints = makeSubText("也可以扫码打开网页，粘贴视频地址推送到电视。");
        endpoints.setPadding(0, dp(22), 0, dp(24));
        leftCard.addView(endpoints);

        leftCard.addView(makeActionButton("扫码推送视频", true, v -> {
            if (transferReady) showScan("http://" + address + ":" + HttpTransferServer.DEFAULT_PORT);
            else toast("请先检查网络和传输服务");
        }));
        LinearLayout.LayoutParams restart = new LinearLayout.LayoutParams(-1, -2);
        restart.topMargin = dp(12);
        leftCard.addView(makeActionButton("重启投屏与传输服务", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                TvManagerService s = TvManagerService.getInstance();
                if (s != null) {
                    confirm("重启服务？", "当前投屏与文件传输可能中断。", () -> {
                        s.restartServers();
                        renderTab(TAB_CAST);
                    });
                }
            }
        }), restart);
        LinearLayout.LayoutParams lCardLp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.42f);
        lCardLp.rightMargin = dp(14);
        twoCol.addView(leftCard, lCardLp);

        // Right Card: Quick Guide & Resume Last Cast
        LinearLayout rightCard = makeInfoCard(false);
        rightCard.setPadding(dp(28), dp(28), dp(28), dp(28));
        rightCard.addView(makePrimaryText("从手机投屏", 20, true));
        String[] steps = {"手机与电视连接同一局域网", "在视频应用中选择投屏", "选择 CM311 TV 投屏"};
        for (int i = 0; i < steps.length; i++) {
            LinearLayout step = new LinearLayout(this);
            step.setGravity(Gravity.CENTER_VERTICAL);
            step.setPadding(0, dp(18), 0, dp(4));
            TextView number = makePrimaryText(String.valueOf(i + 1), 16, true);
            number.setGravity(Gravity.CENTER);
            number.setTextColor(palette.navSelectedText);
            number.setBackground(UiTheme.createBadgeDrawable(palette.accentSoft, dp(18)));
            step.addView(number, new LinearLayout.LayoutParams(dp(36), dp(36)));
            TextView line = makePrimaryText(steps[i], 16, false);
            line.setPadding(dp(16), 0, 0, 0);
            step.addView(line, weightLp(1, 0));
            rightCard.addView(step);
        }
        TextView keys = makeSubText("确认键暂停或继续   ·   左右键调整进度");
        keys.setPadding(0, dp(18), 0, dp(14));
        rightCard.addView(keys);
        View castDiv = makeDivider();
        LinearLayout.LayoutParams cdlp = new LinearLayout.LayoutParams(-1, Math.max(1, dp(1)));
        cdlp.bottomMargin = dp(12);
        rightCard.addView(castDiv, cdlp);
        final String lastUrl = TvManagerService.getLastCastUrl();
        if (lastUrl != null && !lastUrl.isEmpty()) {
            String lastTitle = TvManagerService.getLastCastTitle();
            TextView prevInfo = makeTertiaryText("上次投屏: " + lastTitle, 12f);
            prevInfo.setSingleLine(true);
            prevInfo.setEllipsize(TextUtils.TruncateAt.MIDDLE);
            prevInfo.setPadding(0, 0, 0, dp(8));
            rightCard.addView(prevInfo);

            rightCard.addView(makeActionButton("续播上次投屏视频", false, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    TvManagerService s = TvManagerService.getInstance();
                    if (s != null) {
                        s.launchCastPlayer(lastUrl, TvManagerService.getLastCastTitle());
                    }
                }
            }), new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        } else {
            rightCard.addView(makeTertiaryText("当前暂无历史投屏记录", 12.5f));
        }
        twoCol.addView(rightCard, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.58f));

        contentContainer.addView(twoCol);
    }

    private void renderSecurityTab() {
        // 3x3 Deep Hardware, Video Decoder, Network & Kernel Telemetry Matrix
        final TextView[] metricVals = new TextView[9];
        final TextView[] metricNotes = new TextView[9];
        String[] metricTitles = {
                "处理器温度", "CPU 调频", "多核调度",
                "视频硬解", "HDMI 输出", "图形合成",
                "网络传输", "应用编译", "内存与安全"
        };
        String[] metricDefaults = {
                "检测中...", "检测中...", "检测中...",
                "检测中...", "检测中...", "检测中...",
                "检测中...", "检测中...", "读取中..."
        };
        String[] noteDefaults = {
                "温控线 75°C / 85°C", "interactive 调频器", "cpuset / 中断分流",
                "H.265 / H.264 / VP9", "EDID 色深能力检测", "mpgpu 双核 PP",
                "TCP 窗口 / 无线休眠", "dex2oat speed 状态", "Telnet:23 / 抓包状态"
        };

        LinearLayout metrics = new LinearLayout(this);
        metrics.setOrientation(LinearLayout.VERTICAL);
        int[] order = {0, 8, 7, 3, 4, 5, 1, 2, 6};
        for (int rowIdx = 0; rowIdx < 3; rowIdx++) {
            LinearLayout gridRow = new LinearLayout(this);
            gridRow.setOrientation(LinearLayout.HORIZONTAL);
            gridRow.setPadding(0, 0, 0, dp(9));
            for (int colIdx = 0; colIdx < 3; colIdx++) {
                int idx = order[rowIdx * 3 + colIdx];
                TextView valRef = new TextView(this);
                TextView noteRef = new TextView(this);
                metricVals[idx] = valRef;
                metricNotes[idx] = noteRef;
                LinearLayout cell = makeKpiCardWithRefs(
                        metricTitles[idx], metricDefaults[idx], palette.textPrimary, noteDefaults[idx], valRef, noteRef);
                cell.setPadding(dp(16), dp(12), dp(16), dp(12));
                if (rowIdx == 0) {
                    Gauge bar = new Gauge();
                    bar.thermal = idx == 0;
                    LinearLayout.LayoutParams track = new LinearLayout.LayoutParams(-1, dp(7));
                    track.topMargin = dp(9);
                    cell.addView(bar, track);
                    valRef.setTag(bar);
                }
                gridRow.addView(cell, weightLp(1f, colIdx < 2 ? dp(10) : 0));
            }
            metrics.addView(gridRow);
        }

        // Top Quick Action Toolbar
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(0, 0, 0, dp(10));

        bar.addView(makeActionButton("一键优化", true, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirm("执行一键优化？", "将调整系统、网络与播放参数，并执行安全加固。", () ->
                runPerfTask("正在应用全量底层优化与安全加固...", new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.applyAllRecommended();
                    }
                }, metricVals, metricNotes));
            }
        }), marginRight(dp(10)));

        final boolean bootTune = UiTheme.isBootPerfTuneEnabled(this);
        LinearLayout bootBtn = makeCardRow();
        bootBtn.setPadding(dp(16), dp(11), dp(16), dp(11));
        bootBtn.setTag("sec_boot_tune_btn");
        bootBtn.addView(makePrimaryText("开机自动优化", 14.5f, true), weightLp(1f, dp(8)));
        TextView bootBadge = new TextView(this);
        bootBadge.setText(bootTune ? "已开启" : "已关闭");
        bootBadge.setTextColor(bootTune ? palette.positive : palette.textSecondary);
        bootBadge.setTypeface(Typeface.DEFAULT_BOLD);
        bootBadge.setTextSize(sp(12f));
        bootBadge.setPadding(dp(12), dp(4), dp(12), dp(4));
        bootBadge.setBackground(UiTheme.createBadgeDrawable(
                bootTune ? palette.positiveSoft : palette.cardElevatedFill, dp(12)));
        bootBtn.addView(bootBadge);
        bootBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean next = !UiTheme.isBootPerfTuneEnabled(ControlCenterActivity.this);
                UiTheme.setBootPerfTuneEnabled(ControlCenterActivity.this, next);
                toast(next ? "已开启开机自动应用底层优化" : "已关闭开机自动优化");
                renderTab(TAB_SECURITY);
                View focusTarget = contentContainer.findViewWithTag("sec_boot_tune_btn");
                if (focusTarget != null) focusTarget.requestFocus();
            }
        });
        LinearLayout options = new LinearLayout(this);
        options.setPadding(0, dp(4), 0, 0);
        options.addView(bootBtn, weightLp(1, dp(10)));

        final boolean autoArt = UiTheme.isAutoArtCompileEnabled(this);
        LinearLayout autoArtBtn = makeCardRow();
        autoArtBtn.setPadding(dp(16), dp(11), dp(16), dp(11));
        autoArtBtn.setTag("sec_auto_art_btn");
        autoArtBtn.addView(makePrimaryText("新装自动 ART", 14.5f, true), weightLp(1f, dp(8)));
        TextView artBadge = new TextView(this);
        artBadge.setText(autoArt ? "已开启" : "已关闭");
        artBadge.setTextColor(autoArt ? palette.positive : palette.textSecondary);
        artBadge.setTypeface(Typeface.DEFAULT_BOLD);
        artBadge.setTextSize(sp(12f));
        artBadge.setPadding(dp(12), dp(4), dp(12), dp(4));
        artBadge.setBackground(UiTheme.createBadgeDrawable(
                autoArt ? palette.positiveSoft : palette.cardElevatedFill, dp(12)));
        autoArtBtn.addView(artBadge);
        autoArtBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                boolean next = !UiTheme.isAutoArtCompileEnabled(ControlCenterActivity.this);
                UiTheme.setAutoArtCompileEnabled(ControlCenterActivity.this, next);
                toast(next ? "已开启：新装/更新应用自动 ART speed 编译" : "已关闭新装自动 ART 编译");
                renderTab(TAB_SECURITY);
                View focusTarget = contentContainer.findViewWithTag("sec_auto_art_btn");
                if (focusTarget != null) focusTarget.requestFocus();
            }
        });
        options.addView(autoArtBtn, weightLp(1, 0));

        bar.addView(makeActionButton("刷新体检", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                        toast("正在重新检测设备");
                refreshSecurityInfo(metricVals, metricNotes);
            }
        }), marginRight(dp(10)));

        Button resetBtn = makeActionButton("恢复默认参数", false, new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirm("恢复默认参数？", "将重置已调整的内核参数。", () ->
                runPerfTask("正在恢复内核默认参数...", new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.restoreDefaults();
                    }
                }, metricVals, metricNotes));
            }
        });
        resetBtn.setBackground(UiTheme.createQuietDangerButtonDrawable(palette, getResources().getDisplayMetrics().density));
        resetBtn.setTextColor(UiTheme.createQuietDangerTextColors(palette));
        bar.addView(resetBtn);
        contentContainer.addView(bar);
        taskStatus = makeSubText(taskMessage);
        taskStatus.setBackground(UiTheme.createStaticCard(palette, getResources().getDisplayMetrics().density, true));
        taskStatus.setPadding(dp(16), dp(10), dp(16), dp(10));
        taskStatus.setVisibility(taskMessage.isEmpty() ? View.GONE : View.VISIBLE);
        contentContainer.addView(taskStatus);
        contentContainer.addView(metrics);
        contentContainer.addView(options);
        String closed = "高级调优    ·    查看 9 个单项";
        String opened = "收起高级调优";
        Button expand = makeActionButton(advanced ? opened : closed, false, v -> {
            advanced = !advanced;
            ((Button)v).setText(advanced ? opened : closed);
            int start = contentContainer.indexOfChild(v) + 1;
            for (int i = start; i < contentContainer.getChildCount(); i++)
                contentContainer.getChildAt(i).setVisibility(advanced ? View.VISIBLE : View.GONE);
            if (advanced) {
                View first = contentContainer.getChildAt(start);
                first.post(() -> {
                    if (v.hasFocus() && first.isShown()) first.requestFocus();
                });
            } else {
                v.requestFocus();
                contentScroll.smoothScrollTo(0, 0);
            }
        });
        expand.setTag("advanced");
        UiTheme.attachTvFocusScale(expand, 1.012f);
        LinearLayout.LayoutParams toggleParams = new LinearLayout.LayoutParams(-1, -2);
        toggleParams.topMargin = dp(12);
        toggleParams.bottomMargin = dp(12);
        contentContainer.addView(expand, toggleParams);
        refreshSecurityInfo(metricVals, metricNotes);

        addPerfActionRow(
                "视频解码与帧率",
                "调整首帧输出、VP9 低延迟和 23.976 fps 播放参数。",
                "硬解提速",
                true,
                new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.applyVideoDecoderTune();
                    }
                }, metricVals, metricNotes);

        addPerfActionRow(
                "HDMI 色深",
                "检查显示器能力，在 8 位与 10 位色深之间切换。",
                "切换色深",
                true,
                new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.toggleHdmiDeepColor();
                    }
                }, metricVals, metricNotes);

        addPerfActionRow(
                "流媒体网络",
                "将收发上限窗口调至 8 MB 并关闭无线省电休眠（保持标准兼容 TCP）。",
                "网络提速",
                true,
                new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.applyNetworkStreamingTune();
                    }
                }, metricVals, metricNotes);

        addPerfActionRow(
                "图形与多核调度",
                "启用 GPU 动态 1–2 核调度防过热降频，后台分核且严格不限制前台应用线程。",
                "图形/多核",
                true,
                new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.applyGpuAndIrqTune();
                    }
                }, metricVals, metricNotes);

        addPerfActionRow(
                "处理器调频",
                "将 CPU 负载阈值设为 82、升频防抖 40 ms 与 150 µs 调度，兼顾降温与流畅。",
                "控频调度",
                false,
                new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.applyCpuLadderTune();
                    }
                }, metricVals, metricNotes);

        addPerfActionRow(
                "应用编译",
                "检查桌面和第三方应用，跳过已完成编译的项目。此操作可能耗时较长。",
                "编译加速",
                true,
                new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.compileLauncherAndAppsArt();
                    }
                }, metricVals, metricNotes);

        addPerfActionRow(
                "系统动画",
                "将窗口、过渡和动画时长设为系统默认值的 0.5 倍。",
                "提速 0.5x",
                false,
                new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.applyAnimationFast();
                    }
                }, metricVals, metricNotes);

        addPerfActionRow(
                "后台服务加固",
                "关闭 Telnet 监听并停止相关抓包进程。",
                "立即加固",
                false,
                new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.applySecurityHardening();
                    }
                }, metricVals, metricNotes);

        addPerfActionRow(
                "压缩内存",
                "将 ZRAM 调至 512 MB。建议仅在多应用运行时内存不足的情况下使用。",
                "扩容 512M",
                false,
                new PerfAction() {
                    @Override
                    public RootPolicyManager.CommandResult execute() {
                        return PerfOptimizer.expandZram512M();
                    }
                }, metricVals, metricNotes);


    }

    private interface PerfAction {
        RootPolicyManager.CommandResult execute();
    }

    private void addPerfActionRow(String title, String desc, String badgeLabel, boolean accentBadge,
                                  final PerfAction action, final TextView[] metricVals, final TextView[] metricNotes) {
        LinearLayout row = makeCardRow();
        row.setTag("tune:" + badgeLabel);
        row.setVisibility(advanced ? View.VISIBLE : View.GONE);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(makePrimaryText(title, 15, true));
        TextView sub = makeTertiaryText(desc, 13);
        sub.setPadding(0, dp(2), 0, 0);
        col.addView(sub);
        row.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView act = new TextView(this);
        act.setText(badgeLabel);
        act.setTextColor(accentBadge ? palette.navSelectedText : palette.textSecondary);
        act.setTypeface(Typeface.DEFAULT_BOLD);
        act.setTextSize(sp(12.5f));
        act.setPadding(dp(12), dp(5), dp(12), dp(5));
        act.setBackground(UiTheme.createBadgeDrawable(
                accentBadge ? palette.accentSoft : palette.cardElevatedFill,
                dp(palette.isMaterial() ? 16 : 10)));
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.leftMargin = dp(12);
        row.addView(act, alp);

        row.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                confirm(title, desc, () -> runPerfTask("正在执行 " + badgeLabel + "…", action, metricVals, metricNotes));
            }
        });
        contentContainer.addView(row);
    }

    private boolean changingHome;
    private void addHomeSettings() {
        boolean supported = HomeIntegration.supported(this);
        boolean selected = HomeIntegration.enabled(this);
        LinearLayout card = makeCardRow();
        card.setTag("startup");
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(new RailIcon(0, dp(26), palette.navSelectedText));
        card.addView(icon);
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.setPadding(dp(16), 0, dp(12), 0);
        labels.addView(makePrimaryText("开机桌面与 Home 键", 17, true));
        labels.addView(makeSubText(!supported ? "打开系统默认桌面设置" :
                selected ? "已启用 CM311 桌面，可切回当贝" : "设置开机入口，保留原桌面"));
        card.addView(labels, weightLp(1, 0));
        TextView state = makePrimaryText(!supported ? "系统设置" : selected ? "切回当贝" : "启用 CM311", 14, true);
        state.setTextColor(palette.navSelectedText);
        state.setBackground(UiTheme.createBadgeDrawable(palette.accentSoft, dp(12)));
        state.setPadding(dp(14), dp(8), dp(14), dp(8));
        card.addView(state);
        card.setOnClickListener(v -> {
            if (!supported) { HomeIntegration.systemPicker(this); return; }
            if (changingHome) return;
            confirm(selected ? "切回当贝桌面？" : "使用 CM311 桌面？",
                    selected ? "关闭开机接管，恢复当贝的 Home 键入口。" :
                    "开机和按 Home 键时进入 CM311。可在这里切回当贝，无需卸载应用。", () -> {
                changingHome = true;
                state.setText("正在切换…");
                ioPool.execute(() -> {
                    boolean ok = HomeIntegration.select(this, !selected, false);
                    mainHandler.post(() -> {
                        changingHome = false;
                        if (isUiUnavailable()) return;
                        if (currentTab == TAB_SETTINGS) renderTab(TAB_SETTINGS);
                        toast(ok ? "已更新，按 Home 键验证" : "切换失败，请检查设备桌面设置与权限");
                    });
                });
            });
        });
        contentContainer.addView(card);
    }

    private void renderSettingsTab() {
        addHomeSettings();
        int currentStyle = palette.styleId;
        int currentMode = palette.modeId;
        int currentFont = UiTheme.getFontSizeId(this);

        // Section 1: UI Design System (Miuix vs Material) Side-by-Side
        contentContainer.addView(makeSectionHeader(desktopStyle() ? "界面风格  ·  跟随桌面" : "界面风格"));
        LinearLayout styleRow = new LinearLayout(this);
        styleRow.setOrientation(LinearLayout.HORIZONTAL);
        styleRow.setPadding(0, 0, 0, dp(6));

        int[] styles = {UiTheme.STYLE_MIUIX, UiTheme.STYLE_MATERIAL};
        for (int i = 0; i < styles.length; i++) {
            final int sid = styles[i];
            boolean active = (sid == currentStyle);
            final String tag = "style_card_" + sid;
            LinearLayout card = makeSelectableOptionCard(
                    UiTheme.getStyleName(sid),
                    sid == UiTheme.STYLE_MIUIX ? "柔和圆角与留白" : "色调分层与胶囊导航",
                    active ? "当前使用" : "点击切换",
                    active,
                    sid == UiTheme.STYLE_MIUIX ? 0xFF38BDF8 : 0xFF818CF8
            );
            card.setTag(tag);
            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("desktopStyle", false).apply();
                    UiTheme.setModeId(ControlCenterActivity.this, currentMode);
                    UiTheme.setStyleId(ControlCenterActivity.this, sid);
                    toast("界面风格已切换为：" + UiTheme.getStyleName(sid));
                    rebuildEntireUi(TAB_SETTINGS, tag);
                }
            });
            styleRow.addView(card, weightLp(1f, i == 0 ? dp(12) : 0));
        }
        contentContainer.addView(styleRow);

        // Section 2: Light / Dark Theme Mode Side-by-Side
        contentContainer.addView(makeSectionHeader("外观模式"));
        LinearLayout modeRow = new LinearLayout(this);
        modeRow.setOrientation(LinearLayout.HORIZONTAL);
        modeRow.setPadding(0, 0, 0, dp(6));

        int[] modes = {UiTheme.MODE_DARK, UiTheme.MODE_LIGHT};
        for (int i = 0; i < modes.length; i++) {
            final int mid = modes[i];
            boolean active = (mid == currentMode);
            final String tag = "mode_card_" + mid;
            LinearLayout card = makeSelectableOptionCard(
                    UiTheme.getModeName(mid) + "主题",
                    mid == UiTheme.MODE_DARK ? "适合夜间观看" : "适合明亮客厅",
                    active ? "当前使用" : "点击切换",
                    active,
                    mid == UiTheme.MODE_DARK ? 0xFF1E293B : 0xFFF8FAFC
            );
            card.setTag(tag);
            card.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    getPreferences(MODE_PRIVATE).edit().putBoolean("desktopStyle", false).apply();
                    UiTheme.setStyleId(ControlCenterActivity.this, currentStyle);
                    UiTheme.setModeId(ControlCenterActivity.this, mid);
                    toast("外观模式已切换为：" + UiTheme.getModeName(mid));
                    rebuildEntireUi(TAB_SETTINGS, tag);
                }
            });
            modeRow.addView(card, weightLp(1f, i == 0 ? dp(12) : 0));
        }
        contentContainer.addView(modeRow);

        // Section 3: Font Scale (3 Equal Columns)
        contentContainer.addView(makeSectionHeader("字体大小"));
        LinearLayout fontRow = new LinearLayout(this);
        fontRow.setOrientation(LinearLayout.HORIZONTAL);
        fontRow.setPadding(0, 0, 0, dp(6));
        int[] fontIds = {UiTheme.FONT_STANDARD, UiTheme.FONT_LARGE, UiTheme.FONT_XLARGE};
        for (int i = 0; i < fontIds.length; i++) {
            final int fid = fontIds[i];
            boolean active = (fid == currentFont);
            final String tag = "font_btn_" + fid;
            String label = new String[]{"标准", "大号", "超大"}[i] + (active ? "  ✓" : "");
            Button b = makeActionButton(label, active, new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    UiTheme.setFontSizeId(ControlCenterActivity.this, fid);
                    toast("字体已设为：" + UiTheme.getFontSizeName(fid));
                    rebuildEntireUi(TAB_SETTINGS, tag);
                }
            });
            b.setTag(tag);
            b.setSelected(false);
            b.setGravity(Gravity.CENTER);
            fontRow.addView(b, weightLp(1f, i < fontIds.length - 1 ? dp(10) : 0));
        }
        contentContainer.addView(fontRow);

        // Section 4: Service & About
        contentContainer.addView(makeSectionHeader("后台服务与关于"));
        final boolean autoStart = UiTheme.isAutoStartEnabled(this);
        LinearLayout autoRow = makeCardRow();
        autoRow.setTag("auto_start_row");
        LinearLayout autoCol = new LinearLayout(this);
        autoCol.setOrientation(LinearLayout.VERTICAL);
        autoCol.addView(makePrimaryText("开机自动启动 WLAN 传文件与投屏服务", 14.5f, true));
        autoCol.addView(makeTertiaryText("开启后机顶盒每次通电开机将自动在后台监听 :8899 与 DLNA :8900", 11.5f));
        autoRow.addView(autoCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView autoState = new TextView(this);
        autoState.setText(autoStart ? "已开启" : "已关闭");
        autoState.setTextColor(autoStart ? palette.positive : palette.textSecondary);
        autoState.setTypeface(Typeface.DEFAULT_BOLD);
        autoState.setTextSize(sp(12.5f));
        autoState.setPadding(dp(14), dp(5), dp(14), dp(5));
        autoState.setBackground(UiTheme.createBadgeDrawable(
                autoStart ? palette.positiveSoft : palette.cardElevatedFill,
                dp(palette.isMaterial() ? 16 : 10)));
        autoRow.addView(autoState);
        autoRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                UiTheme.setAutoStartEnabled(ControlCenterActivity.this, !autoStart);
                renderTab(TAB_SETTINGS);
                View row = contentContainer.findViewWithTag("auto_start_row");
                if (row != null) row.requestFocus();
            }
        });
        contentContainer.addView(autoRow);

        final boolean bootPerf = UiTheme.isBootPerfTuneEnabled(this);
        LinearLayout perfBootRow = makeCardRow();
        perfBootRow.setTag("boot_perf_row");
        LinearLayout perfBootCol = new LinearLayout(this);
        perfBootCol.setOrientation(LinearLayout.VERTICAL);
        perfBootCol.addView(makePrimaryText("开机自动应用 S905L3 底层性能优化与安全加固", 14.5f, true));
        perfBootCol.addView(makeTertiaryText("重启后自动写入阶梯控频、150µs 调度修正并关闭 23 端口 Telnet 与移动抓包", 11.5f));
        perfBootRow.addView(perfBootCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView perfBootState = new TextView(this);
        perfBootState.setText(bootPerf ? "已开启" : "已关闭");
        perfBootState.setTextColor(bootPerf ? palette.positive : palette.textSecondary);
        perfBootState.setTypeface(Typeface.DEFAULT_BOLD);
        perfBootState.setTextSize(sp(12.5f));
        perfBootState.setPadding(dp(14), dp(5), dp(14), dp(5));
        perfBootState.setBackground(UiTheme.createBadgeDrawable(
                bootPerf ? palette.positiveSoft : palette.cardElevatedFill,
                dp(palette.isMaterial() ? 16 : 10)));
        perfBootRow.addView(perfBootState);
        perfBootRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                UiTheme.setBootPerfTuneEnabled(ControlCenterActivity.this, !bootPerf);
                renderTab(TAB_SETTINGS);
                View row = contentContainer.findViewWithTag("boot_perf_row");
                if (row != null) row.requestFocus();
            }
        });
        contentContainer.addView(perfBootRow);

        final boolean autoArtSet = UiTheme.isAutoArtCompileEnabled(this);
        LinearLayout artAutoRow = makeCardRow();
        artAutoRow.setTag("auto_art_row");
        LinearLayout artAutoCol = new LinearLayout(this);
        artAutoCol.setOrientation(LinearLayout.VERTICAL);
        artAutoCol.addView(makePrimaryText("新装 / 更新应用自动执行 ART speed 机器码编译", 14.5f, true));
        artAutoCol.addView(makeTertiaryText("无论从网页端、应用市场还是 ADB 安装新软件，后台自动完成满速 AOT 编译", 11.5f));
        artAutoRow.addView(artAutoCol, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView artAutoState = new TextView(this);
        artAutoState.setText(autoArtSet ? "已开启" : "已关闭");
        artAutoState.setTextColor(autoArtSet ? palette.positive : palette.textSecondary);
        artAutoState.setTypeface(Typeface.DEFAULT_BOLD);
        artAutoState.setTextSize(sp(12.5f));
        artAutoState.setPadding(dp(14), dp(5), dp(14), dp(5));
        artAutoState.setBackground(UiTheme.createBadgeDrawable(
                autoArtSet ? palette.positiveSoft : palette.cardElevatedFill,
                dp(palette.isMaterial() ? 16 : 10)));
        artAutoRow.addView(artAutoState);
        artAutoRow.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                UiTheme.setAutoArtCompileEnabled(ControlCenterActivity.this, !autoArtSet);
                renderTab(TAB_SETTINGS);
                View row = contentContainer.findViewWithTag("auto_art_row");
                if (row != null) row.requestFocus();
            }
        });
        contentContainer.addView(artAutoRow);

        LinearLayout about = makeInfoCard(false);
        about.addView(makePrimaryText("CM311 TV 桌面  ·  " + palette.name, 15, true));
        TextView aboutSub = makeTertiaryText(
                "专为 CM311-1s 机顶盒打造  ·  支持 Miuix / Material 双设计语言与深浅色主题\n"
                        + "WLAN 文件与投屏控制台: 8899 端口  ·  DLNA 渲染器: 8900 端口 (SSDP 1900)", 11.5f);
        aboutSub.setPadding(0, dp(4), 0, 0);
        about.addView(aboutSub);
        contentContainer.addView(about);
    }

    private LinearLayout makeSelectableOptionCard(String title, String desc, String badgeText, boolean selected, int swatchColor) {
        LinearLayout card = makeCardRow();
        card.setSelected(selected);
        card.setPadding(dp(16), dp(14), dp(16), dp(14));

        View swatch = new View(this);
        swatch.setBackground(UiTheme.createBadgeDrawable(swatchColor,
                dp(swatchColor == 0xFF818CF8 ? 17 : 10)));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(dp(34), dp(34));
        slp.rightMargin = dp(14);
        card.addView(swatch, slp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.addView(makePrimaryText(title, 15f, true));
        TextView d = makeTertiaryText(desc, 11.5f);
        d.setPadding(0, dp(2), 0, 0);
        col.addView(d);
        card.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView badge = new TextView(this);
        badge.setText(badgeText);
        badge.setTextSize(sp(12f));
        badge.setTypeface(Typeface.DEFAULT_BOLD);
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        badge.setTextColor(selected ? palette.navSelectedText : palette.textSecondary);
        badge.setBackground(UiTheme.createBadgeDrawable(
                selected ? palette.accentSoft : palette.cardElevatedFill,
                dp(palette.isMaterial() ? 14 : 8)));
        card.addView(badge);
        return card;
    }

    private LinearLayout makeKpiCard(String label, String value, int valueColor, String footNote) {
        return makeKpiCardWithRef(label, value, valueColor, footNote, new TextView(this));
    }

    private LinearLayout makeKpiCardWithRef(String label, String value, int valueColor, String footNote, TextView valueTv) {
        return makeKpiCardWithRefs(label, value, valueColor, footNote, valueTv, new TextView(this));
    }

    private LinearLayout makeKpiCardWithRefs(String label, String value, int valueColor, String footNote, TextView valueTv, TextView noteTv) {
        LinearLayout card = makeInfoCard(false);
        card.setPadding(dp(16), dp(13), dp(16), dp(13));
        card.addView(makeTertiaryText(label, 11.5f));

        valueTv.setText(value);
        valueTv.setTextColor(valueColor);
        valueTv.setTypeface(Typeface.DEFAULT_BOLD);
        valueTv.setTextSize(sp(17.5f));
        valueTv.setMaxLines(2);
        valueTv.setEllipsize(TextUtils.TruncateAt.END);
        valueTv.setPadding(0, dp(4), 0, (footNote == null || footNote.isEmpty()) ? 0 : dp(3));
        card.addView(valueTv);

        if (footNote != null && !footNote.isEmpty()) {
            noteTv.setText(footNote);
            noteTv.setTextColor(palette.textTertiary);
            noteTv.setTextSize(sp(10.5f));
            noteTv.setMaxLines(2);
            noteTv.setEllipsize(TextUtils.TruncateAt.END);
            card.addView(noteTv);
        }
        return card;
    }

    private TextView makeSectionHeader(String title) {
        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(palette.textSecondary);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setTextSize(sp(13f));
        tv.setPadding(dp(4), dp(12), dp(4), dp(8));
        return tv;
    }

    private View makeDivider() {
        View v = new View(this);
        v.setBackgroundColor(palette.dividerColor);
        return v;
    }

    private void runPerfTask(String startMsg, final PerfAction action, final TextView[] metricVals, final TextView[] metricNotes) {
        if (busy) { toast("请等待当前任务完成"); return; }
        busy = true;
        taskMessage = startMsg;
        taskStatus.setVisibility(View.VISIBLE);
        taskStatus.setText(taskMessage);
        ioPool.execute(new Runnable() {
            @Override
            public void run() {
                RootPolicyManager.CommandResult result;
                try { result = action.execute(); }
                catch (RuntimeException e) { result = new RootPolicyManager.CommandResult(-1, "请检查设备状态后重试"); }
                final RootPolicyManager.CommandResult res = result;
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isUiUnavailable()) return;
                        busy = false;
                        taskMessage = (res.exitCode == 0 ? "执行结束" : "执行失败") +
                                (TextUtils.isEmpty(res.output) ? "" : " · " + res.output);
                        if (currentTab == TAB_SECURITY) {
                            taskStatus.setText(taskMessage);
                            taskStatus.setVisibility(View.VISIBLE);
                            if (metricVals[0].isAttachedToWindow()) refreshSecurityInfo(metricVals, metricNotes);
                            else renderTab(TAB_SECURITY);
                        } else toast("性能任务已结束，请在性能与安全中查看结果");
                    }
                });
            }
        });
    }

    private void refreshSecurityInfo(final TextView[] metricVals, final TextView[] metricNotes) {
        ioPool.execute(new Runnable() {
            @Override
            public void run() {
                final PerfOptimizer.PerfSnapshot snap = PerfOptimizer.collectSnapshot();
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (isUiUnavailable() || metricVals == null || metricVals.length < 9) return;
                        applySnapshotToGrid(snap, metricVals, metricNotes);
                    }
                });
            }
        });
    }

    private void applySnapshotToGrid(PerfOptimizer.PerfSnapshot snap, TextView[] metricVals, TextView[] metricNotes) {
        // [0] SoC Thermal
        metricVals[0].setText(snap.formatTempText());
        if (snap.tempCelsius >= 82) {
            metricVals[0].setTextColor(palette.danger);
        } else if (snap.tempCelsius >= 75) {
            metricVals[0].setTextColor(palette.warning);
        } else {
            metricVals[0].setTextColor(palette.positive);
        }
        if (metricNotes[0] != null) metricNotes[0].setText("0–100 °C   ·   温控线 75 °C");

        // [1] CPU Governor Ladder
        metricVals[1].setText(snap.formatCpuStatus());
        metricVals[1].setTextColor(snap.cpuLadderTuned ? palette.positive : palette.warning);
        if (metricNotes[1] != null) metricNotes[1].setText(snap.formatCpuNote());

        // [2] Scheduler & Multi-core Isolation
        metricVals[2].setText(snap.formatSchedStatus());
        metricVals[2].setTextColor((snap.schedTuned && snap.cpusetIsolated) ? palette.positive : palette.warning);
        if (metricNotes[2] != null) metricNotes[2].setText(snap.formatSchedNote());

        // [3] Amlogic Hardware Video Decoder
        metricVals[3].setText(snap.formatVdecStatus());
        metricVals[3].setTextColor((snap.vdecFastOutput && snap.fracRateEnabled) ? palette.positive : palette.accent);
        if (metricNotes[3] != null) metricNotes[3].setText(snap.formatVdecNote());

        // [4] HDMI Deep Color & Output
        metricVals[4].setText(snap.formatHdmiStatus());
        metricVals[4].setTextColor(snap.isHdmi10BitActive() ? palette.positive : palette.textPrimary);
        if (metricNotes[4] != null) metricNotes[4].setText(snap.formatHdmiNote());

        // [5] Mali-450 GPU & Animations
        metricVals[5].setText(snap.formatGpuStatus());
        metricVals[5].setTextColor((snap.gpuTuned && snap.animFast) ? palette.positive : palette.warning);
        if (metricNotes[5] != null) metricNotes[5].setText(snap.formatGpuNote());

        // [6] Streaming TCP & Wi-Fi Power-Save
        metricVals[6].setText(snap.formatNetStatus());
        metricVals[6].setTextColor(snap.netStreamingTuned ? palette.positive : palette.warning);
        if (metricNotes[6] != null) metricNotes[6].setText(snap.formatNetNote());

        // [7] Launcher & App ART 'speed'
        metricVals[7].setText(snap.formatArtStatus());
        metricVals[7].setTextColor(snap.isAllArtSpeed() ? palette.positive : palette.accent);
        if (metricNotes[7] != null) metricNotes[7].setText(snap.formatArtNote());

        // [8] Memory & Security
        metricVals[8].setText(snap.formatMemAndSecStatus());
        metricVals[8].setTextColor(palette.textPrimary);
        if (metricNotes[8] != null) {
            metricNotes[8].setText(snap.formatSecurityNote());
            metricNotes[8].setTextColor((!snap.telnetOpen && !snap.probeRunning) ? palette.positive : palette.danger);
        }
        plot(metricVals[0], snap.tempCelsius, 100, metricVals[0].getCurrentTextColor());
        plot(metricVals[7], snap.speedAppsCount, snap.totalUserAppsCount, palette.navSelectedText);
        java.util.regex.Matcher memory = java.util.regex.Pattern.compile("(\\d+)\\s*/\\s*(\\d+)").matcher(snap.memSummary);
        if (memory.find()) plot(metricVals[8], Long.parseLong(memory.group(1)),
                Long.parseLong(memory.group(2)), palette.positive);
        else plot(metricVals[8], 0, 0, palette.positive);
    }

    private Bitmap renderQrBitmap(String text, int sizePx) {
        try {
            boolean[][] m = QrCodeGenerator.encode(text);
            int n = m.length;
            int quiet = 4;
            int total = n + quiet * 2;
            int scale = Math.max(1, sizePx / total);
            int dim = total * scale;
            int[] pixels = new int[dim * dim];
            Arrays.fill(pixels, Color.WHITE);
            for (int r = 0; r < n; r++) {
                for (int c = 0; c < n; c++) {
                    if (m[r][c]) {
                        int y0 = (r + quiet) * scale;
                        int x0 = (c + quiet) * scale;
                        for (int dy = 0; dy < scale; dy++) {
                            int rowOff = (y0 + dy) * dim + x0;
                            for (int dx = 0; dx < scale; dx++) {
                                pixels[rowOff + dx] = 0xFF111318;
                            }
                        }
                    }
                }
            }
            return Bitmap.createBitmap(pixels, dim, dim, Bitmap.Config.ARGB_8888);
        } catch (Exception e) {
            return null;
        }
    }

    private Button makeCompactHeaderPill(String text, View.OnClickListener listener) {
        float density = getResources().getDisplayMetrics().density;
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(UiTheme.createActionButtonTextColors(palette, false));
        b.setTextSize(sp(12f));
        b.setAllCaps(false);
        b.setMinimumWidth(0);
        b.setMinimumHeight(0);
        b.setMinWidth(0);
        b.setMinHeight(0);
        b.setPadding(dp(13), dp(6), dp(13), dp(6));
        b.setBackground(UiTheme.createActionButtonDrawable(palette, density, false));
        b.setFocusable(true);
        UiTheme.attachTvFocusScale(b, 1.03f);
        b.setOnClickListener(listener);
        return b;
    }

    private Button makeActionButton(String text, boolean tonalAccent, View.OnClickListener listener) {
        float density = getResources().getDisplayMetrics().density;
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(UiTheme.createActionButtonTextColors(palette, tonalAccent));
        b.setTextSize(sp(15));
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setAllCaps(false);
        b.setMinimumHeight(0);
        b.setMinHeight(0);
        b.setPadding(dp(18), dp(10), dp(18), dp(10));
        b.setBackground(UiTheme.createActionButtonDrawable(palette, density, tonalAccent));
        b.setFocusable(true);
        UiTheme.attachTvFocusScale(b, 1.04f);
        b.setOnClickListener(listener);
        return b;
    }

    private LinearLayout makeCardRow() {
        float density = getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        row.setBackground(UiTheme.createFocusableCard(palette, density));
        row.setFocusable(true);
        UiTheme.attachTvFocusScale(row, 1.018f);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private LinearLayout makeInfoCard(boolean elevated) {
        float density = getResources().getDisplayMetrics().density;
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(18), dp(15), dp(18), dp(15));
        card.setBackground(UiTheme.createStaticCard(palette, density, elevated));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        card.setLayoutParams(lp);
        return card;
    }

    private TextView makePrimaryText(String text, float baseSp, boolean bold) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(palette.textPrimary);
        tv.setTextSize(sp(baseSp));
        if (bold) tv.setTypeface(Typeface.DEFAULT_BOLD);
        return tv;
    }

    private TextView makeSubText(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(palette.textSecondary);
        tv.setTextSize(sp(12.5f));
        return tv;
    }

    private TextView makeTertiaryText(String text, float baseSp) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(palette.textTertiary);
        tv.setTextSize(sp(baseSp));
        return tv;
    }

    private LinearLayout.LayoutParams marginRight(int px) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = px;
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(float weight, int rightMarginPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, weight);
        lp.rightMargin = rightMarginPx;
        return lp;
    }

    private String formatSize(long bytes) {
        if (bytes >= 1048576L) {
            return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        }
        return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
    }

    private float sp(float base) {
        return Math.max(12.5f, base) * fontScale;
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private boolean isUiUnavailable() {
        if (isFinishing()) return true;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR1 && isDestroyed()) return true;
        return false;
    }

    private void clearContentContainer() {
        if (isFinishing() && scanDialog != null) scanDialog.dismiss();
        if (currentQrView != null) {
            currentQrView.setImageDrawable(null);
            currentQrView = null;
        }
        if (currentQrBitmap != null) {
            if (!currentQrBitmap.isRecycled()) {
                currentQrBitmap.recycle();
            }
            currentQrBitmap = null;
        }
        if (contentContainer != null) {
            int count = contentContainer.getChildCount();
            for (int i = 0; i < count; i++) {
                View child = contentContainer.getChildAt(i);
                if (child != null) {
                    child.animate().cancel();
                }
            }
            contentContainer.removeAllViews();
        }
    }
}
