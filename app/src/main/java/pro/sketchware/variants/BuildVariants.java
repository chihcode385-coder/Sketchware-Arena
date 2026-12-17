package pro.sketchware.variants;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.utility.SketchwarePaths;

/**
 * Build variants of a project, like Gradle's product flavors × build types:
 * <ul>
 *     <li>a <b>flavor</b> (free / pro / ...) has an application ID suffix, a version name suffix, an optional version
 *     code and app name, BuildConfig fields and its own sources / resources / assets in
 *     {@code data/<sc_id>/files/variants/<flavor>/{java,res,assets}} (its res and assets override the main ones);</li>
 *     <li>the <b>build type</b> is debug for Run and release for Export; each has a version name suffix and BuildConfig
 *     fields.</li>
 * </ul>
 * Every build gets a {@code <package>.BuildConfig} (DEBUG, APPLICATION_ID, BUILD_TYPE, FLAVOR, VERSION_CODE,
 * VERSION_NAME + the fields) unless the project has its own BuildConfig class.
 * <p>
 * The application ID suffix is applied to exported (release) APKs / AABs only: Run, Apply Changes, the debugger and
 * the inspectors find the app by the project's package name.
 */
public final class BuildVariants {

    public static final class Field {
        public String type = "String";
        public String name = "";
        public String value = "";

        public Field() {
        }

        public Field(String type, String name, String value) {
            this.type = type;
            this.name = name;
            this.value = value;
        }
    }

    public static final class Flavor {
        public String name = "";
        public String applicationIdSuffix = "";
        public String versionNameSuffix = "";
        /** empty = the project's version code */
        public String versionCode = "";
        /** empty = the project's app name */
        public String appName = "";
        public List<Field> fields = new ArrayList<>();
    }

    public static final class BuildType {
        public String versionNameSuffix = "";
        public List<Field> fields = new ArrayList<>();
    }

    public static final class Config {
        /** name of the active flavor, "" = none */
        public String active = "";
        public List<Flavor> flavors = new ArrayList<>();
        public BuildType debug = new BuildType();
        public BuildType release = new BuildType();

        public Flavor flavor(String name) {
            if (name == null || name.isEmpty() || flavors == null) return null;
            for (Flavor f : flavors) if (name.equals(f.name)) return f;
            return null;
        }

        public Flavor activeFlavor() {
            return flavor(active);
        }

        void normalize() {
            if (flavors == null) flavors = new ArrayList<>();
            if (debug == null) debug = new BuildType();
            if (release == null) release = new BuildType();
            if (active == null || flavor(active) == null) active = "";
            for (Flavor f : flavors) {
                if (f.fields == null) f.fields = new ArrayList<>();
                if (f.applicationIdSuffix == null) f.applicationIdSuffix = "";
                if (f.versionNameSuffix == null) f.versionNameSuffix = "";
                if (f.versionCode == null) f.versionCode = "";
                if (f.appName == null) f.appName = "";
            }
            if (debug.fields == null) debug.fields = new ArrayList<>();
            if (release.fields == null) release.fields = new ArrayList<>();
            if (debug.versionNameSuffix == null) debug.versionNameSuffix = "";
            if (release.versionNameSuffix == null) release.versionNameSuffix = "";
        }
    }

    public static final String[] FIELD_TYPES = {"String", "boolean", "int", "long", "float", "double", "char"};
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern FLAVOR_NAME = Pattern.compile("[a-z][A-Za-z0-9]*");
    private static final Pattern SUFFIX = Pattern.compile("(\\.[A-Za-z_][A-Za-z0-9_]*)*");
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private BuildVariants() {
    }

    // ------------------------------------------------------------------ storage

    public static File dataDir(String scId) {
        return new File(SketchwarePaths.getRootPath() + File.separator + "data" + File.separator + scId);
    }

    static File configFile(String scId) {
        return new File(dataDir(scId), "build_variants.json");
    }

    public static Config load(String scId) {
        Config config = null;
        File file = configFile(scId);
        if (file.isFile()) {
            try {
                config = GSON.fromJson(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8), Config.class);
            } catch (Exception ignored) {
            }
        }
        if (config == null) config = new Config();
        config.normalize();
        return config;
    }

    public static void save(String scId, Config config) throws IOException {
        config.normalize();
        File file = configFile(scId);
        File parent = file.getParentFile();
        if (parent != null) parent.mkdirs();
        Files.write(file.toPath(), GSON.toJson(config).getBytes(StandardCharsets.UTF_8));
    }

    /** {@code data/<sc_id>/files/variants/<flavor>} */
    public static File flavorDir(String scId, String flavor) {
        return new File(dataDir(scId), "files" + File.separator + "variants" + File.separator + flavor);
    }

    // ------------------------------------------------------------------ validation

    public static boolean isValidFlavorName(String name) {
        return name != null && FLAVOR_NAME.matcher(name).matches() && !name.equals("main") && !name.equals("debug")
                && !name.equals("release") && !name.equals("test") && !name.equals("androidTest");
    }

    public static boolean isValidSuffix(String suffix) {
        return suffix == null || suffix.isEmpty() || SUFFIX.matcher(suffix).matches();
    }

    public static boolean isValidFieldName(String name) {
        return name != null && IDENTIFIER.matcher(name).matches();
    }

    /**
     * Fields written one per line as {@code type NAME = value} (e.g. {@code boolean IS_PRO = true},
     * {@code String API_URL = "https://..."}).
     */
    public static List<Field> parseFields(String text, List<String> errors) {
        List<Field> out = new ArrayList<>();
        if (text == null) return out;
        Pattern line = Pattern.compile("^\\s*(\\w+)\\s+([A-Za-z_]\\w*)\\s*=\\s*(.*?)\\s*;?\\s*$");
        int number = 0;
        for (String raw : text.split("\n")) {
            number++;
            if (raw.trim().isEmpty() || raw.trim().startsWith("//")) continue;
            Matcher m = line.matcher(raw);
            String type = m.matches() ? normalizeType(m.group(1)) : null;
            if (type == null) {
                if (errors != null) errors.add(number + ": " + raw.trim());
                continue;
            }
            out.add(new Field(type, m.group(2), m.group(3)));
        }
        return out;
    }

    public static String formatFields(List<Field> fields) {
        StringBuilder sb = new StringBuilder();
        if (fields == null) return "";
        for (Field f : fields) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(f.type).append(' ').append(f.name).append(" = ").append(f.value);
        }
        return sb.toString();
    }

    private static String normalizeType(String type) {
        for (String t : FIELD_TYPES) if (t.equalsIgnoreCase(type)) return t;
        return null;
    }

    // ------------------------------------------------------------------ build

    public static Flavor activeFlavor(String scId) {
        if (scId == null) return null;
        return load(scId).activeFlavor();
    }

    /** "freeDebug", "proRelease", "debug" (no flavor) */
    public static String variantName(String scId, boolean debug) {
        Flavor f = activeFlavor(scId);
        String type = debug ? "debug" : "release";
        if (f == null) return type;
        return f.name + Character.toUpperCase(type.charAt(0)) + type.substring(1);
    }

    /** Java / Kotlin source dirs of the active flavor that exist. */
    public static List<File> sourceDirs(String scId) {
        List<File> out = new ArrayList<>();
        Flavor f = activeFlavor(scId);
        if (f == null) return out;
        for (String name : new String[]{"java", "kotlin"}) {
            File dir = new File(flavorDir(scId, f.name), name);
            if (dir.isDirectory()) out.add(dir);
        }
        return out;
    }

    /** The active flavor's res folder, null if there is none / it is empty. */
    public static File resDir(String scId) {
        Flavor f = activeFlavor(scId);
        if (f == null) return null;
        File dir = new File(flavorDir(scId, f.name), "res");
        String[] children = dir.list();
        return children != null && children.length > 0 ? dir : null;
    }

    public static File assetsDir(String scId) {
        Flavor f = activeFlavor(scId);
        if (f == null) return null;
        File dir = new File(flavorDir(scId, f.name), "assets");
        String[] children = dir.list();
        return children != null && children.length > 0 ? dir : null;
    }

    public static String versionCode(String scId, String base) {
        String code = base == null || base.isEmpty() ? "1" : base;
        Flavor f = activeFlavor(scId);
        if (f != null && f.versionCode != null && f.versionCode.trim().matches("\\d+")) code = f.versionCode.trim();
        return code;
    }

    public static String versionName(String scId, String base, boolean debug) {
        String name = base == null || base.isEmpty() ? "1.0" : base;
        if (scId == null) return name;
        Config config = load(scId);
        Flavor f = config.activeFlavor();
        if (f != null) name += f.versionNameSuffix;
        name += (debug ? config.debug : config.release).versionNameSuffix;
        return name;
    }

    /** The exported app's application ID (package + flavor suffix), null if it is the package name. */
    public static String releaseApplicationId(String scId, String packageName) {
        Flavor f = activeFlavor(scId);
        if (f == null || f.applicationIdSuffix == null || f.applicationIdSuffix.isEmpty()) return null;
        if (!isValidSuffix(f.applicationIdSuffix)) return null;
        return packageName + f.applicationIdSuffix;
    }

    /** values/*.xml overriding app_name for the active flavor, null if the flavor keeps the app name. */
    public static String generatedValues(String scId) {
        Flavor f = activeFlavor(scId);
        if (f == null || f.appName == null || f.appName.trim().isEmpty()) return null;
        return "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n<resources>\n    <string name=\"app_name\">"
                + escapeXml(f.appName.trim()) + "</string>\n</resources>\n";
    }

    /** Source of {@code <package>.BuildConfig}. */
    public static String buildConfigSource(String scId, String packageName, String applicationId, boolean debug,
                                           String versionCode, String versionName) {
        Config config = scId == null ? new Config() : load(scId);
        Flavor f = config.activeFlavor();
        StringBuilder sb = new StringBuilder();
        sb.append("package ").append(packageName).append(";\n\n")
                .append("/** Generated by Sketchware (Build variants). */\n")
                .append("public final class BuildConfig {\n")
                .append("    public static final boolean DEBUG = ").append(debug).append(";\n")
                .append("    public static final String APPLICATION_ID = ").append(javaString(applicationId)).append(";\n")
                .append("    public static final String BUILD_TYPE = ").append(javaString(debug ? "debug" : "release")).append(";\n")
                .append("    public static final String FLAVOR = ").append(javaString(f == null ? "" : f.name)).append(";\n")
                .append("    public static final int VERSION_CODE = ").append(versionCode.matches("\\d+") ? versionCode : "1").append(";\n")
                .append("    public static final String VERSION_NAME = ").append(javaString(versionName)).append(";\n");
        List<String> declared = new ArrayList<>(java.util.Arrays.asList("DEBUG", "APPLICATION_ID", "BUILD_TYPE", "FLAVOR", "VERSION_CODE", "VERSION_NAME"));
        List<Field> fields = new ArrayList<>((debug ? config.debug : config.release).fields);
        if (f != null) fields.addAll(f.fields);
        for (Field field : fields) {
            if (!isValidFieldName(field.name) || declared.contains(field.name)) continue;
            String literal = literal(field.type, field.value);
            if (literal == null) continue;
            declared.add(field.name);
            sb.append("    public static final ").append(field.type).append(' ').append(field.name)
                    .append(" = ").append(literal).append(";\n");
        }
        return sb.append("}\n").toString();
    }

    /** A Java literal for the field, null if the value doesn't fit the type. */
    static String literal(String type, String value) {
        String v = value == null ? "" : value.trim();
        switch (type) {
            case "String":
                if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) return v;
                return javaString(v);
            case "boolean":
                v = v.toLowerCase(Locale.ROOT);
                return v.equals("true") || v.equals("false") ? v : null;
            case "int":
                return v.matches("-?\\d+") || v.matches("0x[0-9A-Fa-f]+") ? v : null;
            case "long":
                if (v.endsWith("L") || v.endsWith("l")) v = v.substring(0, v.length() - 1);
                return v.matches("-?\\d+") ? v + "L" : null;
            case "float":
                if (v.endsWith("f") || v.endsWith("F")) v = v.substring(0, v.length() - 1);
                return v.matches("-?\\d+(\\.\\d+)?") ? v + "f" : null;
            case "double":
                return v.matches("-?\\d+(\\.\\d+)?") ? v : null;
            case "char":
                if (v.length() == 3 && v.startsWith("'") && v.endsWith("'")) return v;
                return v.length() == 1 ? (v.equals("'") || v.equals("\\") ? "'\\" + v + "'" : "'" + v + "'") : null;
            default:
                return null;
        }
    }

    static String javaString(String s) {
        StringBuilder sb = new StringBuilder("\"");
        for (char c : (s == null ? "" : s).toCharArray()) {
            switch (c) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> sb.append(c);
            }
        }
        return sb.append('"').toString();
    }

    private static String escapeXml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("'", "\\'").replace("\"", "\\\"");
    }

    /**
     * Manifest of an exported app with another application ID: content provider authorities starting with the
     * package name get the application ID (so two flavors can be installed together, and
     * {@code getPackageName() + ".provider"} keeps matching).
     */
    public static String renameAuthorities(String manifest, String packageName, String applicationId) {
        Matcher m = Pattern.compile("(android:authorities\\s*=\\s*\")([^\"]*)(\")").matcher(manifest);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            StringBuilder value = new StringBuilder();
            for (String authority : m.group(2).split(";")) {
                if (value.length() > 0) value.append(';');
                if (authority.equals(packageName) || authority.startsWith(packageName + ".")) {
                    value.append(applicationId).append(authority.substring(packageName.length()));
                } else {
                    value.append(authority);
                }
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + value + m.group(3)));
        }
        m.appendTail(sb);
        return sb.toString();
    }
}
