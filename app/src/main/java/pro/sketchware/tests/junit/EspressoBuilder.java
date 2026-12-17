package pro.sketchware.tests.junit;

import android.content.Context;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import a.a.a.ProjectBuilder;
import a.a.a.lC;
import a.a.a.wq;
import a.a.a.yq;
import a.a.a.zy;
import dev.aldi.sayuti.editor.manage.LocalLibrariesUtil;
import mod.hey.studios.build.BuildSettings;
import mod.hey.studios.compiler.kotlin.KotlinCompilerBridge;
import mod.jbk.build.BuildProgressReceiver;
import mod.jbk.build.BuiltInLibraries;
import pro.sketchware.ai.agent.AgentBuilder;
import pro.sketchware.libraries.resolver.LibraryInstaller;
import pro.sketchware.libraries.resolver.LibraryResolver;
import pro.sketchware.utility.SketchwarePaths;

/**
 * The test build of a project for its instrumented (Espresso) tests: the app like a Run build, plus its androidTest
 * classes, the AndroidX Test libraries and an {@code <instrumentation>} that targets the app itself (one APK that
 * tests itself, run with {@code am instrument}). The project's library list isn't changed: the test libraries are
 * downloaded once (libs/local_libs) and only added to this build.
 */
public final class EspressoBuilder {

    public static final String RUNNER = "androidx.test.runner.AndroidJUnitRunner";

    public static final class Built {
        public final File apk;
        public final String packageName;

        Built(File apk, String packageName) {
            this.apk = apk;
            this.packageName = packageName;
        }
    }

    private EspressoBuilder() {
    }

    /** The test libraries, like {@code androidTestImplementation} in Android Studio's new project template. */
    public static List<LibraryResolver.Coord> coordinates() {
        List<LibraryResolver.Coord> roots = new ArrayList<>();
        roots.add(new LibraryResolver.Coord("androidx.test", "runner", EspressoLibraries.RUNNER, "", ""));
        roots.add(new LibraryResolver.Coord("androidx.test", "rules", EspressoLibraries.RULES, "", ""));
        roots.add(new LibraryResolver.Coord("androidx.test.ext", "junit", EspressoLibraries.EXT_JUNIT, "", ""));
        roots.add(new LibraryResolver.Coord("androidx.test.espresso", "espresso-core", EspressoLibraries.ESPRESSO, "", ""));
        return roots;
    }

    public static Built build(Context context, String scId, BuildProgressReceiver receiver, LibraryResolver.Log log)
            throws Throwable {
        Context app = context.getApplicationContext();
        File sources = UnitTests.sourceDir(SketchwarePaths.getRoot(), scId, UnitTests.Kind.INSTRUMENTED);
        if (UnitTests.testClasses(sources).isEmpty()) {
            throw new UnitTestBuilder.CompileError("No instrumented tests: add a test class first (+).");
        }

        yq q = new yq(app, wq.d(scId), lC.b(scId));
        ProjectBuilder builder = AgentBuilder.generateSources(app, scId, q, receiver);
        q.N.isDebugBuild = true;
        builder.shrinkerSkipped = true;

        receiver.onProgress("AndroidX Test libraries", 3);
        addTestLibraries(builder, scId, log);
        addInstrumentation(new File(q.androidManifestPath), q.packageName);
        builder.extraSourceDirs.add(sources);

        builder.maybeExtractAapt2();
        receiver.onProgress("Extracting built-in libraries", 4);
        BuiltInLibraries.extractCompileAssets(receiver);
        receiver.onProgress("AAPT2: compiling resources", 6);
        builder.compileResources();
        builder.generateViewBinding();
        KotlinCompilerBridge.compileKotlinCodeIfPossible(receiver, builder);
        receiver.onProgress("Compiling the app and its tests", 9);
        try {
            builder.compileJavaCode();
        } catch (zy compileErrors) {
            String text = compileErrors.getMessage() == null ? "" : compileErrors.getMessage();
            throw new UnitTestBuilder.CompileError(text.replace(sources.getAbsolutePath() + File.separator, "androidTest/"));
        }
        receiver.onProgress(builder.getDxRunningText(), 12);
        builder.createDexFilesFromClasses();
        receiver.onProgress("Merging DEX files", 14);
        builder.getDexFilesReady();
        receiver.onProgress("Building the test APK", 15);
        builder.buildApk();
        receiver.onProgress("Signing the APK", 16);
        builder.signDebugApk();
        File apk = new File(q.finalToInstallApkPath);
        if (!apk.isFile()) throw new IllegalStateException("The build finished but no APK was written to " + apk);
        return new Built(apk, q.packageName);
    }

    /**
     * Resolves and downloads (once) the AndroidX Test libraries and adds them to this build only: the local libraries
     * to {@code builder.mll}, the built-in ones they use to the built-in library manager.
     */
    static void addTestLibraries(ProjectBuilder builder, String scId, LibraryResolver.Log log) throws Exception {
        String localLibFile = LocalLibrariesUtil.getLocalLibFile(scId).getAbsolutePath();
        LibraryResolver.Options options = new LibraryResolver.Options();
        options.minSdk = Math.max(21, builder.settings.getMinSdkVersion());
        options.existing.putAll(LibraryInstaller.projectLibraries(localLibFile));
        options.excludedBuiltIns.addAll(mod.jbk.editor.manage.library.ExcludeBuiltInLibrariesActivity.excludedLibraryNames(scId));
        options.upgradeBuiltIns = false;
        LibraryResolver.Resolution resolution = new LibraryResolver(log).resolve(coordinates(), options);
        if (resolution.rootFailed()) {
            throw new IllegalStateException("Couldn't resolve the AndroidX Test libraries (internet needed the first time):\n"
                    + String.join("\n", resolution.errors));
        }
        Set<String> announced = new HashSet<>();
        LibraryInstaller.Result result = LibraryInstaller.install(resolution, new BuildSettings(scId), new LibraryInstaller.Listener() {
            @Override
            public void state(LibraryResolver.Node node, String state, String message) {
                if (state.equals("download") && announced.add(node.coordinate())) log.log("Downloading " + node.coordinate());
                else if (state.equals("dex")) log.log("Dexing " + node.coordinate());
                else if (state.equals("error")) log.log("! " + node.coordinate() + ": " + message);
            }

            @Override
            public void log(String line) {
                log.log(line);
            }
        });
        if (!result.failed.isEmpty()) {
            throw new IllegalStateException("Couldn't download: " + String.join(", ", result.failed));
        }
        for (LibraryResolver.Node n : resolution.nodes.values()) {
            if (n.status == LibraryResolver.Status.BUILT_IN && n.builtIn != null
                    && !builder.getBuiltInLibraryManager().containsLibrary(n.builtIn)) {
                builder.getBuiltInLibraryManager().addLibrary(n.builtIn);
            }
        }
        Set<String> present = new HashSet<>();
        for (Map<String, Object> lib : builder.mll.list) {
            Object name = lib.get("name");
            if (name instanceof String) present.add((String) name);
        }
        /* a newer version of one of the project's libraries replaces it in this build */
        if (!result.replaced.isEmpty()) {
            builder.mll.list.removeIf(lib -> result.replaced.contains(String.valueOf(lib.get("name"))));
        }
        for (String name : result.names) {
            if (present.contains(name) && !result.replaced.contains(name)) continue;
            HashMap<String, Object> map = LocalLibrariesUtil.createLibraryMap(name, result.dependencyOf.get(name));
            builder.mll.list.add(map);
        }
        log.log("Test libraries: " + result.names.size() + " local libraries");
    }

    /** {@code <instrumentation>} of the AndroidX runner for the app itself, before {@code <application>}. */
    static void addInstrumentation(File manifest, String packageName) throws Exception {
        String xml = new String(Files.readAllBytes(manifest.toPath()), StandardCharsets.UTF_8);
        String patched = withInstrumentation(xml, packageName);
        if (!patched.equals(xml)) Files.write(manifest.toPath(), patched.getBytes(StandardCharsets.UTF_8));
    }

    /** Pure string logic (tested on the JVM). */
    static String withInstrumentation(String xml, String packageName) {
        if (xml.contains("<instrumentation")) return xml;
        String element = "<instrumentation android:name=\"" + RUNNER + "\" android:targetPackage=\"" + packageName
                + "\" android:functionalTest=\"false\" android:handleProfiling=\"false\" android:label=\"Tests\" />";
        int app = xml.indexOf("<application");
        if (app >= 0) return xml.substring(0, app) + element + "\n    " + xml.substring(app);
        int end = xml.lastIndexOf("</manifest>");
        if (end < 0) return xml;
        return xml.substring(0, end) + "    " + element + "\n" + xml.substring(end);
    }
}
