package pro.sketchware.activities.blocksmanager;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ProjectFileBean;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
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

import dev.aldi.sayuti.block.ExtraBlockFile;
import dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader;
import pro.sketchware.flutter.FlutterExtras;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Sketchware Arena: files and a library that come with a custom block.
 * <p>
 * In block.json a block can have
 * <ul>
 *     <li>{@code "files": [{"name": "Helper.java", "content": "…"}, …]} – Java / Kotlin files (.java, .kt) or Dart
 *     files (.dart) the block's code needs, e.g. a helper class or the code of a small library;</li>
 *     <li>{@code "dependencies": "…"} – the libraries, one per line: Maven coordinates
 *     ({@code com.squareup.okhttp3:okhttp:4.12.0}, also as {@code implementation '…'}) for Java / Kotlin, pub.dev
 *     packages ({@code http: ^1.2.0}) for Flutter.</li>
 * </ul>
 * When a project uses the block ({@link #apply}: on saving and building the project) its files are copied into the
 * project – the Java / Kotlin manager ({@code files/java/<package>/}) or the Dart manager ({@code files/dart/}) – and
 * its libraries are added: Maven libraries are downloaded and enabled as local libraries, pub.dev packages are added
 * to the Library page. A file the user changed in the project afterwards is not overwritten.
 */
public final class BlockAttachments {

    public static final String KEY_FILES = "files";
    public static final String KEY_DEPENDENCIES = "dependencies";
    private static final String STATE_FILE = "block_attachments.properties";
    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*package\\s+([A-Za-z_][\\w.]*)\\s*;?");
    private static final Pattern COORDINATE = Pattern.compile("([A-Za-z0-9_.\\-]+):([A-Za-z0-9_.\\-]+):([A-Za-z0-9_.+\\-]+)");
    private static final Pattern PUB = Pattern.compile("^([a-z_][a-z0-9_]*)\\s*:?\\s*(.*)$");

    private BlockAttachments() {
    }

    public interface Logger {
        void log(String message);
    }

    // ------------------------------------------------------------------ block.json

    /** The files of a block: name → content (in order). */
    @NonNull
    public static LinkedHashMap<String, String> files(@Nullable Map<String, Object> block) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        Object value = block == null ? null : block.get(KEY_FILES);
        if (!(value instanceof List<?> list)) return out;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) continue;
            Object name = map.get("name");
            Object content = map.get("content");
            String n = name == null ? "" : safeName(name.toString());
            if (!n.isEmpty()) out.put(n, content == null ? "" : content.toString());
        }
        return out;
    }

    @NonNull
    public static String dependencies(@Nullable Map<String, Object> block) {
        Object value = block == null ? null : block.get(KEY_DEPENDENCIES);
        return value == null ? "" : value.toString();
    }

    /** Stores the files and the libraries in a block of block.json (removes the keys when empty). */
    public static void put(@NonNull Map<String, Object> block, @NonNull Map<String, String> files, @Nullable String dependencies) {
        if (files.isEmpty()) {
            block.remove(KEY_FILES);
        } else {
            ArrayList<HashMap<String, Object>> list = new ArrayList<>();
            for (Map.Entry<String, String> e : files.entrySet()) {
                HashMap<String, Object> f = new HashMap<>();
                f.put("name", e.getKey());
                f.put("content", e.getValue());
                list.add(f);
            }
            block.put(KEY_FILES, list);
        }
        String deps = dependencies == null ? "" : dependencies.trim();
        if (deps.isEmpty()) block.remove(KEY_DEPENDENCIES);
        else block.put(KEY_DEPENDENCIES, deps);
    }

    /** A file name without folders ("a/b/C.java" → "C.java"), "" if unusable. */
    @NonNull
    public static String safeName(@Nullable String name) {
        if (name == null) return "";
        String n = name.trim().replace('\\', '/');
        int slash = n.lastIndexOf('/');
        if (slash >= 0) n = n.substring(slash + 1);
        if (n.equals(".") || n.equals("..")) return "";
        return n;
    }

    /** The file extensions a block of this language can bring. */
    @NonNull
    public static String[] extensions(@NonNull String language) {
        return BlockLanguages.DART.equals(language) ? new String[]{".dart"} : new String[]{".java", ".kt"};
    }

    public static boolean fitsLanguage(@NonNull String fileName, @NonNull String language) {
        String lower = fileName.toLowerCase(Locale.ROOT);
        for (String ext : extensions(language)) if (lower.endsWith(ext)) return true;
        return false;
    }

    // ------------------------------------------------------------------ project

    /**
     * Copies the files of the custom blocks the project uses into it and adds their libraries.
     *
     * @param download also download the Maven libraries (network; build thread). Without it only files and pub.dev
     *                 packages are added.
     * @return a short report, empty when nothing changed
     */
    @NonNull
    public static String apply(@NonNull Context context, @NonNull String scId, boolean download, @Nullable Logger logger) {
        StringBuilder report = new StringBuilder();
        try {
            Set<String> used = usedOpcodes(scId);
            if (used.isEmpty()) return "";
            List<HashMap<String, Object>> blocks;
            try {
                blocks = ExtraBlockFile.getExtraBlockData();
            } catch (Throwable t) {
                return "";
            }
            String projectLanguage = BlockLanguages.projectLanguage(scId);
            boolean dart = BlockLanguages.DART.equals(projectLanguage);
            File data = new File(SketchwarePaths.getRoot(), "data/" + scId);
            Properties state = new Properties();
            File stateFile = new File(data, STATE_FILE);
            if (stateFile.isFile()) {
                try (java.io.FileInputStream in = new java.io.FileInputStream(stateFile)) {
                    state.load(in);
                }
            }
            boolean stateChanged = false;
            LinkedHashSet<String> mavenLines = new LinkedHashSet<>();
            LinkedHashSet<String> pubLines = new LinkedHashSet<>();
            for (HashMap<String, Object> block : blocks) {
                Object name = block.get("name");
                if (name == null || !used.contains(name.toString())) continue;
                if (!BlockLanguages.isCompatible(block, projectLanguage)) continue;
                for (Map.Entry<String, String> f : files(block).entrySet()) {
                    String fileName = f.getKey();
                    String lower = fileName.toLowerCase(Locale.ROOT);
                    String content = f.getValue();
                    File target;
                    if (dart) {
                        if (!lower.endsWith(".dart")) continue;
                        target = new File(FlutterExtras.dartDir(scId), fileName);
                    } else {
                        if (!lower.endsWith(".java") && !lower.endsWith(".kt")) continue;
                        // Sketchware Arena: the files always go into the project's own package (never the
                        // "com.yourapp" an AI or another user wrote), so the activity uses them without imports
                        String pkg = projectPackage(scId);
                        String declared = declaredPackage(f.getValue());
                        content = withPackage(f.getValue(), pkg, lower.endsWith(".kt"), filePackages(block));
                        target = new File(data, "files/java/" + (pkg.isEmpty() ? "" : pkg.replace('.', '/') + "/") + fileName);
                        if (!declared.isEmpty() && !declared.equals(pkg)) {
                            // remove the copy an older version wrote into the declared package (if the user didn't change it)
                            File legacy = new File(data, "files/java/" + declared.replace('.', '/') + "/" + fileName);
                            String legacyKey = "file." + relative(data, legacy);
                            if (legacy.isFile() && state.getProperty(legacyKey) != null && state.getProperty(legacyKey).equals(
                                    hash(new String(Files.readAllBytes(legacy.toPath()), StandardCharsets.UTF_8)))) {
                                //noinspection ResultOfMethodCallIgnored
                                legacy.delete();
                                state.remove(legacyKey);
                                stateChanged = true;
                                File dir = legacy.getParentFile();
                                while (dir != null && !dir.equals(new File(data, "files/java")) && dir.isDirectory()) {
                                    String[] left = dir.list();
                                    if (left == null || left.length > 0 || !dir.delete()) break;
                                    dir = dir.getParentFile();
                                }
                            }
                        }
                    }
                    String key = "file." + relative(data, target);
                    String wanted = hash(content);
                    String current = target.isFile() ? hash(new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8)) : null;
                    if (wanted.equals(current)) {
                        if (!wanted.equals(state.getProperty(key))) {
                            state.setProperty(key, wanted);
                            stateChanged = true;
                        }
                        continue;
                    }
                    String lastWritten = state.getProperty(key);
                    // never overwrite what the user changed (or wrote) in the project
                    if (current != null && !current.equals(lastWritten)) continue;
                    File dir = target.getParentFile();
                    if (dir != null && !dir.isDirectory() && !dir.mkdirs()) continue;
                    Files.write(target.toPath(), content.getBytes(StandardCharsets.UTF_8));
                    state.setProperty(key, wanted);
                    stateChanged = true;
                    line(report, logger, "📄 " + name + " → " + relative(data, target));
                }
                for (String raw : dependencies(block).split("\n")) {
                    String dep = raw.trim();
                    if (dep.isEmpty() || dep.startsWith("//") || dep.startsWith("#")) continue;
                    if (dart) pubLines.add(dep);
                    else mavenLines.add(dep);
                }
            }
            if (dart && !pubLines.isEmpty()) {
                List<FlutterExtras.PubPackage> packages = FlutterExtras.readPackages(scId);
                boolean changed = false;
                for (String dep : pubLines) {
                    Matcher m = PUB.matcher(dep.replace("\"", "").replace("'", ""));
                    if (!m.matches()) continue;
                    String pkg = m.group(1);
                    String version = m.group(2).trim();
                    if (version.equals("any")) version = "";
                    boolean exists = false;
                    for (FlutterExtras.PubPackage p : packages) {
                        if (pkg.equals(p.name)) {
                            exists = true;
                            break;
                        }
                    }
                    if (exists || !FlutterExtras.isValidPackageName(pkg)) continue;
                    packages.add(new FlutterExtras.PubPackage(pkg, version, false));
                    changed = true;
                    line(report, logger, "📦 pub.dev: " + pkg + (version.isEmpty() ? "" : " " + version));
                }
                if (changed) FlutterExtras.writePackages(scId, packages);
            }
            if (!dart && !mavenLines.isEmpty() && download) {
                List<ProjectLibraryDownloader.Coordinate> coordinates = new ArrayList<>();
                List<String> keys = new ArrayList<>();
                for (String dep : mavenLines) {
                    Matcher m = COORDINATE.matcher(dep);
                    while (m.find()) {
                        String key = "lib." + m.group(1) + ":" + m.group(2) + ":" + m.group(3);
                        if (state.getProperty(key) != null) continue; // added before
                        coordinates.add(new ProjectLibraryDownloader.Coordinate(m.group(1), m.group(2), m.group(3)));
                        keys.add(key);
                    }
                }
                if (!coordinates.isEmpty()) {
                    line(report, logger, "📦 Downloading the libraries of the blocks: " + coordinates);
                    StringBuilder downloadLog = new StringBuilder();
                    ProjectLibraryDownloader.downloadAndEnable(scId, coordinates, message -> {
                        downloadLog.append(message).append('\n');
                        if (logger != null) logger.log(message);
                    });
                    if (!downloadLog.toString().contains("! ")) {
                        for (String key : keys) state.setProperty(key, "1");
                        stateChanged = true;
                    } else {
                        line(report, logger, "⚠ Some libraries of the blocks couldn't be downloaded:\n" + downloadLog.toString().trim());
                    }
                }
            }
            if (stateChanged) {
                if (!data.isDirectory()) //noinspection ResultOfMethodCallIgnored
                    data.mkdirs();
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(stateFile)) {
                    state.store(out, "Files and libraries of custom blocks (Sketchware Arena)");
                }
            }
        } catch (Throwable t) {
            line(report, logger, "⚠ Block files: " + t.getMessage());
        }
        return report.toString().trim();
    }

    private static void line(StringBuilder report, @Nullable Logger logger, String message) {
        report.append(message).append('\n');
        if (logger != null) logger.log(message);
    }

    /** The opcodes of all blocks of the project's logic. */
    @NonNull
    static Set<String> usedOpcodes(@NonNull String scId) {
        Set<String> used = new LinkedHashSet<>();
        try {
            a.a.a.hC hc = a.a.a.jC.b(scId);
            a.a.a.eC ec = a.a.a.jC.a(scId);
            if (hc == null || ec == null) return used;
            for (ProjectFileBean bean : hc.b()) {
                Map<String, ArrayList<BlockBean>> events = ec.b(bean.getJavaName());
                if (events == null) continue;
                for (ArrayList<BlockBean> list : events.values()) {
                    if (list == null) continue;
                    for (BlockBean b : list) if (b != null && b.opCode != null) used.add(b.opCode);
                }
            }
        } catch (Throwable ignored) {
        }
        return used;
    }

    /** The package of the project (my_sc_pkg_name), "" if unknown. */
    @NonNull
    public static String projectPackage(@Nullable String scId) {
        if (scId == null) return "";
        try {
            HashMap<String, Object> meta = a.a.a.lC.b(scId);
            Object pkg = meta == null ? null : meta.get("my_sc_pkg_name");
            return pkg == null ? "" : pkg.toString().trim();
        } catch (Throwable e) {
            return "";
        }
    }

    /** The package line of a Java / Kotlin source, "" if it has none. */
    @NonNull
    public static String declaredPackage(@Nullable String source) {
        Matcher m = PACKAGE.matcher(source == null ? "" : source);
        return m.find() ? m.group(1) : "";
    }

    /** The packages the block's Java / Kotlin files declare (e.g. the "com.yourapp" of an AI). */
    @NonNull
    public static Set<String> filePackages(@Nullable Map<String, Object> block) {
        Set<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, String> f : files(block).entrySet()) {
            String pkg = declaredPackage(f.getValue());
            if (!pkg.isEmpty()) out.add(pkg);
        }
        return out;
    }

    /** Class names of the block's files ("Helper.java" → "Helper"). */
    @NonNull
    public static Set<String> fileClasses(@Nullable Map<String, Object> block) {
        Set<String> out = new LinkedHashSet<>();
        for (String name : files(block).keySet()) {
            int dot = name.lastIndexOf('.');
            if (dot > 0) out.add(name.substring(0, dot));
        }
        return out;
    }

    /**
     * The source with {@code pkg} as its package (the package line is replaced or added) and imports of the old
     * packages of the block's files moved to {@code pkg}.
     */
    @NonNull
    public static String withPackage(@NonNull String source, @NonNull String pkg, boolean kotlin, @NonNull Set<String> oldPackages) {
        String text = source;
        for (String old : oldPackages) {
            if (old.equals(pkg)) continue;
            text = text.replaceAll("(?m)^(\\s*import\\s+)" + Pattern.quote(old) + "\\.", "$1" + Matcher.quoteReplacement(pkg) + ".");
        }
        if (pkg.isEmpty()) return text;
        String line = "package " + pkg + (kotlin ? "" : ";");
        Matcher m = PACKAGE.matcher(text);
        if (m.find()) {
            return text.substring(0, m.start()) + line + text.substring(m.end()).replaceFirst("^\\s*;", "");
        }
        return line + "\n\n" + text;
    }

    /**
     * The imports of a block, cleaned: one class per entry without "import " and ";" (the AI and users write both
     * forms), without duplicates, and without imports of the block's own files – they are copied into the project's
     * package, the same package as the activities.
     *
     * @param allowStatic keep {@code static …} imports (Java only)
     */
    @NonNull
    public static List<String> cleanImports(@Nullable Map<String, Object> block, boolean allowStatic) {
        List<String> out = new ArrayList<>();
        Object value = block == null ? null : block.get("imports");
        if (value == null) return out;
        Set<String> packages = filePackages(block);
        Set<String> classes = fileClasses(block);
        for (String raw : value.toString().split("[\\n;]")) {
            String v = raw.trim();
            if (v.startsWith("import ")) v = v.substring(7).trim();
            if (v.endsWith(";")) v = v.substring(0, v.length() - 1).trim();
            v = v.replaceAll("\\s+", " ");
            if (v.isEmpty() || v.startsWith("//") || v.startsWith("#")) continue;
            boolean isStatic = v.startsWith("static ");
            if (isStatic && !allowStatic) continue;
            String name = isStatic ? v.substring(7).trim() : v;
            if (!name.matches("[A-Za-z_][\\w]*(\\.[A-Za-z_\\*][\\w]*)*(\\.\\*)?")) continue;
            int dot = name.lastIndexOf('.');
            String owner = dot > 0 ? name.substring(0, dot) : "";
            String simple = dot > 0 ? name.substring(dot + 1) : name;
            if (!isStatic && (packages.contains(owner) || (classes.contains(simple) && !owner.startsWith("android.")
                    && !owner.startsWith("java")))) continue;
            if (!out.contains(v)) out.add(v);
        }
        return out;
    }

    private static String relative(File base, File file) {
        String b = base.getAbsolutePath();
        String f = file.getAbsolutePath();
        return f.startsWith(b + "/") ? f.substring(b.length() + 1) : f;
    }

    private static String hash(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-1").digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte d : digest) sb.append(String.format(Locale.ROOT, "%02x", d));
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf((text == null ? "" : text).hashCode());
        }
    }
}
