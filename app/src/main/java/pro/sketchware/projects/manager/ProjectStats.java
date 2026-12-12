package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/** Statistics of one project: screens, views, blocks, code lines, libraries, APK, builds, time spent. */
public final class ProjectStats {

    public int screens, customViews, views, blocks, events, moreBlocks, variables, components, sourceBlocks;
    public int images, sounds, fonts;
    public long javaLines, xmlLines, dartLines, generatedLines;
    public int javaFiles;
    public final List<String> libraries = new ArrayList<>();
    public long apkSize, apkTime, projectSize;

    private ProjectStats() {
    }

    /** Background thread. */
    public static ProjectStats compute(String scId) {
        ProjectStats s = new ProjectStats();
        Map<String, List<String>> file = ProjectFiles.sections(ProjectFiles.readData(scId, "file"));
        s.screens = size(file.get("activity"));
        s.customViews = size(file.get("customview"));
        for (List<String> lines : ProjectFiles.sections(ProjectFiles.readData(scId, "view")).values()) s.views += lines.size();
        for (Map.Entry<String, List<String>> e : ProjectFiles.sections(ProjectFiles.readData(scId, "logic")).entrySet()) {
            String k = e.getKey();
            int n = e.getValue().size();
            if (k.endsWith("_var") || k.endsWith("_list")) s.variables += n;
            else if (k.endsWith("_func")) s.moreBlocks += n;
            else if (k.endsWith("_components")) s.components += n;
            else if (k.endsWith("_events")) s.events += n;
            else {
                s.blocks += n;
                for (String line : e.getValue()) if (line.contains("\"opCode\":\"addSourceDirectly\"")) s.sourceBlocks++;
            }
        }
        Map<String, List<String>> res = ProjectFiles.sections(ProjectFiles.readData(scId, "resource"));
        s.images = size(res.get("images"));
        s.sounds = size(res.get("sounds"));
        s.fonts = size(res.get("fonts"));

        for (Map.Entry<String, List<String>> e : ProjectFiles.sections(ProjectFiles.readData(scId, "library")).entrySet()) {
            for (String line : e.getValue()) {
                try {
                    JSONObject o = new JSONObject(line);
                    if ("Y".equals(o.optString("useYn"))) s.libraries.add(libraryName(e.getKey()));
                } catch (Exception ignored) {
                }
            }
        }
        File localLibs = new File(ProjectFiles.dataDir(scId), "local_library");
        if (localLibs.isFile()) {
            try {
                JSONArray array = new JSONArray(ProjectFiles.readText(localLibs));
                for (int i = 0; i < array.length(); i++) {
                    JSONObject o = array.optJSONObject(i);
                    if (o != null) s.libraries.add(o.optString("name", "?"));
                }
            } catch (Exception ignored) {
            }
        }

        File files = new File(ProjectFiles.dataDir(scId), "files");
        long[] java = countLines(new File(files, "java"), new String[]{".java", ".kt"});
        s.javaFiles = (int) java[1];
        s.javaLines = java[0];
        s.xmlLines = countLines(new File(files, "resource"), new String[]{".xml"})[0];
        s.dartLines = countLines(new File(a.a.a.wq.d(scId) + "-flutter", "lib"), new String[]{".dart"})[0];
        s.generatedLines = countLines(new File(a.a.a.wq.d(scId), "app/src/main/java"), new String[]{".java", ".kt"})[0];

        File apk = ProjectFiles.debugApk(scId);
        if (apk != null) {
            s.apkSize = apk.length();
            s.apkTime = apk.lastModified();
        }
        for (File f : ProjectFiles.folders(scId).values()) s.projectSize += ProjectFiles.size(f);
        return s;
    }

    private static String libraryName(String section) {
        switch (section) {
            case "compat":
                return "AppCompat & Material";
            case "firebaseDB":
                return "Firebase";
            case "admob":
                return "AdMob";
            case "googleMap":
                return "Google Maps";
            default:
                return section;
        }
    }

    private static int size(List<String> list) {
        return list == null ? 0 : list.size();
    }

    /** {lines, files} */
    private static long[] countLines(File dir, String[] extensions) {
        long[] result = new long[2];
        count(dir, extensions, result, 0);
        return result;
    }

    private static void count(File f, String[] extensions, long[] result, int depth) {
        if (!f.exists() || depth > 20) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) count(c, extensions, result, depth + 1);
            return;
        }
        for (String ext : extensions) {
            if (f.getName().endsWith(ext)) {
                result[1]++;
                String text = ProjectFiles.readText(f);
                if (!text.isEmpty()) {
                    int lines = 1;
                    for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') lines++;
                    result[0] += lines;
                }
                return;
            }
        }
    }

    /** label → value, in display order. */
    public LinkedHashMap<String, String> rows(Context c, String scId) {
        LinkedHashMap<String, String> m = new LinkedHashMap<>();
        m.put(c.getString(R.string.pm_stats_screens), screens + (customViews > 0 ? " + " + c.getString(R.string.pm_stats_custom_views, customViews) : ""));
        m.put(c.getString(R.string.pm_stats_views), String.valueOf(views));
        m.put(c.getString(R.string.pm_stats_blocks), blocks + (sourceBlocks > 0 ? " (" + c.getString(R.string.pm_stats_source_blocks, sourceBlocks) + ")" : ""));
        m.put(c.getString(R.string.pm_stats_events), String.valueOf(events));
        m.put(c.getString(R.string.pm_stats_more_blocks), String.valueOf(moreBlocks));
        m.put(c.getString(R.string.pm_stats_variables), String.valueOf(variables));
        m.put(c.getString(R.string.pm_stats_components), String.valueOf(components));
        m.put(c.getString(R.string.pm_stats_code_lines), c.getString(R.string.pm_stats_code_lines_value, javaLines, javaFiles, xmlLines)
                + (dartLines > 0 ? " · Dart " + dartLines : ""));
        if (generatedLines > 0) m.put(c.getString(R.string.pm_stats_generated_lines), String.valueOf(generatedLines));
        m.put(c.getString(R.string.pm_stats_resources), c.getString(R.string.pm_stats_resources_value, images, sounds, fonts));
        m.put(c.getString(R.string.pm_stats_libraries), libraries.isEmpty() ? "—" : android.text.TextUtils.join(", ", libraries));
        m.put(c.getString(R.string.pm_stats_apk), apkSize > 0 ? ProjectFiles.formatSize(apkSize) + " · " + PmUi.ago(c, apkTime) : "—");
        long lastBuilt = ProjectMeta.getLong(scId, "lastBuilt");
        m.put(c.getString(R.string.pm_stats_last_build), lastBuilt == 0 ? "—"
                : (ProjectMeta.getBool(scId, "lastBuildOk") ? "✅ " : "❌ ") + PmUi.ago(c, lastBuilt));
        m.put(c.getString(R.string.pm_stats_builds), c.getString(R.string.pm_stats_builds_value,
                ProjectMeta.getLong(scId, "buildsOk"), ProjectMeta.getLong(scId, "buildsFailed")));
        m.put(c.getString(R.string.pm_stats_time_spent), PmUi.duration(c, ProjectMeta.getLong(scId, "timeSpent")));
        m.put(c.getString(R.string.pm_stats_last_opened), PmUi.ago(c, ProjectMeta.getLong(scId, "lastOpened")));
        m.put(c.getString(R.string.pm_stats_size), ProjectFiles.formatSize(projectSize));
        return m;
    }

    public static void show(Activity activity, String scId, String name) {
        PmUi.background(activity, activity.getString(R.string.pm_stats_computing), () -> compute(scId), stats -> {
            LinkedHashMap<String, String> rows = stats.rows(activity, scId);
            LinearLayout box = PmUi.vertical(activity, 24);
            StringBuilder plain = new StringBuilder(name).append('\n');
            for (Map.Entry<String, String> e : rows.entrySet()) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.HORIZONTAL);
                row.setPadding(0, PmUi.dp(activity, 6), 0, PmUi.dp(activity, 6));
                TextView k = PmUi.secondary(activity, e.getKey());
                row.addView(k, new LinearLayout.LayoutParams(0, -2, 1f));
                TextView v = PmUi.text(activity, e.getValue(), 14, true);
                v.setGravity(Gravity.END);
                row.addView(v, new LinearLayout.LayoutParams(0, -2, 1.3f));
                box.addView(row);
                plain.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
            }
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(activity.getString(R.string.pm_stats_title, name))
                    .setIcon(R.drawable.ic_mtrl_numbers)
                    .setView(PmUi.scroll(box))
                    .setPositiveButton(R.string.common_word_ok, null)
                    .setNeutralButton(R.string.pm_copy, (d, w) -> {
                        ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE))
                                .setPrimaryClip(ClipData.newPlainText("stats", plain.toString()));
                        SketchwareUtil.toast(activity.getString(R.string.pm_copied));
                    })
                    .show();
        });
    }
}
