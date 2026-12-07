package pro.sketchware.history;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.PopupMenu;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;
import pro.sketchware.activities.github.GitHubActionsBuild;
import pro.sketchware.activities.github.GitHubActivity;
import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.databinding.ActivityProjectHistoryBinding;
import pro.sketchware.databinding.ItemProjectHistoryBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Version history of one project: every Save records a version (deduplicated, see {@link ProjectHistory}).
 * Tap a version to see what changed, long-press two versions to compare them, restore any version,
 * label / pin versions, and optionally mirror every version as a commit on GitHub.
 */
public class ProjectHistoryActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    public static final String EXTRA_NAME = "name";
    public static final String EXTRA_FROM_EDITOR = "from_editor";
    /** Result extra: the project files were replaced, the editor must reload the project. */
    public static final String RESULT_RESTORED = "restored";

    private static final int MENU_COMPARE = 1;
    private static final int MENU_AUTO = 2;
    private static final int MENU_KEEP = 3;
    private static final int MENU_GITHUB = 4;
    private static final int MENU_DELETE_ALL = 5;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<ProjectHistory.Snapshot> versions = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();
    private ActivityProjectHistoryBinding binding;
    private Adapter adapter;
    private String scId;
    private String projectName;
    private boolean fromEditor;
    private int running;

    public static void open(Activity activity, String scId, @Nullable String projectName) {
        activity.startActivity(intent(activity, scId, projectName, false));
    }

    public static Intent intent(Context context, String scId, @Nullable String projectName, boolean fromEditor) {
        return new Intent(context, ProjectHistoryActivity.class)
                .putExtra(EXTRA_SC_ID, scId)
                .putExtra(EXTRA_NAME, projectName)
                .putExtra(EXTRA_FROM_EDITOR, fromEditor);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityProjectHistoryBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        projectName = getIntent().getStringExtra(EXTRA_NAME);
        fromEditor = getIntent().getBooleanExtra(EXTRA_FROM_EDITOR, false);
        if (scId == null) {
            finish();
            return;
        }
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        binding.toolbar.setSubtitle(projectName != null ? projectName : scId);
        buildMenu();

        adapter = new Adapter();
        binding.list.setLayoutManager(new LinearLayoutManager(this));
        binding.list.setAdapter(adapter);
        binding.fab.setOnClickListener(v -> saveNow());
        reload();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        executor.shutdown();
    }

    // ------------------------------------------------------------------ menu

    private void buildMenu() {
        Menu menu = binding.toolbar.getMenu();
        menu.add(Menu.NONE, MENU_COMPARE, Menu.NONE, R.string.history_compare_selected)
                .setIcon(R.drawable.ic_mtrl_history)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
        menu.add(Menu.NONE, MENU_AUTO, Menu.NONE, R.string.history_auto).setCheckable(true)
                .setChecked(ProjectHistory.isAutoEnabled(this));
        menu.add(Menu.NONE, MENU_KEEP, Menu.NONE, R.string.history_keep);
        menu.add(Menu.NONE, MENU_GITHUB, Menu.NONE, R.string.history_github);
        menu.add(Menu.NONE, MENU_DELETE_ALL, Menu.NONE, R.string.history_delete_all);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case MENU_COMPARE -> compareSelected();
                case MENU_AUTO -> {
                    boolean enabled = !item.isChecked();
                    item.setChecked(enabled);
                    ProjectHistory.setAutoEnabled(this, enabled);
                }
                case MENU_KEEP -> askKeepCount();
                case MENU_GITHUB -> showGitHubDialog();
                case MENU_DELETE_ALL -> new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.history_delete_all)
                        .setMessage(R.string.history_delete_all_message)
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .setPositiveButton(R.string.common_word_delete, (d, w) -> background(() -> {
                            ProjectHistory.deleteAll(scId);
                            return null;
                        }, r -> reload()))
                        .show();
                default -> {
                    return false;
                }
            }
            return true;
        });
        updateCompareAction();
    }

    private void updateCompareAction() {
        MenuItem compare = binding.toolbar.getMenu().findItem(MENU_COMPARE);
        if (compare != null) compare.setVisible(selected.size() == 2);
        binding.toolbar.setTitle(selected.isEmpty() ? getString(R.string.history_title)
                : getString(R.string.history_selected, selected.size()));
    }

    private void askKeepCount() {
        EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setText(String.valueOf(ProjectHistory.getKeepCount(this)));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.history_keep)
                .setMessage(R.string.history_keep_message)
                .setView(padded(input))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    try {
                        ProjectHistory.setKeepCount(this, Integer.parseInt(input.getText().toString().trim()));
                    } catch (NumberFormatException ignored) {
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------ data

    private void reload() {
        background(() -> {
            List<ProjectHistory.Snapshot> list = ProjectHistory.list(scId);
            long usage = ProjectHistory.diskUsage(scId);
            return new Object[]{list, usage};
        }, result -> {
            @SuppressWarnings("unchecked")
            List<ProjectHistory.Snapshot> list = (List<ProjectHistory.Snapshot>) result[0];
            versions.clear();
            versions.addAll(list);
            Set<String> ids = new HashSet<>();
            for (ProjectHistory.Snapshot s : list) ids.add(s.id());
            selected.retainAll(ids);
            updateCompareAction();
            adapter.notifyDataSetChanged();
            binding.empty.setVisibility(list.isEmpty() ? View.VISIBLE : View.GONE);
            String sub = (projectName != null ? projectName : scId);
            if (!list.isEmpty()) {
                sub += "  ·  " + getResources().getQuantityString(R.plurals.history_versions, list.size(), list.size())
                        + "  ·  " + Formatter.formatShortFileSize(this, (Long) result[1]);
            }
            binding.toolbar.setSubtitle(sub);
        });
    }

    private void saveNow() {
        EditText input = new EditText(this);
        input.setHint(R.string.history_label_hint);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.history_save_now)
                .setMessage(R.string.history_save_now_message)
                .setView(padded(input))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String label = input.getText().toString().trim();
                    background(() -> {
                        ProjectHistory.Snapshot snap = ProjectHistory.snapshot(this, scId,
                                label.isEmpty() ? null : label, false, label.isEmpty());
                        if (snap == null) return Boolean.FALSE;
                        if (HistoryGitHubSync.getRepo(this, scId) != null) {
                            try {
                                HistoryGitHubSync.push(this, snap, null);
                            } catch (Exception ignored) {
                            }
                        }
                        return Boolean.TRUE;
                    }, created -> {
                        SketchwareUtil.toast(getString(created ? R.string.history_saved : R.string.history_no_changes));
                        reload();
                    });
                })
                .show();
    }

    // ------------------------------------------------------------------ actions

    private void showActions(View anchor, ProjectHistory.Snapshot snap) {
        PopupMenu popup = new PopupMenu(this, anchor);
        Menu m = popup.getMenu();
        m.add(0, 1, 0, R.string.history_show_changes);
        m.add(0, 2, 0, R.string.history_compare_current);
        m.add(0, 3, 0, R.string.common_word_restore);
        m.add(0, 4, 0, R.string.history_label);
        m.add(0, 5, 0, snap.pinned ? R.string.history_unpin : R.string.history_pin);
        if (HistoryGitHubSync.getRepo(this, scId) != null) m.add(0, 6, 0, R.string.history_push);
        m.add(0, 7, 0, R.string.common_word_delete);
        popup.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1 -> showChanges(snap);
                case 2 -> openDiff(snap.id(), HistoryDiffActivity.CURRENT);
                case 3 -> confirmRestore(snap);
                case 4 -> editLabel(snap);
                case 5 -> background(() -> {
                    snap.pinned = !snap.pinned;
                    ProjectHistory.update(snap);
                    return null;
                }, r -> reload());
                case 6 -> pushToGitHub(snap);
                case 7 -> new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.common_word_delete)
                        .setMessage(getString(R.string.history_delete_message, formatTime(snap)))
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .setPositiveButton(R.string.common_word_delete, (d, w) -> background(() -> {
                            ProjectHistory.delete(scId, snap);
                            return null;
                        }, r -> reload()))
                        .show();
                default -> {
                    return false;
                }
            }
            return true;
        });
        popup.show();
    }

    private void showChanges(ProjectHistory.Snapshot snap) {
        int index = versions.indexOf(snap);
        String older = index >= 0 && index + 1 < versions.size() ? versions.get(index + 1).id() : "";
        openDiff(older, snap.id());
    }

    private void openDiff(String olderId, String newerId) {
        startActivity(new Intent(this, HistoryDiffActivity.class)
                .putExtra(HistoryDiffActivity.EXTRA_SC_ID, scId)
                .putExtra(HistoryDiffActivity.EXTRA_OLD, olderId)
                .putExtra(HistoryDiffActivity.EXTRA_NEW, newerId));
    }

    private void compareSelected() {
        if (selected.size() != 2) return;
        List<ProjectHistory.Snapshot> pair = new ArrayList<>();
        for (ProjectHistory.Snapshot s : versions) if (selected.contains(s.id())) pair.add(s);
        if (pair.size() != 2) return;
        // versions are newest first
        openDiff(pair.get(1).id(), pair.get(0).id());
    }

    private void confirmRestore(ProjectHistory.Snapshot snap) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.common_word_restore)
                .setMessage(getString(R.string.history_restore_message, formatTime(snap)))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_restore, (d, w) -> background(() -> {
                    ProjectHistory.restore(this, snap);
                    return null;
                }, r -> {
                    SketchwareUtil.toast(getString(R.string.history_restored));
                    setResult(RESULT_OK, new Intent().putExtra(RESULT_RESTORED, true));
                    if (fromEditor) {
                        finish();
                    } else {
                        reload();
                    }
                }))
                .show();
    }

    private void editLabel(ProjectHistory.Snapshot snap) {
        EditText input = new EditText(this);
        input.setHint(R.string.history_label_hint);
        if (snap.label != null) input.setText(snap.label);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.history_label)
                .setView(padded(input))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_save, (d, w) -> background(() -> {
                    String label = input.getText().toString().trim();
                    snap.label = label.isEmpty() ? null : label;
                    ProjectHistory.update(snap);
                    return null;
                }, r -> reload()))
                .show();
    }

    private void pushToGitHub(ProjectHistory.Snapshot snap) {
        background(() -> HistoryGitHubSync.push(this, snap, null), sha ->
                SketchwareUtil.toast(sha == null ? getString(R.string.history_github_up_to_date)
                        : getString(R.string.history_github_pushed, HistoryGitHubSync.getRepo(this, scId))));
    }

    private void showGitHubDialog() {
        GitHubClient client = GitHubClient.get(this);
        if (!client.isSignedIn()) {
            SketchwareUtil.toast(getString(R.string.build_system_github_sign_in));
            startActivity(new Intent(this, GitHubActivity.class));
            return;
        }
        String linked = HistoryGitHubSync.getRepo(this, scId);
        JSONObject user = client.getCachedUser();
        String login = user == null ? "" : user.optString("login", "");
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("owner/repository");
        String base = GitHubActionsBuild.sanitizeName(projectName != null ? projectName : scId);
        input.setText(linked != null ? linked : (login.isEmpty() ? "" : login + "/") + base + "-history");
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.history_github)
                .setMessage(R.string.history_github_message)
                .setView(padded(input))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.history_github_link, (d, w) -> {
                    String full = input.getText().toString().trim();
                    if (!full.contains("/")) full = login + "/" + full;
                    String repo = full;
                    background(() -> {
                        try {
                            client.getRepo(repo);
                        } catch (GitHubClient.ApiException e) {
                            if (e.code != 404) throw e;
                            String owner = repo.substring(0, repo.indexOf('/'));
                            if (!owner.equalsIgnoreCase(login)) throw e;
                            client.createRepo(repo.substring(repo.indexOf('/') + 1),
                                    "Version history of the Sketchware project " + (projectName != null ? projectName : scId),
                                    true, false);
                        }
                        JSONObject info = client.getRepo(repo);
                        String fullName = info.optString("full_name", repo);
                        HistoryGitHubSync.setRepo(this, scId, fullName, info.optString("default_branch", "main"));
                        ProjectHistory.Snapshot latest = ProjectHistory.latest(scId);
                        if (latest == null) latest = ProjectHistory.snapshot(this, scId, null, false, false);
                        if (latest != null) HistoryGitHubSync.push(this, latest, null);
                        return fullName;
                    }, fullName -> {
                        SketchwareUtil.toast(getString(R.string.history_github_pushed, fullName));
                        reload();
                    });
                });
        if (linked != null) {
            builder.setNeutralButton(R.string.history_github_unlink, (d, w) -> {
                HistoryGitHubSync.setRepo(this, scId, null, null);
                reload();
            });
        }
        builder.show();
    }

    // ------------------------------------------------------------------ helpers

    private interface Work<T> {
        T run() throws Exception;
    }

    private interface Done<T> {
        void accept(T value);
    }

    private <T> void background(Work<T> work, Done<T> done) {
        running++;
        binding.progress.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            try {
                T value = work.run();
                runOnUiThread(() -> {
                    finishWork();
                    if (!isFinishing() && !isDestroyed()) done.accept(value);
                });
            } catch (Throwable e) {
                runOnUiThread(() -> {
                    finishWork();
                    if (isFinishing() || isDestroyed()) return;
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.history_title)
                            .setMessage(String.valueOf(e.getMessage() != null ? e.getMessage() : e))
                            .setPositiveButton(R.string.common_word_dismiss, null)
                            .show();
                });
            }
        });
    }

    private void finishWork() {
        running = Math.max(0, running - 1);
        if (running == 0) binding.progress.setVisibility(View.GONE);
    }

    private View padded(View view) {
        FrameLayout frame = new FrameLayout(this);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        frame.setPadding(pad, pad / 2, pad, 0);
        frame.addView(view, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return frame;
    }

    private String formatTime(ProjectHistory.Snapshot snap) {
        return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(snap.time));
    }

    // ------------------------------------------------------------------ list

    private class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        class Holder extends RecyclerView.ViewHolder {
            final ItemProjectHistoryBinding b;

            Holder(ItemProjectHistoryBinding b) {
                super(b.getRoot());
                this.b = b;
            }
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ItemProjectHistoryBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            ProjectHistory.Snapshot snap = versions.get(position);
            ProjectHistory.Snapshot older = position + 1 < versions.size() ? versions.get(position + 1) : null;
            ItemProjectHistoryBinding b = holder.b;
            Context ctx = b.getRoot().getContext();
            String relative = DateUtils.getRelativeTimeSpanString(snap.time, System.currentTimeMillis(),
                    DateUtils.MINUTE_IN_MILLIS).toString();
            b.title.setText(formatTime(snap) + "  ·  " + relative);
            boolean hasLabel = snap.label != null && !snap.label.isEmpty();
            b.label.setVisibility(hasLabel ? View.VISIBLE : View.GONE);
            b.label.setText(hasLabel ? snap.label : "");
            b.pinned.setVisibility(snap.pinned ? View.VISIBLE : View.GONE);

            Map<String, ProjectHistory.Change> changes = ProjectHistory.compare(older, snap);
            int added = 0, removed = 0, modified = 0;
            StringBuilder names = new StringBuilder();
            for (Map.Entry<String, ProjectHistory.Change> e : changes.entrySet()) {
                switch (e.getValue()) {
                    case ADDED -> added++;
                    case REMOVED -> removed++;
                    default -> modified++;
                }
                if (names.length() < 80) {
                    if (names.length() > 0) names.append(", ");
                    names.append(ProjectHistory.displayName(e.getKey()));
                }
            }
            StringBuilder summary = new StringBuilder();
            summary.append(ctx.getResources().getQuantityString(R.plurals.history_files, snap.files.size(), snap.files.size()))
                    .append(" · ").append(Formatter.formatShortFileSize(ctx, snap.totalSize()));
            if (older == null) {
                summary.append("\n").append(ctx.getString(R.string.history_first_version));
            } else if (changes.isEmpty()) {
                summary.append("\n").append(ctx.getString(R.string.history_no_changes));
            } else {
                summary.append("\n");
                if (modified > 0) summary.append("~").append(modified).append(' ');
                if (added > 0) summary.append("+").append(added).append(' ');
                if (removed > 0) summary.append("−").append(removed).append(' ');
                summary.append(" ").append(names);
            }
            if (!snap.auto) summary.append("\n").append(ctx.getString(R.string.history_manual));
            b.summary.setText(summary);

            b.getRoot().setChecked(selected.contains(snap.id()));
            b.getRoot().setOnClickListener(v -> {
                if (!selected.isEmpty()) {
                    toggle(snap, holder);
                } else {
                    showChanges(snap);
                }
            });
            b.getRoot().setOnLongClickListener(v -> {
                toggle(snap, holder);
                return true;
            });
            b.more.setOnClickListener(v -> showActions(v, snap));
        }

        private void toggle(ProjectHistory.Snapshot snap, Holder holder) {
            if (!selected.remove(snap.id())) {
                if (selected.size() >= 2) {
                    SketchwareUtil.toast(getString(R.string.history_select_two));
                    return;
                }
                selected.add(snap.id());
            }
            int pos = holder.getBindingAdapterPosition();
            if (pos != RecyclerView.NO_POSITION) notifyItemChanged(pos);
            updateCompareAction();
        }

        @Override
        public int getItemCount() {
            return versions.size();
        }
    }
}
