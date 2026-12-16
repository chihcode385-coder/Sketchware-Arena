package <?package_name?>;

import android.content.BroadcastReceiver;
import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteStatement;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Sketchware "Database &amp; Network Inspector" agent. It is only added to debug builds of the built-in builder.
 * Sketchware asks it for the app's SQLite databases, SharedPreferences and files (and can change them), and for
 * the network requests made through RequestNetwork (recorded by SketchNetworkInterceptor).
 */
public class SketchDataAgent extends ContentProvider {

    public static final String ACTION = "pro.sketchware.action.INSPECT_DATA";
    private static final String HOST_AUTHORITY = "<?host_authority?>";
    private static final String TAG = "SketchData";
    private static final int RESULT_OK = 1;
    private static final int RESULT_FAILED = 3;
    private static final int MAX_ROWS = 1000;
    private static final int MAX_CELL = 20000;
    private static final int MAX_CALLS = 300;
    private static final long MAX_FILE = 50L * 1024 * 1024;

    private static Context appContext;
    private static Handler worker;

    @Override
    public boolean onCreate() {
        appContext = getContext().getApplicationContext();
        return true;
    }

    private static synchronized Handler worker() {
        if (worker == null) {
            HandlerThread thread = new HandlerThread(TAG);
            thread.start();
            worker = new Handler(thread.getLooper());
        }
        return worker;
    }

    // ------------------------------------------------------------------ requests from Sketchware

    public static class Receiver extends BroadcastReceiver {
        @Override
        public void onReceive(final Context context, final Intent intent) {
            if (!ACTION.equals(intent.getAction())) return;
            final Uri uri = intent.getData();
            if (uri == null || !HOST_AUTHORITY.equals(uri.getAuthority())) {
                setResultCode(RESULT_FAILED);
                setResultData("Untrusted sender");
                return;
            }
            final OutputStream out;
            try {
                // only Sketchware can let us write there: proves who asks before anything is read or changed
                out = context.getContentResolver().openOutputStream(uri, "w");
                if (out == null) throw new java.io.IOException("Cannot write " + uri);
            } catch (Throwable t) {
                setResultCode(RESULT_FAILED);
                setResultData(String.valueOf(t));
                return;
            }
            if (appContext == null) appContext = context.getApplicationContext();
            final PendingResult pending = goAsync();
            worker().post(new Runnable() {
                @Override
                public void run() {
                    int code = RESULT_OK;
                    String data = null;
                    try {
                        String command = intent.getStringExtra("command");
                        if ("file_read".equals(command)) {
                            readFile(intent.getStringExtra("path"), out);
                        } else {
                            Object result = handle(command, intent);
                            out.write(String.valueOf(result).getBytes("UTF-8"));
                        }
                        out.flush();
                    } catch (Throwable t) {
                        Log.w(TAG, "Request failed", t);
                        code = RESULT_FAILED;
                        data = t.getMessage() != null ? t.getMessage() : String.valueOf(t);
                    } finally {
                        try {
                            out.close();
                        } catch (Throwable ignored) {
                        }
                    }
                    pending.setResultCode(code);
                    pending.setResultData(data);
                    pending.finish();
                }
            });
        }
    }

    private static Object handle(String command, Intent intent) throws Exception {
        if ("databases".equals(command)) return databases();
        if ("table".equals(command)) {
            return table(intent.getStringExtra("db"), intent.getStringExtra("table"), intent.getIntExtra("offset", 0),
                    intent.getIntExtra("limit", 100), intent.getStringExtra("order"), intent.getBooleanExtra("desc", false));
        }
        if ("query".equals(command)) return query(intent.getStringExtra("db"), intent.getStringExtra("sql"));
        if ("update_cell".equals(command)) {
            return updateCell(intent.getStringExtra("db"), intent.getStringExtra("table"), intent.getLongExtra("rowid", 0),
                    intent.getStringExtra("column"), intent.getStringExtra("value"), intent.getBooleanExtra("null", false));
        }
        if ("delete_row".equals(command)) {
            return deleteRow(intent.getStringExtra("db"), intent.getStringExtra("table"), intent.getLongExtra("rowid", 0));
        }
        if ("prefs".equals(command)) return prefs();
        if ("pref_set".equals(command)) {
            return prefSet(intent.getStringExtra("file"), intent.getStringExtra("key"), intent.getStringExtra("type"),
                    intent.getStringExtra("value"));
        }
        if ("pref_remove".equals(command)) return prefRemove(intent.getStringExtra("file"), intent.getStringExtra("key"));
        if ("files".equals(command)) return files(intent.getStringExtra("path"));
        if ("file_delete".equals(command)) return deleteFile(intent.getStringExtra("path"));
        if ("net".equals(command)) return calls(intent.getLongExtra("version", -1));
        if ("net_detail".equals(command)) return callDetail(intent.getLongExtra("id", -1));
        if ("net_clear".equals(command)) {
            synchronized (CALLS) {
                CALLS.clear();
                version++;
            }
            return new JSONObject();
        }
        throw new IllegalArgumentException("Unknown command " + command);
    }

    // ------------------------------------------------------------------ databases

    private static File databaseFile(String name) {
        if (name == null || name.contains("/") || name.contains("..")) throw new IllegalArgumentException("Bad database name");
        File file = appContext.getDatabasePath(name);
        if (!file.isFile()) throw new IllegalArgumentException("No database " + name);
        return file;
    }

    private static SQLiteDatabase open(String name) {
        return SQLiteDatabase.openDatabase(databaseFile(name).getPath(), null,
                SQLiteDatabase.OPEN_READWRITE | SQLiteDatabase.NO_LOCALIZED_COLLATORS);
    }

    private static String quote(String identifier) {
        return "\"" + identifier.replace("\"", "\"\"") + "\"";
    }

    private static JSONObject databases() throws Exception {
        JSONArray list = new JSONArray();
        String[] names = appContext.databaseList();
        Arrays.sort(names);
        for (String name : names) {
            if (name.endsWith("-journal") || name.endsWith("-wal") || name.endsWith("-shm") || name.contains("-mj")) continue;
            File file = appContext.getDatabasePath(name);
            if (!file.isFile()) continue;
            JSONObject db = new JSONObject();
            db.put("name", name);
            db.put("size", file.length());
            JSONArray tables = new JSONArray();
            SQLiteDatabase database = null;
            try {
                database = open(name);
                List<String[]> found = new ArrayList<String[]>();
                Cursor cursor = database.rawQuery("SELECT name, type FROM sqlite_master WHERE type IN ('table','view') ORDER BY name", null);
                try {
                    while (cursor.moveToNext()) found.add(new String[]{cursor.getString(0), cursor.getString(1)});
                } finally {
                    cursor.close();
                }
                for (String[] item : found) {
                    JSONObject table = new JSONObject();
                    table.put("name", item[0]);
                    table.put("type", item[1]);
                    try {
                        Cursor count = database.rawQuery("SELECT COUNT(*) FROM " + quote(item[0]), null);
                        try {
                            if (count.moveToFirst()) table.put("rows", count.getLong(0));
                        } finally {
                            count.close();
                        }
                    } catch (Throwable ignored) {
                    }
                    JSONArray columns = new JSONArray();
                    Cursor info = database.rawQuery("PRAGMA table_info(" + quote(item[0]) + ")", null);
                    try {
                        while (info.moveToNext()) {
                            JSONObject column = new JSONObject();
                            column.put("name", info.getString(1));
                            column.put("type", info.getString(2) == null ? "" : info.getString(2));
                            column.put("notnull", info.getInt(3) != 0);
                            column.put("pk", info.getInt(5) != 0);
                            columns.put(column);
                        }
                    } finally {
                        info.close();
                    }
                    table.put("columns", columns);
                    tables.put(table);
                }
            } catch (Throwable t) {
                db.put("error", String.valueOf(t.getMessage()));
            } finally {
                if (database != null) database.close();
            }
            db.put("tables", tables);
            list.put(db);
        }
        JSONObject result = new JSONObject();
        result.put("databases", list);
        return result;
    }

    /** rows of a cursor: values (null / number / text), with a type letter per cell (N I F S B) */
    private static void rows(Cursor cursor, JSONObject result, int max) throws Exception {
        JSONArray columns = new JSONArray();
        for (String name : cursor.getColumnNames()) columns.put(name);
        result.put("columns", columns);
        JSONArray rows = new JSONArray();
        JSONArray types = new JSONArray();
        int count = 0;
        while (count < max && cursor.moveToNext()) {
            JSONArray row = new JSONArray();
            StringBuilder type = new StringBuilder();
            for (int i = 0; i < cursor.getColumnCount(); i++) {
                switch (cursor.getType(i)) {
                    case Cursor.FIELD_TYPE_NULL:
                        row.put(JSONObject.NULL);
                        type.append('N');
                        break;
                    case Cursor.FIELD_TYPE_INTEGER:
                        row.put(cursor.getLong(i));
                        type.append('I');
                        break;
                    case Cursor.FIELD_TYPE_FLOAT:
                        row.put(cursor.getDouble(i));
                        type.append('F');
                        break;
                    case Cursor.FIELD_TYPE_BLOB:
                        byte[] blob = cursor.getBlob(i);
                        StringBuilder hex = new StringBuilder("BLOB " + blob.length + " B");
                        if (blob.length > 0) hex.append(": ");
                        for (int b = 0; b < Math.min(24, blob.length); b++) hex.append(String.format(Locale.US, "%02x", blob[b] & 0xFF));
                        if (blob.length > 24) hex.append('…');
                        row.put(hex.toString());
                        type.append('B');
                        break;
                    default:
                        String text = cursor.getString(i);
                        if (text != null && text.length() > MAX_CELL) text = text.substring(0, MAX_CELL) + "…";
                        row.put(text);
                        type.append('S');
                }
            }
            rows.put(row);
            types.put(type.toString());
            count++;
        }
        result.put("rows", rows);
        result.put("types", types);
        result.put("more", !cursor.isAfterLast() && cursor.moveToNext());
    }

    private static JSONObject table(String name, String table, int offset, int limit, String order, boolean desc) throws Exception {
        SQLiteDatabase database = open(name);
        try {
            JSONObject result = new JSONObject();
            String orderBy = order == null || order.isEmpty() ? "" : " ORDER BY " + quote(order) + (desc ? " DESC" : "");
            String tail = " FROM " + quote(table) + orderBy + " LIMIT " + Math.max(1, Math.min(limit, MAX_ROWS))
                    + " OFFSET " + Math.max(0, offset);
            Cursor cursor;
            boolean rowid = true;
            try {
                cursor = database.rawQuery("SELECT rowid AS \"_rowid_\", *" + tail, null);
            } catch (Throwable noRowid) {
                // views and WITHOUT ROWID tables
                rowid = false;
                cursor = database.rawQuery("SELECT *" + tail, null);
            }
            try {
                rows(cursor, result, MAX_ROWS);
            } finally {
                cursor.close();
            }
            result.put("rowid", rowid);
            Cursor count = database.rawQuery("SELECT COUNT(*) FROM " + quote(table), null);
            try {
                if (count.moveToFirst()) result.put("total", count.getLong(0));
            } finally {
                count.close();
            }
            return result;
        } finally {
            database.close();
        }
    }

    private static JSONObject query(String name, String sql) throws Exception {
        if (sql == null || sql.trim().isEmpty()) throw new IllegalArgumentException("Empty query");
        SQLiteDatabase database = open(name);
        try {
            JSONObject result = new JSONObject();
            String first = sql.trim().split("\\s+")[0].toUpperCase(Locale.ROOT);
            boolean read = first.equals("SELECT") || first.equals("PRAGMA") || first.equals("WITH")
                    || first.equals("EXPLAIN") || first.equals("VALUES");
            long started = System.nanoTime();
            if (read) {
                Cursor cursor = database.rawQuery(sql, null);
                try {
                    rows(cursor, result, MAX_ROWS);
                } finally {
                    cursor.close();
                }
            } else {
                database.execSQL(sql);
                Cursor changes = database.rawQuery("SELECT changes()", null);
                try {
                    if (changes.moveToFirst()) result.put("changes", changes.getLong(0));
                } finally {
                    changes.close();
                }
            }
            result.put("ms", (System.nanoTime() - started) / 1000000);
            return result;
        } finally {
            database.close();
        }
    }

    private static JSONObject updateCell(String name, String table, long rowid, String column, String value, boolean isNull)
            throws Exception {
        SQLiteDatabase database = open(name);
        try {
            SQLiteStatement statement = database.compileStatement("UPDATE " + quote(table) + " SET " + quote(column)
                    + "=? WHERE rowid=?");
            try {
                if (isNull || value == null) statement.bindNull(1);
                else statement.bindString(1, value);
                statement.bindLong(2, rowid);
                JSONObject result = new JSONObject();
                result.put("changes", statement.executeUpdateDelete());
                return result;
            } finally {
                statement.close();
            }
        } finally {
            database.close();
        }
    }

    private static JSONObject deleteRow(String name, String table, long rowid) throws Exception {
        SQLiteDatabase database = open(name);
        try {
            SQLiteStatement statement = database.compileStatement("DELETE FROM " + quote(table) + " WHERE rowid=?");
            try {
                statement.bindLong(1, rowid);
                JSONObject result = new JSONObject();
                result.put("changes", statement.executeUpdateDelete());
                return result;
            } finally {
                statement.close();
            }
        } finally {
            database.close();
        }
    }

    // ------------------------------------------------------------------ SharedPreferences

    private static JSONObject prefs() throws Exception {
        File dir = new File(appContext.getApplicationInfo().dataDir, "shared_prefs");
        String[] files = dir.list();
        List<String> names = new ArrayList<String>();
        if (files != null) {
            for (String file : files) if (file.endsWith(".xml")) names.add(file.substring(0, file.length() - 4));
        }
        Collections.sort(names, String.CASE_INSENSITIVE_ORDER);
        JSONArray list = new JSONArray();
        for (String name : names) {
            JSONObject file = new JSONObject();
            file.put("name", name);
            JSONArray entries = new JSONArray();
            Map<String, ?> all = new TreeMap<String, Object>(appContext.getSharedPreferences(name, Context.MODE_PRIVATE).getAll());
            for (Map.Entry<String, ?> entry : all.entrySet()) {
                Object value = entry.getValue();
                JSONArray item = new JSONArray();
                item.put(entry.getKey());
                String type;
                String text;
                if (value instanceof Boolean) {
                    type = "boolean";
                    text = value.toString();
                } else if (value instanceof Integer) {
                    type = "int";
                    text = value.toString();
                } else if (value instanceof Long) {
                    type = "long";
                    text = value.toString();
                } else if (value instanceof Float) {
                    type = "float";
                    text = value.toString();
                } else if (value instanceof Set) {
                    type = "set";
                    JSONArray set = new JSONArray();
                    for (Object element : (Set<?>) value) set.put(String.valueOf(element));
                    text = set.toString();
                } else {
                    type = "string";
                    text = value == null ? "" : value.toString();
                }
                if (text.length() > MAX_CELL * 5) text = text.substring(0, MAX_CELL * 5) + "…";
                item.put(type);
                item.put(text);
                entries.put(item);
            }
            file.put("entries", entries);
            list.put(file);
        }
        JSONObject result = new JSONObject();
        result.put("files", list);
        return result;
    }

    private static JSONObject prefSet(String file, String key, String type, String value) throws Exception {
        if (file == null || key == null || key.isEmpty()) throw new IllegalArgumentException("Missing key");
        SharedPreferences.Editor editor = appContext.getSharedPreferences(file, Context.MODE_PRIVATE).edit();
        if ("boolean".equals(type)) {
            editor.putBoolean(key, Boolean.parseBoolean(value.trim()));
        } else if ("int".equals(type)) {
            editor.putInt(key, Integer.parseInt(value.trim()));
        } else if ("long".equals(type)) {
            editor.putLong(key, Long.parseLong(value.trim()));
        } else if ("float".equals(type)) {
            editor.putFloat(key, Float.parseFloat(value.trim()));
        } else if ("set".equals(type)) {
            JSONArray array = new JSONArray(value);
            Set<String> set = new HashSet<String>();
            for (int i = 0; i < array.length(); i++) set.add(array.getString(i));
            editor.putStringSet(key, set);
        } else {
            editor.putString(key, value);
        }
        if (!editor.commit()) throw new IllegalStateException("Could not save");
        return new JSONObject();
    }

    private static JSONObject prefRemove(String file, String key) throws Exception {
        if (!appContext.getSharedPreferences(file, Context.MODE_PRIVATE).edit().remove(key).commit()) {
            throw new IllegalStateException("Could not save");
        }
        return new JSONObject();
    }

    // ------------------------------------------------------------------ files

    private static List<File> roots() {
        List<File> roots = new ArrayList<File>();
        roots.add(new File(appContext.getApplicationInfo().dataDir));
        File external = appContext.getExternalFilesDir(null);
        if (external != null && external.getParentFile() != null) roots.add(external.getParentFile());
        return roots;
    }

    /** a path inside the app's own folders (nothing else may be read or deleted) */
    private static File checked(String path) throws Exception {
        File file = new File(path).getCanonicalFile();
        for (File root : roots()) {
            String base = root.getCanonicalPath();
            if (file.getPath().equals(base) || file.getPath().startsWith(base + "/")) return file;
        }
        throw new SecurityException("Not in the app's folders: " + path);
    }

    private static JSONObject files(String path) throws Exception {
        JSONObject result = new JSONObject();
        JSONArray list = new JSONArray();
        if (path == null || path.isEmpty()) {
            List<File> roots = roots();
            for (int i = 0; i < roots.size(); i++) list.put(entry(roots.get(i), i == 0 ? "data" : "external"));
            result.put("path", "");
        } else {
            File dir = checked(path);
            File[] children = dir.listFiles();
            if (children != null) {
                Arrays.sort(children, new java.util.Comparator<File>() {
                    @Override
                    public int compare(File a, File b) {
                        if (a.isDirectory() != b.isDirectory()) return a.isDirectory() ? -1 : 1;
                        return a.getName().compareToIgnoreCase(b.getName());
                    }
                });
                for (File child : children) list.put(entry(child, child.getName()));
            }
            result.put("path", dir.getPath());
            boolean isRoot = false;
            for (File root : roots()) if (root.getCanonicalPath().equals(dir.getPath())) isRoot = true;
            result.put("parent", isRoot || dir.getParent() == null ? "" : dir.getParent());
        }
        result.put("files", list);
        return result;
    }

    private static JSONObject entry(File file, String name) throws Exception {
        JSONObject o = new JSONObject();
        o.put("name", name);
        o.put("path", file.getCanonicalPath());
        o.put("dir", file.isDirectory());
        o.put("size", file.isDirectory() ? -1 : file.length());
        o.put("modified", file.lastModified());
        if (file.isDirectory()) {
            String[] children = file.list();
            o.put("children", children == null ? 0 : children.length);
        }
        return o;
    }

    private static void readFile(String path, OutputStream out) throws Exception {
        File file = checked(path);
        if (!file.isFile()) throw new IllegalArgumentException("Not a file");
        if (file.length() > MAX_FILE) throw new IllegalArgumentException("Too big (over 50 MB)");
        InputStream in = new FileInputStream(file);
        try {
            byte[] buffer = new byte[65536];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
        } finally {
            in.close();
        }
    }

    private static JSONObject deleteFile(String path) throws Exception {
        File file = checked(path);
        for (File root : roots()) {
            if (root.getCanonicalPath().equals(file.getPath())) throw new SecurityException("Can't delete a root folder");
        }
        if (!delete(file)) throw new IllegalStateException("Could not delete " + file.getName());
        return new JSONObject();
    }

    private static boolean delete(File file) {
        File[] children = file.isDirectory() ? file.listFiles() : null;
        if (children != null) for (File child : children) delete(child);
        return file.delete();
    }

    // ------------------------------------------------------------------ network (called by SketchNetworkInterceptor)

    private static final List<Call> CALLS = new ArrayList<Call>();
    private static long nextId = 1;
    private static long version;

    private static final class Call {
        long id;
        long start;
        long startNanos;
        String method;
        String url;
        String requestHeaders;
        String requestBody;
        String requestType;
        long requestSize = -1;
        int code = -1;
        String message;
        String protocol;
        String responseHeaders;
        String responseBody;
        String responseType;
        long responseSize = -1;
        boolean truncated;
        long duration = -1;
        String error;
        boolean done;

        JSONObject summary() throws Exception {
            JSONObject o = new JSONObject();
            o.put("id", id);
            o.put("start", start);
            o.put("method", method);
            o.put("url", url);
            o.put("code", code);
            o.put("duration", duration);
            o.put("requestSize", requestSize);
            o.put("responseSize", responseSize);
            o.put("type", responseType == null ? "" : responseType);
            o.put("error", error == null ? "" : error);
            o.put("done", done);
            return o;
        }

        JSONObject detail() throws Exception {
            JSONObject o = summary();
            o.put("message", message == null ? "" : message);
            o.put("protocol", protocol == null ? "" : protocol);
            o.put("requestHeaders", requestHeaders == null ? "" : requestHeaders);
            o.put("requestBody", requestBody == null ? JSONObject.NULL : requestBody);
            o.put("requestType", requestType == null ? "" : requestType);
            o.put("responseHeaders", responseHeaders == null ? "" : responseHeaders);
            o.put("responseBody", responseBody == null ? JSONObject.NULL : responseBody);
            o.put("truncated", truncated);
            return o;
        }
    }

    /** A request starts; returns what to pass to {@link #end} / {@link #fail}. */
    public static Object begin(String method, String url, String headers, String body, String contentType, long size) {
        Call call = new Call();
        call.start = System.currentTimeMillis();
        call.startNanos = System.nanoTime();
        call.method = method;
        call.url = url;
        call.requestHeaders = headers;
        call.requestBody = body;
        call.requestType = contentType;
        call.requestSize = size;
        synchronized (CALLS) {
            call.id = nextId++;
            CALLS.add(call);
            while (CALLS.size() > MAX_CALLS) CALLS.remove(0);
            version++;
        }
        return call;
    }

    public static void end(Object handle, int code, String message, String protocol, String headers, String body,
                           String contentType, long size, boolean truncated) {
        if (!(handle instanceof Call)) return;
        Call call = (Call) handle;
        synchronized (CALLS) {
            call.code = code;
            call.message = message;
            call.protocol = protocol;
            call.responseHeaders = headers;
            call.responseBody = body;
            call.responseType = contentType;
            call.responseSize = size;
            call.truncated = truncated;
            call.duration = (System.nanoTime() - call.startNanos) / 1000000;
            call.done = true;
            version++;
        }
    }

    public static void fail(Object handle, String error) {
        if (!(handle instanceof Call)) return;
        Call call = (Call) handle;
        synchronized (CALLS) {
            call.error = error;
            call.duration = (System.nanoTime() - call.startNanos) / 1000000;
            call.done = true;
            version++;
        }
    }

    private static JSONObject calls(long known) throws Exception {
        JSONObject result = new JSONObject();
        synchronized (CALLS) {
            result.put("version", version);
            if (known == version) {
                result.put("unchanged", true);
                return result;
            }
            JSONArray list = new JSONArray();
            for (int i = CALLS.size() - 1; i >= 0; i--) list.put(CALLS.get(i).summary());
            result.put("calls", list);
        }
        return result;
    }

    private static JSONObject callDetail(long id) throws Exception {
        synchronized (CALLS) {
            for (Call call : CALLS) if (call.id == id) return call.detail();
        }
        throw new IllegalArgumentException("The request is no longer kept");
    }

    // ------------------------------------------------------------------ unused ContentProvider API

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs, String sortOrder) {
        return null;
    }

    @Override
    public String getType(Uri uri) {
        return null;
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        return null;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        return 0;
    }
}
