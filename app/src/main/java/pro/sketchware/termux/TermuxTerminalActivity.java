package pro.sketchware.termux;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.termux.terminal.TerminalSession;
import com.termux.terminal.TerminalSessionClient;
import com.termux.view.TerminalView;
import com.termux.view.TerminalViewClient;

import java.util.concurrent.atomic.AtomicBoolean;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

/**
 * Sketchware Arena — "Termux Terminal": the official Termux bootstrap run under PRoot with a fake
 * /data/data/com.termux (see {@link TermuxEnvironment}), so {@code pkg}/apt work like in the Termux app.
 * The shell keeps running while the app is alive (leave and come back to the same session).
 */
public class TermuxTerminalActivity extends AppCompatActivity implements TerminalSessionClient, TerminalViewClient {

    private static final String TAG = "TermuxTerminal";
    private static final String PREFS = "termux_terminal";

    /** The running shell (survives the activity; ends with "exit" or the menu). */
    @Nullable
    private static TerminalSession session;
    private static boolean installing;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancel = new AtomicBoolean();

    private MaterialToolbar toolbar;
    private FrameLayout body;
    private TerminalView terminalView;
    private LinearLayout terminalPane;
    private LinearLayout setupPane;
    private TextView setupText;
    private ProgressBar setupProgress;
    private MaterialButton setupButton;
    private int fontSize;
    private boolean ctrl;
    private boolean alt;
    private MaterialButton ctrlKey;
    private MaterialButton altKey;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF000000);

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.termux_title);
        toolbar.setSubtitle("pkg · apt · " + TermuxEnvironment.arch());
        toolbar.setBackgroundColor(0xFF111111);
        toolbar.setTitleTextColor(Color.WHITE);
        toolbar.setSubtitleTextColor(0xFFB0BEC5);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        if (toolbar.getNavigationIcon() != null) toolbar.getNavigationIcon().setTint(Color.WHITE);
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.setOnMenuItemClickListener(this::onMenuItem);
        root.addView(toolbar);
        UI.addSystemWindowInsetToPadding(toolbar, true, true, true, false);

        body = new FrameLayout(this);
        root.addView(body, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        UI.addSystemWindowInsetToPadding(body, true, false, true, true, true);

        buildTerminalPane();
        buildSetupPane();
        setContentView(root);

        fontSize = getSharedPreferences(PREFS, MODE_PRIVATE).getInt("font", dp(12));
        if (TermuxEnvironment.isInstalled(this)) {
            showTerminal();
        } else {
            showSetup(null);
            if (installing) setupButton.setEnabled(false);
        }
    }

    // ------------------------------------------------------------------ views

    private void buildTerminalPane() {
        terminalPane = new LinearLayout(this);
        terminalPane.setOrientation(LinearLayout.VERTICAL);
        terminalView = new TerminalView(this, null);
        terminalView.setBackgroundColor(0xFF000000);
        terminalView.setFocusable(true);
        terminalView.setFocusableInTouchMode(true);
        terminalView.setKeepScreenOn(true);
        terminalView.setTerminalViewClient(this);
        terminalPane.addView(terminalView, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        terminalPane.addView(extraKeys(), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)));
        body.addView(terminalPane, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private View extraKeys() {
        HorizontalScrollView scroll = new HorizontalScrollView(this);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setBackgroundColor(0xFF1B1B1B);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        scroll.addView(row);
        key(row, "ESC", v -> sendKey(KeyEvent.KEYCODE_ESCAPE));
        key(row, "TAB", v -> sendKey(KeyEvent.KEYCODE_TAB));
        ctrlKey = key(row, "CTRL", v -> {
            ctrl = !ctrl;
            refreshToggles();
        });
        altKey = key(row, "ALT", v -> {
            alt = !alt;
            refreshToggles();
        });
        key(row, "←", v -> sendKey(KeyEvent.KEYCODE_DPAD_LEFT));
        key(row, "↓", v -> sendKey(KeyEvent.KEYCODE_DPAD_DOWN));
        key(row, "↑", v -> sendKey(KeyEvent.KEYCODE_DPAD_UP));
        key(row, "→", v -> sendKey(KeyEvent.KEYCODE_DPAD_RIGHT));
        for (String s : new String[]{"-", "/", "|", "~", "&", ">", "*", "$"}) key(row, s, v -> sendText(s));
        key(row, "HOME", v -> sendKey(KeyEvent.KEYCODE_MOVE_HOME));
        key(row, "END", v -> sendKey(KeyEvent.KEYCODE_MOVE_END));
        key(row, "PGUP", v -> sendKey(KeyEvent.KEYCODE_PAGE_UP));
        key(row, "PGDN", v -> sendKey(KeyEvent.KEYCODE_PAGE_DOWN));
        return scroll;
    }

    private MaterialButton key(LinearLayout row, String label, View.OnClickListener click) {
        MaterialButton b = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setTypeface(Typeface.MONOSPACE);
        b.setMinWidth(dp(44));
        b.setMinimumWidth(dp(44));
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setInsetTop(0);
        b.setInsetBottom(0);
        b.setPadding(dp(8), 0, dp(8), 0);
        b.setCornerRadius(dp(6));
        b.setOnClickListener(click);
        row.addView(b, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)));
        return b;
    }

    private void refreshToggles() {
        if (ctrlKey != null) ctrlKey.setBackgroundColor(ctrl ? 0xFF2E7D32 : Color.TRANSPARENT);
        if (altKey != null) altKey.setBackgroundColor(alt ? 0xFF2E7D32 : Color.TRANSPARENT);
    }

    private void consumeToggles() {
        if (ctrl || alt) {
            ctrl = false;
            alt = false;
            refreshToggles();
        }
    }

    private void sendKey(int keyCode) {
        int meta = (ctrl ? KeyEvent.META_CTRL_ON | KeyEvent.META_CTRL_LEFT_ON : 0) | (alt ? KeyEvent.META_ALT_ON | KeyEvent.META_ALT_LEFT_ON : 0);
        long now = System.currentTimeMillis();
        terminalView.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, meta));
        terminalView.dispatchKeyEvent(new KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0, meta));
        consumeToggles();
    }

    private void sendText(String s) {
        TerminalSession current = session;
        if (current == null || !current.isRunning()) return;
        if (alt) current.write("\033");
        current.write(s);
        consumeToggles();
    }

    private void buildSetupPane() {
        setupPane = new LinearLayout(this);
        setupPane.setOrientation(LinearLayout.VERTICAL);
        setupPane.setGravity(Gravity.CENTER_HORIZONTAL);
        setupPane.setPadding(dp(24), dp(32), dp(24), dp(24));
        setupPane.setBackgroundColor(0xFF000000);

        TextView title = new TextView(this);
        title.setText(R.string.termux_setup_title);
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        setupPane.addView(title);

        TextView info = new TextView(this);
        info.setText(getString(R.string.termux_setup_message, TermuxEnvironment.arch()));
        info.setTextColor(0xFFCFD8DC);
        info.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        info.setLineSpacing(dp(2), 1f);
        info.setPadding(0, dp(12), 0, dp(16));
        setupPane.addView(info);

        GradientDrawable box = new GradientDrawable();
        box.setColor(0xFF1E1E1E);
        box.setCornerRadius(dp(12));
        LinearLayout status = new LinearLayout(this);
        status.setOrientation(LinearLayout.VERTICAL);
        status.setBackground(box);
        status.setPadding(dp(16), dp(12), dp(16), dp(12));
        setupText = new TextView(this);
        setupText.setTextColor(0xFFB0BEC5);
        setupText.setTypeface(Typeface.MONOSPACE);
        setupText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        setupText.setTextIsSelectable(true);
        status.addView(setupText);
        setupProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        setupProgress.setMax(100);
        setupProgress.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(8);
        status.addView(setupProgress, plp);
        setupPane.addView(status, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        setupButton = new MaterialButton(this);
        setupButton.setText(R.string.termux_install);
        setupButton.setOnClickListener(v -> startInstall());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.topMargin = dp(20);
        setupPane.addView(setupButton, blp);

        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(setupPane);
        body.addView(scroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    private void showSetup(@Nullable String error) {
        terminalPane.setVisibility(View.GONE);
        ((View) setupPane.getParent()).setVisibility(View.VISIBLE);
        setupProgress.setVisibility(View.GONE);
        setupButton.setEnabled(true);
        if (error == null) {
            setupText.setText(TermuxEnvironment.proot(this) == null ? getString(R.string.termux_no_proot)
                    : getString(R.string.termux_setup_ready));
            setupButton.setText(R.string.termux_install);
        } else {
            setupText.setText(getString(R.string.termux_failed, error));
            setupButton.setText(R.string.termux_retry);
        }
        rebuildMenu();
    }

    private void showTerminal() {
        ((View) setupPane.getParent()).setVisibility(View.GONE);
        terminalPane.setVisibility(View.VISIBLE);
        terminalView.setTextSize(fontSize);
        if (session == null || !session.isRunning()) {
            try {
                session = TermuxEnvironment.createSession(getApplicationContext(), this);
            } catch (Exception e) {
                Log.e(TAG, "session", e);
                showSetup(String.valueOf(e.getMessage()));
                return;
            }
        } else {
            session.updateTerminalSessionClient(this);
        }
        terminalView.attachSession(session);
        terminalView.requestFocus();
        rebuildMenu();
    }

    // ------------------------------------------------------------------ install

    private void startInstall() {
        if (installing) return;
        if (TermuxEnvironment.proot(this) == null) {
            SketchwareUtil.toastError(getString(R.string.termux_no_proot));
            return;
        }
        installing = true;
        cancel.set(false);
        setupButton.setEnabled(false);
        setupProgress.setVisibility(View.VISIBLE);
        setupProgress.setIndeterminate(true);
        setupText.setText(R.string.termux_connecting);
        Context app = getApplicationContext();
        TermuxEnvironment.Strings strings = new TermuxEnvironment.Strings() {
            @Override
            public String downloading(String done, String total) {
                return app.getString(R.string.termux_downloading, done, total);
            }

            @Override
            public String extracting(int files) {
                return app.getString(R.string.termux_extracting, files);
            }

            @Override
            public String linking() {
                return app.getString(R.string.termux_linking);
            }

            @Override
            public String finishing() {
                return app.getString(R.string.termux_finishing);
            }
        };
        new Thread(() -> {
            String error = null;
            try {
                TermuxEnvironment.install(app, (step, percent) -> main.post(() -> {
                    if (isDestroyed()) return;
                    setupText.setText(step);
                    setupProgress.setIndeterminate(percent < 0);
                    if (percent >= 0) setupProgress.setProgress(percent);
                }), cancel, strings);
            } catch (Throwable t) {
                Log.e(TAG, "install", t);
                error = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            String err = error;
            main.post(() -> {
                installing = false;
                if (isDestroyed()) return;
                if (err == null) showTerminal();
                else showSetup(err);
            });
        }, "termux-bootstrap").start();
    }

    // ------------------------------------------------------------------ menu

    private static final int MENU_KEYBOARD = 1;
    private static final int MENU_PASTE = 2;
    private static final int MENU_NEW = 3;
    private static final int MENU_REINSTALL = 4;
    private static final int MENU_CLOSE = 5;

    private void rebuildMenu() {
        Menu menu = toolbar.getMenu();
        menu.clear();
        boolean ready = TermuxEnvironment.isInstalled(this);
        if (ready) {
            MenuItem keyboard = menu.add(0, MENU_KEYBOARD, 0, R.string.termux_menu_keyboard);
            keyboard.setIcon(R.drawable.ic_mtrl_keyboard);
            keyboard.setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
            if (keyboard.getIcon() != null) keyboard.getIcon().setTint(Color.WHITE);
            menu.add(0, MENU_PASTE, 1, R.string.termux_menu_paste);
            menu.add(0, MENU_NEW, 2, R.string.termux_menu_new_session);
            menu.add(0, MENU_CLOSE, 3, R.string.termux_menu_close);
            menu.add(0, MENU_REINSTALL, 4, R.string.termux_menu_reinstall);
        }
        if (toolbar.getOverflowIcon() != null) toolbar.getOverflowIcon().setTint(Color.WHITE);
    }

    private boolean onMenuItem(MenuItem item) {
        switch (item.getItemId()) {
            case MENU_KEYBOARD -> {
                terminalView.requestFocus();
                InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                imm.toggleSoftInput(InputMethodManager.SHOW_IMPLICIT, 0);
            }
            case MENU_PASTE -> {
                if (session != null) onPasteTextFromClipboard(session);
            }
            case MENU_NEW -> {
                if (session != null) session.finishIfRunning();
                session = null;
                showTerminal();
            }
            case MENU_CLOSE -> {
                if (session != null) session.finishIfRunning();
                session = null;
                finish();
            }
            case MENU_REINSTALL -> new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.termux_menu_reinstall)
                    .setMessage(R.string.termux_reinstall_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.termux_reinstall_ok, (d, w) -> {
                        if (session != null) session.finishIfRunning();
                        session = null;
                        TermuxEnvironment.deleteRecursive(TermuxEnvironment.prefixDir(this));
                        showSetup(null);
                        startInstall();
                    })
                    .show();
            default -> {
                return false;
            }
        }
        return true;
    }

    @Override
    public void onDestroy() {
        cancel.set(installing && isFinishing());
        super.onDestroy();
    }

    // ------------------------------------------------------------------ TerminalSessionClient

    @Override
    public void onTextChanged(TerminalSession changedSession) {
        if (changedSession == session) terminalView.onScreenUpdated();
    }

    @Override
    public void onTitleChanged(TerminalSession changedSession) {
    }

    @Override
    public void onSessionFinished(TerminalSession finishedSession) {
        if (finishedSession != session || isFinishing()) return;
        int status = finishedSession.getExitStatus();
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.termux_title)
                .setMessage(getString(R.string.termux_session_ended, status))
                .setPositiveButton(R.string.termux_menu_new_session, (d, w) -> {
                    session = null;
                    showTerminal();
                })
                .setNegativeButton(R.string.termux_menu_close, (d, w) -> {
                    session = null;
                    finish();
                })
                .setCancelable(false)
                .show();
    }

    @Override
    public void onCopyTextToClipboard(TerminalSession s, String text) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("terminal", text));
        SketchwareUtil.toast(getString(R.string.termux_copied));
    }

    @Override
    public void onPasteTextFromClipboard(TerminalSession s) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = cm.getPrimaryClip();
        CharSequence text = clip == null || clip.getItemCount() == 0 ? null : clip.getItemAt(0).coerceToText(this);
        if (text == null || text.length() == 0) {
            SketchwareUtil.toast(getString(R.string.termux_nothing_to_paste));
            return;
        }
        s.write(text.toString().replace("\r\n", "\r").replace('\n', '\r'));
    }

    @Override
    public void onBell(TerminalSession s) {
    }

    @Override
    public void onColorsChanged(TerminalSession s) {
        terminalView.onScreenUpdated();
    }

    @Override
    public void onTerminalCursorStateChange(boolean state) {
    }

    @Override
    public Integer getTerminalCursorStyle() {
        return null;
    }

    // ------------------------------------------------------------------ TerminalViewClient

    @Override
    public float onScale(float scale) {
        int next = fontSize + (scale > 1f ? 1 : -1);
        if (next >= dp(6) && next <= dp(30) && next != fontSize) {
            fontSize = next;
            terminalView.setTextSize(fontSize);
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putInt("font", fontSize).apply();
        }
        return 1f;
    }

    @Override
    public void onSingleTapUp(MotionEvent e) {
        if (terminalView.isSelectingText()) {
            terminalView.stopTextSelectionMode();
            return;
        }
        terminalView.requestFocus();
        InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        imm.showSoftInput(terminalView, InputMethodManager.SHOW_IMPLICIT);
    }

    @Override
    public boolean shouldBackButtonBeMappedToEscape() {
        return false;
    }

    @Override
    public boolean shouldEnforceCharBasedInput() {
        return true;
    }

    @Override
    public boolean shouldUseCtrlSpaceWorkaround() {
        return false;
    }

    @Override
    public boolean isTerminalViewSelected() {
        return terminalView.hasFocus();
    }

    @Override
    public void copyModeChanged(boolean copyMode) {
    }

    @Override
    public boolean onKeyDown(int keyCode, KeyEvent e, TerminalSession s) {
        return false;
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent e) {
        if (!KeyEvent.isModifierKey(keyCode)) consumeToggles();
        return false;
    }

    @Override
    public boolean onLongPress(MotionEvent event) {
        terminalView.startTextSelectionMode(event);
        return true;
    }

    @Override
    public boolean readControlKey() {
        return ctrl;
    }

    @Override
    public boolean readAltKey() {
        return alt;
    }

    @Override
    public boolean readShiftKey() {
        return false;
    }

    @Override
    public boolean readFnKey() {
        return false;
    }

    @Override
    public boolean onCodePoint(int codePoint, boolean ctrlDown, TerminalSession s) {
        consumeToggles();
        return false;
    }

    @Override
    public void onEmulatorSet() {
        terminalView.setTextSize(fontSize);
    }

    @Override
    public void logError(String tag, String message) {
        Log.e(tag, message);
    }

    @Override
    public void logWarn(String tag, String message) {
        Log.w(tag, message);
    }

    @Override
    public void logInfo(String tag, String message) {
        Log.i(tag, message);
    }

    @Override
    public void logDebug(String tag, String message) {
        Log.d(tag, message);
    }

    @Override
    public void logVerbose(String tag, String message) {
        Log.v(tag, message);
    }

    @Override
    public void logStackTraceWithMessage(String tag, String message, Exception e) {
        Log.e(tag, message, e);
    }

    @Override
    public void logStackTrace(String tag, Exception e) {
        Log.e(tag, String.valueOf(e.getMessage()), e);
    }
}
