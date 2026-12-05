package pro.sketchware.activities.main.fragments.projects;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.adapters.ProjectsAdapter;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import a.a.a.UiUtils;
import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetMoveToFolderBinding;
import pro.sketchware.databinding.MyprojectsFolderItemBinding;

/**
 * A bottom sheet that lets the user browse folders (including nested ones) and pick
 * where a project or a folder should be moved. Nothing is moved until "Move here" is clicked.
 */
public class MoveToFolderSheet {

    public interface OnMoveConfirmed {
        void onMove(@NonNull String targetFolderId);
    }

    public interface FolderCreator {
        /**
         * Asks the user for a name and creates a folder inside {@code parentId}, then runs {@code onCreated}.
         */
        void createFolder(@NonNull String parentId, @NonNull Runnable onCreated);
    }

    private final Activity activity;
    private final ProjectFoldersManager manager = ProjectFoldersManager.getInstance();
    private final BottomSheetDialog dialog;
    private final BottomSheetMoveToFolderBinding binding;
    private final String currentLocationId;
    private final Set<String> excludedFolderIds;
    private final List<ProjectFoldersManager.Folder> shownFolders = new ArrayList<>();
    private final FolderPickerAdapter adapter = new FolderPickerAdapter();
    private final OnBackPressedCallback navigateUpCallback = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            navigateUp();
        }
    };
    private String browsingFolderId;

    /**
     * @param title             sheet title, e.g. "Move project"
     * @param itemName          name of the project/folder being moved
     * @param currentLocationId the folder the item is in right now ({@link ProjectFoldersManager#ROOT} for none)
     * @param excludedFolderIds folders that can't be opened or picked (e.g. a folder being moved and its sub-folders)
     * @param folderCreator     used by the "New folder" button, can be null to hide it
     * @param onMoveConfirmed   called with the picked folder when the user clicks "Move here"
     */
    public MoveToFolderSheet(@NonNull Activity activity,
                             @NonNull String title,
                             @NonNull String itemName,
                             @NonNull String currentLocationId,
                             @Nullable Set<String> excludedFolderIds,
                             @Nullable FolderCreator folderCreator,
                             @NonNull OnMoveConfirmed onMoveConfirmed) {
        this.activity = activity;
        this.currentLocationId = currentLocationId;
        this.excludedFolderIds = excludedFolderIds == null ? Collections.emptySet() : excludedFolderIds;

        dialog = new BottomSheetDialog(activity);
        binding = BottomSheetMoveToFolderBinding.inflate(LayoutInflater.from(activity));
        dialog.setContentView(binding.getRoot());
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        dialog.getBehavior().setSkipCollapsed(true);
        dialog.getOnBackPressedDispatcher().addCallback(navigateUpCallback);

        binding.title.setText(title);
        binding.itemName.setText(itemName);
        binding.folders.setAdapter(adapter);
        binding.pickerBack.setOnClickListener(v -> navigateUp());
        binding.cancel.setOnClickListener(v -> dialog.dismiss());
        binding.confirm.setOnClickListener(v -> {
            if (!canMoveHere()) return;
            dialog.dismiss();
            onMoveConfirmed.onMove(browsingFolderId);
        });

        if (folderCreator == null) {
            binding.newFolder.setVisibility(View.GONE);
        } else {
            binding.newFolder.setOnClickListener(v ->
                    folderCreator.createFolder(browsingFolderId, () -> browse(browsingFolderId)));
        }
    }

    public void show() {
        // Start where the item currently is, so it's easy to move it one level up or down
        String start = manager.folderExists(currentLocationId) && !excludedFolderIds.contains(currentLocationId)
                ? currentLocationId : ProjectFoldersManager.ROOT;
        browse(start);
        dialog.show();
    }

    private void browse(@NonNull String folderId) {
        if (!ProjectFoldersManager.isRoot(folderId) && !manager.folderExists(folderId)) {
            folderId = ProjectFoldersManager.ROOT;
        }
        browsingFolderId = folderId;
        boolean isRoot = ProjectFoldersManager.isRoot(folderId);

        shownFolders.clear();
        shownFolders.addAll(manager.getChildFolders(folderId));
        adapter.notifyDataSetChanged();
        binding.folders.scrollToPosition(0);

        binding.pickerBack.setVisibility(isRoot ? View.GONE : View.VISIBLE);
        binding.location.setText(buildPath(folderId));
        binding.empty.setVisibility(shownFolders.isEmpty() ? View.VISIBLE : View.GONE);

        boolean alreadyHere = folderId.equals(currentLocationId);
        binding.locationHint.setVisibility(alreadyHere ? View.VISIBLE : View.GONE);
        binding.confirm.setEnabled(canMoveHere());
        navigateUpCallback.setEnabled(!isRoot);
    }

    private boolean canMoveHere() {
        return !browsingFolderId.equals(currentLocationId) && !excludedFolderIds.contains(browsingFolderId);
    }

    private void navigateUp() {
        ProjectFoldersManager.Folder folder = manager.getFolder(browsingFolderId);
        browse(folder == null ? ProjectFoldersManager.ROOT : folder.parentId);
    }

    private String buildPath(String folderId) {
        StringBuilder path = new StringBuilder(activity.getString(R.string.common_word_projects));
        for (String name : manager.getPathNames(folderId)) {
            path.append(" / ").append(name);
        }
        return path.toString();
    }

    private class FolderPickerAdapter extends RecyclerView.Adapter<FolderPickerAdapter.ViewHolder> {

        @NonNull
        @Override
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new ViewHolder(MyprojectsFolderItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            ProjectFoldersManager.Folder folder = shownFolders.get(position);
            boolean excluded = excludedFolderIds.contains(folder.id);

            holder.itemView.setBackgroundResource(ProjectsAdapter.getShapedBackgroundForList(shownFolders, position));
            holder.binding.folderName.setText(folder.name);
            holder.binding.folderSummary.setText(excluded
                    ? activity.getString(R.string.project_folders_cant_move_inside_itself)
                    : FoldersAdapter.buildSummary(activity, folder.id));

            // In the picker the trailing icon just indicates "open"
            holder.binding.more.setImageResource(R.drawable.ic_mtrl_arrow_right);
            holder.binding.more.setClickable(false);
            holder.binding.more.setBackground(null);

            holder.itemView.setAlpha(excluded ? 0.38f : 1f);
            holder.itemView.setEnabled(!excluded);
            holder.itemView.setOnClickListener(excluded ? null : v -> {
                if (!UiUtils.a()) browse(folder.id);
            });
            holder.itemView.setClickable(!excluded);
        }

        @Override
        public int getItemCount() {
            return shownFolders.size();
        }

        class ViewHolder extends RecyclerView.ViewHolder {
            final MyprojectsFolderItemBinding binding;

            ViewHolder(MyprojectsFolderItemBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
