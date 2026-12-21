package pro.sketchware.web;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.ConsoleMessage;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.flutter.WebPreviewServer;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

/**
 * Sketchware Arena: Run of a web project. Builds the website from the Designer + the JavaScript files and shows it
 * in a WebView (with the JavaScript console), opens it in the browser, or exports it as a ZIP.
 */
public class WebPreviewActivity extends AppCompatActivity {

    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_SCREEN = "screen";
    /** The website is served to the WebView from this (never resolved) origin: no file:// or cleartext issues. */
    private static final String HOST = "sketchware-web.local";
    private static final String ORIGIN = "https://" + HOST + "/";

    private String scId;
    private String screen;
    private File site;
    private WebView webView;
    private ProgressBar progress;
    private MaterialToolbar toolbar;
    private TextView consoleText;
    private ScrollView consoleScroll;
    private View consolePanel;
    private TextView consoleTitle;
    private final StringBuilder console = new StringBuilder();
    private int consoleCount, consoleErrors;
    private boolean leftForEditor;

    public static void open(@NonNull Activity activity, @NonNull String scId, @Nullable String screen) {
        Intent intent = new Intent(activity, WebPreviewActivity.class);
        intent.putExtra(EXTRA_SC_ID, scId);
        intent.putExtra(EXTRA_SCREEN, screen == null ? "main" : screen);
        activity.startActivity(intent);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        screen = getIntent().getStringExtra(EXTRA_SCREEN);
        if (savedInstanceState != null) screen = savedInstanceState.getString(EXTRA_SCREEN, screen);
        if (scId == null) {
            finish();
            return;
        }
        if (screen == null || screen.isEmpty()) screen = "main";

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(appName());
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        buildMenu(toolbar.getMenu());
        toolbar.setOnMenuItemClickListener(this::onMenuItem);
        root.addView(toolbar);
        UI.addSystemWindowInsetToPadding(toolbar, true, true, true, false);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(4)));

        FrameLayout body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        webView = new WebView(this);
        setUpWebView();
        body.addView(webView, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.addView(buildConsole());
        UI.addSystemWindowInsetToPadding(root, true, false, true, true);
        setContentView(root);
        rebuild();
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(EXTRA_SCREEN, screen);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (leftForEditor) {
            // back from the code editor: show the new code
            leftForEditor = false;
            rebuild();
        }
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onDestroy() {
        if (webView != null) {
            webView.stopLoading();
            webView.destroy();
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ UI

    private void buildMenu(Menu menu) {
        menu.add(Menu.NONE, 1, Menu.NONE, R.string.web_reload).setIcon(R.drawable.ic_mtrl_refresh)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, 2, Menu.NONE, R.string.web_edit_js).setIcon(R.drawable.ic_mtrl_code)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, 3, Menu.NONE, R.string.web_screens);
        menu.add(Menu.NONE, 4, Menu.NONE, R.string.web_files_title);
        menu.add(Menu.NONE, 5, Menu.NONE, R.string.web_open_browser);
        menu.add(Menu.NONE, 6, Menu.NONE, R.string.web_export_zip);
        menu.add(Menu.NONE, 7, Menu.NONE, R.string.web_console);
    }

    private boolean onMenuItem(MenuItem item) {
        switch (item.getItemId()) {
            case 1 -> rebuild();
            case 2 -> {
                leftForEditor = true;
                WebFilesSheet.openJs(this, scId, currentPage());
            }
            case 3 -> chooseScreen();
            case 4 -> {
                leftForEditor = true;
                WebFilesSheet.show(this, scId, null);
            }
            case 5 -> openInBrowser();
            case 6 -> exportZip();
            case 7 -> consolePanel.setVisibility(consolePanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            default -> {
                return false;
            }
        }
        return true;
    }

    private View buildConsole() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(0xFF1E1E1E);
        consoleTitle = new TextView(this);
        consoleTitle.setTextColor(0xFFB0BEC5);
        consoleTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        consoleTitle.setPadding(dp(12), dp(6), dp(12), dp(6));
        consoleTitle.setGravity(Gravity.CENTER_VERTICAL);
        consoleTitle.setText(getString(R.string.web_console_count, 0));
        consoleTitle.setOnClickListener(v -> consoleScroll.setVisibility(
                consoleScroll.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        consoleTitle.setOnLongClickListener(v -> {
            console.setLength(0);
            consoleCount = consoleErrors = 0;
            consoleText.setText("");
            updateConsoleTitle();
            return true;
        });
        panel.addView(consoleTitle);
        consoleScroll = new ScrollView(this);
        consoleText = new TextView(this);
        consoleText.setTextColor(0xFFE0E0E0);
        consoleText.setTypeface(Typeface.MONOSPACE);
        consoleText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        consoleText.setTextIsSelectable(true);
        consoleText.setPadding(dp(12), 0, dp(12), dp(8));
        consoleScroll.addView(consoleText);
        panel.addView(consoleScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(140)));
        consoleScroll.setVisibility(View.GONE);
        consolePanel = panel;
        return panel;
    }

    private void log(String level, String message, String source, int line) {
        consoleCount++;
        boolean error = "ERROR".equals(level);
        if (error) consoleErrors++;
        String where = source == null || source.isEmpty() ? "" : "  (" + source.replace(ORIGIN, "") + (line > 0 ? ":" + line : "") + ")";
        console.append(error ? "✖ " : "WARNING".equals(level) ? "⚠ " : "› ").append(message).append(where).append('\n');
        if (console.length() > 60000) console.delete(0, console.length() - 50000);
        consoleText.setText(console);
        consoleScroll.post(() -> consoleScroll.fullScroll(View.FOCUS_DOWN));
        if (error) {
            consolePanel.setVisibility(View.VISIBLE);
            consoleScroll.setVisibility(View.VISIBLE);
        }
        updateConsoleTitle();
    }

    private void updateConsoleTitle() {
        String title = getString(R.string.web_console_count, consoleCount);
        if (consoleErrors > 0) title += "  ·  " + getString(R.string.web_console_errors, consoleErrors);
        consoleTitle.setText(title);
        consoleTitle.setTextColor(consoleErrors > 0 ? 0xFFFF8A80 : 0xFFB0BEC5);
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void setUpWebView() {
        WebSettings s = webView.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setAllowFileAccess(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        webView.setBackgroundColor(Color.WHITE);
        webView.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onConsoleMessage(ConsoleMessage m) {
                log(m.messageLevel().name(), m.message(), m.sourceId(), m.lineNumber());
                return true;
            }

            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                progress.setVisibility(newProgress < 100 ? View.VISIBLE : View.GONE);
            }
        });
        webView.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (!HOST.equals(url.getHost())) return null;
                return serve(url.getPath());
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri url = request.getUrl();
                if (HOST.equals(url.getHost())) {
                    String page = url.getLastPathSegment();
                    if (page != null && page.endsWith(".html")) {
                        screen = page.substring(0, page.length() - 5);
                        if ("index".equals(screen)) screen = "main";
                        toolbar.setSubtitle(page);
                    }
                    return false;
                }
                String scheme = url.getScheme() == null ? "" : url.getScheme();
                if (scheme.equals("http") || scheme.equals("https")) return false;
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, url));
                } catch (ActivityNotFoundException ignored) {
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                Uri u = Uri.parse(url);
                if (HOST.equals(u.getHost()) && u.getLastPathSegment() != null) toolbar.setSubtitle(u.getLastPathSegment());
            }
        });
    }

    /** A file of the generated website for the WebView. */
    private WebResourceResponse serve(String path) {
        Map<String, String> headers = new HashMap<>();
        headers.put("Cache-Control", "no-store");
        headers.put("Access-Control-Allow-Origin", "*");
        try {
            File base = site;
            if (base == null) return notFound(headers, path);
            String rel = path == null || path.equals("/") || path.isEmpty() ? "index.html" : URLDecoder.decode(path, "UTF-8");
            File file = new File(base, rel).getCanonicalFile();
            String root = base.getCanonicalPath();
            if (!file.getPath().startsWith(root + File.separator)) return notFound(headers, path);
            if (file.isDirectory()) file = new File(file, "index.html");
            if (!file.isFile()) return notFound(headers, path);
            InputStream in = new FileInputStream(file);
            String mime = mimeType(file.getName());
            String encoding = mime.startsWith("text/") || mime.contains("javascript") || mime.contains("json") ? "UTF-8" : null;
            return new WebResourceResponse(mime, encoding, 200, "OK", headers, in);
        } catch (IOException e) {
            return notFound(headers, path);
        }
    }

    private static WebResourceResponse notFound(Map<String, String> headers, String path) {
        byte[] body = ("Not found: " + path).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return new WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", headers, new java.io.ByteArrayInputStream(body));
    }

    static String mimeType(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String ext = dot < 0 ? "" : n.substring(dot + 1);
        return switch (ext) {
            case "html", "htm" -> "text/html";
            case "js", "mjs" -> "text/javascript";
            case "css" -> "text/css";
            case "json", "map" -> "application/json";
            case "svg" -> "image/svg+xml";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "gif" -> "image/gif";
            case "webp" -> "image/webp";
            case "ico" -> "image/x-icon";
            case "ttf" -> "font/ttf";
            case "otf" -> "font/otf";
            case "woff" -> "font/woff";
            case "woff2" -> "font/woff2";
            case "mp3" -> "audio/mpeg";
            case "ogg" -> "audio/ogg";
            case "wav" -> "audio/wav";
            case "mp4" -> "video/mp4";
            case "webm" -> "video/webm";
            case "txt", "md" -> "text/plain";
            case "wasm" -> "application/wasm";
            case "xml" -> "application/xml";
            default -> "application/octet-stream";
        };
    }

    // ------------------------------------------------------------------ actions

    private String currentPage() {
        return screen == null || screen.isEmpty() ? "main" : screen;
    }

    /** Builds the website again and (re)loads the current page. */
    private void rebuild() {
        progress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                File out = WebProject.generate(scId);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    site = out;
                    String page = currentPage() + ".html";
                    if (!new File(out, page).isFile()) {
                        screen = "main";
                        page = "index.html";
                    }
                    toolbar.setSubtitle(page);
                    console.setLength(0);
                    consoleCount = consoleErrors = 0;
                    consoleText.setText("");
                    updateConsoleTitle();
                    webView.clearCache(true);
                    webView.loadUrl(ORIGIN + page);
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progress.setVisibility(View.GONE);
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.web_build_failed)
                            .setMessage(String.valueOf(e))
                            .setPositiveButton(R.string.common_word_close, null)
                            .show();
                });
            }
        }, "web-generate").start();
    }

    private void chooseScreen() {
        List<String> screens = WebProject.screens(scId);
        String[] labels = new String[screens.size()];
        int checked = 0;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = screens.get(i) + ".html";
            if (screens.get(i).equals(currentPage())) checked = i;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.web_screens)
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    screen = screens.get(which);
                    toolbar.setSubtitle(labels[which]);
                    webView.loadUrl(ORIGIN + labels[which]);
                })
                .show();
    }

    private void openInBrowser() {
        File dir = site;
        if (dir == null) return;
        String page = currentPage() + ".html";
        new Thread(() -> {
            try {
                String url = WebPreviewServer.start(dir) + page;
                runOnUiThread(() -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE));
                    } catch (ActivityNotFoundException e) {
                        SketchwareUtil.toast(getString(R.string.build_target_no_browser, url));
                    }
                });
            } catch (IOException e) {
                runOnUiThread(() -> SketchwareUtil.toastError(String.valueOf(e.getMessage())));
            }
        }, "web-open-browser").start();
    }

    private void exportZip() {
        progress.setVisibility(View.VISIBLE);
        new Thread(() -> {
            try {
                File out = WebProject.generate(scId);
                File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                        "Sketchware Arena" + File.separator + "Web");
                if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
                String name = appName().trim().replaceAll("[\\\\/:*?\"<>|\\s]+", "_");
                if (name.isEmpty()) name = scId;
                File zip = new File(dir, name + "-web.zip");
                WebProject.zip(out, zip);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    progress.setVisibility(View.GONE);
                    site = out;
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.web_export_zip)
                            .setMessage(getString(R.string.web_export_done, zip.getAbsolutePath()))
                            .setNegativeButton(R.string.common_word_close, null)
                            .setPositiveButton(R.string.web_share, (d, w) -> share(zip))
                            .show();
                });
            } catch (Exception e) {
                runOnUiThread(() -> {
                    progress.setVisibility(View.GONE);
                    SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                });
            }
        }, "web-export").start();
    }

    private void share(File zip) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", zip);
            Intent send = new Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, zip.getName()));
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    private String appName() {
        try {
            HashMap<String, Object> meta = lC.b(scId);
            Object name = meta == null ? null : meta.get("my_app_name");
            if (name != null && !name.toString().isEmpty()) return name.toString();
        } catch (Exception ignored) {
        }
        return getString(R.string.project_language_web);
    }

    private int dp(int v) {
        return (int) (v * getResources().getDisplayMetrics().density + 0.5f);
    }
}
