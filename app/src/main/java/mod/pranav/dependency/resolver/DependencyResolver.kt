package mod.pranav.dependency.resolver

import android.os.Environment
import com.android.tools.r8.CompilationMode
import com.android.tools.r8.D8
import com.android.tools.r8.D8Command
import com.android.tools.r8.OutputMode
import com.google.gson.Gson
import kotlinx.coroutines.runBlocking
import mod.hey.studios.build.BuildSettings
import mod.hey.studios.util.Helper
import mod.jbk.build.BuiltInLibraries
import org.cosmic.ide.dependency.resolver.api.Artifact
import org.cosmic.ide.dependency.resolver.api.EventReciever
import org.cosmic.ide.dependency.resolver.api.Repository
import org.cosmic.ide.dependency.resolver.eventReciever
import org.cosmic.ide.dependency.resolver.getArtifact
import org.cosmic.ide.dependency.resolver.repositories
import pro.sketchware.utility.FileUtil
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.regex.Pattern
import java.util.zip.ZipFile
import kotlin.io.path.readText
import kotlin.io.path.writeText
import pro.sketchware.utility.SketchwarePaths

class DependencyResolver(
    private val groupId: String,
    private val artifactId: String,
    private val version: String,
    private val skipDependencies: Boolean,
    private val buildSettings: BuildSettings,
    /** The consuming project's minSdkVersion; drives D8 desugaring of library bytecode. */
    private val minApiLevel: Int = 21
) {
    companion object {
        private const val GOOGLE_MAVEN_URL = "https://dl.google.com/dl/android/maven2"

        /**
         * The repositories libraries are searched in (25, all checked to answer): Google & Maven Central first, then
         * JitPack, mirrors, snapshots and the vendor repositories Android apps use (Huawei HMS, Pangle, IronSource,
         * GeckoView, Xposed, …). Dead / login-only repositories of older versions are removed ([DEAD_REPOS]).
         */
        private val DEFAULT_REPO_LIST = listOf(
            GOOGLE_MAVEN_URL to "Google Maven",
            "https://repo1.maven.org/maven2" to "Maven Central",
            "https://jitpack.io" to "JitPack",
            "https://repo.maven.apache.org/maven2" to "Apache Maven (Central mirror)",
            "https://plugins.gradle.org/m2" to "Gradle Plugin Portal",
            "https://maven.aliyun.com/repository/google" to "Aliyun Google (mirror)",
            "https://maven.aliyun.com/repository/public" to "Aliyun Public (mirror)",
            "https://maven.aliyun.com/repository/jcenter" to "Aliyun JCenter (mirror)",
            "https://maven.aliyun.com/repository/gradle-plugin" to "Aliyun Gradle Plugin (mirror)",
            "https://mirrors.cloud.tencent.com/nexus/repository/maven-public" to "Tencent Cloud (mirror)",
            "https://repo.huaweicloud.com/repository/maven" to "Huawei Cloud (mirror)",
            "https://central.sonatype.com/repository/maven-snapshots" to "Sonatype Central Snapshots",
            "https://s01.oss.sonatype.org/content/repositories/snapshots" to "Sonatype s01 Snapshots",
            "https://developer.huawei.com/repo" to "Huawei HMS",
            "https://artifact.bytedance.com/repository/pangle" to "Pangle (ByteDance)",
            "https://android-sdk.is.com" to "IronSource",
            "https://maven.mozilla.org/maven2" to "Mozilla (GeckoView)",
            "https://api.xposed.info" to "Xposed",
            "https://repo.gradle.org/gradle/libs-releases" to "Gradle Libs",
            "https://maven.artifacts.atlassian.com" to "Atlassian",
            "https://repo.spring.io/milestone" to "Spring Milestone",
            "https://repo.clojars.org" to "Clojars",
            "https://repo.eclipse.org/content/groups/releases" to "Eclipse",
            "https://repository.jboss.org/nexus/repository/releases" to "JBoss",
            "https://maven.scijava.org/content/groups/public" to "SciJava"
        )

        private val DEFAULT_REPOS: String
            get() = Gson().toJson(DEFAULT_REPO_LIST.map { (url, name) -> mapOf("url" to url, "name" to name) })

        /** Repositories of older defaults that are gone, need a login, or only redirect to Maven Central. */
        private val DEAD_REPOS = setOf(
            "https://repo.hortonworks.com/content/repositories/releases",
            "https://repo.spring.io/plugins-release",
            "https://repo.spring.io/libs-milestone",
            "https://jcenter.bintray.com",
            "https://oss.sonatype.org/content/repositories/releases",
            "https://maven.atlassian.com/content/repositories/atlassian-public",
            "https://maven.pkg.jetbrains.space/public/p/compose/dev/maven",
            "https://maven.pkg.jetbrains.space/kotlin/p/kotlin/dev"
        )

        /**
         * Repositories added once to an existing repositories.json (made before they were part of the defaults);
         * if the user removes them later they aren't added again.
         */
        private val ADDED_REPOS = DEFAULT_REPO_LIST
        private const val ADDED_REPOS_MARKER = ".repositories_v3"

        /**
         * The resolver library's own repositories (Maven Central, Google, JitPack, Sonatype snapshots). The library
         * keeps one global list: every DependencyResolver used to append repositories.json to it again, so each
         * download searched the same (and dead) repositories more and more times.
         */
        private val BUILT_IN_REPOS: List<Repository> by lazy { repositories.toList() }

        private fun normalizeUrl(url: String) = url.trim().trimEnd('/').lowercase()

        private fun repositoriesJsonPath(): Path = Paths.get(SketchwarePaths.getRootPath(), "libs", "repositories.json")

        /** repositories.json (created with the defaults; old files get the new defaults once, dead ones removed). */
        @Synchronized
        private fun loadConfiguredRepositories(): ArrayList<HashMap<String, Any>> {
            val repositoriesJson = repositoriesJsonPath()
            if (Files.notExists(repositoriesJson)) {
                Files.createDirectories(repositoriesJson.parent)
                repositoriesJson.writeText(DEFAULT_REPOS)
                runCatching { repositoriesJson.parent.resolve(ADDED_REPOS_MARKER).writeText("1") }
            }
            val configuredRepositories: ArrayList<HashMap<String, Any>> =
                runCatching<ArrayList<HashMap<String, Any>>?> {
                    Gson().fromJson(repositoriesJson.readText(), Helper.TYPE_MAP_LIST)
                }.getOrNull() ?: ArrayList()
            var changed = false
            if (configuredRepositories.none { normalizeUrl(it["url"] as String? ?: "") == normalizeUrl(GOOGLE_MAVEN_URL) }) {
                configuredRepositories.add(0, hashMapOf("url" to GOOGLE_MAVEN_URL, "name" to "Google Maven"))
                changed = true
            }
            val marker = repositoriesJson.parent.resolve(ADDED_REPOS_MARKER)
            if (Files.notExists(marker)) {
                val dead = DEAD_REPOS.map { normalizeUrl(it) }.toSet()
                if (configuredRepositories.removeAll { normalizeUrl(it["url"] as String? ?: "") in dead }) changed = true
                ADDED_REPOS.forEach { (url, name) ->
                    if (configuredRepositories.none { normalizeUrl(it["url"] as String? ?: "") == normalizeUrl(url) }) {
                        configuredRepositories.add(hashMapOf("url" to url, "name" to name))
                        changed = true
                    }
                }
                runCatching { marker.writeText("1") }
            }
            if (changed) repositoriesJson.writeText(Gson().toJson(configuredRepositories))
            return configuredRepositories
        }

        /**
         * Adds repositories (e.g. the `maven { url … }` of an imported project's Gradle files) to repositories.json,
         * so its libraries are searched there too.
         *
         * @return the URLs that were added (the others were already there)
         */
        @JvmStatic
        fun addRepositories(urls: List<String>): List<String> = synchronized(DependencyResolver::class.java) {
            val added = ArrayList<String>()
            runCatching {
                val configured = loadConfiguredRepositories()
                val known = configured.map { normalizeUrl(it["url"] as String? ?: "") }.toMutableSet()
                known.addAll(BUILT_IN_REPOS.map { normalizeUrl(it.getURL()) })
                for (raw in urls) {
                    val url = raw.trim().trimEnd('/')
                    if (!url.startsWith("https://") && !url.startsWith("http://")) continue
                    if (normalizeUrl(url) in DEAD_REPOS.map { normalizeUrl(it) }) continue
                    if (known.add(normalizeUrl(url))) {
                        configured.add(hashMapOf("url" to url, "name" to url.substringAfter("://").substringBefore('/')))
                        added.add(url)
                    }
                }
                if (added.isNotEmpty()) repositoriesJsonPath().writeText(Gson().toJson(configured))
            }
            added
        }

        /** Number of repositories libraries are searched in. */
        @JvmStatic
        fun repositoryCount(): Int = runCatching {
            val urls = loadConfiguredRepositories().map { normalizeUrl(it["url"] as String? ?: "") }.toMutableSet()
            urls.addAll(BUILT_IN_REPOS.map { normalizeUrl(it.getURL()) })
            urls.size
        }.getOrDefault(0)

        /** repositories.json content last applied to the library's list (null = not applied yet). */
        @Volatile
        private var appliedRepositories: String? = null
    }

    private val downloadPath: String =
        SketchwarePaths.getRootPath() + "/libs/local_libs"

    init {
        applyRepositories(loadConfiguredRepositories())
    }

    /** The library's repositories first, then the configured ones; each URL only once. */
    private fun applyRepositories(configuredRepositories: List<Map<String, Any>>) = synchronized(DependencyResolver::class.java) {
        val key = configuredRepositories.joinToString("\n") { (it["url"] as String? ?: "") + " " + (it["name"] as String? ?: "") }
        if (key == appliedRepositories) return@synchronized
        val builtIns = BUILT_IN_REPOS
        val list = ArrayList<Repository>(builtIns)
        val seenUrls = builtIns.map { normalizeUrl(it.getURL()) }.toMutableSet()
        configuredRepositories.forEach {
            val url: String? = it["url"] as String?
            if (url != null && url.isNotBlank() && seenUrls.add(normalizeUrl(url))) {
                list.add(object : Repository {
                    override fun getName(): String {
                        return it["name"] as String? ?: url
                    }

                    override fun getURL(): String {
                        return if (url.endsWith("/")) {
                            url.substringBeforeLast("/")
                        } else {
                            url
                        }
                    }
                })
            }
        }
        repositories.clear()
        repositories.addAll(list)
        appliedRepositories = key
    }

    open class DependencyResolverCallback : EventReciever() {
        override fun artifactFound(artifact: Artifact) {}
        override fun onArtifactNotFound(artifact: Artifact) {}
        override fun onFetchingLatestVersion(artifact: Artifact) {}
        override fun onFetchedLatestVersion(artifact: Artifact, version: String) {}
        override fun onResolving(artifact: Artifact, dependency: Artifact) {}
        override fun onResolutionComplete(artifact: Artifact) {}
        override fun onSkippingResolution(artifact: Artifact) {}
        override fun onVersionNotFound(artifact: Artifact) {}
        override fun onDependenciesNotFound(artifact: Artifact) {}
        override fun onInvalidScope(artifact: Artifact, scope: String) {}
        override fun onInvalidPOM(artifact: Artifact) {}
        override fun onDownloadStart(artifact: Artifact) {}
        override fun onDownloadEnd(artifact: Artifact) {}
        override fun onDownloadError(artifact: Artifact, error: Throwable) {}
        open fun unzipping(artifact: Artifact) {}
        open fun dexing(artifact: Artifact) {}
        open fun onTaskCompleted(artifacts: List<String>) {}
        open fun dexingFailed(artifact: Artifact, e: Exception) {}
        open fun invalidPackaging(artifact: Artifact) {}
        open fun onResolutionError(error: Exception) {}
    }

    fun resolveDependency(callback: DependencyResolverCallback) = runBlocking {
        eventReciever = callback
        val dependency = try {
            getArtifact(groupId, artifactId, version)
        } catch (error: Exception) {
            callback.onResolutionError(error)
            return@runBlocking
        } ?: return@runBlocking

        if (dependency.extension != "jar" && dependency.extension != "aar") {
            callback.invalidPackaging(dependency)
            return@runBlocking
        }

        val libraryJars = listOf(
            BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH.toPath()
                .resolve("core-lambda-stubs.jar"), Paths.get(
                buildSettings.getValue(
                    BuildSettings.SETTING_ANDROID_JAR_PATH,
                    BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH.resolve("android.jar").absolutePath
                )
            )
        )
        val dependencyClasspath = mutableListOf<Path>()

        val classpath = buildSettings.getValue(BuildSettings.SETTING_CLASSPATH, "")

        classpath.split(":").forEach {
            if (it.isEmpty()) return@forEach
            dependencyClasspath.add(Paths.get(it))
        }

        val mainAlreadyPrepared = isPrepared(dependency)
        if (mainAlreadyPrepared) {
            // downloaded and dexed before (same version and minSdk): nothing to download again
            callback.onResolutionComplete(dependency)
        } else {
        dependency.downloadTo(
            File(downloadPath + "/${dirName(dependency)}/classes.${dependency.extension}")
                .apply {
                    parentFile?.mkdirs()
                }
        )

        if (dependency.extension == "aar") {
            callback.unzipping(dependency)
            unzip(
                Paths.get(
                    downloadPath,
                    "${dirName(dependency)}",
                    "classes.aar"
                )
            )
            Files.delete(
                Paths.get(
                    downloadPath,
                    "${dirName(dependency)}",
                    "classes.aar"
                )
            )
            val packageName = findPackageName(
                Paths.get(downloadPath, "${dirName(dependency)}")
                    .toAbsolutePath().toString(),
                dependency.groupId
            )
            Paths.get(downloadPath, "${dirName(dependency)}", "config")
                .writeText(packageName)
        }

        val jar = Paths.get(
            downloadPath,
            "${dirName(dependency)}",
            "classes.jar"
        )

        callback.dexing(dependency)
        try {
            compileJar(jar, dependencyClasspath, libraryJars)
            callback.onResolutionComplete(dependency)
        } catch (e: Exception) {
            callback.dexingFailed(dependency, e)
        }
        }

        if (skipDependencies) {
            callback.onSkippingResolution(dependency)
            callback.onTaskCompleted(listOf("${dirName(dependency)}"))
            return@runBlocking
        }
        dependency.resolveDependencyTree()
        val prepared = HashSet<String>()

        dependency.getAllDependencies().forEach { dep ->
            println("Resolving dependency: ${dep.artifactId} v${dep.version}")
            if (dep.extension != "jar" && dep.extension != "aar") {
                callback.invalidPackaging(dep)
                return@forEach
            }

            if (dep.version.isEmpty()) {
                callback.onVersionNotFound(dep)
                return@forEach
            }

            if (isPrepared(dep)) {
                // downloaded and dexed before: only needed on the classpath of the others
                prepared.add(dirName(dep))
                dependencyClasspath.add(Paths.get(downloadPath, dirName(dep), "classes.jar"))
                return@forEach
            }

            val path = Paths.get(
                downloadPath,
                "${dirName(dep)}",
                "classes.${dep.extension}"
            )

            Files.createDirectories(path.parent)

            dep.downloadTo(File(path.toString()))

            if (dep.extension == "aar") {
                callback.unzipping(dep)
                unzip(path)
                Files.delete(path)
                val packageName =
                    findPackageName(path.parent.toAbsolutePath().toString(), dep.groupId)
                path.parent.resolve("config").writeText(packageName)
            }

            val jar = if (dep.extension == "jar") path else Paths.get(
                downloadPath, "${dirName(dep)}", "classes.jar"
            )
            if (Files.notExists(jar)) {
                callback.onDependenciesNotFound(dep)
                return@forEach
            }

            dependencyClasspath.add(jar)
        }

        dependency.getAllDependencies().forEach { dep ->
            val jar = Paths.get(downloadPath, "${dirName(dep)}", "classes.jar")
            if (prepared.contains(dirName(dep))) {
                callback.onResolutionComplete(dep)
                return@forEach
            }

            callback.dexing(dep)
            try {
                compileJar(
                    jar, dependencyClasspath.toMutableList().apply { remove(jar) }, libraryJars
                )
                callback.onResolutionComplete(dep)
            } catch (e: Exception) {
                callback.dexingFailed(dep, e)
                return@forEach
            }
        }

        callback.onTaskCompleted(
            // dirName, not the bare name: downloads/compilation write into -api<min> dirs
            // since the DEX cache split; the completion callback must name the same dirs.
            dependency.getAllDependencies().map { dirName(it) })
    }

    /** Whether the artifact was already downloaded and dexed into its directory (classes.jar + classes.dex). */
    private fun isPrepared(dep: Artifact): Boolean {
        val dir = Paths.get(downloadPath, dirName(dep))
        return Files.isRegularFile(dir.resolve("classes.jar")) && Files.isRegularFile(dir.resolve("classes.dex"))
                && Files.size(dir.resolve("classes.dex")) > 0
    }

    private fun findPackageName(path: String, defaultValue: String): String {
        val manifest =
            File(path).walk().filter { it.isFile && it.name == "AndroidManifest.xml" }.firstOrNull()
        val content = manifest?.readText() ?: return defaultValue
        val p = Pattern.compile("<manifest.*package=\"(.*?)\"", Pattern.DOTALL)
        val m = p.matcher(content)
        if (m.find()) {
            return m.group(1)!!
        }

        return defaultValue
    }

    /**
     * Per-project directory name for a resolved artifact. The compiled classes.dex is
     * desugared for [minApiLevel] (the consuming project's minSdk), so the level must be
     * part of the cache path: otherwise a project with a higher minSdk overwrites the
     * DEX a lower-minSdk project still builds against (stale output = runtime crashes
     * on old devices).
     */
    private fun dirName(dep: Artifact) = "${dep.artifactId}-v${dep.version}-api$minApiLevel"

    private fun unzip(path: Path) {
        val zipFile = ZipFile(path.toFile())
        zipFile.use { zip ->
            zip.entries().asSequence().forEach { entry ->
                val entryDestination = path.parent.resolve(entry.name)
                if (entry.isDirectory) {
                    Files.createDirectories(entryDestination)
                } else {
                    Files.createDirectories(entryDestination.parent)
                    zip.getInputStream(entry).use { input ->
                        Files.newOutputStream(entryDestination).use { output ->
                            input.copyTo(output)
                        }
                    }
                }
            }
        }
    }

    private fun compileJar(jarFile: Path, jars: List<Path>, libraryJars: List<Path>) {
        Files.createDirectories(jarFile.parent)
        D8.run(
            D8Command.builder().setIntermediate(true).setMode(CompilationMode.RELEASE)
                .setMinApiLevel(minApiLevel)
                .addProgramFiles(jarFile).addLibraryFiles(libraryJars).addClasspathFiles(jars)
                .setOutput(jarFile.parent, OutputMode.DexIndexed).build()
        )
    }
}
