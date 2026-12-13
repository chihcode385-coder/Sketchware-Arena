package pro.sketchware.libraries.resolver;

import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The effective POM of an artifact like Maven / Gradle build it: the parent chain (groupId, version, properties,
 * dependencies and dependencyManagement are inherited), ${property} interpolation, imported BOMs and the versions /
 * scopes / exclusions dependencyManagement fills in.
 */
final class Pom {

    /** A dependency of a POM. */
    static final class Dep {
        String group = "", artifact = "", version = "", scope = "", type = "", classifier = "";
        boolean optional;
        final List<String[]> exclusions = new ArrayList<>();

        String key() {
            return group + ":" + artifact;
        }
    }

    String group = "", artifact = "", version = "", packaging = "jar";
    boolean gradleMetadata;
    @Nullable
    MavenRepos.Repo repo;
    final Map<String, String> properties = new LinkedHashMap<>();
    final Map<String, Dep> managed = new LinkedHashMap<>();
    final List<Dep> dependencies = new ArrayList<>();

    /** Loads (and caches) effective POMs. */
    static final class Loader {
        private final MavenRepos repos;
        private final Map<String, Pom> cache = new ConcurrentHashMap<>();
        private final Map<String, Boolean> missing = new ConcurrentHashMap<>();

        Loader(MavenRepos repos) {
            this.repos = repos;
        }

        @Nullable
        Pom load(String group, String artifact, String version) {
            return load(group, artifact, version, 0);
        }

        @Nullable
        private Pom load(String group, String artifact, String version, int depth) {
            String key = group + ":" + artifact + ":" + version;
            Pom cached = cache.get(key);
            if (cached != null) return cached;
            if (missing.containsKey(key) || depth > 12 || version.isEmpty()) return null;
            MavenRepos.Fetched fetched = repos.fetch(group, MavenRepos.file(group, artifact, version, null, "pom"), null);
            if (fetched == null) {
                missing.put(key, true);
                return null;
            }
            Pom pom;
            try {
                pom = parse(fetched.text(), depth);
            } catch (Exception e) {
                missing.put(key, true);
                return null;
            }
            pom.repo = fetched.repo;
            if (pom.group.isEmpty()) pom.group = group;
            if (pom.artifact.isEmpty()) pom.artifact = artifact;
            if (pom.version.isEmpty()) pom.version = version;
            cache.put(key, pom);
            return pom;
        }

        private Pom parse(String text, int depth) throws Exception {
            XmlNode project = XmlNode.parse(text);
            Pom pom = new Pom();
            pom.gradleMetadata = text.contains("published-with-gradle-metadata");
            Pom parent = null;
            XmlNode parentNode = project.child("parent");
            if (parentNode != null) {
                parent = load(parentNode.text("groupId"), parentNode.text("artifactId"), parentNode.text("version"), depth + 1);
            }
            if (parent != null) pom.properties.putAll(parent.properties);
            pom.group = project.text("groupId");
            pom.version = project.text("version");
            pom.artifact = project.text("artifactId");
            if (pom.group.isEmpty() && parentNode != null) pom.group = parentNode.text("groupId");
            if (pom.version.isEmpty() && parentNode != null) pom.version = parentNode.text("version");
            XmlNode props = project.child("properties");
            if (props != null) for (XmlNode p : props.children) pom.properties.put(p.name, p.text());
            for (String prefix : new String[]{"project.", "pom.", ""}) {
                pom.properties.put(prefix + "groupId", pom.group);
                pom.properties.put(prefix + "version", pom.version);
                pom.properties.put(prefix + "artifactId", pom.artifact);
            }
            if (parentNode != null) {
                pom.properties.put("project.parent.version", parentNode.text("version"));
                pom.properties.put("project.parent.groupId", parentNode.text("groupId"));
                pom.properties.put("parent.version", parentNode.text("version"));
            }
            pom.group = pom.interpolate(pom.group);
            pom.version = pom.interpolate(pom.version);
            String packaging = pom.interpolate(project.text("packaging"));
            pom.packaging = packaging.isEmpty() ? "jar" : packaging;

            // dependencyManagement: the parent's, the own entries, then imported BOMs (they don't override)
            if (parent != null) pom.managed.putAll(parent.managed);
            List<Dep> imports = new ArrayList<>();
            XmlNode managedNode = project.path("dependencyManagement", "dependencies");
            if (managedNode != null) {
                for (XmlNode d : managedNode.children("dependency")) {
                    Dep dep = pom.dep(d);
                    if ("import".equals(dep.scope) && "pom".equals(dep.type)) imports.add(dep);
                    else pom.managed.put(dep.key(), dep);
                }
            }
            for (Dep bomDep : imports) {
                Pom bom = load(bomDep.group, bomDep.artifact, bomDep.version, depth + 1);
                if (bom == null) continue;
                for (Map.Entry<String, Dep> e : bom.managed.entrySet()) pom.managed.putIfAbsent(e.getKey(), e.getValue());
            }

            // dependencies: inherited from the parent, the own ones replace them
            Map<String, Dep> deps = new LinkedHashMap<>();
            if (parent != null) for (Dep d : parent.dependencies) deps.put(d.key() + ":" + d.classifier, d);
            XmlNode depsNode = project.child("dependencies");
            if (depsNode != null) {
                for (XmlNode d : depsNode.children("dependency")) {
                    Dep dep = pom.dep(d);
                    Dep m = pom.managed.get(dep.key());
                    if (m != null) {
                        if (dep.version.isEmpty()) dep.version = m.version;
                        if (dep.scope.isEmpty()) dep.scope = m.scope;
                        if (dep.exclusions.isEmpty()) dep.exclusions.addAll(m.exclusions);
                    }
                    deps.put(dep.key() + ":" + dep.classifier, dep);
                }
            }
            pom.dependencies.addAll(deps.values());
            return pom;
        }
    }

    private Dep dep(XmlNode d) {
        Dep dep = new Dep();
        dep.group = interpolate(d.text("groupId"));
        dep.artifact = interpolate(d.text("artifactId"));
        dep.version = interpolate(d.text("version"));
        dep.scope = interpolate(d.text("scope"));
        dep.type = interpolate(d.text("type"));
        dep.classifier = interpolate(d.text("classifier"));
        dep.optional = "true".equalsIgnoreCase(interpolate(d.text("optional")));
        XmlNode exclusions = d.child("exclusions");
        if (exclusions != null) {
            for (XmlNode e : exclusions.children("exclusion")) {
                dep.exclusions.add(new String[]{interpolate(e.text("groupId")), interpolate(e.text("artifactId"))});
            }
        }
        return dep;
    }

    private static final Pattern PROPERTY = Pattern.compile("\\$\\{([^\\}]+)\\}"); // braces escaped: Android ICU regex rejects a bare }

    String interpolate(String value) {
        if (value == null || !value.contains("${")) return value == null ? "" : value;
        String result = value;
        for (int round = 0; round < 6 && result.contains("${"); round++) {
            Matcher m = PROPERTY.matcher(result);
            StringBuffer sb = new StringBuffer();
            boolean any = false;
            while (m.find()) {
                String v = properties.get(m.group(1));
                if (v != null) any = true;
                m.appendReplacement(sb, Matcher.quoteReplacement(v != null ? v : m.group()));
            }
            m.appendTail(sb);
            result = sb.toString();
            if (!any) break;
        }
        return result;
    }
}
