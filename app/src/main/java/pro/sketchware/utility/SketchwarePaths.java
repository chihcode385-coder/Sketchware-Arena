package pro.sketchware.utility;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Environment;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import pro.sketchware.SketchApplication;

/**
 * Single source of truth for the location of Sketchware's working directory
 * (historically always {@code /Internal storage/.sketchware}).
 * <p>
 * The user can register extra ("secondary") locations and switch to one of them; the active location is
 * stored in app-private SharedPreferences (it can't live inside the working directory itself).
 * Every path that used to be built from {@code getExternalStorageDirectory() + "/.sketchware"} goes through here.
 * <p>
 * Many classes cache paths in static fields, so the app process is restarted after the location changes.
 */
public final class SketchwarePaths {

    public static final String DEFAULT_DIR_NAME = ".sketchware";

    private static final String PREFS_NAME = "sketchware_location";
    private static final String KEY_ACTIVE_ROOT = "active_root";
    private static final String KEY_EXTRA_ROOTS = "extra_roots";

    private static volatile String cachedRoot;

    private SketchwarePaths() {
    }

    // ------------------------------------------------------------------ resolution

    /**
     * @return the default working directory, {@code <external storage>/.sketchware}
     */
    @NonNull
    public static File getDefaultRoot() {
        return new File(Environment.getExternalStorageDirectory(), DEFAULT_DIR_NAME);
    }

    /**
     * @return the active working directory (what {@code .sketchware} used to be)
     */
    @NonNull
    public static File getRoot() {
        return new File(getRootPath());
    }

    /**
     * @return absolute path of the active working directory, without a trailing separator
     */
    @NonNull
    public static String getRootPath() {
        String root = cachedRoot;
        if (root == null) {
            synchronized (SketchwarePaths.class) {
                root = cachedRoot;
                if (root == null) {
                    if (SketchApplication.getContext() == null) {
                        // Too early (before Application#onCreate): don't cache, the setting can't be read yet
                        return getDefaultRoot().getAbsolutePath();
                    }
                    root = loadActiveRoot();
                    cachedRoot = root;
                }
            }
        }
        return root;
    }

    /**
     * Resolves a path relative to the working directory, e.g. {@code resolve("data/system")}.
     */
    @NonNull
    public static String resolve(@NonNull String relativeToRoot) {
        String rel = stripLeadingSeparators(relativeToRoot);
        return rel.isEmpty() ? getRootPath() : new File(getRoot(), rel).getAbsolutePath();
    }

    /**
     * Resolves a path that is relative to the external storage directory. Paths inside {@code .sketchware}
     * (e.g. {@code "/.sketchware/backups/"} or {@code ".sketchware/data"}) are redirected to the active
     * working directory, anything else stays relative to the external storage directory.
     */
    @NonNull
    public static String fromStoragePath(@Nullable String storageRelative) {
        String rel = stripLeadingSeparators(storageRelative == null ? "" : storageRelative);
        if (rel.equals(DEFAULT_DIR_NAME)) {
            return getRootPath();
        }
        if (rel.startsWith(DEFAULT_DIR_NAME + "/") || rel.startsWith(DEFAULT_DIR_NAME + File.separator)) {
            return resolve(rel.substring(DEFAULT_DIR_NAME.length() + 1));
        }
        return new File(Environment.getExternalStorageDirectory(), rel).getAbsolutePath();
    }

    /**
     * The inverse of {@link #fromStoragePath(String)}: turns an absolute path into the storage-relative form
     * used by settings, keeping paths inside the working directory portable ("/.sketchware/...").
     */
    @NonNull
    public static String toStoragePath(@NonNull String absolutePath) {
        String root = getRootPath();
        if (absolutePath.equals(root)) return "/" + DEFAULT_DIR_NAME;
        if (absolutePath.startsWith(root + File.separator)) {
            return "/" + DEFAULT_DIR_NAME + absolutePath.substring(root.length());
        }
        String storage = Environment.getExternalStorageDirectory().getAbsolutePath();
        if (absolutePath.startsWith(storage)) return absolutePath.substring(storage.length());
        return absolutePath;
    }

    private static String stripLeadingSeparators(String path) {
        int i = 0;
        while (i < path.length() && (path.charAt(i) == '/' || path.charAt(i) == File.separatorChar)) i++;
        return path.substring(i);
    }

    // ------------------------------------------------------------------ persisted configuration

    @Nullable
    private static SharedPreferences prefs() {
        Context context = SketchApplication.getContext();
        return context == null ? null : context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String loadActiveRoot() {
        String defaultRoot = getDefaultRoot().getAbsolutePath();
        SharedPreferences prefs = prefs();
        if (prefs == null) return defaultRoot;
        String active = prefs.getString(KEY_ACTIVE_ROOT, null);
        if (active == null || active.isEmpty()) return defaultRoot;
        File dir = new File(active);
        // If the folder's volume isn't available (e.g. removed SD card), fall back to the default location
        if (!dir.isDirectory() && !dir.mkdirs()) return defaultRoot;
        return dir.getAbsolutePath();
    }

    public static boolean isDefaultRootActive() {
        return samePath(getRootPath(), getDefaultRoot().getAbsolutePath());
    }

    /**
     * Saves the new active working directory synchronously. Callers must restart the app afterwards.
     */
    public static synchronized void setActiveRoot(@NonNull File root) {
        String path = root.getAbsolutePath();
        boolean isDefault = samePath(path, getDefaultRoot().getAbsolutePath());
        SharedPreferences prefs = prefs();
        if (prefs != null) {
            SharedPreferences.Editor editor = prefs.edit();
            if (isDefault) {
                editor.remove(KEY_ACTIVE_ROOT);
            } else {
                editor.putString(KEY_ACTIVE_ROOT, path);
            }
            editor.commit();
        }
        if (!isDefault) addExtraRoot(root);
        cachedRoot = path;
    }

    /**
     * @return secondary locations the user added, in insertion order
     */
    @NonNull
    public static synchronized List<String> getExtraRoots() {
        List<String> list = new ArrayList<>();
        SharedPreferences prefs = prefs();
        if (prefs == null) return list;
        try {
            JSONArray array = new JSONArray(prefs.getString(KEY_EXTRA_ROOTS, "[]"));
            for (int i = 0; i < array.length(); i++) {
                String path = array.optString(i, "");
                if (!path.isEmpty() && !containsPath(list, path)) list.add(path);
            }
        } catch (Exception ignored) {
        }
        // The active root is always listed, even if the list got lost somehow
        String active = getRootPath();
        if (!isDefaultRootActive() && !containsPath(list, active)) list.add(active);
        return list;
    }

    public static synchronized boolean addExtraRoot(@NonNull File root) {
        List<String> list = getExtraRoots();
        String path = root.getAbsolutePath();
        if (containsPath(list, path) || samePath(path, getDefaultRoot().getAbsolutePath())) return false;
        list.add(path);
        saveExtraRoots(list);
        return true;
    }

    public static synchronized boolean removeExtraRoot(@NonNull String path) {
        if (samePath(path, getRootPath())) return false; // can't remove the location in use
        List<String> list = getExtraRoots();
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (samePath(list.get(i), path)) {
                list.remove(i);
                removed = true;
            }
        }
        if (removed) saveExtraRoots(list);
        return removed;
    }

    private static void saveExtraRoots(List<String> list) {
        SharedPreferences prefs = prefs();
        if (prefs == null) return;
        JSONArray array = new JSONArray();
        for (String path : list) array.put(path);
        prefs.edit().putString(KEY_EXTRA_ROOTS, array.toString()).commit();
    }

    // ------------------------------------------------------------------ path helpers

    public static boolean samePath(@Nullable String a, @Nullable String b) {
        if (a == null || b == null) return false;
        return canonical(new File(a)).equals(canonical(new File(b)));
    }

    private static boolean containsPath(List<String> list, String path) {
        for (String p : list) if (samePath(p, path)) return true;
        return false;
    }

    /**
     * @return true if {@code child} is {@code parent} or is located inside it
     */
    public static boolean isSameOrInside(@NonNull File child, @NonNull File parent) {
        String c = canonical(child);
        String p = canonical(parent);
        return c.equals(p) || c.startsWith(p.endsWith(File.separator) ? p : p + File.separator);
    }

    @NonNull
    public static String canonical(@NonNull File file) {
        try {
            return file.getCanonicalPath();
        } catch (IOException e) {
            return file.getAbsolutePath();
        }
    }
}
