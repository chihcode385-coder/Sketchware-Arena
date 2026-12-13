package pro.sketchware.libraries.resolver;

import androidx.annotation.Nullable;

import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.L8;
import com.android.tools.r8.L8Command;
import com.android.tools.r8.OutputMode;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import pro.sketchware.utility.SketchwarePaths;

/**
 * Core library desugaring, like Android Studio's {@code coreLibraryDesugaringEnabled true} with
 * {@code coreLibraryDesugaring 'com.android.tools:desugar_jdk_libs'}: java.time, java.util.stream, java.util.function,
 * Optional, … work below the Android version that added them.
 * <ul>
 *     <li>the project's classes and the downloaded libraries that use those APIs are dexed with the desugared library
 *     configuration (calls are rewritten to j$.time…);</li>
 *     <li>L8 compiles desugar_jdk_libs (the j$ implementation) into an extra DEX file of the app.</li>
 * </ul>
 * The two JARs are downloaded once into libs/desugar.
 */
public final class Desugaring {
    public static final String VERSION = "2.1.5";
    private static final String GROUP = "com.android.tools";

    private Desugaring() {
    }

    /** Errors still throw (CompilationFailedException); warnings about missing classes / Kotlin metadata aren't printed. */
    static final com.android.tools.r8.DiagnosticsHandler QUIET = new com.android.tools.r8.DiagnosticsHandler() {
        @Override
        public void warning(com.android.tools.r8.Diagnostic diagnostic) {
        }

        @Override
        public void info(com.android.tools.r8.Diagnostic diagnostic) {
        }
    };

    public static File dir() {
        return new File(SketchwarePaths.getRootPath(), "libs/desugar");
    }

    private static File libraryJar() {
        return new File(dir(), "desugar_jdk_libs-" + VERSION + ".jar");
    }

    private static File configFile() {
        return new File(dir(), "desugar-" + VERSION + ".json");
    }

    /** Downloads desugar_jdk_libs and its configuration (once). */
    public static synchronized void ensureDownloaded(LibraryResolver.Log log) throws IOException {
        File dir = dir();
        if (libraryJar().isFile() && configFile().isFile()) return;
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Couldn't create " + dir);
        MavenRepos repos = new MavenRepos(log);
        if (!libraryJar().isFile()) {
            log.log("Downloading desugar_jdk_libs " + VERSION + " …");
            File tmp = new File(dir, libraryJar().getName() + ".part");
            if (repos.download(GROUP, MavenRepos.file(GROUP, "desugar_jdk_libs", VERSION, null, "jar"), null, tmp, null) == null
                    || !tmp.renameTo(libraryJar())) {
                throw new IOException("Couldn't download " + GROUP + ":desugar_jdk_libs:" + VERSION);
            }
        }
        if (!configFile().isFile()) {
            File jar = new File(dir, "desugar_jdk_libs_configuration-" + VERSION + ".jar");
            if (repos.download(GROUP, MavenRepos.file(GROUP, "desugar_jdk_libs_configuration", VERSION, null, "jar"), null, jar, null) == null) {
                throw new IOException("Couldn't download " + GROUP + ":desugar_jdk_libs_configuration:" + VERSION);
            }
            try (ZipFile zip = new ZipFile(jar)) {
                ZipEntry entry = zip.getEntry("META-INF/desugar/d8/desugar.json");
                if (entry == null) throw new IOException("desugar.json not found in " + jar.getName());
                try (InputStream in = zip.getInputStream(entry)) {
                    Files.write(configFile().toPath(), LibraryInstaller.readFully(in));
                }
            } finally {
                jar.delete();
            }
        }
    }

    /** The desugared library configuration (JSON) for D8 / L8. */
    public static String configuration() throws IOException {
        return new String(Files.readAllBytes(configFile().toPath()), StandardCharsets.UTF_8);
    }

    /**
     * The j$ runtime for {@code minSdk}, compiled by L8 (cached per minSdk).
     *
     * @return its DEX files
     */
    public static synchronized List<File> runtimeDexes(int minSdk, File androidJar) throws Exception {
        File out = new File(dir(), "runtime-api" + minSdk);
        List<File> dexes = dexesIn(out);
        if (!dexes.isEmpty()) return dexes;
        File tmp = new File(dir(), "runtime-api" + minSdk + ".tmp");
        LibraryInstaller.deleteRecursively(tmp);
        tmp.mkdirs();
        L8.run(L8Command.builder(QUIET)
                .addDesugaredLibraryConfiguration(configuration())
                .addProgramFiles(libraryJar().toPath())
                .addLibraryFiles(androidJar.toPath())
                .setMinApiLevel(minSdk)
                .setMode(CompilationMode.RELEASE)
                .setOutput(tmp.toPath(), OutputMode.DexIndexed)
                .build());
        LibraryInstaller.deleteRecursively(out);
        if (!tmp.renameTo(out)) throw new IOException("Couldn't move " + tmp);
        return dexesIn(out);
    }

    /** Whether a JAR calls APIs the desugared library provides (only those are dexed again). */
    public static boolean usesDesugaredApis(File jar) {
        try (ZipFile zip = new ZipFile(jar)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (!e.getName().endsWith(".class")) continue;
                String text;
                try (InputStream in = zip.getInputStream(e)) {
                    text = new String(LibraryInstaller.readFully(in), StandardCharsets.ISO_8859_1);
                }
                if (text.contains("java/time/") || text.contains("java/util/stream/") || text.contains("java/util/function/")
                        || text.contains("java/util/Optional") || text.contains("java/util/concurrent/ConcurrentHashMap$KeySetView")) {
                    return true;
                }
            }
        } catch (IOException ignored) {
        }
        return false;
    }

    /**
     * A local library's classes dexed with the desugared library configuration, cached next to its classes.dex in
     * {@code desugared-api<minSdk>/}.
     *
     * @return the DEX files to use instead of the library's own ones, or null if the library doesn't need it
     */
    @Nullable
    public static List<File> desugaredLibraryDexes(File libraryDir, int minSdk, File androidJar, Collection<Path> classpath)
            throws Exception {
        File jar = new File(libraryDir, "classes.jar");
        if (!jar.isFile()) return null;
        File out = new File(libraryDir, "desugared-api" + minSdk);
        File marker = new File(out, ".none");
        if (marker.isFile() && marker.lastModified() >= jar.lastModified()) return null;
        List<File> cached = dexesIn(out);
        if (!cached.isEmpty() && cached.get(0).lastModified() >= jar.lastModified()) return cached;
        LibraryInstaller.deleteRecursively(out);
        out.mkdirs();
        if (!usesDesugaredApis(jar)) {
            Files.write(marker.toPath(), new byte[0]);
            return null;
        }
        List<Path> others = new ArrayList<>(classpath);
        others.remove(jar.toPath());
        D8.run(D8Command.builder(QUIET)
                .setMode(CompilationMode.RELEASE)
                .setIntermediate(true)
                .setMinApiLevel(minSdk)
                .addDesugaredLibraryConfiguration(configuration())
                .addProgramFiles(jar.toPath())
                .addLibraryFiles(androidJar.toPath())
                .addClasspathFiles(others)
                .setOutput(out.toPath(), OutputMode.DexIndexed)
                .build());
        return dexesIn(out);
    }

    private static List<File> dexesIn(File dir) {
        List<File> out = new ArrayList<>();
        File first = new File(dir, "classes.dex");
        if (!first.isFile()) return out;
        out.add(first);
        for (int i = 2; ; i++) {
            File f = new File(dir, "classes" + i + ".dex");
            if (!f.isFile()) break;
            out.add(f);
        }
        return out;
    }
}
