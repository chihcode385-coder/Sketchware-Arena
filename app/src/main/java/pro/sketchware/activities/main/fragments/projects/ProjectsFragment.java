package pro.sketchware.activities.main.fragments.projects;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.RadioButton;

import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.SearchView;
import androidx.core.view.MenuProvider;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.DiffUtil;

import com.besome.sketch.adapters.ProjectsAdapter;
import com.besome.sketch.design.DesignActivity;
import com.besome.sketch.editor.manage.library.ProjectComparator;
import com.besome.sketch.projects.MyProjectSettingActivity;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.transition.MaterialFadeThrough;
import pro.sketchware.utility.AnalyticsHelper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;

import a.a.a.DA;
import a.a.a.DB;
import a.a.a.MapUtils;
import a.a.a.lC;
import dev.chrisbanes.insetter.Insetter;
import mod.hey.studios.project.ProjectTracker;
import mod.hey.studios.project.backup.BackupRestoreManager;
import pro.sketchware.R;
import pro.sketchware.activities.main.activities.MainActivity;
import pro.sketchware.databinding.BottomSheetCreateProjectOrFolderBinding;
import pro.sketchware.databinding.BottomSheetFolderOptionsBinding;
import pro.sketchware.databinding.BottomSheetImportOptionsBinding;
import pro.sketchware.databinding.DialogProjectFolderNameBinding;
import pro.sketchware.databinding.MyprojectsBinding;
import pro.sketchware.databinding.SortProjectDialogBinding;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;

public class ProjectsFragment extends DA implements FoldersAdapter.Listener {
    private static final String STATE_CURRENT_FOLDER = "current_folder_id";
    private static final String STATE_PENDING_FOLDER = "pending_new_project_folder_id";

    private final ExecutorService executorService = Executors.newSingleThreadExecutor();
    private final List<HashMap<String, Object>> projectsList = new ArrayList<>();
    private final ProjectFoldersManager foldersManager = ProjectFoldersManager.getInstance();
    private MyprojectsBinding binding;
    private ProjectsAdapter projectsAdapter;
    private FoldersAdapter foldersAdapter;
    /**
     * The folder currently being browsed, {@link ProjectFoldersManager#ROOT} for the main Projects screen.
     */
    private String currentFolderId = ProjectFoldersManager.ROOT;
    /**
     * The folder a project that's being created right now should be put into.
     */
    private String pendingNewProjectFolderId = ProjectFoldersManager.ROOT;
    private final OnBackPressedCallback folderBackCallback = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            if (getActivity() instanceof MainActivity && ((MainActivity) getActivity()).closeDrawerIfOpen()) {
                return;
            }
            navigateUp();
        }
    };
    /** Folder whose icon is being picked with {@link #pickFolderIcon}. */
    private String pendingIconFolderId;
    private final ActivityResultLauncher<String> pickFolderIcon = registerForActivityResult(
            new ActivityResultContracts.GetContent(), uri -> {
                String folderId = pendingIconFolderId;
                pendingIconFolderId = null;
                if (uri != null && folderId != null) setFolderIconFromUri(folderId, uri);
            });
    private String pendingExportFolderId;
    private String pendingImportFolderId=ProjectFoldersManager.ROOT;
    private final ActivityResultLauncher<String> exportProjectFolder=registerForActivityResult(
            new ActivityResultContracts.CreateDocument("application/zip"),uri->{
                String folder=pendingExportFolderId;pendingExportFolderId=null;
                if(uri!=null && folder!=null)pro.sketchware.projects.manager.ProjectFolderTransfer.exportFolder(this,folder,uri);
            });
    private final ActivityResultLauncher<String[]> importProjectFolder=registerForActivityResult(
            new ActivityResultContracts.OpenDocument(),uri->{
                String parent=pendingImportFolderId;pendingImportFolderId=ProjectFoldersManager.ROOT;
                if(uri!=null)pro.sketchware.projects.manager.ProjectFolderTransfer.importFolder(this,parent,uri);
            });
    public final ActivityResultLauncher<Intent> openProjectSettings = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == Activity.RESULT_OK) {
            Intent data = result.getData();
            if (data != null) {
                String sc_id = data.getStringExtra("sc_id");
                if (data.getBooleanExtra("is_new", false)) {
                    // the Create project page can choose another folder
                    String chosenFolder = data.getStringExtra(pro.sketchware.projects.create.NewProjectOptions.EXTRA_FOLDER);
                    String targetFolder = chosenFolder != null && (ProjectFoldersManager.isRoot(chosenFolder)
                            || foldersManager.folderExists(chosenFolder)) ? chosenFolder : pendingNewProjectFolderId;
                    if (sc_id != null) {
                        foldersManager.setProjectFolder(sc_id, targetFolder);
                    }
                    String aiIdea = data.getStringExtra(pro.sketchware.projects.create.NewProjectOptions.EXTRA_AI_IDEA);
                    if (aiIdea != null && sc_id != null && isAdded()) {
                        Intent design = new Intent(requireContext(), DesignActivity.class);
                        ProjectTracker.setScId(sc_id);
                        design.putExtra("sc_id", sc_id);
                        design.putExtra(DesignActivity.EXTRA_AI_BUILD_IDEA, aiIdea);
                        design.putExtra(DesignActivity.EXTRA_AI_BUILD_ROUNDS,
                                data.getIntExtra(pro.sketchware.projects.create.NewProjectOptions.EXTRA_AI_ROUNDS, 3));
                        design.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                        requireActivity().startActivity(design);
                    } else {
                        toDesignActivity(sc_id);
                    }
                    if (sc_id != null && isAdded()) {
                        pro.sketchware.projects.create.NewProjectJobs.start(requireActivity(), sc_id, data);
                    }
                    if (targetFolder.equals(currentFolderId)) {
                        addProject(sc_id);
                    } else {
                        refreshProjectsList();
                    }
                } else {
                    updateProject(sc_id);
                }
            }
        }
    });
    private DB preference;
    private SearchView projectsSearchView;
    private MenuProvider menuProvider;
    private int refreshGeneration;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            currentFolderId = savedInstanceState.getString(STATE_CURRENT_FOLDER, ProjectFoldersManager.ROOT);
            pendingExportFolderId=savedInstanceState.getString("export_project_folder");
            pendingImportFolderId=savedInstanceState.getString("import_project_folder",ProjectFoldersManager.ROOT);
            pendingNewProjectFolderId = savedInstanceState.getString(STATE_PENDING_FOLDER, ProjectFoldersManager.ROOT);
        }
        setEnterTransition(new MaterialFadeThrough());
        setReturnTransition(new MaterialFadeThrough());
        setExitTransition(new MaterialFadeThrough());
        setReenterTransition(new MaterialFadeThrough());
    }

    @Override
    public void b(int requestCode) {
    }

    public void toDesignActivity(String sc_id) {
        // Project Manager: a locked project asks for the fingerprint / password first
        if (!isAdded()) return;
        pro.sketchware.projects.manager.ProjectLock.runUnlocked(requireActivity(), sc_id, () -> openDesignActivity(sc_id));
    }

    private void openDesignActivity(String sc_id) {
        if (!isAdded()) return;
        Intent intent = new Intent(requireContext(), DesignActivity.class);
        ProjectTracker.setScId(sc_id);
        intent.putExtra("sc_id", sc_id);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        requireActivity().startActivity(intent);
    }

    @Override
    public void c(int requestCode) {
        Intent intent = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
        intent.setData(Uri.parse("package:" + requireContext().getPackageName()));
        startActivity(intent);
    }

    @Override
    public void d() {
        if (getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).s();
        }
    }

    @Override
    public void e() {
        if (getActivity() instanceof MainActivity) {
            ((MainActivity) getActivity()).s();
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_CURRENT_FOLDER, currentFolderId);
        outState.putString("export_project_folder",pendingExportFolderId);
        outState.putString("import_project_folder",pendingImportFolderId);
        outState.putString(STATE_PENDING_FOLDER, pendingNewProjectFolderId);
    }

    public void toProjectSettingsActivity() {
        // Remember where the user was when they started creating the project
        pendingNewProjectFolderId = currentFolderId;
        Intent intent = new Intent(getActivity(), MyProjectSettingActivity.class);
        intent.putExtra(pro.sketchware.projects.create.NewProjectOptions.EXTRA_CURRENT_FOLDER, currentFolderId);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        openProjectSettings.launch(intent);
    }

    public void restoreProject() {
        new BackupRestoreManager(getActivity(), this).restore();
    }

    /**
     * The folder currently shown, imported/restored projects are placed into it.
     */
    @NonNull
    public String getCurrentFolderId() {
        return currentFolderId;
    }

    private boolean ensureStoragePermission() {
        if (c()) return true;
        if (getActivity() instanceof MainActivity) ((MainActivity) getActivity()).s();
        return false;
    }

    /**
     * Shows the Import sheet: a folder of .swb backups, a single .swb backup or an Android Studio project.
     */
    public void showImportOptionsBottomSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(requireActivity());
        BottomSheetImportOptionsBinding sheetBinding = BottomSheetImportOptionsBinding.inflate(getLayoutInflater());
        dialog.setContentView(sheetBinding.getRoot());

        String location = getString(R.string.project_folders_location, buildPath(currentFolderId));
        sheetBinding.location.setText(location);
        sheetBinding.getRoot().findViewById(R.id.import_project_folder).setOnClickListener(v -> {
            dialog.dismiss();
            if(!ensureStoragePermission())return;
            pendingImportFolderId=currentFolderId;
            try{importProjectFolder.launch(new String[]{"*/*"});}
            catch(Exception error){SketchwareUtil.toastError(error.getMessage());}
        });
        sheetBinding.importSwbFolder.setOnClickListener(v -> {
            dialog.dismiss();
            if (!ensureStoragePermission()) return;
            new BackupRestoreManager(getActivity(), this).restoreFolder();
        });
        sheetBinding.importSwb.setOnClickListener(v -> {
            dialog.dismiss();
            if (!ensureStoragePermission()) return;
            restoreProject();
        });
        sheetBinding.importAndroidProject.setOnClickListener(v -> {
            dialog.dismiss();
            if (!ensureStoragePermission()) return;
            new ImportAndroidProjectSheet(this, currentFolderId, location, scId -> {
                if (isAdded()) refreshProjectsList();
            }).show();
        });
        sheetBinding.importGit.setOnClickListener(v -> {
            dialog.dismiss();
            if (!ensureStoragePermission()) return;
            pro.sketchware.git.GitCloneDialog.show(requireActivity(), currentFolderId, scId -> {
                if (isAdded()) refreshProjectsList();
            });
        });
        dialog.show();
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup parent, Bundle savedInstanceState) {
        binding = MyprojectsBinding.inflate(inflater, parent, false);
        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null; // avoid memory leaks
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        preference = new DB(requireContext(), "project");

        ExtendedFloatingActionButton fab = requireActivity().findViewById(R.id.create_new_project);
        fab.setOnClickListener((v) -> showCreateOptionsBottomSheet());
        Insetter.builder().margin(WindowInsetsCompat.Type.navigationBars()).applyToView(fab);

        binding.swipeRefresh.setOnRefreshListener(this::refreshProjectsList);

        projectsAdapter = new ProjectsAdapter(this, projectsList);
        foldersAdapter = new FoldersAdapter(this);
        // Sketchware Arena: folders and projects are one list. The folders had their own list above the projects,
        // so the projects list scrolled under the folders (its first project was cut off below them).
        listAdapter = new androidx.recyclerview.widget.ConcatAdapter(
                new androidx.recyclerview.widget.ConcatAdapter.Config.Builder().setIsolateViewTypes(true).build(),
                foldersAdapter, projectsAdapter);
        binding.myprojects.setAdapter(listAdapter);
        applyViewMode();
        binding.myprojects.setHasFixedSize(true);
        int foldersGap = (int) (12 * getResources().getDisplayMetrics().density);
        binding.myprojects.addItemDecoration(new androidx.recyclerview.widget.RecyclerView.ItemDecoration() {
            @Override
            public void getItemOffsets(@NonNull android.graphics.Rect outRect, @NonNull View view,
                                       @NonNull androidx.recyclerview.widget.RecyclerView parent,
                                       @NonNull androidx.recyclerview.widget.RecyclerView.State state) {
                androidx.recyclerview.widget.RecyclerView.ViewHolder holder = parent.getChildViewHolder(view);
                if (holder instanceof FoldersAdapter.FolderViewHolder && foldersAdapter != null
                        && holder.getBindingAdapterPosition() == foldersAdapter.getItemCount() - 1
                        && projectsAdapter != null && projectsAdapter.getItemCount() > 0) {
                    outRect.bottom = foldersGap;
                }
                // grid mode: outer margins of both project/folder columns
                if ((holder instanceof ProjectsAdapter.ProjectViewHolder || holder instanceof FoldersAdapter.FolderViewHolder)
                        && view.getLayoutParams() instanceof androidx.recyclerview.widget.GridLayoutManager.LayoutParams) {
                    int span = ((androidx.recyclerview.widget.GridLayoutManager.LayoutParams) view.getLayoutParams()).getSpanIndex();
                    if (span == 0) outRect.left = foldersGap;
                    else outRect.right = foldersGap;
                }
            }
        });
        // Project Manager: empty the trash of projects deleted 30+ days ago, keep the auto-backup scheduled
        executorService.execute(() -> {
            try {
                pro.sketchware.projects.manager.ProjectTrash.purgeExpired();
                pro.sketchware.projects.manager.AutoBackup.schedule(requireContext().getApplicationContext());
            } catch (Exception ignored) {
            }
        });
        binding.foldersList.setVisibility(View.GONE);
        binding.iconBack.setOnClickListener(v -> navigateUp());
        requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(), folderBackCallback);
        updateFolderHeader();

        binding.myprojects.post(this::refreshProjectsList); // wait for RecyclerView to be ready
        UI.addSystemWindowInsetToPadding(binding.specialActionContainer, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.loadingContainer, true, false, true, true);
        UI.addSystemWindowInsetToPadding(binding.titleContainer, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.myprojects, true, false, true, true);
        UI.addSystemWindowInsetToPadding(binding.foldersList, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.emptyFolder, true, false, true, false);

        binding.nestedScroll.setOnScrollChangeListener((NestedScrollView.OnScrollChangeListener) (v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
            if (scrollY > oldScrollY) {
                fab.shrink();
            } else if (scrollY < oldScrollY) {
                fab.extend();
            }
        });

        binding.iconSort.setOnClickListener(v -> showProjectSortingDialog());
        binding.specialAction.getRoot().setOnClickListener(v -> showImportOptionsBottomSheet());

        menuProvider = new MenuProvider() {
            @Override
            public void onCreateMenu(@NonNull Menu menu, @NonNull MenuInflater menuInflater) {
                menuInflater.inflate(R.menu.projects_fragment_menu, menu);
                projectsSearchView = (SearchView) menu.findItem(R.id.searchProjects).getActionView();
                if (projectsSearchView != null) {
                    projectsSearchView.setOnQueryTextListener(new SearchView.OnQueryTextListener() {
                        @Override
                        public boolean onQueryTextChange(String s) {
                            projectsAdapter.filterData(s);
                            bindManagerHeader();
                            if (foldersAdapter != null) foldersAdapter.filterData(s);
                            updateListsVisibility();
                            return false;
                        }

                        @Override
                        public boolean onQueryTextSubmit(String s) {
                            if (s != null && !s.trim().isEmpty()) {
                                AnalyticsHelper.logFeatureSearch(getContext(), s, "projects");
                            }
                            return false;
                        }
                    });
                }
            }

            @Override
            public void onPrepareMenu(@NonNull Menu menu) {
                pro.sketchware.projects.manager.ProjectManagerUi.prepareMenu(menu);
            }

            @Override
            public boolean onMenuItemSelected(@NonNull MenuItem menuItem) {
                return isAdded() && pro.sketchware.projects.manager.ProjectManagerUi.onMenuItem(ProjectsFragment.this, menuItem);
            }
        };

        requireActivity().addMenuProvider(menuProvider);
    }

    /** Sketchware Arena: set when a project was added from another screen (a Sketchub download). */
    public static volatile boolean refreshOnShow;

    @Override
    public void onResume() {
        super.onResume();
        if (refreshOnShow && !isHidden() && binding != null) {
            refreshOnShow = false;
            refreshProjectsList();
        }
    }

    @Override
    public void onHiddenChanged(boolean hidden) {
        super.onHiddenChanged(hidden);
        if (getActivity() == null) return;
        if (hidden) {
            requireActivity().removeMenuProvider(menuProvider);
        } else {
            requireActivity().addMenuProvider(menuProvider);
            if (refreshOnShow && binding != null) {
                refreshOnShow = false;
                refreshProjectsList();
            }
        }
        updateBackCallback();
    }

    private androidx.recyclerview.widget.ConcatAdapter listAdapter;
    private List<HashMap<String, Object>> recentProjects = new ArrayList<>();

    /** Project Manager: filter chips and the "Continue where you left off" row above the list. */
    private void bindManagerHeader() {
        if (binding == null || !isAdded()) return;
        View header = binding.getRoot().findViewById(R.id.manager_header);
        if (!(header instanceof android.widget.LinearLayout)) return;
        boolean searching = projectsSearchView != null && projectsSearchView.getQuery().length() > 0;
        boolean showRecent = ProjectFoldersManager.isRoot(currentFolderId) && !searching
                && !pro.sketchware.projects.manager.ProjectManagerUi.FILTER.isActive()
                && pro.sketchware.projects.manager.ProjectManagerUi.showRecent();
        pro.sketchware.projects.manager.ProjectManagerUi.bindHeader(this, (android.widget.LinearLayout) header, recentProjects, showRecent);
    }

    /** Project Manager: list or grid (2 columns for projects AND folders). */
    public void applyViewMode() {
        if (binding == null || listAdapter == null) return;
        if (pro.sketchware.projects.manager.ProjectManagerUi.isGrid()) {
            androidx.recyclerview.widget.GridLayoutManager grid = new androidx.recyclerview.widget.GridLayoutManager(requireContext(), 2);
            binding.myprojects.setLayoutManager(grid);
        } else {
            binding.myprojects.setLayoutManager(new androidx.recyclerview.widget.LinearLayoutManager(requireContext()));
        }
        binding.myprojects.setAdapter(null);
        binding.myprojects.getRecycledViewPool().clear();
        binding.myprojects.setAdapter(listAdapter);
        requireActivity().invalidateOptionsMenu();
    }

    public void refreshProjectsList() {
        // Check if the fragment is still attached to the activity
        if (!isAdded()) return;

        // Don't load project list without having permissions
        if (!c()) {
            if (binding.swipeRefresh.isRefreshing()) binding.swipeRefresh.setRefreshing(false);
            ((MainActivity) requireActivity()).s(); // ask for permissions
            return;
        }

        // Re-read folders from storage (permission might have been granted just now)
        foldersManager.invalidate();

        // The folder we were browsing might have been deleted
        if (!ProjectFoldersManager.isRoot(currentFolderId) && !foldersManager.folderExists(currentFolderId)) {
            currentFolderId = ProjectFoldersManager.ROOT;
            updateFolderHeader();
        }

        final int generation = ++refreshGeneration;
        final android.content.Context activityContext = requireContext().getApplicationContext();
        final String folderId = currentFolderId;
        List<HashMap<String, Object>> oldProjectsSnapshot = new ArrayList<>(projectsList);
        executorService.execute(() -> {
            List<HashMap<String, Object>> allProjects = lC.a();

            // Forget folder assignments of projects that don't exist anymore
            Set<String> existingIds = new HashSet<>();
            for (HashMap<String, Object> project : allProjects) {
                existingIds.add(MapUtils.c(project, "sc_id"));
            }
            foldersManager.pruneProjects(existingIds);

            // Only keep the projects of the folder being browsed
            // (Project Manager: a filter - favorites / tag / language / modified - looks in all the folders)
            boolean filtering = pro.sketchware.projects.manager.ProjectManagerUi.FILTER.isActive();
            List<HashMap<String, Object>> loadedProjects = new ArrayList<>();
            for (HashMap<String, Object> project : allProjects) {
                if (filtering ? pro.sketchware.projects.manager.ProjectManagerUi.matchesFilter(project)
                        : foldersManager.getProjectFolder(MapUtils.c(project, "sc_id")).equals(folderId)) {
                    loadedProjects.add(project);
                }
            }
            List<ProjectFoldersManager.Folder> loadedFolders = filtering ? new ArrayList<>() : foldersManager.getChildFolders(folderId);

            loadedProjects.sort(new ProjectComparator(preference.d("sortBy"),preference.a("pinnedProject", "-1")));
            if (pro.sketchware.projects.manager.ProjectManagerUi.sortByActivity()) {
                String pinned = preference.a("pinnedProject", "-1");
                HashMap<String, Long> activity = new HashMap<>();
                for (HashMap<String, Object> project : loadedProjects) {
                    String id = MapUtils.c(project, "sc_id");
                    activity.put(id, Math.max(pro.sketchware.projects.manager.ProjectMeta.lastActivity(id),
                            pro.sketchware.projects.manager.ProjectFiles.lastModified(id)));
                }
                loadedProjects.sort((a, b) -> {
                    String ia = MapUtils.c(a, "sc_id"), ib = MapUtils.c(b, "sc_id");
                    if (ia.equals(pinned)) return -1;
                    if (ib.equals(pinned)) return 1;
                    return Long.compare(activity.get(ib), activity.get(ia));
                });
            }

            // "Continue where you left off": the projects used last
            List<HashMap<String, Object>> recent = new ArrayList<>();
            for (String id : pro.sketchware.projects.manager.ProjectMeta.recentProjects(8)) {
                for (HashMap<String, Object> project : allProjects) {
                    if (id.equals(MapUtils.c(project, "sc_id"))) {
                        recent.add(project);
                        break;
                    }
                }
            }
            pro.sketchware.projects.manager.ProjectShortcuts.updateDynamic(activityContext);

            DiffUtil.DiffResult diffResult = DiffUtil.calculateDiff(new ProjectDiffCallback(oldProjectsSnapshot, loadedProjects));

            Activity activity = getActivity();
            if (activity != null && !activity.isFinishing()) {
                activity.runOnUiThread(() -> {
                    if (binding != null && generation == refreshGeneration && folderId.equals(currentFolderId)) {
                        if (binding.swipeRefresh.isRefreshing()) binding.swipeRefresh.setRefreshing(false);
                        if (binding.loadingContainer.getVisibility() == View.VISIBLE) {
                            binding.loadingContainer.setVisibility(View.GONE);
                            binding.myprojects.setVisibility(View.VISIBLE);
                        }
                        projectsList.clear();
                        projectsList.addAll(loadedProjects);
                        diffResult.dispatchUpdatesTo(projectsAdapter);
                        String query = projectsSearchView != null ? projectsSearchView.getQuery().toString() : "";
                        projectsAdapter.filterData(query);
                        foldersAdapter.setFolders(loadedFolders);
                        foldersAdapter.filterData(query);
                        recentProjects = recent;
                        bindManagerHeader();
                        updateListsVisibility();
                    }
                });
            }
        });
    }

    private void addProject(String sc_id) {
        executorService.execute(() -> {
            HashMap<String, Object> newProject = lC.b(sc_id);
            if (newProject != null) {
                Activity activity = getActivity();
                if (activity != null && !activity.isFinishing()) {
                    activity.runOnUiThread(() -> {
                        if (binding != null) {
                            projectsList.add(0, newProject);
                            projectsAdapter.notifyDataSetChanged();
                            binding.myprojects.scrollToPosition(0);
                            updateListsVisibility();
                        }
                    });
                }
            }
        });
    }

    private void updateProject(String sc_id) {
        executorService.execute(() -> {
            HashMap<String, Object> updatedProject = lC.b(sc_id);
            if (updatedProject != null) {
                Activity activity = getActivity();
                if (activity != null && !activity.isFinishing()) {
                    activity.runOnUiThread(() -> {
                        int index = IntStream.range(0, projectsList.size())
                                .filter(i -> sc_id.equals(projectsList.get(i).get("sc_id")))
                                .findFirst()
                                .orElse(-1);
                        if (index != -1) {
                            projectsList.set(index, updatedProject);
                            projectsAdapter.notifyDataSetChanged();
                        }
                    });
                }
            }
        });
    }

    // region Folders

    private void updateBackCallback() {
        folderBackCallback.setEnabled(!ProjectFoldersManager.isRoot(currentFolderId) && !isHidden());
    }

    /**
     * Updates the title, path, and back button according to the folder being browsed.
     */
    private void updateFolderHeader() {
        if (binding == null) return;
        boolean isRoot = ProjectFoldersManager.isRoot(currentFolderId);
        ProjectFoldersManager.Folder folder = foldersManager.getFolder(currentFolderId);
        if (!isRoot && folder == null) {
            currentFolderId = ProjectFoldersManager.ROOT;
            isRoot = true;
        }

        binding.iconBack.setVisibility(isRoot ? View.GONE : View.VISIBLE);
        binding.title.setText(isRoot ? getString(R.string.common_word_projects) : folder.name);
        binding.folderPath.setVisibility(isRoot ? View.GONE : View.VISIBLE);
        if (!isRoot) {
            binding.folderPath.setText(buildPath(currentFolderId));
        }
        // The Import card is shown in folders too: what is imported there lands in the open folder
        binding.specialActionContainer.setVisibility(View.VISIBLE);
        updateBackCallback();
    }

    /**
     * @return something like "Projects / Games / Puzzle".
     */
    private String buildPath(String folderId) {
        StringBuilder path = new StringBuilder(getString(R.string.common_word_projects));
        for (String name : foldersManager.getPathNames(folderId)) {
            path.append(" / ").append(name);
        }
        return path.toString();
    }

    private void updateListsVisibility() {
        if (binding == null || foldersAdapter == null || projectsAdapter == null) return;
        if (binding.loadingContainer.getVisibility() == View.VISIBLE) return;

        boolean hasFolders = foldersAdapter.getItemCount() > 0;
        boolean hasProjects = projectsAdapter.getItemCount() > 0;
        boolean searching = projectsSearchView != null && projectsSearchView.getQuery().length() > 0;

        binding.foldersList.setVisibility(View.GONE);
        binding.myprojects.invalidateItemDecorations();
        binding.emptyFolder.setVisibility(!hasFolders && !hasProjects && !searching
                && !ProjectFoldersManager.isRoot(currentFolderId) ? View.VISIBLE : View.GONE);
    }

    public void openFolder(@Nullable String folderId) {
        String target = foldersManager.folderExists(folderId) ? folderId : ProjectFoldersManager.ROOT;
        if (target.equals(currentFolderId)) return;
        currentFolderId = target;

        if (projectsSearchView != null && projectsSearchView.getQuery().length() > 0) {
            projectsSearchView.setQuery("", false);
        }
        // Clear the list right away so the old folder's content doesn't flash
        projectsList.clear();
        projectsAdapter.filterData("");
        foldersAdapter.setFolders(new ArrayList<>());

        updateFolderHeader();
        updateListsVisibility();
        binding.nestedScroll.scrollTo(0, 0);
        ExtendedFloatingActionButton fab = requireActivity().findViewById(R.id.create_new_project);
        if (fab != null) fab.extend();
        refreshProjectsList();
    }

    private void navigateUp() {
        ProjectFoldersManager.Folder folder = foldersManager.getFolder(currentFolderId);
        openFolder(folder == null ? ProjectFoldersManager.ROOT : folder.parentId);
    }

    @Override
    public void onFolderClicked(@NonNull ProjectFoldersManager.Folder folder) {
        openFolder(folder.id);
    }

    @Override
    public void onFolderOptionsClicked(@NonNull ProjectFoldersManager.Folder folder) {
        showFolderOptionsBottomSheet(folder);
    }

    /**
     * Shown when the FAB is clicked: lets the user create a folder or a project in the current location.
     */
    private void showCreateOptionsBottomSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(requireActivity());
        BottomSheetCreateProjectOrFolderBinding sheetBinding = BottomSheetCreateProjectOrFolderBinding.inflate(getLayoutInflater());
        dialog.setContentView(sheetBinding.getRoot());

        sheetBinding.location.setText(getString(R.string.project_folders_location, buildPath(currentFolderId)));
        sheetBinding.createFolder.setOnClickListener(v -> {
            dialog.dismiss();
            if (!c()) {
                // Folders are saved to storage, so we need permission first
                if (getActivity() instanceof MainActivity) ((MainActivity) getActivity()).s();
                return;
            }
            showFolderNameDialog(null, currentFolderId, null);
        });
        sheetBinding.createProject.setOnClickListener(v -> {
            dialog.dismiss();
            toProjectSettingsActivity();
        });
        sheetBinding.createWithAi.setOnClickListener(v -> {
            dialog.dismiss();
            if (!ensureStoragePermission()) return;
            String targetFolder = currentFolderId;
            AiNewAppSheet.show(requireActivity(), (scId, idea, featureRounds) -> {
                if (!isAdded()) return;
                foldersManager.setProjectFolder(scId, targetFolder);
                Intent intent = new Intent(requireContext(), DesignActivity.class);
                ProjectTracker.setScId(scId);
                intent.putExtra("sc_id", scId);
                intent.putExtra(DesignActivity.EXTRA_AI_BUILD_IDEA, idea);
                intent.putExtra(DesignActivity.EXTRA_AI_BUILD_ROUNDS, featureRounds);
                intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                requireActivity().startActivity(intent);
                // the app icon is made by AI too, in the background
                java.util.HashMap<String, Object> created = lC.b(scId);
                String createdName = created == null ? "" : MapUtils.c(created, "my_app_name");
                pro.sketchware.projects.create.AutoAppIcon.createAsync(requireContext(), scId,
                        createdName == null || createdName.isEmpty() ? "App" : createdName, idea, saved -> {
                            if (saved && isAdded()) refreshProjectsList();
                        });
                if (targetFolder.equals(currentFolderId)) {
                    addProject(scId);
                } else {
                    refreshProjectsList();
                }
            });
        });
        dialog.show();
    }

    private void showFolderOptionsBottomSheet(@NonNull ProjectFoldersManager.Folder folder) {
        BottomSheetDialog dialog = new BottomSheetDialog(requireActivity());
        BottomSheetFolderOptionsBinding sheetBinding = BottomSheetFolderOptionsBinding.inflate(getLayoutInflater());
        dialog.setContentView(sheetBinding.getRoot());

        sheetBinding.title.setText(folder.name);
        sheetBinding.summary.setText(FoldersAdapter.buildSummary(requireContext(), folder.id));
        sheetBinding.openFolder.setOnClickListener(v -> {
            dialog.dismiss();
            openFolder(folder.id);
        });
        sheetBinding.getRoot().findViewById(R.id.export_folder).setOnClickListener(v -> {
            dialog.dismiss();
            if(!ensureStoragePermission())return;
            pendingExportFolderId=folder.id;
            try{exportProjectFolder.launch(pro.sketchware.projects.manager.ProjectFiles.safeName(folder.name)+".zip");}
            catch(Exception error){pendingExportFolderId=null;SketchwareUtil.toastError(error.getMessage());}
        });
        sheetBinding.renameFolder.setOnClickListener(v -> {
            dialog.dismiss();
            showFolderNameDialog(folder, null, null);
        });
        sheetBinding.folderIconChange.setOnClickListener(v -> {
            dialog.dismiss();
            pendingIconFolderId = folder.id;
            try {
                pickFolderIcon.launch("image/*");
            } catch (Exception e) {
                pendingIconFolderId = null;
                SketchwareUtil.toastError(e.getMessage() == null ? e.toString() : e.getMessage());
            }
        });
        boolean hasIcon = foldersManager.getIconFile(folder) != null;
        sheetBinding.folderIconRemove.setVisibility(hasIcon ? View.VISIBLE : View.GONE);
        sheetBinding.folderIconRemove.setOnClickListener(v -> {
            dialog.dismiss();
            foldersManager.setFolderIcon(folder.id, null);
            refreshProjectsList();
        });
        sheetBinding.moveFolder.setOnClickListener(v -> {
            dialog.dismiss();
            showMoveFolderSheet(folder);
        });
        sheetBinding.deleteFolder.setOnClickListener(v -> {
            dialog.dismiss();
            new MaterialAlertDialogBuilder(requireActivity())
                    .setIcon(R.drawable.icon_delete)
                    .setTitle(R.string.project_folders_delete)
                    .setMessage(getString(R.string.project_folders_delete_message, folder.name))
                    .setPositiveButton(R.string.common_word_delete, (d, which) -> {
                        foldersManager.deleteFolder(folder.id);
                        SketchwareUtil.toast(getString(R.string.project_folders_deleted));
                        refreshProjectsList();
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
        dialog.show();
    }

    /** Copies the picked image (cropped to a square, scaled down) into the app's folder icons and uses it. */
    private void setFolderIconFromUri(@NonNull String folderId, @NonNull Uri uri) {
        android.content.Context context = requireContext().getApplicationContext();
        new Thread(() -> {
            String error = null;
            try {
                java.io.File tmp = new java.io.File(context.getCacheDir(), "folder_icon_pick");
                try (java.io.InputStream in = context.getContentResolver().openInputStream(uri);
                     java.io.OutputStream out = new java.io.FileOutputStream(tmp)) {
                    if (in == null) throw new java.io.IOException("Can't open " + uri);
                    byte[] buffer = new byte[16384];
                    int read;
                    while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                }
                android.graphics.Bitmap bitmap = FoldersAdapter.decodeIcon(tmp, 512);
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
                if (bitmap == null) throw new java.io.IOException(context.getString(R.string.project_folders_icon_invalid));
                int side = Math.min(bitmap.getWidth(), bitmap.getHeight());
                android.graphics.Bitmap square = android.graphics.Bitmap.createBitmap(bitmap,
                        (bitmap.getWidth() - side) / 2, (bitmap.getHeight() - side) / 2, side, side);
                int target = Math.min(side, 256);
                android.graphics.Bitmap scaled = android.graphics.Bitmap.createScaledBitmap(square, target, target, true);
                java.io.File iconFile = foldersManager.newIconFile(folderId);
                try (java.io.OutputStream out = new java.io.FileOutputStream(iconFile)) {
                    scaled.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                }
                if (!foldersManager.setFolderIcon(folderId, iconFile.getName())) {
                    //noinspection ResultOfMethodCallIgnored
                    iconFile.delete();
                }
            } catch (Exception e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String finalError = error;
            if (getActivity() == null) return;
            requireActivity().runOnUiThread(() -> {
                if (binding == null) return;
                if (finalError != null) {
                    SketchwareUtil.toastError(finalError);
                } else {
                    SketchwareUtil.toast(getString(R.string.project_folders_icon_changed));
                }
                refreshProjectsList();
            });
        }, "folder-icon").start();
    }

    /**
     * Shows a dialog to create a new folder in the current location, or to rename an existing folder.
     *
     * @param folderToRename  the folder to rename, or null to create a new folder
     * @param parentIdForNew  where to create the new folder (ignored when renaming)
     * @param onDone          called after the folder was created/renamed, can be null
     */
    private void showFolderNameDialog(@Nullable ProjectFoldersManager.Folder folderToRename,
                                      @Nullable String parentIdForNew,
                                      @Nullable Runnable onDone) {
        boolean isRename = folderToRename != null;
        String parentId = isRename ? folderToRename.parentId
                : (parentIdForNew == null ? currentFolderId : parentIdForNew);

        DialogProjectFolderNameBinding dialogBinding = DialogProjectFolderNameBinding.inflate(getLayoutInflater());
        if (isRename) {
            dialogBinding.inputText.setText(folderToRename.name);
            dialogBinding.inputText.selectAll();
        }

        AlertDialog dialog = new MaterialAlertDialogBuilder(requireActivity())
                .setTitle(isRename ? R.string.project_folders_rename : R.string.common_word_new_folder)
                .setView(dialogBinding.getRoot())
                .setPositiveButton(isRename ? R.string.common_word_save : R.string.common_word_create, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .create();

        Runnable submit = () -> {
            String name = dialogBinding.inputText.getText() == null ? "" : dialogBinding.inputText.getText().toString().trim();
            String error = null;
            if (name.isEmpty()) {
                error = getString(R.string.project_folders_name_empty);
            } else if (name.length() > ProjectFoldersManager.MAX_NAME_LENGTH) {
                error = getString(R.string.project_folders_name_too_long, ProjectFoldersManager.MAX_NAME_LENGTH);
            } else if (name.contains("/")) {
                error = getString(R.string.project_folders_name_invalid);
            } else if (foldersManager.nameExists(parentId, name, isRename ? folderToRename.id : null)) {
                error = getString(R.string.project_folders_name_exists);
            }
            if (error != null) {
                dialogBinding.textInputLayout.setError(error);
                return;
            }

            if (isRename) {
                foldersManager.renameFolder(folderToRename.id, name);
                updateFolderHeader();
            } else {
                foldersManager.createFolder(parentId, name);
                SketchwareUtil.toast(getString(R.string.project_folders_created));
            }
            dialog.dismiss();
            refreshProjectsList();
            if (onDone != null) onDone.run();
        };

        dialogBinding.inputText.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                dialogBinding.textInputLayout.setError(null);
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });
        dialogBinding.inputText.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                submit.run();
                return true;
            }
            return false;
        });

        dialog.setOnShowListener(d -> {
            Button positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            positive.setOnClickListener(v -> submit.run());
            dialogBinding.inputText.requestFocus();
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.show();
    }

    /**
     * Opens a bottom sheet where the user browses folders (including nested ones) and picks
     * where the project should be moved. The project is moved only after "Move here" is clicked.
     */
    public void showMoveProjectDialog(@NonNull HashMap<String, Object> project) {
        String scId = MapUtils.c(project, "sc_id");
        String projectName = MapUtils.c(project, "my_ws_name");
        if (projectName.isEmpty()) projectName = MapUtils.c(project, "my_app_name");
        String currentProjectFolder = foldersManager.getProjectFolder(scId);

        new MoveToFolderSheet(requireActivity(),
                getString(R.string.project_folders_move_project),
                projectName,
                currentProjectFolder,
                null,
                (parentId, onCreated) -> showFolderNameDialog(null, parentId, onCreated),
                target -> {
                    foldersManager.setProjectFolder(scId, target);
                    SketchwareUtil.toast(getString(R.string.project_folders_moved, folderDisplayName(target)));
                    refreshProjectsList();
                }).show();
    }

    /**
     * Moves the projects picked in multi-select mode to one folder.
     */
    public void showMoveProjectsDialog(@NonNull java.util.List<HashMap<String, Object>> projects, @Nullable Runnable onMoved) {
        // all in the same folder: that's the current location ("Move here" is disabled there), else none
        String common = null;
        for (HashMap<String, Object> project : projects) {
            String folder = foldersManager.getProjectFolder(MapUtils.c(project, "sc_id"));
            if (common == null) {
                common = folder;
            } else if (!common.equals(folder)) {
                common = "*mixed*";
                break;
            }
        }
        if (common == null) common = "*mixed*";

        new MoveToFolderSheet(requireActivity(),
                getString(R.string.project_move_to_folder),
                getString(R.string.project_multi_select_count, projects.size()),
                common,
                null,
                (parentId, onCreated) -> showFolderNameDialog(null, parentId, onCreated),
                target -> {
                    for (HashMap<String, Object> project : projects) {
                        foldersManager.setProjectFolder(MapUtils.c(project, "sc_id"), target);
                    }
                    SketchwareUtil.toast(getString(R.string.project_folders_moved, folderDisplayName(target)));
                    if (onMoved != null) onMoved.run();
                    refreshProjectsList();
                }).show();
    }

    /**
     * Same as {@link #showMoveProjectDialog(HashMap)}, but for moving a whole folder (with its content).
     */
    private void showMoveFolderSheet(@NonNull ProjectFoldersManager.Folder folder) {
        // A folder can't be moved into itself or into one of its sub-folders
        Set<String> excluded = new HashSet<>(foldersManager.getDescendantIds(folder.id));
        excluded.add(folder.id);

        new MoveToFolderSheet(requireActivity(),
                getString(R.string.project_folders_move_folder),
                folder.name,
                folder.parentId,
                excluded,
                (parentId, onCreated) -> showFolderNameDialog(null, parentId, onCreated),
                target -> {
                    if (foldersManager.nameExists(target, folder.name, folder.id)) {
                        SketchwareUtil.toastError(getString(R.string.project_folders_name_exists_in_target, folder.name));
                        return;
                    }
                    if (!foldersManager.moveFolder(folder.id, target)) {
                        SketchwareUtil.toastError(getString(R.string.project_folders_cant_move_inside_itself));
                        return;
                    }
                    SketchwareUtil.toast(getString(R.string.project_folders_moved, folderDisplayName(target)));
                    updateFolderHeader();
                    refreshProjectsList();
                }).show();
    }

    private String folderDisplayName(@Nullable String folderId) {
        ProjectFoldersManager.Folder folder = foldersManager.getFolder(folderId);
        return folder == null ? getString(R.string.common_word_projects) : folder.name;
    }

    /**
     * Called by {@link ProjectsAdapter} after a project was deleted.
     */
    public void onProjectDeleted(@NonNull String scId) {
        executorService.execute(() -> foldersManager.removeProject(scId));
        updateListsVisibility();
    }

    // endregion

    private void showProjectSortingDialog() {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(requireActivity());
        dialog.setTitle(R.string.logic_sort_menu);

        SortProjectDialogBinding dialogBinding = SortProjectDialogBinding.inflate(LayoutInflater.from(requireActivity()));
        RadioButton sortByName = dialogBinding.sortByName;
        RadioButton sortByID = dialogBinding.sortByID;
        RadioButton sortOrderAsc = dialogBinding.sortOrderAsc;
        RadioButton sortOrderDesc = dialogBinding.sortOrderDesc;

        int storedValue = preference.a("sortBy", ProjectComparator.DEFAULT);
        if ((storedValue & ProjectComparator.SORT_BY_NAME) == ProjectComparator.SORT_BY_NAME) {
            sortByName.setChecked(true);
        } else if ((storedValue & ProjectComparator.SORT_BY_ID) == ProjectComparator.SORT_BY_ID) {
            sortByID.setChecked(true);
        }
        if ((storedValue & ProjectComparator.SORT_ORDER_ASCENDING) == ProjectComparator.SORT_ORDER_ASCENDING) {
            sortOrderAsc.setChecked(true);
        } else if ((storedValue & ProjectComparator.SORT_ORDER_DESCENDING) == ProjectComparator.SORT_ORDER_DESCENDING) {
            sortOrderDesc.setChecked(true);
        }

        dialog.setView(dialogBinding.getRoot());
        dialog.setPositiveButton(R.string.common_word_save, (v, which) -> {
            int sortValue = 0;
            if (sortByName.isChecked()) {
                sortValue |= ProjectComparator.SORT_BY_NAME;
            }
            if (sortByID.isChecked()) {
                sortValue |= ProjectComparator.SORT_BY_ID;
            }
            if (sortOrderAsc.isChecked()) {
                sortValue |= ProjectComparator.SORT_ORDER_ASCENDING;
            }
            if (sortOrderDesc.isChecked()) {
                sortValue |= ProjectComparator.SORT_ORDER_DESCENDING;
            }
            preference.a("sortBy", sortValue, true);
            v.dismiss();
            refreshProjectsList();
        });
        dialog.setNegativeButton(R.string.common_word_cancel, null);
        dialog.show();
    }

    private static class ProjectDiffCallback extends DiffUtil.Callback {
        private final List<HashMap<String, Object>> oldList;
        private final List<HashMap<String, Object>> newList;

        public ProjectDiffCallback(List<HashMap<String, Object>> oldList, List<HashMap<String, Object>> newList) {
            this.oldList = oldList;
            this.newList = newList;
        }

        @Override
        public int getOldListSize() {
            return oldList.size();
        }

        @Override
        public int getNewListSize() {
            return newList.size();
        }

        @Override
        public boolean areItemsTheSame(int oldItemPosition, int newItemPosition) {
            String oldId = (String) oldList.get(oldItemPosition).get("sc_id");
            String newId = (String) newList.get(newItemPosition).get("sc_id");
            return oldId.equals(newId);
        }

        @Override
        public boolean areContentsTheSame(int oldItemPosition, int newItemPosition) {
            HashMap<String, Object> oldItem = oldList.get(oldItemPosition);
            HashMap<String, Object> newItem = newList.get(newItemPosition);
            return oldItem.equals(newItem);
        }
    }
}
