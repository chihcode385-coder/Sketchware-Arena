package pro.sketchware.libraries.resolver;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.OutputMode;
import com.google.gson.Gson;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

import dev.aldi.sayuti.editor.manage.LocalLibrariesUtil;
import mod.hey.studios.build.BuildSettings;
import mod.hey.studios.util.Helper;
import mod.jbk.build.BuiltInLibraries;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Downloads and prepares the libraries of a {@link LibraryResolver.Resolution} into {@code libs/local_libs} (the
 * Local libraries format the build uses):
 * <ul>
 *     <li>AAR: classes.jar together with the JARs in {@code libs/} of the AAR, res, assets, jni (.so), the manifest
 *     (merged into the app's at build time), proguard.txt, R.txt; the package name for its R class;</li>
 *     <li>JAR: the classes and the Java resources (META-INF/services, .properties, … go into the APK);</li>
 *     <li>things D8 / the APK builder trip over are left out: module-info, the Java 9+ copies of multi-release JARs
 *     (META-INF/versions), signature files;</li>
 *     <li>DEX: D8 for the project's minSdk, with all libraries of the resolution on the classpath (desugaring of
 *     default / static interface methods and lambdas across libraries).</li>
 * </ul>
 * Blocking: not on the main thread.
 */
public final class LibraryInstaller {

    public interface Listener extends LibraryResolver.Log {
        /** state: "download", "unzip", "dex", "done", "cached", "error" */
        void state(LibraryResolver.Node node, String state, String message);
    }

    public static final class Result {
        /** local libraries of the resolution (new, downloaded before and already enabled ones) */
        public final List<String> names = new ArrayList<>();
        /** the project's local libraries replaced by a newer version */
        public final List<String> replaced = new ArrayList<>();
        public final List<String> failed = new ArrayList<>();
        public final List<String> warnings = new ArrayList<>();
        /** local library name → the resolved coordinate of the library the user asked for (its "dependency") */
        public final Map<String, String> dependencyOf = new HashMap<>();
        /** built-in libraries replaced by a newer downloaded version: to exclude in the project */
        public final Set<String> upgradedBuiltIns = new LinkedHashSet<>();
    }

    private LibraryInstaller() {
    }

    public static File localLibsDir() {
        return new File(SketchwarePaths.getRootPath(), "libs/local_libs");
    }

    /** artifact-vVersion-apiMinSdk (another group with the same artifact name gets its group in front). */
    public static String dirName(String group, String artifact, String version, String classifier, int minSdk) {
        String base = artifact + (classifier == null || classifier.isEmpty() ? "" : "-" + classifier) + "-v" + version
                + "-api" + minSdk;
        File coordinate = new File(new File(localLibsDir(), base), "coordinate");
        String expected = coordinate(group, artifact, version, classifier);
        if (coordinate.isFile() && !expected.equals(read(coordinate).trim())) {
            return group.replace('.', '_') + "-" + base;
        }
        return base;
    }

    static String coordinate(String group, String artifact, String version, String classifier) {
        return group + ":" + artifact + ":" + version + (classifier == null || classifier.isEmpty() ? "" : ":" + classifier);
    }

    /** Downloaded and dexed before. */
    public static boolean isPrepared(String dirName) {
        File dir = new File(localLibsDir(), dirName);
        File dex = new File(dir, "classes.dex");
        return new File(dir, "classes.jar").isFile() && dex.isFile() && dex.length() > 0;
    }

    /**
     * The project's libraries that were downloaded by Maven coordinate ("group:artifact" → {version, name}): they take
     * part in the version conflicts of the next download.
     */
    public static Map<String, String[]> projectLibraries(@Nullable String localLibFile) {
        Map<String, String[]> out = new HashMap<>();
        if (localLibFile == null || !new File(localLibFile).isFile()) return out;
        try {
            ArrayList<HashMap<String, Object>> list = new Gson().fromJson(FileUtil.readFile(localLibFile), Helper.TYPE_MAP_LIST);
            if (list == null) return out;
            for (HashMap<String, Object> lib : list) {
                Object name = lib.get("name");
                if (name == null) continue;
                File coordinate = new File(new File(localLibsDir(), name.toString()), "coordinate");
                if (!coordinate.isFile()) continue;
                String[] p = read(coordinate).trim().split(":");
                if (p.length < 3) continue;
                String key = p[0] + ":" + p[1] + (p.length > 3 ? ":" + p[3] : "");
                String[] previous = out.get(key);
                if (previous == null || MavenVersion.compare(p[2], previous[0]) > 0) out.put(key, new String[]{p[2], name.toString()});
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /**
     * Adds the resolution's libraries to the project's Local libraries list and removes the older versions they
     * replace. Returns how many were added.
     */
    public static synchronized int enable(String localLibFile, Result result, String dependency) {
        ArrayList<HashMap<String, Object>> list = new ArrayList<>();
        File file = new File(localLibFile);
        if (file.isFile()) {
            try {
                ArrayList<HashMap<String, Object>> read = new Gson().fromJson(FileUtil.readFile(localLibFile), Helper.TYPE_MAP_LIST);
                if (read != null) list = read;
            } catch (Exception ignored) {
            }
        }
        Set<String> replaced = new HashSet<>(result.replaced);
        replaced.removeAll(result.names);
        list.removeIf(lib -> lib.get("name") != null && replaced.contains(lib.get("name").toString()));
        Set<String> present = new LinkedHashSet<>();
        for (HashMap<String, Object> lib : list) if (lib.get("name") != null) present.add(lib.get("name").toString());
        int added = 0;
        for (String name : result.names) {
            if (present.add(name)) {
                list.add(LocalLibrariesUtil.createLibraryMap(name, result.dependencyOf.getOrDefault(name, dependency)));
                added++;
            }
        }
        /* A library the user asked for again with another version (an update): the libraries only its old version
           needed go, the shared ones now belong to the new version */
        Map<String, String> newRoots = new HashMap<>();
        for (String root : result.dependencyOf.values()) newRoots.put(groupArtifact(root), root);
        Set<String> names = new HashSet<>(result.names);
        java.util.Iterator<HashMap<String, Object>> it = list.iterator();
        while (it.hasNext()) {
            HashMap<String, Object> lib = it.next();
            Object dep = lib.get("dependency");
            if (!(dep instanceof String old)) continue;
            String newRoot = newRoots.get(groupArtifact(old));
            if (newRoot == null || newRoot.equals(old)) continue;
            if (names.contains(String.valueOf(lib.get("name")))) {
                lib.put("dependency", result.dependencyOf.getOrDefault(String.valueOf(lib.get("name")), newRoot));
            } else {
                it.remove();
            }
        }
        FileUtil.writeFile(localLibFile, new Gson().toJson(list));
        return added;
    }

    /** "g:a:v[:cls][@ext]" → "g:a" */
    static String groupArtifact(String coordinate) {
        String[] p = coordinate.split(":");
        return p.length >= 2 ? p[0] + ":" + p[1] : coordinate;
    }

    // ------------------------------------------------------------------ install

    public static Result install(LibraryResolver.Resolution resolution, @Nullable BuildSettings buildSettings, Listener listener)
            throws InterruptedException {
        Result result = new Result();
        int minSdk = resolution.options.minSdk;
        File libs = localLibsDir();
        libs.mkdirs();
        List<LibraryResolver.Node> work = new ArrayList<>();
        for (LibraryResolver.Node n : resolution.nodes.values()) if (n.hasArtifact()) work.add(n);
        Set<LibraryResolver.Node> fresh = new LinkedHashSet<>();

        // 1. download + unpack
        for (LibraryResolver.Node node : work) {
            if (Thread.interrupted()) throw new InterruptedException();
            File dir = new File(libs, node.dirName);
            if (node.status == LibraryResolver.Status.CACHED && isPrepared(node.dirName)) {
                writeCoordinate(dir, node);
                listener.state(node, "cached", "");
                continue;
            }
            try {
                prepare(resolution, node, dir, listener, result);
                fresh.add(node);
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                fail(node, dir, e, listener, result);
            }
        }

        // 2. DEX, with every library of the resolution on the classpath
        List<Path> classpath = new ArrayList<>();
        for (LibraryResolver.Node n : resolution.nodes.values()) {
            File jar = null;
            if (n.hasArtifact()) jar = new File(new File(libs, n.dirName), "classes.jar");
            else if (n.status == LibraryResolver.Status.PROJECT && n.existingName != null) {
                jar = new File(new File(libs, n.existingName), "classes.jar");
            } else if (n.status == LibraryResolver.Status.BUILT_IN && n.builtIn != null) {
                jar = BuiltInLibraries.getLibraryClassesJarPath(n.builtIn);
            }
            if (jar != null && jar.isFile()) classpath.add(jar.toPath());
        }
        if (buildSettings != null) {
            for (String entry : buildSettings.getValue(BuildSettings.SETTING_CLASSPATH, "").split(":")) {
                if (!entry.isEmpty() && new File(entry).isFile()) classpath.add(new File(entry).toPath());
            }
        }
        List<Path> library = new ArrayList<>();
        try {
            /* a fresh install (no project built yet) hasn't extracted them */
            /* android.jar + the built-in libraries' classes (the classpath of D8's desugaring) */
            BuiltInLibraries.extractCompileAssets((message, progress) -> {});
            BuiltInLibraries.maybeExtractCoreLambdaStubsJar();
        } catch (Throwable ignored) {
        }
        File androidJar = new File(buildSettings == null ? BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH.getAbsolutePath() + "/android.jar"
                : buildSettings.getValue(BuildSettings.SETTING_ANDROID_JAR_PATH,
                BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH.getAbsolutePath() + "/android.jar"));
        if (androidJar.isFile()) library.add(androidJar.toPath());
        File lambdaStubs = new File(BuiltInLibraries.EXTRACTED_COMPILE_ASSETS_PATH, "core-lambda-stubs.jar");
        if (lambdaStubs.isFile()) library.add(lambdaStubs.toPath());
        for (LibraryResolver.Node node : fresh) {
            if (Thread.interrupted()) throw new InterruptedException();
            File dir = new File(libs, node.dirName);
            File jar = new File(dir, "classes.jar");
            listener.state(node, "dex", "");
            try {
                File[] old = dir.listFiles((d, name) -> name.startsWith("classes") && name.endsWith(".dex"));
                if (old != null) for (File f : old) f.delete();
                List<Path> others = new ArrayList<>(classpath);
                others.remove(jar.toPath());
                List<Path> program = new ArrayList<>();
                program.add(jar.toPath());
                File placeholder = null;
                if (!hasClasses(jar)) {
                    // a JAR without classes (an empty compatibility artifact, resources only): the build needs a DEX
                    placeholder = new File(dir, ".placeholder.jar");
                    writePlaceholderJar(placeholder, "sketchware/placeholder/L" + node.dirName.replaceAll("[^A-Za-z0-9_]", "_"));
                    program.add(placeholder.toPath());
                }
                try {
                    D8.run(D8Command.builder(new D8Log(listener, node))
                            .setMode(CompilationMode.RELEASE)
                            .setIntermediate(true)
                            .setMinApiLevel(minSdk)
                            .addProgramFiles(program)
                            .addLibraryFiles(library)
                            .addClasspathFiles(others)
                            .setOutput(dir.toPath(), OutputMode.DexIndexed)
                            .build());
                } finally {
                    if (placeholder != null) placeholder.delete();
                }
                apiWarnings(node, jar, minSdk, result);
                listener.state(node, "done", "");
            } catch (Exception e) {
                fail(node, dir, e, listener, result);
            }
        }

        for (LibraryResolver.Node n : resolution.nodes.values()) {
            if (n.hasArtifact() && isPrepared(n.dirName)) {
                result.names.add(n.dirName);
                if (n.replaces != null) result.replaced.add(n.replaces);
            } else if (n.status == LibraryResolver.Status.PROJECT && n.existingName != null) {
                result.names.add(n.existingName);
            } else {
                continue;
            }
            if (n.upgradesBuiltIn != null) result.upgradedBuiltIns.add(n.upgradesBuiltIn);
        }
        /* every library belongs to the first root it's reached from */
        for (LibraryResolver.Node root : resolution.roots) {
            String coordinate = root.group + ":" + root.artifact + ":" + root.version;
            java.util.ArrayDeque<LibraryResolver.Node> queue = new java.util.ArrayDeque<>();
            Set<String> seen = new HashSet<>();
            queue.add(root);
            while (!queue.isEmpty()) {
                LibraryResolver.Node n = queue.poll();
                if (!seen.add(n.key())) continue;
                String name = n.status == LibraryResolver.Status.PROJECT ? n.existingName : n.dirName;
                if (name != null && result.names.contains(name)) result.dependencyOf.putIfAbsent(name, coordinate);
                for (String[] edge : n.edges) {
                    LibraryResolver.Node child = resolution.nodes.get(edge[0]);
                    if (child != null) queue.add(child);
                }
            }
        }
        return result;
    }

    /** D8 messages: one line each in the log, without the stack traces / Kotlin metadata noise. */
    private static final class D8Log implements com.android.tools.r8.DiagnosticsHandler {
        private final Listener listener;
        private final LibraryResolver.Node node;
        private int shown;

        D8Log(Listener listener, LibraryResolver.Node node) {
            this.listener = listener;
            this.node = node;
        }

        private void show(String kind, com.android.tools.r8.Diagnostic d) {
            String message = d.getDiagnosticMessage();
            if (message == null || message.contains("Kotlin metadata") || message.contains("kotlin.metadata")) return;
            int nl = message.indexOf('\n');
            if (nl > 0) message = message.substring(0, nl);
            if (++shown > 5) return;
            listener.log("  D8 " + kind + " (" + node.artifact + "): " + (shown == 5 ? message + " …" : message));
        }

        @Override
        public void error(com.android.tools.r8.Diagnostic d) {
            show("error", d);
        }

        @Override
        public void warning(com.android.tools.r8.Diagnostic d) {
            show("warning", d);
        }

        @Override
        public void info(com.android.tools.r8.Diagnostic d) {
        }
    }

    private static void fail(LibraryResolver.Node node, File dir, Exception e, Listener listener, Result result) {
        String message = e.getMessage() == null ? e.toString() : e.getMessage();
        if (message.length() > 400) message = message.substring(0, 400) + "…";
        node.status = LibraryResolver.Status.FAILED;
        node.note = message;
        result.failed.add(node.coordinate() + ": " + message);
        new File(dir, "classes.dex").delete();
        listener.state(node, "error", message);
        listener.log("✗ " + node.coordinate() + ": " + message);
    }

    private static void prepare(LibraryResolver.Resolution resolution, LibraryResolver.Node node, File dir,
                                Listener listener, Result result) throws Exception {
        File download = new File(dir.getParentFile(), node.dirName + ".download");
        String path = MavenRepos.dir(node.group, node.artifact, node.version) + "/" + node.fileName;
        listener.state(node, "download", node.repo == null ? "" : node.repo.name);
        MavenRepos.Progress progress = (done, total) -> listener.state(node, "download",
                MavenRepos.sizeText(done) + (total > 0 ? " / " + MavenRepos.sizeText(total) : ""));
        MavenRepos.Repo repo = resolution.repos.download(node.group, path, node.repo, download, progress);
        if (repo == null && node.extFromPackaging && node.ext != null) {
            // POM packaging that doesn't match the published file (jar ↔ aar)
            String other = node.ext.equals("aar") ? "jar" : "aar";
            String otherName = node.fileName.substring(0, node.fileName.length() - node.ext.length()) + other;
            repo = resolution.repos.download(node.group, MavenRepos.dir(node.group, node.artifact, node.version) + "/" + otherName,
                    node.repo, download, progress);
            if (repo != null) {
                node.ext = other;
                node.fileName = otherName;
            }
        }
        if (repo == null) throw new IOException(node.fileName + " isn't in the repositories");
        node.repo = repo;
        try {
            deleteRecursively(dir);
            if (!dir.mkdirs() && !dir.isDirectory()) throw new IOException("can't create " + dir);
            if ("aar".equals(node.ext) || isAar(download)) {
                listener.state(node, "unzip", "");
                unpackAar(download, dir);
                String pkg = manifestPackage(new File(dir, "AndroidManifest.xml"));
                write(new File(dir, "config"), pkg != null ? pkg : node.group);
                Integer libMinSdk = manifestMinSdk(new File(dir, "AndroidManifest.xml"));
                if (libMinSdk != null && libMinSdk > resolution.options.minSdk) {
                    result.warnings.add(node.coordinate() + " needs minSdk " + libMinSdk + " (the project has "
                            + resolution.options.minSdk + "): raise the project's minimum SDK or it crashes on older devices.");
                }
            } else {
                copyJar(List.of(download), new File(dir, "classes.jar"));
            }
            writeCoordinate(dir, node);
        } finally {
            download.delete();
        }
    }

    private static boolean isAar(File file) {
        try (ZipFile zip = new ZipFile(file)) {
            return zip.getEntry("AndroidManifest.xml") != null && zip.getEntry("classes.jar") != null;
        } catch (IOException e) {
            return false;
        }
    }

    private static void writeCoordinate(File dir, LibraryResolver.Node node) {
        File f = new File(dir, "coordinate");
        String text = coordinate(node.group, node.artifact, node.version, node.classifier);
        if (!f.isFile() || !text.equals(read(f).trim())) write(f, text);
    }

    /** AAR → classes.jar (+ libs/*.jar), res, assets, jni, AndroidManifest.xml, proguard.txt, R.txt. */
    private static void unpackAar(File aar, File dir) throws IOException {
        List<File> jars = new ArrayList<>();
        File tmpJars = new File(dir, ".jars");
        try (ZipFile zip = new ZipFile(aar)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int index = 0;
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                String name = e.getName();
                if (e.isDirectory() || name.contains("..") || name.startsWith("/")) continue;
                boolean classes = name.equals("classes.jar");
                boolean innerJar = name.startsWith("libs/") && name.endsWith(".jar");
                if (classes || innerJar) {
                    tmpJars.mkdirs();
                    File out = new File(tmpJars, (classes ? "0-" : (++index) + "-") + new File(name).getName());
                    copy(zip, e, out);
                    if (classes) jars.add(0, out);
                    else jars.add(out);
                    continue;
                }
                if (name.equals("AndroidManifest.xml") || name.equals("proguard.txt") || name.equals("R.txt")
                        || name.equals("public.txt") || name.startsWith("res/") || name.startsWith("assets/")
                        || name.startsWith("jni/")) {
                    copy(zip, e, new File(dir, name));
                }
            }
        }
        try {
            copyJar(jars, new File(dir, "classes.jar"));
        } finally {
            deleteRecursively(tmpJars);
        }
        // an empty res folder only slows the build down
        File res = new File(dir, "res");
        String[] children = res.list();
        if (res.isDirectory() && (children == null || children.length == 0)) res.delete();
    }

    private static void copy(ZipFile zip, ZipEntry e, File out) throws IOException {
        File parent = out.getParentFile();
        if (parent != null) parent.mkdirs();
        try (InputStream in = zip.getInputStream(e); OutputStream os = new FileOutputStream(out)) {
            byte[] buffer = new byte[16384];
            for (int n; (n = in.read(buffer)) > 0; ) os.write(buffer, 0, n);
        }
    }

    /** JAR entries D8 / the APK builder can't take. */
    private static boolean skipEntry(String name) {
        if (name.endsWith("module-info.class")) return true;
        if (name.startsWith("META-INF/versions/")) return true;
        if (name.equals("META-INF/MANIFEST.MF") || name.equals("META-INF/INDEX.LIST")) return true;
        if (name.startsWith("META-INF/") && name.indexOf('/', 9) < 0) {
            String upper = name.toUpperCase(java.util.Locale.ROOT);
            return upper.endsWith(".SF") || upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC");
        }
        return false;
    }

    /** One JAR from several (the first copy of an entry wins), without the entries D8 trips over. */
    private static void copyJar(List<File> jars, File target) throws IOException {
        Set<String> written = new HashSet<>();
        File tmp = new File(target.getPath() + ".tmp");
        try (ZipOutputStream out = new ZipOutputStream(new FileOutputStream(tmp))) {
            for (File jar : jars) {
                try (ZipFile zip = new ZipFile(jar)) {
                    Enumeration<? extends ZipEntry> entries = zip.entries();
                    while (entries.hasMoreElements()) {
                        ZipEntry e = entries.nextElement();
                        String name = e.getName();
                        if (e.isDirectory() || skipEntry(name) || !written.add(name)) continue;
                        out.putNextEntry(new ZipEntry(name));
                        try (InputStream in = zip.getInputStream(e)) {
                            byte[] buffer = new byte[16384];
                            for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
                        }
                        out.closeEntry();
                    }
                }
            }
            if (written.isEmpty()) {
                // an empty ZIP isn't valid for every reader
                out.putNextEntry(new ZipEntry("META-INF/empty.txt"));
                out.closeEntry();
            }
        }
        if (target.exists() && !target.delete()) throw new IOException("can't replace " + target);
        if (!tmp.renameTo(target)) throw new IOException("can't write " + target);
    }

    private static final Pattern PACKAGE = Pattern.compile("<manifest[^>]*?\\spackage\\s*=\\s*\"([^\"]+)\"", Pattern.DOTALL);
    private static final Pattern MIN_SDK = Pattern.compile("minSdkVersion\\s*=\\s*\"(\\d+)\"");

    @Nullable
    private static String manifestPackage(File manifest) {
        if (!manifest.isFile()) return null;
        Matcher m = PACKAGE.matcher(read(manifest));
        return m.find() ? m.group(1) : null;
    }

    @Nullable
    private static Integer manifestMinSdk(File manifest) {
        if (!manifest.isFile()) return null;
        Matcher m = MIN_SDK.matcher(read(manifest));
        return m.find() ? Integer.parseInt(m.group(1)) : null;
    }

    /** Java 8+ APIs Android only has from a later version (core library desugaring isn't available in the app). */
    private static void apiWarnings(LibraryResolver.Node node, File jar, int minSdk, Result result) {
        if (minSdk >= 26) return;
        String[][] apis = {{"java/time/", "26", "java.time"}, {"java/util/stream/", "24", "java.util.stream"},
                {"java/util/function/", "24", "java.util.function"}, {"java/nio/file/", "26", "java.nio.file"}};
        Set<String> found = new LinkedHashSet<>();
        int needed = 0;
        try (ZipFile zip = new ZipFile(jar)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            int scanned = 0;
            long bytes = 0;
            while (entries.hasMoreElements() && scanned < 6000 && bytes < 40_000_000L) {
                ZipEntry e = entries.nextElement();
                if (!e.getName().endsWith(".class")) continue;
                scanned++;
                byte[] data;
                try (InputStream in = zip.getInputStream(e)) {
                    data = readFully(in);
                }
                bytes += data.length;
                String text = new String(data, StandardCharsets.ISO_8859_1);
                for (String[] api : apis) {
                    int level = Integer.parseInt(api[1]);
                    if (minSdk < level && !found.contains(api[2]) && text.contains(api[0])) {
                        found.add(api[2]);
                        needed = Math.max(needed, level);
                    }
                }
                if (found.size() == apis.length) break;
            }
        } catch (IOException ignored) {
        }
        if (!found.isEmpty()) {
            result.warnings.add(node.coordinate() + " uses " + String.join(", ", found) + " (Android " + needed
                    + "+): on older devices those parts crash unless the project's minSdk is " + needed + ".");
        }
    }

    static boolean hasClasses(File jar) {
        try (ZipFile zip = new ZipFile(jar)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) if (entries.nextElement().getName().endsWith(".class")) return true;
        } catch (IOException ignored) {
        }
        return false;
    }

    /** A JAR with one empty class (public class X extends Object, no members). */
    private static void writePlaceholderJar(File jar, String className) throws IOException {
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        out.writeInt(0xCAFEBABE);
        out.writeShort(0);
        out.writeShort(50);
        out.writeShort(5); // constant pool count
        out.writeByte(7);
        out.writeShort(2); // #1 Class #2
        out.writeByte(1);
        out.writeUTF(className); // #2
        out.writeByte(7);
        out.writeShort(4); // #3 Class #4
        out.writeByte(1);
        out.writeUTF("java/lang/Object"); // #4
        out.writeShort(0x0021);
        out.writeShort(1);
        out.writeShort(3);
        out.writeShort(0);
        out.writeShort(0);
        out.writeShort(0);
        out.writeShort(0);
        out.flush();
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(jar))) {
            zip.putNextEntry(new ZipEntry(className + ".class"));
            zip.write(bytes.toByteArray());
            zip.closeEntry();
        }
    }

    static byte[] readFully(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ files

    private static String read(File f) {
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            return "";
        }
    }

    private static void write(File f, String text) {
        try {
            File parent = f.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.write(f.toPath(), text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {
        }
    }

    static void deleteRecursively(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File c : children) deleteRecursively(c);
        file.delete();
    }

    @NonNull
    public static String summary(LibraryResolver.Resolution r) {
        return r.count(LibraryResolver.Status.DOWNLOAD) + " to download · " + r.count(LibraryResolver.Status.CACHED)
                + " downloaded before · " + r.count(LibraryResolver.Status.BUILT_IN) + " built-in · "
                + r.count(LibraryResolver.Status.PROJECT) + " in the project";
    }
}
