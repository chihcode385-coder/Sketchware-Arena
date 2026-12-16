package com.besome.sketch.projects;

import static mod.hey.studios.util.ProjectFile.getDefaultColor;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.NumberPicker;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.transition.AutoTransition;
import androidx.transition.TransitionManager;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.besome.sketch.lib.ui.ColorPickerDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicInteger;

import a.a.a.DeviceUtils;
import a.a.a.MA;
import a.a.a.VB;
import a.a.a.lC;
import a.a.a.UiUtils;
import a.a.a.DateTimeUtils;
import a.a.a.oB;
import a.a.a.wB;
import a.a.a.wq;
import a.a.a.MapUtils;
import mod.hey.studios.project.ProjectSettings;
import mod.hey.studios.util.Helper;
import mod.hey.studios.util.ProjectFile;
import mod.hilal.saif.activities.tools.ConfigActivity;
import pro.sketchware.R;
import pro.sketchware.flutter.FlutterBuild;
import pro.sketchware.activities.iconcreator.IconCreatorActivity;
import pro.sketchware.control.VersionDialog;
import pro.sketchware.databinding.MyprojectSettingBinding;
import pro.sketchware.lib.validator.AppNameValidator;
import pro.sketchware.lib.validator.PackageNameValidator;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.project.ProjectLanguageSheet;
import pro.sketchware.projects.create.IconMaker;
import pro.sketchware.projects.create.NewProjectOptions;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

public class MyProjectSettingActivity extends BaseAppCompatActivity implements View.OnClickListener {

    private static final int REQUEST_CODE_CREATE_ICON = 200212;
    private final String[] themeColorKeys = {"color_accent", "color_primary", "color_primary_dark", "color_control_highlight", "color_control_normal"};
    private final String[] themeColorLabels = {"colorAccent", "colorPrimary", "colorPrimaryDark", "colorControlHighlight", "colorControlNormal"};
    private final int[] projectThemeColors = new int[themeColorKeys.length];
    public MyprojectSettingBinding binding;
    private PackageNameValidator projectPackageNameValidator;
    private VB projectNameValidator;
    private AppNameValidator projectAppNameValidator;
    private boolean projectHasCustomIcon = false;
    private boolean updatingExistingProject = false;
    private String projectLanguage = ProjectLanguage.JAVA;
    /** The Flutter setup was started from here: create the project when the user comes back and it's ready. */
    private boolean awaitingFlutterSetup;
    private int projectVersionCode = 1;
    private int projectVersionNameFirstPart;
    private int projectVersionNameSecondPart;
    private boolean shownPackageNameChangeWarning;
    private boolean isIconAdaptive;
    private Bitmap icon;

    /** The extra sections of the page when creating a project (null when editing one). */
    private NewProjectOptions newProjectOptions;
    /** The choices of {@link #newProjectOptions}, taken when "Create" is tapped. */
    private NewProjectOptions.Choices pendingChoices;
    private java.io.File pendingSavedTemplate;
    private String seedProblems;

    private final ActivityResultLauncher<Intent> createIconLauncher =
            registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
                Intent data = result.getData();
                if (result.getResultCode() == RESULT_OK && data != null) {
                    if (data.getParcelableExtra("appIco") != null) {
                        icon = data.getParcelableExtra("appIco");
                        isIconAdaptive = data.getBooleanExtra("isIconAdaptive", false);
                        binding.appIcon.setImageBitmap(icon);
                        projectHasCustomIcon = true;
                        if (newProjectOptions != null) newProjectOptions.refreshPreview();
                    }
                }
            });
    private String sc_id;

    private ThemePresetAdapter themePresetAdapter;

    public static void saveBitmapTo(Bitmap bitmap, String path) {
        try (FileOutputStream fileOutputStream = new FileOutputStream(path)) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fileOutputStream);
            fileOutputStream.flush();
        } catch (IOException ignored) {
        }
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = MyprojectSettingBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        binding.toolbar.setNavigationOnClickListener(arg0 -> onBackPressed());

        if (!isStoragePermissionGranted()) finish();

        sc_id = getIntent().getStringExtra("sc_id");
        updatingExistingProject = getIntent().getBooleanExtra("is_update", false);

        binding.verCode.setSelected(true);
        binding.verName.setSelected(true);


        binding.appIconLayout.setOnClickListener(this);
        binding.verCodeHolder.setOnClickListener(this);
        binding.verNameHolder.setOnClickListener(this);
        binding.imgThemeColorHelp.setOnClickListener(this);
        binding.okButton.setOnClickListener(this);
        binding.cancel.setOnClickListener(this);

        initializeThemePresets();

        binding.tilAppName.setHint(Helper.getResString(R.string.myprojects_settings_hint_enter_application_name));
        binding.tilPackageName.setHint(Helper.getResString(R.string.manage_export_url_list_package_name));
        binding.tilProjectName.setHint(Helper.getResString(R.string.myprojects_settings_hint_enter_project_name));

        projectAppNameValidator = new AppNameValidator(getApplicationContext(), binding.tilAppName);
        projectPackageNameValidator = new PackageNameValidator(getApplicationContext(), binding.tilPackageName);
        projectNameValidator = new VB(getApplicationContext(), binding.tilProjectName);
        binding.tilPackageName.setOnFocusChangeListener((v, hasFocus) -> {
            if (hasFocus) {
                if (!shownPackageNameChangeWarning && !Helper.getText((EditText) v).trim().contains("com.my.newproject")) {
                    showPackageNameChangeWarning();
                }
            }
        });

        projectThemeColors[0] = getDefaultColor(ProjectFile.COLOR_ACCENT);
        projectThemeColors[1] = getDefaultColor(ProjectFile.COLOR_PRIMARY);
        projectThemeColors[2] = getDefaultColor(ProjectFile.COLOR_PRIMARY_DARK);
        projectThemeColors[3] = getDefaultColor(ProjectFile.COLOR_CONTROL_HIGHLIGHT);
        projectThemeColors[4] = getDefaultColor(ProjectFile.COLOR_CONTROL_NORMAL);

        for (int i = 0; i < themeColorKeys.length; i++) {
            ThemeColorView colorView = new ThemeColorView(this, i);
            colorView.name.setText(themeColorLabels[i]);
            colorView.color.setBackgroundColor(Color.WHITE);
            binding.layoutThemeColors.addView(colorView);
            colorView.setOnClickListener(v -> {
                if (!UiUtils.a()) {
                    pickColor(v, (Integer) v.getTag());
                }
            });
        }
        if (updatingExistingProject) {
            projectLanguage = ProjectLanguage.get(sc_id);
        }
        refreshProjectLanguage();
        binding.etProjectLanguage.setOnClickListener(v -> onProjectLanguageClicked());
        binding.tilProjectLanguage.setEndIconOnClickListener(v -> onProjectLanguageClicked());
        binding.tilProjectLanguage.setStartIconOnClickListener(v -> onProjectLanguageClicked());

        if (updatingExistingProject) {
            /* Set the dialog's title & save button label */
            binding.toolbar.setTitle(R.string.common_word_project_settings);
            HashMap<String, Object> metadata = lC.b(sc_id);
            binding.etPackageName.setText(MapUtils.c(metadata, "my_sc_pkg_name"));
            binding.etProjectName.setText(MapUtils.c(metadata, "my_ws_name"));
            binding.etAppName.setText(MapUtils.c(metadata, "my_app_name"));
            binding.okButton.setText(R.string.common_word_save_changes);
            projectVersionCode = parseInt(MapUtils.c(metadata, "sc_ver_code"), 1);
            parseVersion(MapUtils.c(metadata, "sc_ver_name"));
            binding.verCode.setText(MapUtils.c(metadata, "sc_ver_code"));
            binding.verName.setText(MapUtils.c(metadata, "sc_ver_name"));
            projectHasCustomIcon = MapUtils.a(metadata, "custom_icon");
            if (projectHasCustomIcon) {
                binding.appIcon.setImageURI(FileProvider.getUriForFile(getApplicationContext(), getApplicationContext().getPackageName() + ".provider", getCustomIcon()));
            }

            for (int i = 0; i < themeColorKeys.length; i++) {
                projectThemeColors[i] = MapUtils.a(metadata, themeColorKeys[i], projectThemeColors[i]);
            }
        } else {
            /* Set the dialog's title & create button label */
            String newProjectName = getIntent().getStringExtra("my_ws_name");
            String newProjectPackageName = getIntent().getStringExtra("my_sc_pkg_name");
            if (sc_id == null || sc_id.isEmpty()) {
                sc_id = lC.b();
                newProjectName = lC.c();
                newProjectPackageName = "com.my." + newProjectName.toLowerCase(Locale.ROOT);
            }
            binding.etPackageName.setText(newProjectPackageName);
            binding.etProjectName.setText(newProjectName);
            binding.etAppName.setText(getIntent().getStringExtra("my_app_name"));

            String newProjectVersionCode = getIntent().getStringExtra("sc_ver_code");
            String newProjectVersionName = getIntent().getStringExtra("sc_ver_name");
            if (newProjectVersionCode == null || newProjectVersionCode.isEmpty()) {
                newProjectVersionCode = "1";
            }
            if (newProjectVersionName == null || newProjectVersionName.isEmpty()) {
                newProjectVersionName = "1.0";
            }
            projectVersionCode = parseInt(newProjectVersionCode, 1);
            parseVersion(newProjectVersionName);
            binding.verCode.setText(newProjectVersionCode);
            binding.verName.setText(newProjectVersionName);
            projectHasCustomIcon = getIntent().getBooleanExtra("custom_icon", false);
            if (projectHasCustomIcon) {
                binding.appIcon.setImageURI(FileProvider.getUriForFile(getApplicationContext(), getApplicationContext().getPackageName() + ".provider", getCustomIcon()));
            }
        }
        syncThemeColors();
        if (!updatingExistingProject) setUpNewProjectOptions();
    }

    private void setUpNewProjectOptions() {
        ViewGroup content = (ViewGroup) binding.tilAppName.getParent();
        View versionCard = (View) binding.verCodeHolder.getParent().getParent();
        newProjectOptions = new NewProjectOptions(this, new NewProjectOptions.Host() {
            @Override
            public String language() {
                return projectLanguage;
            }

            @Override
            public void setLanguage(String language) {
                projectLanguage = language;
                refreshProjectLanguage();
                if (ProjectLanguage.FLUTTER.equals(language) && !FlutterBuild.isReady(MyProjectSettingActivity.this)) {
                    showFlutterSetupDialog();
                }
            }

            @Override
            public int[] themeColors() {
                return projectThemeColors;
            }

            @Override
            public void setThemeColors(int accent, int primary, int primaryDark) {
                projectThemeColors[0] = accent;
                projectThemeColors[1] = primary;
                projectThemeColors[2] = primaryDark;
                if (themePresetAdapter != null) themePresetAdapter.unselectThePreviousTheme(-1);
                syncThemeColors();
            }

            @Override
            public Bitmap icon() {
                return projectHasCustomIcon ? icon : null;
            }
        }, content, binding.tilProjectLanguage, versionCard, binding.etAppName, binding.etPackageName,
                binding.tilPackageName, binding.etProjectName);
    }

    private void showIconOptions() {
        IconMaker.show(this, Helper.getText(binding.etAppName), projectThemeColors[1], projectHasCustomIcon, new IconMaker.Callback() {
            @Override
            public void onIcon(Bitmap generated) {
                icon = generated;
                isIconAdaptive = false;
                projectHasCustomIcon = true;
                binding.appIcon.setImageBitmap(generated);
                IconMaker.writeMipmaps(sc_id, generated);
                if (newProjectOptions != null) newProjectOptions.refreshPreview();
            }

            @Override
            public void openIconCreator() {
                Intent intent = new Intent();
                intent.setClass(getApplicationContext(), IconCreatorActivity.class);
                intent.putExtra("sc_id", sc_id);
                createIconLauncher.launch(intent);
            }

            @Override
            public void resetIcon() {
                showResetIconConfirmation();
            }
        });
    }

    @Override
    public void onClick(View v) {
        int id = v.getId();
        if (id == R.id.app_icon_layout) {
            showIconOptions();
        } else if (id == R.id.ok_button) {
            UiUtils.a(v);
            if (isInputValid() && (newProjectOptions == null || newProjectOptions.validate())) {
                if (newProjectOptions != null) {
                    pendingChoices = newProjectOptions.choices();
                    pendingSavedTemplate = newProjectOptions.savedTemplateFile();
                }
                new SaveProjectAsyncTask(this).execute();
                if (icon != null) saveBitmapTo(icon, getCustomIconPath());
            }
        } else if (id == R.id.cancel) {
            finish();
        } else if (id == R.id.img_theme_color_help) {
            animateLayoutChanges(binding.getRoot());
            if (binding.imgColorGuide.getVisibility() == View.VISIBLE) {
                binding.imgColorGuide.setVisibility(View.GONE);
            } else {
                binding.imgColorGuide.setVisibility(View.VISIBLE);
            }
        } else if (id == R.id.ver_code_holder || id == R.id.ver_name_holder) {
            if (ConfigActivity.isSettingEnabled(ConfigActivity.SETTING_USE_NEW_VERSION_CONTROL)) {
                new VersionDialog(this).show();
            } else {
                showOldVersionControlDialog();
            }
        }
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!isStoragePermissionGranted()) {
            finish();
            return;
        }
        onBackFromFlutterSetup();
    }

    @Override
    public void onStart() {
        super.onStart();

        oB oBVar = new oB();
        oBVar.f(wq.e() + File.separator + sc_id);
        oBVar.f(wq.g() + File.separator + sc_id);
        oBVar.f(wq.t() + File.separator + sc_id);
        oBVar.f(wq.d() + File.separator + sc_id);
        File o = getCustomIcon();
        if (!o.exists()) {
            try {
                o.createNewFile();
            } catch (Exception e) {
                e.printStackTrace();
            }
        }
    }

    private void onProjectLanguageClicked() {
        if (updatingExistingProject) {
            SketchwareUtil.toast(getString(R.string.project_language_locked));
            return;
        }
        ProjectLanguageSheet.show(this, projectLanguage, language -> {
            projectLanguage = language;
            refreshProjectLanguage();
            if (ProjectLanguage.FLUTTER.equals(language) && !FlutterBuild.isReady(this)) {
                showFlutterSetupDialog();
            }
        });
    }

    /**
     * Flutter projects need the Flutter SDK in the Ubuntu terminal: the terminal installs Ubuntu first when it
     * isn't set up, then runs the Flutter setup script. The project is created when the user comes back.
     */
    private void showFlutterSetupDialog() {
        String ubuntu = FlutterBuild.isUbuntuInstalled(this) ? "" : getString(R.string.flutter_setup_message_ubuntu);
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_lang_flutter)
                .setTitle(R.string.flutter_setup_title)
                .setMessage(getString(R.string.flutter_setup_message, ubuntu))
                .setNegativeButton(R.string.flutter_setup_later, null)
                .setPositiveButton(R.string.flutter_setup_now, (d, w) -> startFlutterSetup())
                .show();
    }

    private void startFlutterSetup() {
        try {
            FlutterBuild.launchSetup(this);
            awaitingFlutterSetup = true;
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    /** Back from the terminal after starting the Flutter setup. */
    private void onBackFromFlutterSetup() {
        if (!awaitingFlutterSetup || updatingExistingProject || !ProjectLanguage.FLUTTER.equals(projectLanguage)) return;
        if (FlutterBuild.isReady(this)) {
            awaitingFlutterSetup = false;
            SketchwareUtil.toast(getString(R.string.flutter_setup_ready));
            binding.okButton.post(() -> {
                if (!isFinishing() && !isDestroyed()) onClick(binding.okButton);
            });
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setIcon(R.drawable.ic_lang_flutter)
                .setTitle(R.string.flutter_setup_not_finished_title)
                .setMessage(R.string.flutter_setup_not_finished_message)
                .setNegativeButton(R.string.common_word_cancel, (d, w) -> awaitingFlutterSetup = false)
                .setNeutralButton(R.string.flutter_create_anyway, (d, w) -> {
                    awaitingFlutterSetup = false;
                    onClick(binding.okButton);
                })
                // the setup keeps running in its terminal session: just show it again
                .setPositiveButton(R.string.flutter_setup_continue, (d, w) ->
                        startActivity(new Intent(this, com.example.ubuntuterminal.MainActivity.class)))
                .show();
    }

    private void refreshProjectLanguage() {
        binding.etProjectLanguage.setText(ProjectLanguage.getTitle(projectLanguage));
        binding.tilProjectLanguage.setStartIconDrawable(ProjectLanguage.getIcon(projectLanguage));
        binding.tilProjectLanguage.setHelperText(updatingExistingProject
                ? getString(R.string.project_language_locked)
                : getString(ProjectLanguage.getDescription(projectLanguage)));
        if (newProjectOptions != null) newProjectOptions.onLanguageChanged(projectLanguage);
    }

    private void showOldVersionControlDialog() {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this);
        dialog.setIcon(R.drawable.numbers_48);
        dialog.setTitle(R.string.myprojects_settings_version_control_title);
        View view = wB.a(getApplicationContext(), R.layout.property_popup_version_control);
        ((TextView) view.findViewById(R.id.tv_code)).setText(Helper.getResString(R.string.myprojects_settings_version_control_title_code));
        ((TextView) view.findViewById(R.id.tv_name)).setText(Helper.getResString(R.string.common_word_name));

        NumberPicker versionCodePicker = view.findViewById(R.id.version_code);
        NumberPicker versionNameFirstPartPicker = view.findViewById(R.id.version_name1);
        NumberPicker versionNameSecondPartPicker = view.findViewById(R.id.version_name2);

        versionCodePicker.setWrapSelectorWheel(false);
        versionNameFirstPartPicker.setWrapSelectorWheel(false);
        versionNameSecondPartPicker.setWrapSelectorWheel(false);

        long rawVersionCode;
        try {
            rawVersionCode = Long.parseLong(Helper.getText(binding.verCode).trim());
        } catch (Exception e) {
            rawVersionCode = 1L;
        }
        if (rawVersionCode <= 0L) rawVersionCode = 1L;
        if (rawVersionCode > 2100000000L) {
            rawVersionCode = 2100000000L;
        }
        int versionCode = (int) rawVersionCode;
        int versionCodeMinimum = Math.max(1, versionCode - 5);
        int versionNameFirstPartMinimum = 1;

        versionCodePicker.setMinValue(versionCodeMinimum);
        versionCodePicker.setMaxValue((int) Math.min(2100000000L, (long) versionCode + 5L));
        versionCodePicker.setValue(versionCode);

        String[] split = Helper.getText(binding.verName).split("\\.");
        AtomicInteger projectNewVersionNameFirstPart = new AtomicInteger(parseInt(split[0], 1));
        AtomicInteger projectNewVersionNameSecondPart = new AtomicInteger(parseInt(split[1], 0));
        if (projectNewVersionNameFirstPart.get() - 5 > 0) {
            versionNameFirstPartMinimum = projectNewVersionNameFirstPart.get() - 5;
        }
        versionNameFirstPartPicker.setMinValue(versionNameFirstPartMinimum);
        versionNameFirstPartPicker.setMaxValue(projectNewVersionNameFirstPart.get() + 5);
        versionNameFirstPartPicker.setValue(projectNewVersionNameFirstPart.get());

        versionNameSecondPartPicker.setMinValue(Math.max(projectNewVersionNameSecondPart.get() - 20, 0));
        versionNameSecondPartPicker.setMaxValue(projectNewVersionNameSecondPart.get() + 20);
        versionNameSecondPartPicker.setValue(projectNewVersionNameSecondPart.get());
        dialog.setView(view);

        versionCodePicker.setOnValueChangedListener((picker, oldVal, newVal) -> {
            if (oldVal > newVal && newVal < projectVersionCode) {
                picker.setValue(projectVersionCode);
            }
        });
        versionNameFirstPartPicker.setOnValueChangedListener((picker, oldVal, newVal) -> {
            projectNewVersionNameFirstPart.set(newVal);
            if (oldVal > newVal) {
                if (newVal < projectVersionNameFirstPart) {
                    versionCodePicker.setValue(projectVersionNameFirstPart);
                }
                if (projectNewVersionNameFirstPart.get() == projectVersionNameFirstPart || projectNewVersionNameSecondPart.get() <= projectVersionNameSecondPart) {
                    versionNameSecondPartPicker.setValue(projectVersionNameSecondPart);
                    projectNewVersionNameSecondPart.set(projectVersionNameSecondPart);
                }
            }
        });
        versionNameSecondPartPicker.setOnValueChangedListener((picker, oldVal, newVal) -> {
            projectNewVersionNameSecondPart.set(newVal);
            if (oldVal > newVal && newVal < projectVersionNameSecondPart && projectNewVersionNameFirstPart.get() < projectVersionNameFirstPart) {
                picker.setValue(projectVersionNameSecondPart);
            }
        });
        dialog.setPositiveButton(R.string.common_word_save, (v, which) -> {
            if (!UiUtils.a()) {
                binding.verCode.setText(String.valueOf(versionCodePicker.getValue()));
                binding.verName.setText(projectNewVersionNameFirstPart + "." + projectNewVersionNameSecondPart);
                v.dismiss();
            }
        });
        dialog.setNegativeButton(R.string.common_word_cancel, null);
        dialog.show();
    }

    private void syncThemeColors() {
        for (int i = 0; i < projectThemeColors.length; i++) {
            ((ThemeColorView) binding.layoutThemeColors.getChildAt(i)).color.setBackgroundColor(projectThemeColors[i]);
        }
        if (newProjectOptions != null) newProjectOptions.refreshPreview();
    }

    private void parseVersion(String toParse) {
        try {
            String[] split = toParse.split("\\.");
            projectVersionNameFirstPart = parseInt(split[0], 1);
            projectVersionNameSecondPart = parseInt(split[1], 0);
        } catch (Exception ignored) {
        }
    }

    private void pickColor(View anchorView, int colorIndex) {
        ColorPickerDialog colorPickerDialog = new ColorPickerDialog(this, projectThemeColors[colorIndex], false, false);
        colorPickerDialog.a(new ColorPickerDialog.b() {
            @Override
            public void a(int var1) {
                projectThemeColors[colorIndex] = var1;
                syncThemeColors();
                themePresetAdapter.unselectThePreviousTheme(-1);
            }

            @Override
            public void a(String var1, int var2) {
                projectThemeColors[colorIndex] = var2;
                syncThemeColors();
                themePresetAdapter.unselectThePreviousTheme(-1);
            }
        });
        colorPickerDialog.showAtLocation(anchorView, Gravity.CENTER, 0, 0);
    }

    private void showResetIconConfirmation() {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this);
        dialog.setTitle(R.string.common_word_settings);
        dialog.setIcon(R.drawable.default_icon);
        dialog.setMessage(R.string.myprojects_settings_confirm_reset_icon);
        dialog.setPositiveButton(R.string.common_word_reset, (v, which) -> {
            binding.appIcon.setImageResource(R.drawable.default_icon);
            projectHasCustomIcon = false;
            icon = null;
            FileUtil.deleteFile(getTempIconsFolderPath("temp_icons" + File.separator));
            if (newProjectOptions != null) newProjectOptions.refreshPreview();
            v.dismiss();
        });
        dialog.setNegativeButton(R.string.common_word_cancel, null);
        dialog.show();
    }

    private File getCustomIcon() {
        return new File(getCustomIconPath());
    }

    private String getCustomIconPath() {
        return wq.e() + File.separator + sc_id + File.separator + "icon.png";
    }

    private String getTempIconsFolderPath(String foldername) {
        return wq.e() + File.separator + sc_id + File.separator + foldername;
    }

    private String getIconsFolderPath() {
        return wq.e() + File.separator + sc_id + File.separator + "mipmaps" + File.separator;
    }

    private boolean isInputValid() {
        return projectPackageNameValidator.b() && projectNameValidator.b() && projectAppNameValidator.b();
    }

    private void showPackageNameChangeWarning() {
        shownPackageNameChangeWarning = true;
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this);
        dialog.setTitle(R.string.common_word_warning);
        dialog.setIcon(R.drawable.break_warning_96_red);
        dialog.setMessage(R.string.myprojects_settings_message_package_rename);
        dialog.setPositiveButton(R.string.common_word_ok, null);
        dialog.show();
    }

    private int parseInt(String input, int fallback) {
        try {
            return Integer.parseInt(input);
        } catch (Exception unused) {
            return fallback;
        }
    }

    private void animateLayoutChanges(View view) {
        var autoTransition = new AutoTransition();
        autoTransition.setDuration((short) 200);
        TransitionManager.beginDelayedTransition((ViewGroup) view, autoTransition);
    }

    private void initializeThemePresets() {
        List<ThemeManager.ThemePreset> themePresets = Arrays.asList(ThemeManager.getThemePresets());

        themePresetAdapter = new ThemePresetAdapter(this, themePresets, (theme, position) -> applyTheme(theme));

        binding.btnGenerateRandomTheme.setOnClickListener(v -> {
            themePresetAdapter.unselectThePreviousTheme(-1);
            generateRandomTheme();
        });

        binding.btnReset.setOnClickListener(v -> {
            applyTheme(ThemeManager.getDefault());
        });

        LinearLayoutManager layoutManager = new LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false);
        binding.layoutThemePresets.setLayoutManager(layoutManager);

        binding.layoutThemePresets.setAdapter(themePresetAdapter);
    }

    private void generateRandomTheme() {
        ThemeManager.ThemePreset randomTheme = ThemeManager.generateRandomTheme();
        applyTheme(randomTheme);

        SketchwareUtil.toast(Helper.getResString(R.string.theme_random_generated));
    }

    private void applyTheme(ThemeManager.ThemePreset theme) {
        projectThemeColors[0] = theme.colorAccent;
        projectThemeColors[1] = theme.colorPrimary;
        projectThemeColors[2] = theme.colorPrimaryDark;
        projectThemeColors[3] = theme.colorControlHighlight;
        projectThemeColors[4] = theme.colorControlNormal;

        syncThemeColors();
    }

    private static class ThemeColorView extends LinearLayout {

        private TextView color;
        private TextView name;

        public ThemeColorView(Context context, int tag) {
            super(context);
            initialize(context, tag);
        }

        private void initialize(Context context, int tag) {
            setTag(tag);
            wB.a(context, this, R.layout.myproject_color);
            color = findViewById(R.id.color);
            name = findViewById(R.id.name);
        }
    }

    private static class SaveProjectAsyncTask extends MA {

        private final WeakReference<MyProjectSettingActivity> activityRef;

        public SaveProjectAsyncTask(MyProjectSettingActivity activity) {
            super(activity.getApplicationContext());
            activityRef = new WeakReference<>(activity);
            activity.addTask(this);
            activity.k();
        }

        @Override
        public void a() {
            MyProjectSettingActivity activity = activityRef.get();
            if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                activity.h();
                Intent intent = activity.getIntent();
                intent.putExtra("sc_id", activity.sc_id);
                intent.putExtra("is_new", !activity.updatingExistingProject);
                intent.putExtra("index", intent.getIntExtra("index", -1));
                if (activity.pendingChoices != null) activity.pendingChoices.putResultExtras(intent);
                if (activity.seedProblems != null) {
                    mod.jbk.util.LogUtil.w("MyProjectSettingActivity", "New project options: " + activity.seedProblems);
                    SketchwareUtil.toast(activity.getString(R.string.np_seed_problems));
                }
                activity.setResult(RESULT_OK, intent);
                activity.finish();
            }
        }

        @Override
        public void b() {
            MyProjectSettingActivity activity = activityRef.get();
            if (activity == null || activity.isFinishing() || activity.isDestroyed()) {
                return;
            }

            HashMap<String, Object> data = new HashMap<>();
            data.put("sc_id", activity.sc_id);
            data.put("my_sc_pkg_name", Helper.getText(activity.binding.etPackageName));
            data.put("my_ws_name", Helper.getText(activity.binding.etProjectName));
            data.put("my_app_name", Helper.getText(activity.binding.etAppName));
            if (activity.updatingExistingProject) {
                data.put("custom_icon", activity.projectHasCustomIcon);
                data.put("isIconAdaptive", activity.isIconAdaptive);
                data.put("sc_ver_code", Helper.getText(activity.binding.verCode));
                data.put("sc_ver_name", Helper.getText(activity.binding.verName));
                data.put("sketchware_ver", DeviceUtils.d(activity.getApplicationContext()));
                for (int i = 0; i < activity.themeColorKeys.length; i++) {
                    data.put(activity.themeColorKeys[i], activity.projectThemeColors[i]);
                }
                lC.b(activity.sc_id, data);
                updateProjectResourcesContents(activity, data);
            } else {
                data.put("my_sc_reg_dt", new DateTimeUtils().a("yyyyMMddHHmmss"));
                data.put(ProjectLanguage.KEY, activity.projectLanguage);
                data.put("custom_icon", activity.projectHasCustomIcon);
                data.put("isIconAdaptive", activity.isIconAdaptive);
                data.put("sc_ver_code", Helper.getText(activity.binding.verCode));
                data.put("sc_ver_name", Helper.getText(activity.binding.verName));
                data.put("sketchware_ver", DeviceUtils.d(activity.getApplicationContext()));
                for (int i = 0; i < activity.themeColorKeys.length; i++) {
                    data.put(activity.themeColorKeys[i], activity.projectThemeColors[i]);
                }
                // Create project page: "Start from" → one of the user's saved templates
                boolean restored = false;
                if (activity.pendingSavedTemplate != null) {
                    String error = pro.sketchware.projects.manager.ProjectFiles.restoreSwb(activity.pendingSavedTemplate, activity.sc_id);
                    HashMap<String, Object> restoredData = error == null ? lC.b(activity.sc_id) : null;
                    if (restoredData != null) {
                        // the template's own icon stays unless the user chose one
                        if (!activity.projectHasCustomIcon) {
                            data.remove("custom_icon");
                            data.remove("isIconAdaptive");
                        }
                        restoredData.putAll(data);
                        lC.b(activity.sc_id, restoredData);
                        restored = true;
                    } else {
                        activity.seedProblems = "Template: " + (error == null ? "the project couldn't be read" : error);
                    }
                }
                if (!restored) lC.a(activity.sc_id, data);
                updateProjectResourcesContents(activity, data);
                wq.a(activity.getApplicationContext(), activity.sc_id);
                if (!restored) new oB().b(wq.b(activity.sc_id));
                ProjectSettings projectSettings = new ProjectSettings(activity.sc_id);
                if (!restored) {
                    projectSettings.setValue(ProjectSettings.SETTING_NEW_XML_COMMAND, ProjectSettings.SETTING_GENERIC_VALUE_TRUE);
                    projectSettings.setValue(ProjectSettings.SETTING_ENABLE_VIEWBINDING, ProjectSettings.SETTING_GENERIC_VALUE_FALSE);
                }
                projectSettings.setValue(ProjectLanguage.KEY, activity.projectLanguage);
                if (activity.pendingChoices != null) {
                    String problems = NewProjectOptions.applyAfterCreate(activity.getApplicationContext(), activity.sc_id, activity.pendingChoices);
                    if (problems != null) {
                        activity.seedProblems = activity.seedProblems == null ? problems : activity.seedProblems + "\n" + problems;
                    }
                }
            }
            try {
                FileUtil.deleteFile(activity.getTempIconsFolderPath("mipmaps" + File.separator));
                FileUtil.copyDirectory(new File(activity.getTempIconsFolderPath("temp_icons" + File.separator)), new File(activity.getIconsFolderPath()));
                FileUtil.deleteFile(activity.getTempIconsFolderPath("temp_icons" + File.separator));
            } catch (Exception e) {
                e.printStackTrace();
            }
        }

        private void updateProjectResourcesContents(MyProjectSettingActivity activity, HashMap<String, Object> data) {
            String baseDir = wq.b(activity.sc_id) + "/files/resource/values/";
            String stringsFilePath = baseDir + "strings.xml";
            String colorsFilePath = baseDir + "colors.xml";
            String newAppName = Objects.requireNonNull(data.get("my_app_name")).toString();

            if (FileUtil.isExistFile(stringsFilePath)) {
                String xmlContent = FileUtil.readFile(stringsFilePath);
                xmlContent = xmlContent.replaceAll("(<string\\s+name=\"app_name\">)(.*?)(</string>)", "$1" + newAppName + "$3");
                FileUtil.writeFile(stringsFilePath, xmlContent);
            }

            if (FileUtil.isExistFile(colorsFilePath)) {
                String xmlContent = FileUtil.readFile(colorsFilePath);
                for (int i = 0; i < activity.themeColorKeys.length; i++) {
                    String colorName = activity.themeColorLabels[i];
                    String newColor = String.format("#%06X", (0xFFFFFF & activity.projectThemeColors[i]));
                    xmlContent = xmlContent.replaceAll("(<color\\s+name=\"" + colorName + "\">)(.*?)(</color>)", "$1" + newColor + "$3");
                }
                FileUtil.writeFile(colorsFilePath, xmlContent);
            }
        }

        @Override
        public void a(String str) {
            MyProjectSettingActivity activity = activityRef.get();
            if (activity != null && !activity.isFinishing() && !activity.isDestroyed()) {
                activity.h();
            }
        }

    }
}
