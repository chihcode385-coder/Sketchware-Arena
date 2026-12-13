package pro.sketchware.libraries;

import org.json.JSONArray;
import org.json.JSONObject;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Searches Maven Central and Google's Maven repository, lists versions and reads the dependencies of a
 * library from its POM. Pure Java (no Android APIs) so it can be tested on the JVM.
 */
public final class MavenSearch {

    public static final String CENTRAL = "https://repo1.maven.org/maven2";
    public static final String GOOGLE = "https://dl.google.com/dl/android/maven2";
    private static final String CENTRAL_SEARCH = "https://search.maven.org/solrsearch/select";

    /** Well known libraries shown before the user types anything. */
    public static final String[][] POPULAR = {
            {"com.github.bumptech.glide", "glide", "Image loading and caching"},
            {"com.squareup.retrofit2", "retrofit", "Type-safe HTTP client"},
            {"com.squareup.retrofit2", "converter-gson", "Gson converter for Retrofit"},
            {"com.squareup.okhttp3", "okhttp", "HTTP client"},
            {"com.google.code.gson", "gson", "JSON to Java objects and back"},
            {"com.airbnb.android", "lottie", "After Effects animations"},
            {"com.squareup.picasso", "picasso", "Image downloading and caching"},
            {"io.coil-kt", "coil", "Kotlin image loading"},
            {"com.google.android.material", "material", "Material Components"},
            {"androidx.recyclerview", "recyclerview", "Efficient lists"},
            {"androidx.swiperefreshlayout", "swiperefreshlayout", "Pull to refresh"},
            {"androidx.viewpager2", "viewpager2", "Swipeable pages"},
            {"androidx.room", "room-runtime", "SQLite object mapping"},
            {"androidx.work", "work-runtime", "Background work"},
            {"de.hdodenhof", "circleimageview", "Circular ImageView"},
            {"com.facebook.shimmer", "shimmer", "Shimmer loading effect"},
            {"org.jsoup", "jsoup", "HTML parser"},
            {"io.reactivex.rxjava3", "rxjava", "Reactive extensions"},
            {"org.jetbrains.kotlinx", "kotlinx-coroutines-android", "Kotlin coroutines for Android"},
            {"com.github.chrisbanes", "PhotoView", "Zoomable ImageView (JitPack)"},
    };

    public static final class Library {
        public final String group;
        public final String artifact;
        public String latestVersion;
        public String packaging;
        public String description;
        public final String repository;
        public List<String> versions;
        public long updated;
        public int versionCount;

        public Library(String group, String artifact, String latestVersion, String repository) {
            this.group = group;
            this.artifact = artifact;
            this.latestVersion = latestVersion;
            this.repository = repository;
        }

        public String coordinate() {
            return group + ":" + artifact;
        }

        public String coordinate(String version) {
            return group + ":" + artifact + ":" + version;
        }

        public boolean isGoogle() {
            return GOOGLE.equals(repository);
        }
    }

    public static final class Dependency {
        public final String group;
        public final String artifact;
        public final String version;
        public final String scope;

        Dependency(String group, String artifact, String version, String scope) {
            this.group = group;
            this.artifact = artifact;
            this.version = version;
            this.scope = scope;
        }

        @Override
        public String toString() {
            return group + ":" + artifact + (version == null || version.isEmpty() ? "" : ":" + version);
        }
    }

    public static final class Details {
        public Library library;
        public String version;
        public String name;
        public String description;
        public String url;
        public String license;
        public String packaging;
        public final List<Dependency> dependencies = new ArrayList<>();
        /** Every dependency reachable from this version (resolved breadth first, nearest version wins) */
        public final List<Dependency> transitive = new ArrayList<>();
        public boolean transitiveIncomplete;
    }

    private static final Map<String, String> CACHE = new ConcurrentHashMap<>();
    private static volatile List<String> googleGroups;
    private static final ExecutorService POOL = Executors.newFixedThreadPool(6);

    private MavenSearch() {
    }

    // ------------------------------------------------------------------ search

    /** Searches both repositories; Google results come first when the query names an AndroidX / Google group. */
    public static List<Library> search(String query, int max) throws IOException {
        query = query.trim();
        if (query.isEmpty()) return new ArrayList<>();
        String[] coordinate = query.split(":");
        if (coordinate.length >= 2 && !coordinate[0].isEmpty() && !coordinate[1].isEmpty()) {
            /* group:artifact[:version] typed directly */
            Library exact = lookup(coordinate[0].trim(), coordinate[1].trim());
            List<Library> result = new ArrayList<>();
            if (exact != null) {
                if (coordinate.length >= 3 && !coordinate[2].trim().isEmpty()) exact.latestVersion = coordinate[2].trim();
                result.add(exact);
            }
            return result;
        }
        final String q = query;
        Future<List<Library>> google = POOL.submit(() -> searchGoogle(q, max));
        Future<List<Library>> central = POOL.submit(() -> searchCentral(q, max));
        List<Library> fromGoogle = get(google);
        List<Library> fromCentral = get(central);
        if (fromGoogle == null && fromCentral == null) throw new IOException("Couldn't reach Maven Central or Google Maven");

        Map<String, Library> merged = new LinkedHashMap<>();
        String lower = q.toLowerCase(Locale.ROOT);
        /* exact artifact name matches first */
        List<Library> all = new ArrayList<>();
        if (fromGoogle != null) all.addAll(fromGoogle);
        if (fromCentral != null) all.addAll(fromCentral);
        for (Library l : all) if (l.artifact.equalsIgnoreCase(lower)) merged.putIfAbsent(l.coordinate(), l);
        if (fromGoogle != null) for (Library l : fromGoogle) merged.putIfAbsent(l.coordinate(), l);
        if (fromCentral != null) for (Library l : fromCentral) merged.putIfAbsent(l.coordinate(), l);
        List<Library> result = new ArrayList<>(merged.values());
        return result.size() > max ? new ArrayList<>(result.subList(0, max)) : result;
    }

    private static <T> T get(Future<T> future) {
        try {
            return future.get(30, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    public static List<Library> searchCentral(String query, int rows) throws IOException {
        String url = CENTRAL_SEARCH + "?q=" + URLEncoder.encode(query, "UTF-8") + "&rows=" + Math.max(rows, 20) + "&wt=json";
        List<Library> list = new ArrayList<>();
        /* search.maven.org sometimes stalls on a request: start another one (slightly different URL, so a
           different cache node) every 2.5 s and use whichever answers first */
        String body = hedged(url, 4, 2500, 12000);
        try {
            JSONArray docs = new JSONObject(body).getJSONObject("response").getJSONArray("docs");
            for (int i = 0; i < docs.length(); i++) {
                JSONObject doc = docs.getJSONObject(i);
                String packaging = doc.optString("p", "jar");
                String artifactId = doc.optString("a");
                /* "pom": Kotlin Multiplatform roots (ktor, okhttp 5, …) — the resolver follows their Gradle module
                   metadata to the -android / -jvm variant; BOMs and parent POMs have nothing to add */
                boolean multiplatformRoot = "pom".equals(packaging) && !artifactId.endsWith("-bom")
                        && !artifactId.endsWith("-parent") && !artifactId.endsWith("-dependencies") && !artifactId.endsWith("-platform");
                if (!"jar".equals(packaging) && !"aar".equals(packaging) && !"bundle".equals(packaging) && !multiplatformRoot) continue;
                Library library = new Library(doc.getString("g"), doc.getString("a"), doc.optString("latestVersion", doc.optString("v")), CENTRAL);
                library.packaging = packaging;
                library.updated = doc.optLong("timestamp");
                library.versionCount = doc.optInt("versionCount");
                list.add(library);
            }
            /* exact artifact names first, the most maintained (most versions) of those first; known libraries on top */
            String lower = query.toLowerCase(Locale.ROOT);
            final List<Library> original = new ArrayList<>(list);
            List<Library> ranked = new ArrayList<>(list);
            ranked.sort((x, y) -> {
                int px = popularRank(x), py = popularRank(y);
                if (px != py) return Integer.compare(px, py);
                boolean ex = x.artifact.equalsIgnoreCase(lower), ey = y.artifact.equalsIgnoreCase(lower);
                if (ex != ey) return ex ? -1 : 1;
                if (ex) return Integer.compare(y.versionCount, x.versionCount);
                return Integer.compare(original.indexOf(x), original.indexOf(y));
            });
            list = ranked;
        } catch (org.json.JSONException e) {
            throw new IOException("Maven Central returned an unexpected response", e);
        }
        return list;
    }

    public static List<Library> searchGoogle(String query, int max) throws IOException {
        List<String> groups = googleGroups();
        String lower = query.toLowerCase(Locale.ROOT).replace(' ', '.');
        String compact = lower.replace("-", "").replace(".", "");
        List<String> candidates = new ArrayList<>();
        for (String group : groups) {
            String g = group.toLowerCase(Locale.ROOT);
            if (g.contains(lower) || g.replace(".", "").contains(compact)) candidates.add(group);
        }
        /* artifacts are often named like their group's last part (androidx.recyclerview:recyclerview) */
        candidates.sort((a, b) -> Integer.compare(a.length(), b.length()));
        if (candidates.size() > 10) candidates = candidates.subList(0, 10);
        if (candidates.isEmpty() && compact.length() >= 3) {
            /* Look into the common groups for artifacts with that name (e.g. "constraintlayout", "material") */
            for (String g : Arrays.asList("com.google.android.material", "androidx.constraintlayout", "androidx.appcompat",
                    "androidx.core", "com.google.android.gms", "com.google.firebase", "androidx.compose.material3")) {
                if (groups.contains(g)) candidates.add(g);
            }
        }
        List<Future<List<Library>>> futures = new ArrayList<>();
        for (String group : candidates) futures.add(POOL.submit(() -> googleGroup(group)));
        List<Library> list = new ArrayList<>();
        for (Future<List<Library>> f : futures) {
            List<Library> libraries = get(f);
            if (libraries == null) continue;
            for (Library l : libraries) {
                String a = l.artifact.toLowerCase(Locale.ROOT);
                String g = l.group.toLowerCase(Locale.ROOT);
                if (a.contains(lower) || a.replace("-", "").contains(compact) || g.contains(lower)) list.add(l);
            }
        }
        list.sort((a, b) -> {
            int sa = googleScore(a, lower), sb = googleScore(b, lower);
            return sa != sb ? Integer.compare(sa, sb) : a.coordinate().compareTo(b.coordinate());
        });
        return list.size() > max ? new ArrayList<>(list.subList(0, max)) : list;
    }

    private static int popularRank(Library l) {
        for (int i = 0; i < POPULAR.length; i++) {
            if (POPULAR[i][0].equals(l.group) && POPULAR[i][1].equals(l.artifact)) return i;
        }
        return POPULAR.length;
    }

    private static int googleScore(Library l, String query) {
        String a = l.artifact.toLowerCase(Locale.ROOT);
        if (a.equals(query)) return 0;
        if (l.group.endsWith("." + a)) return 1;
        if (a.startsWith(query)) return 2;
        if (a.endsWith("-ktx") || a.contains("-test") || a.contains("lint") || a.contains("samples")) return 6;
        return 3;
    }

    public static List<String> googleGroups() throws IOException {
        if (googleGroups != null) return googleGroups;
        Document doc = xml(http(GOOGLE + "/master-index.xml"));
        List<String> groups = new ArrayList<>();
        NodeList children = doc.getDocumentElement().getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element e) groups.add(e.getTagName());
        }
        googleGroups = groups;
        return groups;
    }

    private static List<Library> googleGroup(String group) throws IOException {
        Document doc = xml(http(GOOGLE + "/" + group.replace('.', '/') + "/group-index.xml"));
        List<Library> list = new ArrayList<>();
        NodeList children = doc.getDocumentElement().getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (!(children.item(i) instanceof Element e)) continue;
            List<String> versions = new ArrayList<>(Arrays.asList(e.getAttribute("versions").split(",")));
            Library library = new Library(group, e.getTagName(), latestStable(versions), GOOGLE);
            library.versions = versions;
            list.add(library);
        }
        return list;
    }

    /** Finds one library in Google Maven, Maven Central or JitPack. */
    public static Library lookup(String group, String artifact) {
        try {
            if (googleGroups().contains(group)) {
                for (Library l : googleGroup(group)) if (l.artifact.equals(artifact)) return l;
            }
        } catch (IOException ignored) {
        }
        for (String repo : new String[]{CENTRAL, "https://jitpack.io"}) {
            try {
                List<String> versions = metadataVersions(repo, group, artifact);
                if (!versions.isEmpty()) {
                    Library l = new Library(group, artifact, latestStable(versions), repo);
                    l.versions = versions;
                    return l;
                }
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ versions & POM

    public static List<String> versions(Library library) throws IOException {
        if (library.versions == null || library.versions.isEmpty()) {
            library.versions = metadataVersions(library.repository, library.group, library.artifact);
            if (!library.versions.isEmpty()) {
                String latest = latestStable(library.versions);
                if (latest != null) library.latestVersion = latest;
            }
        }
        List<String> sorted = new ArrayList<>(library.versions);
        Collections.reverse(sorted);
        return sorted;
    }

    private static List<String> metadataVersions(String repo, String group, String artifact) throws IOException {
        Document doc = xml(http(repo + "/" + group.replace('.', '/') + "/" + artifact + "/maven-metadata.xml"));
        List<String> versions = new ArrayList<>();
        NodeList nodes = doc.getElementsByTagName("version");
        for (int i = 0; i < nodes.getLength(); i++) versions.add(nodes.item(i).getTextContent().trim());
        return versions;
    }

    /** Last version without -alpha/-beta/-rc/-SNAPSHOT, or the last one if all are pre-releases. */
    public static String latestStable(List<String> versions) {
        if (versions == null || versions.isEmpty()) return null;
        for (int i = versions.size() - 1; i >= 0; i--) {
            if (isStable(versions.get(i))) return versions.get(i);
        }
        return versions.get(versions.size() - 1);
    }

    public static boolean isStable(String version) {
        String v = version.toLowerCase(Locale.ROOT);
        return !(v.contains("alpha") || v.contains("beta") || v.contains("-rc") || v.contains(".rc") || v.contains("snapshot")
                || v.contains("-m") && v.matches(".*-m\\d+.*") || v.contains("dev") || v.contains("eap") || v.contains("preview"));
    }

    public static Details details(Library library, String version, boolean resolveTransitive) throws IOException {
        Details details = new Details();
        details.library = library;
        details.version = version;
        Pom pom = pom(library.repository, library.group, library.artifact, version);
        details.name = pom.name;
        details.description = pom.description;
        details.url = pom.url;
        details.license = pom.license;
        details.packaging = pom.packaging;
        details.dependencies.addAll(pom.dependencies);
        if (resolveTransitive) resolveTransitive(details, pom);
        return details;
    }

    private static void resolveTransitive(Details details, Pom root) {
        Map<String, Dependency> seen = new LinkedHashMap<>();
        List<Dependency> queue = new ArrayList<>(root.dependencies);
        int fetched = 0;
        while (!queue.isEmpty()) {
            Dependency dep = queue.remove(0);
            String key = dep.group + ":" + dep.artifact;
            if (seen.containsKey(key)) continue;
            seen.put(key, dep);
            if (dep.version == null || dep.version.isEmpty() || dep.version.contains("$")) continue;
            if (fetched >= 60) {
                details.transitiveIncomplete = true;
                continue;
            }
            fetched++;
            try {
                Pom child = pomAnywhere(dep.group, dep.artifact, cleanVersion(dep.version));
                if (child != null) queue.addAll(child.dependencies);
            } catch (IOException ignored) {
            }
        }
        details.transitive.addAll(seen.values());
    }

    /** "[1.0,2.0)" → "1.0"; "1.2.3" stays. */
    static String cleanVersion(String version) {
        String v = version.trim();
        if (v.startsWith("[") || v.startsWith("(")) {
            v = v.substring(1);
            int comma = v.indexOf(',');
            if (comma >= 0) v = v.substring(0, comma);
            v = v.replace("]", "").replace(")", "");
        }
        return v.trim();
    }

    private static Pom pomAnywhere(String group, String artifact, String version) throws IOException {
        boolean google = false;
        try {
            google = googleGroups().contains(group);
        } catch (IOException ignored) {
        }
        String[] repos = google ? new String[]{GOOGLE, CENTRAL} : new String[]{CENTRAL, GOOGLE};
        IOException last = null;
        for (String repo : repos) {
            try {
                return pom(repo, group, artifact, version);
            } catch (IOException e) {
                last = e;
            }
        }
        if (last != null) throw last;
        return null;
    }

    static final class Pom {
        String name, description, url, license, packaging = "jar";
        final List<Dependency> dependencies = new ArrayList<>();
    }

    static Pom pom(String repo, String group, String artifact, String version) throws IOException {
        String path = repo + "/" + group.replace('.', '/') + "/" + artifact + "/" + version + "/" + artifact + "-" + version + ".pom";
        return parsePom(http(path), group, version, repo, 0);
    }

    static Pom parsePom(String text, String group, String version, String repo, int depth) throws IOException {
        Document doc = xml(text);
        Element project = doc.getDocumentElement();
        Pom pom = new Pom();
        pom.name = child(project, "name");
        pom.description = child(project, "description");
        pom.url = child(project, "url");
        String packaging = child(project, "packaging");
        if (packaging != null) pom.packaging = packaging;
        Element licenses = childElement(project, "licenses");
        if (licenses != null) {
            Element license = childElement(licenses, "license");
            if (license != null) pom.license = child(license, "name");
        }

        Map<String, String> properties = new HashMap<>();
        Map<String, String> managed = new HashMap<>();
        /* The parent POM supplies properties and dependencyManagement versions */
        Element parent = childElement(project, "parent");
        String projectVersion = child(project, "version");
        String projectGroup = child(project, "groupId");
        if (parent != null) {
            String pg = child(parent, "groupId"), pa = child(parent, "artifactId"), pv = child(parent, "version");
            if (projectVersion == null) projectVersion = pv;
            if (projectGroup == null) projectGroup = pg;
            if (depth < 3 && pg != null && pa != null && pv != null) {
                try {
                    String parentText = http(repo + "/" + pg.replace('.', '/') + "/" + pa + "/" + pv + "/" + pa + "-" + pv + ".pom");
                    collectManaged(xml(parentText).getDocumentElement(), properties, managed, repo, depth + 1);
                } catch (IOException ignored) {
                }
            }
        }
        if (projectVersion == null) projectVersion = version;
        if (projectGroup == null) projectGroup = group;
        properties.put("project.version", projectVersion);
        properties.put("pom.version", projectVersion);
        properties.put("version", projectVersion);
        properties.put("project.groupId", projectGroup);
        collectManaged(project, properties, managed, repo, depth);

        Element deps = childElement(project, "dependencies");
        if (deps != null) {
            for (Element dep : childElements(deps, "dependency")) {
                String scope = child(dep, "scope");
                if (scope != null && !scope.equals("compile") && !scope.equals("runtime")) continue;
                if ("true".equals(child(dep, "optional"))) continue;
                String g = resolve(child(dep, "groupId"), properties);
                String a = resolve(child(dep, "artifactId"), properties);
                String v = resolve(child(dep, "version"), properties);
                if ((v == null || v.isEmpty()) && g != null) v = managed.get(g + ":" + a);
                if (g == null || a == null) continue;
                pom.dependencies.add(new Dependency(g, a, v == null ? "" : v, scope == null ? "compile" : scope));
            }
        }
        return pom;
    }

    private static void collectManaged(Element project, Map<String, String> properties, Map<String, String> managed, String repo, int depth) {
        Element props = childElement(project, "properties");
        if (props != null) {
            NodeList children = props.getChildNodes();
            for (int i = 0; i < children.getLength(); i++) {
                if (children.item(i) instanceof Element e) properties.put(e.getTagName(), e.getTextContent().trim());
            }
        }
        Element management = childElement(project, "dependencyManagement");
        if (management == null) return;
        Element deps = childElement(management, "dependencies");
        if (deps == null) return;
        for (Element dep : childElements(deps, "dependency")) {
            String g = resolve(child(dep, "groupId"), properties);
            String a = resolve(child(dep, "artifactId"), properties);
            String v = resolve(child(dep, "version"), properties);
            if ("import".equals(child(dep, "scope")) && depth < 3 && g != null && a != null && v != null) {
                try {
                    String bom = http(repo + "/" + g.replace('.', '/') + "/" + a + "/" + v + "/" + a + "-" + v + ".pom");
                    collectManaged(xml(bom).getDocumentElement(), new HashMap<>(properties), managed, repo, depth + 1);
                } catch (IOException ignored) {
                }
                continue;
            }
            if (g != null && a != null && v != null) managed.putIfAbsent(g + ":" + a, v);
        }
    }

    private static final Pattern PROPERTY = Pattern.compile("\\$\\{([^}]+)\\}");

    private static String resolve(String value, Map<String, String> properties) {
        if (value == null) return null;
        for (int round = 0; round < 5 && value.contains("${"); round++) {
            Matcher m = PROPERTY.matcher(value);
            StringBuffer sb = new StringBuffer(); // appendReplacement(StringBuilder) is Android 14+ only
            while (m.find()) {
                String replacement = properties.get(m.group(1));
                m.appendReplacement(sb, Matcher.quoteReplacement(replacement != null ? replacement : m.group()));
            }
            m.appendTail(sb);
            if (sb.toString().equals(value)) break;
            value = sb.toString();
        }
        return value;
    }

    // ------------------------------------------------------------------ helpers

    private static String child(Element parent, String name) {
        Element e = childElement(parent, name);
        if (e == null) return null;
        String text = e.getTextContent();
        return text == null ? null : text.trim().replaceAll("\\s+", " ");
    }

    private static Element childElement(Element parent, String name) {
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element e && name.equals(localName(e))) return e;
        }
        return null;
    }

    private static List<Element> childElements(Element parent, String name) {
        List<Element> list = new ArrayList<>();
        NodeList children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            Node n = children.item(i);
            if (n instanceof Element e && name.equals(localName(e))) list.add(e);
        }
        return list;
    }

    private static String localName(Element e) {
        String tag = e.getTagName();
        int colon = tag.indexOf(':');
        return colon >= 0 ? tag.substring(colon + 1) : tag;
    }

    private static Document xml(String text) throws IOException {
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(false);
            factory.setExpandEntityReferences(false);
            /* Some old POMs use undeclared entities or a BOM */
            String cleaned = text.replace("\uFEFF", "").replaceAll("&(?!amp;|lt;|gt;|quot;|apos;|#)", "&amp;");
            return factory.newDocumentBuilder().parse(new ByteArrayInputStream(cleaned.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IOException("Invalid XML: " + e.getMessage(), e);
        }
    }

    private static final ExecutorService HEDGE = Executors.newCachedThreadPool();

    static String hedged(String url, int attempts, long staggerMs, int timeoutMs) throws IOException {
        java.util.concurrent.CompletionService<String> service = new java.util.concurrent.ExecutorCompletionService<>(HEDGE);
        List<Future<String>> started = new ArrayList<>();
        IOException failure = null;
        long deadline = System.currentTimeMillis() + timeoutMs + staggerMs * attempts;
        int failed = 0;
        try {
            for (int attempt = 0; attempt < attempts || failed < started.size(); ) {
                if (attempt < attempts) {
                    final String u = attempt == 0 ? url : url + "&start=0&_=" + attempt;
                    started.add(service.submit(() -> http(u, timeoutMs)));
                    attempt++;
                }
                long wait = attempt < attempts ? staggerMs : Math.max(1, deadline - System.currentTimeMillis());
                Future<String> done = service.poll(wait, TimeUnit.MILLISECONDS);
                while (done != null) {
                    try {
                        return done.get();
                    } catch (java.util.concurrent.ExecutionException e) {
                        failed++;
                        failure = e.getCause() instanceof IOException io ? io : new IOException(e.getCause());
                    }
                    done = service.poll();
                }
                if (attempt >= attempts && System.currentTimeMillis() >= deadline) break;
                if (attempt >= attempts && failed >= started.size()) break;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted", e);
        } finally {
            for (Future<String> f : started) f.cancel(true);
        }
        throw failure != null ? failure : new IOException("Maven Central didn't answer");
    }

    static String http(String url) throws IOException {
        return http(url, 20000);
    }

    static String http(String url, int timeoutMs) throws IOException {
        String cached = CACHE.get(url);
        if (cached != null) return cached;
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(Math.min(15000, timeoutMs));
        connection.setReadTimeout(timeoutMs);
        connection.setRequestProperty("User-Agent", "Sketchware-Arena");
        connection.setInstanceFollowRedirects(true);
        int code = connection.getResponseCode();
        if (code == 404) throw new IOException("Not found: " + url);
        if (code >= 400) throw new IOException("HTTP " + code + " for " + url);
        try (InputStream in = connection.getInputStream()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[16384];
            int read;
            while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
            String text = out.toString("UTF-8");
            if (CACHE.size() > 300) CACHE.clear();
            CACHE.put(url, text);
            return text;
        } finally {
            connection.disconnect();
        }
    }

    /** Removes duplicates while keeping order. */
    static List<String> unique(List<String> values) {
        return new ArrayList<>(new LinkedHashSet<>(values));
    }

    static Set<String> keys(Map<String, ?> map) {
        return map.keySet();
    }
}
