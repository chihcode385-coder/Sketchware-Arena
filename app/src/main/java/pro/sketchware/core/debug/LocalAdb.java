package pro.sketchware.core.debug;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.provider.Settings;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.util.Collections;

/**
 * ADB on this phone without Wi-Fi.
 * <p>
 * Once Wireless debugging has connected to this phone, the app asks adbd to also listen on TCP port 5555
 * (the same as {@code adb tcpip 5555}). adbd listens on every interface, including the loopback one
 * (127.0.0.1), which exists without any network — so the app keeps reaching adbd from inside the phone with
 * Wi-Fi off, until the phone restarts. The app also grants itself WRITE_SECURE_SETTINGS over that connection,
 * so it can turn Wireless debugging (and USB debugging, which keeps adbd running) back on by itself.
 */
public final class LocalAdb {
    public static final String HOST = "127.0.0.1";
    public static final int PORT = 5555;
    private static final String PREFS = "local_adb";
    private static final String ENABLED = "enabled";
    private static final String SELF_GUID = "self_guid";
    private static final String FAILED_UNTIL = "failed_until";

    private LocalAdb() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isEnabled(Context context) {
        return prefs(context).getBoolean(ENABLED, true);
    }

    public static void setEnabled(Context context, boolean enabled) {
        prefs(context).edit().putBoolean(ENABLED, enabled).remove(FAILED_UNTIL).apply();
    }

    /** adbd refused port 5555 (e.g. some MIUI builds): don't restart it again for a day. */
    static boolean recentlyFailed(Context context) {
        return System.currentTimeMillis() < prefs(context).getLong(FAILED_UNTIL, 0);
    }

    static void markFailed(Context context) {
        prefs(context).edit().putLong(FAILED_UNTIL, System.currentTimeMillis() + 24L * 60 * 60 * 1000).apply();
    }

    static void clearFailed(Context context) {
        prefs(context).edit().remove(FAILED_UNTIL).apply();
    }

    static void rememberSelf(Context context, String guid) {
        if (guid != null && !guid.trim().isEmpty()) prefs(context).edit().putString(SELF_GUID, guid.trim()).apply();
    }

    public static boolean isLocal(RemoteEndpoint endpoint) {
        return endpoint != null && HOST.equals(endpoint.host) && endpoint.port == PORT;
    }

    /** True when the target is this phone (its Wi-Fi address, the loopback address, or its remembered GUID). */
    public static boolean isSelf(Context context, RemoteDeviceTarget target) {
        if (target == null) return false;
        if (HOST.equals(target.host) || "localhost".equals(target.host)) return true;
        String self = prefs(context).getString(SELF_GUID, "");
        if (!self.isEmpty() && self.equals(target.guid)) return true;
        return isLocalAddress(target.host);
    }

    static boolean isLocalAddress(String host) {
        if (host == null || host.isEmpty()) return false;
        String wanted = strip(host);
        if (wanted.equals(HOST) || wanted.equals("::1")) return true;
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                for (InetAddress address : Collections.list(network.getInetAddresses())) {
                    if (strip(address.getHostAddress()).equalsIgnoreCase(wanted)) return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    private static String strip(String address) {
        if (address == null) return "";
        int scope = address.indexOf('%');
        return scope < 0 ? address : address.substring(0, scope);
    }

    /** Is adbd listening on 127.0.0.1:5555? (network I/O: not on the main thread) */
    public static boolean isPortOpen() {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(HOST, PORT), 600);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean hasSecureSettings(Context context) {
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    public static boolean isWifiConnected(Context context) {
        try {
            ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
            if (manager == null) return false;
            for (Network network : manager.getAllNetworks()) {
                NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
                if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) return true;
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static boolean isWifiDebuggingOn(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), "adb_wifi_enabled", 0) == 1;
    }

    /** Turns Wireless debugging on (needs WRITE_SECURE_SETTINGS and Wi-Fi). Returns true if it was switched on now. */
    public static boolean enableWifiDebugging(Context context) {
        if (!hasSecureSettings(context) || !isWifiConnected(context) || isWifiDebuggingOn(context)) return false;
        try {
            return Settings.Global.putInt(context.getContentResolver(), "adb_wifi_enabled", 1);
        } catch (Exception e) {
            return false;
        }
    }
}
