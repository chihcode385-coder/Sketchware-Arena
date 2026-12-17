package pro.sketchware.git;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;

import androidx.annotation.Nullable;

import org.eclipse.jgit.transport.CredentialsProvider;
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;

import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Android side of the project Git: paths, the committer identity, credentials and the project ↔ working tree sync.
 */
public final class GitService {

    private static final String PREFS = "project_git";

    private GitService() {
    }

    public static void setup(Context context) {
        AndroidSystemReader.install(new File(context.getFilesDir(), "jgit"));
    }

    public static File workTree(String scId) {
        return new File(SketchwarePaths.getRoot(), ".sketchware/git/" + scId);
    }

    public static ProjectGit git(Context context, String scId) {
        setup(context);
        return new ProjectGit(workTree(scId));
    }

    public static boolean isEnabled(String scId) {
        return new File(workTree(scId), ".git").isDirectory();
    }

    /** Project → working tree. */
    public static int exportProject(String scId) throws IOException {
        return GitProjectFiles.exportProject(SketchwarePaths.getRoot(), scId, workTree(scId));
    }

    /**
     * Working tree → project. Unsaved editor changes (bak dir) are dropped so the editor loads the new files, and
     * the version history index is reset.
     */
    public static int importProject(String scId) throws IOException {
        int changes = GitProjectFiles.importProject(SketchwarePaths.getRoot(), scId, workTree(scId));
        deleteRecursive(new File(a.a.a.wq.a(scId)));
        new File(SketchwarePaths.getRoot(), ".sketchware/history/" + scId + "/index.json").delete();
        return changes;
    }

    public static void deleteRepository(String scId) {
        deleteRecursive(workTree(scId));
    }

    static void deleteRecursive(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteRecursive(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    // ------------------------------------------------------------------ identity

    public static String[] identity(Context context) {
        SharedPreferences p = prefs(context);
        String name = p.getString("name", null);
        String email = p.getString("email", null);
        if (name == null || name.isEmpty() || email == null || email.isEmpty()) {
            JSONObject user = GitHubClient.get(context).getCachedUser();
            String login = user == null ? null : user.optString("login", null);
            if (name == null || name.isEmpty()) {
                String full = user == null ? null : user.optString("name", null);
                name = full != null && !full.isEmpty() && !"null".equals(full) ? full
                        : login != null && !login.isEmpty() ? login : "Sketchware Arena";
            }
            if (email == null || email.isEmpty()) {
                email = login != null && !login.isEmpty()
                        ? user.optLong("id") + "+" + login + "@users.noreply.github.com" : "sketchware@localhost";
            }
        }
        return new String[]{name, email};
    }

    public static void setIdentity(Context context, String name, String email) {
        prefs(context).edit().putString("name", name.trim()).putString("email", email.trim()).apply();
    }

    // ------------------------------------------------------------------ credentials

    /** Username / token saved for the host of {@code url} (null if none). */
    @Nullable
    public static String[] savedCredentials(Context context, String url) {
        String host = host(url);
        if (host == null) return null;
        SharedPreferences p = prefs(context);
        String token = p.getString("token:" + host, null);
        if (token == null || token.isEmpty()) return null;
        return new String[]{p.getString("user:" + host, ""), token};
    }

    public static void saveCredentials(Context context, String url, String user, String token) {
        String host = host(url);
        if (host == null) return;
        SharedPreferences.Editor e = prefs(context).edit();
        if (token == null || token.trim().isEmpty()) {
            e.remove("user:" + host).remove("token:" + host);
        } else {
            e.putString("user:" + host, user == null ? "" : user.trim()).putString("token:" + host, token.trim());
        }
        e.apply();
    }

    /** Saved credentials of the host, else the signed-in GitHub account for github.com, else none. */
    @Nullable
    public static CredentialsProvider credentials(Context context, @Nullable String url) {
        if (url == null) return null;
        String[] saved = savedCredentials(context, url);
        if (saved != null) {
            String user = saved[0].isEmpty() ? "git" : saved[0];
            return new UsernamePasswordCredentialsProvider(user, saved[1]);
        }
        if ("github.com".equalsIgnoreCase(host(url))) {
            String token = GitHubClient.get(context).getToken();
            if (token != null && !token.isEmpty()) return new UsernamePasswordCredentialsProvider("x-access-token", token);
        }
        return null;
    }

    @Nullable
    static String host(@Nullable String url) {
        if (url == null) return null;
        try {
            String h = Uri.parse(url.trim()).getHost();
            return h == null ? null : h.toLowerCase(java.util.Locale.ROOT);
        } catch (Exception e) {
            return null;
        }
    }

    /** "owner/name" or a github.com URL without ".git" → a clone URL. */
    public static String normalizeUrl(String input) {
        String url = input.trim();
        if (url.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")) url = "https://github.com/" + url;
        if (url.startsWith("github.com/")) url = "https://" + url;
        if (url.startsWith("https://github.com/") && !url.endsWith(".git")) {
            while (url.endsWith("/")) url = url.substring(0, url.length() - 1);
            url = url + ".git";
        }
        return url;
    }

    public static boolean isSupportedUrl(String url) {
        return url.startsWith("https://") || url.startsWith("http://");
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }
}
