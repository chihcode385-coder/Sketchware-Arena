package pro.sketchware.libraries.resolver;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;
import com.google.gson.Gson;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import pro.sketchware.utility.SketchwarePaths;

/**
 * Annotation processors (Gradle's annotationProcessor / kapt for Java code) run by the Eclipse compiler while the
 * project is compiled: Glide's {@code @GlideModule}, AutoValue, Room / Dagger (as far as they work outside javac), ….
 * <p>
 * Android can't load .class files, so the processors and their dependencies are resolved like libraries, dexed once
 * (libs/processors) and loaded with a DexClassLoader whose parent only exposes the JDK / Android classes and the
 * annotation processing API (javax.lang.model, javax.annotation.processing, javax.tools) of the app: the processors'
 * own Guava / Kotlin / JavaPoet don't clash with the app's. ECJ gets the processor instances through
 * {@link AptMain} (its own discovery would use a URLClassLoader).
 */
public final class AnnotationProcessors {

    /** data/&lt;sc_id&gt;/annotation_processors.json */
    public static final class Config {
        public List<String> processors = new ArrayList<>();
        /** -Akey=value options */
        public Map<String, String> options = new LinkedHashMap<>();
    }

    public static final class Loaded {
        public final List<Object> processors = new ArrayList<>();
        public final List<String> names = new ArrayList<>();
        public final Map<String, String> options = new LinkedHashMap<>();
    }

    private AnnotationProcessors() {
    }

    private static File file(String scId) {
        return new File(SketchwarePaths.getRootPath(), "data/" + scId + "/annotation_processors.json");
    }

    @NonNull
    public static Config read(String scId) {
        File f = file(scId);
        if (f.isFile()) {
            try {
                Config c = new Gson().fromJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), Config.class);
                if (c != null) {
                    if (c.processors == null) c.processors = new ArrayList<>();
                    if (c.options == null) c.options = new LinkedHashMap<>();
                    return c;
                }
            } catch (Exception ignored) {
            }
        }
        return new Config();
    }

    public static void write(String scId, Config config) throws IOException {
        File f = file(scId);
        File parent = f.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.write(f.toPath(), new Gson().toJson(config).getBytes(StandardCharsets.UTF_8));
    }

    /** Adds processors (replacing another version of the same group:artifact). */
    public static int add(String scId, Collection<String> coordinates) throws IOException {
        Config c = read(scId);
        int added = 0;
        for (String coordinate : coordinates) {
            String ga = LibraryInstaller.groupArtifact(coordinate);
            c.processors.removeIf(p -> LibraryInstaller.groupArtifact(p).equals(ga));
            c.processors.add(coordinate);
            added++;
        }
        write(scId, c);
        return added;
    }

    public static boolean hasProcessors(String scId) {
        return !read(scId).processors.isEmpty();
    }

    private static File dir() {
        return new File(SketchwarePaths.getRootPath(), "libs/processors");
    }

    /**
     * Resolves, downloads and dexes the project's processors (once), then loads them.
     *
     * @return null when the project has none
     */
    @Nullable
    public static Loaded load(String scId, File androidJar, LibraryResolver.Log log) throws Exception {
        Config config = read(scId);
        if (config.processors.isEmpty()) return null;
        int api = deviceApi();
        List<File> jars = prepare(config.processors, log);
        List<File> dexJars = new ArrayList<>();
        List<Path> classpath = new ArrayList<>();
        for (File jar : jars) classpath.add(jar.toPath());
        for (File jar : jars) dexJars.add(dexJar(jar, api, androidJar, classpath));

        Loaded loaded = new Loaded();
        loaded.options.putAll(config.options);
        StringBuilder path = new StringBuilder();
        for (File d : dexJars) {
            if (path.length() > 0) path.append(File.pathSeparatorChar);
            path.append(d.getAbsolutePath());
        }
        ClassLoader loader = newDexClassLoader(path.toString(), new ApiOnlyClassLoader(AnnotationProcessors.class.getClassLoader()));
        Set<String> classNames = new LinkedHashSet<>();
        for (File jar : jars) classNames.addAll(serviceNames(jar));
        for (String name : classNames) {
            try {
                loaded.processors.add(loader.loadClass(name).getDeclaredConstructor().newInstance());
                loaded.names.add(name);
            } catch (Throwable t) {
                log.log("! Annotation processor " + name + " can't run on Android: " + t);
            }
        }
        if (loaded.processors.isEmpty()) {
            throw new IOException("None of the annotation processors (" + config.processors + ") could be loaded");
        }
        return loaded;
    }

    /** DexClassLoader through reflection (the class exists on Android only). */
    private static ClassLoader newDexClassLoader(String dexPath, ClassLoader parent) throws Exception {
        Class<?> c = Class.forName("dalvik.system.DexClassLoader");
        return (ClassLoader) c.getConstructor(String.class, String.class, String.class, ClassLoader.class)
                .newInstance(dexPath, null, null, parent);
    }

    private static int deviceApi() {
        try {
            return Math.max(26, (Integer) Class.forName("android.os.Build$VERSION").getField("SDK_INT").get(null));
        } catch (Throwable t) {
            return 26;
        }
    }

    /** The JARs of the processors and their dependencies (built-in libraries aren't used: they run in Sketchware). */
    static List<File> prepare(List<String> coordinates, LibraryResolver.Log log) throws Exception {
        File jarsDir = new File(dir(), "jars");
        jarsDir.mkdirs();
        String key = String.valueOf(new ArrayList<>(new java.util.TreeSet<>(coordinates)).hashCode());
        File list = new File(dir(), "set-" + key + ".txt");
        if (list.isFile()) {
            List<File> cached = new ArrayList<>();
            boolean complete = true;
            for (String line : new String(Files.readAllBytes(list.toPath()), StandardCharsets.UTF_8).split("\n")) {
                if (line.trim().isEmpty()) continue;
                File f = new File(jarsDir, line.trim());
                if (!f.isFile()) complete = false;
                cached.add(f);
            }
            if (complete && !cached.isEmpty()) return cached;
        }
        List<LibraryResolver.Coord> roots = new ArrayList<>();
        for (String c : coordinates) {
            LibraryResolver.Coord coord = LibraryResolver.Coord.parse(c);
            if (coord != null) roots.add(coord);
        }
        LibraryResolver.Options options = new LibraryResolver.Options();
        options.useBuiltIn = false;
        options.minSdk = deviceApi();
        LibraryResolver.Resolution resolution = new LibraryResolver(log).resolve(roots, options);
        if (resolution.rootFailed()) {
            throw new IOException("Couldn't resolve the annotation processors: " + String.join("; ", resolution.errors));
        }
        List<File> jars = new ArrayList<>();
        StringBuilder names = new StringBuilder();
        for (LibraryResolver.Node n : resolution.nodes.values()) {
            if (n.status != LibraryResolver.Status.DOWNLOAD && n.status != LibraryResolver.Status.CACHED) continue;
            if ("aar".equals(n.ext)) continue; // an Android library can't be part of a processor
            String name = (n.group + "_" + n.artifact + "_" + n.version + (n.classifier.isEmpty() ? "" : "_" + n.classifier))
                    .replaceAll("[^A-Za-z0-9_.\\-]", "_") + ".jar";
            File jar = new File(jarsDir, name);
            if (!jar.isFile()) {
                log.log("Downloading annotation processor library " + n.coordinate() + " …");
                File tmp = new File(jarsDir, name + ".part");
                String path = MavenRepos.dir(n.group, n.artifact, n.version) + "/" + n.fileName;
                if (resolution.repos.download(n.group, path, n.repo, tmp, null) == null || !tmp.renameTo(jar)) {
                    throw new IOException("Couldn't download " + n.coordinate());
                }
            }
            jars.add(jar);
            names.append(name).append('\n');
        }
        Files.write(list.toPath(), names.toString().getBytes(StandardCharsets.UTF_8));
        return jars;
    }

    /** classes.dex (+ the JAR's resources: META-INF/services, templates, …) in a JAR a DexClassLoader can load. */
    private static File dexJar(File jar, int api, File androidJar, List<Path> classpath) throws Exception {
        File out = new File(new File(dir(), "dex-api" + api), jar.getName());
        if (out.isFile() && out.lastModified() >= jar.lastModified()) return out;
        File parent = out.getParentFile();
        if (parent != null) parent.mkdirs();
        File tmpDir = new File(parent, jar.getName() + ".d8");
        LibraryInstaller.deleteRecursively(tmpDir);
        tmpDir.mkdirs();
        List<Path> others = new ArrayList<>(classpath);
        others.remove(jar.toPath());
        boolean hasClasses = LibraryInstaller.hasClasses(jar);
        if (hasClasses) {
            D8.run(D8Command.builder(Desugaring.QUIET)
                    .setMode(CompilationMode.RELEASE)
                    .setMinApiLevel(api)
                    .addProgramFiles(jar.toPath())
                    .addLibraryFiles(androidJar.toPath())
                    .addClasspathFiles(others)
                    .setOutput(tmpDir.toPath(), OutputMode.DexIndexed)
                    .build());
        }
        File tmp = new File(parent, jar.getName() + ".part");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(tmp)); ZipFile in = new ZipFile(jar)) {
            File[] dexes = tmpDir.listFiles();
            if (dexes != null) {
                for (File dex : dexes) {
                    zip.putNextEntry(new ZipEntry(dex.getName()));
                    zip.write(Files.readAllBytes(dex.toPath()));
                    zip.closeEntry();
                }
            }
            Enumeration<? extends ZipEntry> entries = in.entries();
            Set<String> seen = new LinkedHashSet<>();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                if (e.isDirectory() || name.endsWith(".class") || name.startsWith("classes") && name.endsWith(".dex")
                        || !seen.add(name)) {
                    continue;
                }
                zip.putNextEntry(new ZipEntry(name));
                try (InputStream is = in.getInputStream(e)) {
                    zip.write(LibraryInstaller.readFully(is));
                }
                zip.closeEntry();
            }
        }
        LibraryInstaller.deleteRecursively(tmpDir);
        if (out.isFile()) out.delete();
        if (!tmp.renameTo(out)) throw new IOException("Couldn't write " + out);
        return out;
    }

    /** META-INF/services/javax.annotation.processing.Processor */
    static List<String> serviceNames(File jar) {
        List<String> out = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar)) {
            ZipEntry e = zip.getEntry("META-INF/services/javax.annotation.processing.Processor");
            if (e == null) return out;
            try (BufferedReader r = new BufferedReader(new InputStreamReader(zip.getInputStream(e), StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                    int hash = line.indexOf('#');
                    if (hash >= 0) line = line.substring(0, hash);
                    line = line.trim();
                    if (!line.isEmpty()) out.add(line);
                }
            }
        } catch (IOException ignored) {
        }
        return out;
    }

    /**
     * Parent of the processors' class loader: the platform's classes, plus the annotation processing API and the
     * Eclipse compiler from the app. Everything else (Guava, Kotlin, JavaPoet, …) comes from the processors' own JARs.
     */
    static final class ApiOnlyClassLoader extends ClassLoader {
        private final ClassLoader app;

        ApiOnlyClassLoader(ClassLoader app) {
            super(platformLoader());
            this.app = app;
        }

        private static ClassLoader platformLoader() {
            ClassLoader system = ClassLoader.getSystemClassLoader();
            return system.getParent() != null ? system.getParent() : system;
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.startsWith("javax.lang.model.") || name.startsWith("javax.annotation.processing.")
                    || name.startsWith("javax.tools.") || name.startsWith("org.eclipse.jdt.")) {
                return app.loadClass(name);
            }
            return super.loadClass(name, resolve);
        }
    }

    /** ECJ's batch compiler with processor instances instead of its own (URLClassLoader based) discovery. */
    public static final class AptMain extends org.eclipse.jdt.internal.compiler.batch.Main {
        private final Object[] processors;

        public AptMain(PrintWriter out, PrintWriter err, List<Object> processors) {
            super(out, err, false, null, null);
            this.processors = AptCompat.wrap(processors);
        }

        @Override
        protected void initializeAnnotationProcessorManager() {
            super.initializeAnnotationProcessorManager();
            if (batchCompiler != null && batchCompiler.annotationProcessorManager != null) {
                batchCompiler.annotationProcessorManager.setProcessors(processors);
            }
        }
    }

    /** -s / -A arguments for ECJ ("-proc:none" removed by the caller). */
    public static List<String> compilerArguments(Loaded loaded, File generatedSources) {
        List<String> args = new ArrayList<>();
        args.add("-s");
        args.add(generatedSources.getAbsolutePath());
        for (Map.Entry<String, String> o : loaded.options.entrySet()) {
            args.add("-A" + o.getKey() + (o.getValue() == null || o.getValue().isEmpty() ? "" : "=" + o.getValue()));
        }
        return args;
    }

    public static List<String> names(String scId) {
        return Collections.unmodifiableList(read(scId).processors);
    }
}
