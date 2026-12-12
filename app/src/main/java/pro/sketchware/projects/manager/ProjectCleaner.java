package pro.sketchware.projects.manager;

import android.app.Activity;
import android.widget.LinearLayout;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

import a.a.a.MapUtils;
import a.a.a.lC;
import a.a.a.wq;
import pro.sketchware.R;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

/** Storage used by projects, cleaning build files, and finding / deleting unused images, sounds and fonts. */
public final class ProjectCleaner {

    private ProjectCleaner() {
    }

    /** Folders that are rebuilt by the next build (safe to delete). */
    public static List<File> buildFolders(String scId) {
        List<File> list = new ArrayList<>();
        String mysc = wq.d(scId);
        list.add(new File(mysc, "bin"));
        list.add(new File(mysc, "build"));
        list.add(new File(mysc, "app/build"));
        list.add(new File(mysc + "-gradle", "app/build"));
        list.add(new File(mysc + "-gradle", "build"));
        list.add(new File(mysc + "-gradle", ".gradle"));
        list.add(new File(mysc + "-flutter", "build"));
        list.add(new File(mysc + "-flutter", ".dart_tool"));
        return list;
    }

    public static long buildSize(String scId) {
        long total = 0;
        for (File f : buildFolders(scId)) total += ProjectFiles.size(f);
        return total;
    }

    public static long cleanBuild(String scId) {
        long freed = 0;
        for (File f : buildFolders(scId)) {
            if (f.exists()) {
                freed += ProjectFiles.size(f);
                FileUtil.deleteFile(f.getAbsolutePath());
            }
        }
        return freed;
    }

    public static final class Unused {
        public final String type; // images, sounds, fonts
        public final String resName;
        public final String fileName;
        public final File file;

        Unused(String type, String resName, String fileName, File file) {
            this.type = type;
            this.resName = resName;
            this.fileName = fileName;
            this.file = file;
        }
    }

    /** Everything a resource name could be referenced from. */
    static String referencesText(String scId) {
        StringBuilder sb = new StringBuilder();
        for (String name : new String[]{"view", "logic", "file", "library"}) sb.append(ProjectFiles.readData(scId, name)).append('\n');
        File files = new File(ProjectFiles.dataDir(scId), "files");
        appendTexts(files, sb, 0);
        appendTexts(new File(ProjectFiles.dataDir(scId), "Injection"), sb, 0);
        appendTexts(new File(ProjectFiles.dataDir(scId), "injection"), sb, 0);
        File config = new File(ProjectFiles.dataDir(scId), "project_config");
        if (config.isFile()) sb.append(ProjectFiles.readText(config));
        // the app icon and the theme can use an image too
        HashMap<String, Object> project = lC.b(scId);
        if (project != null) sb.append(project);
        return sb.toString();
    }

    private static void appendTexts(File f, StringBuilder sb, int depth) {
        if (!f.exists() || depth > 15) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) for (File c : children) appendTexts(c, sb, depth + 1);
            return;
        }
        String n = f.getName().toLowerCase();
        if ((n.endsWith(".java") || n.endsWith(".kt") || n.endsWith(".xml") || n.endsWith(".json") || n.endsWith(".txt")
                || n.endsWith(".gradle") || n.endsWith(".dart") || !n.contains(".")) && f.length() < 2_000_000) {
            sb.append(ProjectFiles.readText(f)).append('\n');
        }
    }

    /** Images, sounds and fonts of the resource managers whose name isn't used anywhere. Background thread. */
    public static List<Unused> findUnused(String scId) {
        String refs = referencesText(scId);
        Map<String, List<String>> res = ProjectFiles.sections(ProjectFiles.readData(scId, "resource"));
        List<Unused> list = new ArrayList<>();
        Map<String, File> dirs = new LinkedHashMap<>();
        dirs.put("images", ProjectFiles.imagesDir(scId));
        dirs.put("sounds", ProjectFiles.soundsDir(scId));
        dirs.put("fonts", ProjectFiles.fontsDir(scId));
        for (Map.Entry<String, File> d : dirs.entrySet()) {
            List<String> lines = res.get(d.getKey());
            if (lines == null) continue;
            for (String line : lines) {
                try {
                    JSONObject o = new JSONObject(line);
                    String resName = o.optString("resName");
                    String full = o.optString("resFullName");
                    if (resName.isEmpty() || resName.equals("app_icon")) continue;
                    // the resource file itself mentions every name once
                    if (!Pattern.compile("(?<![A-Za-z0-9_])" + Pattern.quote(resName) + "(?![A-Za-z0-9_])").matcher(refs).find()) {
                        list.add(new Unused(d.getKey(), resName, full, new File(d.getValue(), full)));
                    }
                } catch (Exception ignored) {
                }
            }
        }
        return list;
    }

    /** Deletes resources and removes them from the resource managers. Background thread. */
    public static long deleteResources(String scId, List<Unused> items) throws Exception {
        if (items.isEmpty()) return 0;
        LinkedHashMap<String, List<String>> res = ProjectFiles.sections(ProjectFiles.readData(scId, "resource"));
        long freed = 0;
        for (Unused u : items) {
            List<String> lines = res.get(u.type);
            if (lines != null) {
                lines.removeIf(line -> {
                    try {
                        return u.resName.equals(new JSONObject(line).optString("resName"));
                    } catch (Exception e) {
                        return false;
                    }
                });
            }
            freed += u.file.length();
            //noinspection ResultOfMethodCallIgnored
            u.file.delete();
        }
        ProjectFiles.writeData(scId, "resource", ProjectFiles.joinSections(res));
        return freed;
    }

    // ------------------------------------------------------------------ UI

    /** Storage and cleanup of one project. */
    public static void show(Activity activity, String scId, String name, Runnable onChanged) {
        PmUi.background(activity, activity.getString(R.string.pm_clean_scanning), () -> {
            Object[] r = new Object[3];
            long total = 0;
            for (File f : ProjectFiles.folders(scId).values()) total += ProjectFiles.size(f);
            r[0] = total;
            r[1] = buildSize(scId);
            r[2] = findUnused(scId);
            return r;
        }, r -> {
            long total = (Long) r[0];
            long build = (Long) r[1];
            @SuppressWarnings("unchecked") List<Unused> unused = (List<Unused>) r[2];
            LinearLayout box = PmUi.vertical(activity, 24);
            box.addView(PmUi.text(activity, activity.getString(R.string.pm_clean_total, ProjectFiles.formatSize(total)), 15, true));
            Map<String, File> folders = ProjectFiles.folders(scId);
            StringBuilder detail = new StringBuilder();
            for (Map.Entry<String, File> e : folders.entrySet()) {
                long s = ProjectFiles.size(e.getValue());
                if (s > 0) detail.append(e.getKey()).append(": ").append(ProjectFiles.formatSize(s)).append('\n');
            }
            box.addView(PmUi.secondary(activity, detail.toString().trim()));

            box.addView(PmUi.header(activity, activity.getString(R.string.pm_clean_build_title)));
            MaterialCheckBox buildBox = new MaterialCheckBox(activity);
            buildBox.setText(activity.getString(R.string.pm_clean_build, ProjectFiles.formatSize(build)));
            buildBox.setChecked(build > 0);
            buildBox.setEnabled(build > 0);
            box.addView(buildBox);

            box.addView(PmUi.header(activity, activity.getString(R.string.pm_clean_unused_title, unused.size())));
            List<MaterialCheckBox> checks = new ArrayList<>();
            if (unused.isEmpty()) {
                box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_clean_unused_none)));
            } else {
                box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_clean_unused_hint)));
                for (Unused u : unused) {
                    MaterialCheckBox cb = new MaterialCheckBox(activity);
                    cb.setText(u.fileName + "  (" + u.type + ", " + ProjectFiles.formatSize(u.file.length()) + ")");
                    cb.setChecked(false);
                    box.addView(cb);
                    checks.add(cb);
                }
            }
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(activity.getString(R.string.pm_clean_title, name))
                    .setIcon(R.drawable.ic_mtrl_clear_all)
                    .setView(PmUi.scroll(box))
                    .setPositiveButton(R.string.pm_clean_run, (d, w) -> {
                        boolean cleanBuild = buildBox.isChecked();
                        List<Unused> selected = new ArrayList<>();
                        for (int i = 0; i < checks.size(); i++) if (checks.get(i).isChecked()) selected.add(unused.get(i));
                        if (!cleanBuild && selected.isEmpty()) return;
                        PmUi.background(activity, activity.getString(R.string.pm_clean_running), () -> {
                            long freed = cleanBuild ? cleanBuild(scId) : 0;
                            freed += deleteResources(scId, selected);
                            return freed;
                        }, freed -> {
                            SketchwareUtil.toast(activity.getString(R.string.pm_clean_freed, ProjectFiles.formatSize(freed)));
                            onChanged.run();
                        });
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
    }

    /** All projects by size, the trash, and cleaning the build files of every project. */
    public static void showAll(Activity activity, OpenProject open) {
        PmUi.background(activity, activity.getString(R.string.pm_clean_scanning), () -> {
            List<Object[]> rows = new ArrayList<>();
            for (HashMap<String, Object> p : lC.a()) {
                String id = MapUtils.c(p, "sc_id");
                long total = 0;
                for (File f : ProjectFiles.folders(id).values()) total += ProjectFiles.size(f);
                rows.add(new Object[]{id, MapUtils.c(p, "my_ws_name"), total, buildSize(id)});
            }
            rows.sort((a, b) -> Long.compare((Long) b[2], (Long) a[2]));
            rows.add(new Object[]{null, null, ProjectTrash.totalSize(), 0L});
            return rows;
        }, rows -> {
            LinearLayout box = PmUi.vertical(activity, 16);
            long all = 0, allBuild = 0;
            for (Object[] r : rows) {
                all += (Long) r[2];
                allBuild += (Long) r[3];
            }
            box.addView(PmUi.text(activity, activity.getString(R.string.pm_clean_total, ProjectFiles.formatSize(all)), 15, true));
            Object[] trash = rows.get(rows.size() - 1);
            box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_clean_trash_size, ProjectFiles.formatSize((Long) trash[2]))));
            androidx.appcompat.app.AlertDialog[] holder = new androidx.appcompat.app.AlertDialog[1];
            int count = rows.size() - 1;
            for (int i = 0; i < count; i++) {
                Object[] r = rows.get(i);
                String id = (String) r[0];
                String name = (String) r[1];
                LinearLayout row = PmUi.row(activity, R.drawable.ic_mtrl_folder_code, name + " (" + id + ")",
                        ProjectFiles.formatSize((Long) r[2]) + " · " + activity.getString(R.string.pm_clean_build_short,
                                ProjectFiles.formatSize((Long) r[3])),
                        PmUi.groupBackground(i, count), v -> {
                            if (holder[0] != null) holder[0].dismiss();
                            open.open(id, name);
                        });
                box.addView(row, PmUi.rowParams(activity, i == 0));
            }
            long finalAllBuild = allBuild;
            holder[0] = new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pm_storage_title)
                    .setIcon(R.drawable.ic_mtrl_box)
                    .setView(PmUi.scroll(box))
                    .setPositiveButton(R.string.common_word_close, null)
                    .setNeutralButton(activity.getString(R.string.pm_clean_all_build, ProjectFiles.formatSize(finalAllBuild)), (d, w) ->
                            PmUi.background(activity, activity.getString(R.string.pm_clean_running), () -> {
                                long freed = 0;
                                for (int i = 0; i < count; i++) freed += cleanBuild((String) rows.get(i)[0]);
                                return freed;
                            }, freed -> SketchwareUtil.toast(activity.getString(R.string.pm_clean_freed, ProjectFiles.formatSize(freed)))))
                    .show();
        });
    }

    public interface OpenProject {
        void open(String scId, String name);
    }
}
