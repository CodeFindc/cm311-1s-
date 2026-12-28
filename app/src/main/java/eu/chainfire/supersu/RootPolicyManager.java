package eu.chainfire.supersu;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Manages SuperSU v2.04 supersu.cfg policy, root audit logs, and CM311-1s safe security controls.
 */
public final class RootPolicyManager {

    public static final int ACCESS_DENY = 0;
    public static final int ACCESS_GRANT = 1;
    public static final int ACCESS_PROMPT = 2;

    public static final String ACTION_AUDIT_UPDATED = "eu.chainfire.supersu.AUDIT_UPDATED";
    private static final int MAX_AUDIT_LINES = 200;
    private static final long DEFAULT_CMD_TIMEOUT_MS = 30000L;
    private static final int MAX_CMD_OUTPUT_CHARS = 65536;

    public static final class PolicyConfig {
        public int defaultAccess = ACCESS_DENY;
        public boolean enableMultiUser = true;
        public boolean enableDuringBoot = true;
        public boolean notify = true;
        public boolean log = true;
        public final Map<Integer, Integer> uidAccess = new LinkedHashMap<>();
    }

    public static final class AppPolicyEntry {
        public final int uid;
        public final String packageName;
        public final String label;
        public final boolean isSystem;
        public int access; // -1 = inherit default, 0 = deny, 1 = grant

        public AppPolicyEntry(int uid, String packageName, String label, boolean isSystem, int access) {
            this.uid = uid;
            this.packageName = packageName;
            this.label = label;
            this.isSystem = isSystem;
            this.access = access;
        }
    }

    public static final class CommandResult {
        public final int exitCode;
        public final String output;

        public CommandResult(int exitCode, String output) {
            this.exitCode = exitCode;
            this.output = output;
        }
    }

    private RootPolicyManager() {}

    public static File getConfigFile(Context context) {
        return new File(context.getFilesDir(), "supersu.cfg");
    }

    public static File getAuditLogFile(Context context) {
        return new File(context.getFilesDir(), "audit_log.txt");
    }

    public static PolicyConfig parseConfig(String text) {
        PolicyConfig cfg = new PolicyConfig();
        if (text == null || text.isEmpty()) {
            return cfg;
        }
        String currentSection = "default";
        String[] lines = text.split("\\r?\\n");
        for (String raw : lines) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#") || line.startsWith(";")) {
                continue;
            }
            if (line.startsWith("[") && line.endsWith("]")) {
                currentSection = line.substring(1, line.length() - 1).trim();
                continue;
            }
            int eq = line.indexOf('=');
            if (eq <= 0) {
                continue;
            }
            String key = line.substring(0, eq).trim().toLowerCase(Locale.US);
            String val = line.substring(eq + 1).trim();
            if ("default".equalsIgnoreCase(currentSection)) {
                if ("defaultaccess".equals(key) || "access".equals(key)) {
                    cfg.defaultAccess = parseAccessValue(val, ACCESS_DENY);
                } else if ("enablemultiuser".equals(key)) {
                    cfg.enableMultiUser = "1".equals(val) || "true".equalsIgnoreCase(val);
                } else if ("enableduringboot".equals(key)) {
                    cfg.enableDuringBoot = "1".equals(val) || "true".equalsIgnoreCase(val);
                } else if ("notify".equals(key)) {
                    cfg.notify = "1".equals(val) || "true".equalsIgnoreCase(val);
                } else if ("log".equals(key)) {
                    cfg.log = "1".equals(val) || "true".equalsIgnoreCase(val);
                }
            } else {
                try {
                    int uid = Integer.parseInt(currentSection);
                    if ("access".equals(key)) {
                        cfg.uidAccess.put(uid, parseAccessValue(val, ACCESS_DENY));
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        return cfg;
    }

    private static int parseAccessValue(String val, int fallback) {
        if ("grant".equalsIgnoreCase(val) || "1".equals(val)) {
            return ACCESS_GRANT;
        }
        if ("deny".equalsIgnoreCase(val) || "0".equals(val)) {
            return ACCESS_DENY;
        }
        if ("prompt".equalsIgnoreCase(val) || "2".equals(val)) {
            return ACCESS_PROMPT;
        }
        return fallback;
    }

    public static String serializeConfig(PolicyConfig cfg) {
        StringBuilder sb = new StringBuilder();
        sb.append("[default]\n");
        sb.append("defaultaccess=").append(cfg.defaultAccess).append("\n");
        sb.append("access=").append(cfg.defaultAccess).append("\n");
        sb.append("enablemultiuser=").append(cfg.enableMultiUser ? 1 : 0).append("\n");
        sb.append("enableduringboot=").append(cfg.enableDuringBoot ? 1 : 0).append("\n");
        sb.append("notify=").append(cfg.notify ? 1 : 0).append("\n");
        sb.append("log=").append(cfg.log ? 1 : 0).append("\n");
        sb.append("logsize=1048576\n");

        List<Integer> uids = new ArrayList<>(cfg.uidAccess.keySet());
        Collections.sort(uids);
        for (int uid : uids) {
            Integer access = cfg.uidAccess.get(uid);
            if (access == null || access < 0) {
                continue;
            }
            sb.append("\n[").append(uid).append("]\n");
            sb.append("access=").append(access).append("\n");
            sb.append("notify=1\n");
            sb.append("log=1\n");
        }
        return sb.toString();
    }

    public static PolicyConfig loadPolicy(Context context) {
        File file = getConfigFile(context);
        if (!file.exists()) {
            PolicyConfig cfg = new PolicyConfig();
            // Always grant our own UID so the TV manager can run maintenance commands.
            cfg.uidAccess.put(android.os.Process.myUid(), ACCESS_GRANT);
            return cfg;
        }
        try {
            byte[] data = readAllBytes(file);
            PolicyConfig cfg = parseConfig(new String(data, StandardCharsets.UTF_8));
            cfg.uidAccess.put(android.os.Process.myUid(), ACCESS_GRANT);
            return cfg;
        } catch (IOException e) {
            PolicyConfig cfg = new PolicyConfig();
            cfg.uidAccess.put(android.os.Process.myUid(), ACCESS_GRANT);
            return cfg;
        }
    }

    public static boolean savePolicy(Context context, PolicyConfig cfg) {
        cfg.uidAccess.put(android.os.Process.myUid(), ACCESS_GRANT);
        File file = getConfigFile(context);
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        String content = serializeConfig(cfg);
        File tmp = new File(parent, "supersu.cfg.tmp");
        try (FileOutputStream fos = new FileOutputStream(tmp)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
            fos.getFD().sync();
        } catch (IOException e) {
            return false;
        }
        if (!tmp.renameTo(file)) {
            return false;
        }
        file.setReadable(true, false);
        if (parent != null) {
            parent.setExecutable(true, false);
            parent.setReadable(true, false);
        }
        return true;
    }

    public static List<AppPolicyEntry> listManagedApps(Context context, PolicyConfig cfg, boolean includeSystem) {
        PackageManager pm = context.getPackageManager();
        List<ApplicationInfo> apps = pm.getInstalledApplications(0);
        List<AppPolicyEntry> result = new ArrayList<>();
        String selfPkg = context.getPackageName();
        for (ApplicationInfo ai : apps) {
            if (selfPkg.equals(ai.packageName)) {
                continue;
            }
            boolean isSys = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            if (isSys && !includeSystem) {
                continue;
            }
            CharSequence cs = pm.getApplicationLabel(ai);
            String label = cs != null ? cs.toString() : ai.packageName;
            Integer explicit = cfg.uidAccess.get(ai.uid);
            int access = explicit != null ? explicit : -1;
            result.add(new AppPolicyEntry(ai.uid, ai.packageName, label, isSys, access));
        }
        Collections.sort(result, new Comparator<AppPolicyEntry>() {
            @Override
            public int compare(AppPolicyEntry a, AppPolicyEntry b) {
                if (a.isSystem != b.isSystem) {
                    return a.isSystem ? 1 : -1;
                }
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return result;
    }

    public static synchronized void appendAuditLog(Context context, String appName, int fromUid, int access, String cmd) {
        File file = getAuditLogFile(context);
        List<String> lines = readAuditLogs(context);
        String ts = new SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(new Date());
        String status = access == ACCESS_GRANT ? "允许" : (access == ACCESS_DENY ? "拒绝" : "询问");
        String safeApp = (appName == null || appName.isEmpty()) ? ("UID:" + fromUid) : appName;
        if (safeApp.length() > 128) {
            safeApp = safeApp.substring(0, 128);
        }
        String safeCmd = (cmd == null || cmd.isEmpty()) ? "(shell)" : cmd.replace('\r', ' ').replace('\n', ' ');
        if (safeCmd.length() > 512) {
            safeCmd = safeCmd.substring(0, 512) + "...";
        }
        lines.add(0, ts + " | [" + status + "] " + safeApp + " (uid=" + fromUid + ") -> " + safeCmd);
        while (lines.size() > MAX_AUDIT_LINES) {
            lines.remove(lines.size() - 1);
        }
        StringBuilder sb = new StringBuilder();
        for (String l : lines) {
            sb.append(l).append('\n');
        }
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    public static synchronized List<String> readAuditLogs(Context context) {
        File file = getAuditLogFile(context);
        List<String> lines = new ArrayList<>();
        if (!file.exists()) {
            return lines;
        }
        try (BufferedReader br = new BufferedReader(
                new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (!line.trim().isEmpty()) {
                    lines.add(line);
                }
            }
        } catch (IOException ignored) {
        }
        return lines;
    }

    public static synchronized void clearAuditLogs(Context context) {
        File file = getAuditLogFile(context);
        if (file.exists()) {
            file.delete();
        }
    }

    public static CommandResult execRoot(String command) {
        return execRoot(command, DEFAULT_CMD_TIMEOUT_MS);
    }

    public static CommandResult execRoot(String command, long timeoutMs) {
        return execCommand(new String[]{"/system/bin/su", "-c", command}, timeoutMs);
    }

    public static CommandResult execShell(String command) {
        return execShell(command, DEFAULT_CMD_TIMEOUT_MS);
    }

    public static CommandResult execShell(String command, long timeoutMs) {
        return execCommand(new String[]{"/system/bin/sh", "-c", command}, timeoutMs);
    }

    private static CommandResult execCommand(String[] argv, long timeoutMs) {
        Process process = null;
        Thread readerThread = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(argv);
            pb.redirectErrorStream(true);
            process = pb.start();
            try {
                process.getOutputStream().close();
            } catch (IOException ignored) {
            }
            final Process procRef = process;
            final StringBuilder out = new StringBuilder();
            readerThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try (BufferedReader br = new BufferedReader(
                            new InputStreamReader(procRef.getInputStream(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) {
                            synchronized (out) {
                                if (out.length() < MAX_CMD_OUTPUT_CHARS) {
                                    int remain = MAX_CMD_OUTPUT_CHARS - out.length();
                                    if (line.length() > remain) {
                                        out.append(line, 0, remain);
                                    } else {
                                        out.append(line).append('\n');
                                    }
                                }
                            }
                        }
                    } catch (IOException ignored) {
                    }
                }
            }, "CmdOutputReader");
            readerThread.setDaemon(true);
            readerThread.start();

            final int[] exitHolder = new int[]{-1};
            final boolean[] finished = new boolean[]{false};
            Thread waitThread = new Thread(new Runnable() {
                @Override
                public void run() {
                    try {
                        int c = procRef.waitFor();
                        synchronized (finished) {
                            exitHolder[0] = c;
                            finished[0] = true;
                            finished.notifyAll();
                        }
                    } catch (InterruptedException ignored) {
                    }
                }
            }, "CmdWaiter");
            waitThread.setDaemon(true);
            waitThread.start();

            long effectiveTimeout = timeoutMs > 0 ? timeoutMs : DEFAULT_CMD_TIMEOUT_MS;
            long deadline = System.currentTimeMillis() + effectiveTimeout;
            synchronized (finished) {
                while (!finished[0]) {
                    long waitMs = deadline - System.currentTimeMillis();
                    if (waitMs <= 0) {
                        break;
                    }
                    finished.wait(waitMs);
                }
            }
            if (!finished[0]) {
                destroyProcessQuietly(process);
                waitThread.interrupt();
                readerThread.join(300);
                return new CommandResult(-2, "命令执行超时 (" + (effectiveTimeout / 1000) + "s)");
            }
            readerThread.join(1000);
            String resultText;
            synchronized (out) {
                resultText = out.toString().trim();
            }
            return new CommandResult(exitHolder[0], resultText);
        } catch (Exception e) {
            return new CommandResult(-1, e.getMessage() != null ? e.getMessage() : "exec error");
        } finally {
            destroyProcessQuietly(process);
        }
    }

    private static void destroyProcessQuietly(Process process) {
        if (process == null) {
            return;
        }
        try {
            process.getInputStream().close();
        } catch (Exception ignored) {
        }
        try {
            process.getErrorStream().close();
        } catch (Exception ignored) {
        }
        try {
            process.destroy();
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                process.getClass().getMethod("destroyForcibly").invoke(process);
            }
        } catch (Throwable ignored) {
        }
    }

    public static String getLocalIpv4() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            String fallback = null;
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress addr = addrs.nextElement();
                    if (addr instanceof Inet4Address && !addr.isLoopbackAddress()) {
                        String ip = addr.getHostAddress();
                        if (nif.getName().startsWith("eth") || nif.getName().startsWith("wlan")) {
                            return ip;
                        }
                        fallback = ip;
                    }
                }
            }
            return fallback != null ? fallback : "127.0.0.1";
        } catch (Exception e) {
            return "127.0.0.1";
        }
    }

    private static byte[] readAllBytes(File file) throws IOException {
        byte[] buf = new byte[(int) Math.min(file.length(), 1024 * 1024)];
        try (FileInputStream fis = new FileInputStream(file)) {
            int offset = 0;
            while (offset < buf.length) {
                int n = fis.read(buf, offset, buf.length - offset);
                if (n < 0) {
                    break;
                }
                offset += n;
            }
            if (offset == buf.length) {
                return buf;
            }
            byte[] trimmed = new byte[offset];
            System.arraycopy(buf, 0, trimmed, 0, offset);
            return trimmed;
        }
    }
}
