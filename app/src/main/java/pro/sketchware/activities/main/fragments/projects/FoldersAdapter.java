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

    @NonNull
    @Override
    public FolderViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new FolderViewHolder(MyprojectsFolderItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
    }

    @Override
    public void onBindViewHolder(@NonNull FolderViewHolder holder, int position) {
        ProjectFoldersManager.Folder folder = shownFolders.get(position);
        Context context = holder.itemView.getContext();

        holder.itemView.setBackgroundResource(ProjectsAdapter.getShapedBackgroundForList(shownFolders, position));
        holder.binding.folderName.setText(folder.name);
        holder.binding.folderSummary.setText(buildSummary(context, folder.id));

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

        FolderViewHolder(MyprojectsFolderItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
