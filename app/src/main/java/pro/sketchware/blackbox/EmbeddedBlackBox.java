package pro.sketchware.blackbox;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import top.niunaijun.blackbox.BlackBoxCore;
import top.niunaijun.blackbox.app.configuration.ClientConfiguration;
import top.niunaijun.blackbox.entity.pm.InstallResult;

/**
 * The BlackBox virtual engine (sideprojects/NewBlackbox, module Bcore) embedded in Sketchware:
 * "Run As Emulator" installs the built APK inside the engine and launches it, no external app.
 * <p>
 * The engine runs the guest apps in Sketchware's own stub processes ({@code :p0..:p49}) and keeps
 * its virtual system services in {@code :black}. Those processes are initialized when they start
 * ({@link #attachBaseContext} / {@link #onCreate} from {@code SketchApplication}); the main process
 * only initializes the engine the first time it's used, so Sketchware's normal work isn't affected.
 */
public final class EmbeddedBlackBox {

    private static final String TAG = "EmbeddedBlackBox";
    public static final int USER_ID = 0;

    private static volatile boolean mainInitialized;
    private static Application application;
    private static Context baseContext;

    private EmbeddedBlackBox() {
    }

    // ------------------------------------------------------------------ process / lifecycle

    private static String processName;

    /** Name of the current process, read without any framework call (works in attachBaseContext). */
    public static String currentProcessName() {
        if (processName != null) return processName;
        String name = null;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            name = Application.getProcessName();
        }
        if (name == null || name.isEmpty()) {
            try (InputStream in = new FileInputStream("/proc/self/cmdline")) {
                byte[] buffer = new byte[256];
                int length = in.read(buffer);
                int end = 0;
                while (end < length && buffer[end] != 0) end++;
                name = new String(buffer, 0, end);
            } catch (Exception e) {
                name = "";
            }
        }
        processName = name;
        return name;
    }

    /**
     * The IDE's own extra processes (Compose Preview, APK → Module decompiler, JUnit runner): normal app processes,
     * not BlackBox ones.
     */
    public static boolean isIdeSideProcess(String name) {
        return name.endsWith(pro.sketchware.compose.ComposePreviewActivity.PROCESS_SUFFIX)
                || name.endsWith(pro.sketchware.apk.module.ApkDecompileService.PROCESS_SUFFIX)
                || name.endsWith(pro.sketchware.inspector.InspectorCodeService.PROCESS_SUFFIX)
                || name.endsWith(":junit");
    }

    /** @return true for the processes of the engine (guest apps and the virtual system server) */
    public static boolean isEngineProcess(Context context) {
        String name = currentProcessName();
        if (isIdeSideProcess(name)) return false;
        return !name.isEmpty() && !name.equals(context.getPackageName()) && name.startsWith(context.getPackageName() + ":");
    }

    /** Called from {@code Application.attachBaseContext} with the original base context. */
    public static void attachBaseContext(Application app, Context base) {
        application = app;
        baseContext = base;
        if (!isEngineProcess(base)) return;
        try {
            BlackBoxCore.get().closeCodeInit();
        } catch (Throwable t) {
            Log.w(TAG, "closeCodeInit", t);
        }
        try {
            BlackBoxCore.get().onBeforeMainApplicationAttach(app, base);
            BlackBoxCore.get().doAttachBaseContext(base, new Configuration(base));
            BlackBoxCore.get().onAfterMainApplicationAttach(app, base);
        } catch (Throwable t) {
            Log.e(TAG, "Engine attach failed in " + currentProcessName(), t);
        }
    }

    /** Called from {@code Application.onCreate} in engine processes. */
    public static void onCreate() {
        try {
            // the AI's view of the guest apps (sk-device / AI tester), not in the virtual system server
            if (!currentProcessName().endsWith(":black") && baseContext != null) {
                pro.sketchware.deviceagent.GuestInspector.install(baseContext.getFilesDir());
            }
        } catch (Throwable t) {
            Log.w(TAG, "GuestInspector", t);
        }
        try {
            BlackBoxCore.get().doCreate();
        } catch (Throwable t) {
            Log.e(TAG, "Engine create failed in " + currentProcessName(), t);
        }
    }

    /** Initializes the engine in the main process on first use. Must be called on the main thread. */
    public static synchronized boolean ensureMainInitialized() {
        if (mainInitialized) return true;
        if (application == null || baseContext == null) return false;
        // The engine installs its own crash handler: keep Sketchware's one in the main process
        Thread.UncaughtExceptionHandler sketchwareHandler = Thread.getDefaultUncaughtExceptionHandler();
        try {
            BlackBoxCore.get().closeCodeInit();
        } catch (Throwable ignored) {
        }
        try {
            BlackBoxCore.get().doAttachBaseContext(baseContext, new Configuration(baseContext));
            BlackBoxCore.get().doCreate();
            mainInitialized = true;
        } catch (Throwable t) {
            Log.e(TAG, "Engine init failed in the main process", t);
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(sketchwareHandler);
        }
        return mainInitialized;
    }

    private static final class Configuration extends ClientConfiguration {
        private final String hostPackage;

        Configuration(Context context) {
            hostPackage = context.getPackageName();
        }

        @Override
        public String getHostPackageName() {
            return hostPackage;
        }

        @Override
        public boolean isEnableDaemonService() {
            return false;
        }

        @Override
        public boolean isEnableLogcat() {
            return false;
        }

        /** Never upload logs of the user's apps to the engine author's server. */
        @Override
        public String getLogSenderChatId() {
            return null;
        }
    }

    // ------------------------------------------------------------------ public API

    public interface Callback {
        void onProgress(String message);

        void onDone(@Nullable String packageName, @Nullable String error);
    }

    private static final Handler mainHandler = new Handler(Looper.getMainLooper());

    /** Installs (or updates) the APK inside the engine and launches it. */
    public static void runApk(Activity activity, File apk) {
        if (!checkAllFilesAccess(activity)) return;
        if (!apk.isFile()) {
            pro.sketchware.utility.SketchwareUtil.toastError(activity.getString(R.string.emulator_no_apk));
            return;
        }
        android.app.ProgressDialog progress = new android.app.ProgressDialog(activity);
        progress.setMessage(activity.getString(R.string.emulator_starting));
        progress.setCancelable(false);
        progress.show();
        installAndLaunch(activity, apk, new Callback() {
            @Override
            public void onProgress(String message) {
                progress.setMessage(message);
            }

            @Override
            public void onDone(@Nullable String packageName, @Nullable String error) {
                try {
                    progress.dismiss();
                } catch (Exception ignored) {
                }
                if (error != null) {
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.emulator_title)
                            .setMessage(error)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                }
            }
        });
    }

    public static void installAndLaunch(Activity activity, File apk, Callback callback) {
        if (!ensureMainInitialized()) {
            callback.onDone(null, activity.getString(R.string.emulator_engine_failed));
            return;
        }
        callback.onProgress(activity.getString(R.string.emulator_installing));
        new Thread(() -> {
            String error = null;
            String packageName = null;
            try {
                // Copy first: the build output can be rewritten by the next build while installing
                File copy = new File(activity.getCacheDir(), "emulator/run.apk");
                File parent = copy.getParentFile();
                if (parent != null) parent.mkdirs();
                try (InputStream in = new FileInputStream(apk); OutputStream out = new FileOutputStream(copy)) {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                }
                InstallResult result = BlackBoxCore.get().installPackageAsUser(copy, USER_ID);
                if (result != null && result.success) {
                    packageName = result.packageName;
                } else {
                    error = result != null && result.msg != null ? result.msg : "Install failed";
                }
            } catch (Throwable t) {
                Log.e(TAG, "Install failed", t);
                error = t.toString();
            }
            String finalPackage = packageName;
            String finalError = error;
            mainHandler.post(() -> {
                if (finalError != null || finalPackage == null) {
                    callback.onDone(null, activity.getString(R.string.emulator_install_failed, finalError));
                    return;
                }
                callback.onDone(finalPackage, launch(activity, finalPackage));
            });
        }, "EmulatorInstall").start();
    }

    /**
     * Apply Changes: updates the APK inside the engine (the old instance is killed, its data is kept)
     * and starts it again; the app's Apply Changes agent reopens the Activity that was on screen.
     */
    public static void hotSwap(Activity activity, File apk, String restoreExtra) {
        if (!checkAllFilesAccess(activity)) return;
        if (!apk.isFile()) {
            pro.sketchware.utility.SketchwareUtil.toastError(activity.getString(R.string.emulator_no_apk));
            return;
        }
        if (!ensureMainInitialized()) {
            pro.sketchware.utility.SketchwareUtil.toastError(activity.getString(R.string.emulator_engine_failed));
            return;
        }
        pro.sketchware.utility.SketchwareUtil.toast(activity.getString(R.string.apply_changes_emulator_swapping));
        new Thread(() -> {
            String error = null;
            String packageName = null;
            try {
                File copy = new File(activity.getCacheDir(), "emulator/run.apk");
                File parent = copy.getParentFile();
                if (parent != null) parent.mkdirs();
                try (InputStream in = new FileInputStream(apk); OutputStream out = new FileOutputStream(copy)) {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                }
                InstallResult result = BlackBoxCore.get().installPackageAsUser(copy, USER_ID);
                if (result != null && result.success) {
                    packageName = result.packageName;
                    Intent launch = BlackBoxCore.getBPackageManager().getLaunchIntentForPackage(packageName, USER_ID);
                    if (launch == null) {
                        error = activity.getString(R.string.emulator_launch_failed, packageName);
                    } else {
                        launch.putExtra(restoreExtra, true);
                        BlackBoxCore.get().startActivity(launch, USER_ID);
                    }
                } else {
                    error = result != null && result.msg != null ? result.msg : "Install failed";
                }
            } catch (Throwable t) {
                Log.e(TAG, "Hot swap failed", t);
                error = t.toString();
            }
            String finalError = error;
            mainHandler.post(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (finalError != null) {
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.emulator_title)
                            .setMessage(finalError)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                } else {
                    pro.sketchware.utility.SketchwareUtil.toast(activity.getString(R.string.apply_changes_applied));
                }
            });
        }, "EmulatorHotSwap").start();
    }

    /** {@link #ensureMainInitialized} from a background thread (waits for the main thread, up to 20 s). */
    public static boolean initializeFromAnyThread() {
        if (mainInitialized) return true;
        if (Looper.myLooper() == Looper.getMainLooper()) return ensureMainInitialized();
        java.util.concurrent.CountDownLatch done = new java.util.concurrent.CountDownLatch(1);
        new Handler(Looper.getMainLooper()).post(() -> {
            try {
                ensureMainInitialized();
            } finally {
                done.countDown();
            }
        });
        try {
            done.await(20, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
        }
        return mainInitialized;
    }

    /**
     * How many guest-app processes are alive (the engine's stub processes; not the main process, the virtual system
     * server or the IDE's own side processes). Cheap: Sketchware's own processes from the ActivityManager.
     */
    public static int runningGuestCount(Context context) {
        int count = 0;
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) context.getSystemService(Context.ACTIVITY_SERVICE);
            List<android.app.ActivityManager.RunningAppProcessInfo> processes = am == null ? null : am.getRunningAppProcesses();
            if (processes == null) return 0;
            String main = context.getPackageName();
            for (android.app.ActivityManager.RunningAppProcessInfo info : processes) {
                String name = info.processName == null ? "" : info.processName;
                if (name.isEmpty() || name.equals(main) || name.endsWith(":black") || name.endsWith(":daemon")
                        || isIdeSideProcess(name)) continue;
                count++;
            }
        } catch (Throwable ignored) {
        }
        return count;
    }

    /** Whether the engine already runs in the main process (it was used since Sketchware started). */
    public static boolean isMainInitialized() {
        return mainInitialized;
    }

    /** Sketchware's own files folder (also in the guest processes, where the app's context is redirected). */
    @Nullable
    public static File hostFilesDir() {
        return baseContext == null ? null : baseContext.getFilesDir();
    }

    /** Whether the app is installed in the engine (false when the engine wasn't started yet). */
    public static boolean isInstalled(String packageName) {
        if (!mainInitialized) {
            // don't start the engine for nothing: its install folder (BEnvironment.getAppDir) tells
            Context context = baseContext;
            File dataDir = context == null || context.getCacheDir() == null ? null : context.getCacheDir().getParentFile();
            if (dataDir == null || !new File(dataDir, "blackbox/data/app/" + packageName).isDirectory()) return false;
        }
        if (!initializeFromAnyThread()) return false;
        try {
            return BlackBoxCore.get().isInstalled(packageName, USER_ID);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * Installs (or updates) the APK in the engine without UI, on the calling (background) thread; the engine must
     * already run ({@link #isMainInitialized}).
     *
     * @return null on success, or an error message
     */
    @Nullable
    public static String install(Context context, File apk) {
        if (!initializeFromAnyThread()) return context.getString(R.string.emulator_engine_failed);
        try {
            File copy = new File(context.getCacheDir(), "emulator/agent.apk");
            File parent = copy.getParentFile();
            if (parent != null) parent.mkdirs();
            try (InputStream in = new FileInputStream(apk); OutputStream out = new FileOutputStream(copy)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            }
            InstallResult result = BlackBoxCore.get().installPackageAsUser(copy, USER_ID);
            if (result != null && result.success) return null;
            return result != null && result.msg != null ? result.msg : "Install failed";
        } catch (Throwable t) {
            Log.e(TAG, "Install failed", t);
            return t.toString();
        }
    }

    /** @return null on success, or an error message */
    @Nullable
    public static String launch(Context context, String packageName) {
        if (!ensureMainInitialized()) return context.getString(R.string.emulator_engine_failed);
        try {
            if (BlackBoxCore.get().launchApk(packageName, USER_ID)) {
                rememberLaunched(context, packageName);
                return null;
            }
            return context.getString(R.string.emulator_launch_failed, packageName);
        } catch (Throwable t) {
            Log.e(TAG, "Launch failed", t);
            return context.getString(R.string.emulator_launch_failed, packageName) + "\n" + t;
        }
    }

    public static List<ApplicationInfo> installedApps() {
        if (!ensureMainInitialized()) return new ArrayList<>();
        try {
            List<ApplicationInfo> apps = BlackBoxCore.get().getInstalledApplications(0, USER_ID);
            return apps != null ? apps : new ArrayList<>();
        } catch (Throwable t) {
            Log.e(TAG, "getInstalledApplications failed", t);
            return new ArrayList<>();
        }
    }

    public static void uninstall(String packageName) {
        if (!ensureMainInitialized()) return;
        try {
            BlackBoxCore.get().uninstallPackageAsUser(packageName, USER_ID);
        } catch (Throwable t) {
            Log.e(TAG, "Uninstall failed", t);
        }
    }

    /* Sketchware Arena: the files of a guest app (file browser of the emulator apps screen) */

    /** label → folder: the guest app's data, device-protected data, external data and install folder. */
    public static java.util.LinkedHashMap<String, File> appFolders(Context context, String packageName) {
        java.util.LinkedHashMap<String, File> out = new java.util.LinkedHashMap<>();
        if (!ensureMainInitialized()) return out;
        try {
            out.put(context.getString(R.string.emulator_files_data),
                    top.niunaijun.blackbox.core.env.BEnvironment.getDataDir(packageName, USER_ID));
            out.put(context.getString(R.string.emulator_files_de_data),
                    top.niunaijun.blackbox.core.env.BEnvironment.getDeDataDir(packageName, USER_ID));
            out.put(context.getString(R.string.emulator_files_external),
                    top.niunaijun.blackbox.core.env.BEnvironment.getExternalDataDir(packageName, USER_ID));
            out.put(context.getString(R.string.emulator_files_install),
                    top.niunaijun.blackbox.core.env.BEnvironment.getAppDir(packageName));
        } catch (Throwable t) {
            Log.e(TAG, "appFolders failed", t);
        }
        return out;
    }

    /* Sketchware Arena: the floating emulator button reopens the last app launched in BlackBox */

    private static final String PREFS = "embedded_blackbox";
    private static final String KEY_LAST = "last_launched";

    private static void rememberLaunched(Context context, String packageName) {
        try {
            context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                    .edit().putString(KEY_LAST, packageName).apply();
        } catch (Throwable ignored) {
        }
    }

    /** The package last launched in the engine (null when none, or it was uninstalled since). */
    @Nullable
    public static String lastLaunched(Context context) {
        String pkg = context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST, null);
        if (pkg == null) return null;
        if (mainInitialized && !isInstalled(pkg)) return null;
        return pkg;
    }

    /**
     * Stops every app running in the engine (leaving the project). Off the main thread: the engine calls are binder
     * calls to the virtual system server. Guest processes left over are killed (same uid, so this is allowed).
     */
    public static void stopAll(Context context) {
        if (runningGuestCount(context) == 0) return;
        Context app = context.getApplicationContext();
        new Thread(() -> {
            if (mainInitialized) {
                try {
                    for (ApplicationInfo info : installedApps()) stop(info.packageName);
                } catch (Throwable t) {
                    Log.e(TAG, "stopAll failed", t);
                }
            }
            try {
                android.app.ActivityManager am = (android.app.ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
                List<android.app.ActivityManager.RunningAppProcessInfo> processes = am == null ? null : am.getRunningAppProcesses();
                if (processes == null) return;
                String main = app.getPackageName();
                for (android.app.ActivityManager.RunningAppProcessInfo info : processes) {
                    String name = info.processName == null ? "" : info.processName;
                    if (name.isEmpty() || name.equals(main) || name.endsWith(":black") || name.endsWith(":daemon")
                            || isIdeSideProcess(name) || info.pid == android.os.Process.myPid()) continue;
                    android.os.Process.killProcess(info.pid);
                }
            } catch (Throwable ignored) {
            }
        }, "EmulatorStopAll").start();
    }

    /** Stops the guest app's processes (so edited files aren't overwritten by the running app). */
    public static void stop(String packageName) {
        if (!ensureMainInitialized()) return;
        try {
            BlackBoxCore.get().stopPackage(packageName, USER_ID);
        } catch (Throwable t) {
            Log.e(TAG, "stopPackage failed", t);
        }
    }

    /** Deletes the guest app's data (like "Clear storage"). */
    public static void clearData(String packageName) {
        if (!ensureMainInitialized()) return;
        try {
            BlackBoxCore.get().clearPackage(packageName, USER_ID);
        } catch (Throwable t) {
            Log.e(TAG, "clearPackage failed", t);
        }
    }

    /** Android 11+: the engine needs all-files access to redirect the guest apps' storage. */
    public static boolean checkAllFilesAccess(Activity activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || Environment.isExternalStorageManager()) return true;
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.emulator_title)
                .setMessage(R.string.emulator_all_files_access)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.emulator_grant, (d, w) -> {
                    try {
                        activity.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + activity.getPackageName())));
                    } catch (Exception e) {
                        activity.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                })
                .show();
        return false;
    }
}
