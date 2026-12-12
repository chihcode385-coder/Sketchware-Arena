package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Log;
import android.widget.LinearLayout;

import androidx.core.content.FileProvider;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;

import a.a.a.MapUtils;
import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Release manager: versions with a changelog, an archive of every signed APK / AAB exported, and automatic
 * versionCode increments after each export.
 */
public final class ProjectReleases {

    private static final String TAG = "ProjectReleases";

    private ProjectReleases() {
    }

    public static File dir(String scId) {
        File d = new File(ProjectMeta.dir(), "releases/" + scId);
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    private static File index(String scId) {
        return new File(dir(scId), "releases.json");
    }

    static synchronized JSONArray load(String scId) {
        File f = index(scId);
        if (!f.isFile()) return new JSONArray();
        try {
            return new JSONArray(ProjectFiles.readText(f));
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static synchronized void save(String scId, JSONArray releases) {
        try {
            Files.write(index(scId).toPath(), releases.toString(1).getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            Log.w(TAG, "releases.json couldn't be written", e);
        }
    }

    /** The release of {@code versionCode} (created if missing). */
    private static JSONObject release(JSONArray releases, String versionCode, String versionName) throws Exception {
        for (int i = 0; i < releases.length(); i++) {
            JSONObject r = releases.getJSONObject(i);
            if (versionCode.equals(r.optString("versionCode"))) {
                r.put("versionName", versionName);
                return r;
            }
        }
        JSONObject r = new JSONObject();
        r.put("versionCode", versionCode);
        r.put("versionName", versionName);
        r.put("time", System.currentTimeMillis());
        r.put("changelog", "");
        r.put("files", new JSONArray());
        releases.put(r);
        return r;
    }

    /** Copies a built file into the archive of the project's current version. Background thread. */
    public static File archive(String scId, File built) throws Exception {
        HashMap<String, Object> project = lC.b(scId);
        if (project == null) throw new Exception("Project not found");
        String code = MapUtils.c(project, "sc_ver_code");
        String name = MapUtils.c(project, "sc_ver_name");
        String ext = built.getName().contains(".") ? built.getName().substring(built.getName().lastIndexOf('.')) : "";
        String base = ProjectFiles.safeName(MapUtils.c(project, "my_ws_name")) + "-v" + ProjectFiles.safeName(name) + "(" + code + ")";
        String kind = built.getName().contains("release") ? "-release" : built.getName().endsWith(".aab") ? "" : "-debug";
        File target = new File(dir(scId), base + kind + ext);
        for (int i = 2; target.exists(); i++) target = new File(dir(scId), base + kind + "-" + i + ext);
        ProjectFiles.copy(built, target);
        JSONArray releases = load(scId);
        JSONObject r = release(releases, code, name);
        r.getJSONArray("files").put(target.getName());
        String pending = ProjectMeta.getString(scId, "pendingChangelog", "");
        if (!pending.isEmpty() && r.optString("changelog").isEmpty()) {
            r.put("changelog", pending);
            ProjectMeta.setString(scId, "pendingChangelog", null);
        }
        save(scId, releases);
        return target;
    }

    /**
     * Called after a signed APK / AAB was exported: archives it and increments the versionCode when enabled.
     */
    public static void onExported(Context context, String scId, File output) {
        if (scId == null || output == null || !output.isFile()) return;
        PmUi.EXECUTOR.execute(() -> {
            try {
                if (!ProjectMeta.getBool(scId, "releaseNoArchive")) archive(scId, output);
                if (ProjectMeta.getBool(scId, "autoBumpCode")) bump(scId, ProjectMeta.getBool(scId, "autoBumpName"));
            } catch (Exception e) {
                Log.w(TAG, "Archiving " + output + " failed", e);
            }
        });
    }

    /** versionCode + 1 (and the last number of versionName + 1). */
    public static synchronized String[] bump(String scId, boolean name) {
        HashMap<String, Object> project = lC.b(scId);
        if (project == null) return null;
        int code;
        try {
            code = Integer.parseInt(MapUtils.c(project, "sc_ver_code").trim());
        } catch (NumberFormatException e) {
            code = 1;
        }
        String versionName = MapUtils.c(project, "sc_ver_name");
        project.put("sc_ver_code", String.valueOf(code + 1));
        if (name) {
            versionName = bumpName(versionName);
            project.put("sc_ver_name", versionName);
        }
        lC.b(scId, project);
        return new String[]{String.valueOf(code + 1), versionName};
    }

    static String bumpName(String versionName) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d+)(?!.*\\d)").matcher(versionName);
        if (!m.find()) return versionName.isEmpty() ? "1.0" : versionName + ".1";
        long n = Long.parseLong(m.group(1)) + 1;
        return versionName.substring(0, m.start()) + n + versionName.substring(m.end());
    }

    // ------------------------------------------------------------------ UI

    public static void show(Activity activity, String scId, String name, Runnable onChanged) {
        HashMap<String, Object> project = lC.b(scId);
        if (project == null) return;
        String code = MapUtils.c(project, "sc_ver_code");
        String vName = MapUtils.c(project, "sc_ver_name");
        LinearLayout box = PmUi.vertical(activity, 24);
        box.addView(PmUi.text(activity, activity.getString(R.string.pm_release_current, vName, code), 18, true));
        String pending = ProjectMeta.getString(scId, "pendingChangelog", "");
        if (!pending.isEmpty()) box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_release_pending, pending)));

        MaterialSwitch autoCode = new MaterialSwitch(activity);
        autoCode.setText(R.string.pm_release_auto_code);
        autoCode.setChecked(ProjectMeta.getBool(scId, "autoBumpCode"));
        autoCode.setOnCheckedChangeListener((b, c) -> ProjectMeta.setBool(scId, "autoBumpCode", c));
        MaterialSwitch autoName = new MaterialSwitch(activity);
        autoName.setText(R.string.pm_release_auto_name);
        autoName.setChecked(ProjectMeta.getBool(scId, "autoBumpName"));
        autoName.setOnCheckedChangeListener((b, c) -> ProjectMeta.setBool(scId, "autoBumpName", c));
        MaterialSwitch archive = new MaterialSwitch(activity);
        archive.setText(R.string.pm_release_archive_exports);
        archive.setChecked(!ProjectMeta.getBool(scId, "releaseNoArchive"));
        archive.setOnCheckedChangeListener((b, c) -> ProjectMeta.setBool(scId, "releaseNoArchive", !c));
        box.addView(autoCode);
        box.addView(autoName);
        box.addView(archive);

        androidx.appcompat.app.AlertDialog[] holder = new androidx.appcompat.app.AlertDialog[1];
        LinearLayout buttons = new LinearLayout(activity);
        buttons.setOrientation(LinearLayout.VERTICAL);
        MaterialButton newVersion = new MaterialButton(activity);
        newVersion.setText(R.string.pm_release_new);
        newVersion.setIconResource(R.drawable.ic_mtrl_add);
        newVersion.setOnClickListener(v -> {
            holder[0].dismiss();
            newRelease(activity, scId, name, onChanged);
        });
        MaterialButton archiveDebug = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        archiveDebug.setText(R.string.pm_release_archive_debug);
        archiveDebug.setIconResource(R.drawable.ic_mtrl_apk_document);
        archiveDebug.setOnClickListener(v -> {
            File apk = ProjectFiles.debugApk(scId);
            if (apk == null) {
                SketchwareUtil.toastError(activity.getString(R.string.pm_release_no_debug));
                return;
            }
            holder[0].dismiss();
            PmUi.background(activity, activity.getString(R.string.pm_release_archiving), () -> archive(scId, apk), f -> {
                SketchwareUtil.toast(activity.getString(R.string.pm_release_archived, f.getName()));
                show(activity, scId, name, onChanged);
            });
        });
        buttons.addView(newVersion);
        buttons.addView(archiveDebug);
        box.addView(buttons);

        JSONArray releases = load(scId);
        box.addView(PmUi.header(activity, activity.getString(R.string.pm_release_history, releases.length())));
        if (releases.length() == 0) box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_release_none)));
        StringBuilder markdown = new StringBuilder("# ").append(name).append(" changelog\n");
        for (int i = releases.length() - 1, n = 0; i >= 0; i--, n++) {
            JSONObject r = releases.optJSONObject(i);
            if (r == null) continue;
            JSONArray files = r.optJSONArray("files");
            int fileCount = files == null ? 0 : files.length();
            String title = "v" + r.optString("versionName") + " (" + r.optString("versionCode") + ")";
            String sub = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date(r.optLong("time")))
                    + " · " + activity.getString(R.string.pm_release_files, fileCount)
                    + (r.optString("changelog").isEmpty() ? "" : "\n" + firstLine(r.optString("changelog")));
            markdown.append("\n## ").append(title).append("\n").append(r.optString("changelog")).append('\n');
            int index = i;
            box.addView(PmUi.row(activity, R.drawable.ic_mtrl_package, title, sub, PmUi.groupBackground(n, releases.length()), v -> {
                holder[0].dismiss();
                showRelease(activity, scId, name, index, onChanged);
            }), PmUi.rowParams(activity, n == 0));
        }
        holder[0] = new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.pm_release_title, name))
                .setIcon(R.drawable.ic_mtrl_package)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.common_word_close, (d, w) -> onChanged.run())
                .setNeutralButton(R.string.pm_release_copy_changelog, (d, w) -> {
                    ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE))
                            .setPrimaryClip(ClipData.newPlainText("changelog", markdown.toString()));
                    SketchwareUtil.toast(activity.getString(R.string.pm_copied));
                })
                .show();
    }

    private static String firstLine(String s) {
        int i = s.indexOf('\n');
        String l = i < 0 ? s : s.substring(0, i);
        return l.length() > 80 ? l.substring(0, 80) + "…" : l;
    }

    private static void newRelease(Activity activity, String scId, String name, Runnable onChanged) {
        HashMap<String, Object> project = lC.b(scId);
        if (project == null) return;
        int code;
        try {
            code = Integer.parseInt(MapUtils.c(project, "sc_ver_code").trim());
        } catch (NumberFormatException e) {
            code = 1;
        }
        LinearLayout box = PmUi.vertical(activity, 24);
        TextInputLayout vName = PmUi.input(activity, activity.getString(R.string.pm_release_version_name),
                bumpName(MapUtils.c(project, "sc_ver_name")), false);
        TextInputLayout vCode = PmUi.input(activity, activity.getString(R.string.pm_release_version_code), String.valueOf(code + 1), false);
        vCode.getEditText().setInputType(android.text.InputType.TYPE_CLASS_NUMBER);
        TextInputLayout changelog = PmUi.input(activity, activity.getString(R.string.pm_release_changelog), null, true);
        box.addView(vName);
        box.addView(vCode);
        box.addView(changelog);
        box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_release_new_hint)));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_release_new)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String n = PmUi.value(vName), c = PmUi.value(vCode), log = PmUi.value(changelog);
                    if (n.isEmpty() || !c.matches("\\d+")) return;
                    project.put("sc_ver_name", n);
                    project.put("sc_ver_code", c);
                    lC.b(scId, project);
                    try {
                        JSONArray releases = load(scId);
                        JSONObject r = release(releases, c, n);
                        r.put("changelog", log);
                        r.put("time", System.currentTimeMillis());
                        save(scId, releases);
                    } catch (Exception ignored) {
                    }
                    SketchwareUtil.toast(activity.getString(R.string.pm_release_saved, n, c));
                    onChanged.run();
                    show(activity, scId, name, onChanged);
                })
                .setNegativeButton(R.string.common_word_cancel, (d, w) -> show(activity, scId, name, onChanged))
                .show();
    }

    private static void showRelease(Activity activity, String scId, String name, int index, Runnable onChanged) {
        JSONArray releases = load(scId);
        JSONObject r = releases.optJSONObject(index);
        if (r == null) return;
        LinearLayout box = PmUi.vertical(activity, 24);
        TextInputLayout changelog = PmUi.input(activity, activity.getString(R.string.pm_release_changelog), r.optString("changelog"), true);
        box.addView(changelog);
        JSONArray files = r.optJSONArray("files");
        box.addView(PmUi.header(activity, activity.getString(R.string.pm_release_files, files == null ? 0 : files.length())));
        androidx.appcompat.app.AlertDialog[] holder = new androidx.appcompat.app.AlertDialog[1];
        if (files != null) {
            for (int i = 0; i < files.length(); i++) {
                File f = new File(dir(scId), files.optString(i));
                box.addView(PmUi.row(activity, f.getName().endsWith(".aab") ? R.drawable.ic_mtrl_box : R.drawable.ic_mtrl_apk_document,
                        f.getName(), f.isFile() ? ProjectFiles.formatSize(f.length()) : activity.getString(R.string.pm_release_file_missing),
                        PmUi.groupBackground(i, files.length()), v -> fileActions(activity, f)), PmUi.rowParams(activity, i == 0));
            }
        }
        holder[0] = new MaterialAlertDialogBuilder(activity)
                .setTitle("v" + r.optString("versionName") + " (" + r.optString("versionCode") + ")")
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    try {
                        r.put("changelog", PmUi.value(changelog));
                    } catch (Exception ignored) {
                    }
                    save(scId, releases);
                    show(activity, scId, name, onChanged);
                })
                .setNeutralButton(R.string.common_word_delete, (d, w) -> new MaterialAlertDialogBuilder(activity)
                        .setMessage(R.string.pm_release_delete_confirm)
                        .setPositiveButton(R.string.common_word_delete, (d2, w2) -> {
                            if (files != null) {
                                for (int i = 0; i < files.length(); i++) {
                                    //noinspection ResultOfMethodCallIgnored
                                    new File(dir(scId), files.optString(i)).delete();
                                }
                            }
                            releases.remove(index);
                            save(scId, releases);
                            show(activity, scId, name, onChanged);
                        })
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show())
                .setNegativeButton(R.string.common_word_cancel, (d, w) -> show(activity, scId, name, onChanged))
                .show();
    }

    private static void fileActions(Activity activity, File f) {
        if (!f.isFile()) return;
        List<String> items = new ArrayList<>();
        items.add(activity.getString(R.string.pm_share));
        if (f.getName().endsWith(".apk")) items.add(activity.getString(R.string.pm_install));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(f.getName())
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", f);
                    if (which == 0) {
                        activity.startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND)
                                .setType("application/octet-stream")
                                .putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), f.getName()));
                    } else {
                        activity.startActivity(new Intent(Intent.ACTION_VIEW)
                                .setDataAndType(uri, "application/vnd.android.package-archive")
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                    }
                })
                .show();
    }
}
