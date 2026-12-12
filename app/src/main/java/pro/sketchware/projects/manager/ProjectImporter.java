package pro.sketchware.projects.manager;

import android.app.Activity;
import android.widget.LinearLayout;

import com.besome.sketch.beans.ProjectFileBean;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import a.a.a.MapUtils;
import a.a.a.lC;
import pro.sketchware.R;

/**
 * Copies parts of one project into another: screens (with their layout, blocks, variables, components, events and
 * More Blocks), custom views, images, sounds, fonts, local libraries and Java / resource files.
 */
public final class ProjectImporter {

    private ProjectImporter() {
    }

    static final class Screen {
        final String section; // activity / customview
        final String fileName;
        final String line;

        Screen(String section, String fileName, String line) {
            this.section = section;
            this.fileName = fileName;
            this.line = line;
        }
    }

    static final class Source {
        final List<Screen> screens = new ArrayList<>();
        int images, sounds, fonts, libraries, javaFiles, resFiles, assets;
    }

    static Source scan(String scId) {
        Source s = new Source();
        Map<String, List<String>> file = ProjectFiles.sections(ProjectFiles.readData(scId, "file"));
        for (String section : new String[]{"activity", "customview"}) {
            List<String> lines = file.get(section);
            if (lines == null) continue;
            for (String line : lines) {
                try {
                    String name = new JSONObject(line).optString("fileName");
                    if (!name.isEmpty() && !name.startsWith("_drawer_")) s.screens.add(new Screen(section, name, line));
                } catch (Exception ignored) {
                }
            }
        }
        Map<String, List<String>> res = ProjectFiles.sections(ProjectFiles.readData(scId, "resource"));
        s.images = count(res.get("images"));
        s.sounds = count(res.get("sounds"));
        s.fonts = count(res.get("fonts"));
        try {
            File libs = new File(ProjectFiles.dataDir(scId), "local_library");
            if (libs.isFile()) s.libraries = new JSONArray(ProjectFiles.readText(libs)).length();
        } catch (Exception ignored) {
        }
        File files = new File(ProjectFiles.dataDir(scId), "files");
        s.javaFiles = countFiles(new File(files, "java"));
        s.resFiles = countFiles(new File(files, "resource"));
        s.assets = countFiles(new File(files, "assets"));
        return s;
    }

    private static int count(List<String> l) {
        return l == null ? 0 : l.size();
    }

    private static int countFiles(File f) {
        if (!f.exists()) return 0;
        if (f.isFile()) return 1;
        int n = 0;
        File[] c = f.listFiles();
        if (c != null) for (File x : c) n += countFiles(x);
        return n;
    }

    public static final class Options {
        final List<Screen> screens = new ArrayList<>();
        boolean images, sounds, fonts, libraries, javaFiles, resFiles, assets;
    }

    /** Background thread. Returns a short report. */
    static String run(Activity c, String from, String to, Options o) throws Exception {
        StringBuilder report = new StringBuilder();
        LinkedHashMap<String, List<String>> tFile = ProjectFiles.sections(ProjectFiles.readData(to, "file"));
        LinkedHashMap<String, List<String>> tView = ProjectFiles.sections(ProjectFiles.readData(to, "view"));
        LinkedHashMap<String, List<String>> tLogic = ProjectFiles.sections(ProjectFiles.readData(to, "logic"));
        LinkedHashMap<String, List<String>> tRes = ProjectFiles.sections(ProjectFiles.readData(to, "resource"));
        Map<String, List<String>> sFile = ProjectFiles.sections(ProjectFiles.readData(from, "file"));
        Map<String, List<String>> sView = ProjectFiles.sections(ProjectFiles.readData(from, "view"));
        Map<String, List<String>> sLogic = ProjectFiles.sections(ProjectFiles.readData(from, "logic"));
        Map<String, List<String>> sRes = ProjectFiles.sections(ProjectFiles.readData(from, "resource"));

        Set<String> taken = new HashSet<>();
        for (List<String> lines : tFile.values()) {
            for (String line : lines) {
                try {
                    taken.add(new JSONObject(line).optString("fileName"));
                } catch (Exception ignored) {
                }
            }
        }
        boolean fileChanged = false, viewChanged = false, logicChanged = false, resChanged = false;
        StringBuilder importedText = new StringBuilder();
        for (Screen screen : o.screens) {
            String newName = screen.fileName;
            for (int i = 2; taken.contains(newName); i++) newName = screen.fileName + i;
            taken.add(newName);
            JSONObject bean = new JSONObject(screen.line);
            bean.put("fileName", newName);
            section(tFile, screen.section).add(bean.toString());
            fileChanged = true;
            // the screen's drawer
            List<String> drawers = sFile.get("drawer");
            if (drawers != null) {
                for (String line : drawers) {
                    JSONObject d = new JSONObject(line);
                    if (d.optString("fileName").equals("_drawer_" + screen.fileName)) {
                        d.put("fileName", "_drawer_" + newName);
                        section(tFile, "drawer").add(d.toString());
                    }
                }
            }
            // layouts
            String[][] viewKeys = {{screen.fileName + ".xml", newName + ".xml"}, {screen.fileName + ".xml_fab", newName + ".xml_fab"},
                    {"_drawer_" + screen.fileName + ".xml", "_drawer_" + newName + ".xml"}};
            for (String[] k : viewKeys) {
                List<String> lines = sView.get(k[0]);
                if (lines != null) {
                    tView.put(k[1], new ArrayList<>(lines));
                    for (String l : lines) importedText.append(l).append('\n');
                    viewChanged = true;
                }
            }
            // blocks (activities only)
            if ("activity".equals(screen.section)) {
                String oldPrefix = ProjectFileBean.getJavaName(screen.fileName) + "_";
                String newPrefix = ProjectFileBean.getJavaName(newName) + "_";
                for (Map.Entry<String, List<String>> e : sLogic.entrySet()) {
                    if (e.getKey().startsWith(oldPrefix)) {
                        tLogic.put(newPrefix + e.getKey().substring(oldPrefix.length()), new ArrayList<>(e.getValue()));
                        for (String l : e.getValue()) importedText.append(l).append('\n');
                        logicChanged = true;
                    }
                }
            }
            report.append(c.getString(newName.equals(screen.fileName) ? R.string.pm_import_report_screen : R.string.pm_import_report_screen_renamed,
                    screen.fileName, newName)).append('\n');
        }

        // resources: everything chosen, plus what the imported screens use
        String used = importedText.toString();
        String[][] types = {{"images", a.a.a.wq.g()}, {"sounds", a.a.a.wq.t()}, {"fonts", a.a.a.wq.d()}};
        boolean[] chosen = {o.images, o.sounds, o.fonts};
        for (int t = 0; t < types.length; t++) {
            List<String> lines = sRes.get(types[t][0]);
            if (lines == null) continue;
            Set<String> existing = new HashSet<>();
            for (String l : section(tRes, types[t][0])) {
                try {
                    existing.add(new JSONObject(l).optString("resName"));
                } catch (Exception ignored) {
                }
            }
            int added = 0, skipped = 0;
            for (String l : lines) {
                JSONObject r;
                try {
                    r = new JSONObject(l);
                } catch (Exception e) {
                    continue;
                }
                String name = r.optString("resName");
                boolean usedByScreen = !used.isEmpty()
                        && Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(name) + "(?![A-Za-z0-9_])").matcher(used).find();
                if (!chosen[t] && !usedByScreen) continue;
                if (existing.contains(name)) {
                    skipped++;
                    continue;
                }
                File src = new File(types[t][1] + File.separator + from, r.optString("resFullName"));
                if (!src.isFile()) continue;
                ProjectFiles.copy(src, new File(types[t][1] + File.separator + to, r.optString("resFullName")));
                section(tRes, types[t][0]).add(l);
                existing.add(name);
                added++;
                resChanged = true;
            }
            if (added > 0 || skipped > 0) {
                report.append(c.getString(R.string.pm_import_report_res, types[t][0], added, skipped)).append('\n');
            }
        }

        if (fileChanged) ProjectFiles.writeData(to, "file", ProjectFiles.joinSections(tFile));
        if (viewChanged) ProjectFiles.writeData(to, "view", ProjectFiles.joinSections(tView));
        if (logicChanged) ProjectFiles.writeData(to, "logic", ProjectFiles.joinSections(tLogic));
        if (resChanged) ProjectFiles.writeData(to, "resource", ProjectFiles.joinSections(tRes));

        if (o.libraries) {
            File sLibs = new File(ProjectFiles.dataDir(from), "local_library");
            File tLibs = new File(ProjectFiles.dataDir(to), "local_library");
            JSONArray target = tLibs.isFile() ? new JSONArray(ProjectFiles.readText(tLibs)) : new JSONArray();
            Set<String> names = new HashSet<>();
            for (int i = 0; i < target.length(); i++) names.add(target.optJSONObject(i) == null ? "" : target.optJSONObject(i).optString("name"));
            int added = 0;
            if (sLibs.isFile()) {
                JSONArray source = new JSONArray(ProjectFiles.readText(sLibs));
                for (int i = 0; i < source.length(); i++) {
                    JSONObject lib = source.optJSONObject(i);
                    if (lib != null && names.add(lib.optString("name"))) {
                        target.put(lib);
                        added++;
                    }
                }
            }
            if (added > 0) java.nio.file.Files.write(tLibs.toPath(), target.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            report.append(c.getString(R.string.pm_import_report_libs, added)).append('\n');
        }
        String[][] folders = {{"java", String.valueOf(o.javaFiles)}, {"resource", String.valueOf(o.resFiles)}, {"assets", String.valueOf(o.assets)}};
        for (String[] f : folders) {
            if (!Boolean.parseBoolean(f[1])) continue;
            int[] counts = new int[2];
            copyMissing(new File(ProjectFiles.dataDir(from), "files/" + f[0]), new File(ProjectFiles.dataDir(to), "files/" + f[0]), counts);
            report.append(c.getString(R.string.pm_import_report_files, f[0], counts[0], counts[1])).append('\n');
        }
        return report.toString().trim();
    }

    private static List<String> section(LinkedHashMap<String, List<String>> map, String key) {
        List<String> l = map.get(key);
        if (l == null) {
            l = new ArrayList<>();
            map.put(key, l);
        }
        return l;
    }

    /** counts[0] = copied, counts[1] = skipped (already there). */
    private static void copyMissing(File from, File to, int[] counts) throws java.io.IOException {
        if (!from.exists()) return;
        if (from.isDirectory()) {
            File[] c = from.listFiles();
            if (c != null) for (File x : c) copyMissing(x, new File(to, x.getName()), counts);
            return;
        }
        if (to.exists()) {
            counts[1]++;
            return;
        }
        ProjectFiles.copy(from, to);
        counts[0]++;
    }

    // ------------------------------------------------------------------ UI

    public static void show(Activity activity, String toScId, String toName, Runnable onDone) {
        List<HashMap<String, Object>> projects = new ArrayList<>();
        for (HashMap<String, Object> p : lC.a()) if (!MapUtils.c(p, "sc_id").equals(toScId)) projects.add(p);
        projects.sort((a, b) -> MapUtils.c(a, "my_ws_name").compareToIgnoreCase(MapUtils.c(b, "my_ws_name")));
        String[] names = new String[projects.size()];
        for (int i = 0; i < names.length; i++) {
            names[i] = MapUtils.c(projects.get(i), "my_ws_name") + " (" + MapUtils.c(projects.get(i), "sc_id") + ")";
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.pm_import_pick_source, toName))
                .setItems(names, (d, which) -> {
                    String from = MapUtils.c(projects.get(which), "sc_id");
                    String fromName = MapUtils.c(projects.get(which), "my_ws_name");
                    PmUi.background(activity, activity.getString(R.string.pm_import_reading), () -> scan(from),
                            source -> showOptions(activity, from, fromName, toScId, toName, source, onDone));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void showOptions(Activity activity, String from, String fromName, String to, String toName, Source s, Runnable onDone) {
        LinearLayout box = PmUi.vertical(activity, 24);
        box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_import_hint, fromName, toName)));
        box.addView(PmUi.header(activity, activity.getString(R.string.pm_import_screens)));
        List<MaterialCheckBox> screenChecks = new ArrayList<>();
        for (Screen screen : s.screens) {
            MaterialCheckBox cb = new MaterialCheckBox(activity);
            cb.setText(("activity".equals(screen.section) ? ProjectFileBean.getActivityName(screen.fileName) : screen.fileName + ".xml")
                    + ("activity".equals(screen.section) ? "" : "  · " + activity.getString(R.string.pm_import_custom_view)));
            box.addView(cb);
            screenChecks.add(cb);
        }
        box.addView(PmUi.header(activity, activity.getString(R.string.pm_import_other)));
        MaterialCheckBox images = check(activity, box, activity.getString(R.string.pm_import_images, s.images), s.images);
        MaterialCheckBox sounds = check(activity, box, activity.getString(R.string.pm_import_sounds, s.sounds), s.sounds);
        MaterialCheckBox fonts = check(activity, box, activity.getString(R.string.pm_import_fonts, s.fonts), s.fonts);
        MaterialCheckBox libs = check(activity, box, activity.getString(R.string.pm_import_libraries, s.libraries), s.libraries);
        MaterialCheckBox java = check(activity, box, activity.getString(R.string.pm_import_java, s.javaFiles), s.javaFiles);
        MaterialCheckBox res = check(activity, box, activity.getString(R.string.pm_import_res, s.resFiles), s.resFiles);
        MaterialCheckBox assets = check(activity, box, activity.getString(R.string.pm_import_assets, s.assets), s.assets);
        box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_import_note)));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_import_title)
                .setIcon(R.drawable.ic_mtrl_download)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.pm_import_run, (d, w) -> {
                    Options o = new Options();
                    for (int i = 0; i < screenChecks.size(); i++) if (screenChecks.get(i).isChecked()) o.screens.add(s.screens.get(i));
                    o.images = images.isChecked();
                    o.sounds = sounds.isChecked();
                    o.fonts = fonts.isChecked();
                    o.libraries = libs.isChecked();
                    o.javaFiles = java.isChecked();
                    o.resFiles = res.isChecked();
                    o.assets = assets.isChecked();
                    if (o.screens.isEmpty() && !o.images && !o.sounds && !o.fonts && !o.libraries && !o.javaFiles && !o.resFiles && !o.assets) return;
                    PmUi.background(activity, activity.getString(R.string.pm_import_running), () -> {
                        try {
                            pro.sketchware.history.ProjectHistory.snapshot(activity, to, "Before import from " + fromName, false, true);
                        } catch (Exception ignored) {
                        }
                        String report = run(activity, from, to, o);
                        try {
                            pro.sketchware.history.ProjectHistory.snapshot(activity, to, "Imported from " + fromName, false, true);
                        } catch (Exception ignored) {
                        }
                        return report;
                    }, report -> {
                        new MaterialAlertDialogBuilder(activity)
                                .setTitle(R.string.pm_import_done)
                                .setMessage(report.isEmpty() ? activity.getString(R.string.pm_import_nothing) : report)
                                .setPositiveButton(R.string.common_word_ok, null)
                                .show();
                        onDone.run();
                    });
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static MaterialCheckBox check(Activity a, LinearLayout box, String text, int count) {
        MaterialCheckBox cb = new MaterialCheckBox(a);
        cb.setText(text);
        cb.setEnabled(count > 0);
        box.addView(cb);
        return cb;
    }
}
