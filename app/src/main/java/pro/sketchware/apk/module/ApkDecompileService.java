package pro.sketchware.apk.module;

import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.List;

import pro.sketchware.modules.AndroidModules;

/**
 * APK → Module / ZIP in the separate {@code :apkdecompile} process: jadx needs a lot of memory on big APKs, and
 * running out of it there only ends that process (the screen sees the binder die and says so) instead of the IDE.
 * The process is killed when the screen unbinds (done or cancelled), so every run starts with a clean heap.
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

    private Messenger messenger;
    private HandlerThread thread;
    /** the screen of the running job (for the crash handler) */
    private static volatile Messenger client;

    @Override
    public void onCreate() {
        super.onCreate();
        /* anything that escapes (out of memory in a jadx thread…): tell the screen, then end this process only */
        Thread.setDefaultUncaughtExceptionHandler((t, e) -> {
            Messenger to = client;
            if (to != null) {
                try {
                    send(to, EV_ERROR, errorBundle(e));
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
                if (msg.what == MSG_RUN && msg.replyTo != null) {
                    Bundle data = new Bundle(msg.getData());
                    Messenger replyTo = msg.replyTo;
                    /* jadx recurses deeply on big methods: a thread with a big stack */
                    new Thread(null, () -> run(data, replyTo), "apk-decompile", 64L << 20).start();
                }
            }
        });
    }

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        /* done or cancelled: end the process (stops jadx's threads, frees the heap) */
        new Handler(Looper.getMainLooper()).postDelayed(() -> Process.killProcess(Process.myPid()), 100);
        return false;
    }

    private void run(Bundle data, Messenger replyTo) {
        client = replyTo;
        File apk = new File(data.getString(KEY_APK, ""));
        String mode = data.getString(KEY_MODE, MODE_ZIP);
        File base = new File(getCacheDir(), "apk_module");
        File out = new File(base, "out");
        long started = System.currentTimeMillis();
        try {
            stage(replyTo, "inspect");
            ApkProjects.Info info = ApkProjects.inspect(apk);
            if (info.dexFiles == 0) throw new IllegalArgumentException(info.splitApk ? "split" : "nodex");
            int threads = threads();
            int chunk = chunkClasses();
            Bundle about = new Bundle();
            about.putInt(KEY_THREADS, threads);
            about.putInt(KEY_CHUNK, chunk);
            about.putLong(KEY_MAX, Runtime.getRuntime().maxMemory());
            about.putLong(KEY_APK_SIZE, apk.length());
            about.putInt(KEY_DEX_FILES, info.dexFiles);
            about.putInt(KEY_NATIVE_LIBS, info.nativeLibraries);
            about.putBoolean(KEY_KOTLIN, info.kotlin);
            about.putBoolean(KEY_COMPOSE, info.compose);
            about.putBoolean(KEY_FLUTTER, info.flutter);
            send(replyTo, EV_INFO, about);

            ApkDecompiler.Result result = ApkDecompiler.decompile(apk, out, new File(base, "work"), threads, chunk,
                    ApkDecompileService::toSourceNinePatch, new ApkDecompiler.Listener() {
                        @Override
                        public void stage(String stage) {
                            ApkDecompileService.stage(replyTo, stage);
                        }

                        @Override
                        public void progress(int done, int total, int errors, int warnings) {
                            Bundle b = new Bundle();
                            b.putInt(KEY_DONE, done);
                            b.putInt(KEY_TOTAL, total);
                            b.putInt(KEY_ERRORS, errors);
                            b.putInt(KEY_WARNINGS, warnings);
                            send(replyTo, EV_PROGRESS, b);
                        }

                        @Override
                        public void chunk(int index, int count, int classes) {
                            Bundle b = new Bundle();
                            b.putInt(KEY_INDEX, index);
                            b.putInt(KEY_COUNT, count);
                            b.putInt(KEY_CLASSES, classes);
                            send(replyTo, EV_CHUNK, b);
                        }

                        @Override
                        public void current(String className) {
                            Bundle b = new Bundle();
                            b.putString(KEY_CLASS, className);
                            send(replyTo, EV_CLASS, b);
                        }

                        @Override
                        public void memory(long used, long max) {
                            Bundle b = new Bundle();
                            b.putLong(KEY_USED, used);
                            b.putLong(KEY_MAX, max);
                            send(replyTo, EV_MEMORY, b);
                        }

                        @Override
                        public void log(String line) {
                            ApkDecompileService.log(replyTo, line);
                        }
                    });

            stage(replyTo, "fix");
            ApkProjects.Fixes fixes = ApkProjects.fixSourceSet(result.appDir);
            File javaDir = new File(result.appDir, "src/main/java");
            Bundle done = new Bundle();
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
            log(replyTo, "jniLibs: " + fixes.nativeLibraries + ", Java resources: " + fixes.javaResources
                    + ", signature files removed: " + fixes.signatureFiles);

            boolean kotlin = data.getBoolean(KEY_KOTLIN_OUTPUT, false);
            if (kotlin) {
                stage(replyTo, "kotlin");
                /* jadx is done: its memory is free for the converter */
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
                                send(replyTo, EV_KOTLIN, b);
                                memory(replyTo);
                            }

                            @Override
                            public void current(String file) {
                                Bundle b = new Bundle();
                                b.putString(KEY_CLASS, file);
                                send(replyTo, EV_CLASS, b);
                            }

                            @Override
                            public void log(String line) {
                                ApkDecompileService.log(replyTo, line);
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
                stage(replyTo, "module");
                File modulesDir = new File(data.getString(KEY_MODULES_DIR, ""));
                AndroidModules.Module module = ApkProjects.toModule(result.appDir, modulesDir,
                        data.getString(KEY_NAME, "decompiled"), data.getString(KEY_PACKAGE));
                done.putString(KEY_RESULT, module.name);
            } else {
                stage(replyTo, "zip");
                File zip = new File(data.getString(KEY_ZIP, ""));
                ApkProjects.zip(result.projectDir, zip, data.getString(KEY_NAME, "decompiled"));
                done.putString(KEY_RESULT, zip.getAbsolutePath());
            }
            done.putLong(KEY_MILLIS, System.currentTimeMillis() - started);
            send(replyTo, EV_DONE, done);
        } catch (Throwable t) {
            if (t instanceof OutOfMemoryError) System.gc();
            send(replyTo, EV_ERROR, errorBundle(t));
        } finally {
            ApkDecompiler.deleteRecursively(out);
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
        long max = Runtime.getRuntime().maxMemory();
        int cores = Runtime.getRuntime().availableProcessors();
        return max >= 350L << 20 && cores >= 2 ? 2 : 1;
    }

    /**
     * Top-level classes per part: ~1400 with a 512 MB heap (a 5000-class APK stays under 60% of it on a JVM), fewer
     * on smaller heaps. The decompiler makes parts smaller by itself if memory still gets tight.
     */
    private static int chunkClasses() {
        long maxMb = Runtime.getRuntime().maxMemory() >> 20;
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

    private static long lastMemory;

    private static void memory(Messenger to) {
        long now = System.currentTimeMillis();
        if (now - lastMemory < 1000) return;
        lastMemory = now;
        Runtime r = Runtime.getRuntime();
        Bundle b = new Bundle();
        b.putLong(KEY_USED, r.totalMemory() - r.freeMemory());
        b.putLong(KEY_MAX, r.maxMemory());
        send(to, EV_MEMORY, b);
    }

    private static void log(Messenger to, String line) {
        Bundle b = new Bundle();
        b.putString(KEY_MESSAGE, line);
        send(to, EV_LOG, b);
    }

    private static void stage(Messenger to, String stage) {
        Bundle b = new Bundle();
        b.putString(KEY_STAGE, stage);
        send(to, EV_STAGE, b);
    }

    private static void send(Messenger to, int what, Bundle data) {
        Message m = Message.obtain(null, what);
        m.setData(data);
        try {
            to.send(m);
        } catch (RemoteException ignored) {
            /* the screen is gone: the unbind ends this process */
        }
    }

    @Override
    public void onDestroy() {
        thread.quitSafely();
        super.onDestroy();
    }
}
