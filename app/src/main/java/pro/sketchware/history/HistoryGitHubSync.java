package pro.sketchware.history;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Log;

import androidx.annotation.Nullable;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import pro.sketchware.activities.github.GitHubClient;

/**
 * Optional: mirrors every version of a project as a commit on a GitHub repository.
 * {@code project/<path>} holds the raw files (restorable), {@code readable/<name>.txt} the decrypted
 * logic / view / file / library / resource data so the diffs are readable on GitHub too.
 * Stateless: compares git blob shas with the remote tree, so failed syncs simply catch up next time.
 */
public final class HistoryGitHubSync {

    private static final String TAG = "HistoryGitHubSync";
    private static final Object LOCK = new Object();

    private HistoryGitHubSync() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(ProjectHistory.PREFS, Context.MODE_PRIVATE);
    }

    @Nullable
    public static String getRepo(Context context, String scId) {
        return prefs(context).getString("gh_repo_" + scId, null);
    }

    public static String getBranch(Context context, String scId) {
        return prefs(context).getString("gh_branch_" + scId, "main");
    }

    public static void setRepo(Context context, String scId, @Nullable String fullName, @Nullable String branch) {
        SharedPreferences.Editor e = prefs(context).edit();
        if (fullName == null) {
            e.remove("gh_repo_" + scId).remove("gh_branch_" + scId);
        } else {
            e.putString("gh_repo_" + scId, fullName).putString("gh_branch_" + scId, branch == null ? "main" : branch);
        }
        e.apply();
    }

    static void onSnapshot(Context context, ProjectHistory.Snapshot snap) {
        String repo = getRepo(context, snap.scId);
        if (repo == null || !GitHubClient.get(context).isSignedIn()) return;
        try {
            push(context, snap, null);
        } catch (Throwable t) {
            Log.w(TAG, "Sync of " + snap.scId + " to " + repo + " failed", t);
        }
    }

    /** @return commit sha, or null if the remote is already up to date */
    @Nullable
    public static String push(Context context, ProjectHistory.Snapshot snap, @Nullable GitHubClient.Progress progress) throws Exception {
        String repo = getRepo(context, snap.scId);
        if (repo == null) throw new IOException("No GitHub repository linked");
        String branch = getBranch(context, snap.scId);
        GitHubClient client = GitHubClient.get(context);
        synchronized (LOCK) {
            Map<String, String> remote;
            try {
                remote = client.listAllFiles(repo, branch);
            } catch (GitHubClient.ApiException e) {
                if (e.code != 404 && e.code != 409) throw e;
                remote = new LinkedHashMap<>();
            }
            Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
            Map<String, Boolean> wanted = new LinkedHashMap<>();
            for (Map.Entry<String, ProjectHistory.Entry> e : snap.files.entrySet()) {
                byte[] data = ProjectHistory.readObject(snap.scId, e.getValue().sha);
                String rawPath = "project/" + e.getKey();
                addIfChanged(changes, remote, rawPath, data);
                wanted.put(rawPath, true);
                if (ProjectHistory.isEncrypted(e.getKey())) {
                    String plain = ProjectHistory.decrypt(data);
                    if (plain != null) {
                        String readablePath = "readable/" + ProjectHistory.displayName(e.getKey()) + ".txt";
                        addIfChanged(changes, remote, readablePath, plain.getBytes(StandardCharsets.UTF_8));
                        wanted.put(readablePath, true);
                    }
                }
            }
            for (String path : remote.keySet()) {
                if ((path.startsWith("project/") || path.startsWith("readable/")) && !wanted.containsKey(path)) {
                    changes.put(path, GitHubClient.Change.delete());
                }
            }
            if (!remote.containsKey("README.md")) {
                changes.put("README.md", GitHubClient.Change.content(("# Sketchware project history\n\n"
                        + "Every commit is one saved version of the Sketchware project `" + snap.scId + "`, "
                        + "made by Sketchware Arena's Version History.\n\n"
                        + "- `project/` - the raw project files (paths relative to the `.sketchware` folder)\n"
                        + "- `readable/` - decrypted logic / view / file / library / resource data\n")
                        .getBytes(StandardCharsets.UTF_8)));
            }
            if (changes.isEmpty()) return null;
            String when = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date(snap.time));
            String message = (snap.label != null && !snap.label.isEmpty() ? snap.label : "Save") + " · " + when;
            return client.commit(repo, branch, changes, message, progress);
        }
    }

    private static void addIfChanged(Map<String, GitHubClient.Change> changes, Map<String, String> remote, String path, byte[] data) {
        String sha = remote.get(path);
        if (sha == null || !sha.equals(gitBlobSha(data))) changes.put(path, GitHubClient.Change.content(data));
    }

    static String gitBlobSha(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(("blob " + data.length + "\0").getBytes(StandardCharsets.US_ASCII));
            md.update(data);
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format(Locale.ROOT, "%02x", b));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
