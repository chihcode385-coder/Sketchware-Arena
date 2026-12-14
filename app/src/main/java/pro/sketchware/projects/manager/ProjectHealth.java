package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.Intent;
import android.graphics.BitmapFactory;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import a.a.a.MapUtils;
import a.a.a.lC;
import a.a.a.wq;
import mod.hey.studios.project.ProjectSettings;
import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Health check of a project: duplicate package, invalid names, heavy images, missing resources and libraries,
 * outdated settings / libraries, failing builds… with an AI summary of what to fix.
 */
public final class ProjectHealth {

    public static final int ERROR = 2, WARNING = 1, INFO = 0;

    public static final class Issue {
        public final int level;
        public final String text;

        Issue(int level, String text) {
            this.level = level;
            this.text = text;
        }
    }

    private ProjectHealth() {
    }

    /** Background thread. */
    public static List<Issue> check(Activity c, String scId) {
        List<Issue> issues = new ArrayList<>();
        HashMap<String, Object> project = lC.b(scId);
        if (project == null) {
            issues.add(new Issue(ERROR, c.getString(R.string.pm_health_no_project)));
            return issues;
        }
        String pkg = MapUtils.c(project, "my_sc_pkg_name");
        String appName = MapUtils.c(project, "my_app_name");

        // package
        if (!pkg.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")) {
            issues.add(new Issue(ERROR, c.getString(R.string.pm_health_bad_package, pkg)));
        }
        List<String> sameName = new ArrayList<>();
        for (HashMap<String, Object> other : lC.a()) {
            String id = MapUtils.c(other, "sc_id");
            if (!id.equals(scId) && pkg.equals(MapUtils.c(other, "my_sc_pkg_name"))) {
                sameName.add(MapUtils.c(other, "my_ws_name") + " (" + id + ")");
            }
        }
        if (!sameName.isEmpty()) {
            issues.add(new Issue(WARNING, c.getString(R.string.pm_health_duplicate_package, pkg, android.text.TextUtils.join(", ", sameName))));
        }
        if (appName.trim().isEmpty()) issues.add(new Issue(WARNING, c.getString(R.string.pm_health_no_app_name)));
        if (MapUtils.a(project, "custom_icon") && !new File(wq.e() + File.separator + scId, "icon.png").isFile()) {
            issues.add(new Issue(WARNING, c.getString(R.string.pm_health_icon_missing)));
        }

        // resources
        Map<String, List<String>> res = ProjectFiles.sections(ProjectFiles.readData(scId, "resource"));
        Set<String> imageNames = new HashSet<>();
        String[][] types = {{"images", wq.g()}, {"sounds", wq.t()}, {"fonts", wq.d()}};
        for (String[] type : types) {
            List<String> lines = res.get(type[0]);
            if (lines == null) continue;
            for (String line : lines) {
                try {
                    JSONObject o = new JSONObject(line);
                    String full = o.optString("resFullName");
                    if (type[0].equals("images")) imageNames.add(o.optString("resName"));
                    File f = new File(type[1] + File.separator + scId, full);
                    if (!f.isFile()) {
                        issues.add(new Issue(ERROR, c.getString(R.string.pm_health_missing_file, type[0], full)));
                        continue;
                    }
                    if (type[0].equals("images")) checkImage(c, f, issues);
                    else if (f.length() > 3 * 1024 * 1024) {
                        issues.add(new Issue(WARNING, c.getString(R.string.pm_health_heavy_file, full, ProjectFiles.formatSize(f.length()))));
                    }
                } catch (Exception ignored) {
                }
            }
        }
        // images used by views that aren't in the image manager
        String views = ProjectFiles.readData(scId, "view");
        Matcher m = Pattern.compile("\"resName\":\"([^\"]+)\"").matcher(views);
        Set<String> reported = new HashSet<>();
        while (m.find()) {
            String name = m.group(1);
            if (name == null || name.isEmpty() || name.equals("default_image") || name.equals("NONE")
                    || imageNames.contains(name) || !reported.add(name)) continue;
            issues.add(new Issue(ERROR, c.getString(R.string.pm_health_missing_image, name)));
        }
        // custom res images
        File customRes = new File(ProjectFiles.dataDir(scId), "files/resource");
        checkCustomRes(c, customRes, issues, 0);

        // libraries
        File localLibs = new File(ProjectFiles.dataDir(scId), "local_library");
        if (localLibs.isFile()) {
            try {
                JSONArray array = new JSONArray(ProjectFiles.readText(localLibs));
                File libsDir = new File(SketchwarePaths.getRoot(), "libs/local_libs");
                for (int i = 0; i < array.length(); i++) {
                    JSONObject lib = array.optJSONObject(i);
                    if (lib == null) continue;
                    String name = lib.optString("name");
                    if (!new File(libsDir, name).isDirectory()) {
                        issues.add(new Issue(ERROR, c.getString(R.string.pm_health_library_missing, name)));
                    }
                    String lower = name.toLowerCase();
                    if (lower.contains("com.android.support") || lower.startsWith("support-") || lower.contains("appcompat-v7")) {
                        issues.add(new Issue(WARNING, c.getString(R.string.pm_health_library_support, name)));
                    } else {
                        Matcher v = Pattern.compile("[-_ v](\\d+)\\.(\\d+)").matcher(name);
                        if (v.find() && "0".equals(v.group(1))) {
                            issues.add(new Issue(INFO, c.getString(R.string.pm_health_library_old, name)));
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        // settings
        ProjectSettings settings = new ProjectSettings(scId);
        try {
            String target = settings.getValue(ProjectSettings.SETTING_TARGET_SDK_VERSION, "");
            if (!target.isEmpty() && Integer.parseInt(target) < 33) {
                issues.add(new Issue(WARNING, c.getString(R.string.pm_health_target_sdk, target)));
            }
            String min = settings.getValue(ProjectSettings.SETTING_MINIMUM_SDK_VERSION, "");
            if (!min.isEmpty() && Integer.parseInt(min.trim()) < com.besome.sketch.Config.MIN_SUPPORTED_SDK_VERSION) {
                issues.add(new Issue(INFO, c.getString(R.string.pm_health_min_sdk, min)));
            }
        } catch (Exception ignored) {
        }

        // logic
        ProjectStats stats = ProjectStats.compute(scId);
        if (stats.sourceBlocks > 30) issues.add(new Issue(INFO, c.getString(R.string.pm_health_many_source_blocks, stats.sourceBlocks)));
        if (stats.screens == 0) issues.add(new Issue(ERROR, c.getString(R.string.pm_health_no_screens)));
        Map<String, List<String>> viewSections = ProjectFiles.sections(views);
        for (String line : ProjectFiles.sections(ProjectFiles.readData(scId, "file")).getOrDefault("activity", new ArrayList<>())) {
            try {
                String fileName = new JSONObject(line).optString("fileName");
                List<String> v = viewSections.get(fileName + ".xml");
                if (v == null || v.isEmpty()) issues.add(new Issue(INFO, c.getString(R.string.pm_health_empty_screen, fileName)));
            } catch (Exception ignored) {
            }
        }

        // builds
        if (ProjectMeta.getLong(scId, "lastBuilt") > 0 && !ProjectMeta.getBool(scId, "lastBuildOk")) {
            issues.add(new Issue(ERROR, c.getString(R.string.pm_health_last_build_failed)));
        }
        List<ProjectCleaner.Unused> unused = ProjectCleaner.findUnused(scId);
        if (!unused.isEmpty()) issues.add(new Issue(INFO, c.getString(R.string.pm_health_unused, unused.size())));
        long build = ProjectCleaner.buildSize(scId);
        if (build > 150L * 1024 * 1024) issues.add(new Issue(INFO, c.getString(R.string.pm_health_build_big, ProjectFiles.formatSize(build))));

        issues.sort((a, b) -> Integer.compare(b.level, a.level));
        return issues;
    }

    private static void checkImage(Activity c, File f, List<Issue> issues) {
        long len = f.length();
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        if (len > 1500 * 1024) {
            issues.add(new Issue(WARNING, c.getString(R.string.pm_health_heavy_image, f.getName(), ProjectFiles.formatSize(len), o.outWidth, o.outHeight)));
        } else if (len > 400 * 1024 || o.outWidth > 2500 || o.outHeight > 2500) {
            issues.add(new Issue(INFO, c.getString(R.string.pm_health_heavy_image, f.getName(), ProjectFiles.formatSize(len), o.outWidth, o.outHeight)));
        }
    }

    private static void checkCustomRes(Activity c, File f, List<Issue> issues, int depth) {
        if (!f.exists() || depth > 4) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File ch : children) checkCustomRes(c, ch, issues, depth + 1);
            return;
        }
        String n = f.getName().toLowerCase();
        if ((n.endsWith(".png") || n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".webp")) && f.length() > 1500 * 1024) {
            issues.add(new Issue(WARNING, c.getString(R.string.pm_health_heavy_file, f.getName(), ProjectFiles.formatSize(f.length()))));
        }
    }

    // ------------------------------------------------------------------ UI

    public static void show(Activity activity, String scId, String name) {
        PmUi.background(activity, activity.getString(R.string.pm_health_checking), () -> check(activity, scId), issues -> {
            LinearLayout box = PmUi.vertical(activity, 24);
            int errors = 0, warnings = 0;
            for (Issue i : issues) {
                if (i.level == ERROR) errors++;
                else if (i.level == WARNING) warnings++;
            }
            int score = Math.max(0, 100 - errors * 15 - warnings * 6 - (issues.size() - errors - warnings) * 2);
            TextView scoreView = PmUi.text(activity, activity.getString(R.string.pm_health_score, score), 22, true);
            scoreView.setTextColor(score >= 80 ? 0xFF2E7D32 : score >= 50 ? 0xFFEF6C00 : 0xFFC62828);
            box.addView(scoreView);
            box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_health_summary, errors, warnings,
                    issues.size() - errors - warnings)));
            StringBuilder report = new StringBuilder();
            if (issues.isEmpty()) {
                box.addView(PmUi.text(activity, activity.getString(R.string.pm_health_all_good), 15, false));
            }
            for (Issue i : issues) {
                String icon = i.level == ERROR ? "⛔ " : i.level == WARNING ? "⚠️ " : "ℹ️ ";
                TextView t = PmUi.text(activity, icon + i.text, 14, false);
                t.setPadding(0, PmUi.dp(activity, 8), 0, 0);
                t.setTextIsSelectable(true);
                box.addView(t);
                report.append(i.level == ERROR ? "ERROR: " : i.level == WARNING ? "WARNING: " : "INFO: ").append(i.text).append('\n');
            }
            MaterialAlertDialogBuilder b = new MaterialAlertDialogBuilder(activity)
                    .setTitle(activity.getString(R.string.pm_health_title, name))
                    .setIcon(R.drawable.ic_mtrl_shield_check)
                    .setView(PmUi.scroll(box))
                    .setPositiveButton(R.string.common_word_ok, null);
            if (!issues.isEmpty()) {
                b.setNeutralButton(R.string.pm_health_ai, (d, w) -> askAi(activity, name, report.toString()));
            }
            if (ProjectMeta.getLong(scId, "lastBuilt") > 0 && !ProjectMeta.getBool(scId, "lastBuildOk")) {
                b.setNegativeButton(R.string.pm_health_compile_log, (d, w) -> activity.startActivity(
                        new Intent(activity, com.besome.sketch.tools.CompileLogActivity.class).putExtra("sc_id", scId)));
            }
            b.show();
        });
    }

    private static void askAi(Activity activity, String name, String report) {
        String system = "You help users of Sketchware Pro (an Android app builder with blocks) keep their projects healthy. "
                + "You get the result of an automatic health check. Summarize what matters most, in priority order, and say "
                + "concretely how to fix each problem inside Sketchware (Image manager, Library manager, Project settings, "
                + "Project configuration, compile log…). Group similar items, skip trivial ones, be short. Answer in "
                + AiAssistant.userLanguage() + ".";
        AiAssistant.chat(activity, activity.getString(R.string.pm_health_ai_title), system,
                AiClient.Message.user("Project: " + name + "\n\nHealth check:\n" + report), null, null);
    }
}
