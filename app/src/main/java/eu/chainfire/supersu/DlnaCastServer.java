package eu.chainfire.supersu;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * Standards-compliant DLNA / UPnP MediaRenderer (DMR) for WLAN casting from phone video apps.
 * Supports Cling, CyberLink, Bilibili, iQIYI, Tencent Video, Youku, VLC, and system cast.
 */
public class DlnaCastServer {

    public static final int HTTP_PORT = 8900;
    private static final String SSDP_ADDR = "239.255.255.250";
    private static final int SSDP_PORT = 1900;
    private static final String DEVICE_UUID = "uuid:cm311-tv-manager-dmr-0001";
    private static final String FRIENDLY_NAME = "CM311 TV 投屏";
    private static final int MAX_LINE_BYTES = 16384;
    private static final int MAX_SOAP_BODY_BYTES = 512 * 1024;
    private static final int MAX_HEADERS = 100;

    public interface CastControlListener {
        void onPlayUrl(String url, String title);
        void onPause();
        void onResume();
        void onStop();
        void onSeekMs(long positionMs);
        void onSetVolume(int percent);
        long getCurrentPositionMs();
        long getDurationMs();
        String getTransportState();
        int getVolumePercent();
    }

    private final CastControlListener listener;
    private volatile boolean running;
    private volatile String currentUri = "";
    private volatile String currentTitle = FRIENDLY_NAME;
    private volatile String nextUri = "";
    private volatile String nextTitle = FRIENDLY_NAME;
    private ServerSocket httpServer;
    private volatile MulticastSocket ssdpSocket;
    private ExecutorService pool;

    public DlnaCastServer(CastControlListener listener) {
        this.listener = listener;
    }

    public synchronized void start() throws IOException {
        if (running) {
            return;
        }
        running = true;
        pool = new ThreadPoolExecutor(4, 16, 60L, TimeUnit.SECONDS, new LinkedBlockingQueue<Runnable>(64));
        httpServer = new ServerSocket();
        httpServer.setReuseAddress(true);
        httpServer.bind(new InetSocketAddress(HTTP_PORT));
        startHttpLoop();
        startSsdpLoop();
    }

    public synchronized void stop() {
        running = false;
        if (httpServer != null) {
            try {
                httpServer.close();
            } catch (IOException ignored) {
            }
            httpServer = null;
        }
        if (ssdpSocket != null) {
            try {
                ssdpSocket.close();
            } catch (Exception ignored) {
            }
            ssdpSocket = null;
        }
        if (pool != null) {
            pool.shutdownNow();
            pool = null;
        }
    }

    public boolean isRunning() {
        return running;
    }

    public String getCurrentUri() {
        return currentUri;
    }

    private void startHttpLoop() {
        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        final Socket s = httpServer.accept();
                        try {
                            pool.execute(new Runnable() {
                                @Override
                                public void run() {
                                    handleHttp(s);
                                }
                            });
                        } catch (RejectedExecutionException rex) {
                            try {
                                s.close();
                            } catch (IOException ignored) {
                            }
                        }
                    } catch (IOException e) {
                        if (!running) break;
                    }
                }
            }
        }, "DlnaHttpAccept");
        t.setDaemon(true);
        t.start();
    }

    private void startSsdpLoop() {
        Thread beacon = new Thread(new Runnable() {
            @Override
            public void run() {
                while (running) {
                    try {
                        Thread.sleep(30000);
                        MulticastSocket sock = ssdpSocket;
                        if (running && sock != null && !sock.isClosed()) {
                            InetAddress group = InetAddress.getByName(SSDP_ADDR);
                            joinMulticastOnLanInterfaces(sock, group);
                            sendAliveNotifies(group);
                        }
                    } catch (InterruptedException ie) {
                        if (!running) break;
                    } catch (Exception e) {
                        logInfo("SSDP beacon warning: " + e.getMessage());
                    }
                }
            }
        }, "DlnaSsdpBeacon");
        beacon.setDaemon(true);
        beacon.start();

        Thread t = new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] buf = new byte[2048];
                while (running) {
                    MulticastSocket localSock = null;
                    try {
                        InetAddress group = InetAddress.getByName(SSDP_ADDR);
                        localSock = new MulticastSocket(null);
                        localSock.setReuseAddress(true);
                        localSock.bind(new InetSocketAddress(SSDP_PORT));
                        ssdpSocket = localSock;
                        joinMulticastOnLanInterfaces(localSock, group);
                        sendAliveNotifies(group);

                        while (running && !localSock.isClosed()) {
                            DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                            localSock.receive(pkt);
                            String msg = new String(pkt.getData(), 0, pkt.getLength(), StandardCharsets.UTF_8);
                            if (msg.startsWith("M-SEARCH")) {
                                String st = extractHeader(msg, "ST");
                                if (st != null && isMatchingTarget(st)) {
                                    String resp = buildSearchResponse(RootPolicyManager.getLocalIpv4(), st);
                                    byte[] rb = resp.getBytes(StandardCharsets.UTF_8);
                                    DatagramPacket reply = new DatagramPacket(rb, rb.length, pkt.getAddress(), pkt.getPort());
                                    localSock.send(reply);
                                }
                            }
                        }
                    } catch (Exception e) {
                        if (running) {
                            logInfo("SSDP socket error, retrying in 3s: " + e.getMessage());
                            if (localSock != null) {
                                try {
                                    localSock.close();
                                } catch (Exception ignored) {
                                }
                            }
                            try {
                                Thread.sleep(3000);
                            } catch (InterruptedException ie) {
                                break;
                            }
                        }
                    }
                }
            }
        }, "DlnaSsdpLoop");
        t.setDaemon(true);
        t.start();
    }

    private static void joinMulticastOnLanInterfaces(MulticastSocket sock, InetAddress group) {
        boolean joinedAny = false;
        try {
            Enumeration<NetworkInterface> nifs = NetworkInterface.getNetworkInterfaces();
            while (nifs != null && nifs.hasMoreElements()) {
                NetworkInterface nif = nifs.nextElement();
                if (!nif.isUp() || nif.isLoopback() || !nif.supportsMulticast()) {
                    continue;
                }
                try {
                    sock.joinGroup(new InetSocketAddress(group, SSDP_PORT), nif);
                    joinedAny = true;
                } catch (Exception ignored) {
                }
            }
        } catch (Exception ignored) {
        }
        if (!joinedAny) {
            try {
                sock.joinGroup(group);
            } catch (Exception ignored) {
            }
        }
    }

    private void sendAliveNotifies(InetAddress group) {
        String ip = RootPolicyManager.getLocalIpv4();
        String[] nts = {
                "upnp:rootdevice",
                DEVICE_UUID,
                "urn:schemas-upnp-org:device:MediaRenderer:1",
                "urn:schemas-upnp-org:service:AVTransport:1",
                "urn:schemas-upnp-org:service:RenderingControl:1",
                "urn:schemas-upnp-org:service:ConnectionManager:1"
        };
        for (String nt : nts) {
            try {
                String usn = DEVICE_UUID.equals(nt) ? DEVICE_UUID : (DEVICE_UUID + "::" + nt);
                String msg = "NOTIFY * HTTP/1.1\r\n"
                        + "HOST: 239.255.255.250:1900\r\n"
                        + "CACHE-CONTROL: max-age=1800\r\n"
                        + "LOCATION: http://" + ip + ":" + HTTP_PORT + "/description.xml\r\n"
                        + "NT: " + nt + "\r\n"
                        + "NTS: ssdp:alive\r\n"
                        + "SERVER: Linux/4.9 UPnP/1.0 CM311TV/1.0\r\n"
                        + "USN: " + usn + "\r\n\r\n";
                byte[] bytes = msg.getBytes(StandardCharsets.UTF_8);
                ssdpSocket.send(new DatagramPacket(bytes, bytes.length, group, SSDP_PORT));
            } catch (IOException ignored) {
            }
        }
    }

    public static boolean isMatchingTarget(String st) {
        String s = st.trim();
        return "ssdp:all".equalsIgnoreCase(s)
                || "upnp:rootdevice".equalsIgnoreCase(s)
                || DEVICE_UUID.equalsIgnoreCase(s)
                || "urn:schemas-upnp-org:device:MediaRenderer:1".equalsIgnoreCase(s)
                || "urn:schemas-upnp-org:service:AVTransport:1".equalsIgnoreCase(s)
                || "urn:schemas-upnp-org:service:RenderingControl:1".equalsIgnoreCase(s)
                || "urn:schemas-upnp-org:service:ConnectionManager:1".equalsIgnoreCase(s);
    }

    public static String buildSearchResponse(String ip, String st) {
        String target = "ssdp:all".equalsIgnoreCase(st) ? "urn:schemas-upnp-org:device:MediaRenderer:1" : st.trim();
        String usn = DEVICE_UUID.equalsIgnoreCase(target) ? DEVICE_UUID : (DEVICE_UUID + "::" + target);
        return "HTTP/1.1 200 OK\r\n"
                + "CACHE-CONTROL: max-age=1800\r\n"
                + "EXT:\r\n"
                + "LOCATION: http://" + ip + ":" + HTTP_PORT + "/description.xml\r\n"
                + "SERVER: Linux/4.9 UPnP/1.0 CM311TV/1.0\r\n"
                + "ST: " + target + "\r\n"
                + "USN: " + usn + "\r\n\r\n";
    }

    private void handleHttp(Socket socket) {
        try {
            socket.setSoTimeout(10000);
            BufferedInputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();

            String reqLine = readLine(in);
            if (reqLine == null || reqLine.isEmpty()) {
                return;
            }
            String[] parts = reqLine.split(" ");
            String method = parts.length > 0 ? parts[0] : "GET";
            String path = parts.length > 1 ? parts[1] : "/";
            int qIdx = path.indexOf('?');
            if (qIdx >= 0) {
                path = path.substring(0, qIdx);
            }

            Map<String, String> headers = new HashMap<>();
            String line;
            int headerCount = 0;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                if (++headerCount > MAX_HEADERS) {
                    return;
                }
                int c = line.indexOf(':');
                if (c > 0) {
                    headers.put(line.substring(0, c).trim().toLowerCase(Locale.US), line.substring(c + 1).trim());
                }
            }

            if ("SUBSCRIBE".equalsIgnoreCase(method) || "UNSUBSCRIBE".equalsIgnoreCase(method)) {
                String resp = "HTTP/1.1 200 OK\r\n"
                        + "SID: uuid:cm311-sub-0001\r\n"
                        + "TIMEOUT: Second-1800\r\n"
                        + "SERVER: Linux/4.9 UPnP/1.0 CM311TV/1.0\r\n"
                        + "Content-Length: 0\r\n"
                        + "Connection: close\r\n\r\n";
                out.write(resp.getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
                return;
            }

            if ("100-continue".equalsIgnoreCase(headers.get("expect"))) {
                out.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                out.flush();
            }

            String body = readBody(in, headers);

            if ("/description.xml".equals(path)) {
                sendXml(out, buildDescriptionXml());
            } else if ("/avtransport.xml".equals(path)) {
                sendXml(out, buildAvTransportScpd());
            } else if ("/renderingcontrol.xml".equals(path)) {
                sendXml(out, buildRenderingControlScpd());
            } else if ("/connectionmanager.xml".equals(path)) {
                sendXml(out, buildConnectionManagerScpd());
            } else if (path.startsWith("/control/")) {
                String soapAction = headers.get("soapaction");
                logInfo("SOAP " + path + " action=" + soapAction + " bodyLen=" + body.length());
                String responseXml = handleSoapAction(soapAction != null ? soapAction : "", body);
                sendXml(out, responseXml);
            } else {
                sendXml(out, "<ok/>");
            }
            out.flush();
        } catch (Exception e) {
            logInfo("DLNA HTTP error: " + e.getMessage());
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private static String readBody(BufferedInputStream in, Map<String, String> headers) throws IOException {
        String te = headers.get("transfer-encoding");
        if (te != null && te.toLowerCase(Locale.US).contains("chunked")) {
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            while (true) {
                String sizeLine = readLine(in);
                if (sizeLine == null) break;
                int semi = sizeLine.indexOf(';');
                if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
                int chunkSize;
                try {
                    chunkSize = Integer.parseInt(sizeLine.trim(), 16);
                } catch (NumberFormatException e) {
                    break;
                }
                if (chunkSize <= 0) {
                    readLine(in);
                    break;
                }
                if (chunkSize > MAX_SOAP_BODY_BYTES || baos.size() + chunkSize > MAX_SOAP_BODY_BYTES) {
                    throw new IOException("Chunked SOAP body exceeds maximum size");
                }
                byte[] buf = new byte[Math.min(chunkSize, 262144)];
                int remain = chunkSize;
                while (remain > 0) {
                    int n = in.read(buf, 0, Math.min(buf.length, remain));
                    if (n < 0) break;
                    baos.write(buf, 0, n);
                    remain -= n;
                }
                readLine(in); // trailing CRLF
            }
            return new String(baos.toByteArray(), StandardCharsets.UTF_8);
        }

        int contentLen = 0;
        if (headers.containsKey("content-length")) {
            try {
                contentLen = Integer.parseInt(headers.get("content-length"));
            } catch (NumberFormatException ignored) {
            }
        }
        if (contentLen > 0 && contentLen < 512 * 1024) {
            byte[] buf = new byte[contentLen];
            int read = 0;
            while (read < contentLen) {
                int n = in.read(buf, read, contentLen - read);
                if (n < 0) break;
                read += n;
            }
            return new String(buf, 0, read, StandardCharsets.UTF_8);
        }
        return "";
    }

    public String handleSoapAction(String soapAction, String body) {
        String action = soapAction.replace("\"", "");
        int hash = action.indexOf('#');
        String service = hash > 0 ? action.substring(0, hash) : "urn:schemas-upnp-org:service:AVTransport:1";
        String method = hash > 0 ? action.substring(hash + 1) : "";

        if ("SetAVTransportURI".equals(method) || "SetNextAVTransportURI".equals(method)) {
            boolean isNext = "SetNextAVTransportURI".equals(method);
            String uri = decodeXmlEntities(extractTag(body, isNext ? "NextURI" : "CurrentURI"));
            if (uri.isEmpty()) {
                uri = decodeXmlEntities(extractTag(body, isNext ? "CurrentURI" : "NextURI"));
            }
            String meta = decodeXmlEntities(extractTag(body, isNext ? "NextURIMetaData" : "CurrentURIMetaData"));
            String title = extractTag(meta, "dc:title");
            if (title.isEmpty()) {
                title = extractTag(meta, "title");
            }
            if (title.isEmpty()) {
                title = FRIENDLY_NAME;
            }
            if (isNext) {
                nextUri = uri;
                nextTitle = title;
                logInfo("SetNextAVTransportURI nextUri=" + uri + " title=" + title);
            } else {
                currentUri = uri;
                currentTitle = title;
                logInfo("SetAVTransportURI uri=" + uri + " title=" + title);
                if (uri.isEmpty()) {
                    logInfo("SetAVTransportURI EMPTY_URI RAW_BODY=" + body);
                }
                if (listener != null && isHttpUrl(uri)) {
                    listener.onPlayUrl(uri, title);
                }
            }
            return wrapSoap(service, method, "");
        } else if ("Play".equals(method)) {
            if (listener != null) {
                if ("STOPPED".equals(listener.getTransportState()) && isHttpUrl(currentUri)) {
                    listener.onPlayUrl(currentUri, currentTitle);
                } else {
                    listener.onResume();
                }
            }
            return wrapSoap(service, method, "");
        } else if ("Pause".equals(method)) {
            if (listener != null) {
                listener.onPause();
            }
            return wrapSoap(service, method, "");
        } else if ("Stop".equals(method)) {
            if (listener != null) {
                listener.onStop();
            }
            return wrapSoap(service, method, "");
        } else if ("Seek".equals(method)) {
            String target = extractTag(body, "Target");
            long ms = parseHmsToMs(target);
            if (listener != null && ms >= 0) {
                listener.onSeekMs(ms);
            }
            return wrapSoap(service, method, "");
        } else if ("GetTransportInfo".equals(method)) {
            String state = listener != null ? listener.getTransportState() : "STOPPED";
            return wrapSoap(service, method,
                    "<CurrentTransportState>" + state + "</CurrentTransportState>"
                            + "<CurrentTransportStatus>OK</CurrentTransportStatus>"
                            + "<CurrentSpeed>1</CurrentSpeed>");
        } else if ("GetPositionInfo".equals(method)) {
            long pos = listener != null ? listener.getCurrentPositionMs() : 0;
            long dur = listener != null ? listener.getDurationMs() : 0;
            return wrapSoap(service, method,
                    "<Track>1</Track>"
                            + "<TrackDuration>" + formatMsToHms(dur) + "</TrackDuration>"
                            + "<TrackMetaData></TrackMetaData>"
                            + "<TrackURI>" + encodeXmlEntities(currentUri) + "</TrackURI>"
                            + "<RelTime>" + formatMsToHms(pos) + "</RelTime>"
                            + "<AbsTime>" + formatMsToHms(pos) + "</AbsTime>"
                            + "<RelCount>2147483647</RelCount><AbsCount>2147483647</AbsCount>");
        } else if ("GetMediaInfo".equals(method)) {
            long dur = listener != null ? listener.getDurationMs() : 0;
            return wrapSoap(service, method,
                    "<NrTracks>1</NrTracks>"
                            + "<MediaDuration>" + formatMsToHms(dur) + "</MediaDuration>"
                            + "<CurrentURI>" + encodeXmlEntities(currentUri) + "</CurrentURI>"
                            + "<CurrentURIMetaData></CurrentURIMetaData>"
                            + "<NextURI>" + encodeXmlEntities(nextUri) + "</NextURI><NextURIMetaData></NextURIMetaData>"
                            + "<PlayMedium>NETWORK</PlayMedium><RecordMedium>NOT_IMPLEMENTED</RecordMedium>"
                            + "<WriteStatus>NOT_IMPLEMENTED</WriteStatus>");
        } else if ("GetDeviceCapabilities".equals(method)) {
            return wrapSoap(service, method,
                    "<PlayMedia>NETWORK</PlayMedia><RecMedia>NOT_IMPLEMENTED</RecMedia><RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>");
        } else if ("GetCurrentTransportActions".equals(method)) {
            return wrapSoap(service, method, "<Actions>Play,Pause,Stop,Seek</Actions>");
        } else if ("GetVolume".equals(method)) {
            int vol = listener != null ? listener.getVolumePercent() : 50;
            return wrapSoap(service, method, "<CurrentVolume>" + vol + "</CurrentVolume>");
        } else if ("SetVolume".equals(method)) {
            try {
                int vol = Integer.parseInt(extractTag(body, "DesiredVolume").trim());
                if (listener != null) {
                    listener.onSetVolume(vol);
                }
            } catch (NumberFormatException ignored) {
            }
            return wrapSoap(service, method, "");
        } else if ("GetMute".equals(method)) {
            return wrapSoap(service, method, "<CurrentMute>0</CurrentMute>");
        } else if ("SetMute".equals(method)) {
            return wrapSoap(service, method, "");
        } else if ("GetProtocolInfo".equals(method)) {
            return wrapSoap(service, method,
                    "<Source></Source><Sink>http-get:*:video/mp4:*,http-get:*:video/x-matroska:*,http-get:*:application/vnd.apple.mpegurl:*,http-get:*:video/mp2t:*,http-get:*:video/*:*,http-get:*:*:*</Sink>");
        } else if ("GetCurrentConnectionIDs".equals(method)) {
            return wrapSoap(service, method, "<ConnectionIDs>0</ConnectionIDs>");
        }
        return wrapSoap(service, method.isEmpty() ? "Action" : method, "");
    }

    public static String extractTag(String xml, String tag) {
        if (xml == null || xml.isEmpty()) return "";
        String localTag = tag.contains(":") ? tag.substring(tag.indexOf(':') + 1) : tag;
        java.util.regex.Pattern p = java.util.regex.Pattern.compile(
                "<(?:[a-zA-Z0-9_-]+:)?" + java.util.regex.Pattern.quote(localTag) + "(?:\\s[^>]*)?>(.*?)</(?:[a-zA-Z0-9_-]+:)?" + java.util.regex.Pattern.quote(localTag) + "\\s*>",
                java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);
        java.util.regex.Matcher m = p.matcher(xml);
        if (!m.find()) return "";
        String val = m.group(1).trim();
        if (val.startsWith("<![CDATA[") && val.endsWith("]]>")) {
            val = val.substring(9, val.length() - 3).trim();
        }
        return val;
    }

    public static long parseHmsToMs(String hms) {
        if (hms == null || hms.isEmpty()) return -1;
        String[] parts = hms.trim().split(":");
        if (parts.length != 3) return -1;
        try {
            long h = Long.parseLong(parts[0]);
            long m = Long.parseLong(parts[1]);
            double s = Double.parseDouble(parts[2]);
            return (long) ((h * 3600 + m * 60 + s) * 1000.0);
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    public static String formatMsToHms(long ms) {
        if (ms < 0) ms = 0;
        long totalSec = ms / 1000;
        long h = totalSec / 3600;
        long m = (totalSec % 3600) / 60;
        long s = totalSec % 60;
        return String.format(Locale.US, "%02d:%02d:%02d", h, m, s);
    }

    private static String decodeXmlEntities(String s) {
        if (s == null) return "";
        return s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'");
    }

    private static String encodeXmlEntities(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;");
    }

    private static boolean isHttpUrl(String uri) {
        if (uri == null) return false;
        String lower = uri.trim().toLowerCase(Locale.US);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static String wrapSoap(String service, String method, String inner) {
        String safeMethod = method == null ? "Action" : method.replaceAll("[^a-zA-Z0-9_.-]", "");
        if (safeMethod.isEmpty()) safeMethod = "Action";
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" "
                + "s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">"
                + "<s:Body><u:" + safeMethod + "Response xmlns:u=\"" + encodeXmlEntities(service) + "\">"
                + inner
                + "</u:" + safeMethod + "Response></s:Body></s:Envelope>";
    }

    private static void sendXml(OutputStream out, String xml) throws IOException {
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 200 OK\r\n"
                + "Content-Type: text/xml; charset=\"utf-8\"\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "EXT:\r\n"
                + "SERVER: Linux/4.9 UPnP/1.0 CM311TV/1.0\r\n"
                + "Connection: close\r\n\r\n";
        out.write(hdr.getBytes(StandardCharsets.ISO_8859_1));
        out.write(bytes);
    }

    private static String extractHeader(String msg, String name) {
        String prefix = name.toLowerCase(Locale.US) + ":";
        for (String line : msg.split("\\r?\\n")) {
            if (line.toLowerCase(Locale.US).startsWith(prefix)) {
                return line.substring(prefix.length()).trim();
            }
        }
        return null;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream baos = new ByteArrayOutputStream(128);
        int b;
        boolean any = false;
        while ((b = in.read()) != -1) {
            any = true;
            if (b == '\n') break;
            if (b != '\r') {
                if (baos.size() >= MAX_LINE_BYTES) {
                    throw new IOException("DLNA line exceeds limit");
                }
                baos.write(b);
            }
        }
        return any ? new String(baos.toByteArray(), StandardCharsets.UTF_8) : null;
    }

    private static void logInfo(String msg) {
        try {
            android.util.Log.i("DlnaCastServer", msg);
        } catch (Throwable ignored) {
        }
    }

    private String buildDescriptionXml() {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<root xmlns=\"urn:schemas-upnp-org:device-1-0\" xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion>"
                + "<device>"
                + "<deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>"
                + "<friendlyName>" + FRIENDLY_NAME + "</friendlyName>"
                + "<manufacturer>CM311-1s</manufacturer>"
                + "<modelDescription>CM311 TV Media Renderer</modelDescription>"
                + "<modelName>CM311 TV Manager</modelName>"
                + "<modelNumber>1.0</modelNumber>"
                + "<dlna:X_DLNADOC xmlns:dlna=\"urn:schemas-dlna-org:device-1-0\">DMR-1.50</dlna:X_DLNADOC>"
                + "<UDN>" + DEVICE_UUID + "</UDN>"
                + "<serviceList>"
                + "<service><serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>"
                + "<serviceId>urn:upnp-org:serviceId:AVTransport</serviceId>"
                + "<SCPDURL>/avtransport.xml</SCPDURL>"
                + "<controlURL>/control/avtransport</controlURL>"
                + "<eventSubURL>/event/avtransport</eventSubURL></service>"
                + "<service><serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>"
                + "<serviceId>urn:upnp-org:serviceId:RenderingControl</serviceId>"
                + "<SCPDURL>/renderingcontrol.xml</SCPDURL>"
                + "<controlURL>/control/renderingcontrol</controlURL>"
                + "<eventSubURL>/event/renderingcontrol</eventSubURL></service>"
                + "<service><serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>"
                + "<serviceId>urn:upnp-org:serviceId:ConnectionManager</serviceId>"
                + "<SCPDURL>/connectionmanager.xml</SCPDURL>"
                + "<controlURL>/control/connectionmanager</controlURL>"
                + "<eventSubURL>/event/connectionmanager</eventSubURL></service>"
                + "</serviceList></device></root>";
    }

    private static String arg(String name, String dir, String var) {
        return "<argument><name>" + name + "</name><direction>" + dir + "</direction><relatedStateVariable>" + var + "</relatedStateVariable></argument>";
    }

    private static String stateVar(String name, String type) {
        return "<stateVariable sendEvents=\"no\"><name>" + name + "</name><dataType>" + type + "</dataType></stateVariable>";
    }

    private String buildAvTransportScpd() {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?><scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion>"
                + "<actionList>"
                + "<action><name>SetAVTransportURI</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("CurrentURI", "in", "AVTransportURI")
                + arg("CurrentURIMetaData", "in", "AVTransportURIMetaData")
                + "</argumentList></action>"
                + "<action><name>Play</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("Speed", "in", "TransportPlaySpeed")
                + "</argumentList></action>"
                + "<action><name>Pause</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + "</argumentList></action>"
                + "<action><name>Stop</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + "</argumentList></action>"
                + "<action><name>Seek</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("Unit", "in", "A_ARG_TYPE_SeekMode")
                + arg("Target", "in", "A_ARG_TYPE_SeekTarget")
                + "</argumentList></action>"
                + "<action><name>GetTransportInfo</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("CurrentTransportState", "out", "TransportState")
                + arg("CurrentTransportStatus", "out", "TransportStatus")
                + arg("CurrentSpeed", "out", "TransportPlaySpeed")
                + "</argumentList></action>"
                + "<action><name>GetPositionInfo</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("Track", "out", "CurrentTrack")
                + arg("TrackDuration", "out", "CurrentTrackDuration")
                + arg("TrackMetaData", "out", "CurrentTrackMetaData")
                + arg("TrackURI", "out", "CurrentTrackURI")
                + arg("RelTime", "out", "RelativeTimePosition")
                + arg("AbsTime", "out", "AbsoluteTimePosition")
                + arg("RelCount", "out", "RelativeCounterPosition")
                + arg("AbsCount", "out", "AbsoluteCounterPosition")
                + "</argumentList></action>"
                + "<action><name>GetMediaInfo</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("NrTracks", "out", "NumberOfTracks")
                + arg("MediaDuration", "out", "CurrentMediaDuration")
                + arg("CurrentURI", "out", "AVTransportURI")
                + arg("CurrentURIMetaData", "out", "AVTransportURIMetaData")
                + arg("NextURI", "out", "NextAVTransportURI")
                + arg("NextURIMetaData", "out", "NextAVTransportURIMetaData")
                + arg("PlayMedium", "out", "PlaybackStorageMedium")
                + arg("RecordMedium", "out", "RecordStorageMedium")
                + arg("WriteStatus", "out", "RecordMediumWriteStatus")
                + "</argumentList></action>"
                + "<action><name>GetCurrentTransportActions</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("Actions", "out", "CurrentTransportActions")
                + "</argumentList></action>"
                + "</actionList>"
                + "<serviceStateTable>"
                + stateVar("A_ARG_TYPE_InstanceID", "ui4")
                + stateVar("AVTransportURI", "string")
                + stateVar("AVTransportURIMetaData", "string")
                + stateVar("NextAVTransportURI", "string")
                + stateVar("NextAVTransportURIMetaData", "string")
                + stateVar("TransportState", "string")
                + stateVar("TransportStatus", "string")
                + stateVar("TransportPlaySpeed", "string")
                + stateVar("A_ARG_TYPE_SeekMode", "string")
                + stateVar("A_ARG_TYPE_SeekTarget", "string")
                + stateVar("CurrentTrack", "ui4")
                + stateVar("NumberOfTracks", "ui4")
                + stateVar("CurrentTrackDuration", "string")
                + stateVar("CurrentMediaDuration", "string")
                + stateVar("CurrentTrackMetaData", "string")
                + stateVar("CurrentTrackURI", "string")
                + stateVar("RelativeTimePosition", "string")
                + stateVar("AbsoluteTimePosition", "string")
                + stateVar("RelativeCounterPosition", "i4")
                + stateVar("AbsoluteCounterPosition", "i4")
                + stateVar("PlaybackStorageMedium", "string")
                + stateVar("RecordStorageMedium", "string")
                + stateVar("RecordMediumWriteStatus", "string")
                + stateVar("CurrentTransportActions", "string")
                + "</serviceStateTable></scpd>";
    }

    private String buildRenderingControlScpd() {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?><scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion>"
                + "<actionList>"
                + "<action><name>GetVolume</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("Channel", "in", "A_ARG_TYPE_Channel")
                + arg("CurrentVolume", "out", "Volume")
                + "</argumentList></action>"
                + "<action><name>SetVolume</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("Channel", "in", "A_ARG_TYPE_Channel")
                + arg("DesiredVolume", "in", "Volume")
                + "</argumentList></action>"
                + "<action><name>GetMute</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("Channel", "in", "A_ARG_TYPE_Channel")
                + arg("CurrentMute", "out", "Mute")
                + "</argumentList></action>"
                + "<action><name>SetMute</name><argumentList>"
                + arg("InstanceID", "in", "A_ARG_TYPE_InstanceID")
                + arg("Channel", "in", "A_ARG_TYPE_Channel")
                + arg("DesiredMute", "in", "Mute")
                + "</argumentList></action>"
                + "</actionList>"
                + "<serviceStateTable>"
                + stateVar("A_ARG_TYPE_InstanceID", "ui4")
                + stateVar("A_ARG_TYPE_Channel", "string")
                + stateVar("Volume", "ui2")
                + stateVar("Mute", "boolean")
                + "</serviceStateTable></scpd>";
    }

    private String buildConnectionManagerScpd() {
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?><scpd xmlns=\"urn:schemas-upnp-org:service-1-0\">"
                + "<specVersion><major>1</major><minor>0</minor></specVersion>"
                + "<actionList>"
                + "<action><name>GetProtocolInfo</name><argumentList>"
                + arg("Source", "out", "SourceProtocolInfo")
                + arg("Sink", "out", "SinkProtocolInfo")
                + "</argumentList></action>"
                + "<action><name>GetCurrentConnectionIDs</name><argumentList>"
                + arg("ConnectionIDs", "out", "CurrentConnectionIDs")
                + "</argumentList></action>"
                + "</actionList>"
                + "<serviceStateTable>"
                + stateVar("SourceProtocolInfo", "string")
                + stateVar("SinkProtocolInfo", "string")
                + stateVar("CurrentConnectionIDs", "string")
                + "</serviceStateTable></scpd>";
    }
}
