package pro.sketchware.tests.junit;

import android.content.Context;
import android.os.Build;

import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import a.a.a.ProjectBuilder;
import a.a.a.lC;
import a.a.a.wq;
import a.a.a.yq;
import mod.hey.studios.build.BuildSettings;
import mod.jbk.build.BuildProgressReceiver;
import mod.jbk.build.BuiltInLibraries;
import mod.jbk.build.compiler.dex.DexCompiler;
import pro.sketchware.ai.agent.AgentBuilder;
import pro.sketchware.core.apply.IncrementalCompiler;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.FilePathUtil;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Prepares a JUnit run: Sketchware's build up to the project's DEX files (sources, resources / R, Kotlin + Java,
 * D8), then the tests are compiled against the project's classes + JUnit and dexed. The result runs in
 * {@link UnitTestService}.
 */
public final class UnitTestBuilder {

    /** What the test process needs. */
    public static final class Prepared {
        public final ArrayList<String> dexFiles = new ArrayList<>();
        public final ArrayList<String> classes = new ArrayList<>();
        public String nativeLibraryDir;
    }

    /** The tests didn't compile: the ecj output. */
    public static final class CompileError extends Exception {
        public CompileError(String message) {
            super(message);
        }
    }

    private UnitTestBuilder() {
    }

    /** JUnit + Hamcrest jars for compiling the tests (from the app's assets). */
    static List<File> junitJars(Context context) throws IOException {
        File dir = new File(context.getFilesDir(), "tests/junit-" + UnitTests.JUNIT_VERSION);
        List<File> jars = new ArrayList<>();
        for (String name : new String[]{"junit.jar", "hamcrest-core.jar"}) {
            File target = new File(dir, name);
            if (!target.isFile() || target.length() == 0) {
                dir.mkdirs();
                File tmp = new File(dir, name + ".tmp");
                try (InputStream in = context.getAssets().open("tests/" + name); OutputStream out = new FileOutputStream(tmp)) {
                    byte[] buffer = new byte[16 * 1024];
                    int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                }
                if (!tmp.renameTo(target)) throw new IOException("Couldn't write " + target);
            }
            jars.add(target);
        }
        return jars;
    }

    /**
     * Background thread. {@code onlyClasses}: run just these test classes (null: all).
     */
    public static Prepared prepare(Context context, String scId, List<String> onlyClasses, BuildProgressReceiver receiver)
            throws Throwable {
        Context app = context.getApplicationContext();
        File root = SketchwarePaths.getRoot();
        List<UnitTests.TestClass> tests = UnitTests.testClasses(UnitTests.sourceDir(root, scId, UnitTests.Kind.UNIT));
        if (tests.isEmpty()) throw new CompileError("No tests: add a test class first (+).");

        // ---- the project, like a Run build (without shrinking / obfuscation)
        yq q = new yq(app, wq.d(scId), lC.b(scId));
        ProjectBuilder builder = AgentBuilder.generateSources(app, scId, q, receiver);
        q.N.isDebugBuild = true;
        builder.shrinkerSkipped = true;
        builder.maybeExtractAapt2();
        receiver.onProgress("Extracting built-in libraries", 3);
        BuiltInLibraries.extractCompileAssets(receiver);
        receiver.onProgress("AAPT2: compiling resources", 6);
        builder.compileResources();
        builder.generateViewBinding();
        receiver.onProgress("Compiling the project", 8);
        IncrementalCompiler.compile(app, builder, receiver, "javac-test");
        receiver.onProgress("D8: dexing the project", 10);
        FileUtil.makeDir(q.binDirectoryPath + File.separator + "dex");
        DexCompiler.compileDexFiles(builder);
        receiver.onProgress("Collecting libraries", 11);
        builder.getDexFilesReady();

        // ---- the tests
        receiver.onProgress("Compiling the tests", 12);
        List<File> junit = junitJars(app);
        File testClasses = new File(q.binDirectoryPath, "test/classes");
        FileUtil.deleteFile(testClasses.getAbsolutePath());
        testClasses.mkdirs();
        String classpath = builder.getClasspath() + ":" + q.compiledClassesPath + ":" + junit.get(0) + ":" + junit.get(1);
        compileTests(scId, UnitTests.sourceDir(root, scId, UnitTests.Kind.UNIT), testClasses, classpath);

        receiver.onProgress("D8: dexing the tests", 14);
        File testDex = new File(q.binDirectoryPath, "test/dex");
        FileUtil.deleteFile(testDex.getAbsolutePath());
        testDex.mkdirs();
        List<Path> programFiles = new ArrayList<>();
        for (File f : FileUtil.listFilesRecursively(testClasses, ".class")) programFiles.add(f.toPath());
        List<Path> libraries = new ArrayList<>();
        for (String entry : classpath.split(":")) {
            if (!entry.trim().isEmpty() && new File(entry).exists()) libraries.add(new File(entry).toPath());
        }
        int minApi = Math.max(21, Math.min(Build.VERSION.SDK_INT, builder.settings.getMinSdkVersion()));
        D8.run(D8Command.builder()
                .setMode(CompilationMode.DEBUG)
                .setMinApiLevel(minApi)
                .addLibraryFiles(libraries)
                .addProgramFiles(programFiles)
                .setOutput(testDex.toPath(), OutputMode.DexIndexed)
                .build());

        Prepared prepared = new Prepared();
        for (File f : FileUtil.listFilesRecursively(testDex, ".dex")) prepared.dexFiles.add(f.getAbsolutePath());
        for (File f : builder.runtimeDexFiles()) prepared.dexFiles.add(f.getAbsolutePath());
        for (UnitTests.TestClass t : tests) {
            if (onlyClasses == null || onlyClasses.contains(t.className)) prepared.classes.add(t.className);
        }
        File nativeLibs = new File(new FilePathUtil().getPathNativelibs(scId), Build.SUPPORTED_ABIS[0]);
        if (nativeLibs.isDirectory()) prepared.nativeLibraryDir = nativeLibs.getAbsolutePath();
        return prepared;
    }

    private static void compileTests(String scId, File sources, File output, String classpath) throws CompileError {
        String version = new BuildSettings(scId).getValue(BuildSettings.SETTING_JAVA_VERSION, BuildSettings.SETTING_JAVA_VERSION_1_7);
        if (version.equals("1.7") || version.isEmpty()) version = "1.8";
        List<String> args = new ArrayList<>();
        args.add("-" + version);
        args.add("-nowarn");
        args.add("-g");
        args.add("-proc:none");
        args.add("-encoding");
        args.add("UTF-8");
        args.add("-d");
        args.add(output.getAbsolutePath());
        args.add("-cp");
        args.add(classpath);
        args.add(sources.getAbsolutePath());
        StringWriter out = new StringWriter();
        StringWriter err = new StringWriter();
        org.eclipse.jdt.internal.compiler.batch.Main main = new org.eclipse.jdt.internal.compiler.batch.Main(
                new PrintWriter(out), new PrintWriter(err), false, null, null);
        main.compile(args.toArray(new String[0]));
        if (main.globalErrorsCount > 0) {
            String text = err.toString().replace(sources.getAbsolutePath() + File.separator, "");
            throw new CompileError(text);
        }
    }
}
