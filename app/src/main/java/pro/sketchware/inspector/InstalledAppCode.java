package pro.sketchware.inspector;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.apk.module.ApkDecompiler;

/** All DEX work off the UI thread, serialized so two inspectors cannot exhaust the heap together. */
final class InstalledAppCode {
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(null, r, "inspector-jadx", 8L << 20);
        t.setDaemon(true);
        return t;
    });
    private static final long MAX_CACHE = 16L << 20;
    private static final long MAX_CLASS = 4L << 20;

    static final class Result {
        final File file;
        final String code;
        Result(File file, String code) { this.file = file; this.code = code; }
    }

    static Result load(Context context, String pkg, String cls) throws Exception {
        PackageInfo info = context.getPackageManager().getPackageInfo(pkg, 0);
        ApplicationInfo app = info.applicationInfo;
        List<File> inputs = new ArrayList<>();
        inputs.add(new File(app.sourceDir));
        if (app.splitSourceDirs != null) for (String split : app.splitSourceDirs) inputs.add(new File(split));
        StringBuilder signature = new StringBuilder("inspector-v1|").append(pkg).append('|').append(cls)
                .append('|').append(info.lastUpdateTime).append('|').append((android.os.Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode));
        for (File file : inputs) {
            if (!file.isFile() || !file.canRead()) throw new IOException("APK not readable: " + file.getName());
            signature.append('|').append(file.getPath()).append(':').append(file.length()).append(':').append(file.lastModified());
        }
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(signature.toString().getBytes(StandardCharsets.UTF_8));
        StringBuilder key = new StringBuilder();
        for (byte b : hash) key.append(String.format(java.util.Locale.US, "%02x", b & 255));
        File dir = new File(context.getCacheDir(), "inspector-code");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create code cache");
        File target = new File(dir, key + ".java");
        if (target.isFile() && target.length() > 0 && target.length() <= MAX_CLASS) {
            String code = new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
            target.setLastModified(System.currentTimeMillis());
            return new Result(target, code);
        }
        File work = new File(context.getCacheDir(), "inspector-jadx");
        try {
            String code = ApkDecompiler.inspectClass(inputs, cls, work);
            byte[] bytes = code.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_CLASS) throw new IOException("Decompiled class is too large (over 4 MB)");
            File tmp = new File(dir, key + ".tmp");
            Files.write(tmp.toPath(), bytes);
            if (!tmp.renameTo(target)) { tmp.delete(); throw new IOException("Cannot save code cache"); }
            prune(dir, target);
            return new Result(target, code);
        } finally {
            delete(work);
        }
    }

    private static void prune(File dir, File keep) {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        long size = keep.length();
        for (File f : files) if (!f.equals(keep)) {
            size += f.length();
            if (size > MAX_CACHE) { size -= f.length(); f.delete(); }
        }
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File c : children) delete(c);
        file.delete();
    }

    static int resourceId(Context context, String pkg, LayoutInspector.Node node) {
        String full = node.attribute("id");
        if (full == null || !full.contains(":id/")) return 0;
        int colon = full.indexOf(':');
        String owner = full.substring(0, colon);
        String name = full.substring(full.indexOf('/') + 1);
        try {
            Context app = context.createPackageContext(pkg, 0);
            return app.getResources().getIdentifier(name, "id", owner);
        } catch (Exception ignored) {
            return 0; // Compose test tags are not necessarily resource ids.
        }
    }
}
