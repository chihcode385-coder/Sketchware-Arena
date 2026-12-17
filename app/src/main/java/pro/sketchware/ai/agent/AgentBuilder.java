package pro.sketchware.ai.agent;

import android.content.Context;
import android.util.Log;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import a.a.a.MapUtils;
import a.a.a.ProjectBuilder;
import a.a.a.jC;
import a.a.a.kC;
import a.a.a.lC;
import a.a.a.wq;
import a.a.a.yq;
import mod.hey.studios.compiler.kotlin.KotlinCompilerBridge;
import mod.hey.studios.project.proguard.ProguardHandler;
import mod.hey.studios.project.stringfog.StringfogHandler;
import mod.jbk.build.BuildProgressReceiver;
import mod.jbk.build.BuiltInLibraries;
import mod.jbk.diagnostic.CompileErrorSaver;
import mod.jbk.diagnostic.MissingFileException;
import pro.sketchware.activities.github.GitHubActionsBuild;
import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.flutter.FlutterBuild;
import pro.sketchware.flutter.FlutterProject;
import pro.sketchware.gradle.GradleBuildMode;
import pro.sketchware.gradle.GradleProjectSync;
import pro.sketchware.gradle.TerminalBuild;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Builds the project's APK without any screen, for the AI Agent's "build until it works" loop:
 * Sketchware's own build (Java/Kotlin), real Gradle / {@code flutter build apk -v} in the embedded Ubuntu
 * (through {@link AgentShell}, so the agent's Stop button stops it) or GitHub Actions.
 * Every method returns the build log, so the agent can read the errors and fix them.
 */
public final class AgentBuilder {

    private static final String TAG = "AgentBuilder";
    /** First terminal builds install the JDK / SDK / Flutter: give them time. */
    private static final long TERMINAL_TIMEOUT = 3 * 60 * 60;
    private static final Pattern ANSI = Pattern.compile("\\u001B\\[[0-9;?]*[A-Za-z]");

    public enum Method {
        BUILTIN("builtin"), TERMINAL("terminal"), GITHUB("github");

        public final String id;

        Method(String id) {
            this.id = id;
        }

        @Nullable
        public static Method of(@Nullable String text) {
            if (text == null) return null;
            String t = text.trim().toLowerCase(Locale.ROOT);
            for (Method m : values()) if (t.startsWith(m.id)) return m;
            if (t.startsWith("sketchware") || t.startsWith("built-in") || t.startsWith("built in")) return BUILTIN;
            if (t.startsWith("gradle") || t.startsWith("ubuntu") || t.startsWith("flutter")) return TERMINAL;
            if (t.startsWith("actions") || t.startsWith("git")) return GITHUB;
            return null;
        }
    }

    public interface Listener {
        void onLine(String line);

        boolean isCanceled();
    }

    public static final class Result {
        public final boolean ok;
        /** The APK (where Sketchware's installer expects it), when {@link #ok}. */
        @Nullable
        public final File apk;
        public final String log;
        /**
         * The failure isn't caused by the project: the method can't run here (no Ubuntu, not signed in to
         * GitHub, no internet, toolchain download failed, …). Another method may work.
         */
        public final boolean environment;

        Result(boolean ok, @Nullable File apk, String log, boolean environment) {
            this.ok = ok;
            this.apk = apk;
            this.log = log == null ? "" : log;
            this.environment = environment;
        }

        static Result success(File apk, String log) {
            return new Result(true, apk, log, false);
        }

        static Result code(String log) {
            return new Result(false, null, log, false);
        }

        static Result environment(String log) {
            return new Result(false, null, log, true);
        }
    }

    private final Context app;
    private final String scId;
    private final AgentWorkspace.Mode mode;
    private final AgentShell shell;
    private final boolean flutter;

    public AgentBuilder(Context context, String scId, AgentWorkspace.Mode mode, AgentShell shell) {
        app = context.getApplicationContext();
        this.scId = scId;
        this.mode = mode;
        this.shell = shell;
        flutter = ProjectLanguage.isFlutter(scId);
    }

    public boolean isFlutter() {
        return flutter;
    }

    /** The methods that can run on this phone for this project, the preferred one first. */
    public List<Method> available() {
        List<Method> out = new ArrayList<>();
        boolean ubuntu = shell.usesUbuntu();
        boolean github = GitHubClient.get(app).isSignedIn();
        if (!flutter && mode == AgentWorkspace.Mode.SKETCHWARE) out.add(Method.BUILTIN);
        if (ubuntu) out.add(Method.TERMINAL);
        if (github) out.add(Method.GITHUB);
        // the project's own build system first
        Method preferred = null;
        if (GradleBuildMode.isGitHub(scId) && github) preferred = Method.GITHUB;
        else if (GradleBuildMode.isTerminal(scId) && ubuntu) preferred = Method.TERMINAL;
        if (preferred != null) {
            out.remove(preferred);
            out.add(0, preferred);
        }
        return out;
    }

    /** Why {@code m} isn't in {@link #available()} (English, for the AI and the chat). */
    public String whyUnavailable(Method m) {
        return switch (m) {
            case BUILTIN -> flutter ? "Flutter projects are built with the Flutter SDK (terminal or GitHub)"
                    : "the agent edits the Gradle project, Sketchware's own build doesn't use it";
            case TERMINAL -> "the Ubuntu terminal isn't installed (open the drawer → Terminal once)";
            case GITHUB -> "not signed in to GitHub (drawer → GitHub)";
        };
    }

    /** Background thread. Never throws: every failure is a {@link Result} with the log. */
    public Result build(Method method, Listener listener) {
        listener.onLine("Sketchware Arena · build with " + method.id + (flutter ? " (Flutter)" : "")
                + (mode == AgentWorkspace.Mode.GRADLE ? " (Gradle project)" : ""));
        try {
            // the editor's cached project data predates the agent's edits: load it again from the project files
            if (mode == AgentWorkspace.Mode.SKETCHWARE) jC.a();
            Result r = switch (method) {
                case BUILTIN -> builtin(listener);
                case TERMINAL -> terminal(listener);
                case GITHUB -> github(listener);
            };
            if (!r.ok && !r.environment && !r.log.trim().isEmpty()) {
                try {
                    new CompileErrorSaver(scId).writeLogsToFile(r.log);
                } catch (Exception ignored) {
                }
            }
            return r;
        } catch (GitHubActionsBuild.BuildFailedException e) {
            return Result.code(String.valueOf(e.getMessage()));
        } catch (java.util.concurrent.CancellationException e) {
            return Result.environment("Stopped");
        } catch (MissingFileException e) {
            return Result.code((e.isMissingDirectory() ? "Missing directory: " : "Missing file: ")
                    + e.getMissingFile().getAbsolutePath());
        } catch (IOException e) {
            // Sketchware's build: a compiler problem; otherwise not signed in, no network, storage not reachable, …
            if (method == Method.BUILTIN) return Result.code(Log.getStackTraceString(e));
            return Result.environment(String.valueOf(e.getMessage()));
        } catch (Throwable t) {
            Log.e(TAG, "Build failed", t);
            if (t.getClass().getName().equals("a.a.a.zy")) return Result.code(String.valueOf(t.getMessage()));
            return Result.code(Log.getStackTraceString(t));
        }
    }

    // ------------------------------------------------------------------ project preparation

    private yq metadata() {
        return new yq(app, wq.d(scId), lC.b(scId));
    }

    /** Generates the Sketchware project's sources (the first half of Sketchware's build). */
    private ProjectBuilder generate(yq q, BuildProgressReceiver receiver) throws Exception {
        return generateSources(app, scId, q, receiver);
    }

    /**
     * Generates the Sketchware project's sources from the loaded project data (the first half of Sketchware's
     * build); also used by the project's tests.
     */
    public static ProjectBuilder generateSources(Context app, String scId, yq q, BuildProgressReceiver receiver) throws Exception {
        receiver.onProgress("Generating the source code", 2);
        FileUtil.deleteFile(q.projectMyscPath);
        q.c(app);
        q.a();
        q.a(app, wq.e("600"));
        if (MapUtils.a(lC.b(scId), "custom_icon")) {
            q.aa(wq.e() + File.separator + scId + File.separator + "mipmaps");
            if (MapUtils.a(lC.b(scId), "isIconAdaptive", false)) {
                q.createLauncherIconXml("""
                        <?xml version="1.0" encoding="utf-8"?>
                        <adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android" >
                        <background android:drawable="@mipmap/ic_launcher_background"/>
                        <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
                        <monochrome android:drawable="@mipmap/ic_launcher_monochrome"/>
                        </adaptive-icon>""");
            } else {
                q.a(wq.e() + File.separator + scId + File.separator + "icon.png");
            }
        }
        kC resources = jC.d(scId);
        resources.b(q.resDirectoryPath + File.separator + "drawable-xhdpi");
        resources.c(q.resDirectoryPath + File.separator + "raw");
        resources.a(q.assetsPath + File.separator + "fonts");
        ProjectBuilder builder = new ProjectBuilder(receiver, app, q);
        var fileManager = jC.b(scId);
        var dataManager = jC.a(scId);
        var libraryManager = jC.c(scId);
        q.a(libraryManager, fileManager, dataManager);
        builder.buildBuiltInLibraryInformation();
        q.b(fileManager, dataManager, libraryManager, builder.getBuiltInLibraryManager());
        q.f();
        q.e();
        return builder;
    }

    private static BuildProgressReceiver receiver(Listener listener) {
        return (progress, step) -> {
            if (listener.isCanceled()) throw new java.util.concurrent.CancellationException();
            listener.onLine(step > 0 ? "[" + step + "/20] " + progress : progress);
        };
    }

    private static void check(Listener listener) {
        if (listener.isCanceled()) throw new java.util.concurrent.CancellationException();
    }

    // ------------------------------------------------------------------ Sketchware's own build

    private Result builtin(Listener listener) throws Throwable {
        if (flutter || mode != AgentWorkspace.Mode.SKETCHWARE) return Result.environment(whyUnavailable(Method.BUILTIN));
        BuildProgressReceiver receiver = receiver(listener);
        yq q = metadata();
        ProjectBuilder builder = generate(q, receiver);
        check(listener);
        builder.maybeExtractAapt2();
        receiver.onProgress("Extracting built-in libraries", 3);
        BuiltInLibraries.extractCompileAssets(receiver);
        check(listener);
        receiver.onProgress("AAPT2: compiling resources", 8);
        builder.compileResources();
        check(listener);
        receiver.onProgress("Generating view binding", 11);
        builder.generateViewBinding();
        check(listener);
        KotlinCompilerBridge.compileKotlinCodeIfPossible(receiver, builder);
        check(listener);
        receiver.onProgress("Compiling Java", 13);
        builder.compileJavaCode();
        check(listener);
        new StringfogHandler(scId).start(receiver, builder);
        check(listener);
        new ProguardHandler(scId).start(receiver, builder);
        check(listener);
        receiver.onProgress(builder.getDxRunningText(), 17);
        builder.createDexFilesFromClasses();
        check(listener);
        receiver.onProgress("Merging DEX files", 18);
        builder.getDexFilesReady();
        check(listener);
        receiver.onProgress("Building the APK", 19);
        builder.buildApk();
        check(listener);
        receiver.onProgress("Signing the APK", 20);
        builder.signDebugApk();
        File apk = new File(q.finalToInstallApkPath);
        if (!apk.isFile()) return Result.code("The build finished but no APK was written to " + apk);
        return Result.success(apk, "APK: " + apk.getAbsolutePath());
    }

    // ------------------------------------------------------------------ real Gradle / Flutter in Ubuntu

    private Result terminal(Listener listener) throws Throwable {
        if (!shell.usesUbuntu()) return Result.environment(whyUnavailable(Method.TERMINAL));
        yq q = metadata();
        File projectDir;
        String command;
        File aapt2 = new File(app.getCacheDir(), "aapt2");
        if (flutter) {
            listener.onLine("Exporting the Flutter project");
            projectDir = FlutterProject.export(scId);
            try {
                new ProjectBuilder(receiver(listener), app, q).maybeExtractAapt2();
            } catch (Exception e) {
                aapt2 = null;
            }
            command = FlutterBuild.prepareBuild(scId, q.applicationName, projectDir, aapt2);
        } else if (mode == AgentWorkspace.Mode.GRADLE) {
            projectDir = AgentWorkspace.gradleDir(scId);
            try {
                new ProjectBuilder(receiver(listener), app, q).maybeExtractAapt2();
            } catch (Exception ignored) {
            }
            command = TerminalBuild.prepare(app, q, projectDir, aapt2);
        } else {
            ProjectBuilder builder = generate(q, receiver(listener));
            builder.maybeExtractAapt2();
            listener.onLine("Syncing the Gradle project");
            projectDir = GradleProjectSync.prepareForTerminal(q, builder);
            command = TerminalBuild.prepare(app, q, projectDir, aapt2);
        }
        check(listener);
        if (!TerminalBuild.isReachableFromTerminal(projectDir)) {
            return Result.environment("The project folder " + projectDir + " is not on the shared storage, the Ubuntu terminal"
                    + " can't reach it. Choose a Sketchware location on the internal storage (Settings).");
        }
        String script = command.replaceFirst("^clear;\\s*", "");
        List<File> binds = new ArrayList<>();
        binds.add(SketchwarePaths.getRoot());
        binds.add(projectDir);
        AgentShell.Result r = shell.run(script, projectDir, binds, TERMINAL_TIMEOUT,
                line -> listener.onLine(ANSI.matcher(line).replaceAll("")));
        String log = ANSI.matcher(r.output).replaceAll("");
        check(listener);
        File target = new File(q.finalToInstallApkPath);
        if (r.exitCode == 0) {
            boolean adopted = flutter ? FlutterBuild.adoptOutput(scId, target) : TerminalBuild.adoptOutput(scId, q);
            if (adopted && target.isFile()) return Result.success(target, log);
            return Result.environment(log + "\nThe build ended but the APK couldn't be copied to " + target);
        }
        if (r.timedOut) return Result.environment(log);
        return isProjectFailure(log) ? Result.code(log) : Result.environment(log);
    }

    /** The terminal script failed in the build itself (the project's fault), not while installing the tools. */
    static boolean isProjectFailure(String log) {
        return log.contains("Gradle build failed") || log.contains("Flutter build failed")
                || log.contains("flutter pub get failed") || log.contains("No APK was produced")
                || log.contains("BUILD FAILED") || log.contains("FAILURE: Build failed");
    }

    // ------------------------------------------------------------------ GitHub Actions

    private Result github(Listener listener) throws Throwable {
        if (!GitHubClient.get(app).isSignedIn()) return Result.environment(whyUnavailable(Method.GITHUB));
        yq q = metadata();
        File projectDir;
        if (flutter) {
            listener.onLine("Exporting the Flutter project");
            projectDir = FlutterProject.export(scId);
        } else if (mode == AgentWorkspace.Mode.GRADLE) {
            projectDir = AgentWorkspace.gradleDir(scId);
        } else {
            ProjectBuilder builder = generate(q, receiver(listener));
            listener.onLine("Syncing the Gradle project");
            projectDir = GradleProjectSync.prepareForTerminal(q, builder);
        }
        check(listener);
        File apk = GitHubActionsBuild.build(app, scId, projectDir, new File(q.finalToInstallApkPath),
                new GitHubActionsBuild.Listener() {
                    @Override
                    public void onProgress(String message) {
                        listener.onLine(message);
                    }

                    @Override
                    public boolean isCanceled() {
                        return listener.isCanceled();
                    }
                }, flutter);
        return Result.success(apk, "APK: " + apk.getAbsolutePath());
    }

    // ------------------------------------------------------------------ logs for the AI

    private static final Pattern IMPORTANT = Pattern.compile(
            "(?i)(error|exception|failed|failure|what went wrong|caused by|unresolved|cannot find|can't find|not found|"
                    + "undefined|isn't defined|is not defined|expected|missing|conflict|incompatible|duplicate|e: |✗)");

    /**
     * The useful part of a (very long, verbose) build log: the error lines with a little context, then the end.
     */
    public static String importantPart(String log, int max) {
        if (log.length() <= max) return log;
        String[] lines = log.split("\n");
        boolean[] keep = new boolean[lines.length];
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i];
            if (l.length() > 600) continue;
            if (l.startsWith("[") && l.contains("] ") && !l.toLowerCase(Locale.ROOT).contains("error")) continue;
            if (IMPORTANT.matcher(l).find()) {
                for (int j = Math.max(0, i - 1); j <= Math.min(lines.length - 1, i + 3); j++) keep[j] = true;
            }
        }
        int tailBudget = max / 3;
        String tail = log.substring(Math.max(0, log.length() - tailBudget));
        StringBuilder sb = new StringBuilder();
        int last = -2;
        for (int i = 0; i < lines.length && sb.length() < max - tailBudget; i++) {
            if (!keep[i]) continue;
            if (last != i - 1) sb.append("…\n");
            sb.append(lines[i]).append('\n');
            last = i;
        }
        if (sb.length() == 0) return "…\n" + log.substring(log.length() - max);
        // the last lines usually name the failing task
        return sb + "\n… end of the log:\n" + tail;
    }

    /** Unmodifiable list of all methods, for the system prompt. */
    public static List<Method> all() {
        List<Method> l = new ArrayList<>();
        Collections.addAll(l, Method.values());
        return l;
    }
}
