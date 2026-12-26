package pro.sketchware.refactor;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.editor.LogicEditorActivity;
import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import a.a.a.jC;
import pro.sketchware.R;
import pro.sketchware.crash.CrashBlockResolver;
import pro.sketchware.databinding.ActivityBlockRefactorBinding;
import pro.sketchware.utility.SketchwareUtil;

/** Find usages, rename everywhere and clean up unused variables, lists and More Blocks of a screen. */
public class BlockRefactorActivity extends BaseAppCompatActivity {

    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_JAVA = "java_name";

    private ActivityBlockRefactorBinding binding;
    private String scId;
    private final List<ProjectFileBean> screens = new ArrayList<>();
    private ProjectFileBean screen;
    private BlockRefactor refactor;
    private List<BlockRefactor.Symbol> symbols = new ArrayList<>();
    private final List<BlockRefactor.Symbol> shown = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private boolean changed;

    public static void open(Activity activity, String scId, @Nullable String javaName, int requestCode) {
        activity.startActivityForResult(new Intent(activity, BlockRefactorActivity.class)
                .putExtra(EXTRA_SC_ID, scId).putExtra(EXTRA_JAVA, javaName), requestCode);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityBlockRefactorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        binding.toolbar.setNavigationOnClickListener(v -> finish());

        ArrayList<ProjectFileBean> activities = jC.b(scId).b();
        if (activities != null) screens.addAll(activities);
        if (screens.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.refactor_no_screens));
            finish();
            return;
        }
        String wanted = getIntent().getStringExtra(EXTRA_JAVA);
        screen = screens.get(0);
        for (ProjectFileBean bean : screens) if (bean.getJavaName().equals(wanted)) screen = bean;

        binding.screen.setOnClickListener(v -> pickScreen());
        binding.list.setLayoutManager(new LinearLayoutManager(this));
        binding.list.setAdapter(adapter);
        binding.filters.setOnCheckedStateChangeListener((group, ids) -> applyFilter());
        binding.search.addTextChangedListener(new TextWatcher() {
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
        Menu menu = binding.toolbar.getMenu();
        menu.add(Menu.NONE, 2, Menu.NONE, R.string.usage_title).setOnMenuItemClickListener(item -> {
            ProjectUsageUi.show(this, scId);
            return true;
        });
        menu.add(Menu.NONE, 1, Menu.NONE, R.string.refactor_delete_unused).setOnMenuItemClickListener(item -> {
            deleteAllUnused();
            return true;
        });
        load();
    }

    private void pickScreen() {
        String[] names = new String[screens.size()];
        for (int i = 0; i < names.length; i++) names[i] = pro.sketchware.project.ProjectLanguage.getSourceFileName(scId, screens.get(i).getJavaName());
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.refactor_screen)
                .setItems(names, (d, which) -> {
                    screen = screens.get(which);
                    load();
                })
                .show();
    }

    private void load() {
        binding.screen.setText(pro.sketchware.project.ProjectLanguage.getSourceFileName(scId, screen.getJavaName()));
        refactor = new BlockRefactor(scId, screen.getJavaName(), screen.getXmlName());
        try {
            symbols = refactor.analyze();
        } catch (Throwable t) {
            symbols = new ArrayList<>();
            SketchwareUtil.toastError(String.valueOf(t.getMessage()));
        }
        applyFilter();
    }

    private void applyFilter() {
        int checked = binding.filters.getCheckedChipId();
        String query = binding.search.getText() == null ? "" : binding.search.getText().toString().trim().toLowerCase(Locale.ROOT);
        shown.clear();
        int unused = 0;
        for (BlockRefactor.Symbol s : symbols) {
            if (s.isUnused()) unused++;
            if (checked == R.id.filter_variables && s.kind != BlockRefactor.KIND_VARIABLE) continue;
            if (checked == R.id.filter_lists && s.kind != BlockRefactor.KIND_LIST) continue;
            if (checked == R.id.filter_moreblocks && s.kind != BlockRefactor.KIND_MOREBLOCK) continue;
            if (checked == R.id.filter_unused && !s.isUnused()) continue;
            if (!query.isEmpty() && !s.name.toLowerCase(Locale.ROOT).contains(query)) continue;
            shown.add(s);
        }
        binding.summary.setText(getString(R.string.refactor_summary, symbols.size(), unused) + "\n" + getString(R.string.usage_long_press));
        adapter.notifyDataSetChanged();
    }

    // ------------------------------------------------------------------ actions

    private void showSymbol(BlockRefactor.Symbol symbol) {
        List<BlockRefactor.Usage> openable = new ArrayList<>();
        for (BlockRefactor.Usage u : symbol.usages) if (u.block != null) openable.add(u);
        String[] items = new String[openable.size()];
        for (int i = 0; i < items.length; i++) {
            BlockRefactor.Usage u = openable.get(i);
            items[i] = CrashBlockResolver.describeEvent(u.target, u.event) + "\n   " + BlockRefactor.blockText(u.block)
                    + (u.inCode ? "  " + getString(R.string.refactor_in_code) : "");
        }
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(symbol.name + "  ·  " + BlockRefactor.typeName(symbol));
        if (items.length == 0) {
            builder.setMessage(symbol.isUnused() ? R.string.refactor_unused_message : R.string.refactor_used_elsewhere);
        } else {
            builder.setItems(items, (d, which) -> openUsage(openable.get(which), symbol));
        }
        if (symbol.kind != BlockRefactor.KIND_MOREBLOCK) {
            builder.setPositiveButton(R.string.refactor_rename, (d, w) -> rename(symbol));
        }
        if (symbol.isUnused()) {
            builder.setNeutralButton(R.string.refactor_delete, (d, w) -> confirmDelete(symbol));
        }
        builder.setNegativeButton(android.R.string.cancel, null).show();
    }

    private void openUsage(BlockRefactor.Usage usage, BlockRefactor.Symbol symbol) {
        Intent intent = new Intent(this, LogicEditorActivity.class);
        intent.putExtra("sc_id", scId);
        intent.putExtra("id", usage.target);
        intent.putExtra("event", usage.event);
        intent.putExtra("project_file", screen);
        intent.putExtra("event_text", CrashBlockResolver.describeEvent(usage.target, usage.event));
        intent.putExtra(LogicEditorActivity.EXTRA_HIGHLIGHT_BLOCK, usage.block.id);
        intent.putExtra(LogicEditorActivity.EXTRA_HIGHLIGHT_MESSAGE, getString(R.string.refactor_usage_of, symbol.name));
        startActivity(intent);
    }

    private void rename(BlockRefactor.Symbol symbol) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        box.setPadding(pad, dp(8), pad, 0);
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(getString(R.string.refactor_new_name));
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setSingleLine(true);
        input.setText(symbol.name);
        input.setSelection(symbol.name.length());
        layout.addView(input);
        box.addView(layout);
        MaterialCheckBox inCode = new MaterialCheckBox(this);
        inCode.setText(getString(R.string.refactor_rename_in_code, symbol.codeUsages()));
        inCode.setChecked(true);
        inCode.setVisibility(symbol.codeUsages() > 0 ? View.VISIBLE : View.GONE);
        box.addView(inCode);
        TextView info = new TextView(this);
        info.setText(getString(R.string.refactor_rename_info, symbol.usages.size()));
        info.setPadding(0, dp(6), 0, 0);
        box.addView(info);

        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.refactor_rename_title, symbol.name))
                .setView(box)
                .setPositiveButton(R.string.refactor_rename, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String newName = input.getText() == null ? "" : input.getText().toString().trim();
            String error = refactor.validateNewName(newName, symbol);
            if (error != null) {
                layout.setError(error);
                return;
            }
            try {
                int blocks = refactor.rename(symbol, newName, inCode.isChecked());
                changed = true;
                SketchwareUtil.toast(getString(R.string.refactor_renamed, symbol.name, newName, blocks));
                dialog.dismiss();
                load();
            } catch (Throwable t) {
                layout.setError(String.valueOf(t.getMessage()));
            }
        }));
        dialog.show();
    }

    private void confirmDelete(BlockRefactor.Symbol symbol) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.refactor_delete)
                .setMessage(getString(R.string.refactor_delete_confirm, symbol.name))
                .setPositiveButton(R.string.refactor_delete, (d, w) -> {
                    refactor.delete(symbol);
                    changed = true;
                    load();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void deleteAllUnused() {
        List<BlockRefactor.Symbol> unused = new ArrayList<>();
        StringBuilder names = new StringBuilder();
        for (BlockRefactor.Symbol s : symbols) {
            if (s.isUnused()) {
                unused.add(s);
                names.append("• ").append(s.name).append("  (").append(BlockRefactor.typeName(s)).append(")\n");
            }
        }
        if (unused.isEmpty()) {
            SketchwareUtil.toast(getString(R.string.refactor_nothing_unused));
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.refactor_delete_unused_title, unused.size()))
                .setMessage(names.toString().trim())
                .setPositiveButton(R.string.refactor_delete, (d, w) -> {
                    for (BlockRefactor.Symbol s : unused) refactor.delete(s);
                    changed = true;
                    load();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    @Override
    public void finish() {
        if (changed) setResult(RESULT_OK);
        super.finish();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    // ------------------------------------------------------------------ list

    private class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LinearLayout row = new LinearLayout(parent.getContext());
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(16), dp(10), dp(16), dp(10));
            row.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            TypedValue ripple = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
            row.setBackgroundResource(ripple.resourceId);
            TextView title = new TextView(parent.getContext());
            title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
            title.setTypeface(Typeface.MONOSPACE);
            TextView subtitle = new TextView(parent.getContext());
            subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            subtitle.setAlpha(0.75f);
            row.addView(title);
            row.addView(subtitle);
            return new Holder(row, title, subtitle);
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            BlockRefactor.Symbol s = shown.get(position);
            holder.title.setText(s.name);
            String uses = s.isUnused() ? getString(R.string.refactor_unused)
                    : getResources().getQuantityString(R.plurals.refactor_usages, s.usages.size(), s.usages.size());
            holder.subtitle.setText(BlockRefactor.typeName(s) + "  ·  " + uses);
            holder.subtitle.setTextColor(s.isUnused() ? 0xFFE57373 : holder.title.getCurrentTextColor());
            holder.itemView.setOnClickListener(v -> showSymbol(s));
            String sourceScreen = refactor.getJavaName();
            holder.itemView.setOnLongClickListener(v -> {
                ProjectUsageIndex.Kind kind = switch (s.kind) {
                    case BlockRefactor.KIND_VARIABLE -> ProjectUsageIndex.Kind.VARIABLE;
                    case BlockRefactor.KIND_LIST -> ProjectUsageIndex.Kind.LIST;
                    default -> ProjectUsageIndex.Kind.MORE_BLOCK;
                };
                String name = kind == ProjectUsageIndex.Kind.MORE_BLOCK ? ProjectUsageIndex.calledName(s.name)
                        : kind == ProjectUsageIndex.Kind.VARIABLE && s.type == 6
                        ? pro.sketchware.utility.CustomVariableUtil.getVariableName(s.name) : s.name;
                ProjectUsageUi.showForSymbol(BlockRefactorActivity.this, scId, sourceScreen, kind, name);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return shown.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final TextView title;
            final TextView subtitle;

            Holder(View itemView, TextView title, TextView subtitle) {
                super(itemView);
                this.title = title;
                this.subtitle = subtitle;
            }
        }
    }
}
