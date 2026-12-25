package pro.sketchware.activities.github;

import android.content.Intent;
import android.os.Bundle;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import android.view.View;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.PhoneImporter;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Browses a repository. Tap a file to open its text editor. Long press: rename / delete / download (file or folder). FAB: create folder, create file,
 * import file(s), import folder. Read-only mode (other people's repositories): download only.
 */
public class GitHubBrowserActivity extends GitHubBaseActivity {

    public static final String EXTRA_REPO = "repo";
    public static final String EXTRA_BRANCH = "branch";
    public static final String EXTRA_READ_ONLY = "read_only";

    private final ActivityResultLauncher<Intent> editorLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK) load();
            });

    private String repo;
    private String branch;
    private boolean readOnly;
    private String path = "";
    private PhoneImporter importer;
    private File uploadFolder;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        repo = getIntent().getStringExtra(EXTRA_REPO);
        branch = getIntent().getStringExtra(EXTRA_BRANCH);
        readOnly = getIntent().getBooleanExtra(EXTRA_READ_ONLY, true);
        if (savedInstanceState != null) path = savedInstanceState.getString("path", "");
        binding.toolbar.setTitle(repo);

        importer = new PhoneImporter(this, () -> this, () -> {
            uploadFolder = new File(getCacheDir(), "github_upload" + File.separator + System.currentTimeMillis());
            uploadFolder.mkdirs();
            return uploadFolder;
        }, null, this::uploadImported);

        if (!readOnly) {
            binding.fab.setVisibility(View.VISIBLE);
            binding.fab.setText(R.string.github_add);
            binding.fab.setOnClickListener(v -> showAddSheet());
        }
        binding.toolbar.getMenu().add(android.view.Menu.NONE, 0x5157, android.view.Menu.NONE, R.string.github_import_project);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 0x5157) {
                GitHubProjectImport.start(this, client, repo, branch);
                return true;
            }
            return false;
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (path.isEmpty()) {
                    finish();
                } else {
                    int slash = path.lastIndexOf('/');
                    path = slash < 0 ? "" : path.substring(0, slash);
                    load();
                }
            }
        });
        load();
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString("path", path);
    }

    private String child(String name) {
        return path.isEmpty() ? name : path + "/" + name;
    }

    private void load() {
        binding.toolbar.setSubtitle((readOnly ? "🔒 " : "") + branch + " : /" + path);
        String requested = path;
        runAsync(() -> client.listContents(repo, requested, branch), list -> {
            if (!requested.equals(path)) return;
            List<GitHubEntryAdapter.Entry> dirs = new ArrayList<>();
            List<GitHubEntryAdapter.Entry> files = new ArrayList<>();
            for (JSONObject item : list) {
                boolean dir = "dir".equals(item.optString("type"));
                String meta = dir ? "" : size(item.optLong("size"));
                GitHubEntryAdapter.Entry entry = new GitHubEntryAdapter.Entry(item.optString("name"), null, meta,
                        dir ? R.drawable.ic_mtrl_folder : R.drawable.ic_mtrl_file, null, item);
                (dir ? dirs : files).add(entry);
            }
            dirs.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
            files.sort((a, b) -> a.title.compareToIgnoreCase(b.title));
            dirs.addAll(files);
            adapter.submit(dirs);
            showEmpty(dirs.isEmpty(), R.string.github_empty_folder);
        });
    }

    private static String size(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.ROOT, "%.1f KB", bytes / 1024f);
        return String.format(Locale.ROOT, "%.1f MB", bytes / (1024f * 1024f));
    }

    @Override
    public void onClick(GitHubEntryAdapter.Entry entry) {
        JSONObject item = (JSONObject) entry.data;
        if ("dir".equals(item.optString("type"))) {
            path = item.optString("path");
            load();
        } else {
            if (!"file".equals(item.optString("type")) || item.has("submodule_git_url") || item.has("target")) {
                SketchwareUtil.toastError(getString(R.string.github_editor_unsupported));
                return;
            }
            editorLauncher.launch(new Intent(this, GitHubFileEditorActivity.class)
                    .putExtra(EXTRA_REPO, repo)
                    .putExtra(EXTRA_BRANCH, branch)
                    .putExtra(EXTRA_READ_ONLY, readOnly)
                    .putExtra(GitHubFileEditorActivity.EXTRA_PATH, item.optString("path")));
        }
    }

    @Override
    public void onLongClick(GitHubEntryAdapter.Entry entry) {
        JSONObject item = (JSONObject) entry.data;
        boolean dir = "dir".equals(item.optString("type"));
        OptionsBottomSheet sheet = new OptionsBottomSheet(this)
                .setTitle(item.optString("name"))
                .setSubtitle("/" + item.optString("path"))
                .addOption(R.drawable.ic_mtrl_download, getString(dir ? R.string.github_download_folder : R.string.github_download_file),
                        null, () -> download(item));
        if (!readOnly) {
            sheet.addOption(R.drawable.ic_mtrl_edit, getString(R.string.github_rename), null, () -> rename(item));
            sheet.addOption(R.drawable.ic_mtrl_delete, getString(R.string.github_delete), null, () -> delete(item));
        }
        if (!dir && !item.isNull("html_url")) {
            sheet.addOption(R.drawable.ic_mtrl_web, getString(R.string.github_open_on_github), null, () -> openUrl(item.optString("html_url")));
        }
        sheet.show();
    }

    // ------------------------------------------------------------------ download

    private void download(JSONObject item) {
        String itemPath = item.optString("path");
        boolean dir = "dir".equals(item.optString("type"));
        File base = new File(GitHubClient.downloadsFolder(), repo.replace('/', '_'));
        SketchwareUtil.toast(getString(R.string.github_downloading, item.optString("name")));
        runAsync(() -> {
            if (!dir) {
                File target = new File(base, itemPath);
                client.downloadBlob(repo, item.optString("sha"), target);
                return target;
            }
            Map<String, String> files = client.listAllFiles(repo, branch);
            int count = 0;
            for (Map.Entry<String, String> file : files.entrySet()) {
                if (!file.getKey().startsWith(itemPath + "/")) continue;
                count++;
                setStatus(getString(R.string.github_downloading, count + ": " + file.getKey()));
                client.downloadBlob(repo, file.getValue(), new File(base, file.getKey()));
            }
            return new File(base, itemPath);
        }, target -> {
            binding.toolbar.setSubtitle((readOnly ? "🔒 " : "") + branch + " : /" + path);
            SketchwareUtil.toast(getString(R.string.github_downloaded_to, target.getAbsolutePath()));
        });
    }

    // ------------------------------------------------------------------ changes

    private void commit(Map<String, GitHubClient.Change> changes, String message) {
        runAsync(() -> {
            client.commit(repo, branch, changes, message, this::setStatus);
            return true;
        }, ok -> {
            SketchwareUtil.toast(getString(R.string.github_committed));
            load();
        });
    }

    private void rename(JSONObject item) {
        String oldPath = item.optString("path");
        boolean dir = "dir".equals(item.optString("type"));
        OptionsBottomSheet.showTextInputDialog(this, getString(R.string.github_rename), getString(R.string.github_new_name),
                item.optString("name"), false, text -> {
                    String name = text.trim();
                    if (name.isEmpty() || name.contains("/")) return getString(R.string.github_invalid_name);
                    if (name.equals(item.optString("name"))) return null;
                    int slash = oldPath.lastIndexOf('/');
                    String newPath = slash < 0 ? name : oldPath.substring(0, slash + 1) + name;
                    runAsync(() -> {
                        Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
                        if (dir) {
                            for (Map.Entry<String, String> file : client.listAllFiles(repo, branch).entrySet()) {
                                if (!file.getKey().startsWith(oldPath + "/")) continue;
                                changes.put(newPath + file.getKey().substring(oldPath.length()), GitHubClient.Change.blob(file.getValue()));
                                changes.put(file.getKey(), GitHubClient.Change.delete());
                            }
                        } else {
                            changes.put(newPath, GitHubClient.Change.blob(item.optString("sha")));
                            changes.put(oldPath, GitHubClient.Change.delete());
                        }
                        client.commit(repo, branch, changes, "Rename " + oldPath + " to " + newPath, this::setStatus);
                        return true;
                    }, ok -> {
                        SketchwareUtil.toast(getString(R.string.github_committed));
                        load();
                    });
                    return null;
                });
    }

    private void delete(JSONObject item) {
        String itemPath = item.optString("path");
        boolean dir = "dir".equals(item.optString("type"));
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.github_delete_item_title, item.optString("name")))
                .setMessage(dir ? R.string.github_delete_folder_message : R.string.github_delete_file_message)
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.github_delete, (d, w) -> runAsync(() -> {
                    Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
                    if (dir) {
                        for (String file : client.listAllFiles(repo, branch).keySet()) {
                            if (file.startsWith(itemPath + "/")) changes.put(file, GitHubClient.Change.delete());
                        }
                    } else {
                        changes.put(itemPath, GitHubClient.Change.delete());
                    }
                    client.commit(repo, branch, changes, "Delete " + itemPath, this::setStatus);
                    return true;
                }, ok -> {
                    SketchwareUtil.toast(getString(R.string.github_committed));
                    load();
                }))
                .show();
    }

    private void showAddSheet() {
        new OptionsBottomSheet(this)
                .setTitle(repo)
                .setSubtitle("/" + path)
                .addOption(R.drawable.ic_mtrl_folder, getString(R.string.manager_create_folder), getString(R.string.github_create_folder_desc), () ->
                        OptionsBottomSheet.showTextInputDialog(this, getString(R.string.manager_create_folder), getString(R.string.manager_folder_name),
                                null, false, text -> {
                                    String name = text.trim();
                                    if (name.isEmpty() || name.startsWith("/")) return getString(R.string.github_invalid_name);
                                    Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
                                    changes.put(child(name) + "/.gitkeep", GitHubClient.Change.content(new byte[0]));
                                    commit(changes, "Create folder " + child(name));
                                    return null;
                                }))
                .addOption(R.drawable.ic_mtrl_file, getString(R.string.manager_create_file), null, () ->
                        OptionsBottomSheet.showTextInputDialog(this, getString(R.string.manager_create_file), getString(R.string.manager_file_name),
                                null, false, text -> {
                                    String name = text.trim();
                                    if (name.isEmpty() || name.startsWith("/") || name.endsWith("/")) return getString(R.string.github_invalid_name);
                                    Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
                                    changes.put(child(name), GitHubClient.Change.content(new byte[0]));
                                    commit(changes, "Create " + child(name));
                                    return null;
                                }))
                .addOption(R.drawable.ic_mtrl_upload, getString(R.string.manager_import_files_phone), getString(R.string.manager_import_files_phone_desc),
                        () -> importer.pickFiles())
                .addOption(R.drawable.ic_mtrl_folder_code, getString(R.string.manager_import_folder_phone), getString(R.string.manager_import_folder_phone_desc),
                        () -> importer.pickFolder())
                .show();
    }

    private void uploadImported(List<File> files, List<String> errors) {
        if (!errors.isEmpty()) SketchwareUtil.toastError(String.join("\n", errors));
        if (files.isEmpty() || uploadFolder == null) return;
        File root = uploadFolder;
        String prefix = root.getAbsolutePath() + File.separator;
        runAsync(() -> {
            Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
            for (File file : files) {
                String relative = file.getAbsolutePath().substring(prefix.length()).replace(File.separatorChar, '/');
                changes.put(child(relative), GitHubClient.Change.content(Files.readAllBytes(file.toPath())));
            }
            client.commit(repo, branch, changes, "Upload " + changes.size() + " file(s) from Sketchware Arena", this::setStatus);
            FileUtil.deleteFile(root.getAbsolutePath());
            return changes.size();
        }, count -> {
            SketchwareUtil.toast(getString(R.string.github_uploaded, count));
            load();
        });
    }
}
