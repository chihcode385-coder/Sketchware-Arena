package pro.sketchware.core.apply;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.core.content.FileProvider;

import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import a.a.a.Jp;
import a.a.a.ProjectBuilder;
import a.a.a.yq;
import mod.hey.studios.project.ProjectSettings;
import mod.jbk.build.BuildProgressReceiver;
import pro.sketchware.R;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * "Apply Changes ⚡" — quick re-deploy of the project after small edits, like Android Studio.
 * <ul>
 * <li>{@link Mode#EMULATOR}: hot swap inside the embedded BlackBox emulator.</li>
 * <li>{@link Mode#ADB}: silent install through Wireless debugging (Remote Debug).</li>
 * <li>{@link Mode#INSTANT}: the debug app's agent receives the new dex/resources and restarts itself.</li>
 * </ul>
 * Every mode reopens the Activity that was on screen. Builds made with Apply Changes reuse cached
 * resources, cached local library resources and per-class DEX files, and skip R8/ProGuard and StringFog.
 */
public final class ApplyChanges {

    public enum Mode {AUTO, EMULATOR, ADB, INSTANT}

    public static final String ACTION = "pro.sketchware.action.APPLY_CHANGES";
    public static final String EXTRA_RESTORE = "pro.sketchware.extra.APPLY_RESTORE";
    public static final String AGENT = "SketchApplyAgent";
    private static final String TAG = "ApplyChanges";
    private static final int RESULT_APPLIED = 1;
    private static final int RESULT_NEED_INSTALL = 2;

    private ApplyChanges() {
    }

    private static File cacheDir(Context context, String scId, String child) {
        File dir = new File(context.getCacheDir(), "apply_changes" + File.separator + scId + File.separator + child);
        dir.mkdirs();
        return dir;
    }

    // ------------------------------------------------------------------ agent injection

    /** Adds the agent class and its manifest entries. Call after the sources were generated. */
    public static void injectAgent(Context context, yq q) throws IOException {
        String source;
        try (InputStream in = context.getAssets().open("debug/" + AGENT + ".java")) {
            source = new String(readAll(in), StandardCharsets.UTF_8);
        }
        source = source.replace("<?package_name?>", q.packageName)
                .replace("<?host_authority?>", context.getPackageName() + ".provider");
        File out = new File(q.javaFilesPath + File.separator + q.packageNameAsFolders, AGENT + ".java");
        File parent = out.getParentFile();
        if (parent != null) parent.mkdirs();
        FileUtil.writeFile(out.getAbsolutePath(), source);

        String manifest = FileUtil.readFile(q.androidManifestPath);
        int end = manifest.lastIndexOf("</application>");
        if (end < 0 || manifest.contains(q.packageName + "." + AGENT)) return;
        String entries = "        <provider android:name=\"" + q.packageName + "." + AGENT + "\"\n"
                + "            android:authorities=\"" + q.packageName + ".sketchapplyagent\"\n"
                + "            android:exported=\"false\"\n"
                + "            android:initOrder=\"2147483647\" />\n"
                + "        <receiver android:name=\"" + q.packageName + "." + AGENT + "$Receiver\"\n"
                + "            android:exported=\"true\" />\n    ";
        FileUtil.writeFile(q.androidManifestPath, manifest.substring(0, end) + entries + manifest.substring(end));
    }

    // ------------------------------------------------------------------ resource cache

    /** @return true if the linked resources (resources.ap_, R.java) were restored from the cache */
    public static boolean restoreResources(Context context, ProjectBuilder builder, String key) {
        return restoreResources(context, builder, key, "res");
    }

    /** @param slot own cache per kind of build ("res" Apply Changes, "res-run" normal fast builds) */
    public static boolean restoreResources(Context context, ProjectBuilder builder, String key, String slot) {
        try {
            File dir = cacheDir(context, builder.yq.sc_id, slot);
            File keyFile = new File(dir, "key");
            File apk = new File(dir, "resources.ap_");
            File rJava = new File(dir, "rjava");
            if (!keyFile.isFile() || !apk.isFile() || !rJava.isDirectory()) return false;
            if (!key.equals(FileUtil.readFile(keyFile.getAbsolutePath()).trim())) return false;
            copy(apk, new File(builder.yq.resourcesApkPath));
            FileUtil.makeDir(builder.yq.rJavaDirectoryPath);
            FileUtil.copyDirectory(rJava, new File(builder.yq.rJavaDirectoryPath));
            File rules = new File(dir, "aapt_rules.txt");
            if (rules.isFile()) copy(rules, new File(builder.yq.proguardAaptRules));
            return true;
        } catch (Exception e) {
            Log.w(TAG, "Resource cache restore failed", e);
            return false;
        }
    }

    public static void storeResources(Context context, ProjectBuilder builder, String key) {
        storeResources(context, builder, key, "res");
    }

    public static void storeResources(Context context, ProjectBuilder builder, String key, String slot) {
        try {
            File dir = cacheDir(context, builder.yq.sc_id, slot);
            FileUtil.deleteFile(dir.getAbsolutePath());
            dir.mkdirs();
            copy(new File(builder.yq.resourcesApkPath), new File(dir, "resources.ap_"));
            File rJava = new File(dir, "rjava");
            rJava.mkdirs();
            FileUtil.copyDirectory(new File(builder.yq.rJavaDirectoryPath), rJava);
            File rules = new File(builder.yq.proguardAaptRules);
            if (rules.isFile()) copy(rules, new File(dir, "aapt_rules.txt"));
            FileUtil.writeFile(new File(dir, "key").getAbsolutePath(), key);
        } catch (Exception e) {
            Log.w(TAG, "Resource cache store failed", e);
        }
    }

    /** Everything that affects AAPT2's output. Generated files are hashed by content, the rest by size/date. */
    public static String resourcesKey(ProjectBuilder builder) throws Exception {
        yq q = builder.yq;
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        hashContent(digest, new File(q.resDirectoryPath), "");
        hashContent(digest, new File(q.androidManifestPath), "");
        hashSignature(digest, new File(q.assetsPath));
        hashSignature(digest, new File(builder.fpu.getPathAssets(q.sc_id)));
        hashSignature(digest, new File(builder.fpu.getPathResource(q.sc_id)));
        for (String path : builder.mll.getResLocalLibrary()) hashSignature(digest, new File(path));
        for (String path : builder.mll.getAssets()) hashSignature(digest, new File(path));
        List<pro.sketchware.modules.AndroidModules.Module> modules = builder.getAndroidModules();
        for (File dir : pro.sketchware.modules.ModuleBuildMerger.resDirs(modules)) hashSignature(digest, dir);
        for (File dir : pro.sketchware.modules.ModuleBuildMerger.assetDirs(modules)) hashSignature(digest, dir);
        StringBuilder extra = new StringBuilder();
        for (Jp library : builder.builtInLibraryManager.getLibraries()) extra.append(library.getName()).append(';');
        extra.append(builder.settings.getMinSdkVersion()).append(';')
                .append(builder.settings.getValue(ProjectSettings.SETTING_TARGET_SDK_VERSION, "")).append(';')
                .append(q.versionCode).append(';').append(q.versionName).append(';')
                .append(builder.getLibraryPackageNames()).append(';').append(builder.androidJarPath)
                .append(pro.sketchware.debugger.DebugBuild.isActive() ? ";debug" : "");
        digest.update(extra.toString().getBytes(StandardCharsets.UTF_8));
        return hex(digest.digest());
    }

    /** Cache key of a compiled local library res directory (by path, size and date of its files). */
    public static String signature(String path) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-1");
            hashSignature(digest, new File(path));
            return hex(digest.digest());
        } catch (Exception e) {
            return null;
        }
    }

    public static File localLibraryResCache(Context context, String key) {
        File dir = new File(context.getCacheDir(), "apply_changes" + File.separator + "libres");
        dir.mkdirs();
        return new File(dir, key + ".zip");
    }

    // ------------------------------------------------------------------ incremental DEX

    /**
     * D8 with a per-class cache: only changed .class files are dexed, then all cached
     * per-class DEX files are merged into bin/dex.
     */
    public static void dexIncremental(Context context, ProjectBuilder builder, BuildProgressReceiver progress) throws Exception {
        yq q = builder.yq;
        int minApi = builder.settings.getMinSdkVersion();
        List<Path> libraries = new ArrayList<>();
        for (String jar : builder.getClasspath().split(":")) {
            if (!jar.trim().isEmpty()) libraries.add(Paths.get(jar));
        }
        String configKey = hex(sha1((minApi + "|" + builder.getClasspath()).getBytes(StandardCharsets.UTF_8))).substring(0, 12);
        File cache = cacheDir(context, q.sc_id, "dex" + File.separator + configKey);
        File[] siblings = cache.getParentFile() != null ? cache.getParentFile().listFiles() : null;
        if (siblings != null) {
            for (File sibling : siblings) {
                if (!sibling.equals(cache)) FileUtil.deleteFile(sibling.getAbsolutePath());
            }
        }

        File classesDir = new File(q.compiledClassesPath);
        String root = classesDir.getAbsolutePath() + File.separator;
        Map<File, File> dexOfClass = new LinkedHashMap<>();
        List<File> changed = new ArrayList<>();
        for (File classFile : FileUtil.listFilesRecursively(classesDir, ".class")) {
            String name = classFile.getName();
            if (name.equals("module-info.class")) continue;
            File cached = new File(cache, hex(sha1(readAll(new FileInputStream(classFile)))) + ".dex");
            dexOfClass.put(classFile, cached);
            if (!cached.isFile()) changed.add(classFile);
        }

        if (!changed.isEmpty()) {
            if (progress != null) progress.onProgress("D8: dexing " + changed.size() + " changed classes", 17);
            File tmp = new File(cache, "tmp");
            FileUtil.deleteFile(tmp.getAbsolutePath());
            tmp.mkdirs();
            List<Path> programFiles = new ArrayList<>();
            for (File classFile : changed) programFiles.add(classFile.toPath());
            D8.run(D8Command.builder()
                    .setMode(CompilationMode.DEBUG)
                    .setIntermediate(true)
                    .setMinApiLevel(minApi)
                    .addLibraryFiles(libraries)
                    .addProgramFiles(programFiles)
                    .setOutput(tmp.toPath(), OutputMode.DexFilePerClassFile)
                    .build());
            Set<String> expected = new HashSet<>();
            for (File classFile : changed) {
                String relative = classFile.getAbsolutePath().substring(root.length());
                expected.add(new File(tmp, relative.substring(0, relative.length() - ".class".length()) + ".dex").getAbsolutePath());
            }
            for (File produced : FileUtil.listFilesRecursively(tmp, ".dex")) {
                if (!expected.contains(produced.getAbsolutePath())) {
                    // Global synthetics (records, ...) can't be cached per class: let the normal D8 run handle it
                    FileUtil.deleteFile(tmp.getAbsolutePath());
                    throw new IllegalStateException("D8 produced a DEX file without a class file: " + produced.getName());
                }
            }
            for (File classFile : changed) {
                String relative = classFile.getAbsolutePath().substring(root.length());
                File produced = new File(tmp, relative.substring(0, relative.length() - ".class".length()) + ".dex");
                File cached = dexOfClass.get(classFile);
                if (produced.isFile() && cached != null) {
                    if (!produced.renameTo(cached)) copy(produced, cached);
                } else {
                    dexOfClass.remove(classFile);
                }
            }
            FileUtil.deleteFile(tmp.getAbsolutePath());
        } else if (progress != null) {
            progress.onProgress("D8: no class changed, reusing cached DEX", 17);
        }

        // Drop cache entries of classes that no longer exist
        Set<String> used = new HashSet<>();
        List<Path> dexFiles = new ArrayList<>();
        for (File dex : dexOfClass.values()) {
            if (used.add(dex.getName())) dexFiles.add(dex.toPath());
        }
        File[] cachedFiles = cache.listFiles();
        if (cachedFiles != null) {
            for (File file : cachedFiles) {
                if (!used.contains(file.getName())) FileUtil.deleteFile(file.getAbsolutePath());
            }
        }

        File output = new File(q.binDirectoryPath, "dex");
        FileUtil.deleteFile(output.getAbsolutePath());
        output.mkdirs();
        if (dexFiles.isEmpty()) return;
        D8.run(D8Command.builder()
                .setMode(CompilationMode.DEBUG)
                .setMinApiLevel(minApi)
                .addProgramFiles(dexFiles)
                .setOutput(output.toPath(), OutputMode.DexIndexed)
                .build());
    }

    // ------------------------------------------------------------------ Instant Run patch

    /**
     * Instant Run: a small unsigned "patch APK" with only the project's own DEX files and the linked
     * resources. Library DEX files, native libraries and signing are skipped: the agent puts the patch
     * in front of the installed APK, so everything else still comes from the installed app.
     */
    public static File buildPatchApk(ProjectBuilder builder) throws IOException {
        yq q = builder.yq;
        File patch = new File(q.binDirectoryPath, "instant-patch.apk");
        patch.delete();
        try (java.util.zip.ZipOutputStream out = new java.util.zip.ZipOutputStream(new FileOutputStream(patch))) {
            out.setLevel(java.util.zip.Deflater.BEST_SPEED);
            Set<String> written = new HashSet<>();
            List<File> dexFiles = FileUtil.listFilesRecursively(new File(q.binDirectoryPath, "dex"), ".dex");
            dexFiles.sort((a, b) -> dexIndex(a.getName()) - dexIndex(b.getName()));
            int index = 1;
            for (File dex : dexFiles) {
                String name = index == 1 ? "classes.dex" : "classes" + index + ".dex";
                index++;
                out.putNextEntry(new java.util.zip.ZipEntry(name));
                try (InputStream in = new FileInputStream(dex)) {
                    pipe(in, out);
                }
                out.closeEntry();
                written.add(name);
            }
            File resources = new File(q.resourcesApkPath);
            if (resources.isFile()) {
                try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(resources)) {
                    java.util.Enumeration<? extends java.util.zip.ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        java.util.zip.ZipEntry entry = entries.nextElement();
                        if (entry.isDirectory() || !written.add(entry.getName())) continue;
                        java.util.zip.ZipEntry copy = new java.util.zip.ZipEntry(entry.getName());
                        out.putNextEntry(copy);
                        try (InputStream in = zip.getInputStream(entry)) {
                            pipe(in, out);
                        }
                        out.closeEntry();
                    }
                }
            }
        }
        return patch;
    }

    private static void pipe(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
    }

    private static int dexIndex(String name) {
        String digits = name.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) return 1;
        try {
            return Integer.parseInt(digits);
        } catch (NumberFormatException e) {
            return Integer.MAX_VALUE;
        }
    }

    // ------------------------------------------------------------------ delivery

    public interface Fallback {
        /** Called on the main thread when the change can't be applied without a normal install. */
        void install(String reason);
    }

    public static boolean isInstalled(Context context, String packageName) {
        try {
            context.getPackageManager().getPackageInfo(packageName, 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    /**
     * Instant Run: sends the new APK to the running (or stopped) debug app's agent. The agent keeps the
     * patch, the app restarts and the same Activity is reopened — no reinstall, no install dialog.
     */
    public static void instantRun(Activity activity, File apk, String packageName, Fallback fallback) {
        if (!isInstalled(activity, packageName)) {
            fallback.install("not installed yet");
            return;
        }
        Uri uri;
        try {
            uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", apk);
            activity.grantUriPermission(packageName, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION);
        } catch (Exception e) {
            fallback.install(e.toString());
            return;
        }
        Handler handler = new Handler(Looper.getMainLooper());
        boolean[] answered = {false};
        Runnable timeout = () -> {
            if (answered[0]) return;
            answered[0] = true;
            fallback.install("the app did not answer");
        };
        Intent intent = new Intent(ACTION)
                .setComponent(new ComponentName(packageName, packageName + "." + AGENT + "$Receiver"))
                .setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_INCLUDE_STOPPED_PACKAGES
                        | Intent.FLAG_RECEIVER_FOREGROUND);
        try {
            activity.sendOrderedBroadcast(intent, null, new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent result) {
                    if (answered[0]) return;
                    answered[0] = true;
                    handler.removeCallbacks(timeout);
                    int code = getResultCode();
                    String data = getResultData();
                    if (code == RESULT_APPLIED) {
                        SketchwareUtil.toast(activity.getString(R.string.apply_changes_applied));
                        handler.postDelayed(() -> launchWithRestore(activity, packageName), 700);
                    } else if (code == RESULT_NEED_INSTALL) {
                        fallback.install(data);
                    } else if (code == 0) {
                        fallback.install("the installed app has no Apply Changes agent yet");
                    } else {
                        fallback.install(data != null ? data : "error " + code);
                    }
                }
            }, handler, 0, null, null);
        } catch (Exception e) {
            answered[0] = true;
            fallback.install(e.toString());
            return;
        }
        handler.postDelayed(timeout, 20000);
    }

    /** Starts the app and lets its agent reopen the Activity that was on screen. */
    public static boolean launchWithRestore(Context context, String packageName) {
        Intent launch = context.getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) return false;
        launch.putExtra(EXTRA_RESTORE, true);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try {
            context.startActivity(launch);
            return true;
        } catch (Exception e) {
            Log.e(TAG, "Launch failed", e);
            return false;
        }
    }

    // ------------------------------------------------------------------ helpers

    private static void hashContent(MessageDigest digest, File file, String relative) throws IOException {
        if (!file.exists()) {
            digest.update(("missing:" + relative).getBytes(StandardCharsets.UTF_8));
            return;
        }
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) return;
            Arrays.sort(children);
            for (File child : children) hashContent(digest, child, relative + "/" + child.getName());
            return;
        }
        digest.update(("file:" + relative + ":" + file.length()).getBytes(StandardCharsets.UTF_8));
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
    }

    private static void hashSignature(MessageDigest digest, File file) {
        digest.update(("sig:" + file.getAbsolutePath()).getBytes(StandardCharsets.UTF_8));
        signatureOf(digest, file, "");
    }

    private static void signatureOf(MessageDigest digest, File file, String relative) {
        if (!file.exists()) return;
        if (file.isDirectory()) {
            File[] children = file.listFiles();
            if (children == null) return;
            Arrays.sort(children);
            for (File child : children) signatureOf(digest, child, relative + "/" + child.getName());
            return;
        }
        digest.update((relative + ":" + file.length() + ":" + file.lastModified() + "\n").getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] sha1(byte[] data) throws Exception {
        return MessageDigest.getInstance("SHA-1").digest(data);
    }

    private static String hex(byte[] bytes) {
        StringBuilder builder = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) builder.append(String.format(java.util.Locale.ROOT, "%02x", b & 0xff));
        return builder.toString();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream input = in) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = input.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toByteArray();
        }
    }

    public static void copy(File from, File to) throws IOException {
        File parent = to.getParentFile();
        if (parent != null) parent.mkdirs();
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            byte[] buffer = new byte[64 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        }
    }
}
