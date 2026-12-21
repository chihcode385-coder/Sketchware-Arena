package pro.sketchware.projects.create;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import a.a.a.lC;
import mod.hey.studios.project.ProjectSettings;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.ai.agent.ProjectSeeder;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.projects.manager.PmUi;
import pro.sketchware.projects.manager.ProjectFiles;
import pro.sketchware.projects.manager.ProjectMeta;
import pro.sketchware.projects.manager.ProjectTemplates;
import pro.sketchware.utility.FilePathUtil;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * The extra sections of the Create project page (new projects only): start from a template, fill the form / build
 * the app with AI, Flutter platforms, SDK versions and theme, permissions, libraries, folder / tags / note, GitHub,
 * a live preview, package name checks and suggestions. {@link #applyAfterCreate} puts the choices into the project.
 */
public final class NewProjectOptions {

    /** What the options need from the page. */
    public interface Host {
        String language();

        void setLanguage(String language);

        /** accent, primary, primaryDark, controlHighlight, controlNormal */
        int[] themeColors();

        void setThemeColors(int accent, int primary, int primaryDark);

        @Nullable
        Bitmap icon();
    }

    // ------------------------------------------------------------------ result extras (→ ProjectsFragment)
    public static final String EXTRA_CURRENT_FOLDER = "np_current_folder";
    public static final String EXTRA_FOLDER = "np_folder";
    public static final String EXTRA_AI_IDEA = "np_ai_idea";
    public static final String EXTRA_AI_ROUNDS = "np_ai_rounds";
    public static final String EXTRA_GITHUB_REPO = "np_github_repo";
    public static final String EXTRA_GITHUB_PRIVATE = "np_github_private";
    public static final String EXTRA_LIBRARIES = "np_libraries";

    /** Project setting: the Flutter platforms the app is made for (comma separated; empty = all). */
    public static final String KEY_FLUTTER_PLATFORMS = "flutter_platforms";

    private static final String[] PLATFORMS = {"android", "ios", "macos", "windows", "linux", "web"};
    private static final int[] PLATFORM_TITLES = {R.string.np_platform_android, R.string.np_platform_ios,
            R.string.np_platform_macos, R.string.np_platform_windows, R.string.np_platform_linux, R.string.np_platform_web};

    private static final String[] PERMISSION_IDS = {"internet", "camera", "storage", "location", "notifications"};
    private static final int[] PERMISSION_TITLES = {R.string.np_perm_internet, R.string.np_perm_camera,
            R.string.np_perm_storage, R.string.np_perm_location, R.string.np_perm_notifications};
    private static final String[][] PERMISSIONS = {
            {"android.permission.INTERNET", "android.permission.ACCESS_NETWORK_STATE"},
            {"android.permission.CAMERA"},
            {"android.permission.READ_EXTERNAL_STORAGE", "android.permission.WRITE_EXTERNAL_STORAGE",
                    "android.permission.READ_MEDIA_IMAGES", "android.permission.READ_MEDIA_VIDEO"},
            {"android.permission.ACCESS_FINE_LOCATION", "android.permission.ACCESS_COARSE_LOCATION"},
            {"android.permission.POST_NOTIFICATIONS"}};

    private static final String[] LIBRARY_IDS = {"firebase", "retrofit", "okhttp", "glide", "room", "lottie"};
    private static final int[] LIBRARY_TITLES = {R.string.np_lib_firebase, R.string.np_lib_retrofit,
            R.string.np_lib_okhttp, R.string.np_lib_glide, R.string.np_lib_room, R.string.np_lib_lottie};
    private static final int[] LIBRARY_DESCS = {R.string.np_lib_firebase_desc, R.string.np_lib_retrofit_desc,
            R.string.np_lib_okhttp_desc, R.string.np_lib_glide_desc, R.string.np_lib_room_desc, R.string.np_lib_lottie_desc};
    private static final String[][] LIBRARY_COORDINATES = {{},
            {"com.squareup.retrofit2:retrofit:2.11.0", "com.squareup.retrofit2:converter-gson:2.11.0"},
            {"com.squareup.okhttp3:okhttp:4.12.0"},
            {"com.github.bumptech.glide:glide:4.16.0"},
            {"androidx.room:room-runtime:2.6.1"},
            {"com.airbnb.android:lottie:6.4.1"}};

    private static final int[] MIN_SDKS = {24, 26, 28, 29, 30, 31, 33, 34, 35};
    private static final int[] TARGET_SDKS = {33, 34, 35, 36, 37};
    private static final int[] ROUNDS = {0, 3, 6, -1};
    private static final int[] ROUND_TITLES = {R.string.ai_new_app_rounds_none, R.string.ai_new_app_rounds_3,
            R.string.ai_new_app_rounds_6, R.string.ai_new_app_rounds_forever};
    private static final String[] THEMES = {"DayNight", "Light", "Dark"};
    private static final int[] THEME_TITLES = {R.string.np_theme_system, R.string.np_theme_light, R.string.np_theme_dark};

    private final Activity activity;
    private final Host host;
    private final EditText appName;
    private final EditText packageName;
    private final TextInputLayout packageLayout;
    private final EditText projectName;

    // start from
    private String start = StarterTemplates.BLANK;
    @Nullable
    private ProjectTemplates.Template savedTemplate;
    private ChipGroup startChips;
    private Chip savedChip;
    private TextView startDescription;
    // AI
    private TextInputLayout aiIdea;
    private MaterialSwitch aiBuild;
    private ChipGroup aiRounds;
    private LinearProgressIndicator aiProgress;
    private MaterialButton aiFill;
    // Flutter platforms
    private View platformCard;
    private final Map<String, Chip> platformChips = new LinkedHashMap<>();
    private TextView platformWarning;
    // Android
    private View androidCard;
    private int minSdk = com.besome.sketch.Config.VAR_DEFAULT_MIN_SDK_VERSION;
    private int targetSdk = com.besome.sketch.Config.VAR_DEFAULT_TARGET_SDK_VERSION;
    private TextView minSdkRow;
    private TextView targetSdkRow;
    private MaterialSwitch material3;
    private MaterialSwitch dynamicColors;
    private ChipGroup themeChips;
    // permissions & libraries
    private final CheckBox[] permissions = new CheckBox[PERMISSION_IDS.length];
    private View librariesCard;
    private final CheckBox[] libraries = new CheckBox[LIBRARY_IDS.length];
    // organize
    private String folderId;
    private TextView folderRow;
    private ChipGroup tagChips;
    private TextInputLayout note;
    // GitHub
    private MaterialSwitch github;
    private TextInputLayout githubRepo;
    private MaterialSwitch githubPrivate;
    // preview
    private ImageView previewIcon;
    private TextView previewLabel;
    private View previewStatus;
    private TextView previewToolbar;
    private LinearLayout previewBody;
    private View previewButton;
    private View previewFab;
    private LinearLayout previewBottomBar;
    // package name
    private final Map<String, String> usedPackages = new HashMap<>();
    private boolean packageEdited;
    private boolean projectNameEdited;
    private boolean settingText;

    public NewProjectOptions(Activity activity, Host host, ViewGroup content, View afterLanguage, View beforeVersion,
                             EditText appName, EditText packageName, TextInputLayout packageLayout, EditText projectName) {
        this.activity = activity;
        this.host = host;
        this.appName = appName;
        this.packageName = packageName;
        this.packageLayout = packageLayout;
        this.projectName = projectName;
        String current = activity.getIntent().getStringExtra(EXTRA_CURRENT_FOLDER);
        folderId = current == null ? ProjectFoldersManager.ROOT : current;

        // order on the page: icon, names, language, [platforms], colors, theme presets, [preview], version,
        // [Android], [organize]. (Start from / AI / permissions / libraries / GitHub were removed from the page:
        // the user found it too crowded; their code stays for the AI "New app" sheet and later use.)
        content.addView(buildPlatformCard(), content.indexOfChild(afterLanguage) + 1);
        content.addView(buildPreviewCard(), content.indexOfChild(beforeVersion));
        content.addView(buildAndroidCard());
        content.addView(buildOrganizeCard());

        attachNameHelpers();
        onLanguageChanged(host.language());
        refreshPreview();
    }

    // ------------------------------------------------------------------ cards

    private LinearLayout card(int icon, int title, @Nullable Integer subtitle, View[] cardOut) {
        MaterialCardView card = new MaterialCardView(activity);
        card.setStrokeColor(PmUi.attrColor(activity, com.google.android.material.R.attr.colorOutline));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = PmUi.dp(activity, 13);
        card.setLayoutParams(lp);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int p = PmUi.dp(activity, 16);
        box.setPadding(p, p, p, p);
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView iv = new ImageView(activity);
        iv.setImageResource(icon);
        iv.setImageTintList(ColorStateList.valueOf(PmUi.attrColor(activity, androidx.appcompat.R.attr.colorPrimary)));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(PmUi.dp(activity, 24), PmUi.dp(activity, 24));
        ilp.setMarginEnd(PmUi.dp(activity, 8));
        header.addView(iv, ilp);
        TextView t = PmUi.text(activity, activity.getString(title), 16, true);
        header.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        box.addView(header);
        if (subtitle != null) {
            TextView s = PmUi.secondary(activity, activity.getString(subtitle));
            s.setPadding(0, PmUi.dp(activity, 6), 0, PmUi.dp(activity, 4));
            box.addView(s);
        }
        card.addView(box);
        cardOut[0] = card;
        return box;
    }

    private View[] holder() {
        return new View[1];
    }

    private View buildStartCard() {
        View[] c = holder();
        LinearLayout box = card(R.drawable.ic_mtrl_category, R.string.np_start_title, null, c);
        startChips = new ChipGroup(activity);
        startChips.setSingleSelection(true);
        startChips.setSelectionRequired(true);
        for (String id : StarterTemplates.ALL) {
            Chip chip = choiceChip(activity.getString(StarterTemplates.title(id)));
            chip.setTag(id);
            chip.setChecked(id.equals(StarterTemplates.BLANK));
            chip.setOnClickListener(v -> {
                start = id;
                savedTemplate = null;
                savedChip.setText(R.string.np_start_saved);
                refreshStart();
            });
            startChips.addView(chip);
        }
        savedChip = choiceChip(activity.getString(R.string.np_start_saved));
        savedChip.setChipIconResource(R.drawable.ic_mtrl_folder);
        savedChip.setOnClickListener(v -> pickSavedTemplate());
        startChips.addView(savedChip);
        box.addView(startChips);
        startDescription = PmUi.secondary(activity, "");
        box.addView(startDescription);
        refreshStart();
        return c[0];
    }

    private void refreshStart() {
        if (savedTemplate != null) {
            String language = savedTemplate.language.isEmpty() ? "" : " · " + savedTemplate.language;
            startDescription.setText(activity.getString(R.string.np_start_saved_desc, savedTemplate.name + language,
                    savedTemplate.description.isEmpty() ? "" : savedTemplate.description));
        } else {
            startDescription.setText(StarterTemplates.description(start));
        }
        refreshPreview();
    }

    private void pickSavedTemplate() {
        List<ProjectTemplates.Template> list = ProjectTemplates.list();
        if (list.isEmpty()) {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.np_start_saved)
                    .setMessage(R.string.np_start_saved_none)
                    .setPositiveButton(R.string.common_word_ok, null)
                    .show();
            restoreStartChip();
            return;
        }
        String[] names = new String[list.size()];
        for (int i = 0; i < names.length; i++) {
            ProjectTemplates.Template t = list.get(i);
            names[i] = t.name + (t.language.isEmpty() ? "" : " (" + t.language + ")") + " · " + ProjectFiles.formatSize(t.swb.length());
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.np_start_saved)
                .setItems(names, (d, which) -> {
                    savedTemplate = list.get(which);
                    start = StarterTemplates.BLANK;
                    savedChip.setText(savedTemplate.name);
                    savedChip.setChecked(true);
                    String language = savedTemplate.language;
                    if (ProjectLanguage.JAVA.equals(language) || ProjectLanguage.KOTLIN.equals(language)
                            || ProjectLanguage.FLUTTER.equals(language) || ProjectLanguage.WEB.equals(language)) {
                        host.setLanguage(language);
                    }
                    if (appName.getText().toString().trim().isEmpty()) appName.setText(savedTemplate.name);
                    refreshStart();
                })
                .setOnCancelListener(d -> restoreStartChip())
                .show();
    }

    private void restoreStartChip() {
        if (savedTemplate != null) return;
        for (int i = 0; i < startChips.getChildCount(); i++) {
            View v = startChips.getChildAt(i);
            if (start.equals(v.getTag())) ((Chip) v).setChecked(true);
        }
    }

    private View buildAiCard() {
        View[] c = holder();
        LinearLayout box = card(R.drawable.ic_mtrl_ai, R.string.np_ai_title, R.string.np_ai_subtitle, c);
        aiIdea = PmUi.input(activity, activity.getString(R.string.ai_new_app_idea_hint), null, true);
        box.addView(aiIdea);
        aiFill = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        aiFill.setText(R.string.np_ai_fill);
        aiFill.setIconResource(R.drawable.ic_mtrl_ai);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = PmUi.dp(activity, 8);
        box.addView(aiFill, blp);
        aiFill.setOnClickListener(v -> fillWithAi());
        aiProgress = new LinearProgressIndicator(activity);
        aiProgress.setIndeterminate(true);
        aiProgress.setVisibility(View.GONE);
        box.addView(aiProgress);
        aiBuild = materialSwitch(R.string.np_ai_build);
        box.addView(aiBuild);
        TextView roundsLabel = PmUi.secondary(activity, activity.getString(R.string.ai_new_app_rounds));
        box.addView(roundsLabel);
        aiRounds = new ChipGroup(activity);
        aiRounds.setSingleSelection(true);
        aiRounds.setSelectionRequired(true);
        for (int i = 0; i < ROUNDS.length; i++) {
            Chip chip = choiceChip(activity.getString(ROUND_TITLES[i]));
            chip.setTag(ROUNDS[i]);
            chip.setChecked(i == 1);
            aiRounds.addView(chip);
        }
        box.addView(aiRounds);
        View engine = null;
        try {
            engine = pro.sketchware.ai.agent.AgentEngine.chooser(activity);
        } catch (Throwable ignored) {
        }
        if (engine != null) box.addView(engine);
        View chooser = engine;
        Runnable sync = () -> {
            boolean on = aiBuild.isChecked();
            roundsLabel.setVisibility(on ? View.VISIBLE : View.GONE);
            aiRounds.setVisibility(on ? View.VISIBLE : View.GONE);
            if (chooser != null) chooser.setVisibility(on ? View.VISIBLE : View.GONE);
        };
        aiBuild.setOnCheckedChangeListener((b, on) -> sync.run());
        if (aiIdea.getEditText() != null) {
            aiIdea.getEditText().addTextChangedListener(new SimpleWatcher(() -> {
                boolean hasIdea = !PmUi.value(aiIdea).isEmpty();
                if (hasIdea && !aiBuild.isChecked() && !aiBuildTouched) aiBuild.setChecked(true);
                if (!hasIdea && aiBuild.isChecked() && !aiBuildTouched) aiBuild.setChecked(false);
            }));
        }
        aiBuild.setOnTouchListener((v, e) -> {
            aiBuildTouched = true;
            return false;
        });
        sync.run();
        return c[0];
    }

    private boolean aiBuildTouched;

    private View buildPlatformCard() {
        View[] c = holder();
        LinearLayout box = card(R.drawable.ic_lang_flutter, R.string.np_platforms_title, R.string.np_platforms_subtitle, c);
        ChipGroup group = new ChipGroup(activity);
        for (int i = 0; i < PLATFORMS.length; i++) {
            Chip chip = filterChip(activity.getString(PLATFORM_TITLES[i]));
            chip.setChecked(i == 0 || i == 1);
            chip.setOnCheckedChangeListener((b, on) -> refreshPlatformWarning());
            platformChips.put(PLATFORMS[i], chip);
            group.addView(chip);
        }
        box.addView(group);
        platformWarning = PmUi.secondary(activity, "");
        platformWarning.setTextColor(PmUi.attrColor(activity, androidx.appcompat.R.attr.colorError));
        box.addView(platformWarning);
        platformCard = c[0];
        refreshPlatformWarning();
        return c[0];
    }

    private void refreshPlatformWarning() {
        StringBuilder sb = new StringBuilder();
        if (isChecked("ios") || isChecked("macos")) sb.append(activity.getString(R.string.np_platforms_warn_apple));
        if (isChecked("windows")) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(activity.getString(R.string.np_platforms_warn_windows));
        }
        boolean none = true;
        for (Chip chip : platformChips.values()) if (chip.isChecked()) none = false;
        if (none) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append(activity.getString(R.string.np_platforms_none));
        }
        platformWarning.setText(sb);
        platformWarning.setVisibility(sb.length() == 0 ? View.GONE : View.VISIBLE);
    }

    private boolean isChecked(String platform) {
        Chip chip = platformChips.get(platform);
        return chip != null && chip.isChecked();
    }

    private View buildPreviewCard() {
        View[] c = holder();
        LinearLayout box = card(R.drawable.ic_mtrl_preview, R.string.np_preview_title, null, c);
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER);
        row.setPadding(0, PmUi.dp(activity, 8), 0, 0);
        // the launcher
        LinearLayout launcher = new LinearLayout(activity);
        launcher.setOrientation(LinearLayout.VERTICAL);
        launcher.setGravity(Gravity.CENTER_HORIZONTAL);
        previewIcon = new ImageView(activity);
        previewIcon.setScaleType(ImageView.ScaleType.CENTER_CROP);
        launcher.addView(previewIcon, new LinearLayout.LayoutParams(PmUi.dp(activity, 56), PmUi.dp(activity, 56)));
        previewLabel = PmUi.text(activity, "", 12, false);
        previewLabel.setGravity(Gravity.CENTER);
        previewLabel.setMaxLines(2);
        previewLabel.setPadding(0, PmUi.dp(activity, 4), 0, 0);
        launcher.addView(previewLabel, new LinearLayout.LayoutParams(PmUi.dp(activity, 84), ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.setMarginEnd(PmUi.dp(activity, 24));
        row.addView(launcher, llp);
        // the phone
        FrameLayout phone = new FrameLayout(activity);
        GradientDrawable frame = new GradientDrawable();
        frame.setCornerRadius(PmUi.dp(activity, 18));
        frame.setStroke(PmUi.dp(activity, 3), 0xFF424242);
        frame.setColor(Color.WHITE);
        phone.setBackground(frame);
        phone.setClipToOutline(true);
        int pad = PmUi.dp(activity, 3);
        phone.setPadding(pad, pad, pad, pad);
        LinearLayout screen = new LinearLayout(activity);
        screen.setOrientation(LinearLayout.VERTICAL);
        previewStatus = new View(activity);
        screen.addView(previewStatus, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PmUi.dp(activity, 10)));
        previewToolbar = PmUi.text(activity, "", 12, true);
        previewToolbar.setGravity(Gravity.CENTER_VERTICAL);
        previewToolbar.setPadding(PmUi.dp(activity, 8), 0, PmUi.dp(activity, 8), 0);
        previewToolbar.setSingleLine(true);
        screen.addView(previewToolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PmUi.dp(activity, 30)));
        previewBody = new LinearLayout(activity);
        previewBody.setOrientation(LinearLayout.VERTICAL);
        int bp = PmUi.dp(activity, 8);
        previewBody.setPadding(bp, bp, bp, bp);
        screen.addView(previewBody, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        previewBottomBar = new LinearLayout(activity);
        previewBottomBar.setGravity(Gravity.CENTER);
        for (int i = 0; i < 3; i++) {
            View dot = new View(activity);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(PmUi.dp(activity, 10), PmUi.dp(activity, 10), 1f);
            dlp.setMargins(PmUi.dp(activity, 12), 0, PmUi.dp(activity, 12), 0);
            previewBottomBar.addView(dot, dlp);
        }
        screen.addView(previewBottomBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, PmUi.dp(activity, 22)));
        phone.addView(screen, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        previewFab = new View(activity);
        FrameLayout.LayoutParams flp = new FrameLayout.LayoutParams(PmUi.dp(activity, 26), PmUi.dp(activity, 26), Gravity.BOTTOM | Gravity.END);
        flp.setMargins(0, 0, PmUi.dp(activity, 10), PmUi.dp(activity, 30));
        phone.addView(previewFab, flp);
        row.addView(phone, new LinearLayout.LayoutParams(PmUi.dp(activity, 140), PmUi.dp(activity, 250)));
        box.addView(row);
        return c[0];
    }

    /** Colors, name, icon, theme and template → the mock screen. */
    public void refreshPreview() {
        if (previewToolbar == null) return;
        int[] colors = host.themeColors();
        int accent = colors[0], primary = colors[1], primaryDark = colors[2];
        String name = appName.getText().toString().trim();
        if (name.isEmpty()) name = activity.getString(R.string.np_preview_app);
        Bitmap icon = host.icon();
        if (icon != null) previewIcon.setImageBitmap(icon);
        else previewIcon.setImageBitmap(IconMaker.textIcon(IconMaker.firstLetters(name), primary, 168));
        previewLabel.setText(name);
        boolean dark = isDarkPreview();
        int surface = dark ? 0xFF121212 : 0xFFFFFFFF;
        int line = dark ? 0xFF3A3A3A : 0xFFE0E0E0;
        previewStatus.setBackgroundColor(primaryDark);
        boolean drawer = savedTemplate == null && StarterTemplates.DRAWER.equals(start);
        previewToolbar.setText((drawer ? "≡  " : "") + name);
        previewToolbar.setBackgroundColor(primary);
        previewToolbar.setTextColor(isLight(primary) ? 0xFF212121 : Color.WHITE);
        View screen = (View) previewBody.getParent();
        screen.setBackgroundColor(surface);
        previewBody.removeAllViews();
        int lines = 3;
        if (savedTemplate == null && StarterTemplates.LOGIN.equals(start)) lines = 2;
        if (savedTemplate == null && StarterTemplates.LIST_DETAILS.equals(start)) lines = 5;
        for (int i = 0; i < lines; i++) {
            View bar = new View(activity);
            bar.setBackground(PmUi.pill(line, PmUi.dp(activity, 3)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(i == 0 ? ViewGroup.LayoutParams.MATCH_PARENT
                    : PmUi.dp(activity, 60 + 15 * (i % 3)), PmUi.dp(activity, savedTemplate == null
                    && StarterTemplates.LIST_DETAILS.equals(start) ? 16 : 8));
            lp.bottomMargin = PmUi.dp(activity, 6);
            previewBody.addView(bar, lp);
        }
        previewButton = new View(activity);
        previewButton.setBackground(PmUi.pill(material3 != null && material3.isChecked() ? primary : accent, PmUi.dp(activity, 10)));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(PmUi.dp(activity, 70), PmUi.dp(activity, 18));
        blp.topMargin = PmUi.dp(activity, 4);
        previewBody.addView(previewButton, blp);
        GradientDrawable fab = new GradientDrawable();
        fab.setShape(GradientDrawable.OVAL);
        fab.setColor(accent);
        previewFab.setBackground(fab);
        boolean bottomNav = savedTemplate == null && StarterTemplates.BOTTOM_NAV.equals(start);
        previewBottomBar.setVisibility(bottomNav ? View.VISIBLE : View.GONE);
        previewBottomBar.setBackgroundColor(dark ? 0xFF1E1E1E : 0xFFF2F2F2);
        for (int i = 0; i < previewBottomBar.getChildCount(); i++) {
            GradientDrawable dot = new GradientDrawable();
            dot.setShape(GradientDrawable.OVAL);
            dot.setColor(i == 0 ? primary : line);
            previewBottomBar.getChildAt(i).setBackground(dot);
        }
        previewFab.setVisibility(bottomNav ? View.GONE : View.VISIBLE);
    }

    private boolean isDarkPreview() {
        if (material3 == null || !material3.isChecked()) return false;
        String theme = selectedTheme();
        if ("Dark".equals(theme)) return true;
        if ("Light".equals(theme)) return false;
        return (activity.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    private static boolean isLight(int color) {
        return (0.299 * Color.red(color) + 0.587 * Color.green(color) + 0.114 * Color.blue(color)) / 255 > 0.7;
    }

    private View buildAndroidCard() {
        View[] c = holder();
        LinearLayout box = card(R.drawable.ic_mtrl_android, R.string.np_android_title, null, c);
        minSdkRow = settingRow(box, () -> pickSdk(true));
        targetSdkRow = settingRow(box, () -> pickSdk(false));
        refreshSdkRows();
        material3 = materialSwitch(R.string.np_material3);
        box.addView(material3);
        dynamicColors = materialSwitch(R.string.np_dynamic_colors);
        box.addView(dynamicColors);
        TextView hint = PmUi.secondary(activity, activity.getString(R.string.np_material3_hint));
        box.addView(hint);
        Runnable sync = () -> {
            boolean on = material3.isChecked();
            dynamicColors.setEnabled(on);
            hint.setVisibility(on ? View.GONE : View.VISIBLE);
            refreshPreview();
        };
        material3.setOnCheckedChangeListener((b, on) -> sync.run());
        sync.run();
        androidCard = c[0];
        return c[0];
    }

    private TextView settingRow(LinearLayout box, Runnable onClick) {
        TextView row = PmUi.text(activity, "", 15, false);
        int p = PmUi.dp(activity, 10);
        row.setPadding(0, p, 0, p);
        row.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.ic_mtrl_arrow_right, 0);
        row.setBackgroundResource(android.R.drawable.list_selector_background);
        row.setOnClickListener(v -> onClick.run());
        box.addView(row);
        return row;
    }

    private void refreshSdkRows() {
        minSdkRow.setText(activity.getString(R.string.np_min_sdk, minSdk, androidVersion(minSdk)));
        targetSdkRow.setText(activity.getString(R.string.np_target_sdk, targetSdk, androidVersion(targetSdk)));
    }

    private void pickSdk(boolean min) {
        int[] values = min ? MIN_SDKS : TARGET_SDKS;
        String[] labels = new String[values.length];
        int checked = 0;
        for (int i = 0; i < values.length; i++) {
            labels[i] = "API " + values[i] + " · Android " + androidVersion(values[i]);
            if (values[i] == (min ? minSdk : targetSdk)) checked = i;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(min ? R.string.np_min_sdk_title : R.string.np_target_sdk_title)
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    if (min) minSdk = values[which];
                    else targetSdk = values[which];
                    if (targetSdk < minSdk) targetSdk = Math.max(minSdk, TARGET_SDKS[0]);
                    refreshSdkRows();
                    d.dismiss();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    static String androidVersion(int api) {
        return switch (api) {
            case 21 -> "5.0";
            case 22 -> "5.1";
            case 23 -> "6";
            case 24 -> "7.0";
            case 25 -> "7.1";
            case 26 -> "8.0";
            case 27 -> "8.1";
            case 28 -> "9";
            case 29 -> "10";
            case 30 -> "11";
            case 31 -> "12";
            case 32 -> "12L";
            case 33 -> "13";
            case 34 -> "14";
            case 35 -> "15";
            case 36 -> "16";
            case 37 -> "17";
            default -> String.valueOf(api);
        };
    }

    private String selectedTheme() {
        if (themeChips == null) return "DayNight";
        View v = themeChips.findViewById(themeChips.getCheckedChipId());
        return v != null && v.getTag() instanceof String s ? s : "DayNight";
    }

    private View buildPermissionsCard() {
        View[] c = holder();
        LinearLayout box = card(R.drawable.ic_mtrl_shield_lock, R.string.np_permissions_title, R.string.np_permissions_subtitle, c);
        for (int i = 0; i < PERMISSION_IDS.length; i++) {
            CheckBox cb = new CheckBox(activity);
            cb.setText(PERMISSION_TITLES[i]);
            permissions[i] = cb;
            box.addView(cb);
        }
        return c[0];
    }

    private View buildLibrariesCard() {
        View[] c = holder();
        LinearLayout box = card(R.drawable.ic_library_books_24, R.string.np_libraries_title, R.string.np_libraries_subtitle, c);
        for (int i = 0; i < LIBRARY_IDS.length; i++) {
            CheckBox cb = new CheckBox(activity);
            cb.setText(activity.getString(LIBRARY_TITLES[i]) + "\n" + activity.getString(LIBRARY_DESCS[i]));
            int index = i;
            cb.setOnCheckedChangeListener((b, on) -> {
                // Retrofit, Glide & co. are downloaded from Maven: they need the internet permission anyway
                if (on && index > 0 && !permissions[0].isChecked()) permissions[0].setChecked(true);
            });
            libraries[i] = cb;
            box.addView(cb);
        }
        librariesCard = c[0];
        return c[0];
    }

    private View buildOrganizeCard() {
        View[] c = holder();
        LinearLayout box = card(R.drawable.ic_mtrl_folder, R.string.np_organize_title, null, c);
        folderRow = settingRow(box, this::pickFolder);
        refreshFolderRow();
        box.addView(PmUi.secondary(activity, activity.getString(R.string.np_tags)));
        tagChips = new ChipGroup(activity);
        for (ProjectMeta.Tag tag : ProjectMeta.tags()) tagChips.addView(tagChip(tag));
        Chip add = new Chip(activity);
        add.setText(R.string.np_tag_new);
        colorChip(add);
        add.setChipIconResource(R.drawable.ic_mtrl_add);
        add.setChipIconVisible(true);
        add.setOnClickListener(v -> newTag(add));
        tagChips.addView(add);
        box.addView(tagChips);
        note = PmUi.input(activity, activity.getString(R.string.np_note_hint), null, true);
        box.addView(note);
        return c[0];
    }

    private Chip tagChip(ProjectMeta.Tag tag) {
        Chip chip = filterChip(tag.name);
        chip.setTag(tag.id);
        chip.setChipIconResource(R.drawable.ic_mtrl_label);
        chip.setChipIconTint(ColorStateList.valueOf(tag.color));
        chip.setChipIconVisible(true);
        return chip;
    }

    private void newTag(Chip addChip) {
        TextInputLayout input = PmUi.input(activity, activity.getString(R.string.np_tag_name), null, false);
        LinearLayout box = PmUi.vertical(activity, 24);
        box.addView(input);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.np_tag_new)
                .setView(box)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String name = PmUi.value(input);
                    if (name.isEmpty()) return;
                    int color = ProjectMeta.TAG_COLORS[ProjectMeta.tags().size() % ProjectMeta.TAG_COLORS.length];
                    ProjectMeta.Tag tag = ProjectMeta.addTag(name, color);
                    if (tag == null) return;
                    Chip chip = tagChip(tag);
                    chip.setChecked(true);
                    tagChips.addView(chip, tagChips.indexOfChild(addChip));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void refreshFolderRow() {
        String name;
        if (ProjectFoldersManager.isRoot(folderId)) {
            name = activity.getString(R.string.common_word_projects);
        } else {
            StringBuilder sb = new StringBuilder(activity.getString(R.string.common_word_projects));
            for (String part : ProjectFoldersManager.getInstance().getPathNames(folderId)) sb.append(" / ").append(part);
            name = sb.toString();
        }
        folderRow.setText(activity.getString(R.string.np_folder, name));
    }

    private void pickFolder() {
        List<ProjectFoldersManager.FolderEntry> tree = ProjectFoldersManager.getInstance().getFolderTree();
        List<String> ids = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        ids.add(ProjectFoldersManager.ROOT);
        labels.add(activity.getString(R.string.common_word_projects));
        for (ProjectFoldersManager.FolderEntry e : tree) {
            ids.add(e.folder.id);
            StringBuilder indent = new StringBuilder();
            for (int i = 0; i <= e.depth; i++) indent.append("    ");
            labels.add(indent + e.folder.name);
        }
        labels.add("+ " + activity.getString(R.string.np_folder_new));
        int checked = Math.max(0, ids.indexOf(folderId));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.np_folder_title)
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                    d.dismiss();
                    if (which == ids.size()) {
                        newFolder();
                        return;
                    }
                    folderId = ids.get(which);
                    refreshFolderRow();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void newFolder() {
        TextInputLayout input = PmUi.input(activity, activity.getString(R.string.np_folder_name), null, false);
        LinearLayout box = PmUi.vertical(activity, 24);
        box.addView(input);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.np_folder_new)
                .setView(box)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String name = PmUi.value(input);
                    if (name.isEmpty()) return;
                    ProjectFoldersManager manager = ProjectFoldersManager.getInstance();
                    if (manager.nameExists(folderId, name, null)) {
                        SketchwareUtil.toastError(activity.getString(R.string.np_folder_exists));
                        return;
                    }
                    ProjectFoldersManager.Folder folder = manager.createFolder(folderId, name);
                    if (folder != null) {
                        folderId = folder.id;
                        refreshFolderRow();
                    }
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private View buildGitHubCard() {
        View[] c = holder();
        LinearLayout box = card(R.drawable.ic_github, R.string.np_github_title, R.string.np_github_subtitle, c);
        github = materialSwitch(R.string.np_github_upload);
        box.addView(github);
        githubRepo = PmUi.input(activity, activity.getString(R.string.project_upload_github_repo), null, false);
        box.addView(githubRepo);
        githubPrivate = materialSwitch(R.string.np_github_private);
        githubPrivate.setChecked(true);
        box.addView(githubPrivate);
        Runnable sync = () -> {
            boolean on = github.isChecked();
            githubRepo.setVisibility(on ? View.VISIBLE : View.GONE);
            githubPrivate.setVisibility(on ? View.VISIBLE : View.GONE);
            if (on && PmUi.value(githubRepo).isEmpty() && githubRepo.getEditText() != null) {
                githubRepo.getEditText().setText(projectName.getText().toString().trim());
            }
        };
        github.setOnCheckedChangeListener((b, on) -> {
            if (on) {
                pro.sketchware.activities.github.GitHubClient client = pro.sketchware.activities.github.GitHubClient.get(activity);
                if (!client.isSignedIn()) {
                    b.setChecked(false);
                    SketchwareUtil.toast(activity.getString(R.string.build_system_github_sign_in));
                    activity.startActivity(new Intent(activity, pro.sketchware.activities.github.GitHubActivity.class));
                    return;
                }
            }
            sync.run();
        });
        sync.run();
        return c[0];
    }

    // ------------------------------------------------------------------ widgets

    private Chip choiceChip(String text) {
        Chip chip = new Chip(activity);
        chip.setChipDrawable(com.google.android.material.chip.ChipDrawable.createFromAttributes(activity, null, 0,
                com.google.android.material.R.style.Widget_Material3_Chip_Filter));
        chip.setId(View.generateViewId());
        chip.setText(text);
        chip.setCheckable(true);
        colorChip(chip);
        return chip;
    }

    /**
     * Explicit colors: a chip made in code doesn't get the theme's text colors on every device (the text was
     * white on a white chip).
     */
    private void colorChip(Chip chip) {
        int[][] states = {{android.R.attr.state_checked}, {}};
        int onSurface = PmUi.attrColor(activity, com.google.android.material.R.attr.colorOnSurface);
        int onSecondaryContainer = PmUi.attrColor(activity, com.google.android.material.R.attr.colorOnSecondaryContainer);
        int secondaryContainer = PmUi.attrColor(activity, com.google.android.material.R.attr.colorSecondaryContainer);
        int surface = PmUi.attrColor(activity, com.google.android.material.R.attr.colorSurface);
        int outline = PmUi.attrColor(activity, com.google.android.material.R.attr.colorOutline);
        chip.setTextColor(new ColorStateList(states, new int[]{onSecondaryContainer, onSurface}));
        chip.setChipBackgroundColor(new ColorStateList(states, new int[]{secondaryContainer, surface}));
        chip.setChipStrokeColor(new ColorStateList(states, new int[]{secondaryContainer, outline}));
        chip.setChipStrokeWidth(PmUi.dp(activity, 1));
        chip.setCheckedIconTint(ColorStateList.valueOf(onSecondaryContainer));
        chip.setChipIconTint(ColorStateList.valueOf(onSurface));
        chip.setCloseIconTint(ColorStateList.valueOf(onSurface));
    }

    private Chip filterChip(String text) {
        Chip chip = new Chip(activity);
        chip.setChipDrawable(com.google.android.material.chip.ChipDrawable.createFromAttributes(activity, null, 0,
                com.google.android.material.R.style.Widget_Material3_Chip_Filter));
        chip.setId(View.generateViewId());
        chip.setText(text);
        chip.setCheckable(true);
        chip.setCheckedIconVisible(true);
        colorChip(chip);
        return chip;
    }

    private MaterialSwitch materialSwitch(int text) {
        MaterialSwitch s = new MaterialSwitch(activity);
        s.setText(text);
        s.setPadding(0, PmUi.dp(activity, 6), 0, PmUi.dp(activity, 6));
        return s;
    }

    private static final class SimpleWatcher implements TextWatcher {
        private final Runnable onChange;

        SimpleWatcher(Runnable onChange) {
            this.onChange = onChange;
        }

        @Override
        public void beforeTextChanged(CharSequence s, int start, int count, int after) {
        }

        @Override
        public void onTextChanged(CharSequence s, int start, int before, int count) {
        }

        @Override
        public void afterTextChanged(Editable s) {
            onChange.run();
        }
    }

    // ------------------------------------------------------------------ language

    public void onLanguageChanged(String language) {
        boolean flutter = ProjectLanguage.FLUTTER.equals(language);
        boolean web = ProjectLanguage.WEB.equals(language);
        if (platformCard != null) platformCard.setVisibility(flutter ? View.VISIBLE : View.GONE);
        if (androidCard != null) androidCard.setVisibility(flutter || web ? View.GONE : View.VISIBLE);
        if (librariesCard != null) librariesCard.setVisibility(flutter || web ? View.GONE : View.VISIBLE);
    }

    // ------------------------------------------------------------------ names: package checks & suggestions

    private void attachNameHelpers() {
        PmUi.EXECUTOR.execute(() -> {
            Map<String, String> used = new HashMap<>();
            try {
                for (HashMap<String, Object> project : lC.a()) {
                    Object pkg = project.get("my_sc_pkg_name");
                    Object name = project.get("my_app_name");
                    if (pkg != null) used.put(pkg.toString(), name == null ? pkg.toString() : name.toString());
                }
            } catch (Throwable ignored) {
            }
            activity.runOnUiThread(() -> {
                usedPackages.putAll(used);
                checkPackage();
            });
        });
        appName.addTextChangedListener(new SimpleWatcher(() -> {
            if (settingText) return;
            suggestNames();
            refreshPreview();
        }));
        packageName.addTextChangedListener(new SimpleWatcher(() -> {
            if (!settingText && packageName.hasFocus()) packageEdited = true;
            checkPackage();
        }));
        projectName.addTextChangedListener(new SimpleWatcher(() -> {
            if (!settingText && projectName.hasFocus()) projectNameEdited = true;
        }));
    }

    private void suggestNames() {
        String app = appName.getText().toString().trim();
        String project = toProjectName(app);
        if (project.isEmpty()) return;
        settingText = true;
        try {
            if (!projectNameEdited) projectName.setText(project);
            if (!packageEdited) {
                String base = "com.my." + project.toLowerCase(Locale.ROOT);
                String pkg = base;
                int n = 2;
                while (usedPackages.containsKey(pkg) && n < 100) pkg = base + n++;
                packageName.setText(pkg);
            }
        } finally {
            settingText = false;
        }
    }

    /** "Todo List!" → "TodoList" (letters and digits, starting with a letter). */
    static String toProjectName(String appName) {
        StringBuilder sb = new StringBuilder();
        boolean upper = true;
        for (char c : appName.toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9')) {
                if (sb.length() == 0 && c >= '0' && c <= '9') sb.append("App");
                sb.append(upper ? Character.toUpperCase(c) : c);
                upper = false;
            } else {
                upper = true;
            }
        }
        return sb.length() > 30 ? sb.substring(0, 30) : sb.toString();
    }

    private void checkPackage() {
        String pkg = packageName.getText().toString().trim();
        String helper = null;
        if (!pkg.isEmpty()) {
            if (!pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")) {
                helper = activity.getString(R.string.np_package_format);
            } else if (usedPackages.containsKey(pkg)) {
                helper = activity.getString(R.string.np_package_used, usedPackages.get(pkg));
            } else if (pkg.startsWith("com.my.newproject")) {
                helper = activity.getString(R.string.np_package_default);
            } else if (pkg.startsWith("com.example.") || pkg.startsWith("com.android.") || pkg.startsWith("android.")) {
                helper = activity.getString(R.string.np_package_reserved);
            }
        }
        if (helper == null) helper = activity.getString(R.string.np_package_ok);
        packageLayout.setHelperTextEnabled(true);
        packageLayout.setHelperText(helper);
    }

    // ------------------------------------------------------------------ AI: fill the form

    private void fillWithAi() {
        String idea = PmUi.value(aiIdea);
        if (idea.length() < 8) {
            aiIdea.setError(activity.getString(R.string.ai_new_app_idea_short));
            return;
        }
        aiIdea.setError(null);
        AiAssistant.ensureConfigured(activity, () -> {
            AiClient client = AiAssistant.client(activity);
            if (client == null) return;
            aiFill.setEnabled(false);
            aiProgress.setVisibility(View.VISIBLE);
            String language = host.language();
            PmUi.EXECUTOR.execute(() -> {
                String answer = null;
                Throwable error = null;
                try {
                    answer = client.ask(AI_SYSTEM, "Language: " + language + "\nApp description:\n" + idea
                            + "\nAnswer in the user's language for app_name and note (" + AiAssistant.userLanguage() + ").");
                } catch (Throwable e) {
                    error = e;
                }
                String finalAnswer = answer;
                Throwable finalError = error;
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    aiFill.setEnabled(true);
                    aiProgress.setVisibility(View.GONE);
                    if (finalError != null) {
                        SketchwareUtil.toastError(String.valueOf(finalError.getMessage()));
                        return;
                    }
                    try {
                        applyAiAnswer(parseJson(finalAnswer));
                        SketchwareUtil.toast(activity.getString(R.string.np_ai_filled));
                    } catch (Exception e) {
                        SketchwareUtil.toastError(activity.getString(R.string.np_ai_bad_answer));
                    }
                });
            });
        });
    }

    private static final String AI_SYSTEM = "You set up a new Android app project in Sketchware (a visual app builder). "
            + "Reply with ONE JSON object and nothing else: {\"app_name\": short app name, \"project_name\": "
            + "letters/digits only, starts with a letter, \"package\": a valid Java package like com.yourname.app (lowercase, "
            + "not com.example), \"colors\": {\"primary\": \"#RRGGBB\", \"primary_dark\": \"#RRGGBB\", \"accent\": \"#RRGGBB\"}, "
            + "\"template\": one of blank, login, bottom_nav, drawer, list_details, settings, "
            + "\"permissions\": array of internet, camera, storage, location, notifications (only what the app needs), "
            + "\"libraries\": array of firebase, retrofit, okhttp, glide, room, lottie (only what helps), "
            + "\"material3\": true/false, \"theme\": system, light or dark, \"note\": one sentence about the app}.";

    private static JSONObject parseJson(@Nullable String answer) throws Exception {
        if (answer == null) throw new Exception("empty");
        String text = AiClient.stripThinking(answer);
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) throw new Exception("no JSON");
        return new JSONObject(text.substring(start, end + 1));
    }

    private void applyAiAnswer(JSONObject o) {
        String name = o.optString("app_name").trim();
        String project = toProjectName(o.optString("project_name", name));
        String pkg = o.optString("package").trim().toLowerCase(Locale.ROOT);
        settingText = true;
        try {
            if (!name.isEmpty()) appName.setText(name);
            if (!project.isEmpty()) {
                projectName.setText(project);
                projectNameEdited = true;
            }
            if (pkg.matches("[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+") && !pkg.startsWith("com.example.")) {
                packageName.setText(pkg);
                packageEdited = true;
            }
        } finally {
            settingText = false;
        }
        if (project.isEmpty() || !packageEdited) suggestNames();
        JSONObject colors = o.optJSONObject("colors");
        if (colors != null) {
            int[] current = host.themeColors();
            host.setThemeColors(color(colors.optString("accent"), current[0]), color(colors.optString("primary"), current[1]),
                    color(colors.optString("primary_dark"), current[2]));
        }
        String template = StarterTemplates.fromAi(o.optString("template"));
        if (template != null) {
            savedTemplate = null;
            savedChip.setText(R.string.np_start_saved);
            start = template;
            for (int i = 0; i < startChips.getChildCount(); i++) {
                View v = startChips.getChildAt(i);
                if (template.equals(v.getTag())) ((Chip) v).setChecked(true);
            }
            refreshStart();
        }
        JSONArray perms = o.optJSONArray("permissions");
        if (perms != null) {
            for (int i = 0; i < PERMISSION_IDS.length; i++) permissions[i].setChecked(contains(perms, PERMISSION_IDS[i]));
        }
        JSONArray libs = o.optJSONArray("libraries");
        if (libs != null) {
            for (int i = 0; i < LIBRARY_IDS.length; i++) libraries[i].setChecked(contains(libs, LIBRARY_IDS[i]));
        }
        if (o.has("material3")) material3.setChecked(o.optBoolean("material3"));
        String theme = o.optString("theme").toLowerCase(Locale.ROOT);
        String themeId = theme.contains("dark") ? "Dark" : theme.contains("light") ? "Light" : "DayNight";
        for (int i = 0; i < themeChips.getChildCount(); i++) {
            View v = themeChips.getChildAt(i);
            if (themeId.equals(v.getTag())) ((Chip) v).setChecked(true);
        }
        String noteText = o.optString("note").trim();
        if (!noteText.isEmpty() && PmUi.value(note).isEmpty() && note.getEditText() != null) note.getEditText().setText(noteText);
        refreshPreview();
    }

    private static boolean contains(JSONArray array, String value) {
        for (int i = 0; i < array.length(); i++) {
            if (value.equalsIgnoreCase(array.optString(i).trim())) return true;
        }
        return false;
    }

    private static int color(String hex, int fallback) {
        try {
            if (hex == null || hex.isEmpty()) return fallback;
            return Color.parseColor(hex.startsWith("#") ? hex : "#" + hex) | 0xFF000000;
        } catch (Exception e) {
            return fallback;
        }
    }

    // ------------------------------------------------------------------ creating the project

    /** The saved template to restore instead of creating an empty project, or null. */
    @Nullable
    public File savedTemplateFile() {
        return savedTemplate == null ? null : savedTemplate.swb;
    }

    /** Checks before creating; false = the page shows why. */
    public boolean validate() {
        if (ProjectLanguage.FLUTTER.equals(host.language())) {
            boolean any = false;
            for (Chip chip : platformChips.values()) if (chip.isChecked()) any = true;
            if (!any) {
                SketchwareUtil.toastError(activity.getString(R.string.np_platforms_none));
                return false;
            }
        }
        if (github != null && github.isChecked() && PmUi.value(githubRepo).isEmpty()) {
            githubRepo.setError(activity.getString(R.string.project_upload_github_repo));
            return false;
        }
        return true;
    }

    /** Snapshot of the choices, taken on the main thread before the background work starts. */
    public Choices choices() {
        Choices c = new Choices();
        c.language = host.language();
        c.template = savedTemplate == null ? start : StarterTemplates.BLANK;
        boolean flutter = ProjectLanguage.FLUTTER.equals(c.language);
        if (flutter) {
            StringBuilder sb = new StringBuilder();
            for (Map.Entry<String, Chip> e : platformChips.entrySet()) {
                if (!e.getValue().isChecked()) continue;
                if (sb.length() > 0) sb.append(',');
                sb.append(e.getKey());
            }
            c.platforms = sb.toString();
        } else {
            c.minSdk = minSdk;
            c.targetSdk = targetSdk;
            c.material3 = material3.isChecked();
            c.dynamicColors = dynamicColors.isChecked();
            c.theme = selectedTheme();
            if (libraries[0] != null) c.firebase = libraries[0].isChecked();
            for (int i = 1; i < LIBRARY_IDS.length; i++) {
                if (libraries[i] != null && libraries[i].isChecked()) {
                    for (String coordinate : LIBRARY_COORDINATES[i]) c.libraries.add(coordinate);
                }
            }
        }
        for (int i = 0; i < PERMISSION_IDS.length; i++) {
            if (permissions[i] != null && permissions[i].isChecked()) for (String p : PERMISSIONS[i]) c.permissions.add(p);
        }
        for (int i = 0; i < tagChips.getChildCount(); i++) {
            View v = tagChips.getChildAt(i);
            if (v instanceof Chip chip && chip.isChecked() && chip.getTag() instanceof String id) c.tags.add(id);
        }
        c.note = PmUi.value(note);
        c.folderId = folderId;
        String idea = aiIdea == null ? "" : PmUi.value(aiIdea);
        if (aiBuild != null && aiBuild.isChecked() && idea.length() >= 8) {
            c.aiIdea = idea;
            View checked = aiRounds.findViewById(aiRounds.getCheckedChipId());
            c.aiRounds = checked != null && checked.getTag() instanceof Integer n ? n : 3;
        }
        if (github != null && github.isChecked()) {
            c.githubRepo = PmUi.value(githubRepo);
            c.githubPrivate = githubPrivate.isChecked();
        }
        return c;
    }

    public static final class Choices {
        String language;
        String template = StarterTemplates.BLANK;
        String platforms;
        int minSdk = com.besome.sketch.Config.VAR_DEFAULT_MIN_SDK_VERSION;
        int targetSdk = com.besome.sketch.Config.VAR_DEFAULT_TARGET_SDK_VERSION;
        boolean material3;
        boolean dynamicColors;
        String theme = "DayNight";
        boolean firebase;
        final ArrayList<String> libraries = new ArrayList<>();
        final List<String> permissions = new ArrayList<>();
        final List<String> tags = new ArrayList<>();
        String note = "";
        String folderId = ProjectFoldersManager.ROOT;
        @Nullable
        String aiIdea;
        int aiRounds = 3;
        @Nullable
        String githubRepo;
        boolean githubPrivate = true;

        /** Into the result of the page: ProjectsFragment does what needs the main screen. */
        public void putResultExtras(Intent intent) {
            intent.putExtra(EXTRA_FOLDER, folderId);
            if (aiIdea != null) {
                intent.putExtra(EXTRA_AI_IDEA, aiIdea);
                intent.putExtra(EXTRA_AI_ROUNDS, aiRounds);
            }
            if (githubRepo != null) {
                intent.putExtra(EXTRA_GITHUB_REPO, githubRepo);
                intent.putExtra(EXTRA_GITHUB_PRIVATE, githubPrivate);
            }
            if (!libraries.isEmpty()) intent.putStringArrayListExtra(EXTRA_LIBRARIES, libraries);
        }
    }

    /**
     * Puts the choices into the just-created project (background thread): settings, permissions, template screens,
     * theme / library switches, tags and note.
     *
     * @return problems to show (null = none)
     */
    @Nullable
    public static String applyAfterCreate(Context context, String scId, Choices c) {
        StringBuilder problems = new StringBuilder();
        try {
            ProjectSettings settings = new ProjectSettings(scId);
            if (c.platforms != null) settings.setValue(KEY_FLUTTER_PLATFORMS, c.platforms);
            if (c.minSdk != com.besome.sketch.Config.VAR_DEFAULT_MIN_SDK_VERSION) {
                settings.setValue(ProjectSettings.SETTING_MINIMUM_SDK_VERSION, String.valueOf(c.minSdk));
            }
            if (c.targetSdk != com.besome.sketch.Config.VAR_DEFAULT_TARGET_SDK_VERSION) {
                settings.setValue(ProjectSettings.SETTING_TARGET_SDK_VERSION, String.valueOf(c.targetSdk));
            }
        } catch (Throwable e) {
            problems.append("Settings: ").append(e.getMessage()).append('\n');
        }
        if (!c.permissions.isEmpty()) {
            try {
                String path = new FilePathUtil().getPathPermission(scId);
                List<String> list = new ArrayList<>();
                String old = FileUtil.isExistFile(path) ? FileUtil.readFile(path) : "";
                if (!old.trim().isEmpty()) {
                    JSONArray array = new JSONArray(old);
                    for (int i = 0; i < array.length(); i++) list.add(array.getString(i));
                }
                for (String p : c.permissions) if (!list.contains(p)) list.add(p);
                FileUtil.writeFile(path, new JSONArray(list).toString());
            } catch (Throwable e) {
                problems.append("Permissions: ").append(e.getMessage()).append('\n');
            }
        }
        ProjectSeeder.Plan plan = new ProjectSeeder.Plan();
        StarterTemplates.addTo(c.template, plan);
        plan.material3 = c.material3;
        plan.dynamicColors = c.dynamicColors;
        plan.theme = c.theme;
        plan.firebase = c.firebase;
        if (!plan.isEmpty()) {
            try {
                String seedProblems = ProjectSeeder.apply(context, scId, plan);
                if (seedProblems != null) problems.append(seedProblems);
            } catch (Throwable e) {
                problems.append("Template: ").append(e.getMessage()).append('\n');
            }
        }
        try {
            if (!c.tags.isEmpty()) ProjectMeta.setProjectTags(scId, c.tags);
            if (!c.note.isEmpty()) ProjectMeta.setNotes(scId, c.note);
        } catch (Throwable e) {
            problems.append("Tags / note: ").append(e.getMessage()).append('\n');
        }
        return problems.length() == 0 ? null : problems.toString().trim();
    }

    /** The Flutter platforms chosen when the project was created (null = all). */
    @Nullable
    public static List<String> flutterPlatforms(String scId) {
        try {
            String value = new ProjectSettings(scId).getValue(KEY_FLUTTER_PLATFORMS, "");
            if (value == null || value.trim().isEmpty()) return null;
            List<String> out = new ArrayList<>();
            for (String p : value.split(",")) if (!p.trim().isEmpty()) out.add(p.trim());
            return out.isEmpty() ? null : out;
        } catch (Throwable e) {
            return null;
        }
    }
}
