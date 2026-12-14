package pro.sketchware.build;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.File;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;

import a.a.a.eC;
import a.a.a.hC;
import a.a.a.iC;
import a.a.a.jC;
import a.a.a.kC;
import a.a.a.wq;
import mod.hey.studios.build.BuildSettings;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Sketchware Arena: background build. While a project is open, every second the editor checks whether the project
 * changed (blocks, views, components, resources, Java / XML files, libraries…). When it did, the parts that changed
 * are built in the background with the fast (incremental) build – generated code, AAPT2 resources, only the changed
 * Java / Kotlin files, only the changed classes to DEX – so the caches are ready and pressing Run only merges, packs
 * and signs the APK.
 */
public final class BackgroundPrebuild {

    /** Per-project build setting (Build settings sheet), on by default. */
    public static final String SETTING_BACKGROUND_BUILD = "background_build";

    /** One build at a time: a Run waits for the background build (whose work it reuses). */
    public static final ReentrantLock LOCK = new ReentrantLock();

    /** The project data files that are covered by the in-memory signature (they change on every save). */
    private static final List<String> SAVED_DATA = Arrays.asList("view", "logic", "file", "library", "resource", "project");
    private static final int MAX_FILES = 8000;

    private static int startedActivities;
    private static boolean callbacksRegistered;

    private BackgroundPrebuild() {
    }

    // ------------------------------------------------------------------ app in the foreground

    /** Tracks whether Sketchware is in the foreground (no background builds while the user is in another app). */
    public static synchronized void register(@NonNull Application app) {
        if (callbacksRegistered) return;
        callbacksRegistered = true;
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
            }

            @Override
            public void onActivityStarted(@NonNull Activity activity) {
                synchronized (BackgroundPrebuild.class) {
                    startedActivities++;
                }
            }

            @Override
            public void onActivityResumed(@NonNull Activity activity) {
            }

            @Override
            public void onActivityPaused(@NonNull Activity activity) {
            }

            @Override
            public void onActivityStopped(@NonNull Activity activity) {
                synchronized (BackgroundPrebuild.class) {
                    startedActivities = Math.max(0, startedActivities - 1);
                }
            }

            @Override
            public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(@NonNull Activity activity) {
            }
        });
    }

    public static synchronized boolean isAppInForeground() {
        return startedActivities > 0;
    }

    // ------------------------------------------------------------------ conditions

    public static boolean isEnabled(@NonNull String scId) {
        BuildSettings settings = new BuildSettings(scId);
        return !"false".equals(settings.getValue(SETTING_BACKGROUND_BUILD, "true"))
                && !"false".equals(settings.getValue(BuildSettings.SETTING_INCREMENTAL_BUILD, "true"));
    }

    /** Not in power saving mode, not low on battery (unless charging), not hot. */
    public static boolean deviceAllows(@NonNull Context context) {
        try {
            PowerManager pm = (PowerManager) context.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                if (pm.isPowerSaveMode()) return false;
                if (Build.VERSION.SDK_INT >= 29 && pm.getCurrentThermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) return false;
            }
            BatteryManager bm = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
            if (bm != null) {
                int level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                if (level > 0 && level < 20 && !bm.isCharging()) return false;
            }
        } catch (Throwable ignored) {
        }
        return true;
    }

    // ------------------------------------------------------------------ change detection

    private static long mix(long h, long v) {
        h ^= v;
        h *= 0x100000001b3L;
        return h ^ (h >>> 29);
    }

    private static long mix(long h, CharSequence s) {
        for (int i = 0, n = s.length(); i < n; i++) h = mix(h, s.charAt(i));
        return mix(h, s.length());
    }

    /**
     * A fingerprint of the project as it is now: the editor's data in memory (views, blocks, components, resources,
     * libraries – also the unsaved changes) and the files of the project (Java / Kotlin / XML / assets / native
     * libraries / images / sounds / fonts…). Null while the project isn't loaded. Runs on a background thread; a
     * concurrent edit can make it fail, then the next check (a second later) tries again.
     */
    @Nullable
    public static String signature(@NonNull String scId) {
        eC data = jC.a;
        hC files = jC.b;
        kC resources = jC.c;
        iC libraries = jC.d;
        if (data == null || files == null || resources == null || libraries == null || !scId.equals(data.a)) return null;
        long h = 0xcbf29ce484222325L;
        StringBuffer sb = new StringBuffer();
        data.a(sb);
        data.b(sb);
        files.a(sb);
        resources.a(sb);
        libraries.a(sb);
        h = mix(h, sb);
        int[] count = {0};
        File dataDir = new File(SketchwarePaths.getRoot(), "data/" + scId);
        File[] top = dataDir.listFiles();
        if (top != null) {
            Arrays.sort(top);
            for (File f : top) {
                if (SAVED_DATA.contains(f.getName()) || f.getName().startsWith(".")) continue;
                h = walk(f, h, count);
            }
        }
        for (String dir : new String[]{wq.n, wq.o, wq.p, wq.m}) {
            h = walk(new File(wq.getAbsolutePathOf(dir), scId), h, count);
        }
        return Long.toHexString(h);
    }

    private static long walk(File file, long h, int[] count) {
        if (count[0]++ > MAX_FILES) return h;
        h = mix(h, file.getName());
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) return h;
            Arrays.sort(children);
            for (File child : children) h = walk(child, h, count);
            return h;
        }
        h = mix(h, file.length());
        return mix(h, file.lastModified());
    }

    // ------------------------------------------------------------------ mysc

    /**
     * Empties the project's build folder like a build does, but keeps the APK / AAB files of the last build (the
     * background build doesn't make a new APK, "Install the last APK" keeps working).
     */
    public static void cleanBuildFolder(@NonNull String myscPath) {
        File mysc = new File(myscPath);
        File[] children = mysc.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (child.isDirectory() && child.getName().equals("bin")) {
                File[] outputs = child.listFiles();
                if (outputs == null) continue;
                for (File o : outputs) {
                    String name = o.getName().toLowerCase(java.util.Locale.ROOT);
                    if (o.isFile() && (name.endsWith(".apk") || name.endsWith(".aab") || name.endsWith(".apks"))) continue;
                    delete(o);
                }
            } else {
                delete(child);
            }
        }
    }

    private static void delete(File f) {
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) delete(c);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
