package mod.hey.studios.compiler.kotlin

import a.a.a.ProjectBuilder
import mod.hey.studios.build.BuildSettings
import mod.hey.studios.compiler.kotlin.KotlinCompilerUtil.*
import mod.jbk.util.LogUtil
import pro.sketchware.SketchApplication
import pro.sketchware.compose.ComposeSupport
import org.jetbrains.kotlin.cli.common.arguments.K2JVMCompilerArguments
import org.jetbrains.kotlin.cli.jvm.K2JVMCompiler
import org.jetbrains.kotlin.config.Services
import java.io.File

/**
 * Partly adapted from:
 * [https://github.com/tyron12233/CodeAssist/blob/main/build-logic/src/main/java/com/tyron/builder/compiler/incremental/kotlin/IncrementalKotlinCompiler.java]
 *
 * A huge thank you to [tyron][https://github.com/tyron12233] for porting `kotlinc` to Android.
 */
class KotlinCompiler(
    private val builder: ProjectBuilder
) {
    private val workspace = builder.yq

    /**
     * Invokes `kotlinc`.
     */
    @Throws(Throwable::class)
    fun compile() {
        val timeMillis = System.currentTimeMillis()

        val filesToCompile = getFilesToCompile(workspace).apply {
            if (!areAnyKtFilesPresent(workspace)) {
                LogUtil.d(TAG, "No kotlin source files found, skipping kotlinc")
                return
            }
        }

        val mKotlinHome = File(KotlinCompilerBridge.getKotlinHome(workspace)).apply { mkdirs() }
        // Output in the same place as ecj, makes everything easier
        val mClassOutput = File(workspace.compiledClassesPath).apply { mkdirs() }

        // Arguments are set directly on K2JVMCompilerArguments instead of being parsed from a
        // command line: parsing relies on reflection over @Argument annotations, which fails in
        // minified builds ("Invalid argument: -cp").
        val classpath = builder.getClasspath()
        val sources = filesToCompile.map { it.absolutePath }

        val compiler = K2JVMCompiler()
        val collector = DiagnosticCollector()
        val plugins = compilerPlugins(classpath)

        val args = K2JVMCompilerArguments().apply {
            compileJava = false
            includeRuntime = false
            noJdk = true
            noReflect = true
            noStdlib = true

            kotlinHome = mKotlinHome.absolutePath
            destination = mClassOutput.absolutePath
            pluginClasspaths = plugins
            this.classpath = classpath
            freeArgs = sources
            applyCompose(this, plugins)
        }

        LogUtil.d(TAG, "Running kotlinc: classpath=$classpath, sources=$sources, destination=${args.destination}")

        compiler.exec(collector, Services.EMPTY, args)

        // Log all diagnostics
        LogUtil.d(TAG, "kotlinc MessageCollector: $collector")

        // kotlinc generates some .kotlin_module files that make D8 fail,
        // delete them for now (?) TODO
        File(mClassOutput, "META-INF").deleteRecursively()

        if (collector.hasErrors()) {
            LogUtil.e(TAG, "Failed to compile Kotlin files")
            throw Exception(collector.getDiagnostics(areWarningsEnabled()))
        } else {
            LogUtil.d(
                TAG,
                "Compiling Kotlin files took ${System.currentTimeMillis() - timeMillis} ms"
            )
        }
    }

    /**
     * Instant Run: compiles only [sources] (changed `.kt` files, plus changed `.java` files for
     * interop) into [destination], with [destination] (the previous build's classes) on the classpath.
     */
    @Throws(Throwable::class)
    fun compileFiles(sources: List<File>, destination: File) {
        if (sources.none { it.name.endsWith(".kt") }) return
        val mKotlinHome = File(KotlinCompilerBridge.getKotlinHome(workspace)).apply { mkdirs() }
        destination.mkdirs()
        val compiler = K2JVMCompiler()
        val collector = DiagnosticCollector()
        val classpath = destination.absolutePath + ":" + builder.getClasspath()
        val plugins = compilerPlugins(classpath)
        val args = K2JVMCompilerArguments().apply {
            compileJava = false
            includeRuntime = false
            noJdk = true
            noReflect = true
            noStdlib = true
            kotlinHome = mKotlinHome.absolutePath
            this.destination = destination.absolutePath
            pluginClasspaths = plugins
            this.classpath = classpath
            freeArgs = sources.map { it.absolutePath }
            applyCompose(this, plugins)
        }
        compiler.exec(collector, Services.EMPTY, args)
        File(destination, "META-INF").deleteRecursively()
        if (collector.hasErrors()) {
            throw Exception(collector.getDiagnostics(areWarningsEnabled()))
        }
    }

    /**
     * The project's compiler plugins, plus the Jetpack Compose compiler plugin when the Compose runtime is on the
     * classpath (Compose code can't be compiled without it).
     */
    private fun compilerPlugins(classpath: String): Array<String> {
        val plugins = getCompilerPlugins(workspace).map(File::getAbsolutePath).toMutableList()
        val userHasCompose = plugins.any { File(it).name.contains("compose", ignoreCase = true) }
        if (!userHasCompose && ComposeSupport.classpathHasComposeRuntime(classpath)) {
            try {
                plugins.add(ComposeSupport.compilerPluginJar(SketchApplication.getContext()).absolutePath)
                LogUtil.d(TAG, "Compose runtime found, using the Compose compiler plugin")
            } catch (e: Exception) {
                LogUtil.e(TAG, "Couldn't prepare the Compose compiler plugin", e)
            }
        }
        return plugins.toTypedArray()
    }

    /** Compose (and the AndroidX libraries it needs) inline bytecode built for JVM 11. */
    private fun applyCompose(args: K2JVMCompilerArguments, plugins: Array<String>) {
        if (plugins.any { File(it).name.contains("compose", ignoreCase = true) }) {
            args.jvmTarget = "11"
        }
    }

    private fun areWarningsEnabled(): Boolean {
        return builder.build_settings.getValue(
            BuildSettings.SETTING_NO_WARNINGS,
            BuildSettings.SETTING_GENERIC_VALUE_TRUE
        ) != BuildSettings.SETTING_GENERIC_VALUE_TRUE
    }

    companion object {
        const val TAG = "KotlinCompiler"
    }
}
