package pro.sketchware.projects.manager;

import android.app.Activity;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import a.a.a.MapUtils;
import a.a.a.lC;
import pro.sketchware.R;

/**
 * Search inside every project: screen names, layouts (view ids and texts), blocks, More Blocks, variables, images,
 * strings and the custom Java / Kotlin / XML files.
 */
public final class ProjectContentSearch {

    private static final int MAX_RESULTS = 300;
    private static final int MAX_PER_PROJECT = 40;

    private ProjectContentSearch() {
    }

    public static final class Result {
        public final String scId, projectName, where, line;

        Result(String scId, String projectName, String where, String line) {
            this.scId = scId;
            this.projectName = projectName;
            this.where = where;
            this.line = line;
        }
    }

    public interface Open {
        void open(String scId);
    }

    /** Background thread. */
    public static List<Result> search(String query, AtomicInteger generation, int myGeneration) {
        List<Result> results = new ArrayList<>();
        String q = query.toLowerCase(Locale.ROOT);
        for (HashMap<String, Object> project : lC.a()) {
            if (generation.get() != myGeneration || results.size() >= MAX_RESULTS) break;
            String scId = MapUtils.c(project, "sc_id");
            String name = MapUtils.c(project, "my_ws_name");
            int before = results.size();
            for (String file : new String[]{"file", "view", "logic", "resource"}) {
                for (Map.Entry<String, List<String>> e : ProjectFiles.sections(ProjectFiles.readData(scId, file)).entrySet()) {
                    for (String line : e.getValue()) {
                        if (line.toLowerCase(Locale.ROOT).contains(q)) {
                            results.add(new Result(scId, name, where(file, e.getKey()), snippet(line, q)));
                            if (results.size() - before >= MAX_PER_PROJECT) break;
                        }
                    }
                    if (results.size() - before >= MAX_PER_PROJECT) break;
                }
            }
            File files = new File(ProjectFiles.dataDir(scId), "files");
            searchFiles(files, files, q, scId, name, results, before, 0);
            File flutterLib = new File(a.a.a.wq.d(scId) + "-flutter", "lib");
            searchFiles(flutterLib, flutterLib.getParentFile(), q, scId, name, results, before, 0);
        }
        return results;
    }

    private static void searchFiles(File f, File root, String q, String scId, String name, List<Result> results, int before, int depth) {
        if (!f.exists() || depth > 12 || results.size() - before >= MAX_PER_PROJECT) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) searchFiles(c, root, q, scId, name, results, before, depth + 1);
            return;
        }
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (!(n.endsWith(".java") || n.endsWith(".kt") || n.endsWith(".xml") || n.endsWith(".dart") || n.endsWith(".json")
                || n.endsWith(".txt") || n.endsWith(".html") || n.endsWith(".js") || n.endsWith(".css")) || f.length() > 1_500_000) {
            return;
        }
        String[] lines = ProjectFiles.readText(f).split("\n");
        String rel = f.getAbsolutePath().substring(root.getAbsolutePath().length() + 1);
        for (int i = 0; i < lines.length; i++) {
            if (lines[i].toLowerCase(Locale.ROOT).contains(q)) {
                results.add(new Result(scId, name, rel + ":" + (i + 1), lines[i].trim()));
                if (results.size() - before >= MAX_PER_PROJECT) return;
            }
        }
    }

    private static String where(String file, String section) {
        switch (file) {
            case "logic": {
                int i = section.indexOf(".java_");
                if (i < 0) return "🧩 " + section;
                String screen = section.substring(0, i);
                String rest = section.substring(i + 6);
                return "🧩 " + screen + " › " + rest.replace("_moreBlock", " (More Block)");
            }
            case "view":
                return "📐 " + section;
            case "file":
                return "📄 " + section;
            default:
                return "🖼 " + section;
        }
    }

    private static String snippet(String line, String q) {
        String text = line.replace("\\n", " ").replace("\\\"", "\"");
        int i = text.toLowerCase(Locale.ROOT).indexOf(q);
        if (i < 0) return text.length() > 120 ? text.substring(0, 120) + "…" : text;
        int start = Math.max(0, i - 50);
        int end = Math.min(text.length(), i + q.length() + 70);
        return (start > 0 ? "…" : "") + text.substring(start, end) + (end < text.length() ? "…" : "");
    }

    // ------------------------------------------------------------------ UI

    public static void show(Activity activity, Open open) {
        LinearLayout box = PmUi.vertical(activity, 20);
        LinearLayout searchRow = new LinearLayout(activity);
        searchRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextInputLayout input = PmUi.input(activity, activity.getString(R.string.pm_search_inside_hint), null, false);
        input.getEditText().setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchRow.addView(input, new LinearLayout.LayoutParams(0, -2, 1f));
        MaterialButton go = new MaterialButton(activity);
        go.setText(R.string.search_menu_title);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginStart(PmUi.dp(activity, 8));
        searchRow.addView(go, lp);
        box.addView(searchRow);
        LinearProgressIndicator progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        progress.setVisibility(View.GONE);
        box.addView(progress);
        TextView summary = PmUi.secondary(activity, activity.getString(R.string.pm_search_inside_description));
        summary.setPadding(0, PmUi.dp(activity, 8), 0, PmUi.dp(activity, 8));
        box.addView(summary);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);

        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_search_inside)
                .setIcon(R.drawable.ic_mtrl_search)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.common_word_close, null)
                .show();
        AtomicInteger generation = new AtomicInteger();
        Runnable run = () -> {
            String q = PmUi.value(input);
            if (q.length() < 2) {
                input.setError(activity.getString(R.string.pm_search_inside_short));
                return;
            }
            input.setError(null);
            int my = generation.incrementAndGet();
            progress.setVisibility(View.VISIBLE);
            list.removeAllViews();
            summary.setText(R.string.pm_search_inside_running);
            PmUi.EXECUTOR.execute(() -> {
                List<Result> results = search(q, generation, my);
                activity.runOnUiThread(() -> {
                    if (generation.get() != my || !dialog.isShowing()) return;
                    progress.setVisibility(View.GONE);
                    summary.setText(activity.getString(R.string.pm_search_inside_count, results.size()));
                    String lastProject = null;
                    int highlight = (PmUi.attrColor(activity, androidx.appcompat.R.attr.colorPrimary) & 0x00FFFFFF) | 0x55000000;
                    for (Result r : results) {
                        if (!r.scId.equals(lastProject)) {
                            lastProject = r.scId;
                            TextView h = PmUi.header(activity, r.projectName + " (" + r.scId + ")");
                            h.setOnClickListener(v -> {
                                dialog.dismiss();
                                open.open(r.scId);
                            });
                            list.addView(h);
                        }
                        LinearLayout item = new LinearLayout(activity);
                        item.setOrientation(LinearLayout.VERTICAL);
                        item.setPadding(PmUi.dp(activity, 8), PmUi.dp(activity, 6), PmUi.dp(activity, 8), PmUi.dp(activity, 6));
                        item.setBackgroundResource(R.drawable.project_item_shape_alone);
                        item.addView(PmUi.text(activity, r.where, 13, true));
                        SpannableStringBuilder sb = new SpannableStringBuilder(r.line);
                        int i = r.line.toLowerCase(Locale.ROOT).indexOf(q.toLowerCase(Locale.ROOT));
                        if (i >= 0) sb.setSpan(new BackgroundColorSpan(highlight), i, i + q.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        TextView line = PmUi.secondary(activity, sb);
                        line.setTypeface(android.graphics.Typeface.MONOSPACE);
                        line.setTextSize(12);
                        item.addView(line);
                        item.setOnClickListener(v -> {
                            dialog.dismiss();
                            open.open(r.scId);
                        });
                        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
                        p.bottomMargin = PmUi.dp(activity, 4);
                        list.addView(item, p);
                    }
                });
            });
        };
        go.setOnClickListener(v -> run.run());
        input.getEditText().setOnEditorActionListener((v, actionId, event) -> {
            run.run();
            return true;
        });
    }
}
