package pro.sketchware.ai;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import pro.sketchware.R;

/**
 * Sketchware Arena: the model picker of the AI settings (AI Assistant and AI Agent). Every model gets a dot: green =
 * it answered a tiny test request, red = it failed (the error is shown under it), grey = not tested yet, amber =
 * testing. Results are remembered for a day per provider / server / key.
 */
public final class ModelPicker {

    private static final String PREFS = "ai_model_status";
    private static final long CACHE_MS = 24L * 60 * 60 * 1000;
    /** Short lists are tested when the picker opens; long ones with "Test all" (each test is a request). */
    private static final int AUTO_TEST_LIMIT = 30;

    private static final int UNKNOWN = 0;
    private static final int TESTING = 1;
    private static final int OK = 2;
    private static final int FAILED = 3;

    private static final class Item {
        final String model;
        int state = UNKNOWN;
        String detail = "";

        Item(String model) {
            this.model = model;
        }
    }

    private ModelPicker() {
    }

    private static int dp(Context c, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics());
    }

    private static int attr(Context c, int attr) {
        TypedValue tv = new TypedValue();
        c.getTheme().resolveAttribute(attr, tv, true);
        return tv.resourceId != 0 ? c.getColor(tv.resourceId) : tv.data;
    }

    /** Key of the results: the provider, the server and a hash of the key (not the key itself). */
    private static String scope(AiClient probe) {
        String key = probe.apiKey == null ? "" : probe.apiKey;
        return probe.provider.name() + "|" + (probe.baseUrl == null ? "" : probe.baseUrl.trim()) + "|" + Integer.toHexString(key.hashCode());
    }

    private static boolean testable(AiClient probe) {
        return probe.provider != AiClient.Provider.OFFLINE && probe.provider != AiClient.Provider.MANUS;
    }

    public static void show(@NonNull Activity activity, @NonNull AiClient probe, @NonNull List<String> models,
                            @Nullable String current, @NonNull Consumer<String> onPick) {
        Handler main = new Handler(Looper.getMainLooper());
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String scope = scope(probe);
        List<Item> all = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (String m : models) {
            Item item = new Item(m);
            try {
                String saved = prefs.getString(scope + "|" + m, null);
                if (saved != null) {
                    JSONObject o = new JSONObject(saved);
                    if (now - o.optLong("time") < CACHE_MS) {
                        item.state = o.optBoolean("ok") ? OK : FAILED;
                        item.detail = o.optString("detail");
                    }
                }
            } catch (Exception ignored) {
            }
            all.add(item);
        }
        List<Item> shown = new ArrayList<>(all);
        boolean canTest = testable(probe);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 16), dp(activity, 4), dp(activity, 16), 0);
        TextView summary = new TextView(activity);
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        summary.setAlpha(0.8f);
        box.addView(summary);
        EditText filter = new EditText(activity);
        filter.setHint(R.string.ai_models_filter);
        filter.setSingleLine(true);
        if (models.size() > 8) box.addView(filter);
        ListView list = new ListView(activity);
        list.setDivider(null);
        box.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 380)));

        int green = 0xFF2E7D32;
        int red = 0xFFC62828;
        int amber = 0xFFF9A825;
        int grey = 0xFF9E9E9E;
        BaseAdapter adapter = new BaseAdapter() {
            @Override
            public int getCount() {
                return shown.size();
            }

            @Override
            public Object getItem(int position) {
                return shown.get(position);
            }

            @Override
            public long getItemId(int position) {
                return position;
            }

            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                LinearLayout row;
                if (convertView instanceof LinearLayout l) {
                    row = l;
                } else {
                    row = new LinearLayout(activity);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setMinimumHeight(dp(activity, 52));
                    row.setPadding(dp(activity, 4), dp(activity, 6), dp(activity, 4), dp(activity, 6));
                    View dot = new View(activity);
                    LinearLayout.LayoutParams dp = new LinearLayout.LayoutParams(dp(activity, 12), dp(activity, 12));
                    dp.setMarginEnd(dp(activity, 14));
                    row.addView(dot, dp);
                    LinearLayout texts = new LinearLayout(activity);
                    texts.setOrientation(LinearLayout.VERTICAL);
                    TextView name = new TextView(activity);
                    name.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
                    texts.addView(name);
                    TextView detail = new TextView(activity);
                    detail.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                    detail.setAlpha(0.7f);
                    detail.setMaxLines(2);
                    texts.addView(detail);
                    row.addView(texts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
                }
                Item item = shown.get(position);
                View dot = row.getChildAt(0);
                GradientDrawable circle = new GradientDrawable();
                circle.setShape(GradientDrawable.OVAL);
                circle.setColor(switch (item.state) {
                    case OK -> green;
                    case FAILED -> red;
                    case TESTING -> amber;
                    default -> grey;
                });
                dot.setBackground(circle);
                LinearLayout texts = (LinearLayout) row.getChildAt(1);
                TextView name = (TextView) texts.getChildAt(0);
                TextView detail = (TextView) texts.getChildAt(1);
                // Sketchware Arena: 🖼 = reads images (pictures in the AI Agent)
                name.setText(Boolean.TRUE.equals(AiClient.readsImages(probe.provider, item.model)) ? item.model + "  🖼" : item.model);
                name.setTypeface(item.model.equals(current) ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
                String d = switch (item.state) {
                    case OK -> activity.getString(R.string.ai_models_works);
                    case FAILED -> item.detail.isEmpty() ? activity.getString(R.string.ai_models_failed) : item.detail;
                    case TESTING -> activity.getString(R.string.ai_models_testing);
                    default -> canTest ? activity.getString(R.string.ai_models_not_tested) : "";
                };
                if (item.model.equals(current)) d = activity.getString(R.string.ai_models_current) + (d.isEmpty() ? "" : " · " + d);
                detail.setText(d);
                detail.setVisibility(d.isEmpty() ? View.GONE : View.VISIBLE);
                detail.setTextColor(item.state == FAILED ? red : attr(activity, com.google.android.material.R.attr.colorOnSurfaceVariant));
                return row;
            }
        };
        list.setAdapter(adapter);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        boolean[] closed = new boolean[1];
        Runnable updateSummary = () -> {
            int ok = 0, failed = 0, testing = 0;
            for (Item i : all) {
                if (i.state == OK) ok++;
                else if (i.state == FAILED) failed++;
                else if (i.state == TESTING) testing++;
            }
            summary.setText(canTest ? activity.getString(R.string.ai_models_summary, all.size(), ok, failed)
                    + (testing > 0 ? " · " + activity.getString(R.string.ai_models_testing_count, testing) : "")
                    : activity.getString(R.string.ai_models_count, all.size()));
        };
        Consumer<Item> test = item -> {
            if (!canTest || item.state == TESTING) return;
            item.state = TESTING;
            adapter.notifyDataSetChanged();
            updateSummary.run();
            pool.execute(() -> {
                boolean ok;
                String detail;
                try {
                    AiClient client = new AiClient(probe.provider, probe.baseUrl, item.model, probe.apiKey);
                    client.maxTokens = 20;
                    String answer = client.ask(null, "Reply with the single word: OK");
                    ok = answer != null;
                    detail = "";
                } catch (Throwable e) {
                    ok = false;
                    detail = String.valueOf(e.getMessage()).replace('\n', ' ');
                    if (detail.length() > 160) detail = detail.substring(0, 160) + "…";
                }
                boolean works = ok;
                String message = detail;
                try {
                    prefs.edit().putString(scope + "|" + item.model, new JSONObject().put("ok", works).put("detail", message)
                            .put("time", System.currentTimeMillis()).toString()).apply();
                } catch (Exception ignored) {
                }
                main.post(() -> {
                    item.state = works ? OK : FAILED;
                    item.detail = message;
                    if (closed[0]) return;
                    adapter.notifyDataSetChanged();
                    updateSummary.run();
                });
            });
        };
        filter.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                String q = s.toString().trim().toLowerCase(Locale.ROOT);
                shown.clear();
                for (Item i : all) if (q.isEmpty() || i.model.toLowerCase(Locale.ROOT).contains(q)) shown.add(i);
                adapter.notifyDataSetChanged();
            }
        });

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_settings_model)
                .setView(box)
                .setNegativeButton(android.R.string.cancel, null);
        if (canTest) builder.setNeutralButton(R.string.ai_models_test_all, null);
        AlertDialog dialog = builder.create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            onPick.accept(shown.get(position).model);
            dialog.dismiss();
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            Item item = shown.get(position);
            if (item.state == FAILED && !item.detail.isEmpty()) {
                new MaterialAlertDialogBuilder(activity).setTitle(item.model).setMessage(item.detail)
                        .setPositiveButton(R.string.ai_models_retest, (d, w) -> test.accept(item))
                        .setNegativeButton(android.R.string.cancel, null).show();
            } else {
                test.accept(item);
            }
            return true;
        });
        dialog.setOnShowListener(d -> {
            if (canTest) {
                View testAll = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
                testAll.setOnClickListener(v -> {
                    for (Item i : shown) test.accept(i);
                });
            }
        });
        dialog.setOnDismissListener(d -> {
            closed[0] = true;
            pool.shutdownNow();
        });
        updateSummary.run();
        dialog.show();
        if (canTest && models.size() <= AUTO_TEST_LIMIT) {
            for (Item i : all) if (i.state == UNKNOWN) test.accept(i);
        }
    }
}
