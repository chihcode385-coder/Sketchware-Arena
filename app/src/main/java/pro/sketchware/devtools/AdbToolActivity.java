package pro.sketchware.devtools;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.core.debug.DiscoveredAdbService;
import pro.sketchware.core.debug.RemoteDebugManager;
import pro.sketchware.core.debug.RemoteDeviceTarget;
import pro.sketchware.core.debug.RemoteEndpoint;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

/**
 * Sketchware Arena — Dev Tools → ADB Tool: saved {@code adb …} commands. + writes a new one, a tap runs it (the output
 * in a bottom sheet), a long press edits / deletes it. The commands run over the real ADB protocol
 * ({@link AdbToolEngine}) on the device Sketchware is connected to (Wireless debugging of this phone or another one).
 */
public class AdbToolActivity extends AppCompatActivity {

    private static final String PREFS = "devtools_adb";
    private static final String KEY_COMMANDS = "commands";
    private static final String KEY_SEEDED = "seeded";

    private static final class Command {
        String name;
        String command;

        Command(String name, String command) {
            this.name = name == null ? "" : name;
            this.command = command;
        }
    }

    private final List<Command> commands = new ArrayList<>();
    private RemoteDebugManager manager;
    private LinearLayout list;
    private TextView empty;
    private TextView connectionTitle;
    private TextView connectionSubtitle;
    private MaterialButton connectionButton;
    private MaterialButton disconnectButton;
    private ImageView connectionIcon;
    private CoordinatorLayout root;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable managerChanged = () -> main.post(this::refreshConnection);
    @Nullable
    private Runnable connectionSheetRefresh;

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    // ------------------------------------------------------------------ storage

    static int savedCount(Context context) {
        try {
            return new JSONArray(context.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_COMMANDS, "[]")).length();
        } catch (Exception e) {
            return 0;
        }
    }

    private void load() {
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        commands.clear();
        if (!prefs.getBoolean(KEY_SEEDED, false)) {
            commands.add(new Command(getString(R.string.adbtool_ex_model), "adb shell getprop ro.product.model"));
            commands.add(new Command(getString(R.string.adbtool_ex_version), "adb shell getprop ro.build.version.release"));
            commands.add(new Command(getString(R.string.adbtool_ex_devices), "adb devices -l"));
            commands.add(new Command(getString(R.string.adbtool_ex_apps), "adb shell pm list packages -3"));
            commands.add(new Command(getString(R.string.adbtool_ex_battery), "adb shell dumpsys battery"));
            commands.add(new Command(getString(R.string.adbtool_ex_logcat), "adb logcat -d -t 200"));
            commands.add(new Command(getString(R.string.adbtool_ex_files), "adb ls /sdcard"));
            commands.add(new Command(getString(R.string.adbtool_ex_screenshot), "adb exec-out screencap -p"));
            save();
            prefs.edit().putBoolean(KEY_SEEDED, true).apply();
            return;
        }
        try {
            JSONArray array = new JSONArray(prefs.getString(KEY_COMMANDS, "[]"));
            for (int i = 0; i < array.length(); i++) {
                JSONObject o = array.getJSONObject(i);
                commands.add(new Command(o.optString("name"), o.optString("command")));
            }
        } catch (Exception ignored) {
        }
    }

    private void save() {
        JSONArray array = new JSONArray();
        try {
            for (Command c : commands) array.put(new JSONObject().put("name", c.name).put("command", c.command));
        } catch (Exception ignored) {
        }
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_COMMANDS, array.toString()).apply();
    }

    // ------------------------------------------------------------------ page

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        manager = RemoteDebugManager.get(this);
        root = new CoordinatorLayout(this);
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        root.addView(column, new CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.adbtool_title);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        toolbar.getMenu().add(0, 1, 0, R.string.adbtool_help).setOnMenuItemClickListener(item -> {
            runCommand(new Command(getString(R.string.adbtool_help), "adb help"));
            return true;
        });
        column.addView(toolbar);
        UI.addSystemWindowInsetToPadding(toolbar, true, true, true, false);

        NestedScrollView scroll = new NestedScrollView(this);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(16), dp(4), dp(16), dp(96));
        scroll.addView(content);
        column.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        UI.addSystemWindowInsetToPadding(scroll, true, false, true, true);

        content.addView(connectionCard());

        TextView section = new TextView(this);
        section.setText(R.string.adbtool_commands);
        section.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        section.setTypeface(Typeface.DEFAULT_BOLD);
        section.setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5));
        section.setPadding(dp(4), dp(20), 0, dp(4));
        content.addView(section);

        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        content.addView(list);
        empty = new TextView(this);
        empty.setText(R.string.adbtool_empty);
        empty.setGravity(Gravity.CENTER);
        empty.setAlpha(0.7f);
        empty.setPadding(dp(16), dp(32), dp(16), dp(32));
        content.addView(empty);

        ExtendedFloatingActionButton fab = new ExtendedFloatingActionButton(this);
        fab.setText(R.string.adbtool_new);
        fab.setIconResource(R.drawable.ic_mtrl_add);
        fab.setOnClickListener(v -> showEditor(-1));
        CoordinatorLayout.LayoutParams flp = new CoordinatorLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.gravity = Gravity.BOTTOM | Gravity.END;
        flp.setMargins(dp(16), dp(16), dp(16), dp(16));
        root.addView(fab, flp);
        UI.addSystemWindowInsetToMargin(fab, false, false, true, true);

        setContentView(root);
        load();
        renderList();
    }

    @Override
    protected void onStart() {
        super.onStart();
        manager.addListener(managerChanged);
        refreshConnection();
    }

    @Override
    protected void onStop() {
        manager.removeListener(managerChanged);
        super.onStop();
    }

    private MaterialCardView card() {
        MaterialCardView card = new MaterialCardView(this);
        card.setRadius(dp(16));
        card.setCardElevation(0);
        card.setStrokeWidth(dp(1));
        card.setStrokeColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOutlineVariant, 0x22000000));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        card.setLayoutParams(lp);
        return card;
    }

    private View connectionCard() {
        MaterialCardView card = card();
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(14), dp(16), dp(10));
        card.addView(box);
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        connectionIcon = new ImageView(this);
        row.addView(connectionIcon, new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(14), 0, 0, 0);
        connectionTitle = new TextView(this);
        connectionTitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        connectionTitle.setTypeface(Typeface.DEFAULT_BOLD);
        texts.addView(connectionTitle);
        connectionSubtitle = new TextView(this);
        connectionSubtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        connectionSubtitle.setAlpha(0.75f);
        texts.addView(connectionSubtitle);
        row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(row);
        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        disconnectButton = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        disconnectButton.setText(R.string.adbtool_disconnect);
        disconnectButton.setOnClickListener(v -> manager.disconnect());
        buttons.addView(disconnectButton);
        connectionButton = new MaterialButton(this);
        connectionButton.setText(R.string.adbtool_connection);
        connectionButton.setOnClickListener(v -> showConnection());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMarginStart(dp(8));
        buttons.addView(connectionButton, blp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        box.addView(buttons, lp);
        card.setOnClickListener(v -> showConnection());
        return card;
    }

    private void refreshConnection() {
        if (connectionTitle == null) return;
        RemoteDeviceTarget active = manager.getActiveTarget();
        boolean busy = manager.isBusy();
        if (active != null) {
            connectionTitle.setText(getString(R.string.adbtool_connected, manager.getConnectedName()));
            connectionSubtitle.setText(active.host + ":" + active.port + (busy ? " · " + manager.getStatus() : ""));
            connectionIcon.setImageResource(R.drawable.ic_mtrl_link_check);
            connectionIcon.setColorFilter(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5));
        } else {
            connectionTitle.setText(R.string.adbtool_not_connected_title);
            connectionSubtitle.setText(busy ? manager.getStatus() : getString(R.string.adbtool_not_connected));
            connectionIcon.setImageResource(R.drawable.ic_mtrl_link_fail);
            connectionIcon.setColorFilter(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError, 0xFFB3261E));
        }
        disconnectButton.setVisibility(active != null || busy ? View.VISIBLE : View.GONE);
        connectionButton.setText(active != null ? R.string.adbtool_connection : R.string.adbtool_connect);
        if (connectionSheetRefresh != null) connectionSheetRefresh.run();
    }

    private void renderList() {
        list.removeAllViews();
        empty.setVisibility(commands.isEmpty() ? View.VISIBLE : View.GONE);
        Typeface mono = Typeface.MONOSPACE;
        for (int i = 0; i < commands.size(); i++) {
            Command c = commands.get(i);
            int index = i;
            MaterialCardView card = card();
            LinearLayout row = new LinearLayout(this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(14), dp(12), dp(8), dp(12));
            card.addView(row);
            ImageView icon = new ImageView(this);
            icon.setImageResource(R.drawable.ic_mtrl_terminal);
            icon.setColorFilter(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5));
            row.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
            LinearLayout texts = new LinearLayout(this);
            texts.setOrientation(LinearLayout.VERTICAL);
            texts.setPadding(dp(12), 0, dp(4), 0);
            if (!c.name.isEmpty()) {
                TextView name = new TextView(this);
                name.setText(c.name);
                name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                name.setTypeface(Typeface.DEFAULT_BOLD);
                texts.addView(name);
            }
            TextView cmd = new TextView(this);
            cmd.setText(c.command);
            cmd.setTypeface(mono);
            cmd.setTextSize(TypedValue.COMPLEX_UNIT_SP, c.name.isEmpty() ? 14 : 12.5f);
            cmd.setMaxLines(3);
            cmd.setEllipsize(TextUtils.TruncateAt.END);
            cmd.setTextDirection(View.TEXT_DIRECTION_LTR);
            if (!c.name.isEmpty()) cmd.setAlpha(0.75f);
            texts.addView(cmd);
            row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            MaterialButton run = new MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle);
            run.setIconResource(R.drawable.ic_mtrl_circle_play);
            run.setContentDescription(getString(R.string.adbtool_run));
            run.setOnClickListener(v -> runCommand(c));
            row.addView(run);
            card.setOnClickListener(v -> runCommand(c));
            card.setOnLongClickListener(v -> {
                showActions(index);
                return true;
            });
            list.addView(card);
        }
    }

    // ------------------------------------------------------------------ sheets

    private BottomSheetDialog sheet(View content) {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        dialog.setContentView(content);
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        dialog.getBehavior().setSkipCollapsed(true);
        return dialog;
    }

    private TextView sheetTitle(String text) {
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 19);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, 0, 0, dp(10));
        return t;
    }

    private LinearLayout sheetBox() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(8), dp(20), dp(16));
        return box;
    }

    private static boolean valid(String script) {
        boolean any = false;
        for (String line : script.split("\\r?\\n")) {
            String l = line.trim();
            if (l.isEmpty() || l.startsWith("#")) continue;
            List<String> t = AdbToolEngine.split(l);
            if (t.isEmpty() || !t.get(0).equals("adb")) return false;
            any = true;
        }
        return any;
    }

    /** FAB (index -1) / long press → Edit: the name and the command. */
    private void showEditor(int index) {
        Command editing = index >= 0 ? commands.get(index) : null;
        LinearLayout box = sheetBox();
        box.addView(sheetTitle(getString(editing == null ? R.string.adbtool_new : R.string.adbtool_edit)));

        TextInputLayout nameLayout = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        nameLayout.setHint(getString(R.string.adbtool_name_hint));
        TextInputEditText name = new TextInputEditText(nameLayout.getContext());
        name.setSingleLine(true);
        name.setText(editing == null ? "" : editing.name);
        nameLayout.addView(name);
        box.addView(nameLayout);

        TextInputLayout cmdLayout = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        cmdLayout.setHint(getString(R.string.adbtool_command_hint));
        cmdLayout.setHelperText(getString(R.string.adbtool_command_helper));
        TextInputEditText cmd = new TextInputEditText(cmdLayout.getContext());
        cmd.setTypeface(Typeface.MONOSPACE);
        cmd.setTextDirection(View.TEXT_DIRECTION_LTR);
        cmd.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        cmd.setMinLines(2);
        cmd.setMaxLines(8);
        cmd.setText(editing == null ? "adb " : editing.command);
        cmdLayout.addView(cmd);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.topMargin = dp(10);
        box.addView(cmdLayout, clp);

        TextView examplesLabel = new TextView(this);
        examplesLabel.setText(R.string.adbtool_examples);
        examplesLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        examplesLabel.setAlpha(0.75f);
        examplesLabel.setPadding(0, dp(10), 0, 0);
        box.addView(examplesLabel);
        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        ChipGroup chips = new ChipGroup(this);
        chips.setSingleLine(true);
        String[][] examples = {
                {"shell", "adb shell "},
                {"logcat", "adb logcat -d -t 200"},
                {"install", "adb install /sdcard/Download/app.apk"},
                {"push", "adb push /sdcard/Download/file.txt /data/local/tmp/"},
                {"pull", "adb pull /sdcard/DCIM/Camera"},
                {"ls", "adb ls /sdcard"},
                {"screencap", "adb exec-out screencap -p"},
                {"uninstall", "adb uninstall com.example.app"},
                {"reboot", "adb reboot"},
                {"devices", "adb devices -l"},
        };
        for (String[] e : examples) {
            Chip chip = new Chip(this);
            chip.setText(e[0]);
            chip.setOnClickListener(v -> {
                Editable text = cmd.getText();
                String current = text == null ? "" : text.toString();
                String value;
                if (current.trim().isEmpty() || current.trim().equals("adb")) value = e[1];
                else value = current.endsWith("\n") ? current + e[1] : current + "\n" + e[1];
                cmd.setText(value);
                cmd.setSelection(value.length());
                cmd.requestFocus();
            });
            chips.addView(chip);
        }
        chipsScroll.addView(chips);
        box.addView(chipsScroll);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.END);
        buttons.setPadding(0, dp(12), 0, 0);
        MaterialButton cancel = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        cancel.setText(R.string.adbtool_cancel);
        buttons.addView(cancel);
        MaterialButton saveRun = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        saveRun.setText(R.string.adbtool_save_run);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMarginStart(dp(8));
        buttons.addView(saveRun, blp);
        MaterialButton save = new MaterialButton(this);
        save.setText(R.string.adbtool_save);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMarginStart(dp(8));
        buttons.addView(save, slp);
        box.addView(buttons);

        NestedScrollView scroll = new NestedScrollView(this);
        scroll.addView(box);
        BottomSheetDialog dialog = sheet(scroll);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        cancel.setOnClickListener(v -> dialog.dismiss());
        View.OnClickListener onSave = v -> {
            String script = cmd.getText() == null ? "" : cmd.getText().toString().trim();
            if (!valid(script)) {
                cmdLayout.setError(getString(R.string.adbtool_starts_with_adb));
                return;
            }
            String title = name.getText() == null ? "" : name.getText().toString().trim();
            Command c;
            if (editing != null) {
                editing.name = title;
                editing.command = script;
                c = editing;
            } else {
                c = new Command(title, script);
                commands.add(c);
            }
            save();
            renderList();
            dialog.dismiss();
            if (v == saveRun) runCommand(c);
        };
        save.setOnClickListener(onSave);
        saveRun.setOnClickListener(onSave);
        dialog.show();
        cmd.requestFocus();
        Editable t = cmd.getText();
        if (t != null) cmd.setSelection(t.length());
    }

    private View actionRow(@DrawableRes int icon, String text, boolean danger, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(4), dp(14), dp(4), dp(14));
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        row.setBackgroundResource(ripple.resourceId);
        int color = danger ? MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError, 0xFFB3261E)
                : MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, 0xFF000000);
        ImageView i = new ImageView(this);
        i.setImageResource(icon);
        i.setColorFilter(color);
        row.addView(i, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView t = new TextView(this);
        t.setText(text);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        t.setTextColor(color);
        t.setPadding(dp(18), 0, 0, 0);
        row.addView(t);
        row.setOnClickListener(click);
        return row;
    }

    /** Long press: Edit / Delete. */
    private void showActions(int index) {
        Command c = commands.get(index);
        LinearLayout box = sheetBox();
        TextView title = sheetTitle(c.name.isEmpty() ? c.command : c.name);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        box.addView(title);
        if (!c.name.isEmpty()) {
            TextView cmd = new TextView(this);
            cmd.setText(c.command);
            cmd.setTypeface(Typeface.MONOSPACE);
            cmd.setTextDirection(View.TEXT_DIRECTION_LTR);
            cmd.setAlpha(0.75f);
            cmd.setMaxLines(4);
            cmd.setEllipsize(TextUtils.TruncateAt.END);
            cmd.setPadding(0, 0, 0, dp(6));
            box.addView(cmd);
        }
        BottomSheetDialog dialog = sheet(box);
        box.addView(actionRow(R.drawable.ic_mtrl_circle_play, getString(R.string.adbtool_run), false, v -> {
            dialog.dismiss();
            runCommand(c);
        }));
        box.addView(actionRow(R.drawable.ic_mtrl_edit, getString(R.string.adbtool_edit), false, v -> {
            dialog.dismiss();
            showEditor(index);
        }));
        box.addView(actionRow(R.drawable.ic_mtrl_delete, getString(R.string.adbtool_delete), true, v -> {
            dialog.dismiss();
            int at = commands.indexOf(c);
            if (at < 0) return;
            commands.remove(at);
            save();
            renderList();
            Snackbar.make(root, R.string.adbtool_deleted, Snackbar.LENGTH_LONG).setAction(R.string.adbtool_undo, u -> {
                commands.add(Math.min(at, commands.size()), c);
                save();
                renderList();
            }).show();
        }));
        dialog.show();
    }

    // ------------------------------------------------------------------ run

    /** Tap: runs the command and shows the output as it comes. */
    private void runCommand(Command command) {
        LinearLayout box = sheetBox();
        box.setPadding(dp(16), dp(4), dp(16), dp(12));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_mtrl_terminal);
        icon.setColorFilter(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5));
        head.addView(icon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(12), 0, 0, 0);
        TextView title = new TextView(this);
        title.setText(command.name.isEmpty() ? command.command : command.name);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        title.setTypeface(command.name.isEmpty() ? Typeface.create(Typeface.MONOSPACE, Typeface.BOLD) : Typeface.DEFAULT_BOLD);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titles.addView(title);
        TextView status = new TextView(this);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f);
        status.setAlpha(0.75f);
        titles.addView(status);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(head);

        LinearProgressIndicator bar = new LinearProgressIndicator(this);
        bar.setIndeterminate(true);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(10);
        box.addView(bar, barLp);
        TextView progress = new TextView(this);
        progress.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        progress.setTypeface(Typeface.MONOSPACE);
        progress.setVisibility(View.GONE);
        progress.setPadding(0, dp(4), 0, 0);
        box.addView(progress);

        MaterialCardView outputCard = new MaterialCardView(this);
        outputCard.setCardElevation(0);
        outputCard.setRadius(dp(12));
        outputCard.setCardBackgroundColor(MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorSurfaceContainerHighest, 0x11000000));
        NestedScrollView outScroll = new NestedScrollView(this);
        LinearLayout outBox = new LinearLayout(this);
        outBox.setOrientation(LinearLayout.VERTICAL);
        outBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        ImageView image = new ImageView(this);
        image.setAdjustViewBounds(true);
        image.setVisibility(View.GONE);
        outBox.addView(image, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView output = new TextView(this);
        output.setTypeface(Typeface.MONOSPACE);
        output.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        output.setTextIsSelectable(true);
        output.setTextDirection(View.TEXT_DIRECTION_LTR);
        output.setText("", TextView.BufferType.EDITABLE);
        outBox.addView(output);
        outScroll.addView(outBox);
        outputCard.addView(outScroll, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        int height = (int) (getResources().getDisplayMetrics().heightPixels * 0.55f);
        LinearLayout.LayoutParams outLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, height);
        outLp.topMargin = dp(10);
        box.addView(outputCard, outLp);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setGravity(Gravity.CENTER_VERTICAL);
        buttons.setPadding(0, dp(8), 0, 0);
        MaterialButton copy = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        copy.setText(R.string.adbtool_copy);
        buttons.addView(copy);
        MaterialButton connect = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        connect.setText(R.string.adbtool_connect);
        connect.setVisibility(View.GONE);
        buttons.addView(connect);
        View spacer = new View(this);
        buttons.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1));
        MaterialButton again = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        again.setText(R.string.adbtool_run_again);
        again.setEnabled(false);
        buttons.addView(again);
        MaterialButton stop = new MaterialButton(this);
        stop.setText(R.string.adbtool_stop);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMarginStart(dp(8));
        buttons.addView(stop, slp);
        box.addView(buttons);

        BottomSheetDialog dialog = sheet(box);
        dialog.getBehavior().setDraggable(false);

        int errorColor = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorError, 0xFFB3261E);
        int infoColor = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5);
        OutputView view = new OutputView(output, outScroll, progress, image, errorColor, infoColor);
        AdbToolEngine engine = new AdbToolEngine(this, view);
        final boolean[] running = {false};

        Runnable start = new Runnable() {
            @Override
            public void run() {
                running[0] = true;
                view.clear();
                status.setText(R.string.adbtool_running);
                bar.setVisibility(View.VISIBLE);
                again.setEnabled(false);
                connect.setVisibility(View.GONE);
                stop.setText(R.string.adbtool_stop);
                long begin = SystemClock.elapsedRealtime();
                new Thread(() -> {
                    int code = engine.run(command.command);
                    main.post(() -> {
                        view.flushNow();
                        running[0] = false;
                        String time = String.format(Locale.ROOT, "%.1fs", (SystemClock.elapsedRealtime() - begin) / 1000.0);
                        if (engine.isStopped()) status.setText(R.string.adbtool_stopped);
                        else status.setText(getString(code == 0 ? R.string.adbtool_done : R.string.adbtool_failed, code, time));
                        if (view.isEmpty()) view.info(getString(R.string.adbtool_no_output));
                        view.flushNow();
                        bar.setVisibility(View.GONE);
                        progress.setVisibility(View.GONE);
                        again.setEnabled(true);
                        stop.setText(R.string.adbtool_close);
                        connect.setVisibility(engine.needsConnection ? View.VISIBLE : View.GONE);
                    });
                }, "adb-tool").start();
            }
        };
        stop.setOnClickListener(v -> {
            if (running[0]) engine.stop();
            else dialog.dismiss();
        });
        again.setOnClickListener(v -> {
            if (!running[0]) start.run();
        });
        copy.setOnClickListener(v -> {
            ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText("adb", output.getText().toString()));
                SketchwareUtil.toast(getString(R.string.adbtool_copied));
            }
        });
        connect.setOnClickListener(v -> showConnection());
        dialog.setOnDismissListener(d -> engine.stop());
        dialog.show();
        start.run();
    }

    /** Collects output from the worker thread and appends it to the sheet a few times a second. */
    private final class OutputView implements AdbToolEngine.Output {
        private static final int MAX_CHARS = 400_000;
        private final TextView output;
        private final NestedScrollView scroll;
        private final TextView progressView;
        private final ImageView image;
        private final int errorColor, infoColor;
        private final SpannableStringBuilder pending = new SpannableStringBuilder();
        private String progressText;
        private boolean progressChanged;
        private File imageFile;
        private boolean scheduled;
        private boolean any;

        OutputView(TextView output, NestedScrollView scroll, TextView progressView, ImageView image, int errorColor, int infoColor) {
            this.output = output;
            this.scroll = scroll;
            this.progressView = progressView;
            this.image = image;
            this.errorColor = errorColor;
            this.infoColor = infoColor;
        }

        private final Runnable flush = this::flushNow;

        void clear() {
            synchronized (pending) {
                pending.clear();
                scheduled = false;
                progressText = null;
                progressChanged = false;
                imageFile = null;
                any = false;
            }
            main.removeCallbacks(flush);
            output.setText("", TextView.BufferType.EDITABLE);
            image.setVisibility(View.GONE);
            image.setImageDrawable(null);
        }

        boolean isEmpty() {
            return !any && output.length() == 0;
        }

        private void add(String text, int color) {
            if (text == null || text.isEmpty()) return;
            synchronized (pending) {
                int start = pending.length();
                pending.append(text);
                if (color != 0) pending.setSpan(new ForegroundColorSpan(color), start, pending.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                any = true;
                schedule();
            }
        }

        private void schedule() {
            if (!scheduled) {
                scheduled = true;
                main.postDelayed(flush, 80);
            }
        }

        @Override
        public void stdout(String text) {
            add(text, 0);
        }

        @Override
        public void stderr(String text) {
            add(text, errorColor);
        }

        @Override
        public void info(String text) {
            add(text, infoColor);
        }

        @Override
        public void progress(@Nullable String text) {
            synchronized (pending) {
                progressText = text;
                progressChanged = true;
                schedule();
            }
        }

        @Override
        public void image(File file) {
            synchronized (pending) {
                imageFile = file;
                schedule();
            }
        }

        void flushNow() {
            CharSequence chunk;
            String progressValue;
            boolean progressUpdate;
            File newImage;
            synchronized (pending) {
                scheduled = false;
                chunk = pending.length() == 0 ? null : new SpannableStringBuilder(pending);
                pending.clear();
                progressValue = progressText;
                progressUpdate = progressChanged;
                progressChanged = false;
                newImage = imageFile;
                imageFile = null;
            }
            if (chunk != null) {
                boolean atBottom = scroll.getChildCount() == 0
                        || scroll.getScrollY() + scroll.getHeight() >= scroll.getChildAt(0).getHeight() - dp(48);
                Editable text = (Editable) output.getText();
                text.append(chunk);
                if (text.length() > MAX_CHARS) text.delete(0, text.length() - MAX_CHARS + 50_000);
                if (atBottom) scroll.post(() -> scroll.smoothScrollTo(0, scroll.getChildAt(0).getHeight()));
            }
            if (progressUpdate) {
                progressView.setVisibility(progressValue == null ? View.GONE : View.VISIBLE);
                progressView.setText(progressValue);
            }
            if (newImage != null) {
                BitmapFactory.Options options = new BitmapFactory.Options();
                options.inSampleSize = 2;
                android.graphics.Bitmap bitmap = BitmapFactory.decodeFile(newImage.getAbsolutePath(), options);
                if (bitmap != null) {
                    image.setImageBitmap(bitmap);
                    image.setVisibility(View.VISIBLE);
                    image.setOnClickListener(v -> openImage(newImage));
                }
            }
        }
    }

    private void openImage(File file) {
        try {
            android.net.Uri uri = androidx.core.content.FileProvider.getUriForFile(this, getPackageName() + ".provider", file);
            startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/png")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (Exception e) {
            SketchwareUtil.toast(file.getAbsolutePath());
        }
    }

    // ------------------------------------------------------------------ connection

    /** Nearby Wireless debugging devices (connect / pair), an address, a pairing code; this phone included. */
    private void showConnection() {
        LinearLayout box = sheetBox();
        box.addView(sheetTitle(getString(R.string.adbtool_connection)));
        TextView state = new TextView(this);
        state.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        box.addView(state);
        LinearProgressIndicator busyBar = new LinearProgressIndicator(this);
        busyBar.setIndeterminate(true);
        LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bl.topMargin = dp(6);
        box.addView(busyBar, bl);

        TextView help = new TextView(this);
        help.setText(R.string.adbtool_this_phone_help);
        help.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        help.setAlpha(0.8f);
        help.setPadding(0, dp(10), 0, 0);
        box.addView(help);
        LinearLayout topButtons = new LinearLayout(this);
        topButtons.setGravity(Gravity.END);
        MaterialButton devOptions = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        devOptions.setText(R.string.adbtool_developer_options);
        devOptions.setOnClickListener(v -> {
            try {
                startActivity(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            }
        });
        topButtons.addView(devOptions);
        MaterialButton reconnect = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        reconnect.setText(R.string.adbtool_reconnect);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rl.setMarginStart(dp(8));
        topButtons.addView(reconnect, rl);
        box.addView(topButtons);
        reconnect.setOnClickListener(v -> {
            try {
                if (!manager.reconnect(null)) SketchwareUtil.toast(getString(R.string.adbtool_busy));
            } catch (Exception e) {
                SketchwareUtil.toast(getString(R.string.adbtool_no_saved));
            }
        });

        TextView nearbyLabel = new TextView(this);
        nearbyLabel.setText(R.string.adbtool_nearby);
        nearbyLabel.setTypeface(Typeface.DEFAULT_BOLD);
        nearbyLabel.setPadding(0, dp(12), 0, dp(4));
        box.addView(nearbyLabel);
        LinearLayout nearby = new LinearLayout(this);
        nearby.setOrientation(LinearLayout.VERTICAL);
        box.addView(nearby);

        TextView manualLabel = new TextView(this);
        manualLabel.setText(R.string.adbtool_manual);
        manualLabel.setTypeface(Typeface.DEFAULT_BOLD);
        manualLabel.setPadding(0, dp(14), 0, dp(4));
        box.addView(manualLabel);
        LinearLayout connectRow = new LinearLayout(this);
        connectRow.setGravity(Gravity.CENTER_VERTICAL);
        TextInputLayout addressLayout = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        addressLayout.setHint(getString(R.string.adbtool_address_hint));
        TextInputEditText address = new TextInputEditText(addressLayout.getContext());
        address.setSingleLine(true);
        address.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        address.setTextDirection(View.TEXT_DIRECTION_LTR);
        addressLayout.addView(address);
        connectRow.addView(addressLayout, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialButton connectButton = new MaterialButton(this);
        connectButton.setText(R.string.adbtool_connect);
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cl.setMarginStart(dp(8));
        connectRow.addView(connectButton, cl);
        box.addView(connectRow);

        TextView pairLabel = new TextView(this);
        pairLabel.setText(R.string.adbtool_pair_manual);
        pairLabel.setTypeface(Typeface.DEFAULT_BOLD);
        pairLabel.setPadding(0, dp(14), 0, dp(4));
        box.addView(pairLabel);
        LinearLayout pairRow = new LinearLayout(this);
        pairRow.setGravity(Gravity.CENTER_VERTICAL);
        TextInputLayout pairAddressLayout = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        pairAddressLayout.setHint(getString(R.string.adbtool_pair_address_hint));
        TextInputEditText pairAddress = new TextInputEditText(pairAddressLayout.getContext());
        pairAddress.setSingleLine(true);
        pairAddress.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        pairAddress.setTextDirection(View.TEXT_DIRECTION_LTR);
        pairAddressLayout.addView(pairAddress);
        pairRow.addView(pairAddressLayout, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 3));
        TextInputLayout codeLayout = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        codeLayout.setHint(getString(R.string.adbtool_code_short));
        TextInputEditText code = new TextInputEditText(codeLayout.getContext());
        code.setSingleLine(true);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        codeLayout.addView(code);
        LinearLayout.LayoutParams codeLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2);
        codeLp.setMarginStart(dp(8));
        pairRow.addView(codeLayout, codeLp);
        MaterialButton pairButton = new MaterialButton(this);
        pairButton.setText(R.string.adbtool_pair);
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pl.setMarginStart(dp(8));
        pairRow.addView(pairButton, pl);
        box.addView(pairRow);

        MaterialButton disconnect = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        disconnect.setText(R.string.adbtool_disconnect);
        disconnect.setOnClickListener(v -> manager.disconnect());
        LinearLayout.LayoutParams dl = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dl.gravity = Gravity.END;
        dl.topMargin = dp(8);
        box.addView(disconnect, dl);

        connectButton.setOnClickListener(v -> {
            RemoteEndpoint e = parse(address.getText() == null ? "" : address.getText().toString(), 5555);
            if (e == null) {
                addressLayout.setError(getString(R.string.adbtool_bad_address));
                return;
            }
            addressLayout.setError(null);
            if (!manager.connect(e)) SketchwareUtil.toast(getString(R.string.adbtool_busy));
        });
        pairButton.setOnClickListener(v -> {
            RemoteEndpoint e = parse(pairAddress.getText() == null ? "" : pairAddress.getText().toString(), 0);
            String c = code.getText() == null ? "" : code.getText().toString().trim();
            pairAddressLayout.setError(e == null ? getString(R.string.adbtool_bad_address) : null);
            codeLayout.setError(c.matches("[0-9]{6}") ? null : "6");
            if (e == null || !c.matches("[0-9]{6}")) return;
            if (!manager.pair(e, c)) SketchwareUtil.toast(getString(R.string.adbtool_busy));
        });

        NestedScrollView scroll = new NestedScrollView(this);
        scroll.addView(box);
        BottomSheetDialog dialog = sheet(scroll);
        if (dialog.getWindow() != null) dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        AutoCloseable[] discovery = {null};
        try {
            discovery[0] = manager.discover();
        } catch (Exception ignored) {
        }
        String[] rendered = {""};
        connectionSheetRefresh = () -> {
            boolean busy = manager.isBusy();
            RemoteDeviceTarget active = manager.getActiveTarget();
            String s = manager.getStatus();
            state.setText(active != null && !busy ? getString(R.string.adbtool_connected, manager.getConnectedName())
                    + " (" + active.host + ":" + active.port + ")" : s == null ? "" : s);
            busyBar.setVisibility(busy ? View.VISIBLE : View.GONE);
            disconnect.setVisibility(active != null || busy ? View.VISIBLE : View.GONE);
            connectButton.setEnabled(!busy);
            pairButton.setEnabled(!busy);
            reconnect.setEnabled(!busy);
            List<DiscoveredAdbService> services = manager.getDiscoveredServices();
            StringBuilder key = new StringBuilder(busy ? "b" : "i");
            for (DiscoveredAdbService d : services) key.append(d.key()).append(d.endpoint).append(';');
            if (key.toString().equals(rendered[0])) return;
            rendered[0] = key.toString();
            nearby.removeAllViews();
            if (services.isEmpty()) {
                TextView t = new TextView(this);
                t.setText(manager.hasDiscoveryFailed() ? getString(R.string.adbtool_discovery_failed) : getString(R.string.adbtool_searching));
                t.setAlpha(0.7f);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                nearby.addView(t);
            }
            for (DiscoveredAdbService d : services) {
                LinearLayout row = new LinearLayout(this);
                row.setGravity(Gravity.CENTER_VERTICAL);
                row.setPadding(0, dp(4), 0, dp(4));
                ImageView i = new ImageView(this);
                i.setImageResource(d.isPairing() ? R.drawable.ic_mtrl_key : R.drawable.ic_mtrl_devices);
                i.setColorFilter(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF3F51B5));
                row.addView(i, new LinearLayout.LayoutParams(dp(22), dp(22)));
                TextView t = new TextView(this);
                String label = d.name.isEmpty() ? d.endpoint.toString() : d.name;
                t.setText(d.isPairing() ? getString(R.string.adbtool_pair_service, label) + "\n" + d.endpoint
                        : label + "\n" + d.endpoint);
                t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
                t.setPadding(dp(12), 0, dp(8), 0);
                row.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                MaterialButton b = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
                b.setText(d.isPairing() ? R.string.adbtool_pair : R.string.adbtool_connect);
                b.setEnabled(!busy);
                b.setOnClickListener(v -> {
                    if (d.isPairing()) {
                        pairAddress.setText(d.endpoint.toString());
                        code.requestFocus();
                        String c = code.getText() == null ? "" : code.getText().toString().trim();
                        if (!c.matches("[0-9]{6}")) {
                            codeLayout.setError("6");
                            return;
                        }
                        if (!manager.pairAndConnect(d, c, null)) SketchwareUtil.toast(getString(R.string.adbtool_busy));
                    } else if (!manager.connectService(d, null)) {
                        SketchwareUtil.toast(getString(R.string.adbtool_busy));
                    }
                });
                row.addView(b);
                nearby.addView(row);
            }
        };
        connectionSheetRefresh.run();
        Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (connectionSheetRefresh != null) connectionSheetRefresh.run();
                if (dialog.isShowing()) main.postDelayed(this, 1500);
            }
        };
        dialog.setOnShowListener(d -> main.postDelayed(tick, 1500));
        dialog.setOnDismissListener(d -> {
            connectionSheetRefresh = null;
            main.removeCallbacks(tick);
            if (discovery[0] != null) {
                try {
                    discovery[0].close();
                } catch (Exception ignored) {
                }
            }
        });
        dialog.show();
    }

    @Nullable
    private static RemoteEndpoint parse(String text, int defaultPort) {
        text = text.trim();
        if (text.isEmpty()) return null;
        String host = text;
        int port = defaultPort;
        int colon = text.lastIndexOf(':');
        if (colon > 0 && text.indexOf(':') == colon) {
            host = text.substring(0, colon);
            try {
                port = Integer.parseInt(text.substring(colon + 1).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        if (port <= 0 || port > 65535) return null;
        try {
            return new RemoteEndpoint(host.trim(), port);
        } catch (Exception e) {
            return null;
        }
    }
}
