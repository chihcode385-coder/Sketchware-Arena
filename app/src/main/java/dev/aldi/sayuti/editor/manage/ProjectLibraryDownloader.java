package dev.aldi.sayuti.editor.manage;

import static dev.aldi.sayuti.editor.manage.LocalLibrariesUtil.createLibraryMap;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;


import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import mod.hey.studios.build.BuildSettings;
import mod.hey.studios.project.ProjectSettings;
import mod.hey.studios.util.Helper;
import mod.jbk.build.BuiltInLibraries;
import mod.pranav.dependency.resolver.DependencyResolver;
import pro.sketchware.libraries.resolver.LibraryInstaller;
import pro.sketchware.libraries.resolver.LibraryResolver;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Downloads the libraries of an imported / restored project the way the Library Manager does
 * ({@link LibraryDownloaderDialogFragment}): {@link DependencyResolver} downloads the artifact and its dependencies from
 * the Maven repositories into {@code libs/local_libs}, dexes them for the project's minSdk, and they are enabled in the
 * project's {@code local_library} list (Local libraries page).
 * <ul>
 *     <li>Android project import: the {@code implementation} / {@code api} dependencies of build.gradle(.kts),
 *     including version catalogs ({@code libs.versions.toml}) and version variables;</li>
 *     <li>backup restore: the local libraries of the project that aren't on this device (a backup without its local
 *     libraries), downloaded again by their Maven coordinate.</li>
 * </ul>
 * Runs on the calling (background) thread.
 */
public final class ProjectLibraryDownloader {

    public interface Logger {
        void log(String message);
    }

    /** A Maven artifact: group:artifact:version. */
    public static final class Coordinate {
        public final String group, artifact, version;

        public Coordinate(String group, String artifact, String version) {
            this.group = group;
            this.artifact = artifact;
            this.version = version;
        }

        @NonNull
        @Override
        public String toString() {
            return group + ":" + artifact + ":" + version;
        }
    }

    /** Built into Sketchware with AppCompat / Material (the project already has them): not downloaded. */
    private static final Set<String> BUILT_IN_GROUPS = Set.of(
            "androidx.appcompat", "com.google.android.material", "androidx.coordinatorlayout", "androidx.core",
            "androidx.activity", "androidx.fragment", "androidx.lifecycle", "androidx.annotation", "androidx.collection",
            "androidx.savedstate", "androidx.vectordrawable", "androidx.customview", "androidx.drawerlayout",
            "androidx.recyclerview", "androidx.viewpager", "androidx.viewpager2", "androidx.cardview", "androidx.transition",
            "androidx.constraintlayout", "androidx.dynamicanimation", "androidx.interpolator", "androidx.emoji2",
            "androidx.cursoradapter", "androidx.loader", "androidx.versionedparcelable", "androidx.arch.core",
            "androidx.tracing", "androidx.startup", "androidx.multidex", "androidx.legacy", "androidx.profileinstaller",
            "androidx.concurrent", "androidx.documentfile", "androidx.localbroadcastmanager", "androidx.swiperefreshlayout",
            "androidx.slidingpanelayout", "androidx.asynclayoutinflater", "androidx.exifinterface", "androidx.print",
            "androidx.resourceinspection", "androidx.navigationevent", "org.jetbrains.kotlin", "org.jetbrains.kotlinx", "org.jetbrains", "org.jspecify",
            "junit", "androidx.test", "androidx.test.ext", "androidx.test.espresso", "org.robolectric", "org.mockito");

    private static final Pattern COORDINATE = Pattern.compile("([\\w.\\-]+):([\\w.\\-]+):([\\w.\\-+\\[\\](),$\\{\\}]+)");
    private static final Pattern MAP_NOTATION = Pattern.compile(
            "group\\s*[:=]\\s*([\\w.\\-]+)\\s*,\\s*name\\s*[:=]\\s*([\\w.\\-]+)\\s*,\\s*version\\s*[:=]\\s*([\\w.\\-+$\\{\\}]+)");

    private ProjectLibraryDownloader() {
    }

    // ------------------------------------------------------------------ Gradle (Android project import)

    /** maven { url "x" } / maven { url = uri("x") } / maven("x") / maven(url = "x") / maven { setUrl("x") } */
    private static final Pattern GRADLE_MAVEN_REPO = Pattern.compile(
            "maven\\s*(?:\\(\\s*(?:url\\s*=\\s*)?(?:uri\\s*\\(\\s*)?[\"']([^\"']+)[\"']"
                    + "|\\{[^}]*?(?:url|setUrl)\\s*(?:=\\s*)?\\(?\\s*(?:uri\\s*\\(\\s*)?[\"']([^\"']+)[\"'])");

    /**
     * The Maven repositories an Android project declares (settings.gradle / build.gradle of the project and the
     * module, Groovy or Kotlin DSL) are added to the repositories libraries are searched in.
     *
     * @return the repositories that were new
     */
    public static List<String> addGradleRepositories(File projectRoot, File moduleDir, Logger logger) {
        Set<String> urls = gradleRepositoryUrls(projectRoot, moduleDir);
        if (urls.isEmpty()) return new ArrayList<>();
        try {
            List<String> added = DependencyResolver.addRepositories(new ArrayList<>(urls));
            for (String url : added) logger.log("Maven repository of the project added: " + url);
            return added;
        } catch (Throwable t) {
            logger.log("! Couldn't add the project's Maven repositories: " + t.getMessage());
            return new ArrayList<>();
        }
    }

    /** The maven { url } repositories of the project's settings / build scripts. */
    static Set<String> gradleRepositoryUrls(File projectRoot, File moduleDir) {
        Set<String> urls = new LinkedHashSet<>();
        List<File> scripts = new ArrayList<>();
        for (String name : new String[]{"settings.gradle", "settings.gradle.kts", "build.gradle", "build.gradle.kts"}) {
            if (projectRoot != null) scripts.add(new File(projectRoot, name));
            if (moduleDir != null && !moduleDir.equals(projectRoot)) scripts.add(new File(moduleDir, name));
        }
        for (File script : scripts) {
            if (!script.isFile()) continue;
            try {
                String text = new String(Files.readAllBytes(script.toPath()), StandardCharsets.UTF_8)
                        .replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("(?m)^\\s*//.*$", "");
                Matcher m = GRADLE_MAVEN_REPO.matcher(text);
                while (m.find()) {
                    String url = m.group(1) != null ? m.group(1) : m.group(2);
                    if (url != null && !url.contains("$") && url.matches("https?://.+")) urls.add(url.trim());
                }
            } catch (IOException ignored) {
            }
        }
        return urls;
    }

    /**
     * Maven coordinates of the dependencies the project scanner found ("implementation com.x:y:1.0",
     * "api libs.some.alias", "implementation group: x, name: y, version: z"). Built-in libraries, test libraries and
     * dependencies without a version (BOM) are left out with a log line.
     */
    public static List<Coordinate> fromGradle(List<String> dependencies, File projectRoot, File moduleDir, Logger logger) {
        Map<String, String> variables = gradleVariables(projectRoot, moduleDir);
        Catalog catalog = Catalog.read(new File(projectRoot, "gradle/libs.versions.toml"));
        Map<String, Coordinate> out = new LinkedHashMap<>();
        /* platform(...) BOMs first: they give the versions of the versionless dependencies */
        Map<String, String> bom = new HashMap<>();
        List<String> repositories = null;
        for (String dependency : dependencies) {
            String d = dependency.trim();
            if (!d.startsWith("platform ")) continue;
            String value = d.substring("platform ".length()).trim();
            List<String> raw = new ArrayList<>();
            if (value.startsWith("libs.")) raw.addAll(catalog.resolve(value.replaceAll("[)\\s{].*$", "")));
            else raw.add(value);
            for (String r : raw) {
                Coordinate c = parse(r, variables);
                if (c == null) {
                    logger.log("BOM without a version skipped: " + r);
                    continue;
                }
                if (repositories == null) repositories = new ArrayList<>(gradleRepositoryUrls(projectRoot, moduleDir));
                Map<String, String> versions = pro.sketchware.importer.GradleBom.fetch(c.group, c.artifact, c.version,
                        repositories, logger::log);
                if (!versions.isEmpty()) logger.log("BOM " + c + ": versions of " + versions.size() + " libraries");
                for (Map.Entry<String, String> e : versions.entrySet()) bom.putIfAbsent(e.getKey(), e.getValue());
            }
        }
        boolean compose = false;
        for (String dependency : dependencies) {
            if (dependency.trim().startsWith("platform ")) continue;
            String d = dependency.trim();
            int space = d.indexOf(' ');
            if (space < 0) continue;
            String configuration = d.substring(0, space);
            String value = d.substring(space + 1).trim();
            if (!configuration.equals("implementation") && !configuration.equals("api")) {
                logger.log("Library skipped (" + configuration + "): " + value);
                continue;
            }
            List<String> raw = new ArrayList<>();
            if (value.startsWith("libs.")) {
                List<String> fromCatalog = catalog.resolve(value.replaceAll("[)\\s{].*$", ""));
                if (fromCatalog.isEmpty()) {
                    logger.log("Library not found in gradle/libs.versions.toml: " + value);
                    continue;
                }
                raw.addAll(fromCatalog);
            } else {
                Matcher map = MAP_NOTATION.matcher(value);
                if (map.find()) {
                    raw.add(map.group(1) + ":" + map.group(2) + ":" + map.group(3));
                } else {
                    raw.add(value);
                }
            }
            for (String r : raw) {
                String withVersion = withBomVersion(r, bom);
                Coordinate c = parse(withVersion, variables);
                if (c == null) {
                    logger.log("Library without a version (BOM / dynamic), add it from Local libraries: " + r);
                    continue;
                }
                if (c.group.startsWith("androidx.compose.")) {
                    compose = true;
                    c = composeCoordinate(c, bom);
                }
                if (isBuiltIn(c)) {
                    logger.log("Library built into Sketchware: " + c);
                    continue;
                }
                out.putIfAbsent(c.group + ":" + c.artifact, c);
            }
        }
        List<Coordinate> result = new ArrayList<>(out.values());
        return compose ? withCompose(result) : result;
    }

    /** "group:artifact" → "group:artifact:version" when a BOM manages it; anything else unchanged. */
    static String withBomVersion(String raw, Map<String, String> bom) {
        if (bom.isEmpty()) return raw;
        String value = raw.replace("\"", "").replace("'", "").trim();
        int at = value.indexOf('@');
        String suffix = "";
        if (at > 0) {
            suffix = value.substring(at);
            value = value.substring(0, at);
        }
        String[] parts = value.split(":");
        if (parts.length == 2) {
            String version = bom.get(parts[0] + ":" + parts[1]);
            if (version != null) return parts[0] + ":" + parts[1] + ":" + version + suffix;
        }
        return raw;
    }

    /** Groups released together with Compose UI (same version as ComposeSupport.COMPOSE_VERSION). */
    private static final Set<String> COMPOSE_LOCKSTEP_GROUPS = Set.of("androidx.compose.runtime", "androidx.compose.ui",
            "androidx.compose.foundation", "androidx.compose.animation", "androidx.compose.material");

    /**
     * Compose libraries of an imported project get the versions the built-in builder's Compose compiler plugin is set
     * up for (mixed versions of the same Compose library would end up twice in the app), and the Android artifact of
     * Kotlin Multiplatform libraries ("ui" → "ui-android", like ComposeSupport).
     */
    static Coordinate composeCoordinate(Coordinate c, Map<String, String> bom) {
        String artifact = c.artifact;
        String version = c.version;
        if (COMPOSE_LOCKSTEP_GROUPS.contains(c.group) && !artifact.startsWith("material-icons")) {
            version = pro.sketchware.compose.ComposeSupport.COMPOSE_VERSION;
        } else if (c.group.equals("androidx.compose.material3") && (artifact.equals("material3")
                || artifact.equals("material3-android") || artifact.startsWith("material3-window-size-class"))) {
            version = pro.sketchware.compose.ComposeSupport.MATERIAL3_VERSION;
        }
        if (!artifact.endsWith("-android")) {
            boolean kmp = bom.containsKey(c.group + ":" + artifact + "-android");
            if (!kmp) {
                for (Coordinate known : pro.sketchware.compose.ComposeSupport.libraries()) {
                    if (known.group.equals(c.group) && known.artifact.equals(artifact + "-android")) {
                        kmp = true;
                        break;
                    }
                }
            }
            if (kmp) artifact = artifact + "-android";
        }
        return new Coordinate(c.group, artifact, version);
    }

    /** The libraries plus Sketchware's Compose set (ComposeSupport.libraries()), each library once. */
    public static List<Coordinate> withCompose(List<Coordinate> libraries) {
        Map<String, Coordinate> out = new LinkedHashMap<>();
        for (Coordinate c : pro.sketchware.compose.ComposeSupport.libraries()) out.put(c.group + ":" + c.artifact, c);
        for (Coordinate c : libraries) {
            String key = c.group + ":" + c.artifact;
            String alt = c.artifact.endsWith("-android") ? null : key + "-android";
            if (out.containsKey(key) || (alt != null && out.containsKey(alt))) continue;
            out.put(key, c);
        }
        return new ArrayList<>(out.values());
    }

    /** group:artifact:version (with $variables resolved, "@aar" removed), or null if it has no fixed version. */
    static Coordinate parse(String raw, Map<String, String> variables) {
        String value = raw.replace("\"", "").replace("'", "").trim();
        int at = value.indexOf('@');
        if (at > 0) value = value.substring(0, at);
        Matcher m = COORDINATE.matcher(value);
        if (!m.find()) return null;
        String version = m.group(3);
        Matcher variable = Pattern.compile("\\$\\{?([\\w.]+)\\}?").matcher(version);
        StringBuffer resolved = new StringBuffer();
        while (variable.find()) {
            String name = variable.group(1);
            if (name.startsWith("rootProject.ext.")) name = name.substring("rootProject.ext.".length());
            if (name.startsWith("ext.")) name = name.substring(4);
            String v = variables.get(name);
            if (v == null) return null;
            variable.appendReplacement(resolved, Matcher.quoteReplacement(v));
        }
        variable.appendTail(resolved);
        version = resolved.toString().replaceAll("[)\\s].*$", "");
        if (version.isEmpty() || version.contains("+") || version.contains("[") || version.contains("(")
                || version.contains("$") || version.equalsIgnoreCase("latest.release")) {
            return null;
        }
        return new Coordinate(m.group(1), m.group(2), version);
    }

    /** Built in, except the Compose artifacts of built-in groups (activity-compose, lifecycle-*-compose, ...). */
    static boolean isBuiltIn(Coordinate c) {
        if (c.artifact.contains("compose")) return false;
        return isBuiltIn(c.group);
    }

    static boolean isBuiltIn(String group) {
        if (BUILT_IN_GROUPS.contains(group)) return true;
        for (String g : BUILT_IN_GROUPS) {
            if (group.startsWith(g + ".") && g.startsWith("androidx.")) return true;
        }
        return false;
    }

    /** ext / def / val version variables of the build scripts and gradle.properties. */
    private static Map<String, String> gradleVariables(File projectRoot, File moduleDir) {
        Map<String, String> vars = new HashMap<>();
        Pattern assignment = Pattern.compile("(?m)(?:^|[\\s,{(])(?:ext\\.|def\\s+|val\\s+|var\\s+|set\\(\\s*[\"'])?([A-Za-z_][\\w.]*)[\"']?\\s*[=,]\\s*[\"']([\\w.\\-]+)[\"']");
        for (File dir : new File[]{projectRoot, moduleDir}) {
            if (dir == null) continue;
            for (String name : new String[]{"build.gradle", "build.gradle.kts"}) {
                String text = readText(new File(dir, name));
                if (text.isEmpty()) continue;
                Matcher m = assignment.matcher(text);
                while (m.find()) vars.putIfAbsent(m.group(1), m.group(2));
            }
            File properties = new File(dir, "gradle.properties");
            if (properties.isFile()) {
                Properties p = new Properties();
                try (InputStream in = Files.newInputStream(properties.toPath())) {
                    p.load(in);
                    for (String key : p.stringPropertyNames()) vars.putIfAbsent(key, p.getProperty(key).trim());
                } catch (IOException ignored) {
                }
            }
        }
        return vars;
    }

    /** gradle/libs.versions.toml: [versions], [libraries], [bundles]. */
    private static final class Catalog {
        final Map<String, String> versions = new HashMap<>();
        final Map<String, String> libraries = new HashMap<>();
        final Map<String, List<String>> bundles = new HashMap<>();

        static Catalog read(File toml) {
            Catalog c = new Catalog();
            String text = readText(toml);
            if (text.isEmpty()) return c;
            String section = "";
            /* bundles may span lines: join the lines of a [ ... ] value */
            StringBuilder pending = null;
            String pendingKey = null;
            for (String line : text.split("\n")) {
                String l = line.replaceAll("#.*$", "").trim();
                if (pending != null) {
                    pending.append(' ').append(l);
                    if (l.contains("]")) {
                        c.bundles.put(normalize(pendingKey), names(pending.toString()));
                        pending = null;
                    }
                    continue;
                }
                if (l.isEmpty()) continue;
                if (l.startsWith("[") && l.endsWith("]")) {
                    section = l.substring(1, l.length() - 1).trim();
                    continue;
                }
                int eq = l.indexOf('=');
                if (eq < 0) continue;
                String key = l.substring(0, eq).trim().replace("\"", "");
                String value = l.substring(eq + 1).trim();
                switch (section) {
                    case "versions" -> {
                        Matcher m = Pattern.compile("^[\"']([^\"']+)[\"']").matcher(value);
                        Matcher strict = Pattern.compile("(?:strictly|require|prefer)\\s*=\\s*[\"']([^\"']+)[\"']").matcher(value);
                        if (m.find()) c.versions.put(key, m.group(1));
                        else if (strict.find()) c.versions.put(key, strict.group(1));
                    }
                    case "libraries" -> c.libraries.put(normalize(key), value);
                    case "bundles" -> {
                        if (value.contains("]")) {
                            c.bundles.put(normalize(key), names(value));
                        } else {
                            pending = new StringBuilder(value);
                            pendingKey = key;
                        }
                    }
                    default -> {
                    }
                }
            }
            return c;
        }

        private static List<String> names(String array) {
            List<String> out = new ArrayList<>();
            Matcher m = Pattern.compile("[\"']([^\"']+)[\"']").matcher(array);
            while (m.find()) out.add(normalize(m.group(1)));
            return out;
        }

        private static String normalize(String alias) {
            return alias.trim().toLowerCase(Locale.ROOT).replace('-', '.').replace('_', '.');
        }

        /** "libs.androidx.core.ktx" / "libs.bundles.ui" → "group:artifact:version" entries. */
        List<String> resolve(String reference) {
            String alias = normalize(reference.substring("libs.".length()));
            List<String> out = new ArrayList<>();
            if (alias.startsWith("bundles.")) {
                for (String name : bundles.getOrDefault(alias.substring("bundles.".length()), List.of())) {
                    String lib = library(name);
                    if (lib != null) out.add(lib);
                }
                return out;
            }
            String lib = library(alias);
            if (lib != null) out.add(lib);
            return out;
        }

        private String library(String alias) {
            String value = libraries.get(alias);
            if (value == null) return null;
            if (value.startsWith("\"") || value.startsWith("'")) return value.replace("\"", "").replace("'", "").trim();
            String module = field(value, "module");
            String group = field(value, "group");
            String name = field(value, "name");
            if (module != null && module.contains(":")) {
                group = module.substring(0, module.indexOf(':'));
                name = module.substring(module.indexOf(':') + 1);
            }
            if (group == null || name == null) return null;
            String version = field(value, "version");
            String ref = field(value, "version.ref");
            if (ref == null) {
                Matcher m = Pattern.compile("version\\s*=\\s*\\{\\s*ref\\s*=\\s*[\"']([^\"']+)[\"']").matcher(value);
                if (m.find()) ref = m.group(1);
            }
            if (ref != null) version = versions.get(ref);
            if (version == null) return group + ":" + name;
            return group + ":" + name + ":" + version;
        }

        private static String field(String table, String name) {
            Matcher m = Pattern.compile("(?:^|[{,\\s])" + Pattern.quote(name) + "\\s*=\\s*[\"']([^\"']+)[\"']").matcher(table);
            return m.find() ? m.group(1) : null;
        }
    }

    // ------------------------------------------------------------------ download (like the Library Manager)

    /**
     * Downloads the libraries with their dependencies and enables them in the project's local library list.
     * Returns how many libraries were added to the project.
     */
    public static int downloadAndEnable(String scId, List<Coordinate> coordinates, Logger logger) {
        if (coordinates.isEmpty()) return 0;
        BuildSettings buildSettings = new BuildSettings(scId);
        int minSdk = 21;
        try {
            minSdk = new ProjectSettings(scId).getMinSdkVersion();
        } catch (Throwable ignored) {
        }
        try {
            BuiltInLibraries.maybeExtractAndroidJar();
            BuiltInLibraries.maybeExtractCoreLambdaStubsJar();
        } catch (Throwable t) {
            logger.log("! Couldn't extract android.jar: " + t.getMessage());
        }
        try {
            int repositories = DependencyResolver.repositoryCount();
            if (repositories > 0) logger.log("Searching " + repositories + " Maven repositories");
        } catch (Throwable ignored) {
        }
        int added = 0;
        Set<String> done = new java.util.HashSet<>();
        for (Coordinate c : coordinates) {
            if (!done.add(c.toString())) continue; // the same library twice: once
            /* Sketchware Arena: a library that is already there isn't downloaded again */
            String inProject = inProject(scId, c);
            if (inProject != null) {
                logger.log("✓ " + c + ": already in the project (" + inProject + "), not downloaded again");
                continue;
            }
            Downloaded cached = cachedDownload(c, minSdk);
            if (cached != null) {
                logger.log("✓ " + c + ": downloaded before (" + cached.names.size() + " local libraries), added without downloading");
                if (!cached.upgradedBuiltIns.isEmpty()) {
                    mod.jbk.editor.manage.library.ExcludeBuiltInLibrariesActivity.excludeLibraries(scId, cached.upgradedBuiltIns);
                }
                added += enable(scId, cached.names, c.toString());
                continue;
            }
            LibraryInstaller.Result result = download(c, buildSettings, minSdk, scId, logger);
            if (result.names.isEmpty()) continue;
            if (result.failed.isEmpty()) rememberDownload(c, minSdk, result.names, result.upgradedBuiltIns);
            added += LibraryInstaller.enable(LocalLibrariesUtil.getLocalLibFile(scId).getAbsolutePath(), result, c.toString());
        }
        return added;
    }

    // ------------------------------------------------------------------ Sketchware Arena: no second download

    /**
     * The version the project already has of the library (the same or a newer one, downloaded by coordinate and still
     * in libs/local_libs), or null.
     */
    @Nullable
    private static String inProject(String scId, Coordinate c) {
        try {
            String[] existing = LibraryInstaller.projectLibraries(LocalLibrariesUtil.getLocalLibFile(scId).getAbsolutePath())
                    .get(c.group + ":" + c.artifact);
            if (existing == null || !hasContent(new File(LibraryInstaller.localLibsDir(), existing[1]))) return null;
            return pro.sketchware.libraries.resolver.MavenVersion.compare(existing[0], c.version) >= 0 ? existing[0] : null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean hasContent(File dir) {
        String[] list = dir.list();
        return list != null && list.length > 0;
    }

    private static final class Downloaded {
        final List<String> names = new ArrayList<>();
        final Set<String> upgradedBuiltIns = new LinkedHashSet<>();
    }

    private static File downloadsFile() {
        return new File(LibraryInstaller.localLibsDir(), ".downloads.properties");
    }

    private static synchronized Properties readDownloads() {
        Properties p = new Properties();
        File file = downloadsFile();
        if (file.isFile()) {
            try (java.io.FileInputStream in = new java.io.FileInputStream(file)) {
                p.load(in);
            } catch (Exception ignored) {
            }
        }
        return p;
    }

    /**
     * The local libraries an earlier download of this coordinate (with its dependencies) made, if they are all still
     * there. A download for a lower minSdk works too (its DEX runs on newer Android versions).
     */
    @Nullable
    private static Downloaded cachedDownload(Coordinate c, int minSdk) {
        Properties p = readDownloads();
        for (int api = minSdk; api >= 1; api--) {
            String value = p.getProperty("checked-v2:" + c + "@" + api);
            if (value == null) continue;
            String[] parts = value.split("\\|", -1);
            Downloaded d = new Downloaded();
            boolean complete = true;
            for (String name : parts[0].split(",")) {
                if (name.isEmpty()) continue;
                if (!LibraryInstaller.isPrepared(name)) {
                    complete = false;
                    break;
                }
                d.names.add(name);
            }
            if (!complete || d.names.isEmpty()) continue;
            if (parts.length > 1) for (String b : parts[1].split(",")) if (!b.isEmpty()) d.upgradedBuiltIns.add(b);
            return d;
        }
        return null;
    }

    private static synchronized void rememberDownload(Coordinate c, int minSdk, java.util.Collection<String> names,
                                                      java.util.Collection<String> upgradedBuiltIns) {
        if (names == null || names.isEmpty()) return;
        Properties p = readDownloads();
        p.setProperty("checked-v2:" + c + "@" + minSdk, String.join(",", new LinkedHashSet<>(names)) + "|"
                + (upgradedBuiltIns == null ? "" : String.join(",", upgradedBuiltIns)));
        File file = downloadsFile();
        File dir = file.getParentFile();
        if (dir != null && !dir.isDirectory()) //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(file)) {
            p.store(out, "Maven downloads: coordinate@minSdk = local libraries | replaced built-ins");
        } catch (Exception ignored) {
        }
    }

    /**
     * Sketchware Arena: downloads libraries (with their dependencies) into {@code libs/local_libs} without enabling
     * them in a project (used to test custom blocks). Already downloaded libraries are reused.
     *
     * @return the names of the local libraries (folders of {@code libs/local_libs})
     */
    public static final class DownloadReport {
        public final List<String> names = new ArrayList<>();
        public final List<String> failed = new ArrayList<>();
        public final Set<String> unavailable = new java.util.LinkedHashSet<>();
        public boolean complete() { return failed.isEmpty(); }
    }

    /** Checked result for callers that must not silently continue with a partial dependency set. */
    public static DownloadReport downloadOnlyChecked(List<Coordinate> coordinates, Logger logger) {
        DownloadReport report = new DownloadReport();
        if (coordinates.isEmpty()) return report;
        try {
            BuiltInLibraries.maybeExtractAndroidJar();
            BuiltInLibraries.maybeExtractCoreLambdaStubsJar();
        } catch (Throwable ignored) { }
        BuildSettings buildSettings = new BuildSettings("block_test");
        java.util.LinkedHashSet<String> unique = new java.util.LinkedHashSet<>();
        java.util.HashSet<String> done = new java.util.HashSet<>();
        for (Coordinate c : coordinates) {
            if (!done.add(c.toString())) continue;
            Downloaded cached = cachedDownload(c, 21);
            if (cached != null) {
                logger.log("✓ " + c + ": downloaded before, not downloaded again");
                unique.addAll(cached.names);
                continue;
            }
            LibraryInstaller.Result result = download(c, buildSettings, 21, null, logger);
            if (result.failed.isEmpty()) rememberDownload(c, 21, result.names, java.util.Collections.emptyList());
            else {
                report.unavailable.add(c.toString());
                for (String failure : result.failed) {
                    report.failed.add(c + " -> " + failure);
                    logger.log("! " + failure);
                }
            }
            unique.addAll(result.names);
        }
        report.names.addAll(unique);
        return report;
    }

    /** Compatibility entry for project attachment paths; strict block testing uses downloadOnlyChecked. */
    public static List<String> downloadOnly(List<Coordinate> coordinates, Logger logger) {
        return downloadOnlyChecked(coordinates, logger).names;
    }

    /**
     * One library with its dependencies (resolved like Gradle by {@link LibraryResolver}, prepared by
     * {@link LibraryInstaller}). The project's libraries (scId) take part in the version conflicts.
     */
    private static LibraryInstaller.Result download(Coordinate c, BuildSettings buildSettings, int minSdk,
                                                    @Nullable String scId, Logger logger) {
        logger.log("Downloading library " + c + " ...");
        LibraryInstaller.Result empty = new LibraryInstaller.Result();
        try {
            LibraryResolver resolver = new LibraryResolver(line -> logger.log("  " + line.trim()));
            LibraryResolver.Options options = new LibraryResolver.Options();
            options.minSdk = minSdk;
            if (scId != null) {
                options.existing.putAll(LibraryInstaller.projectLibraries(LocalLibrariesUtil.getLocalLibFile(scId).getAbsolutePath()));
                /* like Gradle: a dependency that needs a newer version than Sketchware's built-in one replaces it */
                options.excludedBuiltIns.addAll(mod.jbk.editor.manage.library.ExcludeBuiltInLibrariesActivity.excludedLibraryNames(scId));
                options.upgradeBuiltIns = true;
            }
            LibraryResolver.Resolution resolution = resolver.resolve(
                    List.of(new LibraryResolver.Coord(c.group, c.artifact, c.version, "", "")), options);
            for (String e : resolution.errors) logger.log("! " + e);
            for (String w : resolution.warnings) logger.log("⚠ " + w);
            // Resolver failures (including missing transitives) are not an empty successful install.
            if (resolution.rootFailed() || !resolution.errors.isEmpty()) {
                empty.failed.addAll(resolution.errors);
                if (empty.failed.isEmpty()) empty.failed.add(c + ": dependency resolution failed");
                return empty;
            }
            logger.log("  " + LibraryInstaller.summary(resolution));
            Set<String> announced = new java.util.HashSet<>();
            LibraryInstaller.Result result = LibraryInstaller.install(resolution, buildSettings, new LibraryInstaller.Listener() {
                @Override
                public void state(LibraryResolver.Node node, String state, String message) {
                    if (state.equals("download") && announced.add(node.coordinate())) {
                        logger.log("  ↓ " + node.coordinate() + (node.repoName() == null ? "" : " (" + node.repoName() + ")"));
                    }
                }

                @Override
                public void log(String line) {
                    logger.log(line);
                }
            });
            for (String w : result.warnings) logger.log("⚠ " + w);
            if (scId != null && !result.upgradedBuiltIns.isEmpty()) {
                mod.jbk.editor.manage.library.ExcludeBuiltInLibrariesActivity.excludeLibraries(scId, result.upgradedBuiltIns);
                logger.log("Replaced built-in libraries with newer versions: " + String.join(", ", result.upgradedBuiltIns));
            }
            if (!result.names.isEmpty()) logger.log("Library " + c + ": " + result.names.size() + " local libraries");
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            empty.failed.add(c + ": download interrupted");
            return empty;
        } catch (Throwable t) {
            String failure = "Downloading " + c + " failed: " + t.getMessage();
            logger.log("! " + failure);
            empty.failed.add(failure);
            return empty;
        }
    }

    /** Adds the local libraries to the project's list (without duplicates); returns how many were added. */
    private static synchronized int enable(String scId, List<String> names, String dependency) {
        File file = LocalLibrariesUtil.getLocalLibFile(scId);
        ArrayList<HashMap<String, Object>> enabled = new ArrayList<>();
        if (file.exists()) {
            try {
                ArrayList<HashMap<String, Object>> read = new Gson().fromJson(FileUtil.readFile(file.getAbsolutePath()), Helper.TYPE_MAP_LIST);
                if (read != null) enabled = read;
            } catch (Exception ignored) {
            }
        }
        Set<String> present = new LinkedHashSet<>();
        for (HashMap<String, Object> lib : enabled) {
            Object name = lib.get("name");
            if (name != null) present.add(name.toString());
        }
        int added = 0;
        for (String name : names) {
            if (present.add(name)) {
                enabled.add(createLibraryMap(name, dependency));
                added++;
            }
        }
        FileUtil.writeFile(file.getAbsolutePath(), new Gson().toJson(enabled));
        return added;
    }

    // ------------------------------------------------------------------ restore (missing local libraries)

    /**
     * The local libraries of a (restored) project that aren't in {@code libs/local_libs} of this device are downloaded
     * again: by the Maven coordinate the Library Manager saved ("dependency"), else by the name of the library
     * (artifact-vVersion) looked up on Maven Central. Returns how many libraries were downloaded.
     */
    public static int downloadMissing(String scId, Logger logger) {
        File file = LocalLibrariesUtil.getLocalLibFile(scId);
        if (!file.exists()) return 0;
        ArrayList<HashMap<String, Object>> enabled;
        try {
            enabled = new Gson().fromJson(FileUtil.readFile(file.getAbsolutePath()), Helper.TYPE_MAP_LIST);
        } catch (Exception e) {
            return 0;
        }
        if (enabled == null || enabled.isEmpty()) return 0;
        File localLibs = new File(SketchwarePaths.getRootPath(), "libs/local_libs");
        /* missing libraries grouped by the library they were downloaded with */
        Map<String, List<String>> missing = new LinkedHashMap<>();
        for (HashMap<String, Object> lib : enabled) {
            Object nameValue = lib.get("name");
            if (nameValue == null) continue;
            String name = nameValue.toString();
            if (new File(localLibs, name).isDirectory()) continue;
            Object dependency = lib.get("dependency");
            String coordinate = dependency == null ? null : dependency.toString().trim();
            if (coordinate == null || coordinate.split(":").length != 3) coordinate = coordinateOfName(name, logger);
            if (coordinate == null) {
                logger.log("! Local library " + name + " isn't on this device and its Maven coordinate is unknown");
                continue;
            }
            missing.computeIfAbsent(coordinate, k -> new ArrayList<>()).add(name);
        }
        if (missing.isEmpty()) return 0;
        logger.log(missing.size() + " libraries of the project aren't on this device, downloading them");
        BuildSettings buildSettings = new BuildSettings(scId);
        int minSdk = 21;
        try {
            minSdk = new ProjectSettings(scId).getMinSdkVersion();
        } catch (Throwable ignored) {
        }
        try {
            BuiltInLibraries.maybeExtractAndroidJar();
            BuiltInLibraries.maybeExtractCoreLambdaStubsJar();
        } catch (Throwable t) {
            logger.log("! Couldn't extract android.jar: " + t.getMessage());
        }
        int downloaded = 0;
        for (Map.Entry<String, List<String>> e : missing.entrySet()) {
            String[] parts = e.getKey().split(":");
            Coordinate c = new Coordinate(parts[0], parts[1], parts[2]);
            LibraryInstaller.Result result = download(c, buildSettings, minSdk, scId, logger);
            if (result.names.isEmpty()) continue;
            downloaded++;
            /* the old entries (another minSdk / version naming) are replaced by the downloaded libraries */
            removeEntries(scId, e.getValue());
            LibraryInstaller.enable(file.getAbsolutePath(), result, c.toString());
        }
        return downloaded;
    }

    private static synchronized void removeEntries(String scId, List<String> names) {
        File file = LocalLibrariesUtil.getLocalLibFile(scId);
        try {
            ArrayList<HashMap<String, Object>> enabled = new Gson().fromJson(FileUtil.readFile(file.getAbsolutePath()), Helper.TYPE_MAP_LIST);
            if (enabled == null) return;
            enabled.removeIf(lib -> lib.get("name") != null && names.contains(lib.get("name").toString()));
            FileUtil.writeFile(file.getAbsolutePath(), new Gson().toJson(enabled));
        } catch (Exception ignored) {
        }
    }

    /** "okhttp-v4.12.0-api21" / "okhttp-v4.12.0" → its Maven coordinate from Maven Central search, or null. */
    static String coordinateOfName(String name, Logger logger) {
        Matcher m = Pattern.compile("^(.+?)-v(\\d[\\w.\\-]*?)(?:-api\\d+)?$").matcher(name);
        if (!m.find()) return null;
        String artifact = m.group(1), version = m.group(2);
        try {
            String query = "a:\"" + artifact + "\" AND v:\"" + version + "\"";
            URL url = new URL("https://search.maven.org/solrsearch/select?rows=5&wt=json&q="
                    + URLEncoder.encode(query, "UTF-8"));
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(15000);
            try (InputStream in = connection.getInputStream()) {
                java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                byte[] buffer = new byte[8192];
                for (int n; (n = in.read(buffer)) > 0; ) bytes.write(buffer, 0, n);
                String body = bytes.toString("UTF-8");
                JsonObject response = JsonParser.parseString(body).getAsJsonObject().getAsJsonObject("response");
                JsonArray docs = response == null ? null : response.getAsJsonArray("docs");
                if (docs == null || docs.isEmpty()) return null;
                for (JsonElement doc : docs) {
                    JsonObject o = doc.getAsJsonObject();
                    if (o.has("g")) return o.get("g").getAsString() + ":" + artifact + ":" + version;
                }
            } finally {
                connection.disconnect();
            }
        } catch (Exception e) {
            logger.log("! Maven Central search for " + name + " failed: " + e.getMessage());
        }
        return null;
    }

    private static String readText(File f) {
        try {
            return f.isFile() ? new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8) : "";
        } catch (IOException e) {
            return "";
        }
    }
}
