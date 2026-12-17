package pro.sketchware.importer;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Gradle platforms / Maven BOMs ({@code implementation(platform("androidx.compose:compose-bom:2025.09.01"))}):
 * downloads the BOM's POM and returns the versions it manages, so the versionless dependencies next to it
 * ({@code implementation("androidx.compose.ui:ui")}) get a version.
 * <p>
 * Pure Java (no Android APIs) so it can be tested on the JVM.
 */
public final class GradleBom {

    public interface Logger {
        void log(String message);
    }

    public static final List<String> DEFAULT_REPOSITORIES = List.of(
            "https://dl.google.com/android/maven2", "https://repo1.maven.org/maven2");

    private GradleBom() {
    }

    /**
     * group:artifact → version managed by the BOM (and the BOMs it imports). Empty if it couldn't be downloaded.
     */
    public static Map<String, String> fetch(String group, String artifact, String version, List<String> repositories,
                                            Logger logger) {
        Map<String, String> out = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        fetchInto(group, artifact, version, repositories, logger, out, seen, 0);
        return out;
    }

    private static void fetchInto(String group, String artifact, String version, List<String> repositories,
                                  Logger logger, Map<String, String> out, Set<String> seen, int depth) {
        String key = group + ":" + artifact + ":" + version;
        if (depth > 3 || !seen.add(key)) return;
        String pom = download(group, artifact, version, repositories);
        if (pom == null) {
            logger.log("! BOM not found in the Maven repositories: " + key);
            return;
        }
        Parsed parsed;
        try {
            parsed = parse(pom);
        } catch (Exception e) {
            logger.log("! Couldn't read the BOM " + key + ": " + e.getMessage());
            return;
        }
        for (Map.Entry<String, String> e : parsed.versions.entrySet()) out.putIfAbsent(e.getKey(), e.getValue());
        for (String[] imported : parsed.imports) {
            fetchInto(imported[0], imported[1], imported[2], repositories, logger, out, seen, depth + 1);
        }
    }

    /** The POM text from the first repository that has it, null if none. */
    static String download(String group, String artifact, String version, List<String> repositories) {
        List<String> repos = new ArrayList<>();
        if (repositories != null) repos.addAll(repositories);
        for (String r : DEFAULT_REPOSITORIES) if (!repos.contains(r)) repos.add(r);
        String path = group.replace('.', '/') + "/" + artifact + "/" + version + "/" + artifact + "-" + version + ".pom";
        for (String repo : repos) {
            String base = repo.endsWith("/") ? repo : repo + "/";
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(base + path).openConnection();
                connection.setConnectTimeout(15000);
                connection.setReadTimeout(30000);
                connection.setInstanceFollowRedirects(true);
                if (connection.getResponseCode() != 200) continue;
                try (InputStream in = connection.getInputStream()) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) bytes.write(buffer, 0, n);
                    return new String(bytes.toByteArray(), StandardCharsets.UTF_8);
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        return null;
    }

    static final class Parsed {
        final Map<String, String> versions = new LinkedHashMap<>();
        /** group, artifact, version of {@code <scope>import</scope>} BOMs */
        final List<String[]> imports = new ArrayList<>();
    }

    private static final Pattern PROPERTY = Pattern.compile("\\$\\{([^\\}]+)\\}");

    static Parsed parse(String pom) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(false);
        Document doc = factory.newDocumentBuilder().parse(new ByteArrayInputStream(pom.getBytes(StandardCharsets.UTF_8)));
        Element project = doc.getDocumentElement();

        Map<String, String> properties = new HashMap<>();
        String projectVersion = text(child(project, "version"));
        String projectGroup = text(child(project, "groupId"));
        Element parent = child(project, "parent");
        if (projectVersion == null && parent != null) projectVersion = text(child(parent, "version"));
        if (projectGroup == null && parent != null) projectGroup = text(child(parent, "groupId"));
        if (projectVersion != null) {
            properties.put("project.version", projectVersion);
            properties.put("version", projectVersion);
        }
        if (projectGroup != null) {
            properties.put("project.groupId", projectGroup);
            properties.put("groupId", projectGroup);
        }
        Element props = child(project, "properties");
        if (props != null) {
            NodeList list = props.getChildNodes();
            for (int i = 0; i < list.getLength(); i++) {
                if (list.item(i) instanceof Element e) properties.put(e.getTagName(), e.getTextContent().trim());
            }
        }

        Parsed parsed = new Parsed();
        Element management = child(project, "dependencyManagement");
        Element dependencies = management == null ? null : child(management, "dependencies");
        if (dependencies == null) return parsed;
        NodeList list = dependencies.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            if (!(list.item(i) instanceof Element dependency) || !dependency.getTagName().equals("dependency")) continue;
            String g = resolve(text(child(dependency, "groupId")), properties);
            String a = resolve(text(child(dependency, "artifactId")), properties);
            String v = resolve(text(child(dependency, "version")), properties);
            if (g == null || a == null || v == null || v.contains("${")) continue;
            if (v.startsWith("[") && v.endsWith("]") && !v.contains(",")) v = v.substring(1, v.length() - 1);
            String scope = text(child(dependency, "scope"));
            if ("import".equals(scope)) {
                parsed.imports.add(new String[]{g, a, v});
            } else {
                parsed.versions.putIfAbsent(g + ":" + a, v);
            }
        }
        return parsed;
    }

    private static String resolve(String value, Map<String, String> properties) {
        if (value == null) return null;
        String current = value;
        for (int pass = 0; pass < 5 && current.contains("${"); pass++) {
            Matcher m = PROPERTY.matcher(current);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                String replacement = properties.get(m.group(1));
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement != null ? replacement : m.group()));
            }
            m.appendTail(sb);
            if (sb.toString().equals(current)) break;
            current = sb.toString();
        }
        return current.trim();
    }

    private static Element child(Element parent, String name) {
        if (parent == null) return null;
        NodeList list = parent.getChildNodes();
        for (int i = 0; i < list.getLength(); i++) {
            Node n = list.item(i);
            if (n instanceof Element e && e.getTagName().equals(name)) return e;
        }
        return null;
    }

    private static String text(Element e) {
        if (e == null) return null;
        String t = e.getTextContent();
        return t == null || t.trim().isEmpty() ? null : t.trim();
    }
}
