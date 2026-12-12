package pro.sketchware.projects.manager;

import android.app.Activity;
import android.widget.LinearLayout;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Any project can be saved as a template ({@code .sketchware/manager/templates/<id>.swb} + info), and new projects
 * are created from a template with their own name and package.
 */
public final class ProjectTemplates {

    private ProjectTemplates() {
    }

    public static File dir() {
        File d = new File(ProjectMeta.dir(), "templates");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static final class Template {
        public final File swb;
        public final String name;
        public final String description;
        public final String language;
        public final long created;

        Template(File swb, JSONObject info) {
            this.swb = swb;
            name = info.optString("name", swb.getName());
            description = info.optString("description");
            language = info.optString("language");
            created = info.optLong("created");
        }
    }

    public static List<Template> list() {
        List<Template> list = new ArrayList<>();
        File[] files = dir().listFiles((d, n) -> n.endsWith(".swb"));
        if (files == null) return list;
        for (File f : files) {
            File info = new File(f.getParentFile(), f.getName().replace(".swb", ".json"));
            JSONObject o = new JSONObject();
            try {
                if (info.isFile()) o = new JSONObject(ProjectFiles.readText(info));
            } catch (Exception ignored) {
            }
            list.add(new Template(f, o));
        }
        list.sort((a, b) -> Long.compare(b.created, a.created));
        return list;
    }

    public static void saveAsTemplate(Activity activity, String scId, String projectName) {
        LinearLayout box = PmUi.vertical(activity, 24);
        TextInputLayout name = PmUi.input(activity, activity.getString(R.string.pm_template_name), projectName, false);
        TextInputLayout desc = PmUi.input(activity, activity.getString(R.string.pm_template_description), null, true);
        box.addView(name);
        box.addView(desc);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_template_save)
                .setIcon(R.drawable.ic_mtrl_save_as)
                .setView(box)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String n = PmUi.value(name).isEmpty() ? projectName : PmUi.value(name);
                    String description = PmUi.value(desc);
                    PmUi.background(activity, activity.getString(R.string.pm_template_saving), () -> {
                        String id = ProjectFiles.safeName(n) + "-" + System.currentTimeMillis();
                        ProjectFiles.createSwb(activity, scId, new File(dir(), id + ".swb"));
                        JSONObject info = new JSONObject();
                        info.put("name", n);
                        info.put("description", description);
                        info.put("language", pro.sketchware.project.ProjectLanguage.get(scId));
                        info.put("created", System.currentTimeMillis());
                        info.put("from", scId);
                        Files.write(new File(dir(), id + ".json").toPath(), info.toString(1).getBytes(StandardCharsets.UTF_8));
                        return n;
                    }, r -> SketchwareUtil.toast(activity.getString(R.string.pm_template_saved, r)));
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    /** List of templates: tap = new project from it, long-press = delete. */
    public static void showTemplates(Activity activity, String folderId, Runnable onCreated) {
        List<Template> templates = list();
        LinearLayout box = PmUi.vertical(activity, 16);
        androidx.appcompat.app.AlertDialog[] holder = new androidx.appcompat.app.AlertDialog[1];
        if (templates.isEmpty()) {
            box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_template_none)));
        }
        for (int i = 0; i < templates.size(); i++) {
            Template t = templates.get(i);
            String sub = (t.description.isEmpty() ? "" : t.description + "\n")
                    + (t.language.isEmpty() ? "" : t.language + " · ") + ProjectFiles.formatSize(t.swb.length());
            LinearLayout row = PmUi.row(activity, R.drawable.ic_mtrl_category, t.name, sub, PmUi.groupBackground(i, templates.size()), v -> {
                holder[0].dismiss();
                createFromTemplate(activity, t, folderId, onCreated);
            });
            row.setOnLongClickListener(v -> {
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(t.name)
                        .setMessage(R.string.pm_template_delete_confirm)
                        .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                            //noinspection ResultOfMethodCallIgnored
                            t.swb.delete();
                            //noinspection ResultOfMethodCallIgnored
                            new File(t.swb.getParentFile(), t.swb.getName().replace(".swb", ".json")).delete();
                            holder[0].dismiss();
                            showTemplates(activity, folderId, onCreated);
                        })
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show();
                return true;
            });
            box.addView(row, PmUi.rowParams(activity, i == 0));
        }
        if (!templates.isEmpty()) box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_template_hint)));
        holder[0] = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_templates_title)
                .setIcon(R.drawable.ic_mtrl_category)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.common_word_close, null)
                .show();
    }

    private static void createFromTemplate(Activity activity, Template t, String folderId, Runnable onCreated) {
        LinearLayout box = PmUi.vertical(activity, 24);
        TextInputLayout appName = PmUi.input(activity, activity.getString(R.string.pm_template_app_name), t.name, false);
        TextInputLayout projectName = PmUi.input(activity, activity.getString(R.string.pm_template_project_name),
                t.name.replaceAll("[^A-Za-z0-9_]", ""), false);
        TextInputLayout pkg = PmUi.input(activity, activity.getString(R.string.pm_template_package),
                "com.my." + t.name.toLowerCase().replaceAll("[^a-z0-9_]", ""), false);
        box.addView(appName);
        box.addView(projectName);
        box.addView(pkg);
        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.pm_template_new_from, t.name))
                .setIcon(R.drawable.ic_mtrl_add)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.pm_create, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
        dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String a = PmUi.value(appName), p = PmUi.value(projectName), k = PmUi.value(pkg);
            if (a.isEmpty()) {
                appName.setError(activity.getString(R.string.pm_required));
                return;
            }
            if (!p.matches("[A-Za-z][A-Za-z0-9_]*")) {
                projectName.setError(activity.getString(R.string.pm_template_bad_project_name));
                return;
            }
            if (!k.matches("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")) {
                pkg.setError(activity.getString(R.string.pm_template_bad_package));
                return;
            }
            dialog.dismiss();
            PmUi.background(activity, activity.getString(R.string.pm_template_creating), () -> {
                String scId = lC.b();
                String error = ProjectFiles.restoreSwb(t.swb, scId);
                if (error != null) throw new Exception(error);
                HashMap<String, Object> map = lC.b(scId);
                if (map == null) throw new Exception("The new project couldn't be read");
                map.put("my_app_name", a);
                map.put("my_ws_name", p);
                map.put("my_sc_pkg_name", k);
                map.put("sc_ver_code", "1");
                map.put("sc_ver_name", "1.0");
                lC.b(scId, map);
                if (!ProjectFoldersManager.isRoot(folderId)) ProjectFoldersManager.getInstance().setProjectFolder(scId, folderId);
                return scId;
            }, scId -> {
                SketchwareUtil.toast(activity.getString(R.string.pm_template_created, a));
                onCreated.run();
            });
        });
    }
}
