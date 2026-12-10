package pro.sketchware.flutter;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.besome.sketch.beans.ProjectLibraryBean;
import com.besome.sketch.editor.manage.library.ManageLibraryActivity;
import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.IOException;
import java.util.List;

import a.a.a.jC;
import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Design drawer → Library for Flutter projects: the pub.dev packages of pubspec.yaml, and Firebase / AdMob
 * (configured in Sketchware's library manager, added to the Flutter project as firebase_core /
 * google_mobile_ads).
 */
public class FlutterLibraryActivity extends BaseAppCompatActivity {

    private String scId;
    private LinearLayout packagesList;
    private TextView librariesStatus;

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        super.attachBaseContext(pro.sketchware.translation.TranslationOverrides.wrap(newBase));
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra("sc_id");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.flutter_library_title);
        toolbar.setSubtitle("pubspec.yaml");
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) getSupportActionBar().setDisplayHomeAsUpEnabled(true);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        content.setPadding(pad, dp(8), pad, pad);
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        /* Firebase / AdMob */
        MaterialCardView card = new MaterialCardView(this);
        LinearLayout cardContent = new LinearLayout(this);
        cardContent.setOrientation(LinearLayout.HORIZONTAL);
        cardContent.setGravity(Gravity.CENTER_VERTICAL);
        cardContent.setPadding(pad, pad, pad, pad);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_mtrl_firebase);
        cardContent.addView(icon, new LinearLayout.LayoutParams(dp(32), dp(32)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(pad, 0, 0, 0);
        TextView title = new TextView(this);
        title.setText(R.string.flutter_library_firebase_admob);
        title.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium);
        texts.addView(title);
        TextView desc = new TextView(this);
        desc.setText(R.string.flutter_library_firebase_admob_desc);
        desc.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        texts.addView(desc);
        librariesStatus = new TextView(this);
        librariesStatus.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge);
        librariesStatus.setPadding(0, dp(6), 0, 0);
        texts.addView(librariesStatus);
        cardContent.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        card.addView(cardContent);
        card.setOnClickListener(v -> {
            Intent intent = new Intent(getApplicationContext(), ManageLibraryActivity.class);
            intent.putExtra("sc_id", scId);
            startActivity(intent);
        });
        content.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        /* pub.dev packages */
        TextView header = new TextView(this);
        header.setText(R.string.flutter_library_packages);
        header.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium);
        header.setPadding(0, dp(24), 0, 0);
        content.addView(header);
        TextView headerDesc = new TextView(this);
        headerDesc.setText(R.string.flutter_library_packages_desc);
        headerDesc.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        content.addView(headerDesc);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(8), 0, dp(8));
        MaterialButton add = new MaterialButton(this);
        add.setText(R.string.flutter_library_add);
        add.setIconResource(R.drawable.ic_mtrl_add);
        add.setOnClickListener(v -> showAddDialog());
        buttons.addView(add);
        MaterialButton pubDev = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        pubDev.setText(R.string.flutter_library_open_pubdev);
        pubDev.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://pub.dev/packages")));
            } catch (Exception ignored) {
            }
        });
        LinearLayout.LayoutParams pubLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pubLp.setMarginStart(dp(8));
        buttons.addView(pubDev, pubLp);
        content.addView(buttons);

        packagesList = new LinearLayout(this);
        packagesList.setOrientation(LinearLayout.VERTICAL);
        content.addView(packagesList);

        setContentView(root);
        refresh();
    }

    @Override
    public void onResume() {
        super.onResume();
        refreshLibraries();
    }

    @Override
    public boolean onSupportNavigateUp() {
        finish();
        return true;
    }

    private void refreshLibraries() {
        if (librariesStatus == null) return;
        boolean firebase = false;
        boolean admob = false;
        boolean maps = false;
        try {
            ProjectLibraryBean f = jC.c(scId).d();
            ProjectLibraryBean a = jC.c(scId).b();
            ProjectLibraryBean m = jC.c(scId).e();
            firebase = f != null && ProjectLibraryBean.LIB_USE_Y.equals(f.useYn);
            admob = a != null && ProjectLibraryBean.LIB_USE_Y.equals(a.useYn);
            maps = m != null && ProjectLibraryBean.LIB_USE_Y.equals(m.useYn);
        } catch (Exception ignored) {
        }
        librariesStatus.setText("Firebase: " + (firebase ? "ON → firebase_core" : "OFF")
                + "   •   AdMob: " + (admob ? "ON → google_mobile_ads" : "OFF")
                + "   •   Google Maps: " + (maps ? "ON → API key" : "OFF"));
    }

    private void refresh() {
        packagesList.removeAllViews();
        List<FlutterExtras.PubPackage> packages = FlutterExtras.readPackages(scId);
        if (packages.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.flutter_library_empty);
            empty.setPadding(0, dp(16), 0, dp(16));
            empty.setGravity(Gravity.CENTER);
            packagesList.addView(empty, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        for (FlutterExtras.PubPackage pkg : packages) {
            MaterialCardView card = new MaterialCardView(this);
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(16), dp(8), dp(4), dp(8));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            TextView name = new TextView(this);
            name.setText(pkg.name);
            name.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall);
            texts.addView(name);
            TextView details = new TextView(this);
            details.setText((pkg.version.isEmpty() ? "any" : pkg.version)
                    + (pkg.importLibrary ? "   •   import 'package:" + pkg.name + "/" + pkg.name + ".dart'" : ""));
            details.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
            texts.addView(details);
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            ImageView delete = new ImageView(this);
            delete.setImageResource(R.drawable.ic_mtrl_delete);
            delete.setPadding(dp(12), dp(12), dp(12), dp(12));
            delete.setBackgroundResource(android.R.drawable.list_selector_background);
            delete.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                    .setTitle(getString(R.string.flutter_library_remove, pkg.name))
                    .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                        List<FlutterExtras.PubPackage> list = FlutterExtras.readPackages(scId);
                        list.removeIf(p -> p.name.equals(pkg.name));
                        save(list);
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show());
            row.addView(delete, new LinearLayout.LayoutParams(dp(48), dp(48)));
            card.addView(row);
            card.setOnClickListener(v -> showEditDialog(pkg));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            packagesList.addView(card, lp);
        }
    }

    private void showAddDialog() {
        showEditDialog(null);
    }

    private void showEditDialog(@Nullable FlutterExtras.PubPackage editing) {
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(24), dp(8), dp(24), 0);
        TextInputLayout nameLayout = new TextInputLayout(this);
        nameLayout.setHint(getString(R.string.flutter_library_name));
        TextInputEditText name = new TextInputEditText(nameLayout.getContext());
        name.setSingleLine(true);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        nameLayout.addView(name);
        form.addView(nameLayout);
        TextInputLayout versionLayout = new TextInputLayout(this);
        versionLayout.setHint(getString(R.string.flutter_library_version));
        TextInputEditText version = new TextInputEditText(versionLayout.getContext());
        version.setSingleLine(true);
        version.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        versionLayout.addView(version);
        LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vlp.topMargin = dp(8);
        form.addView(versionLayout, vlp);
        CheckBox importIt = new CheckBox(this);
        importIt.setText(R.string.flutter_library_import);
        importIt.setChecked(true);
        form.addView(importIt);
        if (editing != null) {
            name.setText(editing.name);
            version.setText(editing.version);
            importIt.setChecked(editing.importLibrary);
        }

        var dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(editing == null ? R.string.flutter_library_add : R.string.flutter_library_packages)
                .setView(form)
                .setPositiveButton(R.string.common_word_save, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String n = String.valueOf(name.getText()).trim();
            String ver = String.valueOf(version.getText()).trim();
            /* "provider: ^6.1.2" pasted from pub.dev */
            int colon = n.indexOf(':');
            if (colon > 0) {
                if (ver.isEmpty()) ver = n.substring(colon + 1).trim();
                n = n.substring(0, colon).trim();
            }
            if (!FlutterExtras.isValidPackageName(n)) {
                nameLayout.setError(getString(R.string.flutter_library_invalid));
                return;
            }
            List<FlutterExtras.PubPackage> list = FlutterExtras.readPackages(scId);
            String finalName = n;
            if ((editing == null || !editing.name.equals(n)) && list.stream().anyMatch(p -> p.name.equals(finalName))) {
                nameLayout.setError(getString(R.string.flutter_library_exists));
                return;
            }
            if (editing != null) list.removeIf(p -> p.name.equals(editing.name));
            list.add(new FlutterExtras.PubPackage(n, ver, importIt.isChecked()));
            list.sort((a, b) -> a.name.compareTo(b.name));
            save(list);
            dialog.dismiss();
        }));
        dialog.show();
        name.requestFocus();
    }

    private void save(List<FlutterExtras.PubPackage> list) {
        try {
            FlutterExtras.writePackages(scId, list);
        } catch (IOException e) {
            SketchwareUtil.toastError(e.getMessage());
        }
        refresh();
    }

    private int dp(int value) {
        return (int) (value * getResources().getDisplayMetrics().density + 0.5f);
    }
}
