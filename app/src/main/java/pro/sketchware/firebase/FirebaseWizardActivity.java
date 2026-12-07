package pro.sketchware.firebase;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.besome.sketch.beans.ProjectLibraryBean;
import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.FileInputStream;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import a.a.a.MapUtils;
import a.a.a.lC;
import a.a.a.wq;
import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import kellinwood.security.zipsigner.optional.KeyStoreFileManager;
import pro.sketchware.R;
import pro.sketchware.activities.github.GitHubSigning;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Firebase setup in one step: read google-services.json, check it matches the app (package name, SHA-1
 * of the signing keys), find the Realtime Database, and fill in every Firebase setting of the project.
 */
public class FirebaseWizardActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    public static final String EXTRA_FIREBASE = "firebase";

    private static final int OK = 0, WARN = 1, ERROR = 2, INFO = 3, BUSY = 4;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private String scId;
    private ProjectLibraryBean bean;
    private LinearLayout content;
    private String json;
    private GoogleServicesConfig config;
    private GoogleServicesConfig.Client client;
    private String packageName;
    private String databaseHost;
    private boolean databaseChecked;
    private String debugSha1;
    private String releaseSha1;
    private String releaseError;

    public static Intent intent(Activity activity, String scId, ProjectLibraryBean firebase) {
        return new Intent(activity, FirebaseWizardActivity.class).putExtra(EXTRA_SC_ID, scId).putExtra(EXTRA_FIREBASE, firebase);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        bean = getIntent().getParcelableExtra(EXTRA_FIREBASE);
        if (bean == null) {
            finish();
            return;
        }
        HashMap<String, Object> metadata = lC.b(scId);
        packageName = metadata == null ? "" : MapUtils.c(metadata, "my_sc_pkg_name");

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.firebase_wizard_title);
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

        computeSha1s();
        render();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    // ------------------------------------------------------------------ input

    private void pickJson() {
        FilePickerOptions options = new FilePickerOptions();
        options.setExtensions(new String[]{"json"});
        options.setTitle(getString(R.string.firebase_wizard_pick));
        new FilePickerDialogFragment(options, new FilePickerCallback() {
            @Override
            public void onFileSelected(File file) {
                load(FileUtil.readFile(file.getAbsolutePath()));
            }
        }).show(getSupportFragmentManager(), "jsonPicker");
    }

    private void pasteJson() {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setPadding(dp(20), dp(8), dp(20), 0);
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setMinLines(6);
        input.setGravity(Gravity.TOP);
        input.setTypeface(Typeface.MONOSPACE);
        input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard.hasPrimaryClip() && clipboard.getPrimaryClip().getItemCount() > 0) {
            CharSequence clip = clipboard.getPrimaryClip().getItemAt(0).getText();
            if (clip != null && clip.toString().contains("project_info")) input.setText(clip);
        }
        layout.addView(input);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.firebase_wizard_paste)
                .setView(layout)
                .setPositiveButton(android.R.string.ok, (d, w) -> load(input.getText() == null ? "" : input.getText().toString()))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void load(String text) {
        try {
            config = GoogleServicesConfig.parse(text);
        } catch (Exception e) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.firebase_wizard_invalid)
                    .setMessage(e.getMessage())
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        json = text;
        client = config.clientFor(packageName);
        databaseHost = config.firebaseUrl == null ? null : config.firebaseUrl.replace("https://", "").replaceAll("/+$", "");
        databaseChecked = databaseHost != null;
        render();
        if (databaseHost == null) detectDatabase();
    }

    private void detectDatabase() {
        databaseChecked = false;
        render();
        String projectId = config.projectId;
        executor.execute(() -> {
            GoogleServicesConfig.DatabaseProbe probe = GoogleServicesConfig.probeDatabase(projectId);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                databaseHost = probe.host;
                databaseChecked = true;
                render();
            });
        });
    }

    private void computeSha1s() {
        executor.execute(() -> {
            String debug = null, release = null, error = null;
            try (java.io.InputStream in = getClass().getResourceAsStream("/keys/testkey.x509.pem")) {
                if (in != null) {
                    java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
                    byte[] buffer = new byte[4096];
                    int read;
                    while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                    debug = GoogleServicesConfig.sha1OfCertificate(out.toByteArray());
                }
            } catch (Exception ignored) {
            }
            try {
                GitHubSigning signing = GitHubSigning.load(this, scId);
                if (signing.validate() == null) {
                    KeyStore keyStore = loadKeyStore(signing.keystorePath, signing.storePassword.toCharArray());
                    Certificate certificate = keyStore.getCertificate(signing.alias);
                    if (certificate != null) release = GoogleServicesConfig.fingerprint(certificate.getEncoded());
                }
            } catch (Throwable t) {
                error = t.getMessage();
            }
            String d = debug, r = release, e = error;
            runOnUiThread(() -> {
                if (isFinishing()) return;
                debugSha1 = d;
                releaseSha1 = r;
                releaseError = e;
                render();
            });
        });
    }

    private static KeyStore loadKeyStore(String path, char[] password) throws Exception {
        try (FileInputStream in = new FileInputStream(path)) {
            KeyStore pkcs12 = KeyStore.getInstance("PKCS12");
            pkcs12.load(in, password);
            return pkcs12;
        } catch (Exception notPkcs12) {
            return KeyStoreFileManager.loadKeyStore(path, password);
        }
    }

    // ------------------------------------------------------------------ UI

    private void render() {
        content.removeAllViews();
        LinearLayout intro = card(null);
        intro.addView(text(getString(R.string.firebase_wizard_intro, packageName), 14, false));
        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setPadding(0, dp(10), 0, 0);
        MaterialButton pick = new MaterialButton(this);
        pick.setText(config == null ? R.string.firebase_wizard_pick : R.string.firebase_wizard_pick_other);
        pick.setOnClickListener(v -> pickJson());
        MaterialButton paste = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        paste.setText(R.string.firebase_wizard_paste);
        paste.setOnClickListener(v -> pasteJson());
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        second.setMarginStart(dp(8));
        buttons.addView(pick);
        buttons.addView(paste, second);
        intro.addView(buttons);
        MaterialButton console = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        console.setText(R.string.firebase_wizard_where);
        console.setOnClickListener(v -> new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.firebase_wizard_where)
                .setMessage(getString(R.string.firebase_wizard_where_help, packageName))
                .setPositiveButton(R.string.firebase_wizard_open_console, (d, w) -> openUrl("https://console.firebase.google.com"))
                .setNegativeButton(android.R.string.cancel, null)
                .show());
        intro.addView(console);

        if (config == null) return;

        LinearLayout checks = card(getString(R.string.firebase_wizard_checks, config.projectId));

        /* Package name */
        if (client != null) {
            row(checks, OK, getString(R.string.firebase_wizard_package_ok), packageName);
        } else {
            List<String> names = config.packageNames();
            LinearLayout r = row(checks, ERROR, getString(R.string.firebase_wizard_package_bad),
                    getString(R.string.firebase_wizard_package_bad_detail, packageName,
                            names.isEmpty() ? "-" : String.join(", ", names)));
            for (String name : names) {
                action(r, getString(R.string.firebase_wizard_use_package, name), () -> confirmPackageChange(name));
            }
            action(r, getString(R.string.firebase_wizard_add_app), () ->
                    openUrl("https://console.firebase.google.com/project/" + config.projectId + "/settings/general"));
        }
        GoogleServicesConfig.Client c = client != null ? client : null;

        if (c != null) {
            row(checks, c.appId != null && c.apiKey != null ? OK : ERROR, getString(R.string.firebase_wizard_app_id),
                    (c.appId == null ? "?" : c.appId) + "\n" + (c.apiKey == null ? "no API key" : mask(c.apiKey)));
        }

        /* Realtime Database */
        if (!databaseChecked) {
            row(checks, BUSY, getString(R.string.firebase_wizard_database), getString(R.string.firebase_wizard_database_searching));
        } else if (databaseHost != null) {
            row(checks, OK, getString(R.string.firebase_wizard_database), "https://" + databaseHost);
        } else {
            LinearLayout r = row(checks, WARN, getString(R.string.firebase_wizard_database), getString(R.string.firebase_wizard_database_missing));
            action(r, getString(R.string.firebase_wizard_retry), this::detectDatabase);
            action(r, getString(R.string.firebase_wizard_create), () ->
                    openUrl("https://console.firebase.google.com/project/" + config.projectId + "/database"));
        }

        /* Storage */
        row(checks, config.storageBucket != null ? OK : INFO, getString(R.string.firebase_wizard_storage),
                config.storageBucket != null ? config.storageBucket : getString(R.string.firebase_wizard_storage_missing));

        /* Cloud Messaging */
        row(checks, config.projectNumber != null ? OK : WARN, getString(R.string.firebase_wizard_fcm),
                config.projectNumber != null ? getString(R.string.firebase_wizard_sender, config.projectNumber) : "-");

        /* Google Sign-In */
        if (c != null) {
            if (c.webClientId != null) {
                row(checks, OK, getString(R.string.firebase_wizard_google_sign_in), c.webClientId);
            } else {
                LinearLayout r = row(checks, INFO, getString(R.string.firebase_wizard_google_sign_in), getString(R.string.firebase_wizard_google_sign_in_missing));
                action(r, getString(R.string.firebase_wizard_open_auth), () ->
                        openUrl("https://console.firebase.google.com/project/" + config.projectId + "/authentication/providers"));
            }
        }

        /* SHA-1 */
        if (c != null) {
            shaRow(checks, getString(R.string.firebase_wizard_sha_debug), debugSha1, c, null);
            if (releaseSha1 != null || releaseError != null) {
                shaRow(checks, getString(R.string.firebase_wizard_sha_release), releaseSha1, c, releaseError);
            }
        }

        /* Apply */
        MaterialButton apply = new MaterialButton(this);
        apply.setText(R.string.firebase_wizard_apply);
        apply.setEnabled(c != null && c.appId != null && databaseChecked);
        apply.setOnClickListener(v -> apply());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        lp.topMargin = dp(14);
        content.addView(apply, lp);
        if (c == null) {
            TextView hint = dim(getString(R.string.firebase_wizard_apply_blocked));
            hint.setGravity(Gravity.CENTER);
            content.addView(hint);
        }
    }

    private void shaRow(LinearLayout parent, String title, @Nullable String sha1, GoogleServicesConfig.Client c, @Nullable String error) {
        if (sha1 == null) {
            row(parent, error != null ? WARN : BUSY, title, error != null ? error : "…");
            return;
        }
        boolean registered = c.certificateHashes.contains(GoogleServicesConfig.normalizeHash(sha1));
        String detail = sha1 + "\n" + getString(registered ? R.string.firebase_wizard_sha_registered
                : c.certificateHashes.isEmpty() ? R.string.firebase_wizard_sha_none : R.string.firebase_wizard_sha_missing);
        LinearLayout r = row(parent, registered ? OK : INFO, title, detail);
        if (!registered) {
            action(r, getString(R.string.firebase_wizard_copy_sha), () -> {
                ((ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE)).setPrimaryClip(ClipData.newPlainText("SHA-1", sha1));
                SketchwareUtil.toast(getString(R.string.firebase_wizard_copied));
            });
            action(r, getString(R.string.firebase_wizard_add_sha), () -> openUrl("https://console.firebase.google.com/project/"
                    + config.projectId + "/settings/general/android:" + packageName));
        }
    }

    private void confirmPackageChange(String newPackage) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.firebase_wizard_change_package_title)
                .setMessage(getString(R.string.firebase_wizard_change_package_message, packageName, newPackage))
                .setPositiveButton(R.string.firebase_wizard_change, (d, w) -> {
                    HashMap<String, Object> metadata = lC.b(scId);
                    if (metadata == null) return;
                    metadata.put("my_sc_pkg_name", newPackage);
                    lC.b(scId, metadata);
                    packageName = newPackage;
                    client = config.clientFor(packageName);
                    SketchwareUtil.toast(getString(R.string.firebase_wizard_package_changed, newPackage));
                    render();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private void apply() {
        if (client == null) return;
        bean.useYn = ProjectLibraryBean.LIB_USE_Y;
        bean.data = databaseHost != null ? databaseHost : config.projectId + "-default-rtdb.firebaseio.com";
        bean.reserved1 = client.appId;
        bean.reserved2 = client.apiKey == null ? "" : client.apiKey;
        bean.reserved3 = config.storageBucket == null ? "" : config.storageBucket;
        if (bean.configurations == null) bean.configurations = new HashMap<>();
        bean.configurations.put("project_id", config.projectId == null ? "" : config.projectId);
        bean.configurations.put("gcm_sender_id", config.projectNumber == null ? "" : config.projectNumber);
        bean.configurations.put("web_client_id", client.webClientId == null ? "" : client.webClientId);
        try {
            /* Kept with the project so it travels with backups and exports */
            FileUtil.writeFile(wq.b(scId) + "/files/google-services.json", json);
        } catch (Exception ignored) {
        }
        SketchwareUtil.toast(getString(R.string.firebase_wizard_done));
        setResult(RESULT_OK, new Intent().putExtra(EXTRA_FIREBASE, bean));
        finish();
    }

    private static String mask(String key) {
        return key.length() <= 10 ? key : key.substring(0, 6) + "…" + key.substring(key.length() - 4);
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            SketchwareUtil.toastError(url);
        }
    }

    // ------------------------------------------------------------------ views

    private LinearLayout card(@Nullable String title) {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dp(16));
        card.setCardElevation(0);
        card.setStrokeWidth(0);
        TypedValue surface = new TypedValue();
        if (getTheme().resolveAttribute(com.google.android.material.R.attr.colorSurfaceContainer, surface, true)) {
            card.setCardBackgroundColor(surface.data);
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        if (title != null) {
            TextView t = text(title, 16, true);
            t.setPadding(0, 0, 0, dp(6));
            box.addView(t);
        }
        card.addView(box);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(10);
        content.addView(card, lp);
        return box;
    }

    private LinearLayout row(LinearLayout parent, int state, String title, String detail) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, dp(8));
        TextView icon = text(switch (state) {
            case OK -> "✅";
            case WARN -> "⚠️";
            case ERROR -> "❌";
            case BUSY -> "⏳";
            default -> "ℹ️";
        }, 16, false);
        icon.setPadding(0, 0, dp(12), 0);
        row.addView(icon);
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.addView(text(title, 15, true));
        TextView d = text(detail, 13, false);
        d.setTextIsSelectable(true);
        d.setAlpha(0.85f);
        texts.addView(d);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        parent.addView(row);
        return texts;
    }

    private void action(LinearLayout row, String label, Runnable onClick) {
        MaterialButton button = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(v -> onClick.run());
        row.addView(button, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private TextView text(String value, int sp, boolean bold) {
        TextView view = new TextView(this);
        view.setText(value);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        if (bold) view.setTypeface(Typeface.DEFAULT_BOLD);
        return view;
    }

    private TextView dim(String value) {
        TextView view = text(value, 12, false);
        view.setAlpha(0.7f);
        view.setPadding(0, dp(6), 0, 0);
        return view;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }
}
