package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;

import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;

/** Colored tags: choosing the tags of projects, creating / editing / deleting tags. */
public final class ProjectTagsUi {

    private ProjectTagsUi() {
    }

    /** Tags of one or several projects (several: the checked tags are added to all of them). */
    public static void pick(Activity activity, List<String> scIds, String title, Runnable onChanged) {
        List<ProjectMeta.Tag> tags = ProjectMeta.tags();
        LinearLayout box = PmUi.vertical(activity, 24);
        List<MaterialCheckBox> checks = new ArrayList<>();
        List<String> current = scIds.size() == 1 ? ProjectMeta.projectTags(scIds.get(0)) : new ArrayList<>();
        if (tags.isEmpty()) box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_tags_none)));
        for (ProjectMeta.Tag tag : tags) {
            MaterialCheckBox cb = new MaterialCheckBox(activity);
            cb.setText(tag.name);
            cb.setButtonTintList(ColorStateList.valueOf(tag.color));
            cb.setChecked(current.contains(tag.id));
            box.addView(cb);
            checks.add(cb);
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setIcon(R.drawable.ic_mtrl_label)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    for (String scId : scIds) {
                        List<String> ids = scIds.size() == 1 ? new ArrayList<>() : ProjectMeta.projectTags(scId);
                        for (int i = 0; i < tags.size(); i++) {
                            String id = tags.get(i).id;
                            if (checks.get(i).isChecked() && !ids.contains(id)) ids.add(id);
                        }
                        ProjectMeta.setProjectTags(scId, ids);
                    }
                    onChanged.run();
                })
                .setNeutralButton(R.string.pm_tags_new, (d, w) -> edit(activity, null, () -> pick(activity, scIds, title, onChanged)))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    /** All tags, to rename / recolor / delete them. */
    public static void manage(Activity activity, Runnable onChanged) {
        List<ProjectMeta.Tag> tags = ProjectMeta.tags();
        LinearLayout box = PmUi.vertical(activity, 16);
        androidx.appcompat.app.AlertDialog[] holder = new androidx.appcompat.app.AlertDialog[1];
        if (tags.isEmpty()) box.addView(PmUi.secondary(activity, activity.getString(R.string.pm_tags_none)));
        for (int i = 0; i < tags.size(); i++) {
            ProjectMeta.Tag tag = tags.get(i);
            LinearLayout row = PmUi.row(activity, R.drawable.ic_mtrl_label, tag.name, null, PmUi.groupBackground(i, tags.size()), v -> {
                holder[0].dismiss();
                edit(activity, tag, () -> {
                    onChanged.run();
                    manage(activity, onChanged);
                });
            });
            ((ImageView) row.getChildAt(0)).setImageTintList(ColorStateList.valueOf(tag.color));
            box.addView(row, PmUi.rowParams(activity, i == 0));
        }
        holder[0] = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.pm_tags_manage)
                .setIcon(R.drawable.ic_mtrl_label)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.common_word_close, null)
                .setNeutralButton(R.string.pm_tags_new, (d, w) -> edit(activity, null, () -> {
                    onChanged.run();
                    manage(activity, onChanged);
                }))
                .show();
    }

    /** Create ({@code tag} null) or edit a tag. */
    public static void edit(Activity activity, ProjectMeta.Tag tag, Runnable onDone) {
        LinearLayout box = PmUi.vertical(activity, 24);
        TextInputLayout name = PmUi.input(activity, activity.getString(R.string.pm_tags_name), tag == null ? null : tag.name, false);
        box.addView(name);
        int[] color = {tag == null ? ProjectMeta.TAG_COLORS[ProjectMeta.tags().size() % ProjectMeta.TAG_COLORS.length] : tag.color};
        LinearLayout colors = new LinearLayout(activity);
        colors.setGravity(Gravity.CENTER_VERTICAL);
        colors.setPadding(0, PmUi.dp(activity, 16), 0, 0);
        List<View> dots = new ArrayList<>();
        for (int c : ProjectMeta.TAG_COLORS) {
            View dot = new View(activity);
            dot.setBackground(PmUi.pill(c, PmUi.dp(activity, 100)));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, PmUi.dp(activity, 26), 1f);
            lp.setMargins(PmUi.dp(activity, 3), 0, PmUi.dp(activity, 3), 0);
            dot.setOnClickListener(v -> {
                color[0] = c;
                for (View d : dots) d.setScaleX(1f);
                for (View d : dots) d.setScaleY(1f);
                v.setScaleX(0.7f);
                v.setScaleY(0.7f);
            });
            if (c == color[0]) {
                dot.setScaleX(0.7f);
                dot.setScaleY(0.7f);
            }
            dots.add(dot);
            colors.addView(dot, lp);
        }
        box.addView(colors);
        MaterialAlertDialogBuilder b = new MaterialAlertDialogBuilder(activity)
                .setTitle(tag == null ? R.string.pm_tags_new : R.string.pm_tags_edit)
                .setView(box)
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String n = PmUi.value(name);
                    if (n.isEmpty()) return;
                    if (tag == null) ProjectMeta.addTag(n, color[0]);
                    else ProjectMeta.updateTag(tag.id, n, color[0]);
                    onDone.run();
                })
                .setNegativeButton(R.string.common_word_cancel, null);
        if (tag != null) {
            b.setNeutralButton(R.string.common_word_delete, (d, w) -> {
                ProjectMeta.deleteTag(tag.id);
                onDone.run();
            });
        }
        b.show();
    }
}
