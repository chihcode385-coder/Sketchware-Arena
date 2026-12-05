package pro.sketchware.activities.blocksmanager;

import android.app.Activity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetMoveBlockFolderBinding;
import pro.sketchware.databinding.ItemMoveBlockFolderBinding;

/**
 * Bottom sheet listing all Block Manager folders as a tree. The user picks a folder and taps ✓ at the top
 * to move the palette(s)/folder there.
 */
public class MoveToBlockFolderSheet {

    public interface OnMove {
        void onMove(@NonNull String targetFolderId);
    }

    public interface FolderCreator {
        void createFolder(@NonNull String parentId, @NonNull Runnable onCreated);
    }

    private record Row(String folderId, String name, int depth) {
    }

    private final Activity activity;
    private final BlockFoldersStore store;
    private final String currentFolderId;
    private final Set<String> excluded;
    private final OnMove onMove;
    private final BottomSheetDialog dialog;
    private final BottomSheetMoveBlockFolderBinding binding;
    private final List<Row> rows = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private String selectedId;

    /**
     * @param currentFolderId folder the items are in now (can't be picked)
     * @param excluded        folders that can't be picked, e.g. a moved folder and its sub-folders
     */
    public MoveToBlockFolderSheet(@NonNull Activity activity, @NonNull BlockFoldersStore store,
                                  @NonNull String title, @NonNull String subtitle,
                                  @NonNull String currentFolderId, @Nullable Set<String> excluded,
                                  @Nullable FolderCreator folderCreator, @NonNull OnMove onMove) {
        this.activity = activity;
        this.store = store;
        this.currentFolderId = currentFolderId;
        this.excluded = excluded == null ? Collections.emptySet() : excluded;
        this.onMove = onMove;

        dialog = new BottomSheetDialog(activity);
        binding = BottomSheetMoveBlockFolderBinding.inflate(LayoutInflater.from(activity));
        dialog.setContentView(binding.getRoot());
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        dialog.getBehavior().setSkipCollapsed(true);

        binding.title.setText(title);
        binding.subtitle.setText(subtitle);
        binding.folders.setAdapter(adapter);
        binding.confirm.setOnClickListener(v -> {
            if (selectedId == null || !canPick(selectedId)) return;
            dialog.dismiss();
            onMove.onMove(selectedId);
        });
        if (folderCreator == null) {
            binding.newFolder.setVisibility(View.GONE);
        } else {
            binding.newFolder.setOnClickListener(v -> {
                String parent = selectedId != null && canPick(selectedId) ? selectedId : BlockFoldersStore.ROOT;
                folderCreator.createFolder(parent, this::rebuild);
            });
        }
    }

    public void show() {
        rebuild();
        dialog.show();
    }

    private void rebuild() {
        rows.clear();
        rows.add(new Row(BlockFoldersStore.ROOT, activity.getString(R.string.block_folders_root), 0));
        addChildren(BlockFoldersStore.ROOT, 1);
        if (selectedId != null && !BlockFoldersStore.isRoot(selectedId) && !store.exists(selectedId)) selectedId = null;
        adapter.notifyDataSetChanged();
        updateSelection();
    }

    private void addChildren(String parentId, int depth) {
        if (depth > 30) return;
        for (BlockFoldersStore.Folder folder : store.getChildren(parentId)) {
            rows.add(new Row(folder.id, folder.name, depth));
            addChildren(folder.id, depth + 1);
        }
    }

    private boolean canPick(String id) {
        return !id.equals(currentFolderId) && !excluded.contains(id);
    }

    private void updateSelection() {
        boolean valid = selectedId != null && canPick(selectedId);
        binding.confirm.setEnabled(valid);
        if (valid) {
            binding.selectedTarget.setText(activity.getString(R.string.block_folders_move_to, buildPath(selectedId)));
        } else {
            binding.selectedTarget.setText(R.string.block_folders_pick_folder);
        }
    }

    private String buildPath(String id) {
        StringBuilder path = new StringBuilder(activity.getString(R.string.block_folders_root));
        for (String name : store.getPathNames(id)) path.append(" / ").append(name);
        return path.toString();
    }

    private class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ItemMoveBlockFolderBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Row row = rows.get(position);
            float density = activity.getResources().getDisplayMetrics().density;
            holder.binding.getRoot().setPaddingRelative((int) ((16 + row.depth * 20) * density), 0, (int) (8 * density), 0);
            holder.binding.icon.setImageResource(BlockFoldersStore.isRoot(row.folderId) ? R.drawable.ic_mtrl_palette : R.drawable.ic_mtrl_folder);
            boolean isCurrent = row.folderId.equals(currentFolderId);
            holder.binding.name.setText(isCurrent ? activity.getString(R.string.block_folders_current, row.name) : row.name);
            boolean enabled = canPick(row.folderId);
            holder.binding.getRoot().setEnabled(enabled);
            holder.binding.getRoot().setAlpha(enabled ? 1f : 0.45f);
            holder.binding.radio.setChecked(row.folderId.equals(selectedId));
            holder.binding.radio.setEnabled(enabled);

            int count = rows.size();
            int background;
            if (count == 1) {
                background = R.drawable.project_item_shape_alone;
            } else if (position == 0) {
                background = R.drawable.project_item_shape_top;
            } else if (position == count - 1) {
                background = R.drawable.project_item_shape_bottom;
            } else {
                background = R.drawable.project_item_shape_middle;
            }
            holder.binding.getRoot().setBackgroundResource(background);
            holder.binding.getRoot().setOnClickListener(v -> {
                if (!enabled) return;
                selectedId = row.folderId;
                notifyDataSetChanged();
                updateSelection();
            });
        }

        @Override
        public int getItemCount() {
            return rows.size();
        }

        class Holder extends RecyclerView.ViewHolder {
            final ItemMoveBlockFolderBinding binding;

            Holder(ItemMoveBlockFolderBinding binding) {
                super(binding.getRoot());
                this.binding = binding;
            }
        }
    }
}
