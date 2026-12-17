package <?package_name?>;

import android.app.Activity;
import android.app.Application;
import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.res.Resources;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Sketchware "Apply Changes" agent. It is only added to APKs built with Apply Changes / Instant Run.
 * <ul>
 * <li>Loads the latest patch (new classes.dex + resources) at process start, before any Activity.</li>
 * <li>Receives a new patch from Sketchware, stores it and restarts the app.</li>
 * <li>Reopens the Activity that was on screen.</li>
 * </ul>
 */
public class SketchApplyAgent extends ContentProvider {

    public static final String ACTION = "pro.sketchware.action.APPLY_CHANGES";
    public static final String EXTRA_RESTORE = "pro.sketchware.extra.APPLY_RESTORE";
    private static final String HOST_AUTHORITY = "<?host_authority?>";
    private static final String TAG = "SketchApplyAgent";
    private static final int RESULT_APPLIED = 1;
    private static final int RESULT_NEED_INSTALL = 2;
    private static final int RESULT_FAILED = 3;

    private static Object resourcesLoader;
    private static boolean restoreHandled;

    @Override
    public boolean onCreate() {
        try {
            Context context = getContext();
            Context app = context.getApplicationContext();
            if (app == null) app = context;
            loadPatch(app);
            if (app instanceof Application) {
                ((Application) app).registerActivityLifecycleCallbacks(new Tracker());
            }
        } catch (Throwable t) {
            Log.e(TAG, "Apply Changes agent failed to start", t);
        }
        return true;
    }

    // ------------------------------------------------------------------ patch loading

    private static File dir(Context context) {
        File dir = new File(context.getFilesDir(), ".sketchware_apply");
        dir.mkdirs();
        return dir;
    }

    private static String baseStamp(Context context) {
        File base = new File(context.getApplicationInfo().sourceDir);
        return base.length() + ":" + base.lastModified();
    }

    private static void loadPatch(Context context) throws Exception {
        File dir = dir(context);
        String current = read(new File(dir, "current"));
        File[] files = dir.listFiles();
        if (current == null || !baseStamp(context).equals(read(new File(dir, "stamp")))) {
            // The app was reinstalled / updated after the last patch: the patch is stale.
            if (files != null) {
                for (File file : files) {
                    if (!file.getName().equals("last_activity")) delete(file);
                }
            }
            return;
        }
        if (files != null) {
            for (File file : files) {
                String name = file.getName();
                if (name.startsWith("patch-") && !name.equals(current)) delete(file);
            }
        }
        File patch = new File(dir, current);
        if (!patch.isFile()) return;
        patch.setReadOnly();
        injectDex(SketchApplyAgent.class.getClassLoader(), patch, dir);
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                Class<?> providerClass = Class.forName("android.content.res.loader.ResourcesProvider");
                Class<?> loaderClass = Class.forName("android.content.res.loader.ResourcesLoader");
                ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(patch, ParcelFileDescriptor.MODE_READ_ONLY);
                Object provider = providerClass.getMethod("loadFromApk", ParcelFileDescriptor.class).invoke(null, descriptor);
                Object loader = loaderClass.newInstance();
                loaderClass.getMethod("addProvider", providerClass).invoke(loader, provider);
                resourcesLoader = loader;
                addLoader(context.getResources());
            } catch (Throwable t) {
                Log.e(TAG, "Failed to load patched resources", t);
            }
        }
        Log.i(TAG, "Applied changes from " + patch.getName());
    }

    private static void injectDex(ClassLoader loader, File apk, File dir) throws Exception {
        Class<?> baseDexClassLoader = Class.forName("dalvik.system.BaseDexClassLoader");
        Field pathListField = field(baseDexClassLoader, "pathList");
        Object pathList = pathListField.get(loader);
        Field elementsField = field(pathList.getClass(), "dexElements");
        Object[] original = (Object[]) elementsField.get(pathList);

        File optimized = new File(dir, "opt");
        optimized.mkdirs();

        // The patch dex must be opened with the app's own class loader as its defining
        // context. Opening it through a separate DexClassLoader and borrowing its elements
        // makes ART (Android 11+) register the dex with that other loader, and the first
        // class defined from it by the app loader then fails with
        // "Attempt to register dex file ... with multiple class loaders".
        if (Build.VERSION.SDK_INT >= 26) {
            try {
                java.lang.reflect.Method add = pathList.getClass().getDeclaredMethod("addDexPath", String.class, File.class);
                add.setAccessible(true);
                add.invoke(pathList, apk.getAbsolutePath(), optimized);
                Object[] all = (Object[]) elementsField.get(pathList);
                int added = all.length - original.length;
                if (added > 0) {
                    Object[] merged = (Object[]) Array.newInstance(all.getClass().getComponentType(), all.length);
                    System.arraycopy(all, original.length, merged, 0, added);
                    System.arraycopy(all, 0, merged, added, original.length);
                    elementsField.set(pathList, merged);
                    return;
                }
                Log.w(TAG, "addDexPath added no elements");
            } catch (Throwable t) {
                Log.w(TAG, "addDexPath failed, trying makePathElements", t);
                elementsField.set(pathList, original);
            }
        }

        Object[] patched = null;
        try {
            // API 23+: static makePathElements(List<File>, File, List<IOException>) - no foreign loader.
            java.lang.reflect.Method make = pathList.getClass().getDeclaredMethod("makePathElements",
                    java.util.List.class, File.class, java.util.List.class);
            make.setAccessible(true);
            java.util.ArrayList<File> files = new java.util.ArrayList<>();
            files.add(apk);
            java.util.ArrayList<java.io.IOException> errors = new java.util.ArrayList<>();
            patched = (Object[]) make.invoke(null, files, optimized, errors);
            if (!errors.isEmpty()) Log.w(TAG, "makePathElements", errors.get(0));
        } catch (Throwable t) {
            Log.w(TAG, "makePathElements failed", t);
        }
        if (patched == null || patched.length == 0) {
            if (Build.VERSION.SDK_INT >= 30) throw new IllegalStateException("Cannot load patch dex safely");
            ClassLoader patchLoader = new dalvik.system.DexClassLoader(apk.getAbsolutePath(),
                    optimized.getAbsolutePath(), null, loader.getParent());
            patched = (Object[]) elementsField.get(pathListField.get(patchLoader));
        }

        Object[] merged = (Object[]) Array.newInstance(original.getClass().getComponentType(),
                patched.length + original.length);
        System.arraycopy(patched, 0, merged, 0, patched.length);
        System.arraycopy(original, 0, merged, patched.length, original.length);
        elementsField.set(pathList, merged);
    }

    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> c = type; c != null; c = c.getSuperclass()) {
            try {
                Field field = c.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(name);
    }

    private static void addLoader(Resources resources) {
        if (resourcesLoader == null || resources == null) return;
        try {
            Object array = Array.newInstance(resourcesLoader.getClass(), 1);
            Array.set(array, 0, resourcesLoader);
            Resources.class.getMethod("addLoaders", array.getClass()).invoke(resources, array);
        } catch (Throwable t) {
            Log.w(TAG, "addLoaders failed: " + t);
        }
    }

    /** @return null if the patch can be applied without reinstalling, otherwise the reason. */
    private static String incompatibility(File patch, File base) throws Exception {
        Map<String, Long> newEntries = entries(patch);
        Map<String, Long> oldEntries = entries(base);
        if (!same(newEntries, oldEntries, "AndroidManifest.xml", true)) return "AndroidManifest.xml changed";
        // Instant Run patches carry no native libraries (they still come from the installed APK)
        if (hasPrefix(newEntries, "lib/") && !same(newEntries, oldEntries, "lib/", false)) return "native libraries changed";
        if (Build.VERSION.SDK_INT < 30) {
            if (!same(newEntries, oldEntries, "resources.arsc", true)
                    || !same(newEntries, oldEntries, "res/", false)
                    || !same(newEntries, oldEntries, "assets/", false)) {
                return "resources changed (needs Android 11+ to apply without reinstalling)";
            }
        }
        return null;
    }

    private static boolean hasPrefix(Map<String, Long> entries, String prefix) {
        for (String name : entries.keySet()) if (name.startsWith(prefix)) return true;
        return false;
    }

    private static boolean same(Map<String, Long> a, Map<String, Long> b, String key, boolean exact) {
        if (exact) {
            Long x = a.get(key);
            Long y = b.get(key);
            return x == null ? y == null : x.equals(y);
        }
        int count = 0;
        for (Map.Entry<String, Long> entry : a.entrySet()) {
            if (!entry.getKey().startsWith(key)) continue;
            count++;
            if (!entry.getValue().equals(b.get(entry.getKey()))) return false;
        }
        for (String name : b.keySet()) if (name.startsWith(key)) count--;
        return count == 0;
    }

    private static Map<String, Long> entries(File apk) throws Exception {
        Map<String, Long> result = new HashMap<String, Long>();
        ZipFile zip = new ZipFile(apk);
        try {
            Enumeration<? extends ZipEntry> e = zip.entries();
            while (e.hasMoreElements()) {
                ZipEntry entry = e.nextElement();
                if (!entry.isDirectory()) result.put(entry.getName(), entry.getCrc());
            }
        } finally {
            zip.close();
        }
        return result;
    }

    // ------------------------------------------------------------------ receiving patches

    public static class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(final Context context, Intent intent) {
            if (!ACTION.equals(intent.getAction())) return;
            final Uri uri = intent.getData();
            if (uri == null || !HOST_AUTHORITY.equals(uri.getAuthority())) {
                setResultCode(RESULT_FAILED);
                setResultData("Untrusted sender");
                return;
            }
            final PendingResult pending = goAsync();
            new Thread(new Runnable() {
                @Override
                public void run() {
                    int code;
                    String data;
                    boolean restart = false;
                    try {
                        File dir = dir(context);
                        String name = "patch-" + System.currentTimeMillis() + ".apk";
                        File incoming = new File(dir, name);
                        InputStream in = context.getContentResolver().openInputStream(uri);
                        if (in == null) throw new java.io.IOException("Cannot read " + uri);
                        copy(in, incoming);
                        String reason = incompatibility(incoming, new File(context.getApplicationInfo().sourceDir));
                        if (reason != null) {
                            delete(incoming);
                            code = RESULT_NEED_INSTALL;
                            data = reason;
                        } else {
                            incoming.setReadOnly();
                            delete(new File(dir, "oat"));
                            delete(new File(dir, "opt"));
                            write(new File(dir, "stamp"), baseStamp(context));
                            write(new File(dir, "current"), name);
                            code = RESULT_APPLIED;
                            data = read(new File(dir, "last_activity"));
                            restart = true;
                        }
                    } catch (Throwable t) {
                        Log.e(TAG, "Failed to receive changes", t);
                        code = RESULT_FAILED;
                        data = String.valueOf(t);
                    }
                    pending.setResultCode(code);
                    pending.setResultData(data);
                    pending.finish();
                    if (restart) {
                        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                            @Override
                            public void run() {
                                android.os.Process.killProcess(android.os.Process.myPid());
                                System.exit(0);
                            }
                        }, 300);
                    }
                }
            }, "SketchApplyAgent").start();
        }
    }

    // ------------------------------------------------------------------ reopening the same Activity

    private static class Tracker implements Application.ActivityLifecycleCallbacks {

        public void onActivityPreCreated(Activity activity, Bundle savedInstanceState) {
            addLoader(activity.getResources());
        }

        @Override
        public void onActivityCreated(Activity activity, Bundle savedInstanceState) {
            addLoader(activity.getResources());
            if (restoreHandled) return;
            restoreHandled = true;
            try {
                Intent intent = activity.getIntent();
                if (intent == null || !intent.getBooleanExtra(EXTRA_RESTORE, false)) return;
                intent.removeExtra(EXTRA_RESTORE);
                String last = read(new File(dir(activity), "last_activity"));
                if (last == null || last.equals(activity.getClass().getName())) return;
                Class<?> target = Class.forName(last, false, activity.getClassLoader());
                activity.startActivity(new Intent(activity, target));
            } catch (Throwable t) {
                Log.w(TAG, "Could not reopen the last Activity: " + t);
            }
        }

        @Override
        public void onActivityStarted(Activity activity) {
        }

        @Override
        public void onActivityResumed(Activity activity) {
            try {
                write(new File(dir(activity), "last_activity"), activity.getClass().getName());
            } catch (Throwable ignored) {
            }
        }

        @Override
        public void onActivityPaused(Activity activity) {
        }

        @Override
        public void onActivityStopped(Activity activity) {
        }

        @Override
        public void onActivitySaveInstanceState(Activity activity, Bundle outState) {
        }

        @Override
        public void onActivityDestroyed(Activity activity) {
        }
    }

    // ------------------------------------------------------------------ small file helpers

    private static void copy(InputStream in, File target) throws Exception {
        OutputStream out = new FileOutputStream(target);
        try {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        } finally {
            in.close();
            out.close();
        }
    }

    private static String read(File file) {
        if (!file.isFile()) return null;
        try {
            InputStream in = new FileInputStream(file);
            try {
                byte[] data = new byte[(int) file.length()];
                int offset = 0;
                while (offset < data.length) {
                    int r = in.read(data, offset, data.length - offset);
                    if (r < 0) break;
                    offset += r;
                }
                String text = new String(data, 0, offset, "UTF-8").trim();
                return text.isEmpty() ? null : text;
            } finally {
                in.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    private static void write(File file, String text) throws Exception {
        OutputStream out = new FileOutputStream(file);
        try {
            out.write(text.getBytes("UTF-8"));
        } finally {
            out.close();
        }
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.setWritable(true);
        file.delete();
    }

    // ------------------------------------------------------------------ unused ContentProvider API

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
