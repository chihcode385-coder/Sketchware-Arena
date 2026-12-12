package pro.sketchware.activities.github;

import android.content.Context;
import android.util.Log;

import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Runs the UI tests recorded on the cloud emulator in GitHub Actions: the same private repository and
 * workflow as "Run on Cloud Emulator" with {@code tests=yes}. The workflow replays every test with
 * adb (replay.py) on a fresh emulator and uploads screenshots, videos and results.json as the
 * artifact {@code test-report}, which is downloaded here.
 */
public final class CloudTests {

    private static final String TAG = "CloudTests";
    private static final String STATUS_CONTEXT = "cloud-emulator";
    private static final long MAX_ENTRY = 25L * 1024 * 1024;

    public static final class Result {
        public boolean passed;
        public int passedCount;
        public int total;
        /** One line: "All 3 recorded tests passed" or "1 of 3 tests failed. Login: …" */
        public String summary = "";
        public String runUrl = "";
        /** results.json of replay.py (null when the run failed before the tests) */
        @Nullable
        public JSONObject results;
        /** The downloaded report (screenshots, results.json), or null */
        @Nullable
        public File reportDir;
    }

    private CloudTests() {
    }

    /**
     * Uploads the app and the tests, runs them and waits for the result. {@code reportDir} receives the
     * report (its old content is deleted). Network calls: run on a background thread.
     */
    public static Result run(Context context, String projectId, @Nullable File apk, @Nullable File gradleDir, String packageName,
                             int api, List<File> tests, File reportDir, CloudEmulator.Listener listener) throws Exception {
        if (tests.isEmpty()) throw new IllegalArgumentException("No tests");
        GitHubClient client = GitHubClient.get(context);
        String[] prepared = CloudEmulator.prepare(context, client, listener);
        String repo = prepared[0];
        // the API level keeps branches of parallel runs (several API levels at once) apart
        String branch = "test-" + GitHubActionsBuild.sanitizeName(projectId) + "-a" + api + "-" + Long.toString(System.currentTimeMillis() / 1000L, 36);
        client.createBranch(repo, branch, prepared[1]);
        long runId = -1;
        boolean finished = false;
        try {
            Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
            String mode = CloudEmulator.addApp(changes, apk, gradleDir, listener);
            for (File test : tests) {
                changes.put("run/tests/" + test.getName(), GitHubClient.Change.content(Files.readAllBytes(test.toPath())));
            }
            CloudEmulator.checkCanceled(listener);
            String sha = client.commit(repo, branch, changes, "Run " + tests.size() + " recorded test(s) of " + projectId, listener::onProgress);
            if (sha == null) throw new IOException("GitHub didn't return the commit");

            listener.onProgress("GitHub Actions: starting the test run");
            JSONObject inputs = new JSONObject()
                    .put("password", CloudEmulator.randomPassword())
                    .put("minutes", "5")
                    .put("mode", mode)
                    .put("package", packageName == null ? "" : packageName)
                    .put("api", String.valueOf(api))
                    .put("tests", "yes");
            CloudEmulator.dispatch(client, repo, branch, inputs, listener);

            /* Wait for the run, showing the workflow's progress */
            long start = System.currentTimeMillis();
            JSONObject run = null;
            while (true) {
                CloudEmulator.checkCanceled(listener);
                long seconds = (System.currentTimeMillis() - start) / 1000;
                if (runId <= 0) {
                    for (JSONObject r : client.listWorkflowFileRuns(repo, CloudEmulator.WORKFLOW_FILE, branch, 5)) {
                        runId = r.getLong("id");
                        break;
                    }
                    if (runId <= 0 && seconds > 180) {
                        throw new IOException("GitHub Actions didn't start the test run. Make sure Actions are enabled for your account.");
                    }
                }
                String description = null;
                if (runId > 0) {
                    run = client.getWorkflowRun(repo, runId);
                    if ("completed".equals(run.optString("status"))) break;
                    String status = run.optString("status");
                    if ("queued".equals(status) || "waiting".equals(status) || "pending".equals(status)) {
                        description = "Waiting for a GitHub runner";
                    }
                }
                if (description == null) description = latestDescription(client, repo, sha);
                if (description == null && runId > 0) description = GitHubActionsBuild.currentStep(client, repo, runId);
                if (description == null) description = "Waiting for GitHub Actions";
                listener.onProgress(String.format(Locale.US, "%s (%d:%02d)", description, seconds / 60, seconds % 60));
                if (seconds > 100 * 60) throw new IOException("The test run took too long");
                Thread.sleep(6000);
            }
            finished = true;

            Result result = new Result();
            result.runUrl = "https://github.com/" + repo + "/actions/runs/" + runId;
            String summary = latestDescription(client, repo, sha);
            result.summary = summary == null ? "" : summary;

            listener.onProgress("GitHub: downloading the test report");
            String url = null;
            for (int i = 0; i < 5 && url == null; i++) {
                for (JSONObject artifact : client.listRunArtifacts(repo, runId)) {
                    if ("test-report".equals(artifact.optString("name")) && !artifact.optBoolean("expired")) {
                        url = artifact.optString("archive_download_url", null);
                    }
                }
                if (url == null) Thread.sleep(2000);
            }
            if (url != null) {
                File zip = new File(context.getCacheDir(), "cloud-test-report-" + api + "-" + System.nanoTime() + ".zip");
                try {
                    client.downloadApiUrl(url, zip);
                    deleteRecursive(reportDir);
                    extract(zip, reportDir);
                } finally {
                    //noinspection ResultOfMethodCallIgnored
                    zip.delete();
                }
                File json = new File(reportDir, "results.json");
                if (json.isFile()) {
                    result.results = new JSONObject(new String(Files.readAllBytes(json.toPath()), StandardCharsets.UTF_8));
                    result.passedCount = result.results.optInt("passed");
                    result.total = result.results.optInt("total");
                    result.passed = result.total > 0 && result.passedCount == result.total;
                    File line = new File(reportDir, "summary.txt");
                    if (line.isFile()) result.summary = new String(Files.readAllBytes(line.toPath()), StandardCharsets.UTF_8).trim();
                    result.reportDir = reportDir;
                }
                writeText(new File(reportDir, "run.txt"), result.runUrl);
            }
            if (result.results == null) {
                /* The run failed before the tests (emulator, install, Gradle build…) */
                String log = GitHubActionsBuild.failureLog(client, repo, runId);
                String conclusion = run == null ? "" : run.optString("conclusion");
                throw new GitHubActionsBuild.BuildFailedException((result.summary.isEmpty() ? "The test run " + conclusion : result.summary)
                        + (log.isEmpty() ? "" : "\n\n" + log));
            }
            return result;
        } finally {
            if (!finished && runId > 0) {
                try {
                    client.cancelWorkflowRun(repo, runId);
                } catch (Exception ignored) {
                }
            }
            try {
                client.deleteBranch(repo, branch);
            } catch (Exception e) {
                Log.w(TAG, "Couldn't delete " + branch, e);
            }
        }
    }

    @Nullable
    private static String latestDescription(GitHubClient client, String repo, String sha) {
        try {
            for (JSONObject status : client.listCommitStatuses(repo, sha)) {
                if (STATUS_CONTEXT.equals(status.optString("context"))) return status.optString("description");
            }
        } catch (IOException | JSONException e) {
            Log.w(TAG, "status", e);
        }
        return null;
    }

    /** Extracts the report; videos are skipped (they stay on GitHub). */
    static void extract(File zip, File target) throws IOException {
        String root = target.getCanonicalPath() + File.separator;
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(zip))) {
            ZipEntry entry;
            byte[] buffer = new byte[16384];
            while ((entry = in.getNextEntry()) != null) {
                if (entry.isDirectory() || entry.getName().endsWith(".mp4")) continue;
                File out = new File(target, entry.getName());
                if (!out.getCanonicalPath().startsWith(root)) continue;
                File parent = out.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
                long written = 0;
                try (OutputStream os = new FileOutputStream(out)) {
                    int n;
                    while ((n = in.read(buffer)) != -1) {
                        written += n;
                        if (written > MAX_ENTRY) break;
                        os.write(buffer, 0, n);
                    }
                }
            }
        }
    }

    static void deleteRecursive(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursive(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }

    private static void writeText(File file, String text) {
        try {
            File parent = file.getParentFile();
            if (parent != null) parent.mkdirs();
            Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            Log.w(TAG, "write", e);
        }
    }
}
