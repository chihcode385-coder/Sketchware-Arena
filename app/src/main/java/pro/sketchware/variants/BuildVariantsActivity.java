package pro.sketchware.variants;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/** Build variants of a project: flavors (free / pro / ...) and the debug / release build types. */
public class BuildVariantsActivity extends BaseAppCompatActivity {

    private static final String EXTRA_SC_ID = "sc_id";

    private String scId;
    private String packageName = "";
    private BuildVariants.Config config;
    private LinearLayout content;

    public static void open(Activity activity, String scId) {
        activity.startActivity(new Intent(activity, BuildVariantsActivity.class).putExtra(EXTRA_SC_ID, scId));
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        try {
            HashMap<String, Object> meta = lC.b(scId);
            Object pkg = meta == null ? null : meta.get("my_sc_pkg_name");
            if (pkg != null) packageName = pkg.toString();
        } catch (Throwable ignored) {
        }

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.variants_title);
        toolbar.setSubtitle(packageName);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56)));
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(12), dp(4), dp(12), dp(24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        config = BuildVariants.load(scId);
        render();
    }

    private void render() {
        content.removeAllViews();

        /* active variant */
        content.addView(header(getString(R.string.variants_active)));
        RadioGroup group = new RadioGroup(this);
        group.setOrientation(RadioGroup.VERTICAL);
        List<String> names = new ArrayList<>();
        names.add("");
        for (BuildVariants.Flavor f : config.flavors) names.add(f.name);
        for (int i = 0; i < names.size(); i++) {
            RadioButton button = new MaterialRadioButton(this);
            button.setId(1000 + i);
            button.setText(names.get(i).isEmpty() ? getString(R.string.variants_no_flavor) : names.get(i));
            button.setChecked(names.get(i).equals(config.active));
            group.addView(button);
        }
        group.setOnCheckedChangeListener((g, id) -> {
            int index = id - 1000;
            if (index < 0 || index >= names.size()) return;
            config.active = names.get(index);
            persist();
            render();
        });
        content.addView(group);
        content.addView(text(summary(), 13, false));

        /* flavors */
        content.addView(header(getString(R.string.variants_flavors)));
        if (config.flavors.isEmpty()) {
            content.addView(text(getString(R.string.variants_flavors_empty), 14, false));
        }
        for (BuildVariants.Flavor flavor : config.flavors) {
            content.addView(flavorCard(flavor));
        }
        MaterialButton add = new MaterialButton(this);
        add.setText(R.string.variants_add_flavor);
        add.setOnClickListener(v -> editFlavor(null));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(4);
        content.addView(add, lp);

        /* build types */
        content.addView(header(getString(R.string.variants_build_types)));
        content.addView(buildTypeCard("debug", config.debug, getString(R.string.variants_debug_desc)));
        content.addView(buildTypeCard("release", config.release, getString(R.string.variants_release_desc)));

        content.addView(header(getString(R.string.variants_how_title)));
        content.addView(text(getString(R.string.variants_how), 13, false));
    }

    private String summary() {
        BuildVariants.Flavor f = config.activeFlavor();
        String run = BuildVariants.variantName(scId, true);
        String export = BuildVariants.variantName(scId, false);
        String id = packageName + (f == null ? "" : f.applicationIdSuffix);
        return getString(R.string.variants_summary, run, export, id);
    }

    private MaterialCardView flavorCard(BuildVariants.Flavor flavor) {
        LinearLayout box = cardBox();
        TextView title = text(flavor.name + (flavor.name.equals(config.active) ? "  ✓" : ""), 16, true);
        box.addView(title);
        StringBuilder details = new StringBuilder();
        details.append(getString(R.string.variants_app_id)).append(": ").append(packageName).append(flavor.applicationIdSuffix);
        if (!flavor.versionNameSuffix.isEmpty()) details.append("\n").append(getString(R.string.variants_version_name_suffix)).append(": ").append(flavor.versionNameSuffix);
        if (!flavor.versionCode.isEmpty()) details.append("\n").append(getString(R.string.variants_version_code)).append(": ").append(flavor.versionCode);
        if (!flavor.appName.isEmpty()) details.append("\n").append(getString(R.string.variants_app_name)).append(": ").append(flavor.appName);
        if (!flavor.fields.isEmpty()) details.append("\nBuildConfig: ").append(BuildVariants.formatFields(flavor.fields).replace("\n", ", "));
        details.append("\n").append(getString(R.string.variants_folder)).append(": files/variants/").append(flavor.name).append("/{java, res, assets}");
        box.addView(text(details.toString(), 13, false));

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        buttons.addView(textButton(getString(R.string.variants_files), () -> openFolder(flavor)));
        buttons.addView(textButton(getString(R.string.common_word_edit), () -> editFlavor(flavor)));
        buttons.addView(textButton(getString(R.string.common_word_delete), () -> deleteFlavor(flavor)));
        box.addView(buttons);
        return card(box);
    }

    private MaterialCardView buildTypeCard(String name, BuildVariants.BuildType type, String description) {
        LinearLayout box = cardBox();
        box.addView(text(name, 16, true));
        StringBuilder details = new StringBuilder(description);
        if (!type.versionNameSuffix.isEmpty()) details.append("\n").append(getString(R.string.variants_version_name_suffix)).append(": ").append(type.versionNameSuffix);
        if (!type.fields.isEmpty()) details.append("\nBuildConfig: ").append(BuildVariants.formatFields(type.fields).replace("\n", ", "));
        box.addView(text(details.toString(), 13, false));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        buttons.addView(textButton(getString(R.string.common_word_edit), () -> editBuildType(name, type)));
        box.addView(buttons);
        return card(box);
    }

    // ------------------------------------------------------------------ editing

    private void editFlavor(@Nullable BuildVariants.Flavor existing) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        TextInputEditText name = field(form, getString(R.string.variants_flavor_name), existing == null ? "" : existing.name, false);
        TextInputEditText suffix = field(form, getString(R.string.variants_app_id_suffix), existing == null ? "" : existing.applicationIdSuffix, false);
        TextInputEditText versionSuffix = field(form, getString(R.string.variants_version_name_suffix), existing == null ? "" : existing.versionNameSuffix, false);
        TextInputEditText versionCode = field(form, getString(R.string.variants_version_code_hint), existing == null ? "" : existing.versionCode, false);
        versionCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        TextInputEditText appName = field(form, getString(R.string.variants_app_name_hint), existing == null ? "" : existing.appName, false);
        TextInputEditText fields = field(form, getString(R.string.variants_fields_hint), existing == null ? "" : BuildVariants.formatFields(existing.fields), true);
        if (existing == null) {
            suffix.setHint(".free");
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(form);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(existing == null ? R.string.variants_add_flavor : R.string.variants_edit_flavor)
                .setView(scroll)
                .setPositiveButton(R.string.common_word_save, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String n = str(name);
            if (!BuildVariants.isValidFlavorName(n)) {
                name.setError(getString(R.string.variants_error_name));
                return;
            }
            BuildVariants.Flavor other = config.flavor(n);
            if (other != null && other != existing) {
                name.setError(getString(R.string.variants_error_duplicate));
                return;
            }
            String s = str(suffix);
            if (!s.isEmpty() && !s.startsWith(".")) s = "." + s;
            if (!BuildVariants.isValidSuffix(s)) {
                suffix.setError(getString(R.string.variants_error_suffix));
                return;
            }
            String code = str(versionCode);
            if (!code.isEmpty() && !code.matches("\\d+")) {
                versionCode.setError(getString(R.string.variants_error_version_code));
                return;
            }
            List<String> errors = new ArrayList<>();
            List<BuildVariants.Field> parsed = BuildVariants.parseFields(str(fields), errors);
            if (!errors.isEmpty()) {
                fields.setError(getString(R.string.variants_error_fields, errors.get(0)));
                return;
            }
            BuildVariants.Flavor flavor = existing != null ? existing : new BuildVariants.Flavor();
            String oldName = flavor.name;
            flavor.name = n;
            flavor.applicationIdSuffix = s;
            flavor.versionNameSuffix = str(versionSuffix);
            flavor.versionCode = code;
            flavor.appName = str(appName);
            flavor.fields = parsed;
            if (existing == null) {
                config.flavors.add(flavor);
                if (config.flavors.size() == 1) config.active = n;
            } else if (!oldName.equals(n)) {
                File oldDir = BuildVariants.flavorDir(scId, oldName);
                if (oldDir.isDirectory()) oldDir.renameTo(BuildVariants.flavorDir(scId, n));
                if (oldName.equals(config.active)) config.active = n;
            }
            File dir = BuildVariants.flavorDir(scId, n);
            new File(dir, "java").mkdirs();
            new File(dir, "res").mkdirs();
            new File(dir, "assets").mkdirs();
            persist();
            dialog.dismiss();
            render();
        }));
        dialog.show();
    }

    private void editBuildType(String name, BuildVariants.BuildType type) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        TextInputEditText versionSuffix = field(form, getString(R.string.variants_version_name_suffix), type.versionNameSuffix, false);
        TextInputEditText fields = field(form, getString(R.string.variants_fields_hint), BuildVariants.formatFields(type.fields), true);
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(name)
                .setView(form)
                .setPositiveButton(R.string.common_word_save, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            List<String> errors = new ArrayList<>();
            List<BuildVariants.Field> parsed = BuildVariants.parseFields(str(fields), errors);
            if (!errors.isEmpty()) {
                fields.setError(getString(R.string.variants_error_fields, errors.get(0)));
                return;
            }
            type.versionNameSuffix = str(versionSuffix);
            type.fields = parsed;
            persist();
            dialog.dismiss();
            render();
        }));
        dialog.show();
    }

    private void deleteFlavor(BuildVariants.Flavor flavor) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.variants_delete_title, flavor.name))
                .setMessage(R.string.variants_delete_message)
                .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                    config.flavors.remove(flavor);
                    if (flavor.name.equals(config.active)) config.active = "";
                    persist();
                    render();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void openFolder(BuildVariants.Flavor flavor) {
        File dir = BuildVariants.flavorDir(scId, flavor.name);
        new File(dir, "java").mkdirs();
        new File(dir, "res").mkdirs();
        new File(dir, "assets").mkdirs();
        Intent intent = new Intent(this, pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.class);
        intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_ROOT_DIR, dir.getAbsolutePath());
        intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_TITLE, flavor.name);
        intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_SUBTITLE, getString(R.string.variants_title));
        startActivity(intent);
    }

    private void persist() {
        try {
            BuildVariants.save(scId, config);
        } catch (Exception e) {
            SketchwareUtil.toastError(e.getMessage());
        }
    }

    // ------------------------------------------------------------------ views

    private TextInputEditText field(LinearLayout form, String hint, String value, boolean multiline) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(hint);
        TextInputEditText edit = new TextInputEditText(layout.getContext());
        edit.setText(value);
        if (multiline) {
            edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
            edit.setMinLines(3);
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

    private static String str(TextInputEditText edit) {
        return edit.getText() == null ? "" : edit.getText().toString().trim();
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
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        t.setPadding(dp(4), dp(2), dp(4), dp(2));
        t.setTextIsSelectable(!bold);
        return t;
    }

    private LinearLayout cardBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(10), dp(8), dp(4));
        return box;
    }

    private MaterialCardView card(LinearLayout box) {
        MaterialCardView card = new MaterialCardView(this);
        card.addView(box);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        card.setLayoutParams(lp);
        return card;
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
