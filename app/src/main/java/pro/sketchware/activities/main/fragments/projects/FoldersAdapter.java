package pro.sketchware.activities.main.fragments.projects;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.adapters.ProjectsAdapter;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import a.a.a.UiUtils;
import pro.sketchware.R;
import pro.sketchware.databinding.MyprojectsFolderItemBinding;

/**
 * Shows the folders of the current location on the Projects screen.
 */
public class FoldersAdapter extends RecyclerView.Adapter<FoldersAdapter.FolderViewHolder> {

    public interface Listener {
        void onFolderClicked(@NonNull ProjectFoldersManager.Folder folder);

        void onFolderOptionsClicked(@NonNull ProjectFoldersManager.Folder folder);
    }

    private final Listener listener;
    private final List<ProjectFoldersManager.Folder> allFolders = new ArrayList<>();
    private final List<ProjectFoldersManager.Folder> shownFolders = new ArrayList<>();
    private String query = "";

    public FoldersAdapter(@NonNull Listener listener) {
        this.listener = listener;
    }

    public void setFolders(@NonNull List<ProjectFoldersManager.Folder> folders) {
        allFolders.clear();
        allFolders.addAll(folders);
        applyFilter();
    }

    public void filterData(String newQuery) {
        query = newQuery == null ? "" : newQuery.trim();
        applyFilter();
    }

    private void applyFilter() {
        shownFolders.clear();
        if (query.isEmpty()) {
            shownFolders.addAll(allFolders);
        } else {
            String lower = query.toLowerCase(Locale.ROOT);
            for (ProjectFoldersManager.Folder folder : allFolders) {
                if (folder.name.toLowerCase(Locale.ROOT).contains(lower)) {
                    shownFolders.add(folder);
                }
            }
        }
        notifyDataSetChanged();
    }

    @Override
    public int getItemViewType(int position) {
        return pro.sketchware.projects.manager.ProjectManagerUi.isGrid() ? 1 : 0;
    }

    @NonNull
    @Override
    public FolderViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new FolderViewHolder(viewType == 1
                ? MyprojectsFolderItemBinding.bind(LayoutInflater.from(parent.getContext()).inflate(R.layout.myprojects_folder_grid_item, parent, false))
                : MyprojectsFolderItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull FolderViewHolder holder, int position) {
        ProjectFoldersManager.Folder folder = shownFolders.get(position);
        Context context = holder.itemView.getContext();

        holder.itemView.setBackgroundResource(pro.sketchware.projects.manager.ProjectManagerUi.isGrid() ? R.drawable.project_item_shape_alone : ProjectsAdapter.getShapedBackgroundForList(shownFolders, position));
        holder.binding.folderName.setText(folder.name);
        holder.binding.folderSummary.setText(buildSummary(context, folder.id));
        bindIcon(holder, folder);

        holder.binding.getRoot().setOnClickListener(v -> {
            if (!UiUtils.a()) {
                listener.onFolderClicked(folder);
            }
        });
        holder.binding.getRoot().setOnLongClickListener(v -> {
            listener.onFolderOptionsClicked(folder);
            return true;
        });
        holder.binding.more.setOnClickListener(v -> {
            UiUtils.a(v);
            listener.onFolderOptionsClicked(folder);
        });
    }

    private static final android.util.LruCache<String, android.graphics.Bitmap> ICONS = new android.util.LruCache<>(32);

    /** Shows the folder's own icon (an image the user picked) or the default folder icon. */
    private static void bindIcon(@NonNull FolderViewHolder holder, @NonNull ProjectFoldersManager.Folder folder) {
        android.widget.ImageView icon = holder.binding.folderIcon;
        java.io.File file = ProjectFoldersManager.getInstance().getIconFile(folder);
        android.graphics.Bitmap bitmap = null;
        if (file != null) {
            bitmap = ICONS.get(file.getPath());
            if (bitmap == null) {
                bitmap = decodeIcon(file, 256);
                if (bitmap != null) ICONS.put(file.getPath(), bitmap);
            }
        }
        ViewGroup.LayoutParams params = icon.getLayoutParams();
        if (bitmap != null) {
            params.width = ViewGroup.LayoutParams.MATCH_PARENT;
            params.height = ViewGroup.LayoutParams.MATCH_PARENT;
            icon.setLayoutParams(params);
            icon.setScaleType(android.widget.ImageView.ScaleType.CENTER_CROP);
            androidx.core.widget.ImageViewCompat.setImageTintList(icon, null);
            icon.setImageBitmap(bitmap);
        } else {
            int size = (int) (30 * icon.getResources().getDisplayMetrics().density);
            params.width = size;
            params.height = size;
            icon.setLayoutParams(params);
            icon.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
            androidx.core.widget.ImageViewCompat.setImageTintList(icon, holder.defaultIconTint);
            icon.setImageResource(R.drawable.ic_mtrl_folder);
        }
    }

    /** Decodes an image file, scaled down so its biggest side is at most about {@code maxSize} pixels. */
    @androidx.annotation.Nullable
    public static android.graphics.Bitmap decodeIcon(@NonNull java.io.File file, int maxSize) {
        try {
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            android.graphics.BitmapFactory.decodeFile(file.getPath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            android.graphics.BitmapFactory.Options options = new android.graphics.BitmapFactory.Options();
            options.inSampleSize = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (options.inSampleSize * 2) >= maxSize) {
                options.inSampleSize *= 2;
            }
            return android.graphics.BitmapFactory.decodeFile(file.getPath(), options);
        } catch (Throwable t) {
            return null;
        }
    }

    public static String buildSummary(Context context, String folderId) {
        ProjectFoldersManager manager = ProjectFoldersManager.getInstance();
        int projects = manager.countProjects(folderId);
        int subFolders = manager.countSubFolders(folderId);
        if (projects == 0 && subFolders == 0) {
            return context.getString(R.string.project_folders_empty_summary);
        }
        String projectsText = context.getResources().getQuantityString(R.plurals.project_folders_project_count, projects, projects);
        if (subFolders == 0) return projectsText;
        String foldersText = context.getResources().getQuantityString(R.plurals.project_folders_folder_count, subFolders, subFolders);
        if (projects == 0) return foldersText;
        return projectsText + " \u00B7 " + foldersText;
    }

    @Override
    public int getItemCount() {
        return shownFolders.size();
    }

    public static class FolderViewHolder extends RecyclerView.ViewHolder {
        final MyprojectsFolderItemBinding binding;
        final android.content.res.ColorStateList defaultIconTint;

        FolderViewHolder(MyprojectsFolderItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
            defaultIconTint = androidx.core.widget.ImageViewCompat.getImageTintList(binding.folderIcon);
        }
    }
}
