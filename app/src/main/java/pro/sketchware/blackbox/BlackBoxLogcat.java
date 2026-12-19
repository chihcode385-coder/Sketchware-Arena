package pro.sketchware.blackbox;

import android.app.ActivityManager;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.R;
import pro.sketchware.emulator.LogcatView;

/**
 * Logcat of the apps running in the embedded BlackBox engine. The guest apps run in Sketchware's own stub
 * processes ({@code :p0..:p49}, same UID), so Sketchware may read their log without READ_LOGS. A reader
 * thread keeps the newest lines and catches crashes ("FATAL EXCEPTION" in a guest process), which are
 * announced with a notification that opens the AI crash analysis.
 */
public final class BlackBoxLogcat {

    public static final String EXTRA_SHOW_CRASH = "blackbox_show_crash";
    private static final String CHANNEL = "blackbox_crash";
    private static final int MAX = 8000;
    private static final Pattern PROCESS_LINE = Pattern.compile("Process: ([a-zA-Z0-9_.:]+), PID: (\\d+)");

    private static BlackBoxLogcat instance;

    private final Context app;
    private final Handler handler = new Handler(Looper.getMainLooper());
    // lines and whether they come from a guest app
    private final List<String> lines = new ArrayList<>();
    private final List<Boolean> guest = new ArrayList<>();
    private long firstSeq; // sequence number of lines.get(0)
    private final Set<String> guestPids = new HashSet<>();
    private long pidsReadAt;
    private volatile boolean running;
    @Nullable
    private java.lang.Process logcat;
    // crash being collected
    private long crashStartSeq = -1;
    private String crashPid;
    @Nullable
    private volatile String lastCrash;
    @Nullable
    private volatile String lastCrashPackage;

    private BlackBoxLogcat(Context context) {
        app = context.getApplicationContext();
    }

    public static synchronized BlackBoxLogcat get(Context context) {
        if (instance == null) instance = new BlackBoxLogcat(context);
        return instance;
    }

    @Nullable
    public String lastCrash() {
        return lastCrash;
    }

    @Nullable
    public String lastCrashPackage() {
        return lastCrashPackage;
    }

    /** The last {@code count} lines of the guest apps' log. */
    public String guestLines(int count) {
        StringBuilder sb = new StringBuilder();
        synchronized (lines) {
            List<String> picked = new ArrayList<>();
            for (int i = lines.size() - 1; i >= 0 && picked.size() < count; i--) {
                if (guest.get(i)) picked.add(lines.get(i));
            }
            for (int i = picked.size() - 1; i >= 0; i--) sb.append(picked.get(i)).append('\n');
        }
        return sb.toString();
    }

    /** Starts reading the log (once; keeps running while Sketchware's process lives). */
    public synchronized void start() {
        if (running) return;
        running = true;
        Thread thread = new Thread(this::readLoop, "blackbox-logcat");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (logcat != null) logcat.destroy();
    }

    private void readLoop() {
        while (running) {
            try {
                java.lang.Process p = Runtime.getRuntime().exec(new String[]{"logcat", "-v", "threadtime", "-T", "200"});
                synchronized (this) {
                    logcat = p;
                }
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(p.getInputStream()))) {
                    String line;
                    while (running && (line = reader.readLine()) != null) add(line);
                }
                p.destroy();
            } catch (Exception ignored) {
            }
            if (!running) return;
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private static String pidOf(String line) {
        // threadtime: "MM-DD HH:MM:SS.mmm  PID  TID L Tag: message"
        String[] parts = line.trim().split("\\s+", 4);
        return parts.length > 2 ? parts[2] : "";
    }

    private void refreshPids() {
        long now = System.currentTimeMillis();
        if (now - pidsReadAt < 2000) return;
        pidsReadAt = now;
        Set<String> pids = new HashSet<>();
        try {
            ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            List<ActivityManager.RunningAppProcessInfo> processes = am == null ? null : am.getRunningAppProcesses();
            if (processes != null) {
                String main = app.getPackageName();
                for (ActivityManager.RunningAppProcessInfo info : processes) {
                    if (info.pid == Process.myPid()) continue;
                    String name = info.processName == null ? "" : info.processName;
                    // guest apps: the stub processes (or the guest's own name once the engine renamed them); not :black
                    if (name.equals(main) || name.endsWith(":black")) continue;
                    pids.add(String.valueOf(info.pid));
                }
            }
        } catch (Exception ignored) {
        }
        synchronized (guestPids) {
            guestPids.clear();
            guestPids.addAll(pids);
        }
    }

    private boolean isGuest(String pid) {
        synchronized (guestPids) {
            return guestPids.contains(pid);
        }
    }

    private void add(String line) {
        refreshPids();
        String pid = pidOf(line);
        boolean fromGuest = isGuest(pid);
        if (!fromGuest && line.contains("FATAL EXCEPTION")) {
            // the process may have started after the last pid refresh
            pidsReadAt = 0;
            refreshPids();
            fromGuest = isGuest(pid);
        }
        synchronized (lines) {
            lines.add(line);
            guest.add(fromGuest);
            if (lines.size() > MAX) {
                int extra = lines.size() - MAX;
                lines.subList(0, extra).clear();
                guest.subList(0, extra).clear();
                firstSeq += extra;
            }
            if (fromGuest && line.contains("FATAL EXCEPTION")) {
                crashStartSeq = firstSeq + lines.size() - 1;
                crashPid = pid;
                handler.removeCallbacks(finishCrash);
                handler.postDelayed(finishCrash, 1500);
            }
        }
    }

    private final Runnable finishCrash = () -> {
        StringBuilder crash = new StringBuilder();
        synchronized (lines) {
            if (crashStartSeq < 0) return;
            int from = (int) Math.max(0, crashStartSeq - firstSeq);
            for (int i = from; i < lines.size() && i < from + 200; i++) {
                if (crashPid.equals(pidOf(lines.get(i)))) crash.append(lines.get(i)).append('\n');
            }
            crashStartSeq = -1;
        }
        if (crash.length() == 0) return;
        String text = crash.toString();
        Matcher m = PROCESS_LINE.matcher(text);
        String pkg = m.find() ? m.group(1) : null;
        if (pkg != null && pkg.contains(":")) pkg = pkg.substring(0, pkg.indexOf(':'));
        lastCrash = text;
        lastCrashPackage = pkg;
        notifyCrash(pkg, text);
    };

    private void notifyCrash(@Nullable String pkg, String crash) {
        try {
            NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) return;
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(new NotificationChannel(CHANNEL, app.getString(R.string.emulator_title),
                        NotificationManager.IMPORTANCE_HIGH));
            }
            Intent open = new Intent(app, EmulatorAppsActivity.class).putExtra(EXTRA_SHOW_CRASH, true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            PendingIntent pending = PendingIntent.getActivity(app, 0x5A14, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            String first = firstException(crash);
            NotificationCompat.Builder builder = new NotificationCompat.Builder(app, CHANNEL)
                    .setSmallIcon(R.drawable.ic_mtrl_bug_report)
                    .setContentTitle(app.getString(R.string.emulator_crash_title, pkg == null ? "?" : pkg))
                    .setContentText(first)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(first + "\n" + app.getString(R.string.emulator_crash_tap)))
                    .setContentIntent(pending)
                    .setAutoCancel(true);
            manager.notify(0x5A14, builder.build());
        } catch (Exception ignored) {
        }
    }

    static String firstException(String crash) {
        Matcher m = Pattern.compile("([a-zA-Z0-9_.$]+(?:Exception|Error)\\b[^\\n]*)").matcher(crash);
        while (m.find()) {
            String s = m.group(1);
            if (!s.startsWith("FATAL")) return s.length() > 200 ? s.substring(0, 200) : s;
        }
        return "FATAL EXCEPTION";
    }

    /** A source for {@link LogcatView}: guest apps only, or all of Sketchware's log. */
    public LogcatView.Source source() {
        return new LogcatView.Source() {
            private long next = -1;

            @Override
            public List<String> poll(boolean appOnly) {
                List<String> out = new ArrayList<>();
                synchronized (lines) {
                    if (next < 0) next = Math.max(firstSeq, firstSeq + lines.size() - 1500);
                    int from = (int) Math.max(0, next - firstSeq);
                    for (int i = from; i < lines.size(); i++) {
                        if (!appOnly || guest.get(i)) out.add(lines.get(i));
                    }
                    next = firstSeq + lines.size();
                }
                return out;
            }
        };
    }
}
