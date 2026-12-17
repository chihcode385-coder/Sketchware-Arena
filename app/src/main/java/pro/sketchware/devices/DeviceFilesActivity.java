package pro.sketchware.devices;

import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.function.Consumer;

import pro.sketchware.R;
import pro.sketchware.core.debug.RemoteAdbCommands;
import pro.sketchware.core.debug.RemoteDebugManager;
import pro.sketchware.core.debug.RemoteDebugSettings;
import pro.sketchware.core.debug.RemoteDeviceTarget;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Device Manager → Files (Device File Explorer): the device's shared storage, or an app's private folder through
 * {@code run-as} (debuggable apps, e.g. the project's debug build). Browse, download, upload, new folder, delete.
 */
public class DeviceFilesActivity extends BaseAppCompatActivity {

    public static final String EXTRA_PACKAGE = "package";
    private static final long MAX_DOWNLOAD = 2L << 30;

    /** null: shared storage; else the app whose private folder is shown */
    @Nullable
    private String app;
    /** storage: an absolute path; app: relative to the app's data folder ("" = the folder itself) */
    private String path;
    private RemoteDebugManager manager;
    private RemoteDeviceTarget target;
    private MaterialToolbar toolbar;
    private LinearProgressIndicator progress;
    private TextView status;
    private LinearLayout list;
    private int busy;

    private final ActivityResultLauncher<String> pickUpload = registerForActivityResult(new ActivityResultContracts.GetContent(),
            uri -> {
                if (uri != null) upload(uri);
            });

    public static Intent intent(Context context, @Nullable String appPackage) {
        return new Intent(context, DeviceFilesActivity.class).putExtra(EXTRA_PACKAGE, appPackage);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        app = getIntent().getStringExtra(EXTRA_PACKAGE);
        if (app != null) RemoteAdbCommands.validatePackage(app);
        path = app == null ? "/sdcard" : "";
        try {
            target = new RemoteDebugSettings(this).getTarget();
        } catch (IllegalArgumentException none) {
            SketchwareUtil.toast(getString(R.string.devices_none));
            finish();
            return;
        }
        manager = RemoteDebugManager.get(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(app == null ? getString(R.string.devices_files) : app);
        TypedValue up = new TypedValue();
        if (getTheme().resolveAttribute(androidx.appcompat.R.attr.homeAsUpIndicator, up, true)) toolbar.setNavigationIcon(up.resourceId);
        toolbar.setNavigationOnClickListener(v -> finish());
        Menu menu = toolbar.getMenu();
        menu.add(Menu.NONE, 1, Menu.NONE, R.string.devices_upload).setIcon(R.drawable.ic_mtrl_upload)
                .setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, 2, Menu.NONE, R.string.devices_new_folder);
        menu.add(Menu.NONE, 3, Menu.NONE, R.string.devices_refresh);
        toolbar.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1 -> pickUpload.launch("*/*");
                case 2 -> input(getString(R.string.devices_new_folder), "", name -> {
                    if (!validName(name)) return;
                    run(30, (c, u) -> c.shell(wrap("mkdir -p " + DeviceShell.quote(DeviceShell.join(path, name)))), r -> load());
                });
                case 3 -> load();
                default -> {
                    return false;
                }
            }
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
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(DeviceUi.dp(this, 12), 0, DeviceUi.dp(this, 12), DeviceUi.dp(this, 24));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (canGoUp()) {
                    path = DeviceShell.parent(path);
                    load();
                } else {
                    finish();
                }
            }
        });
        load();
    }

    /** Runs a command as the app (its private folder) or as the shell (shared storage). */
    private String wrap(String command) {
        return app == null ? command : DeviceShell.asApp(app, command);
    }

    private boolean canGoUp() {
        return app == null ? !path.equals("/") : !path.isEmpty();
    }

    private void setBusy(boolean b) {
        busy = Math.max(0, busy + (b ? 1 : -1));
        progress.setVisibility(busy > 0 ? View.VISIBLE : View.INVISIBLE);
        if (busy == 0) status.setText("");
    }

    private <T> void run(int timeout, RemoteDebugManager.DeviceTask<T> task, Consumer<T> done) {
        setBusy(true);
        boolean started = manager.run(target, timeout, task, new RemoteDebugManager.DeviceCallback<T>() {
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
                DeviceUi.showText(DeviceFilesActivity.this, getString(R.string.devices_failed), reason);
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
        String dir = path.isEmpty() ? "." : path.endsWith("/") ? path : path + "/";
        toolbar.setSubtitle(app == null ? path : "~/" + path);
        run(60, (c, u) -> c.shell(wrap("ls -la " + DeviceShell.quote(dir) + " 2>&1") + "; true"), out -> render(DeviceShell.parseLs(out)));
    }

    private void render(DeviceShell.Listing listing) {
        list.removeAllViews();
        LinearLayout box = DeviceUi.box(this);
        if (canGoUp()) {
            LinearLayout up = DeviceUi.row(this, R.drawable.ic_mtrl_folder_open, "..", getString(R.string.devices_up));
            DeviceUi.clickable(up);
            up.setOnClickListener(v -> {
                path = DeviceShell.parent(path);
                load();
            });
            box.addView(up);
        }
        for (DeviceShell.Entry e : listing.entries) {
            String detail = e.directory ? e.date : DeviceShell.gb(e.size) + " · " + e.date;
            if (e.link && e.linkTarget != null) detail += " → " + e.linkTarget;
            LinearLayout row = DeviceUi.row(this, e.directory ? R.drawable.ic_mtrl_folder : R.drawable.ic_mtrl_file, e.name, detail);
            DeviceUi.clickable(row);
            row.setOnClickListener(v -> {
                if (e.directory) {
                    path = DeviceShell.join(path, e.name);
                    load();
                } else {
                    fileActions(e);
                }
            });
            row.setOnLongClickListener(v -> {
                fileActions(e);
                return true;
            });
            box.addView(row);
        }
        if (listing.entries.isEmpty()) {
            String errors = String.join("\n", listing.errors);
            box.addView(DeviceUi.secondary(this, errors.isEmpty() ? getString(R.string.devices_folder_empty) : errors));
            if (app != null && errors.contains("run-as")) {
                box.addView(DeviceUi.secondary(this, getString(R.string.devices_run_as_help)));
            }
        } else if (!listing.errors.isEmpty()) {
            box.addView(DeviceUi.secondary(this, getString(R.string.devices_some_hidden, listing.errors.size())));
        }
        list.addView(DeviceUi.card(this, box));
    }

    private void fileActions(DeviceShell.Entry e) {
        String full = DeviceShell.join(path, e.name);
        String[] items = e.directory
                ? new String[]{getString(R.string.devices_open), getString(R.string.devices_delete)}
                : new String[]{getString(R.string.devices_download), getString(R.string.devices_delete), getString(R.string.devices_details)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(e.name)
                .setItems(items, (d, which) -> {
                    String choice = items[which];
                    if (choice.equals(getString(R.string.devices_open))) {
                        path = full;
                        load();
                    } else if (choice.equals(getString(R.string.devices_download))) {
                        download(e, full);
                    } else if (choice.equals(getString(R.string.devices_delete))) {
                        new MaterialAlertDialogBuilder(this).setMessage(getString(R.string.devices_delete_confirm, e.name))
                                .setPositiveButton(R.string.devices_delete, (d2, w) ->
                                        run(60, (c, u) -> c.shell(wrap("rm -rf " + DeviceShell.quote(full) + " 2>&1") + "; true"), out -> {
                                            if (!out.trim().isEmpty()) DeviceUi.showText(this, getString(R.string.devices_failed), out);
                                            load();
                                        }))
                                .setNegativeButton(android.R.string.cancel, null).show();
                    } else {
                        DeviceUi.showText(this, e.name, full + "\n" + e.permissions + "\n" + DeviceShell.gb(e.size)
                                + " (" + e.size + " B)\n" + e.date);
                    }
                })
                .show();
    }

    private void download(DeviceShell.Entry e, String full) {
        File dir = DeviceUi.downloadDir(this, app == null ? "files" : "files/" + app);
        File file = new File(dir, DeviceUi.safeName(e.name));
        progressText(getString(R.string.devices_downloading, e.name));
        run(1800, (c, u) -> {
            long n;
            try (OutputStream out = new FileOutputStream(file)) {
                n = c.execTo(wrap("cat " + DeviceShell.quote(full)), out, MAX_DOWNLOAD,
                        done -> progressText(getString(R.string.devices_downloading, DeviceShell.gb(done))));
            }
            if (n == 0 && e.size > 0) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
                throw new java.io.IOException(getString(R.string.devices_cant_read));
            }
            return file;
        }, f -> DeviceUi.showText(this, getString(R.string.devices_download), getString(R.string.devices_saved_to, f.getAbsolutePath())));
    }

    private void upload(Uri uri) {
        String name = "upload";
        long size = -1;
        try (Cursor cursor = getContentResolver().query(uri, null, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) {
                int n = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                int s = cursor.getColumnIndex(OpenableColumns.SIZE);
                if (n >= 0 && cursor.getString(n) != null) name = cursor.getString(n);
                if (s >= 0 && !cursor.isNull(s)) size = cursor.getLong(s);
            }
        } catch (Exception ignored) {
        }
        String fileName = DeviceUi.safeName(name);
        String dest = DeviceShell.join(path, fileName);
        long knownSize = size;
        progressText(getString(R.string.devices_uploading, fileName));
        run(1800, (c, u) -> {
            File temp = null;
            long length = knownSize;
            try {
                if (length < 0) {
                    /* unknown size: copy it first, the device side reads exactly that many bytes */
                    temp = File.createTempFile("upload", null, getCacheDir());
                    try (InputStream in = getContentResolver().openInputStream(uri); OutputStream out = new FileOutputStream(temp)) {
                        if (in == null) throw new java.io.IOException("Can't open " + uri);
                        byte[] buf = new byte[65536];
                        int r;
                        while ((r = in.read(buf)) != -1) out.write(buf, 0, r);
                    }
                    length = temp.length();
                }
                long total = length;
                /* can it be written there? (the shell reports why not, e.g. "Permission denied") */
                c.shell(wrap("touch " + DeviceShell.quote(dest)));
                try (InputStream in = temp != null ? new FileInputStream(temp) : getContentResolver().openInputStream(uri)) {
                    if (in == null) throw new java.io.IOException("Can't open " + uri);
                    return c.execWithInput(wrap("head -c " + total + " > " + DeviceShell.quote(dest)), in, total,
                            sent -> progressText(getString(R.string.devices_uploading, DeviceShell.gb(sent) + " / " + DeviceShell.gb(total))));
                }
            } finally {
                if (temp != null) //noinspection ResultOfMethodCallIgnored
                    temp.delete();
            }
        }, out -> {
            if (!out.trim().isEmpty()) DeviceUi.showText(this, getString(R.string.devices_upload), out);
            else SketchwareUtil.toast(getString(R.string.devices_uploaded, fileName));
            load();
        });
    }

    private boolean validName(String name) {
        if (name.isEmpty() || name.contains("/") || name.equals(".") || name.equals("..")) {
            SketchwareUtil.toast(getString(R.string.devices_invalid));
            return false;
        }
        return true;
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
