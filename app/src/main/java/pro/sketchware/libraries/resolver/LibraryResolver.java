package pro.sketchware.libraries.resolver;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import mod.jbk.build.BuiltInLibraries;

/**
 * Resolves libraries the way Gradle does for an Android app, without Gradle:
 * <ul>
 *     <li>Gradle Module Metadata first (the Android / JVM variant of Kotlin Multiplatform and AndroidX libraries,
 *     {@code available-at} redirects, dependency constraints, platforms), the POM otherwise (parent POMs, properties,
 *     dependencyManagement, imported BOMs);</li>
 *     <li>compile + runtime dependencies only (no test / provided / optional ones), exclusions per path;</li>
 *     <li>version conflicts: the highest requested version wins (strict versions win over that), version ranges and
 *     dynamic versions ("1.+") are resolved against maven-metadata.xml;</li>
 *     <li>libraries Sketchware already has built in (AppCompat / Material and what they need) aren't downloaded when
 *     the built-in version is new enough; libraries the project already has take part in the version conflicts
 *     (an older one is replaced).</li>
 * </ul>
 * Blocking (network): not on the main thread.
 */
public final class LibraryResolver {

    public interface Log {
        void log(String line);
    }

    /** group:artifact:version[:classifier][@ext] */
    public static final class Coord {
        public final String group, artifact, version, classifier, ext;

        public Coord(String group, String artifact, String version, String classifier, String ext) {
            this.group = group.trim();
            this.artifact = artifact.trim();
            this.version = version.trim();
            this.classifier = classifier == null ? "" : classifier.trim();
            this.ext = ext == null ? "" : ext.trim();
        }

        @Nullable
        public static Coord parse(String text) {
            if (text == null) return null;
            String s = text.trim().replace("'", "").replace("\"", "");
            String ext = "";
            int at = s.indexOf('@');
            if (at > 0) {
                ext = s.substring(at + 1);
                s = s.substring(0, at);
            }
            String[] p = s.split(":");
            if (p.length < 2 || p.length > 4) return null;
            for (String part : p) if (part.trim().isEmpty()) return null;
            return new Coord(p[0], p[1], p.length > 2 ? p[2] : "+", p.length > 3 ? p[3] : "", ext);
        }

        @NonNull
        @Override
        public String toString() {
            return group + ":" + artifact + ":" + version + (classifier.isEmpty() ? "" : ":" + classifier)
                    + (ext.isEmpty() ? "" : "@" + ext);
        }
    }

    public static final class Options {
        public int minSdk = 21;
        public boolean skipDependencies;
        /** AppCompat / Material built-ins are used instead of downloading them (when new enough) */
        public boolean useBuiltIn = true;
        /** libraries the project already has: "group:artifact" → {version, local library name} */
        public final Map<String, String[]> existing = new HashMap<>();
        /** built-in libraries the project excludes (their artifacts are downloaded like any other library) */
        public final Set<String> excludedBuiltIns = new HashSet<>();
        /**
         * Like Gradle: when a library needs a newer version of a built-in library, the newer one is downloaded and
         * the built-in one gets excluded from the project ({@link Resolution#upgradedBuiltIns}). Off: the old
         * built-in stays and a warning says so.
         */
        public boolean upgradeBuiltIns;
    }

    public enum Status {
        /** will be downloaded */
        DOWNLOAD,
        /** downloaded before (in libs/local_libs): only enabled */
        CACHED,
        /** the project already has this version */
        PROJECT,
        /** Sketchware's built-in library is used */
        BUILT_IN,
        /** nothing to download (a BOM, an aggregate, or a redirect to the Android / JVM module) */
        NO_ARTIFACT,
        FAILED
    }

    public static final class Node {
        public final String group, artifact, classifier;
        public String version = "";
        public final Set<String> requested = new LinkedHashSet<>();
        public Status status = Status.DOWNLOAD;
        public String note = "";
        @Nullable
        public String ext;
        String fileName = "";
        @Nullable
        MavenRepos.Repo repo;
        boolean extFromPackaging;
        /** name of the built-in library used instead */
        @Nullable
        public String builtIn;
        /** the built-in library this newer version replaces (gets excluded in the project) */
        @Nullable
        public String upgradesBuiltIn;
        /** the project's local library with an older version this one replaces */
        @Nullable
        public String replaces;
        /** the project's local library (status PROJECT) */
        @Nullable
        public String existingName;
        /** folder in libs/local_libs */
        public String dirName = "";
        final List<String[]> edges = new ArrayList<>(); // {child key, requested version}

        Node(String group, String artifact, String classifier) {
            this.group = group;
            this.artifact = artifact;
            this.classifier = classifier;
        }

        public String key() {
            return key(group, artifact, classifier);
        }

        static String key(String group, String artifact, String classifier) {
            return group + ":" + artifact + (classifier == null || classifier.isEmpty() ? "" : ":" + classifier);
        }

        public String coordinate() {
            return group + ":" + artifact + ":" + version + (classifier.isEmpty() ? "" : ":" + classifier);
        }

        @Nullable
        public String repoName() {
            return repo == null ? null : repo.name;
        }

        public boolean hasArtifact() {
            return status == Status.DOWNLOAD || status == Status.CACHED;
        }
    }

    public static final class Resolution {
        public final List<Node> roots = new ArrayList<>();
        public final Map<String, Node> nodes = new LinkedHashMap<>();
        public final List<String> warnings = new ArrayList<>();
        public final List<String> errors = new ArrayList<>();
        /** Sketchware Arena: coordinates that exist, for libraries that weren't found (another version / repository) */
        public final List<String> suggestions = new ArrayList<>();
        /** built-in libraries replaced by a newer downloaded version (to exclude in the project) */
        public final Set<String> upgradedBuiltIns = new LinkedHashSet<>();
        public final Options options;
        final MavenRepos repos;

        Resolution(Options options, MavenRepos repos) {
            this.options = options;
            this.repos = repos;
        }

        public int count(Status status) {
            int n = 0;
            for (Node node : nodes.values()) if (node.status == status) n++;
            return n;
        }

        public boolean rootFailed() {
            for (Node root : roots) if (root.status == Status.FAILED) return true;
            return roots.isEmpty();
        }

        /** The dependency tree like {@code gradlew dependencies}. */
        public String tree() {
            StringBuilder sb = new StringBuilder();
            Set<String> printed = new HashSet<>();
            int[] lines = {0};
            for (Node root : roots) {
                sb.append(label(root, null, false)).append('\n');
                lines[0]++;
                printed.add(root.key());
                renderChildren(root, "", printed, sb, lines);
            }
            return sb.toString();
        }

        private void renderChildren(Node node, String prefix, Set<String> printed, StringBuilder sb, int[] lines) {
            for (int i = 0; i < node.edges.size(); i++) {
                if (lines[0] > 700) {
                    if (lines[0]++ == 701) sb.append(prefix).append("…\n");
                    return;
                }
                String[] edge = node.edges.get(i);
                Node child = nodes.get(edge[0]);
                if (child == null) continue;
                boolean last = i == node.edges.size() - 1;
                boolean repeat = !printed.add(child.key());
                sb.append(prefix).append(last ? "\\--- " : "+--- ").append(label(child, edge[1], repeat)).append('\n');
                lines[0]++;
                if (!repeat) renderChildren(child, prefix + (last ? "     " : "|    "), printed, sb, lines);
            }
        }

        private static String label(Node n, @Nullable String requested, boolean repeat) {
            StringBuilder sb = new StringBuilder(n.group).append(':').append(n.artifact);
            if (!n.classifier.isEmpty()) sb.append(':').append(n.classifier);
            String req = requested == null ? n.version : requested;
            sb.append(':').append(req);
            if (!req.equals(n.version) && !n.version.isEmpty()) sb.append(" -> ").append(n.version);
            if (repeat) return sb.append(" (*)").toString();
            switch (n.status) {
                case BUILT_IN -> sb.append("  [built-in ").append(builtInVersion(n.builtIn)).append(']');
                case PROJECT -> sb.append("  [in project]");
                case CACHED -> sb.append("  [downloaded before]");
                case FAILED -> sb.append("  ✗ ").append(n.note);
                case NO_ARTIFACT -> {
                    if (!n.note.isEmpty()) sb.append("  ").append(n.note);
                }
                default -> {
                    if (n.repo != null) sb.append("  · ").append(n.repo.name);
                }
            }
            if (n.replaces != null) sb.append("  (replaces ").append(n.replaces).append(')');
            if (n.upgradesBuiltIn != null) sb.append("  (replaces built-in ").append(builtInVersion(n.upgradesBuiltIn)).append(')');
            return sb.toString();
        }
    }

    // ------------------------------------------------------------------ resolution

    /** What a module version declares. */
    private static final class Desc {
        @Nullable
        String ext;
        String fileName = "";
        boolean extFromPackaging;
        @Nullable
        MavenRepos.Repo repo;
        @Nullable
        String error;
        String note = "";
        final List<String> suggestions = new ArrayList<>();
        final List<Req> deps = new ArrayList<>();
        final List<Req> constraints = new ArrayList<>();
    }

    private static final class Req {
        String group = "", artifact = "", version = "", classifier = "", ext = "";
        boolean strict;
        final List<String[]> excludes = new ArrayList<>();

        String key() {
            return Node.key(group, artifact, classifier);
        }
    }

    private final Log log;
    private final MavenRepos repos;
    private final Pom.Loader poms;
    private final Map<String, Desc> descs = new ConcurrentHashMap<>();
    private final Map<String, List<String>> versionLists = new ConcurrentHashMap<>();

    public LibraryResolver(Log log) {
        this.log = log;
        repos = new MavenRepos(log);
        poms = new Pom.Loader(repos);
    }

    public int repositoryCount() {
        return repos.repos.size();
    }

    /** The newest version of group:artifact (a stable one if there is one; pre-releases only when {@code allowPreRelease}). */
    @Nullable
    public String latestVersion(String group, String artifact, boolean allowPreRelease) {
        String stable = pickVersion(group, artifact, new MavenVersion.Spec("+"));
        if (!allowPreRelease) return stable;
        String any = null;
        List<String> versions = versionLists.get(group + ":" + artifact);
        if (versions != null) for (String v : versions) any = MavenVersion.max(any, v);
        return any == null ? stable : any;
    }

    /** The versions a BOM / platform manages: "group:artifact" → version. */
    public Map<String, String> managedVersions(String group, String artifact, String version) {
        Map<String, String> out = new LinkedHashMap<>();
        String v = new MavenVersion.Spec(version).fixed();
        if (v == null) v = pickVersion(group, artifact, new MavenVersion.Spec(version));
        if (v == null) return out;
        Pom bom = poms.load(group, artifact, v);
        if (bom != null) {
            for (Pom.Dep m : bom.managed.values()) if (!m.version.isEmpty()) out.put(m.key(), m.version);
        }
        if (out.isEmpty()) {
            MavenRepos.Fetched f = repos.fetch(group, MavenRepos.file(group, artifact, v, null, "module"), null);
            if (f != null) {
                try {
                    for (GradleModule.Dependency c : GradleModule.parse(f.text()).platformConstraints()) {
                        if (c.version() != null && !c.version().isEmpty()) out.put(c.group + ":" + c.module, c.version());
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return out;
    }

    /** One pass over the graph with the current version selection. */
    private static final class Pass {
        final Map<String, Node> nodes = new LinkedHashMap<>();
        final Map<String, Set<String>> requests = new HashMap<>();
        final Map<String, String> constraints = new HashMap<>();
        final Map<String, String> stricts = new HashMap<>();
        final Map<String, String> used = new HashMap<>();
        final List<Node> roots = new ArrayList<>();
    }

    public Resolution resolve(List<Coord> roots, Options options) throws InterruptedException {
        Resolution resolution = new Resolution(options, repos);
        Map<String, String> selection = new HashMap<>();
        Map<String, Coord> rootCoords = new LinkedHashMap<>();
        for (Coord c : roots) {
            String version = c.version;
            MavenVersion.Spec spec = new MavenVersion.Spec(version);
            if (spec.isDynamic()) {
                String picked = pickVersion(c.group, c.artifact, spec);
                if (picked == null) {
                    Node failed = new Node(c.group, c.artifact, c.classifier);
                    failed.version = c.version;
                    failed.status = Status.FAILED;
                    failed.note = "no version matches " + c.version;
                    resolution.roots.add(failed);
                    resolution.nodes.put(failed.key(), failed);
                    resolution.errors.add(c + ": no version matches");
                    continue;
                }
                log.log("  " + c.group + ":" + c.artifact + ":" + c.version + " → " + picked);
                version = picked;
            }
            Coord fixed = new Coord(c.group, c.artifact, version, c.classifier, c.ext);
            rootCoords.put(Node.key(c.group, c.artifact, c.classifier), fixed);
        }
        if (rootCoords.isEmpty()) return resolution;

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            Pass pass = null;
            for (int iteration = 0; iteration < 25; iteration++) {
                pass = pass(rootCoords, selection, options, pool);
                boolean changed = false;
                for (Map.Entry<String, Node> e : pass.nodes.entrySet()) {
                    String key = e.getKey();
                    String best = null;
                    Set<String> reqs = pass.requests.get(key);
                    if (reqs != null) for (String v : reqs) best = MavenVersion.max(best, v);
                    best = MavenVersion.max(best, pass.constraints.get(key));
                    String[] existing = options.existing.get(key);
                    if (existing != null) best = MavenVersion.max(best, existing[0]);
                    // versions only go up between passes: the resolution always ends
                    best = MavenVersion.max(best, selection.get(key));
                    Coord rootCoord = rootCoords.get(key);
                    if (pass.stricts.containsKey(key)) best = pass.stricts.get(key);
                    if (rootCoord != null && options.skipDependencies) best = rootCoord.version;
                    if (best == null) continue;
                    if (!best.equals(pass.used.get(key))) {
                        selection.put(key, best);
                        changed = true;
                    }
                }
                if (!changed) break;
            }
            if (pass == null) return resolution;
            resolution.roots.addAll(pass.roots);
            resolution.nodes.putAll(pass.nodes);
        } finally {
            pool.shutdownNow();
        }
        finish(resolution);
        return resolution;
    }

    private Pass pass(Map<String, Coord> rootCoords, Map<String, String> selection, Options options, ExecutorService pool)
            throws InterruptedException {
        Pass pass = new Pass();
        Deque<Object[]> queue = new ArrayDeque<>(); // {key, group, artifact, classifier, ext, excludes}
        Set<String> visited = new HashSet<>();
        Map<String, Integer> statesPerKey = new HashMap<>();
        for (Coord c : rootCoords.values()) {
            String key = Node.key(c.group, c.artifact, c.classifier);
            pass.requests.computeIfAbsent(key, k -> new LinkedHashSet<>()).add(c.version);
            Node root = node(pass, c.group, c.artifact, c.classifier);
            root.requested.add(c.version);
            pass.roots.add(root);
            queue.add(new Object[]{key, c.group, c.artifact, c.classifier, c.ext, Collections.<String>emptySet()});
            visited.add(key + "|");
        }
        Set<String> expanded = new HashSet<>();
        while (!queue.isEmpty()) {
            if (Thread.interrupted()) throw new InterruptedException();
            List<Object[]> level = new ArrayList<>(queue);
            queue.clear();
            // describe the modules of this level in parallel (POM / .module downloads)
            List<Future<?>> futures = new ArrayList<>();
            for (Object[] state : level) {
                String key = (String) state[0];
                String version = versionFor(key, selection, pass);
                if (version == null || descs.containsKey(descKey((String) state[1], (String) state[2], version))) continue;
                futures.add(pool.submit(() -> describe((String) state[1], (String) state[2], version, (String) state[3],
                        (String) state[4])));
            }
            for (Future<?> f : futures) {
                try {
                    f.get();
                } catch (InterruptedException e) {
                    throw e;
                } catch (Exception ignored) {
                }
            }
            for (Object[] state : level) {
                String key = (String) state[0];
                String group = (String) state[1], artifact = (String) state[2], classifier = (String) state[3];
                @SuppressWarnings("unchecked") Set<String> excludes = (Set<String>) state[5];
                String version = versionFor(key, selection, pass);
                if (version == null) continue;
                Node node = node(pass, group, artifact, classifier);
                node.version = version;
                pass.used.put(key, version);
                boolean firstVisit = expanded.add(key);
                // Sketchware's built-in library is new enough: it brings its own dependencies
                if (options.useBuiltIn) {
                    String builtIn = builtInFor(group, artifact);
                    if (builtIn != null && !options.excludedBuiltIns.contains(builtIn)
                            && MavenVersion.compare(builtInVersion(builtIn), version) >= 0) {
                        node.status = Status.BUILT_IN;
                        node.builtIn = builtIn;
                        continue;
                    }
                }
                Desc desc = describe(group, artifact, version, classifier, (String) state[4]);
                if (firstVisit) {
                    node.ext = desc.ext;
                    node.fileName = desc.fileName;
                    node.repo = desc.repo;
                    node.extFromPackaging = desc.extFromPackaging;
                    node.note = desc.note;
                    node.status = desc.error != null ? Status.FAILED : desc.ext == null ? Status.NO_ARTIFACT : Status.DOWNLOAD;
                    if (desc.error != null) node.note = desc.error;
                }
                if (desc.error != null) continue;
                for (Req c : desc.constraints) {
                    String v = new MavenVersion.Spec(c.version).fixed();
                    if (v == null || v.isEmpty()) continue;
                    pass.constraints.merge(c.key(), v, MavenVersion::max);
                }
                if (options.skipDependencies && rootCoords.containsKey(key)) continue;
                for (Req req : desc.deps) {
                    if (isExcluded(req, excludes)) continue;
                    String v = req.version;
                    MavenVersion.Spec spec = new MavenVersion.Spec(v);
                    if (spec.isDynamic()) {
                        v = pickVersion(req.group, req.artifact, spec);
                        if (v == null) v = req.version.isEmpty() ? "?" : req.version;
                    }
                    String childKey = req.key();
                    pass.requests.computeIfAbsent(childKey, k -> new LinkedHashSet<>()).add(v);
                    if (req.strict) pass.stricts.put(childKey, v);
                    Node child = node(pass, req.group, req.artifact, req.classifier);
                    child.requested.add(v);
                    boolean known = false;
                    for (String[] e : node.edges) known |= e[0].equals(childKey);
                    if (!known) node.edges.add(new String[]{childKey, v});
                    Set<String> childExcludes = excludes;
                    if (!req.excludes.isEmpty()) {
                        childExcludes = new TreeSet<>(excludes);
                        for (String[] ex : req.excludes) childExcludes.add(ex[0] + ":" + ex[1]);
                    }
                    int states = statesPerKey.getOrDefault(childKey, 0);
                    String stateKey = childKey + "|" + (states >= 8 ? "" : String.join(",", childExcludes));
                    if (visited.add(stateKey)) {
                        statesPerKey.put(childKey, states + 1);
                        queue.add(new Object[]{childKey, req.group, req.artifact, req.classifier, req.ext,
                                states >= 8 ? Collections.<String>emptySet() : childExcludes});
                    }
                }
            }
        }
        // libraries only reached through excluded paths are gone; nodes without a version (never visited) too
        pass.nodes.values().removeIf(n -> n.version.isEmpty());
        return pass;
    }

    private static Node node(Pass pass, String group, String artifact, String classifier) {
        return pass.nodes.computeIfAbsent(Node.key(group, artifact, classifier), k -> new Node(group, artifact, classifier));
    }

    @Nullable
    private static String versionFor(String key, Map<String, String> selection, Pass pass) {
        String v = selection.get(key);
        if (v != null) return v;
        String best = null;
        Set<String> reqs = pass.requests.get(key);
        if (reqs != null) for (String r : reqs) best = MavenVersion.max(best, r);
        return best;
    }

    private static boolean isExcluded(Req req, Set<String> excludes) {
        if (excludes.isEmpty()) return false;
        for (String ex : excludes) {
            int colon = ex.indexOf(':');
            String g = ex.substring(0, colon), a = ex.substring(colon + 1);
            boolean groupOk = g.isEmpty() || g.equals("*") || g.equals(req.group);
            boolean artifactOk = a.isEmpty() || a.equals("*") || a.equals(req.artifact);
            if (groupOk && artifactOk) return true;
        }
        return false;
    }

    private static String descKey(String group, String artifact, String version) {
        return group + ":" + artifact + ":" + version;
    }

    /** What group:artifact:version declares (cached; thread-safe). */
    private Desc describe(String group, String artifact, String version, String classifier, String extHint) {
        String key = descKey(group, artifact, version);
        Desc cached = descs.get(key);
        if (cached != null) return cached;
        log.log("Resolving " + key);
        Desc d = new Desc();
        try {
            describeInto(d, group, artifact, version, classifier, extHint);
        } catch (Exception e) {
            d.error = e.getMessage() == null ? e.toString() : e.getMessage();
        }
        Desc previous = descs.putIfAbsent(key, d);
        return previous != null ? previous : d;
    }

    private void describeInto(Desc d, String group, String artifact, String version, String classifier, String extHint) {
        Pom pom = poms.load(group, artifact, version);
        GradleModule module = null;
        MavenRepos.Repo moduleRepo = null;
        if (pom == null || pom.gradleMetadata) {
            MavenRepos.Fetched f = repos.fetch(group, MavenRepos.file(group, artifact, version, null, "module"),
                    pom == null ? null : pom.repo);
            if (f != null) {
                try {
                    module = GradleModule.parse(f.text());
                    moduleRepo = f.repo;
                } catch (Exception ignored) {
                }
            }
        }
        if (pom == null && module == null) {
            d.error = "not found in " + repos.repos.size() + " repositories";
            log.log("  ✗ " + descKey(group, artifact, version) + " not found, looking for available versions…");
            d.suggestions.addAll(suggestions(group, artifact, version));
            if (!d.suggestions.isEmpty()) d.error += " — available: " + String.join(", ", d.suggestions);
            return;
        }
        if (module != null && classifier.isEmpty()) {
            GradleModule.Variant variant = module.select();
            if (variant == null && pom == null) {
                d.error = "no Android / JVM version (a Kotlin Multiplatform library for other platforms only)";
                return;
            }
            if (variant != null) {
                d.repo = moduleRepo;
                if (variant.availableAt != null) {
                    Req r = new Req();
                    r.group = variant.availableAt[0];
                    r.artifact = variant.availableAt[1];
                    r.version = variant.availableAt[2];
                    r.strict = true;
                    d.deps.add(r);
                    d.note = "→ " + r.artifact + (variant.attributes.containsKey("org.jetbrains.kotlin.platform.type")
                            ? " (" + variant.attributes.get("org.jetbrains.kotlin.platform.type") + ")" : "");
                    return;
                }
                for (String[] file : variant.files) {
                    String url = file[1].isEmpty() ? file[0] : file[1];
                    if (url.endsWith(".aar") || url.endsWith(".jar")) {
                        d.ext = url.endsWith(".aar") ? "aar" : "jar";
                        d.fileName = url;
                        break;
                    }
                }
                for (GradleModule.Dependency dep : variant.dependencies) {
                    if (dep.platform) {
                        addPlatform(d, dep.group, dep.module, dep.version());
                        continue;
                    }
                    Req r = new Req();
                    r.group = dep.group;
                    r.artifact = dep.module;
                    r.version = dep.version();
                    r.strict = !dep.strictly.isEmpty();
                    r.excludes.addAll(dep.excludes);
                    d.deps.add(r);
                }
                for (GradleModule.Dependency c : variant.constraints) {
                    Req r = new Req();
                    r.group = c.group;
                    r.artifact = c.module;
                    r.version = c.version();
                    d.constraints.add(r);
                }
                return;
            }
        }
        // POM
        d.repo = pom.repo;
        String ext = switch (extHint == null ? "" : extHint) {
            case "aar" -> "aar";
            case "jar", "bundle" -> "jar";
            case "pom" -> null;
            default -> switch (pom.packaging) {
                case "aar" -> "aar";
                case "pom" -> null;
                default -> "jar";
            };
        };
        d.ext = ext;
        d.extFromPackaging = extHint == null || extHint.isEmpty();
        if (ext != null) {
            d.fileName = artifact + "-" + version + (classifier.isEmpty() ? "" : "-" + classifier) + "." + ext;
        }
        for (Pom.Dep dep : pom.dependencies) {
            String scope = dep.scope.isEmpty() ? "compile" : dep.scope;
            if (dep.optional || !(scope.equals("compile") || scope.equals("runtime"))) continue;
            if (dep.type.equals("test-jar") || dep.classifier.equals("tests") || dep.classifier.equals("sources")) continue;
            Req r = new Req();
            r.group = dep.group;
            r.artifact = dep.artifact;
            r.version = dep.version;
            r.classifier = dep.classifier;
            r.ext = dep.type;
            r.excludes.addAll(dep.exclusions);
            if (r.group.isEmpty() || r.artifact.isEmpty() || r.group.contains("${") || r.artifact.contains("${")) continue;
            d.deps.add(r);
        }
    }

    /** A platform (BOM) dependency: its versions become constraints. */
    private void addPlatform(Desc d, String group, String artifact, String version) {
        String v = new MavenVersion.Spec(version).fixed();
        if (v == null) return;
        Pom bom = poms.load(group, artifact, v);
        if (bom != null && !bom.managed.isEmpty()) {
            for (Pom.Dep m : bom.managed.values()) {
                if (m.version.isEmpty()) continue;
                Req r = new Req();
                r.group = m.group;
                r.artifact = m.artifact;
                r.version = m.version;
                d.constraints.add(r);
            }
            return;
        }
        MavenRepos.Fetched f = repos.fetch(group, MavenRepos.file(group, artifact, v, null, "module"), null);
        if (f == null) return;
        try {
            for (GradleModule.Dependency c : GradleModule.parse(f.text()).platformConstraints()) {
                Req r = new Req();
                r.group = c.group;
                r.artifact = c.module;
                r.version = c.version();
                d.constraints.add(r);
            }
        } catch (Exception ignored) {
        }
    }

    private static String withoutV(String version) {
        return version.length() > 1 && (version.charAt(0) == 'v' || version.charAt(0) == 'V')
                && Character.isDigit(version.charAt(1)) ? version.substring(1) : version;
    }

    /**
     * Sketchware Arena: coordinates that really exist when group:artifact:version doesn't – the same version with /
     * without a "v" (JitPack tags), the nearest versions of maven-metadata.xml whose POM is there (JitPack lists
     * versions whose build files are gone), and the same artifact on Maven Central under another group.
     */
    private List<String> suggestions(String group, String artifact, String version) {
        List<String> out = new ArrayList<>();
        try {
            MavenRepos.Fetched meta = repos.fetch(group, group.replace('.', '/') + "/" + artifact + "/maven-metadata.xml", null);
            List<String> versions = new ArrayList<>();
            if (meta != null) {
                XmlNode metadata = XmlNode.parse(meta.text());
                XmlNode list = metadata.path("versioning", "versions");
                if (list != null) for (XmlNode v : list.children("version")) versions.add(v.text().trim());
            }
            String plain = withoutV(version);
            LinkedHashSet<String> candidates = new LinkedHashSet<>();
            String toggled = plain.equals(version) ? "v" + version : plain;
            if (versions.isEmpty() || versions.contains(toggled)) candidates.add(toggled);
            List<String> sorted = new ArrayList<>(versions);
            sorted.sort((a, b) -> MavenVersion.compare(withoutV(b), withoutV(a)));
            for (String v : sorted) if (MavenVersion.compare(withoutV(v), plain) <= 0) candidates.add(v);
            for (String v : sorted) if (MavenVersion.compare(withoutV(v), plain) > 0) candidates.add(v);
            candidates.remove(version);
            Set<String> seenPlain = new HashSet<>();
            int checked = 0;
            for (String v : candidates) {
                if (out.size() >= 2 || checked >= 6) break;
                if (Thread.currentThread().isInterrupted()) break;
                checked++;
                String path = MavenRepos.file(group, artifact, v, null, "pom");
                MavenRepos.Fetched f = meta != null ? repos.fetchFrom(meta.repo, path) : repos.fetch(group, path, null);
                if (f != null && seenPlain.add(withoutV(v))) out.add(group + ":" + artifact + ":" + v);
            }
        } catch (Exception ignored) {
        }
        try {
            for (pro.sketchware.libraries.MavenSearch.Library l : pro.sketchware.libraries.MavenSearch.searchCentral("a:\"" + artifact + "\"", 20)) {
                if (l.artifact.equals(artifact) && !l.group.equals(group) && l.latestVersion != null && !l.latestVersion.isEmpty()) {
                    out.add(l.group + ":" + l.artifact + ":" + l.latestVersion);
                    break;
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** The highest available version a dynamic spec / range accepts (maven-metadata.xml). */
    @Nullable
    private String pickVersion(String group, String artifact, MavenVersion.Spec spec) {
        String key = group + ":" + artifact;
        List<String> versions = versionLists.get(key);
        if (versions == null) {
            versions = new ArrayList<>();
            MavenRepos.Fetched f = repos.fetch(group, group.replace('.', '/') + "/" + artifact + "/maven-metadata.xml", null);
            if (f != null) {
                try {
                    XmlNode metadata = XmlNode.parse(f.text());
                    XmlNode list = metadata.path("versioning", "versions");
                    if (list != null) for (XmlNode v : list.children("version")) versions.add(v.text());
                    String release = metadata.path("versioning", "release") == null ? "" : metadata.path("versioning", "release").text();
                    if (!release.isEmpty() && !versions.contains(release)) versions.add(release);
                } catch (Exception ignored) {
                }
            }
            versionLists.put(key, versions);
        }
        return spec.pick(versions);
    }

    // ------------------------------------------------------------------ after the resolution

    private void finish(Resolution r) {
        Options o = r.options;
        String kotlinRequested = null;
        boolean compose = false;
        for (Node n : r.nodes.values()) {
            if (n.group.equals("org.jetbrains.kotlin") && n.artifact.startsWith("kotlin-stdlib")) {
                for (String v : n.requested) kotlinRequested = MavenVersion.max(kotlinRequested, v);
            }
            if (n.group.startsWith("androidx.compose") || n.group.startsWith("org.jetbrains.compose")) compose = true;
            if (n.status == Status.FAILED) {
                r.errors.add(n.coordinate() + ": " + n.note);
                Desc failedDesc = descs.get(descKey(n.group, n.artifact, n.version));
                if (failedDesc != null) {
                    for (String s : failedDesc.suggestions) if (!r.suggestions.contains(s)) r.suggestions.add(s);
                }
                continue;
            }
            String[] existing = o.existing.get(n.key());
            if (existing != null) {
                if (existing[0].equals(n.version)) {
                    n.status = n.status == Status.BUILT_IN ? Status.BUILT_IN : Status.PROJECT;
                    n.existingName = existing[1];
                    if (n.status == Status.PROJECT && o.useBuiltIn && o.upgradeBuiltIns) {
                        String builtIn = builtInFor(n.group, n.artifact);
                        if (builtIn != null && !o.excludedBuiltIns.contains(builtIn)) {
                            n.upgradesBuiltIn = builtIn;
                            r.upgradedBuiltIns.add(builtIn);
                        }
                    }
                    continue;
                } else if (MavenVersion.compare(n.version, existing[0]) > 0 && n.status != Status.BUILT_IN) {
                    n.replaces = existing[1];
                }
            }
            if (n.status == Status.DOWNLOAD) {
                n.dirName = LibraryInstaller.dirName(n.group, n.artifact, n.version, n.classifier, o.minSdk);
                if (LibraryInstaller.isPrepared(n.dirName)) n.status = Status.CACHED;
            }
            if (n.status != Status.BUILT_IN && o.useBuiltIn) {
                String builtIn = builtInFor(n.group, n.artifact);
                if (builtIn != null && o.excludedBuiltIns.contains(builtIn)) {
                    // the project excludes it already: the downloaded one is the only copy
                } else if (builtIn != null && n.hasArtifact() && o.upgradeBuiltIns) {
                    n.upgradesBuiltIn = builtIn;
                    r.upgradedBuiltIns.add(builtIn);
                } else if (builtIn != null && n.hasArtifact()) {
                    r.warnings.add(n.coordinate() + " is newer than Sketchware's built-in " + builtIn
                            + ": both end up in the app and the built-in one is loaded first. Exclude it in "
                            + "Library Manager → Exclude built-in libraries if the library needs the new version.");
                }
            }
        }
        if (compose) {
            r.warnings.add("Jetpack Compose: write @Composable functions in Kotlin files (the built-in builder compiles them "
                    + "with the Compose compiler plugin) and see them in Compose Preview (bottom menu of the editor).");
        }
        if (kotlinRequested != null) {
            String compiler = kotlinCompilerVersion();
            if (minorOf(kotlinRequested) > minorOf(compiler) + 1) {
                r.warnings.add("Made with Kotlin " + kotlinRequested + ": the Kotlin compiler in the app (" + compiler
                        + ") may not read it from Kotlin code (Java code is fine).");
            }
        }
    }

    private static int minorOf(String version) {
        Matcher m = Pattern.compile("^(\\d+)\\.(\\d+)").matcher(version);
        return m.find() ? Integer.parseInt(m.group(1)) * 100 + Integer.parseInt(m.group(2)) : 0;
    }

    static String kotlinCompilerVersion() {
        try {
            Object v = Class.forName("org.jetbrains.kotlin.config.KotlinCompilerVersion").getField("VERSION").get(null);
            if (v != null) return v.toString();
        } catch (Throwable ignored) {
        }
        return "2.3.21";
    }

    // ------------------------------------------------------------------ built-in libraries

    private static final Pattern NAME_VERSION = Pattern.compile("^(.+?)-(\\d[\\w.\\-]*)$");
    /** artifact → built-in name, for the libraries AppCompat / Material bring (and so every project has) */
    private static Map<String, String> builtInsByArtifact;
    /** artifacts merged into another built-in */
    private static final Map<String, String> ALIASES = Map.of(
            "annotation", "annotation-jvm",
            "collection", "collection-jvm",
            "kotlinx-coroutines-core", "kotlinx-coroutines-core-jvm",
            "kotlin-stdlib-jdk7", "kotlin-stdlib",
            "kotlin-stdlib-jdk8", "kotlin-stdlib",
            "kotlin-stdlib-common", "kotlin-stdlib");

    private static synchronized Map<String, String> builtIns() {
        if (builtInsByArtifact != null) return builtInsByArtifact;
        Map<String, String> map = new HashMap<>();
        try {
            Deque<String> queue = new ArrayDeque<>(List.of(BuiltInLibraries.ANDROIDX_APPCOMPAT, BuiltInLibraries.MATERIAL));
            Set<String> seen = new HashSet<>();
            while (!queue.isEmpty()) {
                String name = queue.poll();
                if (!seen.add(name)) continue;
                Matcher m = NAME_VERSION.matcher(name);
                if (m.find()) {
                    map.put(m.group(1), name);
                    // KMP artifacts are built in as their -android / -jvm variant (lifecycle-runtime-android-2.11.1…)
                    String base = m.group(1).replaceFirst("-(android|jvm)$", "");
                    if (!base.equals(m.group(1))) map.putIfAbsent(base, name);
                }
                BuiltInLibraries.BuiltInLibrary.ofName(name).ifPresent(lib -> queue.addAll(lib.getDependencyNames()));
            }
        } catch (Throwable ignored) {
        }
        builtInsByArtifact = map;
        return map;
    }

    /** The built-in libraries of AppCompat / Material (with their dependencies), e.g. "core-1.17.0". */
    public static Set<String> appCompatBuiltIns() {
        return new java.util.TreeSet<>(builtIns().values());
    }

    private static boolean builtInGroup(String group) {
        return group.startsWith("androidx.") || group.equals("com.google.android.material")
                || group.equals("org.jetbrains.kotlin") || group.equals("org.jetbrains.kotlinx")
                || group.equals("org.jetbrains") || group.equals("org.jspecify") || group.equals("com.google.errorprone")
                || group.equals("com.google.guava");
    }

    /** The built-in library (of AppCompat / Material) for group:artifact, or null. */
    @Nullable
    static String builtInFor(String group, String artifact) {
        if (!builtInGroup(group)) return null;
        Map<String, String> map = builtIns();
        String name = map.get(artifact);
        if (name == null && ALIASES.containsKey(artifact)) name = map.get(ALIASES.get(artifact));
        return name;
    }

    static String builtInVersion(@Nullable String builtInName) {
        if (builtInName == null) return "";
        Matcher m = NAME_VERSION.matcher(builtInName);
        return m.find() ? m.group(2) : "";
    }
}
