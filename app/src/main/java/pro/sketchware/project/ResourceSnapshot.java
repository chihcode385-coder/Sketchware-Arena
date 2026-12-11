package pro.sketchware.project;

import android.util.Log;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.Set;

import a.a.a.kC;
import a.a.a.wq;

/**
 * The copy of a project's images / sounds / fonts that "Discard changes" restores ({@code .sketchware/temp/...}).
 * <p>
 * Sketchware used to delete that copy and copy every resource file again each time a project was opened or saved,
 * and to delete it when the project was closed — slow for projects with many / big images. Here the copy is kept
 * and updated incrementally: only files whose size or date differ are copied, files that no longer exist are deleted.
 * Re-opening the same project copies only what changed.
 */
public final class ResourceSnapshot {

    private static final String TAG = "ResourceSnapshot";
    private static final String MARKER = ".snapshot_project";

    private ResourceSnapshot() {
    }

    /** Updates the copy from the project's resources (project opened / saved). */
    public static synchronized void take(String scId, kC resources) {
        File marker = marker();
        write(marker, "");
        long started = System.currentTimeMillis();
        int copied = 0;
        copied += mirror(dir(resources.e), new File(wq.v()));
        copied += mirror(dir(resources.f), new File(wq.w()));
        copied += mirror(dir(resources.g), new File(wq.u()));
        write(marker, scId);
        Log.d(TAG, "Snapshot of " + scId + ": " + copied + " file(s) copied in "
                + (System.currentTimeMillis() - started) + " ms");
    }

    /** "Discard changes": the project's resources become the copy again (only if the copy is of this project). */
    public static synchronized void restore(String scId, kC resources) {
        if (!scId.equals(read(marker()))) {
            Log.w(TAG, "No snapshot of " + scId + ", resources are kept as they are");
            return;
        }
        mirror(new File(wq.v()), dir(resources.e));
        mirror(new File(wq.w()), dir(resources.f));
        mirror(new File(wq.u()), dir(resources.g));
    }

    private static File dir(String path) {
        return new File(path == null ? "" : path);
    }

    private static File marker() {
        return new File(new File(wq.v()).getParentFile(), MARKER);
    }

    /**
     * Makes {@code to} a copy of {@code from}; files are compared by size and date (dates are copied too).
     * @return files copied
     */
    static int mirror(File from, File to) {
        if (from.getPath().isEmpty() || to.getPath().isEmpty()) return 0;
        if (!from.isDirectory()) {
            deleteRecursively(to);
            return 0;
        }
        if (!to.isDirectory() && !to.mkdirs()) {
            Log.w(TAG, "Can't create " + to);
            return 0;
        }
        int copied = 0;
        Set<String> present = new HashSet<>();
        File[] children = from.listFiles();
        if (children != null) {
            for (File c : children) {
                present.add(c.getName());
                File t = new File(to, c.getName());
                if (c.isDirectory()) {
                    if (t.isFile()) deleteRecursively(t);
                    copied += mirror(c, t);
                } else if (c.isFile()) {
                    if (t.isDirectory()) deleteRecursively(t);
                    if (!t.isFile() || t.length() != c.length() || t.lastModified() != c.lastModified()) {
                        try {
                            Files.copy(c.toPath(), t.toPath(), StandardCopyOption.REPLACE_EXISTING);
                            //noinspection ResultOfMethodCallIgnored
                            t.setLastModified(c.lastModified());
                            copied++;
                        } catch (IOException e) {
                            Log.w(TAG, "Can't copy " + c, e);
                        }
                    }
                }
            }
        }
        File[] existing = to.listFiles();
        if (existing != null) {
            for (File e : existing) if (!present.contains(e.getName())) deleteRecursively(e);
        }
        return copied;
    }

    private static void deleteRecursively(File file) {
        if (!file.exists()) return;
        File[] children = file.isDirectory() ? file.listFiles() : null;
        if (children != null) for (File c : children) deleteRecursively(c);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static void write(File file, String text) {
        try {
            File parent = file.getParentFile();
            if (parent != null) //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "Can't write " + file, e);
        }
    }

    private static String read(File file) {
        try {
            return file.isFile() ? new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8).trim() : "";
        } catch (IOException e) {
            return "";
        }
    }
}
