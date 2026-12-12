package pro.sketchware.projects.manager;

import android.app.Activity;
import android.widget.LinearLayout;

import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.List;

import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects.ProjectsFragment;
import pro.sketchware.utility.SketchwareUtil;

/** The trash: deleted projects are kept 30 days and can be restored. */
public final class ProjectTrashUi {

    private ProjectTrashUi() {
    }

    public static void show(ProjectsFragment fragment) {
        Activity activity = fragment.requireActivity();
        PmUi.background(activity, activity.getString(R.string.pm_trash_loading), () -> {
            ProjectTrash.purgeExpired();
            return new Object[]{ProjectTrash.list(), ProjectTrash.totalSize()};
        }, r -> {
            @SuppressWarnings("unchecked") List<ProjectTrash.Entry> entries = (List<ProjectTrash.Entry>) r[0];
            long size = (Long) r[1];
            LinearLayout box = PmUi.vertical(activity, 20);
            box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_trash_description,
                    entries.size(), ProjectFiles.formatSize(size))));
            MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.pm_trash)
                    .setIcon(R.drawable.ic_mtrl_delete)
                    .setView(PmUi.scroll(box))
                    .setPositiveButton(R.string.common_word_close, null);
            if (!entries.isEmpty()) {
                builder.setNegativeButton(R.string.pm_trash_empty, (d, w) -> new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.pm_trash_empty)
                        .setMessage(activity.getString(R.string.pm_trash_empty_message, entries.size()))
                        .setPositiveButton(R.string.common_word_delete, (d2, w2) -> PmUi.background(activity,
                                activity.getString(R.string.pm_trash_deleting), () -> {
                                    for (ProjectTrash.Entry e : entries) ProjectTrash.deleteForever(e);
                                    return entries.size();
                                }, n -> SketchwareUtil.toast(activity.getString(R.string.pm_trash_emptied))))
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show());
            }
            AlertDialog dialog = builder.show();
            if (entries.isEmpty()) {
                box.addView(PmUi.text(activity, activity.getString(R.string.pm_trash_none), 15, false));
                return;
            }
            for (int i = 0; i < entries.size(); i++) {
                ProjectTrash.Entry e = entries.get(i);
                String subtitle = e.packageName + "\n" + activity.getString(R.string.pm_trash_entry,
                        PmUi.ago(activity, e.deletedAt), e.daysLeft(), ProjectFiles.formatSize(ProjectFiles.size(e.dir)));
                LinearLayout row = PmUi.row(activity, R.drawable.ic_mtrl_history, e.name + " (" + e.scId + ")", subtitle,
                        PmUi.groupBackground(i, entries.size()), v -> {
                            dialog.dismiss();
                            new MaterialAlertDialogBuilder(activity)
                                    .setTitle(e.name)
                                    .setMessage(activity.getString(R.string.pm_trash_entry_message, e.daysLeft()))
                                    .setPositiveButton(R.string.pm_trash_restore, (d, w) -> PmUi.background(activity,
                                            activity.getString(R.string.pm_trash_restoring), () -> ProjectTrash.restore(e), scId -> {
                                                SketchwareUtil.toast(activity.getString(R.string.pm_trash_restored, e.name));
                                                fragment.refreshProjectsList();
                                            }))
                                    .setNeutralButton(R.string.pm_trash_delete_forever, (d, w) -> PmUi.background(activity,
                                            activity.getString(R.string.pm_trash_deleting), () -> {
                                                ProjectTrash.deleteForever(e);
                                                return true;
                                            }, ok -> show(fragment)))
                                    .setNegativeButton(R.string.common_word_cancel, (d, w) -> show(fragment))
                                    .show();
                        });
                box.addView(row, PmUi.rowParams(activity, i == 0));
            }
        });
    }
}
