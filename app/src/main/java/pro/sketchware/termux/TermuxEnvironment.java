package pro.sketchware.termux;

import android.content.Context;
import android.os.Build;
import android.system.Os;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Sketchware Arena — a real Termux environment inside Sketchware.
 * <p>
 * Termux packages are built for the fixed prefix {@code /data/data/com.termux/files/usr}: shebangs, RUNPATHs,
 * dpkg/apt configuration and the bootstrap's symlinks all point there, which is why running them from another app
 * fails ("pkg" / apt complain about com.termux paths, binaries don't find their libraries). Instead of patching
 * every file, the official bootstrap is extracted unchanged into this app's private folder
 * ({@code files/termux/files/usr}) and every shell runs under PRoot with that folder bound to
 * {@code /data/data/com.termux}: inside the terminal the prefix really is {@code /data/data/com.termux/files/usr},
 * so {@code pkg install …}, apt, dpkg and the package scripts work as in the Termux app.
 * <p>
 * PRoot and its loader come from the embedded Terminal Android library (libproot.so in the native lib dir; the app
 * targets SDK 28, so binaries in the data dir may be executed).
 */
public final class TermuxEnvironment {

    /** What the terminal sees: the Termux app's data dir. */
    public static final String TERMUX_DATA = "/data/data/com.termux";
    public static final String TERMUX_FILES = TERMUX_DATA + "/files";
    public static final String PREFIX = TERMUX_FILES + "/usr";
    public static final String HOME = TERMUX_FILES + "/home";

    private static final String BOOTSTRAP_URL = "https://github.com/termux/termux-packages/releases/latest/download/bootstrap-%s.zip";
    private static final String MARKER = ".sketchware-bootstrap";

    private TermuxEnvironment() {
    }

    public interface Progress {
        /** {@code percent} -1 = indeterminate. Called on the worker thread. */
        void onProgress(String step, int percent);
    }

    // ------------------------------------------------------------------ folders

    /** Bound to /data/data/com.termux. */
    public static File dataDir(Context c) {
        return new File(c.getFilesDir(), "termux");
    }

    public static File prefixDir(Context c) {
        return new File(dataDir(c), "files/usr");
    }

    public static File homeDir(Context c) {
        return new File(dataDir(c), "files/home");
    }

    public static boolean isInstalled(Context c) {
        File prefix = prefixDir(c);
        return new File(prefix, MARKER).isFile() && new File(prefix, "bin/bash").isFile();
    }

    /** Termux bootstrap architecture of this phone. */
    public static String arch() {
        String abi = Build.SUPPORTED_ABIS.length > 0 ? Build.SUPPORTED_ABIS[0] : "arm64-v8a";
        return switch (abi) {
            case "arm64-v8a" -> "aarch64";
            case "armeabi-v7a", "armeabi" -> "arm";
            case "x86_64" -> "x86_64";
            case "x86" -> "i686";
            default -> abi;
        };
    }

    @Nullable
    public static File proot(Context c) {
        File f = new File(c.getApplicationInfo().nativeLibraryDir, "libproot.so");
        return f.isFile() ? f : null;
    }

    // ------------------------------------------------------------------ install

    /** Downloads the official bootstrap of this phone's architecture and extracts it (worker thread). */
    public static void install(@NonNull Context c, @NonNull Progress progress, @NonNull AtomicBoolean cancel,
                               @NonNull Strings strings) throws Exception {
        File zip = new File(c.getCacheDir(), "termux-bootstrap-" + arch() + ".zip");
        File part = new File(zip.getPath() + ".part");
        if (!zip.isFile() || zip.length() < 1_000_000) {
            download(String.format(Locale.ROOT, BOOTSTRAP_URL, arch()), part, progress, cancel, strings);
            if (!part.renameTo(zip)) throw new IOException("can't save " + zip);
        }
        try {
            extract(c, zip, progress, cancel, strings);
        } catch (java.util.zip.ZipException e) {
            //noinspection ResultOfMethodCallIgnored
            zip.delete(); // a broken download: the next try downloads it again
            throw e;
        }
        //noinspection ResultOfMethodCallIgnored
        zip.delete();
    }

    /** The texts shown while installing (resources of the activity). */
    public interface Strings {
        String downloading(String done, String total);

        String extracting(int files);

        String linking();

        String finishing();
    }

    private static void download(String url, File out, Progress progress, AtomicBoolean cancel, Strings strings) throws IOException {
        HttpURLConnection conn = null;
        String location = url;
        for (int redirects = 0; ; redirects++) {
            conn = (HttpURLConnection) new URL(location).openConnection();
            conn.setInstanceFollowRedirects(false);
            conn.setConnectTimeout(20_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "SketchwareArena-Termux");
            int code = conn.getResponseCode();
            if (code >= 300 && code < 400 && redirects < 8) {
                String next = conn.getHeaderField("Location");
                conn.disconnect();
                if (next == null) throw new IOException("HTTP " + code + " without Location");
                location = new URL(new URL(location), next).toString();
                continue;
            }
            if (code != 200) {
                conn.disconnect();
                throw new IOException("HTTP " + code + " — " + url);
            }
            break;
        }
        long total = conn.getContentLengthLong();
        long done = 0;
        long lastReport = 0;
        try (InputStream in = conn.getInputStream(); OutputStream os = new FileOutputStream(out)) {
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                if (cancel.get()) throw new InterruptedIOException();
                os.write(buffer, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (now - lastReport > 200) {
                    lastReport = now;
                    progress.onProgress(strings.downloading(size(done), total > 0 ? size(total) : "?"),
                            total > 0 ? (int) (done * 100 / total) : -1);
                }
            }
        } catch (IOException e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw e;
        } finally {
            conn.disconnect();
        }
        if (total > 0 && done != total) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw new IOException("download incomplete (" + size(done) + " / " + size(total) + ")");
        }
    }

    /** Cancelled by the user. */
    public static final class InterruptedIOException extends IOException {
        InterruptedIOException() {
            super("cancelled");
        }
    }

    private static String size(long bytes) {
        return String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f));
    }

    /** Same rules as the Termux app (TermuxInstaller): which bootstrap files are executable. */
    private static boolean executable(String name) {
        return name.startsWith("bin/") || name.startsWith("libexec") || name.startsWith("lib/apt/apt-helper")
                || name.startsWith("lib/apt/methods") || name.endsWith(".sh") && name.startsWith("etc/termux/");
    }

    private static void extract(Context c, File zip, Progress progress, AtomicBoolean cancel, Strings strings) throws Exception {
        File prefix = prefixDir(c);
        File staging = new File(dataDir(c), "files/usr-staging");
        deleteRecursive(staging);
        if (!staging.mkdirs()) throw new IOException("can't create " + staging);
        String stagingPath = staging.getCanonicalPath();
        List<String[]> symlinks = new ArrayList<>();
        int files = 0;
        byte[] buffer = new byte[64 * 1024];
        try (ZipInputStream zin = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            while ((entry = zin.getNextEntry()) != null) {
                if (cancel.get()) throw new InterruptedIOException();
                String name = entry.getName();
                if (name.equals("SYMLINKS.txt")) {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(zin, StandardCharsets.UTF_8));
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String[] parts = line.split("←");
                        if (parts.length != 2) continue;
                        symlinks.add(parts);
                    }
                    continue;
                }
                File target = new File(staging, name);
                if (!target.getCanonicalPath().startsWith(stagingPath)) throw new IOException("bad zip entry " + name);
                if (entry.isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    target.mkdirs();
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("can't create " + parent);
                try (OutputStream os = new FileOutputStream(target)) {
                    int n;
                    while ((n = zin.read(buffer)) > 0) os.write(buffer, 0, n);
                }
                if (executable(name)) Os.chmod(target.getAbsolutePath(), 0700);
                files++;
                if (files % 50 == 0) progress.onProgress(strings.extracting(files), -1);
            }
        }
        progress.onProgress(strings.linking(), -1);
        for (String[] link : symlinks) {
            String path = link[1].startsWith("./") ? link[1].substring(2) : link[1];
            File file = new File(staging, path);
            File parent = file.getParentFile();
            if (parent != null && !parent.isDirectory()) //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            Os.symlink(link[0], file.getAbsolutePath());
        }
        progress.onProgress(strings.finishing(), -1);
        //noinspection ResultOfMethodCallIgnored
        new File(staging, "tmp").mkdirs();
        deleteRecursive(prefix);
        if (!staging.renameTo(prefix)) throw new IOException("can't move the bootstrap to " + prefix);
        prepareHome(c);
        //noinspection ResultOfMethodCallIgnored
        new File(dataDir(c), "cache").mkdirs();
        try (OutputStream os = new FileOutputStream(new File(prefix, MARKER))) {
            os.write(("termux bootstrap " + arch() + " " + System.currentTimeMillis() + "\n").getBytes(StandardCharsets.UTF_8));
        }
    }

    /** ~ and the storage links (like termux-setup-storage). */
    private static void prepareHome(Context c) {
        File home = homeDir(c);
        //noinspection ResultOfMethodCallIgnored
        home.mkdirs();
        File storage = new File(home, "storage");
        //noinspection ResultOfMethodCallIgnored
        storage.mkdirs();
        link("/storage/emulated/0", new File(storage, "shared"));
        link("/storage/emulated/0/Download", new File(storage, "downloads"));
        link("/storage/emulated/0/DCIM", new File(storage, "dcim"));
        link("/storage/emulated/0/.sketchware", new File(storage, "sketchware"));
    }

    private static void link(String target, File link) {
        try {
            if (!exists(link)) Os.symlink(target, link.getAbsolutePath());
        } catch (Exception ignored) {
        }
    }

    private static boolean exists(File f) {
        try {
            Os.lstat(f.getAbsolutePath());
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /** Deletes a folder without following symlinks (the bootstrap is full of them). */
    public static void deleteRecursive(File f) {
        if (!exists(f)) return;
        boolean link = java.nio.file.Files.isSymbolicLink(f.toPath());
        if (!link && f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File child : children) deleteRecursive(child);
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ------------------------------------------------------------------ session

    /**
     * A login shell of the Termux environment: PRoot binds our folder to /data/data/com.termux and runs
     * {@code $PREFIX/bin/login} with a clean Termux environment (env -i, so PRoot's own LD_LIBRARY_PATH stays out).
     */
    public static TerminalSession createSession(Context c, TerminalSessionClient client) throws IOException {
        File proot = proot(c);
        if (proot == null) throw new IOException("libproot.so not found in " + c.getApplicationInfo().nativeLibraryDir);
        String nativeDir = c.getApplicationInfo().nativeLibraryDir;
        File data = dataDir(c);
        prepareHome(c);
        //noinspection ResultOfMethodCallIgnored
        new File(prefixDir(c), "tmp").mkdirs();
        //noinspection ResultOfMethodCallIgnored
        new File(data, "cache").mkdirs();
        File tmp = new File(c.getCacheDir(), "proot-termux");
        //noinspection ResultOfMethodCallIgnored
        tmp.mkdirs();

        List<String> args = new ArrayList<>();
        args.add(proot.getAbsolutePath());
        args.add("--kill-on-exit");
        args.add("--link2symlink"); // hard links (dpkg, some builds) become symlinks
        args.add("-b");
        args.add(data.getAbsolutePath() + ":" + TERMUX_DATA);
        args.add("-w");
        args.add(HOME);
        args.add(PREFIX + "/bin/env");
        args.add("-i");
        args.addAll(guestEnvironment());
        args.add(PREFIX + "/bin/login");

        List<String> env = new ArrayList<>();
        env.add("LD_LIBRARY_PATH=" + nativeDir); // libtalloc / libandroid-shmem of PRoot
        env.add("PROOT_TMP_DIR=" + tmp.getAbsolutePath());
        env.add("PROOT_LOADER=" + new File(nativeDir, "libproot-loader.so").getAbsolutePath());
        File loader32 = new File(nativeDir, "libproot-loader32.so");
        if (loader32.isFile()) env.add("PROOT_LOADER_32=" + loader32.getAbsolutePath());
        // PROOT_NO_SECCOMP must not be set (rename() breaks on x86_64, see TerminalManager of Terminal Android)

        return new TerminalSession(proot.getAbsolutePath(), homeDir(c).getAbsolutePath(), args.toArray(new String[0]),
                env.toArray(new String[0]), null, client);
    }

    /** The environment the Termux app gives its shells. */
    private static List<String> guestEnvironment() {
        List<String> env = new ArrayList<>();
        env.add("HOME=" + HOME);
        env.add("PREFIX=" + PREFIX);
        env.add("TMPDIR=" + PREFIX + "/tmp");
        env.add("PATH=" + PREFIX + "/bin:/system/bin:/system/xbin");
        env.add("SHELL=" + PREFIX + "/bin/bash");
        env.add("TERM=xterm-256color");
        env.add("COLORTERM=truecolor");
        env.add("LANG=en_US.UTF-8");
        env.add("TERMUX_VERSION=0.118.3");
        env.add("TERMUX_APP_PACKAGE_MANAGER=apt");
        env.add("TERMUX_MAIN_PACKAGE_FORMAT=debian");
        env.add("TERMUX__PREFIX=" + PREFIX);
        env.add("TERMUX__ROOTFS=" + TERMUX_FILES);
        env.add("TERMUX__HOME=" + HOME);
        env.add("TERMUX_APP__DATA_DIR=" + TERMUX_DATA);
        env.add("TERMUX_APP__PACKAGE_NAME=com.termux");
        // the app targets SDK 28: binaries in the data dir can be executed directly (no system linker trick)
        env.add("TERMUX_EXEC__SYSTEM_LINKER_EXEC__MODE=disable");
        env.add("SKETCHWARE_ARENA=1");
        for (String name : new String[]{"ANDROID_DATA", "ANDROID_ROOT", "ANDROID_ART_ROOT", "ANDROID_I18N_ROOT",
                "ANDROID_TZDATA_ROOT", "ANDROID_RUNTIME_ROOT", "ANDROID_STORAGE", "EXTERNAL_STORAGE", "ANDROID_ASSETS",
                "BOOTCLASSPATH", "DEX2OATBOOTCLASSPATH", "SYSTEMSERVERCLASSPATH"}) {
            String value = System.getenv(name);
            if (value != null && !value.isEmpty()) env.add(name + "=" + value);
        }
        return env;
    }
}
