package pro.sketchware.activities.github;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.media.MediaScannerConnection;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.TypedValue;
import android.util.Xml;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.snackbar.Snackbar;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlSerializer;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.R;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwareUtil;

/**
 * The cloud emulator's device tools: controls (rotation, volume, notifications, dark mode, language, font
 * size, layout bounds), screen sizes, simulated location / battery / SMS / calls / network, app permissions,
 * a file manager, the app's data (SharedPreferences and SQLite), clipboard sync, screenshots, screen
 * recordings, deep links and a Monkey stress test.
 */
public final class CloudDeviceTools {

    public interface Host {
        Activity activity();

        /** The device the tools act on (null when none is online) */
        @Nullable
        CloudEmulator.Session target();

        /** Package of the app on the emulator ("" when unknown) */
        String packageName();

        @Nullable
        String scId();

        /** Asks for a file on the phone (Storage Access Framework). */
        void pickFile(Consumer<Uri> callback);
    }

    private interface Work<T> {
        T run(CloudDevice device) throws Exception;
    }

    private static final String PREFS = "cloud_emulator_tools";

    private final Host host;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private boolean recording;
    private int rotation;
    private boolean layoutBounds;
    private boolean showTouches;
    // clipboard sync
    private volatile boolean clipboardSync;
    private volatile String lastFromEmulator;
    private volatile String lastFromPhone;
    private volatile int clipboardSeq = -1;
    @Nullable
    private ClipboardManager.OnPrimaryClipChangedListener clipListener;

    public CloudDeviceTools(Host host) {
        this.host = host;
    }

    public void destroy() {
        stopClipboardSync();
        executor.shutdownNow();
        handler.removeCallbacksAndMessages(null);
    }

    private Activity activity() {
        return host.activity();
    }

    private String s(int id, Object... args) {
        return activity().getString(id, args);
    }

    // ------------------------------------------------------------------ menu

    public void showMenu() {
        Activity a = activity();
        new OptionsBottomSheet(a)
                .setTitle(s(R.string.emu_tools_title))
                .addOption(R.drawable.ic_mtrl_tune, R.string.emu_tools_controls, R.string.emu_tools_controls_desc, this::showControls)
                .addOption(R.drawable.ic_mtrl_screen, R.string.emu_tools_sizes, R.string.emu_tools_sizes_desc, this::showSizes)
                .addOption(R.drawable.ic_mtrl_sensors, R.string.emu_tools_simulate, R.string.emu_tools_simulate_desc, this::showSimulate)
                .addOption(R.drawable.ic_mtrl_shield_lock, R.string.emu_tools_permissions, R.string.emu_tools_permissions_desc, this::showPermissions)
                .addOption(R.drawable.ic_mtrl_folder, R.string.emu_tools_files, R.string.emu_tools_files_desc, () -> showFiles("/sdcard"))
                .addOption(R.drawable.ic_mtrl_database_edit, R.string.emu_tools_data, R.string.emu_tools_data_desc, this::showAppData)
                .addOption(R.drawable.ic_mtrl_text_select, R.string.emu_tools_clipboard, R.string.emu_tools_clipboard_desc, this::showClipboard)
                .addOption(R.drawable.ic_mtrl_camera, R.string.emu_tools_screenshot, R.string.emu_tools_screenshot_desc, this::screenshot)
                .addOption(R.drawable.ic_mtrl_video, recording ? R.string.emu_tools_record_stop : R.string.emu_tools_record,
                        R.string.emu_tools_record_desc, this::toggleRecording)
                .addOption(R.drawable.ic_mtrl_link, R.string.emu_tools_deeplink, R.string.emu_tools_deeplink_desc, this::showDeepLink)
                .addOption(R.drawable.ic_mtrl_bug_report, R.string.emu_tools_monkey, R.string.emu_tools_monkey_desc, this::showMonkey)
                .addOption(R.drawable.ic_mtrl_ai, R.string.emu_tools_ai_tester, R.string.emu_tools_ai_tester_desc,
                        () -> new CloudAiExplorer(host).showStartDialog())
                .show();
    }

    // ------------------------------------------------------------------ helpers

    private <T> void background(@Nullable String progress, Work<T> work, @Nullable Consumer<T> done) {
        CloudEmulator.Session session = host.target();
        if (session == null || session.url == null) {
            SketchwareUtil.toast(s(R.string.cloud_emulator_not_ready));
            return;
        }
        AlertDialog dialog = progress == null ? null : progressDialog(progress);
        executor.execute(() -> {
            try {
                T result = work.run(new CloudDevice(session));
                handler.post(() -> {
                    if (dialog != null) dialog.dismiss();
                    if (activity().isFinishing()) return;
                    if (done != null) done.accept(result);
                });
            } catch (Exception e) {
                handler.post(() -> {
                    if (dialog != null) dialog.dismiss();
                    if (!activity().isFinishing()) showError(e);
                });
            }
        });
    }

    private void shell(String command, @Nullable String doneToast) {
        background(null, d -> d.shell(command), r -> {
            if (!r.ok() && !r.output.trim().isEmpty()) SketchwareUtil.toastError(r.output.trim());
            else if (doneToast != null) SketchwareUtil.toast(doneToast);
        });
    }

    private void adbEmu(String doneToast, String... args) {
        String[] full = new String[args.length + 1];
        full[0] = "emu";
        System.arraycopy(args, 0, full, 1, args.length);
        background(null, d -> d.adb(30, full), r -> {
            String out = r.output.trim();
            if (!r.ok() || out.startsWith("KO")) SketchwareUtil.toastError(out.isEmpty() ? "adb emu failed" : out);
            else SketchwareUtil.toast(doneToast);
        });
    }

    private AlertDialog progressDialog(String text) {
        Activity a = activity();
        LinearLayout box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(16), dp(24), dp(8));
        TextView label = new TextView(a);
        label.setText(text);
        box.addView(label);
        LinearProgressIndicator bar = new LinearProgressIndicator(a);
        bar.setIndeterminate(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        box.addView(bar, lp);
        return new MaterialAlertDialogBuilder(a).setView(box).setCancelable(false).show();
    }

    private void showError(Exception e) {
        String message = e.getMessage() == null ? e.toString() : e.getMessage();
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_tools_failed)
                .setMessage(message)
                .setPositiveButton(R.string.common_word_ok, null)
                .show();
    }

    private boolean needPackage() {
        if (host.packageName().isEmpty()) {
            SketchwareUtil.toast(s(R.string.emu_tools_no_package));
            return true;
        }
        return false;
    }

    private void showText(String title, String text) {
        TextView view = new TextView(activity());
        view.setText(text);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        view.setTextIsSelectable(true);
        view.setPadding(dp(16), dp(8), dp(16), dp(8));
        HorizontalScrollView h = new HorizontalScrollView(activity());
        h.addView(view);
        ScrollView v = new ScrollView(activity());
        v.addView(h);
        new MaterialAlertDialogBuilder(activity())
                .setTitle(title)
                .setView(v)
                .setPositiveButton(R.string.common_word_close, null)
                .setNeutralButton(R.string.logcat_copy, (d, w) -> copy(text))
                .show();
    }

    private void copy(String text) {
        ClipboardManager cm = (ClipboardManager) activity().getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("emulator", text));
        SketchwareUtil.toast(s(R.string.logcat_copied));
    }

    private EditText input(String hint, @Nullable String value, boolean multiline) {
        EditText input = new EditText(activity());
        input.setHint(hint);
        if (value != null) input.setText(value);
        if (multiline) {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            input.setMinLines(3);
        } else {
            input.setSingleLine(true);
        }
        return input;
    }

    private View padded(View view) {
        LinearLayout box = new LinearLayout(activity());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), 0);
        box.addView(view);
        return box;
    }

    private SharedPreferences prefs() {
        return activity().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, activity().getResources().getDisplayMetrics());
    }

    private int api() {
        CloudEmulator.Session session = host.target();
        return session == null || session.api <= 0 ? 30 : session.api;
    }

    // ------------------------------------------------------------------ controls

    private void showControls() {
        Activity a = activity();
        LinearLayout grid = new LinearLayout(a);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(16), dp(8), dp(16), dp(8));
        addRow(grid, button(R.string.emu_ctl_rotate, v -> rotate()),
                button(R.string.emu_ctl_power, v -> key(26)));
        addRow(grid, button(R.string.emu_ctl_volume_up, v -> key(24)),
                button(R.string.emu_ctl_volume_down, v -> key(25)));
        addRow(grid, button(R.string.emu_ctl_back, v -> key(4)),
                button(R.string.emu_ctl_home, v -> key(3)));
        addRow(grid, button(R.string.emu_ctl_recents, v -> key(187)),
                button(R.string.emu_ctl_notifications, v -> shell("cmd statusbar expand-notifications 2>/dev/null || service call statusbar 1", null)));
        addRow(grid, button(R.string.emu_ctl_quick_settings, v -> shell("cmd statusbar expand-settings 2>/dev/null || service call statusbar 2", null)),
                button(R.string.emu_ctl_collapse, v -> shell("cmd statusbar collapse 2>/dev/null || service call statusbar 2", null)));
        addRow(grid, button(R.string.emu_ctl_dark_on, v -> shell("cmd uimode night yes", s(R.string.emu_ctl_done))),
                button(R.string.emu_ctl_dark_off, v -> shell("cmd uimode night no", s(R.string.emu_ctl_done))));
        addRow(grid, button(R.string.emu_ctl_language, v -> showLanguage()),
                button(R.string.emu_ctl_font, v -> showFontScale()));
        addRow(grid, button(R.string.emu_ctl_layout_bounds, v -> {
                    layoutBounds = !layoutBounds;
                    shell("setprop debug.layout " + layoutBounds + "; service call activity 1599295570 > /dev/null", s(R.string.emu_ctl_done));
                }),
                button(R.string.emu_ctl_show_touches, v -> {
                    showTouches = !showTouches;
                    shell("settings put system show_touches " + (showTouches ? 1 : 0), s(R.string.emu_ctl_done));
                }));
        ScrollView scroll = new ScrollView(a);
        scroll.addView(grid);
        new MaterialAlertDialogBuilder(a)
                .setTitle(R.string.emu_tools_controls)
                .setView(scroll)
                .setPositiveButton(R.string.common_word_close, null)
                .show();
    }

    private MaterialButton button(int text, View.OnClickListener listener) {
        MaterialButton b = new MaterialButton(activity(), null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        b.setText(text);
        b.setOnClickListener(listener);
        b.setAllCaps(false);
        return b;
    }

    private void addRow(LinearLayout grid, View first, View second) {
        LinearLayout row = new LinearLayout(activity());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp.setMargins(dp(4), 0, dp(4), 0);
        row.addView(first, lp);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
        lp2.setMargins(dp(4), 0, dp(4), 0);
        row.addView(second, lp2);
        grid.addView(row);
    }

    private void key(int code) {
        background(null, d -> d.shell("input keyevent " + code), null);
    }

    private void rotate() {
        rotation = (rotation + 1) % 4;
        shell("settings put system accelerometer_rotation 0; settings put system user_rotation " + rotation, null);
    }

    private static final String[][] LANGUAGES = {
            {"العربية (مصر)", "ar-EG"}, {"العربية (السعودية)", "ar-SA"}, {"English (US)", "en-US"}, {"Français", "fr-FR"},
            {"Deutsch", "de-DE"}, {"Español", "es-ES"}, {"Türkçe", "tr-TR"}, {"Русский", "ru-RU"}, {"中文 (简体)", "zh-CN"},
            {"日本語", "ja-JP"}, {"हिन्दी", "hi-IN"}, {"اردو", "ur-PK"}, {"فارسی", "fa-IR"}, {"Bahasa Indonesia", "in-ID"}};

    private void showLanguage() {
        String[] labels = new String[LANGUAGES.length];
        for (int i = 0; i < labels.length; i++) labels[i] = LANGUAGES[i][0];
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_ctl_language)
                .setItems(labels, (d, which) -> chooseLanguageScope(LANGUAGES[which][1]))
                .show();
    }

    private void chooseLanguageScope(String tag) {
        String pkg = host.packageName();
        List<String> options = new ArrayList<>();
        options.add(s(R.string.emu_ctl_language_device));
        if (api() >= 33 && !pkg.isEmpty()) options.add(s(R.string.emu_ctl_language_app));
        new MaterialAlertDialogBuilder(activity())
                .setTitle(tag)
                .setItems(options.toArray(new String[0]), (d, which) -> {
                    if (which == 1) {
                        shell("cmd locale set-app-locales " + pkg + " --locales " + tag, s(R.string.emu_ctl_done));
                        return;
                    }
                    background(s(R.string.emu_ctl_language_applying), dev -> {
                        CloudDevice.Result root = dev.adb(60, "root");
                        if (!root.ok()) {
                            if (api() >= 33 && !pkg.isEmpty()) {
                                dev.shell("cmd locale set-app-locales " + pkg + " --locales " + tag);
                                return s(R.string.emu_ctl_language_app_only);
                            }
                            throw new IOException(root.output);
                        }
                        dev.shell("setprop persist.sys.locale " + tag + "; setprop persist.sys.language " + tag.substring(0, 2)
                                + "; setprop ctl.restart zygote");
                        return s(R.string.emu_ctl_language_restarting);
                    }, SketchwareUtil::toast);
                })
                .show();
    }

    private void showFontScale() {
        String[] scales = {"0.85", "1.0", "1.15", "1.3", "1.5", "1.8", "2.0"};
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_ctl_font)
                .setItems(scales, (d, which) -> shell("settings put system font_scale " + scales[which], s(R.string.emu_ctl_done)))
                .show();
    }

    // ------------------------------------------------------------------ screen sizes

    private static final String[][] SIZES = {
            {"emu_size_small", "480x854", "240"},
            {"emu_size_normal", "", ""},
            {"emu_size_large", "1080x2400", "420"},
            {"emu_size_tablet7", "800x1280", "213"},
            {"emu_size_tablet10", "1200x1920", "240"},
            {"emu_size_foldable", "1768x2208", "420"},
            {"emu_size_landscape", "1560x720", "320"}};

    private void showSizes() {
        Activity a = activity();
        String[] labels = new String[SIZES.length + 1];
        for (int i = 0; i < SIZES.length; i++) {
            int id = a.getResources().getIdentifier(SIZES[i][0], "string", a.getPackageName());
            labels[i] = (id != 0 ? a.getString(id) : SIZES[i][0]) + (SIZES[i][1].isEmpty() ? "" : "  ·  " + SIZES[i][1] + " @" + SIZES[i][2] + "dpi");
        }
        labels[SIZES.length] = s(R.string.emu_size_custom);
        new MaterialAlertDialogBuilder(a)
                .setTitle(R.string.emu_tools_sizes)
                .setItems(labels, (d, which) -> {
                    if (which == SIZES.length) {
                        customSize();
                    } else if (SIZES[which][1].isEmpty()) {
                        shell("wm size reset; wm density reset; settings put system user_rotation 0", s(R.string.emu_ctl_done));
                    } else {
                        shell("wm size " + SIZES[which][1] + "; wm density " + SIZES[which][2], s(R.string.emu_ctl_done));
                    }
                })
                .show();
    }

    private void customSize() {
        LinearLayout box = new LinearLayout(activity());
        box.setOrientation(LinearLayout.VERTICAL);
        EditText size = input("1080x2340", null, false);
        EditText dpi = input("420", null, false);
        dpi.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(size);
        box.addView(dpi);
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_size_custom)
                .setView(padded(box))
                .setPositiveButton(R.string.common_word_ok, (d, w) -> {
                    String sz = size.getText().toString().trim().toLowerCase(Locale.ROOT).replace('×', 'x').replace(" ", "");
                    String dp = dpi.getText().toString().trim();
                    if (!sz.matches("\\d{3,4}x\\d{3,4}")) {
                        SketchwareUtil.toastError(s(R.string.emu_size_invalid));
                        return;
                    }
                    shell("wm size " + sz + (dp.matches("\\d{2,3}") ? "; wm density " + dp : ""), s(R.string.emu_ctl_done));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ simulation

    private void showSimulate() {
        String[] items = {s(R.string.emu_sim_location), s(R.string.emu_sim_battery), s(R.string.emu_sim_sms),
                s(R.string.emu_sim_call), s(R.string.emu_sim_network)};
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_tools_simulate)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0 -> showLocation();
                        case 1 -> showBattery();
                        case 2 -> showSms();
                        case 3 -> showCall();
                        default -> showNetwork();
                    }
                })
                .show();
    }

    private static final Object[][] CITIES = {
            {"القاهرة · Cairo", 30.0444, 31.2357}, {"الإسكندرية · Alexandria", 31.2001, 29.9187},
            {"الرياض · Riyadh", 24.7136, 46.6753}, {"مكة · Mecca", 21.3891, 39.8579}, {"دبي · Dubai", 25.2048, 55.2708},
            {"London", 51.5072, -0.1276}, {"New York", 40.7128, -74.0060}, {"Tokyo", 35.6762, 139.6503}};

    private void showLocation() {
        String[] labels = new String[CITIES.length + 2];
        labels[0] = s(R.string.emu_tools_location_map);
        labels[1] = s(R.string.emu_sim_location_manual);
        for (int i = 0; i < CITIES.length; i++) labels[i + 2] = (String) CITIES[i][0];
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_sim_location)
                .setItems(labels, (d, which) -> {
                    if (which == 0) {
                        double lat = Double.longBitsToDouble(prefs().getLong("lat", Double.doubleToLongBits(30.0444)));
                        double lon = Double.longBitsToDouble(prefs().getLong("lon", Double.doubleToLongBits(31.2357)));
                        pro.sketchware.emulator.MapPicker.show(activity(), lat, lon, this::setLocation);
                    } else if (which == 1) {
                        manualLocation();
                    } else {
                        setLocation((Double) CITIES[which - 2][1], (Double) CITIES[which - 2][2]);
                    }
                })
                .show();
    }

    private void manualLocation() {
        EditText input = input("30.0444, 31.2357", null, false);
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_sim_location_manual)
                .setView(padded(input))
                .setPositiveButton(R.string.common_word_ok, (d, w) -> {
                    String[] parts = input.getText().toString().split("[,\\s]+");
                    try {
                        setLocation(Double.parseDouble(parts[0]), Double.parseDouble(parts[1]));
                    } catch (Exception e) {
                        SketchwareUtil.toastError(s(R.string.emu_sim_location_invalid));
                    }
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void setLocation(double lat, double lon) {
        prefs().edit().putLong("lat", Double.doubleToLongBits(lat)).putLong("lon", Double.doubleToLongBits(lon)).apply();
        // the console takes longitude first
        adbEmu(s(R.string.emu_sim_location_set, String.format(Locale.US, "%.5f, %.5f", lat, lon)),
                "geo", "fix", String.format(Locale.US, "%.6f", lon), String.format(Locale.US, "%.6f", lat));
    }

    private void showBattery() {
        String[] items = {"100%", "80%", "50%", "20%", "5%", s(R.string.emu_sim_charging_on), s(R.string.emu_sim_charging_off),
                s(R.string.emu_sim_battery_reset)};
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_sim_battery)
                .setItems(items, (d, which) -> {
                    if (which <= 4) {
                        String level = items[which].replace("%", "");
                        adbEmu(s(R.string.emu_ctl_done), "power", "capacity", level);
                    } else if (which == 5) {
                        adbEmu(s(R.string.emu_ctl_done), "power", "ac", "on");
                    } else if (which == 6) {
                        adbEmu(s(R.string.emu_ctl_done), "power", "ac", "off");
                    } else {
                        shell("dumpsys battery reset", s(R.string.emu_ctl_done));
                    }
                })
                .show();
    }

    private void showSms() {
        LinearLayout box = new LinearLayout(activity());
        box.setOrientation(LinearLayout.VERTICAL);
        EditText number = input(s(R.string.emu_sim_phone), "5551234", false);
        number.setInputType(InputType.TYPE_CLASS_PHONE);
        EditText text = input(s(R.string.emu_sim_sms_text), null, true);
        box.addView(number);
        box.addView(text);
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_sim_sms)
                .setView(padded(box))
                .setPositiveButton(R.string.tests_send, (d, w) -> {
                    String n = number.getText().toString().replaceAll("[^0-9+]", "");
                    String t = text.getText().toString().replace('\n', ' ').trim();
                    if (n.isEmpty() || t.isEmpty()) return;
                    adbEmu(s(R.string.emu_sim_sms_sent), "sms", "send", n, t);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void showCall() {
        EditText number = input(s(R.string.emu_sim_phone), "5551234", false);
        number.setInputType(InputType.TYPE_CLASS_PHONE);
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_sim_call)
                .setView(padded(number))
                .setPositiveButton(R.string.emu_sim_call_start, (d, w) ->
                        adbEmu(s(R.string.emu_ctl_done), "gsm", "call", number.getText().toString().replaceAll("[^0-9+]", "")))
                .setNeutralButton(R.string.emu_sim_call_end, (d, w) ->
                        adbEmu(s(R.string.emu_ctl_done), "gsm", "cancel", number.getText().toString().replaceAll("[^0-9+]", "")))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void showNetwork() {
        String[] items = {s(R.string.emu_net_normal), s(R.string.emu_net_3g), s(R.string.emu_net_edge), s(R.string.emu_net_offline),
                s(R.string.emu_net_airplane_on), s(R.string.emu_net_airplane_off)};
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_sim_network)
                .setItems(items, (d, which) -> background(null, dev -> {
                    switch (which) {
                        case 0 -> {
                            dev.adb(30, "emu", "network", "speed", "full");
                            dev.adb(30, "emu", "network", "delay", "none");
                            dev.shell("svc wifi enable; svc data enable; cmd connectivity airplane-mode disable 2>/dev/null; true");
                        }
                        case 1 -> {
                            dev.adb(30, "emu", "network", "speed", "umts");
                            dev.adb(30, "emu", "network", "delay", "umts");
                        }
                        case 2 -> {
                            dev.adb(30, "emu", "network", "speed", "edge");
                            dev.adb(30, "emu", "network", "delay", "gprs");
                        }
                        case 3 -> dev.shell("svc wifi disable; svc data disable");
                        case 4 -> dev.shell("cmd connectivity airplane-mode enable 2>/dev/null || "
                                + "(settings put global airplane_mode_on 1; am broadcast -a android.intent.action.AIRPLANE_MODE --ez state true)");
                        default -> dev.shell("cmd connectivity airplane-mode disable 2>/dev/null || "
                                + "(settings put global airplane_mode_on 0; am broadcast -a android.intent.action.AIRPLANE_MODE --ez state false)");
                    }
                    return null;
                }, r -> SketchwareUtil.toast(s(R.string.emu_ctl_done))))
                .show();
    }

    // ------------------------------------------------------------------ permissions

    private void showPermissions() {
        if (needPackage()) return;
        String pkg = host.packageName();
        background(s(R.string.emu_perm_loading), d -> d.shell("dumpsys package " + pkg).output, dump -> {
            Map<String, Boolean> perms = parsePermissions(dump);
            String[] names = perms.keySet().toArray(new String[0]);
            boolean[] checked = new boolean[names.length];
            for (int i = 0; i < names.length; i++) checked[i] = Boolean.TRUE.equals(perms.get(names[i]));
            boolean[] original = checked.clone();
            String[] labels = new String[names.length];
            for (int i = 0; i < names.length; i++) labels[i] = names[i].replace("android.permission.", "");
            MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity())
                    .setTitle(R.string.emu_tools_permissions);
            if (names.length == 0) builder.setMessage(R.string.emu_perm_none);
            else builder.setMultiChoiceItems(labels, checked, (dlg, which, isChecked) -> checked[which] = isChecked);
            builder.setPositiveButton(R.string.common_word_save, (dlg, w) -> {
                        StringBuilder cmd = new StringBuilder();
                        for (int i = 0; i < names.length; i++) {
                            if (checked[i] != original[i]) {
                                cmd.append("pm ").append(checked[i] ? "grant " : "revoke ").append(pkg).append(' ').append(names[i]).append("; ");
                            }
                        }
                        if (cmd.length() > 0) shell(cmd.toString(), s(R.string.emu_ctl_done));
                    })
                    .setNeutralButton(R.string.emu_perm_app_actions, (dlg, w) -> showAppActions())
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
    }

    static Map<String, Boolean> parsePermissions(String dump) {
        Map<String, Boolean> perms = new LinkedHashMap<>();
        Pattern p = Pattern.compile("^\\s*([a-zA-Z0-9_.]+\\.permission\\.[A-Z0-9_]+|android\\.permission\\.[A-Z0-9_]+): granted=(true|false)");
        boolean runtime = false;
        for (String line : dump.split("\n")) {
            String t = line.trim();
            if (t.startsWith("runtime permissions:")) {
                runtime = true;
                continue;
            }
            if (runtime && (t.isEmpty() || t.endsWith(":") && !t.contains("granted="))) {
                if (!perms.isEmpty()) runtime = false;
                continue;
            }
            if (runtime) {
                Matcher m = p.matcher(line);
                if (m.find()) perms.put(m.group(1), "true".equals(m.group(2)));
            }
        }
        return perms;
    }

    private void showAppActions() {
        if (needPackage()) return;
        String pkg = host.packageName();
        String[] items = {s(R.string.emu_app_restart), s(R.string.emu_app_force_stop), s(R.string.emu_app_clear_data), s(R.string.emu_app_uninstall)};
        new MaterialAlertDialogBuilder(activity())
                .setTitle(pkg)
                .setItems(items, (d, which) -> {
                    switch (which) {
                        case 0 -> shell("am force-stop " + pkg + "; monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1 > /dev/null", s(R.string.emu_ctl_done));
                        case 1 -> shell("am force-stop " + pkg, s(R.string.emu_ctl_done));
                        case 2 -> new MaterialAlertDialogBuilder(activity())
                                .setMessage(s(R.string.emu_app_clear_confirm, pkg))
                                .setPositiveButton(R.string.emu_app_clear_data, (x, y) -> shell("pm clear " + pkg, s(R.string.emu_ctl_done)))
                                .setNegativeButton(R.string.common_word_cancel, null)
                                .show();
                        default -> new MaterialAlertDialogBuilder(activity())
                                .setMessage(s(R.string.emu_app_uninstall_confirm, pkg))
                                .setPositiveButton(R.string.emu_app_uninstall, (x, y) -> background(null, dev -> dev.adb(120, "uninstall", pkg),
                                        r -> SketchwareUtil.toast(r.output.trim())))
                                .setNegativeButton(R.string.common_word_cancel, null)
                                .show();
                    }
                })
                .show();
    }

    // ------------------------------------------------------------------ files

    private static final class Entry {
        final String name;
        final boolean dir;
        final long size;

        Entry(String name, boolean dir, long size) {
            this.name = name;
            this.dir = dir;
            this.size = size;
        }
    }

    private static final Pattern LS = Pattern.compile("^([dl\\-cbps])\\S*\\s+(?:\\d+\\s+)?\\S+\\s+\\S+\\s+(?:(\\d+)\\s+)?\\d{4}-\\d\\d-\\d\\d\\s+\\d\\d:\\d\\d\\s+(.+)$");

    static List<Entry> parseLs(String output) {
        List<Entry> entries = new ArrayList<>();
        for (String line : output.split("\n")) {
            Matcher m = LS.matcher(line.trim());
            if (!m.find()) continue;
            String name = m.group(3);
            boolean link = "l".equals(m.group(1));
            if (link && name.contains(" -> ")) name = name.substring(0, name.indexOf(" -> "));
            if (".".equals(name) || "..".equals(name)) continue;
            long size = m.group(2) == null ? 0 : Long.parseLong(m.group(2));
            entries.add(new Entry(name, "d".equals(m.group(1)) || link, size));
        }
        entries.sort((a, b) -> a.dir != b.dir ? (a.dir ? -1 : 1) : a.name.compareToIgnoreCase(b.name));
        return entries;
    }

    private String listCommand(String path) {
        String pkg = host.packageName();
        if (pkg.isEmpty() || !(path.startsWith("/data/data/") || path.startsWith("/data/user/"))) {
            return "ls -la " + CloudDevice.q(path + "/");
        }
        return "ls -la " + CloudDevice.q(path + "/") + " 2>/dev/null || run-as " + pkg + " ls -la " + CloudDevice.q(path + "/");
    }

    public void showFiles(String path) {
        background(s(R.string.emu_files_loading), d -> {
            if (path.startsWith("/data/")) d.adb(60, "root");
            return d.shell(listCommand(path)).output;
        }, output -> {
            List<Entry> entries = parseLs(output);
            List<String> labels = new ArrayList<>();
            labels.add("⬆  ..");
            for (Entry e : entries) {
                labels.add((e.dir ? "📁  " : "📄  ") + e.name + (e.dir ? "" : "   (" + humanSize(e.size) + ")"));
            }
            ListView list = new ListView(activity());
            list.setAdapter(new ArrayAdapter<>(activity(), android.R.layout.simple_list_item_1, labels));
            AlertDialog[] dialog = new AlertDialog[1];
            list.setOnItemClickListener((parent, view, position, id) -> {
                if (position == 0) {
                    String up = path.contains("/") && path.lastIndexOf('/') > 0 ? path.substring(0, path.lastIndexOf('/')) : "/";
                    dialog[0].dismiss();
                    showFiles(up);
                    return;
                }
                Entry e = entries.get(position - 1);
                String child = (path.endsWith("/") ? path : path + "/") + e.name;
                if (e.dir) {
                    dialog[0].dismiss();
                    showFiles(child);
                } else {
                    fileActions(child, e, () -> {
                        dialog[0].dismiss();
                        showFiles(path);
                    });
                }
            });
            dialog[0] = new MaterialAlertDialogBuilder(activity())
                    .setTitle(path)
                    .setView(list)
                    .setPositiveButton(R.string.common_word_close, null)
                    .setNeutralButton(R.string.emu_files_upload, (d, w) -> host.pickFile(uri -> upload(uri, path)))
                    .setNegativeButton(R.string.emu_files_go, (d, w) -> askPath(path))
                    .show();
        });
    }

    private void askPath(String current) {
        EditText input = input("/sdcard/Download", current, false);
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_files_go)
                .setView(padded(input))
                .setPositiveButton(R.string.common_word_ok, (d, w) -> {
                    String p = input.getText().toString().trim();
                    if (p.startsWith("/")) showFiles(p.length() > 1 ? p.replaceAll("/+$", "") : p);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static String humanSize(long size) {
        if (size < 1024) return size + " B";
        if (size < 1024 * 1024) return String.format(Locale.US, "%.1f KB", size / 1024f);
        return String.format(Locale.US, "%.1f MB", size / 1048576f);
    }

    private void fileActions(String path, Entry entry, Runnable refresh) {
        String[] items = {s(R.string.emu_files_download), s(R.string.emu_files_view_text), s(R.string.common_word_delete)};
        new MaterialAlertDialogBuilder(activity())
                .setTitle(entry.name)
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        background(s(R.string.emu_files_downloading), dev -> pull(dev, path), data -> {
                            try {
                                Uri uri = saveMedia(activity(), data, entry.name, guessMime(entry.name), Environment.DIRECTORY_DOWNLOADS);
                                Snackbar.make(activity().findViewById(android.R.id.content), s(R.string.emu_files_saved, entry.name),
                                        Snackbar.LENGTH_LONG).setAction(R.string.cloud_emulator_share, v -> share(uri, guessMime(entry.name))).show();
                            } catch (IOException e) {
                                showError(e);
                            }
                        });
                    } else if (which == 1) {
                        if (entry.size > 512 * 1024) {
                            SketchwareUtil.toast(s(R.string.emu_files_too_big));
                            return;
                        }
                        background(s(R.string.emu_files_downloading), dev -> pull(dev, path),
                                data -> showText(entry.name, new String(data, StandardCharsets.UTF_8)));
                    } else {
                        new MaterialAlertDialogBuilder(activity())
                                .setMessage(s(R.string.emu_files_delete_confirm, entry.name))
                                .setPositiveButton(R.string.common_word_delete, (x, y) -> background(null, dev -> {
                                    String pkg = host.packageName();
                                    String cmd = "rm -f " + CloudDevice.q(path);
                                    if (!pkg.isEmpty() && path.startsWith("/data/")) cmd += " 2>/dev/null || run-as " + pkg + " " + cmd;
                                    return dev.shell(cmd);
                                }, r -> refresh.run()))
                                .setNegativeButton(R.string.common_word_cancel, null)
                                .show();
                    }
                })
                .show();
    }

    private byte[] pull(CloudDevice device, String path) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("path", path);
        q.put("pkg", host.packageName());
        return device.getBytes("/pull", q, 300);
    }

    private void push(CloudDevice device, String path, byte[] data) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        q.put("path", path);
        q.put("pkg", host.packageName());
        JSONObject result;
        try {
            result = new JSONObject(new String(device.postBytes("/push", q, data, 600), StandardCharsets.UTF_8));
        } catch (org.json.JSONException e) {
            throw new IOException(e.getMessage(), e);
        }
        if (!result.optBoolean("ok")) throw new IOException(result.optString("error", "push failed"));
    }

    private void upload(Uri uri, String dir) {
        Activity a = activity();
        String name = "upload.bin";
        try (android.database.Cursor c = a.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst()) name = c.getString(0);
        } catch (Exception ignored) {
        }
        String target = (dir.endsWith("/") ? dir : dir + "/") + name.replace("/", "_");
        background(s(R.string.emu_files_uploading), dev -> {
            byte[] data;
            try (InputStream in = a.getContentResolver().openInputStream(uri)) {
                if (in == null) throw new IOException("Can't read " + uri);
                data = CloudDevice.readAll(in);
            }
            push(dev, target, data);
            return target;
        }, t -> {
            SketchwareUtil.toast(s(R.string.emu_files_uploaded, t));
            showFiles(dir);
        });
    }

    static String guessMime(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.endsWith(".png")) return "image/png";
        if (n.endsWith(".jpg") || n.endsWith(".jpeg")) return "image/jpeg";
        if (n.endsWith(".mp4")) return "video/mp4";
        if (n.endsWith(".txt") || n.endsWith(".log") || n.endsWith(".xml") || n.endsWith(".json")) return "text/plain";
        return "application/octet-stream";
    }

    /** Saves to the phone's shared storage (Pictures / Movies / Download → SketchwareArena) and returns a shareable Uri. */
    static Uri saveMedia(Context context, byte[] data, String name, String mime, String directory) throws IOException {
        if (Build.VERSION.SDK_INT >= 29) {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            values.put(MediaStore.MediaColumns.MIME_TYPE, mime);
            values.put(MediaStore.MediaColumns.RELATIVE_PATH, directory + "/SketchwareArena");
            Uri collection = mime.startsWith("image/") ? MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                    : mime.startsWith("video/") ? MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                    : MediaStore.Downloads.EXTERNAL_CONTENT_URI;
            Uri uri = context.getContentResolver().insert(collection, values);
            if (uri == null) throw new IOException("Couldn't create " + name);
            try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
                if (out == null) throw new IOException("Couldn't write " + name);
                out.write(data);
            }
            return uri;
        }
        File dir = new File(Environment.getExternalStoragePublicDirectory(directory), "SketchwareArena");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
        File file = new File(dir, name);
        try (OutputStream out = new FileOutputStream(file)) {
            out.write(data);
        }
        MediaScannerConnection.scanFile(context, new String[]{file.getAbsolutePath()}, new String[]{mime}, null);
        return FileProvider.getUriForFile(context, context.getPackageName() + ".provider", file);
    }

    private void share(Uri uri, String mime) {
        try {
            Intent intent = new Intent(Intent.ACTION_SEND).setType(mime).putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity().startActivity(Intent.createChooser(intent, null));
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    // ------------------------------------------------------------------ app data

    private void showAppData() {
        if (needPackage()) return;
        String pkg = host.packageName();
        String[] items = {s(R.string.emu_data_prefs), s(R.string.emu_data_databases), s(R.string.emu_data_files)};
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_tools_data)
                .setItems(items, (d, which) -> {
                    if (which == 0) listPrivate("shared_prefs", ".xml", this::openPrefs);
                    else if (which == 1) listPrivate("databases", null, this::openDatabase);
                    else showFiles("/data/data/" + pkg);
                })
                .show();
    }

    private void listPrivate(String sub, @Nullable String suffix, Consumer<String> open) {
        String pkg = host.packageName();
        String dir = "/data/data/" + pkg + "/" + sub;
        background(s(R.string.emu_files_loading), d -> {
            d.adb(60, "root");
            return d.shell(listCommand(dir)).output;
        }, output -> {
            List<String> names = new ArrayList<>();
            for (Entry e : parseLs(output)) {
                if (e.dir) continue;
                if (suffix != null && !e.name.endsWith(suffix)) continue;
                if (suffix == null && (e.name.endsWith("-journal") || e.name.endsWith("-wal") || e.name.endsWith("-shm"))) continue;
                names.add(e.name);
            }
            if (names.isEmpty()) {
                new MaterialAlertDialogBuilder(activity())
                        .setTitle(sub)
                        .setMessage(output.contains("ermission denied") || output.contains("not debuggable") || output.contains("run-as")
                                ? s(R.string.emu_data_no_access) : s(R.string.emu_data_empty))
                        .setPositiveButton(R.string.common_word_ok, null)
                        .show();
                return;
            }
            new MaterialAlertDialogBuilder(activity())
                    .setTitle(sub)
                    .setItems(names.toArray(new String[0]), (x, which) -> open.accept(dir + "/" + names.get(which)))
                    .show();
        });
    }

    private static final class Pref {
        String type;
        String name;
        String value;
        List<String> set;
    }

    private void openPrefs(String path) {
        background(s(R.string.emu_files_downloading), d -> parsePrefs(new String(pull(d, path), StandardCharsets.UTF_8)), prefs -> {
            String[] labels = new String[prefs.size()];
            for (int i = 0; i < prefs.size(); i++) {
                Pref p = prefs.get(i);
                labels[i] = p.name + " = " + (p.set != null ? p.set.toString() : p.value) + "   (" + p.type + ")";
            }
            new MaterialAlertDialogBuilder(activity())
                    .setTitle(path.substring(path.lastIndexOf('/') + 1))
                    .setItems(labels, (x, which) -> editPref(path, prefs, which))
                    .setPositiveButton(R.string.common_word_close, null)
                    .setNeutralButton(R.string.emu_data_add_key, (x, y) -> editPref(path, prefs, -1))
                    .show();
        });
    }

    static List<Pref> parsePrefs(String xml) throws Exception {
        List<Pref> list = new ArrayList<>();
        XmlPullParser parser = Xml.newPullParser();
        parser.setInput(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "UTF-8");
        Pref current = null;
        int event;
        while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                String tag = parser.getName();
                if ("map".equals(tag)) continue;
                if (current != null && "string".equals(tag) && current.set != null) {
                    current.set.add(parser.nextText());
                    continue;
                }
                Pref p = new Pref();
                p.type = tag;
                p.name = parser.getAttributeValue(null, "name");
                if ("string".equals(tag)) {
                    p.value = parser.nextText();
                    list.add(p);
                } else if ("set".equals(tag)) {
                    p.set = new ArrayList<>();
                    current = p;
                    list.add(p);
                } else {
                    p.value = parser.getAttributeValue(null, "value");
                    list.add(p);
                }
            } else if (event == XmlPullParser.END_TAG && "set".equals(parser.getName())) {
                current = null;
            }
        }
        return list;
    }

    static String writePrefs(List<Pref> prefs) throws IOException {
        XmlSerializer serializer = Xml.newSerializer();
        StringWriter writer = new StringWriter();
        serializer.setOutput(writer);
        serializer.startDocument("utf-8", true);
        serializer.startTag(null, "map");
        for (Pref p : prefs) {
            serializer.startTag(null, p.type);
            serializer.attribute(null, "name", p.name);
            if ("string".equals(p.type)) {
                serializer.text(p.value == null ? "" : p.value);
            } else if ("set".equals(p.type)) {
                for (String v : p.set) {
                    serializer.startTag(null, "string");
                    serializer.text(v);
                    serializer.endTag(null, "string");
                }
            } else {
                serializer.attribute(null, "value", p.value == null ? "" : p.value);
            }
            serializer.endTag(null, p.type);
        }
        serializer.endTag(null, "map");
        serializer.endDocument();
        return writer.toString();
    }

    private void editPref(String path, List<Pref> prefs, int index) {
        boolean adding = index < 0;
        Pref p = adding ? new Pref() : prefs.get(index);
        if (adding) {
            p.type = "string";
            p.name = "";
            p.value = "";
        }
        LinearLayout box = new LinearLayout(activity());
        box.setOrientation(LinearLayout.VERTICAL);
        EditText name = input(s(R.string.emu_data_key), p.name, false);
        name.setEnabled(adding);
        EditText value = input(s(R.string.emu_data_value), p.set != null ? String.join("\n", p.set) : p.value, "string".equals(p.type) || p.set != null);
        TextView type = new TextView(activity());
        type.setText(s(R.string.emu_data_type, p.type));
        box.addView(name);
        box.addView(value);
        box.addView(type);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity())
                .setTitle(adding ? s(R.string.emu_data_add_key) : p.name)
                .setView(padded(box))
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String v = value.getText().toString();
                    if ("boolean".equals(p.type) && !v.equals("true") && !v.equals("false")) {
                        SketchwareUtil.toastError(s(R.string.emu_data_bad_value));
                        return;
                    }
                    if (("int".equals(p.type) || "long".equals(p.type)) && !v.matches("-?\\d+")) {
                        SketchwareUtil.toastError(s(R.string.emu_data_bad_value));
                        return;
                    }
                    if (p.set != null) {
                        p.set.clear();
                        Collections.addAll(p.set, v.split("\n"));
                    } else {
                        p.value = v;
                    }
                    if (adding) {
                        p.name = name.getText().toString().trim();
                        if (p.name.isEmpty()) return;
                        prefs.add(p);
                    }
                    savePrefs(path, prefs);
                })
                .setNegativeButton(R.string.common_word_cancel, null);
        if (!adding) {
            builder.setNeutralButton(R.string.common_word_delete, (d, w) -> {
                prefs.remove(index);
                savePrefs(path, prefs);
            });
        }
        builder.show();
    }

    private void savePrefs(String path, List<Pref> prefs) {
        String pkg = host.packageName();
        background(s(R.string.emu_data_saving), d -> {
            String xml = writePrefs(prefs);
            d.shell("am force-stop " + pkg);
            push(d, path, xml.getBytes(StandardCharsets.UTF_8));
            return null;
        }, r -> new MaterialAlertDialogBuilder(activity())
                .setMessage(R.string.emu_data_saved)
                .setPositiveButton(R.string.emu_app_restart, (d, w) -> shell("monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1 > /dev/null", null))
                .setNegativeButton(R.string.common_word_close, null)
                .show());
    }

    private void openDatabase(String path) {
        sql(path, "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name != 'android_metadata' ORDER BY name",
                result -> {
                    JSONArray rows = result.optJSONArray("rows");
                    List<String> tables = new ArrayList<>();
                    for (int i = 0; rows != null && i < rows.length(); i++) {
                        JSONArray row = rows.optJSONArray(i);
                        if (row != null) tables.add(row.optString(0));
                    }
                    new MaterialAlertDialogBuilder(activity())
                            .setTitle(path.substring(path.lastIndexOf('/') + 1))
                            .setItems(tables.toArray(new String[0]), (d, which) ->
                                    runQuery(path, "SELECT * FROM `" + tables.get(which) + "` LIMIT 200"))
                            .setPositiveButton(R.string.common_word_close, null)
                            .setNeutralButton(R.string.emu_data_sql, (d, w) -> askQuery(path, ""))
                            .show();
                });
    }

    private void askQuery(String path, String initial) {
        EditText input = input("SELECT * FROM table LIMIT 50", initial, true);
        input.setTypeface(Typeface.MONOSPACE);
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_data_sql)
                .setView(padded(input))
                .setPositiveButton(R.string.emu_data_run, (d, w) -> runQuery(path, input.getText().toString()))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void runQuery(String path, String query) {
        sql(path, query, result -> {
            StringBuilder sb = new StringBuilder();
            JSONArray columns = result.optJSONArray("columns");
            JSONArray rows = result.optJSONArray("rows");
            if (columns != null && columns.length() > 0) {
                int n = columns.length();
                int[] width = new int[n];
                List<String[]> table = new ArrayList<>();
                String[] header = new String[n];
                for (int c = 0; c < n; c++) header[c] = columns.optString(c);
                table.add(header);
                for (int r = 0; rows != null && r < rows.length(); r++) {
                    JSONArray row = rows.optJSONArray(r);
                    String[] cells = new String[n];
                    for (int c = 0; c < n; c++) {
                        Object v = row == null ? null : row.opt(c);
                        String text = v == null || v == JSONObject.NULL ? "NULL" : String.valueOf(v);
                        cells[c] = text.length() > 60 ? text.substring(0, 57) + "…" : text.replace('\n', ' ');
                    }
                    table.add(cells);
                }
                for (String[] cells : table) for (int c = 0; c < n; c++) width[c] = Math.max(width[c], cells[c].length());
                for (int r = 0; r < table.size(); r++) {
                    String[] cells = table.get(r);
                    for (int c = 0; c < n; c++) {
                        sb.append(String.format(Locale.US, "%-" + Math.max(1, width[c]) + "s", cells[c]));
                        if (c < n - 1) sb.append(" │ ");
                    }
                    sb.append('\n');
                    if (r == 0) {
                        for (int c = 0; c < n; c++) {
                            sb.append(repeat("─", Math.max(1, width[c])));
                            if (c < n - 1) sb.append("─┼─");
                        }
                        sb.append('\n');
                    }
                }
                sb.append('\n').append(s(R.string.emu_data_rows, rows == null ? 0 : rows.length()));
            } else {
                sb.append(s(R.string.emu_data_changes, result.optInt("changes")));
            }
            TextView view = new TextView(activity());
            view.setText(sb.toString());
            view.setTypeface(Typeface.MONOSPACE);
            view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
            view.setTextIsSelectable(true);
            view.setPadding(dp(12), dp(8), dp(12), dp(8));
            HorizontalScrollView h = new HorizontalScrollView(activity());
            h.addView(view);
            ScrollView v = new ScrollView(activity());
            v.addView(h);
            new MaterialAlertDialogBuilder(activity())
                    .setTitle(query.length() > 60 ? query.substring(0, 60) + "…" : query)
                    .setView(v)
                    .setPositiveButton(R.string.common_word_close, null)
                    .setNeutralButton(R.string.emu_data_sql, (d, w) -> askQuery(path, query))
                    .show();
        });
    }

    private void sql(String path, String query, Consumer<JSONObject> done) {
        String pkg = host.packageName();
        background(s(R.string.emu_data_running), d -> {
            JSONObject body = new JSONObject().put("path", path).put("query", query).put("pkg", pkg);
            JSONObject result = d.postJson("/sql", body, 300);
            if (!result.optBoolean("ok")) throw new IOException(result.optString("error", "SQL failed"));
            return result;
        }, done);
    }

    // ------------------------------------------------------------------ clipboard

    private void showClipboard() {
        CheckBox sync = new CheckBox(activity());
        sync.setText(R.string.emu_clip_auto);
        sync.setChecked(clipboardSync);
        sync.setOnCheckedChangeListener((b, checked) -> {
            if (checked) startClipboardSync();
            else stopClipboardSync();
        });
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_tools_clipboard)
                .setView(padded(sync))
                .setPositiveButton(R.string.emu_clip_send, (d, w) -> {
                    String text = phoneClipboard();
                    if (text == null || text.isEmpty()) {
                        SketchwareUtil.toast(s(R.string.emu_clip_empty));
                        return;
                    }
                    sendClipboard(text, true);
                })
                .setNeutralButton(R.string.emu_clip_get, (d, w) -> background(null, dev -> dev.getJson("/clipboard", null, 20), r -> {
                    String text = r.optString("text");
                    if (text.isEmpty()) {
                        SketchwareUtil.toast(s(R.string.emu_clip_empty));
                        return;
                    }
                    lastFromEmulator = text;
                    setPhoneClipboard(text);
                    SketchwareUtil.toast(s(R.string.emu_clip_got));
                }))
                .setNegativeButton(R.string.common_word_close, null)
                .show();
    }

    @Nullable
    private String phoneClipboard() {
        ClipboardManager cm = (ClipboardManager) activity().getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = cm.getPrimaryClip();
        if (clip == null || clip.getItemCount() == 0) return null;
        CharSequence text = clip.getItemAt(0).coerceToText(activity());
        return text == null ? null : text.toString();
    }

    private void setPhoneClipboard(String text) {
        ClipboardManager cm = (ClipboardManager) activity().getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("emulator", text));
    }

    private void sendClipboard(String text, boolean toast) {
        lastFromPhone = text;
        background(null, dev -> {
            JSONObject r = new JSONObject(new String(dev.postBytes("/clipboard", null, text.getBytes(StandardCharsets.UTF_8), 30), StandardCharsets.UTF_8));
            if (!r.optBoolean("ok")) throw new IOException(r.optString("error"));
            return null;
        }, r -> {
            if (toast) SketchwareUtil.toast(s(R.string.emu_clip_sent));
        });
    }

    private void startClipboardSync() {
        if (clipboardSync) return;
        clipboardSync = true;
        ClipboardManager cm = (ClipboardManager) activity().getSystemService(Context.CLIPBOARD_SERVICE);
        clipListener = () -> {
            String text = phoneClipboard();
            if (clipboardSync && text != null && !text.isEmpty() && !text.equals(lastFromEmulator) && !text.equals(lastFromPhone)) {
                sendClipboard(text, false);
            }
        };
        cm.addPrimaryClipChangedListener(clipListener);
        SketchwareUtil.toast(s(R.string.emu_clip_sync_on));
        pollClipboard();
    }

    private void pollClipboard() {
        handler.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!clipboardSync) return;
                CloudEmulator.Session session = host.target();
                if (session != null && session.url != null) {
                    executor.execute(() -> {
                        try {
                            JSONObject r = new CloudDevice(session).getJson("/clipboard", null, 15);
                            int seq = r.optInt("seq", -1);
                            String text = r.optString("text");
                            if (seq != clipboardSeq) {
                                boolean first = clipboardSeq == -1;
                                clipboardSeq = seq;
                                if (!first && !text.isEmpty() && !text.equals(lastFromPhone) && !text.equals(lastFromEmulator)) {
                                    lastFromEmulator = text;
                                    handler.post(() -> setPhoneClipboard(text));
                                }
                            }
                        } catch (Exception ignored) {
                        }
                    });
                }
                handler.postDelayed(this, 2000);
            }
        }, 500);
    }

    private void stopClipboardSync() {
        clipboardSync = false;
        if (clipListener != null) {
            try {
                ((ClipboardManager) activity().getSystemService(Context.CLIPBOARD_SERVICE)).removePrimaryClipChangedListener(clipListener);
            } catch (Exception ignored) {
            }
            clipListener = null;
        }
    }

    // ------------------------------------------------------------------ screenshots & recordings

    private static String stamp() {
        return new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date());
    }

    public void screenshot() {
        background(s(R.string.emu_shot_taking), d -> d.getBytes("/screenshot", null, 60), png -> {
            try {
                String name = "emulator-" + stamp() + ".png";
                Uri uri = saveMedia(activity(), png, name, "image/png", Environment.DIRECTORY_PICTURES);
                // Project Manager: the last screenshot is the project's cover in the grid view
                String coverScId = host.scId();
                if (coverScId != null && !coverScId.isEmpty()) {
                    try {
                        java.nio.file.Files.write(pro.sketchware.projects.manager.ProjectManagerUi.coverFile(coverScId).toPath(), png);
                    } catch (Exception ignored) {
                    }
                }
                Snackbar.make(activity().findViewById(android.R.id.content), s(R.string.emu_shot_saved, name), Snackbar.LENGTH_LONG)
                        .setAction(R.string.cloud_emulator_share, v -> share(uri, "image/png"))
                        .show();
            } catch (IOException e) {
                showError(e);
            }
        });
    }

    public boolean isRecording() {
        return recording;
    }

    public void toggleRecording() {
        if (!recording) {
            background(null, d -> {
                JSONObject r = new JSONObject(new String(d.postBytes("/record", Collections.singletonMap("action", "start"), new byte[0], 60),
                        StandardCharsets.UTF_8));
                if (!r.optBoolean("ok")) throw new IOException(r.optString("error"));
                return null;
            }, r -> {
                recording = true;
                SketchwareUtil.toast(s(R.string.emu_record_started));
                handler.postDelayed(() -> {
                    if (recording) SketchwareUtil.toast(s(R.string.emu_record_limit));
                }, 175_000);
            });
        } else {
            recording = false;
            background(s(R.string.emu_record_saving), d -> d.postBytes("/record", Collections.singletonMap("action", "stop"), new byte[0], 240), mp4 -> {
                try {
                    if (mp4.length < 100 || mp4[0] == '{') throw new IOException(new String(mp4, StandardCharsets.UTF_8));
                    String name = "emulator-" + stamp() + ".mp4";
                    Uri uri = saveMedia(activity(), mp4, name, "video/mp4", Environment.DIRECTORY_MOVIES);
                    Snackbar.make(activity().findViewById(android.R.id.content), s(R.string.emu_record_saved, name), Snackbar.LENGTH_LONG)
                            .setAction(R.string.cloud_emulator_share, v -> share(uri, "video/mp4"))
                            .show();
                } catch (IOException e) {
                    showError(e);
                }
            });
        }
    }

    // ------------------------------------------------------------------ deep links

    private void showDeepLink() {
        List<String> history = new ArrayList<>();
        for (String h : prefs().getString("links", "").split("\n")) if (!h.trim().isEmpty()) history.add(h.trim());
        LinearLayout box = new LinearLayout(activity());
        box.setOrientation(LinearLayout.VERTICAL);
        AutoCompleteTextView url = new AutoCompleteTextView(activity());
        url.setHint("https://example.com/item/42  ·  myapp://open");
        url.setSingleLine(true);
        url.setThreshold(0);
        url.setAdapter(new ArrayAdapter<>(activity(), android.R.layout.simple_dropdown_item_1line, history));
        if (!history.isEmpty()) url.setText(history.get(0));
        CheckBox onlyMine = new CheckBox(activity());
        onlyMine.setText(R.string.emu_link_only_app);
        onlyMine.setChecked(!host.packageName().isEmpty());
        onlyMine.setEnabled(!host.packageName().isEmpty());
        box.addView(url);
        box.addView(onlyMine);
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_tools_deeplink)
                .setView(padded(box))
                .setPositiveButton(R.string.emu_link_open, (d, w) -> {
                    String link = url.getText().toString().trim();
                    if (link.isEmpty()) return;
                    history.remove(link);
                    history.add(0, link);
                    prefs().edit().putString("links", String.join("\n", history.subList(0, Math.min(15, history.size())))).apply();
                    String cmd = "am start -W -a android.intent.action.VIEW -d " + CloudDevice.q(link)
                            + (onlyMine.isChecked() ? " " + host.packageName() : "");
                    background(null, dev -> dev.shell(cmd), r -> {
                        if (r.output.contains("Error") || r.output.contains("Exception")) showText(s(R.string.emu_tools_deeplink), r.output.trim());
                        else SketchwareUtil.toast(s(R.string.emu_link_opened));
                    });
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ monkey

    private void showMonkey() {
        if (needPackage()) return;
        String[] counts = {"500", "1000", "3000", "5000"};
        new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_tools_monkey)
                .setItems(new String[]{s(R.string.emu_monkey_events, 500), s(R.string.emu_monkey_events, 1000),
                        s(R.string.emu_monkey_events, 3000), s(R.string.emu_monkey_events, 5000)}, (d, which) -> runMonkey(Integer.parseInt(counts[which])))
                .show();
    }

    private void runMonkey(int events) {
        String pkg = host.packageName();
        int throttle = 60;
        int timeout = events * (throttle + 40) / 1000 + 90;
        background(s(R.string.emu_monkey_running, events), d -> {
            d.adb(30, "logcat", "-b", "crash", "-c");
            CloudDevice.Result r = d.adb(timeout, "shell", "monkey -p " + pkg + " --throttle " + throttle
                    + " --pct-syskeys 0 --pct-appswitch 5 -v " + events);
            String crash = d.getJson("/crash", Collections.singletonMap("pkg", pkg), 30).optString("text");
            d.shell("am force-stop " + pkg + "; monkey -p " + pkg + " -c android.intent.category.LAUNCHER 1 > /dev/null");
            return new String[]{r.output, crash};
        }, result -> showMonkeyResult(events, result[0], result[1]));
    }

    private void showMonkeyResult(int events, String output, String crash) {
        boolean crashed = output.contains("// CRASH") || !crash.trim().isEmpty();
        boolean anr = output.contains("// NOT RESPONDING") || output.contains("ANR in");
        Matcher injected = Pattern.compile("Events injected: (\\d+)").matcher(output);
        String count = injected.find() ? injected.group(1) : "?";
        String summary;
        if (crashed) summary = s(R.string.emu_monkey_crashed, count, events);
        else if (anr) summary = s(R.string.emu_monkey_anr, count, events);
        else summary = s(R.string.emu_monkey_ok, count);
        String details = (crash.trim().isEmpty() ? "" : crash.trim() + "\n\n") + tail(output, 120);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_tools_monkey)
                .setMessage(summary)
                .setPositiveButton(R.string.common_word_close, null)
                .setNegativeButton(R.string.emu_monkey_details, (d, w) -> showText(s(R.string.emu_tools_monkey), details));
        if (crashed || anr) {
            builder.setNeutralButton(R.string.logcat_analyze, (d, w) ->
                    pro.sketchware.ai.AiCrash.analyze(activity(), host.scId(), crash.trim().isEmpty() ? tail(output, 150) : crash));
        }
        builder.show();
    }

    static String tail(String text, int lines) {
        String[] all = text.split("\n");
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, all.length - lines); i < all.length; i++) sb.append(all[i]).append('\n');
        return sb.toString();
    }

    static String repeat(String text, int count) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < count; i++) sb.append(text);
        return sb.toString();
    }
}
