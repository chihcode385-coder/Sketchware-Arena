package pro.sketchware.apk.module;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.provider.Settings;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import pro.sketchware.R;
import pro.sketchware.devices.DeviceUi;
import pro.sketchware.modules.AndroidModulesActivity;
import pro.sketchware.modules.ModuleBuildMerger;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Design drawer → APK → Module: pick an APK (phone storage, an installed app, or the system picker), then turn it into
 * an Android library module of the current project (disabled until enabled in Android Modules) or a ZIP with an
 * Android Studio project. Decompiling runs in {@link ApkDecompileService} (own process).
 */
public class ApkToModuleActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    /** from the "finished" notification: show the last job */
    public static final String EXTRA_SHOW_LAST = "show_last";

    private static final String PREFS = "apk_module";
    private static final String PREF_KOTLIN = "kotlin";
    private static final String PREF_KOTLIN_LIBRARIES = "kotlin_libraries";

    private static final int MODE_FILES = 0;
    private static final int MODE_APPS = 1;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private String scId;
    private int mode = MODE_FILES;
    private File dir;
    private boolean showSystemApps;
    private String filter = "";
    private List<AppEntry> apps;

    private MaterialToolbar toolbar;
    private LinearProgressIndicator loading;
    private LinearLayout list;
    private TextInputLayout search;
    private MenuItem systemAppsItem;

    /* the job: the service runs it in the background; this screen attaches to it (bind + register) */
    private ServiceConnection connection;
    private boolean finished;
    @Nullable
    private String jobId;
    private String jobMode = ApkDecompileService.MODE_ZIP;
    private final Messenger incoming = new Messenger(new Handler(Looper.getMainLooper()) {
        @Override
        public void handleMessage(Message msg) {
            dispatch(msg.what, msg.getData());
        }
    });
    private final ActivityResultLauncher<String> notificationPermission = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), granted -> {
            });
    private LinearLayout browser;
    private ApkJobPanel panel;
    private String browserTitle;
    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            if (panel == null || !panel.isRunning()) return;
            panel.tick();
            main.postDelayed(this, 1000);
        }
    };

    private final ActivityResultLauncher<String> pickApk = registerForActivityResult(new ActivityResultContracts.GetContent(),
            uri -> {
                if (uri != null) copyPicked(uri);
            });

    public static Intent intent(Context context, String scId) {
        return new Intent(context, ApkToModuleActivity.class).putExtra(EXTRA_SC_ID, scId);
    }

    private static final class AppEntry {
        String label;
        String packageName;
        String version;
        String apk;
        boolean system;
        boolean split;
        long size;
        Drawable icon;
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        dir = Environment.getExternalStorageDirectory();

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.apkmod_title);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        Menu menu = toolbar.getMenu();
        menu.add(Menu.NONE, 1, Menu.NONE, R.string.apkmod_pick).setIcon(R.drawable.ic_mtrl_apk_document)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        systemAppsItem = menu.add(Menu.NONE, 2, Menu.NONE, R.string.apkmod_system_apps).setCheckable(true);
        systemAppsItem.setVisible(false);
        menu.add(Menu.NONE, 4, Menu.NONE, R.string.apkmod_settings).setIcon(R.drawable.ic_mtrl_tune)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, 3, Menu.NONE, R.string.apkmod_refresh);
        toolbar.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1 -> pickApk.launch("*/*");
                case 2 -> {
                    showSystemApps = !showSystemApps;
                    item.setChecked(showSystemApps);
                    renderApps();
                }
                case 3 -> {
                    apps = null;
                    reload();
                }
                case 4 -> ApkDecompileSettings.show(this, getSharedPreferences(PREFS, MODE_PRIVATE), null);
                default -> {
                    return false;
                }
            }
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeviceUi.dp(this, 56)));
        browser = new LinearLayout(this);
        browser.setOrientation(LinearLayout.VERTICAL);
        root.addView(browser, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        panel = new ApkJobPanel(this);
        panel.view.setVisibility(View.GONE);
        root.addView(panel.view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        MaterialButtonToggleGroup tabs = new MaterialButtonToggleGroup(this);
        tabs.setSingleSelection(true);
        tabs.setSelectionRequired(true);
        MaterialButton files = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        files.setId(View.generateViewId());
        files.setText(R.string.apkmod_tab_files);
        files.setIconResource(R.drawable.ic_mtrl_folder);
        MaterialButton installed = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        installed.setId(View.generateViewId());
        installed.setText(R.string.apkmod_tab_apps);
        installed.setIconResource(R.drawable.ic_mtrl_android);
        tabs.addView(files, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tabs.addView(installed, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        tabs.check(files.getId());
        tabs.addOnButtonCheckedListener((group, id, checked) -> {
            if (!checked) return;
            mode = id == installed.getId() ? MODE_APPS : MODE_FILES;
            reload();
        });
        LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tp.setMargins(DeviceUi.dp(this, 12), 0, DeviceUi.dp(this, 12), 0);
        browser.addView(tabs, tp);

        search = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        search.setHint(getString(R.string.apkmod_search));
        search.setStartIconDrawable(R.drawable.ic_mtrl_search);
        TextInputEditText searchEdit = new TextInputEditText(search.getContext());
        searchEdit.setSingleLine(true);
        searchEdit.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                filter = s.toString().trim().toLowerCase(Locale.ROOT);
                renderApps();
            }
        });
        search.addView(searchEdit);
        search.setVisibility(View.GONE);
        LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sp.setMargins(DeviceUi.dp(this, 12), DeviceUi.dp(this, 4), DeviceUi.dp(this, 12), 0);
        browser.addView(search, sp);

        loading = new LinearProgressIndicator(this);
        loading.setIndeterminate(true);
        loading.setVisibility(View.INVISIBLE);
        browser.addView(loading);
        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(DeviceUi.dp(this, 12), 0, DeviceUi.dp(this, 12), DeviceUi.dp(this, 24));
        scroll.addView(list);
        browser.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (panel.view.getVisibility() == View.VISIBLE) {
                    if (panel.isRunning()) leaveRunning();
                    else showBrowser();
                    return;
                }
                File parent = dir.getParentFile();
                if (mode == MODE_FILES && parent != null && !dir.equals(Environment.getExternalStorageDirectory()) && parent.canRead()) {
                    dir = parent;
                    reload();
                } else {
                    finish();
                }
            }
        });
        reload();
        if (getIntent().getBooleanExtra(EXTRA_SHOW_LAST, false)) showLastJob();
        /* a job that runs in the background: its screen again */
        attach();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if (intent.getBooleanExtra(EXTRA_SHOW_LAST, false) && (panel == null || !panel.isRunning())) showLastJob();
    }

    private void reload() {
        boolean apps = mode == MODE_APPS;
        search.setVisibility(apps ? View.VISIBLE : View.GONE);
        systemAppsItem.setVisible(apps);
        if (apps) loadApps();
        else renderFiles();
    }

    // ------------------------------------------------------------------ files

    private void renderFiles() {
        toolbar.setSubtitle(dir.getAbsolutePath());
        list.removeAllViews();
        LinearLayout box = DeviceUi.box(this);
        File storage = Environment.getExternalStorageDirectory();
        File parent = dir.getParentFile();
        if (!dir.equals(storage) && parent != null && parent.canRead()) {
            LinearLayout upRow = DeviceUi.row(this, R.drawable.ic_mtrl_folder_open, "..", getString(R.string.apkmod_up));
            DeviceUi.clickable(upRow);
            upRow.setOnClickListener(v -> {
                dir = parent;
                renderFiles();
            });
            box.addView(upRow);
        }
        File[] children = dir.listFiles(f -> !f.isHidden() && (f.isDirectory() || isApkFile(f.getName())));
        if (children == null) {
            box.addView(DeviceUi.secondary(this, getString(R.string.apkmod_no_access)));
            if (Build.VERSION.SDK_INT >= 30 && !Environment.isExternalStorageManager()) {
                box.addView(DeviceUi.textButton(this, R.string.apkmod_grant, v -> {
                    try {
                        startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                Uri.parse("package:" + getPackageName())));
                    } catch (Exception e) {
                        startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION));
                    }
                }));
            }
            list.addView(DeviceUi.card(this, box));
            return;
        }
        /* APKs first (what this screen is for), then folders, each by name */
        Arrays.sort(children, Comparator.<File>comparingInt(f -> f.isDirectory() ? 1 : 0)
                .thenComparing(f -> f.getName().toLowerCase(Locale.ROOT)));
        int apks = 0;
        for (File f : children) {
            if (f.isDirectory()) {
                LinearLayout row = DeviceUi.row(this, R.drawable.ic_mtrl_folder, f.getName(), null);
                DeviceUi.clickable(row);
                row.setOnClickListener(v -> {
                    dir = f;
                    renderFiles();
                });
                box.addView(row);
            } else {
                apks++;
                LinearLayout row = DeviceUi.row(this, R.drawable.ic_mtrl_apk_document, f.getName(),
                        ApkSizes.format(f.length()) + " · " + android.text.format.DateFormat.getDateFormat(this).format(f.lastModified()));
                DeviceUi.clickable(row);
                row.setOnClickListener(v -> openApk(f, null, false));
                box.addView(row);
            }
        }
        if (children.length == 0) box.addView(DeviceUi.secondary(this, getString(R.string.apkmod_empty)));
        else if (apks == 0) box.addView(DeviceUi.secondary(this, getString(R.string.apkmod_no_apks_here)));
        list.addView(DeviceUi.card(this, box));
    }

    static boolean isApkFile(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.endsWith(".apk") || n.endsWith(".apks") || n.endsWith(".xapk");
    }

    /** The system file picker (Drive, other apps…): copied to the cache first. */
    private void copyPicked(Uri uri) {
        loading.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            File target = new File(getCacheDir(), "apk_module/picked/picked.apk");
            try {
                //noinspection ResultOfMethodCallIgnored
                target.getParentFile().mkdirs();
                try (InputStream in = getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(target)) {
                    if (in == null) throw new IOException(String.valueOf(uri));
                    byte[] buf = new byte[1 << 16];
                    int r;
                    while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                }
                main.post(() -> {
                    loading.setVisibility(View.INVISIBLE);
                    openApk(target, null, false);
                });
            } catch (Exception e) {
                main.post(() -> {
                    loading.setVisibility(View.INVISIBLE);
                    SketchwareUtil.toastError(getString(R.string.apkmod_failed) + ": " + e.getMessage());
                });
            }
        });
    }

    // ------------------------------------------------------------------ installed apps

    private void loadApps() {
        toolbar.setSubtitle(R.string.apkmod_tab_apps);
        if (apps != null) {
            renderApps();
            return;
        }
        list.removeAllViews();
        loading.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            PackageManager pm = getPackageManager();
            List<AppEntry> out = new ArrayList<>();
            for (ApplicationInfo ai : pm.getInstalledApplications(0)) {
                if (ai.sourceDir == null || !new File(ai.sourceDir).canRead()) continue;
                AppEntry e = new AppEntry();
                e.packageName = ai.packageName;
                e.label = String.valueOf(ai.loadLabel(pm));
                e.apk = ai.sourceDir;
                e.system = (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
                e.split = ai.splitSourceDirs != null && ai.splitSourceDirs.length > 0;
                e.size = new File(ai.sourceDir).length();
                try {
                    PackageInfo pi = pm.getPackageInfo(ai.packageName, 0);
                    e.version = pi.versionName;
                } catch (Exception ignored) {
                }
                e.icon = ai.loadIcon(pm);
                out.add(e);
            }
            Collections.sort(out, Comparator.comparing(a -> a.label.toLowerCase(Locale.ROOT)));
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                loading.setVisibility(View.INVISIBLE);
                apps = out;
                renderApps();
            });
        });
    }

    private void renderApps() {
        if (mode != MODE_APPS || apps == null) return;
        list.removeAllViews();
        LinearLayout box = DeviceUi.box(this);
        int shown = 0;
        for (AppEntry e : apps) {
            if (e.system && !showSystemApps) continue;
            if (!filter.isEmpty() && !e.label.toLowerCase(Locale.ROOT).contains(filter)
                    && !e.packageName.toLowerCase(Locale.ROOT).contains(filter)) {
                continue;
            }
            if (++shown > 400) break;
            String sub = e.packageName + (e.version != null ? " · " + e.version : "") + " · " + ApkSizes.format(e.size)
                    + (e.split ? " · " + getString(R.string.apkmod_split_short) : "");
            LinearLayout row = DeviceUi.row(this, R.drawable.ic_mtrl_android, e.label, sub);
            setRowIcon(row, e.icon);
            DeviceUi.clickable(row);
            row.setOnClickListener(v -> openApk(new File(e.apk), e.label, e.split));
            box.addView(row);
        }
        if (shown == 0) box.addView(DeviceUi.secondary(this, getString(R.string.apkmod_no_apps)));
        list.addView(DeviceUi.card(this, box));
    }

    private static void setRowIcon(LinearLayout row, @Nullable Drawable icon) {
        if (icon == null || !(row.getChildAt(0) instanceof ImageView image)) return;
        image.clearColorFilter();
        image.setImageDrawable(icon);
        ViewGroup.LayoutParams lp = image.getLayoutParams();
        lp.width = lp.height = DeviceUi.dp(row.getContext(), 36);
        image.setLayoutParams(lp);
    }

    // ------------------------------------------------------------------ the APK sheet

    /** What the sheet shows about an APK. */
    private static final class ApkDetails {
        File apk;
        String label;
        String packageName;
        String version;
        Drawable icon;
        ApkProjects.Info info;
        boolean split;
        String error;
    }

    private void openApk(File file, @Nullable String knownLabel, boolean split) {
        loading.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            ApkDetails d = new ApkDetails();
            d.split = split;
            try {
                d.apk = isBundle(file) ? baseApkOf(file) : file;
                PackageManager pm = getPackageManager();
                PackageInfo pi = pm.getPackageArchiveInfo(d.apk.getAbsolutePath(), 0);
                if (pi != null) {
                    d.packageName = pi.packageName;
                    d.version = pi.versionName;
                    if (pi.applicationInfo != null) {
                        pi.applicationInfo.sourceDir = d.apk.getAbsolutePath();
                        pi.applicationInfo.publicSourceDir = d.apk.getAbsolutePath();
                        d.label = String.valueOf(pi.applicationInfo.loadLabel(pm));
                        d.icon = pi.applicationInfo.loadIcon(pm);
                    }
                }
                if (knownLabel != null) d.label = knownLabel;
                if (d.label == null || d.label.isEmpty()) d.label = file.getName().replaceFirst("\\.[^.]+$", "");
                d.info = ApkProjects.inspect(d.apk);
            } catch (Exception e) {
                d.error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            main.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                loading.setVisibility(View.INVISIBLE);
                if (d.error != null) {
                    DeviceUi.showText(this, getString(R.string.apkmod_failed), d.error);
                } else {
                    showSheet(d);
                }
            });
        });
    }

    private static boolean isBundle(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        return n.endsWith(".apks") || n.endsWith(".xapk");
    }

    /** .apks / .xapk (split APKs in a ZIP): the base APK (the one with code; the biggest if unsure). */
    private File baseApkOf(File bundle) throws IOException {
        File out = new File(getCacheDir(), "apk_module/picked/base.apk");
        //noinspection ResultOfMethodCallIgnored
        out.getParentFile().mkdirs();
        try (ZipFile zip = new ZipFile(bundle)) {
            ZipEntry best = null;
            for (java.util.Enumeration<? extends ZipEntry> en = zip.entries(); en.hasMoreElements(); ) {
                ZipEntry e = en.nextElement();
                String n = e.getName();
                if (!n.toLowerCase(Locale.ROOT).endsWith(".apk") || n.contains("/")) continue;
                if (n.equals("base.apk")) {
                    best = e;
                    break;
                }
                if (n.startsWith("config.") || n.startsWith("split_config.")) continue;
                if (best == null || e.getSize() > best.getSize()) best = e;
            }
            if (best == null) throw new IOException(getString(R.string.apkmod_no_base_apk));
            try (InputStream in = zip.getInputStream(best); OutputStream o = new FileOutputStream(out)) {
                byte[] buf = new byte[1 << 16];
                int r;
                while ((r = in.read(buf)) != -1) o.write(buf, 0, r);
            }
        }
        return out;
    }

    private void showSheet(ApkDetails d) {
        BottomSheetDialog sheet = new BottomSheetDialog(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = DeviceUi.dp(this, 16);
        content.setPadding(pad, pad, pad, pad);

        String sub = (d.packageName == null ? "" : d.packageName)
                + (d.version != null ? " · " + d.version : "") + " · " + ApkSizes.format(d.apk.length());
        LinearLayout header = DeviceUi.row(this, R.drawable.ic_mtrl_apk_document, d.label, sub);
        setRowIcon(header, d.icon);
        content.addView(header);

        List<String> warnings = new ArrayList<>();
        ApkProjects.Info info = d.info;
        if (info.dexFiles == 0) warnings.add(getString(info.splitApk ? R.string.apkmod_warn_split_only : R.string.apkmod_warn_no_code));
        if (info.flutter) warnings.add(getString(R.string.apkmod_warn_flutter));
        if (info.reactNative) warnings.add(getString(info.hermes ? R.string.apkmod_warn_hermes : R.string.apkmod_warn_react_native));
        if (info.unity) warnings.add(getString(R.string.apkmod_warn_unity));
        if (info.xamarin) warnings.add(getString(R.string.apkmod_warn_xamarin));
        if (info.nativeLibraries > 0 && !info.flutter && !info.unity) {
            warnings.add(getString(R.string.apkmod_warn_native, info.nativeLibraries, String.join(", ", info.abis)));
        }
        if (info.kotlin) warnings.add(getString(info.compose ? R.string.apkmod_warn_compose : R.string.apkmod_warn_kotlin));
        if (d.split) warnings.add(getString(R.string.apkmod_warn_split));
        if (d.apk.length() > 40L << 20) warnings.add(getString(R.string.apkmod_warn_big));
        if (!warnings.isEmpty()) {
            LinearLayout box = DeviceUi.box(this);
            for (String w : warnings) box.addView(DeviceUi.row(this, R.drawable.ic_mtrl_warning, w, null));
            shrinkTitles(box);
            content.addView(DeviceUi.card(this, box));
        }

        /* output language: Java (jadx) or Kotlin (jadx + the built-in converter) */
        content.addView(DeviceUi.header(this, getString(R.string.apkmod_language)));
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        MaterialButtonToggleGroup language = new MaterialButtonToggleGroup(this);
        language.setSingleSelection(true);
        language.setSelectionRequired(true);
        MaterialButton java = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        java.setId(View.generateViewId());
        java.setText(R.string.apkmod_language_java);
        MaterialButton kotlin = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        kotlin.setId(View.generateViewId());
        kotlin.setText(R.string.apkmod_language_kotlin);
        language.addView(java, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        language.addView(kotlin, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        language.check(prefs.getBoolean(PREF_KOTLIN, false) ? kotlin.getId() : java.getId());
        content.addView(language);
        TextView languageHelp = DeviceUi.secondary(this, "");
        content.addView(languageHelp);
        MaterialCheckBox libraries = new MaterialCheckBox(this);
        libraries.setText(R.string.apkmod_kotlin_libraries);
        libraries.setChecked(prefs.getBoolean(PREF_KOTLIN_LIBRARIES, false));
        libraries.setOnCheckedChangeListener((b, checked) -> prefs.edit().putBoolean(PREF_KOTLIN_LIBRARIES, checked).apply());
        content.addView(libraries);
        Runnable showLanguage = () -> {
            boolean k = language.getCheckedButtonId() == kotlin.getId();
            languageHelp.setText(k ? R.string.apkmod_language_kotlin_help : R.string.apkmod_language_java_help);
            libraries.setVisibility(k ? View.VISIBLE : View.GONE);
        };
        showLanguage.run();
        language.addOnButtonCheckedListener((g, id, checked) -> {
            if (!checked) return;
            prefs.edit().putBoolean(PREF_KOTLIN, id == kotlin.getId()).apply();
            showLanguage.run();
        });
        /* the decompiler and its settings (heap, threads, parts) */
        LinearLayout settings = DeviceUi.row(this, R.drawable.ic_mtrl_tune, getString(R.string.apkmod_settings),
                ApkDecompileSettings.summary(this, prefs));
        DeviceUi.clickable(settings);
        settings.setPadding(DeviceUi.dp(this, 4), DeviceUi.dp(this, 6), DeviceUi.dp(this, 4), DeviceUi.dp(this, 6));
        settings.setOnClickListener(v -> ApkDecompileSettings.show(this, prefs, () -> {
            if (settings.getChildAt(1) instanceof LinearLayout texts && texts.getChildCount() > 1
                    && texts.getChildAt(1) instanceof TextView t) {
                t.setText(ApkDecompileSettings.summary(this, prefs));
            }
        }));
        content.addView(settings);
        content.addView(DeviceUi.header(this, getString(R.string.apkmod_output)));

        boolean canRun = info.dexFiles > 0;
        LinearLayout module = DeviceUi.row(this, R.drawable.ic_mtrl_category, getString(R.string.apkmod_option_module),
                getString(R.string.apkmod_option_module_help));
        LinearLayout zip = DeviceUi.row(this, R.drawable.ic_mtrl_package, getString(R.string.apkmod_option_zip),
                getString(R.string.apkmod_option_zip_help));
        for (View v : new View[]{module, zip}) {
            DeviceUi.clickable(v);
            v.setEnabled(canRun);
            v.setAlpha(canRun ? 1f : 0.4f);
            v.setPadding(DeviceUi.dp(this, 4), DeviceUi.dp(this, 6), DeviceUi.dp(this, 4), DeviceUi.dp(this, 6));
            content.addView(v);
        }
        module.setOnClickListener(v -> {
            sheet.dismiss();
            if (scId == null) {
                SketchwareUtil.toastError(getString(R.string.apkmod_no_project));
                return;
            }
            start(d, ApkDecompileService.MODE_MODULE);
        });
        zip.setOnClickListener(v -> {
            sheet.dismiss();
            start(d, ApkDecompileService.MODE_ZIP);
        });

        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        sheet.setContentView(scroll);
        sheet.show();
    }

    /** Warning rows: normal-weight text (the bold title style is for options). */
    private static void shrinkTitles(LinearLayout box) {
        for (int i = 0; i < box.getChildCount(); i++) {
            if (!(box.getChildAt(i) instanceof LinearLayout row) || row.getChildCount() < 2) continue;
            if (row.getChildAt(1) instanceof LinearLayout texts && texts.getChildAt(0) instanceof TextView t) {
                t.setTypeface(null, android.graphics.Typeface.NORMAL);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
            }
            row.setMinimumHeight(DeviceUi.dp(box.getContext(), 36));
        }
    }

    // ------------------------------------------------------------------ the job

    private void start(ApkDetails d, String mode) {
        if (panel.isRunning()) return;
        android.content.SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        if (ApkDecompileSettings.needsUbuntu(prefs) && !UbuntuTools.installed(this)) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.apkmod_settings)
                    .setMessage(R.string.apkmod_set_ubuntu_missing)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        String name = d.label.replaceAll("[^A-Za-z0-9._ -]", "_").trim().replace(' ', '_');
        if (name.isEmpty() || name.matches("_+")) name = d.packageName != null ? d.packageName.substring(d.packageName.lastIndexOf('.') + 1) : "app";
        Bundle data = new Bundle();
        data.putString(ApkDecompileService.KEY_JOB_ID, Long.toString(System.currentTimeMillis()));
        data.putString(ApkDecompileService.KEY_APK, d.apk.getAbsolutePath());
        data.putString(ApkDecompileService.KEY_MODE, mode);
        data.putString(ApkDecompileService.KEY_PACKAGE, d.packageName);
        data.putString(ApkDecompileService.KEY_LABEL, d.label);
        data.putString(ApkDecompileService.KEY_VERSION, d.version);
        data.putString(ApkDecompileService.KEY_SC_ID, scId);
        boolean kotlin = prefs.getBoolean(PREF_KOTLIN, false);
        data.putBoolean(ApkDecompileService.KEY_KOTLIN_OUTPUT, kotlin);
        data.putBoolean(ApkDecompileService.KEY_KOTLIN_LIBRARIES, prefs.getBoolean(PREF_KOTLIN_LIBRARIES, false));
        ApkDecompileSettings.putInto(data, prefs);
        if (ApkDecompileService.MODE_MODULE.equals(mode)) {
            data.putString(ApkDecompileService.KEY_MODULES_DIR, ModuleBuildMerger.modulesDir(scId).getAbsolutePath());
            data.putString(ApkDecompileService.KEY_NAME, d.label);
        } else {
            String version = d.version == null ? "" : "-" + d.version.replaceAll("[^A-Za-z0-9._-]", "_");
            File zip = new File(DeviceUi.downloadDir(this, "decompiled"), name + version + "-decompiled.zip");
            data.putString(ApkDecompileService.KEY_ZIP, zip.getAbsolutePath());
            data.putString(ApkDecompileService.KEY_NAME, name);
        }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS);
        }
        showJob(data);
        try {
            androidx.core.content.ContextCompat.startForegroundService(this,
                    new Intent(this, ApkDecompileService.class).setAction(ApkDecompileService.ACTION_START)
                            .putExtra(ApkDecompileService.EXTRA_DATA, data));
        } catch (RuntimeException e) {
            fail(getString(R.string.apkmod_process_died), e.toString());
            return;
        }
        attach();
    }

    /** Binds to the service without starting it: connects only while a job runs (now, or once one is started). */
    private void attach() {
        if (connection != null) return;
        connection = new ServiceConnection() {
            @Override
            public void onServiceConnected(ComponentName name, IBinder service) {
                Message m = Message.obtain(null, ApkDecompileService.MSG_REGISTER);
                m.replyTo = incoming;
                try {
                    new Messenger(service).send(m);
                } catch (RemoteException e) {
                    if (panel.isRunning()) fail(getString(R.string.apkmod_process_died), null);
                }
            }

            @Override
            public void onServiceDisconnected(ComponentName name) {
                /* the :apkdecompile process died before it finished: almost always out of memory */
                if (panel.isRunning() && !finished) fail(getString(R.string.apkmod_process_died), null);
            }
        };
        if (!bindService(new Intent(this, ApkDecompileService.class), connection, BIND_IMPORTANT)) connection = null;
    }

    private void detach() {
        if (connection != null) {
            try {
                unbindService(connection);
            } catch (IllegalArgumentException ignored) {
            }
            connection = null;
        }
    }

    /** Back (or Hide) while the job runs: the screen goes, the job goes on (notification). */
    private void leaveRunning() {
        SketchwareUtil.toast(getString(R.string.apkmod_background));
        finish();
    }

    /** The last finished job (from the notification), replayed into the job screen. */
    private void showLastJob() {
        Bundle last = ApkDecompileService.readLastJob(this);
        if (last == null) return;
        Bundle job = last.getBundle("job");
        int[] whats = last.getIntArray("whats");
        ArrayList<Bundle> events = last.getParcelableArrayList("events");
        if (job == null || whats == null || events == null) return;
        jobId = null;
        dispatch(ApkDecompileService.EV_JOB, job);
        for (int i = 0; i < whats.length && i < events.size(); i++) dispatch(whats[i], events.get(i));
    }

    /** An event of the service (live or replayed); its time is the event's own. */
    private void dispatch(int what, Bundle b) {
        if (what == ApkDecompileService.EV_JOB) {
            String id = b.getString(ApkDecompileService.KEY_JOB_ID);
            if (id == null || !id.equals(jobId)) {
                showJob(b);
                long startedAt = b.getLong(ApkDecompileService.KEY_STARTED_AT, 0);
                if (startedAt > 0) panel.setStartedAt(startedAt);
            }
            return;
        }
        long at = b.getLong(ApkDecompileService.KEY_AT, 0);
        panel.setEventTime(at);
        try {
            onEvent(what, b);
        } finally {
            panel.setEventTime(0);
        }
    }

    // ------------------------------------------------------------------ the job screen

    /** The job screen for a request (started here, or found running / finished in the service). */
    private void showJob(Bundle data) {
        jobId = data.getString(ApkDecompileService.KEY_JOB_ID);
        jobMode = data.getString(ApkDecompileService.KEY_MODE, ApkDecompileService.MODE_ZIP);
        String sc = data.getString(ApkDecompileService.KEY_SC_ID);
        if (sc != null) scId = sc;
        finished = false;
        boolean module = ApkDecompileService.MODE_MODULE.equals(jobMode);
        String label = data.getString(ApkDecompileService.KEY_LABEL, "");
        String version = data.getString(ApkDecompileService.KEY_VERSION);
        String packageName = data.getString(ApkDecompileService.KEY_PACKAGE);
        if (browser.getVisibility() == View.VISIBLE) {
            browserTitle = toolbar.getSubtitle() == null ? null : toolbar.getSubtitle().toString();
        }
        browser.setVisibility(View.GONE);
        panel.view.setVisibility(View.VISIBLE);
        setMenuVisible(false);
        toolbar.setSubtitle(getString(module ? R.string.apkmod_option_module : R.string.apkmod_option_zip));
        panel.reset(label + (version == null ? "" : "  ·  " + version));
        panel.setFinalStep(module);
        boolean kotlin = data.getBoolean(ApkDecompileService.KEY_KOTLIN_OUTPUT, false);
        panel.setKotlinStep(kotlin);
        panel.step(ApkJobPanel.STEP_INSPECT);
        panel.log(data.getString(ApkDecompileService.KEY_APK, ""));
        if (packageName != null) panel.log(packageName + (version == null ? "" : " " + version));
        panel.log("→ " + (module ? label : data.getString(ApkDecompileService.KEY_ZIP, "")));
        if (kotlin) panel.log(getString(R.string.apkmod_language_kotlin));
        panel.addButton(R.string.apkmod_stop, false, v -> confirmStop());
        panel.addButton(R.string.apkmod_hide, false, v -> leaveRunning());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        main.removeCallbacks(ticker);
        main.post(ticker);
    }

    /** Back from the job screen to the APK list. */
    private void showBrowser() {
        panel.view.setVisibility(View.GONE);
        browser.setVisibility(View.VISIBLE);
        setMenuVisible(true);
        toolbar.setSubtitle(browserTitle);
    }

    private void setMenuVisible(boolean visible) {
        Menu menu = toolbar.getMenu();
        for (int i = 0; i < menu.size(); i++) {
            MenuItem item = menu.getItem(i);
            item.setVisible(visible && (item != systemAppsItem || mode == MODE_APPS));
        }
    }

    private void confirmStop() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.apkmod_cancel_confirm)
                .setPositiveButton(R.string.apkmod_stop, (dlg, w) -> {
                    if (finished || !panel.isRunning()) return;
                    finished = true;
                    try {
                        startService(new Intent(this, ApkDecompileService.class).setAction(ApkDecompileService.ACTION_CANCEL));
                    } catch (RuntimeException ignored) {
                    }
                    stopJob();
                    cancelled();
                })
                .setNegativeButton(R.string.apkmod_continue, null)
                .show();
    }

    /** The buttons under a finished job: the main action (if any), the log, back to the list. */
    private void endButtons(@Nullable Runnable primary, @Nullable Integer primaryText) {
        panel.buttons.removeAllViews();
        panel.addButton(R.string.apkmod_copy_log, false, v -> panel.copyLog());
        panel.addButton(R.string.apkmod_back_to_list, false, v -> showBrowser());
        if (primary != null && primaryText != null) panel.addButton(primaryText, true, v -> primary.run());
    }

    private void cancelled() {
        panel.failure(getString(R.string.apkmod_cancelled), getString(R.string.apkmod_cancelled_text), null);
        endButtons(null, null);
    }

    private void onEvent(int what, Bundle b) {
        if (finished) return;
        switch (what) {
            case ApkDecompileService.EV_STAGE -> {
                String stage = b.getString(ApkDecompileService.KEY_STAGE, "");
                switch (stage) {
                    case "resources" -> {
                        panel.step(ApkJobPanel.STEP_RESOURCES);
                        panel.stage(R.string.apkmod_stage_resources);
                    }
                    case "setup" -> {
                        panel.step(ApkJobPanel.STEP_SOURCES);
                        panel.stage(R.string.apkmod_stage_setup);
                    }
                    case "convert" -> {
                        panel.step(ApkJobPanel.STEP_SOURCES);
                        panel.stage(R.string.apkmod_stage_convert);
                    }
                    case "sources" -> {
                        panel.step(ApkJobPanel.STEP_SOURCES);
                        panel.stage(R.string.apkmod_stage_save);
                    }
                    case "fix" -> {
                        panel.step(ApkJobPanel.STEP_FIX);
                        panel.stage(R.string.apkmod_stage_fix);
                    }
                    case "kotlin" -> {
                        panel.step(ApkJobPanel.STEP_KOTLIN);
                        panel.stage(R.string.apkmod_stage_kotlin);
                    }
                    case "module" -> {
                        panel.step(ApkJobPanel.STEP_FINAL);
                        panel.stage(R.string.apkmod_stage_module);
                    }
                    case "zip" -> {
                        panel.step(ApkJobPanel.STEP_FINAL);
                        panel.stage(R.string.apkmod_stage_zip);
                    }
                    default -> {
                        panel.step(ApkJobPanel.STEP_INSPECT);
                        panel.stage(R.string.apkmod_stage_inspect);
                    }
                }
            }
            case ApkDecompileService.EV_INFO -> panel.info(b.getInt(ApkDecompileService.KEY_THREADS),
                    b.getInt(ApkDecompileService.KEY_CHUNK), b.getLong(ApkDecompileService.KEY_MAX),
                    b.getLong(ApkDecompileService.KEY_APK_SIZE), b.getInt(ApkDecompileService.KEY_DEX_FILES),
                    b.getInt(ApkDecompileService.KEY_NATIVE_LIBS),
                    engineText(b.getString(ApkDecompileService.KEY_ENGINE), b.getString(ApkDecompileService.KEY_CONVERTER)));
            case ApkDecompileService.EV_PROGRESS -> panel.progress(b.getInt(ApkDecompileService.KEY_DONE),
                    b.getInt(ApkDecompileService.KEY_TOTAL), b.getInt(ApkDecompileService.KEY_ERRORS),
                    b.getInt(ApkDecompileService.KEY_WARNINGS));
            case ApkDecompileService.EV_CHUNK -> panel.part(b.getInt(ApkDecompileService.KEY_INDEX),
                    b.getInt(ApkDecompileService.KEY_COUNT), b.getInt(ApkDecompileService.KEY_CLASSES));
            case ApkDecompileService.EV_CLASS -> panel.current(b.getString(ApkDecompileService.KEY_CLASS, ""));
            case ApkDecompileService.EV_KOTLIN -> panel.kotlin(b.getString(ApkDecompileService.KEY_PHASE, ""),
                    b.getInt(ApkDecompileService.KEY_DONE), b.getInt(ApkDecompileService.KEY_TOTAL),
                    b.getInt(ApkDecompileService.KEY_CONVERTED), b.getInt(ApkDecompileService.KEY_KEPT));
            case ApkDecompileService.EV_MEMORY -> panel.memory(b.getLong(ApkDecompileService.KEY_USED),
                    b.getLong(ApkDecompileService.KEY_MAX));
            case ApkDecompileService.EV_LOG -> panel.log(b.getString(ApkDecompileService.KEY_MESSAGE, ""));
            case ApkDecompileService.EV_DONE -> {
                finished = true;
                stopJob();
                showResult(b, jobMode);
            }
            case ApkDecompileService.EV_CANCELLED -> {
                finished = true;
                stopJob();
                cancelled();
            }
            case ApkDecompileService.EV_ERROR -> {
                String message = b.getString(ApkDecompileService.KEY_MESSAGE, "");
                if (b.getBoolean(ApkDecompileService.KEY_OOM)) message = getString(R.string.apkmod_process_died);
                else if (message.equals("ubuntu")) message = getString(R.string.apkmod_set_ubuntu_missing);
                else if (message.equals("split")) message = getString(R.string.apkmod_warn_split_only);
                else if (message.equals("nodex")) message = getString(R.string.apkmod_warn_no_code);
                fail(message, b.getString(ApkDecompileService.KEY_TRACE));
            }
            default -> {
            }
        }
    }

    private void fail(String message, @Nullable String trace) {
        if (finished && !panel.isRunning()) return;
        finished = true;
        stopJob();
        panel.failure(getString(R.string.apkmod_failed), message, trace);
        endButtons(trace == null ? null : () -> DeviceUi.showText(this, getString(R.string.apkmod_details), trace),
                trace == null ? null : R.string.apkmod_details);
    }

    /** The job is over: the screen lets the service (and its process) go. */
    private void stopJob() {
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        main.removeCallbacks(ticker);
        detach();
    }

    private String engineText(@Nullable String engine, @Nullable String converter) {
        if (engine == null) return "";
        String name = ApkDecompileSettings.engineName(this, engine);
        return converter == null ? name : name + " (" + converter + ")";
    }

    private void showResult(Bundle b, String jobMode) {
        boolean module = ApkDecompileService.MODE_MODULE.equals(jobMode);
        String result = b.getString(ApkDecompileService.KEY_RESULT, "");
        StringBuilder s = new StringBuilder();
        s.append(getString(module ? R.string.apkmod_done_module : R.string.apkmod_done_zip, result)).append("\n\n");
        String engine = b.getString(ApkDecompileService.KEY_ENGINE);
        if (engine != null) s.append(getString(R.string.apkmod_engine_used, ApkDecompileSettings.engineName(this, engine))).append('\n');
        s.append(getString(R.string.apkmod_summary, b.getInt(ApkDecompileService.KEY_JAVA_FILES),
                b.getInt(ApkDecompileService.KEY_CLASSES), b.getInt(ApkDecompileService.KEY_DEX_FILES),
                b.getLong(ApkDecompileService.KEY_MILLIS) / 1000.0)).append('\n');
        int chunks = b.getInt(ApkDecompileService.KEY_CHUNKS);
        if (chunks > 1) s.append(getString(R.string.apkmod_parts_used, chunks)).append('\n');
        int errors = b.getInt(ApkDecompileService.KEY_ERRORS);
        s.append(errors == 0 ? getString(R.string.apkmod_no_errors) : getString(R.string.apkmod_errors, errors,
                b.getInt(ApkDecompileService.KEY_WARNINGS))).append('\n');
        int failedClasses = b.getInt(ApkDecompileService.KEY_FAILED_CLASSES);
        if (failedClasses > 0) s.append(getString(R.string.apkmod_failed_classes, failedClasses)).append('\n');
        int ninePatches = b.getInt(ApkDecompileService.KEY_NINE_PATCHES);
        int ninePatchFailures = b.getInt(ApkDecompileService.KEY_NINE_PATCH_FAILURES);
        if (ninePatches > 0) {
            s.append(getString(R.string.apkmod_nine_patches, ninePatches - ninePatchFailures, ninePatches)).append('\n');
        }
        float obfuscation = b.getFloat(ApkDecompileService.KEY_OBFUSCATION, -1);
        if (obfuscation >= 0.3f) s.append(getString(R.string.apkmod_obfuscated, Math.round(obfuscation * 100))).append('\n');
        if (b.getInt(ApkDecompileService.KEY_NATIVE_LIBS) > 0) {
            s.append(getString(R.string.apkmod_native_kept, b.getInt(ApkDecompileService.KEY_NATIVE_LIBS),
                    b.getString(ApkDecompileService.KEY_ABIS, ""))).append('\n');
        }
        if (b.getBoolean(ApkDecompileService.KEY_FLUTTER)) s.append(getString(R.string.apkmod_warn_flutter)).append('\n');
        boolean kotlinOutput = b.getBoolean(ApkDecompileService.KEY_KOTLIN_OUTPUT);
        if (kotlinOutput) {
            s.append(getString(R.string.apkmod_kotlin_summary, b.getInt(ApkDecompileService.KEY_KT_FILES),
                    b.getInt(ApkDecompileService.KEY_KT_KEPT), b.getInt(ApkDecompileService.KEY_KT_LIBRARIES))).append('\n');
            s.append(getString(R.string.apkmod_kotlin_notes)).append('\n');
        } else if (b.getBoolean(ApkDecompileService.KEY_KOTLIN)) {
            s.append(getString(R.string.apkmod_kotlin_as_java)).append('\n');
        }
        String app = b.getString(ApkDecompileService.KEY_APPLICATION_CLASS, "");
        if (module) {
            s.append('\n').append(getString(R.string.apkmod_module_notes));
            if (!app.isEmpty()) s.append('\n').append(getString(R.string.apkmod_application_class, app));
        }
        panel.success(s.toString().trim());
        if (module) {
            endButtons(() -> startActivity(new Intent(this, AndroidModulesActivity.class)
                    .putExtra(AndroidModulesActivity.EXTRA_SC_ID, scId)), R.string.apkmod_open_modules);
        } else {
            File zip = new File(result);
            endButtons(() -> share(zip), R.string.apkmod_share);
        }
    }

    private void share(File zip) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", zip);
            Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, zip.getName()));
        } catch (Exception e) {
            SketchwareUtil.toastError(e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    @Override
    public void onDestroy() {
        /* only the screen goes: a running job goes on in the service (notification) */
        main.removeCallbacks(ticker);
        detach();
        executor.shutdownNow();
        super.onDestroy();
    }

    /** Sizes like "12.3 MB". */
    static final class ApkSizes {
        private ApkSizes() {
        }

        static String format(long bytes) {
            if (bytes < 1024) return bytes + " B";
            if (bytes < 1024 * 1024) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
            if (bytes < 1024L * 1024 * 1024) return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
            return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
        }
    }
}
