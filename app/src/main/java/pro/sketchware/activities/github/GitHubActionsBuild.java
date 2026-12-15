package pro.sketchware.activities.github;

import android.content.Context;
import android.util.Log;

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
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * "GitHub Actions" build: the Gradle project is pushed to a temporary private repository together with a
 * workflow, GitHub builds it, the APK artifact is downloaded and the temporary repository is deleted.
 */
public final class GitHubActionsBuild {

    private static final String TAG = "GitHubActionsBuild";
    private static final String WORKFLOW_ASSET = "github/build-workflow.yml";
    /** Flutter projects (pro.sketchware.flutter): flutter create + flutter build apk --release. */
    private static final String FLUTTER_WORKFLOW_ASSET = "github/flutter-build-workflow.yml";
    /** Flutter targets other than Android: github/flutter-&lt;target&gt;-workflow.yml (ios, macos, windows, linux). */
    private static final String FLUTTER_TARGET_WORKFLOW_ASSET = "github/flutter-%s-workflow.yml";
    private static final String WORKFLOW_PATH = ".github/workflows/sketchware-arena-build.yml";
    public static final String RELEASE_DEBUG_SIGNING_ASSET = "github/release-debug-signing.gradle";
    private static final String RELEASE_DEBUG_SIGNING_PATH = "sketchware-release-debug-signing.gradle";
    /** Never uploaded: build outputs, caches and Sketchware's helper files. */
    public static final Set<String> EXCLUDED = new HashSet<>(Arrays.asList(
            "build", "app/build", ".gradle", ".sketchware", "local.properties", ".idea", ".cxx", "app/.cxx",
            // Flutter projects
            ".dart_tool", ".flutter-plugins", ".flutter-plugins-dependencies", "android/.gradle", "android/build",
            "android/app/build", "android/local.properties", "ios/Pods", ".pub-cache"));

    public interface Listener {
        void onProgress(String message);

        boolean isCanceled();
    }

    /** The build on GitHub failed; the message contains the end of the build log. */
    public static class BuildFailedException extends Exception {
        public BuildFailedException(String message) {
            super(message);
        }
    }

    private GitHubActionsBuild() {
    }

    /**
     * Builds {@code gradleDir} on GitHub Actions and writes the APK to {@code outputApk}.
     * Runs network calls: call from a background thread.
     */
    public static File build(Context context, String projectId, File gradleDir, File outputApk, Listener listener) throws Exception {
        return build(context, projectId, gradleDir, outputApk, listener, false);
    }

    /**
     * Builds {@code projectDir} on GitHub Actions: a Gradle project, or a Flutter project ({@code flutter}).
     */
    public static File build(Context context, String projectId, File projectDir, File outputApk, Listener listener,
                             boolean flutter) throws Exception {
        File gradleDir = projectDir;
        GitHubClient client = GitHubClient.get(context);
        if (!client.isSignedIn()) {
            throw new IOException("Sign in to GitHub first: open the drawer → GitHub, then build again.");
        }
        String scopes = null;
        try {
            scopes = client.fetchTokenScopes();
        } catch (IOException e) {
            Log.w(TAG, "Couldn't read the token scopes", e);
        }
        if (scopes != null && !scopes.isEmpty() && !hasScope(scopes, "workflow")) {
            throw new IOException("Your GitHub sign-in is missing the \"workflow\" permission that is needed to start"
                    + " GitHub Actions. Open the drawer → GitHub, sign out and sign in again, then build again.");
        }

        Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
        collectFiles(gradleDir, "", EXCLUDED, changes);
        if (flutter) {
            if (!changes.containsKey("pubspec.yaml")) {
                throw new IOException("No Flutter project in " + gradleDir.getAbsolutePath());
            }
        } else if (!changes.containsKey("settings.gradle") && !changes.containsKey("settings.gradle.kts")) {
            throw new IOException("No Gradle project in " + gradleDir.getAbsolutePath());
        }
        GitHubSigning signing = GitHubSigning.load(context, projectId);
        /* Target (long press on GitHub in the build sheet): Android, or iOS / Windows / Linux for Flutter */
        String target = flutter ? pro.sketchware.gradle.GradleBuildMode.getTarget(projectId,
                pro.sketchware.gradle.GradleBuildMode.BUILD_SYSTEM_GITHUB) : pro.sketchware.gradle.GradleBuildMode.TARGET_ANDROID;
        boolean android = pro.sketchware.gradle.GradleBuildMode.TARGET_ANDROID.equals(target);
        /* Build type (long press on GitHub in the build sheet): a signed build needs Release */
        boolean releaseType = pro.sketchware.gradle.GradleBuildMode.isRelease(projectId,
                pro.sketchware.gradle.GradleBuildMode.BUILD_SYSTEM_GITHUB);
        boolean release = android && signing.enabled && releaseType;
        JSONObject signingInputs = null;
        byte[] workflow = readAsset(context, !android ? String.format(Locale.ROOT, FLUTTER_TARGET_WORKFLOW_ASSET, target)
                : flutter ? FLUTTER_WORKFLOW_ASSET : WORKFLOW_ASSET);
        String workflowText = new String(workflow, StandardCharsets.UTF_8);
        if (!android) {
            listener.onProgress("GitHub Actions: Flutter " + target + " build");
        } else if (flutter && !releaseType) {
            // Debug: JIT build (supports hot reload); the code shrinking flags only apply to release builds
            workflowText = workflowText
                    .replace("flutter build apk -v --release $(cat sketchware/build_flags 2>/dev/null)", "flutter build apk -v --debug")
                    .replace("flutter-apk/app-release.apk", "flutter-apk/app-debug.apk");
        } else if (!flutter && releaseType && !release) {
            // Release without a keystore: assembleRelease, signed with the debug key so it installs
            changes.put(RELEASE_DEBUG_SIGNING_PATH, GitHubClient.Change.content(readAsset(context, RELEASE_DEBUG_SIGNING_ASSET)));
            workflowText = workflowText.replace("gradle ${SW_TASK:-assembleDebug}",
                    "gradle ${SW_TASK:-assembleRelease} -I " + RELEASE_DEBUG_SIGNING_PATH);
        }
        workflow = workflowText.getBytes(StandardCharsets.UTF_8);
        if (release) {
            String problem = signing.validate();
            if (problem != null) {
                throw new IOException("Release signing: " + problem + ". Long press Run → GitHub release signing.");
            }
            signingInputs = new JSONObject()
                    .put("keystore", signing.keystoreBase64())
                    .put("store_password", signing.storePassword)
                    .put("key_alias", signing.alias)
                    .put("key_password", signing.effectiveKeyPassword());
            /* Signed builds are started with workflow_dispatch (the signing data travels as inputs and is
             * never committed), so the commit itself must not start a second, unsigned build */
            String text = new String(workflow, StandardCharsets.UTF_8).replace("  push:\n", "");
            workflow = text.getBytes(StandardCharsets.UTF_8);
        }
        changes.put(WORKFLOW_PATH, GitHubClient.Change.content(workflow));

        String repoName = "sketchware-build-" + sanitizeName(projectId) + "-" + Long.toString(System.currentTimeMillis() / 1000L, 36);
        listener.onProgress("GitHub: creating the temporary repository " + repoName);
        JSONObject repo = client.createRepo(repoName, "Temporary Sketchware Arena build, deleted automatically", true, true);
        String fullName = repo.getString("full_name");
        String branch = repo.optString("default_branch", "main");
        try {
            /* auto_init creates the first commit asynchronously: wait for the branch so the build commit
             * lands on top of it (one push, one workflow run) */
            for (int i = 0; i < 20 && client.getBranchSha(fullName, branch) == null; i++) {
                checkCanceled(listener);
                Thread.sleep(1500);
            }
            checkCanceled(listener);
            String sha;
            try {
                sha = client.commit(fullName, branch, changes, "Sketchware Arena build", listener::onProgress);
            } catch (GitHubClient.ApiException e) {
                if (String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT).contains("workflow")) {
                    throw new IOException("GitHub refused the build workflow: your sign-in is missing the \"workflow\""
                            + " permission. Open the drawer → GitHub, sign out and sign in again.", e);
                }
                throw e;
            }
            if (sha == null) throw new IOException("GitHub didn't return the build commit");

            if (release) {
                listener.onProgress("GitHub Actions: starting the signed release build");
                String workflowFile = WORKFLOW_PATH.substring(WORKFLOW_PATH.lastIndexOf('/') + 1);
                for (int attempt = 0; ; attempt++) {
                    checkCanceled(listener);
                    try {
                        client.dispatchWorkflow(fullName, workflowFile, branch, signingInputs);
                        break;
                    } catch (GitHubClient.ApiException e) {
                        /* The workflow of a brand-new commit is registered with a small delay */
                        if (attempt >= 10 || (e.code != 404 && e.code != 422)) throw e;
                        Thread.sleep(3000);
                    }
                }
            }

            listener.onProgress("GitHub Actions: waiting for the build to start");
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
                    throw new IOException("GitHub Actions didn't start the build. Make sure Actions are enabled for your account.");
                }
                Thread.sleep(4000);
            }

            long buildStart = System.currentTimeMillis();
            JSONObject run;
            while (true) {
                checkCanceled(listener);
                run = client.getWorkflowRun(fullName, runId);
                String status = run.optString("status");
                if ("completed".equals(status)) break;
                long seconds = (System.currentTimeMillis() - buildStart) / 1000;
                listener.onProgress(String.format(Locale.US, "GitHub Actions: %s (%d:%02d)",
                        "queued".equals(status) || "waiting".equals(status) || "pending".equals(status) ? "queued" : currentStep(client, fullName, runId),
                        seconds / 60, seconds % 60));
                if (seconds > 70 * 60) throw new IOException("The GitHub Actions build took too long");
                Thread.sleep(8000);
            }
            String conclusion = run.optString("conclusion");
            if (!"success".equals(conclusion)) {
                throw new BuildFailedException("GitHub Actions build " + conclusion + "\n\n" + failureLog(client, fullName, runId));
            }

            String artifactName = android ? "apk" : target;
            listener.onProgress(android ? "GitHub Actions: downloading the APK" : "GitHub Actions: downloading the " + target + " build");
            String downloadUrl = null;
            for (int i = 0; i < 10 && downloadUrl == null; i++) {
                for (JSONObject artifact : client.listRunArtifacts(fullName, runId)) {
                    if (!artifact.optBoolean("expired")) {
                        downloadUrl = artifact.optString("archive_download_url", null);
                        if (artifactName.equals(artifact.optString("name"))) break;
                    }
                }
                if (downloadUrl == null) Thread.sleep(3000);
            }
            if (downloadUrl == null) throw new IOException("The build finished but no " + artifactName + " artifact was found");
            File zip = new File(context.getCacheDir(), "github-artifact.zip");
            client.downloadApiUrl(downloadUrl, zip);
            try {
                if (!android) {
                    extractTargetOutput(zip, outputApk, target);
                    return outputApk;
                }
                if (!extractApk(zip, outputApk)) throw new IOException("The downloaded artifact contains no APK");
            } finally {
                //noinspection ResultOfMethodCallIgnored
                zip.delete();
            }
            if (release) {
                try {
                    File copy = new File(GitHubClient.downloadsFolder(), sanitizeName(projectId) + "-release-signed.apk");
                    File parent = copy.getParentFile();
                    if (parent != null) parent.mkdirs();
                    try (InputStream in = new FileInputStream(outputApk); OutputStream out = new FileOutputStream(copy)) {
                        copy(in, out);
                    }
                    listener.onProgress("Signed release APK saved to " + copy.getAbsolutePath());
                } catch (IOException e) {
                    Log.w(TAG, "Couldn't copy the signed APK", e);
                }
            }
            return outputApk;
        } finally {
            listener.onProgress("GitHub: deleting the temporary repository");
            deleteRepoQuietly(client, fullName);
        }
    }

    private static void deleteRepoQuietly(GitHubClient client, String fullName) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                client.deleteRepo(fullName);
                return;
            } catch (GitHubClient.ApiException e) {
                if (e.code == 404) return;
                Log.w(TAG, "Couldn't delete " + fullName, e);
            } catch (Exception e) {
                Log.w(TAG, "Couldn't delete " + fullName, e);
            }
            try {
                Thread.sleep(2000);
            } catch (InterruptedException ignored) {
                return;
            }
        }
    }

    static String currentStep(GitHubClient client, String fullName, long runId) {
        try {
            for (JSONObject job : client.listRunJobs(fullName, runId)) {
                var steps = job.optJSONArray("steps");
                if (steps == null) continue;
                for (int i = 0; i < steps.length(); i++) {
                    JSONObject step = steps.getJSONObject(i);
                    if ("in_progress".equals(step.optString("status"))) return step.optString("name", "building");
                }
            }
        } catch (Exception ignored) {
        }
        return "building";
    }

    static String failureLog(GitHubClient client, String fullName, long runId) {
        StringBuilder sb = new StringBuilder();
        try {
            List<JSONObject> jobs = client.listRunJobs(fullName, runId);
            for (JSONObject job : jobs) {
                if ("success".equals(job.optString("conclusion"))) continue;
                String log = client.getJobLog(fullName, job.getLong("id"));
                String[] lines = log.split("\n");
                /* Keep the end of the log, without the timestamps */
                int from = Math.max(0, lines.length - 250);
                for (int i = from; i < lines.length; i++) {
                    String line = lines[i];
                    if (line.length() > 29 && line.charAt(4) == '-' && line.charAt(10) == 'T') {
                        int space = line.indexOf(' ');
                        if (space > 0 && space < 40) line = line.substring(space + 1);
                    }
                    sb.append(line).append('\n');
                }
            }
        } catch (Exception e) {
            sb.append("(couldn't download the build log: ").append(e.getMessage()).append(")");
        }
        return sb.toString();
    }

    /** File name ending of the build of a non-Android target: .ipa, Windows zip, Linux tar.gz. */
    public static String targetOutputSuffix(String target) {
        switch (target) {
            case pro.sketchware.gradle.GradleBuildMode.TARGET_IOS:
                return "-ios-unsigned.ipa";
            case pro.sketchware.gradle.GradleBuildMode.TARGET_MACOS:
                return "-macos.zip";
            case pro.sketchware.gradle.GradleBuildMode.TARGET_WINDOWS:
                return "-windows-x64.zip";
            case pro.sketchware.gradle.GradleBuildMode.TARGET_LINUX:
                return "-linux-x64.tar.gz";
            default:
                return "-" + target + ".zip";
        }
    }

    /**
     * Writes the build of a non-Android target to {@code output}: the .ipa / .tar.gz / macOS .zip in the artifact, or the
     * artifact zip itself (Windows: the Release folder).
     */
    private static void extractTargetOutput(File zip, File output, String target) throws IOException {
        File parent = output.getParentFile();
        if (parent != null) parent.mkdirs();
        String suffix = pro.sketchware.gradle.GradleBuildMode.TARGET_IOS.equals(target) ? ".ipa"
                : pro.sketchware.gradle.GradleBuildMode.TARGET_LINUX.equals(target) ? ".tar.gz"
                : pro.sketchware.gradle.GradleBuildMode.TARGET_MACOS.equals(target) ? ".zip" : null;
        if (suffix != null) {
            try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
                ZipEntry entry;
                while ((entry = in.getNextEntry()) != null) {
                    if (entry.isDirectory() || !entry.getName().toLowerCase(Locale.ROOT).endsWith(suffix)) continue;
                    try (OutputStream out = new FileOutputStream(output)) {
                        copy(in, out);
                    }
                    return;
                }
            }
            throw new IOException("The downloaded artifact contains no " + suffix + " file");
        }
        try (InputStream in = new FileInputStream(zip); OutputStream out = new FileOutputStream(output)) {
            copy(in, out);
        }
    }

    private static boolean extractApk(File zip, File outputApk) throws IOException {
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            while ((entry = in.getNextEntry()) != null) {
                if (entry.isDirectory() || !entry.getName().toLowerCase(Locale.ROOT).endsWith(".apk")) continue;
                File parent = outputApk.getParentFile();
                if (parent != null) parent.mkdirs();
                try (OutputStream out = new FileOutputStream(outputApk)) {
                    copy(in, out);
                }
                return true;
            }
        }
        return false;
    }

    private static void checkCanceled(Listener listener) {
        if (listener.isCanceled()) throw new CancellationException("Canceled");
    }

    static boolean hasScope(String scopes, String scope) {
        for (String s : scopes.split(",")) {
            if (s.trim().equals(scope)) return true;
        }
        return false;
    }

    /** GitHub repository names: letters, digits, '.', '-' and '_'. */
    public static String sanitizeName(String name) {
        String sanitized = name.trim().replaceAll("[^A-Za-z0-9._-]+", "-").replaceAll("-{2,}", "-");
        sanitized = sanitized.replaceAll("^[-.]+", "").replaceAll("[-.]+$", "");
        return sanitized.isEmpty() ? "project" : sanitized;
    }

    /**
     * Adds every file below {@code dir} to {@code changes}, with paths relative to {@code dir} prefixed by {@code prefix}.
     * {@code excluded} are relative paths (files or folders) that are skipped.
     */
    public static void collectFiles(File dir, String prefix, @Nullable Set<String> excluded, Map<String, GitHubClient.Change> changes) throws IOException {
        File[] children = dir.listFiles();
        if (children == null) return;
        Arrays.sort(children);
        for (File child : children) {
            String relative = prefix.isEmpty() ? child.getName() : prefix + "/" + child.getName();
            if (excluded != null && excluded.contains(relative)) continue;
            if (child.isDirectory()) {
                collectFiles(child, relative, excluded, changes);
            } else if (child.isFile()) {
                changes.put(relative, GitHubClient.Change.content(readFile(child)));
            }
        }
    }

    public static byte[] readFile(File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) Math.max(32, file.length()));
            copy(in, out);
            return out.toByteArray();
        }
    }

    private static byte[] readAsset(Context context, String path) throws IOException {
        try (InputStream in = context.getAssets().open(path)) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(in, out);
            return out.toByteArray();
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
    }
}
