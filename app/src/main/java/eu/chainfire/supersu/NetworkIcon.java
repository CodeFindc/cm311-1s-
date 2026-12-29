package eu.chainfire.supersu;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;

/**
 * Lightweight 24x24 vector network status drawable matching RailIcon's stroke grid.
 * Renders live Wi-Fi signal strength (1-3 bars), wired Ethernet LAN plug, or disconnected state.
 */
final class NetworkIcon extends Drawable {

    static final int TYPE_NONE = 0;
    static final int TYPE_WIFI = 1;
    static final int TYPE_ETHERNET = 2;

    static final class Status {
        final int type;
        final int level; // 1..3 for Wi-Fi, 3 for Ethernet, 0 for none
        final String label;

        Status(int type, int level, String label) {
            this.type = type;
            this.level = level;
            this.label = label;
        }

        boolean isConnected() {
            return type != TYPE_NONE;
        }

        @Override
        public boolean equals(Object o) {
            if (!(o instanceof Status)) return false;
            Status s = (Status) o;
            return type == s.type && level == s.level;
        }

        @Override
        public int hashCode() {
            return type * 31 + level;
        }
    }

    private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int size;
    private int type = TYPE_NONE;
    private int level = 0;
    private int activeColor = Color.WHITE;
    private int dimColor = 0x48FFFFFF;

    NetworkIcon(int sizePx, int color) {
        this.size = sizePx;
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(2.0f);
        stroke.setStrokeCap(Paint.Cap.ROUND);
        stroke.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
        setTintColor(color);
    }

    void setTintColor(int color) {
        this.activeColor = color;
        int alpha = Math.round(Color.alpha(color) * 0.28f);
        this.dimColor = Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
        invalidateSelf();
    }

    void update(Status status, int color) {
        int nextType = status != null ? status.type : TYPE_NONE;
        int nextLevel = status != null ? status.level : 0;
        if (this.type == nextType && this.level == nextLevel && this.activeColor == color) {
            return;
        }
        this.type = nextType;
        this.level = nextLevel;
        setTintColor(color);
    }

    @Override
    public int getIntrinsicWidth() { return size; }

    @Override
    public int getIntrinsicHeight() { return size; }

    @Override
    public void setAlpha(int alpha) {
        stroke.setAlpha(alpha);
        fill.setAlpha(alpha);
    }

    @Override
    public void setColorFilter(ColorFilter colorFilter) {
        stroke.setColorFilter(colorFilter);
        fill.setColorFilter(colorFilter);
    }

    @Override
    public int getOpacity() { return PixelFormat.TRANSLUCENT; }

    @Override
    public void draw(Canvas c) {
        c.save();
        c.translate(getBounds().left, getBounds().top);
        c.scale(getBounds().width() / 24f, getBounds().height() / 24f);

        if (type == TYPE_ETHERNET) {
            // Minimalist wired LAN / Ethernet topology icon (top port + bus + two bottom ports)
            stroke.setColor(activeColor);
            // Top node (router / uplink)
            c.drawRoundRect(8.5f, 3f, 15.5f, 8.5f, 1.8f, 1.8f, stroke);
            // Vertical trunk + horizontal bus
            c.drawLine(12f, 8.5f, 12f, 12.5f, stroke);
            c.drawLine(5.5f, 12.5f, 18.5f, 12.5f, stroke);
            // Left & right branches
            c.drawLine(6.5f, 12.5f, 6.5f, 15.5f, stroke);
            c.drawLine(17.5f, 12.5f, 17.5f, 15.5f, stroke);
            // Bottom endpoints
            c.drawRoundRect(3.2f, 15.5f, 9.8f, 20.5f, 1.6f, 1.6f, stroke);
            c.drawRoundRect(14.2f, 15.5f, 20.8f, 20.5f, 1.6f, 1.6f, stroke);
        } else {
            // Wi-Fi 3 arcs + dot centered around (12, 18.5)
            boolean disconnected = (type == TYPE_NONE);
            // Outer arc (bar 3)
            stroke.setColor(!disconnected && level >= 3 ? activeColor : dimColor);
            c.drawArc(1.5f, 4.8f, 22.5f, 25.8f, 228f, 84f, false, stroke);
            // Middle arc (bar 2)
            stroke.setColor(!disconnected && level >= 2 ? activeColor : dimColor);
            c.drawArc(5.2f, 8.5f, 18.8f, 22.1f, 226f, 88f, false, stroke);
            // Inner arc (bar 1)
            stroke.setColor(!disconnected && level >= 1 ? activeColor : dimColor);
            c.drawArc(8.8f, 12.1f, 15.2f, 18.5f, 222f, 96f, false, stroke);
            // Center dot
            fill.setColor(!disconnected && level >= 1 ? activeColor : dimColor);
            c.drawCircle(12f, 18.7f, 1.45f, fill);

            if (disconnected) {
                stroke.setColor(activeColor);
                c.drawLine(4.5f, 4.5f, 19.5f, 19.5f, stroke);
            }
        }
        c.restore();
    }

    static Status queryStatus(Context ctx) {
        if (ctx == null) return new Status(TYPE_NONE, 0, "未连接网络");
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    Network active = cm.getActiveNetwork();
                    if (active != null) {
                        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                        if (caps != null) {
                            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                                return new Status(TYPE_ETHERNET, 3, "有线网络");
                            }
                            if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                                int bars = readWifiBars(ctx);
                                return new Status(TYPE_WIFI, bars, "Wi-Fi");
                            }
                        }
                    }
                } else {
                    NetworkInfo info = cm.getActiveNetworkInfo();
                    if (info != null && info.isConnected()) {
                        if (info.getType() == ConnectivityManager.TYPE_ETHERNET) {
                            return new Status(TYPE_ETHERNET, 3, "有线网络");
                        }
                        if (info.getType() == ConnectivityManager.TYPE_WIFI) {
                            return new Status(TYPE_WIFI, readWifiBars(ctx), "Wi-Fi");
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        // Fallback: if Wi-Fi info has a valid IPv4/link speed, still show Wi-Fi status
        String ip = RootPolicyManager.getLocalIpv4();
        if (ip != null && !ip.startsWith("127.") && !ip.equals("0.0.0.0")) {
            return new Status(TYPE_ETHERNET, 3, "局域网");
        }
        return new Status(TYPE_NONE, 0, "未连接网络");
    }

    private static int readWifiBars(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo info = wm.getConnectionInfo();
                if (info != null) {
                    int lvl = WifiManager.calculateSignalLevel(info.getRssi(), 4);
                    // Map connected Wi-Fi (0..3) to visible bars (1..3) so connected never looks empty
                    return Math.max(1, Math.min(3, lvl == 0 ? 1 : lvl));
                }
            }
        } catch (Exception ignored) {
        }
        return 3;
    }
}
