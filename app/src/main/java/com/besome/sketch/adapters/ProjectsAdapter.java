package com.besome.sketch.adapters;

import android.app.Activity;
import android.content.Intent;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.export.ExportProjectActivity;
import com.besome.sketch.lib.ui.LoadingDialog;
import com.besome.sketch.projects.MyProjectSettingActivity;
import com.bumptech.glide.Glide;
import com.bumptech.glide.signature.ObjectKey;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Objects;

import a.a.a.DB;
import a.a.a.lC;
import a.a.a.UiUtils;
import a.a.a.wq;
import a.a.a.MapUtils;
import mod.hey.studios.project.ProjectSettingsDialog;
import mod.hey.studios.project.backup.BackupRestoreManager;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects.ProjectsFragment;
import pro.sketchware.databinding.BottomSheetProjectOptionsBinding;
import pro.sketchware.databinding.MyprojectsItemBinding;

public class ProjectsAdapter extends RecyclerView.Adapter<ProjectsAdapter.ProjectViewHolder> {
    private final ProjectsFragment projectsFragment;
    private final Activity activity;
    private final DB preference;
    private List<HashMap<String, Object>> shownProjects = new ArrayList<>();
    private List<HashMap<String, Object>> allProjects;
    /* multi-select mode (long-press sheet > Multi-select): a CheckBox beside every project card */
    private boolean selectionMode;
    private final java.util.LinkedHashSet<String> selectedIds = new java.util.LinkedHashSet<>();
    private final androidx.activity.OnBackPressedCallback exitSelectionCallback = new androidx.activity.OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            exitSelectionMode();
        }
    };
    private boolean backCallbackAdded;

    public ProjectsAdapter(ProjectsFragment projectsFragment, List<HashMap<String, Object>> allProjects) {
        this.projectsFragment = projectsFragment;
        activity = projectsFragment.requireActivity();
        this.allProjects = allProjects;
        preference = new DB(activity, "project");

    }

    public void setAllProjects(List<HashMap<String, Object>> projects) {
        allProjects = projects;
    }

    public void filterData(String query) {
        List<HashMap<String, Object>> newProjects = query.isEmpty() ? allProjects : new ArrayList<>();
        if (!query.isEmpty()) {
            for (HashMap<String, Object> project : allProjects) {
                if (matchesQuery(project, query)) {
                    newProjects.add(project);
                }
            }
        }

        DiffUtil.DiffResult result = DiffUtil.calculateDiff(new DiffUtil.Callback() {
            @Override
            public int getOldListSize() {
                return shownProjects.size();
            }

            @Override
            public int getNewListSize() {
                return newProjects.size();
            }

            @Override
            public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
                String oldScId = MapUtils.c(shownProjects.get(oldItemPosition), "sc_id");
                String newScId = MapUtils.c(newProjects.get(newItemPosition), "sc_id");
                return oldScId.equalsIgnoreCase(newScId);
            }

            @Override
            public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
                HashMap<String, Object> oldMap = shownProjects.get(oldItemPosition);
                HashMap<String, Object> newMap = newProjects.get(newItemPosition);
                for (String key : Arrays.asList("my_app_name", "my_ws_name", "sc_ver_name", "sc_ver_code", "my_sc_pkg_name")) {
                    if (!MapUtils.c(oldMap, key).equals(MapUtils.c(newMap, key))) {
                        return false;
                    }
                }
                boolean oldCustomIcon = MapUtils.a(oldMap, "custom_icon");
                boolean newCustomIcon = MapUtils.a(newMap, "custom_icon");
                return oldCustomIcon == newCustomIcon;
            }
        }, true);
        shownProjects = newProjects;
        result.dispatchUpdatesTo(this);
        notifyDataSetChanged();
    }

    @Override
    public int getItemCount() {
        return shownProjects.size();
    }

    private boolean matchesQuery(HashMap<String, Object> projectMap, String searchQuery) {
        searchQuery = searchQuery.toLowerCase();
        for (String key : Arrays.asList("sc_id", "my_ws_name", "my_app_name", "my_sc_pkg_name")) {
            if (MapUtils.c(projectMap, key).toLowerCase().contains(searchQuery)) {
                return true;
            }
        }
        return pro.sketchware.projects.manager.ProjectManagerUi.matchesQuery(activity, projectMap, searchQuery);
    }

    @Override
    public int getItemViewType(int position) {
        return pro.sketchware.projects.manager.ProjectManagerUi.isGrid() ? 1 : 0;
    }

    @DrawableRes
    public static <T> int getShapedBackgroundForList(List<T> list, int position) {
        if (list.size() == 1) {
            return R.drawable.project_item_shape_alone;
        } else if (position == 0) {
            return R.drawable.project_item_shape_top;
        } else if (position == list.size() - 1) {
            return R.drawable.project_item_shape_bottom;
        } else {
            return R.drawable.project_item_shape_middle;
        }
    }

    @Override
    public void onBindViewHolder(@NonNull ProjectViewHolder holder, int position) {
        // ConcatAdapter isolates/remaps view types; holder.getItemViewType() is not the local 0/1 value.
        boolean grid = pro.sketchware.projects.manager.ProjectManagerUi.isGrid();
        holder.itemView.setBackgroundResource(grid ? R.drawable.project_item_shape_alone : getShapedBackgroundForList(shownProjects, position));
        HashMap<String, Object> projectMap = shownProjects.get(position);
        String scId = MapUtils.c(projectMap, "sc_id");

        holder.binding.imgIcon.setImageResource(R.drawable.default_icon);

        if (MapUtils.c(projectMap, "sc_ver_code").isEmpty()) {
            projectMap.put("sc_ver_code", "1");
            projectMap.put("sc_ver_name", "1.0");
            lC.b(scId, projectMap);
        }

        if (MapUtils.b(projectMap, "sketchware_ver") <= 0) {
            projectMap.put("sketchware_ver", 61);
            lC.b(scId, projectMap);
        }

        if (MapUtils.a(projectMap, "custom_icon")) {
            String iconFolder = wq.e() + File.separator + scId;
            File iconFile = new File(iconFolder, "icon.png");
            if (iconFile.exists()) {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    Glide.with(activity)
                            .load(iconFile)
                            .signature(new ObjectKey(iconFile.lastModified()))
                            .placeholder(R.drawable.default_icon)
                            .error(R.drawable.default_icon)
                            .into(holder.binding.imgIcon);
                } else {
                    holder.binding.imgIcon.setImageResource(R.drawable.default_icon);
                }
            } else {
                if (!activity.isFinishing() && !activity.isDestroyed()) {
                    Glide.with(activity).clear(holder.binding.imgIcon);
                }
                holder.binding.imgIcon.setImageResource(R.drawable.default_icon);
            }
        } else {
            if (!activity.isFinishing() && !activity.isDestroyed()) {
                Glide.with(activity).clear(holder.binding.imgIcon);
            }
            holder.binding.imgIcon.setImageResource(R.drawable.default_icon);
        }

        // grid mode: the project's cover (last emulator screenshot) instead of the icon
        if (grid) pro.sketchware.projects.manager.ProjectManagerUi.bindCover(activity, holder.binding.imgIcon, scId);
        pro.sketchware.projects.manager.ProjectManagerUi.bindBadges(activity, holder.itemView, scId);

        if (isPinned(projectMap)) {
            holder.binding.imgPin.setVisibility(View.VISIBLE);
        } else {
            holder.binding.imgPin.setVisibility(View.INVISIBLE);

        }

        String version = " - " + MapUtils.c(projectMap, "sc_ver_name") + " (" + MapUtils.c(projectMap, "sc_ver_code") + ")";
        holder.binding.appName.setText(MapUtils.c(projectMap, "my_ws_name") + version);
        holder.binding.projectName.setText(MapUtils.c(projectMap, "my_app_name"));
        holder.binding.packageName.setText(MapUtils.c(projectMap, "my_sc_pkg_name"));
        holder.binding.tvPublished.setVisibility(View.VISIBLE);
        holder.binding.tvPublished.setText(scId);
        bindLanguage(holder.binding.projectLanguage, scId);
        holder.itemView.setTag("custom");

        holder.binding.selectCheck.setOnCheckedChangeListener(null);
        holder.binding.selectCheck.setVisibility(selectionMode ? View.VISIBLE : View.GONE);
        holder.binding.selectCheck.setChecked(selectionMode && selectedIds.contains(scId));
        holder.binding.selectCheck.setOnCheckedChangeListener((button, checked) -> setSelected(scId, checked));
        holder.binding.expand.setVisibility(selectionMode ? View.INVISIBLE : View.VISIBLE);

        holder.binding.getRoot().setOnClickListener(v -> {
            if (selectionMode) {
                holder.binding.selectCheck.toggle();
                return;
            }
            if (!UiUtils.a()) {
                projectsFragment.toDesignActivity(scId);
            }
        });

        View.OnClickListener showProjectSettingsDialog = v -> {
            UiUtils.a(v);
            int currentPosition = holder.getBindingAdapterPosition();
            if (currentPosition != RecyclerView.NO_POSITION) {
                showProjectOptionsBottomSheet(projectMap, currentPosition);
            }
        };

        holder.binding.expand.setOnClickListener(showProjectSettingsDialog);
        holder.binding.imgIcon.setOnClickListener(v -> {
            if (selectionMode) {
                holder.binding.selectCheck.toggle();
            } else {
                toProjectSettingOrRequestPermission(projectMap, position);
            }
        });
        holder.binding.getRoot().setOnLongClickListener(v -> {
            if (selectionMode) {
                // the long-pressed project is part of the selection too
                if (!selectedIds.contains(scId)) holder.binding.selectCheck.setChecked(true);
                showSelectionActionsSheet();
            } else {
                showProjectOptionsBottomSheet(projectMap, holder.getBindingAdapterPosition());
            }
            return true;
        });
    }

    @NonNull
    @Override
    public ProjectViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        // the grid layout has the same ids and view types as myprojects_item.xml
        MyprojectsItemBinding binding = viewType == 1
                ? MyprojectsItemBinding.bind(LayoutInflater.from(parent.getContext()).inflate(R.layout.myprojects_grid_item, parent, false))
                : MyprojectsItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
        return new ProjectViewHolder(binding);
    }

    private void deleteProject(HashMap<String, Object> projectMap, int position) {
        LoadingDialog progressDialog = new LoadingDialog(activity);
        progressDialog.show();

        String scId = MapUtils.c(projectMap, "sc_id");
        new Thread(() -> {
            // Project Manager: kept in the trash for 30 days
            pro.sketchware.projects.manager.ProjectTrash.moveToTrash(activity, scId);
            pro.sketchware.projects.manager.ProjectShortcuts.disable(activity, scId);
            activity.runOnUiThread(() -> {
                progressDialog.dismiss();
                shownProjects.remove(position);
                notifyDataSetChanged();
                allProjects.remove(projectMap);
                projectsFragment.onProjectDeleted(scId);
            });
        }).start();
    }

    private void toProjectSettingOrRequestPermission(HashMap<String, Object> project, int index) {
        Intent intent = new Intent(activity, MyProjectSettingActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("sc_id", MapUtils.c(project, "sc_id"));
        intent.putExtra("is_update", true);
        intent.putExtra("index", index);
        projectsFragment.openProjectSettings.launch(intent);
    }

    private void showProjectSettingDialog(HashMap<String, Object> project) {
        new ProjectSettingsDialog(activity, MapUtils.c(project, "sc_id")).show();
    }

    private void backupProject(HashMap<String, Object> project) {
        String scId = MapUtils.c(project, "sc_id");
        String appName = MapUtils.c(project, "my_ws_name");
        new BackupRestoreManager(activity).backup(scId, appName);
    }

    private void toExportProjectActivity(HashMap<String, Object> project) {
        Intent intent = new Intent(activity, ExportProjectActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("sc_id", MapUtils.c(project, "sc_id"));
        activity.startActivity(intent);
    }

    private void changePinState(HashMap<String, Object> projectMap) {
        if (isPinned(projectMap)) {
            preference.a("pinnedProject", "-1", true);
        } else {
            preference.a("pinnedProject", MapUtils.c(projectMap, "sc_id"), true);
        }
        projectsFragment.refreshProjectsList();
    }

    private boolean isPinned(HashMap<String, Object> projectMap) {
        return Objects.equals(MapUtils.c(projectMap, "sc_id"), preference.a("pinnedProject", "-1"));
    }

    private void showProjectOptionsBottomSheet(HashMap<String, Object> projectMap, int position) {
        BottomSheetDialog projectOptionsBSD = new BottomSheetDialog(activity);
        BottomSheetProjectOptionsBinding binding = BottomSheetProjectOptionsBinding.inflate(LayoutInflater.from(activity));
        projectOptionsBSD.setContentView(binding.getRoot());

        binding.title.setText(MapUtils.c(projectMap, "my_ws_name"));
        binding.tvProjectId.setText(MapUtils.c(projectMap, "sc_id"));

        binding.projectSettings.setOnClickListener(v -> {
            toProjectSettingOrRequestPermission(projectMap, position);
            projectOptionsBSD.dismiss();
        });

        binding.projectBackup.setOnClickListener(v -> {
            backupProject(projectMap);
            projectOptionsBSD.dismiss();
        });

        binding.pinProject.setOnClickListener(v -> {
            changePinState(projectMap);
            projectOptionsBSD.dismiss();
        });

        binding.moveToFolder.setOnClickListener(v -> {
            projectOptionsBSD.dismiss();
            projectsFragment.showMoveProjectDialog(projectMap);
        });

        binding.multiSelect.setOnClickListener(v -> {
            projectOptionsBSD.dismiss();
            enterSelectionMode(MapUtils.c(projectMap, "sc_id"));
        });

        binding.uploadToGithub.setOnClickListener(v -> {
            projectOptionsBSD.dismiss();
            pro.sketchware.activities.github.GitHubProjectUploader.show(activity, MapUtils.c(projectMap, "sc_id"),
                    MapUtils.c(projectMap, "my_ws_name"), MapUtils.c(projectMap, "my_sc_pkg_name"));
        });

        binding.versionHistory.setOnClickListener(v -> {
            projectOptionsBSD.dismiss();
            pro.sketchware.history.ProjectHistoryActivity.open(activity, MapUtils.c(projectMap, "sc_id"),
                    MapUtils.c(projectMap, "my_ws_name"));
        });

        binding.exportSign.setOnClickListener(v -> {
            toExportProjectActivity(projectMap);
            projectOptionsBSD.dismiss();
        });

        binding.projectConfig.setOnClickListener(v -> {
            showProjectSettingDialog(projectMap);
            projectOptionsBSD.dismiss();
        });

        binding.projectDelete.setOnClickListener(v -> {
            projectOptionsBSD.dismiss();
            MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(activity);
            dialog.setIcon(R.drawable.icon_delete);
            dialog.setTitle(R.string.delete_project_dialog_title);
            dialog.setMessage(Helper.getResString(R.string.delete_project_dialog_message).replace("%1$s", MapUtils.c(projectMap, "my_app_name"))
                    + "\n\n" + activity.getString(R.string.pm_trash_delete_note));
            dialog.setPositiveButton(R.string.common_word_delete, (v1, which) -> {
                deleteProject(projectMap, position);
                v1.dismiss();
            });
            dialog.setNegativeButton(R.string.common_word_cancel, null);
            dialog.show();
        });

        pro.sketchware.projects.manager.ProjectManagerUi.addOptionRows(projectsFragment, binding.getRoot(), projectMap,
                projectOptionsBSD::dismiss);

        if (isPinned(projectMap)) {
            binding.pinIcon.setImageResource(R.drawable.ic_mtrl_unpin);
            binding.pinText.setText(R.string.common_word_unpin_project);
        } else {
            binding.pinIcon.setImageResource(R.drawable.ic_mtrl_pin);
            binding.pinText.setText(R.string.common_word_pin_project);
        }

        projectOptionsBSD.show();
    }

    // ---- multi-select

    public boolean isSelectionMode() {
        return selectionMode;
    }

    /** Shows a CheckBox beside every project card; the project the sheet was opened for starts selected. */
    private void enterSelectionMode(String firstScId) {
        selectionMode = true;
        selectedIds.clear();
        if (firstScId != null && !firstScId.isEmpty()) selectedIds.add(firstScId);
        if (!backCallbackAdded) {
            projectsFragment.requireActivity().getOnBackPressedDispatcher().addCallback(projectsFragment, exitSelectionCallback);
            backCallbackAdded = true;
        }
        exitSelectionCallback.setEnabled(true);
        notifyDataSetChanged();
        android.widget.Toast.makeText(activity, R.string.project_multi_select_hint, android.widget.Toast.LENGTH_LONG).show();
    }

    public void exitSelectionMode() {
        selectionMode = false;
        selectedIds.clear();
        exitSelectionCallback.setEnabled(false);
        notifyDataSetChanged();
    }

    private void setSelected(String scId, boolean selected) {
        if (!selectionMode) return;
        if (selected) {
            selectedIds.add(scId);
        } else {
            selectedIds.remove(scId);
        }
    }

    /** The selected projects that still exist (in the list order). */
    private List<HashMap<String, Object>> selectedProjects() {
        List<HashMap<String, Object>> result = new ArrayList<>();
        for (HashMap<String, Object> project : allProjects) {
            if (selectedIds.contains(MapUtils.c(project, "sc_id"))) result.add(project);
        }
        return result;
    }

    /** Long-press while selecting: "Move to folder" or "Delete items" for all the selected projects. */
    private void showSelectionActionsSheet() {
        List<HashMap<String, Object>> projects = selectedProjects();
        if (projects.isEmpty()) {
            android.widget.Toast.makeText(activity, R.string.project_multi_select_none, android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        pro.sketchware.databinding.BottomSheetProjectsSelectionBinding binding =
                pro.sketchware.databinding.BottomSheetProjectsSelectionBinding.inflate(LayoutInflater.from(activity));
        sheet.setContentView(binding.getRoot());
        binding.title.setText(activity.getString(R.string.project_multi_select_count, projects.size()));
        binding.moveToFolder.setOnClickListener(v -> {
            sheet.dismiss();
            projectsFragment.showMoveProjectsDialog(projects, this::exitSelectionMode);
        });
        pro.sketchware.projects.manager.ProjectManagerUi.addSelectionRows(projectsFragment, binding.getRoot(), projects,
                sheet::dismiss, this::exitSelectionMode);
        binding.deleteItems.setOnClickListener(v -> {
            sheet.dismiss();
            new MaterialAlertDialogBuilder(activity)
                    .setIcon(R.drawable.icon_delete)
                    .setTitle(R.string.project_delete_items)
                    .setMessage(activity.getString(R.string.project_delete_items_message, projects.size())
                            + "\n\n" + activity.getString(R.string.pm_trash_delete_note))
                    .setPositiveButton(R.string.common_word_delete, (d, which) -> deleteProjects(projects))
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
        sheet.show();
    }

    private void deleteProjects(List<HashMap<String, Object>> projects) {
        LoadingDialog progressDialog = new LoadingDialog(activity);
        progressDialog.show();
        new Thread(() -> {
            for (HashMap<String, Object> project : projects) {
                pro.sketchware.projects.manager.ProjectTrash.moveToTrash(activity, MapUtils.c(project, "sc_id"));
                pro.sketchware.projects.manager.ProjectShortcuts.disable(activity, MapUtils.c(project, "sc_id"));
            }
            activity.runOnUiThread(() -> {
                progressDialog.dismiss();
                for (HashMap<String, Object> project : projects) {
                    shownProjects.remove(project);
                    allProjects.remove(project);
                    projectsFragment.onProjectDeleted(MapUtils.c(project, "sc_id"));
                }
                exitSelectionMode();
                android.widget.Toast.makeText(activity, activity.getString(R.string.project_delete_items_done, projects.size()),
                        android.widget.Toast.LENGTH_SHORT).show();
            });
        }).start();
    }

    /** The project's language (Java / Kotlin / Flutter) as a small colored badge with its icon. */
    private void bindLanguage(android.widget.TextView view, String scId) {
        String language = pro.sketchware.project.ProjectLanguage.get(scId);
        boolean night = (activity.getResources().getConfiguration().uiMode
                & android.content.res.Configuration.UI_MODE_NIGHT_MASK) == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        int color = switch (language) {
            case pro.sketchware.project.ProjectLanguage.KOTLIN -> night ? 0xFFB39DFF : 0xFF7F52FF;
            case pro.sketchware.project.ProjectLanguage.FLUTTER -> night ? 0xFF54C5F8 : 0xFF0175C2;
            case pro.sketchware.project.ProjectLanguage.WEB -> night ? 0xFFFFB74D : 0xFFE65100;
            default -> night ? 0xFFFFB74D : 0xFFE76F00;
        };
        view.setText(pro.sketchware.project.ProjectLanguage.getTitle(language));
        view.setTextColor(color);
        android.graphics.drawable.GradientDrawable background = new android.graphics.drawable.GradientDrawable();
        background.setCornerRadius(100f);
        background.setColor((color & 0x00FFFFFF) | 0x26000000);
        view.setBackground(background);
        float density = activity.getResources().getDisplayMetrics().density;
        android.graphics.drawable.Drawable icon = androidx.core.content.ContextCompat.getDrawable(activity,
                pro.sketchware.project.ProjectLanguage.getIcon(language));
        if (icon != null) {
            icon = icon.mutate();
            int size = (int) (14 * density);
            icon.setBounds(0, 0, size, size);
            // monochrome vectors: same color as the text
            icon.setTint(color);
        }
        view.setCompoundDrawablesRelative(icon, null, null, null);
    }

    public static class ProjectViewHolder extends RecyclerView.ViewHolder {
        final MyprojectsItemBinding binding;

        ProjectViewHolder(MyprojectsItemBinding binding) {
            super(binding.getRoot());
            this.binding = binding;
        }
    }
}
