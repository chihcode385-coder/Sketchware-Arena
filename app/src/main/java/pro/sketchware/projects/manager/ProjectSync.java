package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader;
import pro.sketchware.R;
import pro.sketchware.activities.github.GitHubActivity;
import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.activities.github.GitHubProjectUploader;
import pro.sketchware.activities.main.fragments.projects.ImportAndroidProjectSheet;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.activities.main.fragments.projects.ProjectsFragment;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sync between devices through GitHub: download a project from a repository, and push / pull a project linked to
 * a repository (the repository holds the .swb and its files, like "Upload to GitHub").
 */
public final class ProjectSync {

    private ProjectSync() {
    }

    static boolean ensureSignedIn(Activity activity) {
        if (GitHubClient.get(activity).isSignedIn()) return true;
        SketchwareUtil.toast(activity.getString(R.string.build_system_github_sign_in));
        activity.startActivity(new Intent(activity, GitHubActivity.class));
        return false;
    }

    /** The .swb files at the root of a repository: name → sha. */
    static List<JSONObject> swbFiles(GitHubClient client, String fullName, String branch) throws Exception {
        List<JSONObject> list = new ArrayList<>();
        for (JSONObject entry : client.listContents(fullName, "", branch)) {
            if ("file".equals(entry.optString("type")) && entry.optString("name").toLowerCase().endsWith(".swb")) list.add(entry);
        }
        return list;
    }

    // ------------------------------------------------------------------ download a project

    public static void downloadFromGitHub(@NonNull ProjectsFragment fragment) {
        Activity activity = fragment.requireActivity();
        if (!ensureSignedIn(activity)) return;
        GitHubClient client = GitHubClient.get(activity);
        PmUi.background(activity, activity.getString(R.string.pm_sync_loading_repos), client::listMyRepos, repos -> {
            List<String> names = new ArrayList<>();
            names.add(activity.getString(R.string.pm_sync_other_repo));
            for (JSONObject r : repos) names.add(r.optString("full_name") + (r.optBoolean("private") ? " 🔒" : ""));
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pm_sync_download_title)
                    .setIcon(R.drawable.ic_github)
                    .setItems(names.toArray(new String[0]), (d, which) -> {
                        if (which == 0) {
                            askRepo(activity, repo -> downloadRepo(fragment, repo, null));
                        } else {
                            JSONObject r = repos.get(which - 1);
                            downloadRepo(fragment, r.optString("full_name"), r.optString("default_branch", "main"));
                        }
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
    }

    interface RepoCallback {
        void onRepo(String fullName);
    }

    private static void askRepo(Activity activity, RepoCallback callback) {
        LinearLayout box = PmUi.vertical(activity, 24);
        TextInputLayout input = PmUi.input(activity, activity.getString(R.string.pm_sync_repo_hint), null, false);
        box.addView(input);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_sync_other_repo)
                .setView(box)
                .setPositiveButton(R.string.common_word_ok, (d, w) -> {
                    String v = PmUi.value(input).replaceFirst("^https?://github\\.com/", "").replaceAll("\\.git$", "").replaceAll("/+$", "");
                    String[] parts = v.split("/");
                    if (parts.length >= 2) callback.onRepo(parts[0] + "/" + parts[1]);
                    else SketchwareUtil.toastError(activity.getString(R.string.pm_sync_repo_invalid));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void downloadRepo(ProjectsFragment fragment, String fullName, @Nullable String branchOrNull) {
        Activity activity = fragment.requireActivity();
        GitHubClient client = GitHubClient.get(activity);
        PmUi.background(activity, activity.getString(R.string.pm_sync_reading_repo, fullName), () -> {
            String branch = branchOrNull != null ? branchOrNull : client.getRepo(fullName).optString("default_branch", "main");
            return new Object[]{branch, swbFiles(client, fullName, branch)};
        }, r -> {
            String branch = (String) r[0];
            @SuppressWarnings("unchecked") List<JSONObject> swbs = (List<JSONObject>) r[1];
            if (swbs.isEmpty()) {
                // not a Sketchware project: maybe an Android Studio / Flutter project
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(fullName)
                        .setMessage(R.string.pm_sync_no_swb)
                        .setPositiveButton(R.string.pm_sync_import_android, (d, w) -> PmUi.background(activity,
                                activity.getString(R.string.pm_import_downloading), () -> {
                                    File zip = new File(ProjectShare.shareDir(), fullName.replace('/', '-') + ".zip");
                                    client.downloadRepoZip(fullName, branch, zip);
                                    return zip;
                                }, zip -> new ImportAndroidProjectSheet(fragment, fragment.getCurrentFolderId(),
                                        fragment.getString(R.string.project_folders_location, ""), scId -> {
                                    if (fragment.isAdded()) fragment.refreshProjectsList();
                                }).showWithSource(zip)))
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show();
                return;
            }
            if (swbs.size() == 1) {
                restoreFromRepo(fragment, fullName, swbs.get(0));
                return;
            }
            String[] names = new String[swbs.size()];
            for (int i = 0; i < names.length; i++) names[i] = swbs.get(i).optString("name");
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(fullName)
                    .setItems(names, (d, which) -> restoreFromRepo(fragment, fullName, swbs.get(which)))
                    .show();
        });
    }

    private static void restoreFromRepo(ProjectsFragment fragment, String fullName, JSONObject swbEntry) {
        Activity activity = fragment.requireActivity();
        GitHubClient client = GitHubClient.get(activity);
        String folder = fragment.getCurrentFolderId();
        PmUi.background(activity, activity.getString(R.string.pm_sync_downloading, swbEntry.optString("name")), () -> {
            File swb = new File(ProjectShare.shareDir(), "sync-" + System.currentTimeMillis() + ".swb");
            try {
                client.downloadBlob(fullName, swbEntry.getString("sha"), swb);
                String scId = a.a.a.lC.b();
                String error = ProjectFiles.restoreSwb(swb, scId);
                if (error != null) throw new Exception(error);
                try {
                    ProjectLibraryDownloader.downloadMissing(scId, message -> {
                    });
                } catch (Throwable ignored) {
                }
                if (!ProjectFoldersManager.isRoot(folder)) ProjectFoldersManager.getInstance().setProjectFolder(scId, folder);
                ProjectMeta.setGithubRepo(scId, fullName);
                ProjectMeta.setLong(scId, "lastPull", System.currentTimeMillis());
                return scId;
            } finally {
                //noinspection ResultOfMethodCallIgnored
                swb.delete();
            }
        }, scId -> {
            SketchwareUtil.toast(activity.getString(R.string.pm_sync_downloaded, fullName));
            if (fragment.isAdded()) fragment.refreshProjectsList();
        });
    }

    // ------------------------------------------------------------------ push / pull a linked project

    public static void show(Activity activity, String scId, String name, String pkg, Runnable onChanged) {
        if (!ensureSignedIn(activity)) return;
        String repo = ProjectMeta.githubRepo(scId);
        if (repo == null) {
            String[] items = {activity.getString(R.string.pm_sync_upload_new), activity.getString(R.string.pm_sync_link_existing)};
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pm_sync_title)
                    .setIcon(R.drawable.ic_github)
                    .setItems(items, (d, which) -> {
                        if (which == 0) GitHubProjectUploader.show(activity, scId, name, pkg);
                        else linkExisting(activity, scId, name, pkg, onChanged);
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
            return;
        }
        String info = activity.getString(R.string.pm_sync_info, repo,
                PmUi.ago(activity, ProjectMeta.getLong(scId, "lastPush")), PmUi.ago(activity, ProjectMeta.getLong(scId, "lastPull")));
        String[] items = {activity.getString(R.string.pm_sync_push), activity.getString(R.string.pm_sync_pull),
                activity.getString(R.string.pm_sync_open), activity.getString(R.string.pm_sync_unlink)};
        LinearLayout box = PmUi.vertical(activity, 24);
        box.addView(PmUi.secondary(activity, info));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_sync_title)
                .setIcon(R.drawable.ic_github)
                .setView(box)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0:
                            push(activity, scId, name, pkg, repo);
                            break;
                        case 1:
                            confirmPull(activity, scId, repo, onChanged);
                            break;
                        case 2:
                            activity.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/" + repo)));
                            break;
                        default:
                            ProjectMeta.setGithubRepo(scId, null);
                            onChanged.run();
                    }
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void linkExisting(Activity activity, String scId, String name, String pkg, Runnable onChanged) {
        GitHubClient client = GitHubClient.get(activity);
        PmUi.background(activity, activity.getString(R.string.pm_sync_loading_repos), client::listMyRepos, repos -> {
            String[] names = new String[repos.size()];
            for (int i = 0; i < names.length; i++) names[i] = repos.get(i).optString("full_name");
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pm_sync_link_existing)
                    .setItems(names, (d, which) -> {
                        ProjectMeta.setGithubRepo(scId, names[which]);
                        SketchwareUtil.toast(activity.getString(R.string.pm_sync_linked, names[which]));
                        onChanged.run();
                        show(activity, scId, name, pkg, onChanged);
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
    }

    private static void push(Activity activity, String scId, String name, String pkg, String repo) {
        GitHubClient client = GitHubClient.get(activity);
        String repoName = repo.substring(repo.indexOf('/') + 1);
        PmUi.background(activity, activity.getString(R.string.pm_sync_pushing, repo), () -> {
            JSONObject user = client.getCachedUser();
            if (user == null) user = client.fetchUser();
            if (!repo.startsWith(user.getString("login") + "/")) {
                throw new Exception(activity.getString(R.string.pm_sync_not_owner, repo));
            }
            GitHubProjectUploader.upload(activity, client, scId, name, pkg, repoName, true, false, m -> {
            });
            ProjectMeta.setLong(scId, "lastPush", System.currentTimeMillis());
            return repo;
        }, r -> SketchwareUtil.toast(activity.getString(R.string.pm_sync_pushed, r)));
    }

    private static void confirmPull(Activity activity, String scId, String repo, Runnable onChanged) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_sync_pull)
                .setMessage(activity.getString(R.string.pm_sync_pull_confirm, repo))
                .setPositiveButton(R.string.pm_sync_pull, (d, w) -> pull(activity, scId, repo, onChanged))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void pull(Activity activity, String scId, String repo, Runnable onChanged) {
        GitHubClient client = GitHubClient.get(activity);
        PmUi.background(activity, activity.getString(R.string.pm_sync_pulling, repo), () -> {
            String branch = client.getRepo(repo).optString("default_branch", "main");
            List<JSONObject> swbs = swbFiles(client, repo, branch);
            if (swbs.isEmpty()) throw new Exception(activity.getString(R.string.pm_sync_no_swb));
            File swb = new File(ProjectShare.shareDir(), "pull-" + System.currentTimeMillis() + ".swb");
            try {
                client.downloadBlob(repo, swbs.get(0).getString("sha"), swb);
                String folder = ProjectFoldersManager.getInstance().getProjectFolder(scId);
                // the current version stays in the trash (30 days)
                ProjectTrash.moveToTrash(activity, scId);
                String error = ProjectFiles.restoreSwb(swb, scId);
                if (error != null) throw new Exception(error);
                try {
                    ProjectLibraryDownloader.downloadMissing(scId, message -> {
                    });
                } catch (Throwable ignored) {
                }
                if (!ProjectFoldersManager.isRoot(folder)) ProjectFoldersManager.getInstance().setProjectFolder(scId, folder);
                ProjectMeta.setLong(scId, "lastPull", System.currentTimeMillis());
            } finally {
                //noinspection ResultOfMethodCallIgnored
                swb.delete();
            }
            return repo;
        }, r -> {
            SketchwareUtil.toast(activity.getString(R.string.pm_sync_pulled, r));
            onChanged.run();
        });
    }

    static Context app(Activity a) {
        return a.getApplicationContext();
    }
}
