package pro.sketchware.devtools;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.R;
import pro.sketchware.deviceagent.PhoneAgentDevice;

/**
 * Sketchware Arena — Dev Tools → Test conditions: phone-wide settings a developer flips to see how an app behaves for
 * other people (dark mode, font size, display size, RTL, layout bounds, taps, animations, GPU overdraw / profile).
 * They are shell settings ({@code settings}, {@code cmd uimode}, {@code wm density}, {@code setprop}), run through
 * Shizuku or Wireless debugging. The first change of each one remembers the phone's own value, so "Reset" puts
 * everything back.
 */
final class TestConditions {

    static final String PREFS = "devtools_conditions";
    private static final String ORIGINAL = "orig_";
    private static final String CHANNEL = "devtools_conditions";
    private static final int NOTIFICATION_ID = 0x5D7002;
    /** IActivityManager SYSPROPS_TRANSACTION: running apps read the debug.* properties again (layout bounds, GPU). */
    private static final String POKE = "service call activity 1599295570 >/dev/null 2>&1";

    static final String NIGHT = "night", FONT = "font", DENSITY = "density", RTL = "rtl", BOUNDS = "bounds",
            TOUCHES = "touches", POINTER = "pointer", ANIM = "anim", OVERDRAW = "overdraw", PROFILE = "profile";
    static final String[] ALL = {NIGHT, FONT, DENSITY, RTL, BOUNDS, TOUCHES, POINTER, ANIM, OVERDRAW, PROFILE};

    /** The phone's current state. */
    static final class State {
        boolean night;
        float fontScale = 1f;
        int physicalDensity;
        /** 0 = none */
        int overrideDensity;
        boolean rtl, bounds, touches, pointer, overdraw, profile;
        float animScale = 1f;
        /** raw values, for remembering the originals */
        final Map<String, String> raw = new HashMap<>();
    }

    private TestConditions() {
    }

    private static final Pattern PHYSICAL = Pattern.compile("Physical density:\\s*(\\d+)");
    private static final Pattern OVERRIDE = Pattern.compile("Override density:\\s*(\\d+)");

    /** Background thread. */
    static State read(PhoneAgentDevice.Shell shell) throws IOException {
        String out = shell.run("echo \"night=$(cmd uimode night 2>/dev/null)\"; "
                + "echo \"font=$(settings get system font_scale)\"; "
                + "echo \"density=$(wm density | tr '\\n' ' ')\"; "
                + "echo \"rtl=$(settings get global debug.force_rtl)\"; "
                + "echo \"bounds=$(getprop debug.layout)\"; "
                + "echo \"touches=$(settings get system show_touches)\"; "
                + "echo \"pointer=$(settings get system pointer_location)\"; "
                + "echo \"anim=$(settings get global animator_duration_scale)\"; "
                + "echo \"overdraw=$(getprop debug.hwui.overdraw)\"; "
                + "echo \"profile=$(getprop debug.hwui.profile)\"", 20);
        State s = new State();
        for (String line : out.split("\n")) {
            int eq = line.indexOf('=');
            if (eq <= 0) continue;
            String key = line.substring(0, eq).trim(), value = line.substring(eq + 1).trim();
            s.raw.put(key, value);
            switch (key) {
                case NIGHT -> {
                    String v = value.toLowerCase(Locale.ROOT);
                    s.night = v.contains("yes");
                    s.raw.put(NIGHT, v.contains("auto") ? "auto" : s.night ? "yes" : "no");
                }
                case FONT -> s.fontScale = parseFloat(value, 1f);
                case DENSITY -> {
                    Matcher p = PHYSICAL.matcher(value);
                    if (p.find()) s.physicalDensity = Integer.parseInt(p.group(1));
                    Matcher o = OVERRIDE.matcher(value);
                    s.overrideDensity = o.find() ? Integer.parseInt(o.group(1)) : 0;
                    s.raw.put(DENSITY, s.overrideDensity > 0 ? String.valueOf(s.overrideDensity) : "reset");
                }
                case RTL -> s.rtl = "1".equals(value);
                case BOUNDS -> s.bounds = "true".equals(value);
                case TOUCHES -> s.touches = "1".equals(value);
                case POINTER -> s.pointer = "1".equals(value);
                case ANIM -> s.animScale = parseFloat(value, 1f);
                case OVERDRAW -> s.overdraw = "show".equals(value);
                case PROFILE -> s.profile = value.contains("bars") || "true".equals(value);
                default -> {
                }
            }
        }
        if (s.physicalDensity == 0) {
            s.physicalDensity = Math.round(android.content.res.Resources.getSystem().getDisplayMetrics().densityDpi);
        }
        return s;
    }

    private static float parseFloat(String v, float fallback) {
        try {
            return Float.parseFloat(v);
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String fmt(float f) {
        return f == Math.round(f) ? String.format(Locale.ROOT, "%.1f", f) : String.valueOf(f);
    }

    /** The shell command that sets one condition to a value (as stored in the originals). */
    static String command(String key, String value) {
        boolean on = "1".equals(value) || "true".equals(value) || "yes".equals(value) || "show".equals(value)
                || value.contains("bars");
        return switch (key) {
            case NIGHT -> "cmd uimode night " + (value.contains("auto") ? "auto" : on ? "yes" : "no");
            case FONT -> "settings put system font_scale " + (value.equals("null") || value.isEmpty() ? "1.0" : value);
            case DENSITY -> value.equals("reset") || value.isEmpty() || value.equals("0") ? "wm density reset" : "wm density " + value;
            case RTL -> "settings put global debug.force_rtl " + (on ? 1 : 0) + "; setprop debug.force_rtl " + (on ? 1 : 0);
            case BOUNDS -> "setprop debug.layout " + (on ? "true" : "false") + "; " + POKE;
            case TOUCHES -> "settings put system show_touches " + (on ? 1 : 0);
            case POINTER -> "settings put system pointer_location " + (on ? 1 : 0);
            case ANIM -> {
                String scale = value.equals("null") || value.isEmpty() ? "1.0" : value;
                yield "settings put global window_animation_scale " + scale + "; settings put global transition_animation_scale "
                        + scale + "; settings put global animator_duration_scale " + scale;
            }
            case OVERDRAW -> "setprop debug.hwui.overdraw " + (on ? "show" : "false") + "; " + POKE;
            case PROFILE -> "setprop debug.hwui.profile " + (on ? "visual_bars" : "false") + "; " + POKE;
            default -> "true";
        };
    }

    /** Value strings for {@link #command} */
    static String bool(boolean on) {
        return on ? "1" : "0";
    }

    static String scale(float f) {
        return fmt(f);
    }

    /**
     * Sets a condition; the phone's own value is remembered the first time. Background thread.
     */
    static void apply(Context context, PhoneAgentDevice.Shell shell, State current, String key, String value) throws IOException {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!prefs.contains(ORIGINAL + key)) {
            String original = current.raw.get(key);
            if (original == null) original = "";
            prefs.edit().putString(ORIGINAL + key, original).apply();
        }
        shell.run(command(key, value), 20);
        updateNotification(context);
    }

    /** Conditions changed by Sketchware that aren't back to the phone's own values. */
    static int changedCount(Context context) {
        int n = 0;
        for (String key : context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getAll().keySet()) {
            if (key.startsWith(ORIGINAL)) n++;
        }
        return n;
    }

    /** Everything back to the phone's own values. Background thread. */
    static void resetAll(Context context, PhoneAgentDevice.Shell shell) throws IOException {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        StringBuilder script = new StringBuilder();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            if (!e.getKey().startsWith(ORIGINAL)) continue;
            String key = e.getKey().substring(ORIGINAL.length());
            String value = String.valueOf(e.getValue());
            if (key.equals(NIGHT) && value.isEmpty()) value = "no";
            if (script.length() > 0) script.append("; ");
            script.append(command(key, value));
        }
        if (script.length() > 0) shell.run(script.toString(), 30);
        prefs.edit().clear().apply();
        updateNotification(context);
    }

    /** "Test conditions are on — Reset" while anything is changed, so they aren't forgotten. */
    static void updateNotification(Context context) {
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return;
        int changed = changedCount(context);
        if (changed == 0) {
            manager.cancel(NOTIFICATION_ID);
            return;
        }
        if (Build.VERSION.SDK_INT >= 26 && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, context.getString(R.string.devtools_conditions_channel),
                    NotificationManager.IMPORTANCE_LOW));
        }
        PendingIntent open = PendingIntent.getActivity(context, 3, new Intent(context, TestConditionsActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent reset = PendingIntent.getBroadcast(context, 4, new Intent(context, TestConditionsResetReceiver.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            manager.notify(NOTIFICATION_ID, new NotificationCompat.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_mtrl_build)
                    .setContentTitle(context.getString(R.string.devtools_conditions_on, changed))
                    .setContentText(context.getString(R.string.devtools_conditions_on_text))
                    .setContentIntent(open)
                    .setOngoing(true)
                    .setPriority(NotificationCompat.PRIORITY_LOW)
                    .addAction(0, context.getString(R.string.devtools_conditions_reset), reset)
                    .build());
        } catch (SecurityException ignored) {
            // no notification permission
        }
    }

    @Nullable
    static String shellName(@Nullable PhoneAgentDevice.Shell shell) {
        return shell == null ? null : shell.name();
    }
}
