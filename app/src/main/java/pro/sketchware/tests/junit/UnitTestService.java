package pro.sketchware.tests.junit;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.Process;
import android.os.RemoteException;

import org.junit.runner.Description;
import org.junit.runner.JUnitCore;
import org.junit.runner.Request;
import org.junit.runner.Result;
import org.junit.runner.notification.Failure;
import org.junit.runner.notification.RunListener;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

import dalvik.system.DexClassLoader;

/**
 * Runs the project's JUnit tests in the separate {@code :junit} process (a crash, {@code System.exit} or an
 * endless loop in a test can't take the IDE down; the process is killed after every run so each run starts clean).
 * The project's classes are loaded child-first on top of the Android framework; only JUnit / Hamcrest come from the
 * IDE, so the project's own library versions are used.
 */
public class UnitTestService extends Service {

    public static final int MSG_RUN = 1;

    public static final int EV_PID = 10;
    public static final int EV_STARTED = 11;
    public static final int EV_FINISHED = 12;
    public static final int EV_DONE = 13;
    public static final int EV_ERROR = 14;

    public static final String KEY_DEX = "dex";
    public static final String KEY_CLASSES = "classes";
    public static final String KEY_NATIVE = "native";
    public static final String KEY_CLASS = "class";
    public static final String KEY_METHOD = "method";
    /** passed / failed / ignored / skipped (assumption failed) */
    public static final String KEY_STATUS = "status";
    public static final String KEY_TRACE = "trace";
    public static final String KEY_MESSAGE = "message";
    public static final String KEY_OUTPUT = "output";
    public static final String KEY_MILLIS = "millis";
    public static final String KEY_PID = "pid";
    public static final String KEY_RUN = "run";
    public static final String KEY_FAILED = "failed";
    public static final String KEY_IGNORED = "ignored";

    private static final int MAX_TEXT = 20_000;

    private Messenger messenger;
    private HandlerThread thread;

    @Override
    public void onCreate() {
        super.onCreate();
        thread = new HandlerThread("junit");
        thread.start();
        messenger = new Messenger(new Handler(thread.getLooper()) {
            @Override
            public void handleMessage(Message msg) {
                if (msg.what == MSG_RUN && msg.replyTo != null) run(msg.getData(), msg.replyTo);
            }
        });
    }

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        // a fresh process for the next run (static state of the project's classes, threads the tests left behind)
        new Handler(Looper.getMainLooper()).postDelayed(() -> Process.killProcess(Process.myPid()), 100);
        return false;
    }

    private static void send(Messenger to, int what, Bundle data) {
        Message m = Message.obtain(null, what);
        m.setData(data);
        try {
            to.send(m);
        } catch (RemoteException ignored) {
        }
    }

    private static String cut(String s) {
        if (s == null) return "";
        return s.length() > MAX_TEXT ? s.substring(0, MAX_TEXT) + "\n…" : s;
    }

    /** Parent of the project's class loader: the Android framework, plus JUnit / Hamcrest from the IDE. */
    static final class JUnitParent extends ClassLoader {
        private final ClassLoader app;

        JUnitParent(ClassLoader app) {
            super(ClassLoader.getSystemClassLoader().getParent());
            this.app = app;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("org.junit.") || name.startsWith("junit.") || name.startsWith("org.hamcrest.")) {
                return app.loadClass(name);
            }
            return super.loadClass(name, resolve);
        }
    }

    private void run(Bundle request, Messenger reply) {
        Bundle pid = new Bundle();
        pid.putInt(KEY_PID, Process.myPid());
        send(reply, EV_PID, pid);
        PrintStream originalOut = System.out;
        PrintStream originalErr = System.err;
        try {
            ArrayList<String> dexFiles = request.getStringArrayList(KEY_DEX);
            ArrayList<String> classNames = request.getStringArrayList(KEY_CLASSES);
            if (dexFiles == null || classNames == null) throw new IllegalArgumentException("Nothing to run");
            /* Android 14+: dynamically loaded DEX files must be read-only, and inside the app's own storage */
            File dir = new File(getCodeCacheDir(), "junit");
            deleteRecursive(dir);
            dir.mkdirs();
            List<String> local = new ArrayList<>();
            int i = 0;
            for (String dex : dexFiles) {
                File target = new File(dir, (i++) + ".dex");
                Files.copy(new File(dex).toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
                //noinspection ResultOfMethodCallIgnored
                target.setReadOnly();
                local.add(target.getAbsolutePath());
            }
            ClassLoader loader = new DexClassLoader(String.join(File.pathSeparator, local), dir.getAbsolutePath(),
                    request.getString(KEY_NATIVE), new JUnitParent(getClassLoader()));
            Thread.currentThread().setContextClassLoader(loader);

            List<Class<?>> classes = new ArrayList<>();
            for (String name : classNames) {
                try {
                    classes.add(Class.forName(name, false, loader));
                } catch (Throwable t) {
                    Bundle b = new Bundle();
                    b.putString(KEY_CLASS, name);
                    b.putString(KEY_METHOD, "(loading the class)");
                    b.putString(KEY_STATUS, "failed");
                    b.putString(KEY_MESSAGE, String.valueOf(t));
                    b.putString(KEY_TRACE, cut(android.util.Log.getStackTraceString(t)));
                    send(reply, EV_FINISHED, b);
                }
            }

            ByteArrayOutputStream output = new ByteArrayOutputStream();
            PrintStream capture = new PrintStream(output, true);
            System.setOut(capture);
            System.setErr(capture);

            JUnitCore core = new JUnitCore();
            core.addListener(new RunListener() {
                private long started;
                private String status;
                private Failure failure;

                @Override
                public void testStarted(Description d) {
                    output.reset();
                    started = System.currentTimeMillis();
                    status = "passed";
                    failure = null;
                    Bundle b = new Bundle();
                    b.putString(KEY_CLASS, d.getClassName());
                    b.putString(KEY_METHOD, d.getMethodName());
                    send(reply, EV_STARTED, b);
                }

                @Override
                public void testFailure(Failure f) {
                    if (f.getDescription().getMethodName() == null) {
                        // @BeforeClass / class rule failed: report it as its own entry
                        report(f.getDescription(), "failed", f, 0);
                        return;
                    }
                    status = "failed";
                    failure = f;
                }

                @Override
                public void testAssumptionFailure(Failure f) {
                    status = "skipped";
                    failure = f;
                }

                @Override
                public void testIgnored(Description d) {
                    report(d, "ignored", null, 0);
                }

                @Override
                public void testFinished(Description d) {
                    report(d, status, failure, System.currentTimeMillis() - started);
                }

                private void report(Description d, String s, Failure f, long millis) {
                    Bundle b = new Bundle();
                    b.putString(KEY_CLASS, d.getClassName());
                    b.putString(KEY_METHOD, d.getMethodName() == null ? "(class setup)" : d.getMethodName());
                    b.putString(KEY_STATUS, s);
                    b.putLong(KEY_MILLIS, millis);
                    capture.flush();
                    b.putString(KEY_OUTPUT, cut(output.toString()));
                    if (f != null) {
                        b.putString(KEY_MESSAGE, cut(f.getMessage() == null ? String.valueOf(f.getException()) : f.getMessage()));
                        b.putString(KEY_TRACE, cut(f.getTrace()));
                    }
                    send(reply, EV_FINISHED, b);
                }
            });
            long start = System.currentTimeMillis();
            Result result = core.run(Request.classes(classes.toArray(new Class<?>[0])));
            System.setOut(originalOut);
            System.setErr(originalErr);
            Bundle done = new Bundle();
            done.putInt(KEY_RUN, result.getRunCount());
            done.putInt(KEY_FAILED, result.getFailureCount());
            done.putInt(KEY_IGNORED, result.getIgnoreCount());
            done.putLong(KEY_MILLIS, System.currentTimeMillis() - start);
            send(reply, EV_DONE, done);
        } catch (Throwable t) {
            System.setOut(originalOut);
            System.setErr(originalErr);
            Bundle b = new Bundle();
            b.putString(KEY_MESSAGE, cut(android.util.Log.getStackTraceString(t)));
            send(reply, EV_ERROR, b);
        }
    }

    private static void deleteRecursive(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteRecursive(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (thread != null) thread.quitSafely();
    }
}
