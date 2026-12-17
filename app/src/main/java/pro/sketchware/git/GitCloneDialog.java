package pro.sketchware.git;

import android.app.Activity;
import android.text.InputType;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.transport.CredentialsProvider;

import java.io.File;
import java.io.IOException;
import java.util.HashMap;
import java.util.function.Consumer;

import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.utility.SketchwarePaths;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Projects → Import → Clone a Git repository: clones a repository made with Design → Git as a new project
 * (the repository stays connected, so pull / push work right away).
 */
public final class GitCloneDialog {

    private GitCloneDialog() {
    }

    public static void show(Activity activity, @Nullable String folderId, Consumer<String> onCloned) {
        LinearLayout form = new LinearLayout(activity);
        form.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        form.setPadding(pad, dp(activity, 8), pad, 0);
        TextInputEditText url = input(activity, form, activity.getString(R.string.git_remote_url));
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        TextInputEditText user = input(activity, form, activity.getString(R.string.git_username));
        TextInputEditText token = input(activity, form, activity.getString(R.string.git_token));
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        TextView hint = new TextView(activity);
        hint.setText(R.string.git_clone_hint);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        form.addView(hint);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.git_clone_title)
                .setView(form)
                .setPositiveButton(R.string.git_clone, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String u = url.getText() == null ? "" : GitService.normalizeUrl(url.getText().toString());
            if (u.isEmpty() || !GitService.isSupportedUrl(u)) {
                url.setError(activity.getString(R.string.git_https_only));
                return;
            }
            String tk = token.getText() == null ? "" : token.getText().toString().trim();
            if (!tk.isEmpty()) GitService.saveCredentials(activity, u, user.getText() == null ? "" : user.getText().toString(), tk);
            dialog.dismiss();
            clone(activity, u, folderId, onCloned);
        });
    }

    private static void clone(Activity activity, String url, @Nullable String folderId, Consumer<String> onCloned) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 24);
        box.setPadding(pad, dp(activity, 12), pad, 0);
        TextView status = new TextView(activity);
        status.setText(url);
        box.addView(status);
        LinearProgressIndicator bar = new LinearProgressIndicator(activity);
        bar.setIndeterminate(true);
        box.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog progress = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.git_cloning)
                .setView(box)
                .setCancelable(false)
                .show();
        new Thread(() -> {
            GitService.setup(activity);
            File temp = new File(SketchwarePaths.getRoot(), ".sketchware/git/.clone-" + System.currentTimeMillis());
            String scId = null;
            Throwable error = null;
            try {
                CredentialsProvider credentials = GitService.credentials(activity, url);
                ProjectGit.cloneInto(url, temp, credentials, new ProgressMonitor() {
                    private String task = "";
                    private int total;
                    private int done;
                    private long last;

                    @Override
                    public void start(int totalTasks) {
                    }

                    @Override
                    public void beginTask(String title, int totalWork) {
                        task = title;
                        total = totalWork;
                        done = 0;
                        post();
                    }

                    @Override
                    public void update(int completed) {
                        done += completed;
                        if (System.currentTimeMillis() - last > 250) post();
                    }

                    @Override
                    public void endTask() {
                    }

                    @Override
                    public boolean isCancelled() {
                        return activity.isFinishing();
                    }

                    private void post() {
                        last = System.currentTimeMillis();
                        String text = total > 0 ? task + " " + (done * 100 / Math.max(1, total)) + "%" : task;
                        activity.runOnUiThread(() -> status.setText(text));
                    }
                });
                if (!new File(temp, "project").isFile()) {
                    throw new IOException(activity.getString(R.string.git_not_a_project));
                }
                scId = lC.b();
                GitProjectFiles.importProject(SketchwarePaths.getRoot(), scId, temp);
                File target = GitService.workTree(scId);
                if (target.exists()) GitService.deleteRecursive(target);
                if (!temp.renameTo(target)) throw new IOException("Couldn't move the repository to " + target);
                if (folderId != null && !ProjectFoldersManager.isRoot(folderId)) {
                    ProjectFoldersManager.getInstance().setProjectFolder(scId, folderId);
                }
            } catch (Throwable t) {
                error = t;
                GitService.deleteRecursive(temp);
                if (scId != null) {
                    // undo a half-created project
                    GitService.deleteRecursive(new File(SketchwarePaths.getRoot(), "mysc/list/" + scId));
                    GitService.deleteRecursive(new File(SketchwarePaths.getRoot(), "data/" + scId));
                    for (String f : GitProjectFiles.RESOURCE_FOLDERS) {
                        GitService.deleteRecursive(new File(SketchwarePaths.getRoot(), "resources/" + f + "/" + scId));
                    }
                }
            }
            String id = scId;
            Throwable e = error;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing()) return;
                progress.dismiss();
                if (e != null) {
                    String message = e.getMessage() == null ? e.toString() : e.getMessage();
                    if (e.getCause() != null && e.getCause().getMessage() != null) message += "\n" + e.getCause().getMessage();
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.git_error)
                            .setMessage(message)
                            .setPositiveButton(android.R.string.ok, null)
                            .show();
                } else {
                    String name = id;
                    try {
                        HashMap<String, Object> meta = lC.b(id);
                        if (meta != null && meta.get("my_ws_name") != null) name = String.valueOf(meta.get("my_ws_name"));
                    } catch (Throwable ignored) {
                    }
                    SketchwareUtil.toast(activity.getString(R.string.git_cloned, name));
                    onCloned.accept(id);
                }
            });
        }).start();
    }

    private static TextInputEditText input(Activity activity, LinearLayout form, String hint) {
        TextInputLayout layout = new TextInputLayout(activity);
        layout.setHint(hint);
        TextInputEditText edit = new TextInputEditText(layout.getContext());
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        layout.addView(edit);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(activity, 6);
        form.addView(layout, lp);
        return edit;
    }

    private static int dp(Activity activity, int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, activity.getResources().getDisplayMetrics());
    }
}
