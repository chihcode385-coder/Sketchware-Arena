package pro.sketchware.inspector;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.tabs.TabLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import pro.sketchware.R;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Layout Inspector (like Android Studio's): the screen on display in the running debug app — its views as a tree,
 * on the picture (2D) or as layers (3D), with the attributes of the selected view. Some attributes can be changed
 * while the app runs (not saved in the project).
 */
public class LayoutInspectorActivity extends AppCompatActivity {

    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_PACKAGE = "package";
    private static final String EXTRA_LAYOUTS = "layouts";
    private static final String EXTRA_SYSTEM = "system";
    /** Dev Tools: a screen of any app, read by the assistant (handed over in memory: it holds a screenshot). */
    @Nullable
    private static LayoutInspector.Snapshot systemSnapshot;
    /** Inspecting any app of the phone (Dev Tools) instead of the project's debug build: read-only, no capture. */
    private boolean system;
    private static final int MENU_CAPTURE = 1;
    private static final int MENU_3D = 2;
    private static final int MENU_LIVE = 3;
    private static final int MENU_BOUNDS = 4;
    private static final int MENU_OPEN_APP = 5;
    private static final int MENU_IN_APP = 6;
    private static final int MENU_MEASURE = 7;
    private static final long LIVE_INTERVAL = 1500;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Set<Integer> collapsed = new HashSet<>();
    private String scId;
    private String packageName;
    @Nullable
    private String layoutsDir;
    private MaterialToolbar toolbar;
    private TextView status;
    private MaterialButton openApp;
    private LinearProgressIndicator progress;
    private InspectorScreenView screen;
    private TabLayout tabs;
    private RecyclerView list;
    /** Code Inspector: the "Code" tab */
    private CodeInspectorPanel codePanel;
    private final TreeAdapter treeAdapter = new TreeAdapter();
    private final AttributesAdapter attributesAdapter = new AttributesAdapter();
    @Nullable
    private LayoutInspector.Snapshot snapshot;
    @Nullable
    private LayoutInspector.Node selected;
    private boolean busy;
    private boolean live;
    private boolean resumed;
    private final Runnable liveTick = new Runnable() {
        @Override
        public void run() {
            if (live && resumed && !busy) capture(0, null, null);
            if (live) handler.postDelayed(this, LIVE_INTERVAL);
        }
    };

    public static Intent intent(Context context, String scId, String packageName, @Nullable String layoutsDir) {
        Intent intent = new Intent(context, LayoutInspectorActivity.class);
        intent.putExtra(EXTRA_SC_ID, scId);
        intent.putExtra(EXTRA_PACKAGE, packageName);
        intent.putExtra(EXTRA_LAYOUTS, layoutsDir);
        return intent;
    }

    /** Dev Tools → Layout Inspector of the whole phone: shows a snapshot of any app's screen. */
    public static Intent systemIntent(Context context, LayoutInspector.Snapshot snapshot) {
        systemSnapshot = snapshot;
        Intent intent = new Intent(context, LayoutInspectorActivity.class);
        intent.putExtra(EXTRA_SYSTEM, true);
        // its own task: back returns to the inspected app
        intent.setData(android.net.Uri.parse("sketchware-inspector://phone"));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NEW_DOCUMENT);
        return intent;
    }

    private void showSystemSnapshot() {
        LayoutInspector.Snapshot result = systemSnapshot;
        systemSnapshot = null;
        if (result == null) {
            if (snapshot == null) showStatus(getString(R.string.devtools_inspector_empty), false);
            return;
        }
        snapshot = result;
        selected = null;
        collapsed.clear();
        screen.setSnapshot(result);
        String activity = result.activity;
        int slash = activity.indexOf('/');
        packageName = slash > 0 ? activity.substring(0, slash) : activity;
        String cls = slash > 0 ? activity.substring(slash + 1) : "";
        toolbar.setSubtitle(cls.isEmpty() ? packageName : packageName + " · " + cls.substring(cls.lastIndexOf('.') + 1));
        showStatus(getString(R.string.inspector_status, result.all.size(), result.roots.size())
                + (result.truncated ? " " + getString(R.string.inspector_truncated) : "")
                + (result.picture == null ? "\n" + getString(R.string.devtools_no_screenshot) : ""), false);
        select(null, true);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (system) showSystemSnapshot();
    }

    private int dp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        packageName = getIntent().getStringExtra(EXTRA_PACKAGE);
        layoutsDir = getIntent().getStringExtra(EXTRA_LAYOUTS);
        system = getIntent().getBooleanExtra(EXTRA_SYSTEM, false);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.inspector_title);
        toolbar.setSubtitle(packageName);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar);
        setSupportActionBar(toolbar);

        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(16), dp(4), dp(8), dp(4));
        status = new TextView(this);
        status.setTextSize(13);
        statusRow.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        openApp = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        openApp.setText(R.string.inspector_open_app);
        openApp.setOnClickListener(v -> openApp());
        statusRow.addView(openApp);
        root.addView(statusRow);

        screen = new InspectorScreenView(this);
        screen.setBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainer, 0xFFEEEEEE));
        screen.setListener(node -> select(node, false));
        root.addView(screen, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1.1f));

        tabs = new TabLayout(this);
        tabs.addTab(tabs.newTab().setText(R.string.inspector_components));
        tabs.addTab(tabs.newTab().setText(R.string.inspector_attributes));
        tabs.addTab(tabs.newTab().setText(R.string.code_inspector_tab));
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                boolean code = tab.getPosition() == 2;
                list.setVisibility(code ? View.GONE : View.VISIBLE);
                codePanel.setVisible(code);
                if (code) return;
                list.setAdapter(tab.getPosition() == 0 ? treeAdapter : attributesAdapter);
                if (tab.getPosition() == 0) scrollToSelected();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });
        root.addView(tabs);

        list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(treeAdapter);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        codePanel = new CodeInspectorPanel(this, scId, packageName, system);
        root.addView(codePanel.view(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);

        if (system) {
            toolbar.setTitle(R.string.devtools_inspector_title);
            showSystemSnapshot();
        } else {
            showStatus(getString(R.string.inspector_hint), true);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        codePanel.onResume();
        // back from the app: show the screen that is open there now
        if (!busy && !system) capture(0, null, null);
    }

    @Override
    protected void onPause() {
        resumed = false;
        codePanel.onPause();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        live = false;
        handler.removeCallbacksAndMessages(null);
        if (codePanel != null) codePanel.destroy();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        if (system) {
            menu.add(Menu.NONE, MENU_CAPTURE, Menu.NONE, R.string.devtools_inspect_again)
                    .setIcon(R.drawable.ic_mtrl_refresh)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            menu.add(Menu.NONE, MENU_MEASURE, Menu.NONE, R.string.devtools_measure_title)
                    .setIcon(R.drawable.ic_mtrl_pick_color)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
            menu.add(Menu.NONE, MENU_3D, Menu.NONE, R.string.inspector_3d).setCheckable(true).setChecked(screen.isThreeD());
            menu.add(Menu.NONE, MENU_BOUNDS, Menu.NONE, R.string.inspector_bounds).setCheckable(true).setChecked(true);
            return true;
        }
        menu.add(Menu.NONE, MENU_CAPTURE, Menu.NONE, R.string.inspector_capture)
                .setIcon(R.drawable.ic_mtrl_refresh)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, MENU_3D, Menu.NONE, R.string.inspector_3d).setCheckable(true).setChecked(screen.isThreeD());
        menu.add(Menu.NONE, MENU_LIVE, Menu.NONE, R.string.inspector_live).setCheckable(true).setChecked(live);
        menu.add(Menu.NONE, MENU_BOUNDS, Menu.NONE, R.string.inspector_bounds).setCheckable(true).setChecked(true);
        menu.add(Menu.NONE, MENU_OPEN_APP, Menu.NONE, R.string.inspector_open_app);
        menu.add(Menu.NONE, MENU_IN_APP, Menu.NONE, R.string.inspector_in_app).setCheckable(true)
                .setChecked(LayoutInspector.isInAppEnabled(this, scId));
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        switch (item.getItemId()) {
            case MENU_CAPTURE -> {
                if (system) {
                    // back to the app, then read its screen again
                    moveTaskToBack(true);
                    handler.postDelayed(() -> {
                        if (pro.sketchware.devtools.InspectorAccessibilityService.inspect(null)) return;
                        if (!pro.sketchware.devtools.AssistInspectorService.inspect()) {
                            SketchwareUtil.toastError(getString(R.string.devtools_assistant_not_ready));
                        }
                    }, 700);
                    return true;
                }
                capture(0, null, null);
                return true;
            }
            case MENU_MEASURE -> {
                if (snapshot != null) startActivity(pro.sketchware.devtools.MeasureActivity.intent(this, snapshot, false));
                return true;
            }
            case MENU_3D -> {
                item.setChecked(!item.isChecked());
                screen.setThreeD(item.isChecked());
                return true;
            }
            case MENU_LIVE -> {
                item.setChecked(!item.isChecked());
                live = item.isChecked();
                handler.removeCallbacks(liveTick);
                if (live) {
                    handler.post(liveTick);
                    SketchwareUtil.toast(getString(R.string.inspector_live_hint));
                }
                return true;
            }
            case MENU_BOUNDS -> {
                item.setChecked(!item.isChecked());
                screen.setShowBounds(item.isChecked());
                return true;
            }
            case MENU_OPEN_APP -> {
                openApp();
                return true;
            }
            case MENU_IN_APP -> {
                item.setChecked(!item.isChecked());
                LayoutInspector.setInAppEnabled(this, scId, item.isChecked());
                SketchwareUtil.toast(getString(item.isChecked() ? R.string.inspector_in_app_on : R.string.inspector_in_app_off));
                // the running app changes right away; the next build keeps the choice
                capture(0, LayoutInspector.IN_APP_PROPERTY, String.valueOf(item.isChecked()));
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    private void openApp() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) {
            SketchwareUtil.toastError(getString(R.string.inspector_not_installed));
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(launch);
    }

    // ------------------------------------------------------------------ snapshots

    private void showStatus(String text, boolean showOpenApp) {
        status.setText(text);
        openApp.setVisibility(showOpenApp ? View.VISIBLE : View.GONE);
    }

    private void capture(int view, @Nullable String property, @Nullable String value) {
        if (busy || system) return;
        busy = true;
        progress.setVisibility(View.VISIBLE);
        LayoutInspector.capture(this, packageName, view, property, value, new LayoutInspector.Callback() {
            @Override
            public void onSnapshot(LayoutInspector.Snapshot result, @Nullable String message) {
                busy = false;
                if (isFinishing() || isDestroyed()) return;
                progress.setVisibility(View.INVISIBLE);
                int keep = selected != null ? selected.hash : 0;
                snapshot = result;
                screen.setSnapshot(result);
                String activity = result.activity;
                int dot = activity.lastIndexOf('.');
                toolbar.setSubtitle(dot >= 0 ? activity.substring(dot + 1) : activity);
                showStatus(getString(R.string.inspector_status, result.all.size(), result.roots.size())
                        + (result.truncated ? " " + getString(R.string.inspector_truncated) : ""), false);
                LayoutInspector.Node again = keep != 0 ? result.find(keep) : null;
                select(again, true);
                if (message != null) SketchwareUtil.toastError(message);
            }

            @Override
            public void onError(@Nullable String message, boolean noScreen, boolean noAgent) {
                busy = false;
                if (isFinishing() || isDestroyed()) return;
                progress.setVisibility(View.INVISIBLE);
                if (noAgent) {
                    showStatus(getString(R.string.inspector_no_agent), true);
                } else if (noScreen) {
                    showStatus(getString(R.string.inspector_no_screen), true);
                } else {
                    showStatus(getString(R.string.inspector_error, message), true);
                }
                if (live && (noAgent || noScreen)) {
                    live = false;
                    invalidateOptionsMenu();
                }
            }
        });
    }

    private void select(@Nullable LayoutInspector.Node node, boolean fromCode) {
        selected = node;
        screen.select(node, false);
        // the path to it is opened in the tree
        for (LayoutInspector.Node p = node == null ? null : node.parent; p != null; p = p.parent) collapsed.remove(p.hash);
        treeAdapter.rebuild();
        attributesAdapter.rebuild();
        codePanel.update(snapshot, node);
        if (!fromCode && node != null && tabs.getSelectedTabPosition() == 0) scrollToSelected();
    }

    private void scrollToSelected() {
        int index = treeAdapter.rows.indexOf(selected);
        if (index >= 0) list.scrollToPosition(index);
    }

    // ------------------------------------------------------------------ editing

    private void edit(String[] row) {
        if (selected == null) return;
        String property = row[3];
        String current = row[2];
        int hash = selected.hash;
        if (property.equals("visibility")) {
            String[] values = {"visible", "invisible", "gone"};
            int checked = current.startsWith("g") ? 2 : current.startsWith("i") ? 1 : 0;
            new MaterialAlertDialogBuilder(this)
                    .setTitle(row[1])
                    .setSingleChoiceItems(values, checked, (d, which) -> {
                        d.dismiss();
                        capture(hash, property, values[which]);
                    })
                    .show();
            return;
        }
        if (property.equals("enabled") || property.equals("checked")) {
            String[] values = {"true", "false"};
            new MaterialAlertDialogBuilder(this)
                    .setTitle(row[1])
                    .setSingleChoiceItems(values, "true".equals(current) ? 0 : 1, (d, which) -> {
                        d.dismiss();
                        capture(hash, property, values[which]);
                    })
                    .show();
            return;
        }
        EditText input = new EditText(this);
        input.setText(current);
        input.setSelectAllOnFocus(true);
        if (!property.equals("text") && !property.equals("hint")) input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        FrameLayout box = new FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input);
        new MaterialAlertDialogBuilder(this)
                .setTitle(row[1])
                .setMessage(hintFor(property))
                .setView(box)
                .setPositiveButton(R.string.inspector_apply, (d, w) -> capture(hash, property, input.getText().toString()))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
        input.requestFocus();
    }

    private String hintFor(String property) {
        return switch (property) {
            case "padding", "margin" -> getString(R.string.inspector_hint_sides);
            case "width", "height" -> getString(R.string.inspector_hint_size);
            case "textColor", "backgroundColor" -> getString(R.string.inspector_hint_color);
            case "textSize" -> getString(R.string.inspector_hint_sp);
            case "translationX", "translationY", "elevation" -> getString(R.string.inspector_hint_dp);
            default -> getString(R.string.inspector_hint_temporary);
        };
    }

    // ------------------------------------------------------------------ sources

    /** layout file and 1-based line declaring {@code @+id/<id>}, from the last build */
    @Nullable
    private Object[] findInLayouts(String id) {
        if (layoutsDir == null) return null;
        File[] files = new File(layoutsDir).listFiles();
        if (files == null) return null;
        String needle = "@+id/" + id + "\"";
        for (File file : files) {
            if (!file.getName().endsWith(".xml")) continue;
            String text = FileUtil.readFile(file.getAbsolutePath());
            int at = text.indexOf(needle);
            if (at < 0) continue;
            int line = 1;
            for (int i = 0; i < at; i++) if (text.charAt(i) == '\n') line++;
            return new Object[]{file.getName(), line};
        }
        return null;
    }

    private void openSource(String fileName, int line) {
        Intent intent = new Intent(this, com.besome.sketch.common.SrcViewerActivity.class);
        intent.putExtra("sc_id", scId);
        intent.putExtra("current", fileName);
        intent.putExtra(com.besome.sketch.common.SrcViewerActivity.EXTRA_LINE, line);
        startActivity(intent);
    }

    // ------------------------------------------------------------------ lists

    private TextView text(float size, boolean bold) {
        TextView view = new TextView(this);
        view.setTextSize(size);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final TextView title;
        final TextView subtitle;

        Holder(LinearLayout view, TextView title, TextView subtitle) {
            super(view);
            this.title = title;
            this.subtitle = subtitle;
        }
    }

    private Holder holder() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        row.setForeground(getDrawable(ripple.resourceId));
        TextView title = text(14, false);
        TextView subtitle = text(12, false);
        subtitle.setAlpha(0.7f);
        row.addView(title);
        row.addView(subtitle);
        return new Holder(row, title, subtitle);
    }

    private final class TreeAdapter extends RecyclerView.Adapter<Holder> {
        final List<LayoutInspector.Node> rows = new ArrayList<>();

        void rebuild() {
            rows.clear();
            if (snapshot != null) for (LayoutInspector.Node root : snapshot.roots) add(root);
            notifyDataSetChanged();
        }

        private void add(LayoutInspector.Node node) {
            rows.add(node);
            if (collapsed.contains(node.hash)) return;
            for (LayoutInspector.Node child : node.children) add(child);
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return holder();
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            LayoutInspector.Node node = rows.get(position);
            int indent = dp(8) + Math.min(node.depth, 14) * dp(12);
            holder.itemView.setPadding(indent, dp(6), dp(12), dp(6));
            String arrow = node.children.isEmpty() ? "   " : collapsed.contains(node.hash) ? "▸ " : "▾ ";
            holder.title.setText(arrow + node.simpleName() + (node.id != null ? "  #" + node.id : ""));
            holder.title.setTypeface(node == selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            String detail = node.windowTitle != null && node.parent == null ? node.windowTitle
                    : node.text != null ? "\"" + node.text + "\"" : null;
            if (!node.shown) detail = (detail == null ? "" : detail + " · ")
                    + (node.visibility == View.GONE ? "gone" : node.visibility == View.INVISIBLE ? "invisible" : "hidden");
            holder.subtitle.setVisibility(detail == null ? View.GONE : View.VISIBLE);
            holder.subtitle.setText(detail == null ? "" : "      " + detail);
            holder.itemView.setAlpha(node.shown ? 1f : 0.5f);
            holder.itemView.setBackgroundColor(node == selected ? MaterialColors.getColor(holder.itemView,
                    com.google.android.material.R.attr.colorSecondaryContainer) : 0);
            holder.itemView.setOnClickListener(v -> {
                if (node == selected && !node.children.isEmpty()) {
                    if (!collapsed.remove(node.hash)) collapsed.add(node.hash);
                    rebuild();
                    return;
                }
                selected = node;
                screen.select(node, false);
                rebuild();
                attributesAdapter.rebuild();
                codePanel.update(snapshot, node);
            });
            holder.itemView.setOnLongClickListener(v -> {
                if (node.children.isEmpty()) return false;
                if (!collapsed.remove(node.hash)) collapsed.add(node.hash);
                rebuild();
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }
    }

    /** rows: String[]{group header} or String[]{group, name, value, editable} or action rows */
    private final class AttributesAdapter extends RecyclerView.Adapter<Holder> {
        final List<Object> rows = new ArrayList<>();

        void rebuild() {
            rows.clear();
            if (selected != null) {
                rows.add(new String[]{selected.simpleName() + (selected.id != null ? "  #" + selected.id : "")});
                if (selected.id != null && !selected.compose) {
                    Object[] found = findInLayouts(selected.id);
                    if (found != null) {
                        rows.add(new Action(getString(R.string.inspector_show_in_layout, found[0], found[1]),
                                () -> openSource((String) found[0], (Integer) found[1])));
                    }
                }
                if (!system && selected.id != null && !selected.compose) {
                    rows.add(new Action(getString(R.string.code_inspector_show_blocks), () -> {
                        TabLayout.Tab code = tabs.getTabAt(2);
                        if (code != null) code.select();
                    }));
                }
                if (!system && snapshot != null && !snapshot.activity.isEmpty()) {
                    String activity = snapshot.activity.substring(snapshot.activity.lastIndexOf('.') + 1);
                    rows.add(new Action(getString(R.string.inspector_show_activity, activity),
                            () -> openSource(activity + ".java", 0)));
                }
                if (selected.parent != null) {
                    LayoutInspector.Node parent = selected.parent;
                    rows.add(new Action(getString(R.string.inspector_select_parent, parent.simpleName()),
                            () -> select(parent, false)));
                }
                String group = null;
                for (String[] row : selected.attributes) {
                    if (!row[0].equals(group)) {
                        group = row[0];
                        rows.add(new String[]{group});
                    }
                    rows.add(row);
                }
            }
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return holder();
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Object item = rows.get(position);
            holder.itemView.setPadding(dp(16), dp(6), dp(16), dp(6));
            holder.itemView.setOnClickListener(null);
            holder.itemView.setOnLongClickListener(null);
            holder.itemView.setClickable(false);
            holder.title.setTypeface(Typeface.DEFAULT);
            holder.title.setTextColor(MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnSurface));
            holder.subtitle.setVisibility(View.GONE);
            if (item instanceof Action action) {
                holder.title.setText("→ " + action.label);
                holder.title.setTextColor(MaterialColors.getColor(holder.itemView, androidx.appcompat.R.attr.colorPrimary));
                holder.itemView.setOnClickListener(v -> action.run.run());
                return;
            }
            String[] row = (String[]) item;
            if (row.length == 1) {
                holder.itemView.setPadding(dp(16), position == 0 ? dp(10) : dp(14), dp(16), dp(4));
                holder.title.setText(row[0]);
                holder.title.setTypeface(Typeface.DEFAULT_BOLD);
                return;
            }
            boolean editable = !row[3].isEmpty();
            holder.title.setText(row[1] + (editable ? "  ✎" : ""));
            holder.subtitle.setVisibility(View.VISIBLE);
            holder.subtitle.setText(row[2]);
            if (editable) {
                holder.title.setTextColor(MaterialColors.getColor(holder.itemView, androidx.appcompat.R.attr.colorPrimary));
                holder.itemView.setOnClickListener(v -> edit(row));
            }
            holder.itemView.setOnLongClickListener(v -> {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                clipboard.setPrimaryClip(ClipData.newPlainText(row[1], row[2]));
                SketchwareUtil.toast(getString(R.string.inspector_copied));
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }
    }

    private record Action(String label, Runnable run) {
    }
}
