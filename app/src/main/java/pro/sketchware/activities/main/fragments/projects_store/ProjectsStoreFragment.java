package pro.sketchware.activities.main.fragments.projects_store;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.LinearSnapHelper;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SnapHelper;

import com.google.android.material.transition.MaterialFadeThrough;

import pro.sketchware.BuildConfig;
import pro.sketchware.activities.main.fragments.projects_store.adapters.StorePagerProjectsAdapter;
import pro.sketchware.activities.main.fragments.projects_store.adapters.StoreProjectsAdapter;
import pro.sketchware.R;
import pro.sketchware.activities.main.fragments.projects_store.api.ProjectModel;
import pro.sketchware.activities.main.fragments.projects_store.api.SketchubAPI;
import pro.sketchware.activities.main.fragments.projects_store.api.SketchubWeb;
import pro.sketchware.activities.main.fragments.projects_store.classes.CenterZoomListener;
import pro.sketchware.databinding.FragmentProjectsStoreBinding;
import pro.sketchware.utility.UI;

public class ProjectsStoreFragment extends Fragment {
    private FragmentProjectsStoreBinding binding;
    private SketchubAPI sketchubAPI;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setEnterTransition(new MaterialFadeThrough());
        setReturnTransition(new MaterialFadeThrough());
        setExitTransition(new MaterialFadeThrough());
        setReenterTransition(new MaterialFadeThrough());
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FragmentProjectsStoreBinding.inflate(inflater, container, false);
        sketchubAPI = new SketchubAPI(pro.sketchware.activities.main.fragments.projects_store.api.SketchubAccount.effectiveApiKey(requireContext()));
        return binding.getRoot();
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        setupRecyclerView(binding.editorsChoiceProjectsRecyclerView);
        fetchData();

        UI.addSystemWindowInsetToPadding(binding.textEditorsChoice, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.editorsChoiceProjectsRecyclerView, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.textRecent, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.recentProjectsRecyclerView, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.textMostDownloaded, true, false, true, false);
        UI.addSystemWindowInsetToPadding(binding.mostDownloadedProjectsRecyclerView, true, false, true, true);
        UI.addSystemWindowInsetToMargin(binding.cardWarning, true, false, true, false);
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        binding = null; // avoid memory leaks
    }

    private void setupRecyclerView(RecyclerView recyclerView) {
        LinearLayoutManager layoutManager = new LinearLayoutManager(getContext(), LinearLayoutManager.HORIZONTAL, false);
        recyclerView.setLayoutManager(layoutManager);

        SnapHelper snapHelper = new LinearSnapHelper();
        snapHelper.attachToRecyclerView(recyclerView);

        recyclerView.addOnScrollListener(new CenterZoomListener());

        recyclerView.setClipToPadding(false);
        recyclerView.setClipChildren(false);

        ViewParent parent = recyclerView.getParent();
        if (parent instanceof ViewGroup) {
            ((ViewGroup) parent).setClipChildren(false);
            ((ViewGroup) parent).setClipToPadding(false);
        }
    }

    private boolean usingWebsite;

    private void fetchData() {
        var activity = getActivity();
        if (!sketchubAPI.hasKey()) {
            fetchFromWebsite();
            return;
        }
        sketchubAPI.getEditorsChoicerProjects(1, projectModel -> {
            if (binding == null) return;
            if (projectModel != null && projectModel.getProjects() != null && !projectModel.getProjects().isEmpty()) {
                binding.editorsChoiceProjectsRecyclerView.setAdapter(new StorePagerProjectsAdapter(projectModel.getProjects(), activity));
            } else {
                // the key isn't accepted (or the API is down): the public website instead
                fetchFromWebsite();
            }
        });
        sketchubAPI.getMostDownloadedProjects(1, projectModel -> {
            if (binding == null || usingWebsite) return;
            if (projectModel != null && projectModel.getProjects() != null) {
                binding.mostDownloadedProjectsRecyclerView.setAdapter(new StoreProjectsAdapter(projectModel.getProjects(), activity));
            }
        });
        sketchubAPI.getRecentProjects(1, projectModel -> {
            if (binding == null || usingWebsite) return;
            if (projectModel != null && projectModel.getProjects() != null) {
                binding.recentProjectsRecyclerView.setAdapter(new StoreProjectsAdapter(projectModel.getProjects(), activity));
            }
        });
    }

    /**
     * Sketchware Arena: the projects of web.sketchub.in (the API needs the private key of the official builds).
     * Editor's choice, New &amp; Updated and Trending (instead of most downloaded) of its home page.
     */
    private void fetchFromWebsite() {
        if (usingWebsite) return;
        usingWebsite = true;
        var activity = getActivity();
        new Thread(() -> {
            java.util.Map<String, java.util.List<ProjectModel.Project>> sections;
            try {
                sections = SketchubWeb.home();
                java.util.List<ProjectModel.Project> editors = sections.get(SketchubWeb.SECTION_EDITORS_CHOICE);
                if (editors != null) {
                    // the big cards show the description and screenshots: only on the project pages
                    for (int i = 0; i < editors.size() && i < 8; i++) {
                        try {
                            SketchubWeb.details(editors.get(i));
                        } catch (Exception ignored) {
                        }
                    }
                }
            } catch (Exception e) {
                android.util.Log.w("ProjectsStore", "Sketchub website", e);
                sections = null;
            }
            var result = sections;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                if (binding == null || !isAdded()) return;
                if (result == null) {
                    binding.storeSideNote.setText(R.string.store_sketchub_unreachable);
                    return;
                }
                binding.storeSideNote.setText(R.string.store_sketchub_website_note);
                java.util.List<ProjectModel.Project> editors = result.get(SketchubWeb.SECTION_EDITORS_CHOICE);
                java.util.List<ProjectModel.Project> recent = result.get(SketchubWeb.SECTION_RECENT);
                java.util.List<ProjectModel.Project> trending = result.get(SketchubWeb.SECTION_TRENDING);
                if (trending == null) trending = result.get(SketchubWeb.SECTION_MOST_LIKED);
                if (editors != null) {
                    java.util.List<ProjectModel.Project> top = new java.util.ArrayList<>(editors.subList(0, Math.min(8, editors.size())));
                    binding.editorsChoiceProjectsRecyclerView.setAdapter(new StorePagerProjectsAdapter(top, activity));
                }
                if (recent != null) binding.recentProjectsRecyclerView.setAdapter(new StoreProjectsAdapter(recent, activity));
                if (trending != null) {
                    binding.textMostDownloaded.setText(R.string.store_sketchub_trending);
                    binding.mostDownloadedProjectsRecyclerView.setAdapter(new StoreProjectsAdapter(trending, activity));
                }
            });
        }).start();
    }
}
