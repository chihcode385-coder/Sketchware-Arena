package pro.sketchware.apk.module;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import jadx.api.ICodeInfo;
import jadx.api.JadxArgs;
import jadx.api.JadxDecompiler;
import jadx.api.JavaClass;
import jadx.api.ResourceFile;
import jadx.api.impl.NoOpCodeCache;
import jadx.api.plugins.JadxPlugin;
import jadx.api.plugins.loader.JadxPluginLoader;
import jadx.api.security.JadxSecurityFlag;
import jadx.api.security.impl.JadxSecurity;
import jadx.api.usage.impl.EmptyUsageInfoCache;
import jadx.core.dex.attributes.AFlag;
import jadx.core.dex.nodes.ClassNode;
import jadx.core.dex.nodes.ProcessState;
import jadx.core.dex.visitors.SaveCode;
import jadx.core.export.ExportGradleType;
import jadx.core.plugins.files.IJadxFilesGetter;
import jadx.core.xmlgen.ResContainer;
import jadx.plugins.input.dex.DexInputPlugin;
import jadx.plugins.kotlin.metadata.KotlinMetadataPlugin;

/**
 * APK → Android Studio project with jadx: Java sources from the DEX files, decoded resources (binary XML,
 * resources.arsc → res/values), the manifest and Gradle scripts. Pure Java (the 9-patch decoding needs Android's
 * Bitmap, so it comes in through {@link NinePatchConverter}).
 * <p>
 * jadx's own 9-patch decoder uses java.awt (missing on Android) and only catches Exceptions, so a
 * {@link NoClassDefFoundError} would escape: every {@code .9.png} goes through our converter instead (custom
 * resource container factories are asked first).
 */
public final class ApkDecompiler {

    /** Progress of a decompilation (called from the decompiler's threads). */
    public interface Listener {
        /** "resources", "sources" */
        void stage(String stage);

        /** classes written so far of all top-level classes, and the methods that failed / warned in them */
        void progress(int done, int total, int errors, int warnings);

        /** part {@code index} (1-based) of {@code count} starts, with {@code classes} top-level classes */
        void chunk(int index, int count, int classes);

        /** the class being decompiled right now (throttled) */
        void current(String className);

        /** heap after a wave of classes */
        void memory(long used, long max);

        /** a line for the log */
        void log(String line);
    }

    /** Compiled 9-patch PNG (npTc chunk, no border) → source 9-patch (1px black border); null if it can't. */
    public interface NinePatchConverter {
        byte[] toSource(byte[] compiledPng, NinePatch chunk) throws Exception;
    }

    public static final class Result {
        /** root of the Gradle project jadx wrote (settings.gradle, app/) */
        public File projectDir;
        /** its app module (build.gradle, src/main/…) */
        public File appDir;
        /** top-level classes */
        public int classes;
        /** with inner classes */
        public int allClasses;
        /** methods jadx couldn't decompile ("Code decompiled incorrectly") */
        public int errors;
        /** "JADX WARN" comments */
        public int warnings;
        /** classes that failed completely (no file) */
        public int failedClasses;
        public int chunks;
        public int ninePatches;
        public int ninePatchFailures;
        public long millis;
    }

    /** Classes decompiled between two clean-ups of the dependencies they pulled in. */
    private static final int WAVE = 100;
    /** Smallest part retried after running out of memory. */
    private static final int MIN_CHUNK = 40;

    /** Heap the decompiler may use (bytes; the settings sheet can set it below the process limit), 0 = all */
    static volatile long memoryLimit;

    private ApkDecompiler() {
    }

    /** The heap the parts are sized for: the process limit, or less if the settings say so. */
    static long maxMemory() {
        long max = Runtime.getRuntime().maxMemory();
        long limit = memoryLimit;
        return limit > 0 && limit < max ? limit : max;
    }

    /**
     * Decompiles {@code apk} into {@code outDir} (made empty first) as a Gradle project.
     * <p>
     * jadx keeps every class it touches in memory, so one pass over a big APK needs far more than a phone's heap
     * (~650 MB for 5000 classes). Instead:
     * <ol>
     * <li>one pass writes the resources, the manifest and the Gradle files (no code) and lists the classes;</li>
     * <li>the classes are split into parts of {@code chunkClasses}, each decompiled by a fresh {@link JadxDecompiler};</li>
     * <li>inside a part, classes are decompiled in waves (jadx's own dependency batches); after each wave the
     * classes of other parts that were loaded only as dependencies are unloaded again.</li>
     * </ol>
     * The output matches a single pass (dependencies are still fully processed), only the memory stays bounded. If a
     * part still runs out of memory it is split in two and retried with one thread.
     *
     * @param workDir      jadx's config / cache / temp folders
     * @param threads      decompiler threads (memory grows with them)
     * @param chunkClasses top-level classes per part
     */
    public static Result decompile(File apk, File outDir, File workDir, int threads, int chunkClasses,
                                   NinePatchConverter ninePatch, Listener listener) throws IOException {
        return decompile(apk, outDir, workDir, threads, chunkClasses, ninePatch, true, listener);
    }

    /**
     * @param sources false: only step 1 (resources, manifest, Gradle files) — the code comes from another
     *                decompiler ({@link ClassEngines})
     */
    public static Result decompile(File apk, File outDir, File workDir, int threads, int chunkClasses,
                                   NinePatchConverter ninePatch, boolean sources, Listener listener) throws IOException {
        long start = System.currentTimeMillis();
        deleteRecursively(outDir);
        if (!outDir.mkdirs() && !outDir.isDirectory()) throw new IOException("Can't create " + outDir);
        Path config = dir(new File(workDir, "config"));
        Path cache = dir(new File(workDir, "cache"));
        Path temp = dir(new File(workDir, "temp"));
        IJadxFilesGetter files = new IJadxFilesGetter() {
            @Override
            public Path getConfigDir() {
                return config;
            }

            @Override
            public Path getCacheDir() {
                return cache;
            }

            @Override
            public Path getTempDir() {
                return temp;
            }
        };
        Result result = new Result();
        threads = Math.max(1, threads);

        /* 1. resources, manifest, Gradle files */
        listener.stage("resources");
        /* from a copy without the classes*.dex: jadx's load() reads every class of the input, which the resources don't
         * need (same output) — on a big APK that alone filled a 512 MB heap. One thread: two decoders side by side
         * doubled the garbage (the GC fell so far behind that Android's finalizer watchdog gave up) */
        File resourcesApk = new File(workDir, "resources.apk");
        withoutDex(apk, resourcesApk);
        JadxArgs args = baseArgs(resourcesApk, 1, files, true, false);
        args.setOutDir(outDir);
        args.setExportAsGradleProject(true);
        args.setExportGradleType(ExportGradleType.ANDROID_APP);
        args.setSkipSources(true);
        AtomicInteger ninePatches = new AtomicInteger();
        AtomicInteger ninePatchFailures = new AtomicInteger();
        try (JadxDecompiler jadx = new JadxDecompiler(args)) {
            jadx.getResourcesLoader().addResContainerFactory((ResourceFile file, InputStream in) -> {
                String name = file.getDeobfName();
                if (!name.endsWith(".9.png")) return null;
                ninePatches.incrementAndGet();
                byte[] png = readAll(in);
                try {
                    NinePatch chunk = NinePatch.find(png);
                    if (chunk != null && ninePatch != null) {
                        byte[] source = ninePatch.toSource(png, chunk);
                        if (source != null) return ResContainer.decodedData(name, source);
                    }
                } catch (Exception | LinkageError ignored) {
                    /* below */
                }
                ninePatchFailures.incrementAndGet();
                /* a compiled 9-patch has no border, aapt2 would reject it as .9.png: keep it as a plain image */
                return ResContainer.decodedData(name.substring(0, name.length() - ".9.png".length()) + ".png", png);
            });
            jadx.load();
            listener.log("resources: " + jadx.getResources().size());
            memory(listener);
            jadx.save(500, (done, total) -> {
            });
        } finally {
            Files.deleteIfExists(resourcesApk.toPath());
        }
        result.projectDir = outDir;
        result.appDir = new File(outDir, "app");
        if (!new File(result.appDir, "src/main").isDirectory()) result.appDir = outDir;
        result.ninePatches = ninePatches.get();
        result.ninePatchFailures = ninePatchFailures.get();
        if (result.ninePatches > 0) {
            listener.log("9-patch: " + (result.ninePatches - result.ninePatchFailures) + " / " + result.ninePatches);
        }
        listener.log("resources: " + (System.currentTimeMillis() - start) / 1000 + " s");
        if (!sources) {
            result.millis = System.currentTimeMillis() - start;
            return result;
        }

        /* 2. the code, part by part (package order keeps related classes together); the first part's load() lists
         * the classes */
        int size = Math.max(MIN_CHUNK, chunkClasses);
        ArrayDeque<List<String>> parts = new ArrayDeque<>();
        parts.add(new ArrayList<>());
        List<List<String>> later = new ArrayList<>();
        boolean listed = false;
        File srcDir = new File(outDir, "app/src/main/java");
        Counters counters = new Counters();
        listener.stage("sources");
        int index = 0;
        int count = 1;
        int partThreads = threads;
        boolean usage = true;
        while (!parts.isEmpty()) {
            List<String> part = parts.poll();
            index++;
            if (listed) listener.chunk(index, count, part.size());
            long partStart = System.currentTimeMillis();
            try {
                float peak = decompilePart(apk, files, partThreads, part, listed ? null : later, size, result, srcDir,
                        counters, usage, listener);
                if (!listed && !part.isEmpty()) {
                    listed = true;
                    parts.addAll(later);
                    later.clear();
                    count = index + parts.size();
                }
                listener.log("part " + index + "/" + count + ": " + part.size() + " classes, "
                        + (System.currentTimeMillis() - partStart) / 1000 + " s, heap " + Math.round(peak * 100) + "%");
                if (peak > 0.6f && !parts.isEmpty()) {
                    /* close to the limit: smaller parts (and one thread) for the rest */
                    if (peak > 0.75f && partThreads > 1) partThreads = 1;
                    int smaller = Math.max(MIN_CHUNK, size * 2 / 3);
                    if (smaller < size) {
                        size = smaller;
                        List<String> rest = new ArrayList<>();
                        for (List<String> p : parts) rest.addAll(p);
                        parts.clear();
                        for (int k = 0; k < rest.size(); k += size) {
                            parts.add(new ArrayList<>(rest.subList(k, Math.min(rest.size(), k + size))));
                        }
                        count = index + parts.size();
                        listener.log("memory is tight: " + size + " classes per part, " + partThreads
                                + (partThreads == 1 ? " thread" : " threads"));
                    }
                }
            } catch (LoadOutOfMemory loadOom) {
                System.gc();
                if (usage) {
                    /* reading the APK alone filled the heap: the same part again, without the usage data */
                    usage = false;
                    parts.addFirst(part);
                    index--;
                    listener.log("memory: the APK is too big for jadx's usage data, decompiling without it"
                            + " (anonymous classes / accessors may stay as separate classes)");
                } else {
                    /* even that doesn't fit: the APK is too big for jadx on this heap (the caller takes another
                     * decompiler for the rest) */
                    throw tooBig(result, counters, (OutOfMemoryError) loadOom.getCause());
                }
            } catch (OutOfMemoryError oom) {
                System.gc();
                int left = 0;
                for (String c : part) if (!counters.saved.contains(c)) left++;
                if (left <= MIN_CHUNK || part.size() <= MIN_CHUNK) throw tooBig(result, counters, oom);
                /* retry what's left of the part in two halves, with one thread */
                List<String> rest = new ArrayList<>();
                for (String c : part) if (!counters.saved.contains(c)) rest.add(c);
                int half = rest.size() / 2;
                parts.addFirst(new ArrayList<>(rest.subList(half, rest.size())));
                parts.addFirst(new ArrayList<>(rest.subList(0, half)));
                listener.log("part " + index + ": out of memory, retrying " + rest.size()
                        + " classes in two parts with 1 thread");
                count++;
                index--;
                partThreads = 1;
            } finally {
                if (!listed && !part.isEmpty()) {
                    /* the first load listed the classes: the other parts */
                    listed = true;
                    parts.addAll(later);
                    later.clear();
                    count = index + parts.size();
                }
            }
        }
        result.chunks = count;
        result.errors = counters.errors.get();
        result.warnings = counters.warnings.get();
        result.failedClasses = counters.failed.get();

        result.millis = System.currentTimeMillis() - start;
        return result;
    }

    /**
     * jadx ran out of memory for good (loading the APK, or on the smallest part). The resources are written
     * ({@link #result}), {@link #saved} the top-level classes (a/b/C) jadx wrote: another decompiler does the rest.
     */
    public static final class TooBigForJadx extends IOException {
        public final Result result;
        public final Set<String> saved;

        TooBigForJadx(Result result, Set<String> saved, OutOfMemoryError cause) {
            super("jadx: out of memory", cause);
            this.result = result;
            this.saved = saved;
        }
    }

    private static TooBigForJadx tooBig(Result result, Counters counters, OutOfMemoryError oom) {
        System.gc();
        result.errors = counters.errors.get();
        result.warnings = counters.warnings.get();
        Set<String> saved = new HashSet<>();
        for (String raw : counters.saved) saved.add(raw.replace('.', '/'));
        return new TooBigForJadx(result, saved, oom);
    }

    /** The APK without its classes*.dex (for the resources step). */
    static void withoutDex(File apk, File out) throws IOException {
        File parent = out.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        try (java.util.zip.ZipFile zip = new java.util.zip.ZipFile(apk);
             java.util.zip.ZipOutputStream zout = new java.util.zip.ZipOutputStream(new java.io.FileOutputStream(out))) {
            zout.setLevel(1);
            byte[] buf = new byte[1 << 16];
            java.util.Set<String> seen = new HashSet<>();
            for (java.util.Enumeration<? extends java.util.zip.ZipEntry> e = zip.entries(); e.hasMoreElements(); ) {
                java.util.zip.ZipEntry ze = e.nextElement();
                String n = ze.getName();
                if (ze.isDirectory() || !seen.add(n) || n.matches("classes\\d*\\.dex")) continue;
                zout.putNextEntry(new java.util.zip.ZipEntry(n));
                try (InputStream in = zip.getInputStream(ze)) {
                    for (int r; (r = in.read(buf)) != -1; ) zout.write(buf, 0, r);
                }
                zout.closeEntry();
            }
        }
    }

    /** Shared between the parts and the decompiler threads. */
    private static final class Counters {
        volatile int total;
        final Set<String> saved = Collections.newSetFromMap(new ConcurrentHashMap<>());
        final AtomicInteger errors = new AtomicInteger();
        final AtomicInteger warnings = new AtomicInteger();
        final AtomicInteger failed = new AtomicInteger();
        final AtomicLong lastReport = new AtomicLong();

    }

    /** @return the most heap still in use after a wave (fraction of the maximum) */
    /**
     * @param part  the top-level classes to write; empty with {@code rest}: the first part — this load lists the
     *              classes, the first {@code size} go to {@code part}, the others in parts to {@code rest}
     */
    private static float decompilePart(File apk, IJadxFilesGetter files, int threads, List<String> part,
                                       List<List<String>> rest, int size, Result result,
                                       File srcDir, Counters counters, boolean usage, Listener listener) throws IOException {
        JadxArgs args = baseArgs(apk, threads, files, false, usage);
        args.setOutDir(srcDir.getParentFile());
        args.setSkipResources(true);
        Set<String> inPart = new HashSet<>(part);  // (the first part: filled once listed)
        ExecutorService pool = Executors.newFixedThreadPool(threads, r -> {
            /* jadx recurses deeply on big methods: threads with a big stack */
            Thread t = new Thread(null, r, "jadx", 32L << 20);
            t.setDaemon(true);
            return t;
        });
        AtomicBoolean abort = new AtomicBoolean();
        Runtime runtime = Runtime.getRuntime();
        float peak = 0;
        try (JadxDecompiler jadx = new JadxDecompiler(args)) {
            try {
                jadx.load();
            } catch (OutOfMemoryError oom) {
                if (!usage) throw oom;
                throw new LoadOutOfMemory(oom);
            }
            List<JavaClass> all = jadx.getClasses();
            if (rest != null && part.isEmpty()) {
                List<String[]> order = new ArrayList<>();
                for (JavaClass c : all) {
                    if (c.getClassNode().contains(AFlag.DONT_GENERATE)) continue;
                    order.add(new String[]{c.getPackage(), c.getRawName()});
                }
                Collections.sort(order, (x, y) -> {
                    int k = x[0].compareTo(y[0]);
                    return k != 0 ? k : x[1].compareTo(y[1]);
                });
                result.classes = order.size();
                result.allClasses = jadx.getClassesWithInners().size();
                counters.total = order.size();
                listener.log("classes: " + order.size() + " (" + result.allClasses + " with inner classes)");
                for (int i = 0; i < order.size(); i += size) {
                    List<String> p = new ArrayList<>();
                    for (int k = i; k < Math.min(order.size(), i + size); k++) p.add(order.get(k)[1]);
                    if (i == 0) part.addAll(p);
                    else rest.add(p);
                }
                inPart.addAll(part);
                listener.chunk(1, 1 + rest.size(), part.size());
                listener.progress(0, order.size(), 0, 0);
            }
            List<JavaClass> todo = new ArrayList<>();
            for (JavaClass c : all) {
                if (inPart.contains(c.getRawName()) && !counters.saved.contains(c.getRawName())
                        && !c.getClassNode().contains(AFlag.DONT_GENERATE)) todo.add(c);
            }
            List<List<JavaClass>> batches = jadx.getDecompileScheduler().buildBatches(todo);
            Set<ClassNode> done = Collections.newSetFromMap(new ConcurrentHashMap<>());
            int i = 0;
            while (i < batches.size()) {
                List<Future<?>> wave = new ArrayList<>();
                int n = 0;
                while (i < batches.size() && n < WAVE) {
                    List<JavaClass> batch = batches.get(i++);
                    n += batch.size();
                    wave.add(pool.submit(() -> {
                        for (JavaClass c : batch) {
                            if (abort.get()) return;
                            String raw = c.getRawName();
                            ClassNode cls = c.getClassNode();
                            /* a batch also lists dependencies, which belong to other parts */
                            if (!inPart.contains(raw) || counters.saved.contains(raw) || !done.add(cls)) continue;
                            saveClass(cls, raw, srcDir, counters, listener, abort);
                        }
                    }));
                }
                for (Future<?> f : wave) {
                    try {
                        f.get();
                    } catch (ExecutionException e) {
                        abort.set(true);
                        Throwable cause = e.getCause();
                        if (cause instanceof OutOfMemoryError oom) throw oom;
                        throw new IOException(cause);
                    } catch (InterruptedException e) {
                        abort.set(true);
                        throw new IOException(e);
                    }
                }
                if (abort.get()) throw new OutOfMemoryError("jadx");
                /* the dependencies from other parts: unloaded (their own part decompiles them again) */
                for (JavaClass c : all) {
                    ClassNode cls = c.getClassNode();
                    if (cls.getState() != ProcessState.NOT_LOADED && !inPart.contains(c.getRawName())) cls.unload();
                }
                /* what stays alive between waves (a GC only when it looks high: it costs time) */
                float used = (runtime.totalMemory() - runtime.freeMemory()) / (float) maxMemory();
                if (used > 0.6f) {
                    System.gc();
                    used = (runtime.totalMemory() - runtime.freeMemory()) / (float) maxMemory();
                }
                peak = Math.max(peak, used);
                memory(listener);
            }
        } finally {
            abort.set(true);
            pool.shutdown();
            try {
                pool.awaitTermination(30, TimeUnit.SECONDS);
            } catch (InterruptedException ignored) {
            }
        }
        return peak;
    }

    private static void saveClass(ClassNode cls, String raw, File srcDir, Counters counters, Listener listener,
                                  AtomicBoolean abort) {
        long now = System.currentTimeMillis();
        long last = counters.lastReport.get();
        boolean report = now - last >= 200 && counters.lastReport.compareAndSet(last, now);
        if (report) listener.current(raw);
        try {
            ICodeInfo code = cls.getCode();
            if (!cls.contains(AFlag.DONT_GENERATE)) {
                SaveCode.save(srcDir, cls, code);
                String text = code.getCodeStr();
                int errors = occurrences(text, "Code decompiled incorrectly");
                int warnings = occurrences(text, "JADX WARN");
                if (errors > 0) {
                    counters.errors.addAndGet(errors);
                    listener.log("⚠ " + raw + ": " + errors + (errors == 1 ? " method" : " methods") + " not decompiled");
                }
                if (warnings > 0) counters.warnings.addAndGet(warnings);
            }
            counters.saved.add(raw);
        } catch (OutOfMemoryError oom) {
            abort.set(true);
            throw oom;
        } catch (Throwable t) {
            /* StackOverflowError on a huge method, a jadx bug…: skip the class, keep going */
            counters.saved.add(raw);
            counters.failed.incrementAndGet();
            listener.log("✗ " + raw + ": " + t);
        }
        int saved = counters.saved.size();
        if (report || saved == counters.total) {
            listener.progress(saved, counters.total, counters.errors.get(), counters.warnings.get());
        }
    }

    private static int occurrences(String text, String what) {
        int n = 0;
        int i = text.indexOf(what);
        while (i >= 0) {
            n++;
            i = text.indexOf(what, i + what.length());
        }
        return n;
    }

    private static void memory(Listener listener) {
        Runtime r = Runtime.getRuntime();
        listener.memory(r.totalMemory() - r.freeMemory(), maxMemory());
    }

    /**
     * jadx's code passes run in {@code load()} over every class of the APK. The resources step writes no code, so it
     * needs none of them, and on a big APK the usage data alone (every caller of every method and field) filled a
     * 512 MB heap before a single resource was written.
     */
    private static final String[] CODE_PASSES = {"UsageInfoVisitor", "CollectConstValues", "ProcessAnonymous",
            "ProcessMethodsForInline", "OverrideMethodVisitor", "SignatureProcessor"};
    /** the usage data (better code: inlined anonymous classes / accessors) is left out after it ran out of memory */
    private static final String USAGE_PASS = "UsageInfoVisitor";

    /** {@code load()} of a part ran out of memory: retried without the usage data. */
    private static final class LoadOutOfMemory extends RuntimeException {
        LoadOutOfMemory(OutOfMemoryError cause) {
            super(cause);
        }
    }

    /**
     * @param light true: the resources step (no code passes, no Kotlin metadata)
     * @param usage false: without the usage data (memory)
     */
    /** Inspector: load installed base/split APKs, request only one class (not a project export).
     * JADX still has to index DEX types and may load dependencies; the filter is not a memory sandbox. */
    public static String inspectClass(List<File> apks, String className, File work) throws IOException {
        Path config = dir(new File(work, "config"));
        Path cache = dir(new File(work, "cache"));
        Path temp = dir(new File(work, "temp"));
        IJadxFilesGetter files = new IJadxFilesGetter() {
            public Path getConfigDir() { return config; }
            public Path getCacheDir() { return cache; }
            public Path getTempDir() { return temp; }
        };
        JadxArgs args = baseArgs(apks.get(0), 1, files, false, false);
        args.setInputFiles(apks);
        args.setSkipResources(true);
        // Keep numeric resource ids too: named resource fields are not present in every APK.
        args.setReplaceConsts(false);
        args.setClassFilter(n -> n.equals(className) || n.startsWith(className + "$"));
        try (JadxDecompiler jadx = new JadxDecompiler(args)) {
            jadx.load();
            JavaClass cls = jadx.searchJavaClassByOrigFullName(className);
            if (cls == null) throw new IOException("Activity class not found in installed DEX: " + className);
            String code = cls.getCode();
            if (code == null || code.trim().isEmpty()) throw new IOException("JADX returned no code");
            return code;
        }
    }

    /** Inspector bundle: already sliced input, Activity plus up to eight referenced Binding classes. */
    public static String inspectSources(File slice, List<String> classes, File work, boolean kotlin) throws IOException {
        Path config = dir(new File(work, "config"));
        Path cache = dir(new File(work, "cache"));
        Path temp = dir(new File(work, "temp"));
        IJadxFilesGetter files = new IJadxFilesGetter() {
            public Path getConfigDir() { return config; }
            public Path getCacheDir() { return cache; }
            public Path getTempDir() { return temp; }
        };
        if (classes.isEmpty() || classes.size() > 9) throw new IOException("Invalid source count");
        JadxArgs args = baseArgs(slice, 1, files, false, false);
        args.setSkipResources(true);
        args.setReplaceConsts(false);
        args.setClassFilter(n -> classes.stream().anyMatch(c -> n.equals(c) || n.startsWith(c + "$")));
        StringBuilder out = new StringBuilder();
        try (JadxDecompiler jadx = new JadxDecompiler(args)) {
            jadx.load();
            for (String name : classes) {
                JavaClass cls = jadx.searchJavaClassByOrigFullName(name);
                if (cls == null) throw new IOException("Class unavailable: " + name);
                String code = cls.getCode();
                if (code == null || code.trim().isEmpty()) throw new IOException("No code: " + name);
                if (kotlin) {
                    if (code.length() > 200000) throw new IOException("Class too large for Kotlin conversion; use Java");
                    try {
                        pro.sketchware.apk.module.kotlin.JavaToKotlin.Project project = new pro.sketchware.apk.module.kotlin.JavaToKotlin.Project();
                        project.scan(code);
                        code = pro.sketchware.apk.module.kotlin.JavaToKotlin.convert(code, project);
                    } catch (pro.sketchware.apk.module.kotlin.JavaToKotlin.ConversionException e) {
                        throw new IOException("Kotlin conversion failed for " + name + "; select Java. " + e.getMessage(), e);
                    }
                }
                out.append("\n// ── Inspector source: ").append(name).append(kotlin ? ".kt" : ".java").append(" ──\n").append(code).append('\n');
                if (out.length() > 800000) throw new IOException("Combined source exceeds inspection safety limit");
            }
        }
        return out.toString();
    }

    private static JadxArgs baseArgs(File apk, int threads, IJadxFilesGetter files, boolean light, boolean usage) {
        JadxArgs args = new JadxArgs();
        if (light) Collections.addAll(args.getDisabledPasses(), CODE_PASSES);
        else if (!usage) args.getDisabledPasses().add(USAGE_PASS);
        args.setInputFile(apk);
        args.setThreadsCount(threads);
        args.setShowInconsistentCode(true);
        args.setDeobfuscationOn(false);
        args.setRespectBytecodeAccModifiers(true);
        args.setFilesGetter(files);
        /* jadx caches every decompiled class and every usage by default: nothing is shown here, so no caches */
        args.setCodeCache(new NoOpCodeCache());
        args.setUsageInfoCache(new EmptyUsageInfoCache());
        /* the secure XML parser sets Xerces features Android's parser rejects */
        Set<JadxSecurityFlag> flags = EnumSet.allOf(JadxSecurityFlag.class);
        flags.remove(JadxSecurityFlag.SECURE_XML_PARSER);
        args.setSecurity(new JadxSecurity(flags));
        /* no ServiceLoader (R8 / Android): the DEX input, and Kotlin metadata (original names of Kotlin classes,
         * fields, functions and their arguments, companion objects, data classes) */
        List<JadxPlugin> plugins = new ArrayList<>();
        plugins.add(new DexInputPlugin());
        if (!light) plugins.add(new KotlinMetadataPlugin());
        args.setPluginLoader(new JadxPluginLoader() {
            @Override
            public List<JadxPlugin> load() {
                return plugins;
            }

            @Override
            public void close() {
            }
        });
        return args;
    }

    /** The npTc chunk of a compiled 9-patch PNG (big-endian, like the rest of PNG). */
    public static final class NinePatch {
        public int[] xDivs;
        public int[] yDivs;
        public int paddingLeft;
        public int paddingRight;
        public int paddingTop;
        public int paddingBottom;

        /** The npTc chunk of a PNG, or null. */
        public static NinePatch find(byte[] png) throws IOException {
            if (png.length < 8 || (png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') return null;
            int offset = 8;
            while (offset + 8 <= png.length) {
                int length = readInt(png, offset);
                if (length < 0 || offset + 12 + (long) length > png.length) return null;
                String type = new String(png, offset + 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
                if (type.equals("npTc")) return parse(png, offset + 8, length);
                if (type.equals("IEND")) return null;
                offset += 12 + length;
            }
            return null;
        }

        static NinePatch parse(byte[] data, int offset, int length) throws IOException {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data, offset, length));
            NinePatch p = new NinePatch();
            in.readUnsignedByte(); // wasDeserialized
            int xCount = in.readUnsignedByte();
            int yCount = in.readUnsignedByte();
            in.readUnsignedByte(); // numColors
            in.readInt(); // xDivsOffset
            in.readInt(); // yDivsOffset
            p.paddingLeft = in.readInt();
            p.paddingRight = in.readInt();
            p.paddingTop = in.readInt();
            p.paddingBottom = in.readInt();
            in.readInt(); // colorsOffset
            p.xDivs = new int[xCount];
            for (int i = 0; i < xCount; i++) p.xDivs[i] = in.readInt();
            p.yDivs = new int[yCount];
            for (int i = 0; i < yCount; i++) p.yDivs[i] = in.readInt();
            return p;
        }

        /**
         * Black pixels of the source border for an image of {@code width} × {@code height}: index 0 top row
         * (stretchable x ranges), 1 left column (stretchable y), 2 bottom row (content x), 3 right column (content y).
         * Each entry is a list of [start, end) pairs in image coordinates (add 1 for the bordered image).
         */
        public List<List<int[]>> border(int width, int height) {
            List<List<int[]>> out = new ArrayList<>();
            out.add(pairs(xDivs, width));
            out.add(pairs(yDivs, height));
            out.add(Collections.singletonList(new int[]{clamp(paddingLeft, width), clamp(width - paddingRight, width)}));
            out.add(Collections.singletonList(new int[]{clamp(paddingTop, height), clamp(height - paddingBottom, height)}));
            return out;
        }

        private static List<int[]> pairs(int[] divs, int size) {
            List<int[]> out = new ArrayList<>();
            for (int i = 0; i + 1 < divs.length; i += 2) {
                int a = clamp(divs[i], size);
                int b = clamp(divs[i + 1], size);
                if (b > a) out.add(new int[]{a, b});
            }
            return out;
        }

        private static int clamp(int v, int size) {
            return Math.max(0, Math.min(size, v));
        }

        private static int readInt(byte[] b, int o) {
            return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
        }
    }

    // ------------------------------------------------------------------ files

    private static Path dir(File f) throws IOException {
        if (!f.mkdirs() && !f.isDirectory()) throw new IOException("Can't create " + f);
        return f.toPath();
    }

    static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        return out.toByteArray();
    }

    public static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.isDirectory() && !java.nio.file.Files.isSymbolicLink(f.toPath()) ? f.listFiles() : null;
        if (children != null) for (File c : children) deleteRecursively(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
