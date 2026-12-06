package pro.sketchware.activities.github;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.databinding.DialogGithubNewRepoBinding;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;

/** All repositories of the signed-in user, with a search field and a FAB to create a repository. */
public class GitHubReposActivity extends GitHubBaseActivity {

    private final List<JSONObject> repos = new ArrayList<>();

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding.toolbar.setTitle(R.string.github_my_repos);
        binding.header.setVisibility(View.VISIBLE);
        binding.searchLayout.setVisibility(View.VISIBLE);
        binding.searchLayout.setHint(R.string.github_search_my_repos);
        binding.searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                applyFilter();
            }
        });
        binding.fab.setVisibility(View.VISIBLE);
        binding.fab.setText(R.string.github_new_repo);
        binding.fab.setOnClickListener(v -> new OptionsBottomSheet(this)
                .setTitle(getString(R.string.github_my_repos))
                .addOption(R.drawable.ic_mtrl_add, getString(R.string.github_new_repo), getString(R.string.github_new_repo_desc),
                        this::showCreateRepoDialog)
                .addOption(R.drawable.ic_mtrl_refresh, getString(R.string.github_refresh), null, this::load)
                .show());
        load();
    }

    private void load() {
        runAsync(client::listMyRepos, list -> {
            repos.clear();
            repos.addAll(list);
            binding.toolbar.setSubtitle(getString(R.string.github_repo_count, repos.size()));
            applyFilter();
        });
    }

    private void applyFilter() {
        String query = binding.searchInput.getText() == null ? "" : binding.searchInput.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<GitHubEntryAdapter.Entry> entries = new ArrayList<>();
        for (JSONObject repo : repos) {
            if (!query.isEmpty() && !repo.optString("full_name").toLowerCase(Locale.ROOT).contains(query)
                    && !text(repo, "description").toLowerCase(Locale.ROOT).contains(query)) continue;
            entries.add(repoEntry(repo, false));
        }
        adapter.submit(entries);
        showEmpty(entries.isEmpty(), query.isEmpty() ? R.string.github_no_repos : R.string.github_no_results);
    }

    @Override
    public void onClick(GitHubEntryAdapter.Entry entry) {
        openBrowser((JSONObject) entry.data, false);
    }

    @Override
    public void onLongClick(GitHubEntryAdapter.Entry entry) {
        JSONObject repo = (JSONObject) entry.data;
        JSONObject permissions = repo.optJSONObject("permissions");
        boolean admin = permissions != null && permissions.optBoolean("admin", false);
        OptionsBottomSheet sheet = new OptionsBottomSheet(this)
                .setTitle(repo.optString("full_name"))
                .setSubtitle(text(repo, "description").isEmpty() ? null : text(repo, "description"))
                .addOption(R.drawable.ic_mtrl_folder, getString(R.string.github_browse), null, () -> openBrowser(repo, false))
                .addOption(R.drawable.ic_mtrl_download, getString(R.string.github_download_zip), null, () -> downloadRepoZip(repo))
                .addOption(R.drawable.ic_sketchware_24, getString(R.string.github_import_project), getString(R.string.github_import_project_desc), () -> importAsProject(repo));
        if (admin) {
            sheet.addOption(R.drawable.ic_mtrl_edit, getString(R.string.github_rename), null, () -> renameRepo(repo));
            sheet.addOption(R.drawable.ic_mtrl_delete, getString(R.string.github_delete), null, () -> deleteRepo(repo));
        }
        sheet.addOption(R.drawable.ic_mtrl_web, getString(R.string.github_open_on_github), null, () -> openUrl(repo.optString("html_url")));
        sheet.show();
    }

    private void showCreateRepoDialog() {
        DialogGithubNewRepoBinding dialogBinding = DialogGithubNewRepoBinding.inflate(getLayoutInflater());
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.github_new_repo)
                .setView(dialogBinding.getRoot())
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_create, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = dialogBinding.name.getText() == null ? "" : dialogBinding.name.getText().toString().trim();
            if (!name.matches("[A-Za-z0-9._-]+")) {
                dialogBinding.nameLayout.setError(getString(R.string.github_repo_name_invalid));
                return;
            }
            String description = dialogBinding.description.getText() == null ? "" : dialogBinding.description.getText().toString().trim();
            boolean isPrivate = dialogBinding.privateSwitch.isChecked();
            boolean readme = dialogBinding.readmeSwitch.isChecked();
            dialog.dismiss();
            runAsync(() -> client.createRepo(name, description, isPrivate, readme), repo -> {
                SketchwareUtil.toast(getString(R.string.github_repo_created, repo.optString("full_name")));
                repos.add(0, repo);
                applyFilter();
                openBrowser(repo, false);
            });
        }));
        dialog.show();
    }

    private void renameRepo(JSONObject repo) {
        OptionsBottomSheet.showTextInputDialog(this, getString(R.string.github_rename), getString(R.string.github_repo_name),
                repo.optString("name"), false, text -> {
                    String name = text.trim();
                    if (!name.matches("[A-Za-z0-9._-]+")) return getString(R.string.github_repo_name_invalid);
                    runAsync(() -> client.renameRepo(repo.optString("full_name"), name), updated -> {
                        int index = repos.indexOf(repo);
                        if (index >= 0) repos.set(index, updated);
                        applyFilter();
                    });
                    return null;
                });
    }

    private void deleteRepo(JSONObject repo) {
        String fullName = repo.optString("full_name");
        OptionsBottomSheet.showTextInputDialog(this, getString(R.string.github_delete_repo_title, fullName),
                getString(R.string.github_delete_repo_confirm, repo.optString("name")), null, false, text -> {
                    if (!text.trim().equals(repo.optString("name"))) {
                        return getString(R.string.github_delete_repo_confirm, repo.optString("name"));
                    }
                    runAsync(() -> {
                        client.deleteRepo(fullName);
                        return true;
                    }, ok -> {
                        repos.remove(repo);
                        applyFilter();
                        SketchwareUtil.toast(getString(R.string.common_word_deleted_successfully));
                    });
                    return null;
                });
    }
}
