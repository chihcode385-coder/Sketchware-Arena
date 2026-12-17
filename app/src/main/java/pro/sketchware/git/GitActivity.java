package pro.sketchware.git;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.text.Spannable;
import android.text.SpannableStringBuilder;
import android.text.format.DateUtils;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.eclipse.jgit.lib.ProgressMonitor;
import org.eclipse.jgit.transport.CredentialsProvider;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;
import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Git for one project: commit, history, diffs, branches, merge (with conflict resolution), pull and push over HTTPS.
 * The repository works on a decrypted copy of the project ({@link GitProjectFiles}); whenever Git changes the files
 * (pull, switching branches, restoring a version) they're copied back into the project and the editor reloads it.
 */
public class GitActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    public static final String EXTRA_NAME = "name";
    /** Result extra (same key as the version history): the project files changed, the editor must reload them. */
    public static final String RESULT_CHANGED = "restored";

    private static final int MENU_REMOTE = 1;
    private static final int MENU_IDENTITY = 2;
    private static final int MENU_DELETE = 3;
    private static final int MENU_REFRESH = 4;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private String scId;
    private String projectName;
    private ProjectGit git;
    private MaterialToolbar toolbar;
    private LinearProgressIndicator progress;
    private LinearLayout content;
    private State state;
    private boolean busy;

    private interface Job<T> {
        T run(Monitor monitor) throws Exception;
    }

    private interface Done<T> {
        void done(T result);
    }

    /** What the screen shows. */
    private static final class State {
        boolean enabled;
        String branch;
        String remote;
        int[] aheadBehind;
        boolean merging;
        boolean hasCommits;
        List<ProjectGit.Change> changes = new ArrayList<>();
        List<String> conflicts = new ArrayList<>();
        List<ProjectGit.CommitInfo> log = new ArrayList<>();
    }

    public static Intent intent(Context context, String scId, @Nullable String projectName) {
        return new Intent(context, GitActivity.class).putExtra(EXTRA_SC_ID, scId).putExtra(EXTRA_NAME, projectName);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        projectName = getIntent().getStringExtra(EXTRA_NAME);
        if (scId == null) {
            finish();
            return;
        }
        git = GitService.git(this, scId);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.git_title);
        toolbar.setSubtitle(projectName != null ? projectName : scId);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case MENU_REMOTE -> remoteDialog(null);
                case MENU_IDENTITY -> identityDialog();
                case MENU_DELETE -> deleteRepository();
                case MENU_REFRESH -> refresh();
                default -> {
                    return false;
                }
            }
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(4), dp(12), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        refresh();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        executor.shutdown();
    }

    // ------------------------------------------------------------------ background work

    /** Shows the step JGit is doing (counting objects, receiving, ...) in the toolbar. */
    private final class Monitor implements ProgressMonitor {
        private String task = "";
        private int total;
        private int done;
        private long lastUpdate;

        @Override
        public void start(int totalTasks) {
        }

        @Override
        public void beginTask(String title, int totalWork) {
            task = title;
            total = totalWork;
            done = 0;
            post(true);
        }

        @Override
        public void update(int completed) {
            done += completed;
            post(false);
        }

        @Override
        public void endTask() {
        }

        @Override
        public boolean isCancelled() {
            return isFinishing();
        }

        void status(String text) {
            task = text;
            total = 0;
            post(true);
        }

        private void post(boolean force) {
            long now = System.currentTimeMillis();
            if (!force && now - lastUpdate < 250) return;
            lastUpdate = now;
            String text = total > 0 ? task + " " + (done * 100 / Math.max(1, total)) + "%" : task;
            runOnUiThread(() -> toolbar.setSubtitle(text));
        }
    }

    private <T> void run(Job<T> job, Done<T> done) {
        if (busy) {
            SketchwareUtil.toast(getString(R.string.git_busy));
            return;
        }
        busy = true;
        progress.setVisibility(View.VISIBLE);
        Monitor monitor = new Monitor();
        executor.execute(() -> {
            T result = null;
            Throwable error = null;
            try {
                result = job.run(monitor);
            } catch (Throwable t) {
                error = t;
            }
            T r = result;
            Throwable e = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                busy = false;
                progress.setVisibility(View.INVISIBLE);
                if (e != null) {
                    showError(e);
                    refresh();
                } else if (done != null) {
                    done.done(r);
                }
            });
        });
    }

    private void showError(Throwable e) {
        String message = describe(e);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_error)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private String describe(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable t = e;
        int depth = 0;
        while (t != null && depth < 4) {
            String m = t.getMessage();
            if (m != null && !m.isEmpty() && sb.indexOf(m) < 0) {
                if (sb.length() > 0) sb.append("\n");
                sb.append(m);
            }
            t = t.getCause();
            depth++;
        }
        String text = sb.length() == 0 ? e.toString() : sb.toString();
        String lower = text.toLowerCase(java.util.Locale.ROOT);
        if (lower.contains("not authorized") || lower.contains("authentication") || lower.contains("401")
                || lower.contains("403") || lower.contains("credentialsprovider")) {
            return getString(R.string.git_error_auth) + "\n\n" + text;
        }
        if (text.startsWith("REJECTED")) return getString(R.string.git_error_rejected) + "\n\n" + text;
        if (lower.contains("unknownhost") || lower.contains("unable to resolve host") || lower.contains("timed out")) {
            return getString(R.string.git_error_network) + "\n\n" + text;
        }
        return text;
    }

    private void markProjectChanged() {
        setResult(RESULT_OK, new Intent().putExtra(RESULT_CHANGED, true));
    }

    // ------------------------------------------------------------------ state / rendering

    private void refresh() {
        run(monitor -> {
            State s = new State();
            s.enabled = git.exists();
            if (!s.enabled) return s;
            s.merging = git.isMerging();
            // during a merge the working tree holds the conflicts: don't overwrite it with the project
            if (!s.merging) GitService.exportProject(scId);
            s.branch = git.branch();
            s.remote = git.remoteUrl();
            s.aheadBehind = git.aheadBehind();
            s.hasCommits = git.hasCommits();
            s.changes = git.status();
            s.conflicts = git.conflicts();
            s.log = git.log(200);
            return s;
        }, s -> {
            state = s;
            render();
        });
    }

    private void render() {
        content.removeAllViews();
        Menu menu = toolbar.getMenu();
        menu.clear();
        toolbar.setSubtitle(projectName != null ? projectName : scId);
        if (state == null) return;
        if (!state.enabled) {
            renderIntro();
            return;
        }
        menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, R.string.git_refresh);
        menu.add(Menu.NONE, MENU_REMOTE, Menu.NONE, R.string.git_remote);
        menu.add(Menu.NONE, MENU_IDENTITY, Menu.NONE, R.string.git_identity);
        menu.add(Menu.NONE, MENU_DELETE, Menu.NONE, R.string.git_delete_repo);

        // ---- status
        LinearLayout box = cardBox();
        TextView branch = text(getString(R.string.git_on_branch, state.branch), 17, true);
        branch.setOnClickListener(v -> branchesDialog());
        box.addView(branch);
        String remoteLine;
        if (state.remote == null) {
            remoteLine = getString(R.string.git_no_remote);
        } else {
            remoteLine = state.remote;
            if (state.aheadBehind != null) {
                remoteLine += "\n" + getString(R.string.git_ahead_behind, state.aheadBehind[0], state.aheadBehind[1]);
            }
        }
        TextView remote = text(remoteLine, 13, false);
        remote.setTextIsSelectable(false);
        remote.setOnClickListener(v -> remoteDialog(null));
        box.addView(remote);
        LinearLayout buttons = row();
        buttons.addView(button(getString(R.string.git_commit), this::commitDialog), weight());
        buttons.addView(button(getString(R.string.git_pull), this::pull), weight());
        buttons.addView(button(getString(R.string.git_push), this::push), weight());
        box.addView(buttons);
        LinearLayout buttons2 = row();
        buttons2.addView(textButton(getString(R.string.git_branches), this::branchesDialog));
        if (!state.changes.isEmpty() && !state.merging) {
            buttons2.addView(textButton(getString(R.string.git_discard), this::discardChanges));
        }
        box.addView(buttons2);
        content.addView(card(box));

        // ---- merge conflicts
        if (state.merging) {
            LinearLayout merge = cardBox();
            merge.addView(header(getString(R.string.git_merge_in_progress)));
            if (state.conflicts.isEmpty()) {
                merge.addView(text(getString(R.string.git_conflicts_resolved), 14, false));
            } else {
                merge.addView(text(getString(R.string.git_conflicts_hint), 13, false));
                for (String path : state.conflicts) {
                    TextView name = text(path, 14, true);
                    name.setTextColor(0xFFE53935);
                    merge.addView(name);
                    LinearLayout actions = row();
                    actions.addView(textButton(getString(R.string.git_keep_mine), () -> resolve(path, true)));
                    actions.addView(textButton(getString(R.string.git_take_theirs), () -> resolve(path, false)));
                    actions.addView(textButton(getString(R.string.git_edit), () -> editConflict(path)));
                    merge.addView(actions);
                }
            }
            LinearLayout actions = row();
            MaterialButton finish = button(getString(R.string.git_finish_merge), this::finishMerge);
            finish.setEnabled(state.conflicts.isEmpty());
            actions.addView(finish, weight());
            actions.addView(button(getString(R.string.git_abort_merge), this::abortMerge), weight());
            merge.addView(actions);
            content.addView(card(merge));
        }

        // ---- changes
        content.addView(header(state.changes.isEmpty() ? getString(R.string.git_no_changes)
                : getString(R.string.git_changes, state.changes.size())));
        if (!state.changes.isEmpty()) {
            LinearLayout changes = cardBox();
            int shown = 0;
            for (ProjectGit.Change change : state.changes) {
                if (shown++ >= 300) {
                    changes.addView(text("…", 14, false));
                    break;
                }
                TextView t = text(change.type + "  " + change.path, 13, false);
                t.setTypeface(Typeface.MONOSPACE);
                t.setTextIsSelectable(false);
                t.setTextColor(colorOf(change.type));
                t.setPadding(dp(4), dp(7), dp(4), dp(7));
                t.setOnClickListener(v -> showWorkingDiff(change.path));
                changes.addView(t);
            }
            content.addView(card(changes));
        }

        // ---- history
        content.addView(header(getString(R.string.git_history)));
        if (state.log.isEmpty()) {
            content.addView(text(getString(R.string.git_no_commits), 14, false));
        } else {
            LinearLayout list = cardBox();
            for (ProjectGit.CommitInfo c : state.log) {
                LinearLayout item = new LinearLayout(this);
                item.setOrientation(LinearLayout.VERTICAL);
                item.setPadding(0, dp(6), 0, dp(6));
                TypedValue ripple = new TypedValue();
                if (getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true)) {
                    item.setBackgroundResource(ripple.resourceId);
                }
                String first = c.message.contains("\n") ? c.message.substring(0, c.message.indexOf('\n')) : c.message;
                TextView title = text((c.parents > 1 ? "⑂ " : "") + first, 14, true);
                item.addView(title);
                TextView sub = text(c.shortId + " · " + c.author + " · "
                        + DateUtils.getRelativeTimeSpanString(c.time, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS), 12, false);
                sub.setTextIsSelectable(false);
                item.addView(sub);
                item.setOnClickListener(v -> showCommit(c));
                item.setOnLongClickListener(v -> {
                    commitActions(c);
                    return true;
                });
                list.addView(item);
            }
            content.addView(card(list));
            TextView hint = text(getString(R.string.git_history_hint), 12, false);
            content.addView(hint);
        }
    }

    private void renderIntro() {
        LinearLayout box = cardBox();
        box.addView(text(getString(R.string.git_intro_title), 18, true));
        box.addView(text(getString(R.string.git_intro), 14, false));
        LinearLayout actions = row();
        actions.addView(button(getString(R.string.git_enable), this::enable), weight());
        box.addView(actions);
        content.addView(card(box));
    }

    private int colorOf(char type) {
        return switch (type) {
            case 'A' -> 0xFF43A047;
            case 'D' -> 0xFFE53935;
            case 'C' -> 0xFFFB8C00;
            default -> 0xFF1E88E5;
        };
    }

    // ------------------------------------------------------------------ actions

    private void enable() {
        run(monitor -> {
            monitor.status(getString(R.string.git_enabling));
            git.init();
            GitService.exportProject(scId);
            String[] id = GitService.identity(this);
            return git.commit(getString(R.string.git_initial_commit), id[0], id[1]);
        }, id -> {
            SketchwareUtil.toast(getString(R.string.git_enabled));
            refresh();
        });
    }

    private void commitDialog() {
        if (state == null) return;
        if (state.merging) {
            finishMerge();
            return;
        }
        if (state.changes.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.git_nothing_to_commit));
            return;
        }
        LinearLayout form = form();
        TextInputEditText message = input(form, getString(R.string.git_commit_message), "", true);
        String[] id = GitService.identity(this);
        TextView who = text(getString(R.string.git_commit_as, id[0], id[1]), 12, false);
        form.addView(who);
        CheckBox pushToo = new CheckBox(this);
        pushToo.setText(R.string.git_commit_and_push);
        pushToo.setVisibility(state.remote != null ? View.VISIBLE : View.GONE);
        form.addView(pushToo);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.git_commit_title, state.changes.size()))
                .setView(form)
                .setPositiveButton(R.string.git_commit, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String text = message.getText() == null ? "" : message.getText().toString().trim();
            if (text.isEmpty()) {
                message.setError(getString(R.string.git_commit_message_required));
                return;
            }
            dialog.dismiss();
            boolean andPush = pushToo.isChecked() && state.remote != null;
            run(monitor -> {
                GitService.exportProject(scId);
                return git.commit(text, id[0], id[1]);
            }, commit -> {
                SketchwareUtil.toast(commit == null ? getString(R.string.git_nothing_to_commit)
                        : getString(R.string.git_committed, commit.substring(0, 7)));
                if (andPush && commit != null) push();
                else refresh();
            });
        });
    }

    @Nullable
    private CredentialsProvider credentials() {
        return GitService.credentials(this, state == null ? null : state.remote);
    }

    private void pull() {
        if (state == null) return;
        if (state.remote == null) {
            remoteDialog(this::pull);
            return;
        }
        if (state.merging) {
            SketchwareUtil.toast(getString(R.string.git_finish_merge_first));
            return;
        }
        CredentialsProvider credentials = credentials();
        run(monitor -> {
            GitService.exportProject(scId);
            if (!git.status().isEmpty()) throw new IllegalStateException(getString(R.string.git_commit_first));
            ProjectGit.Outcome outcome = git.pull(credentials, monitor);
            if (outcome.ok && outcome.changedFiles) GitService.importProject(scId);
            return outcome;
        }, outcome -> {
            if (outcome.ok) {
                if (outcome.changedFiles) {
                    markProjectChanged();
                    SketchwareUtil.toast(getString(R.string.git_pulled));
                } else {
                    SketchwareUtil.toast("NO_REMOTE_BRANCH".equals(outcome.message)
                            ? getString(R.string.git_no_remote_branch, state.branch) : getString(R.string.git_up_to_date));
                }
            } else if (!outcome.conflicts.isEmpty()) {
                conflictsInfo(outcome.conflicts.size());
            } else {
                showError(new Exception(outcome.message));
            }
            refresh();
        });
    }

    private void push() {
        if (state == null) return;
        if (state.remote == null) {
            remoteDialog(this::push);
            return;
        }
        CredentialsProvider credentials = credentials();
        run(monitor -> {
            if (!git.hasCommits()) throw new IllegalStateException(getString(R.string.git_no_commits));
            return git.push(credentials, monitor);
        }, result -> {
            SketchwareUtil.toast(result.contains("UP_TO_DATE") ? getString(R.string.git_up_to_date) : getString(R.string.git_pushed));
            refresh();
        });
    }

    private void discardChanges() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_discard)
                .setMessage(R.string.git_discard_confirm)
                .setPositiveButton(R.string.git_discard, (d, w) -> run(monitor -> {
                    git.discardChanges();
                    GitService.importProject(scId);
                    return true;
                }, r -> {
                    markProjectChanged();
                    refresh();
                }))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void showWorkingDiff(String path) {
        run(monitor -> git.workingDiff(path), patch -> showPatch(path, patch));
    }

    private void showCommit(ProjectGit.CommitInfo c) {
        run(monitor -> git.commitDiff(c.id), diffs -> {
            String[] items = new String[diffs.size()];
            for (int i = 0; i < diffs.size(); i++) items[i] = diffs.get(i).type + "  " + diffs.get(i).path;
            new MaterialAlertDialogBuilder(this)
                    .setTitle(c.shortId + " · " + c.author)
                    .setMessage(diffs.isEmpty() ? c.message + "\n\n" + getString(R.string.git_no_file_changes) : null)
                    .setItems(diffs.isEmpty() ? null : items, (d, which) -> showPatch(diffs.get(which).path, diffs.get(which).patch))
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.git_actions, (d, w) -> commitActions(c))
                    .show();
        });
    }

    private void commitActions(ProjectGit.CommitInfo c) {
        String[] items = {getString(R.string.git_restore_version), getString(R.string.git_branch_from_here),
                getString(R.string.git_copy_id)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(c.shortId + "  " + (c.message.length() > 60 ? c.message.substring(0, 60) + "…" : c.message))
                .setItems(items, (d, which) -> {
                    if (which == 0) restoreVersion(c);
                    else if (which == 1) newBranchDialog(c.id);
                    else {
                        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                        cm.setPrimaryClip(ClipData.newPlainText("commit", c.id));
                        SketchwareUtil.toast(c.id);
                    }
                })
                .show();
    }

    private void restoreVersion(ProjectGit.CommitInfo c) {
        if (state != null && state.merging) {
            SketchwareUtil.toast(getString(R.string.git_finish_merge_first));
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_restore_version)
                .setMessage(getString(R.string.git_restore_confirm, c.shortId))
                .setPositiveButton(R.string.git_restore, (d, w) -> run(monitor -> {
                    GitService.exportProject(scId);
                    git.restoreFiles(c.id);
                    GitService.importProject(scId);
                    return true;
                }, r -> {
                    markProjectChanged();
                    SketchwareUtil.toast(getString(R.string.git_restored));
                    refresh();
                }))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ branches

    private void branchesDialog() {
        if (state == null || !state.enabled) return;
        run(monitor -> {
            List<String> local = git.localBranches();
            List<String> remote = state.remote != null ? git.remoteOnlyBranches() : new ArrayList<>();
            return new List[]{local, remote};
        }, lists -> {
            @SuppressWarnings("unchecked") List<String> local = lists[0];
            @SuppressWarnings("unchecked") List<String> remote = lists[1];
            List<String> labels = new ArrayList<>();
            List<String> names = new ArrayList<>();
            List<Boolean> isRemote = new ArrayList<>();
            for (String b : local) {
                labels.add((b.equals(state.branch) ? "● " : "○ ") + b);
                names.add(b);
                isRemote.add(false);
            }
            for (String b : remote) {
                labels.add("☁ origin/" + b);
                names.add(b);
                isRemote.add(true);
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.git_branches)
                    .setItems(labels.toArray(new String[0]), (d, which) -> branchActions(names.get(which), isRemote.get(which)))
                    .setPositiveButton(R.string.git_new_branch, (d, w) -> newBranchDialog(null))
                    .setNeutralButton(state.remote != null ? getString(R.string.git_fetch) : null, (d, w) -> fetch())
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });
    }

    private void fetch() {
        CredentialsProvider credentials = credentials();
        run(monitor -> {
            git.fetch(credentials, monitor);
            return true;
        }, r -> {
            refresh();
            branchesDialog();
        });
    }

    private void branchActions(String name, boolean remote) {
        if (name.equals(state.branch) && !remote) {
            SketchwareUtil.toast(getString(R.string.git_on_branch, name));
            return;
        }
        List<String> items = new ArrayList<>();
        items.add(getString(R.string.git_switch_to, name));
        items.add(getString(R.string.git_merge_into, remote ? "origin/" + name : name, state.branch));
        if (!remote) items.add(getString(R.string.git_delete_branch));
        new MaterialAlertDialogBuilder(this)
                .setTitle(remote ? "origin/" + name : name)
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == 0) checkout(name);
                    else if (which == 1) merge(remote ? "origin/" + name : name);
                    else new MaterialAlertDialogBuilder(this)
                                .setTitle(R.string.git_delete_branch)
                                .setMessage(getString(R.string.git_delete_branch_confirm, name))
                                .setPositiveButton(R.string.git_delete, (d2, w) -> run(monitor -> {
                                    git.deleteBranch(name);
                                    return true;
                                }, r -> refresh()))
                                .setNegativeButton(android.R.string.cancel, null)
                                .show();
                })
                .show();
    }

    private void checkout(String name) {
        if (state.merging) {
            SketchwareUtil.toast(getString(R.string.git_finish_merge_first));
            return;
        }
        run(monitor -> {
            GitService.exportProject(scId);
            if (!git.status().isEmpty()) throw new IllegalStateException(getString(R.string.git_commit_first));
            git.checkout(name);
            GitService.importProject(scId);
            return true;
        }, r -> {
            markProjectChanged();
            SketchwareUtil.toast(getString(R.string.git_switched, name));
            refresh();
        });
    }

    private void merge(String branch) {
        if (state.merging) {
            SketchwareUtil.toast(getString(R.string.git_finish_merge_first));
            return;
        }
        String[] id = GitService.identity(this);
        run(monitor -> {
            GitService.exportProject(scId);
            if (!git.status().isEmpty()) throw new IllegalStateException(getString(R.string.git_commit_first));
            ProjectGit.Outcome outcome = git.merge(branch, id[0], id[1]);
            if (outcome.ok && outcome.changedFiles) GitService.importProject(scId);
            return outcome;
        }, outcome -> {
            if (outcome.ok) {
                if (outcome.changedFiles) markProjectChanged();
                SketchwareUtil.toast(outcome.changedFiles ? getString(R.string.git_merged, branch) : getString(R.string.git_up_to_date));
            } else if (!outcome.conflicts.isEmpty()) {
                conflictsInfo(outcome.conflicts.size());
            } else {
                showError(new Exception(outcome.message));
            }
            refresh();
        });
    }

    private void newBranchDialog(@Nullable String startPoint) {
        LinearLayout form = form();
        TextInputEditText name = input(form, getString(R.string.git_branch_name), "", false);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_new_branch)
                .setMessage(startPoint == null ? getString(R.string.git_new_branch_hint, state.branch)
                        : getString(R.string.git_new_branch_at, startPoint.substring(0, 7)))
                .setView(form)
                .setPositiveButton(R.string.git_create, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String n = name.getText() == null ? "" : name.getText().toString().trim();
            if (!ProjectGit.isValidBranchName(n)) {
                name.setError(getString(R.string.git_invalid_branch));
                return;
            }
            dialog.dismiss();
            run(monitor -> {
                if (startPoint == null) {
                    git.createBranch(n, true);
                    return false;
                }
                GitService.exportProject(scId);
                if (!git.status().isEmpty()) throw new IllegalStateException(getString(R.string.git_commit_first));
                git.createBranchAt(n, startPoint);
                GitService.importProject(scId);
                return true;
            }, changed -> {
                if (changed) markProjectChanged();
                SketchwareUtil.toast(getString(R.string.git_switched, n));
                refresh();
            });
        });
    }

    // ------------------------------------------------------------------ conflicts

    private void conflictsInfo(int count) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_merge_in_progress)
                .setMessage(getString(R.string.git_conflicts_found, count))
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    private void resolve(String path, boolean ours) {
        run(monitor -> {
            git.resolveWith(path, ours);
            return true;
        }, r -> refresh());
    }

    private void editConflict(String path) {
        run(monitor -> {
            java.io.File f = new java.io.File(git.workTree(), path);
            byte[] bytes = java.nio.file.Files.readAllBytes(f.toPath());
            if (org.eclipse.jgit.diff.RawText.isBinary(bytes)) return null;
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        }, text -> {
            if (text == null) {
                SketchwareUtil.toast(getString(R.string.git_binary_conflict));
                return;
            }
            TextInputEditText edit = new TextInputEditText(this);
            edit.setText(text);
            edit.setTypeface(Typeface.MONOSPACE);
            edit.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            edit.setGravity(Gravity.TOP | Gravity.START);
            edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            edit.setHorizontallyScrolling(true);
            edit.setPadding(dp(16), dp(8), dp(16), dp(8));
            AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                    .setTitle(path)
                    .setView(edit)
                    .setPositiveButton(R.string.git_mark_resolved, null)
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                String value = edit.getText() == null ? "" : edit.getText().toString();
                if (value.contains("<<<<<<< ") || value.contains("\n>>>>>>> ")) {
                    edit.setError(getString(R.string.git_markers_left));
                    return;
                }
                dialog.dismiss();
                run(monitor -> {
                    git.resolveWithText(path, value);
                    return true;
                }, r -> refresh());
            });
        });
    }

    private void finishMerge() {
        String[] id = GitService.identity(this);
        run(monitor -> {
            if (!git.conflicts().isEmpty()) throw new IllegalStateException(getString(R.string.git_conflicts_left));
            // copy into the project first: a broken file (e.g. invalid project JSON) stops here, before the commit
            GitService.importProject(scId);
            return git.commit(git.mergeMessage(), id[0], id[1]);
        }, commit -> {
            markProjectChanged();
            SketchwareUtil.toast(getString(R.string.git_merge_done));
            refresh();
        });
    }

    private void abortMerge() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_abort_merge)
                .setMessage(R.string.git_abort_merge_confirm)
                .setPositiveButton(R.string.git_abort_merge, (d, w) -> run(monitor -> {
                    git.abortMerge();
                    // the project files weren't touched by the conflicting merge, they still match HEAD
                    return true;
                }, r -> refresh()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ remote / identity / delete

    private void remoteDialog(@Nullable Runnable then) {
        if (state == null || !state.enabled) return;
        LinearLayout form = form();
        String current = state.remote == null ? "" : state.remote;
        TextInputEditText url = input(form, getString(R.string.git_remote_url), current, false);
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        String[] saved = current.isEmpty() ? null : GitService.savedCredentials(this, current);
        TextInputEditText user = input(form, getString(R.string.git_username), saved == null ? "" : saved[0], false);
        TextInputEditText token = input(form, getString(R.string.git_token), saved == null ? "" : saved[1], false);
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        boolean signedIn = GitHubClient.get(this).isSignedIn();
        form.addView(text(getString(signedIn ? R.string.git_remote_hint_signed_in : R.string.git_remote_hint), 12, false));
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_remote)
                .setView(form)
                .setPositiveButton(R.string.git_save, null)
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(signedIn ? getString(R.string.git_create_on_github) : null, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String u = url.getText() == null ? "" : GitService.normalizeUrl(url.getText().toString());
            if (!u.isEmpty() && !GitService.isSupportedUrl(u)) {
                url.setError(getString(R.string.git_https_only));
                return;
            }
            dialog.dismiss();
            run(monitor -> {
                git.setRemoteUrl(u.isEmpty() ? null : u);
                if (!u.isEmpty()) {
                    GitService.saveCredentials(this, u, user.getText() == null ? "" : user.getText().toString(),
                            token.getText() == null ? "" : token.getText().toString());
                }
                return true;
            }, r -> {
                if (then != null && !u.isEmpty()) {
                    state.remote = u;
                    then.run();
                } else {
                    refresh();
                }
            });
        });
        if (signedIn) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                dialog.dismiss();
                createGitHubRepo();
            });
        }
    }

    private void createGitHubRepo() {
        LinearLayout form = form();
        String suggested = (projectName == null ? "sketchware-project" : projectName).replaceAll("[^A-Za-z0-9_.-]+", "-");
        TextInputEditText name = input(form, getString(R.string.git_repo_name), suggested, false);
        CheckBox priv = new CheckBox(this);
        priv.setText(R.string.git_private_repo);
        priv.setChecked(true);
        form.addView(priv);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_create_on_github)
                .setView(form)
                .setPositiveButton(R.string.git_create_and_push, null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String n = name.getText() == null ? "" : name.getText().toString().trim();
            if (!n.matches("[A-Za-z0-9_.-]+")) {
                name.setError(getString(R.string.git_invalid_repo_name));
                return;
            }
            dialog.dismiss();
            boolean isPrivate = priv.isChecked();
            run(monitor -> {
                monitor.status(getString(R.string.git_creating_repo));
                JSONObject repo = GitHubClient.get(this).createRepo(n, "Sketchware project", isPrivate, false);
                String url = repo.optString("clone_url");
                git.setRemoteUrl(url);
                return url;
            }, url -> {
                state.remote = url;
                push();
            });
        });
    }

    private void identityDialog() {
        LinearLayout form = form();
        String[] id = GitService.identity(this);
        TextInputEditText name = input(form, getString(R.string.git_name), id[0], false);
        TextInputEditText email = input(form, getString(R.string.git_email), id[1], false);
        email.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_identity)
                .setView(form)
                .setPositiveButton(R.string.git_save, (d, w) -> GitService.setIdentity(this,
                        name.getText() == null ? "" : name.getText().toString(),
                        email.getText() == null ? "" : email.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void deleteRepository() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.git_delete_repo)
                .setMessage(R.string.git_delete_repo_confirm)
                .setPositiveButton(R.string.git_delete, (d, w) -> run(monitor -> {
                    GitService.deleteRepository(scId);
                    return true;
                }, r -> refresh()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ diff viewer

    private void showPatch(String path, String patch) {
        if (ProjectGit.BINARY.equals(patch)) {
            SketchwareUtil.toast(getString(R.string.git_binary_file));
            return;
        }
        SpannableStringBuilder sb = new SpannableStringBuilder();
        String body = patch == null || patch.isEmpty() ? getString(R.string.git_no_text_changes) : patch;
        int added = 0;
        int removed = 0;
        for (String line : body.split("\n", -1)) {
            int start = sb.length();
            sb.append(line).append('\n');
            int end = sb.length();
            if (line.startsWith("+++") || line.startsWith("---") || line.startsWith("diff ") || line.startsWith("index ")) {
                sb.setSpan(new ForegroundColorSpan(Color.GRAY), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (line.startsWith("+")) {
                added++;
                sb.setSpan(new BackgroundColorSpan(0x3343A047), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (line.startsWith("-")) {
                removed++;
                sb.setSpan(new BackgroundColorSpan(0x33E53935), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (line.startsWith("@@")) {
                sb.setSpan(new ForegroundColorSpan(0xFF1E88E5), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        TextView t = new TextView(this);
        t.setText(sb);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        t.setTextIsSelectable(true);
        t.setPadding(dp(16), dp(8), dp(16), dp(8));
        HorizontalScrollView h = new HorizontalScrollView(this);
        h.addView(t);
        ScrollView v = new ScrollView(this);
        v.addView(h);
        new MaterialAlertDialogBuilder(this)
                .setTitle(path)
                .setMessage(getString(R.string.git_diff_stats, added, removed))
                .setView(v)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    // ------------------------------------------------------------------ view helpers

    private LinearLayout form() {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        return form;
    }

    private TextInputEditText input(LinearLayout form, String hint, String value, boolean multiLine) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(hint);
        TextInputEditText edit = new TextInputEditText(layout.getContext());
        edit.setText(value);
        if (multiLine) {
            edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
            edit.setMinLines(2);
            edit.setGravity(Gravity.TOP | Gravity.START);
        } else {
            edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            edit.setSingleLine(true);
        }
        layout.addView(edit);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(6);
        form.addView(layout, lp);
        return edit;
    }

    private TextView header(String title) {
        TextView t = text(title, 14, true);
        t.setPadding(dp(4), dp(18), dp(4), dp(6));
        TypedValue color = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.colorPrimary, color, true)) t.setTextColor(color.data);
        return t;
    }

    private TextView text(String s, int sp, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) t.setTypeface(t.getTypeface(), Typeface.BOLD);
        t.setPadding(dp(4), dp(2), dp(4), dp(2));
        return t;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    private LinearLayout.LayoutParams weight() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMarginEnd(dp(6));
        return lp;
    }

    private LinearLayout cardBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(8), dp(6));
        return box;
    }

    private MaterialCardView card(LinearLayout box) {
        MaterialCardView card = new MaterialCardView(this);
        card.addView(box);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        lp.topMargin = dp(4);
        card.setLayoutParams(lp);
        return card;
    }

    private MaterialButton button(String label, Runnable action) {
        MaterialButton b = new MaterialButton(this);
        b.setText(label);
        b.setSingleLine(true);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private MaterialButton textButton(String label, Runnable action) {
        MaterialButton b = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setOnClickListener(v -> action.run());
        return b;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
