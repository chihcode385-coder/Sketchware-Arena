package pro.sketchware.tests;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;

import pro.sketchware.R;
import pro.sketchware.activities.github.CloudEmulator;
import pro.sketchware.activities.github.CloudTests;
import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Runs the recorded UI tests on several Android versions at once (one GitHub Actions run per API level, in
 * parallel) and, when enabled, automatically after every successful build.
 */
public final class MultiApiTests {

    private static final String PREFS = "recorded_tests";
    private static final String CHANNEL = "recorded_tests";
    private static final int NOTIFICATION_ID = 0x7E57;
    public static final int[] AVAILABLE = {37, 36, 35, 34, 33, 32, 31, 30, 29, 28, 27, 26, 25, 24, 23, 22, 21};

    private static volatile boolean backgroundRunning;
    /** Increases with every automatic run: an older run sees the change and cancels itself. */
    private static volatile int generation;

    public interface Progress {
        void onProgress(int api, String message);

        boolean isCanceled();
    }

    public static final class Outcome {
        public final int api;
        @Nullable
        public CloudTests.Result result;
        @Nullable
        public String error;
        @Nullable
        public String runUrl;

        Outcome(int api) {
            this.api = api;
        }

        public boolean passed() {
            return result != null && result.passed;
        }
    }

    private MultiApiTests() {
    }

    // ------------------------------------------------------------------ settings

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** The API levels to test on (default: the cloud emulator's API level). */
    public static int[] apis(Context context) {
        String saved = prefs(context).getString("apis", "");
        List<Integer> list = new ArrayList<>();
        for (String part : saved.split(",")) {
            try {
                if (!part.trim().isEmpty()) list.add(Integer.parseInt(part.trim()));
            } catch (NumberFormatException ignored) {
            }
        }
        if (list.isEmpty()) {
            try {
                list.add(Integer.parseInt(context.getSharedPreferences("cloud_emulator", Context.MODE_PRIVATE).getString("api", "30")));
            } catch (NumberFormatException e) {
                list.add(30);
            }
        }
        int[] result = new int[list.size()];
        for (int i = 0; i < result.length; i++) result[i] = list.get(i);
        return result;
    }

    public static void setApis(Context context, int[] apis) {
        StringBuilder sb = new StringBuilder();
        for (int api : apis) {
            if (sb.length() > 0) sb.append(',');
            sb.append(api);
        }
        prefs(context).edit().putString("apis", sb.toString()).apply();
    }

    public static boolean autoRun(Context context) {
        return prefs(context).getBoolean("auto_run", false);
    }

    public static void setAutoRun(Context context, boolean enabled) {
        prefs(context).edit().putBoolean("auto_run", enabled).apply();
    }

    /** Report folder of one API level: the first one uses the normal "last run" folder (shown in the list). */
    public static File reportDir(String scId, int api, boolean first) {
        return first ? RecordedTests.lastRunDir(scId) : new File(RecordedTests.dir(scId), ".last-run-api" + api);
    }

    public static File summaryFile(String scId) {
        return new File(RecordedTests.dir(scId), ".multi-run.txt");
    }

    // ------------------------------------------------------------------ run

    /** Runs the tests on every API level in parallel and waits for all of them (background thread). */
    public static List<Outcome> run(Context context, String scId, @Nullable File apk, @Nullable File gradleDir, String packageName,
                                    int[] apis, List<File> tests, Progress progress) throws InterruptedException {
        Context app = context.getApplicationContext();
        List<Outcome> outcomes = new ArrayList<>();
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < apis.length; i++) {
            int api = apis[i];
            boolean first = i == 0;
            int index = i;
            Outcome outcome = new Outcome(api);
            outcomes.add(outcome);
            Thread thread = new Thread(() -> {
                try {
                    // a short stagger: GitHub dislikes many branches / dispatches in the same second
                    Thread.sleep(index * 4000L);
                    outcome.result = CloudTests.run(app, scId, apk, gradleDir, packageName, api, tests, reportDir(scId, api, first),
                            new CloudEmulator.Listener() {
                                @Override
                                public void onProgress(String message) {
                                    progress.onProgress(api, message);
                                }

                                @Override
                                public boolean isCanceled() {
                                    return progress.isCanceled();
                                }
                            });
                    outcome.runUrl = outcome.result.runUrl;
                    progress.onProgress(api, outcome.result.summary);
                } catch (CancellationException | InterruptedException e) {
                    outcome.error = "canceled";
                } catch (Exception e) {
                    String message = e.getMessage() == null ? e.toString() : e.getMessage();
                    int split = message.indexOf("\n\n");
                    outcome.error = split > 0 ? message.substring(0, split) : message;
                    progress.onProgress(api, "✗ " + outcome.error);
                }
            }, "tests-api-" + api);
            threads.add(thread);
            thread.start();
        }
        for (Thread t : threads) t.join();
        String report = report(app, outcomes);
        try {
            File file = summaryFile(scId);
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.write(file.toPath(), report.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
        return outcomes;
    }

    public static String report(Context context, List<Outcome> outcomes) {
        StringBuilder sb = new StringBuilder();
        int passed = 0;
        for (Outcome o : outcomes) if (o.passed()) passed++;
        sb.append(context.getString(R.string.tests_multi_summary, passed, outcomes.size())).append('\n');
        for (Outcome o : outcomes) {
            sb.append('\n').append(o.passed() ? "✅ " : "❌ ").append("API ").append(o.api).append(" · ");
            if (o.result != null) {
                sb.append(String.format(Locale.US, "%d/%d", o.result.passedCount, o.result.total));
                if (!o.result.summary.isEmpty()) sb.append(" — ").append(o.result.summary);
            } else {
                sb.append(o.error == null ? "?" : o.error);
            }
        }
        return sb.toString();
    }

    /** Text of the API levels for the settings line, e.g. "API 26, 30, 34". */
    public static String label(int[] apis) {
        int[] sorted = apis.clone();
        Arrays.sort(sorted);
        StringBuilder sb = new StringBuilder("API ");
        for (int i = 0; i < sorted.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(sorted[i]);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ after every build

    public static boolean isBackgroundRunning() {
        return backgroundRunning;
    }

    /**
     * Called after a successful build: runs all recorded tests of the project on the chosen API levels in the
     * background and posts a notification with the pass/fail report.
     */
    public static void runAfterBuild(Context context, String scId, @Nullable String packageName, File builtApk) {
        Context app = context.getApplicationContext();
        if (!autoRun(app) || packageName == null || !builtApk.isFile()) return;
        List<File> tests = RecordedTests.list(scId);
        if (tests.isEmpty() || !GitHubClient.get(app).isSignedIn()) return;
        // a newer build replaces a running check
        int myGeneration = ++generation;
        int[] apis = apis(app);
        File apk = new File(app.getCacheDir(), "auto-tests-" + System.currentTimeMillis() + ".apk");
        try {
            Files.copy(builtApk.toPath(), apk.toPath());
        } catch (IOException e) {
            return;
        }
        Handler main = new Handler(Looper.getMainLooper());
        main.post(() -> SketchwareUtil.toast(app.getString(R.string.tests_auto_started, tests.size(), label(apis))));
        postNotification(app, scId, app.getString(R.string.tests_auto_running, label(apis)), null, true);
        Thread thread = new Thread(() -> {
            backgroundRunning = true;
            Map<Integer, String> status = new LinkedHashMap<>();
            try {
                List<Outcome> outcomes = run(app, scId, apk, null, packageName, apis, tests, new Progress() {
                    private long last;

                    @Override
                    public synchronized void onProgress(int api, String message) {
                        status.put(api, message);
                        long now = System.currentTimeMillis();
                        if (now - last < 15_000) return;
                        last = now;
                        StringBuilder sb = new StringBuilder();
                        for (Map.Entry<Integer, String> e : status.entrySet()) {
                            sb.append("API ").append(e.getKey()).append(": ").append(e.getValue()).append('\n');
                        }
                        postNotification(app, scId, app.getString(R.string.tests_auto_running, label(apis)), sb.toString().trim(), true);
                    }

                    @Override
                    public boolean isCanceled() {
                        return generation != myGeneration;
                    }
                });
                boolean allPassed = true;
                for (Outcome o : outcomes) allPassed &= o.passed();
                if (generation != myGeneration) return;
                String report = report(app, outcomes);
                postNotification(app, scId, app.getString(allPassed ? R.string.tests_auto_passed : R.string.tests_auto_failed), report, false);
            } catch (InterruptedException ignored) {
            } finally {
                //noinspection ResultOfMethodCallIgnored
                apk.delete();
                if (generation == myGeneration) backgroundRunning = false;
            }
        }, "auto-tests");
        thread.start();
    }

    private static void postNotification(Context app, String scId, String title, @Nullable String text, boolean ongoing) {
        try {
            NotificationManager manager = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (manager == null) return;
            if (manager.getNotificationChannel(CHANNEL) == null) {
                manager.createNotificationChannel(new NotificationChannel(CHANNEL, app.getString(R.string.tests_title),
                        NotificationManager.IMPORTANCE_DEFAULT));
            }
            Intent open = RecordedTestsActivity.intent(app, scId, null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pending = PendingIntent.getActivity(app, scId.hashCode(), open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            NotificationCompat.Builder builder = new NotificationCompat.Builder(app, CHANNEL)
                    .setSmallIcon(R.drawable.ic_mtrl_bug_report)
                    .setContentTitle(title)
                    .setContentIntent(pending)
                    .setOngoing(ongoing)
                    .setOnlyAlertOnce(ongoing)
                    .setAutoCancel(!ongoing);
            if (ongoing) builder.setProgress(0, 0, true);
            if (text != null) {
                builder.setContentText(text.contains("\n") ? text.substring(0, text.indexOf('\n')) : text);
                builder.setStyle(new NotificationCompat.BigTextStyle().bigText(text));
            }
            manager.notify(NOTIFICATION_ID + scId.hashCode() % 1000, builder.build());
        } catch (Exception ignored) {
        }
    }
}
