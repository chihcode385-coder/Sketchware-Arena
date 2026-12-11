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
import android.webkit.URLUtil;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.LinearLayout;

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
import pro.sketchware.activities.main.fragments.projects_store.api.SketchubWeb;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: downloads a Sketchub project into Sketchware. Sketchub only gives its files after a reCAPTCHA
 * on the project page, so the page is opened here: the user solves the captcha and taps Download, the file is
 * caught and restored like a .swb backup (with its local libraries and custom blocks).
 */
public class SketchubDownloadActivity extends AppCompatActivity {

    private static final String EXTRA_ID = "id";
    private static final String EXTRA_TITLE = "title";

    private WebView web;
    private LinearProgressIndicator progress;
    private String projectId;
    private String title;
    private boolean downloading;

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
        MaterialToolbar toolbar = new MaterialToolbar(this);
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
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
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
        if (savedInstanceState != null) web.restoreState(savedInstanceState);
        else web.loadUrl(pageUrl());
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        if (web != null) web.saveState(outState);
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (web != null && web.canGoBack()) web.goBack();
        else super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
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
        String name = URLUtil.guessFileName(url, contentDisposition, null);
        new Thread(() -> {
            File file = new File(getCacheDir(), "sketchub/" + projectId + ".swb");
            try {
                File parent = file.getParentFile();
                if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
                HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
                connection.setConnectTimeout(30000);
                connection.setReadTimeout(120000);
                connection.setRequestProperty("User-Agent", userAgent == null || userAgent.isEmpty() ? SketchubWeb.userAgent() : userAgent);
                if (cookie != null) connection.setRequestProperty("Cookie", cookie);
                connection.setRequestProperty("Referer", pageUrl());
                int code = connection.getResponseCode();
                if (code >= 400) throw new IOException("HTTP " + code);
                try (InputStream in = connection.getInputStream(); OutputStream out = new FileOutputStream(file)) {
                    byte[] buffer = new byte[16384];
                    int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                } finally {
                    connection.disconnect();
                }
                if (!isZip(file)) {
                    throw new IOException(getString(R.string.store_sketchub_not_project, name));
                }
                runOnUiThread(() -> restore(file));
            } catch (Exception e) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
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

    private static boolean isZip(File file) {
        try (InputStream in = new java.io.FileInputStream(file)) {
            byte[] magic = new byte[2];
            return in.read(magic) == 2 && magic[0] == 'P' && magic[1] == 'K';
        } catch (IOException e) {
            return false;
        }
    }

    private void restore(File file) {
        progress.setVisibility(View.GONE);
        if (isFinishing() || isDestroyed()) return;
        String size = String.format(Locale.US, "%.1f MB", file.length() / 1048576f);
        new MaterialAlertDialogBuilder(this)
                .setTitle(title == null || title.isEmpty() ? getString(R.string.store_sketchub_download_title) : title)
                .setMessage(getString(R.string.store_sketchub_import_message, size))
                .setCancelable(false)
                .setPositiveButton(R.string.store_sketchub_import, (d, w) ->
                        new BackupRestoreManager(this).doRestore(file.getAbsolutePath(), true, () -> {
                            ProjectsFragment.refreshOnShow = true;
                            //noinspection ResultOfMethodCallIgnored
                            file.delete();
                            finish();
                        }))
                .setNegativeButton(android.R.string.cancel, (d, w) -> {
                    downloading = false;
                    //noinspection ResultOfMethodCallIgnored
                    file.delete();
                })
                .show();
    }
}
