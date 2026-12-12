package pro.sketchware.projects.manager;

import android.app.Activity;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Environment;
import android.util.Log;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;

import androidx.annotation.Nullable;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import org.json.JSONObject;

import java.io.File;
import java.nio.file.Files;
import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import a.a.a.MapUtils;
import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.activities.main.fragments.projects.ProjectsFragment;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Scheduled automatic backups (daily / weekly) of the projects that changed, as .swb files in a private GitHub
 * repository ({@code <user>/sketchware-backups}); the repository's history keeps the older versions. One-tap restore.
 */
public final class AutoBackup extends JobService {

    private static final String TAG = "AutoBackup";
    private static final int JOB_ID = 0x5B4C;
    public static final String REPO = "sketchware-backups";

    public static final String OFF = "off", DAILY = "daily", WEEKLY = "weekly";

    // ------------------------------------------------------------------ scheduling

    public static String interval() {
        return ProjectMeta.getSetting("autoBackup", OFF);
    }

    public static void schedule(Context context) {
        JobScheduler scheduler = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
        if (scheduler == null) return;
        String interval = interval();
        if (OFF.equals(interval)) {
            scheduler.cancel(JOB_ID);
            return;
        }
        long period = WEEKLY.equals(interval) ? 7L * 24 * 3600_000L : 24L * 3600_000L;
        boolean wifi = !"false".equals(ProjectMeta.getSetting("autoBackupWifi", "true"));
        JobInfo.Builder builder = new JobInfo.Builder(JOB_ID, new ComponentName(context, AutoBackup.class))
                .setPeriodic(period)
                .setRequiredNetworkType(wifi ? JobInfo.NETWORK_TYPE_UNMETERED : JobInfo.NETWORK_TYPE_ANY)
                .setPersisted(true);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setRequiresBatteryNotLow(true);
        try {
            scheduler.schedule(builder.build());
        } catch (Exception e) {
            Log.w(TAG, "Couldn't schedule the backup", e);
        }
    }

    // ------------------------------------------------------------------ job

    private volatile Thread worker;

    @Override
    public boolean onStartJob(JobParameters params) {
        worker = new Thread(() -> {
            try {
                if (canReadStorage()) run(getApplicationContext(), false, null);
            } catch (Throwable t) {
                Log.w(TAG, "Automatic backup failed", t);
                ProjectMeta.setSetting("autoBackupStatus", "❌ " + DateFormat.getDateTimeInstance().format(new Date()) + ": " + t.getMessage());
            }
            jobFinished(params, false);
        }, "AutoBackup");
        worker.start();
        return true;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        Thread t = worker;
        if (t != null) t.interrupt();
        return true;
    }

    private boolean canReadStorage() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) return Environment.isExternalStorageManager()
                || checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED;
        return checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    public interface Progress {
        void onProgress(String message);
    }

    /** Backs up the changed projects (all of them with {@code force}). Background thread. Returns how many were uploaded. */
    public static int run(Context context, boolean force, @Nullable Progress progress) throws Exception {
        GitHubClient client = GitHubClient.get(context);
        if (!client.isSignedIn()) throw new Exception(context.getString(R.string.build_system_github_sign_in));
        JSONObject user = client.getCachedUser();
        if (user == null) user = client.fetchUser();
        String login = user.getString("login");
        JSONObject repo;
        try {
            repo = client.getRepo(login + "/" + REPO);
        } catch (GitHubClient.ApiException e) {
            if (e.code != 404) throw e;
            repo = client.createRepo(REPO, "Automatic backups of my Sketchware projects (Sketchware Arena)", true, true);
        }
        String fullName = repo.getString("full_name");
        String branch = repo.optString("default_branch", "main");
        for (int i = 0; i < 20 && client.getBranchSha(fullName, branch) == null; i++) Thread.sleep(1500);

        int uploaded = 0;
        List<String> failed = new ArrayList<>();
        File temp = new File(ProjectShare.shareDir(), "autobackup");
        //noinspection ResultOfMethodCallIgnored
        temp.mkdirs();
        for (HashMap<String, Object> project : lC.a()) {
            if (Thread.currentThread().isInterrupted()) break;
            String scId = MapUtils.c(project, "sc_id");
            String name = MapUtils.c(project, "my_ws_name");
            long modified = ProjectFiles.lastModified(scId);
            if (!force && modified <= ProjectMeta.getLong(scId, "backupModified")) continue;
            if (progress != null) progress.onProgress(context.getString(R.string.pm_backup_progress, name));
            File swb = new File(temp, ProjectFiles.safeName(name) + "-" + scId + ".swb");
            try {
                ProjectFiles.createSwb(context, scId, swb);
                Map<String, GitHubClient.Change> changes = new LinkedHashMap<>();
                changes.put(swb.getName(), GitHubClient.Change.content(Files.readAllBytes(swb.toPath())));
                client.commit(fullName, branch, changes, "Backup " + name + " (" + scId + ")", null);
                ProjectMeta.setLong(scId, "backupModified", modified);
                ProjectMeta.setLong(scId, "backupTime", System.currentTimeMillis());
                uploaded++;
            } catch (Exception e) {
                Log.w(TAG, "Backup of " + scId + " failed", e);
                failed.add(name + ": " + e.getMessage());
            } finally {
                //noinspection ResultOfMethodCallIgnored
                swb.delete();
            }
        }
        String time = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(new Date());
        ProjectMeta.setSetting("autoBackupLast", String.valueOf(System.currentTimeMillis()));
        ProjectMeta.setSetting("autoBackupStatus", (failed.isEmpty() ? "✅ " : "⚠️ ") + time + " · "
                + context.getString(R.string.pm_backup_status_count, uploaded) + (failed.isEmpty() ? "" : "\n" + android.text.TextUtils.join("\n", failed)));
        return uploaded;
    }

    // ------------------------------------------------------------------ UI

    public static void showSettings(ProjectsFragment fragment) {
        Activity activity = fragment.requireActivity();
        LinearLayout box = PmUi.vertical(activity, 24);
        box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_backup_description, REPO)));
        RadioGroup group = new RadioGroup(activity);
        String[] values = {OFF, DAILY, WEEKLY};
        int[] labels = {R.string.pm_backup_off, R.string.pm_backup_daily, R.string.pm_backup_weekly};
        String current = interval();
        for (int i = 0; i < values.length; i++) {
            RadioButton rb = new RadioButton(activity);
            rb.setId(1000 + i);
            rb.setText(labels[i]);
            rb.setChecked(values[i].equals(current));
            group.addView(rb);
        }
        box.addView(group);
        MaterialSwitch wifi = new MaterialSwitch(activity);
        wifi.setText(R.string.pm_backup_wifi);
        wifi.setChecked(!"false".equals(ProjectMeta.getSetting("autoBackupWifi", "true")));
        box.addView(wifi);
        String status = ProjectMeta.getSetting("autoBackupStatus", "");
        box.addView(PmUi.header(activity, activity.getString(R.string.pm_backup_last)));
        box.addView(PmUi.secondary(activity, status.isEmpty() ? activity.getString(R.string.pm_never) : status));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_backup_title)
                .setIcon(R.drawable.ic_mtrl_cloud_upload)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    int checked = group.getCheckedRadioButtonId() - 1000;
                    String value = checked >= 0 && checked < values.length ? values[checked] : OFF;
                    if (!OFF.equals(value) && !ProjectSync.ensureSignedIn(activity)) return;
                    ProjectMeta.setSetting("autoBackup", value);
                    ProjectMeta.setSetting("autoBackupWifi", String.valueOf(wifi.isChecked()));
                    schedule(activity);
                    SketchwareUtil.toast(activity.getString(R.string.pm_backup_saved));
                })
                .setNeutralButton(R.string.pm_backup_now, (d, w) -> backupNow(activity))
                .setNegativeButton(R.string.pm_backup_restore, (d, w) -> restore(fragment))
                .show();
    }

    public static void backupNow(Activity activity) {
        if (!ProjectSync.ensureSignedIn(activity)) return;
        PmUi.background(activity, activity.getString(R.string.pm_backup_running), () -> run(activity, false, null),
                n -> new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.pm_backup_title)
                        .setMessage(ProjectMeta.getSetting("autoBackupStatus", activity.getString(R.string.pm_backup_status_count, n)))
                        .setPositiveButton(R.string.common_word_ok, null)
                        .show());
    }

    /** One-tap restore: the backups in the repository, newest first. */
    public static void restore(ProjectsFragment fragment) {
        Activity activity = fragment.requireActivity();
        if (!ProjectSync.ensureSignedIn(activity)) return;
        GitHubClient client = GitHubClient.get(activity);
        PmUi.background(activity, activity.getString(R.string.pm_backup_listing), () -> {
            JSONObject user = client.getCachedUser();
            if (user == null) user = client.fetchUser();
            String fullName = user.getString("login") + "/" + REPO;
            JSONObject repo;
            try {
                repo = client.getRepo(fullName);
            } catch (GitHubClient.ApiException e) {
                if (e.code == 404) throw new Exception(activity.getString(R.string.pm_backup_no_repo));
                throw e;
            }
            String branch = repo.optString("default_branch", "main");
            return new Object[]{fullName, ProjectSync.swbFiles(client, fullName, branch)};
        }, r -> {
            String fullName = (String) r[0];
            @SuppressWarnings("unchecked") List<JSONObject> files = (List<JSONObject>) r[1];
            if (files.isEmpty()) {
                SketchwareUtil.toast(activity.getString(R.string.pm_backup_empty));
                return;
            }
            Collections.sort(files, (a, b) -> a.optString("name").compareToIgnoreCase(b.optString("name")));
            LinearLayout box = PmUi.vertical(activity, 24);
            List<MaterialCheckBox> checks = new ArrayList<>();
            for (JSONObject f : files) {
                MaterialCheckBox cb = new MaterialCheckBox(activity);
                cb.setText(f.optString("name") + "  (" + ProjectFiles.formatSize(f.optLong("size")) + ")");
                box.addView(cb);
                checks.add(cb);
            }
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pm_backup_restore)
                    .setView(PmUi.scroll(box))
                    .setPositiveButton(R.string.pm_backup_restore_selected, (d, w) -> {
                        List<JSONObject> chosen = new ArrayList<>();
                        for (int i = 0; i < checks.size(); i++) if (checks.get(i).isChecked()) chosen.add(files.get(i));
                        if (chosen.isEmpty()) return;
                        PmUi.background(activity, activity.getString(R.string.pm_import_downloading), () -> {
                            List<File> local = new ArrayList<>();
                            File dir = new File(ProjectShare.shareDir(), "import-" + System.currentTimeMillis());
                            for (JSONObject f : chosen) {
                                File out = new File(dir, f.optString("name"));
                                client.downloadBlob(fullName, f.getString("sha"), out);
                                local.add(out);
                            }
                            return local;
                        }, local -> ProjectShare.restoreList(fragment, local));
                    })
                    .setNeutralButton(R.string.pm_backup_open_repo, (d, w) -> activity.startActivity(
                            new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/" + fullName))))
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
    }
}
