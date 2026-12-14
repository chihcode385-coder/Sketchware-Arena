package pro.sketchware.libraries.resolver;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.gson.Gson;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import mod.hey.studios.util.Helper;
import mod.pranav.dependency.resolver.DependencyResolver;
import pro.sketchware.utility.SketchwarePaths;

/**
 * The Maven repositories (Library Manager's repositories.json: Google, Maven Central, JitPack, … plus the ones the user
 * added) with an on-disk cache of POM / .module files ({@code libs/maven_cache}): release files never change, so a
 * library is resolved again offline and in a moment. Repositories that don't answer are skipped for the rest of the run.
 * Thread-safe.
 */
final class MavenRepos {

    static final class Repo {
        final String url;
        final String name;

        Repo(String url, String name) {
            this.url = url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
            this.name = name == null || name.isEmpty() ? this.url : name;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Repo r && r.url.equals(url);
        }

        @Override
        public int hashCode() {
            return url.hashCode();
        }
    }

    /** A fetched file and the repository it came from. */
    static final class Fetched {
        final byte[] bytes;
        final Repo repo;

        Fetched(byte[] bytes, Repo repo) {
            this.bytes = bytes;
            this.repo = repo;
        }

        String text() {
            return new String(bytes, StandardCharsets.UTF_8);
        }
    }

    interface Progress {
        void bytes(long done, long total);
    }

    static final String GOOGLE = "https://dl.google.com/dl/android/maven2";
    static final String CENTRAL = "https://repo1.maven.org/maven2";
    static final String JITPACK = "https://jitpack.io";
    private static final long METADATA_TTL = 6L * 60 * 60 * 1000;

    final List<Repo> repos;
    private final File cacheDir = new File(SketchwarePaths.getRootPath(), "libs/maven_cache");
    private final Map<String, Repo> groupRepo = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> failures = new ConcurrentHashMap<>();
    private final Set<String> dead = ConcurrentHashMap.newKeySet();
    private final LibraryResolver.Log log;

    MavenRepos(LibraryResolver.Log log) {
        this.log = log;
        repos = load();
    }

    private static List<Repo> load() {
        List<Repo> list = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        add(list, seen, GOOGLE, "Google Maven");
        add(list, seen, CENTRAL, "Maven Central");
        add(list, seen, JITPACK, "JitPack");
        try {
            DependencyResolver.repositoryCount(); // creates / migrates repositories.json
            File json = new File(SketchwarePaths.getRootPath(), "libs/repositories.json");
            if (json.isFile()) {
                ArrayList<HashMap<String, Object>> configured = new Gson().fromJson(
                        new String(Files.readAllBytes(json.toPath()), StandardCharsets.UTF_8), Helper.TYPE_MAP_LIST);
                if (configured != null) {
                    for (HashMap<String, Object> r : configured) {
                        Object url = r.get("url");
                        Object name = r.get("name");
                        if (url != null && url.toString().matches("https?://.+")) {
                            add(list, seen, url.toString().trim(), name == null ? null : name.toString());
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        return list;
    }

    private static void add(List<Repo> list, Set<String> seen, String url, String name) {
        Repo repo = new Repo(url, name);
        if (seen.add(repo.url.toLowerCase(Locale.ROOT))) list.add(repo);
    }

    private static boolean isGoogleGroup(String group) {
        return group.startsWith("androidx.") || group.startsWith("com.android.") || group.startsWith("com.google.android.")
                || group.startsWith("com.google.firebase") || group.startsWith("com.google.gms")
                || group.startsWith("com.google.mlkit") || group.startsWith("com.google.ar") || group.equals("android.arch.core")
                || group.startsWith("android.arch.") || group.startsWith("com.google.testing.platform")
                || group.startsWith("com.crashlytics");
    }

    /** The repositories in the order to try them for a group. */
    List<Repo> order(String group, @Nullable Repo preferred) {
        List<Repo> out = new ArrayList<>();
        if (preferred != null) out.add(preferred);
        Repo known = groupRepo.get(group);
        if (known != null && !out.contains(known)) out.add(known);
        List<Repo> first = new ArrayList<>();
        if (group.startsWith("com.github.")) addRepo(first, JITPACK);
        if (isGoogleGroup(group)) {
            addRepo(first, GOOGLE);
            addRepo(first, CENTRAL);
        } else {
            addRepo(first, CENTRAL);
            addRepo(first, GOOGLE);
        }
        for (Repo r : first) if (!out.contains(r)) out.add(r);
        for (Repo r : repos) if (!out.contains(r)) out.add(r);
        return out;
    }

    private void addRepo(List<Repo> list, String url) {
        for (Repo r : repos) if (r.url.equals(url)) list.add(r);
    }

    static String dir(String group, String artifact, String version) {
        return group.replace('.', '/') + "/" + artifact + "/" + version;
    }

    static String file(String group, String artifact, String version, @Nullable String classifier, String ext) {
        return dir(group, artifact, version) + "/" + artifact + "-" + version
                + (classifier == null || classifier.isEmpty() ? "" : "-" + classifier) + "." + ext;
    }

    /**
     * A small text file (POM, .module, maven-metadata.xml) from the first repository that has it; cached on disk
     * (metadata only for a few hours, SNAPSHOTs never). Null when no repository has it.
     */
    @Nullable
    Fetched fetch(String group, String path, @Nullable Repo preferred) {
        boolean metadata = path.endsWith("maven-metadata.xml");
        boolean snapshot = path.contains("-SNAPSHOT");
        File cached = new File(cacheDir, path);
        File repoFile = new File(cacheDir, path + ".repo");
        if (cached.isFile() && !snapshot && (!metadata || System.currentTimeMillis() - cached.lastModified() < METADATA_TTL)) {
            try {
                Repo repo = repoOf(repoFile);
                if (repo != null) groupRepo.putIfAbsent(group, repo);
                return new Fetched(Files.readAllBytes(cached.toPath()), repo == null ? new Repo(CENTRAL, "cache") : repo);
            } catch (IOException ignored) {
            }
        }
        for (Repo repo : order(group, preferred)) {
            if (dead.contains(repo.url)) continue;
            try {
                byte[] bytes = get(repo.url + "/" + path, null, null);
                if (bytes == null) continue;
                groupRepo.put(group, repo);
                if (!snapshot) {
                    try {
                        File parent = cached.getParentFile();
                        if (parent != null) parent.mkdirs();
                        Files.write(cached.toPath(), bytes);
                        Files.write(repoFile.toPath(), repo.url.getBytes(StandardCharsets.UTF_8));
                    } catch (IOException ignored) {
                    }
                }
                return new Fetched(bytes, repo);
            } catch (IOException e) {
                failed(repo, e);
            }
        }
        // offline: an older cached metadata file is better than nothing
        if (metadata && cached.isFile()) {
            try {
                return new Fetched(Files.readAllBytes(cached.toPath()), new Repo(CENTRAL, "cache"));
            } catch (IOException ignored) {
            }
        }
        return null;
    }

    /** Sketchware Arena: a small file from one repository only (no cache), null if it isn't there. */
    @Nullable
    Fetched fetchFrom(Repo repo, String path) {
        if (dead.contains(repo.url)) return null;
        try {
            byte[] bytes = get(repo.url + "/" + path, null, null);
            return bytes == null ? null : new Fetched(bytes, repo);
        } catch (IOException e) {
            failed(repo, e);
            return null;
        }
    }

    @Nullable
    private Repo repoOf(File repoFile) {
        try {
            if (!repoFile.isFile()) return null;
            String url = new String(Files.readAllBytes(repoFile.toPath()), StandardCharsets.UTF_8).trim();
            for (Repo r : repos) if (r.url.equals(url)) return r;
            return new Repo(url, url);
        } catch (IOException e) {
            return null;
        }
    }

    private void failed(Repo repo, IOException e) {
        int count = failures.computeIfAbsent(repo.url, k -> new AtomicInteger()).incrementAndGet();
        if (count >= 2 && dead.add(repo.url)) {
            log.log("  ⚠ " + repo.name + " doesn't answer (" + e.getMessage() + "), skipped");
        }
    }

    /** Downloads an artifact into {@code target} (the repository of its POM first). Returns the repository or null (404). */
    @Nullable
    Repo download(String group, String path, @Nullable Repo preferred, File target, @Nullable Progress progress) throws IOException {
        IOException last = null;
        for (Repo repo : order(group, preferred)) {
            if (dead.contains(repo.url)) continue;
            File tmp = new File(target.getPath() + ".part");
            try {
                File parent = target.getParentFile();
                if (parent != null) parent.mkdirs();
                byte[] found = get(repo.url + "/" + path, tmp, progress);
                if (found == null) continue;
                if (target.exists() && !target.delete()) throw new IOException("can't replace " + target);
                if (!tmp.renameTo(target)) throw new IOException("can't write " + target);
                return repo;
            } catch (IOException e) {
                last = e;
                failed(repo, e);
            } finally {
                if (tmp.exists()) tmp.delete();
            }
        }
        if (last != null) throw last;
        return null;
    }

    /**
     * GET: the body (to {@code file} if given; then an empty array is returned), null for 404 / 410 / 401 / 403.
     */
    @Nullable
    private static byte[] get(String url, @Nullable File file, @Nullable Progress progress) throws IOException {
        for (int redirects = 0; redirects < 5; redirects++) {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(url.contains("jitpack.io") ? 90000 : 30000);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent", "SketchwareArena/1.0 (Maven resolver)");
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                    url = new URL(new URL(url), c.getHeaderField("Location")).toString();
                    continue;
                }
                if (code == 404 || code == 410 || code == 401 || code == 403 || code == 400) return null;
                if (code != 200) throw new IOException("HTTP " + code);
                long total = c.getContentLengthLong();
                try (InputStream in = c.getInputStream();
                     OutputStream out = file != null ? new FileOutputStream(file) : new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[16384];
                    long done = 0, reported = 0;
                    for (int n; (n = in.read(buffer)) > 0; ) {
                        out.write(buffer, 0, n);
                        done += n;
                        if (progress != null && done - reported > 65536) {
                            reported = done;
                            progress.bytes(done, total);
                        }
                    }
                    if (progress != null) progress.bytes(done, total);
                    return out instanceof ByteArrayOutputStream b ? b.toByteArray() : new byte[0];
                }
            } finally {
                c.disconnect();
            }
        }
        throw new IOException("too many redirects");
    }

    @NonNull
    static String sizeText(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1048576) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.1f MB", bytes / 1048576.0);
    }
}
