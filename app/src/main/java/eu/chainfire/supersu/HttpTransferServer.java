package eu.chainfire.supersu;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Lightweight streaming HTTP server for WLAN file transfer (APK/media upload),
 * one-click APK install, and Web URL casting to the TV player.
 */
public class HttpTransferServer {

    public static final int DEFAULT_PORT = 8899;
    private static final int MAX_LINE_BYTES = 16384;
    private static final int MAX_HEADERS = 100;

    public interface Callback {
        void onFilesChanged();
        String onInstallApk(File apkFile);
        void onCastUrl(String url, String title);
    }

    private final int port;
    private final File storageDir;
    private final Callback callback;
    private volatile boolean running;
    private ServerSocket serverSocket;
    private ExecutorService pool;

    public HttpTransferServer(int port, File storageDir, Callback callback) {
        this.port = port;
        this.storageDir = storageDir;
        this.callback = callback;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        if (!storageDir.exists()) {
            storageDir.mkdirs();
        }
        serverSocket = new ServerSocket(port);
        running = true;
        pool = new ThreadPoolExecutor(4, 16, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(64));
        Thread acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket client = serverSocket.accept();
                        try {
                            pool.execute(new Runnable() {
                                @Override
                                public void run() {
                                    handleClient(client);
                                }
                            });
                        } catch (RejectedExecutionException rex) {
                            try {
                                client.close();
                            } catch (IOException ignored) {
                            }
                        }
                    } catch (IOException e) {
                        if (!running) {
                            break;
                        }
                    }
                }
            }
        }, "HttpTransferAccept");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public synchronized void stop() {
        running = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
            serverSocket = null;
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getPort() {
        return port;
    }

    public File getStorageDir() {
        return storageDir;
    }

    private void handleClient(Socket socket) {
        try {
            socket.setSoTimeout(30000);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream(), 65536);
            OutputStream out = new BufferedOutputStream(socket.getOutputStream(), 65536);

            String requestLine = readLine(in);
            if (requestLine == null || requestLine.isEmpty()) {
                return;
            }
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) {
                sendText(out, 400, "Bad Request", "text/plain", "Bad Request");
                return;
            }
            String method = parts[0];
            String fullPath = parts[1];
            String path = fullPath;
            Map<String, String> query = new HashMap<>();
            int qIdx = fullPath.indexOf('?');
            if (qIdx >= 0) {
                path = fullPath.substring(0, qIdx);
                parseQuery(fullPath.substring(qIdx + 1), query);
            }

            Map<String, String> headers = new HashMap<>();
            String headerLine;
            int headerCount = 0;
            while ((headerLine = readLine(in)) != null && !headerLine.isEmpty()) {
                if (++headerCount > MAX_HEADERS) {
                    sendText(out, 431, "Request Header Fields Too Large", "text/plain; charset=utf-8", "Headers too large");
                    return;
                }
                int colon = headerLine.indexOf(':');
                if (colon > 0) {
                    headers.put(headerLine.substring(0, colon).trim().toLowerCase(Locale.US),
                            headerLine.substring(colon + 1).trim());
                }
            }

            if ("GET".equalsIgnoreCase(method) && "/".equals(path)) {
                sendText(out, 200, "OK", "text/html; charset=utf-8", buildWebUiHtml());
            } else if ("GET".equalsIgnoreCase(method) && "/api/files".equals(path)) {
                sendText(out, 200, "OK", "application/json; charset=utf-8", buildFilesJson());
            } else if ("POST".equalsIgnoreCase(method) && "/upload".equals(path)) {
                handleUpload(in, out, headers);
            } else if ("GET".equalsIgnoreCase(method) && path.startsWith("/files/")) {
                String name = sanitizeFileName(URLDecoder.decode(path.substring("/files/".length()), "UTF-8"));
                handleDownload(out, name, headers.get("range"));
            } else if ("POST".equalsIgnoreCase(method) && "/api/install".equals(path)) {
                String name = sanitizeFileName(query.get("file"));
                File target = new File(storageDir, name);
                if (!target.exists() || !target.isFile()) {
                    sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "文件不存在");
                } else {
                    String res = callback != null ? callback.onInstallApk(target) : "未绑定安装回调";
                    sendText(out, 200, "OK", "text/plain; charset=utf-8", res);
                }
            } else if ("POST".equalsIgnoreCase(method) && "/api/delete".equals(path)) {
                String name = sanitizeFileName(query.get("file"));
                File target = new File(storageDir, name);
                boolean ok = target.exists() && target.delete();
                if (ok && callback != null) {
                    callback.onFilesChanged();
                }
                sendText(out, ok ? 200 : 404, ok ? "OK" : "Not Found",
                        "text/plain; charset=utf-8", ok ? "已删除" : "删除失败");
            } else if ("POST".equalsIgnoreCase(method) && "/api/cast".equals(path)) {
                String url = query.get("url");
                String file = query.get("file");
                String title = query.get("title");
                if ((url == null || url.isEmpty()) && file != null && !file.isEmpty()) {
                    String safe = sanitizeFileName(file);
                    String host = headers.get("host");
                    if (host == null || host.isEmpty()) {
                        host = RootPolicyManager.getLocalIpv4() + ":" + port;
                    }
                    url = "http://" + host + "/files/" + URLEncoder.encode(safe, "UTF-8").replace("+", "%20");
                    title = safe;
                }
                if (url == null || url.isEmpty()) {
                    sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "缺少视频地址");
                } else if (!isAllowedCastUrl(url)) {
                    sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "仅支持 http/https 视频地址");
                } else {
                    if (callback != null) {
                        callback.onCastUrl(url, title != null ? title : "WLAN 投屏");
                    }
                    sendText(out, 200, "OK", "text/plain; charset=utf-8", "已推送到电视播放");
                }
            } else {
                sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "404 Not Found");
            }
            out.flush();
        } catch (Exception ignored) {
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    // Only live requests and one recent result are retained. Disk writes never wait on the UI.
    public static final class Transfer {
        public final long started = System.nanoTime();
        public volatile String name = "正在连接";
        public volatile long bytes;
        public volatile long expected = -1;
        public volatile long finished;
        public volatile boolean saved;
        public volatile boolean syncing;
    }

    private static final java.util.List<Transfer> active = new java.util.ArrayList<>();
    private static Transfer recent;

    public static synchronized Transfer[] transfers() {
        if (!active.isEmpty()) return active.toArray(new Transfer[0]);
        if (recent != null && System.nanoTime() - recent.finished < 9000000000L)
            return new Transfer[]{recent};
        recent = null;
        return new Transfer[0];
    }

    private void handleUpload(BufferedInputStream in, OutputStream out, Map<String, String> headers) throws IOException {
        String contentType = headers.get("content-type");
        long contentLength = -1;
        try {
            if (headers.containsKey("content-length")) {
                contentLength = Long.parseLong(headers.get("content-length"));
            }
        } catch (NumberFormatException ignored) {
        }
        if (contentType == null || !contentType.toLowerCase(Locale.US).contains("multipart/form-data")) {
            sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "需要 multipart/form-data");
            return;
        }
        String boundary = extractBoundary(contentType);
        if (boundary == null) {
            sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "缺少 boundary");
            return;
        }
        Transfer progress = new Transfer();
        synchronized (HttpTransferServer.class) { active.add(progress); }
        File saved;
        try {
            saved = saveMultipartFile(in, contentLength, boundary, storageDir, progress);
            progress.saved = saved != null;
        } finally {
            synchronized (HttpTransferServer.class) {
                progress.finished = System.nanoTime();
                active.remove(progress);
                recent = progress;
            }
        }
        if (saved == null) {
            sendText(out, 400, "Bad Request", "text/plain; charset=utf-8", "未解析到上传文件");
            return;
        }
        if (callback != null) {
            callback.onFilesChanged();
        }
        sendText(out, 200, "OK", "text/plain; charset=utf-8", "上传成功: " + saved.getName());
    }

    /**
     * Streams a single multipart/form-data file directly to disk using a bounded rolling window.
     */
    public static File saveMultipartFile(InputStream in, long contentLength, String boundary, File targetDir) throws IOException {
        return saveMultipartFile(in, contentLength, boundary, targetDir, null);
    }

    private static File saveMultipartFile(InputStream in, long contentLength, String boundary,
                                          File targetDir, Transfer progress) throws IOException {
        if (!targetDir.exists()) {
            targetDir.mkdirs();
        }
        byte[] dashBoundary = ("--" + boundary).getBytes(StandardCharsets.ISO_8859_1);
        byte[] endMarker = ("\r\n--" + boundary).getBytes(StandardCharsets.ISO_8859_1);

        InputStream boundedIn = contentLength > 0 ? new LimitedInputStream(in, contentLength) : in;
        // Skip preamble to first boundary line.
        String line;
        boolean foundBoundary = false;
        while ((line = readLine(boundedIn)) != null) {
            if (line.startsWith("--" + boundary)) {
                foundBoundary = true;
                break;
            }
        }
        if (!foundBoundary) {
            return null;
        }

        // Read part headers to find filename.
        String fileName = "upload_" + System.currentTimeMillis() + ".bin";
        int partHeaderCount = 0;
        while ((line = readLine(boundedIn)) != null && !line.isEmpty()) {
            if (++partHeaderCount > MAX_HEADERS) {
                return null;
            }
            if (line.regionMatches(true, 0, "content-disposition:", 0, "content-disposition:".length())) {
                String extracted = extractDispositionFileName(line);
                if (extracted != null) {
                    fileName = sanitizeFileName(extracted);
                }
            }
        }

        if (progress != null) {
            progress.name = fileName;
            // Estimate for a single file, excluding the closing multipart delimiter.
            if (boundedIn instanceof LimitedInputStream)
                progress.expected = ((LimitedInputStream)boundedIn).remaining - endMarker.length - 4;
        }
        File outFile = new File(targetDir, fileName);
        File partFile = new File(targetDir, "." + fileName + "." + System.nanoTime() + ".part");
        byte[] buf = new byte[65536];
        int carryLen = 0;
        int markerLen = endMarker.length;
        boolean foundEnd = false;

        try {
            try (FileOutputStream fos = new FileOutputStream(partFile)) {
                while (true) {
                    int read = boundedIn.read(buf, carryLen, buf.length - carryLen);
                    if (read <= 0) {
                        break;
                    }
                    int total = carryLen + read;
                    int matchPos = indexOf(buf, total, endMarker);
                    if (matchPos >= 0) {
                        if (matchPos > 0) {
                            fos.write(buf, 0, matchPos);
                        if (progress != null) progress.bytes += matchPos;
                        }
                    if (progress != null) progress.syncing = true;
                        foundEnd = true;
                        break;
                    }
                    int safeWrite = total - markerLen;
                    if (safeWrite > 0) {
                        fos.write(buf, 0, safeWrite);
                    if (progress != null) progress.bytes += safeWrite;
                        System.arraycopy(buf, safeWrite, buf, 0, markerLen);
                        carryLen = markerLen;
                    } else {
                        carryLen = total;
                    }
                }
                fos.flush();
                fos.getFD().sync();
            }
            if (!foundEnd) {
                partFile.delete();
                return null;
            }
            if (outFile.exists() && !outFile.delete()) {
                // Best-effort overwrite fallback below if renameTo fails.
            }
            if (!partFile.renameTo(outFile)) {
                try (FileInputStream fis = new FileInputStream(partFile);
                     FileOutputStream fos = new FileOutputStream(outFile)) {
                    int n;
                    while ((n = fis.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                    }
                    fos.getFD().sync();
                }
                partFile.delete();
            }
            return outFile;
        } catch (IOException e) {
            partFile.delete();
            throw e;
        }
    }

    private void handleDownload(OutputStream out, String safeName, String rangeHeader) throws IOException {
        File file = new File(storageDir, safeName);
        if (!file.exists() || !file.isFile()) {
            sendText(out, 404, "Not Found", "text/plain; charset=utf-8", "File not found");
            return;
        }
        long length = file.length();
        if (length == 0) {
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
                sendText(out, 416, "Range Not Satisfiable", "text/plain", "Range Not Satisfiable");
                return;
            }
            String hdr = "HTTP/1.1 200 OK\r\n"
                    + "Content-Type: " + guessMimeType(safeName) + "\r\n"
                    + "Accept-Ranges: bytes\r\n"
                    + "Content-Length: 0\r\n"
                    + "Connection: close\r\n\r\n";
            out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
            return;
        }
        long start = 0;
        long end = length - 1;
        boolean partial = false;
        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            String spec = rangeHeader.substring("bytes=".length()).trim();
            int dash = spec.indexOf('-');
            if (dash >= 0) {
                try {
                    String s1 = spec.substring(0, dash).trim();
                    String s2 = spec.substring(dash + 1).trim();
                    if (s1.isEmpty()) {
                        if (!s2.isEmpty()) {
                            long suffix = Long.parseLong(s2);
                            if (suffix <= 0) {
                                start = length;
                            } else {
                                start = Math.max(0, length - suffix);
                                end = length - 1;
                            }
                            partial = true;
                        }
                    } else {
                        start = Long.parseLong(s1);
                        if (!s2.isEmpty()) {
                            end = Math.min(length - 1, Long.parseLong(s2));
                        }
                        partial = true;
                    }
                } catch (NumberFormatException ignored) {
                }
            }
        }
        if (start < 0 || start > end || start >= length) {
            sendText(out, 416, "Range Not Satisfiable", "text/plain", "Range Not Satisfiable");
            return;
        }
        long toSend = end - start + 1;
        String mime = guessMimeType(safeName);
        StringBuilder hdr = new StringBuilder();
        hdr.append(partial ? "HTTP/1.1 206 Partial Content\r\n" : "HTTP/1.1 200 OK\r\n");
        hdr.append("Content-Type: ").append(mime).append("\r\n");
        hdr.append("Accept-Ranges: bytes\r\n");
        if (partial) {
            hdr.append("Content-Range: bytes ").append(start).append('-').append(end).append('/').append(length).append("\r\n");
        }
        hdr.append("Content-Length: ").append(toSend).append("\r\n");
        hdr.append("Connection: close\r\n\r\n");
        out.write(hdr.toString().getBytes(StandardCharsets.ISO_8859_1));

        try (FileInputStream fis = new FileInputStream(file)) {
            if (start > 0) {
                long skipped = fis.skip(start);
                while (skipped < start) {
                    long s = fis.skip(start - skipped);
                    if (s <= 0) {
                        break;
                    }
                    skipped += s;
                }
            }
            byte[] buf = new byte[65536];
            long remaining = toSend;
            while (remaining > 0) {
                int n = fis.read(buf, 0, (int) Math.min(buf.length, remaining));
                if (n < 0) {
                    break;
                }
                out.write(buf, 0, n);
                remaining -= n;
            }
        }
    }

    private String buildFilesJson() {
        File[] files = storageDir.listFiles();
        if (files == null) {
            return "[]";
        }
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return Long.compare(b.lastModified(), a.lastModified());
            }
        });
        StringBuilder sb = new StringBuilder("[");
        boolean first = true;
        for (File f : files) {
            if (!f.isFile()) {
                continue;
            }
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append("{\"name\":\"").append(escapeJson(f.getName()))
                    .append("\",\"size\":").append(f.length())
                    .append(",\"isApk\":").append(f.getName().toLowerCase(Locale.US).endsWith(".apk"))
                    .append(",\"isVideo\":").append(isVideoFile(f.getName()))
                    .append('}');
        }
        sb.append(']');
        return sb.toString();
    }

    public static boolean isVideoFile(String name) {
        String l = name.toLowerCase(Locale.US);
        return l.endsWith(".mp4") || l.endsWith(".mkv") || l.endsWith(".ts")
                || l.endsWith(".m3u8") || l.endsWith(".webm") || l.endsWith(".mov") || l.endsWith(".flv");
    }

    public static String sanitizeFileName(String raw) {
        if (raw == null || raw.trim().isEmpty()) {
            return "file.bin";
        }
        String name = raw.replace('\0', '_').replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replace("..", "_").replace("\r", "").replace("\n", "").trim();
        if (name.isEmpty() || ".".equals(name) || "_".equals(name)) {
            return "file.bin";
        }
        return name;
    }

    private static String extractDispositionFileName(String line) {
        String key = "filename=";
        int n = line.length();
        for (int i = 0; i <= n - key.length(); i++) {
            if (line.regionMatches(true, i, key, 0, key.length())) {
                if (i > 0) {
                    char prev = line.charAt(i - 1);
                    if (prev != ';' && prev != ' ' && prev != '\t') {
                        continue;
                    }
                }
                int valStart = i + key.length();
                if (valStart < n && line.charAt(valStart) == '"') {
                    int end = line.indexOf('"', valStart + 1);
                    return end > valStart ? line.substring(valStart + 1, end) : line.substring(valStart + 1);
                }
                int end = line.indexOf(';', valStart);
                return (end >= 0 ? line.substring(valStart, end) : line.substring(valStart)).trim();
            }
        }
        return null;
    }

    private static boolean isAllowedCastUrl(String url) {
        if (url == null) return false;
        String lower = url.trim().toLowerCase(Locale.US);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    public static String extractBoundary(String contentType) {
        for (String part : contentType.split(";")) {
            String trimmed = part.trim();
            if (trimmed.toLowerCase(Locale.US).startsWith("boundary=")) {
                String b = trimmed.substring("boundary=".length()).trim();
                if (b.startsWith("\"") && b.endsWith("\"") && b.length() >= 2) {
                    b = b.substring(1, b.length() - 1);
                }
                return b;
            }
        }
        return null;
    }

    private static int indexOf(byte[] haystack, int len, byte[] needle) {
        outer:
        for (int i = 0; i <= len - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (haystack[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        boolean any = false;
        while ((b = in.read()) != -1) {
            any = true;
            if (b == '\n') {
                break;
            }
            if (b != '\r') {
                if (baos.size() >= MAX_LINE_BYTES) {
                    throw new IOException("HTTP line exceeds limit");
                }
                baos.write(b);
            }
        }
        if (!any) {
            return null;
        }
        return new String(baos.toByteArray(), StandardCharsets.UTF_8);
    }

    private static void parseQuery(String qs, Map<String, String> out) {
        if (qs == null || qs.isEmpty()) {
            return;
        }
        for (String kv : qs.split("&")) {
            int eq = kv.indexOf('=');
            try {
                if (eq > 0) {
                    out.put(URLDecoder.decode(kv.substring(0, eq), "UTF-8"),
                            URLDecoder.decode(kv.substring(eq + 1), "UTF-8"));
                }
            } catch (Exception ignored) {
            }
        }
    }

    private static void sendText(OutputStream out, int code, String status, String mime, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + " " + status + "\r\n"
                + "Content-Type: " + mime + "\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
        out.write(bytes);
    }

    private static String guessMimeType(String name) {
        String l = name.toLowerCase(Locale.US);
        if (l.endsWith(".apk")) return "application/vnd.android.package-archive";
        if (l.endsWith(".mp4")) return "video/mp4";
        if (l.endsWith(".mkv")) return "video/x-matroska";
        if (l.endsWith(".m3u8")) return "application/vnd.apple.mpegurl";
        if (l.endsWith(".ts")) return "video/mp2t";
        if (l.endsWith(".webm")) return "video/webm";
        return "application/octet-stream";
    }

    private static String escapeJson(String s) {
        if (s == null) return "";
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\': sb.append("\\\\"); break;
                case '"': sb.append("\\\""); break;
                case '\n': sb.append("\\n"); break;
                case '\r': sb.append("\\r"); break;
                case '\t': sb.append("\\t"); break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private static final class LimitedInputStream extends InputStream {
        private final InputStream delegate;
        private long remaining;

        LimitedInputStream(InputStream delegate, long limit) {
            this.delegate = delegate;
            this.remaining = limit;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) return -1;
            int b = delegate.read();
            if (b >= 0) remaining--;
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (remaining <= 0) return -1;
            int n = delegate.read(b, off, (int) Math.min(len, remaining));
            if (n > 0) remaining -= n;
            return n;
        }
    }

    private String buildWebUiHtml() {
        return "<!doctype html><html lang='zh-CN'><head><meta charset='utf-8'>"
                + "<meta name='viewport' content='width=device-width,initial-scale=1,maximum-scale=1'>"
                + "<title>CM311 TV 传文件 & 投屏</title>"
                + "<style>"
                + ":root{--bg:#f3f4f8;--card:#ffffff;--elev:#eef1f6;--fg:#14161c;--sub:#616775;--bd:rgba(0,0,0,.08);--acc:#0d84ff;--acc-fg:#fff;--ok:#18a042;--err:#e03126;--rad:20px;--btn-rad:12px}"
                + "[data-mode='dark']{--bg:#0c0e14;--card:#191c24;--elev:#232733;--fg:#f5f7fa;--sub:#969caa;--bd:rgba(255,255,255,.09);--acc:#2997ff;--acc-fg:#fff;--ok:#32d74b;--err:#ff453a}"
                + "[data-style='material']{--bg:#f6f7fd;--card:#ffffff;--elev:#e4e8f5;--fg:#191c20;--sub:#44474e;--bd:#c4c6d0;--acc:#0b57d0;--acc-fg:#fff;--rad:16px;--btn-rad:999px}"
                + "[data-style='material'][data-mode='dark']{--bg:#111318;--card:#1e2229;--elev:#282c35;--fg:#e2e2e9;--sub:#c4c6d0;--bd:#3e424d;--acc:#a8c7fa;--acc-fg:#062e6f}"
                + "*{box-sizing:border-box}body{font-family:-apple-system,BlinkMacSystemFont,'Segoe UI',Roboto,sans-serif;background:var(--bg);color:var(--fg);margin:0;padding:20px 16px 40px;transition:background .2s,color .2s}"
                + ".wrap{max-width:1080px;margin:0 auto}.top{display:flex;justify-content:space-between;align-items:center;gap:12px;flex-wrap:wrap;margin-bottom:20px}"
                + "h1{font-size:22px;margin:0}h3{margin:0 0 14px;font-size:16.5px;font-weight:600}.sub{font-size:13px;color:var(--sub);margin-top:4px}"
                + ".pills{display:flex;gap:8px}.pill{background:var(--elev);color:var(--fg);border:1px solid var(--bd);border-radius:var(--btn-rad);padding:7px 13px;font-size:13px;font-weight:600;cursor:pointer}"
                + ".grid{display:grid;grid-template-columns:1fr 1fr;gap:18px;margin-bottom:18px}@media(max-width:768px){.grid{grid-template-columns:1fr}}"
                + ".card{background:var(--card);border:1px solid var(--bd);border-radius:var(--rad);padding:22px}"
                + "button,.btn{background:var(--acc);color:var(--acc-fg);border:0;border-radius:var(--btn-rad);padding:8px 15px;cursor:pointer;font-size:13.5px;font-weight:600;text-decoration:none;display:inline-block}"
                + "button.tonal,.btn.tonal{background:var(--elev);color:var(--fg)}button.g{background:var(--ok);color:#fff}button.r{background:var(--err);color:#fff}"
                + "input[type=text],input[type=file]{width:100%;padding:10px 12px;border-radius:12px;border:1px solid var(--bd);background:var(--elev);color:var(--fg);margin-bottom:12px;font-size:14px}"
                + ".row{display:flex;justify-content:space-between;align-items:center;padding:12px 0;border-bottom:1px solid var(--bd);gap:10px;flex-wrap:wrap}.row:last-child{border-bottom:0}"
                + ".acts{display:flex;gap:6px;flex-wrap:wrap}.meta{font-size:12.5px;color:var(--sub);margin-top:3px}#msg{color:var(--ok);margin-top:10px;font-size:13.5px;font-weight:500}"
                + "</style></head><body>"
                + "<div class='wrap'><div class='top'><div><h1>CM311 TV 管家</h1><div class='sub'>WLAN 高速文件直传 · 一键安装与远程投屏</div></div>"
                + "<div class='pills'><button class='pill' id='stBtn' onclick='togStyle()'>风格: Miuix</button><button class='pill' id='mdBtn' onclick='togMode()'>外观: 深色</button></div></div>"
                + "<div class='grid'><div class='card'><h3>1. 上传 APK / 视频 / 任意文件</h3>"
                + "<input type='file' id='f'>"
                + "<button onclick='up()'>上传到机顶盒</button><div id='msg'></div></div>"
                + "<div class='card'><h3>2. 推送在线视频到电视播放</h3>"
                + "<input type='text' id='u' placeholder='输入 http(s)://...mp4 或 .m3u8 地址'>"
                + "<button class='g' onclick='castUrl()'>立即推送播放</button></div></div>"
                + "<div class='card'><h3>3. 盒子已接收文件</h3><div id='list'>加载中...</div></div></div>"
                + "<script>"
                + "const root=document.documentElement;let st=localStorage.getItem('cm_st')||'miuix';let md=localStorage.getItem('cm_md')||(matchMedia('(prefers-color-scheme:dark)').matches?'dark':'light');"
                + "function syncTheme(){root.dataset.style=st;root.dataset.mode=md;document.getElementById('stBtn').innerText='风格: '+(st==='material'?'Material':'Miuix');document.getElementById('mdBtn').innerText='外观: '+(md==='dark'?'深色':'浅色');}"
                + "function togStyle(){st=st==='miuix'?'material':'miuix';localStorage.setItem('cm_st',st);syncTheme();}"
                + "function togMode(){md=md==='dark'?'light':'dark';localStorage.setItem('cm_md',md);syncTheme();}syncTheme();"
                + "function fmt(n){return n>1048576?(n/1048576).toFixed(1)+' MB':(n/1024).toFixed(1)+' KB';}"
                + "function esc(s){return String(s).replace(/[&<>\"']/g,c=>({'&':'&amp;','<':'&lt;','>':'&gt;','\"':'&quot;',\"'\":'&#39;'}[c]));}"
                + "function enc(s){return encodeURIComponent(s).replace(/'/g,'%27');}"
                + "async function load(){const r=await fetch('/api/files');const arr=await r.json();"
                + "const el=document.getElementById('list');if(!arr.length){el.innerHTML='<div class=meta>暂无已接收文件</div>';return;}"
                + "el.innerHTML=arr.map(x=>`<div class='row'><div><b>${esc(x.name)}</b><div class='meta'>${fmt(x.size)}</div></div><div class='acts'>`"
                + "+(x.isApk?`<button class='g' onclick=\"inst('${enc(x.name)}')\">一键安装</button>`:'')"
                + "+(x.isVideo?`<button onclick=\"castF('${enc(x.name)}')\">投屏播放</button>`:'')"
                + "+`<a class='btn tonal' href='/files/${enc(x.name)}'>下载</a>`"
                + "+`<button class='r' onclick=\"del('${enc(x.name)}')\">删除</button></div></div>`).join('');}"
                + "function up(){const f=document.getElementById('f').files[0];if(!f)return alert('请先选择文件');"
                + "const fd=new FormData();fd.append('file',f);const xhr=new XMLHttpRequest();"
                + "xhr.upload.onprogress=e=>{if(e.lengthComputable)document.getElementById('msg').innerText='上传中 '+Math.round(e.loaded*100/e.total)+'%';};"
                + "xhr.onload=()=>{document.getElementById('msg').innerText=xhr.responseText;load();};"
                + "xhr.open('POST','/upload');xhr.send(fd);}"
                + "async function inst(n){document.getElementById('msg').innerText='正在安装...';const r=await fetch('/api/install?file='+n,{method:'POST'});document.getElementById('msg').innerText=await r.text();}"
                + "async function del(n){await fetch('/api/delete?file='+n,{method:'POST'});load();}"
                + "async function castF(n){const r=await fetch('/api/cast?file='+n,{method:'POST'});document.getElementById('msg').innerText=await r.text();}"
                + "async function castUrl(){const u=document.getElementById('u').value.trim();if(!u)return;const r=await fetch('/api/cast?url='+encodeURIComponent(u),{method:'POST'});document.getElementById('msg').innerText=await r.text();}"
                + "load();</script></body></html>";
    }
}
