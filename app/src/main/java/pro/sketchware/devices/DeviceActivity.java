package pro.sketchware.devices;

import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaScannerConnection;
import android.os.Bundle;
import android.os.Environment;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.FileOutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import mod.khaled.logcat.LogReaderActivity;
import pro.sketchware.R;
import pro.sketchware.core.debug.RemoteAdbCommands;
import pro.sketchware.core.debug.RemoteDebugManager;
import pro.sketchware.core.debug.RemoteDebugSettings;
import pro.sketchware.core.debug.RemoteDeviceTarget;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Device Manager → a device: what it is (model, Android version, screen, battery, memory, storage), a screenshot,
 * its log, the installed apps (open, stop, clear data, uninstall, save the APK, files), its files, and quick
 * settings for testing (dark mode, font size, screen density, animations, taps, layout bounds, app language).
 */
public class DeviceActivity extends BaseAppCompatActivity {

    private static final int MENU_REFRESH = 1;
    private static final long MAX_APK = 2L << 30;

    private String scId;
    private String packageName;
    private RemoteDebugManager manager;
    private RemoteDeviceTarget target;
    private LinearProgressIndicator progress;
    private TextView status;
    private LinearLayout infoBox;
    private LinearLayout settingsBox;
    private DeviceShell.Settings state;
    private int sdk;
    private int busy;

    public static Intent intent(Context context, String scId, String packageName) {
        return new Intent(context, DeviceActivity.class).putExtra("sc_id", scId).putExtra("package_name", packageName);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra("sc_id");
        packageName = getIntent().getStringExtra("package_name");
        RemoteDebugSettings settings = new RemoteDebugSettings(this);
        try {
            target = settings.getTarget();
        } catch (IllegalArgumentException none) {
            SketchwareUtil.toast(getString(R.string.devices_none));
            finish();
            return;
        }
        manager = RemoteDebugManager.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(settings.nameOf(target));
        toolbar.setSubtitle(target.lastEndpoint() == null ? target.host : target.lastEndpoint().toString());
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> finish());
        Menu menu = toolbar.getMenu();
        menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, R.string.devices_refresh)
                .setIcon(R.drawable.ic_mtrl_refresh).setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() != MENU_REFRESH) return false;
            load();
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeviceUi.dp(this, 56)));
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress);
        status = DeviceUi.secondary(this, "");
        status.setPadding(DeviceUi.dp(this, 16), 0, DeviceUi.dp(this, 16), DeviceUi.dp(this, 2));
        root.addView(status);

        ScrollView scroll = new ScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(DeviceUi.dp(this, 12), 0, DeviceUi.dp(this, 12), DeviceUi.dp(this, 24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        content.addView(DeviceUi.header(this, getString(R.string.devices_info)));
        infoBox = DeviceUi.box(this);
        infoBox.addView(DeviceUi.secondary(this, getString(R.string.devices_loading)));
        content.addView(DeviceUi.card(this, infoBox));

        content.addView(DeviceUi.header(this, getString(R.string.devices_tools)));
        LinearLayout tools = DeviceUi.box(this);
        tools.addView(tool(R.drawable.ic_mtrl_image, R.string.devices_screenshot, R.string.devices_screenshot_help, this::screenshot));
        tools.addView(tool(R.drawable.ic_mtrl_article, R.string.devices_logcat, R.string.devices_logcat_help, this::openLogs));
        tools.addView(tool(R.drawable.ic_mtrl_settings_applications, R.string.devices_apps, R.string.devices_apps_help, () -> apps(false)));
        tools.addView(tool(R.drawable.ic_mtrl_folder, R.string.devices_files, R.string.devices_files_help,
                () -> startActivity(DeviceFilesActivity.intent(this, null))));
        tools.addView(tool(R.drawable.ic_mtrl_folder_code, R.string.devices_app_files, 0,
                () -> startActivity(DeviceFilesActivity.intent(this, packageName))));
        content.addView(DeviceUi.card(this, tools));

        content.addView(DeviceUi.header(this, getString(R.string.devices_quick_settings)));
        settingsBox = DeviceUi.box(this);
        settingsBox.addView(DeviceUi.secondary(this, getString(R.string.devices_loading)));
        content.addView(DeviceUi.card(this, settingsBox));
        setContentView(root);
        load();
    }

    private View tool(int icon, int title, int help, Runnable action) {
        LinearLayout row = DeviceUi.row(this, icon, getString(title),
                help == 0 ? getString(R.string.devices_app_files_help, packageName) : getString(help));
        DeviceUi.clickable(row);
        row.setOnClickListener(v -> action.run());
        return row;
    }

    // ------------------------------------------------------------------ running on the device

    private void setBusy(boolean b) {
        busy = Math.max(0, busy + (b ? 1 : -1));
        progress.setVisibility(busy > 0 ? View.VISIBLE : View.INVISIBLE);
        if (busy == 0) status.setText("");
    }

    private <T> void device(int timeoutSeconds, RemoteDebugManager.DeviceTask<T> task, Consumer<T> done) {
        setBusy(true);
        boolean started = manager.run(target, timeoutSeconds, task, new RemoteDebugManager.DeviceCallback<T>() {
            @Override
            public void onResult(T result) {
                if (isFinishing() || isDestroyed()) return;
                setBusy(false);
                done.accept(result);
            }

            @Override
            public void onError(String reason) {
                if (isFinishing() || isDestroyed()) return;
                setBusy(false);
                DeviceUi.showText(DeviceActivity.this, getString(R.string.devices_failed), reason);
            }
        });
        if (!started) {
            setBusy(false);
            SketchwareUtil.toast(getString(R.string.remote_debug_busy));
        }
    }

    private void progressText(String text) {
        runOnUiThread(() -> status.setText(text));
    }

    private void load() {
        progressText(getString(R.string.remote_debug_finding_connection));
        device(60, (c, user) -> new String[]{c.shell(DeviceShell.INFO_COMMAND), c.shell(DeviceShell.SETTINGS_COMMAND)}, out -> {
            renderInfo(out[0]);
            renderSettings(DeviceShell.parseSettings(out[1]));
        });
    }

    private void renderInfo(String output) {
        infoBox.removeAllViews();
        java.util.Map<String, String> values = DeviceShell.keyValues(output);
        try {
            sdk = Integer.parseInt(values.get("sdk"));
        } catch (Exception ignored) {
        }
        for (DeviceShell.Row r : DeviceShell.infoRows(values)) infoBox.addView(DeviceUi.pair(this, label(r.label), r.value));
        if (infoBox.getChildCount() == 0) infoBox.addView(DeviceUi.secondary(this, output));
    }

    /** The info labels come from the pure-Java parser in English; translate the known ones. */
    private String label(String english) {
        return switch (english) {
            case "Device" -> getString(R.string.devices_info_device);
            case "Android" -> "Android";
            case "Security patch" -> getString(R.string.devices_info_patch);
            case "CPU ABIs" -> getString(R.string.devices_info_abis);
            case "Screen" -> getString(R.string.devices_info_screen);
            case "Battery" -> getString(R.string.devices_info_battery);
            case "Memory" -> getString(R.string.devices_info_memory);
            case "Storage" -> getString(R.string.devices_info_storage);
            case "Language" -> getString(R.string.devices_info_language);
            case "Up for" -> getString(R.string.devices_info_uptime);
            case "Build" -> getString(R.string.devices_info_build);
            case "Version" -> getString(R.string.devices_info_version);
            case "Version code" -> getString(R.string.devices_info_version_code);
            case "Installed" -> getString(R.string.devices_info_installed);
            case "Updated" -> getString(R.string.devices_info_updated);
            case "Data folder" -> getString(R.string.devices_info_data);
            case "Debuggable" -> getString(R.string.devices_info_debuggable);
            default -> english;
        };
    }

    // ------------------------------------------------------------------ screenshot / logs

    private void screenshot() {
        progressText(getString(R.string.devices_screenshot_taking));
        device(60, (c, user) -> c.exec("screencap -p", 64L << 20), bytes -> {
            if (bytes.length < 8 || (bytes[0] & 0xFF) != 0x89 || bytes[1] != 'P') {
                DeviceUi.showText(this, getString(R.string.devices_failed), new String(bytes, java.nio.charset.StandardCharsets.UTF_8));
                return;
            }
            File dir = new File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Sketchware Arena");
            if (!dir.isDirectory() && !dir.mkdirs()) dir = DeviceUi.downloadDir(this, "screenshots");
            String stamp = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(new Date());
            File file = new File(dir, "Screenshot_" + DeviceUi.safeName(getTitleText()).replace(' ', '_') + "_" + stamp + ".png");
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(bytes);
            } catch (Exception e) {
                DeviceUi.showText(this, getString(R.string.devices_failed), String.valueOf(e.getMessage()));
                return;
            }
            MediaScannerConnection.scanFile(this, new String[]{file.getAbsolutePath()}, new String[]{"image/png"}, null);
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = 2;
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, o);
            LinearLayout box = DeviceUi.box(this);
            ImageView image = new ImageView(this);
            image.setAdjustViewBounds(true);
            image.setImageBitmap(bitmap);
            box.addView(image, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeviceUi.dp(this, 420)));
            box.addView(DeviceUi.secondary(this, getString(R.string.devices_saved_to, file.getAbsolutePath())));
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.devices_screenshot)
                    .setView(box)
                    .setPositiveButton(android.R.string.ok, null)
                    .setNeutralButton(R.string.devices_screenshot_again, (d, w) -> screenshot())
                    .show();
        });
    }

    private String getTitleText() {
        return new RemoteDebugSettings(this).nameOf(target);
    }

    private void openLogs() {
        startActivity(new Intent(this, LogReaderActivity.class).putExtra(LogReaderActivity.EXTRA_REMOTE, true)
                .putExtra("sc_id", scId).putExtra("package_name", packageName));
    }

    // ------------------------------------------------------------------ apps

    private void apps(boolean system) {
        progressText(getString(R.string.devices_loading));
        device(60, (c, user) -> c.shell("pm list packages " + (system ? "-s" : "-3") + " --user " + user), out -> {
            List<String> packages = DeviceShell.parsePackages(out);
            if (packages.remove(packageName)) packages.add(0, packageName);
            String[] items = new String[packages.size()];
            for (int i = 0; i < items.length; i++) {
                String p = packages.get(i);
                items[i] = p.equals(packageName) ? "★ " + p : p;
            }
            new MaterialAlertDialogBuilder(this)
                    .setTitle(getString(system ? R.string.devices_apps_system : R.string.devices_apps_count, items.length))
                    .setItems(items, (d, which) -> appActions(packages.get(which)))
                    .setNeutralButton(system ? R.string.devices_apps_user_button : R.string.devices_apps_system_button,
                            (d, w) -> apps(!system))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });
    }

    private void appActions(String pkg) {
        RemoteAdbCommands.validatePackage(pkg);
        List<String> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        items.add(getString(R.string.devices_app_open));
        actions.add(() -> device(30, (c, u) -> {
            c.launch(pkg, u);
            return "";
        }, r -> SketchwareUtil.toast(getString(R.string.devices_done))));
        items.add(getString(R.string.devices_app_info));
        actions.add(() -> device(30, (c, u) -> c.shell(DeviceShell.appInfoCommand(pkg)), out -> {
            LinearLayout box = DeviceUi.box(this);
            for (DeviceShell.Row r : DeviceShell.appInfoRows(out)) box.addView(DeviceUi.pair(this, label(r.label), r.value));
            String[] lines = out.trim().split("\n");
            String last = lines[lines.length - 1].trim();
            if (last.matches("\\d+")) box.addView(DeviceUi.pair(this, getString(R.string.devices_info_size), DeviceShell.gb(Long.parseLong(last) * 1024)));
            new MaterialAlertDialogBuilder(this).setTitle(pkg).setView(box).setPositiveButton(android.R.string.ok, null).show();
        }));
        items.add(getString(R.string.devices_app_stop));
        actions.add(() -> device(30, (c, u) -> c.shell("am force-stop --user " + u + " " + pkg),
                r -> SketchwareUtil.toast(getString(R.string.devices_done))));
        items.add(getString(R.string.devices_app_files));
        actions.add(() -> startActivity(DeviceFilesActivity.intent(this, pkg)));
        items.add(getString(R.string.devices_app_save_apk));
        actions.add(() -> saveApk(pkg));
        if (sdk >= 33) {
            items.add(getString(R.string.devices_app_language));
            actions.add(() -> appLanguage(pkg));
        }
        items.add(getString(R.string.devices_app_clear));
        actions.add(() -> confirm(getString(R.string.devices_app_clear_confirm, pkg), () ->
                device(30, (c, u) -> c.shell("pm clear --user " + u + " " + pkg), r -> SketchwareUtil.toast(r.trim()))));
        items.add(getString(R.string.devices_app_uninstall));
        actions.add(() -> confirm(getString(R.string.devices_app_uninstall_confirm, pkg), () ->
                device(60, (c, u) -> c.shell("pm uninstall --user " + u + " " + pkg), r -> SketchwareUtil.toast(r.trim()))));
        new MaterialAlertDialogBuilder(this)
                .setTitle(pkg)
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void saveApk(String pkg) {
        File dir = DeviceUi.downloadDir(this, "apks");
        progressText(getString(R.string.devices_downloading, pkg));
        device(900, (c, u) -> {
            String paths = c.shell("pm path --user " + u + " " + pkg);
            String base = DeviceShell.baseApk(paths);
            if (base == null) throw new java.io.IOException(paths.trim());
            File file = new File(dir, pkg + ".apk");
            try (FileOutputStream out = new FileOutputStream(file)) {
                c.execTo("cat " + DeviceShell.quote(base), out, MAX_APK,
                        n -> progressText(getString(R.string.devices_downloading, DeviceShell.gb(n))));
            }
            int splits = DeviceShell.countApks(paths) - 1;
            return new Object[]{file, splits};
        }, r -> {
            File file = (File) r[0];
            int splits = (Integer) r[1];
            String text = getString(R.string.devices_saved_to, file.getAbsolutePath());
            if (splits > 0) text += "\n\n" + getString(R.string.devices_app_splits, splits);
            DeviceUi.showText(this, getString(R.string.devices_app_save_apk), text);
        });
    }

    private void appLanguage(String pkg) {
        String[] labels = {getString(R.string.devices_language_system), "English", "العربية", "Français", "Deutsch", "Español",
                getString(R.string.devices_language_other)};
        String[] codes = {"", "en", "ar", "fr", "de", "es", null};
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.devices_app_language)
                .setItems(labels, (d, which) -> {
                    if (codes[which] == null) {
                        input(getString(R.string.devices_language_code), "ar-EG", code -> setAppLanguage(pkg, code));
                    } else {
                        setAppLanguage(pkg, codes[which]);
                    }
                })
                .show();
    }

    private void setAppLanguage(String pkg, String code) {
        if (!code.isEmpty() && !code.matches("[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*")) {
            SketchwareUtil.toast(getString(R.string.devices_invalid));
            return;
        }
        device(30, (c, u) -> c.shell(DeviceShell.appLocaleCommand(pkg, u, code)), r -> SketchwareUtil.toast(getString(R.string.devices_done)));
    }

    // ------------------------------------------------------------------ quick settings

    private void renderSettings(DeviceShell.Settings s) {
        state = s;
        if (s.sdk > 0) sdk = s.sdk;
        settingsBox.removeAllViews();
        String night = switch (s.night) {
            case "yes" -> getString(R.string.devices_on);
            case "no" -> getString(R.string.devices_off);
            case "auto" -> getString(R.string.devices_automatic);
            default -> s.night.isEmpty() ? "—" : s.night;
        };
        settingsBox.addView(choiceRow(R.drawable.ic_mtrl_palette, getString(R.string.devices_dark_mode), night, this::chooseNight));
        settingsBox.addView(choiceRow(R.drawable.ic_mtrl_text_change, getString(R.string.devices_font_size),
                Math.round(s.fontScale * 100) + "%", this::chooseFont));
        String density = s.densityOverride > 0 ? getString(R.string.devices_density_changed, s.densityOverride, s.density)
                : s.density > 0 ? s.density + " dpi" : "—";
        settingsBox.addView(choiceRow(R.drawable.ic_mtrl_devices, getString(R.string.devices_density), density, this::chooseDensity));
        settingsBox.addView(switchRow(getString(R.string.devices_animations_off), getString(R.string.devices_animations_off_help),
                s.animationsOff, on -> apply(DeviceShell.animationsCommand(on))));
        settingsBox.addView(switchRow(getString(R.string.devices_show_taps), null, s.showTouches,
                on -> apply(DeviceShell.showTouchesCommand(on))));
        settingsBox.addView(switchRow(getString(R.string.devices_layout_bounds), getString(R.string.devices_layout_bounds_help),
                s.layoutBounds, on -> apply(DeviceShell.layoutBoundsCommand(on))));
        settingsBox.addView(switchRow(getString(R.string.devices_stay_awake), null, s.stayAwake,
                on -> apply(DeviceShell.stayAwakeCommand(on))));
        if (sdk >= 33) {
            settingsBox.addView(choiceRow(R.drawable.ic_mtrl_language, getString(R.string.devices_app_language),
                    packageName, () -> appLanguage(packageName)));
        }
        LinearLayout buttons = DeviceUi.buttons(this);
        buttons.addView(DeviceUi.textButton(this, R.string.devices_reset_all, v -> confirm(getString(R.string.devices_reset_all_confirm),
                () -> apply(DeviceShell.fontScaleCommand(1f) + "; " + DeviceShell.animationsCommand(false) + "; "
                        + DeviceShell.showTouchesCommand(false) + "; " + DeviceShell.layoutBoundsCommand(false) + "; "
                        + DeviceShell.densityCommand(0) + "; " + DeviceShell.stayAwakeCommand(false)))));
        settingsBox.addView(buttons);
    }

    private View choiceRow(int icon, String title, String value, Runnable click) {
        LinearLayout row = DeviceUi.row(this, icon, title, value);
        DeviceUi.clickable(row);
        row.setOnClickListener(v -> click.run());
        return row;
    }

    private View switchRow(String title, @Nullable String help, boolean checked, Consumer<Boolean> change) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        MaterialSwitch sw = new MaterialSwitch(this);
        sw.setText(title);
        sw.setChecked(checked);
        sw.setMinHeight(DeviceUi.dp(this, 48));
        sw.setOnCheckedChangeListener((b, on) -> change.accept(on));
        box.addView(sw, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (help != null) {
            TextView h = DeviceUi.secondary(this, help);
            h.setPadding(0, 0, DeviceUi.dp(this, 56), DeviceUi.dp(this, 6));
            box.addView(h);
        }
        return box;
    }

    private void apply(String command) {
        device(30, (c, u) -> {
            c.shell(command);
            return c.shell(DeviceShell.SETTINGS_COMMAND);
        }, out -> renderSettings(DeviceShell.parseSettings(out)));
    }

    private void chooseNight() {
        String[] labels = {getString(R.string.devices_on), getString(R.string.devices_off), getString(R.string.devices_automatic)};
        String[] modes = {"yes", "no", "auto"};
        new MaterialAlertDialogBuilder(this).setTitle(R.string.devices_dark_mode)
                .setItems(labels, (d, w) -> apply(DeviceShell.nightCommand(modes[w]))).show();
    }

    private void chooseFont() {
        float[] scales = {0.85f, 1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f};
        String[] labels = new String[scales.length];
        for (int i = 0; i < scales.length; i++) labels[i] = Math.round(scales[i] * 100) + "%" + (scales[i] == 1f ? " ★" : "");
        new MaterialAlertDialogBuilder(this).setTitle(R.string.devices_font_size)
                .setItems(labels, (d, w) -> apply(DeviceShell.fontScaleCommand(scales[w]))).show();
    }

    private void chooseDensity() {
        int base = state == null || state.density <= 0 ? 420 : state.density;
        int[] values = {0, Math.round(base * 0.75f), Math.round(base * 0.88f), Math.round(base * 1.15f), Math.round(base * 1.3f)};
        String[] labels = {getString(R.string.devices_density_default, base),
                getString(R.string.devices_density_smaller, values[1]), getString(R.string.devices_density_smaller, values[2]),
                getString(R.string.devices_density_bigger, values[3]), getString(R.string.devices_density_bigger, values[4]),
                getString(R.string.devices_language_other)};
        new MaterialAlertDialogBuilder(this).setTitle(R.string.devices_density)
                .setItems(labels, (d, w) -> {
                    if (w < values.length) {
                        apply(DeviceShell.densityCommand(values[w]));
                    } else {
                        input(getString(R.string.devices_density), String.valueOf(base), text -> {
                            try {
                                int dpi = Integer.parseInt(text.trim());
                                if (dpi < 72 || dpi > 1000) throw new NumberFormatException();
                                apply(DeviceShell.densityCommand(dpi));
                            } catch (NumberFormatException e) {
                                SketchwareUtil.toast(getString(R.string.devices_invalid));
                            }
                        });
                    }
                }).show();
    }

    // ------------------------------------------------------------------ dialogs

    private void confirm(String message, Runnable yes) {
        new MaterialAlertDialogBuilder(this).setMessage(message)
                .setPositiveButton(android.R.string.ok, (d, w) -> yes.run())
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void input(String hint, String value, Consumer<String> done) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(hint);
        TextInputEditText edit = new TextInputEditText(layout.getContext());
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        edit.setText(value);
        layout.addView(edit);
        FrameLayout frame = new FrameLayout(this);
        frame.setPadding(DeviceUi.dp(this, 20), DeviceUi.dp(this, 8), DeviceUi.dp(this, 20), 0);
        frame.addView(layout);
        new MaterialAlertDialogBuilder(this).setTitle(hint).setView(frame)
                .setPositiveButton(android.R.string.ok, (d, w) -> done.accept(edit.getText() == null ? "" : edit.getText().toString().trim()))
                .setNegativeButton(android.R.string.cancel, null).show();
    }
}
