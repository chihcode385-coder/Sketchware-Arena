package pro.sketchware.activities.github;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.besome.sketch.lib.base.BaseAppCompatActivity;

import org.json.JSONObject;

import java.io.File;
import java.util.function.Consumer;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivityGithubListBinding;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;

/** Shared layout and helpers of the GitHub pages. */
public abstract class GitHubBaseActivity extends BaseAppCompatActivity implements GitHubEntryAdapter.Listener {

    protected ActivityGithubListBinding binding;
    protected GitHubEntryAdapter adapter;
    protected GitHubClient client;
    private int running;

    public interface Task<T> {
        T run() throws Exception;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        client = GitHubClient.get(this);
        binding = ActivityGithubListBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        adapter = new GitHubEntryAdapter(this);
        binding.list.setLayoutManager(new LinearLayoutManager(this));
        binding.list.setAdapter(adapter);
    }

    /** Runs {@code task} in the background with the progress bar, then {@code done} on the main thread. */
    protected <T> void runAsync(Task<T> task, @Nullable Consumer<T> done) {
        running++;
        binding.progress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            T result = null;
            Exception error = null;
            try {
                result = task.run();
            } catch (Exception e) {
                error = e;
            }
            T finalResult = result;
            Exception finalError = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (--running <= 0) {
                    running = 0;
                    binding.progress.setVisibility(View.GONE);
                }
                if (finalError != null) {
                    showError(finalError);
                } else if (done != null) {
                    done.accept(finalResult);
                }
            });
        }, "GitHub").start();
    }

    protected void showError(Exception e) {
        String message = e.getMessage() != null ? e.getMessage() : e.toString();
        if (e instanceof GitHubClient.ApiException api && api.code == 401) {
            message = getString(R.string.github_error_unauthorized);
        }
        SketchwareUtil.toastError(message);
    }

    protected void setStatus(String status) {
        runOnUiThread(() -> binding.toolbar.setSubtitle(status));
    }

    protected void showEmpty(boolean empty, int message) {
        binding.empty.setText(message);
        binding.empty.setVisibility(empty ? View.VISIBLE : View.GONE);
    }

    protected void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            SketchwareUtil.toastError(e.toString());
        }
    }

    protected void openBrowser(JSONObject repo, boolean forceReadOnly) {
        JSONObject permissions = repo.optJSONObject("permissions");
        boolean canWrite = !forceReadOnly && permissions != null && permissions.optBoolean("push", false);
        Intent intent = new Intent(this, GitHubBrowserActivity.class)
                .putExtra(GitHubBrowserActivity.EXTRA_REPO, repo.optString("full_name"))
                .putExtra(GitHubBrowserActivity.EXTRA_BRANCH, repo.optString("default_branch", "main"))
                .putExtra(GitHubBrowserActivity.EXTRA_READ_ONLY, !canWrite);
        startActivity(intent);
    }

    protected void downloadRepoZip(JSONObject repo) {
        String fullName = repo.optString("full_name");
        File target = new File(GitHubClient.downloadsFolder(), fullName.replace('/', '_') + ".zip");
        SketchwareUtil.toast(getString(R.string.github_downloading, fullName));
        runAsync(() -> {
            client.downloadRepoZip(fullName, repo.optString("default_branch", null), target);
            return target;
        }, file -> SketchwareUtil.toast(getString(R.string.github_downloaded_to, file.getAbsolutePath())));
    }

    /** Downloads the repository and imports it as a Sketchware project (.swb backup or Android project). */
    protected void importAsProject(JSONObject repo) {
        GitHubProjectImport.start(this, client, repo.optString("full_name"), repo.optString("default_branch", null));
    }

    /** Sheet of a repository found in the search (read only). */
    protected void showReadOnlyRepoSheet(JSONObject repo) {
        new OptionsBottomSheet(this)
                .setTitle(repo.optString("full_name"))
                .setSubtitle(text(repo, "description").isEmpty() ? null : text(repo, "description"))
                .addOption(R.drawable.ic_mtrl_download, getString(R.string.github_download_zip), null, () -> downloadRepoZip(repo))
                .addOption(R.drawable.ic_sketchware_24, getString(R.string.github_import_project), getString(R.string.github_import_project_desc), () -> importAsProject(repo))
                .addOption(R.drawable.ic_mtrl_folder, getString(R.string.github_browse), null, () -> openBrowser(repo, true))
                .addOption(R.drawable.ic_mtrl_web, getString(R.string.github_open_on_github), null, () -> openUrl(repo.optString("html_url")))
                .show();
    }

    protected static String text(JSONObject json, String key) {
        if (json == null || json.isNull(key)) return "";
        return json.optString(key, "");
    }

    protected GitHubEntryAdapter.Entry repoEntry(JSONObject repo, boolean showOwnerAvatar) {
        String meta = "★ " + repo.optInt("stargazers_count");
        String language = text(repo, "language");
        String subtitle = text(repo, "description");
        if (!language.isEmpty()) subtitle = subtitle.isEmpty() ? language : language + " · " + subtitle;
        int icon = repo.optBoolean("private") ? R.drawable.ic_mtrl_shield_lock : R.drawable.ic_mtrl_folder_code;
        JSONObject owner = repo.optJSONObject("owner");
        String avatar = showOwnerAvatar && owner != null ? owner.optString("avatar_url", null) : null;
        return new GitHubEntryAdapter.Entry(showOwnerAvatar ? repo.optString("full_name") : repo.optString("name"),
                subtitle, meta, icon, avatar, repo);
    }
}
