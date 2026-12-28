package eu.chainfire.supersu;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageInfo;
import android.media.AudioManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Environment;
import android.os.IBinder;

import java.io.File;

/**
 * Foreground service hosting the WLAN HTTP File Transfer server (port 8899)
 * and the DLNA/UPnP MediaRenderer cast server (SSDP 1900 + SOAP 8900).
 */
public class TvManagerService extends Service {

    public static final String ACTION_FILES_UPDATED = "eu.chainfire.supersu.FILES_UPDATED";
    public static final String ACTION_PLAYER_CMD = "eu.chainfire.supersu.PLAYER_CMD";
    public static final String EXTRA_CMD = "cmd";
    public static final String EXTRA_URL = "url";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_SEEK_MS = "seek_ms";

    private static final String CHANNEL_ID = "cm311_tv_manager";
    private static final int NOTIF_ID = 1001;

    private static volatile TvManagerService instance;
    private static volatile String playerState = "STOPPED";
    private static volatile long playerPosMs = 0;
    private static volatile long playerDurMs = 0;
    private static volatile String lastCastUrl = "";
    private static volatile String lastCastTitle = "";

    private HttpTransferServer httpServer;
    private DlnaCastServer dlnaServer;
    private WifiManager.MulticastLock multicastLock;
    private final PackageOptimizeReceiver pkgOptimizeReceiver = new PackageOptimizeReceiver();
    private boolean pkgReceiverRegistered = false;

    public static TvManagerService getInstance() {
        return instance;
    }

    public static void updatePlayerState(String state, long posMs, long durMs) {
        playerState = state;
        playerPosMs = posMs;
        playerDurMs = durMs;
    }

    public static String getLastCastUrl() {
        return lastCastUrl;
    }

    public static String getLastCastTitle() {
        return lastCastTitle;
    }

    public static File getTransferDir(Context context) {
        File dl = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "TVBoxTransfer");
        if (dl.exists() || dl.mkdirs()) {
            return dl;
        }
        File fallback = new File(context.getFilesDir(), "transfer");
        fallback.mkdirs();
        return fallback;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        startForegroundCompat();
        acquireMulticastLock();
        startServers();
        registerPackageWatcher();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (httpServer == null || !httpServer.isRunning() || dlnaServer == null || !dlnaServer.isRunning()) {
            startServers();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        unregisterPackageWatcher();
        stopServers();
        releaseMulticastLock();
        instance = null;
        super.onDestroy();
    }

    private void registerPackageWatcher() {
        if (pkgReceiverRegistered) return;
        try {
            IntentFilter f = new IntentFilter();
            f.addAction(Intent.ACTION_PACKAGE_ADDED);
            f.addAction(Intent.ACTION_PACKAGE_REPLACED);
            f.addDataScheme("package");
            registerReceiver(pkgOptimizeReceiver, f);
            pkgReceiverRegistered = true;
        } catch (Exception ignored) {
        }
    }

    private void unregisterPackageWatcher() {
        if (!pkgReceiverRegistered) return;
        try {
            unregisterReceiver(pkgOptimizeReceiver);
        } catch (Exception ignored) {
        }
        pkgReceiverRegistered = false;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    public boolean isHttpRunning() {
        return httpServer != null && httpServer.isRunning();
    }

    public boolean isDlnaRunning() {
        return dlnaServer != null && dlnaServer.isRunning();
    }

    public synchronized void restartServers() {
        stopServers();
        startServers();
    }

    private synchronized void startServers() {
        if (httpServer == null || !httpServer.isRunning()) {
            httpServer = new HttpTransferServer(HttpTransferServer.DEFAULT_PORT, getTransferDir(this),
                    new HttpTransferServer.Callback() {
                        @Override
                        public void onFilesChanged() {
                            Intent i = new Intent(ACTION_FILES_UPDATED);
                            i.setPackage(getPackageName());
                            sendBroadcast(i);
                        }

                        @Override
                        public String onInstallApk(File apkFile) {
                            return installApk(apkFile);
                        }

                        @Override
                        public void onCastUrl(String url, String title) {
                            launchCastPlayer(url, title);
                        }
                    });
            try {
                httpServer.start();
            } catch (Exception ignored) {
            }
        }

        if (dlnaServer == null || !dlnaServer.isRunning()) {
            dlnaServer = new DlnaCastServer(new DlnaCastServer.CastControlListener() {
                @Override
                public void onPlayUrl(String url, String title) {
                    launchCastPlayer(url, title);
                }

                @Override
                public void onPause() {
                    sendPlayerCommand("PAUSE", null, null, 0);
                }

                @Override
                public void onResume() {
                    sendPlayerCommand("RESUME", null, null, 0);
                }

                @Override
                public void onStop() {
                    sendPlayerCommand("STOP", null, null, 0);
                }

                @Override
                public void onSeekMs(long positionMs) {
                    sendPlayerCommand("SEEK", null, null, positionMs);
                }

                @Override
                public void onSetVolume(int percent) {
                    AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                    if (am != null) {
                        int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                        int target = Math.max(0, Math.min(max, (int) Math.round(percent * max / 100.0)));
                        am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0);
                    }
                }

                @Override
                public long getCurrentPositionMs() {
                    return playerPosMs;
                }

                @Override
                public long getDurationMs() {
                    return playerDurMs;
                }

                @Override
                public String getTransportState() {
                    return playerState;
                }

                @Override
                public int getVolumePercent() {
                    AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
                    if (am == null) return 50;
                    int max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC);
                    int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                    return max > 0 ? (cur * 100 / max) : 50;
                }
            });
            try {
                dlnaServer.start();
            } catch (Exception ignored) {
            }
        }
    }

    private synchronized void stopServers() {
        if (httpServer != null) {
            httpServer.stop();
            httpServer = null;
        }
        if (dlnaServer != null) {
            dlnaServer.stop();
            dlnaServer = null;
        }
    }

    public String installApk(File apkFile) {
        if (apkFile == null || !apkFile.isFile()) {
            return "安装失败: APK 文件不存在";
        }
        if (!apkFile.getName().toLowerCase(java.util.Locale.US).endsWith(".apk")) {
            return "安装失败: 仅支持 .apk 安装包";
        }
        String quotedPath = "'" + apkFile.getAbsolutePath().replace("'", "'\\''") + "'";
        RootPolicyManager.CommandResult res = RootPolicyManager.execRoot("pm install -r " + quotedPath, 120000L);
        if (res.exitCode == 0 && res.output.contains("Success")) {
            if (UiTheme.isAutoArtCompileEnabled(this)) {
                try {
                    PackageInfo pi = getPackageManager().getPackageArchiveInfo(apkFile.getAbsolutePath(), 0);
                    if (pi != null && pi.packageName != null) {
                        PerfOptimizer.compileSinglePackageAsync(getApplicationContext(), pi.packageName, null);
                    }
                } catch (Exception ignored) {
                }
            }
            return "静默安装成功（后台自动 ART 编译加速中）: " + apkFile.getName();
        }
        return "安装返回 (code=" + res.exitCode + "): " + res.output;
    }

    public void launchCastPlayer(String url, String title) {
        lastCastUrl = url;
        lastCastTitle = title != null ? title : "WLAN 投屏";
        Intent i = new Intent(this, CastPlayerActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra(EXTRA_URL, url);
        i.putExtra(EXTRA_TITLE, lastCastTitle);
        startActivity(i);
    }

    private void sendPlayerCommand(String cmd, String url, String title, long seekMs) {
        Intent i = new Intent(ACTION_PLAYER_CMD);
        i.setPackage(getPackageName());
        i.putExtra(EXTRA_CMD, cmd);
        if (url != null) i.putExtra(EXTRA_URL, url);
        if (title != null) i.putExtra(EXTRA_TITLE, title);
        i.putExtra(EXTRA_SEEK_MS, seekMs);
        sendBroadcast(i);
    }

    private void acquireMulticastLock() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                multicastLock = wm.createMulticastLock("CM311DlnaCastLock");
                multicastLock.setReferenceCounted(false);
                multicastLock.acquire();
            }
        } catch (Exception ignored) {
        }
    }

    private void releaseMulticastLock() {
        if (multicastLock != null && multicastLock.isHeld()) {
            try {
                multicastLock.release();
            } catch (Exception ignored) {
            }
        }
        multicastLock = null;
    }

    private void startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "CM311 TV 传输与投屏服务", NotificationManager.IMPORTANCE_LOW);
                nm.createNotificationChannel(ch);
            }
            Notification n = new Notification.Builder(this, CHANNEL_ID)
                    .setContentTitle("CM311 TV 管家运行中")
                    .setContentText("WLAN 传文件(:8899) · DLNA 投屏(:8900)")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .build();
            startForeground(NOTIF_ID, n);
        } else {
            Notification n = new Notification.Builder(this)
                    .setContentTitle("CM311 TV 管家运行中")
                    .setContentText("WLAN 传文件(:8899) · DLNA 投屏(:8900)")
                    .setSmallIcon(android.R.drawable.ic_media_play)
                    .build();
            startForeground(NOTIF_ID, n);
        }
    }
}
