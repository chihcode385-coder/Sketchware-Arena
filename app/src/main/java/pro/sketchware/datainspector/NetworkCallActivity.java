package pro.sketchware.datainspector;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.format.DateFormat;
import android.text.format.Formatter;
import android.text.style.StyleSpan;
import android.util.TypedValue;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.tabs.TabLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLDecoder;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/** One network request of the app: overview, request (headers, body) and response (headers, body). */
public class NetworkCallActivity extends AppCompatActivity {

    private static final String EXTRA_PACKAGE = "package";
    private static final String EXTRA_ID = "id";
    private static final int MENU_CURL = 1;
    private static final int MENU_COPY_BODY = 2;
    private static final int MENU_SHARE = 3;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String packageName;
    private long id;
    private boolean destroyed;
    private MaterialToolbar toolbar;
    private LinearProgressIndicator progress;
    private TabLayout tabs;
    private TextView text;
    @Nullable
    private JSONObject call;

    public static Intent intent(Context context, String packageName, long id) {
        return new Intent(context, NetworkCallActivity.class).putExtra(EXTRA_PACKAGE, packageName).putExtra(EXTRA_ID, id);
    }

    private int dp(float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, getResources().getDisplayMetrics());
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        packageName = getIntent().getStringExtra(EXTRA_PACKAGE);
        id = getIntent().getLongExtra(EXTRA_ID, -1);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.data_request);
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar);
        setSupportActionBar(toolbar);
        progress = new LinearProgressIndicator(this);
        progress.setIndeterminate(true);
        root.addView(progress);
        tabs = new TabLayout(this);
        tabs.addTab(tabs.newTab().setText(R.string.data_overview));
        tabs.addTab(tabs.newTab().setText(R.string.data_request));
        tabs.addTab(tabs.newTab().setText(R.string.data_response));
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                render();
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
            }
        });
        root.addView(tabs);
        ScrollView scroll = new ScrollView(this);
        text = new TextView(this);
        text.setTextIsSelectable(true);
        text.setTextSize(13);
        text.setPadding(dp(16), dp(12), dp(16), dp(24));
        scroll.addView(text);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        setContentView(root);
        load();
    }

    @Override
    protected void onDestroy() {
        destroyed = true;
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void load() {
        Bundle extras = new Bundle();
        extras.putLong("id", id);
        DataInspector.request(this, packageName, "net_detail", extras, 10000, (code, json, error) -> {
            if (destroyed) return;
            progress.setVisibility(View.GONE);
            if (json == null) {
                text.setText(getString(R.string.data_error, error));
                return;
            }
            try {
                call = new JSONObject(json);
                toolbar.setTitle(call.optString("method") + "  " + (call.optBoolean("done") ? call.optInt("code") : "…"));
                toolbar.setSubtitle(call.optString("url"));
                render();
                // still waiting for the answer
                if (!call.optBoolean("done")) handler.postDelayed(this::load, 1000);
            } catch (Exception e) {
                text.setText(getString(R.string.data_error, String.valueOf(e)));
            }
        });
    }

    private static void section(SpannableStringBuilder out, String title) {
        if (out.length() > 0) out.append("\n\n");
        int start = out.length();
        out.append(title);
        out.setSpan(new StyleSpan(Typeface.BOLD), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.append('\n');
    }

    private static void line(SpannableStringBuilder out, String name, String value) {
        int start = out.length();
        out.append(name).append(": ");
        out.setSpan(new StyleSpan(Typeface.BOLD), start, out.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        out.append(value).append('\n');
    }

    private String size(long bytes) {
        return bytes < 0 ? "?" : Formatter.formatShortFileSize(this, bytes);
    }

    private void render() {
        JSONObject c = call;
        if (c == null) return;
        SpannableStringBuilder out = new SpannableStringBuilder();
        int tab = Math.max(0, tabs.getSelectedTabPosition());
        text.setTypeface(tab == 0 ? Typeface.DEFAULT : Typeface.MONOSPACE);
        if (tab == 0) {
            line(out, "URL", c.optString("url"));
            line(out, getString(R.string.data_method), c.optString("method"));
            String error = c.optString("error");
            if (!error.isEmpty()) {
                line(out, getString(R.string.data_failed), error);
            } else if (c.optBoolean("done")) {
                line(out, getString(R.string.data_status), c.optInt("code") + " " + c.optString("message"));
                line(out, getString(R.string.data_protocol), c.optString("protocol"));
            } else {
                line(out, getString(R.string.data_status), "…");
            }
            line(out, getString(R.string.data_started), DateFormat.format("yyyy-MM-dd HH:mm:ss", c.optLong("start")).toString());
            if (c.optLong("duration", -1) >= 0) line(out, getString(R.string.data_duration), c.optLong("duration") + " ms");
            line(out, getString(R.string.data_request_size), size(c.optLong("requestSize", -1)));
            line(out, getString(R.string.data_response_size), size(c.optLong("responseSize", -1)));
            if (!c.optString("type").isEmpty()) line(out, "Content-Type", c.optString("type"));
            Uri parsed = Uri.parse(c.optString("url"));
            if (!parsed.getQueryParameterNames().isEmpty()) {
                section(out, getString(R.string.data_query_params));
                for (String name : parsed.getQueryParameterNames()) {
                    for (String value : parsed.getQueryParameters(name)) line(out, name, value);
                }
            }
        } else if (tab == 1) {
            section(out, getString(R.string.data_headers));
            String headers = c.optString("requestHeaders");
            out.append(headers.isEmpty() ? "—\n" : headers);
            section(out, getString(R.string.data_body) + (c.optString("requestType").isEmpty() ? "" : "  (" + c.optString("requestType") + ")"));
            out.append(c.isNull("requestBody") ? "—" : pretty(c.optString("requestBody"), c.optString("requestType")));
        } else {
            section(out, getString(R.string.data_headers));
            String headers = c.optString("responseHeaders");
            out.append(headers.isEmpty() ? "—\n" : headers);
            section(out, getString(R.string.data_body) + (c.optString("type").isEmpty() ? "" : "  (" + c.optString("type") + ")"));
            out.append(c.isNull("responseBody") ? "—" : pretty(c.optString("responseBody"), c.optString("type")));
            if (c.optBoolean("truncated")) out.append("\n\n").append(getString(R.string.data_truncated));
        }
        text.setText(out);
    }

    /** JSON indented, form bodies one field per line; anything else as it is. */
    static String pretty(String body, @Nullable String type) {
        String trimmed = body.trim();
        try {
            if (trimmed.startsWith("{")) return new JSONObject(trimmed).toString(2);
            if (trimmed.startsWith("[")) return new JSONArray(trimmed).toString(2);
        } catch (Exception ignored) {
        }
        if (type != null && type.contains("x-www-form-urlencoded")) {
            StringBuilder out = new StringBuilder();
            for (String pair : trimmed.split("&")) {
                int equals = pair.indexOf('=');
                try {
                    String name = URLDecoder.decode(equals < 0 ? pair : pair.substring(0, equals), "UTF-8");
                    String value = equals < 0 ? "" : URLDecoder.decode(pair.substring(equals + 1), "UTF-8");
                    out.append(name).append(" = ").append(value).append('\n');
                } catch (Exception e) {
                    out.append(pair).append('\n');
                }
            }
            return out.toString();
        }
        return body;
    }

    // ------------------------------------------------------------------ menu

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        menu.add(Menu.NONE, MENU_CURL, Menu.NONE, R.string.data_copy_curl);
        menu.add(Menu.NONE, MENU_COPY_BODY, Menu.NONE, R.string.data_copy_body);
        menu.add(Menu.NONE, MENU_SHARE, Menu.NONE, R.string.data_share).setIcon(R.drawable.ic_mtrl_share)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        return true;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        JSONObject c = call;
        if (c == null) return super.onOptionsItemSelected(item);
        switch (item.getItemId()) {
            case MENU_CURL -> {
                copy(curl(c));
                return true;
            }
            case MENU_COPY_BODY -> {
                copy(c.isNull("responseBody") ? "" : c.optString("responseBody"));
                return true;
            }
            case MENU_SHARE -> {
                String all = c.optString("method") + " " + c.optString("url") + "\n\n" + c.optString("requestHeaders")
                        + (c.isNull("requestBody") ? "" : "\n" + c.optString("requestBody")) + "\n\n"
                        + c.optInt("code") + " " + c.optString("message") + "\n" + c.optString("responseHeaders")
                        + (c.isNull("responseBody") ? "" : "\n" + c.optString("responseBody"));
                Intent send = new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, all);
                startActivity(Intent.createChooser(send, getString(R.string.data_share)));
                return true;
            }
        }
        return super.onOptionsItemSelected(item);
    }

    static String curl(JSONObject c) {
        StringBuilder out = new StringBuilder("curl");
        String method = c.optString("method");
        if (!method.equals("GET")) out.append(" -X ").append(method);
        out.append(" ").append(shell(c.optString("url")));
        for (String header : c.optString("requestHeaders").split("\n")) {
            if (!header.trim().isEmpty()) out.append(" \\\n  -H ").append(shell(header.trim()));
        }
        if (!c.isNull("requestBody") && !c.optString("requestBody").startsWith("(")) {
            if (!c.optString("requestType").isEmpty() && !c.optString("requestHeaders").toLowerCase().contains("content-type")) {
                out.append(" \\\n  -H ").append(shell("Content-Type: " + c.optString("requestType")));
            }
            out.append(" \\\n  --data-raw ").append(shell(c.optString("requestBody")));
        }
        return out.toString();
    }

    private static String shell(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private void copy(String value) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        clipboard.setPrimaryClip(ClipData.newPlainText("request", value));
        SketchwareUtil.toast(getString(R.string.data_copied));
    }
}
