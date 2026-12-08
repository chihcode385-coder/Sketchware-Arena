package pro.sketchware.activities.github;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.WindowManager;
import android.widget.TextView;
import android.webkit.CookieManager;
import android.webkit.HttpAuthHandler;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;

import org.json.JSONObject;

import com.google.android.material.snackbar.Snackbar;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivityCloudEmulatorBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Run ▾ → "Run on Cloud Emulator": uploads the app to GitHub Actions, boots an emulator there and shows
 * its screen (scrcpy-server H.264 at full resolution over WebSocket, WebCodecs) right here in a WebView. Taps, swipes and typing go to the
 * cloud device. The session keeps running when this screen is closed, until it's stopped or times out.
 */
public class CloudEmulatorActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    public static final String EXTRA_APK = "apk";
    public static final String EXTRA_INSTALL_APK = "install_apk";
    public static final String EXTRA_GRADLE_DIR = "gradle_dir";
    public static final String EXTRA_PACKAGE = "package";
    public static final String EXTRA_NAME = "name";

    private static final String PREFS = "cloud_emulator";
    /** Every Android version with an emulator image: 4.0.3 (API 15) to 17 (API 37). There's no image for API 20. */
    private static final String[] API_LEVELS = {"37", "36", "35", "34", "33", "32", "31", "30", "29", "28", "27", "26",
            "25", "24", "23", "22", "21", "19", "18", "17", "16", "15"};
    private static final String[] ANDROID_NAMES = {"17", "16", "15", "14", "13", "12L", "12", "11", "10", "9", "8.1", "8.0",
            "7.1", "7.0", "6.0", "5.1", "5.0", "4.4 KitKat", "4.3 Jelly Bean", "4.2 Jelly Bean", "4.1 Jelly Bean",
            "4.0.3 Ice Cream Sandwich"};
    private static final int[] MINUTES = {15, 30, 60, 120, 180};

    private static final int MENU_RELOAD = 1;
    private static final int MENU_SHARE = 2;
    private static final int MENU_RUN = 3;
    private static final int MENU_PLAYER = 4;
    private static final int MENU_SETTINGS = 5;
    private static final int MENU_STOP = 6;
    private static final int MENU_RECORD = 7;
    private static final int MENU_TESTS = 8;

    /**
     * Hooks the page's WebSocket.send: the scrcpy control messages (touch, key, text, scroll) the page
     * sends to the device are passed to {@link RecorderBridge} while recording a UI test. Also adds
     * helpers that type text / press a key on the device through the same connection.
     */
    private static final String RECORDER_JS = ""
            + "(function(){\n"
            + "if(window.__arenaHooked)return;window.__arenaHooked=true;\n"
            + "var send=WebSocket.prototype.send;\n"
            + "WebSocket.prototype.send=function(d){\n"
            + "try{var b=null;\n"
            + "if(d instanceof ArrayBuffer)b=new Uint8Array(d);\n"
            + "else if(ArrayBuffer.isView(d))b=new Uint8Array(d.buffer,d.byteOffset,d.byteLength);\n"
            + "if(b&&b.length>0&&b[0]<=11){window.__arenaWs=this;\n"
            + "if(window.__arenaRecording&&window.ArenaRec){var v=new DataView(b.buffer,b.byteOffset,b.byteLength),t=b[0];\n"
            + "if(t===2&&b.length>=29)ArenaRec.touch(b[1],v.getUint32(6),v.getUint32(10),v.getUint32(14),v.getUint16(18),v.getUint16(20));\n"
            + "else if(t===0&&b.length>=14)ArenaRec.key(b[1],v.getInt32(2),v.getInt32(6));\n"
            + "else if(t===1&&b.length>=5){var n=v.getUint32(1);ArenaRec.text(new TextDecoder().decode(b.subarray(5,5+n)));}\n"
            + "else if(t===3&&b.length>=21)ArenaRec.scroll(v.getUint32(1),v.getUint32(5),v.getUint16(9),v.getUint16(11),v.getInt32(13),v.getInt32(17));\n"
            + "else if(t===4)ArenaRec.key(0,4,0);}}\n"
            + "}catch(e){}\n"
            + "return send.apply(this,arguments);};\n"
            + "window.__arenaSendText=function(s){var ws=window.__arenaWs;if(!ws||ws.readyState!==1)return false;var u=new TextEncoder().encode(s);var b=new Uint8Array(5+u.length);new DataView(b.buffer).setUint32(1,u.length);b[0]=1;b.set(u,5);ws.send(b);return true;};\n"
            + "window.__arenaSendKey=function(c){var ws=window.__arenaWs;if(!ws||ws.readyState!==1)return false;[0,1].forEach(function(a){var b=new Uint8Array(14);var v=new DataView(b.buffer);b[0]=0;b[1]=a;v.setInt32(2,c);ws.send(b);});return true;};\n"
            + "})();\n";

    /** The running session survives this screen: reopening Run on Cloud Emulator can reconnect to it. */
    @Nullable
    private static volatile CloudEmulator.Session current;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private ActivityCloudEmulatorBinding binding;
    private volatile boolean canceled;
    private boolean webCodecs = true;
    private String lastRemoteStatus;
    private String scId;
    private String apkPath;
    private String gradleDir;
    private String packageName;
    /** Recording a UI test (null when not recording) */
    @Nullable
    private volatile pro.sketchware.tests.TestRecorder recorder;
    @Nullable
    private View recordPanel;
    @Nullable
    private TextView recordStatus;

    /** Starts a new session for a freshly built APK (or a Gradle project when {@code apk} is null). */
    public static void launch(Activity activity, String scId, @Nullable String projectName, @Nullable File apk,
                              @Nullable File gradleDir, @Nullable String packageName) {
        activity.startActivity(new Intent(activity, CloudEmulatorActivity.class)
                .putExtra(EXTRA_SC_ID, scId)
                .putExtra(EXTRA_NAME, projectName)
                .putExtra(EXTRA_APK, apk == null ? null : apk.getAbsolutePath())
                .putExtra(EXTRA_GRADLE_DIR, gradleDir == null ? null : gradleDir.getAbsolutePath())
                .putExtra(EXTRA_PACKAGE, packageName));
    }

    /**
     * Opens the app in the running session: installs {@code apk} first when it isn't the build that is
     * already installed there, otherwise just brings the app to the front.
     */
    public static void openInSession(Activity activity, File apk, @Nullable String packageName) {
        activity.startActivity(new Intent(activity, CloudEmulatorActivity.class)
                .putExtra(EXTRA_INSTALL_APK, apk.getAbsolutePath())
                .putExtra(EXTRA_PACKAGE, packageName));
    }

    static String apkStamp(File apk) {
        return apk.length() + ":" + apk.lastModified();
    }

    /** Reopens the running session without starting a new one. */
    public static void reconnect(Activity activity) {
        activity.startActivity(new Intent(activity, CloudEmulatorActivity.class));
    }

    /** A session that is online (or starting) and was started for {@code packageName}, or null. */
    @Nullable
    public static CloudEmulator.Session runningSession(@Nullable String packageName) {
        CloudEmulator.Session session = current;
        if (session == null) return null;
        long age = System.currentTimeMillis() - session.startedAt;
        if (age > (session.minutes + 15) * 60_000L) return null;
        if (packageName != null && !packageName.equals(session.packageName)) return null;
        return session;
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityCloudEmulatorBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        Intent intent = getIntent();
        scId = intent.getStringExtra(EXTRA_SC_ID);
        apkPath = intent.getStringExtra(EXTRA_APK);
        gradleDir = intent.getStringExtra(EXTRA_GRADLE_DIR);
        packageName = intent.getStringExtra(EXTRA_PACKAGE);
        String name = intent.getStringExtra(EXTRA_NAME);
        binding.toolbar.setSubtitle(name != null ? name : packageName);
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        buildMenu();

        WebView web = binding.web;
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setMediaPlaybackRequiresUserGesture(false);
        settings.setLoadWithOverviewMode(true);
        settings.setUseWideViewPort(true);
        settings.setSupportZoom(false);
        CookieManager.getInstance().setAcceptCookie(true);
        CookieManager.getInstance().setAcceptThirdPartyCookies(web, true);
        web.setWebChromeClient(new WebChromeClient());
        web.addJavascriptInterface(new RecorderBridge(), "ArenaRec");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                return false;
            }

            @Override
            public void onReceivedHttpAuthRequest(WebView view, HttpAuthHandler authHandler, String host, String realm) {
                CloudEmulator.Session session = current;
                if (session != null) authHandler.proceed("arena", session.password);
                else authHandler.cancel();
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(RECORDER_JS + "window.__arenaRecording=" + (recorder != null) + ";", null);
                /* Old WebViews have no WebCodecs: fall back to the MSE player */
                if (webCodecs) {
                    view.evaluateJavascript("typeof VideoDecoder", value -> {
                        if (value != null && value.contains("undefined") && webCodecs) {
                            webCodecs = false;
                            showStream();
                        }
                    });
                }
            }
        });

        binding.btnGithub.setOnClickListener(v -> {
            CloudEmulator.Session session = current;
            openUrl(session != null ? session.runUrl() : "https://github.com");
        });
        binding.btnRetry.setOnClickListener(v -> {
            binding.btnRetry.setVisibility(View.GONE);
            binding.statusLog.setVisibility(View.GONE);
            startNew();
        });

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                askLeave();
            }
        });

        if (apkPath == null && gradleDir == null) {
            /* Reconnect */
            CloudEmulator.Session session = current;
            if (session == null) {
                finish();
                return;
            }
            if (scId == null) scId = session.projectId;
            if (packageName == null || packageName.isEmpty()) packageName = session.packageName;
            if (session.url != null) showStream();
            else waitForLink(session);
            String installApk = intent.getStringExtra(EXTRA_INSTALL_APK);
            if (installApk != null && savedInstanceState == null) updateApp(session, new File(installApk));
        } else if (savedInstanceState == null) {
            askSettingsAndStart();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        /* singleTop: "Open app" while this screen is already in front */
        String installApk = intent.getStringExtra(EXTRA_INSTALL_APK);
        CloudEmulator.Session session = current;
        if (installApk != null && session != null) {
            setIntent(intent);
            updateApp(session, new File(installApk));
        }
    }

    @Override
    public void onDestroy() {
        canceled = true;
        handler.removeCallbacksAndMessages(null);
        executor.shutdownNow();
        if (binding != null) {
            binding.web.stopLoading();
            binding.web.destroy();
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------ menu

    private void buildMenu() {
        Menu menu = binding.toolbar.getMenu();
        menu.add(Menu.NONE, MENU_RELOAD, Menu.NONE, R.string.cloud_emulator_reload)
                .setIcon(R.drawable.ic_mtrl_refresh).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, MENU_RECORD, Menu.NONE, R.string.tests_record)
                .setIcon(R.drawable.ic_mtrl_record).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, MENU_STOP, Menu.NONE, R.string.cloud_emulator_stop)
                .setIcon(R.drawable.ic_mtrl_stop).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, MENU_TESTS, Menu.NONE, R.string.tests_title);
        menu.add(Menu.NONE, MENU_SHARE, Menu.NONE, R.string.cloud_emulator_share);
        menu.add(Menu.NONE, MENU_RUN, Menu.NONE, R.string.cloud_emulator_open_run);
        menu.add(Menu.NONE, MENU_PLAYER, Menu.NONE, R.string.cloud_emulator_player);
        menu.add(Menu.NONE, MENU_SETTINGS, Menu.NONE, R.string.cloud_emulator_settings);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            CloudEmulator.Session session = current;
            switch (item.getItemId()) {
                case MENU_RELOAD -> {
                    if (session != null && session.url != null) showStream();
                }
                case MENU_SHARE -> showShareDialog();
                case MENU_RUN -> openUrl(session != null ? session.runUrl() : "https://github.com");
                case MENU_PLAYER -> {
                    webCodecs = !webCodecs;
                    SketchwareUtil.toast(webCodecs ? "H.264 (WebCodecs)" : "Screenshots (JPEG)");
                    if (session != null && session.url != null) showStream();
                }
                case MENU_SETTINGS -> showSettingsDialog(null);
                case MENU_STOP -> stopSession(true);
                case MENU_RECORD -> {
                    if (recorder == null) startRecording();
                    else stopRecording();
                }
                case MENU_TESTS -> openTests();
                default -> {
                    return false;
                }
            }
            return true;
        });
    }

    // ------------------------------------------------------------------ flow

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private void askSettingsAndStart() {
        if (prefs().getBoolean("dont_ask", false)) {
            startNew();
        } else {
            showSettingsDialog(this::startNew);
        }
    }

    private void showSettingsDialog(@Nullable Runnable onStart) {
        View view = getLayoutInflater().inflate(R.layout.dialog_cloud_emulator, null);
        android.widget.Spinner api = view.findViewById(R.id.api);
        android.widget.Spinner minutes = view.findViewById(R.id.minutes);
        android.widget.CheckBox dontAsk = view.findViewById(R.id.dont_ask);
        String[] apiLabels = new String[API_LEVELS.length];
        for (int i = 0; i < API_LEVELS.length; i++) {
            apiLabels[i] = "Android " + ANDROID_NAMES[i] + " (API " + API_LEVELS[i] + ")"
                    + (Integer.parseInt(API_LEVELS[i]) < 21 ? " · screenshots" : "");
        }
        String[] minuteLabels = new String[MINUTES.length];
        for (int i = 0; i < MINUTES.length; i++) minuteLabels[i] = getString(R.string.cloud_emulator_minutes, MINUTES[i]);
        api.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, apiLabels));
        minutes.setAdapter(new android.widget.ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, minuteLabels));
        String savedApi = prefs().getString("api", "30");
        for (int i = 0; i < API_LEVELS.length; i++) if (API_LEVELS[i].equals(savedApi)) api.setSelection(i);
        int savedMinutes = prefs().getInt("minutes", 30);
        for (int i = 0; i < MINUTES.length; i++) if (MINUTES[i] == savedMinutes) minutes.setSelection(i);
        dontAsk.setChecked(prefs().getBoolean("dont_ask", false));

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.cloud_emulator_title)
                .setView(view)
                .setPositiveButton(onStart != null ? R.string.cloud_emulator_start : R.string.common_word_save, (d, w) -> {
                    prefs().edit()
                            .putString("api", API_LEVELS[api.getSelectedItemPosition()])
                            .putInt("minutes", MINUTES[minutes.getSelectedItemPosition()])
                            .putBoolean("dont_ask", dontAsk.isChecked())
                            .apply();
                    if (onStart != null) onStart.run();
                });
        if (onStart != null) {
            builder.setNegativeButton(R.string.common_word_cancel, (d, w) -> finish());
            builder.setOnCancelListener(d -> finish());
        } else {
            builder.setNegativeButton(R.string.common_word_cancel, null);
        }
        builder.show();
    }

    private void startNew() {
        CloudEmulator.Session old = current;
        current = null;
        showStatus(getString(R.string.cloud_emulator_starting), "", false);
        int api = Integer.parseInt(prefs().getString("api", "30"));
        int minutes = prefs().getInt("minutes", 30);
        File apk = apkPath == null ? null : new File(apkPath);
        File gradle = gradleDir == null ? null : new File(gradleDir);
        executor.execute(() -> {
            try {
                if (old != null) CloudEmulator.stop(getApplicationContext(), old);
                CloudEmulator.Session session = CloudEmulator.start(getApplicationContext(), scId == null ? "app" : scId,
                        apk, gradle, packageName, api, minutes, listener());
                if (apk != null && apk.isFile()) session.installedApk = apkStamp(apk);
                current = session;
                runOnUiThread(() -> waitForLink(session));
            } catch (CancellationException ignored) {
            } catch (Exception e) {
                runOnUiThread(() -> showError(e));
            }
        });
    }

    /** Installs a new build in the running session (or just reopens the app when it's the same build). */
    private void updateApp(CloudEmulator.Session session, File apk) {
        String pkg = packageName == null || packageName.isEmpty() ? session.packageName : packageName;
        boolean same = apk.isFile() && apkStamp(apk).equals(session.installedApk);
        if (!apk.isFile()) return;
        Snackbar.make(binding.getRoot(), same ? R.string.cloud_emulator_opening_app : R.string.cloud_emulator_installing_update,
                Snackbar.LENGTH_LONG).show();
        executor.execute(() -> {
            String error = null;
            try {
                // the link may not be published yet when the session is still starting
                for (int i = 0; i < 120 && session.url == null && !canceled; i++) Thread.sleep(2000);
                if (session.url == null) return;
                if (same) {
                    JSONObject result = post(session, "/open", pkg, null);
                    if (!result.optBoolean("installed", true)) {
                        result = post(session, "/install", pkg, apk);
                        if (!result.optBoolean("ok")) error = result.optString("output");
                    }
                } else {
                    JSONObject result = post(session, "/install", pkg, apk);
                    if (result.optBoolean("ok")) session.installedApk = apkStamp(apk);
                    else error = result.optString("output");
                }
            } catch (InterruptedException ignored) {
                return;
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String finalError = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (finalError == null) {
                    Snackbar.make(binding.getRoot(), same ? R.string.cloud_emulator_app_opened : R.string.cloud_emulator_update_installed,
                            Snackbar.LENGTH_SHORT).show();
                } else {
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.cloud_emulator_update_failed)
                            .setMessage(finalError)
                            .setPositiveButton(R.string.common_word_ok, null)
                            .show();
                }
            });
        });
    }

    /** POST to the streamer of the session (through Caddy, authenticated with ?k=). */
    private static JSONObject post(CloudEmulator.Session session, String path, String pkg, @Nullable File body) throws Exception {
        String url = session.url.replaceAll("/+$", "") + path + "?k=" + android.net.Uri.encode(session.password)
                + "&pkg=" + android.net.Uri.encode(pkg == null ? "" : pkg);
        java.net.HttpURLConnection connection = (java.net.HttpURLConnection) new java.net.URL(url).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(30_000);
            connection.setReadTimeout(300_000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/vnd.android.package-archive");
            if (body != null) {
                connection.setFixedLengthStreamingMode(body.length());
                try (java.io.InputStream in = new java.io.FileInputStream(body);
                     java.io.OutputStream out = connection.getOutputStream()) {
                    byte[] buffer = new byte[1 << 16];
                    int n;
                    while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
                }
            } else {
                connection.setFixedLengthStreamingMode(0);
                connection.getOutputStream().close();
            }
            int code = connection.getResponseCode();
            if (code == 404 || code == 405) {
                throw new java.io.IOException("This cloud emulator was started by an older version and can't update the app."
                        + " Use \"New build\" to start a new one.");
            }
            java.io.InputStream in = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = "";
            if (in != null) {
                try (java.io.InputStream stream = in) {
                    java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = stream.read(buffer)) > 0) bytes.write(buffer, 0, n);
                    text = bytes.toString("UTF-8");
                }
            }
            try {
                return new JSONObject(text);
            } catch (Exception e) {
                throw new java.io.IOException("HTTP " + code + ": " + (text.length() > 300 ? text.substring(0, 300) : text));
            }
        } finally {
            connection.disconnect();
        }
    }

    private void waitForLink(CloudEmulator.Session session) {
        binding.progress.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            try {
                CloudEmulator.waitForLink(getApplicationContext(), session, listener());
                runOnUiThread(this::showStream);
            } catch (CancellationException ignored) {
            } catch (Exception e) {
                if (current == session) current = null;
                runOnUiThread(() -> showError(e));
            }
        });
    }

    private CloudEmulator.Listener listener() {
        return new CloudEmulator.Listener() {
            @Override
            public void onProgress(String message) {
                runOnUiThread(() -> {
                    if (!isFinishing()) binding.statusText.setText(message);
                });
            }

            @Override
            public boolean isCanceled() {
                return canceled;
            }
        };
    }

    private void showStatus(String title, String text, boolean error) {
        binding.web.setVisibility(View.GONE);
        binding.statusScroll.setVisibility(View.VISIBLE);
        binding.progress.setVisibility(error ? View.GONE : View.VISIBLE);
        binding.statusTitle.setText(title);
        binding.statusText.setText(text);
        binding.statusHint.setVisibility(error ? View.GONE : View.VISIBLE);
    }

    private void showError(Exception e) {
        if (isFinishing() || isDestroyed()) return;
        String message = e.getMessage() == null ? e.toString() : e.getMessage();
        String first = message;
        String rest = "";
        int split = message.indexOf("\n\n");
        if (split > 0) {
            first = message.substring(0, split);
            rest = message.substring(split + 2);
        }
        showStatus(getString(R.string.cloud_emulator_failed), first, true);
        binding.statusLog.setText(rest);
        binding.statusLog.setVisibility(rest.isEmpty() ? View.GONE : View.VISIBLE);
        binding.btnRetry.setVisibility(apkPath != null || gradleDir != null ? View.VISIBLE : View.GONE);
        if (GitHubClient.isAuthError(e)) {
            // the saved token is dead: clearing it makes the GitHub screen show the sign-in buttons
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.cloud_emulator_auth_title)
                    .setMessage(R.string.cloud_emulator_auth_message)
                    .setPositiveButton(R.string.cloud_emulator_auth_sign_in, (d, w) -> {
                        GitHubClient.get(this).signOut();
                        startActivity(new Intent(this, GitHubActivity.class));
                    })
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        }
    }

    private void showStream() {
        CloudEmulator.Session session = current;
        if (session == null || session.url == null || isFinishing()) return;
        binding.statusScroll.setVisibility(View.GONE);
        binding.progress.setVisibility(View.GONE);
        binding.web.setVisibility(View.VISIBLE);
        binding.web.loadUrl(session.streamUrl(webCodecs));
        binding.toolbar.setSubtitle(session.lastStatus);
        scheduleStatusPoll();
        if (recorder != null) tickRecordStatus();
    }

    /** Shows the workflow's notices (e.g. "The app crashed") while streaming. */
    private void scheduleStatusPoll() {
        handler.removeCallbacksAndMessages(null);
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                CloudEmulator.Session session = current;
                if (session == null || canceled) return;
                executor.execute(() -> {
                    String status = CloudEmulator.latestStatus(getApplicationContext(), session);
                    runOnUiThread(() -> {
                        if (status == null || isFinishing() || status.equals(lastRemoteStatus)) return;
                        lastRemoteStatus = status;
                        int bar = status.indexOf('|');
                        String state = status.substring(0, bar);
                        String description = status.substring(bar + 1);
                        binding.toolbar.setSubtitle(description);
                        if ("error".equals(state) || "failure".equals(state)) {
                            current = null;
                            showStatus(getString(R.string.cloud_emulator_ended), description, true);
                        } else if (description.contains("crashed")) {
                            SketchwareUtil.toast(description);
                        }
                    });
                });
                handler.postDelayed(this, 30_000);
            }
        }, 30_000);
    }

    private void askLeave() {
        if (recorder != null) {
            stopRecording();
            return;
        }
        if (current == null) {
            finish();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.cloud_emulator_leave_title)
                .setMessage(R.string.cloud_emulator_leave_message)
                .setPositiveButton(R.string.cloud_emulator_stop, (d, w) -> stopSession(true))
                .setNeutralButton(R.string.cloud_emulator_keep, (d, w) -> finish())
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void stopSession(boolean finishAfter) {
        CloudEmulator.Session session = current;
        current = null;
        canceled = true;
        if (session != null) {
            Context app = getApplicationContext();
            new Thread(() -> CloudEmulator.stop(app, session), "cloud-emulator-stop").start();
            SketchwareUtil.toast(getString(R.string.cloud_emulator_stopped));
        }
        if (finishAfter) finish();
    }

    private void showShareDialog() {
        CloudEmulator.Session session = current;
        if (session == null || session.url == null) {
            SketchwareUtil.toast(getString(R.string.cloud_emulator_not_ready));
            return;
        }
        String text = session.shareUrl() + "\nuser: arena\npassword: " + session.password;
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.cloud_emulator_share)
                .setMessage(getString(R.string.cloud_emulator_share_message) + "\n\n" + text)
                .setPositiveButton(R.string.cloud_emulator_copy, (d, w) -> {
                    ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    clipboard.setPrimaryClip(ClipData.newPlainText("Cloud emulator", text));
                    SketchwareUtil.toast(getString(R.string.cloud_emulator_copied));
                })
                .setNeutralButton(R.string.cloud_emulator_open_browser, (d, w) -> openUrl(session.streamUrl(true)))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            SketchwareUtil.toast(url);
        }
    }

    // ------------------------------------------------------------------ recording UI tests

    /** Receives the device input of the page while recording (called on a WebView thread). */
    private final class RecorderBridge {
        @JavascriptInterface
        public void touch(int action, long pointerId, int x, int y, int w, int h) {
            pro.sketchware.tests.TestRecorder r = recorder;
            if (r != null) r.onTouch(action, pointerId, x, y, w, h);
        }

        @JavascriptInterface
        public void key(int action, int keyCode, int repeat) {
            pro.sketchware.tests.TestRecorder r = recorder;
            if (r != null) r.onKey(action, keyCode, repeat);
        }

        @JavascriptInterface
        public void text(String text) {
            pro.sketchware.tests.TestRecorder r = recorder;
            if (r != null) r.onText(text);
        }

        @JavascriptInterface
        public void scroll(int x, int y, int w, int h, int hScroll, int vScroll) {
            pro.sketchware.tests.TestRecorder r = recorder;
            if (r != null) r.onScroll(x, y, w, h, hScroll, vScroll);
        }
    }

    private void startRecording() {
        CloudEmulator.Session session = current;
        if (session == null || session.url == null || binding.web.getVisibility() != View.VISIBLE) {
            SketchwareUtil.toast(getString(R.string.cloud_emulator_not_ready));
            return;
        }
        if (scId == null) scId = session.projectId;
        if (scId == null) {
            SketchwareUtil.toastError(getString(R.string.tests_no_project));
            return;
        }
        recorder = new pro.sketchware.tests.TestRecorder();
        binding.web.evaluateJavascript(RECORDER_JS + "window.__arenaRecording=true;", null);
        showRecordPanel();
        MenuItem item = binding.toolbar.getMenu().findItem(MENU_RECORD);
        if (item != null) item.setTitle(R.string.tests_stop_recording).setIcon(R.drawable.ic_mtrl_stop);
        if (!prefs().getBoolean("record_hint_shown", false)) {
            prefs().edit().putBoolean("record_hint_shown", true).apply();
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.tests_record)
                    .setMessage(R.string.tests_record_hint)
                    .setPositiveButton(R.string.common_word_ok, null)
                    .show();
        }
    }

    private void showRecordPanel() {
        android.view.ViewGroup parent = (android.view.ViewGroup) binding.web.getParent();
        if (recordPanel != null) parent.removeView(recordPanel);
        com.google.android.material.card.MaterialCardView card = new com.google.android.material.card.MaterialCardView(this);
        android.widget.FrameLayout.LayoutParams params = new android.widget.FrameLayout.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.BOTTOM);
        int margin = dp(8);
        params.setMargins(margin, margin, margin, margin);
        card.setLayoutParams(params);
        card.setCardElevation(dp(6));

        android.widget.LinearLayout row = new android.widget.LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setPadding(dp(12), dp(2), dp(4), dp(2));
        card.addView(row);

        TextView status = new TextView(this);
        status.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge);
        status.setTextColor(0xFFD32F2F);
        row.addView(status, new android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        recordStatus = status;

        row.addView(panelButton(R.drawable.ic_mtrl_edittext, R.string.tests_type_text, v -> askTypeText()));
        row.addView(panelButton(R.drawable.ic_mtrl_check, R.string.tests_add_check, v -> askAddCheck()));
        row.addView(panelButton(R.drawable.ic_mtrl_undo, R.string.tests_undo_step, v -> {
            pro.sketchware.tests.TestRecorder r = recorder;
            if (r != null && r.removeLast()) SketchwareUtil.toast(getString(R.string.tests_step_removed));
            updateRecordStatus();
        }));
        row.addView(panelButton(R.drawable.ic_mtrl_stop, R.string.tests_stop_recording, v -> stopRecording()));

        parent.addView(card);
        recordPanel = card;
        updateRecordStatus();
        tickRecordStatus();
    }

    private View panelButton(int icon, int description, View.OnClickListener listener) {
        android.widget.ImageButton button = new android.widget.ImageButton(this);
        button.setImageResource(icon);
        button.setContentDescription(getString(description));
        button.setTooltipText(getString(description));
        android.util.TypedValue ripple = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        button.setBackgroundResource(ripple.resourceId);
        button.setPadding(dp(10), dp(10), dp(10), dp(10));
        button.setOnClickListener(listener);
        return button;
    }

    private void tickRecordStatus() {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (recorder == null || isFinishing()) return;
                updateRecordStatus();
                handler.postDelayed(this, 500);
            }
        }, 500);
    }

    private void updateRecordStatus() {
        pro.sketchware.tests.TestRecorder r = recorder;
        if (r == null || recordStatus == null) return;
        long seconds = r.elapsedMs() / 1000;
        recordStatus.setText(getString(R.string.tests_recording_status, seconds / 60, seconds % 60, r.size()));
    }

    private void askTypeText() {
        android.widget.EditText input = new android.widget.EditText(this);
        input.setHint(R.string.tests_type_text_hint);
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tests_type_text)
                .setView(box)
                .setPositiveButton(R.string.tests_send, (d, w) -> {
                    String text = input.getText().toString();
                    if (text.isEmpty()) return;
                    binding.web.evaluateJavascript("window.__arenaSendText ? window.__arenaSendText("
                            + org.json.JSONObject.quote(text) + ") : false", value -> {
                        if (!"true".equals(value)) SketchwareUtil.toast(getString(R.string.tests_tap_first));
                    });
                })
                .setNeutralButton(R.string.tests_press_enter, (d, w) -> binding.web.evaluateJavascript(
                        "window.__arenaSendKey ? window.__arenaSendKey(66) : false", null))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void askAddCheck() {
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        android.widget.EditText input = new android.widget.EditText(this);
        input.setHint(R.string.tests_check_hint);
        box.addView(input);
        android.widget.CheckBox regex = new android.widget.CheckBox(this);
        regex.setText(R.string.tests_check_regex);
        box.addView(regex);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tests_add_check)
                .setMessage(R.string.tests_check_message)
                .setView(box)
                .setPositiveButton(R.string.common_word_add, (d, w) -> {
                    pro.sketchware.tests.TestRecorder r = recorder;
                    String text = input.getText().toString().trim();
                    if (r == null || text.isEmpty()) return;
                    if (regex.isChecked()) {
                        try {
                            java.util.regex.Pattern.compile(text);
                        } catch (Exception e) {
                            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                            return;
                        }
                    }
                    r.addAssertText(text, regex.isChecked(), 10000);
                    updateRecordStatus();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void stopRecording() {
        pro.sketchware.tests.TestRecorder r = recorder;
        recorder = null;
        binding.web.evaluateJavascript("window.__arenaRecording=false;", null);
        if (recordPanel != null) {
            ((android.view.ViewGroup) recordPanel.getParent()).removeView(recordPanel);
            recordPanel = null;
            recordStatus = null;
        }
        MenuItem item = binding.toolbar.getMenu().findItem(MENU_RECORD);
        if (item != null) item.setTitle(R.string.tests_record).setIcon(R.drawable.ic_mtrl_record);
        if (r == null) return;
        if (r.size() == 0) {
            SketchwareUtil.toast(getString(R.string.tests_nothing_recorded));
            return;
        }
        android.widget.EditText input = new android.widget.EditText(this);
        input.setText(pro.sketchware.tests.RecordedTests.suggestName(scId));
        input.selectAll();
        android.widget.FrameLayout box = new android.widget.FrameLayout(this);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(input);
        String message = getResources().getQuantityString(R.plurals.tests_steps, r.size(), r.size())
                + (r.ignoredPointers() > 0 ? "\n" + getString(R.string.tests_multitouch_ignored) : "");
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.tests_save_title)
                .setMessage(message)
                .setView(box)
                .setCancelable(false)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = pro.sketchware.tests.RecordedTests.suggestName(scId);
                    try {
                        pro.sketchware.tests.RecordedTests.save(scId, r.toJson(name, packageName));
                        com.google.android.material.snackbar.Snackbar.make(binding.getRoot(), getString(R.string.tests_saved, name),
                                        com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                                .setAction(R.string.tests_title, v -> openTests())
                                .show();
                    } catch (Exception e) {
                        SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    }
                })
                .setNegativeButton(R.string.tests_discard, null)
                .show();
    }

    private void openTests() {
        if (scId == null) {
            CloudEmulator.Session session = current;
            if (session != null) scId = session.projectId;
        }
        if (scId == null) {
            SketchwareUtil.toastError(getString(R.string.tests_no_project));
            return;
        }
        File apk = apkPath == null ? null : new File(apkPath);
        File gradle = gradleDir == null ? null : new File(gradleDir);
        pro.sketchware.tests.RecordedTestsActivity.runWith(this, scId, packageName,
                apk != null && apk.isFile() ? apk : null, gradle != null && gradle.isDirectory() ? gradle : null, null, false);
    }

    private int dp(int value) {
        return (int) android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }
}
