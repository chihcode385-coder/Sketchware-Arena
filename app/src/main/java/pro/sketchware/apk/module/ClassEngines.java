package pro.sketchware.apk.module;

import com.googlecode.d2j.dex.Dex2jar;
import com.googlecode.d2j.dex.DexExceptionHandler;
import com.googlecode.d2j.Method;
import com.googlecode.d2j.node.DexMethodNode;
import com.googlecode.d2j.reader.BaseDexFileReader;
import com.googlecode.d2j.reader.DexFileReader;
import com.googlecode.d2j.visitors.DexFileVisitor;

import org.benf.cfr.reader.api.CfrDriver;
import org.benf.cfr.reader.api.OutputSinkFactory;
import org.benf.cfr.reader.api.SinkReturns;
import org.objectweb.asm.MethodVisitor;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * The Java decompilers that read class files — CFR, Procyon, Fernflower and Vineflower — for APK → Module. The APK's
 * DEX is first turned into class files (dex2jar, built in; or Enjarify, in the Ubuntu terminal) and the engine then
 * writes {@code src/main/java} in place of jadx (which still does the resources, manifest and Gradle files).
 * No Android classes here: it runs (and is tested) on a plain JVM too.
 */
public final class ClassEngines {

    public static final String JADX = "jadx";
    public static final String CFR = "cfr";
    public static final String PROCYON = "procyon";
    public static final String FERNFLOWER = "fernflower";
    public static final String VINEFLOWER = "vineflower";
    public static final String ANDROGUARD = "androguard";

    public static final String DEX2JAR = "dex2jar";
    public static final String ENJARIFY = "enjarify";

    public interface Listener {
        void progress(int done, int total, int errors);

        void current(String className);

        void log(String line);
    }

    /** The class files of the APK: the app's own, and the libraries (context only when they are skipped). */
    public static final class Jars {
        public File app;
        /** null when the libraries are decompiled too (they are in {@link #app} then) */
        public File libraries;
        public int appClasses;
        public int libraryClasses;
        public int failedMethods;
        /** top-level classes (a/b/C) already written by another decompiler (jadx before it ran out of memory) */
        public java.util.Set<String> skip;
    }

    public static final class Result {
        public int classes;
        public int written;
        public int errors;
        public long millis;
    }

    private ClassEngines() {
    }

    public static boolean readsClasses(String engine) {
        return CFR.equals(engine) || PROCYON.equals(engine) || FERNFLOWER.equals(engine) || VINEFLOWER.equals(engine);
    }

    // ------------------------------------------------------------------ DEX → class files

    /** dex2jar every classes*.dex of the APK into class files, then into the jar(s). */
    public static Jars dex2jar(File apk, File workDir, boolean skipLibraries, Listener listener) throws IOException {
        File classesDir = new File(workDir, "classes");
        ApkDecompiler.deleteRecursively(classesDir);
        if (!classesDir.mkdirs() && !classesDir.isDirectory()) throw new IOException("Can't create " + classesDir);
        AtomicInteger failedMethods = new AtomicInteger();
        List<String> dexNames = new ArrayList<>();
        try (ZipFile zip = new ZipFile(apk)) {
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                String n = e.nextElement().getName();
                if (n.matches("classes\\d*\\.dex")) dexNames.add(n);
            }
            Collections.sort(dexNames, (a, b) -> Integer.compare(dexIndex(a), dexIndex(b)));
            int i = 0;
            for (String n : dexNames) {
                i++;
                listener.log("dex2jar: " + n + " (" + i + "/" + dexNames.size() + ")");
                listener.current(n);
                byte[] dex;
                try (InputStream in = zip.getInputStream(zip.getEntry(n))) {
                    dex = readAll(in);
                }
                DexFileReader reader = new DexFileReader(dex);
                /* a whole DEX at once needs hundreds of MB (dex2jar keeps all of it in memory): batches of classes,
                 * each top-level class with its inner classes */
                List<int[]> batches = batches(reader.getClassNames(), BATCH_CLASSES);
                for (int[] batch : batches) {
                    Dex2jar.from(new SubsetReader(reader, batch))
                            .withExceptionHandler(new DexExceptionHandler() {
                                @Override
                                public void handleFileException(Exception e) {
                                    failedMethods.incrementAndGet();
                                }

                                @Override
                                public void handleMethodTranslateException(Method method, DexMethodNode node, MethodVisitor mv, Exception e) {
                                    failedMethods.incrementAndGet();
                                }
                            })
                            .reUseReg(false).topoLogicalSort().skipDebug(false).optimizeSynchronized()
                            .printIR(false).noCode(false).skipExceptions(false)
                            .doTranslate(classesDir.toPath());
                }
                reader = null;
                dex = null;
            }
        }
        Jars jars = toJars(classesDir, workDir, skipLibraries);
        jars.failedMethods = failedMethods.get();
        ApkDecompiler.deleteRecursively(classesDir);
        listener.log("class files: " + jars.appClasses + (jars.libraries != null ? " + " + jars.libraryClasses + " of libraries (context only)" : "")
                + (jars.failedMethods > 0 ? ", " + jars.failedMethods + " methods dex2jar couldn't translate" : ""));
        return jars;
    }

    /** A jar of class files made elsewhere (Enjarify) → app.jar (+ libraries.jar). */
    public static Jars fromJar(File classJar, File workDir, boolean skipLibraries, Listener listener) throws IOException {
        Jars jars = new Jars();
        jars.app = new File(workDir, "app.jar");
        if (skipLibraries) jars.libraries = new File(workDir, "libraries.jar");
        try (ZipFile zip = new ZipFile(classJar);
             ZipOutputStream app = new ZipOutputStream(new FileOutputStream(jars.app));
             ZipOutputStream libs = skipLibraries ? new ZipOutputStream(new FileOutputStream(jars.libraries)) : null) {
            app.setLevel(1);
            if (libs != null) libs.setLevel(1);
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                ZipEntry ze = e.nextElement();
                String n = ze.getName();
                if (ze.isDirectory() || !n.endsWith(".class")) continue;
                int slash = n.lastIndexOf('/');
                String dir = slash < 0 ? "" : n.substring(0, slash);
                boolean library = libs != null && ApkProjects.inLibraryPackage(dir);
                ZipOutputStream to = library ? libs : app;
                to.putNextEntry(new ZipEntry(n));
                try (InputStream in = zip.getInputStream(ze)) {
                    copy(in, to);
                }
                to.closeEntry();
                boolean inner = n.indexOf('$', slash + 2) > 0;
                if (!inner) {
                    if (library) jars.libraryClasses++;
                    else jars.appClasses++;
                }
            }
        }
        listener.log("class files: " + jars.appClasses + (jars.libraries != null ? " + " + jars.libraryClasses + " of libraries (context only)" : ""));
        return jars;
    }

    private static final int BATCH_CLASSES = 400;

    /** Indices of the DEX's classes in batches of about {@code size}, a top-level class and its inner classes together. */
    static List<int[]> batches(List<String> names, int size) {
        Integer[] order = new Integer[names.size()];
        for (int i = 0; i < order.length; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> names.get(a).compareTo(names.get(b)));
        List<int[]> out = new ArrayList<>();
        List<Integer> current = new ArrayList<>();
        String lastTop = null;
        for (Integer i : order) {
            String top = topLevel(names.get(i));
            if (current.size() >= size && !top.equals(lastTop)) {
                out.add(toArray(current));
                current.clear();
            }
            current.add(i);
            lastTop = top;
        }
        if (!current.isEmpty()) out.add(toArray(current));
        return out;
    }

    /** "Lcom/a/B$C;" → "com/a/B" */
    private static String topLevel(String descriptor) {
        String n = descriptor.startsWith("L") && descriptor.endsWith(";") ? descriptor.substring(1, descriptor.length() - 1) : descriptor;
        int slash = n.lastIndexOf('/');
        int dollar = n.indexOf('$', slash + 2);
        return dollar > 0 ? n.substring(0, dollar) : n;
    }

    private static int[] toArray(List<Integer> list) {
        int[] a = new int[list.size()];
        for (int i = 0; i < a.length; i++) a[i] = list.get(i);
        return a;
    }

    /** Some of a DEX's classes, for dex2jar (which reads everything its reader offers). */
    static final class SubsetReader implements BaseDexFileReader {
        private final DexFileReader reader;
        private final int[] indices;

        SubsetReader(DexFileReader reader, int[] indices) {
            this.reader = reader;
            this.indices = indices;
        }

        @Override
        public int getDexVersion() {
            return reader.getDexVersion();
        }

        @Override
        public void accept(DexFileVisitor dv) {
            accept(dv, 0);
        }

        @Override
        public List<String> getClassNames() {
            List<String> all = reader.getClassNames();
            List<String> out = new ArrayList<>(indices.length);
            for (int i : indices) out.add(all.get(i));
            return out;
        }

        @Override
        public void accept(DexFileVisitor dv, int config) {
            dv.visitDexFileVersion(reader.getDexVersion());
            for (int i : indices) reader.accept(dv, i, config);
            dv.visitEnd();
        }

        @Override
        public void accept(DexFileVisitor dv, int classIdx, int config) {
            reader.accept(dv, indices[classIdx], config);
        }
    }

    /** A folder of class files (dex2jar / Enjarify output) → app.jar (+ libraries.jar). */
    static Jars toJars(File classesDir, File workDir, boolean skipLibraries) throws IOException {
        Jars jars = new Jars();
        jars.app = new File(workDir, "app.jar");
        if (skipLibraries) jars.libraries = new File(workDir, "libraries.jar");
        try (ZipOutputStream app = new ZipOutputStream(new FileOutputStream(jars.app));
             ZipOutputStream libs = skipLibraries ? new ZipOutputStream(new FileOutputStream(jars.libraries)) : null) {
            app.setLevel(1);
            if (libs != null) libs.setLevel(1);
            addClasses(classesDir, "", app, libs, jars);
        }
        return jars;
    }

    private static void addClasses(File dir, String rel, ZipOutputStream app, ZipOutputStream libs, Jars jars) throws IOException {
        File[] children = dir.listFiles();
        if (children == null) return;
        java.util.Arrays.sort(children);
        for (File c : children) {
            String path = rel.isEmpty() ? c.getName() : rel + "/" + c.getName();
            if (c.isDirectory()) {
                addClasses(c, path, app, libs, jars);
            } else if (path.endsWith(".class")) {
                boolean library = libs != null && ApkProjects.inLibraryPackage(rel);
                ZipOutputStream to = library ? libs : app;
                to.putNextEntry(new ZipEntry(path));
                Files.copy(c.toPath(), to);
                to.closeEntry();
                boolean inner = c.getName().indexOf('$') > 0;
                if (library) jars.libraryClasses += inner ? 0 : 1;
                else jars.appClasses += inner ? 0 : 1;
            }
        }
    }

    private static int dexIndex(String name) {
        String n = name.substring("classes".length(), name.length() - ".dex".length());
        return n.isEmpty() ? 1 : Integer.parseInt(n);
    }

    // ------------------------------------------------------------------ decompile

    public static Result decompile(String engine, Jars jars, File srcDir, int threads, int chunk, Listener listener)
            throws IOException, InterruptedException {
        long start = System.currentTimeMillis();
        if (!srcDir.isDirectory() && !srcDir.mkdirs()) throw new IOException("Can't create " + srcDir);
        List<String> classes = topLevelClasses(jars.app);
        boolean filtered = jars.skip != null && !jars.skip.isEmpty();
        if (filtered) classes.removeIf(jars.skip::contains);
        Result result = new Result();
        result.classes = classes.size();
        Progress progress = new Progress(classes.size(), listener);
        listener.progress(0, classes.size(), 0);
        switch (engine) {
            case CFR -> cfr(jars, classes, srcDir, threads, chunk, progress);
            case PROCYON -> procyon(jars, classes, srcDir, threads, progress);
            case VINEFLOWER, FERNFLOWER -> fernflowers(engine, jars, classes, srcDir, threads, chunk, progress);
            default -> throw new IllegalArgumentException("engine " + engine);
        }
        listener.progress(classes.size(), classes.size(), progress.errors.get());
        result.written = progress.written.get();
        result.errors = progress.errors.get();
        result.millis = System.currentTimeMillis() - start;
        listener.log(engine + ": " + result.written + " files from " + result.classes + " classes, " + result.errors
                + " errors, " + result.millis / 1000 + " s");
        return result;
    }

    /** Top-level class names (a/b/C) in a jar. */
    static List<String> topLevelClasses(File jar) throws IOException {
        List<String> out = new ArrayList<>();
        try (ZipFile zip = new ZipFile(jar)) {
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                String n = e.nextElement().getName();
                if (!n.endsWith(".class")) continue;
                String name = n.substring(0, n.length() - 6);
                if (name.substring(name.lastIndexOf('/') + 1).indexOf('$') > 0) continue;
                out.add(name);
            }
        }
        Collections.sort(out);
        return out;
    }

    /** Progress shared by the engines' threads: files written, errors, the class being worked on. */
    static final class Progress {
        final int total;
        final Listener listener;
        final AtomicInteger done = new AtomicInteger();
        final AtomicInteger written = new AtomicInteger();
        final AtomicInteger errors = new AtomicInteger();
        final AtomicLong last = new AtomicLong();

        Progress(int total, Listener listener) {
            this.total = total;
            this.listener = listener;
        }

        void classDone(String name) {
            int n = done.incrementAndGet();
            long now = System.currentTimeMillis();
            long before = last.get();
            if ((now - before > 400 || n == total) && last.compareAndSet(before, now)) {
                listener.progress(Math.min(n, total), total, errors.get());
                if (name != null) listener.current(name.replace('/', '.'));
            }
        }

        void error() {
            errors.incrementAndGet();
        }

        void write(File srcDir, String relPath, String java) {
            try {
                File f = new File(srcDir, relPath);
                File parent = f.getParentFile();
                if (parent != null && !parent.isDirectory()) parent.mkdirs();
                Files.write(f.toPath(), java.getBytes(StandardCharsets.UTF_8));
                written.incrementAndGet();
            } catch (IOException e) {
                errors.incrementAndGet();
            }
        }
    }

    // ------------------------------------------------------------------ CFR

    /**
     * CFR has no threads of its own, and a driver keeps every class it has read: parts of {@code chunk} classes, each
     * with a fresh driver (--jarfilter), shared by the threads.
     */
    private static void cfr(Jars jars, List<String> classes, File srcDir, int threads, int chunk, Progress progress)
            throws InterruptedException, IOException {
        List<List<String>> parts = parts(classes, chunk);
        AtomicInteger next = new AtomicInteger();
        String classPath = jars.libraries == null ? null : jars.libraries.getAbsolutePath();
        runParallel(Math.min(Math.max(1, threads), parts.size()), k -> {
            for (int p = next.getAndIncrement(); p < parts.size(); p = next.getAndIncrement()) {
                Map<String, String> options = new HashMap<>();
                options.put("silent", "true");
                options.put("showversion", "false");
                options.put("comments", "true");
                if (classPath != null) options.put("extraclasspath", classPath);
                if (parts.size() > 1 || jars.skip != null && !jars.skip.isEmpty()) {
                    options.put("jarfilter", jarFilter(parts.get(p)));
                }
                OutputSinkFactory sinks = new OutputSinkFactory() {
                    @Override
                    public List<SinkClass> getSupportedSinks(SinkType type, Collection<SinkClass> available) {
                        if (type == SinkType.JAVA && available.contains(SinkClass.DECOMPILED)) {
                            return Collections.singletonList(SinkClass.DECOMPILED);
                        }
                        return Collections.singletonList(SinkClass.STRING);
                    }

                    @Override
                    public <T> Sink<T> getSink(SinkType type, SinkClass sinkClass) {
                        if (type == SinkType.JAVA && sinkClass == SinkClass.DECOMPILED) {
                            return x -> {
                                SinkReturns.Decompiled d = (SinkReturns.Decompiled) x;
                                String pkg = d.getPackageName() == null ? "" : d.getPackageName();
                                String rel = (pkg.isEmpty() ? "" : pkg.replace('.', '/') + "/") + d.getClassName() + ".java";
                                progress.write(srcDir, rel, d.getJava());
                                progress.classDone(pkg.isEmpty() ? d.getClassName() : pkg + "." + d.getClassName());
                            };
                        }
                        if (type == SinkType.EXCEPTION) return x -> progress.error();
                        return x -> {
                        };
                    }
                };
                CfrDriver driver = new CfrDriver.Builder().withOptions(options).withOutputSink(sinks).build();
                driver.analyse(Collections.singletonList(jars.app.getAbsolutePath()));
            }
        });
    }

    /** Consecutive parts of about {@code size} classes (sorted: a package's classes stay together). */
    static List<List<String>> parts(List<String> classes, int size) {
        List<List<String>> out = new ArrayList<>();
        size = Math.max(50, size);
        for (int i = 0; i < classes.size(); i += size) out.add(new ArrayList<>(classes.subList(i, Math.min(classes.size(), i + size))));
        return out;
    }

    /** CFR's --jarfilter (dotted class names) for these top-level classes (and their inner classes). */
    static String jarFilter(List<String> classes) {
        StringBuilder sb = new StringBuilder("^(?:");
        for (int i = 0; i < classes.size(); i++) {
            if (i > 0) sb.append('|');
            sb.append(Pattern.quote(classes.get(i).replace('/', '.')));
        }
        return sb.append(")(?:\\$.*)?$").toString();
    }

    // ------------------------------------------------------------------ Procyon

    private static void procyon(Jars jars, List<String> classes, File srcDir, int threads, Progress progress)
            throws InterruptedException, IOException {
        int n = Math.max(1, Math.min(threads, classes.size()));
        AtomicInteger next = new AtomicInteger();
        runParallel(n, k -> {
            List<java.util.jar.JarFile> open = new ArrayList<>();
            try {
                com.strobel.decompiler.DecompilerSettings settings = com.strobel.decompiler.DecompilerSettings.javaDefaults();
                java.util.jar.JarFile app = new java.util.jar.JarFile(jars.app);
                open.add(app);
                com.strobel.assembler.metadata.ITypeLoader loader = new com.strobel.assembler.metadata.JarTypeLoader(app);
                if (jars.libraries != null) {
                    java.util.jar.JarFile libs = new java.util.jar.JarFile(jars.libraries);
                    open.add(libs);
                    loader = new com.strobel.assembler.metadata.CompositeTypeLoader(loader,
                            new com.strobel.assembler.metadata.JarTypeLoader(libs));
                }
                settings.setTypeLoader(loader);
                com.strobel.decompiler.DecompilationOptions options = new com.strobel.decompiler.DecompilationOptions();
                options.setSettings(settings);
                options.setFullDecompilation(true);
                /* one metadata system per thread, renewed now and then (it caches every type it has seen) */
                com.strobel.assembler.metadata.MetadataSystem metadata = new com.strobel.assembler.metadata.MetadataSystem(loader);
                int sinceReset = 0;
                for (int i = next.getAndIncrement(); i < classes.size(); i = next.getAndIncrement()) {
                    String name = classes.get(i);
                    if (++sinceReset > 400) {
                        metadata = new com.strobel.assembler.metadata.MetadataSystem(loader);
                        sinceReset = 0;
                    }
                    try {
                        com.strobel.assembler.metadata.TypeReference ref = metadata.lookupType(name);
                        com.strobel.assembler.metadata.TypeDefinition type = ref == null ? null : ref.resolve();
                        if (type == null) {
                            progress.error();
                        } else {
                            StringWriter w = new StringWriter();
                            settings.getLanguage().decompileType(type, new com.strobel.decompiler.PlainTextOutput(w), options);
                            progress.write(srcDir, name + ".java", w.toString());
                        }
                    } catch (Exception | StackOverflowError | NoClassDefFoundError e) {
                        progress.error();
                        progress.write(srcDir, name + ".java", "/* Procyon failed: " + e + " */\n");
                    }
                    progress.classDone(name);
                }
            } finally {
                for (java.util.jar.JarFile f : open) {
                    try {
                        f.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        });
    }

    // ------------------------------------------------------------------ Vineflower / Fernflower

    /**
     * Fernflower and Vineflower keep every source class in memory: parts of {@code chunk} classes, each in its own
     * small jar (the source) with the whole jar as a library (read only when needed), shared by the threads.
     */
    private static void fernflowers(String engine, Jars jars, List<String> classes, File srcDir, int threads, int chunk,
                                    Progress progress) throws IOException, InterruptedException {
        List<List<String>> parts = parts(classes, chunk);
        File partsDir = new File(jars.app.getParentFile(), "parts");
        ApkDecompiler.deleteRecursively(partsDir);
        if (!partsDir.mkdirs() && !partsDir.isDirectory()) throw new IOException("Can't create " + partsDir);
        List<File> libraries = new ArrayList<>();
        libraries.add(jars.app);
        if (jars.libraries != null) libraries.add(jars.libraries);
        AtomicInteger next = new AtomicInteger();
        boolean vineflower = VINEFLOWER.equals(engine);
        try {
            /* Vineflower runs its own threads inside a part (no copies of the shared context per thread); Fernflower
             * has one: parts side by side */
            int parallel = vineflower ? 1 : Math.min(Math.max(1, threads), parts.size());
            runParallel(parallel, k -> {
                for (int p = next.getAndIncrement(); p < parts.size(); p = next.getAndIncrement()) {
                    File part = new File(partsDir, "part" + p + ".jar");
                    File rest = vineflower ? null : new File(partsDir, "rest" + p + ".jar");
                    writePart(jars.app, parts.get(p), part, false);
                    try {
                        if (vineflower) {
                            VineflowerEngine.run(part, libraries, srcDir, threads, progress);
                        } else {
                            /* Fernflower lets a library class replace a source class of the same name: the
                             * library is the rest of the app */
                            writePart(jars.app, parts.get(p), rest, true);
                            List<File> context = new ArrayList<>();
                            context.add(rest);
                            if (jars.libraries != null) context.add(jars.libraries);
                            FernflowerEngine.run(part, context, srcDir, progress);
                        }
                    } finally {
                        Files.deleteIfExists(part.toPath());
                        if (rest != null) Files.deleteIfExists(rest.toPath());
                    }
                }
            });
        } finally {
            ApkDecompiler.deleteRecursively(partsDir);
        }
    }

    /** The jar of some top-level classes and their inner classes ({@code others}: of all the other classes). */
    static void writePart(File appJar, List<String> topLevel, File out, boolean others) throws IOException {
        java.util.Set<String> wanted = new java.util.HashSet<>(topLevel);
        try (ZipFile zip = new ZipFile(appJar); ZipOutputStream zout = new ZipOutputStream(new FileOutputStream(out))) {
            zout.setLevel(0);
            for (Enumeration<? extends ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                ZipEntry ze = e.nextElement();
                String n = ze.getName();
                if (!n.endsWith(".class")) continue;
                String name = n.substring(0, n.length() - 6);
                int slash = name.lastIndexOf('/');
                int dollar = name.indexOf('$', slash + 2);
                if (wanted.contains(dollar > 0 ? name.substring(0, dollar) : name) == others) continue;
                zout.putNextEntry(new ZipEntry(n));
                try (InputStream in = zip.getInputStream(ze)) {
                    copy(in, zout);
                }
                zout.closeEntry();
            }
        }
    }

    /** Vineflower (Fernflower fork, multi-threaded): org.jetbrains.java.decompiler. */
    static final class VineflowerEngine {
        static void run(File source, List<File> libraries, File srcDir, int threads, Progress progress) {
            Map<String, Object> options = new HashMap<>();
            options.put("thread-count", String.valueOf(Math.max(1, threads)));
            options.put("ind", "    ");
            options.put("log", "WARN");
            org.jetbrains.java.decompiler.main.extern.IResultSaver saver = new org.jetbrains.java.decompiler.main.extern.IResultSaver() {
                @Override
                public void saveFolder(String path) {
                }

                @Override
                public void copyFile(String source, String path, String entryName) {
                }

                @Override
                public void saveClassFile(String path, String qualifiedName, String entryName, String content, int[] mapping) {
                    if (content != null) progress.write(srcDir, entryName, content);
                    progress.classDone(qualifiedName);
                }

                @Override
                public void createArchive(String path, String archiveName, java.util.jar.Manifest manifest) {
                }

                @Override
                public void saveDirEntry(String path, String archiveName, String entryName) {
                }

                @Override
                public void copyEntry(String source, String path, String archiveName, String entry) {
                }

                @Override
                public void saveClassEntry(String path, String archiveName, String qualifiedName, String entryName, String content) {
                    if (content != null && !content.isEmpty()) progress.write(srcDir, entryName, content);
                    else progress.error();
                    progress.classDone(qualifiedName);
                }

                @Override
                public void closeArchive(String path, String archiveName) {
                }
            };
            org.jetbrains.java.decompiler.main.extern.IFernflowerLogger logger = new org.jetbrains.java.decompiler.main.extern.IFernflowerLogger() {
                @Override
                public void writeMessage(String message, Severity severity) {
                    if (severity == Severity.ERROR) progress.error();
                }

                @Override
                public void writeMessage(String message, Severity severity, Throwable t) {
                    if (severity == Severity.ERROR) progress.error();
                }
            };
            org.jetbrains.java.decompiler.main.Fernflower ff = new org.jetbrains.java.decompiler.main.Fernflower(saver, options, logger);
            try {
                ff.addSource(source);
                for (File library : libraries) ff.addLibrary(library);
                ff.decompileContext();
            } finally {
                ff.clearContext();
            }
        }
    }

    /** JetBrains' Fernflower (IntelliJ 2025.2), relocated to org.jetbrains.fernflower (Vineflower has its package). */
    static final class FernflowerEngine {
        static void run(File source, List<File> libraries, File srcDir, Progress progress) throws IOException {
            Map<String, Object> options = new HashMap<>();
            options.put("ind", "    ");
            options.put("log", "WARN");
            Map<String, ZipFile> zips = new ConcurrentHashMap<>();
            org.jetbrains.fernflower.main.extern.IBytecodeProvider bytecode = (externalPath, internalPath) -> {
                if (internalPath == null) return Files.readAllBytes(new File(externalPath).toPath());
                ZipFile zip = zips.get(externalPath);
                if (zip == null) {
                    zip = new ZipFile(externalPath);
                    zips.put(externalPath, zip);
                }
                ZipEntry entry = zip.getEntry(internalPath);
                if (entry == null) throw new IOException("No " + internalPath + " in " + externalPath);
                try (InputStream in = zip.getInputStream(entry)) {
                    return readAll(in);
                }
            };
            org.jetbrains.fernflower.main.extern.IResultSaver saver = new org.jetbrains.fernflower.main.extern.IResultSaver() {
                @Override
                public void saveFolder(String path) {
                }

                @Override
                public void copyFile(String source, String path, String entryName) {
                }

                @Override
                public void saveClassFile(String path, String qualifiedName, String entryName, String content, int[] mapping) {
                    if (content != null) progress.write(srcDir, entryName, content);
                    progress.classDone(qualifiedName);
                }

                @Override
                public void createArchive(String path, String archiveName, java.util.jar.Manifest manifest) {
                }

                @Override
                public void saveDirEntry(String path, String archiveName, String entryName) {
                }

                @Override
                public void copyEntry(String source, String path, String archiveName, String entry) {
                }

                @Override
                public void saveClassEntry(String path, String archiveName, String qualifiedName, String entryName, String content) {
                    if (content != null && !content.isEmpty()) progress.write(srcDir, entryName, content);
                    else progress.error();
                    progress.classDone(qualifiedName);
                }

                @Override
                public void closeArchive(String path, String archiveName) {
                }
            };
            org.jetbrains.fernflower.main.extern.IFernflowerLogger logger = new org.jetbrains.fernflower.main.extern.IFernflowerLogger() {
                @Override
                public void writeMessage(String message, Severity severity) {
                    if (severity == Severity.ERROR) progress.error();
                }

                @Override
                public void writeMessage(String message, Severity severity, Throwable t) {
                    if (severity == Severity.ERROR) progress.error();
                }
            };
            org.jetbrains.fernflower.main.Fernflower ff = new org.jetbrains.fernflower.main.Fernflower(bytecode, saver, options, logger);
            try {
                ff.addSource(source);
                for (File library : libraries) ff.addLibrary(library);
                ff.decompileContext();
            } finally {
                ff.clearContext();
                for (ZipFile z : zips.values()) {
                    try {
                        z.close();
                    } catch (IOException ignored) {
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    interface Job {
        void run(int index) throws Exception;
    }

    private static void runParallel(int n, Job job) throws InterruptedException, IOException {
        if (n <= 1) {
            try {
                job.run(0);
            } catch (IOException | RuntimeException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException(e);
            }
            return;
        }
        ExecutorService pool = Executors.newFixedThreadPool(n, r -> new Thread(null, r, "class-decompiler", 32L << 20));
        try {
            List<Future<?>> jobs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int k = i;
                jobs.add(pool.submit(() -> {
                    job.run(k);
                    return null;
                }));
            }
            for (Future<?> f : jobs) {
                try {
                    f.get();
                } catch (java.util.concurrent.ExecutionException e) {
                    Throwable c = e.getCause();
                    if (c instanceof Error err) throw err;
                    if (c instanceof IOException io) throw io;
                    throw new IOException(c);
                }
            }
        } finally {
            pool.shutdownNow();
        }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(8192, in.available()));
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        return out.toByteArray();
    }

    static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[65536];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
    }
}
