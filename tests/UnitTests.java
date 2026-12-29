import eu.chainfire.supersu.DlnaCastServer;
import eu.chainfire.supersu.HttpTransferServer;
import eu.chainfire.supersu.PerfOptimizer;
import eu.chainfire.supersu.QrCodeGenerator;
import eu.chainfire.supersu.RootPolicyManager;
import eu.chainfire.supersu.UiTheme;
import eu.chainfire.supersu.WallpaperStore;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public class UnitTests {

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws Exception {
        testRootPolicyRoundTrip();
        testHttpMultipartAndSanitize();
        testDlnaSoapHandlers();
        testQrCodeGenerator();
        testUiThemeStylesAndModes();
        testPerfOptimizerParser();
        testWallpaperPoolParser();
        System.out.println("ALL 7 UNIT TEST SUITES PASSED!");
    }

    private static void testRootPolicyRoundTrip() {
        RootPolicyManager.PolicyConfig cfg = new RootPolicyManager.PolicyConfig();
        cfg.defaultAccess = RootPolicyManager.ACCESS_DENY;
        cfg.uidAccess.put(10018, RootPolicyManager.ACCESS_DENY);
        cfg.uidAccess.put(10030, RootPolicyManager.ACCESS_GRANT);

        String serialized = RootPolicyManager.serializeConfig(cfg);
        RootPolicyManager.PolicyConfig parsed = RootPolicyManager.parseConfig(serialized);

        check(parsed.defaultAccess == RootPolicyManager.ACCESS_DENY, "defaultAccess should be DENY");
        check(Integer.valueOf(RootPolicyManager.ACCESS_DENY).equals(parsed.uidAccess.get(10018)), "uid 10018 should be DENY");
        check(Integer.valueOf(RootPolicyManager.ACCESS_GRANT).equals(parsed.uidAccess.get(10030)), "uid 10030 should be GRANT");
        check(parsed.enableMultiUser && parsed.enableDuringBoot && parsed.notify && parsed.log, "boolean flags should survive round-trip");
        System.out.println("[PASS] testRootPolicyRoundTrip");
    }

    private static void testHttpMultipartAndSanitize() throws Exception {
        check("app.apk".equals(HttpTransferServer.sanitizeFileName("../../etc/app.apk")), "path traversal must be stripped");
        check("my_app.apk".equals(HttpTransferServer.sanitizeFileName("C:\\Users\\test\\my_app.apk")), "Windows path must be stripped");
        check("file.bin".equals(HttpTransferServer.sanitizeFileName(".")), "dot must fallback to file.bin");
        check("file.bin".equals(HttpTransferServer.sanitizeFileName("..")), "dotdot must fallback to file.bin");
        check("----WebKitFormBoundaryABC".equals(
                HttpTransferServer.extractBoundary("multipart/form-data; boundary=----WebKitFormBoundaryABC")),
                "boundary extraction failed");

        String boundary = "TestBoundary123";
        String payload = "HELLO_APK_BINARY_CONTENT_1234567890";
        String body = "--" + boundary + "\r\n"
                + "Content-Disposition: form-data; name=\"file\"; filename=\"demo.apk\"\r\n"
                + "Content-Type: application/vnd.android.package-archive\r\n\r\n"
                + payload + "\r\n"
                + "--" + boundary + "--\r\n";
        byte[] bytes = body.getBytes(StandardCharsets.ISO_8859_1);
        File tmpDir = Files.createTempDirectory("cm311_upload_test").toFile();
        try {
            File saved = HttpTransferServer.saveMultipartFile(
                    new ByteArrayInputStream(bytes), bytes.length, boundary, tmpDir);
            check(saved != null && saved.exists(), "uploaded file must exist");
            check("demo.apk".equals(saved.getName()), "filename mismatch");
            String content = new String(Files.readAllBytes(saved.toPath()), StandardCharsets.ISO_8859_1);
            check(payload.equals(content), "payload content mismatch: got [" + content + "]");

            // Truncated upload without closing boundary must be rejected and leave no temp file
            String truncated = "--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"file\"; filename=\"broken.apk\"\r\n\r\nPARTIAL_DATA";
            byte[] truncBytes = truncated.getBytes(StandardCharsets.ISO_8859_1);
            File rejected = HttpTransferServer.saveMultipartFile(
                    new ByteArrayInputStream(truncBytes), truncBytes.length, boundary, tmpDir);
            check(rejected == null, "truncated multipart upload must return null");
            check(!new File(tmpDir, "broken.apk").exists(), "truncated file must not be saved");
        } finally {
            for (File f : tmpDir.listFiles()) f.delete();
            tmpDir.delete();
        }
        System.out.println("[PASS] testHttpMultipartAndSanitize");
    }

    private static void testDlnaSoapHandlers() {
        final AtomicReference<String> playedUrl = new AtomicReference<>();
        final AtomicReference<Long> seekTarget = new AtomicReference<>(-1L);
        DlnaCastServer server = new DlnaCastServer(new DlnaCastServer.CastControlListener() {
            @Override public void onPlayUrl(String url, String title) { playedUrl.set(url); }
            @Override public void onPause() {}
            @Override public void onResume() {}
            @Override public void onStop() {}
            @Override public void onSeekMs(long positionMs) { seekTarget.set(positionMs); }
            @Override public void onSetVolume(int percent) {}
            @Override public long getCurrentPositionMs() { return 65000; }
            @Override public long getDurationMs() { return 3661000; }
            @Override public String getTransportState() { return "PLAYING"; }
            @Override public int getVolumePercent() { return 75; }
        });

        String setUriBody = "<CurrentURI>http://192.168.2.10:8080/live.m3u8?a=1&amp;b=2</CurrentURI>";
        server.handleSoapAction("\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"", setUriBody);
        check("http://192.168.2.10:8080/live.m3u8?a=1&b=2".equals(playedUrl.get()), "decoded URI mismatch: " + playedUrl.get());

        // SetNextAVTransportURI should queue nextUri without overwriting currentUri
        server.handleSoapAction("\"urn:schemas-upnp-org:service:AVTransport:1#SetNextAVTransportURI\"",
                "<NextURI>http://192.168.2.10:8080/next.mp4</NextURI>");
        check("http://192.168.2.10:8080/live.m3u8?a=1&b=2".equals(server.getCurrentUri()), "SetNextAVTransportURI must not hijack currentUri");

        String posResp = server.handleSoapAction("\"urn:schemas-upnp-org:service:AVTransport:1#GetPositionInfo\"", "");
        check(posResp.contains("<RelTime>00:01:05</RelTime>"), "RelTime mismatch");
        check(posResp.contains("<TrackDuration>01:01:01</TrackDuration>"), "TrackDuration mismatch");

        server.handleSoapAction("\"urn:schemas-upnp-org:service:AVTransport:1#Seek\"", "<Target>00:02:30</Target>");
        check(seekTarget.get() == 150000L, "Seek ms mismatch: " + seekTarget.get());

        String volResp = server.handleSoapAction("\"urn:schemas-upnp-org:service:RenderingControl:1#GetVolume\"", "");
        check(volResp.contains("<CurrentVolume>75</CurrentVolume>"), "Volume mismatch");
        System.out.println("[PASS] testDlnaSoapHandlers");
    }

    private static void testQrCodeGenerator() {
        boolean[][] qr = QrCodeGenerator.encode("http://192.168.2.102:8899");
        check(qr.length == 25 && qr[0].length == 25, "Expected QR Version 2 (25x25), got " + qr.length);
        // Top-left finder pattern corner and center must be dark
        check(qr[0][0] && qr[0][6] && qr[6][0] && qr[3][3], "Top-left finder pattern invalid");
        check(!qr[1][1] && !qr[5][5], "Top-left finder white ring invalid");
        // Timing pattern
        check(qr[6][8] && !qr[6][9] && qr[6][10], "Timing pattern invalid");
        System.out.println("[PASS] testQrCodeGenerator");
    }

    private static void testUiThemeStylesAndModes() {
        UiTheme.Palette miuixDark = UiTheme.resolvePalette(UiTheme.STYLE_MIUIX, UiTheme.MODE_DARK);
        UiTheme.Palette miuixLight = UiTheme.resolvePalette(UiTheme.STYLE_MIUIX, UiTheme.MODE_LIGHT);
        UiTheme.Palette matDark = UiTheme.resolvePalette(UiTheme.STYLE_MATERIAL, UiTheme.MODE_DARK);
        UiTheme.Palette matLight = UiTheme.resolvePalette(UiTheme.STYLE_MATERIAL, UiTheme.MODE_LIGHT);

        check(miuixDark.isMiuix() && miuixDark.isDark, "Miuix dark flags invalid");
        check(miuixLight.isMiuix() && !miuixLight.isDark, "Miuix light flags invalid");
        check(matDark.isMaterial() && matDark.isDark, "Material dark flags invalid");
        check(matLight.isMaterial() && !matLight.isDark, "Material light flags invalid");
        check(miuixDark.bgStart != miuixLight.bgStart, "Miuix dark/light backgrounds must differ");
        check(matDark.bgStart != matLight.bgStart, "Material dark/light backgrounds must differ");
        check(UiTheme.getFontScale(UiTheme.FONT_LARGE) > 1.0f, "Large font scale must exceed 1.0");
        System.out.println("[PASS] testUiThemeStylesAndModes");
    }

    private static void testPerfOptimizerParser() {
        String sample = "TEMP=75\n"
                + "GOV=interactive\n"
                + "TLOADS=82\n"
                + "SCHED_MIG=150000\n"
                + "BG_CPUSET=2-3\n"
                + "H265_FAST=1\n"
                + "VP9_LOWLAT=1\n"
                + "FRAC_RATE=1\n"
                + "HDMI_ATTR=444,10bit\n"
                + "HDMI_10B_CAP=1\n"
                + "GPU_MIN_PP=1\n"
                + "GPU_MAX_FREQ=4\n"
                + "RMEM_MAX=8388608\n"
                + "WIFI_PS=OFF\n"
                + "MEM=1060 / 2012 MB\n"
                + "ZRAM=256MB\n"
                + "DISP=1080p60hz\n"
                + "TELNET=CLOSED\n"
                + "PROBE=STOPPED\n"
                + "ANIM_WIN=0.5\n"
                + "ANIM_DUR=0.5\n"
                + "HOME_PKG=com.dangbei.tvlauncher\n"
                + "LAUNCHER_RAW=arm: [status=speed] [reason=cmdline]\n"
                + "ART_COUNTS=9/9\n"
                + "TIS_BEGIN\n"
                + "1000000 800\n"
                + "2016000 200\n"
                + "TIS_END\n";
        PerfOptimizer.PerfSnapshot snap = PerfOptimizer.parseSnapshot(sample);
        check(snap.tempCelsius == 75, "temp should be 75");
        check(snap.cpuLadderTuned, "cpuLadderTuned should be true");
        check(snap.schedTuned && snap.cpusetIsolated && snap.schedMigrationNs == 150000L, "sched/cpuset should be tuned");
        check(snap.vdecFastOutput && snap.fracRateEnabled, "vdec fast output & frac rate should be true");
        check(snap.hdmi10BitSupported && snap.isHdmi10BitActive(), "HDMI 10bit flags should be true");
        check(snap.gpuTuned && snap.netStreamingTuned, "GPU & 8MB TCP streaming flags should be true");
        check(!snap.telnetOpen && !snap.probeRunning, "security flags should be clean");
        check(snap.animFast && snap.launcherCompiled, "runtime flags should be optimized");
        check(snap.speedAppsCount == 9 && snap.totalUserAppsCount == 9 && snap.isAllArtSpeed(), "ART counts mismatch");
        check(PerfOptimizer.isSafePackageName("com.fongmi.android.tv"), "valid pkg rejected");
        check(!PerfOptimizer.isSafePackageName("bad;rm -rf /"), "malicious pkg must be rejected");
        check(Math.abs(snap.topFreqPercent - 20.0) < 0.01, "topFreqPercent should be 20%");
        String fullScript = PerfOptimizer.buildRecommendedTuneScript();
        check(fullScript.contains("target_loads") && fullScript.contains("above_hispeed_delay"), "CPU thermal tuning missing");
        check(fullScript.contains("hispeed_freq") && fullScript.contains("schedtune.prefer_idle"), "CPU interactive/SchedTune boost missing");
        check(fullScript.contains("min_pp") && fullScript.contains("444,8bit"), "GPU dynamic PP & 8-bit HDMI missing");
        check(fullScript.contains("sdiohal_irq") && fullScript.contains("Mali_GP"), "4-core hardware IRQ split missing");
        check(fullScript.contains("deadline") && fullScript.contains("page-cluster"), "eMMC deadline & ZRAM VM tune missing");
        check(!fullScript.contains("tcp_fastopen") && !fullScript.contains("tcp_tw_reuse")
                && !fullScript.contains("tcp_mtu_probing") && !fullScript.contains("rps_sock_flow_entries")
                && !fullScript.contains("rmem_default"), "aggressive TCP/RFS flags must stay disabled");
        check(fullScript.contains("'0-3' > /dev/cpuset/top-app/cpus"), "foreground cpuset must stay unrestricted");
        System.out.println("[PASS] testPerfOptimizerParser");
    }

    private static void testWallpaperPoolParser() {
        String sample = "{\"images\":["
                + "{\"startdate\":\"20261229\",\"url\":\"\\/th?id=OHR.One_ZH-CN.jpg\",\"title\":\"阿尔卑斯晨光\"},"
                + "{\"startdate\":\"20261228\",\"url\":\"https://cn.bing.com/th?id=OHR.Two_ZH-CN.jpg\",\"title\":\"冰岛极光\"},"
                + "{\"startdate\":\"20261227\",\"url\":\"/th?id=OHR.Three_ZH-CN.jpg\",\"title\":\"京都秋枫\"}"
                + "]}";
        List<WallpaperStore.BingEntry> entries = WallpaperStore.parseBingEntries(sample);
        check(entries.size() == 3, "should parse 3 bing entries, got " + entries.size());
        check("https://cn.bing.com/th?id=OHR.One_ZH-CN.jpg".equals(entries.get(0).url), "entry 0 url mismatch: " + entries.get(0).url);
        check("阿尔卑斯晨光".equals(entries.get(0).title), "entry 0 title mismatch");
        check("https://cn.bing.com/th?id=OHR.Two_ZH-CN.jpg".equals(entries.get(1).url), "entry 1 url mismatch");
        check("京都秋枫".equals(entries.get(2).title), "entry 2 title mismatch");
        check(WallpaperStore.parseBingEntries("").isEmpty(), "empty json should yield empty list");
        System.out.println("[PASS] testWallpaperPoolParser");
    }
}
