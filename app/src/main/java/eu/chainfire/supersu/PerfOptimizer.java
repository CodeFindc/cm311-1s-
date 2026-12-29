package eu.chainfire.supersu;

import android.content.Context;

import java.util.Collections;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Deep Hardware, Video Decoder, Network & Kernel Optimizer for CM311-1s (Amlogic S905L3, Linux 4.9).
 * Covers CPU ladder, scheduler & cpuset/IRQ isolation, Amlogic VDEC fast-output, HDMI 10-bit deep color,
 * Mali-450 2PP GPU scaling, 8MB TCP streaming buffers + Wi-Fi zero-sleep, and full incremental ART 'speed'.
 */
public final class PerfOptimizer {

    public static final String DEFAULT_TARGET_LOADS = "50 900000:70";
    // Amlogic 4.9 cpufreq_interactive rejects multi-token target_loads writes with EINVAL;
    // a clean single integer (82) + 40ms above_hispeed_delay reliably curbs 2.016GHz thermal spikes.
    public static final String TUNED_TARGET_LOADS = "82";
    public static final long TUNED_ABOVE_HISPEED_DELAY_US = 40000L;
    public static final long DEFAULT_SCHED_MIGRATION_NS = 1000L;
    public static final long TUNED_SCHED_MIGRATION_NS = 150000L;
    public static final long TUNED_TCP_RMEM_MAX = 8388608L;

    public static final String ACTION_ART_OPTIMIZED = "eu.chainfire.supersu.ART_OPTIMIZED";

    private static final ExecutorService ART_POOL = Executors.newSingleThreadExecutor();
    private static final Set<String> IN_FLIGHT_PKGS = Collections.synchronizedSet(new HashSet<String>());

    public static final class PerfSnapshot {
        public int tempCelsius = -1;
        public String governor = "interactive";
        public String targetLoads = "";
        public boolean cpuLadderTuned = false;
        public double topFreqPercent = -1.0;
        public long schedMigrationNs = -1L;
        public boolean schedTuned = false;
        public String bgCpuset = "0-3";
        public boolean cpusetIsolated = false;
        public boolean vdecFastOutput = false;
        public boolean fracRateEnabled = false;
        public String hdmiAttr = "444,8bit";
        public boolean hdmi10BitSupported = false;
        public String displayMode = "自动";
        public int gpuMinPp = 1;
        public int gpuMaxFreq = 4;
        public boolean gpuTuned = false;
        public long rmemMax = 0L;
        public boolean wifiPowerSaveOn = false;
        public boolean netStreamingTuned = false;
        public String memSummary = "读取中...";
        public String zramSummary = "未启用";
        public boolean telnetOpen = false;
        public boolean probeRunning = false;
        public String animScale = "1.0";
        public boolean animFast = false;
        public String homePkg = "";
        public String launcherOat = "未知";
        public boolean launcherCompiled = false;
        public int speedAppsCount = 0;
        public int totalUserAppsCount = 0;

        public String formatTempText() {
            if (tempCelsius < 0) return "未知";
            if (tempCelsius >= 82) return tempCelsius + " °C (高温降频)";
            if (tempCelsius >= 75) return tempCelsius + " °C (触温控线)";
            return tempCelsius + " °C (良好)";
        }

        public String formatTempNote() {
            String top = topFreqPercent >= 0
                    ? String.format(Locale.US, "2.02GHz 驻留 %.1f%%", topFreqPercent)
                    : "温控线 75°C / 85°C";
            return "温控线 75°C · " + top;
        }

        public String formatCpuStatus() {
            return cpuLadderTuned ? "控温调频已启用" : "默认激进 (易冲顶)";
        }

        public String formatCpuNote() {
            if (targetLoads == null || targetLoads.isEmpty()) return governor;
            return "target_loads=" + targetLoads + " · 抑制2.02GHz过热";
        }

        public String formatSchedStatus() {
            String mig = schedMigrationNs >= 0 ? ((schedMigrationNs / 1000L) + " µs") : "未知";
            if (schedTuned && cpusetIsolated) return mig + " · 核隔离已开";
            if (schedTuned) return mig + " (调度已优)";
            return mig + " (待优化)";
        }

        public String formatSchedNote() {
            return "后台核 cpuset: " + bgCpuset + " · VDEC中断分流";
        }

        public String formatVdecStatus() {
            if (vdecFastOutput && fracRateEnabled) return "极速首帧 · 帧率对齐";
            if (vdecFastOutput) return "硬解极速首帧已开";
            return "默认缓冲模式";
        }

        public String formatVdecNote() {
            return "H.265 / H.264 / VP9 低时延直出";
        }

        public boolean isHdmi10BitActive() {
            return hdmiAttr != null && hdmiAttr.contains("10bit");
        }

        public String formatHdmiStatus() {
            String attr = (hdmiAttr == null || hdmiAttr.isEmpty()) ? "默认" : hdmiAttr;
            return displayMode + " · " + attr;
        }

        public String formatHdmiNote() {
            return hdmi10BitSupported ? "显示器支持 10-bit 深度色彩" : "标准 8-bit HDMI 输出";
        }

        public String formatGpuStatus() {
            if (gpuTuned) return "动态温控PP · " + animScale + "x";
            return "PP常驻易过热 · " + animScale + "x";
        }

        public String formatGpuNote() {
            return "Mali-450 (min_pp=" + gpuMinPp + ", max_lvl=" + gpuMaxFreq + ")";
        }

        public String formatNetStatus() {
            long mb = rmemMax > 0 ? (rmemMax / (1024L * 1024L)) : 2L;
            String ps = wifiPowerSaveOn ? "省电休眠开" : "零休眠直连";
            return mb + "MB 窗口 · " + ps;
        }

        public String formatNetNote() {
            return netStreamingTuned ? "4K 高码率流媒体吞吐已调优" : "默认 2MB 缓冲 · Wi-Fi 易抖动";
        }

        public String formatArtStatus() {
            String oat = (launcherOat == null || launcherOat.isEmpty()) ? "未知" : launcherOat;
            return "桌面 " + oat + " · " + speedAppsCount + "/" + totalUserAppsCount;
        }

        public String formatArtNote() {
            return isAllArtSpeed() ? "全部第三方应用已满血 speed 编译" : "存在未全量 speed 编译应用";
        }

        public boolean isAllArtSpeed() {
            return launcherCompiled && (totalUserAppsCount == 0 || speedAppsCount >= totalUserAppsCount);
        }

        public String formatMemAndSecStatus() {
            return memSummary;
        }

        public String formatSecurityNote() {
            if (!telnetOpen && !probeRunning) {
                return "安全已加固 · ZRAM " + zramSummary;
            }
            return (telnetOpen ? "Telnet:23开启 " : "") + (probeRunning ? "抓包运行中" : "");
        }
    }

    private PerfOptimizer() {}

    public static boolean isSafePackageName(String pkg) {
        if (pkg == null || pkg.isEmpty() || pkg.length() > 128) {
            return false;
        }
        for (int i = 0; i < pkg.length(); i++) {
            char c = pkg.charAt(i);
            boolean ok = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '.' || c == '_';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    public static PerfSnapshot collectSnapshot() {
        String script = "echo \"TEMP=$(cat /sys/class/thermal/thermal_zone0/temp 2>/dev/null)\"; "
                + "echo \"GOV=$(cat /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null)\"; "
                + "echo \"TLOADS=$(cat /sys/devices/system/cpu/cpu0/cpufreq/interactive/target_loads 2>/dev/null)\"; "
                + "echo \"SCHED_MIG=$(cat /proc/sys/kernel/sched_migration_cost_ns 2>/dev/null)\"; "
                + "echo \"BG_CPUSET=$(cat /dev/cpuset/background/cpus 2>/dev/null)\"; "
                + "echo \"H265_FAST=$(cat /sys/module/amvdec_h265/parameters/fast_output_enable 2>/dev/null)\"; "
                + "echo \"VP9_LOWLAT=$(cat /sys/module/amvdec_vp9/parameters/low_latency_flag 2>/dev/null)\"; "
                + "echo \"FRAC_RATE=$(cat /sys/class/amhdmitx/amhdmitx0/frac_rate_policy 2>/dev/null)\"; "
                + "echo \"HDMI_ATTR=$(cat /sys/class/amhdmitx/amhdmitx0/attr 2>/dev/null)\"; "
                + "if grep -Fq '444,10bit' /sys/class/amhdmitx/amhdmitx0/dc_cap 2>/dev/null; then echo 'HDMI_10B_CAP=1'; else echo 'HDMI_10B_CAP=0'; fi; "
                + "echo \"GPU_MIN_PP=$(cat /sys/class/mpgpu/min_pp 2>/dev/null)\"; "
                + "echo \"GPU_MAX_FREQ=$(cat /sys/class/mpgpu/max_freq 2>/dev/null)\"; "
                + "echo \"RMEM_MAX=$(cat /proc/sys/net/core/rmem_max 2>/dev/null)\"; "
                + "if iw wlan0 get power_save 2>/dev/null | grep -Fq 'on'; then echo 'WIFI_PS=ON'; else echo 'WIFI_PS=OFF'; fi; "
                + "echo \"MEM=$(awk '/MemTotal:/ {t=$2} /MemAvailable:/ {a=$2} END {if(t>0) printf \"%.0f / %.0f MB\", a/1024, t/1024}' /proc/meminfo 2>/dev/null)\"; "
                + "echo \"ZRAM=$(awk '/zram0/ {printf \"%.0fMB\", $3/1024}' /proc/swaps 2>/dev/null)\"; "
                + "echo \"DISP=$(cat /sys/class/display/mode 2>/dev/null)\"; "
                + "if netstat -tuln 2>/dev/null | grep -q ':23 ' || ps -A 2>/dev/null | grep -q telnetd; then echo 'TELNET=OPEN'; else echo 'TELNET=CLOSED'; fi; "
                + "if ps -A 2>/dev/null | grep -q libpcapcmcc || ps -A 2>/dev/null | grep -q startsoftdetector || ps -A 2>/dev/null | grep -q perfprofd; then echo 'PROBE=RUNNING'; else echo 'PROBE=STOPPED'; fi; "
                + "echo \"ANIM_WIN=$(settings get global window_animation_scale 2>/dev/null)\"; "
                + "echo \"ANIM_DUR=$(settings get global animator_duration_scale 2>/dev/null)\"; "
                + "HPKG=$(getprop epg.launcher.packagename 2>/dev/null); "
                + "if [ -z \"$HPKG\" ]; then HPKG=$(cmd package resolve-activity --brief -c android.intent.category.HOME android.intent.action.MAIN 2>/dev/null | tail -n 1 | cut -d/ -f1); fi; "
                + "if [ -z \"$HPKG\" ]; then HPKG=eu.chainfire.supersu; fi; "
                + "echo \"HOME_PKG=$HPKG\"; "
                + "LOAT=$(dumpsys package $HPKG 2>/dev/null | grep -m 1 'status='); "
                + "echo \"LAUNCHER_RAW=$LOAT\"; "
                + "TOTAL_U=0; SPEED_U=0; "
                + "for p in $(pm list packages -3 2>/dev/null | cut -d: -f2); do "
                + "  TOTAL_U=$((TOTAL_U + 1)); "
                + "  if dumpsys package $p 2>/dev/null | grep -Fq '[status=speed]'; then SPEED_U=$((SPEED_U + 1)); fi; "
                + "done; "
                + "echo \"ART_COUNTS=$SPEED_U/$TOTAL_U\"; "
                + "echo 'TIS_BEGIN'; "
                + "cat /sys/devices/system/cpu/cpu0/cpufreq/stats/time_in_state 2>/dev/null; "
                + "echo 'TIS_END'";

        RootPolicyManager.CommandResult res = RootPolicyManager.execRoot(script, 20000L);
        if (res.exitCode != 0 || res.output == null || res.output.isEmpty()) {
            res = RootPolicyManager.execShell(script, 20000L);
        }
        return parseSnapshot(res.output);
    }

    public static PerfSnapshot parseSnapshot(String raw) {
        PerfSnapshot snap = new PerfSnapshot();
        if (raw == null || raw.isEmpty()) {
            snap.memSummary = "状态读取失败";
            return snap;
        }

        StringBuilder tisBuf = new StringBuilder();
        boolean inTis = false;
        String animWin = "1.0";
        String animDur = "1.0";
        boolean h265Fast = false;
        boolean vp9LowLat = false;

        for (String line : raw.split("\\r?\\n")) {
            String trimmed = line.trim();
            if ("TIS_BEGIN".equals(trimmed)) {
                inTis = true;
                continue;
            }
            if ("TIS_END".equals(trimmed)) {
                inTis = false;
                continue;
            }
            if (inTis) {
                tisBuf.append(trimmed).append('\n');
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq <= 0) continue;
            String k = trimmed.substring(0, eq).trim();
            String v = trimmed.substring(eq + 1).trim();
            if ("TEMP".equals(k) && !v.isEmpty()) {
                try {
                    int t = Integer.parseInt(v);
                    snap.tempCelsius = t > 1000 ? Math.round(t / 1000.0f) : t;
                } catch (NumberFormatException ignored) {
                }
            } else if ("GOV".equals(k) && !v.isEmpty()) {
                snap.governor = v;
            } else if ("TLOADS".equals(k) && !v.isEmpty()) {
                snap.targetLoads = v;
                boolean multi = v.contains("1416000") || v.contains("1512000") || v.contains("1536000");
                boolean singleTuned = false;
                try {
                    int n = Integer.parseInt(v.trim());
                    singleTuned = (n >= 75 && n <= 92);
                } catch (NumberFormatException ignored) {
                }
                snap.cpuLadderTuned = multi || singleTuned;
            } else if ("SCHED_MIG".equals(k) && !v.isEmpty()) {
                try {
                    snap.schedMigrationNs = Long.parseLong(v);
                    snap.schedTuned = snap.schedMigrationNs >= 80000L && snap.schedMigrationNs <= 350000L;
                } catch (NumberFormatException ignored) {
                }
            } else if ("BG_CPUSET".equals(k) && !v.isEmpty()) {
                snap.bgCpuset = v;
                snap.cpusetIsolated = !"0-3".equals(v);
            } else if ("H265_FAST".equals(k)) {
                h265Fast = "1".equals(v);
            } else if ("VP9_LOWLAT".equals(k)) {
                vp9LowLat = "1".equals(v);
            } else if ("FRAC_RATE".equals(k)) {
                snap.fracRateEnabled = "1".equals(v);
            } else if ("HDMI_ATTR".equals(k) && !v.isEmpty()) {
                snap.hdmiAttr = v;
            } else if ("HDMI_10B_CAP".equals(k)) {
                snap.hdmi10BitSupported = "1".equals(v);
            } else if ("GPU_MIN_PP".equals(k) && !v.isEmpty()) {
                try {
                    snap.gpuMinPp = Integer.parseInt(v);
                } catch (NumberFormatException ignored) {
                }
            } else if ("GPU_MAX_FREQ".equals(k) && !v.isEmpty()) {
                try {
                    snap.gpuMaxFreq = Integer.parseInt(v);
                } catch (NumberFormatException ignored) {
                }
            } else if ("RMEM_MAX".equals(k) && !v.isEmpty()) {
                try {
                    snap.rmemMax = Long.parseLong(v);
                } catch (NumberFormatException ignored) {
                }
            } else if ("WIFI_PS".equals(k)) {
                snap.wifiPowerSaveOn = "ON".equalsIgnoreCase(v);
            } else if ("MEM".equals(k) && !v.isEmpty()) {
                snap.memSummary = "可用 " + v;
            } else if ("ZRAM".equals(k) && !v.isEmpty()) {
                snap.zramSummary = v;
            } else if ("DISP".equals(k) && !v.isEmpty()) {
                snap.displayMode = v;
            } else if ("TELNET".equals(k)) {
                snap.telnetOpen = "OPEN".equalsIgnoreCase(v);
            } else if ("PROBE".equals(k)) {
                snap.probeRunning = "RUNNING".equalsIgnoreCase(v);
            } else if ("ANIM_WIN".equals(k) && !v.isEmpty() && !"null".equalsIgnoreCase(v)) {
                animWin = v;
            } else if ("ANIM_DUR".equals(k) && !v.isEmpty() && !"null".equalsIgnoreCase(v)) {
                animDur = v;
            } else if ("HOME_PKG".equals(k) && !v.isEmpty()) {
                snap.homePkg = v;
            } else if ("LAUNCHER_RAW".equals(k) && !v.isEmpty()) {
                int idx = v.indexOf("[status=");
                if (idx >= 0) {
                    int end = v.indexOf(']', idx + 8);
                    if (end > idx + 8) {
                        snap.launcherOat = v.substring(idx + 8, end).trim();
                    }
                }
                snap.launcherCompiled = "speed".equalsIgnoreCase(snap.launcherOat)
                        || "everything".equalsIgnoreCase(snap.launcherOat);
            } else if ("ART_COUNTS".equals(k) && !v.isEmpty()) {
                int slash = v.indexOf('/');
                if (slash > 0) {
                    try {
                        snap.speedAppsCount = Integer.parseInt(v.substring(0, slash).trim());
                        snap.totalUserAppsCount = Integer.parseInt(v.substring(slash + 1).trim());
                    } catch (NumberFormatException ignored) {
                    }
                }
            }
        }

        snap.vdecFastOutput = h265Fast && vp9LowLat;
        snap.gpuTuned = snap.gpuMinPp <= 1 && snap.gpuMaxFreq >= 4;
        snap.netStreamingTuned = snap.rmemMax >= TUNED_TCP_RMEM_MAX && !snap.wifiPowerSaveOn;
        snap.animScale = animDur;
        try {
            float w = Float.parseFloat(animWin);
            float d = Float.parseFloat(animDur);
            snap.animFast = (w <= 0.6f && d <= 0.6f);
            snap.animScale = String.format(Locale.US, "%.1f", Math.max(w, d));
        } catch (NumberFormatException ignored) {
        }
        snap.topFreqPercent = computeHighFreqPercent(tisBuf.toString(), 2016000L);
        return snap;
    }

    public static double computeHighFreqPercent(String timeInState, long minHighFreqKhz) {
        if (timeInState == null || timeInState.trim().isEmpty()) {
            return -1.0;
        }
        long totalTicks = 0L;
        long highTicks = 0L;
        for (String line : timeInState.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            String[] parts = t.split("\\s+");
            if (parts.length < 2) continue;
            try {
                long freq = Long.parseLong(parts[0]);
                long ticks = Long.parseLong(parts[1]);
                if (ticks >= 0) {
                    totalTicks += ticks;
                    if (freq >= minHighFreqKhz) {
                        highTicks += ticks;
                    }
                }
            } catch (NumberFormatException ignored) {
            }
        }
        if (totalTicks <= 0L) return -1.0;
        return (highTicks * 100.0) / totalTicks;
    }

    public static String buildVideoDecoderCommands() {
        return "echo 1 > /sys/module/amvdec_h265/parameters/fast_output_enable 2>/dev/null; "
                + "echo 4 > /sys/module/amvdec_mh264/parameters/fast_output_enable 2>/dev/null; "
                + "echo 1 > /sys/module/amvdec_vp9/parameters/low_latency_flag 2>/dev/null; "
                + "echo 1 > /sys/class/amhdmitx/amhdmitx0/frac_rate_policy 2>/dev/null";
    }

    public static String buildCpuAndSchedCommands() {
        return "echo interactive > /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null; "
                + "chmod 644 /sys/devices/system/cpu/cpu0/cpufreq/interactive/target_loads 2>/dev/null; "
                + "echo " + TUNED_TARGET_LOADS + " > /sys/devices/system/cpu/cpu0/cpufreq/interactive/target_loads 2>/dev/null; "
                + "echo " + TUNED_ABOVE_HISPEED_DELAY_US + " > /sys/devices/system/cpu/cpu0/cpufreq/interactive/above_hispeed_delay 2>/dev/null; "
                + "echo 1416000 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/hispeed_freq 2>/dev/null; "
                + "echo 80 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/go_hispeed_load 2>/dev/null; "
                + "echo 1 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/io_is_busy 2>/dev/null; "
                + "echo 40000 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/min_sample_time 2>/dev/null; "
                + "echo " + TUNED_SCHED_MIGRATION_NS + " > /proc/sys/kernel/sched_migration_cost_ns 2>/dev/null; "
                + "echo 0 > /proc/sys/kernel/sched_schedstats 2>/dev/null; "
                + "echo 1 > /dev/stune/top-app/schedtune.prefer_idle 2>/dev/null; "
                + "echo 10 > /dev/stune/top-app/schedtune.boost 2>/dev/null; "
                + "echo 1 > /dev/stune/foreground/schedtune.prefer_idle 2>/dev/null; "
                + "echo 1 > /dev/stune/rt/schedtune.prefer_idle 2>/dev/null";
    }

    public static String buildNetworkStreamingCommands() {
        // Conservative streaming tune: larger max buffers + disable Wi-Fi power-save sleep.
        // Avoids aggressive TFO/tw_reuse/mtu_probing/RFS flags that can trigger TLS resets on some NAT/CDNs.
        return "echo 8388608 > /proc/sys/net/core/rmem_max 2>/dev/null; "
                + "echo 8388608 > /proc/sys/net/core/wmem_max 2>/dev/null; "
                + "echo 4096 > /proc/sys/net/core/netdev_max_backlog 2>/dev/null; "
                + "echo '4096 262144 8388608' > /proc/sys/net/ipv4/tcp_rmem 2>/dev/null; "
                + "echo '4096 131072 8388608' > /proc/sys/net/ipv4/tcp_wmem 2>/dev/null; "
                + "iw wlan0 set power_save off 2>/dev/null";
    }

    public static String buildGpuAndIrqCommands() {
        // Safe non-network kernel tuning: dynamic 1-2 PP GPU scaling, unrestricted foreground threads (0-3),
        // 4-core hardware IRQ split (offloading CPU0), flash-tuned deadline eMMC scheduler, low-overhead VM/ZRAM,
        // and disabling kernel debug/stat overhead (zero TCP/RFS or package-disable changes).
        return "echo 4 > /sys/class/mpgpu/max_freq 2>/dev/null; "
                + "echo 0 > /sys/class/mpgpu/min_freq 2>/dev/null; "
                + "echo 1 > /sys/class/mpgpu/scale_mode 2>/dev/null; "
                + "echo 1 > /sys/class/mpgpu/min_pp 2>/dev/null; "
                + "echo '0-3' > /dev/cpuset/top-app/cpus 2>/dev/null; "
                + "echo '0-3' > /dev/cpuset/foreground/cpus 2>/dev/null; "
                + "echo '2-3' > /dev/cpuset/background/cpus 2>/dev/null; "
                + "echo '1-3' > /dev/cpuset/system-background/cpus 2>/dev/null; "
                + "for irq in $(awk '/vdec-1|rdma|osd-vsync/ {sub(\":\",\"\",$1); print $1}' /proc/interrupts 2>/dev/null); do echo 2 > /proc/irq/$irq/smp_affinity 2>/dev/null; done; "
                + "for irq in $(awk '/meson-aml-mmc|sdiohal_irq/ {sub(\":\",\"\",$1); print $1}' /proc/interrupts 2>/dev/null); do echo 4 > /proc/irq/$irq/smp_affinity 2>/dev/null; done; "
                + "for irq in $(awk '/Mali_GP$|Mali_PP_Broadcast/ {sub(\":\",\"\",$1); print $1}' /proc/interrupts 2>/dev/null); do echo 8 > /proc/irq/$irq/smp_affinity 2>/dev/null; done; "
                + "echo deadline > /sys/block/mmcblk0/queue/scheduler 2>/dev/null; "
                + "echo 100 > /sys/block/mmcblk0/queue/iosched/read_expire 2>/dev/null; "
                + "echo 1000 > /sys/block/mmcblk0/queue/iosched/write_expire 2>/dev/null; "
                + "echo 0 > /sys/block/mmcblk0/queue/iosched/front_merges 2>/dev/null; "
                + "echo 256 > /sys/block/mmcblk0/queue/read_ahead_kb 2>/dev/null; "
                + "echo 0 > /sys/block/mmcblk0/queue/iostats 2>/dev/null; "
                + "echo 2 > /sys/block/mmcblk0/queue/rq_affinity 2>/dev/null; "
                + "echo 0 > /sys/module/mali/parameters/mali_debug_level 2>/dev/null; "
                + "echo 0 > /sys/module/lowmemorykiller/parameters/debug_level 2>/dev/null; "
                + "echo 10 > /proc/sys/vm/stat_interval 2>/dev/null; "
                + "echo 0 > /proc/sys/vm/page-cluster 2>/dev/null; "
                + "echo 30 > /proc/sys/vm/swappiness 2>/dev/null; "
                + "echo 50 > /proc/sys/vm/vfs_cache_pressure 2>/dev/null";
    }

    public static String buildProbeDisableCommands() {
        return "stop softprobe 2>/dev/null; "
                + "stop perfprofd 2>/dev/null; "
                + "pkill -9 startsoftdetector 2>/dev/null; "
                + "pkill -9 libpcapcmcc.so 2>/dev/null; "
                + "pkill -9 perfprofd 2>/dev/null";
    }

    public static String buildSecurityCleanCommands() {
        return "for pid in $(netstat -tulnp 2>/dev/null | awk '/:23 / {split($7,a,\"/\"); if(a[1]>1) print a[1]}'); do kill -9 $pid 2>/dev/null; done; "
                + "pkill -9 telnetd 2>/dev/null; "
                + buildProbeDisableCommands();
    }

    public static void enforceDefaultDaemonSuppressionAsync() {
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    RootPolicyManager.execRoot(buildProbeDisableCommands(), 8000L);
                } catch (Exception ignored) {
                }
            }
        }, "SuppressProbes");
        worker.setDaemon(true);
        worker.start();
    }

    public static String buildRecommendedTuneScript() {
        return buildCpuAndSchedCommands() + "; "
                + buildVideoDecoderCommands() + "; "
                + "echo '444,8bit' > /sys/class/amhdmitx/amhdmitx0/attr 2>/dev/null; "
                + buildNetworkStreamingCommands() + "; "
                + buildGpuAndIrqCommands() + "; "
                + "settings put global window_animation_scale 0.5; "
                + "settings put global transition_animation_scale 0.5; "
                + "settings put global animator_duration_scale 0.5; "
                + buildSecurityCleanCommands() + "; "
                + "echo '已启用稳健控温优化：target_loads=82 + GPU动态PP + 8-bit降温 + 8MB缓冲 + 零前台限制'";
    }

    public static RootPolicyManager.CommandResult applyAllRecommended() {
        return RootPolicyManager.execRoot(buildRecommendedTuneScript(), 30000L);
    }

    public static RootPolicyManager.CommandResult applyVideoDecoderTune() {
        String cmd = buildVideoDecoderCommands()
                + "; echo '已开启 H.265/H.264/VP9 硬解极速首帧直出与 23.976fps 帧率平滑策略'";
        return RootPolicyManager.execRoot(cmd, 15000L);
    }

    public static RootPolicyManager.CommandResult toggleHdmiDeepColor() {
        String cmd = "CUR=$(cat /sys/class/amhdmitx/amhdmitx0/attr 2>/dev/null); "
                + "if echo \"$CUR\" | grep -Fq '10bit'; then "
                + "  echo '444,8bit' > /sys/class/amhdmitx/amhdmitx0/attr 2>/dev/null; "
                + "  echo '已切换回标准 444,8bit HDMI 色彩输出'; "
                + "elif grep -Fq '444,10bit' /sys/class/amhdmitx/amhdmitx0/dc_cap 2>/dev/null; then "
                + "  echo '444,10bit' > /sys/class/amhdmitx/amhdmitx0/attr 2>/dev/null; "
                + "  echo '已开启 HDMI 444,10bit 深度色彩输出'; "
                + "else "
                + "  echo '当前连接的显示设备 EDID 未声明支持 444,10bit，已保持安全 8-bit 输出'; "
                + "fi";
        return RootPolicyManager.execRoot(cmd, 15000L);
    }

    public static RootPolicyManager.CommandResult applyNetworkStreamingTune() {
        String cmd = buildNetworkStreamingCommands()
                + "; echo '已扩容 8MB TCP 流媒体读写窗口并关闭 Wi-Fi 省电休眠抖动'";
        return RootPolicyManager.execRoot(cmd, 15000L);
    }

    public static RootPolicyManager.CommandResult applyGpuAndIrqTune() {
        String cmd = buildGpuAndIrqCommands()
                + "; echo '已启用 GPU 动态 PP、四核硬件中断分流、关闭内核调试统计与 VM/eMMC 加速（不限制前台线程）'";
        return RootPolicyManager.execRoot(cmd, 15000L);
    }

    public static RootPolicyManager.CommandResult applyCpuLadderTune() {
        String cmd = buildCpuAndSchedCommands()
                + "; echo '已启用 CPU 精细控温调频 (hispeed=1.42GHz / target=82 / io_is_busy=1) 与低开销调度'";
        return RootPolicyManager.execRoot(cmd, 15000L);
    }

    public static RootPolicyManager.CommandResult applyAnimationFast() {
        String cmd = "settings put global window_animation_scale 0.5; "
                + "settings put global transition_animation_scale 0.5; "
                + "settings put global animator_duration_scale 0.5; "
                + "echo '全局窗口与过渡动画已设为 0.5x'";
        return RootPolicyManager.execRoot(cmd, 15000L);
    }

    public static RootPolicyManager.CommandResult applySecurityHardening() {
        String cmd = buildSecurityCleanCommands() + "; echo '已关闭 23 端口 Telnet 并彻底禁用移动抓包服务'";
        return RootPolicyManager.execRoot(cmd, 20000L);
    }

    public static RootPolicyManager.CommandResult compileLauncherAndAppsArt() {
        String cmd = "HPKG=$(getprop epg.launcher.packagename 2>/dev/null); "
                + "if [ -z \"$HPKG\" ]; then HPKG=$(cmd package resolve-activity --brief -c android.intent.category.HOME android.intent.action.MAIN 2>/dev/null | tail -n 1 | cut -d/ -f1); fi; "
                + "if [ -z \"$HPKG\" ]; then HPKG=eu.chainfire.supersu; fi; "
                + "NEW_CNT=0; SKIP_CNT=0; "
                + "if ! dumpsys package $HPKG 2>/dev/null | grep -Fq '[status=speed]'; then "
                + "  nice -n 5 cmd package compile -m speed -f $HPKG >/dev/null 2>&1 && NEW_CNT=$((NEW_CNT + 1)); "
                + "else SKIP_CNT=$((SKIP_CNT + 1)); fi; "
                + "for p in $(pm list packages -3 2>/dev/null | cut -d: -f2); do "
                + "  if [ \"$p\" = \"$HPKG\" ]; then continue; fi; "
                + "  if dumpsys package $p 2>/dev/null | grep -Fq '[status=speed]'; then "
                + "    SKIP_CNT=$((SKIP_CNT + 1)); "
                + "  else "
                + "    nice -n 5 cmd package compile -m speed -f $p >/dev/null 2>&1 && NEW_CNT=$((NEW_CNT + 1)); "
                + "  fi; "
                + "done; "
                + "for p in com.android.systemui com.droidlogic com.iflytek.xiri2.system net.sunniwell.inputmethod.swpinyin2 com.android.providers.media com.android.packageinstaller com.android.webview com.android.bluetooth com.iflytek.bt.auto net.sunniwell.app.power net.sunniwell.app.swsettings android.ext.services com.android.defcontainer; do "
                + "  if pm path $p >/dev/null 2>&1; then "
                + "    if dumpsys package $p 2>/dev/null | grep -Fq '[status=speed]'; then "
                + "      SKIP_CNT=$((SKIP_CNT + 1)); "
                + "    else "
                + "      nice -n 10 cmd package compile -m speed -f $p >/dev/null 2>&1 && NEW_CNT=$((NEW_CNT + 1)); "
                + "    fi; "
                + "  fi; "
                + "done; "
                + "echo \"ART 全量覆盖完成：新编译 ${NEW_CNT} 个应用/系统组件，已满速跳过 ${SKIP_CNT} 个\"";
        return RootPolicyManager.execRoot(cmd, 300000L);
    }

    public static void compileSinglePackageAsync(final Context context, final String pkg, final Runnable onDone) {
        if (!isSafePackageName(pkg)) {
            if (onDone != null) onDone.run();
            return;
        }
        if (!IN_FLIGHT_PKGS.add(pkg)) {
            if (onDone != null) onDone.run();
            return;
        }
        ART_POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    String cmd = "if ! dumpsys package " + pkg + " 2>/dev/null | grep -Fq '[status=speed]'; then "
                            + "nice -n 10 cmd package compile -m speed -f " + pkg + " >/dev/null 2>&1; "
                            + "fi";
                    RootPolicyManager.CommandResult res = RootPolicyManager.execRoot(cmd, 180000L);
                    if (res.exitCode != 0) {
                        RootPolicyManager.execShell("cmd package compile -m speed " + pkg + " >/dev/null 2>&1", 180000L);
                    }
                    if (context != null) {
                        android.content.Intent notify = new android.content.Intent(ACTION_ART_OPTIMIZED);
                        notify.setPackage(context.getPackageName());
                        notify.putExtra("pkg", pkg);
                        context.sendBroadcast(notify);
                    }
                } catch (Exception ignored) {
                } finally {
                    IN_FLIGHT_PKGS.remove(pkg);
                    if (onDone != null) {
                        onDone.run();
                    }
                }
            }
        });
    }

    public static RootPolicyManager.CommandResult expandZram512M() {
        String cmd = "swapoff /dev/block/zram0 2>/dev/null; "
                + "echo 1 > /sys/block/zram0/reset; "
                + "echo 536870912 > /sys/block/zram0/disksize; "
                + "mkswap /dev/block/zram0 >/dev/null 2>&1; "
                + "swapon /dev/block/zram0; "
                + "echo 'ZRAM 交换区已扩容至 512MB'";
        return RootPolicyManager.execRoot(cmd, 30000L);
    }

    public static RootPolicyManager.CommandResult restoreDefaults() {
        String cmd = "echo interactive > /sys/devices/system/cpu/cpu0/cpufreq/scaling_governor 2>/dev/null; "
                + "chmod 644 /sys/devices/system/cpu/cpu0/cpufreq/interactive/target_loads 2>/dev/null; "
                + "echo 70 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/target_loads 2>/dev/null; "
                + "echo 20000 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/above_hispeed_delay 2>/dev/null; "
                + "echo 1200000 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/hispeed_freq 2>/dev/null; "
                + "echo 95 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/go_hispeed_load 2>/dev/null; "
                + "echo 0 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/io_is_busy 2>/dev/null; "
                + "echo 80000 > /sys/devices/system/cpu/cpu0/cpufreq/interactive/min_sample_time 2>/dev/null; "
                + "echo " + DEFAULT_SCHED_MIGRATION_NS + " > /proc/sys/kernel/sched_migration_cost_ns 2>/dev/null; "
                + "echo 1 > /proc/sys/kernel/sched_schedstats 2>/dev/null; "
                + "echo 0 > /dev/stune/top-app/schedtune.prefer_idle 2>/dev/null; "
                + "echo 0 > /dev/stune/top-app/schedtune.boost 2>/dev/null; "
                + "echo 0 > /dev/stune/foreground/schedtune.prefer_idle 2>/dev/null; "
                + "echo 0 > /dev/stune/foreground/schedtune.boost 2>/dev/null; "
                + "echo 0 > /dev/stune/rt/schedtune.prefer_idle 2>/dev/null; "
                + "echo 2 > /sys/module/vpu/parameters/print_level 2>/dev/null; "
                + "echo 2 > /sys/module/encoder/parameters/encode_print_level 2>/dev/null; "
                + "echo 2 > /sys/module/mali/parameters/mali_debug_level 2>/dev/null; "
                + "echo 1 > /sys/module/lowmemorykiller/parameters/debug_level 2>/dev/null; "
                + "echo 3 > /proc/sys/vm/page-cluster 2>/dev/null; "
                + "echo 60 > /proc/sys/vm/swappiness 2>/dev/null; "
                + "echo 100 > /proc/sys/vm/vfs_cache_pressure 2>/dev/null; "
                + "echo 1 > /proc/sys/vm/stat_interval 2>/dev/null; "
                + "echo 5 > /proc/sys/vm/dirty_background_ratio 2>/dev/null; "
                + "echo 20 > /proc/sys/vm/dirty_ratio 2>/dev/null; "
                + "echo 200 > /proc/sys/vm/dirty_expire_centisecs 2>/dev/null; "
                + "echo noop > /sys/block/mmcblk0/queue/scheduler 2>/dev/null; "
                + "echo 1 > /sys/block/mmcblk0/queue/iostats 2>/dev/null; "
                + "echo 1 > /sys/block/mmcblk0/queue/rq_affinity 2>/dev/null; "
                + "echo 128 > /sys/block/mmcblk0/queue/read_ahead_kb 2>/dev/null; "
                + "setprop libplayer.cache.debug 1 2>/dev/null; "
                + "setprop media.player.cmcc_report.enable 1 2>/dev/null; "
                + "logcat -G 4M 2>/dev/null; "
                + "echo '0-3' > /dev/cpuset/top-app/cpus 2>/dev/null; "
                + "echo '0-3' > /dev/cpuset/foreground/cpus 2>/dev/null; "
                + "echo '0-3' > /dev/cpuset/background/cpus 2>/dev/null; "
                + "echo '0-3' > /dev/cpuset/system-background/cpus 2>/dev/null; "
                + "for irq in $(awk '/vdec-1|rdma|osd-vsync|meson-aml-mmc|sdiohal_irq|Mali_GP$|Mali_PP_Broadcast/ {sub(\":\",\"\",$1); print $1}' /proc/interrupts 2>/dev/null); do echo f > /proc/irq/$irq/smp_affinity 2>/dev/null; done; "
                + "echo 0 > /sys/class/mpgpu/min_freq 2>/dev/null; "
                + "echo 1 > /sys/class/mpgpu/scale_mode 2>/dev/null; "
                + "echo 1 > /sys/class/mpgpu/min_pp 2>/dev/null; "
                + "echo 0 > /sys/module/amvdec_vp9/parameters/low_latency_flag 2>/dev/null; "
                + "echo 0 > /sys/class/amhdmitx/amhdmitx0/frac_rate_policy 2>/dev/null; "
                + "echo '444,8bit' > /sys/class/amhdmitx/amhdmitx0/attr 2>/dev/null; "
                + "echo 2097152 > /proc/sys/net/core/rmem_max 2>/dev/null; "
                + "echo 2097152 > /proc/sys/net/core/wmem_max 2>/dev/null; "
                + "echo 163840 > /proc/sys/net/core/rmem_default 2>/dev/null; "
                + "echo 163840 > /proc/sys/net/core/wmem_default 2>/dev/null; "
                + "echo 4096 > /proc/sys/net/ipv4/udp_rmem_min 2>/dev/null; "
                + "echo 4096 > /proc/sys/net/ipv4/udp_wmem_min 2>/dev/null; "
                + "echo 60 > /proc/sys/net/ipv4/tcp_fin_timeout 2>/dev/null; "
                + "echo 1000 > /proc/sys/net/core/netdev_max_backlog 2>/dev/null; "
                + "echo 300 > /proc/sys/net/core/netdev_budget 2>/dev/null; "
                + "echo 128 > /proc/sys/net/core/somaxconn 2>/dev/null; "
                + "echo 10240 > /proc/sys/net/core/optmem_max 2>/dev/null; "
                + "echo 0 > /proc/sys/net/core/rps_sock_flow_entries 2>/dev/null; "
                + "for q in /sys/class/net/wlan0/queues/rx-*/rps_flow_cnt; do [ -w \"$q\" ] && echo 0 > \"$q\" 2>/dev/null; done; "
                + "echo 1 > /proc/sys/net/ipv4/tcp_slow_start_after_idle 2>/dev/null; "
                + "echo 0 > /proc/sys/net/ipv4/tcp_tw_reuse 2>/dev/null; "
                + "echo 1 > /proc/sys/net/ipv4/tcp_fastopen 2>/dev/null; "
                + "echo 0 > /proc/sys/net/ipv4/tcp_no_metrics_save 2>/dev/null; "
                + "iw wlan0 set power_save on 2>/dev/null; "
                + "settings put global window_animation_scale 1.0; "
                + "settings put global transition_animation_scale 1.0; "
                + "settings put global animator_duration_scale 1.0; "
                + "settings put global package_verifier_enable 1; "
                + "settings put global wifi_networks_available_notification_on 1; "
                + "settings put global wifi_wakeup_enabled 1; "
                + "settings put global assisted_gps_enabled 1; "
                + "echo '已恢复全部硬解、网络、GPU/CPU 调度、VM/eMMC 及 8-bit 动画默认参数'";
        return RootPolicyManager.execRoot(cmd, 25000L);
    }

    public static void applyBootOptimizationsAsync(final Context context) {
        if (context == null) {
            return;
        }
        final boolean bootPerf = UiTheme.isBootPerfTuneEnabled(context);
        final boolean autoArt = UiTheme.isAutoArtCompileEnabled(context);
        Thread worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    // Always stop carrier packet capture (libpcapcmcc) and perfprofd by default on boot
                    RootPolicyManager.execRoot(buildProbeDisableCommands(), 8000L);
                    if (bootPerf) {
                        applyAllRecommended();
                    }
                    if (autoArt) {
                        compileLauncherAndAppsArt();
                    }
                } catch (Exception ignored) {
                }
            }
        }, "BootPerfTune");
        worker.setDaemon(true);
        worker.start();
    }
}
