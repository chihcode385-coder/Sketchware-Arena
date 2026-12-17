package pro.sketchware.core.apply;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.ProjectBuilder;
import a.a.a.yq;
import a.a.a.zy;
import mod.hey.studios.build.BuildSettings;
import mod.hey.studios.compiler.kotlin.KotlinCompiler;
import mod.hey.studios.compiler.kotlin.KotlinCompilerBridge;
import mod.jbk.build.BuildProgressReceiver;
import pro.sketchware.utility.FileUtil;

/**
 * Instant Run / Apply Changes: source-level incremental compilation.
 * <p>
 * The classes of the previous Apply Changes build are kept in a cache together with the hash of every
 * source file. On the next build only the changed .java / .kt files (and the files that mention the
 * classes declared in them) are compiled, against the cached classes. If nothing changed, ecj and kotlinc
 * don't run at all. A full compile happens only when the cache is missing, the classpath / Java version
 * changed, a source file was removed, or R.java changed (its constants are inlined).
 */
public final class IncrementalCompiler {

    private static final String TAG = "IncrementalCompiler";
    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)", Pattern.MULTILINE);

    /** Result shown in the build progress. */
    public static final class Result {
        public final boolean incremental;
        public final int compiledFiles;

        Result(boolean incremental, int compiledFiles) {
            this.incremental = incremental;
            this.compiledFiles = compiledFiles;
        }
    }

    private IncrementalCompiler() {
    }

    private record Source(String key, File file, String hash, boolean inR) {
    }

    /**
     * Compiles the project's Kotlin and Java sources into {@code yq.compiledClassesPath}, incrementally when possible.
     */
    public static Result compile(Context context, ProjectBuilder builder, BuildProgressReceiver progress) throws Throwable {
        return compile(context, builder, progress, "javac");
    }

    /**
     * @param cacheName own cache per kind of build ("javac" Apply Changes, "javac-run" normal fast builds), so they
     *                  don't throw each other's cache away (their sources differ: Apply Changes adds an agent class)
     */
    public static Result compile(Context context, ProjectBuilder builder, BuildProgressReceiver progress, String cacheName)
            throws Throwable {
        yq q = builder.yq;
        /* Same as ProjectBuilder#compileJavaCode: the package-less R.java breaks compiling */
        File rWithoutPackage = new File(q.rJavaDirectoryPath, "R.java");
        if (rWithoutPackage.exists()) rWithoutPackage.delete();

        File cache = new File(context.getCacheDir(), "apply_changes" + File.separator + q.sc_id + File.separator + cacheName);
        File cachedClasses = new File(cache, "classes");
        File manifestFile = new File(cache, "manifest");
        File configFile = new File(cache, "config");

        Map<String, Source> sources = collectSources(builder);
        String config = configKey(builder);

        Map<String, String> previous = readManifest(manifestFile);
        boolean cacheUsable = previous != null && cachedClasses.isDirectory()
                && config.equals(readText(configFile))
                /* annotation processors generate code from all sources: always compile everything */
                && !pro.sketchware.libraries.resolver.AnnotationProcessors.hasProcessors(q.sc_id);

        if (cacheUsable) {
            Set<String> changed = new LinkedHashSet<>();
            boolean full = false;
            for (String key : previous.keySet()) {
                if (!sources.containsKey(key)) {
                    full = true; // a file was removed: its classes would stay behind
                    break;
                }
            }
            if (!full) {
                for (Source source : sources.values()) {
                    String old = previous.get(source.key);
                    if (old == null || !old.equals(source.hash)) {
                        if (source.inR) {
                            full = true; // R constants are inlined into every class
                            break;
                        }
                        changed.add(source.key);
                    }
                }
            }
            if (!full) {
                try {
                    int count = compileChanged(builder, sources, changed, cachedClasses, progress);
                    copyClasses(cachedClasses, new File(q.compiledClassesPath));
                    writeManifest(manifestFile, sources);
                    return new Result(true, count);
                } catch (zy compileError) {
                    // The user's code doesn't compile: report it, and do a clean compile next time
                    manifestFile.delete();
                    throw compileError;
                } catch (Throwable t) {
                    Log.w(TAG, "Incremental compile failed, compiling everything", t);
                    manifestFile.delete();
                }
            }
        }

        /* Full compile, then remember the result */
        FileUtil.deleteFile(q.compiledClassesPath);
        new File(q.compiledClassesPath).mkdirs();
        KotlinCompilerBridge.compileKotlinCodeIfPossible(progress, builder);
        progress.onProgress("javac".equals(cacheName) ? "⚡ Compiling all sources (first Instant Run build)"
                : "Compiling all sources (the next builds only compile what changed)", 13);
        builder.compileJavaCode();
        try {
            FileUtil.deleteFile(cache.getAbsolutePath());
            cachedClasses.mkdirs();
            copyClasses(new File(q.compiledClassesPath), cachedClasses);
            FileUtil.writeFile(configFile.getAbsolutePath(), config);
            writeManifest(manifestFile, sources);
        } catch (Exception e) {
            Log.w(TAG, "Could not store the compile cache", e);
        }
        return new Result(false, sources.size());
    }

    private static int compileChanged(ProjectBuilder builder, Map<String, Source> sources, Set<String> changedKeys,
                                      File classes, BuildProgressReceiver progress) throws Throwable {
        if (changedKeys.isEmpty()) {
            progress.onProgress("⚡ No source changes, reusing compiled classes", 13);
            return 0;
        }

        /* Also recompile the files that mention a class declared in a changed file */
        Set<String> names = new LinkedHashSet<>();
        for (String key : changedKeys) names.add(baseName(sources.get(key).file));
        Set<Source> toCompile = new LinkedHashSet<>();
        for (String key : changedKeys) toCompile.add(sources.get(key));
        for (Source source : sources.values()) {
            if (source.inR || toCompile.contains(source)) continue;
            String text = FileUtil.readFile(source.file.getAbsolutePath());
            for (String name : names) {
                if (containsWord(text, name)) {
                    toCompile.add(source);
                    break;
                }
            }
        }

        List<File> kotlin = new ArrayList<>();
        List<File> java = new ArrayList<>();
        for (Source source : toCompile) {
            deleteClassesOf(source.file, classes);
            (source.file.getName().endsWith(".kt") ? kotlin : java).add(source.file);
        }
        progress.onProgress("⚡ Compiling " + toCompile.size() + " changed file(s)", 13);

        if (!kotlin.isEmpty()) {
            List<File> kotlinInput = new ArrayList<>(kotlin);
            kotlinInput.addAll(java);
            new KotlinCompiler(builder).compileFiles(kotlinInput, classes);
        }
        if (!java.isEmpty()) {
            runEcj(builder, java, classes);
        }
        return toCompile.size();
    }

    private static void runEcj(ProjectBuilder builder, List<File> files, File classes) throws zy {
        StringBuilder err = new StringBuilder();
        OutputStream errStream = new OutputStream() {
            @Override
            public void write(int b) {
                err.append((char) b);
            }
        };
        OutputStream outStream = new OutputStream() {
            @Override
            public void write(int b) {
            }
        };
        List<String> args = new ArrayList<>();
        args.add("-" + builder.build_settings.getValue(BuildSettings.SETTING_JAVA_VERSION, BuildSettings.SETTING_JAVA_VERSION_1_7));
        args.add("-nowarn");
        args.add("-proc:none");
        if (pro.sketchware.debugger.DebugBuild.isActive()) {
            /* Debug build (Run debugs automatically): line numbers and local variables for the debugger */
            args.add("-g");
            args.add("-preserveAllLocals");
        }
        args.add("-d");
        args.add(classes.getAbsolutePath());
        args.add("-cp");
        args.add(classes.getAbsolutePath() + ":" + builder.getClasspath());
        for (File file : files) args.add(file.getAbsolutePath());
        try (PrintWriter out = new PrintWriter(outStream); PrintWriter errWriter = new PrintWriter(errStream)) {
            org.eclipse.jdt.internal.compiler.batch.Main main =
                    new org.eclipse.jdt.internal.compiler.batch.Main(out, errWriter, false, null, null);
            main.compile(args.toArray(new String[0]));
            errWriter.flush();
            if (main.globalErrorsCount > 0) throw new zy(err.toString());
        }
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Source> collectSources(ProjectBuilder builder) throws Exception {
        yq q = builder.yq;
        Map<String, Source> result = new LinkedHashMap<>();
        List<String> rootList = new ArrayList<>(java.util.Arrays.asList(q.javaFilesPath, q.rJavaDirectoryPath,
                builder.fpu.getPathJava(q.sc_id), builder.fpu.getPathBroadcast(q.sc_id), builder.fpu.getPathService(q.sc_id)));
        /* sources of the project's Android modules are compiled with the app */
        for (File dir : pro.sketchware.modules.ModuleBuildMerger.sourceDirs(builder.getAndroidModules())) {
            rootList.add(dir.getAbsolutePath());
        }
        for (File dir : pro.sketchware.variants.BuildVariants.sourceDirs(q.sc_id)) {
            rootList.add(dir.getAbsolutePath());
        }
        String[] roots = rootList.toArray(new String[0]);
        for (int i = 0; i < roots.length; i++) {
            if (roots[i] == null) continue;
            File root = new File(roots[i]);
            if (!root.isDirectory()) continue;
            String prefix = root.getAbsolutePath() + File.separator;
            for (File file : FileUtil.listFilesRecursively(root, "")) {
                String name = file.getName();
                if (!name.endsWith(".java") && !name.endsWith(".kt")) continue;
                String key = i + ":" + file.getAbsolutePath().substring(prefix.length());
                result.put(key, new Source(key, file, hash(file), i == 1));
            }
        }
        return result;
    }

    private static String configKey(ProjectBuilder builder) {
        String classpath = builder.getClasspath().replace(builder.yq.compiledClassesPath + ":", "");
        return builder.build_settings.getValue(BuildSettings.SETTING_JAVA_VERSION, BuildSettings.SETTING_JAVA_VERSION_1_7)
                + "|" + classpath + (pro.sketchware.debugger.DebugBuild.isActive() ? "|debug" : "");
    }

    private static String baseName(File file) {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static boolean containsWord(String text, String word) {
        int from = 0;
        while (true) {
            int index = text.indexOf(word, from);
            if (index < 0) return false;
            int end = index + word.length();
            boolean startOk = index == 0 || !Character.isJavaIdentifierPart(text.charAt(index - 1));
            boolean endOk = end >= text.length() || !Character.isJavaIdentifierPart(text.charAt(end));
            if (startOk && endOk) return true;
            from = end;
        }
    }

    /** Deletes Foo.class, Foo$*.class, FooKt.class and FooKt$*.class of a source file from the class cache. */
    private static void deleteClassesOf(File source, File classes) {
        String text = FileUtil.readFile(source.getAbsolutePath());
        Matcher matcher = PACKAGE.matcher(text);
        String pkg = matcher.find() ? matcher.group(1) : "";
        File dir = pkg.isEmpty() ? classes : new File(classes, pkg.replace('.', File.separatorChar));
        File[] files = dir.listFiles();
        if (files == null) return;
        String base = baseName(source);
        for (File file : files) {
            String name = file.getName();
            if (!name.endsWith(".class")) continue;
            String cls = name.substring(0, name.length() - ".class".length());
            if (cls.equals(base) || cls.startsWith(base + "$") || cls.equals(base + "Kt") || cls.startsWith(base + "Kt$")) {
                file.delete();
            }
        }
    }

    private static void copyClasses(File from, File to) throws IOException {
        FileUtil.deleteFile(to.getAbsolutePath());
        to.mkdirs();
        FileUtil.copyDirectory(from, to);
    }

    private static Map<String, String> readManifest(File file) {
        if (!file.isFile()) return null;
        Map<String, String> result = new LinkedHashMap<>();
        for (String line : FileUtil.readFile(file.getAbsolutePath()).split("\n")) {
            int tab = line.lastIndexOf('\t');
            if (tab > 0) result.put(line.substring(0, tab), line.substring(tab + 1).trim());
        }
        return result;
    }

    private static void writeManifest(File file, Map<String, Source> sources) {
        StringBuilder sb = new StringBuilder();
        for (Source source : sources.values()) sb.append(source.key).append('\t').append(source.hash).append('\n');
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        FileUtil.writeFile(file.getAbsolutePath(), sb.toString());
    }

    private static String readText(File file) {
        return file.isFile() ? FileUtil.readFile(file.getAbsolutePath()) : null;
    }

    private static String hash(File file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-1");
        try (InputStream in = new FileInputStream(file)) {
            byte[] buffer = new byte[16 * 1024];
            int read;
            while ((read = in.read(buffer)) != -1) digest.update(buffer, 0, read);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : digest.digest()) sb.append(String.format(Locale.ROOT, "%02x", b));
        return sb.toString();
    }
}
