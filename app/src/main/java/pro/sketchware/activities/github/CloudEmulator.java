package pro.sketchware.activities.github;

import android.content.Context;
import android.net.Uri;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;

/**
 * "Run on Cloud Emulator": runs the user's app on an Android emulator inside GitHub Actions (in the
 * user's own private repository {@value #REPO_NAME}) and streams the screen (scrcpy-server H.264 → WebCodecs).
 * <p>
 * Every session is a branch {@code run-…}: it carries either the APK ({@code run/app.apk}) or the
 * Gradle project ({@code run/project}, built in the cloud while the emulator boots). The workflow
 * reports its progress and the final link as the commit status {@code cloud-emulator}.
 */
public final class CloudEmulator {

    private static final String TAG = "CloudEmulator";
    public static final String REPO_NAME = "sketchware-cloud-emulator";
    static final String WORKFLOW_FILE = "sketchware-cloud-emulator.yml";
    private static final String WORKFLOW_PATH = ".github/workflows/" + WORKFLOW_FILE;
    private static final String SCRIPT_PATH = ".github/emulator/live.sh";
    private static final String REPLAY_PATH = ".github/emulator/replay.py";
    private static final String SCREEN_PATH = ".github/emulator/screen.py";
    private static final String STATUS_CONTEXT = "cloud-emulator";

    public interface Listener {
        void onProgress(String message);

        boolean isCanceled();
    }

    /** A running (or starting) session. */
    public static final class Session {
        public final String repo;
        public final String branch;
        public final String password;
        public final String packageName;
        /** sc_id of the project (recorded tests are saved for it) */
        public volatile String projectId;
        public volatile String sha;
        public volatile long runId = -1;
        /** Public URL of the password-protected page (no password inside) */
        public volatile String url;
        public volatile String lastStatus = "";
        public final long startedAt = System.currentTimeMillis();
        /** "size:lastModified" of the APK installed on the emulator (null: unknown / Gradle project) */
        public volatile String installedApk;
        public final int minutes;
        /** Android API level and system image type (google_apis, google_apis_playstore, default) */
        public volatile int api;
        public volatile String image = "google_apis";
        /** a second device shown next to the first one */
        public volatile boolean secondary;

        Session(String repo, String branch, String password, String packageName, int minutes) {
            this.repo = repo;
            this.branch = branch;
            this.password = password;
            this.packageName = packageName;
            this.minutes = minutes;
        }

        /**
         * Page that shows only the device screen (the password travels as ?k=, Caddy then sets a cookie).
         * {@code webCodecs}: sharp H.264 video drawn with WebCodecs; otherwise JPEG screenshots (old WebViews).
         */
        public String streamUrl(boolean webCodecs) {
            return url.replaceAll("/+$", "") + "/?k=" + Uri.encode(password) + "&mode=" + (webCodecs ? "h264" : "jpeg");
        }

        /** Address to share: opens the device list (password asked by the browser, user "arena"). */
        public String shareUrl() {
            return url;
        }

        public String runUrl() {
            return runId > 0 ? "https://github.com/" + repo + "/actions/runs/" + runId : "https://github.com/" + repo + "/actions";
        }
    }

    private CloudEmulator() {
    }

    /**
     * Prepares the repository, uploads the APK (or the Gradle project when {@code apk} is null) on a new
     * branch and starts the workflow. Network calls: run on a background thread.
     */
    public static Session start(Context context, String projectId, @Nullable File apk, @Nullable File gradleDir,
                                String packageName, int api, int minutes, Listener listener) throws Exception {
        return start(context, projectId, apk, gradleDir, packageName, api, minutes, "google_apis", false, listener);
    }

    /**
     * @param image     system image type: google_apis, google_apis_playstore or default
     * @param secondary a second device next to the running one (the other sessions keep running)
     */
    public static Session start(Context context, String projectId, @Nullable File apk, @Nullable File gradleDir,
                                String packageName, int api, int minutes, String image, boolean secondary,
                                Listener listener) throws Exception {
        GitHubClient client = GitHubClient.get(context);
        String[] prepared = prepare(context, client, listener);
        String repo = prepared[0];
        String baseSha = prepared[1];

        /* Only one emulator at a time (plus a second device): stop older sessions and remove their branches */
        if (!secondary) stopOthers(client, repo, null);

        String branch = "run-" + GitHubActionsBuild.sanitizeName(projectId) + "-" + Long.toString(System.currentTimeMillis() / 1000L, 36)
                + (secondary ? "-b" : "");
        client.createBranch(repo, branch, baseSha);
        String password = randomPassword();
        Session session = new Session(repo, branch, password, packageName == null ? "" : packageName, minutes);
        session.projectId = projectId;
        session.api = api;
        session.image = image == null || image.isEmpty() ? "google_apis" : image;
        session.secondary = secondary;
        try {
            Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
            String mode = addApp(changes, apk, gradleDir, listener);
            checkCanceled(listener);
            session.sha = client.commit(repo, branch, changes, "Run " + projectId + " on the cloud emulator", listener::onProgress);
            if (session.sha == null) throw new IOException("GitHub didn't return the commit");

            listener.onProgress("GitHub Actions: starting the emulator");
            JSONObject inputs = new JSONObject()
                    .put("password", password)
                    .put("minutes", String.valueOf(minutes))
                    .put("mode", mode)
                    .put("package", session.packageName)
                    .put("api", String.valueOf(api))
                    .put("image", session.image);
            dispatch(client, repo, branch, inputs, listener);
            return session;
        } catch (Exception e) {
            try {
                client.deleteBranch(repo, branch);
            } catch (Exception ignored) {
            }
            throw e;
        }
    }

    /** Adds the APK (or the Gradle project) to a run commit; returns the workflow mode. */
    static String addApp(Map<String, GitHubClient.Change> changes, @Nullable File apk, @Nullable File gradleDir, Listener listener) throws IOException {
        if (apk != null) {
            listener.onProgress(String.format(Locale.US, "GitHub: uploading the APK (%.1f MB)", apk.length() / 1048576f));
            changes.put("run/app.apk", GitHubClient.Change.content(GitHubActionsBuild.readFile(apk)));
            return "apk";
        } else if (gradleDir != null) {
            Map<String, GitHubClient.Change> files = new LinkedHashMap<>();
            GitHubActionsBuild.collectFiles(gradleDir, "", GitHubActionsBuild.EXCLUDED, files);
            for (Map.Entry<String, GitHubClient.Change> entry : files.entrySet()) {
                changes.put("run/project/" + entry.getKey(), entry.getValue());
            }
            if (!changes.containsKey("run/project/settings.gradle") && !changes.containsKey("run/project/settings.gradle.kts")) {
                throw new IOException("No Gradle project in " + gradleDir.getAbsolutePath());
            }
            return "gradle";
        }
        throw new IllegalArgumentException("Nothing to run");
    }

    static void dispatch(GitHubClient client, String repo, String branch, JSONObject inputs, Listener listener) throws Exception {
        for (int attempt = 0; ; attempt++) {
            checkCanceled(listener);
            try {
                client.dispatchWorkflow(repo, WORKFLOW_FILE, branch, inputs);
                return;
            } catch (GitHubClient.ApiException e) {
                if (attempt >= 10 || (e.code != 404 && e.code != 422)) throw e;
                Thread.sleep(3000);
            }
        }
    }

    /**
     * Checks the sign-in, creates the repository when needed and keeps the workflow and its scripts up
     * to date on the default branch. Returns {repo, sha of the default branch}.
     */
    private static final Object PREPARE_LOCK = new Object();

    /** Several sessions / test runs (different API levels) may start at once: one sync of the repository at a time. */
    static String[] prepare(Context context, GitHubClient client, Listener listener) throws Exception {
        synchronized (PREPARE_LOCK) {
            return prepareLocked(context, client, listener);
        }
    }

    private static String[] prepareLocked(Context context, GitHubClient client, Listener listener) throws Exception {
        if (!client.isSignedIn()) {
            throw new IOException("Sign in to GitHub first: open the drawer → GitHub, then try again.");
        }
        String scopes = null;
        try {
            scopes = client.fetchTokenScopes();
        } catch (GitHubClient.ApiException e) {
            if (e.code == 401) {
                throw new GitHubClient.ApiException(401, GitHubClient.AUTH_ERROR_MARK + " (HTTP 401: Bad credentials)."
                        + " The saved GitHub token has expired, was revoked or is wrong, so the emulator can't start.\n\n"
                        + "Tap \"Sign in again\", sign out and sign in (or paste a new token with the repo and workflow permissions).");
            }
            Log.w(TAG, "Couldn't read the token scopes", e);
        } catch (IOException e) {
            Log.w(TAG, "Couldn't read the token scopes", e);
        }
        if (scopes != null && !scopes.isEmpty() && !GitHubActionsBuild.hasScope(scopes, "workflow")) {
            throw new IOException("Your GitHub sign-in is missing the \"workflow\" permission. Open the drawer → GitHub,"
                    + " sign out and sign in again.");
        }
        String login = client.fetchUser().getString("login");
        String repo = login + "/" + REPO_NAME;

        listener.onProgress("GitHub: preparing " + repo);
        String defaultBranch;
        try {
            defaultBranch = client.getRepo(repo).optString("default_branch", "main");
        } catch (GitHubClient.ApiException e) {
            if (e.code != 404) throw e;
            listener.onProgress("GitHub: creating the private repository " + REPO_NAME);
            JSONObject created = client.createRepo(REPO_NAME, "Sketchware Arena cloud emulator (runs your apps on GitHub Actions)", true, true);
            defaultBranch = created.optString("default_branch", "main");
        }
        String baseSha = null;
        for (int i = 0; i < 20 && (baseSha = client.getBranchSha(repo, defaultBranch)) == null; i++) {
            checkCanceled(listener);
            Thread.sleep(1500);
        }
        if (baseSha == null) throw new IOException("The repository " + repo + " has no branch " + defaultBranch);

        /* Keep the workflow and the script up to date on the default branch (workflow_dispatch needs it there) */
        byte[] workflow = readAsset(context, "github/cloud-emulator.yml");
        byte[] script = readAsset(context, "github/cloud-live.sh");
        Map<String, GitHubClient.Change> setup = new LinkedHashMap<>();
        String remoteWorkflow = client.getFileText(repo, WORKFLOW_PATH, defaultBranch);
        if (!new String(workflow, StandardCharsets.UTF_8).equals(remoteWorkflow)) {
            setup.put(WORKFLOW_PATH, GitHubClient.Change.content(workflow));
        }
        String remoteScript = client.getFileText(repo, SCRIPT_PATH, defaultBranch);
        if (!new String(script, StandardCharsets.UTF_8).equals(remoteScript)) {
            setup.put(SCRIPT_PATH, GitHubClient.Change.content(script));
        }
        byte[] replay = readAsset(context, "github/replay.py");
        String remoteReplay = client.getFileText(repo, REPLAY_PATH, defaultBranch);
        if (!new String(replay, StandardCharsets.UTF_8).equals(remoteReplay)) {
            setup.put(REPLAY_PATH, GitHubClient.Change.content(replay));
        }
        byte[] screen = readAsset(context, "github/cloud-screen.py");
        String remoteScreen = client.getFileText(repo, SCREEN_PATH, defaultBranch);
        if (!new String(screen, StandardCharsets.UTF_8).equals(remoteScreen)) {
            setup.put(SCREEN_PATH, GitHubClient.Change.content(screen));
        }
        if (!setup.isEmpty()) {
            listener.onProgress("GitHub: updating the emulator workflow");
            try {
                String sha = client.commit(repo, defaultBranch, setup, "Update the Sketchware Arena cloud emulator", null);
                if (sha != null) baseSha = sha;
            } catch (GitHubClient.ApiException e) {
                if (String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT).contains("workflow")) {
                    throw new IOException("GitHub refused the workflow file: your sign-in is missing the \"workflow\""
                            + " permission. Open the drawer → GitHub, sign out and sign in again.", e);
                }
                throw e;
            }
        }

        return new String[]{repo, baseSha};
    }

    /**
     * Waits until the emulator page is online and returns its URL. Reports the workflow's progress.
     * Throws when the run fails or ends before publishing a link.
     */
    public static String waitForLink(Context context, Session session, Listener listener) throws Exception {
        GitHubClient client = GitHubClient.get(context);
        long start = System.currentTimeMillis();
        while (true) {
            checkCanceled(listener);
            long seconds = (System.currentTimeMillis() - start) / 1000;
            if (session.runId <= 0) {
                for (JSONObject run : client.listWorkflowFileRuns(session.repo, WORKFLOW_FILE, session.branch, 5)) {
                    session.runId = run.getLong("id");
                    break;
                }
                if (session.runId <= 0 && seconds > 180) {
                    throw new IOException("GitHub Actions didn't start the emulator. Make sure Actions are enabled for your account.");
                }
            }
            String description = null;
            for (JSONObject status : client.listCommitStatuses(session.repo, session.sha)) {
                if (!STATUS_CONTEXT.equals(status.optString("context"))) continue;
                String state = status.optString("state");
                description = status.optString("description");
                String target = status.optString("target_url", "");
                if ("success".equals(state) && target.startsWith("http")) {
                    session.url = target;
                    session.lastStatus = description;
                    return target;
                }
                if ("failure".equals(state) || "error".equals(state)) {
                    String log = session.runId > 0 ? GitHubActionsBuild.failureLog(client, session.repo, session.runId) : "";
                    throw new GitHubActionsBuild.BuildFailedException(description + (log.isEmpty() ? "" : "\n\n" + log));
                }
                break; // newest status first
            }
            if (session.runId > 0) {
                JSONObject run = client.getWorkflowRun(session.repo, session.runId);
                if ("completed".equals(run.optString("status"))) {
                    throw new GitHubActionsBuild.BuildFailedException("The cloud emulator stopped (" + run.optString("conclusion") + ")\n\n"
                            + GitHubActionsBuild.failureLog(client, session.repo, session.runId));
                }
                if (description == null) {
                    String status = run.optString("status");
                    description = "queued".equals(status) || "waiting".equals(status) || "pending".equals(status)
                            ? "Waiting for a GitHub runner" : GitHubActionsBuild.currentStep(client, session.repo, session.runId);
                }
            }
            if (description == null) description = "Waiting for GitHub Actions";
            session.lastStatus = description;
            listener.onProgress(String.format(Locale.US, "%s (%d:%02d)", description, seconds / 60, seconds % 60));
            if (seconds > 45 * 60) throw new IOException("The cloud emulator took too long to start");
            Thread.sleep(5000);
        }
    }

    /** Latest status description of a running session (crash notices etc.), or null. */
    @Nullable
    public static String latestStatus(Context context, Session session) {
        try {
            for (JSONObject status : GitHubClient.get(context).listCommitStatuses(session.repo, session.sha)) {
                if (STATUS_CONTEXT.equals(status.optString("context"))) {
                    return status.optString("state") + "|" + status.optString("description");
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "status", e);
        }
        return null;
    }

    /** Cancels the run and deletes the session branch. */
    public static void stop(Context context, Session session) {
        GitHubClient client = GitHubClient.get(context);
        try {
            if (session.runId <= 0) {
                for (JSONObject run : client.listWorkflowFileRuns(session.repo, WORKFLOW_FILE, session.branch, 5)) {
                    session.runId = run.getLong("id");
                    break;
                }
            }
            if (session.runId > 0) client.cancelWorkflowRun(session.repo, session.runId);
        } catch (Exception e) {
            Log.w(TAG, "Couldn't cancel the run", e);
        }
        try {
            client.deleteBranch(session.repo, session.branch);
        } catch (Exception e) {
            Log.w(TAG, "Couldn't delete " + session.branch, e);
        }
    }

    private static void stopOthers(GitHubClient client, String repo, @Nullable String keepBranch) {
        try {
            for (JSONObject run : client.listWorkflowFileRuns(repo, WORKFLOW_FILE, 20)) {
                String status = run.optString("status");
                String head = run.optString("head_branch");
                /* recorded test runs (test-…) run next to a live session */
                if (!"completed".equals(status) && !head.equals(keepBranch) && !head.startsWith("test-")) {
                    try {
                        client.cancelWorkflowRun(repo, run.getLong("id"));
                    } catch (Exception ignored) {
                    }
                }
            }
            for (String name : client.listBranchNames(repo)) {
                if (name.startsWith("run-") && !name.equals(keepBranch)) client.deleteBranch(repo, name);
            }
        } catch (Exception e) {
            Log.w(TAG, "Couldn't stop older sessions", e);
        }
    }

    static String randomPassword() {
        String chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 14; i++) sb.append(chars.charAt(random.nextInt(chars.length())));
        return sb.toString();
    }

    static byte[] readAsset(Context context, String path) throws IOException {
        try (InputStream in = context.getAssets().open(path)) {
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }

    static void checkCanceled(Listener listener) {
        if (listener.isCanceled()) throw new CancellationException("Canceled");
    }
}
