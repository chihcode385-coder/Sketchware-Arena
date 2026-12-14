package pro.sketchware.libraries.resolver;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Libraries in text copied from a README / tutorial / Android project: build.gradle (Groovy or Kotlin DSL),
 * gradle/libs.versions.toml, Maven {@code <dependency>} blocks or plain "group:artifact:version" lines.
 * <p>
 * Regexes escape every brace: Android's ICU regex engine rejects a bare <code>}</code>.
 */
public final class GradleText {

    public static final class Parsed {
        /** implementation / api / runtimeOnly / *Implementation (not test) */
        public final List<LibraryResolver.Coord> libraries = new ArrayList<>();
        /** platform(…) / enforcedPlatform(…) BOMs: versions of the libraries declared without one */
        public final List<LibraryResolver.Coord> platforms = new ArrayList<>();
        /** kapt / ksp / annotationProcessor */
        public final List<LibraryResolver.Coord> processors = new ArrayList<>();
        /** maven { url … } repositories */
        public final List<String> repositories = new ArrayList<>();
        /** declarations left out, with the reason */
        public final List<String> skipped = new ArrayList<>();
        /** coreLibraryDesugaring / isCoreLibraryDesugaringEnabled */
        public boolean desugaring;

        public boolean isEmpty() {
            return libraries.isEmpty() && processors.isEmpty() && platforms.isEmpty();
        }
    }

    private GradleText() {
    }

    private static final Pattern BLOCK_COMMENT = Pattern.compile("(?s)/\\*.*?\\*/");
    private static final Pattern LINE_COMMENT = Pattern.compile("(?m)(^|\\s)//.*$");
    /** configuration name, then the rest of the line */
    private static final Pattern DECLARATION = Pattern.compile(
            "(?m)^\\s*([a-zA-Z]*(?:[iI]mplementation|[aA]pi|[rR]untimeOnly|[cC]ompileOnly|kapt|ksp|annotationProcessor|coreLibraryDesugaring|compile))\\b\\s*(\\(?.*)$");
    private static final Pattern STRING = Pattern.compile("[\"']([^\"'\\n]+)[\"']");
    private static final Pattern GROOVY_MAP = Pattern.compile(
            "group\\s*[:=]\\s*[\"']([^\"']+)[\"']\\s*,\\s*name\\s*[:=]\\s*[\"']([^\"']+)[\"'](?:\\s*,\\s*version\\s*[:=]\\s*[\"']([^\"']+)[\"'])?");
    private static final Pattern CATALOG_REF = Pattern.compile("\\blibs\\.([A-Za-z0-9_.\\-]+?)(?:\\.get\\(\\))?(?=[\\s)\\}]|$)");
    private static final Pattern VARIABLE_ASSIGNMENT = Pattern.compile(
            "(?m)(?:^|[\\s,\\{(])(?:ext\\.|def\\s+|val\\s+|var\\s+|const\\s+val\\s+|extra\\[[\"']|set\\(\\s*[\"'])?([A-Za-z_][\\w.]*)[\"']?\\]?\\s*[=,]\\s*[\"']([\\w.\\-+]+)[\"']");
    private static final Pattern VARIABLE_USE = Pattern.compile("\\$\\{?([A-Za-z_][\\w.]*)(?:\\.get\\(\\))?\\}?");
    private static final Pattern MAVEN_REPO = Pattern.compile(
            "maven\\s*(?:\\(\\s*(?:url\\s*=\\s*)?(?:uri\\s*\\(\\s*)?[\"']([^\"']+)[\"']"
                    + "|\\{[^\\}]*?(?:url|setUrl)\\s*(?:=\\s*)?\\(?\\s*(?:uri\\s*\\(\\s*)?[\"']([^\"']+)[\"'])");
    private static final Pattern XML_DEPENDENCY = Pattern.compile("(?s)<dependency>(.*?)</dependency>");
    private static final Pattern XML_REPOSITORY_URL = Pattern.compile("(?s)<repository>.*?<url>\\s*([^<\\s]+)\\s*</url>");
    private static final Pattern PLAIN = Pattern.compile("(?m)^\\s*[\"']?([\\w.\\-]+:[\\w.\\-]+(?::[\\w.\\-+\\[\\](),]+)?(?::[\\w.\\-]+)?(?:@\\w+)?)[\"']?\\s*$");
    private static final Pattern TOML_SECTION = Pattern.compile("(?m)^\\s*\\[([A-Za-z\\-]+)\\]\\s*$");
    private static final Pattern XML_COMMENT = Pattern.compile("(?s)<!--.*?-->");
    /** sections of a pom.xml whose groupId / artifactId / version aren't the project's own */
    private static final Pattern POM_NESTED = Pattern.compile(
            "(?s)<(parent|dependencies|dependency|dependencyManagement|plugin|extension|exclusion|repository|pluginRepository|profile|developer|contributor|license|mailingList|build|reporting|profiles|exclusions|plugins|pluginRepositories|repositories|distributionManagement|modules|developers|contributors|licenses|scm|organization|issueManagement|ciManagement|mailingLists)\\b[^>]*>.*?</\\1>");
    private static final Pattern XML_PROPERTIES = Pattern.compile("(?s)<properties>(.*?)</properties>");
    private static final Pattern XML_PROPERTY = Pattern.compile("<([A-Za-z_][\\w.\\-]*)>\\s*([^<]*?)\\s*</\\1>");
    private static final Pattern TOML_ENTRY = Pattern.compile("(?m)^\\s*([A-Za-z0-9_.\\-]+)\\s*=\\s*(.+?)\\s*$");

    public static Parsed parse(String text) {
        Parsed out = new Parsed();
        if (text == null || text.trim().isEmpty()) return out;
        String clean = LINE_COMMENT.matcher(BLOCK_COMMENT.matcher(XML_COMMENT.matcher(text).replaceAll("")).replaceAll(""))
                .replaceAll("$1");
        Map<String, String> variables = variables(clean);
        LibraryResolver.Coord project = pomProject(clean, variables);
        Catalog catalog = Catalog.read(clean, variables);
        Map<String, LibraryResolver.Coord> libraries = new LinkedHashMap<>();
        Map<String, LibraryResolver.Coord> processors = new LinkedHashMap<>();
        Map<String, LibraryResolver.Coord> platforms = new LinkedHashMap<>();

        // repositories
        Set<String> repos = new LinkedHashSet<>();
        Matcher repo = MAVEN_REPO.matcher(clean);
        while (repo.find()) {
            String url = repo.group(1) != null ? repo.group(1) : repo.group(2);
            if (url != null && url.matches("https?://\\S+") && !url.contains("$")) repos.add(trimSlash(url));
        }
        Matcher xmlRepo = XML_REPOSITORY_URL.matcher(clean);
        while (xmlRepo.find()) if (xmlRepo.group(1).matches("https?://\\S+")) repos.add(trimSlash(xmlRepo.group(1)));
        if (clean.contains("jitpack.io")) repos.add("https://jitpack.io");
        out.repositories.addAll(repos);
        if (clean.contains("coreLibraryDesugaringEnabled") && clean.matches("(?s).*coreLibraryDesugaringEnabled\\s*=?\\s*true.*")) {
            out.desugaring = true;
        }

        // Gradle declarations
        boolean declarations = false;
        Matcher d = DECLARATION.matcher(clean);
        while (d.find()) {
            String configuration = d.group(1);
            String value = d.group(2).trim();
            if (value.startsWith("(")) value = value.substring(1).trim();
            if (value.isEmpty() || value.startsWith("=") || value.startsWith("{")) continue; // a property / block
            declarations = true;
            String lower = configuration.toLowerCase();
            if (configuration.equals("coreLibraryDesugaring")) {
                out.desugaring = true;
                continue;
            }
            if (value.startsWith("files(") || value.startsWith("fileTree(") || value.startsWith("project(")
                    || value.startsWith("kotlin(") || value.startsWith("gradleApi(")) {
                out.skipped.add(configuration + " " + shorten(value) + ": not a Maven library");
                continue;
            }
            boolean platform = value.startsWith("platform(") || value.startsWith("enforcedPlatform(");
            List<LibraryResolver.Coord> coords = coordinates(value, variables, catalog);
            if (coords.isEmpty()) {
                out.skipped.add(configuration + " " + shorten(value) + ": no library found");
                continue;
            }
            for (LibraryResolver.Coord c : coords) {
                String key = c.group + ":" + c.artifact;
                if (lower.startsWith("test") || lower.startsWith("androidtest") || lower.contains("testimplementation")) {
                    out.skipped.add(configuration + " " + c + ": test library");
                } else if (configuration.equals("kapt") || configuration.equals("ksp") || lower.endsWith("annotationprocessor")) {
                    processors.putIfAbsent(key, c);
                } else if (lower.endsWith("compileonly")) {
                    out.skipped.add(configuration + " " + c + ": compile only (not in the app)");
                } else if (platform || c.artifact.endsWith("-bom")) {
                    platforms.putIfAbsent(key, c);
                } else {
                    libraries.putIfAbsent(key, c);
                }
            }
        }

        // Sketchware Arena: a whole pom.xml (or most of it) – the library is the project itself, its
        // dependencies come with it (the resolver reads the POM again); a <packaging>pom</packaging> BOM
        // gives the versions of the libraries listed next to it
        boolean pomPlatform = project != null && xml(stripNested(clean), "packaging").equals("pom");
        if (project != null && !pomPlatform) {
            libraries.putIfAbsent(project.group + ":" + project.artifact, project);
            declarations = true;
        } else if (pomPlatform) {
            platforms.putIfAbsent(project.group + ":" + project.artifact, project);
            declarations = true;
        }

        // Maven <dependency> blocks
        Matcher x = XML_DEPENDENCY.matcher(clean);
        while (x.find()) {
            String block = x.group(1);
            String g = xml(block, "groupId"), a = xml(block, "artifactId"), v = interpolate(xml(block, "version"), variables);
            if (g.isEmpty() || a.isEmpty()) continue;
            declarations = true;
            String scope = xml(block, "scope");
            if (project != null && !pomPlatform) {
                if (!(scope.equals("test") || scope.equals("provided") || scope.equals("system") || xml(block, "optional").equals("true"))) {
                    out.skipped.add(g + ":" + a + (v.isEmpty() ? "" : ":" + v) + ": comes with " + project.artifact);
                }
                continue;
            }
            if (scope.equals("test") || scope.equals("provided") || scope.equals("system")) {
                out.skipped.add(g + ":" + a + ": scope " + scope);
                continue;
            }
            LibraryResolver.Coord c = new LibraryResolver.Coord(g, a, v, xml(block, "classifier"),
                    xml(block, "type").equals("aar") ? "aar" : "");
            if (scope.equals("import") || xml(block, "type").equals("pom")) platforms.putIfAbsent(g + ":" + a, c);
            else libraries.putIfAbsent(g + ":" + a, c);
        }

        // a pasted version catalog alone: all its libraries
        if (!declarations && !catalog.libraries.isEmpty()) {
            for (Map.Entry<String, String> e : catalog.libraries.entrySet()) {
                LibraryResolver.Coord c = coord(e.getValue());
                if (c == null) continue;
                String key = c.group + ":" + c.artifact;
                if (c.artifact.endsWith("-bom")) platforms.putIfAbsent(key, c);
                else if (c.artifact.endsWith("-compiler") || c.artifact.equals("compiler")) processors.putIfAbsent(key, c);
                else libraries.putIfAbsent(key, c);
            }
            declarations = true;
        }

        // plain coordinates, one per line
        if (!declarations) {
            Matcher p = PLAIN.matcher(clean);
            while (p.find()) {
                LibraryResolver.Coord c = coord(interpolate(p.group(1), variables));
                if (c != null) libraries.putIfAbsent(c.group + ":" + c.artifact, c);
            }
        }

        out.libraries.addAll(libraries.values());
        out.processors.addAll(processors.values());
        out.platforms.addAll(platforms.values());
        return out;
    }

    /** The libraries of one declaration's value. */
    private static List<LibraryResolver.Coord> coordinates(String value, Map<String, String> variables, Catalog catalog) {
        List<LibraryResolver.Coord> out = new ArrayList<>();
        Matcher ref = CATALOG_REF.matcher(value);
        if (ref.find()) {
            for (String c : catalog.resolve(ref.group(1))) {
                LibraryResolver.Coord coord = coord(c);
                if (coord != null) out.add(coord);
            }
            return out;
        }
        Matcher map = GROOVY_MAP.matcher(value);
        if (map.find()) {
            String version = map.group(3) == null ? "" : interpolate(map.group(3), variables);
            out.add(new LibraryResolver.Coord(map.group(1), map.group(2), version, "", ""));
            return out;
        }
        // Kotlin DSL named arguments: (group = "g", name = "a", version = "v")
        String g = named(value, "group"), a = named(value, "name");
        if (g != null && a != null) {
            String v = named(value, "version");
            out.add(new LibraryResolver.Coord(g, a, v == null ? "" : interpolate(v, variables), "", ""));
            return out;
        }
        Matcher s = STRING.matcher(value);
        if (s.find()) {
            LibraryResolver.Coord c = coord(interpolate(s.group(1), variables));
            if (c != null) out.add(c);
        }
        return out;
    }

    @Nullable
    private static String named(String value, String name) {
        Matcher m = Pattern.compile("\\b" + name + "\\s*=\\s*[\"']([^\"']+)[\"']").matcher(value);
        return m.find() ? m.group(1) : null;
    }

    /** "g:a[:v[:classifier]][@ext]" (version "" when there is none: a BOM may manage it). */
    @Nullable
    static LibraryResolver.Coord coord(String text) {
        if (text == null) return null;
        String s = text.trim();
        if (s.contains("$")) return null; // an unknown variable
        String ext = "";
        int at = s.indexOf('@');
        if (at > 0) {
            ext = s.substring(at + 1).trim();
            s = s.substring(0, at);
        }
        String[] p = s.split(":");
        if (p.length < 2 || p.length > 4) return null;
        for (String part : p) if (part.trim().isEmpty() || part.contains(" ")) return null;
        if (!p[0].contains(".") && !p[0].matches("[\\w\\-]+")) return null;
        return new LibraryResolver.Coord(p[0], p[1], p.length > 2 ? p[2] : "", p.length > 3 ? p[3] : "", ext);
    }

    /** The project's own groupId:artifactId:version of a pasted pom.xml, or null (no top-level artifactId). */
    @Nullable
    private static LibraryResolver.Coord pomProject(String text, Map<String, String> variables) {
        if (!text.contains("<artifactId>")) return null;
        String top = stripNested(text);
        String artifact = xml(top, "artifactId");
        if (artifact.isEmpty()) return null;
        String parent = "";
        Matcher pm = Pattern.compile("(?s)<parent>(.*?)</parent>").matcher(text);
        if (pm.find()) parent = pm.group(1);
        String group = xml(top, "groupId");
        if (group.isEmpty()) group = xml(parent, "groupId");
        String version = xml(top, "version");
        if (version.isEmpty()) version = xml(parent, "version");
        variables.putIfAbsent("project.groupId", group);
        variables.putIfAbsent("project.artifactId", artifact);
        variables.putIfAbsent("project.version", version);
        variables.putIfAbsent("pom.version", version);
        variables.putIfAbsent("version", version);
        variables.putIfAbsent("project.parent.version", xml(parent, "version"));
        if (group.isEmpty()) return null;
        version = interpolate(version, variables);
        return new LibraryResolver.Coord(group, artifact, version.isEmpty() || version.contains("$") ? "+" : version, "", "");
    }

    private static String stripNested(String text) {
        String out = text, before;
        do {
            before = out;
            out = POM_NESTED.matcher(out).replaceAll("");
        } while (!out.equals(before));
        return XML_PROPERTIES.matcher(out).replaceAll("");
    }

    /**
     * Sketchware Arena: the one library of a single-library field (the download dialog / Maven search) –
     * "group:artifact:version", a Gradle line, a Maven {@code <dependency>} or a whole pom.xml.
     * Null if the text names no library; the first one if it names several.
     */
    @Nullable
    public static LibraryResolver.Coord single(@Nullable String text) {
        if (text == null || text.trim().isEmpty()) return null;
        String t = text.trim();
        if (!t.contains("\n") && !t.contains("<") && !t.contains("(") && !t.contains(" ")) {
            LibraryResolver.Coord c = LibraryResolver.Coord.parse(t);
            if (c != null) return c;
        }
        Parsed parsed = parse(t);
        LibraryResolver.Coord c = !parsed.libraries.isEmpty() ? parsed.libraries.get(0)
                : !parsed.processors.isEmpty() ? parsed.processors.get(0) : null;
        if (c == null) return null;
        String version = c.version.isEmpty() || c.version.contains("$") ? "+" : c.version;
        return new LibraryResolver.Coord(c.group, c.artifact, version, c.classifier, c.ext);
    }

    private static Map<String, String> variables(String text) {
        Map<String, String> vars = new HashMap<>();
        /* Maven <properties> */
        Matcher props = XML_PROPERTIES.matcher(text);
        while (props.find()) {
            Matcher p = XML_PROPERTY.matcher(props.group(1));
            while (p.find()) vars.putIfAbsent(p.group(1), p.group(2));
        }
        Matcher m = VARIABLE_ASSIGNMENT.matcher(text);
        while (m.find()) {
            String name = m.group(1);
            if (name.equals("version") || name.equals("group") || name.equals("name") || name.equals("module")) continue;
            vars.putIfAbsent(name, m.group(2));
            int dot = name.lastIndexOf('.');
            if (dot > 0) vars.putIfAbsent(name.substring(dot + 1), m.group(2));
        }
        return vars;
    }

    static String interpolate(String value, Map<String, String> variables) {
        if (value == null || !value.contains("$")) return value == null ? "" : value;
        Matcher m = VARIABLE_USE.matcher(value);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String name = m.group(1);
            if (name.endsWith(".get")) name = name.substring(0, name.length() - 4);
            for (String prefix : new String[]{"rootProject.ext.", "rootProject.extra.", "project.ext.", "ext.", "extra."}) {
                if (name.startsWith(prefix)) name = name.substring(prefix.length());
            }
            if (name.startsWith("libs.versions.")) name = "versions:" + name.substring("libs.versions.".length());
            String v = variables.get(name);
            if (v == null) v = variables.get(name.replace('.', '-'));
            if (v == null && name.contains(".")) v = variables.get(name.substring(name.lastIndexOf('.') + 1));
            m.appendReplacement(sb, Matcher.quoteReplacement(v == null ? m.group() : v));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    private static String xml(String block, String tag) {
        Matcher m = Pattern.compile("<" + tag + ">\\s*([^<]*?)\\s*</" + tag + ">").matcher(block);
        return m.find() ? m.group(1).trim() : "";
    }

    private static String trimSlash(String url) {
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private static String shorten(String s) {
        return s.length() > 60 ? s.substring(0, 60) + "…" : s;
    }

    /** gradle/libs.versions.toml: [versions], [libraries], [bundles] (also when pasted next to build.gradle). */
    static final class Catalog {
        final Map<String, String> libraries = new LinkedHashMap<>();
        final Map<String, List<String>> bundles = new HashMap<>();

        static Catalog read(String text, Map<String, String> variables) {
            Catalog c = new Catalog();
            Map<String, String> versions = new HashMap<>();
            Map<String, String> rawLibraries = new LinkedHashMap<>();
            String section;
            Matcher sm = TOML_SECTION.matcher(text);
            List<int[]> bounds = new ArrayList<>();
            List<String> names = new ArrayList<>();
            while (sm.find()) {
                bounds.add(new int[]{sm.start(), sm.end()});
                names.add(sm.group(1));
            }
            if (names.isEmpty()) return c;
            for (int i = 0; i < names.size(); i++) {
                section = names.get(i);
                int start = bounds.get(i)[1];
                int end = i + 1 < names.size() ? bounds.get(i + 1)[0] : text.length();
                String body = text.substring(start, end);
                Matcher e = TOML_ENTRY.matcher(body);
                while (e.find()) {
                    String key = e.group(1), value = e.group(2);
                    switch (section) {
                        case "versions" -> {
                            Matcher s = STRING.matcher(value);
                            if (s.find()) versions.put(key, s.group(1));
                            else {
                                Matcher strict = Pattern.compile("(?:strictly|require|prefer)\\s*=\\s*[\"']([^\"']+)[\"']").matcher(value);
                                if (strict.find()) versions.put(key, strict.group(1));
                            }
                        }
                        case "libraries" -> rawLibraries.put(key, value);
                        case "bundles" -> {
                            List<String> list = new ArrayList<>();
                            Matcher s = STRING.matcher(value);
                            while (s.find()) list.add(normalize(s.group(1)));
                            c.bundles.put(normalize(key), list);
                        }
                        default -> {
                        }
                    }
                }
            }
            for (Map.Entry<String, String> v : versions.entrySet()) {
                variables.putIfAbsent("versions:" + normalize(v.getKey()), v.getValue());
                variables.putIfAbsent("versions:" + v.getKey(), v.getValue());
            }
            for (Map.Entry<String, String> lib : rawLibraries.entrySet()) {
                String coordinate = library(lib.getValue(), versions);
                if (coordinate != null) c.libraries.put(normalize(lib.getKey()), coordinate);
            }
            return c;
        }

        @Nullable
        private static String library(String value, Map<String, String> versions) {
            String v = value.trim();
            if (!v.startsWith("{")) {
                Matcher s = STRING.matcher(v);
                return s.find() ? s.group(1) : null;
            }
            String module = field(v, "module");
            if (module == null) {
                String g = field(v, "group"), n = field(v, "name");
                if (g == null || n == null) return null;
                module = g + ":" + n;
            }
            String version = field(v, "version");
            if (version == null) {
                Matcher ref = Pattern.compile("version\\.ref\\s*=\\s*[\"']([^\"']+)[\"']").matcher(v);
                if (ref.find()) version = versions.get(ref.group(1));
                if (version == null) {
                    Matcher nested = Pattern.compile("version\\s*=\\s*\\{\\s*ref\\s*=\\s*[\"']([^\"']+)[\"']").matcher(v);
                    if (nested.find()) version = versions.get(nested.group(1));
                }
                if (version == null) {
                    Matcher strict = Pattern.compile("(?:strictly|require|prefer)\\s*=\\s*[\"']([^\"']+)[\"']").matcher(v);
                    if (strict.find()) version = strict.group(1);
                }
            }
            return version == null ? module : module + ":" + version;
        }

        @Nullable
        private static String field(String table, String name) {
            Matcher m = Pattern.compile("(?:^|[\\{,\\s])" + Pattern.quote(name) + "\\s*=\\s*[\"']([^\"']+)[\"']").matcher(table);
            return m.find() ? m.group(1) : null;
        }

        static String normalize(String alias) {
            return alias.replace('-', '.').replace('_', '.').toLowerCase();
        }

        List<String> resolve(String alias) {
            String a = alias.endsWith(".get()") ? alias.substring(0, alias.length() - 6) : alias;
            if (a.startsWith("bundles.")) {
                List<String> out = new ArrayList<>();
                for (String name : bundles.getOrDefault(normalize(a.substring(8)), new ArrayList<>())) {
                    String lib = libraries.get(name);
                    if (lib != null) out.add(lib);
                }
                return out;
            }
            String lib = libraries.get(normalize(a));
            List<String> out = new ArrayList<>();
            if (lib != null) out.add(lib);
            return out;
        }
    }
}
