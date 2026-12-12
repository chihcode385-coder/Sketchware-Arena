package pro.sketchware.projects.manager;

import android.app.Activity;
import android.graphics.Paint;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;

import java.util.List;

import pro.sketchware.R;

/** Notes and a TODO list for each project. */
public final class ProjectNotes {

    private ProjectNotes() {
    }

    public static void show(Activity activity, String scId, String name, Runnable onChanged) {
        LinearLayout box = PmUi.vertical(activity, 24);
        TextInputLayout notes = PmUi.input(activity, activity.getString(R.string.pm_notes_hint), ProjectMeta.notes(scId), true);
        box.addView(notes);

        box.addView(PmUi.header(activity, activity.getString(R.string.pm_todo_title)));
        List<ProjectMeta.Todo> todos = ProjectMeta.todos(scId);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        box.addView(list);
        Runnable[] render = new Runnable[1];
        render[0] = () -> {
            list.removeAllViews();
            for (int i = 0; i < todos.size(); i++) {
                ProjectMeta.Todo todo = todos.get(i);
                LinearLayout row = new LinearLayout(activity);
                row.setGravity(Gravity.CENTER_VERTICAL);
                MaterialCheckBox cb = new MaterialCheckBox(activity);
                cb.setText(todo.text);
                cb.setChecked(todo.done);
                strike(cb, todo.done);
                cb.setOnCheckedChangeListener((b, checked) -> {
                    todo.done = checked;
                    strike(cb, checked);
                });
                row.addView(cb, new LinearLayout.LayoutParams(0, -2, 1f));
                ImageView del = new ImageView(activity);
                del.setImageResource(R.drawable.ic_mtrl_close);
                del.setPadding(PmUi.dp(activity, 8), PmUi.dp(activity, 8), PmUi.dp(activity, 8), PmUi.dp(activity, 8));
                del.setOnClickListener(v -> {
                    todos.remove(todo);
                    render[0].run();
                });
                row.addView(del, new LinearLayout.LayoutParams(PmUi.dp(activity, 40), PmUi.dp(activity, 40)));
                list.addView(row);
            }
        };
        render[0].run();

        LinearLayout addRow = new LinearLayout(activity);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        TextInputLayout newTodo = PmUi.input(activity, activity.getString(R.string.pm_todo_new), null, false);
        addRow.addView(newTodo, new LinearLayout.LayoutParams(0, -2, 1f));
        MaterialButton add = new MaterialButton(activity);
        add.setText(R.string.pm_add);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.setMarginStart(PmUi.dp(activity, 8));
        addRow.addView(add, lp);
        add.setOnClickListener(v -> {
            String text = PmUi.value(newTodo);
            if (text.isEmpty()) return;
            todos.add(new ProjectMeta.Todo(text, false));
            newTodo.getEditText().setText("");
            render[0].run();
        });
        box.addView(addRow);

        new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.pm_notes_title, name))
                .setIcon(R.drawable.ic_mtrl_article)
                .setView(PmUi.scroll(box))
                .setPositiveButton(R.string.common_word_save, (d, w) -> {
                    String pending = PmUi.value(newTodo);
                    if (!pending.isEmpty()) todos.add(new ProjectMeta.Todo(pending, false));
                    ProjectMeta.setNotes(scId, PmUi.value(notes));
                    ProjectMeta.setTodos(scId, todos);
                    onChanged.run();
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private static void strike(MaterialCheckBox cb, boolean done) {
        cb.setPaintFlags(done ? cb.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG : cb.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);
        cb.setAlpha(done ? 0.6f : 1f);
    }
}
