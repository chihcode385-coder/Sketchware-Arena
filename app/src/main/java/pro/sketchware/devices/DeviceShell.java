package pro.sketchware.devices;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Shell commands of the Device Manager and parsers of their output (pure Java, tested on the JVM): device info,
 * quick settings, installed apps, directory listings.
 */
public final class DeviceShell {

    private DeviceShell() {
    }

    /** A single-quoted shell word. */
    public static String quote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    // ------------------------------------------------------------------ device info

    public static final String INFO_COMMAND = String.join("; ",
            "echo \"manufacturer=$(getprop ro.product.manufacturer)\"",
            "echo \"model=$(getprop ro.product.model)\"",
            "echo \"device=$(getprop ro.product.device)\"",
            "echo \"release=$(getprop ro.build.version.release)\"",
            "echo \"sdk=$(getprop ro.build.version.sdk)\"",
            "echo \"patch=$(getprop ro.build.version.security_patch)\"",
            "echo \"abis=$(getprop ro.product.cpu.abilist)\"",
            "echo \"build=$(getprop ro.build.display.id)\"",
            "echo \"size=$(wm size 2>/dev/null | tr '\\n' ';')\"",
            "echo \"density=$(wm density 2>/dev/null | tr '\\n' ';')\"",
            "echo \"battery=$(dumpsys battery 2>/dev/null | tr -s ' ' | tr '\\n' ';')\"",
            "echo \"mem=$(grep -E 'MemTotal|MemAvailable' /proc/meminfo | tr -s ' ' | tr '\\n' ';')\"",
            "echo \"storage=$(df -k /data 2>/dev/null | tail -n 1 | tr -s ' ')\"",
            "echo \"uptime=$(cut -d' ' -f1 /proc/uptime)\"",
            "echo \"locale=$(getprop persist.sys.locale)\"");

    /** key=value lines → map. */
    public static Map<String, String> keyValues(String output) {
        Map<String, String> map = new LinkedHashMap<>();
        for (String line : output.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            map.put(line.substring(0, eq).trim(), line.substring(eq + 1).trim());
        }
        return map;
    }

    /** One info row: a label and its value. */
    public static final class Row {
        public final String label, value;

        Row(String label, String value) {
            this.label = label;
            this.value = value;
        }
    }

    public static List<Row> infoRows(Map<String, String> v) {
        List<Row> rows = new ArrayList<>();
        String model = (cap(v.get("manufacturer")) + " " + nz(v.get("model"))).trim();
        if (!nz(v.get("device")).isEmpty()) model += " (" + v.get("device") + ")";
        add(rows, "Device", model);
        String android = nz(v.get("release"));
        if (!nz(v.get("sdk")).isEmpty()) android += (android.isEmpty() ? "" : " ") + "(API " + v.get("sdk") + ")";
        add(rows, "Android", android);
        add(rows, "Security patch", v.get("patch"));
        add(rows, "CPU ABIs", nz(v.get("abis")).replace(",", ", "));
        add(rows, "Screen", screen(nz(v.get("size")), nz(v.get("density"))));
        add(rows, "Battery", battery(nz(v.get("battery"))));
        add(rows, "Memory", memory(nz(v.get("mem"))));
        add(rows, "Storage", storage(nz(v.get("storage"))));
        add(rows, "Language", v.get("locale"));
        add(rows, "Up for", uptime(nz(v.get("uptime"))));
        add(rows, "Build", v.get("build"));
        return rows;
    }

    private static void add(List<Row> rows, String label, String value) {
        if (value != null && !value.trim().isEmpty()) rows.add(new Row(label, value.trim()));
    }

    static String screen(String size, String density) {
        String physical = find(size, "Physical size:\\s*(\\d+x\\d+)");
        String override = find(size, "Override size:\\s*(\\d+x\\d+)");
        String dpi = find(density, "Physical density:\\s*(\\d+)");
        String dpiOverride = find(density, "Override density:\\s*(\\d+)");
        if (physical == null) return "";
        StringBuilder sb = new StringBuilder(physical.replace('x', '×'));
        if (dpi != null) sb.append(", ").append(dpi).append(" dpi");
        if (override != null || dpiOverride != null) {
            sb.append(" (changed to ");
            if (override != null) sb.append(override.replace('x', '×'));
            if (override != null && dpiOverride != null) sb.append(", ");
            if (dpiOverride != null) sb.append(dpiOverride).append(" dpi");
            sb.append(')');
        }
        return sb.toString();
    }

    static String battery(String dump) {
        String level = find(dump, "(?:^|;)\\s*level:\\s*(\\d+)");
        if (level == null) return "";
        String status = find(dump, "(?:^|;)\\s*status:\\s*(\\d+)");
        String temp = find(dump, "(?:^|;)\\s*temperature:\\s*(\\d+)");
        StringBuilder sb = new StringBuilder(level).append('%');
        if (status != null) {
            switch (status) {
                case "2" -> sb.append(", charging");
                case "3" -> sb.append(", on battery");
                case "4" -> sb.append(", not charging");
                case "5" -> sb.append(", full");
                default -> {
                }
            }
        }
        if (temp != null) sb.append(String.format(Locale.US, ", %.1f °C", Integer.parseInt(temp) / 10.0));
        return sb.toString();
    }

    static String memory(String mem) {
        String total = find(mem, "MemTotal:\\s*(\\d+)");
        String available = find(mem, "MemAvailable:\\s*(\\d+)");
        if (total == null) return "";
        String t = gb(Long.parseLong(total) * 1024);
        return available == null ? t : gb(Long.parseLong(available) * 1024) + " free of " + t;
    }

    static String storage(String df) {
        // "/dev/block/dm-6 115234567 53234567 61234567 47% /data"
        String[] p = df.trim().split("\\s+");
        if (p.length < 4) return "";
        try {
            long total = Long.parseLong(p[1]) * 1024;
            long free = Long.parseLong(p[3]) * 1024;
            return gb(free) + " free of " + gb(total);
        } catch (NumberFormatException e) {
            return "";
        }
    }

    static String uptime(String seconds) {
        try {
            long s = (long) Double.parseDouble(seconds);
            long days = s / 86400, hours = s % 86400 / 3600, minutes = s % 3600 / 60;
            if (days > 0) return days + " d " + hours + " h";
            if (hours > 0) return hours + " h " + minutes + " min";
            return minutes + " min";
        } catch (NumberFormatException e) {
            return "";
        }
    }

    public static String gb(long bytes) {
        if (bytes >= 1L << 30) return String.format(Locale.US, "%.1f GB", bytes / (double) (1L << 30));
        if (bytes >= 1L << 20) return String.format(Locale.US, "%.0f MB", bytes / (double) (1L << 20));
        if (bytes >= 1L << 10) return String.format(Locale.US, "%.0f KB", bytes / (double) (1L << 10));
        return bytes + " B";
    }

    // ------------------------------------------------------------------ quick settings

    public static final String SETTINGS_COMMAND = String.join("; ",
            "echo \"night=$(cmd uimode night 2>/dev/null)\"",
            "echo \"font=$(settings get system font_scale)\"",
            "echo \"anim=$(settings get global animator_duration_scale)\"",
            "echo \"touches=$(settings get system show_touches)\"",
            "echo \"bounds=$(getprop debug.layout)\"",
            "echo \"density=$(wm density 2>/dev/null | tr '\\n' ';')\"",
            "echo \"stayon=$(settings get global stay_on_while_plugged_in)\"",
            "echo \"sdk=$(getprop ro.build.version.sdk)\"");

    /** The state of the quick settings. */
    public static final class Settings {
        /** "yes" / "no" / "auto" / "" (unknown) */
        public String night = "";
        public float fontScale = 1f;
        public boolean animationsOff;
        public boolean showTouches;
        public boolean layoutBounds;
        /** 0 = not changed */
        public int densityOverride;
        public int density;
        public boolean stayAwake;
        public int sdk;
    }

    public static Settings parseSettings(String output) {
        Map<String, String> v = keyValues(output);
        Settings s = new Settings();
        String night = nz(v.get("night")).toLowerCase(Locale.US);
        String mode = find(night, "night mode:\\s*(\\w+)");
        s.night = mode == null ? "" : mode;
        s.fontScale = parseFloat(v.get("font"), 1f);
        String anim = nz(v.get("anim"));
        s.animationsOff = anim.equals("0") || anim.equals("0.0");
        s.showTouches = nz(v.get("touches")).equals("1");
        s.layoutBounds = nz(v.get("bounds")).equals("true");
        String d = find(nz(v.get("density")), "Physical density:\\s*(\\d+)");
        String o = find(nz(v.get("density")), "Override density:\\s*(\\d+)");
        s.density = d == null ? 0 : Integer.parseInt(d);
        s.densityOverride = o == null ? 0 : Integer.parseInt(o);
        String stay = nz(v.get("stayon"));
        s.stayAwake = !stay.isEmpty() && !stay.equals("0") && !stay.equals("null");
        try {
            s.sdk = Integer.parseInt(nz(v.get("sdk")));
        } catch (NumberFormatException ignored) {
        }
        return s;
    }

    public static String nightCommand(String mode) {
        return "cmd uimode night " + (mode.equals("yes") || mode.equals("no") || mode.equals("auto") ? mode : "auto");
    }

    public static String fontScaleCommand(float scale) {
        return "settings put system font_scale " + String.format(Locale.US, "%.2f", scale);
    }

    public static String animationsCommand(boolean off) {
        String v = off ? "0" : "1";
        return "settings put global window_animation_scale " + v + "; settings put global transition_animation_scale " + v
                + "; settings put global animator_duration_scale " + v;
    }

    public static String showTouchesCommand(boolean on) {
        return "settings put system show_touches " + (on ? 1 : 0);
    }

    /** Layout bounds: the property, then poke the running apps to redraw (like the developer option). */
    public static String layoutBoundsCommand(boolean on) {
        return "setprop debug.layout " + on + "; service call activity 1599295570 > /dev/null 2>&1; true";
    }

    public static String densityCommand(int dpi) {
        return dpi <= 0 ? "wm density reset" : "wm density " + dpi;
    }

    public static String stayAwakeCommand(boolean on) {
        return "svc power stayon " + (on ? "true" : "false");
    }

    /** Android 13+: the language of one app. Empty = follow the system. */
    public static String appLocaleCommand(String packageName, int user, String locales) {
        return "cmd locale set-app-locales " + packageName + " --user " + user + " --locales " + quote(locales);
    }

    // ------------------------------------------------------------------ apps

    public static List<String> parsePackages(String output) {
        List<String> list = new ArrayList<>();
        for (String line : output.split("\n")) {
            line = line.trim();
            if (!line.startsWith("package:")) continue;
            String p = line.substring("package:".length());
            int space = p.indexOf(' ');
            if (space > 0) p = p.substring(0, space);
            if (p.matches("[A-Za-z0-9_.]+")) list.add(p);
        }
        Collections.sort(list);
        return list;
    }

    /** {@code pm path} → the base APK (the first path, "base.apk" preferred). */
    public static String baseApk(String output) {
        String first = null;
        for (String line : output.split("\n")) {
            line = line.trim();
            if (!line.startsWith("package:")) continue;
            String path = line.substring("package:".length()).trim();
            if (path.endsWith("/base.apk")) return path;
            if (first == null) first = path;
        }
        return first;
    }

    public static int countApks(String output) {
        int n = 0;
        for (String line : output.split("\n")) if (line.trim().startsWith("package:")) n++;
        return n;
    }

    public static String appInfoCommand(String packageName) {
        return "dumpsys package " + packageName + " | grep -E 'versionName=|versionCode=|firstInstallTime=|lastUpdateTime=|dataDir=|pkgFlags=' | head -n 12; "
                + "du -sk /data/data/" + packageName + " 2>/dev/null | cut -f1";
    }

    public static List<Row> appInfoRows(String output) {
        List<Row> rows = new ArrayList<>();
        add(rows, "Version", find(output, "versionName=(\\S+)"));
        add(rows, "Version code", find(output, "versionCode=(\\d+)"));
        add(rows, "Min SDK", find(output, "minSdk=(\\d+)"));
        add(rows, "Target SDK", find(output, "targetSdk=(\\d+)"));
        add(rows, "Installed", find(output, "firstInstallTime=([^\\n]+)"));
        add(rows, "Updated", find(output, "lastUpdateTime=([^\\n]+)"));
        add(rows, "Data folder", find(output, "dataDir=(\\S+)"));
        String flags = find(output, "pkgFlags=\\[([^\\]]*)\\]");
        if (flags != null) add(rows, "Debuggable", flags.contains("DEBUGGABLE") ? "yes" : "no");
        return rows;
    }

    // ------------------------------------------------------------------ files

    /** An entry of a directory listing. */
    public static final class Entry {
        public final String name;
        public final boolean directory, link;
        public final String linkTarget;
        public final long size;
        public final String date;
        public final String permissions;

        Entry(String name, boolean directory, boolean link, String linkTarget, long size, String date, String permissions) {
            this.name = name;
            this.directory = directory;
            this.link = link;
            this.linkTarget = linkTarget;
            this.size = size;
            this.date = date;
            this.permissions = permissions;
        }
    }

    /** The result of a listing: the entries, plus what ls complained about (permission denied...). */
    public static final class Listing {
        public final List<Entry> entries = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
    }

    private static final Pattern LS = Pattern.compile(
            "^([-dlcbps][-rwxsStT]{9})[.+@]?\\s+\\d+\\s+\\S+\\s+\\S+\\s+(\\d+|\\d+,\\s*\\d+)\\s+(\\d{4}-\\d{2}-\\d{2}\\s+\\d{2}:\\d{2})\\s(.+)$");

    /** {@code ls -la} of toybox (Android 6+). Directories first, then by name. */
    public static Listing parseLs(String output) {
        Listing listing = new Listing();
        for (String raw : output.split("\n")) {
            String line = raw.endsWith("\r") ? raw.substring(0, raw.length() - 1) : raw;
            if (line.isEmpty() || line.startsWith("total ")) continue;
            Matcher m = LS.matcher(line);
            if (!m.matches()) {
                listing.errors.add(line.trim());
                continue;
            }
            String perms = m.group(1);
            String name = m.group(4);
            boolean link = perms.charAt(0) == 'l';
            String target = null;
            if (link) {
                int arrow = name.indexOf(" -> ");
                if (arrow >= 0) {
                    target = name.substring(arrow + 4);
                    name = name.substring(0, arrow);
                }
            }
            if (name.equals(".") || name.equals("..")) continue;
            long size = 0;
            try {
                size = Long.parseLong(m.group(2));
            } catch (NumberFormatException ignored) {
            }
            boolean dir = perms.charAt(0) == 'd' || (link && target != null && !target.contains("."));
            listing.entries.add(new Entry(name, dir, link, target, size, m.group(3), perms));
        }
        listing.entries.sort((a, b) -> a.directory != b.directory ? (a.directory ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
        return listing;
    }

    /** {@code parent/child} without double slashes; parent "" = the starting folder. */
    public static String join(String parent, String child) {
        if (parent.isEmpty()) return child;
        return parent.endsWith("/") ? parent + child : parent + "/" + child;
    }

    public static String parent(String path) {
        if (path.isEmpty() || path.equals("/")) return path;
        String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
        int slash = p.lastIndexOf('/');
        if (slash < 0) return "";
        return slash == 0 ? "/" : p.substring(0, slash);
    }

    /**
     * Wraps a command for the app's private files: {@code run-as} runs it as the app (debuggable apps only),
     * in its data folder.
     */
    public static String asApp(String packageName, String command) {
        return "run-as " + packageName + " sh -c " + quote(command);
    }

    // ------------------------------------------------------------------ helpers

    private static String find(String text, String regex) {
        if (text == null) return null;
        Matcher m = Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.MULTILINE).matcher(text);
        return m.find() ? m.group(1).trim() : null;
    }

    private static String nz(String s) {
        return s == null ? "" : s.trim();
    }

    private static String cap(String s) {
        s = nz(s);
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    private static float parseFloat(String s, float fallback) {
        try {
            return Float.parseFloat(nz(s));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
