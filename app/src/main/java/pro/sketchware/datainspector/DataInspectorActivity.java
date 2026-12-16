package pro.sketchware.datainspector;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.FileProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.tabs.TabLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import pro.sketchware.R;
import pro.sketchware.profiler.AppProfiler;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Database &amp; Network Inspector (like Android Studio's App Inspection): the running debug app's SQLite databases,
 * SharedPreferences, network requests (RequestNetwork) and files. Databases and SharedPreferences can be changed.
 */
public class DataInspectorActivity extends AppCompatActivity {

    private static final String EXTRA_SC_ID = "sc_id";
    private static final String EXTRA_PACKAGE = "package";
    private static final int TAB_DATABASES = 0;
    private static final int TAB_PREFS = 1;
    private static final int TAB_NETWORK = 2;
    private static final int TAB_FILES = 3;
    private static final int MENU_REFRESH = 1;
    private static final int MENU_CLEAR = 2;
    private static final int MENU_OPEN_APP = 3;
    private static final long NETWORK_INTERVAL = 1500;
    private static final String[] PREF_TYPES = {"string", "boolean", "int", "long", "float", "set"};

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final RowAdapter adapter = new RowAdapter();
    private String scId;
    private String packageName;
    private MaterialToolbar toolbar;
    private LinearProgressIndicator progress;
    private TextView status;
    private MaterialButton openApp;
    private TabLayout tabs;
    private int busy;
    private boolean destroyed;
    private boolean networkBusy;

    @Nullable
    private JSONArray databases;
    @Nullable
    private JSONArray prefFiles;
    private final Set<String> closedPrefs = new HashSet<>();
    private final List<JSONObject> calls = new ArrayList<>();
    private long networkVersion = -1;
    private boolean networkLoaded;
    private String filesPath = "";
    @Nullable
    private JSONObject files;

    private final Runnable networkTick = new Runnable() {
        @Override
        public void run() {
            if (tab() == TAB_NETWORK && !networkBusy) loadNetwork();
            handler.postDelayed(this, NETWORK_INTERVAL);
        }
    };

    public static Intent intent(Context context, String scId, String packageName) {
        Intent intent = new Intent(context, DataInspectorActivity.class);
        intent.putExtra(EXTRA_SC_ID, scId);
        intent.putExtra(EXTRA_PACKAGE, packageName);
        return intent;
    }

    private int dp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        scId = getIntent().getStringExtra(EXTRA_SC_ID);
        packageName = getIntent().getStringExtra(EXTRA_PACKAGE);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.data_title);
        toolbar.setSubtitle(packageName);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar);
        setSupportActionBar(toolbar);

        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress);

        LinearLayout statusRow = new LinearLayout(this);
        statusRow.setGravity(Gravity.CENTER_VERTICAL);
        statusRow.setPadding(dp(16), dp(2), dp(8), dp(2));
        status = new TextView(this);
        status.setTextSize(13);
        statusRow.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        openApp = new MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        openApp.setText(R.string.data_open_app);
        openApp.setOnClickListener(v -> openApp());
        statusRow.addView(openApp);
        root.addView(statusRow);

        tabs = new TabLayout(this);
        tabs.setTabMode(TabLayout.MODE_SCROLLABLE);
        tabs.addTab(tabs.newTab().setText(R.string.data_tab_databases));
        tabs.addTab(tabs.newTab().setText(R.string.data_tab_prefs));
        tabs.addTab(tabs.newTab().setText(R.string.data_tab_network));
        tabs.addTab(tabs.newTab().setText(R.string.data_tab_files));
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                invalidateOptionsMenu();
                render();
                load();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
                load();
            }
        });
        root.addView(tabs);

        RecyclerView list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);

        showStatus(getString(R.string.data_hint), false);
        handler.postDelayed(networkTick, NETWORK_INTERVAL);
    }

    @Override
    protected void onResume() {
        super.onResume();
        load();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private int tab() {
        return Math.max(0, tabs.getSelectedTabPosition());
    }

    // ------------------------------------------------------------------ menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, R.string.data_refresh).setIcon(R.drawable.ic_mtrl_refresh)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        if (tabs != null && tab() == TAB_NETWORK) {
            menu.add(Menu.NONE, MENU_CLEAR, Menu.NONE, R.string.data_clear).setIcon(R.drawable.ic_mtrl_delete)
                    .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        }
        menu.add(Menu.NONE, MENU_OPEN_APP, Menu.NONE, R.string.data_open_app);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        switch (item.getItemId()) {
            case MENU_REFRESH -> {
                if (tab() == TAB_NETWORK) networkVersion = -1;
                load();
                return true;
            }
            case MENU_CLEAR -> {
                request("net_clear", null, json -> {
                    calls.clear();
                    networkVersion = -1;
                    render();
                });
                return true;
            }
            case MENU_OPEN_APP -> {
                openApp();
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    private void openApp() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(packageName);
        if (launch == null) {
            SketchwareUtil.toastError(getString(R.string.data_not_installed));
            return;
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(launch);
    }

    // ------------------------------------------------------------------ requests

    interface Answer {
        void on(JSONObject json) throws Exception;
    }

    private void showStatus(String text, boolean showOpenApp) {
        status.setText(text);
        openApp.setVisibility(showOpenApp ? View.VISIBLE : View.GONE);
    }

    private void request(String command, @Nullable Bundle extras, Answer answer) {
        busy++;
        progress.setVisibility(View.VISIBLE);
        DataInspector.request(this, packageName, command, extras, 15000, (code, json, error) -> {
            busy--;
            if (destroyed) return;
            if (busy <= 0) progress.setVisibility(View.INVISIBLE);
            if (json != null) {
                try {
                    answer.on(new JSONObject(json));
                    if (openApp.getVisibility() == View.VISIBLE) showStatus(getString(R.string.data_hint), false);
                } catch (Exception e) {
                    SketchwareUtil.toastError(getString(R.string.data_error, String.valueOf(e)));
                }
                return;
            }
            failed(code, error);
        });
    }

    private void failed(int code, @Nullable String error) {
        switch (code) {
            case AppProfiler.RESULT_NO_AGENT -> showStatus(getString(
                    getPackageManager().getLaunchIntentForPackage(packageName) == null
                            ? R.string.data_not_installed : R.string.data_no_agent), true);
            case AppProfiler.RESULT_TIMEOUT -> showStatus(getString(R.string.data_not_answering), true);
            default -> SketchwareUtil.toastError(getString(R.string.data_error, error));
        }
    }

    private void load() {
        switch (tab()) {
            case TAB_DATABASES -> request("databases", null, json -> {
                databases = json.optJSONArray("databases");
                render();
            });
            case TAB_PREFS -> request("prefs", null, json -> {
                prefFiles = json.optJSONArray("files");
                render();
            });
            case TAB_NETWORK -> loadNetwork();
            case TAB_FILES -> loadFiles(filesPath);
        }
    }

    private void loadNetwork() {
        if (networkBusy) return;
        networkBusy = true;
        Bundle extras = new Bundle();
        extras.putLong("version", networkVersion);
        DataInspector.request(this, packageName, "net", extras, 8000, (code, json, error) -> {
            networkBusy = false;
            if (destroyed) return;
            if (json == null) {
                if (code != AppProfiler.RESULT_TIMEOUT || !networkLoaded) failed(code, error);
                return;
            }
            try {
                JSONObject o = new JSONObject(json);
                networkVersion = o.optLong("version", -1);
                networkLoaded = true;
                if (!o.optBoolean("unchanged")) {
                    calls.clear();
                    JSONArray list = o.optJSONArray("calls");
                    if (list != null) for (int i = 0; i < list.length(); i++) calls.add(list.getJSONObject(i));
                    if (tab() == TAB_NETWORK) render();
                }
                if (openApp.getVisibility() == View.VISIBLE) showStatus(getString(R.string.data_hint), false);
            } catch (Exception e) {
                SketchwareUtil.toastError(getString(R.string.data_error, String.valueOf(e)));
            }
        });
    }

    private void loadFiles(String path) {
        Bundle extras = new Bundle();
        extras.putString("path", path);
        request("files", extras, json -> {
            files = json;
            filesPath = json.optString("path");
            render();
        });
    }

    // ------------------------------------------------------------------ lists

    private void render() {
        List<RowAdapter.Row> rows = new ArrayList<>();
        switch (tab()) {
            case TAB_DATABASES -> databaseRows(rows);
            case TAB_PREFS -> prefRows(rows);
            case TAB_NETWORK -> networkRows(rows);
            case TAB_FILES -> fileRows(rows);
        }
        adapter.setRows(rows);
    }

    private RowAdapter.Row hint(String text) {
        RowAdapter.Row row = new RowAdapter.Row(text, null);
        row.dimmed = true;
        return row;
    }

    private void databaseRows(List<RowAdapter.Row> rows) {
        if (databases == null) return;
        if (databases.length() == 0) {
            rows.add(hint(getString(R.string.data_no_databases)));
            return;
        }
        for (int i = 0; i < databases.length(); i++) {
            JSONObject db = databases.optJSONObject(i);
            if (db == null) continue;
            String name = db.optString("name");
            JSONArray tables = db.optJSONArray("tables");
            int count = tables == null ? 0 : tables.length();
            RowAdapter.Row header = new RowAdapter.Row("🗄 " + name, db.has("error") ? db.optString("error")
                    : getString(R.string.data_db_row, Formatter.formatShortFileSize(this, db.optLong("size")), count));
            header.header = true;
            header.warning = db.has("error");
            header.click = () -> runSql(name, null);
            rows.add(header);
            if (tables == null) continue;
            for (int t = 0; t < tables.length(); t++) {
                JSONObject table = tables.optJSONObject(t);
                if (table == null) continue;
                String tableName = table.optString("name");
                StringBuilder columns = new StringBuilder();
                JSONArray list = table.optJSONArray("columns");
                if (list != null) {
                    for (int c = 0; c < list.length(); c++) {
                        JSONObject column = list.optJSONObject(c);
                        if (column == null) continue;
                        if (columns.length() > 0) columns.append(", ");
                        columns.append(column.optString("name"));
                        if (column.optBoolean("pk")) columns.append(" 🔑");
                    }
                }
                RowAdapter.Row row = new RowAdapter.Row(tableName + ("view".equals(table.optString("type")) ? "  (view)" : ""),
                        getString(R.string.data_table_row, table.optLong("rows")) + "  •  " + columns);
                row.indent = 1;
                row.dimmed = tableName.equals("android_metadata") || tableName.startsWith("sqlite_");
                row.click = () -> startActivity(DbTableActivity.table(this, packageName, name, tableName));
                row.longClick = () -> runSql(name, "SELECT * FROM \"" + tableName.replace("\"", "\"\"") + "\" LIMIT 100");
                rows.add(row);
            }
        }
        rows.add(hint(getString(R.string.data_db_tip)));
    }

    private void runSql(String db, @Nullable String sql) {
        startActivity(DbTableActivity.query(this, packageName, db, sql));
    }

    private void prefRows(List<RowAdapter.Row> rows) {
        if (prefFiles == null) return;
        if (prefFiles.length() == 0) {
            rows.add(hint(getString(R.string.data_no_prefs)));
            return;
        }
        for (int i = 0; i < prefFiles.length(); i++) {
            JSONObject file = prefFiles.optJSONObject(i);
            if (file == null) continue;
            String name = file.optString("name");
            JSONArray entries = file.optJSONArray("entries");
            boolean open = !closedPrefs.contains(name);
            RowAdapter.Row header = new RowAdapter.Row((open ? "▾ " : "▸ ") + name,
                    getString(R.string.data_pref_file_row, entries == null ? 0 : entries.length()));
            header.header = true;
            header.click = () -> {
                if (!closedPrefs.remove(name)) closedPrefs.add(name);
                render();
            };
            header.longClick = () -> addPref(name);
            rows.add(header);
            if (!open || entries == null) continue;
            for (int e = 0; e < entries.length(); e++) {
                JSONArray entry = entries.optJSONArray(e);
                if (entry == null) continue;
                String key = entry.optString(0);
                String type = entry.optString(1);
                String value = entry.optString(2);
                RowAdapter.Row row = new RowAdapter.Row(key, type + "  •  " + (value.isEmpty() ? "\"\"" : value));
                row.indent = 1;
                row.click = () -> editPref(name, key, type, value);
                row.longClick = () -> prefActions(name, key, value);
                rows.add(row);
            }
            RowAdapter.Row add = new RowAdapter.Row(getString(R.string.data_pref_add), null);
            add.indent = 1;
            add.highlight = true;
            add.click = () -> addPref(name);
            rows.add(add);
        }
    }

    private EditText input(String text, boolean multiLine) {
        EditText input = new EditText(this);
        input.setText(text);
        input.setTypeface(Typeface.MONOSPACE);
        input.setTextSize(14);
        if (multiLine) {
            input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            input.setMaxLines(10);
        }
        return input;
    }

    private View padded(View... views) {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(8), dp(20), 0);
        for (View view : views) layout.addView(view);
        return layout;
    }

    private void savePref(String file, String key, String type, String value) {
        Bundle extras = new Bundle();
        extras.putString("file", file);
        extras.putString("key", key);
        extras.putString("type", type);
        extras.putString("value", value);
        request("pref_set", extras, json -> {
            SketchwareUtil.toast(getString(R.string.data_saved));
            load();
        });
    }

    private void editPref(String file, String key, String type, String value) {
        if (type.equals("boolean")) {
            String[] choices = {"true", "false"};
            new MaterialAlertDialogBuilder(this)
                    .setTitle(key)
                    .setSingleChoiceItems(choices, value.equals("true") ? 0 : 1, (d, which) -> {
                        d.dismiss();
                        savePref(file, key, type, choices[which]);
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
            return;
        }
        EditText input = input(value, true);
        if (type.equals("int") || type.equals("long")) {
            input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED);
        } else if (type.equals("float")) {
            input.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_SIGNED | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(key + "  (" + type + ")")
                .setView(padded(input))
                .setPositiveButton(R.string.data_save, (d, w) -> savePref(file, key, type, input.getText().toString()))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void prefActions(String file, String key, String value) {
        String[] actions = {getString(R.string.data_copy_value), getString(R.string.data_delete)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(key)
                .setItems(actions, (d, which) -> {
                    if (which == 0) {
                        copy(value);
                    } else {
                        new MaterialAlertDialogBuilder(this)
                                .setMessage(getString(R.string.data_delete_key_confirm, key))
                                .setPositiveButton(R.string.data_delete, (d2, w2) -> {
                                    Bundle extras = new Bundle();
                                    extras.putString("file", file);
                                    extras.putString("key", key);
                                    request("pref_remove", extras, json -> load());
                                })
                                .setNegativeButton(R.string.common_word_cancel, null)
                                .show();
                    }
                })
                .show();
    }

    private void addPref(String file) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.data_pref_type)
                .setItems(PREF_TYPES, (d, which) -> {
                    String type = PREF_TYPES[which];
                    EditText key = input("", false);
                    key.setHint(R.string.data_pref_key);
                    EditText value = input(type.equals("set") ? "[\"a\", \"b\"]" : type.equals("boolean") ? "true" : "", true);
                    value.setHint(R.string.data_pref_value);
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(file + "  (" + type + ")")
                            .setView(padded(key, value))
                            .setPositiveButton(R.string.data_save, (d2, w2) -> {
                                String name = key.getText().toString().trim();
                                if (name.isEmpty()) {
                                    SketchwareUtil.toastError(getString(R.string.data_pref_key));
                                    return;
                                }
                                savePref(file, name, type, value.getText().toString());
                            })
                            .setNegativeButton(R.string.common_word_cancel, null)
                            .show();
                })
                .show();
    }

    private void networkRows(List<RowAdapter.Row> rows) {
        if (calls.isEmpty()) {
            rows.add(hint(getString(networkLoaded ? R.string.data_no_requests : R.string.data_loading)));
            return;
        }
        for (JSONObject call : calls) {
            int code = call.optInt("code", -1);
            String error = call.optString("error");
            boolean done = call.optBoolean("done");
            StringBuilder title = new StringBuilder(call.optString("method")).append("  ");
            if (!error.isEmpty()) title.append("✕ ").append(getString(R.string.data_failed));
            else if (!done) title.append("…");
            else title.append(code);
            if (call.optLong("duration", -1) >= 0) title.append("  •  ").append(call.optLong("duration")).append(" ms");
            long size = call.optLong("responseSize", -1);
            if (size >= 0) title.append("  •  ").append(Formatter.formatShortFileSize(this, size));
            title.append("  •  ").append(DateFormat.format("HH:mm:ss", call.optLong("start")));
            RowAdapter.Row row = new RowAdapter.Row(title, call.optString("url") + (error.isEmpty() ? "" : "\n" + error));
            row.warning = !error.isEmpty() || code >= 400;
            row.highlight = done && error.isEmpty() && code < 300;
            row.click = () -> startActivity(NetworkCallActivity.intent(this, packageName, call.optLong("id")));
            row.longClick = () -> copy(call.optString("url"));
            rows.add(row);
        }
    }

    private void fileRows(List<RowAdapter.Row> rows) {
        if (files == null) return;
        String parent = files.optString("parent", null);
        if (!filesPath.isEmpty()) {
            RowAdapter.Row up = new RowAdapter.Row("↑  ..", filesPath);
            up.mono = true;
            up.click = () -> loadFiles(parent == null ? "" : parent);
            rows.add(up);
        }
        JSONArray list = files.optJSONArray("files");
        if (list == null || list.length() == 0) {
            rows.add(hint(getString(R.string.data_empty_folder)));
            return;
        }
        for (int i = 0; i < list.length(); i++) {
            JSONObject entry = list.optJSONObject(i);
            if (entry == null) continue;
            boolean dir = entry.optBoolean("dir");
            String name = entry.optString("name");
            String path = entry.optString("path");
            String subtitle = dir ? getString(R.string.data_folder_row, entry.optInt("children"))
                    : Formatter.formatShortFileSize(this, entry.optLong("size")) + "  •  "
                    + DateFormat.format("yyyy-MM-dd HH:mm", entry.optLong("modified"));
            if (filesPath.isEmpty()) subtitle = path;
            RowAdapter.Row row = new RowAdapter.Row((dir ? "📁 " : "📄 ") + name, subtitle);
            row.click = () -> {
                if (dir) loadFiles(path);
                else openFile(name, path, entry.optLong("size"), false);
            };
            if (!filesPath.isEmpty()) row.longClick = () -> fileActions(name, path, dir, entry.optLong("size"));
            rows.add(row);
        }
    }

    // ------------------------------------------------------------------ files

    private void fileActions(String name, String path, boolean dir, long size) {
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (!dir) {
            labels.add(getString(R.string.data_open));
            actions.add(() -> openFile(name, path, size, false));
            labels.add(getString(R.string.data_share));
            actions.add(() -> openFile(name, path, size, true));
        }
        labels.add(getString(R.string.data_copy_path));
        actions.add(() -> copy(path));
        labels.add(getString(R.string.data_delete));
        actions.add(() -> new MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.data_delete_file_confirm, name))
                .setPositiveButton(R.string.data_delete, (d, w) -> {
                    Bundle extras = new Bundle();
                    extras.putString("path", path);
                    request("file_delete", extras, json -> loadFiles(filesPath));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show());
        new MaterialAlertDialogBuilder(this)
                .setTitle(name)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .show();
    }

    private void openFile(String name, String path, long size, boolean share) {
        File dir = getExternalFilesDir("datainspector/files");
        if (dir == null) dir = new File(getCacheDir(), "datainspector-files");
        dir.mkdirs();
        File target = new File(dir, name);
        busy++;
        progress.setVisibility(View.VISIBLE);
        DataInspector.readFile(this, packageName, path, target, (code, json, error) -> {
            busy--;
            if (destroyed) return;
            if (busy <= 0) progress.setVisibility(View.INVISIBLE);
            if (json == null) {
                target.delete();
                failed(code, error);
                return;
            }
            if (share) share(target);
            else view(target);
        });
    }

    private static boolean isImage(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp")
                || lower.endsWith(".gif") || lower.endsWith(".bmp");
    }

    private void view(File file) {
        if (isImage(file.getName())) {
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getPath(), options);
            int sample = 1;
            while (Math.max(options.outWidth, options.outHeight) / sample > 2048) sample *= 2;
            options.inJustDecodeBounds = false;
            options.inSampleSize = sample;
            Bitmap bitmap = BitmapFactory.decodeFile(file.getPath(), options);
            if (bitmap != null) {
                ImageView image = new ImageView(this);
                image.setAdjustViewBounds(true);
                image.setImageBitmap(bitmap);
                new MaterialAlertDialogBuilder(this)
                        .setTitle(file.getName() + "  " + options.outWidth + "×" + options.outHeight)
                        .setView(padded(image))
                        .setPositiveButton(R.string.data_close, null)
                        .setNeutralButton(R.string.data_share, (d, w) -> share(file))
                        .show();
                return;
            }
        }
        byte[] bytes;
        try (InputStream in = new FileInputStream(file)) {
            byte[] head = new byte[(int) Math.min(file.length(), 512 * 1024)];
            int read = 0;
            while (read < head.length) {
                int n = in.read(head, read, head.length - read);
                if (n < 0) break;
                read += n;
            }
            bytes = head;
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e));
            return;
        }
        if (!looksLikeText(bytes)) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(file.getName())
                    .setMessage(getString(R.string.data_binary_file, Formatter.formatShortFileSize(this, file.length())))
                    .setPositiveButton(R.string.data_share, (d, w) -> share(file))
                    .setNegativeButton(R.string.data_close, null)
                    .show();
            return;
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        if (file.getName().endsWith(".json")) text = NetworkCallActivity.pretty(text, "application/json");
        if (file.length() > bytes.length) text += "\n…";
        showText(file.getName(), text, () -> share(file));
    }

    static boolean looksLikeText(byte[] bytes) {
        int checked = Math.min(bytes.length, 4096);
        for (int i = 0; i < checked; i++) {
            int b = bytes[i] & 0xFF;
            if (b < 0x09 || (b > 0x0D && b < 0x20 && b != 0x1B)) return false;
        }
        return true;
    }

    private void showText(String title, String text, @Nullable Runnable share) {
        TextView view = new TextView(this);
        view.setText(text);
        view.setTextIsSelectable(true);
        view.setTypeface(Typeface.MONOSPACE);
        view.setTextSize(12);
        view.setPadding(dp(20), dp(8), dp(20), dp(8));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(view);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(title)
                .setView(scroll)
                .setPositiveButton(R.string.data_close, null);
        if (share != null) builder.setNeutralButton(R.string.data_share, (d, w) -> share.run());
        builder.show();
    }

    private void share(File file) {
        try {
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".provider", file);
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("*/*")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, getString(R.string.data_share)));
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e));
        }
    }

    private void copy(String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("inspector", text));
        SketchwareUtil.toast(getString(R.string.data_copied));
    }
}
