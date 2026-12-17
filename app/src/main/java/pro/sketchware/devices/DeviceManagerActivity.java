package pro.sketchware.devices;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.activities.debug.RemoteDebugActivity;
import pro.sketchware.activities.github.CloudEmulatorActivity;
import pro.sketchware.core.debug.DiscoveredAdbService;
import pro.sketchware.core.debug.LocalAdb;
import pro.sketchware.core.debug.RemoteDebugManager;
import pro.sketchware.core.debug.RemoteDebugSettings;
import pro.sketchware.core.debug.RemoteDeviceTarget;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Run options → Device Manager: every device the project can run on in one place: the default device (Run, the
 * debugger and the tests use it), devices used before, devices nearby, this phone and the cloud emulator; plus
 * whether this project runs on the default device. A device's tools (info, screenshot, apps, files, quick
 * settings) are in {@link DeviceActivity}.
 */
public class DeviceManagerActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";
    public static final String EXTRA_PACKAGE = "package_name";
    public static final String EXTRA_NAME = "name";
    /** Result: the user wants to start the cloud emulator (DesignActivity builds and starts it). */
    public static final String RESULT_ACTION = "action";
    public static final String ACTION_CLOUD = "cloud";

    private static final int MENU_ADD = 1;
    private static final int MENU_REFRESH = 2;

    private String scId;
    private String packageName;
    private String projectName;
    private RemoteDebugManager manager;
    private RemoteDebugSettings settings;
    private LinearLayout content;
    private LinearProgressIndicator progress;
    private TextView status;
    private AutoCloseable discovery;
    private String rendered = "";
    private final Runnable observer = this::refresh;

    public static Intent intent(Context context, String scId, String packageName, @Nullable String projectName) {
        return new Intent(context, DeviceManagerActivity.class).putExtra(EXTRA_SC_ID, scId)
                .putExtra(EXTRA_PACKAGE, packageName).putExtra(EXTRA_NAME, projectName);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        packageName = getIntent().getStringExtra(EXTRA_PACKAGE);
        projectName = getIntent().getStringExtra(EXTRA_NAME);
        if (scId == null || packageName == null) {
            finish();
            return;
        }
        manager = RemoteDebugManager.get(this);
        settings = new RemoteDebugSettings(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.devices_title);
        toolbar.setSubtitle(projectName != null ? projectName : packageName);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> finish());
        Menu menu = toolbar.getMenu();
        menu.add(Menu.NONE, MENU_ADD, Menu.NONE, R.string.devices_add)
                .setIcon(R.drawable.ic_mtrl_add).setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, R.string.devices_scan);
        toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == MENU_ADD) openSetup();
            else if (item.getItemId() == MENU_REFRESH) {
                manager.restartDiscovery();
                rendered = "";
                refresh();
            } else return false;
            return true;
        });
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, DeviceUi.dp(this, 56)));
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress);
        status = DeviceUi.secondary(this, "");
        status.setPadding(DeviceUi.dp(this, 16), 0, DeviceUi.dp(this, 16), DeviceUi.dp(this, 4));
        root.addView(status);
        ScrollView scroll = new ScrollView(this);
        content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(DeviceUi.dp(this, 12), 0, DeviceUi.dp(this, 12), DeviceUi.dp(this, 24));
        scroll.addView(content);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
    }

    @Override
    public void onStart() {
        super.onStart();
        if (manager == null) return;
        manager.addListener(observer);
        discovery = manager.discover();
        rendered = "";
        refresh();
        content.postDelayed(observer, 4000);
    }

    @Override
    public void onStop() {
        if (manager != null) manager.removeListener(observer);
        content.removeCallbacks(observer);
        if (discovery != null) {
            try {
                discovery.close();
            } catch (Exception ignored) {
            }
            discovery = null;
        }
        super.onStop();
    }

    @Nullable
    private RemoteDeviceTarget defaultTarget() {
        try {
            return settings.getTarget();
        } catch (IllegalArgumentException none) {
            return null;
        }
    }

    private void openSetup() {
        startActivity(new Intent(this, RemoteDebugActivity.class).putExtra("sc_id", scId).putExtra("package_name", packageName));
    }

    private void accepted(boolean ok) {
        if (!ok) SketchwareUtil.toast(getString(R.string.remote_debug_busy));
        rendered = "";
        refresh();
    }

    // ------------------------------------------------------------------ rendering

    private void refresh() {
        if (manager == null || isFinishing()) return;
        boolean busy = manager.isBusy();
        progress.setVisibility(busy ? View.VISIBLE : View.INVISIBLE);
        status.setText(manager.getStatus());
        RemoteDeviceTarget selected = defaultTarget();
        List<RemoteDeviceTarget> history = settings.history();
        List<DiscoveredAdbService> nearby = manager.getDiscoveredServices();
        StringBuilder signature = new StringBuilder().append(busy).append(manager.isConnected()).append(manager.isLocalConnection())
                .append(settings.isRemote(scId)).append(LocalAdb.isEnabled(this))
                .append(CloudEmulatorActivity.runningSession(null) != null);
        if (selected != null) signature.append(selected.host).append(selected.port).append(settings.nameOf(selected));
        for (RemoteDeviceTarget t : history) signature.append('|').append(t.host).append(settings.nameOf(t));
        for (DiscoveredAdbService s : nearby) signature.append('|').append(s.key()).append(s.endpoint);
        if (signature.toString().equals(rendered)) return;
        rendered = signature.toString();
        content.removeAllViews();

        // ---- the default device
        content.addView(DeviceUi.header(this, getString(R.string.devices_default)));
        if (selected == null) {
            LinearLayout box = DeviceUi.box(this);
            box.addView(DeviceUi.row(this, R.drawable.ic_mtrl_devices, getString(R.string.devices_none),
                    getString(R.string.devices_none_help)));
            LinearLayout buttons = DeviceUi.buttons(this);
            buttons.addView(DeviceUi.textButton(this, R.string.devices_add, v -> openSetup()));
            box.addView(buttons);
            content.addView(DeviceUi.card(this, box));
        } else {
            content.addView(defaultCard(selected, busy));
        }

        // ---- this project's Run target
        LinearLayout runBox = DeviceUi.box(this);
        MaterialSwitch runHere = new MaterialSwitch(this);
        runHere.setText(R.string.devices_run_on_default);
        runHere.setChecked(settings.isRemote(scId));
        runHere.setEnabled(selected != null);
        runHere.setOnCheckedChangeListener((b, checked) -> {
            settings.setRemote(scId, checked);
            rendered = "";
            refresh();
        });
        runBox.addView(runHere, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        runBox.addView(DeviceUi.secondary(this, getString(settings.isRemote(scId) && selected != null
                ? R.string.devices_run_on_default_on : R.string.devices_run_on_default_off)));
        content.addView(DeviceUi.card(this, runBox));

        // ---- devices used before
        List<RemoteDeviceTarget> others = new ArrayList<>();
        for (RemoteDeviceTarget t : history) if (selected == null || !t.sameDevice(selected)) others.add(t);
        if (!others.isEmpty()) {
            content.addView(DeviceUi.header(this, getString(R.string.devices_saved)));
            LinearLayout box = DeviceUi.box(this);
            for (RemoteDeviceTarget t : others) {
                LinearLayout row = DeviceUi.row(this, R.drawable.ic_mtrl_phone_iphone, settings.nameOf(t), address(t));
                DeviceUi.clickable(row);
                row.setOnClickListener(v -> savedActions(t, busy));
                box.addView(row);
            }
            content.addView(DeviceUi.card(this, box));
        }

        // ---- nearby (Wireless debugging announced on the network)
        List<DiscoveredAdbService> unknown = new ArrayList<>();
        for (DiscoveredAdbService s : nearby) {
            boolean known = false;
            for (RemoteDeviceTarget t : history) known |= t.host.equals(s.endpoint.host) && !s.isPairing();
            if (!known) unknown.add(s);
        }
        content.addView(DeviceUi.header(this, getString(R.string.devices_nearby)));
        LinearLayout nearBox = DeviceUi.box(this);
        if (unknown.isEmpty()) {
            nearBox.addView(DeviceUi.secondary(this, getString(manager.hasDiscoveryFailed() ? R.string.remote_debug_discovery_failed
                    : R.string.devices_nearby_none)));
        }
        for (DiscoveredAdbService s : unknown) {
            LinearLayout row = DeviceUi.row(this, R.drawable.ic_mtrl_wifi, getString(R.string.remote_debug_nearby_device),
                    getString(s.isPairing() ? R.string.remote_debug_pair_available : R.string.remote_debug_connect_available,
                            s.endpoint.host));
            MaterialButton action = DeviceUi.textButton(this, s.isPairing() ? R.string.remote_debug_pair_action
                    : R.string.remote_debug_auto_connect, v -> {
                if (s.isPairing()) openSetup();
                else accepted(manager.connectService(s, null));
            });
            action.setEnabled(!busy);
            row.addView(action);
            nearBox.addView(row);
        }
        content.addView(DeviceUi.card(this, nearBox));

        // ---- this phone and the cloud emulator
        content.addView(DeviceUi.header(this, getString(R.string.devices_other)));
        LinearLayout otherBox = DeviceUi.box(this);
        String phoneState = manager.isLocalConnection() ? getString(R.string.devices_this_phone_connected)
                : LocalAdb.isEnabled(this) ? getString(R.string.devices_this_phone_on) : getString(R.string.devices_this_phone_off);
        LinearLayout phone = DeviceUi.row(this, R.drawable.ic_mtrl_android, getString(R.string.devices_this_phone), phoneState);
        phone.addView(DeviceUi.textButton(this, R.string.devices_setup, v -> openSetup()));
        otherBox.addView(phone);
        boolean cloudRunning = CloudEmulatorActivity.runningSession(null) != null;
        LinearLayout cloud = DeviceUi.row(this, R.drawable.ic_mtrl_cloud_upload, getString(R.string.cloud_emulator_menu),
                getString(cloudRunning ? R.string.devices_cloud_running : R.string.devices_cloud_help));
        cloud.addView(DeviceUi.textButton(this, cloudRunning ? R.string.devices_open : R.string.devices_start, v -> {
            if (CloudEmulatorActivity.runningSession(null) != null) {
                CloudEmulatorActivity.reconnect(this);
            } else {
                setResult(RESULT_OK, new Intent().putExtra(RESULT_ACTION, ACTION_CLOUD));
                finish();
            }
        }));
        otherBox.addView(cloud);
        content.addView(DeviceUi.card(this, otherBox));
        content.addView(DeviceUi.secondary(this, getString(R.string.devices_footer)));
    }

    private View defaultCard(RemoteDeviceTarget selected, boolean busy) {
        LinearLayout box = DeviceUi.box(this);
        boolean connected = manager.isConnected();
        LinearLayout row = DeviceUi.row(this, connected ? R.drawable.ic_mtrl_link_check : R.drawable.ic_mtrl_devices,
                settings.nameOf(selected), (connected ? getString(R.string.devices_connected) : getString(R.string.devices_not_connected))
                        + " · " + address(selected));
        DeviceUi.clickable(row);
        row.setOnClickListener(v -> openTools());
        box.addView(row);
        LinearLayout buttons = DeviceUi.buttons(this);
        MaterialButton tools = new MaterialButton(this);
        tools.setText(R.string.devices_tools);
        tools.setOnClickListener(v -> openTools());
        MaterialButton connect = DeviceUi.textButton(this, connected ? R.string.remote_debug_disconnect : R.string.devices_connect, v -> {
            if (manager.isConnected()) manager.disconnect();
            else accepted(manager.reconnect(null));
            rendered = "";
        });
        connect.setEnabled(!busy || connected);
        MaterialButton more = DeviceUi.textButton(this, R.string.devices_more, v -> savedActions(selected, busy));
        buttons.addView(more);
        buttons.addView(connect);
        buttons.addView(tools);
        box.addView(buttons);
        return DeviceUi.card(this, box);
    }

    private static String address(RemoteDeviceTarget t) {
        return t.lastEndpoint() == null ? t.host : t.lastEndpoint().toString();
    }

    private void openTools() {
        startActivity(DeviceActivity.intent(this, scId, packageName));
    }

    private void savedActions(RemoteDeviceTarget t, boolean busy) {
        RemoteDeviceTarget selected = defaultTarget();
        boolean isDefault = selected != null && selected.sameDevice(t);
        List<String> items = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (!isDefault) {
            items.add(getString(R.string.devices_make_default));
            actions.add(() -> {
                settings.select(t);
                if (manager.isConnected()) manager.disconnect();
                rendered = "";
                refresh();
                SketchwareUtil.toast(getString(R.string.devices_now_default, settings.nameOf(t)));
            });
        }
        items.add(getString(R.string.devices_rename));
        actions.add(() -> renameDialog(t));
        items.add(getString(R.string.devices_wireless_settings));
        actions.add(this::openSetup);
        if (!isDefault) {
            items.add(getString(R.string.devices_forget));
            actions.add(() -> {
                settings.forget(t);
                rendered = "";
                refresh();
            });
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(settings.nameOf(t))
                .setItems(items.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void renameDialog(RemoteDeviceTarget t) {
        TextInputLayout layout = new TextInputLayout(this);
        layout.setHint(getString(R.string.devices_name));
        TextInputEditText edit = new TextInputEditText(layout.getContext());
        edit.setSingleLine(true);
        edit.setInputType(InputType.TYPE_CLASS_TEXT);
        edit.setText(settings.nameOf(t));
        layout.addView(edit);
        FrameLayout frame = new FrameLayout(this);
        frame.setPadding(DeviceUi.dp(this, 20), DeviceUi.dp(this, 8), DeviceUi.dp(this, 20), 0);
        frame.addView(layout);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.devices_rename)
                .setView(frame)
                .setPositiveButton(android.R.string.ok, (d, w) -> {
                    settings.rename(t, edit.getText() == null ? "" : edit.getText().toString());
                    rendered = "";
                    refresh();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .setNeutralButton(R.string.devices_name_reset, (d, w) -> {
                    settings.rename(t, "");
                    rendered = "";
                    refresh();
                })
                .show();
    }
}
