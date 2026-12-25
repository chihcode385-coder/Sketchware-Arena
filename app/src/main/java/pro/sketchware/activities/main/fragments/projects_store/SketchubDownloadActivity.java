package pro.sketchware.activities.main.fragments.projects_store;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.text.InputType;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Locale;

import mod.hey.studios.project.backup.BackupRestoreManager;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects.ProjectsFragment;
import pro.sketchware.activities.main.fragments.projects.ImportAndroidProjectSheet;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.projects.manager.PmUi;
import java.util.List;
import pro.sketchware.activities.main.fragments.projects_store.api.SketchubAccount;
import pro.sketchware.activities.main.fragments.projects_store.api.SketchubWeb;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: downloads a Sketchub project into Sketchware. Sketchub only gives its files after a reCAPTCHA
 * on the project page, so the page is opened here: the user solves the captcha and taps Download, the file is
 * inspected by content, then restored as SWB or opened in the Android Studio source importer.
 * With the user's Sketchub API key and account ({@link SketchubAccount}) the project is downloaded directly
 * instead, without the page or a captcha.
 */
public class SketchubDownloadActivity extends AppCompatActivity {

    private static final String EXTRA_ID = "id";
    private static final String EXTRA_TITLE = "title";

    private WebView web;
    private LinearProgressIndicator progress;
    private String projectId;
    private String title;
    private boolean downloading;
    private boolean webOpened;
    private MaterialToolbar toolbar;
    private SketchubProjectArchive.Session pendingSession;
    private ImportAndroidProjectSheet sourceSheet;

    public static void start(Activity activity, String id, @Nullable String title) {
        if (id == null || id.isEmpty()) return;
        activity.startActivity(new Intent(activity, SketchubDownloadActivity.class)
                .putExtra(EXTRA_ID, id).putExtra(EXTRA_TITLE, title));
    }

    private String pageUrl() {
        return SketchubWeb.BASE + "/p/" + projectId;
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        projectId = getIntent().getStringExtra(EXTRA_ID);
        title = getIntent().getStringExtra(EXTRA_TITLE);
        if (projectId == null) {
            finish();
            return;
        }
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(title == null || title.isEmpty() ? getString(R.string.store_sketchub_download_title) : title);
        toolbar.setSubtitle(R.string.store_sketchub_download_hint);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) {
            toolbar.setNavigationIcon(up.resourceId);
        }
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.getMenu().add(Menu.NONE, 1, Menu.NONE, R.string.store_sketchub_open_browser).setOnMenuItemClickListener(item -> {
            openInBrowser();
            return true;
        });
        toolbar.getMenu().add(Menu.NONE, 2, Menu.NONE, R.string.store_sketchub_account).setOnMenuItemClickListener(item -> {
            askAccount(false);
            return true;
        });
        toolbar.getMenu().add(Menu.NONE, 3, Menu.NONE, R.string.store_sketchub_sign_out).setOnMenuItemClickListener(item -> {
            SketchubAccount.clear(this);
            SketchwareUtil.toast(getString(R.string.store_sketchub_signed_out));
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        web = new WebView(this);
        root.addView(web, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web, true); // reCAPTCHA
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String scheme = uri.getScheme();
                if ("http".equals(scheme) || "https".equals(scheme)) return false;
                return true; // project.sketchub:// (the Sketchub app) and other app links
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                progress.setVisibility(View.VISIBLE);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                if (!downloading) progress.setVisibility(View.GONE);
                if (url != null && url.contains("/p/" + projectId)) {
                    // opens the download box (reCAPTCHA + Download) right away
                    view.evaluateJavascript("(function(){var m=document.getElementById('download_modal');"
                            + "if(m){m.style.display='block';var r=m.querySelector('.g-recaptcha');"
                            + "if(r)r.scrollIntoView({block:'center'});}})();", null);
                }
            }
        });
        web.setDownloadListener((url, userAgent, contentDisposition, mimeType, contentLength) ->
                download(url, userAgent, contentDisposition));
        if (savedInstanceState != null && savedInstanceState.getBoolean("web_opened")) {
            webOpened = true;
            web.restoreState(savedInstanceState);
        } else if (SketchubAccount.load(this).canDownload()) {
            directDownload();
        } else {
            askAccount(true);
        }
    }

    /** The project page with the captcha (no account / API key). */
    private void openWeb() {
        if (webOpened) return;
        webOpened = true;
        toolbar.setSubtitle(R.string.store_sketchub_download_hint);
        web.setVisibility(View.VISIBLE);
        web.loadUrl(pageUrl());
    }

    /** Downloads with the API key and account, no page and no captcha. */
    private void directDownload() {
        if (downloading) return;
        downloading = true;
        SketchubAccount account = SketchubAccount.load(this);
        if (!webOpened) web.setVisibility(View.GONE);
        toolbar.setSubtitle(R.string.store_sketchub_downloading);
        progress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            SketchubProjectArchive.Session session = null;
            try {
                session = SketchubProjectArchive.create(getCacheDir());
                account.download(projectId, session.download);
                inspectDownloaded(session);
            } catch (Exception e) {
                if (session != null) session.close();
                runOnUiThread(() -> {
                    downloading = false;
                    progress.setVisibility(View.GONE);
                    if (isFinishing() || isDestroyed()) return;
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.store_sketchub_download_failed)
                            .setMessage(getString(R.string.store_sketchub_direct_failed_message, String.valueOf(e.getMessage())))
                            .setPositiveButton(R.string.store_sketchub_use_web, (d, w) -> openWeb())
                            .setNeutralButton(R.string.store_sketchub_account, (d, w) -> askAccount(false))
                            .setNegativeButton(android.R.string.cancel, (d, w) -> finishIfIdle())
                            .setOnCancelListener(d -> finishIfIdle())
                            .show();
                });
            }
        }).start();
    }

    private void finishIfIdle() {
        if (!webOpened && !downloading) finish();
    }

    private TextInputEditText field(LinearLayout parent, int hint, String value, int inputType) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(getString(hint));
        if ((inputType & InputType.TYPE_TEXT_VARIATION_PASSWORD) == InputType.TYPE_TEXT_VARIATION_PASSWORD) {
            layout.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        }
        TextInputEditText edit = new TextInputEditText(layout.getContext());
        edit.setInputType(inputType);
        edit.setSingleLine(true);
        if (value != null) edit.setText(value);
        layout.addView(edit);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = SketchwareUtil.dpToPx(8);
        parent.addView(layout, lp);
        return edit;
    }

    /**
     * Asks for the Sketchub email and password once (Sketchware Arena's API key is built in; saved only RSA
     * encrypted), then downloads directly. {@code first}: shown on opening, "Captcha page" is the other way.
     */
    private void askAccount(boolean first) {
        if (isFinishing() || isDestroyed()) return;
        SketchubAccount saved = SketchubAccount.load(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = SketchwareUtil.dpToPx(20);
        box.setPadding(pad, SketchwareUtil.dpToPx(8), pad, 0);
        TextView info = new TextView(this);
        info.setText(R.string.store_sketchub_account_message);
        box.addView(info);
        TextInputEditText email = field(box, R.string.store_sketchub_email,
                saved.canDownload() ? saved.userName : null, InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS);
        TextInputEditText password = field(box, R.string.store_sketchub_password, null, InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(box);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.store_sketchub_account)
                .setView(scroll)
                .setPositiveButton(R.string.store_sketchub_sign_in_download, null)
                .setNeutralButton(R.string.store_sketchub_use_web, (d, w) -> openWeb())
                .setNegativeButton(android.R.string.cancel, (d, w) -> finishIfIdle())
                .setOnCancelListener(d -> finishIfIdle())
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String emailText = text(email);
            String passwordText = password.getText() == null ? "" : password.getText().toString();
            if (emailText.isEmpty()) {
                email.setError(getString(R.string.store_sketchub_required));
                return;
            }
            if (passwordText.isEmpty()) {
                password.setError(getString(R.string.store_sketchub_required));
                return;
            }
            v.setEnabled(false);
            progress.setVisibility(View.VISIBLE);
            new Thread(() -> {
                try {
                    SketchubAccount account = SketchubAccount.signIn(emailText, passwordText);
                    account.save(this);
                    runOnUiThread(() -> {
                        progress.setVisibility(View.GONE);
                        if (isFinishing() || isDestroyed()) return;
                        dialog.setOnCancelListener(null);
                        dialog.dismiss();
                        directDownload();
                    });
                } catch (Exception e) {
                    runOnUiThread(() -> {
                        progress.setVisibility(View.GONE);
                        v.setEnabled(true);
                        SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    });
                }
            }).start();
        }));
        dialog.show();
    }

    private static String text(TextInputEditText edit) {
        return edit.getText() == null ? "" : edit.getText().toString().trim();
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("web_opened", webOpened);
        if (web != null && webOpened) web.saveState(outState);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        if (sourceSheet != null) sourceSheet.dismiss();
        if (pendingSession != null) { pendingSession.close(); pendingSession = null; }
        if (web != null) {
            web.stopLoading();
            web.destroy();
        }
        super.onDestroy();
    }

    private void openInBrowser() {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(pageUrl())));
        } catch (Exception e) {
            SketchwareUtil.toastError(e.getMessage());
        }
    }

    private void download(String url, String userAgent, String contentDisposition) {
        if (downloading) return;
        downloading = true;
        progress.setVisibility(View.VISIBLE);
        SketchwareUtil.toast(getString(R.string.store_sketchub_downloading));
        String cookie = CookieManager.getInstance().getCookie(url);
        new Thread(() -> {
            SketchubProjectArchive.Session session = null;
            try {
                session = SketchubProjectArchive.create(getCacheDir());
                HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setConnectTimeout(30000);
                connection.setReadTimeout(120000);
                connection.setRequestProperty("User-Agent", userAgent == null || userAgent.isEmpty() ? SketchubWeb.userAgent() : userAgent);
                if (cookie != null) connection.setRequestProperty("Cookie", cookie);
                connection.setRequestProperty("Referer", pageUrl());
                try {
                    int code = connection.getResponseCode();
                    if (code >= 400) throw new IOException("HTTP " + code);
                    try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(session.download)) {
                        SketchubProjectArchive.copyDownload(in, out);
                    }
                } finally {
                    connection.disconnect();
                }
                inspectDownloaded(session);
            } catch (Exception e) {
                if (session != null) session.close();
                runOnUiThread(() -> {
                    downloading = false;
                    progress.setVisibility(View.GONE);
                    if (isFinishing() || isDestroyed()) return;
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.store_sketchub_download_failed)
                            .setMessage(getString(R.string.store_sketchub_download_failed_message, String.valueOf(e.getMessage())))
                            .setPositiveButton(R.string.store_sketchub_open_browser, (d, w) -> openInBrowser())
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                });
            }
        }).start();
    }

    /** Worker-thread inspection shared by the account/API and captcha-page download paths. */
    private void inspectDownloaded(SketchubProjectArchive.Session session) throws IOException {
        List<SketchubProjectArchive.Candidate> candidates = session.inspect();
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) { session.close(); return; }
            pendingSession = session;
            progress.setVisibility(View.GONE);
            toolbar.setSubtitle(R.string.store_sketchub_detected);
            if (candidates.size() == 1) { chooseProject(session, candidates.get(0)); return; }
            String[] labels = candidates.stream().map(c -> getString(c.kind == SketchubProjectArchive.Kind.ANDROID
                    ? R.string.store_sketchub_android_source : R.string.store_sketchub_swb) + " · " + c.name).toArray(String[]::new);
            new MaterialAlertDialogBuilder(this).setTitle(R.string.store_sketchub_choose_project)
                    .setItems(labels, (d, w) -> chooseProject(session, candidates.get(w)))
                    .setNegativeButton(android.R.string.cancel, (d, w) -> cancelSession(session))
                    .setOnCancelListener(d -> cancelSession(session)).show();
        });
    }

    private void chooseProject(SketchubProjectArchive.Session session, SketchubProjectArchive.Candidate candidate) {
        if (candidate.kind == SketchubProjectArchive.Kind.SWB) { restore(session, candidate); return; }
        new MaterialAlertDialogBuilder(this).setTitle(R.string.store_sketchub_android_source)
                .setMessage(R.string.store_sketchub_android_message)
                .setPositiveButton(R.string.store_sketchub_android_review, (d, w) -> {
                    try {
                        sourceSheet = new ImportAndroidProjectSheet(this, getSupportFragmentManager(), ProjectFoldersManager.ROOT,
                                getString(R.string.store_sketchub_import_location), scId -> ProjectsFragment.refreshOnShow = true);
                        sourceSheet.showWithSource(candidate.file, () -> {
                            session.close();
                            runOnUiThread(() -> {
                                sourceSheet = null; downloading = false;
                                if (!isFinishing() && !isDestroyed()) finishIfIdle();
                            });
                        });
                        pendingSession = null; // The sheet now owns the archive until all background reads finish.
                    } catch (Exception error) {
                        session.close();pendingSession = null;downloading = false;PmUi.showError(this, error);
                    }
                })
                .setNegativeButton(android.R.string.cancel, (d, w) -> cancelSession(session))
                .setOnCancelListener(d -> cancelSession(session)).show();
    }

    private void cancelSession(SketchubProjectArchive.Session session) {
        session.close(); if (pendingSession == session) pendingSession = null;
        downloading = false; toolbar.setSubtitle(R.string.store_sketchub_download_hint); finishIfIdle();
    }

    private void restore(SketchubProjectArchive.Session session, SketchubProjectArchive.Candidate candidate) {
        String size = String.format(Locale.US, "%.1f MB", candidate.file.length() / 1048576f);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(title == null || title.isEmpty() ? getString(R.string.store_sketchub_download_title) : title)
                .setMessage(getString(R.string.store_sketchub_import_message, size)
                        + (candidate.localLibraries ? "\n\n" + getString(R.string.store_sketchub_local_libraries) : ""))
                .setPositiveButton(candidate.localLibraries ? R.string.common_word_copy : R.string.store_sketchub_import,
                        (d, w) -> restoreConfirmed(session, candidate.file, candidate.localLibraries))
                .setNegativeButton(android.R.string.cancel, (d, w) -> cancelSession(session))
                .setOnCancelListener(d -> cancelSession(session));
        if (candidate.localLibraries) builder.setNeutralButton(R.string.backup_dont_copy,
                (d, w) -> restoreConfirmed(session, candidate.file, false));
        builder.show();
    }

    private void restoreConfirmed(SketchubProjectArchive.Session session, File file, boolean libraries) {
        pendingSession = null; // RestoreAsyncTask owns the file, even if this Activity is destroyed.
        try {
            new BackupRestoreManager(this).doRestore(file.getAbsolutePath(), libraries, () -> {
                ProjectsFragment.refreshOnShow = true; session.close(); downloading = false;
                if (!isFinishing() && !isDestroyed()) finish();
            });
        } catch (Exception error) { session.close(); downloading = false; PmUi.showError(this, error); }
    }
}
