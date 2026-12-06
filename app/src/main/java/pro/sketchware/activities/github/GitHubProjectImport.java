package pro.sketchware.activities.github;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import mod.hey.studios.project.backup.BackupRestoreManager;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects.ImportAndroidProjectSheet;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.utility.SketchwareUtil;

/**
 * "Import as Sketchware project" of a GitHub repository: downloads the repository ZIP and
 * <ul>
 *     <li>restores the Sketchware backups (.swb) it contains, or</li>
 *     <li>imports it as an Android Studio project (converted to a Sketchware project).</li>
 * </ul>
 */
final class GitHubProjectImport {

    private GitHubProjectImport() {
    }

    /** What the repository ZIP contains. */
    static final class Contents {
        final List<String> backups = new ArrayList<>();
        boolean androidProject;
    }

    static void start(@NonNull GitHubBaseActivity activity, @NonNull GitHubClient client, @NonNull String fullName,
                      @Nullable String ref) {
        File dir = new File(activity.getCacheDir(), "github_import");
        File zip = new File(dir, fullName.replace('/', '_') + "_" + System.currentTimeMillis() + ".zip");
        SketchwareUtil.toast(activity.getString(R.string.github_downloading, fullName));
        activity.runAsync(() -> {
            if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                f.delete();
            activity.setStatus(activity.getString(R.string.github_downloading, fullName));
            client.downloadRepoZip(fullName, ref, zip);
            return inspect(zip);
        }, contents -> onDownloaded(activity, fullName, zip, contents));
    }

    static Contents inspect(File zip) throws IOException {
        Contents contents = new Contents();
        try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;
                String name = entry.getName();
                String lower = name.toLowerCase(Locale.ROOT);
                String fileName = lower.substring(lower.lastIndexOf('/') + 1);
                if (lower.endsWith(".swb")) {
                    contents.backups.add(name);
                } else if (fileName.equals("settings.gradle") || fileName.equals("settings.gradle.kts")
                        || fileName.equals("androidmanifest.xml") || fileName.equals("build.gradle")
                        || fileName.equals("build.gradle.kts")) {
                    contents.androidProject = true;
                }
            }
        }
        return contents;
    }

    private static void onDownloaded(GitHubBaseActivity activity, String fullName, File zip, Contents contents) {
        activity.setStatus(null);
        if (contents.backups.isEmpty() && !contents.androidProject) {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.github_import_project)
                    .setMessage(activity.getString(R.string.github_import_nothing, fullName))
                    .setPositiveButton(R.string.common_word_ok, null)
                    .show();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        for (String backup : contents.backups) {
            labels.add(activity.getString(R.string.github_import_restore_backup, backup.substring(backup.indexOf('/') + 1)));
            actions.add(() -> restoreBackup(activity, zip, backup));
        }
        if (contents.androidProject) {
            labels.add(activity.getString(R.string.github_import_android_project));
            actions.add(() -> importAndroidProject(activity, zip));
        }
        if (actions.size() == 1) {
            actions.get(0).run();
            return;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.github_import_project)
                .setItems(labels.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void importAndroidProject(GitHubBaseActivity activity, File zip) {
        String location = activity.getString(R.string.github_import_location);
        new ImportAndroidProjectSheet(activity, activity.getSupportFragmentManager(), ProjectFoldersManager.ROOT,
                location, scId -> SketchwareUtil.toast(activity.getString(R.string.github_import_done)))
                .showWithSource(zip);
    }

    private static void restoreBackup(GitHubBaseActivity activity, File zip, String entryName) {
        activity.runAsync(() -> {
            String simple = entryName.substring(entryName.lastIndexOf('/') + 1);
            File target = new File(GitHubClient.downloadsFolder(), simple);
            File parent = target.getParentFile();
            if (parent != null) //noinspection ResultOfMethodCallIgnored
                parent.mkdirs();
            try (ZipInputStream zis = new ZipInputStream(new BufferedInputStream(new FileInputStream(zip)))) {
                ZipEntry entry;
                while ((entry = zis.getNextEntry()) != null) {
                    if (!entry.getName().equals(entryName)) continue;
                    copy(zis, target);
                    return target;
                }
            }
            throw new IOException("Not found: " + entryName);
        }, file -> new BackupRestoreManager(activity).doRestore(file.getAbsolutePath(), true,
                () -> SketchwareUtil.toast(activity.getString(R.string.github_import_done))));
    }

    private static void copy(InputStream in, File target) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        try (OutputStream out = new FileOutputStream(target)) {
            int read;
            while ((read = in.read(buffer)) > 0) out.write(buffer, 0, read);
        }
    }
}
