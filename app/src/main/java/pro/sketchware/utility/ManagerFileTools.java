package pro.sketchware.utility;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

import pro.sketchware.R;

/**
 * Sketchware Arena: what the file managers (Java/Kotlin, Assets…) share: a folder picker, moving files and folders,
 * and the multi-selection (long press → select, the toolbar shows the count and the actions).
 */
public final class ManagerFileTools {

    private ManagerFileTools() {
    }

    private static int dp(Activity a, float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics());
    }

    private static int attr(Activity a, int attr) {
        TypedValue tv = new TypedValue();
        a.getTheme().resolveAttribute(attr, tv, true);
        return tv.resourceId != 0 ? a.getColor(tv.resourceId) : tv.data;
    }

    // ------------------------------------------------------------------ folder picker

    /**
     * Lets the user browse the folders under {@code root} and pick one (a new folder can be made on the way).
     *
     * @param excluded folders that can't be opened or picked (e.g. the folders being moved)
     */
    public static void pickFolder(@NonNull Activity activity, @NonNull File root, @Nullable File start,
                                  @Nullable Collection<File> excluded, @NonNull CharSequence title,
                                  @NonNull Consumer<File> onPicked) {
        Set<String> blocked = new LinkedHashSet<>();
        if (excluded != null) for (File f : excluded) blocked.add(f.getAbsolutePath());
        File[] current = {start != null && start.isDirectory() && isInside(start, root) ? start : root};
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 20), dp(activity, 4), dp(activity, 20), 0);
        TextView path = new TextView(activity);
        path.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        path.setAlpha(0.8f);
        box.addView(path);
        ListView list = new ListView(activity);
        box.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 320)));
        List<File> entries = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        ArrayAdapter<String> adapter = new ArrayAdapter<>(activity, android.R.layout.simple_list_item_1, labels);
        list.setAdapter(adapter);
        Runnable fill = () -> {
            entries.clear();
            labels.clear();
            String relative = relativePath(root, current[0]);
            path.setText("📁 /" + relative);
            if (!current[0].getAbsolutePath().equals(root.getAbsolutePath())) {
                entries.add(current[0].getParentFile());
                labels.add("⬆  ..");
            }
            File[] children = current[0].listFiles(File::isDirectory);
            if (children != null) {
                Arrays.sort(children, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
                for (File child : children) {
                    if (blocked.contains(child.getAbsolutePath())) continue;
                    entries.add(child);
                    labels.add("📁  " + child.getName());
                }
            }
            adapter.notifyDataSetChanged();
        };
        list.setOnItemClickListener((parent, view, position, id) -> {
            current[0] = entries.get(position);
            fill.run();
        });
        fill.run();
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(R.string.manager_move_here, (d, w) -> onPicked.accept(current[0]))
                .setNeutralButton(R.string.manager_create_folder, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v ->
                OptionsBottomSheet.showTextInputDialog(activity, activity.getString(R.string.manager_create_folder),
                        activity.getString(R.string.manager_folder_name), null, false, name -> {
                            String trimmed = name.trim();
                            if (trimmed.isEmpty() || trimmed.contains("/")) return activity.getString(R.string.manage_assets_invalid_name);
                            File folder = new File(current[0], trimmed);
                            if (folder.exists() || !folder.mkdirs()) return activity.getString(R.string.manage_assets_invalid_name);
                            current[0] = folder;
                            fill.run();
                            return null;
                        })));
        dialog.show();
    }

    public static boolean isInside(@NonNull File file, @NonNull File folder) {
        String f = file.getAbsolutePath();
        String d = folder.getAbsolutePath();
        return f.equals(d) || f.startsWith(d.endsWith("/") ? d : d + "/");
    }

    public static String relativePath(@NonNull File root, @NonNull File file) {
        String r = root.getAbsolutePath();
        String f = file.getAbsolutePath();
        if (!f.startsWith(r)) return f;
        String rel = f.substring(r.length());
        while (rel.startsWith("/")) rel = rel.substring(1);
        return rel;
    }

    // ------------------------------------------------------------------ move / delete

    /**
     * Moves files and folders into {@code target}. Items already there stay, a folder can't go into itself, a taken
     * name gets " (1)".
     *
     * @param onMoved called for every moved item (old place, new place)
     * @return the errors (empty = all moved)
     */
    public static List<String> move(@NonNull List<File> items, @NonNull File target, @Nullable BiConsumer<File, File> onMoved) {
        List<String> errors = new ArrayList<>();
        if (!target.isDirectory() && !target.mkdirs()) {
            errors.add("Can't create " + target.getName());
            return errors;
        }
        for (File item : items) {
            if (!item.exists()) continue;
            File parent = item.getParentFile();
            if (parent != null && parent.getAbsolutePath().equals(target.getAbsolutePath())) continue;
            if (item.isDirectory() && isInside(target, item)) {
                errors.add(item.getName() + ": a folder can't go into itself");
                continue;
            }
            File destination = new File(target, item.getName());
            if (destination.exists()) {
                String name = item.getName();
                int dot = item.isDirectory() ? -1 : name.lastIndexOf('.');
                String base = dot > 0 ? name.substring(0, dot) : name;
                String ext = dot > 0 ? name.substring(dot) : "";
                for (int i = 1; destination.exists(); i++) destination = new File(target, base + " (" + i + ")" + ext);
            }
            boolean ok = item.renameTo(destination);
            if (!ok) {
                try {
                    FileUtil.copyDirectory(item, destination);
                    FileUtil.deleteFile(item.getAbsolutePath());
                    ok = destination.exists();
                } catch (Exception e) {
                    ok = false;
                }
            }
            if (ok) {
                if (onMoved != null) onMoved.accept(item, destination);
            } else {
                errors.add(item.getName() + ": couldn't be moved");
            }
        }
        return errors;
    }

    /** All files under a file or folder (the file itself for a file). */
    public static List<File> filesIn(@NonNull File item) {
        List<File> out = new ArrayList<>();
        if (item.isFile()) {
            out.add(item);
        } else {
            File[] children = item.listFiles();
            if (children != null) for (File c : children) out.addAll(filesIn(c));
        }
        return out;
    }

    public static void confirmDelete(@NonNull Activity activity, @NonNull List<File> items, @Nullable String extra,
                                     @NonNull Runnable onConfirmed) {
        int folders = 0;
        for (File f : items) if (f.isDirectory()) folders++;
        String message = activity.getString(R.string.manager_delete_selected_message, items.size() - folders, folders)
                + (extra == null || extra.isEmpty() ? "" : "\n\n" + extra);
        new MaterialAlertDialogBuilder(activity)
                .setIcon(R.drawable.ic_mtrl_delete)
                .setTitle(activity.getString(R.string.manager_delete_selected_title, items.size()))
                .setMessage(message)
                .setPositiveButton(R.string.common_word_delete, (d, w) -> onConfirmed.run())
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    // ------------------------------------------------------------------ multi-selection

    /** The selection of a file list: long press selects, the toolbar shows the count and the actions. */
    public static final class Selection {
        public interface Actions {
            /** the paths of the current folder, for "Select all" */
            List<String> allPaths();

            void move(List<File> files);

            void delete(List<File> files);

            /** the list must be redrawn */
            void changed();
        }

        private final Activity activity;
        private final MaterialToolbar toolbar;
        private final Actions actions;
        private final LinkedHashSet<String> paths = new LinkedHashSet<>();
        private boolean active;
        private CharSequence savedTitle;
        private CharSequence savedSubtitle;
        private Drawable savedNavigation;
        private View.OnClickListener savedNavigationListener;

        public Selection(@NonNull Activity activity, @NonNull MaterialToolbar toolbar, @NonNull Actions actions) {
            this.activity = activity;
            this.toolbar = toolbar;
            this.actions = actions;
        }

        public boolean isActive() {
            return active;
        }

        public boolean contains(String path) {
            return paths.contains(path);
        }

        public int count() {
            return paths.size();
        }

        public List<File> files() {
            List<File> files = new ArrayList<>();
            for (String p : paths) files.add(new File(p));
            return files;
        }

        /** Starts the selection with this item (long press). */
        public void start(@Nullable String path, @Nullable View.OnClickListener navigationListener) {
            if (!active) {
                active = true;
                savedTitle = toolbar.getTitle();
                savedSubtitle = toolbar.getSubtitle();
                savedNavigation = toolbar.getNavigationIcon();
                savedNavigationListener = navigationListener;
                toolbar.setNavigationIcon(R.drawable.ic_mtrl_close);
                toolbar.setNavigationOnClickListener(v -> clear());
                Menu menu = toolbar.getMenu();
                menu.clear();
                menu.add(Menu.NONE, 1, Menu.NONE, R.string.manager_select_all).setIcon(R.drawable.ic_mtrl_checklist)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                menu.add(Menu.NONE, 2, Menu.NONE, R.string.manager_move).setIcon(R.drawable.ic_mtrl_drive_file_move)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                menu.add(Menu.NONE, 3, Menu.NONE, R.string.common_word_delete).setIcon(R.drawable.ic_mtrl_delete)
                        .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
                int tint = attr(activity, com.google.android.material.R.attr.colorOnSurface);
                for (int i = 0; i < menu.size(); i++) {
                    Drawable icon = menu.getItem(i).getIcon();
                    if (icon != null) icon.mutate().setTint(tint);
                }
                toolbar.setOnMenuItemClickListener(item -> {
                    switch (item.getItemId()) {
                        case 1 -> selectAll();
                        case 2 -> {
                            if (!paths.isEmpty()) actions.move(files());
                        }
                        case 3 -> {
                            if (!paths.isEmpty()) actions.delete(files());
                        }
                        default -> {
                            return false;
                        }
                    }
                    return true;
                });
            }
            if (path != null) paths.add(path);
            update();
        }

        public void toggle(@NonNull String path) {
            if (!paths.remove(path)) paths.add(path);
            if (paths.isEmpty()) {
                clear();
            } else {
                update();
            }
        }

        public void selectAll() {
            List<String> all = actions.allPaths();
            if (paths.containsAll(all)) {
                paths.removeAll(all);
            } else {
                paths.addAll(all);
            }
            if (paths.isEmpty()) clear();
            else update();
        }

        public void clear() {
            if (!active) return;
            active = false;
            paths.clear();
            toolbar.getMenu().clear();
            toolbar.setOnMenuItemClickListener(null);
            toolbar.setTitle(savedTitle);
            toolbar.setSubtitle(savedSubtitle);
            toolbar.setNavigationIcon(savedNavigation);
            toolbar.setNavigationOnClickListener(savedNavigationListener);
            actions.changed();
        }

        /** Forgets paths that don't exist anymore (after a refresh). */
        public void prune() {
            paths.removeIf(p -> !new File(p).exists());
            if (active && paths.isEmpty()) clear();
        }

        private void update() {
            toolbar.setTitle(activity.getString(R.string.manager_selected_count, paths.size()));
            toolbar.setSubtitle(null);
            actions.changed();
        }

        /** Shows the selection state on an item card of the list. */
        public void bind(@NonNull MaterialCardView card, @NonNull String path) {
            boolean checked = active && paths.contains(path);
            card.setCheckable(active);
            card.setChecked(checked);
            card.setCardBackgroundColor(checked
                    ? ColorStateList.valueOf(attr(activity, com.google.android.material.R.attr.colorSecondaryContainer))
                    : ColorStateList.valueOf(Color.TRANSPARENT));
        }

        /** Summary of the selection, e.g. for a bottom sheet. */
        public String summary() {
            int folders = 0;
            for (String p : paths) if (new File(p).isDirectory()) folders++;
            return activity.getString(R.string.manager_selected_summary, paths.size() - folders, folders);
        }
    }

    /** Lower-case extension of a file name ("" if none). */
    public static String extension(@NonNull String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
