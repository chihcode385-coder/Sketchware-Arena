package pro.sketchware.activities.main.fragments.projects_store;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.animation.LinearInterpolator;
import android.widget.LinearLayout;

import androidx.core.widget.NestedScrollView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.chip.Chip;
import com.google.gson.Gson;

import java.text.DateFormat;
import java.util.ArrayList;
import java.util.Date;

import pro.sketchware.activities.main.fragments.projects_store.adapters.ProjectScreenshotsAdapter;
import pro.sketchware.activities.main.fragments.projects_store.api.ProjectModel;
import pro.sketchware.databinding.FragmentStoreProjectPreviewBinding;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.UI;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;

public class ProjectPreviewActivity extends BaseAppCompatActivity {
    private static final long TITLE_CONTAINER_FADE_DURATION = 150L;

    private FragmentStoreProjectPreviewBinding binding;
    private ProjectModel.Project project;
    private boolean isTitleContainerShown;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);

        binding = FragmentStoreProjectPreviewBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());

        loadProjectData(getIntent().getExtras());
    }

    private void loadProjectData(Bundle bundle) {
        if (bundle == null) return;

        String json = bundle.getString("project_json");
        project = new Gson().fromJson(json, ProjectModel.Project.class);
        if (project == null) {
            finish();
            return;
        }
        bindProject();
        binding.btnComments.setOnClickListener(v -> openCommentsSheet());
        binding.btnDownload.setOnClickListener(v -> SketchubDownloadActivity.start(this, project.getId(), project.getTitle()));
        binding.btnOpenIn.setOnClickListener(v -> openProject());
        binding.btnBack.setOnClickListener(v -> finish());
        UI.addSystemWindowInsetToPadding(binding.content, true, true, true, true);
        UI.addSystemWindowInsetToMargin(binding.buttonsContainer, true, false, true, true);
        UI.addSystemWindowInsetToPadding(binding.topScrim, false, true, false, false);
        UI.addSystemWindowInsetToPadding(binding.toolbar, true, true, true, false);
        setupScrollTitle();
        if (empty(project.getUserName()) || empty(project.getProjectSize())) {
            // a project of the website list: the rest of its details are on its page
            new Thread(() -> {
                try {
                    pro.sketchware.activities.main.fragments.projects_store.api.SketchubWeb.details(project);
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) bindProject();
                    });
                } catch (Exception e) {
                    android.util.Log.w("ProjectPreview", "Sketchub details", e);
                }
            }).start();
        }
    }

    private static boolean empty(String s) {
        return s == null || s.isEmpty();
    }

    private static String orEmpty(String s) {
        return s == null ? "" : s;
    }

    private void bindProject() {
        binding.name.setText(orEmpty(project.getTitle()));
        binding.author.setText(orEmpty(project.getUserName()));
        binding.description.setText(orEmpty(project.getDescription()));

        String whatIsNew = orEmpty(project.getWhatsnew());
        if (whatIsNew.isEmpty()) {
            binding.cardWhatIsNew.setVisibility(View.GONE);
        } else {
            binding.cardWhatIsNew.setVisibility(View.VISIBLE);
            binding.whatIsNew.setText(whatIsNew);
        }

        binding.chipsContainer.removeAllViews();
        if ("1".equals(project.getIsEditorChoice())) {
            addChip(Helper.getResString(R.string.msg_editor_s_choice));
        }

        if ("1".equals(project.getIsVerified())) {
            addChip(Helper.getResString(R.string.project_preview_verified));
        }

        if (!empty(project.getCategory())) addChip(project.getCategory());
        if (!empty(project.getProjectType())) addChip(project.getProjectType());

        binding.downloads.setText(Helper.getResString(R.string.project_preview_downloads_value,
                empty(project.getDownloads()) ? "–" : project.getDownloads()));
        binding.filesize.setText(Helper.getResString(R.string.project_preview_size_value,
                empty(project.getProjectSize()) ? "–" : project.getProjectSize()));
        String released = "–";
        try {
            long time = Long.parseLong(project.getPublishedTimestamp());
            released = DateFormat.getDateInstance().format(new Date(time));
        } catch (Exception ignored) {
        }
        binding.timestamp.setText(Helper.getResString(R.string.project_preview_released_value, released));

        binding.toolbarTitle.setSelected(true);
        binding.toolbarTitle.setText(orEmpty(project.getTitle()));
        binding.toolbarSubtitle.setText(orEmpty(project.getUserName()));

        ArrayList<String> screenshots = new ArrayList<>();
        for (int i = 0; i <= 4; i++) {
            String screenshot = getScreenshot(i);
            if (screenshot != null && !screenshot.isEmpty()) {
                screenshots.add(screenshot);
            }
        }

        binding.screenshots.setAdapter(new ProjectScreenshotsAdapter(screenshots));
        binding.textScreenshots.setVisibility(screenshots.isEmpty() ? View.GONE : View.VISIBLE);

        if (!empty(project.getIcon())) UI.loadImageFromUrl(binding.icon, project.getIcon());
    }

    private void setupScrollTitle() {
        binding.scrollView.setOnScrollChangeListener((NestedScrollView.OnScrollChangeListener) (v, v1, v2, v3, v4) -> {
            int[] location = new int[2];
            binding.author.getLocationOnScreen(location);

            if (location[1] + binding.author.getHeight() + UI.getStatusBarHeight(this) < binding.toolbar.getHeight()) {
                if (isTitleContainerShown) return;
                isTitleContainerShown = true;

                binding.toolbarTitleContainer.setVisibility(View.VISIBLE);
                binding.toolbarTitleContainer.setTranslationY(24f);

                binding.topScrim.animate().alpha(1f).setDuration(TITLE_CONTAINER_FADE_DURATION).start();
                binding.toolbarTitleContainer.animate()
                        .alpha(1f)
                        .translationY(0f)
                        .setInterpolator(new LinearInterpolator())
                        .setDuration(TITLE_CONTAINER_FADE_DURATION)
                        .start();
            } else {
                if (!isTitleContainerShown) return;
                isTitleContainerShown = false;

                binding.topScrim.animate().alpha(0f).setDuration(TITLE_CONTAINER_FADE_DURATION).start();
                binding.toolbarTitleContainer.animate()
                        .translationY(24f)
                        .alpha(0f)
                        .setInterpolator(new LinearInterpolator())
                        .setDuration(TITLE_CONTAINER_FADE_DURATION)
                        .start();
            }
        });
    }

    private void addChip(String name) {
        Chip chip = new Chip(binding.chipsContainer.getContext());
        chip.setText(name);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -1);
        params.setMarginEnd(SketchwareUtil.dpToPx(12f));
        binding.chipsContainer.addView(chip, params);
    }

    private void openCommentsSheet() {
        CommentsBottomSheet sheet = new CommentsBottomSheet();
        sheet.show(getSupportFragmentManager(), /* tag= */ CommentsBottomSheet.class.getSimpleName());
    }

    private String getScreenshot(int index) {
        return switch (index) {
            case 0 -> project.getScreenshot1();
            case 1 -> project.getScreenshot2();
            case 2 -> project.getScreenshot3();
            case 3 -> project.getScreenshot4();
            case 4 -> project.getScreenshot5();
            default -> null;
        };
    }

    private void openProject() {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        intent.setData(Uri.parse("https://web.sketchub.in/p/" + project.getId()));
        startActivity(intent);
    }
}
