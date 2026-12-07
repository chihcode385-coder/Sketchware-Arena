package pro.sketchware.activities.github;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import a.a.a.MapUtils;
import a.a.a.lC;
import pro.sketchware.gradle.AndroidProjectExporter;

/**
 * "Publish to Google Play": exports the project as a Gradle project, builds a signed App Bundle on GitHub
 * Actions (temporary private repository, deleted afterwards) and uploads it to a Play Console track with
 * a Google Cloud service account (Android Publisher API). The signed .aab is also saved to Downloads.
 */
public final class PlayPublish {

    private static final String TAG = "PlayPublish";
    private static final String PREFS = "play_publish";
    private static final String WORKFLOW_PATH = ".github/workflows/sketchware-arena-play.yml";
    public static final String[] TRACKS = {"internal", "alpha", "beta", "production"};

    /** Per-project settings (the service account key is copied to the app's private storage). */
    public static final class Settings {
        public String track = "internal";
        public boolean draft;
        public String releaseName = "";
        public String notes = "";
        /** Staged rollout in percent for production, 100 = everyone */
        public int rolloutPercent = 100;
        public boolean bumpVersionCode = true;

        public static Settings load(Context context, String scId) {
            SharedPreferences p = prefs(context);
            Settings s = new Settings();
            s.track = p.getString(scId + ".track", "internal");
            s.draft = p.getBoolean(scId + ".draft", false);
            s.notes = p.getString(scId + ".notes", "");
            s.rolloutPercent = p.getInt(scId + ".rollout", 100);
            s.bumpVersionCode = p.getBoolean(scId + ".bump", true);
            return s;
        }

        public void save(Context context, String scId) {
            prefs(context).edit()
                    .putString(scId + ".track", track)
                    .putBoolean(scId + ".draft", draft)
                    .putString(scId + ".notes", notes)
                    .putInt(scId + ".rollout", rolloutPercent)
                    .putBoolean(scId + ".bump", bumpVersionCode)
                    .apply();
        }
    }

    public interface Listener {
        void onProgress(String message);

        boolean isCanceled();
    }

    /** Outcome of a successful upload. */
    public static final class Result {
        public final String message;
        @Nullable
        public final File aab;

        Result(String message, @Nullable File aab) {
            this.message = message;
            this.aab = aab;
        }
    }

    private PlayPublish() {
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // ------------------------------------------------------------------ service account

    /** The service account key stored for this project, or null. */
    @Nullable
    public static File serviceAccountFile(Context context, String scId) {
        File file = new File(context.getFilesDir(), "play/" + scId + ".json");
        if (file.isFile()) return file;
        File shared = new File(context.getFilesDir(), "play/default.json");
        return shared.isFile() ? shared : null;
    }

    /** The client_email of a stored service account, or null. */
    @Nullable
    public static String serviceAccountEmail(Context context, String scId) {
        File file = serviceAccountFile(context, scId);
        if (file == null) return null;
        try {
            return new JSONObject(new String(GitHubActionsBuild.readFile(file), StandardCharsets.UTF_8)).optString("client_email", null);
        } catch (Exception e) {
            return null;
        }
    }

    /** Validates and stores a service account JSON key for this project (and as the default for others). */
    public static String importServiceAccount(Context context, String scId, File source) throws IOException {
        byte[] bytes = GitHubActionsBuild.readFile(source);
        JSONObject json;
        try {
            json = new JSONObject(new String(bytes, StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IOException("Not a JSON file");
        }
        if (!"service_account".equals(json.optString("type")) || json.optString("private_key").isEmpty()
                || json.optString("client_email").isEmpty()) {
            throw new IOException("This isn't a Google Cloud service account key (type service_account with a private key)");
        }
        File dir = new File(context.getFilesDir(), "play");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't write " + dir);
        for (String name : new String[]{scId + ".json", "default.json"}) {
            try (OutputStream out = new FileOutputStream(new File(dir, name))) {
                out.write(bytes);
            }
        }
        return json.optString("client_email");
    }

    public static void removeServiceAccount(Context context, String scId) {
        //noinspection ResultOfMethodCallIgnored
        new File(context.getFilesDir(), "play/" + scId + ".json").delete();
    }

    // ------------------------------------------------------------------ version

    public static int versionCode(String scId) {
        HashMap<String, Object> metadata = lC.b(scId);
        try {
            return Integer.parseInt(MapUtils.c(metadata, "sc_ver_code").trim());
        } catch (Exception e) {
            return 1;
        }
    }

    public static String versionName(String scId) {
        HashMap<String, Object> metadata = lC.b(scId);
        return metadata == null ? "" : MapUtils.c(metadata, "sc_ver_name");
    }

    public static String packageName(String scId) {
        HashMap<String, Object> metadata = lC.b(scId);
        return metadata == null ? "" : MapUtils.c(metadata, "my_sc_pkg_name");
    }

    private static void setVersionCode(String scId, int code) {
        HashMap<String, Object> metadata = lC.b(scId);
        if (metadata == null) return;
        metadata.put("sc_ver_code", String.valueOf(code));
        lC.a(scId, metadata);
    }

    // ------------------------------------------------------------------ publish

    /** Runs the whole upload. Network calls: call from a background thread. */
    public static Result publish(Context context, String scId, Settings settings, Listener listener) throws Exception {
        GitHubClient client = GitHubClient.get(context);
        if (!client.isSignedIn()) {
            throw new IOException("Sign in to GitHub first: open the drawer → GitHub. The bundle is built on GitHub Actions.");
        }
        String scopes = null;
        try {
            scopes = client.fetchTokenScopes();
        } catch (IOException e) {
            Log.w(TAG, "scopes", e);
        }
        if (scopes != null && !scopes.isEmpty() && !GitHubActionsBuild.hasScope(scopes, "workflow")) {
            throw new IOException("Your GitHub sign-in is missing the \"workflow\" permission. Open the drawer → GitHub,"
                    + " sign out and sign in again.");
        }
        GitHubSigning signing = GitHubSigning.load(context, scId);
        String problem = signing.validate();
        if (problem != null) throw new IOException("Release signing: " + problem);
        File serviceAccount = serviceAccountFile(context, scId);
        if (serviceAccount == null) throw new IOException("Choose the Google Play service account key (JSON) first");
        String packageName = packageName(scId);
        if (packageName.isEmpty()) throw new IOException("The project has no package name");

        int oldVersion = versionCode(scId);
        boolean bumped = false;
        if (settings.bumpVersionCode) {
            setVersionCode(scId, oldVersion + 1);
            bumped = true;
            listener.onProgress("Version code " + oldVersion + " → " + (oldVersion + 1));
        }
        boolean success = false;
        try {
            listener.onProgress("Generating the Android project");
            File gradleDir = AndroidProjectExporter.export(context, scId);
            checkCanceled(listener);

            Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
            GitHubActionsBuild.collectFiles(gradleDir, "", GitHubActionsBuild.EXCLUDED, changes);
            if (!changes.containsKey("settings.gradle") && !changes.containsKey("settings.gradle.kts")) {
                throw new IOException("No Gradle project in " + gradleDir.getAbsolutePath());
            }
            changes.put(WORKFLOW_PATH, GitHubClient.Change.content(readAsset(context, "github/play-workflow.yml")));
            changes.put(".github/play-upload.py", GitHubClient.Change.content(readAsset(context, "github/play-upload.py")));

            JSONObject inputs = new JSONObject()
                    .put("keystore", signing.keystoreBase64())
                    .put("store_password", signing.storePassword)
                    .put("key_alias", signing.alias)
                    .put("key_password", signing.effectiveKeyPassword())
                    .put("service_account", Base64.encodeToString(GitHubActionsBuild.readFile(serviceAccount), Base64.NO_WRAP))
                    .put("release", Base64.encodeToString(new JSONObject()
                            .put("package_name", packageName)
                            .put("track", settings.track)
                            .put("status", settings.draft ? "draft" : "completed")
                            .put("release_name", settings.releaseName == null ? "" : settings.releaseName)
                            .put("notes", settings.notes == null ? "" : settings.notes)
                            .put("rollout", "production".equals(settings.track) && settings.rolloutPercent > 0 && settings.rolloutPercent < 100
                                    ? String.format(Locale.US, "%.2f", settings.rolloutPercent / 100f) : "")
                            .toString().getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP));

            String repoName = "sketchware-play-" + GitHubActionsBuild.sanitizeName(scId) + "-" + Long.toString(System.currentTimeMillis() / 1000L, 36);
            listener.onProgress("GitHub: creating the temporary repository " + repoName);
            JSONObject repo = client.createRepo(repoName, "Temporary Sketchware Arena Google Play upload, deleted automatically", true, true);
            String fullName = repo.getString("full_name");
            String branch = repo.optString("default_branch", "main");
            try {
                for (int i = 0; i < 20 && client.getBranchSha(fullName, branch) == null; i++) {
                    checkCanceled(listener);
                    Thread.sleep(1500);
                }
                String sha = client.commit(fullName, branch, changes, "Sketchware Arena Google Play upload", listener::onProgress);
                if (sha == null) throw new IOException("GitHub didn't return the commit");

                listener.onProgress("GitHub Actions: starting the signed bundle build");
                for (int attempt = 0; ; attempt++) {
                    checkCanceled(listener);
                    try {
                        client.dispatchWorkflow(fullName, WORKFLOW_PATH.substring(WORKFLOW_PATH.lastIndexOf('/') + 1), branch, inputs);
                        break;
                    } catch (GitHubClient.ApiException e) {
                        if (attempt >= 10 || (e.code != 404 && e.code != 422)) throw e;
                        Thread.sleep(3000);
                    }
                }

                long runId = -1;
                long waitStart = System.currentTimeMillis();
                while (runId == -1) {
                    checkCanceled(listener);
                    for (JSONObject run : client.listWorkflowRuns(fullName, sha)) {
                        runId = run.getLong("id");
                        break;
                    }
                    if (runId != -1) break;
                    if (System.currentTimeMillis() - waitStart > 3 * 60_000L) {
                        throw new IOException("GitHub Actions didn't start. Make sure Actions are enabled for your account.");
                    }
                    Thread.sleep(4000);
                }

                long start = System.currentTimeMillis();
                JSONObject run;
                while (true) {
                    checkCanceled(listener);
                    run = client.getWorkflowRun(fullName, runId);
                    String status = run.optString("status");
                    if ("completed".equals(status)) break;
                    long seconds = (System.currentTimeMillis() - start) / 1000;
                    listener.onProgress(String.format(Locale.US, "GitHub Actions: %s (%d:%02d)",
                            "queued".equals(status) || "waiting".equals(status) || "pending".equals(status)
                                    ? "queued" : GitHubActionsBuild.currentStep(client, fullName, runId),
                            seconds / 60, seconds % 60));
                    if (seconds > 70 * 60) throw new IOException("The build took too long");
                    Thread.sleep(8000);
                }

                JSONObject playResult = downloadJsonArtifact(context, client, fullName, runId, "play-result");
                File aab = null;
                try {
                    aab = downloadAab(context, client, fullName, runId, scId, oldVersion + (bumped ? 1 : 0));
                } catch (Exception e) {
                    Log.w(TAG, "aab", e);
                }
                if (!"success".equals(run.optString("conclusion"))) {
                    String message = playResult != null ? playResult.optString("message") : null;
                    if (message == null || message.isEmpty()) {
                        throw new GitHubActionsBuild.BuildFailedException("The build " + run.optString("conclusion") + "\n\n"
                                + GitHubActionsBuild.failureLog(client, fullName, runId));
                    }
                    throw new GitHubActionsBuild.BuildFailedException(message + (aab != null ? "\n\nThe signed bundle was saved to "
                            + aab.getAbsolutePath() : ""));
                }
                success = true;
                String message = playResult != null ? playResult.optString("message", "Uploaded to Google Play") : "Uploaded to Google Play";
                return new Result(message, aab);
            } finally {
                listener.onProgress("GitHub: deleting the temporary repository");
                try {
                    client.deleteRepo(fullName);
                } catch (Exception e) {
                    Log.w(TAG, "Couldn't delete " + fullName, e);
                }
            }
        } finally {
            if (bumped && !success) {
                /* Nothing reached Play: give the version code back */
                setVersionCode(scId, oldVersion);
            }
        }
    }

    @Nullable
    private static JSONObject downloadJsonArtifact(Context context, GitHubClient client, String fullName, long runId, String name) {
        try {
            for (JSONObject artifact : client.listRunArtifacts(fullName, runId)) {
                if (!name.equals(artifact.optString("name")) || artifact.optBoolean("expired")) continue;
                File zip = new File(context.getCacheDir(), "play-artifact.zip");
                client.downloadApiUrl(artifact.getString("archive_download_url"), zip);
                try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
                    ZipEntry entry;
                    while ((entry = in.getNextEntry()) != null) {
                        if (entry.getName().endsWith(".json")) {
                            ByteArrayOutputStream out = new ByteArrayOutputStream();
                            copy(in, out);
                            return new JSONObject(out.toString("UTF-8"));
                        }
                    }
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    zip.delete();
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "result", e);
        }
        return null;
    }

    @Nullable
    private static File downloadAab(Context context, GitHubClient client, String fullName, long runId, String scId, int versionCode) throws Exception {
        for (JSONObject artifact : client.listRunArtifacts(fullName, runId)) {
            if (!"aab".equals(artifact.optString("name")) || artifact.optBoolean("expired")) continue;
            File zip = new File(context.getCacheDir(), "play-aab.zip");
            client.downloadApiUrl(artifact.getString("archive_download_url"), zip);
            try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
                ZipEntry entry;
                while ((entry = in.getNextEntry()) != null) {
                    if (!entry.getName().endsWith(".aab")) continue;
                    File out = new File(GitHubClient.downloadsFolder(), GitHubActionsBuild.sanitizeName(scId) + "-" + versionCode + "-release.aab");
                    File parent = out.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (OutputStream os = new FileOutputStream(out)) {
                        copy(in, os);
                    }
                    return out;
                }
            } finally {
                //noinspection ResultOfMethodCallIgnored
                zip.delete();
            }
        }
        return null;
    }

    private static byte[] readAsset(Context context, String path) throws IOException {
        try (InputStream in = context.getAssets().open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out);
            return out.toByteArray();
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
    }

    private static void checkCanceled(@NonNull Listener listener) {
        if (listener.isCanceled()) throw new CancellationException("Canceled");
    }
}
