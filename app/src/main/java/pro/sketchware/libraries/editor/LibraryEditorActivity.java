package pro.sketchware.libraries.editor;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import mod.hey.studios.code.SrcCodeEditor;
import pro.sketchware.R;
import pro.sketchware.databinding.ActivityLibraryEditorBinding;
import pro.sketchware.databinding.ItemFileManagerBinding;
import pro.sketchware.utility.EdgeInsets;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: base of the JAR / DEX / SO editors — an expandable tree list with search, a Save button at the
 * top that appears when there are unapplied changes, the "modify current file / create new file" sheet, and a
 * helper that opens text in {@link SrcCodeEditor} and calls back when the user comes back.
 */
public abstract class LibraryEditorActivity extends BaseAppCompatActivity {

    /** String extra: absolute path of the file to edit. */
    public static final String EXTRA_PATH = "path";

    private static final int MENU_SAVE = 1;

    /** A row of the tree. */
    protected static final class Node {
        public String title;
        @Nullable
        public String subtitle;
        @DrawableRes
        public int icon;
        /** icon while expanded, 0 = same as {@link #icon} */
        @DrawableRes
        public int expandedIcon;
        public boolean expandable;
        public boolean expanded;
        @Nullable
        public List<Node> children;
        @Nullable
        public Object tag;

        public Node(String title, @Nullable String subtitle, @DrawableRes int icon, boolean expandable, @Nullable Object tag) {
            this.title = title;
            this.subtitle = subtitle;
            this.icon = icon;
            this.expandable = expandable;
            this.tag = tag;
        }
    }

    private record Row(Node node, int depth) {
    }

    protected ActivityLibraryEditorBinding binding;
    protected File file;
    protected final ExecutorService executor = Executors.newSingleThreadExecutor();
    protected final Handler handler = new Handler(Looper.getMainLooper());
    protected List<Node> roots = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final TreeAdapter adapter = new TreeAdapter();
    private String query = "";
    private Runnable pendingSearch;
    private Runnable editorReturn;
    private MenuItem saveItem;
    private boolean busy;

    private final ActivityResultLauncher<Intent> editorLauncher = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                Runnable callback = editorReturn;
                editorReturn = null;
                if (callback != null) callback.run();
            });

    // ------------------------------------------------------------------ subclass API

    /** Background thread: open {@link #file} and return the top level rows. */
    protected abstract List<Node> loadFile() throws Exception;

    /** Main thread: children of an expandable node (called once, the first time it's expanded). */
    protected List<Node> loadChildren(Node node) {
        return new ArrayList<>();
    }

    /** Main thread: tap on a row that can't be expanded. */
    protected abstract void onLeafClick(Node node);

    /** Main thread: long press on any row. */
    protected void onNodeLongClick(Node node) {
    }

    protected abstract boolean hasUnsavedChanges();

    /** Background thread: write the edited file to {@code output} (may be {@link #file}). */
    protected abstract void saveTo(File output) throws Exception;

    /** Main thread: forget unapplied changes. */
    protected abstract void discardChanges();

    /** Text under the toolbar. */
    protected abstract String infoText();

    // ------------------------------------------------------------------ lifecycle

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = ActivityLibraryEditorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        EdgeInsets.apply(binding.appBarLayout, binding.list, null);

        String path = getIntent().getStringExtra(EXTRA_PATH);
        if (path == null) {
            finish();
            return;
        }
        file = new File(path);
        binding.toolbar.setTitle(file.getName());
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        Menu menu = binding.toolbar.getMenu();
        saveItem = menu.add(Menu.NONE, MENU_SAVE, Menu.NONE, R.string.t94_save);
        saveItem.setIcon(R.drawable.ic_mtrl_save);
        saveItem.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS | MenuItem.SHOW_AS_ACTION_WITH_TEXT);
        saveItem.setVisible(false);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == MENU_SAVE) {
                showSaveSheet(null);
                return true;
            }
            return false;
        });

        binding.list.setLayoutManager(new LinearLayoutManager(this));
        binding.list.setAdapter(adapter);
        binding.searchInput.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                if (pendingSearch != null) handler.removeCallbacks(pendingSearch);
                pendingSearch = LibraryEditorActivity.this::refresh;
                handler.postDelayed(pendingSearch, 250);
            }
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (!query.isEmpty()) {
                    binding.searchInput.setText("");
                    return;
                }
                if (hasUnsavedChanges() && !busy) {
                    new MaterialAlertDialogBuilder(LibraryEditorActivity.this)
                            .setTitle(R.string.t94_unsaved_title)
                            .setMessage(R.string.t94_unsaved_message)
                            .setPositiveButton(R.string.t94_save, (d, w) -> showSaveSheet(LibraryEditorActivity.this::finish))
                            .setNegativeButton(R.string.t94_discard, (d, w) -> {
                                discardChanges();
                                finish();
                            })
                            .setNeutralButton(R.string.common_word_cancel, null)
                            .show();
                    return;
                }
                setEnabled(false);
                getOnBackPressedDispatcher().onBackPressed();
            }
        });

        reload();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
    }

    // ------------------------------------------------------------------ loading / tree

    /** Reopens {@link #file} in the background and shows its rows. */
    protected void reload() {
        setBusy(true);
        executor.execute(() -> {
            try {
                List<Node> loaded = loadFile();
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    roots = loaded;
                    setBusy(false);
                    refresh();
                });
            } catch (Throwable e) {
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setBusy(false);
                    roots = new ArrayList<>();
                    refresh();
                    binding.info.setText(getString(R.string.t94_load_failed, message(e)));
                });
            }
        });
    }

    protected static String message(Throwable e) {
        String m = e.getMessage();
        return m == null || m.isEmpty() ? e.getClass().getSimpleName() : m;
    }

    protected void setBusy(boolean value) {
        busy = value;
        binding.progress.setVisibility(value ? View.VISIBLE : View.GONE);
    }

    private List<Node> children(Node node) {
        if (node.children == null) node.children = loadChildren(node);
        return node.children;
    }

    /** Rebuilds the visible rows (keeps expansion), updates the info line and the Save button. */
    protected void refresh() {
        rows.clear();
        if (query.isEmpty()) {
            flatten(roots, 0);
        } else {
            List<Node> matches = new ArrayList<>();
            collectMatches(roots, matches, 0);
            flatten(matches, 0);
        }
        adapter.notifyDataSetChanged();
        binding.emptyView.setVisibility(rows.isEmpty() && !busy ? View.VISIBLE : View.GONE);
        binding.info.setText(infoText());
        updateSaveButton();
    }

    private void flatten(List<Node> nodes, int depth) {
        for (Node node : nodes) {
            rows.add(new Row(node, depth));
            if (node.expandable && node.expanded) flatten(children(node), depth + 1);
        }
    }

    private void collectMatches(List<Node> nodes, List<Node> out, int depth) {
        if (depth > 12 || out.size() > 2000) return;
        for (Node node : nodes) {
            if (node.title.toLowerCase(Locale.ROOT).contains(query)
                    || node.subtitle != null && node.subtitle.toLowerCase(Locale.ROOT).contains(query)) {
                out.add(node);
            } else if (node.expandable && searchInsideChildren()) {
                collectMatches(children(node), out, depth + 1);
            }
        }
    }

    /** Whether search also looks at rows inside closed nodes. */
    protected boolean searchInsideChildren() {
        return true;
    }

    protected void updateSaveButton() {
        if (saveItem != null) saveItem.setVisible(hasUnsavedChanges());
    }

    // ------------------------------------------------------------------ save sheet

    /**
     * "Modify current file" / "Create new file" sheet. {@code afterSave} runs on the main thread after a successful
     * save (e.g. finish()).
     */
    protected void showSaveSheet(@Nullable Runnable afterSave) {
        new OptionsBottomSheet(this)
                .setTitle(getString(R.string.t94_save_title))
                .setSubtitle(file.getName())
                .addOption(R.drawable.ic_mtrl_save, getString(R.string.t94_save_current),
                        getString(R.string.t94_save_current_desc, file.getName()), () -> save(file, afterSave))
                .addOption(R.drawable.ic_mtrl_add, getString(R.string.t94_save_new), getString(R.string.t94_save_new_desc),
                        () -> OptionsBottomSheet.showTextInputDialog(this, getString(R.string.t94_save_new),
                                getString(R.string.t94_new_file_name), suggestedCopyName(), false, text -> {
                                    String name = text.trim();
                                    if (name.isEmpty() || name.contains("/") || name.equals(".") || name.equals("..")) {
                                        return getString(R.string.t94_name_invalid);
                                    }
                                    File target = new File(file.getParentFile(), name);
                                    if (target.exists()) return getString(R.string.t94_name_exists);
                                    save(target, afterSave);
                                    return null;
                                }))
                .show();
    }

    private String suggestedCopyName() {
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        String ext = dot > 0 ? name.substring(dot) : "";
        String candidate = base + "_edited" + ext;
        int n = 2;
        while (new File(file.getParentFile(), candidate).exists()) candidate = base + "_edited" + n++ + ext;
        return candidate;
    }

    private void save(File output, @Nullable Runnable afterSave) {
        setBusy(true);
        executor.execute(() -> {
            try {
                saveTo(output);
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setBusy(false);
                    file = output;
                    binding.toolbar.setTitle(file.getName());
                    SketchwareUtil.toast(getString(R.string.t94_saved_to, output.getName()));
                    if (afterSave != null) {
                        afterSave.run();
                    } else {
                        reload();
                    }
                });
            } catch (Throwable e) {
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setBusy(false);
                    showError(getString(R.string.t94_save_failed, ""), message(e));
                });
            }
        });
    }

    protected void showError(String title, String text) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setMessage(text.length() > 4000 ? text.substring(0, 4000) + "…" : text)
                .setPositiveButton(R.string.common_word_ok, null)
                .show();
    }

    // ------------------------------------------------------------------ code editor

    /**
     * Opens {@code textFile} in the code editor (Undo / Redo / Save). {@code onReturn} gets the file's text when the
     * user comes back (main thread).
     */
    protected void openInEditor(File textFile, String title, TextReturn onReturn) {
        editorReturn = () -> onReturn.onText(FileUtil.readFile(textFile.getAbsolutePath()));
        Intent intent = new Intent(this, SrcCodeEditor.class);
        intent.putExtra("title", title);
        intent.putExtra("content", textFile.getAbsolutePath());
        editorLauncher.launch(intent);
    }

    protected interface TextReturn {
        void onText(String text);
    }

    /** Runs {@code work} in the background, then {@code done} with its result on the main thread (errors → dialog). */
    protected <T> void background(Work<T> work, Done<T> done) {
        setBusy(true);
        executor.execute(() -> {
            try {
                T result = work.run();
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setBusy(false);
                    done.done(result);
                });
            } catch (Throwable e) {
                handler.post(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    setBusy(false);
                    showError(file.getName(), message(e));
                });
            }
        });
    }

    protected interface Work<T> {
        T run() throws Exception;
    }

    protected interface Done<T> {
        void done(T result);
    }

    protected int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // ------------------------------------------------------------------ adapter

    private class TreeAdapter extends RecyclerView.Adapter<TreeAdapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ItemFileManagerBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Row row = rows.get(position);
            Node node = row.node();
            ItemFileManagerBinding b = holder.binding;
            b.getRoot().setPaddingRelative(dp(16) + dp(18) * row.depth(), b.getRoot().getPaddingTop(),
                    b.getRoot().getPaddingEnd(), b.getRoot().getPaddingBottom());
            b.icon.setImageResource(node.expandable && node.expanded && node.expandedIcon != 0 ? node.expandedIcon : node.icon);
            b.name.setText(node.title);
            b.name.setSingleLine(node.expandable || node.subtitle == null || node.subtitle.length() < 80);
            b.info.setVisibility(node.subtitle == null || node.subtitle.isEmpty() ? View.GONE : View.VISIBLE);
            b.info.setText(node.subtitle);
            b.info.setSingleLine(node.expandable);
            b.info.setMaxLines(node.expandable ? 1 : 4);
            b.getRoot().setOnClickListener(v -> {
                if (busy) return;
                if (node.expandable) {
                    node.expanded = !node.expanded;
                    refresh();
                } else {
                    onLeafClick(node);
                }
            });
            b.getRoot().setOnLongClickListener(v -> {
                if (busy) return true;
                onNodeLongClick(node);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final ItemFileManagerBinding binding;

            Holder(ItemFileManagerBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
