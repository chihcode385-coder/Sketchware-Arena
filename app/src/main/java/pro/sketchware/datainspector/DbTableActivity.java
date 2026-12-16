package pro.sketchware.datainspector;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Paint;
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
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import org.json.JSONArray;
import org.json.JSONObject;

import pro.sketchware.R;
import pro.sketchware.profiler.AppProfiler;
import pro.sketchware.utility.SketchwareUtil;

/** A table of one of the app's databases (pages, sorting, editing cells, deleting rows) or the result of SQL. */
public class DbTableActivity extends AppCompatActivity {

    private static final String EXTRA_PACKAGE = "package";
    private static final String EXTRA_DB = "db";
    private static final String EXTRA_TABLE = "table";
    private static final String EXTRA_SQL = "sql";
    private static final String ROWID = "_rowid_";
    private static final int PAGE = 100;
    private static final int MENU_REFRESH = 1;
    private static final int MENU_SQL = 2;
    private static final int MENU_LIVE = 3;
    private static final int MENU_TABLE = 4;
    private static final long LIVE_INTERVAL = 2000;
    private static String lastSql;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String packageName;
    private String db;
    @Nullable
    private String table;
    @Nullable
    private String sql;
    private boolean queryMode;
    private int offset;
    @Nullable
    private String order;
    private boolean desc;
    private boolean live;
    private boolean busy;
    private boolean destroyed;
    private MaterialToolbar toolbar;
    private LinearProgressIndicator progress;
    private TextView info;
    private LinearLayout header;
    private RecyclerView grid;
    private MaterialButton previous;
    private MaterialButton next;
    private TextView page;
    private LinearLayout pager;
    private final Paint measure = new Paint();
    @Nullable
    private JSONObject result;
    private int[] widths = new int[0];
    private final Runnable liveTick = new Runnable() {
        @Override
        public void run() {
            if (live && !busy) load();
            if (live) handler.postDelayed(this, LIVE_INTERVAL);
        }
    };

    public static Intent table(Context context, String packageName, String db, String table) {
        return new Intent(context, DbTableActivity.class).putExtra(EXTRA_PACKAGE, packageName)
                .putExtra(EXTRA_DB, db).putExtra(EXTRA_TABLE, table);
    }

    public static Intent query(Context context, String packageName, String db, @Nullable String sql) {
        return new Intent(context, DbTableActivity.class).putExtra(EXTRA_PACKAGE, packageName)
                .putExtra(EXTRA_DB, db).putExtra(EXTRA_SQL, sql == null ? "" : sql);
    }

    private int dp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        packageName = getIntent().getStringExtra(EXTRA_PACKAGE);
        db = getIntent().getStringExtra(EXTRA_DB);
        table = getIntent().getStringExtra(EXTRA_TABLE);
        sql = getIntent().getStringExtra(EXTRA_SQL);
        queryMode = table == null;
        measure.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 13, getResources().getDisplayMetrics()));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(table != null ? table : getString(R.string.data_sql));
        toolbar.setSubtitle(db);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar);
        setSupportActionBar(toolbar);

        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        progress.setVisibility(View.INVISIBLE);
        root.addView(progress);

        info = new TextView(this);
        info.setTextSize(13);
        info.setPadding(dp(16), dp(4), dp(16), dp(6));
        root.addView(info);

        HorizontalScrollView horizontal = new HorizontalScrollView(this);
        LinearLayout table = new LinearLayout(this);
        table.setOrientation(LinearLayout.VERTICAL);
        header = new LinearLayout(this);
        header.setBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHigh, 0xFFE0E0E0));
        table.addView(header);
        grid = new RecyclerView(this);
        grid.setLayoutManager(new LinearLayoutManager(this));
        table.addView(grid, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        horizontal.addView(table, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(horizontal, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        pager = new LinearLayout(this);
        pager.setGravity(Gravity.CENTER_VERTICAL);
        pager.setPadding(dp(8), 0, dp(8), 0);
        previous = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        previous.setText("‹");
        previous.setOnClickListener(v -> {
            offset = Math.max(0, offset - PAGE);
            load();
        });
        page = new TextView(this);
        page.setGravity(Gravity.CENTER);
        page.setTextSize(13);
        next = new MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        next.setText("›");
        next.setOnClickListener(v -> {
            offset += PAGE;
            load();
        });
        pager.addView(previous);
        pager.addView(page, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        pager.addView(next);
        root.addView(pager);
        setContentView(root);

        if (queryMode) {
            pager.setVisibility(View.GONE);
            askSql(sql != null && !sql.isEmpty() ? sql : lastSql);
        } else {
            load();
        }
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        live = false;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ------------------------------------------------------------------ menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, MENU_REFRESH, Menu.NONE, R.string.data_refresh).setIcon(R.drawable.ic_mtrl_refresh)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        menu.add(Menu.NONE, MENU_SQL, Menu.NONE, R.string.data_run_sql).setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        menu.add(Menu.NONE, MENU_LIVE, Menu.NONE, R.string.data_live).setCheckable(true).setChecked(live);
        if (queryMode && table != null) menu.add(Menu.NONE, MENU_TABLE, Menu.NONE, R.string.data_back_to_table);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        switch (item.getItemId()) {
            case MENU_REFRESH -> {
                load();
                return true;
            }
            case MENU_SQL -> {
                askSql(queryMode && sql != null && !sql.isEmpty() ? sql
                        : table != null ? "SELECT * FROM \"" + table.replace("\"", "\"\"") + "\" LIMIT 100" : lastSql);
                return true;
            }
            case MENU_LIVE -> {
                item.setChecked(!item.isChecked());
                live = item.isChecked();
                handler.removeCallbacks(liveTick);
                if (live) handler.postDelayed(liveTick, LIVE_INTERVAL);
                return true;
            }
            case MENU_TABLE -> {
                queryMode = false;
                toolbar.setTitle(table);
                pager.setVisibility(View.VISIBLE);
                invalidateOptionsMenu();
                load();
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    private void askSql(@Nullable String initial) {
        EditText input = new EditText(this);
        input.setTypeface(Typeface.MONOSPACE);
        input.setTextSize(14);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setMinLines(3);
        input.setMaxLines(10);
        input.setText(initial == null ? "SELECT name FROM sqlite_master WHERE type = 'table'" : initial);
        input.setHint("SELECT * FROM …");
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(dp(20), dp(8), dp(20), 0);
        layout.addView(input);
        TextView note = new TextView(this);
        note.setTextSize(12);
        note.setText(R.string.data_sql_note);
        layout.addView(note);
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.data_run_sql) + " — " + db)
                .setView(layout)
                .setPositiveButton(R.string.data_run, (d, w) -> {
                    sql = input.getText().toString().trim();
                    if (sql.isEmpty()) return;
                    lastSql = sql;
                    queryMode = true;
                    toolbar.setTitle(R.string.data_sql);
                    pager.setVisibility(View.GONE);
                    invalidateOptionsMenu();
                    load();
                })
                .setNegativeButton(R.string.common_word_cancel, (d, w) -> {
                    if (result == null && queryMode && table == null) finish();
                })
                .show();
    }

    // ------------------------------------------------------------------ loading

    private void load() {
        if (busy) return;
        busy = true;
        progress.setVisibility(View.VISIBLE);
        Bundle extras = new Bundle();
        extras.putString("db", db);
        String command;
        if (queryMode) {
            command = "query";
            extras.putString("sql", sql);
        } else {
            command = "table";
            extras.putString("table", table);
            extras.putInt("offset", offset);
            extras.putInt("limit", PAGE);
            extras.putString("order", order);
            extras.putBoolean("desc", desc);
        }
        DataInspector.request(this, packageName, command, extras, 20000, (code, json, error) -> {
            busy = false;
            if (destroyed) return;
            progress.setVisibility(View.INVISIBLE);
            if (json == null) {
                String message = code == AppProfiler.RESULT_NO_AGENT ? getString(R.string.data_no_agent)
                        : code == AppProfiler.RESULT_TIMEOUT ? getString(R.string.data_not_answering) : error;
                info.setText(getString(R.string.data_error, message));
                info.setTextColor(MaterialColors.getColor(info, androidx.appcompat.R.attr.colorError));
                if (live) {
                    live = false;
                    invalidateOptionsMenu();
                }
                return;
            }
            try {
                show(new JSONObject(json));
            } catch (Exception e) {
                info.setText(getString(R.string.data_error, String.valueOf(e)));
            }
        });
    }

    private void show(JSONObject o) {
        info.setTextColor(MaterialColors.getColor(info, com.google.android.material.R.attr.colorOnSurfaceVariant));
        JSONArray columns = o.optJSONArray("columns");
        JSONArray rows = o.optJSONArray("rows");
        if (queryMode && columns == null) {
            // a statement that changes the database
            result = o;
            info.setText(getString(R.string.data_changes, o.optLong("changes"), o.optLong("ms")));
            header.removeAllViews();
            grid.setAdapter(null);
            return;
        }
        boolean sameColumns = result != null && columns != null && String.valueOf(result.optJSONArray("columns")).equals(columns.toString());
        result = o;
        int count = rows == null ? 0 : rows.length();
        if (queryMode) {
            info.setText(getString(R.string.data_query_rows, count, o.optLong("ms")) + (o.optBoolean("more") ? " " + getString(R.string.data_more_rows) : ""));
        } else {
            long total = o.optLong("total");
            info.setText(getString(R.string.data_table_info, total) + (o.optBoolean("rowid") ? "  •  " + getString(R.string.data_edit_hint) : ""));
            page.setText(total == 0 ? "0" : getString(R.string.data_page, offset + 1, Math.min(total, offset + count), total));
            previous.setEnabled(offset > 0);
            next.setEnabled(offset + count < total);
        }
        if (columns == null) return;
        if (!sameColumns || widths.length != columns.length()) {
            widths = new int[columns.length()];
            for (int c = 0; c < columns.length(); c++) {
                float width = measure.measureText(label(columns.optString(c))) + dp(30);
                for (int r = 0; r < Math.min(count, 60); r++) {
                    JSONArray row = rows.optJSONArray(r);
                    if (row != null) width = Math.max(width, measure.measureText(cellText(row, c)) + dp(20));
                }
                widths[c] = (int) Math.max(dp(56), Math.min(dp(280), width));
            }
            header.removeAllViews();
            for (int c = 0; c < columns.length(); c++) {
                String name = columns.optString(c);
                TextView cell = cell();
                cell.setTypeface(Typeface.DEFAULT_BOLD);
                String arrow = name.equals(order) ? (desc ? " ▼" : " ▲") : "";
                cell.setText(label(name) + arrow);
                header.addView(cell, new LinearLayout.LayoutParams(widths[c], ViewGroup.LayoutParams.WRAP_CONTENT));
                if (!queryMode) {
                    cell.setOnClickListener(v -> {
                        if (name.equals(order)) desc = !desc;
                        else {
                            order = name;
                            desc = false;
                        }
                        offset = 0;
                        result = null;
                        load();
                    });
                }
            }
            int total = 0;
            for (int width : widths) total += width;
            grid.getLayoutParams().width = total;
            grid.requestLayout();
            grid.setAdapter(new GridAdapter());
        } else if (grid.getAdapter() != null) {
            grid.getAdapter().notifyDataSetChanged();
        } else {
            grid.setAdapter(new GridAdapter());
        }
    }

    private static String label(String column) {
        return column.equals(ROWID) ? "rowid" : column;
    }

    private static String cellText(JSONArray row, int column) {
        if (row.isNull(column)) return "NULL";
        String text = row.optString(column);
        return text.length() > 200 ? text.substring(0, 200) : text;
    }

    private TextView cell() {
        TextView cell = new TextView(this);
        cell.setTextSize(13);
        cell.setSingleLine(true);
        cell.setEllipsize(TextUtils.TruncateAt.END);
        cell.setPadding(dp(8), dp(8), dp(8), dp(8));
        return cell;
    }

    // ------------------------------------------------------------------ cells

    private char type(int row, int column) {
        JSONArray types = result == null ? null : result.optJSONArray("types");
        String letters = types == null ? "" : types.optString(row);
        return column < letters.length() ? letters.charAt(column) : 'S';
    }

    private boolean editable() {
        return !queryMode && result != null && result.optBoolean("rowid");
    }

    private void cellClicked(int rowIndex, int column) {
        if (result == null) return;
        JSONArray row = result.optJSONArray("rows").optJSONArray(rowIndex);
        String name = result.optJSONArray("columns").optString(column);
        boolean isNull = row.isNull(column);
        String value = isNull ? "" : row.optString(column);
        char type = type(rowIndex, column);
        String typeName = switch (type) {
            case 'N' -> "NULL";
            case 'I' -> "INTEGER";
            case 'F' -> "REAL";
            case 'B' -> "BLOB";
            default -> "TEXT";
        };
        TextView text = new TextView(this);
        text.setText(isNull ? "NULL" : value);
        text.setTextIsSelectable(true);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextSize(13);
        text.setPadding(dp(20), dp(8), dp(20), dp(8));
        ScrollView scroll = new ScrollView(this);
        scroll.addView(text);
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(this)
                .setTitle(label(name) + "  (" + typeName + ")")
                .setView(scroll)
                .setNeutralButton(R.string.data_copy_value, (d, w) -> copy(isNull ? "NULL" : value))
                .setNegativeButton(R.string.data_close, null);
        if (editable() && !name.equals(ROWID) && type != 'B') {
            long rowid = row.optLong(0);
            builder.setPositiveButton(R.string.data_edit, (d, w) -> editCell(rowid, name, value, isNull));
        }
        builder.show();
    }

    private void editCell(long rowid, String column, String value, boolean isNull) {
        EditText input = new EditText(this);
        input.setTypeface(Typeface.MONOSPACE);
        input.setText(value);
        input.setHint(isNull ? "NULL" : "");
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setMaxLines(10);
        LinearLayout layout = new LinearLayout(this);
        layout.setPadding(dp(20), dp(8), dp(20), 0);
        layout.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new MaterialAlertDialogBuilder(this)
                .setTitle(column)
                .setView(layout)
                .setPositiveButton(R.string.data_save, (d, w) -> update(rowid, column, input.getText().toString(), false))
                .setNeutralButton("NULL", (d, w) -> update(rowid, column, null, true))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void update(long rowid, String column, @Nullable String value, boolean isNull) {
        Bundle extras = new Bundle();
        extras.putString("db", db);
        extras.putString("table", table);
        extras.putLong("rowid", rowid);
        extras.putString("column", column);
        extras.putString("value", value);
        extras.putBoolean("null", isNull);
        change("update_cell", extras);
    }

    private void rowLongClicked(int rowIndex) {
        if (!editable() || result == null) return;
        long rowid = result.optJSONArray("rows").optJSONArray(rowIndex).optLong(0);
        new MaterialAlertDialogBuilder(this)
                .setMessage(getString(R.string.data_delete_row_confirm, rowid))
                .setPositiveButton(R.string.data_delete, (d, w) -> {
                    Bundle extras = new Bundle();
                    extras.putString("db", db);
                    extras.putString("table", table);
                    extras.putLong("rowid", rowid);
                    change("delete_row", extras);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void change(String command, Bundle extras) {
        progress.setVisibility(View.VISIBLE);
        DataInspector.request(this, packageName, command, extras, 15000, (code, json, error) -> {
            if (destroyed) return;
            progress.setVisibility(View.INVISIBLE);
            if (json == null) {
                SketchwareUtil.toastError(getString(R.string.data_error, error));
                return;
            }
            SketchwareUtil.toast(getString(R.string.data_saved));
            load();
        });
    }

    private void copy(String text) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("cell", text));
        SketchwareUtil.toast(getString(R.string.data_copied));
    }

    // ------------------------------------------------------------------ grid

    private static final class RowHolder extends RecyclerView.ViewHolder {
        final TextView[] cells;

        RowHolder(LinearLayout view, TextView[] cells) {
            super(view);
            this.cells = cells;
        }
    }

    private final class GridAdapter extends RecyclerView.Adapter<RowHolder> {
        @NonNull
        @Override
        public RowHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            LinearLayout layout = new LinearLayout(parent.getContext());
            layout.setLayoutParams(new RecyclerView.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            TextView[] cells = new TextView[widths.length];
            for (int c = 0; c < widths.length; c++) {
                cells[c] = cell();
                layout.addView(cells[c], new LinearLayout.LayoutParams(widths[c], ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            return new RowHolder(layout, cells);
        }

        @Override
        public void onBindViewHolder(@NonNull RowHolder holder, int position) {
            JSONArray rows = result == null ? null : result.optJSONArray("rows");
            JSONArray row = rows == null ? null : rows.optJSONArray(position);
            if (row == null) return;
            holder.itemView.setBackgroundColor(position % 2 == 1
                    ? MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorSurfaceContainerLow) : 0);
            int normal = MaterialColors.getColor(holder.itemView, com.google.android.material.R.attr.colorOnSurface);
            for (int c = 0; c < holder.cells.length; c++) {
                TextView cell = holder.cells[c];
                boolean isNull = c >= row.length() || row.isNull(c);
                cell.setText(c >= row.length() ? "" : cellText(row, c));
                cell.setTypeface(Typeface.DEFAULT, isNull ? Typeface.ITALIC : Typeface.NORMAL);
                cell.setTextColor(normal);
                cell.setAlpha(isNull || (c == 0 && result.optBoolean("rowid") && !queryMode) ? 0.55f : 1f);
                int column = c;
                cell.setOnClickListener(v -> cellClicked(holder.getBindingAdapterPosition(), column));
                cell.setOnLongClickListener(v -> {
                    rowLongClicked(holder.getBindingAdapterPosition());
                    return true;
                });
            }
        }

        @Override
        public int getItemCount() {
            JSONArray rows = result == null ? null : result.optJSONArray("rows");
            return rows == null ? 0 : rows.length();
        }
    }

}
