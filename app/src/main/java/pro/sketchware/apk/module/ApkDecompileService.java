package pro.sketchware.apk.module;

import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.Process;
import android.os.RemoteException;
import android.os.SystemClock;
import android.util.SparseArray;

import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.core.app.ServiceCompat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeoutException;

import pro.sketchware.R;
import pro.sketchware.modules.AndroidModules;

/**
 * APK → Module / ZIP in the separate {@code :apkdecompile} process: decompilers need a lot of memory on big APKs, and
 * running out of it there only ends that process (the screen sees the binder die and says so) instead of the IDE.
 * <p>
 * A started foreground service: the job goes on when the screen is left (progress notification with Stop). The
 * events are kept, so a screen that comes back (bind + {@link #MSG_REGISTER}) gets the whole job so far. The process
 * ends after the job (done, failed, cancelled) once no screen is bound, so every run starts with a clean heap.
 */
public class ApkDecompileService extends Service {

    /** {@code android:process} of this service (not an engine process for BlackBox) */
    public static final String PROCESS_SUFFIX = ":apkdecompile";

    public static final int MSG_RUN = 1;

    public static final int EV_STAGE = 10;
    public static final int EV_PROGRESS = 11;
    public static final int EV_DONE = 12;
    public static final int EV_ERROR = 13;
    public static final int EV_INFO = 14;
    public static final int EV_CHUNK = 15;
    public static final int EV_CLASS = 16;
    public static final int EV_MEMORY = 17;
    public static final int EV_LOG = 18;
    public static final int EV_KOTLIN = 19;

    public static final String MODE_MODULE = "module";
    public static final String MODE_ZIP = "zip";

    public static final String KEY_APK = "apk";
    public static final String KEY_MODE = "mode";
    public static final String KEY_MODULES_DIR = "modules_dir";
    public static final String KEY_ZIP = "zip";
    public static final String KEY_NAME = "name";
    public static final String KEY_PACKAGE = "package";
    /** request: write Kotlin (src/main/kotlin) instead of Java, and convert the libraries too */
    public static final String KEY_KOTLIN_OUTPUT = "kotlin_output";
    public static final String KEY_KOTLIN_LIBRARIES = "kotlin_libraries";
    public static final String KEY_PHASE = "phase";
    public static final String KEY_CONVERTED = "converted";
    public static final String KEY_KEPT = "kept";
    public static final String KEY_KT_FILES = "kt_files";
    public static final String KEY_KT_KEPT = "kt_kept";
    public static final String KEY_KT_LIBRARIES = "kt_libraries";

    public static final String KEY_STAGE = "stage";
    public static final String KEY_DONE = "done";
    public static final String KEY_TOTAL = "total";
    public static final String KEY_MESSAGE = "message";
    public static final String KEY_TRACE = "trace";
    public static final String KEY_OOM = "oom";
    public static final String KEY_INDEX = "index";
    public static final String KEY_COUNT = "count";
    public static final String KEY_CLASS = "class";
    public static final String KEY_USED = "used";
    public static final String KEY_MAX = "max";
    public static final String KEY_THREADS = "threads";
    public static final String KEY_CHUNK = "chunk";
    public static final String KEY_APK_SIZE = "apk_size";
    public static final String KEY_FAILED_CLASSES = "failed_classes";
    public static final String KEY_ALL_CLASSES = "all_classes";
    public static final String KEY_CHUNKS = "chunks";

    public static final String KEY_CLASSES = "classes";
    public static final String KEY_ERRORS = "errors";
    public static final String KEY_WARNINGS = "warnings";
    public static final String KEY_MILLIS = "millis";
    public static final String KEY_NINE_PATCHES = "nine_patches";
    public static final String KEY_NINE_PATCH_FAILURES = "nine_patch_failures";
    public static final String KEY_NATIVE_LIBS = "native_libs";
    public static final String KEY_ABIS = "abis";
    public static final String KEY_DEX_FILES = "dex_files";
    public static final String KEY_OBFUSCATION = "obfuscation";
    public static final String KEY_FLUTTER = "flutter";
    public static final String KEY_REACT_NATIVE = "react_native";
    public static final String KEY_UNITY = "unity";
    public static final String KEY_XAMARIN = "xamarin";
    public static final String KEY_KOTLIN = "kotlin";
    public static final String KEY_COMPOSE = "compose";
    public static final String KEY_APPLICATION_CLASS = "application_class";
    public static final String KEY_RESULT = "result";
    public static final String KEY_JAVA_FILES = "java_files";

    /** register the screen ({@code replyTo}): it gets the job, everything so far, then the new events */
    public static final int MSG_REGISTER = 2;
    public static final int MSG_CANCEL = 3;
    /** the job of this process (its request bundle + {@link #KEY_STARTED_AT}, {@link #KEY_ENDED}) */
    public static final int EV_JOB = 20;
    public static final int EV_CANCELLED = 21;

    public static final String ACTION_START = "pro.sketchware.apk.module.START";
    public static final String ACTION_CANCEL = "pro.sketchware.apk.module.CANCEL";
    public static final String EXTRA_DATA = "data";

    public static final String KEY_JOB_ID = "job_id";
    public static final String KEY_LABEL = "label";
    public static final String KEY_VERSION = "version";
    public static final String KEY_SC_ID = "sc_id";
    public static final String KEY_STARTED_AT = "started_at";
    public static final String KEY_ENDED = "ended";
    /** elapsedRealtime of an event (the log of a screen that attaches later keeps the real times) */
    public static final String KEY_AT = "at";
    /** settings: decompiler, dex → class converter, threads / classes per part / heap MB (0 = automatic) */
    public static final String KEY_ENGINE = "engine";
    public static final String KEY_CONVERTER = "converter";
    public static final String KEY_SET_THREADS = "set_threads";
    public static final String KEY_SET_CHUNK = "set_chunk";
    public static final String KEY_SET_HEAP_MB = "set_heap_mb";
    /** the class decompilers: decompile the library packages too (else they are only context) */
    public static final String KEY_LIBRARIES = "libraries";

    /** the last finished job (for the screen opened from the notification) */
    static final String LAST_JOB_FILE = "apk_module/last_job.bin";

    private static final String CHANNEL = "apk_decompile";
    private static final int NOTIFICATION_ID = 0x41504B;
    private static final int NOTIFICATION_DONE_ID = 0x41504C;
    private static final int MAX_LOG_EVENTS = 3000;

    private Messenger messenger;
    private HandlerThread thread;
    private final Handler main = new Handler(Looper.getMainLooper());
    /** this process's service (for the crash handler) */
    private static volatile ApkDecompileService self;

    private final Object lock = new Object();
    private Bundle job;
    private boolean started;
    private boolean ended;
    private Messenger client;
    private final ArrayList<int[]> historyWhat = new ArrayList<>();
    private final ArrayList<Bundle> history = new ArrayList<>();
    private int logEvents;
    /** the latest progress-like events (only the last one counts; written to the history at a stage change) */
    private final SparseArray<Bundle> latest = new SparseArray<>();
    private static final int[] TRANSIENT = {EV_PROGRESS, EV_CLASS, EV_MEMORY, EV_KOTLIN};

    private PowerManager.WakeLock wakeLock;
    private NotificationCompat.Builder notification;
    private long lastNotification;
    private String stageText = "";

    @Override
    public void onCreate() {
        super.onCreate();
        self = this;
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            /* "BinderInternal$GcWatcher.finalize() timed out after 10 seconds": the GC was busy for long (a big APK on a
             * small heap), nothing is broken — the job goes on */
            if (e instanceof TimeoutException && t.getName().contains("FinalizerWatchdog")) {
                ApkDecompileService s = self;
                if (s != null) s.log("(the garbage collector is slow: " + e.getMessage() + ")");
                return;
            }
            /* anything else that escapes (out of memory in a decompiler thread…): tell the screen, end this process */
            ApkDecompileService s = self;
            if (s != null) {
                try {
                    s.end(EV_ERROR, errorBundle(e));
                } catch (Throwable ignored) {
                }
            }
            Process.killProcess(Process.myPid());
            System.exit(10);
        });
        thread = new HandlerThread("apk-decompile-ipc");
        thread.start();
        messenger = new Messenger(new Handler(thread.getLooper()) {
            @Override
            public void handleMessage(Message msg) {
                if (msg.what == MSG_REGISTER && msg.replyTo != null) register(msg.replyTo);
                else if (msg.what == MSG_CANCEL) cancel();
            }
        });
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_CANCEL.equals(action)) {
            cancel();
            return START_NOT_STICKY;
        }
        /* started with startForegroundService(): in the foreground first, whatever comes next */
        Bundle data = intent == null ? null : intent.getBundleExtra(EXTRA_DATA);
        goForeground(data);
        synchronized (lock) {
            if (data == null || started) {
                if (!started) stopSelf(startId);
                return START_NOT_STICKY;
            }
            started = true;
            job = new Bundle(data);
            job.putLong(KEY_STARTED_AT, SystemClock.elapsedRealtime());
        }
        PowerManager power = getSystemService(PowerManager.class);
        if (power != null) {
            wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Sketchware:ApkDecompile");
            wakeLock.acquire(6 * 60 * 60 * 1000L);
        }
        /* the decompilers recurse deeply on big methods: a thread with a big stack */
        new Thread(null, () -> run(new Bundle(data)), "apk-decompile", 64L << 20).start();
        return START_NOT_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        synchronized (lock) {
            client = null;
            /* the job keeps running without a screen; once it is over nothing needs this process */
            if (ended || !started) main.postDelayed(() -> Process.killProcess(Process.myPid()), 300);
        }
        return true;
    }

    @Override
    public void onRebind(Intent intent) {
    }

    // ------------------------------------------------------------------ events

    private void register(Messenger to) {
        synchronized (lock) {
            client = to;
            if (job == null) return;
            Bundle j = new Bundle(job);
            j.putBoolean(KEY_ENDED, ended);
            forward(EV_JOB, j);
            for (int i = 0; i < history.size(); i++) forward(historyWhat.get(i)[0], history.get(i));
            for (int w : TRANSIENT) {
                Bundle b = latest.get(w);
                if (b != null) forward(w, b);
            }
        }
    }

    /** Records an event and sends it to the screen (if one is attached). */
    private void emit(int what, Bundle b) {
        b.putLong(KEY_AT, SystemClock.elapsedRealtime());
        synchronized (lock) {
            if (ended && what != EV_LOG) return;
            boolean isTransient = false;
            for (int w : TRANSIENT) isTransient |= w == what;
            if (isTransient) {
                latest.put(what, b);
            } else {
                if (what == EV_STAGE) {
                    /* the last progress of the stage that ends stays in the history, in its place */
                    for (int w : TRANSIENT) {
                        Bundle last = latest.get(w);
                        if (last != null && w != EV_CLASS) record(w, last);
                    }
                    latest.clear();
                }
                record(what, b);
            }
            forward(what, b);
        }
        notifyProgress(what, b);
    }

    private void record(int what, Bundle b) {
        if (what == EV_LOG && ++logEvents > MAX_LOG_EVENTS) {
            for (int i = 0; i < historyWhat.size(); i++) {
                if (historyWhat.get(i)[0] == EV_LOG) {
                    historyWhat.remove(i);
                    history.remove(i);
                    logEvents--;
                    break;
                }
            }
        }
        historyWhat.add(new int[]{what});
        history.add(b);
    }

    private void forward(int what, Bundle b) {
        Messenger to = client;
        if (to == null) return;
        Message m = Message.obtain(null, what);
        m.setData(b);
        try {
            to.send(m);
        } catch (RemoteException e) {
            client = null;
        }
    }

    /** Done, failed or cancelled: the last event, the result notification, the end of the foreground service. */
    private void end(int what, Bundle b) {
        boolean watched;
        synchronized (lock) {
            if (ended) return;
            emit(what, b);
            ended = true;
            watched = client != null;
            saveLastJob();
        }
        main.post(() -> {
            /* the screen shows the result itself; a notification only for a job that finished in the background */
            if (watched) {
                NotificationManager manager = getSystemService(NotificationManager.class);
                if (manager != null) manager.cancel(NOTIFICATION_ID);
            } else {
                showResultNotification(what, b);
            }
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE);
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            stopSelf();
            synchronized (lock) {
                if (client == null) main.postDelayed(() -> Process.killProcess(Process.myPid()), 500);
            }
        });
    }

    private void cancel() {
        synchronized (lock) {
            if (!started || ended) {
                if (!started) main.postDelayed(() -> Process.killProcess(Process.myPid()), 300);
                return;
            }
        }
        UbuntuTools.stop();
        end(EV_CANCELLED, new Bundle());
        /* the decompiler threads can only be stopped with their process */
        main.postDelayed(() -> Process.killProcess(Process.myPid()), 800);
    }

    private void saveLastJob() {
        Parcel p = Parcel.obtain();
        try {
            Bundle all = new Bundle();
            Bundle j = new Bundle(job);
            j.putBoolean(KEY_ENDED, true);
            all.putBundle("job", j);
            int[] whats = new int[historyWhat.size()];
            for (int i = 0; i < whats.length; i++) whats[i] = historyWhat.get(i)[0];
            all.putIntArray("whats", whats);
            all.putParcelableArrayList("events", new ArrayList<>(history));
            p.writeBundle(all);
            File f = new File(getCacheDir(), LAST_JOB_FILE);
            File parent = f.getParentFile();
            if (parent != null) //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            Files.write(f.toPath(), p.marshall());
        } catch (Throwable ignored) {
        } finally {
            p.recycle();
        }
    }

    /** The last finished job: {"job", "whats", "events"}, or null. */
    @Nullable
    static Bundle readLastJob(Context context) {
        File f = new File(context.getCacheDir(), LAST_JOB_FILE);
        if (!f.isFile()) return null;
        Parcel p = Parcel.obtain();
        try {
            byte[] bytes = Files.readAllBytes(f.toPath());
            p.unmarshall(bytes, 0, bytes.length);
            p.setDataPosition(0);
            Bundle b = p.readBundle(ApkDecompileService.class.getClassLoader());
            if (b != null) b.setClassLoader(ApkDecompileService.class.getClassLoader());
            return b;
        } catch (Throwable e) {
            return null;
        } finally {
            p.recycle();
        }
    }

    // ------------------------------------------------------------------ notification

    private PendingIntent openScreen(Bundle data, boolean showLast) {
        Intent open = new Intent(this, ApkToModuleActivity.class)
                .putExtra(ApkToModuleActivity.EXTRA_SC_ID, data == null ? null : data.getString(KEY_SC_ID))
                .putExtra(ApkToModuleActivity.EXTRA_SHOW_LAST, showLast)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(this, showLast ? 2 : 1, open, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private void channel() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager != null && manager.getNotificationChannel(CHANNEL) == null) {
            manager.createNotificationChannel(new NotificationChannel(CHANNEL, getString(R.string.apkmod_title),
                    NotificationManager.IMPORTANCE_LOW));
        }
    }

    private void goForeground(@Nullable Bundle data) {
        channel();
        String label = data == null ? "" : data.getString(KEY_LABEL, "");
        PendingIntent cancel = PendingIntent.getService(this, 3, new Intent(this, ApkDecompileService.class).setAction(ACTION_CANCEL),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        notification = new NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_mtrl_code)
                .setContentTitle(getString(R.string.apkmod_notif_title, label))
                .setContentText(getString(R.string.apkmod_stage_inspect))
                .setContentIntent(openScreen(data, false))
                .addAction(R.drawable.ic_mtrl_close, getString(R.string.apkmod_stop), cancel)
                .setProgress(0, 0, true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setPriority(NotificationCompat.PRIORITY_LOW);
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification.build(),
                    Build.VERSION.SDK_INT >= 34 ? ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE : 0);
        } catch (Exception e) {
            /* not allowed in the foreground (rare): the job still runs while the screen is bound */
        }
    }

    private void notifyProgress(int what, Bundle b) {
        NotificationCompat.Builder n = notification;
        if (n == null) return;
        boolean force = false;
        switch (what) {
            case EV_STAGE -> {
                stageText = stageName(b.getString(KEY_STAGE, ""));
                n.setContentText(stageText).setProgress(0, 0, true);
                force = true;
            }
            case EV_PROGRESS -> {
                int done = b.getInt(KEY_DONE);
                int total = b.getInt(KEY_TOTAL);
                if (total <= 0) return;
                n.setContentText(stageText + "  " + done + " / " + total).setProgress(total, done, false);
            }
            case EV_KOTLIN -> {
                int done = b.getInt(KEY_DONE);
                int total = b.getInt(KEY_TOTAL);
                if (total <= 0) return;
                n.setContentText(stageText + "  " + done + " / " + total).setProgress(total, done, false);
            }
            default -> {
                return;
            }
        }
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastNotification < 1000) return;
        lastNotification = now;
        NotificationManager manager = getSystemService(NotificationManager.class);
        try {
            if (manager != null) manager.notify(NOTIFICATION_ID, n.build());
        } catch (Exception ignored) {
        }
    }

    private String stageName(String stage) {
        return getString(switch (stage) {
            case "resources" -> R.string.apkmod_stage_resources;
            case "setup" -> R.string.apkmod_stage_setup;
            case "convert" -> R.string.apkmod_stage_convert;
            case "sources" -> R.string.apkmod_stage_save;
            case "fix" -> R.string.apkmod_stage_fix;
            case "kotlin" -> R.string.apkmod_stage_kotlin;
            case "module" -> R.string.apkmod_stage_module;
            case "zip" -> R.string.apkmod_stage_zip;
            default -> R.string.apkmod_stage_inspect;
        });
    }

    private void showResultNotification(int what, Bundle b) {
        channel();
        Bundle data = job;
        String label = data == null ? "" : data.getString(KEY_LABEL, "");
        String text = switch (what) {
            case EV_DONE -> getString(R.string.apkmod_notif_done, b.getString(KEY_RESULT, ""));
            case EV_CANCELLED -> getString(R.string.apkmod_cancelled);
            default -> getString(R.string.apkmod_failed) + ": " + b.getString(KEY_MESSAGE, "");
        };
        NotificationManager manager = getSystemService(NotificationManager.class);
        if (manager == null) return;
        manager.cancel(NOTIFICATION_ID);
        if (what == EV_CANCELLED) return;
        try {
            manager.notify(NOTIFICATION_DONE_ID, new NotificationCompat.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.ic_mtrl_code)
                    .setContentTitle(getString(R.string.apkmod_notif_title, label))
                    .setContentText(text)
                    .setStyle(new NotificationCompat.BigTextStyle().bigText(text))
                    .setContentIntent(openScreen(data, true))
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .build());
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ the job

    private void run(Bundle data) {
        File apk = new File(data.getString(KEY_APK, ""));
        String mode = data.getString(KEY_MODE, MODE_ZIP);
        String engine = data.getString(KEY_ENGINE, ClassEngines.JADX);
        String converter = data.getString(KEY_CONVERTER, ClassEngines.DEX2JAR);
        boolean jadx = ClassEngines.JADX.equals(engine);
        File base = new File(getCacheDir(), "apk_module");
        File out = new File(base, "out");
        long started = System.currentTimeMillis();
        try {
            stage("inspect");
            ApkProjects.Info info = ApkProjects.inspect(apk);
            if (info.dexFiles == 0) throw new IllegalArgumentException(info.splitApk ? "split" : "nodex");
            boolean ubuntu = ClassEngines.ANDROGUARD.equals(engine)
                    || (ClassEngines.readsClasses(engine) && ClassEngines.ENJARIFY.equals(converter));
            if (ubuntu && !UbuntuTools.installed(this)) throw new IllegalStateException("ubuntu");
            int heapMb = data.getInt(KEY_SET_HEAP_MB, 0);
            ApkDecompiler.memoryLimit = heapMb > 0 ? (long) heapMb << 20 : 0;
            int threads = data.getInt(KEY_SET_THREADS, 0) > 0 ? data.getInt(KEY_SET_THREADS) : threads();
            int chunk = data.getInt(KEY_SET_CHUNK, 0) > 0 ? data.getInt(KEY_SET_CHUNK)
                    : jadx ? chunkClasses() : Math.max(100, Math.min(800, chunkClasses() / 4));
            Bundle about = new Bundle();
            about.putInt(KEY_THREADS, threads);
            about.putInt(KEY_CHUNK, chunk);
            about.putLong(KEY_MAX, ApkDecompiler.maxMemory());
            about.putLong(KEY_APK_SIZE, apk.length());
            about.putInt(KEY_DEX_FILES, info.dexFiles);
            about.putInt(KEY_NATIVE_LIBS, info.nativeLibraries);
            about.putBoolean(KEY_KOTLIN, info.kotlin);
            about.putBoolean(KEY_COMPOSE, info.compose);
            about.putBoolean(KEY_FLUTTER, info.flutter);
            about.putString(KEY_ENGINE, engine);
            about.putString(KEY_CONVERTER, ClassEngines.readsClasses(engine) ? converter : null);
            emit(EV_INFO, about);

            ApkDecompiler.Listener jadxListener = new ApkDecompiler.Listener() {
                        @Override
                        public void stage(String stage) {
                            ApkDecompileService.this.stage(stage);
                        }

                        @Override
                        public void progress(int done, int total, int errors, int warnings) {
                            ApkDecompileService.this.progress(done, total, errors, warnings);
                        }

                        @Override
                        public void chunk(int index, int count, int classes) {
                            Bundle b = new Bundle();
                            b.putInt(KEY_INDEX, index);
                            b.putInt(KEY_COUNT, count);
                            b.putInt(KEY_CLASSES, classes);
                            emit(EV_CHUNK, b);
                        }

                        @Override
                        public void current(String className) {
                            ApkDecompileService.this.current(className);
                        }

                        @Override
                        public void memory(long used, long max) {
                            Bundle b = new Bundle();
                            b.putLong(KEY_USED, used);
                            b.putLong(KEY_MAX, max);
                            emit(EV_MEMORY, b);
                        }

                        @Override
                        public void log(String line) {
                            ApkDecompileService.this.log(line);
                        }
                    };
            ApkDecompiler.Result result;
            String engineUsed = engine;
            try {
                result = ApkDecompiler.decompile(apk, out, new File(base, "work"), threads, chunk,
                        ApkDecompileService::toSourceNinePatch, jadx, jadxListener);
            } catch (ApkDecompiler.TooBigForJadx big) {
                /* jadx needs the whole APK in memory: too big for this heap. CFR works on small parts of class files,
                 * so it finishes the classes jadx didn't write */
                result = big.result;
                engineUsed = ClassEngines.JADX + " + " + ClassEngines.CFR;
                log("jadx ran out of memory (heap " + (ApkDecompiler.maxMemory() >> 20) + " MB) after "
                        + big.saved.size() + " classes: CFR decompiles the rest");
                int jadxClasses = big.saved.size();
                int jadxErrors = result.errors;
                /* memory just ran out: one thread, small parts */
                System.gc();
                otherEngine(ClassEngines.CFR, ClassEngines.DEX2JAR, apk, result, base, 1,
                        Math.max(100, Math.min(300, chunkClasses() / 5)), true, big.saved);
                result.classes += jadxClasses;
                result.errors += jadxErrors;
            }
            if (!jadx) {
                otherEngine(engine, converter, apk, result, base, threads, chunk, data.getBoolean(KEY_LIBRARIES, true), null);
            }

            stage("fix");
            ApkProjects.Fixes fixes = ApkProjects.fixSourceSet(result.appDir);
            File javaDir = new File(result.appDir, "src/main/java");
            Bundle done = new Bundle();
            done.putString(KEY_ENGINE, engineUsed);
            done.putInt(KEY_CLASSES, result.classes);
            done.putInt(KEY_ALL_CLASSES, result.allClasses);
            done.putInt(KEY_FAILED_CLASSES, result.failedClasses);
            done.putInt(KEY_CHUNKS, result.chunks);
            done.putInt(KEY_ERRORS, result.errors);
            done.putInt(KEY_WARNINGS, result.warnings);
            done.putInt(KEY_NINE_PATCHES, result.ninePatches);
            done.putInt(KEY_NINE_PATCH_FAILURES, result.ninePatchFailures);
            done.putInt(KEY_NATIVE_LIBS, info.nativeLibraries);
            done.putString(KEY_ABIS, String.join(", ", info.abis));
            done.putInt(KEY_DEX_FILES, info.dexFiles);
            done.putFloat(KEY_OBFUSCATION, ApkProjects.obfuscation(javaDir));
            done.putBoolean(KEY_FLUTTER, info.flutter);
            done.putBoolean(KEY_REACT_NATIVE, info.reactNative);
            done.putBoolean(KEY_UNITY, info.unity);
            done.putBoolean(KEY_XAMARIN, info.xamarin);
            done.putBoolean(KEY_KOTLIN, info.kotlin);
            done.putBoolean(KEY_COMPOSE, info.compose);
            done.putString(KEY_APPLICATION_CLASS, ApkProjects.applicationClass(new File(result.appDir, "src/main/AndroidManifest.xml")));
            log("jniLibs: " + fixes.nativeLibraries + ", Java resources: " + fixes.javaResources
                    + ", signature files removed: " + fixes.signatureFiles);

            boolean kotlin = data.getBoolean(KEY_KOTLIN_OUTPUT, false);
            if (kotlin) {
                stage("kotlin");
                /* the decompiler is done: its memory is free for the converter */
                System.gc();
                KotlinSources.Result kt = KotlinSources.convert(result.appDir, data.getBoolean(KEY_KOTLIN_LIBRARIES, false),
                        threads, new KotlinSources.Listener() {
                            @Override
                            public void progress(String phase, int doneFiles, int total, int converted, int keptJava) {
                                Bundle b = new Bundle();
                                b.putString(KEY_PHASE, phase);
                                b.putInt(KEY_DONE, doneFiles);
                                b.putInt(KEY_TOTAL, total);
                                b.putInt(KEY_CONVERTED, converted);
                                b.putInt(KEY_KEPT, keptJava);
                                emit(EV_KOTLIN, b);
                                memory();
                            }

                            @Override
                            public void current(String file) {
                                ApkDecompileService.this.current(file);
                            }

                            @Override
                            public void log(String line) {
                                ApkDecompileService.this.log(line);
                            }
                        });
                done.putInt(KEY_KT_FILES, kt.converted);
                done.putInt(KEY_KT_KEPT, kt.keptJava);
                done.putInt(KEY_KT_LIBRARIES, kt.libraries);
                if (!MODE_MODULE.equals(mode)) ApkProjects.enableKotlin(result.projectDir, result.appDir);
            }
            done.putBoolean(KEY_KOTLIN_OUTPUT, kotlin);
            done.putInt(KEY_JAVA_FILES, countJava(javaDir));

            if (MODE_MODULE.equals(mode)) {
                stage("module");
                File modulesDir = new File(data.getString(KEY_MODULES_DIR, ""));
                AndroidModules.Module module = ApkProjects.toModule(result.appDir, modulesDir,
                        data.getString(KEY_NAME, "decompiled"), data.getString(KEY_PACKAGE));
                done.putString(KEY_RESULT, module.name);
            } else {
                stage("zip");
                File zip = new File(data.getString(KEY_ZIP, ""));
                ApkProjects.zip(result.projectDir, zip, data.getString(KEY_NAME, "decompiled"));
                done.putString(KEY_RESULT, zip.getAbsolutePath());
            }
            done.putLong(KEY_MILLIS, System.currentTimeMillis() - started);
            end(EV_DONE, done);
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            end(EV_ERROR, errorBundle(t));
        } finally {
            ApkDecompiler.deleteRecursively(out);
        }
    }

    /**
     * The code with CFR / Procyon / Fernflower / Vineflower (class files from dex2jar or Enjarify) or Androguard,
     * into the project jadx made without code.
     */
    private void otherEngine(String engine, String converter, File apk, ApkDecompiler.Result result, File base, int threads,
                             int chunk, boolean libraries, @Nullable java.util.Set<String> skip)
            throws IOException, InterruptedException {
        File srcDir = new File(result.appDir, "src/main/java");
        File work = new File(base, "classes");
        ApkDecompiler.deleteRecursively(work);
        if (!work.mkdirs() && !work.isDirectory()) throw new IOException("Can't create " + work);
        ClassEngines.Listener listener = new ClassEngines.Listener() {
            @Override
            public void progress(int done, int total, int errors) {
                ApkDecompileService.this.progress(done, total, errors, 0);
                memory();
            }

            @Override
            public void current(String className) {
                ApkDecompileService.this.current(className);
            }

            @Override
            public void log(String line) {
                ApkDecompileService.this.log(line);
            }
        };
        try {
            if (ClassEngines.ANDROGUARD.equals(engine)) {
                stage("setup");
                UbuntuTools.setup(this, engine, listener::log);
                stage("sources");
                int[] r = UbuntuTools.androguard(this, apk, srcDir, work,
                        libraries ? new ArrayList<>() : ApkProjects.libraryPackages(), listener);
                result.classes = r[2];
                result.errors = r[1];
                result.failedClasses = r[1];
                result.chunks = 0;
                return;
            }
            ClassEngines.Jars jars;
            if (ClassEngines.ENJARIFY.equals(converter)) {
                stage("setup");
                UbuntuTools.setup(this, ClassEngines.ENJARIFY, listener::log);
                stage("convert");
                File jar = UbuntuTools.enjarify(this, apk, work, listener);
                jars = ClassEngines.fromJar(jar, work, !libraries, listener);
                //noinspection ResultOfMethodCallIgnored
                jar.delete();
            } else {
                stage("convert");
                jars = ClassEngines.dex2jar(apk, work, !libraries, listener);
            }
            jars.skip = skip;
            System.gc();
            stage("sources");
            ClassEngines.Result r = ClassEngines.decompile(engine, jars, srcDir, threads, chunk, listener);
            result.classes = r.classes;
            result.errors = r.errors;
            result.failedClasses = Math.max(0, r.classes - r.written);
            result.chunks = 0;
            log(engine + ": " + r.written + " files from " + r.classes + " classes, " + r.errors + " errors, "
                    + r.millis / 1000 + " s");
        } finally {
            ApkDecompiler.deleteRecursively(work);
        }
    }

    private static Bundle errorBundle(Throwable t) {
        Bundle b = new Bundle();
        b.putString(KEY_MESSAGE, t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage());
        b.putBoolean(KEY_OOM, t instanceof OutOfMemoryError);
        StringWriter w = new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        String trace = w.toString();
        b.putString(KEY_TRACE, trace.length() > 20_000 ? trace.substring(0, 20_000) : trace);
        return b;
    }

    /**
     * Decompiler threads: each holds the classes it is working on, so two at most (more only saves a little time and
     * can run a big APK out of memory).
     */
    private static int threads() {
        long max = ApkDecompiler.maxMemory();
        int cores = Runtime.getRuntime().availableProcessors();
        return max >= 350L << 20 && cores >= 2 ? 2 : 1;
    }

    /**
     * Top-level classes per part: ~1400 with a 512 MB heap (a 5000-class APK stays under 60% of it on a JVM), fewer
     * on smaller heaps. The decompiler makes parts smaller by itself if memory still gets tight.
     */
    private static int chunkClasses() {
        long maxMb = ApkDecompiler.maxMemory() >> 20;
        return (int) Math.max(150, Math.min(3000, (maxMb - 120) * 7 / 2));
    }

    private static int countJava(File dir) {
        File[] children = dir.listFiles();
        if (children == null) return 0;
        int n = 0;
        for (File c : children) n += c.isDirectory() ? countJava(c) : c.getName().endsWith(".java") ? 1 : 0;
        return n;
    }

    /** Compiled 9-patch → source 9-patch: the image in a 1px border with the stretch / content lines in black. */
    static byte[] toSourceNinePatch(byte[] png, ApkDecompiler.NinePatch chunk) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inPreferredConfig = Bitmap.Config.ARGB_8888;
        o.inScaled = false;
        Bitmap image = BitmapFactory.decodeByteArray(png, 0, png.length, o);
        if (image == null) return null;
        int w = image.getWidth();
        int h = image.getHeight();
        Bitmap out = Bitmap.createBitmap(w + 2, h + 2, Bitmap.Config.ARGB_8888);
        try {
            int[] pixels = new int[w * h];
            image.getPixels(pixels, 0, w, 0, 0, w, h);
            out.setPixels(pixels, 0, w, 1, 1, w, h);
            final int black = 0xFF000000;
            List<List<int[]>> border = chunk.border(w, h);
            for (int[] r : border.get(0)) for (int x = r[0]; x < r[1]; x++) out.setPixel(x + 1, 0, black);
            for (int[] r : border.get(1)) for (int y = r[0]; y < r[1]; y++) out.setPixel(0, y + 1, black);
            for (int[] r : border.get(2)) for (int x = r[0]; x < r[1]; x++) out.setPixel(x + 1, h + 1, black);
            for (int[] r : border.get(3)) for (int y = r[0]; y < r[1]; y++) out.setPixel(w + 1, y + 1, black);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream(png.length + 1024);
            if (!out.compress(Bitmap.CompressFormat.PNG, 100, bytes)) return null;
            return bytes.toByteArray();
        } finally {
            image.recycle();
            out.recycle();
        }
    }

    private long lastMemory;

    private void memory() {
        long now = System.currentTimeMillis();
        if (now - lastMemory < 1000) return;
        lastMemory = now;
        Runtime r = Runtime.getRuntime();
        Bundle b = new Bundle();
        b.putLong(KEY_USED, r.totalMemory() - r.freeMemory());
        b.putLong(KEY_MAX, ApkDecompiler.maxMemory());
        emit(EV_MEMORY, b);
    }

    private void progress(int done, int total, int errors, int warnings) {
        Bundle b = new Bundle();
        b.putInt(KEY_DONE, done);
        b.putInt(KEY_TOTAL, total);
        b.putInt(KEY_ERRORS, errors);
        b.putInt(KEY_WARNINGS, warnings);
        emit(EV_PROGRESS, b);
    }

    private void current(String className) {
        Bundle b = new Bundle();
        b.putString(KEY_CLASS, className);
        emit(EV_CLASS, b);
    }

    private void log(String line) {
        Bundle b = new Bundle();
        b.putString(KEY_MESSAGE, line);
        emit(EV_LOG, b);
    }

    private void stage(String stage) {
        Bundle b = new Bundle();
        b.putString(KEY_STAGE, stage);
        emit(EV_STAGE, b);
    }

    @Override
    public void onDestroy() {
        thread.quitSafely();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        super.onDestroy();
        /* nothing else lives in this process: a fresh heap for the next job */
        main.postDelayed(() -> Process.killProcess(Process.myPid()), 300);
    }
}
