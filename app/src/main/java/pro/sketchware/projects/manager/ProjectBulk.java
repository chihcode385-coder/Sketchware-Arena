package pro.sketchware.projects.manager;

import android.app.Activity;
import android.os.Environment;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import a.a.a.MapUtils;
import a.a.a.lC;
import pro.sketchware.R;

/** Several projects (the selected ones, or all of them) exported into one .zip of .swb backups. */
public final class ProjectBulk {

    private ProjectBulk() {
    }

    public static File outputDir() {
        File d = new File(Environment.getExternalStorageDirectory(), "Download/Sketchware");
        //noinspection ResultOfMethodCallIgnored
        d.mkdirs();
        return d;
    }

    public static void exportAll(Activity activity) {
        List<String> ids = new ArrayList<>();
        for (HashMap<String, Object> p : lC.a()) ids.add(MapUtils.c(p, "sc_id"));
        export(activity, ids, "all-projects");
    }

    /** Background work with a progress dialog; ends with "saved to … / share". */
    public static void export(Activity activity, List<String> scIds, String label) {
        if (scIds.isEmpty()) return;
        PmUi.background(activity, activity.getString(R.string.pm_bulk_exporting, scIds.size()), () -> {
            String stamp = new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.US).format(new Date());
            File zipFile = new File(outputDir(), "sketchware-" + label + "-" + stamp + ".zip");
            File temp = new File(ProjectShare.shareDir(), "bulk-" + System.currentTimeMillis());
            //noinspection ResultOfMethodCallIgnored
            temp.mkdirs();
            List<String> failed = new ArrayList<>();
            Set<String> names = new HashSet<>();
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(zipFile))) {
                for (String scId : scIds) {
                    HashMap<String, Object> p = lC.b(scId);
                    if (p == null) continue;
                    String name = ProjectFiles.safeName(MapUtils.c(p, "my_ws_name")) + "-" + scId + ".swb";
                    if (!names.add(name)) continue;
                    File swb = new File(temp, name);
                    try {
                        ProjectFiles.createSwb(activity, scId, swb);
                    } catch (Exception e) {
                        failed.add(MapUtils.c(p, "my_ws_name") + ": " + e.getMessage());
                        continue;
                    }
                    zip.putNextEntry(new ZipEntry(name));
                    try (InputStream in = new FileInputStream(swb)) {
                        byte[] buffer = new byte[65536];
                        int n;
                        while ((n = in.read(buffer)) > 0) zip.write(buffer, 0, n);
                    }
                    zip.closeEntry();
                    //noinspection ResultOfMethodCallIgnored
                    swb.delete();
                }
            } finally {
                pro.sketchware.utility.FileUtil.deleteFile(temp.getAbsolutePath());
            }
            return new Object[]{zipFile, failed};
        }, r -> {
            File zipFile = (File) r[0];
            @SuppressWarnings("unchecked") List<String> failed = (List<String>) r[1];
            String message = activity.getString(R.string.pm_bulk_done, zipFile.getAbsolutePath(), ProjectFiles.formatSize(zipFile.length()))
                    + (failed.isEmpty() ? "" : "\n\n" + activity.getString(R.string.pm_bulk_failed) + "\n" + android.text.TextUtils.join("\n", failed));
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pm_bulk_title)
                    .setIcon(R.drawable.ic_mtrl_export)
                    .setMessage(message)
                    .setPositiveButton(R.string.common_word_ok, null)
                    .setNeutralButton(R.string.pm_share, (d, w) -> ProjectShare.shareUri(activity, zipFile, "application/zip"))
                    .show();
        });
    }
}
