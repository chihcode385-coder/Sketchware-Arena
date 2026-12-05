package pro.sketchware.utility;

import androidx.annotation.NonNull;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Moves the whole Sketchware working directory to another folder.
 * <p>
 * Entries are renamed when possible (instant on the same volume) and copied + deleted otherwise.
 * If the target already contains files, the trees are merged and files from the source win.
 * Nothing is deleted from the source unless it was copied successfully first.
 */
public class SketchwareLocationMigrator {

    public interface Listener {
        /**
         * @param done    files handled so far
         * @param total   total files to move (0 if unknown)
         * @param current path of the entry being moved, relative to the source root
         */
        void onProgress(int done, int total, @NonNull String current);
    }

    private final File source;
    private final File target;
    private final Listener listener;
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final byte[] buffer = new byte[128 * 1024];
    private int total;
    private int done;
    private int failed;

    public SketchwareLocationMigrator(@NonNull File source, @NonNull File target, @NonNull Listener listener) {
        this.source = source;
        this.target = target;
        this.listener = listener;
    }

    /**
     * Checks a move is possible. Returns null when it is, an error message otherwise.
     */
    public static String validate(@NonNull File source, @NonNull File target) {
        if (SketchwarePaths.samePath(source.getAbsolutePath(), target.getAbsolutePath())) {
            return "The source and the target are the same folder";
        }
        if (SketchwarePaths.isSameOrInside(target, source)) {
            return "The new location can't be inside the current Sketchware folder";
        }
        if (SketchwarePaths.isSameOrInside(source, target)) {
            return "The new location can't contain the current Sketchware folder";
        }
        if (!target.isDirectory() && !target.mkdirs()) {
            return "Can't create " + target.getAbsolutePath();
        }
        File probe = new File(target, ".sw_write_test_" + System.nanoTime());
        try {
            if (!probe.createNewFile()) return "The new location isn't writable";
        } catch (IOException e) {
            return "The new location isn't writable: " + e.getMessage();
        } finally {
            //noinspection ResultOfMethodCallIgnored
            probe.delete();
        }
        return null;
    }

    public void cancel() {
        cancelled.set(true);
    }

    /**
     * Runs the move synchronously, call it from a background thread.
     *
     * @return number of files that couldn't be moved (0 = full success)
     */
    public int run() throws IOException {
        String error = validate(source, target);
        if (error != null) throw new IOException(error);

        if (!source.isDirectory()) {
            // Nothing to move (e.g. fresh install), the new folder simply becomes the working directory
            return 0;
        }
        total = countFiles(source);
        done = 0;
        failed = 0;
        listener.onProgress(0, total, "");

        File[] children = source.listFiles();
        if (children != null) {
            for (File child : children) {
                if (cancelled.get()) throw new IOException("Cancelled");
                move(child, new File(target, child.getName()));
            }
        }
        // Remove the old, now empty, working directory
        deleteIfEmpty(source);
        listener.onProgress(total, total, "");
        return failed;
    }

    private void move(File src, File dst) throws IOException {
        if (cancelled.get()) throw new IOException("Cancelled");
        String relative = relative(src);

        if (src.isDirectory()) {
            if (!dst.exists()) {
                int count = countFiles(src);
                if (src.renameTo(dst)) {
                    done += count;
                    listener.onProgress(done, total, relative);
                    return;
                }
                if (!dst.mkdirs() && !dst.isDirectory()) throw new IOException("Can't create " + dst);
            } else if (!dst.isDirectory()) {
                // A file is in the way of a directory: keep the source safe, report it
                failed += countFiles(src);
                return;
            }
            File[] children = src.listFiles();
            if (children != null) {
                for (File child : children) move(child, new File(dst, child.getName()));
            }
            deleteIfEmpty(src);
            return;
        }

        if (dst.isDirectory()) {
            failed++;
            return;
        }
        if (dst.exists() && !dst.delete()) {
            failed++;
            return;
        }
        if (!src.renameTo(dst)) {
            try {
                copyFile(src, dst);
            } catch (IOException e) {
                //noinspection ResultOfMethodCallIgnored
                dst.delete();
                failed++;
                return;
            }
            if (!src.delete()) {
                // The copy is fine, only the old file stayed behind
                src.deleteOnExit();
            }
        }
        done++;
        if ((done & 15) == 0 || done == total) listener.onProgress(done, total, relative);
    }

    private void copyFile(File src, File dst) throws IOException {
        File parent = dst.getParentFile();
        if (parent != null && !parent.isDirectory()) parent.mkdirs();
        try (InputStream in = new FileInputStream(src); OutputStream out = new FileOutputStream(dst)) {
            int read;
            while ((read = in.read(buffer)) > 0) {
                if (cancelled.get()) throw new IOException("Cancelled");
                out.write(buffer, 0, read);
            }
        }
        if (dst.length() != src.length()) throw new IOException("Size mismatch for " + src);
        //noinspection ResultOfMethodCallIgnored
        dst.setLastModified(src.lastModified());
    }

    private String relative(File file) {
        String root = source.getAbsolutePath();
        String path = file.getAbsolutePath();
        return path.startsWith(root) ? path.substring(root.length()).replaceFirst("^/+", "") : path;
    }

    private static int countFiles(File dir) {
        if (!dir.isDirectory()) return 1;
        File[] children = dir.listFiles();
        if (children == null) return 0;
        int count = 0;
        for (File child : children) count += child.isDirectory() ? countFiles(child) : 1;
        return count;
    }

    private static void deleteIfEmpty(File dir) {
        String[] names = dir.list();
        if (names != null && names.length == 0) {
            //noinspection ResultOfMethodCallIgnored
            dir.delete();
        }
    }

    /**
     * @return true if the folder is missing or has no entries
     */
    public static boolean isEmptyDir(@NonNull File dir) {
        String[] names = dir.list();
        return names == null || names.length == 0;
    }
}
