package pro.sketchware.activities.github;

import android.app.Activity;
import android.content.Intent;
import android.text.TextUtils;
import android.util.Log;
import android.view.View;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import mod.hey.studios.project.backup.BackupFactory;
import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetGithubUploadBinding;
import pro.sketchware.gradle.AndroidProjectExporter;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Project list → long press → "Upload project to GitHub": creates (or updates) a repository with the project,
 * either as a Sketchware project (project files + .swb backup) or as an Android Studio project.
 */
public final class GitHubProjectUploader {

    private static final String TAG = "GitHubProjectUploader";
    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    /** Generated / temporary files that are never uploaded with the Android project. */
    private static final Set<String> ANDROID_EXCLUDED = new HashSet<>(Arrays.asList(
            "bin", "gen", "build", "app/build", ".gradle", ".sketchware", "local.properties", ".idea"));

    private GitHubProjectUploader() {
    }

    public static void show(Activity activity, String scId, String projectName, String packageName) {
        GitHubClient client = GitHubClient.get(activity);
        if (!client.isSignedIn()) {
            SketchwareUtil.toast(activity.getString(R.string.build_system_github_sign_in));
            activity.startActivity(new Intent(activity, GitHubActivity.class));
            return;
        }
        BottomSheetDialog dialog = new BottomSheetDialog(activity);
        BottomSheetGithubUploadBinding binding = BottomSheetGithubUploadBinding.inflate(activity.getLayoutInflater());
        dialog.setContentView(binding.getRoot());

        JSONObject user = client.getCachedUser();
        String login = user == null ? null : user.optString("login", null);
        binding.account.setText(login == null ? "" : "@" + login);
        binding.account.setVisibility(login == null ? View.GONE : View.VISIBLE);
        binding.name.setText(GitHubActionsBuild.sanitizeName(projectName));

        binding.upload.setOnClickListener(v -> {
            String name = binding.name.getText() == null ? "" : binding.name.getText().toString().trim();
            if (TextUtils.isEmpty(name)) {
                binding.nameLayout.setError(activity.getString(R.string.project_upload_github_repo));
                return;
            }
            String repoName = GitHubActionsBuild.sanitizeName(name);
            binding.nameLayout.setError(null);
            boolean asAndroid = binding.typeAndroid.isChecked();
            boolean isPrivate = binding.privateSwitch.isChecked();

            dialog.setCancelable(false);
            binding.upload.setEnabled(false);
            binding.name.setEnabled(false);
            binding.privateSwitch.setEnabled(false);
            binding.typeSketchware.setEnabled(false);
            binding.typeAndroid.setEnabled(false);
            binding.progressLayout.setVisibility(View.VISIBLE);
            binding.status.setText(R.string.project_upload_github_uploading);

            GitHubClient.Progress progress = message -> activity.runOnUiThread(() -> binding.status.setText(message));
            EXECUTOR.execute(() -> {
                try {
                    JSONObject repo = upload(activity, client, scId, projectName, packageName, repoName, isPrivate, asAndroid, progress);
                    activity.runOnUiThread(() -> {
                        dialog.dismiss();
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        String fullName = repo.optString("full_name");
                        new MaterialAlertDialogBuilder(activity)
                                .setTitle(R.string.github_title)
                                .setMessage(activity.getString(R.string.project_upload_github_done, fullName))
                                .setNegativeButton(R.string.common_word_dismiss, null)
                                .setPositiveButton(R.string.project_upload_github_open, (d, w) ->
                                        activity.startActivity(new Intent(activity, GitHubBrowserActivity.class)
                                                .putExtra(GitHubBrowserActivity.EXTRA_REPO, fullName)
                                                .putExtra(GitHubBrowserActivity.EXTRA_BRANCH, repo.optString("default_branch", "main"))
                                                .putExtra(GitHubBrowserActivity.EXTRA_READ_ONLY, false)))
                                .show();
                    });
                } catch (Throwable e) {
                    Log.e(TAG, "Upload failed", e);
                    activity.runOnUiThread(() -> {
                        dialog.dismiss();
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        new MaterialAlertDialogBuilder(activity)
                                .setTitle(R.string.project_upload_github_failed)
                                .setMessage(String.valueOf(e.getMessage()))
                                .setPositiveButton(R.string.common_word_dismiss, null)
                                .show();
                    });
                }
            });
        });
        dialog.show();
    }

    private static JSONObject upload(Activity activity, GitHubClient client, String scId, String projectName, String packageName,
                                     String repoName, boolean isPrivate, boolean asAndroid,
                                     GitHubClient.Progress progress) throws Exception {
        Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
        File temp = null;
        File swb = null;
        try {
            if (asAndroid) {
                progress.onProgress("Generating the Android Studio project…");
                File dir = AndroidProjectExporter.export(activity, scId);
                GitHubActionsBuild.collectFiles(dir, "", ANDROID_EXCLUDED, changes);
                if (!changes.containsKey(".gitignore")) {
                    changes.put(".gitignore", GitHubClient.Change.content(
                            "/build\n/app/build\n/.gradle\n/local.properties\n/.idea\n*.iml\n".getBytes(StandardCharsets.UTF_8)));
                }
                changes.put("README.md", GitHubClient.Change.content(("# " + projectName + "\n\n"
                        + "Android Studio project exported from Sketchware Arena.\n\n"
                        + "Package: `" + packageName + "`\n\n"
                        + "Build: `gradle assembleDebug`\n").getBytes(StandardCharsets.UTF_8)));
            } else {
                progress.onProgress("Collecting the Sketchware project files…");
                BackupFactory backup = new BackupFactory(scId);
                backup.setBackupLocalLibs(true);
                backup.setBackupCustomBlocks(true);
                backup.backup(activity, projectName);
                swb = backup.getOutFile();
                if (swb == null || !swb.isFile()) {
                    throw new Exception("Couldn't collect the project files: " + backup.getError());
                }
                temp = new File(activity.getCacheDir(), "github-upload-" + scId);
                FileUtil.deleteFile(temp.getAbsolutePath());
                if (!BackupFactory.unzip(swb, temp)) throw new Exception("Couldn't read the project backup");
                GitHubActionsBuild.collectFiles(temp, "", null, changes);
                String swbName = GitHubActionsBuild.sanitizeName(projectName) + "." + BackupFactory.EXTENSION;
                changes.put(swbName, GitHubClient.Change.content(GitHubActionsBuild.readFile(swb)));
                changes.put("README.md", GitHubClient.Change.content(("# " + projectName + "\n\n"
                        + "Sketchware project uploaded from Sketchware Arena.\n\n"
                        + "Package: `" + packageName + "`\n\n"
                        + "To open it in Sketchware: download **" + swbName + "**, then in Sketchware's project list"
                        + " use Restore backup (.swb).\n\n"
                        + "The other folders (`data`, `resources`, `project`, …) are the same files as in the backup.\n")
                        .getBytes(StandardCharsets.UTF_8)));
            }
            if (changes.isEmpty()) throw new Exception("The project has no files");

            progress.onProgress("Creating the repository " + repoName + "…");
            JSONObject repo;
            try {
                repo = client.createRepo(repoName, projectName + " (Sketchware Arena)", isPrivate, true);
            } catch (GitHubClient.ApiException e) {
                if (e.code != 422) throw e;
                /* The repository already exists on the account: update it */
                JSONObject user = client.getCachedUser();
                if (user == null) user = client.fetchUser();
                repo = client.getRepo(user.getString("login") + "/" + repoName);
                progress.onProgress("The repository exists, updating it…");
            }
            String fullName = repo.getString("full_name");
            String branch = repo.optString("default_branch", "main");
            for (int i = 0; i < 20 && client.getBranchSha(fullName, branch) == null; i++) {
                Thread.sleep(1500);
            }
            client.commit(fullName, branch, changes,
                    (asAndroid ? "Android project" : "Sketchware project") + " uploaded from Sketchware Arena", progress);
            return repo;
        } finally {
            if (temp != null) FileUtil.deleteFile(temp.getAbsolutePath());
            if (swb != null) {
                //noinspection ResultOfMethodCallIgnored
                swb.delete();
            }
        }
    }
}
