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
import android.webkit.CookieManager;
import android.webkit.HttpAuthHandler;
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
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivityCloudEmulatorBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Run ▾ → "Run on Cloud Emulator": uploads the app to GitHub Actions, boots an emulator there and shows
 * its screen (ws-scrcpy, H.264 over WebSocket) right here in a WebView. Taps, swipes and typing go to the
 * cloud device. The session keeps running when this screen is closed, until it's stopped or times out.
 */
public class CloudEmulatorActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    public static final String EXTRA_APK = "apk";
    public static final String EXTRA_GRADLE_DIR = "gradle_dir";
    public static final String EXTRA_PACKAGE = "package";
    public static final String EXTRA_NAME = "name";

    private static final String PREFS = "cloud_emulator";
    private static final String[] API_LEVELS = {"30", "33", "34", "35"};
    private static final int[] MINUTES = {15, 30, 60, 120, 180};

    private static final int MENU_RELOAD = 1;
    private static final int MENU_SHARE = 2;
    private static final int MENU_RUN = 3;
    private static final int MENU_PLAYER = 4;
    private static final int MENU_SETTINGS = 5;
    private static final int MENU_STOP = 6;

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
            if (session.url != null) showStream();
            else waitForLink(session);
        } else if (savedInstanceState == null) {
            askSettingsAndStart();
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
        menu.add(Menu.NONE, MENU_STOP, Menu.NONE, R.string.cloud_emulator_stop)
                .setIcon(R.drawable.ic_mtrl_stop).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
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
                    SketchwareUtil.toast(webCodecs ? "WebCodecs" : "MSE");
                    if (session != null && session.url != null) showStream();
                }
                case MENU_SETTINGS -> showSettingsDialog(null);
                case MENU_STOP -> stopSession(true);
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
        String[] apiLabels = {"Android 11 (API 30)", "Android 13 (API 33)", "Android 14 (API 34)", "Android 15 (API 35)"};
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
                current = session;
                runOnUiThread(() -> waitForLink(session));
            } catch (CancellationException ignored) {
            } catch (Exception e) {
                runOnUiThread(() -> showError(e));
            }
        });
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
}
