package pro.sketchware.libraries;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import mod.jbk.build.BuiltInLibraries;
import pro.sketchware.utility.FileUtil;

/**
 * Sketchware Arena: makes local libraries (libs/local_libs/&lt;name&gt;/) from files of the device – an AAR, a JAR,
 * a ZIP (an exploded library, an AAR or JARs inside) or a folder – and (re)builds their classes.dex with D8.
 * All methods do file / D8 work: call them on a worker thread.
 */
public final class LocalLibraryImporter {

    public interface Log {
        void line(String text);
    }

    private static final Pattern PACKAGE = Pattern.compile("\\bpackage\\s*=\\s*\"([^\"]+)\"");

    private LocalLibraryImporter() {
    }

    /** "okhttp-4.12.0.aar" → "okhttp-4.12.0" (a valid folder name). */
    @NonNull
    public static String suggestName(@NonNull String fileName) {
        String name = fileName;
        String lower = name.toLowerCase(Locale.ROOT);
        for (String ext : new String[]{".aar", ".jar", ".zip"}) {
            if (lower.endsWith(ext)) {
                name = name.substring(0, name.length() - ext.length());
                break;
            }
        }
        name = name.replaceAll("[\\\\/:*?\"<>|\\s]+", "_").trim();
        return name.isEmpty() ? "library" : name;
    }

    /** True for the files the import accepts (folders are accepted too). */
    public static boolean isSupported(@NonNull File file) {
        if (file.isDirectory()) return true;
        String lower = file.getName().toLowerCase(Locale.ROOT);
        return lower.endsWith(".aar") || lower.endsWith(".jar") || lower.endsWith(".zip");
    }

    /**
     * Imports {@code source} as the new library folder {@code libraryDir} (must not exist) and dexes it.
     * On failure the half-made folder is removed.
     */
    public static void importLibrary(@NonNull File source, @NonNull File libraryDir, int minApi, @NonNull Log log) throws Exception {
        if (libraryDir.exists()) throw new IOException("A library with this name already exists");
        try {
            if (!libraryDir.mkdirs()) throw new IOException("Can't create " + libraryDir);
            fill(source, libraryDir, log);
            finish(libraryDir, minApi, log);
        } catch (Exception e) {
            FileUtil.deleteFile(libraryDir.getAbsolutePath());
            throw e;
        }
    }

    /** An empty library folder, to be filled in the file manager (classes.jar, res, AndroidManifest.xml …). */
    public static void createEmpty(@NonNull File libraryDir) throws IOException {
        if (libraryDir.exists()) throw new IOException("A library with this name already exists");
        if (!libraryDir.mkdirs()) throw new IOException("Can't create " + libraryDir);
    }

    private static void fill(File source, File libraryDir, Log log) throws IOException {
        String lower = source.getName().toLowerCase(Locale.ROOT);
        if (source.isDirectory()) {
            log.line("Copying " + source.getName() + "…");
            File root = libraryRoot(source);
            File[] children = root.listFiles();
            if (children != null) for (File child : children) FileUtil.copyDirectory(child, new File(libraryDir, child.getName()));
            collectJars(libraryDir, log);
        } else if (lower.endsWith(".jar")) {
            log.line("Copying " + source.getName() + " as classes.jar…");
            copy(source, new File(libraryDir, "classes.jar"));
        } else if (lower.endsWith(".aar")) {
            log.line("Extracting " + source.getName() + "…");
            extract(source, libraryDir);
            collectJars(libraryDir, log);
        } else if (lower.endsWith(".zip")) {
            log.line("Extracting " + source.getName() + "…");
            File temp = new File(libraryDir.getParentFile(), "." + libraryDir.getName() + ".import");
            FileUtil.deleteFile(temp.getAbsolutePath());
            try {
                extract(source, temp);
                File root = libraryRoot(temp);
                File aar = single(root, ".aar");
                if (aar != null && !new File(root, "classes.jar").exists()) {
                    log.line("Extracting " + aar.getName() + "…");
                    extract(aar, libraryDir);
                } else {
                    File[] children = root.listFiles();
                    if (children != null) for (File child : children) FileUtil.copyDirectory(child, new File(libraryDir, child.getName()));
                }
                collectJars(libraryDir, log);
            } finally {
                FileUtil.deleteFile(temp.getAbsolutePath());
            }
        } else {
            throw new IOException("Unsupported file: " + source.getName() + " (AAR, JAR, ZIP or a folder)");
        }
    }

    /** The folder with the library files: a single sub-folder is stepped into (zip of a folder). */
    private static File root(File dir) {
        File[] children = dir.listFiles(f -> !f.getName().startsWith(".") && !f.getName().equals("__MACOSX"));
        if (children != null && children.length == 1 && children[0].isDirectory()) return children[0];
        return dir;
    }

    private static File libraryRoot(File dir) {
        File current = dir;
        for (int i = 0; i < 3; i++) {
            if (new File(current, "classes.jar").exists() || new File(current, "AndroidManifest.xml").exists()) return current;
            File next = root(current);
            if (next == current) break;
            current = next;
        }
        return current;
    }

    @Nullable
    private static File single(File dir, String extension) {
        File[] files = dir.listFiles(f -> f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(extension));
        return files != null && files.length == 1 ? files[0] : null;
    }

    /**
     * The build only reads classes.jar: JARs next to it (AAR libs/*.jar, a ZIP of JARs) are merged into it,
     * a single other JAR becomes it.
     */
    private static void collectJars(File libraryDir, Log log) throws IOException {
        List<File> jars = new ArrayList<>();
        File main = new File(libraryDir, "classes.jar");
        if (main.isFile()) jars.add(main);
        for (File dir : new File[]{libraryDir, new File(libraryDir, "libs")}) {
            File[] files = dir.listFiles(f -> f.isFile() && f.getName().toLowerCase(Locale.ROOT).endsWith(".jar")
                    && !f.getName().equals("classes.jar"));
            if (files != null) for (File f : files) jars.add(f);
        }
        if (jars.size() <= 1 && main.isFile()) return;
        if (jars.isEmpty()) return;
        if (jars.size() == 1) {
            log.line("Using " + jars.get(0).getName() + " as classes.jar");
            if (!jars.get(0).renameTo(main)) copy(jars.get(0), main);
            return;
        }
        log.line("Merging " + jars.size() + " JARs into classes.jar…");
        File merged = new File(libraryDir, "classes.jar.tmp");
        Set<String> seen = new HashSet<>();
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(merged))) {
            for (File jar : jars) {
                try (ZipFile zip = new ZipFile(jar)) {
                    Enumeration<? extends ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry entry = entries.nextElement();
                        if (entry.isDirectory() || !seen.add(entry.getName())) continue;
                        out.putNextEntry(new ZipEntry(entry.getName()));
                        try (InputStream in = zip.getInputStream(entry)) {
                            pipe(in, out);
                        }
                        out.closeEntry();
                    }
                }
            }
        }
        for (File jar : jars) {
            if (!jar.equals(main)) //noinspection ResultOfMethodCallIgnored
                jar.delete();
        }
        //noinspection ResultOfMethodCallIgnored
        main.delete();
        if (!merged.renameTo(main)) throw new IOException("Can't write classes.jar");
    }

    /** config (the R package) from the manifest, then classes.dex. */
    private static void finish(File libraryDir, int minApi, Log log) throws Exception {
        writeConfig(libraryDir);
        if (new File(libraryDir, "classes.jar").isFile()) {
            dex(libraryDir, minApi, log);
        } else if (!new File(libraryDir, "classes.dex").isFile()) {
            log.line("No classes.jar: a resources-only library");
        }
    }

    /** Writes config = the manifest's package (the package of the library's R class) if there is one. */
    public static void writeConfig(@NonNull File libraryDir) {
        File manifest = new File(libraryDir, "AndroidManifest.xml");
        File config = new File(libraryDir, "config");
        if (!manifest.isFile() || config.exists()) return;
        Matcher m = PACKAGE.matcher(FileUtil.readFile(manifest.getAbsolutePath()));
        if (m.find()) FileUtil.writeFile(config.getAbsolutePath(), m.group(1).trim());
    }

    /** True if classes.jar is newer than classes.dex (or there is no DEX yet). */
    public static boolean needsDex(@NonNull File libraryDir) {
        File jar = new File(libraryDir, "classes.jar");
        File dex = new File(libraryDir, "classes.dex");
        return jar.isFile() && (!dex.isFile() || jar.lastModified() > dex.lastModified());
    }

    /** classes.jar → classes.dex (+ classes2.dex …) with D8, like downloaded libraries. */
    public static void dex(@NonNull File libraryDir, int minApi, @NonNull Log log) throws Exception {
        File jar = new File(libraryDir, "classes.jar");
        if (!jar.isFile()) throw new IOException("The library has no classes.jar");
        BuiltInLibraries.maybeExtractAndroidJar();
        File androidJar = new File(BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH, "android.jar");
        log.line("Dexing classes.jar (minSdk " + minApi + ")…");
        File out = new File(libraryDir, ".dex-out");
        FileUtil.deleteFile(out.getAbsolutePath());
        if (!out.mkdirs()) throw new IOException("Can't create " + out);
        try {
            D8Command.Builder builder = D8Command.builder()
                    .setIntermediate(true)
                    .setMode(CompilationMode.RELEASE)
                    .setMinApiLevel(minApi)
                    .addProgramFiles(jar.toPath())
                    .setOutput(out.toPath(), OutputMode.DexIndexed);
            if (androidJar.isFile()) builder.addLibraryFiles(androidJar.toPath());
            // the built-in libraries (AndroidX, Material, Kotlin …) the library may use
            File[] builtIns = BuiltInLibraries.EXTRACTED_BUILT_IN_LIBRARIES_PATH.listFiles();
            List<Path> classpath = new ArrayList<>();
            if (builtIns != null) for (File dir : builtIns) {
                File classes = new File(dir, "classes.jar");
                if (classes.isFile()) classpath.add(classes.toPath());
            }
            if (!classpath.isEmpty()) builder.addClasspathFiles(classpath);
            D8.run(builder.build());
            File[] old = libraryDir.listFiles(f -> f.getName().matches("classes\\d*\\.dex"));
            if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                f.delete();
            File[] produced = out.listFiles(f -> f.getName().endsWith(".dex"));
            if (produced == null || produced.length == 0) throw new IOException("D8 produced no DEX file");
            for (File f : produced) {
                if (!f.renameTo(new File(libraryDir, f.getName()))) copy(f, new File(libraryDir, f.getName()));
            }
            log.line("Done: " + produced.length + " DEX file" + (produced.length == 1 ? "" : "s"));
        } finally {
            FileUtil.deleteFile(out.getAbsolutePath());
        }
    }

    /** Extracts a ZIP / AAR / JAR into {@code destination} (entries can't leave it). Returns the number of files. */
    public static int extract(@NonNull File archive, @NonNull File destination) throws IOException {
        if (!destination.isDirectory() && !destination.mkdirs()) throw new IOException("Can't create " + destination);
        String base = destination.getCanonicalPath() + File.separator;
        int count = 0;
        try (ZipFile zip = new ZipFile(archive)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                File target = new File(destination, entry.getName());
                if (!target.getCanonicalPath().startsWith(base)) continue; // zip slip
                if (entry.isDirectory()) {
                    //noinspection ResultOfMethodCallIgnored
                    target.mkdirs();
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
                try (InputStream in = zip.getInputStream(entry); OutputStream out = new FileOutputStream(target)) {
                    pipe(in, out);
                }
                count++;
            }
        }
        return count;
    }

    private static void copy(File from, File to) throws IOException {
        try (InputStream in = new FileInputStream(from); OutputStream out = new FileOutputStream(to)) {
            pipe(in, out);
        }
    }

    private static void pipe(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int n;
        while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
    }
}
