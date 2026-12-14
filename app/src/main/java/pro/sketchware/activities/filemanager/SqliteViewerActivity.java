package pro.sketchware.activities.filemanager;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.ThemeUtils;

/**
 * Sketchware Arena: a small SQLite database viewer / editor (file manager → a .db file, e.g. the databases folder of an
 * app in the emulator). Tables and views, rows page by page, tap a cell to see / edit / copy it, long press a row to
 * delete it, insert rows, and run any SQL.
 */
public class SqliteViewerActivity extends BaseAppCompatActivity {

    public static final String EXTRA_PATH = "path";
    private static final int PAGE = 100;
    private static final int MAX_CELL = 2000;

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler handler = new Handler(Looper.getMainLooper());

    private File file;
    private SQLiteDatabase db;
    private boolean readOnly;
    private MaterialToolbar toolbar;
    private ChipGroup tablesGroup;
    private LinearLayout grid;
    private TextView status;
    private LinearProgressIndicator progress;
    private MaterialButton prev, next;

    private final List<String> tables = new ArrayList<>();
    private final List<String> views = new ArrayList<>();
    @Nullable
    private String table;
    private int offset;
    private long total;
    /** The shown result is a query of the "Run SQL" dialog (no paging / editing). */
    @Nullable
    private String customQuery;

    public static Intent intent(Context context, File file) {
        return new Intent(context, SqliteViewerActivity.class).putExtra(EXTRA_PATH, file.getAbsolutePath());
    }

    /** True if the file starts with the SQLite header ("SQLite format 3\0"). */
    public static boolean isSqlite(File file) {
        if (!file.isFile() || file.length() < 100) return false;
        byte[] header = new byte[16];
        try (FileInputStream in = new FileInputStream(file)) {
            if (in.read(header) != 16) return false;
        } catch (Exception e) {
            return false;
        }
        return new String(header, 0, 15, StandardCharsets.US_ASCII).equals("SQLite format 3") && header[15] == 0;
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        file = new File(String.valueOf(getIntent().getStringExtra(EXTRA_PATH)));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(file.getName());
        toolbar.setNavigationIcon(R.drawable.ic_back_ios_24);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Menu menu = toolbar.getMenu();
        menu.add(Menu.NONE, 1, Menu.NONE, R.string.sqlite_run_sql).setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_code))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, 2, Menu.NONE, R.string.sqlite_insert_row).setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_add))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, 3, Menu.NONE, R.string.file_manager_refresh).setIcon(AppCompatResources.getDrawable(this, R.drawable.ic_mtrl_refresh))
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, 4, Menu.NONE, R.string.sqlite_table_schema);
        toolbar.setOnMenuItemClickListener(item -> {
            switch (item.getItemId()) {
                case 1 -> showSqlDialog("");
                case 2 -> showInsertDialog();
                case 3 -> {
                    customQuery = null;
                    loadTables();
                }
                case 4 -> showSchema();
                default -> {
                    return false;
                }
            }
            return true;
        });

        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        HorizontalScrollView chipsScroll = new HorizontalScrollView(this);
        chipsScroll.setHorizontalScrollBarEnabled(false);
        tablesGroup = new ChipGroup(this);
        tablesGroup.setSingleLine(true);
        tablesGroup.setSingleSelection(true);
        tablesGroup.setPadding(dp(12), 0, dp(12), 0);
        chipsScroll.addView(tablesGroup);
        root.addView(chipsScroll);

        LinearLayout bar = new LinearLayout(this);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(16), 0, dp(8), 0);
        status = new TextView(this);
        status.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
        bar.addView(status, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        prev = new MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle);
        prev.setIconResource(R.drawable.ic_mtrl_arrow_left);
        prev.setOnClickListener(v -> {
            offset = Math.max(0, offset - PAGE);
            loadRows();
        });
        next = new MaterialButton(this, null, com.google.android.material.R.attr.materialIconButtonStyle);
        next.setIconResource(R.drawable.ic_mtrl_arrow_right);
        next.setOnClickListener(v -> {
            offset += PAGE;
            loadRows();
        });
        bar.addView(prev);
        bar.addView(next);
        root.addView(bar);

        ScrollView vertical = new ScrollView(this);
        HorizontalScrollView horizontal = new HorizontalScrollView(this);
        grid = new LinearLayout(this);
        grid.setOrientation(LinearLayout.VERTICAL);
        grid.setPadding(dp(8), 0, dp(8), dp(24));
        horizontal.addView(grid);
        vertical.addView(horizontal);
        root.addView(vertical, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        setContentView(root);
        openDatabase();
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        executor.execute(() -> {
            if (db != null) db.close();
        });
        executor.shutdown();
    }

    // ------------------------------------------------------------------ database

    private interface Work<T> {
        T run() throws Exception;
    }

    private interface Done<T> {
        void accept(T value);
    }

    private <T> void background(Work<T> work, Done<T> done) {
        progress.setVisibility(View.VISIBLE);
        executor.execute(() -> {
            T value = null;
            Exception error = null;
            try {
                value = work.run();
            } catch (Exception e) {
                error = e;
            }
            T v = value;
            Exception err = error;
            handler.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                progress.setVisibility(View.GONE);
                if (err != null) {
                    new MaterialAlertDialogBuilder(this).setTitle(R.string.sqlite_error)
                            .setMessage(String.valueOf(err.getMessage())).setPositiveButton(android.R.string.ok, null).show();
                } else {
                    done.accept(v);
                }
            });
        });
    }

    private void openDatabase() {
        background(() -> {
            try {
                db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                        SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
                readOnly = false;
            } catch (Exception e) {
                db = SQLiteDatabase.openDatabase(file.getAbsolutePath(), null,
                        SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
                readOnly = true;
            }
            return true;
        }, ok -> loadTables());
    }

    private void loadTables() {
        if (db == null) return;
        background(() -> {
            List<String> t = new ArrayList<>();
            List<String> v = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT name, type FROM sqlite_master WHERE type IN ('table','view') ORDER BY type, name", null)) {
                while (c.moveToNext()) {
                    String name = c.getString(0);
                    if ("view".equals(c.getString(1))) v.add(name);
                    else t.add(name);
                }
            }
            tables.clear();
            tables.addAll(t);
            views.clear();
            views.addAll(v);
            return true;
        }, ok -> {
            toolbar.setSubtitle(getString(R.string.sqlite_subtitle, tables.size(), views.size())
                    + (readOnly ? " · " + getString(R.string.sqlite_read_only) : ""));
            tablesGroup.removeAllViews();
            List<String> all = new ArrayList<>(tables);
            all.addAll(views);
            String select = table != null && all.contains(table) ? table : all.isEmpty() ? null : preferred(all);
            for (String name : all) {
                Chip chip = new Chip(this);
                chip.setText(views.contains(name) ? name + " (view)" : name);
                chip.setCheckable(true);
                chip.setChecked(name.equals(select));
                chip.setOnClickListener(x -> {
                    chip.setChecked(true);
                    table = name;
                    offset = 0;
                    customQuery = null;
                    loadRows();
                });
                tablesGroup.addView(chip);
            }
            table = select;
            if (table == null) {
                grid.removeAllViews();
                status.setText(R.string.sqlite_no_tables);
                prev.setEnabled(false);
                next.setEnabled(false);
            } else {
                loadRows();
            }
        });
    }

    /** android_metadata / sqlite_sequence are rarely what one wants to see first. */
    private static String preferred(List<String> all) {
        for (String n : all) if (!n.equals("android_metadata") && !n.startsWith("sqlite_")) return n;
        return all.get(0);
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static final class Page {
        final List<String> columns = new ArrayList<>();
        final List<String[]> rows = new ArrayList<>();
        final List<Long> rowIds = new ArrayList<>();
        boolean editable;
        long total;
    }

    private void loadRows() {
        if (db == null || table == null) return;
        String t = table;
        int from = offset;
        background(() -> {
            Page page = new Page();
            try (Cursor c = db.rawQuery("SELECT COUNT(*) FROM " + quote(t), null)) {
                if (c.moveToFirst()) page.total = c.getLong(0);
            }
            Cursor cursor;
            boolean editable = tables.contains(t) && !readOnly;
            try {
                cursor = editable ? db.rawQuery("SELECT rowid AS __sw_rowid__, * FROM " + quote(t) + " LIMIT " + PAGE + " OFFSET " + from, null) : null;
            } catch (Exception e) {
                cursor = null; // WITHOUT ROWID table
                editable = false;
            }
            if (cursor == null) cursor = db.rawQuery("SELECT * FROM " + quote(t) + " LIMIT " + PAGE + " OFFSET " + from, null);
            page.editable = editable;
            read(cursor, page, editable);
            return page;
        }, page -> {
            total = page.total;
            show(page);
            int shownTo = Math.min((int) total, offset + page.rows.size());
            status.setText(getString(R.string.sqlite_rows_status, total == 0 ? 0 : offset + 1, shownTo, total)
                    + (page.editable ? "" : " · " + getString(R.string.sqlite_not_editable)));
            prev.setEnabled(offset > 0);
            next.setEnabled(offset + PAGE < total);
        });
    }

    private static void read(Cursor cursor, Page page, boolean withRowId) {
        try (Cursor c = cursor) {
            int start = withRowId ? 1 : 0;
            for (int i = start; i < c.getColumnCount(); i++) page.columns.add(c.getColumnName(i));
            while (c.moveToNext()) {
                String[] row = new String[c.getColumnCount() - start];
                for (int i = start; i < c.getColumnCount(); i++) row[i - start] = cell(c, i);
                page.rows.add(row);
                if (withRowId) page.rowIds.add(c.getLong(0));
            }
        }
    }

    @Nullable
    private static String cell(Cursor c, int i) {
        return switch (c.getType(i)) {
            case Cursor.FIELD_TYPE_NULL -> null;
            case Cursor.FIELD_TYPE_BLOB -> "[BLOB " + c.getBlob(i).length + " bytes]";
            default -> {
                String s = c.getString(i);
                yield s != null && s.length() > MAX_CELL ? s.substring(0, MAX_CELL) + "…" : s;
            }
        };
    }

    // ------------------------------------------------------------------ grid

    private TextView cellView(String text, boolean header, boolean isNull) {
        TextView t = new TextView(this);
        t.setText(isNull ? "NULL" : text.replace('\n', ' '));
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        t.setMaxWidth(dp(240));
        t.setMinWidth(dp(56));
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setPadding(dp(10), dp(8), dp(10), dp(8));
        if (header) t.setTypeface(Typeface.DEFAULT_BOLD);
        if (isNull) {
            t.setTypeface(Typeface.defaultFromStyle(Typeface.ITALIC));
            t.setAlpha(0.5f);
        }
        return t;
    }

    private void show(Page page) {
        grid.removeAllViews();
        if (page.columns.isEmpty()) return;
        int n = page.columns.size();
        // measure the column widths from the header and the rows
        int[] widths = new int[n];
        List<List<TextView>> cells = new ArrayList<>();
        List<TextView> header = new ArrayList<>();
        for (int i = 0; i < n; i++) header.add(cellView(page.columns.get(i), true, false));
        cells.add(header);
        for (String[] row : page.rows) {
            List<TextView> r = new ArrayList<>();
            for (int i = 0; i < n; i++) r.add(cellView(row[i] == null ? "" : row[i], false, row[i] == null));
            cells.add(r);
        }
        for (List<TextView> r : cells) for (int i = 0; i < n; i++) {
            TextView t = r.get(i);
            t.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            widths[i] = Math.max(widths[i], Math.min(t.getMeasuredWidth(), dp(240)));
        }
        int stripe = ThemeUtils.getColor(this, R.attr.colorSurfaceContainerHigh);
        for (int r = 0; r < cells.size(); r++) {
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            if (r == 0 || r % 2 == 0) line.setBackgroundColor(stripe);
            for (int i = 0; i < n; i++) {
                TextView t = cells.get(r).get(i);
                line.addView(t, new LinearLayout.LayoutParams(widths[i], ViewGroup.LayoutParams.WRAP_CONTENT));
                if (r > 0) {
                    int rowIndex = r - 1;
                    int column = i;
                    t.setOnClickListener(v -> showCell(page, rowIndex, column));
                    t.setOnLongClickListener(v -> {
                        confirmDeleteRow(page, rowIndex);
                        return true;
                    });
                }
            }
            grid.addView(line);
        }
        if (page.rows.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText(R.string.sqlite_empty_table);
            empty.setPadding(dp(10), dp(16), dp(10), dp(16));
            grid.addView(empty);
        }
    }

    private void showCell(Page page, int row, int column) {
        String column_ = page.columns.get(column);
        String value = page.rows.get(row)[column];
        TextView text = new TextView(this);
        text.setText(value == null ? "NULL" : value);
        text.setTextIsSelectable(true);
        text.setTypeface(Typeface.MONOSPACE);
        text.setPadding(dp(24), dp(8), dp(24), dp(8));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(column_)
                .setView(scroll)
                .setNegativeButton(R.string.common_word_copy, (d, w) -> {
                    ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
                    cm.setPrimaryClip(ClipData.newPlainText(column_, value == null ? "" : value));
                    SketchwareUtil.toast(getString(R.string.sqlite_copied));
                })
                .setPositiveButton(android.R.string.ok, null);
        boolean blob = value != null && value.startsWith("[BLOB ") && value.endsWith(" bytes]");
        if (page.editable && customQuery == null && !blob) {
            dialog.setNeutralButton(R.string.common_word_edit, (d, w) -> editCell(page, row, column));
        }
        dialog.show();
    }

    private TextInputLayout input(String hint, @Nullable String value, boolean multiLine) {
        TextInputLayout layout = new TextInputLayout(this, null, com.google.android.material.R.attr.textInputOutlinedStyle);
        layout.setHint(hint);
        TextInputEditText edit = new TextInputEditText(layout.getContext());
        edit.setInputType(InputType.TYPE_CLASS_TEXT | (multiLine ? InputType.TYPE_TEXT_FLAG_MULTI_LINE : 0)
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        if (multiLine) edit.setMaxLines(10);
        if (value != null) edit.setText(value);
        layout.addView(edit);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        layout.setLayoutParams(lp);
        return layout;
    }

    private static String text(TextInputLayout layout) {
        return layout.getEditText() == null || layout.getEditText().getText() == null ? "" : layout.getEditText().getText().toString();
    }

    private void editCell(Page page, int row, int column) {
        String t = table;
        long rowId = page.rowIds.get(row);
        String col = page.columns.get(column);
        String value = page.rows.get(row)[column];
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        TextInputLayout field = input(col, value, true);
        box.addView(field);
        if (value != null && value.length() >= MAX_CELL) {
            SketchwareUtil.toastError(getString(R.string.sqlite_value_too_long));
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.sqlite_edit_value, col))
                .setView(box)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String newValue = text(field);
                    background(() -> {
                        db.execSQL("UPDATE " + quote(t) + " SET " + quote(col) + " = ? WHERE rowid = ?", new Object[]{newValue, rowId});
                        return true;
                    }, ok -> loadRows());
                })
                .setNeutralButton(R.string.sqlite_set_null, (d, w) -> background(() -> {
                    db.execSQL("UPDATE " + quote(t) + " SET " + quote(col) + " = NULL WHERE rowid = ?", new Object[]{rowId});
                    return true;
                }, ok -> loadRows()))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void confirmDeleteRow(Page page, int row) {
        if (!page.editable || customQuery != null) return;
        String t = table;
        long rowId = page.rowIds.get(row);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.sqlite_delete_row)
                .setMessage(getString(R.string.sqlite_delete_row_message, rowId, t))
                .setPositiveButton(R.string.common_word_delete, (d, w) -> background(() -> {
                    db.execSQL("DELETE FROM " + quote(t) + " WHERE rowid = ?", new Object[]{rowId});
                    return true;
                }, ok -> loadRows()))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void showInsertDialog() {
        if (db == null || table == null || readOnly || !tables.contains(table)) {
            SketchwareUtil.toastError(getString(R.string.sqlite_not_editable));
            return;
        }
        String t = table;
        background(() -> {
            List<String> columns = new ArrayList<>();
            try (Cursor c = db.rawQuery("PRAGMA table_info(" + quote(t) + ")", null)) {
                while (c.moveToNext()) columns.add(c.getString(c.getColumnIndexOrThrow("name")));
            }
            return columns;
        }, columns -> {
            LinearLayout box = new LinearLayout(this);
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(24), dp(4), dp(24), 0);
            TextView hint = new TextView(this);
            hint.setText(R.string.sqlite_insert_hint);
            hint.setAlpha(0.7f);
            box.addView(hint);
            List<TextInputLayout> fields = new ArrayList<>();
            for (String col : columns) {
                TextInputLayout f = input(col, null, false);
                fields.add(f);
                box.addView(f);
            }
            ScrollView scroll = new ScrollView(this);
            scroll.addView(box);
            new MaterialAlertDialogBuilder(this)
                    .setTitle(getString(R.string.sqlite_insert_into, t))
                    .setView(scroll)
                    .setPositiveButton(R.string.common_word_save, (d, w) -> {
                        List<String> names = new ArrayList<>();
                        List<Object> values = new ArrayList<>();
                        for (int i = 0; i < columns.size(); i++) {
                            String v = text(fields.get(i));
                            if (v.isEmpty()) continue;
                            names.add(quote(columns.get(i)));
                            values.add(v);
                        }
                        background(() -> {
                            if (names.isEmpty()) {
                                db.execSQL("INSERT INTO " + quote(t) + " DEFAULT VALUES");
                            } else {
                                StringBuilder marks = new StringBuilder();
                                for (int i = 0; i < names.size(); i++) marks.append(i == 0 ? "?" : ", ?");
                                db.execSQL("INSERT INTO " + quote(t) + " (" + String.join(", ", names) + ") VALUES (" + marks + ")",
                                        values.toArray());
                            }
                            return true;
                        }, ok -> {
                            offset = Math.max(0, (int) ((total) / PAGE) * PAGE);
                            loadRows();
                        });
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
    }

    private void showSchema() {
        if (db == null) return;
        background(() -> {
            StringBuilder sb = new StringBuilder();
            try (Cursor c = db.rawQuery("SELECT sql FROM sqlite_master WHERE sql IS NOT NULL"
                    + (table != null ? " AND tbl_name = ?" : ""), table != null ? new String[]{table} : null)) {
                while (c.moveToNext()) sb.append(c.getString(0)).append(";\n\n");
            }
            return sb.toString().trim();
        }, sql -> {
            TextView text = new TextView(this);
            text.setText(sql);
            text.setTextIsSelectable(true);
            text.setTypeface(Typeface.MONOSPACE);
            text.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            text.setPadding(dp(24), dp(8), dp(24), dp(8));
            ScrollView scroll = new ScrollView(this);
            scroll.addView(text);
            new MaterialAlertDialogBuilder(this).setTitle(table == null ? file.getName() : table).setView(scroll)
                    .setPositiveButton(android.R.string.ok, null).show();
        });
    }

    private void showSqlDialog(String initial) {
        if (db == null) return;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(8), dp(24), 0);
        TextInputLayout field = input("SQL", initial.isEmpty() && table != null ? "SELECT * FROM " + quote(table) + " LIMIT 100" : initial, true);
        if (field.getEditText() != null) field.getEditText().setTypeface(Typeface.MONOSPACE);
        box.addView(field);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.sqlite_run_sql)
                .setView(box)
                .setPositiveButton(R.string.sqlite_run, (d, w) -> runSql(text(field).trim()))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void runSql(String sql) {
        if (sql.isEmpty()) return;
        String head = sql.toLowerCase(Locale.ROOT).replaceAll("^[\\s(]+", "");
        boolean query = head.startsWith("select") || head.startsWith("pragma") || head.startsWith("with") || head.startsWith("explain")
                || head.startsWith("values");
        background(() -> {
            if (query) {
                Page page = new Page();
                read(db.rawQuery(sql, null), page, false);
                return page;
            }
            db.execSQL(sql);
            return null;
        }, page -> {
            if (page == null) {
                SketchwareUtil.toast(getString(R.string.sqlite_sql_done));
                customQuery = null;
                loadTables();
                return;
            }
            customQuery = sql;
            for (int i = 0; i < tablesGroup.getChildCount(); i++) ((Chip) tablesGroup.getChildAt(i)).setChecked(false);
            show(page);
            status.setText(getString(R.string.sqlite_query_rows, page.rows.size()));
            prev.setEnabled(false);
            next.setEnabled(false);
            status.setOnClickListener(v -> showSqlDialog(sql));
        });
    }
}
