package com.besome.sketch.design;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import pro.sketchware.gradle.GradleBuildLog;
import pro.sketchware.gradle.GradleBuildLogActivity;
import pro.sketchware.gradle.GradleBuildMode;
import pro.sketchware.gradle.TerminalBuild;
import pro.sketchware.activities.github.GitHubActionsBuild;
import pro.sketchware.activities.github.GitHubClient;
import pro.sketchware.activities.github.GitHubActivity;
import pro.sketchware.gradle.GradleProjectSync;
import pro.sketchware.databinding.BottomSheetBuildSystemBinding;
import android.app.Activity;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.util.Pair;
import android.view.Menu;
import android.view.SubMenu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;
import androidx.coordinatorlayout.widget.CoordinatorLayout;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.FileProvider;
import androidx.core.view.GravityCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.drawerlayout.widget.DrawerLayout;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentPagerAdapter;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager.widget.ViewPager;

import com.besome.sketch.adapters.JavaFileAdapter;
import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.common.SrcViewerActivity;
import com.besome.sketch.editor.manage.ManageCollectionActivity;
import com.besome.sketch.editor.manage.ViewSelectorActivity;
import com.besome.sketch.editor.manage.font.ManageFontActivity;
import com.besome.sketch.editor.manage.image.ManageImageActivity;
import com.besome.sketch.editor.manage.library.ManageLibraryActivity;
import com.besome.sketch.editor.manage.sound.ManageSoundActivity;
import com.besome.sketch.editor.manage.view.ManageViewActivity;
import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.besome.sketch.lib.ui.CustomViewPager;
import com.besome.sketch.tools.CompileLogActivity;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.snackbar.Snackbar;
import com.google.firebase.crashlytics.FirebaseCrashlytics;
import pro.sketchware.utility.AnalyticsHelper;
import com.topjohnwu.superuser.Shell;

import java.io.File;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import a.a.a.DB;
import a.a.a.DeviceUtils;
import a.a.a.Ox;
import a.a.a.ProjectBuilder;
import a.a.a.ViewEditorFragment;
import a.a.a.bB;
import a.a.a.bC;
import a.a.a.br;
import a.a.a.cC;
import a.a.a.eC;
import a.a.a.jC;
import a.a.a.kC;
import a.a.a.lC;
import a.a.a.UiUtils;
import a.a.a.rs;
import a.a.a.wq;
import a.a.a.MapUtils;
import a.a.a.yq;
import a.a.a.zy;
import dev.chrisbanes.insetter.Insetter;
import mod.agus.jcoderz.editor.manage.permission.ManagePermissionActivity;
import mod.agus.jcoderz.editor.manage.resource.ManageResourceActivity;
import mod.bobur.FloatingProgressWindow;
import mod.hey.studios.activity.managers.assets.ManageAssetsActivity;
import mod.hey.studios.activity.managers.java.ManageJavaActivity;
import mod.hey.studios.compiler.kotlin.KotlinCompilerBridge;
import mod.hey.studios.project.custom_blocks.CustomBlocksDialog;
import pro.sketchware.activities.settings.CodeShrinkingActivity;
import mod.hey.studios.project.proguard.ProguardHandler;
import mod.hey.studios.project.stringfog.StringfogHandler;
import mod.hey.studios.util.Helper;
import mod.hey.studios.util.SystemLogPrinter;
import mod.hilal.saif.activities.android_manifest.AndroidManifestInjection;
import mod.hilal.saif.activities.tools.ConfigActivity;
import mod.jbk.build.BuildProgressReceiver;
import mod.jbk.build.BuiltInLibraries;
import mod.jbk.diagnostic.CompileErrorSaver;
import mod.jbk.diagnostic.MissingFileException;
import mod.jbk.util.LogUtil;
import mod.khaled.logcat.LogReaderActivity;
import pro.sketchware.R;
import pro.sketchware.blackbox.EmbeddedBlackBox;
import pro.sketchware.core.apply.ApplyChanges;
import pro.sketchware.core.apply.IncrementalCompiler;
import pro.sketchware.blackbox.EmulatorAppsActivity;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.activities.debug.RemoteDebugActivity;
import pro.sketchware.core.debug.RemoteDebugManager;
import pro.sketchware.core.debug.RemoteDebugSettings;
import pro.sketchware.core.debug.RemoteDeviceTarget;
import pro.sketchware.activities.appcompat.ManageAppCompatActivity;
import pro.sketchware.activities.editor.command.ManageXMLCommandActivity;
import pro.sketchware.activities.editor.view.CodeViewerActivity;
import pro.sketchware.activities.editor.view.ViewCodeEditorActivity;
import pro.sketchware.activities.resourceseditor.ResourcesEditorActivity;
import pro.sketchware.databinding.DesignBinding;
import pro.sketchware.databinding.FileSelectorPopupSelectJavaBinding;
import pro.sketchware.dialogs.BuildSettingsBottomSheet;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.ThemeUtils;
import pro.sketchware.utility.apk.ApkSignatures;
import pro.sketchware.utility.SketchwarePaths;

public class DesignActivity extends BaseAppCompatActivity implements View.OnClickListener, pro.sketchware.ai.agent.AiBuilder.Host {

    @Override
    protected void attachBaseContext(android.content.Context newBase) {
        super.attachBaseContext(pro.sketchware.translation.TranslationOverrides.wrap(newBase));
    }
    public static String sc_id;
    public DesignBinding binding;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final FirebaseCrashlytics crashlytics = FirebaseCrashlytics.getInstance();
    private ImageView xmlLayoutOrientation;
    private boolean B;
    private int currentTabNumber;
    private CustomViewPager viewPager;
    private CoordinatorLayout coordinatorLayout;
    private DrawerLayout drawer;
    private yq q;
    private DB r;
    private DB t;
    private Menu bottomMenu;
    private PopupMenu bottomPopupMenu;
    private MaterialButton btnRun;
    private MaterialButton btnOptions;
    private ProjectFileBean projectFile;
    private static final int REQUEST_BLOCK_REFACTOR = 7322;
    private TextView fileName;
    private String currentJavaFileName;
    /** Sketchware Arena: a web project (Run = website preview, the logic is JavaScript instead of blocks) */
    private boolean webMode;
    private ViewEditorFragment viewTabAdapter;
    private FloatingProgressWindow fProgress;
    private boolean buildCancelReceiverRegistered;
    /** Tests chosen in "Recorded UI tests": run them on CI once the next cloud build is ready */
    @Nullable
    private String[] cloudTestsToRun;
    private final ActivityResultLauncher<Intent> openRecordedTests = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == RESULT_OK && result.getData() != null) {
            String[] tests = result.getData().getStringArrayExtra(pro.sketchware.tests.RecordedTestsActivity.EXTRA_SELECTED);
            if (tests != null && tests.length > 0) runRecordedTests(tests);
        }
    });
    private final ActivityResultLauncher<Intent> openDeviceManager = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == RESULT_OK && result.getData() != null
                && pro.sketchware.devices.DeviceManagerActivity.ACTION_CLOUD.equals(
                result.getData().getStringExtra(pro.sketchware.devices.DeviceManagerActivity.RESULT_ACTION))) {
            runOnCloudEmulator();
        }
    });
    /** Runs once after the next Save finishes (e.g. opening Git with the saved project). */
    private Runnable afterSave;
    private final ActivityResultLauncher<Intent> openVersionHistory = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == RESULT_OK && result.getData() != null
                && result.getData().getBooleanExtra(pro.sketchware.history.ProjectHistoryActivity.RESULT_RESTORED, false)) {
            // The project files were replaced: reload everything from disk without saving the old in-memory state
            SketchwareUtil.toast(getString(R.string.history_reopening));
            Intent reopen = new Intent(getIntent());
            reopen.putExtra("sc_id", sc_id);
            B = true;
            reopening = true;
            finish();
            startActivity(reopen);
        }
    });
    private final ActivityResultLauncher<Intent> openAiAgent = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        Intent data = result.getData();
        if (result.getResultCode() != RESULT_OK || data == null) return;
        // the same result may also wait in AiAgentActivity.takeResult: only once
        pro.sketchware.ai.agent.AiAgentActivity.takeResult(sc_id);
        onAiAgentResult(data);
    });

    /** The agent finished (its result, or the one it left when it ran in its own task, see onResume). */
    private void onAiAgentResult(Intent data) {
        boolean applied = data.getBooleanExtra(pro.sketchware.ai.agent.AiAgentActivity.RESULT_APPLIED, false);
        boolean rebuild = data.getBooleanExtra(pro.sketchware.ai.agent.AiAgentActivity.RESULT_REBUILD, false);
        if (!applied && !rebuild) return;
        // The agent changed the project files: reload everything from disk (without saving the old in-memory state)
        Intent reopen = new Intent(getIntent());
        reopen.removeExtra(EXTRA_AI_FIX);
        reopen.removeExtra(EXTRA_OPEN_BLOCK);
        reopen.removeExtra(EXTRA_OPEN_LOCATION);
        reopen.removeExtra(EXTRA_APPLY_CHANGES);
        reopen.putExtra("sc_id", sc_id);
        if (rebuild) reopen.putExtra(EXTRA_AI_FIX_BUILD, true);
        B = true;
        reopening = true;
        finish();
        startActivity(reopen);
    }
    private final ActivityResultLauncher<Intent> openCollectionManager = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == RESULT_OK) {
            if (viewTabAdapter != null) {
                viewTabAdapter.j();
            }
        }
    });
    private final ActivityResultLauncher<Intent> openResourcesManager = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == RESULT_OK) {
            if (viewTabAdapter != null && viewPager.getCurrentItem() == 0) {
                viewTabAdapter.i();
                refreshViewTabAdapter();
            }
        }
    });
    private final ActivityResultLauncher<Intent> openViewCodeEditor = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == RESULT_OK) {
            if (viewTabAdapter != null) {
                viewTabAdapter.i();
            }
        }
    });
    private rs eventTabAdapter;
    private br componentTabAdapter;
    private final ActivityResultLauncher<Intent> openImageManager = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == RESULT_OK) {
            refresh();
        }
    });
    public final ActivityResultLauncher<Intent> changeOpenFile = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == Activity.RESULT_OK) {
            assert result.getData() != null;
            projectFile = result.getData().getParcelableExtra("project_file");
            refresh();
        }
    });
    private final ActivityResultLauncher<Intent> openLibraryManager = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == RESULT_OK) {
            refresh();
            if (viewTabAdapter != null) {
                viewTabAdapter.n();
            }
        }
    });
    private final ActivityResultLauncher<Intent> openViewManager = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == RESULT_OK) {
            refresh();
        }
    });
    private BuildTask currentBuildTask;
    private static java.lang.ref.WeakReference<DesignActivity> renameHost = new java.lang.ref.WeakReference<>(null);

    /** Refactoring is an editor-model operation, not a rewrite of an open source-editor draft. */
    public static boolean isProjectRenameAllowed(String project) {
        DesignActivity host = renameHost.get();
        return host != null && !host.isFinishing() && !host.isDestroyed() && project.equals(sc_id)
                && !host.isBuildRunning() && (host.codeMode == null || !host.codeMode.isActive());
    }

    public void onProjectRenamed() {
        if (isFinishing() || isDestroyed() || projectFile == null) return;
        refreshViewTabAdapter();
        refreshEventTabAdapter();
        refreshComponentTabAdapter();
        invalidateOptionsMenu();
    }


    // ------------------------------------------------------------------ Sketchware Arena: background build
    private static final int PREBUILD_NONE = 0, PREBUILD_RUNNING = 1, PREBUILD_READY = 2, PREBUILD_FAILED = 3;
    private final android.os.Handler prebuildHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private final ExecutorService prebuildWatcher = Executors.newSingleThreadExecutor();
    private BuildTask prebuildTask;
    /** Fingerprint of the previous check (a background build starts when the change is a second old). */
    private String prebuildPrevious;
    /** Fingerprint the last background build was made for (also when it failed: no retry until the next change). */
    private String prebuildDone;
    private boolean prebuildChecking;
    private int prebuildState = PREBUILD_NONE;
    private boolean prebuildStopped;
    private final Runnable prebuildTick = new Runnable() {
        @Override
        public void run() {
            if (prebuildStopped) return;
            checkPrebuild();
            prebuildHandler.postDelayed(this, 1000);
        }
    };

    private boolean isBuildRunning() {
        return currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished;
    }

    /** Every second: did the project change? Then the changed parts are built in the background. */
    private void checkPrebuild() {
        if (prebuildChecking || q == null || sc_id == null || isFinishing()) return;
        if (isBuildRunning() || !pro.sketchware.build.BackgroundPrebuild.isAppInForeground()) return;
        prebuildChecking = true;
        String scId = sc_id;
        prebuildWatcher.execute(() -> {
            String signature = null;
            boolean enabled = false;
            try {
                enabled = pro.sketchware.build.BackgroundPrebuild.isEnabled(scId)
                        && !ProjectLanguage.isFlutter(scId) && !ProjectLanguage.isWeb(scId)
                        && !GradleBuildMode.isGradle(scId) && !GradleBuildMode.isTerminal(scId) && !GradleBuildMode.isGitHub(scId)
                        && !GradleBuildMode.isRelease(scId, GradleBuildMode.BUILD_SYSTEM_SKETCHWARE);
                if (enabled) signature = pro.sketchware.build.BackgroundPrebuild.signature(scId);
            } catch (Throwable ignored) {
                // a concurrent edit: the next check tries again
            }
            boolean on = enabled;
            String current = signature;
            runOnUiThread(() -> {
                prebuildChecking = false;
                if (isFinishing() || isDestroyed()) return;
                if (!on) {
                    if (prebuildTask != null) prebuildTask.canceled = true;
                    setPrebuildState(PREBUILD_NONE);
                    return;
                }
                onProjectSignature(current);
            });
        });
    }

    private void onProjectSignature(String signature) {
        if (signature == null) return;
        boolean stable = signature.equals(prebuildPrevious);
        prebuildPrevious = signature;
        if (prebuildTask != null) {
            // the project changed while it was building: stop, it starts again with the new state
            if (!signature.equals(prebuildTask.prebuildSignature)) prebuildTask.canceled = true;
            return;
        }
        if (signature.equals(prebuildDone) || isBuildRunning()) return;
        if (!stable) {
            if (prebuildState == PREBUILD_READY || prebuildState == PREBUILD_FAILED) setPrebuildState(PREBUILD_NONE);
            return; // still being edited: wait one more second
        }
        if (!pro.sketchware.build.BackgroundPrebuild.deviceAllows(this)) return;
        BuildTask task = new BuildTask(this, null);
        task.prebuild = true;
        task.prebuildSignature = signature;
        prebuildTask = task;
        setPrebuildState(PREBUILD_RUNNING);
        task.executePrebuild();
    }

    /** Called on the UI thread when a background build ended. */
    private void onPrebuildFinished(BuildTask task, boolean success) {
        if (task != prebuildTask) return;
        prebuildTask = null;
        if (task.canceled) {
            setPrebuildState(PREBUILD_NONE);
            return;
        }
        prebuildDone = task.prebuildSignature;
        setPrebuildState(success ? PREBUILD_READY : PREBUILD_FAILED);
    }

    private void setPrebuildState(int state) {
        prebuildState = state;
        updateRunBadge();
    }

    /** The Run button shows the state of the background build: ⋯ building, ⚡ ready, ⚠ errors found. */
    private void updateRunBadge() {
        if (btnRun == null || isBuildRunning()) return;
        String run = getString(R.string.common_word_run);
        switch (prebuildState) {
            case PREBUILD_RUNNING -> {
                btnRun.setText(run + " ⋯");
                androidx.appcompat.widget.TooltipCompat.setTooltipText(btnRun, getString(R.string.prebuild_running));
            }
            case PREBUILD_READY -> {
                btnRun.setText(run + " ⚡");
                androidx.appcompat.widget.TooltipCompat.setTooltipText(btnRun, getString(R.string.prebuild_ready));
            }
            case PREBUILD_FAILED -> {
                btnRun.setText(run + " ⚠");
                androidx.appcompat.widget.TooltipCompat.setTooltipText(btnRun, getString(R.string.prebuild_failed));
            }
            default -> {
                btnRun.setText(run);
                androidx.appcompat.widget.TooltipCompat.setTooltipText(btnRun, null);
            }
        }
    }

    private final BroadcastReceiver buildCancelReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (BuildTask.ACTION_CANCEL_BUILD.equals(intent.getAction())) {
                if (currentBuildTask != null) {
                    currentBuildTask.cancelBuild();
                }
            }
        }
    };

    /**
     * Saves the app's version information to the currently opened Sketchware project file.
     */
    private void saveVersionCodeInformationToProject() {
        HashMap<String, Object> projectMetadata = lC.b(sc_id);
        if (projectMetadata != null) {
            projectMetadata.put("sketchware_ver", DeviceUtils.d(getApplicationContext()));
            lC.b(sc_id, projectMetadata);
        }
    }

    private void loadProject(boolean haveSavedState) {
        projectFile = getDefaultProjectFile();
        jC.a(sc_id, haveSavedState);
        jC.b(sc_id, haveSavedState);
        kC var2 = jC.d(sc_id, haveSavedState);
        jC.c(sc_id, haveSavedState);
        cC.c(sc_id);
        bC.d(sc_id);
        if (!haveSavedState) {
            // the copy used by "Discard changes" is updated in the background (and incrementally), so Design shows up
            // without waiting for every image / sound / font of the project to be copied
            final String id = sc_id;
            pendingSnapshot = SNAPSHOT_EXECUTOR.submit(() -> pro.sketchware.project.ResourceSnapshot.take(id, var2));
        }
    }

    /** Copy of the project's resources that "Discard changes" restores; see {@link pro.sketchware.project.ResourceSnapshot}. */
    private static final ExecutorService SNAPSHOT_EXECUTOR = Executors.newSingleThreadExecutor();
    private static volatile java.util.concurrent.Future<?> pendingSnapshot;

    private static void awaitResourceSnapshot() {
        java.util.concurrent.Future<?> f = pendingSnapshot;
        if (f == null) return;
        try {
            f.get();
        } catch (Exception e) {
            LogUtil.e("DesignActivity", "Resource snapshot failed", e);
        }
        pendingSnapshot = null;
    }

    private static void takeResourceSnapshot() {
        awaitResourceSnapshot();
        pro.sketchware.project.ResourceSnapshot.take(sc_id, jC.d(sc_id));
    }

    private ProjectFileBean getDefaultProjectFile() {
        return jC.b(sc_id).b(ProjectFileBean.DEFAULT_XML_NAME);
    }

    private void refreshFileSelector() {
        if (projectFile == null) {
            projectFile = getDefaultProjectFile();
        }

        String javaFileName = projectFile.getJavaName();
        String xmlFileName = projectFile.getXmlName();

        if (!javaFileName.isEmpty()) {
            currentJavaFileName = javaFileName;
        }

        if (viewPager.getCurrentItem() == 0) {
            if (!ProjectFileBean.DEFAULT_XML_NAME.equals(xmlFileName) && jC.b(sc_id).b(xmlFileName) == null) {
                projectFile = getDefaultProjectFile();
                xmlFileName = ProjectFileBean.DEFAULT_XML_NAME;
            }
            fileName.setText(xmlFileName);
        } else {
            if (!ProjectFileBean.DEFAULT_JAVA_NAME.equals(currentJavaFileName) && jC.b(sc_id).a(currentJavaFileName) == null) {
                projectFile = getDefaultProjectFile();
                currentJavaFileName = ProjectFileBean.DEFAULT_JAVA_NAME;
            }
            fileName.setText(ProjectLanguage.getSourceFileName(sc_id, currentJavaFileName));
        }
        if (codeMode != null && codeMode.isActive()) {
            // Code mode: another screen was chosen → its code (the edits of the previous one are converted first)
            if (q != null) codeMode.switchFile(projectFile, q);
            onCodeModeTabChanged();
        }
    }

    /* ------------------------------------------------------------ Sketchware Arena: Code mode */

    private CodeModeController codeMode;

    /** Run options → Code mode: the Designer ↔ XML / Java editors (leaving converts the code into views and blocks). */
    void toggleCodeMode() {
        if (codeMode == null) return;
        if (codeMode.isActive()) {
            int tab = codeMode.selectedTab();
            codeMode.leave(() -> {
                SketchwareUtil.toast(getString(R.string.code_mode_left));
                boolean view = viewPager.getCurrentItem() == 0;
                for (int id : new int[]{7, 20, 21}) {
                    MenuItem item = bottomMenu.findItem(id);
                    if (item != null) item.setVisible(view);
                }
                if (viewPager.getCurrentItem() != tab) {
                    viewPager.setCurrentItem(tab); // onPageSelected refreshes the tab
                } else {
                    if (view && viewTabAdapter != null) viewTabAdapter.showHidePropertyView(true);
                    refresh();
                }
                invalidateOptionsMenu();
            });
            return;
        }
        if (projectFile == null || q == null) return;
        if (viewTabAdapter != null && viewTabAdapter.isPropertyViewVisible()) hideViewPropertyView();
        if (viewTabAdapter != null) viewTabAdapter.showHidePropertyView(false);
        codeMode.enter(projectFile, q, viewPager.getCurrentItem() == 0 ? 0 : 1);
        invalidateOptionsMenu();
    }

    /** The Code mode tab changed: the file name below shows the XML or the Java file. */
    void onCodeModeTabChanged() {
        if (codeMode == null || !codeMode.isActive()) return;
        String label = codeMode.currentFileLabel();
        if (label != null) fileName.setText(label);
        boolean view = codeMode.selectedTab() == 0;
        xmlLayoutOrientation.setImageResource(view ? R.drawable.ic_mtrl_frame_source : R.drawable.ic_mtrl_code);
        for (int id : new int[]{7, 20, 21}) {
            MenuItem item = bottomMenu.findItem(id);
            if (item != null) item.setVisible(false);
        }
    }

    private void refreshViewTabAdapter() {
        if (viewTabAdapter != null && projectFile != null) {
            int orientation = projectFile.orientation;
            if (orientation == ProjectFileBean.ORIENTATION_PORTRAIT) {
                xmlLayoutOrientation.setImageResource(R.drawable.ic_screen_portrait_grey600_24dp);
            } else if (orientation == ProjectFileBean.ORIENTATION_LANDSCAPE) {
                xmlLayoutOrientation.setImageResource(R.drawable.ic_screen_landscape_grey600_24dp);
            } else {
                xmlLayoutOrientation.setImageResource(R.drawable.ic_screen_rotation_grey600_24dp);
            }
            viewTabAdapter.initialize(projectFile);
        }
    }

    private void refreshEventTabAdapter() {
        if (eventTabAdapter != null && projectFile != null) {
            eventTabAdapter.setCurrentActivity(projectFile);
            eventTabAdapter.refreshEvents();
        }
    }

    private void refreshComponentTabAdapter() {
        if (componentTabAdapter != null && projectFile != null) {
            componentTabAdapter.setProjectFile(projectFile);
            componentTabAdapter.refreshData();
        }
    }

    private void refresh() {
        refreshFileSelector();
        if (viewPager.getCurrentItem() == 0) {
            refreshViewTabAdapter();
        } else {
            refreshEventTabAdapter();
            refreshComponentTabAdapter();
        }
    }

    public void setTouchEventEnabled(boolean touchEventEnabled) {
        if (touchEventEnabled) {
            viewPager.enableTouchEvent();
        } else {
            viewPager.disableTouchEvent();
        }
    }

    /**
     * Shows a Snackbar indicating that a problem occurred while compiling. The user can click on "SHOW" to get to {@link CompileLogActivity}.
     *
     * @param error The error, to be later displayed as text in {@link CompileLogActivity}
     */
    private void saveCompileLog(String error) {
        saveCompileLog(error, false);
    }

    /**
     * Sketchware Arena: never saves an empty log (AI Fix then had nothing to read): a missing message becomes a
     * note, and Gradle builds add the Gradle build log, where the real compiler errors are.
     */
    private void saveCompileLog(String error, boolean withGradleLog) {
        StringBuilder text = new StringBuilder(error == null || error.trim().isEmpty() || error.equals("null")
                ? "The build failed without an error message." : error);
        if (withGradleLog) {
            String gradle = GradleBuildLog.getLog();
            if (gradle != null && !gradle.trim().isEmpty() && !text.toString().contains(gradle.trim())) {
                if (gradle.length() > 60000) gradle = "…\n" + gradle.substring(gradle.length() - 60000);
                text.append("\n\n----- Gradle build log -----\n").append(gradle);
            }
        }
        new CompileErrorSaver(sc_id).writeLogsToFile(text.toString());
    }

    private void showCompileErrorSnackbar() {
        Snackbar snackbar = Snackbar.make(coordinatorLayout, R.string.design_show_compile_log, Snackbar.LENGTH_INDEFINITE);
        snackbar.setAction(Helper.getResString(R.string.common_word_show), v -> {
            if (!UiUtils.a()) {
                snackbar.dismiss();
                Intent intent = new Intent(getApplicationContext(), CompileLogActivity.class);
                intent.putExtra("sc_id", sc_id);
                intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
                startActivity(intent);
            }
        });
        snackbar.show();
    }

    /** Bundle extra: open an event with a block highlighted once the project is loaded (crash → block). */
    public static final String EXTRA_OPEN_BLOCK = "open_block";

    /** Bundle extra: open a place of the project once it's loaded (build error → layout): kind="layout", xml. */
    public static final String EXTRA_OPEN_LOCATION = "open_location";
    /** Boolean extra: Apply Changes to the running app (Code Inspector, after editing a block). */
    public static final String EXTRA_APPLY_CHANGES = "apply_changes";
    /** Boolean extra: start "AI Fix" for the last build error once the project is loaded. */
    public static final String EXTRA_AI_FIX = "ai_fix";
    /** Boolean extra (internal): the AI agent changed the project, build again to check its fix. */
    private static final String EXTRA_AI_FIX_BUILD = "ai_fix_build";
    /** String extra: start the AI Builder with this app description once the project is loaded. */
    public static final String EXTRA_AI_BUILD_IDEA = "ai_build_idea";
    /** Int extra: feature rounds of the AI Builder after the first version (-1 = until stopped). */
    public static final String EXTRA_AI_BUILD_ROUNDS = "ai_build_rounds";
    /** Boolean extra (internal): reopen the AI Builder chat after reloading its changes. */
    private static final String EXTRA_AI_BUILD_SHEET = "ai_build_sheet";

    private com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton aiBuilderChip;
    private pro.sketchware.ai.agent.AiBuilderSheet aiBuilderSheet;
    private int loadedAiVersion;
    private boolean projectLoaded;
    private Snackbar aiReloadSnackbar;

    // ------------------------------------------------------------------ AI Builder (AiBuilder.Host)

    private void maybeStartAiBuilder() {
        Intent pending = getIntent();
        String idea = pending.getStringExtra(EXTRA_AI_BUILD_IDEA);
        if (idea != null) {
            int rounds = pending.getIntExtra(EXTRA_AI_BUILD_ROUNDS, 3);
            pending.removeExtra(EXTRA_AI_BUILD_IDEA);
            pending.removeExtra(EXTRA_AI_BUILD_ROUNDS);
            pro.sketchware.ai.agent.AiBuilder builder = pro.sketchware.ai.agent.AiBuilder.start(this, sc_id, idea, rounds);
            builder.setHost(this);
            loadedAiVersion = 0;
            showAiBuilderSheet();
        } else if (pending.getBooleanExtra(EXTRA_AI_BUILD_SHEET, false)) {
            pending.removeExtra(EXTRA_AI_BUILD_SHEET);
            showAiBuilderSheet();
        }
        updateAiBuilderChip();
    }

    private void showAiBuilderSheet() {
        pro.sketchware.ai.agent.AiBuilder builder = pro.sketchware.ai.agent.AiBuilder.forProject(sc_id);
        if (builder == null || isFinishing()) return;
        if (aiBuilderSheet != null && aiBuilderSheet.isShowing()) return;
        aiBuilderSheet = pro.sketchware.ai.agent.AiBuilderSheet.show(this, builder);
    }

    private void updateAiBuilderChip() {
        if (coordinatorLayout == null) return;
        pro.sketchware.ai.agent.AiBuilder builder = pro.sketchware.ai.agent.AiBuilder.forProject(sc_id);
        if (builder == null) {
            if (aiBuilderChip != null) aiBuilderChip.setVisibility(View.GONE);
            return;
        }
        if (aiBuilderChip == null) {
            aiBuilderChip = new com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton(this);
            aiBuilderChip.setIconResource(R.drawable.ic_mtrl_ai);
            aiBuilderChip.setOnClickListener(v -> showAiBuilderSheet());
            aiBuilderChip.setOnLongClickListener(v -> {
                pro.sketchware.ai.agent.AiBuilder b = pro.sketchware.ai.agent.AiBuilder.forProject(sc_id);
                if (b == null) return false;
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.ai_builder_title)
                        .setMessage(b.isRunning() ? R.string.ai_builder_stop_question : R.string.ai_builder_close_question)
                        .setPositiveButton(b.isRunning() ? R.string.ai_agent_stop : R.string.common_word_close, (d, w) -> {
                            if (b.isRunning()) {
                                b.stop();
                            } else {
                                pro.sketchware.ai.agent.AiBuilder.close(sc_id);
                                updateAiBuilderChip();
                            }
                        })
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show();
                return true;
            });
            androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams lp = new androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.gravity = android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL;
            lp.bottomMargin = (int) SketchwareUtil.getDip(96);
            coordinatorLayout.addView(aiBuilderChip, lp);
        }
        aiBuilderChip.setVisibility(View.VISIBLE);
        String text;
        if (builder.isRunning()) {
            text = getString(R.string.ai_builder_round, builder.round(),
                    builder.maxRounds() >= pro.sketchware.ai.agent.AiBuilder.MAX_ROUNDS ? "∞" : String.valueOf(builder.maxRounds()));
        } else {
            text = getString(R.string.ai_builder_idle);
        }
        aiBuilderChip.setText("AI · " + text);
    }

    @Override
    public void saveForAiBuilder(Runnable then) {
        if (!projectLoaded || isFinishing() || isDestroyed() || B) {
            then.run();
            return;
        }
        new Thread(() -> {
            try {
                jC.d(sc_id).a();
                jC.b(sc_id).m();
                jC.a(sc_id).j();
                jC.d(sc_id).x();
                saveVersionCodeInformationToProject();
                takeResourceSnapshot();
            } catch (Exception e) {
                LogUtil.e("DesignActivity", "Saving for the AI Builder failed", e);
            }
            then.run();
        }, "save-for-ai-builder").start();
    }

    @Override
    public void reloadForAiBuilder() {
        if (!getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            return; // onResume reloads (the applied version changed)
        }
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
            if (aiReloadSnackbar != null && aiReloadSnackbar.isShown()) return;
            aiReloadSnackbar = Snackbar.make(coordinatorLayout, R.string.ai_builder_changes_ready, Snackbar.LENGTH_INDEFINITE)
                    .setAction(R.string.ai_builder_reload, v -> reloadForAiBuilder());
            aiReloadSnackbar.show();
            return;
        }
        boolean sheetOpen = aiBuilderSheet != null && aiBuilderSheet.isShowing();
        if (aiBuilderSheet != null) aiBuilderSheet.dismiss();
        Intent reopen = new Intent(getIntent());
        reopen.removeExtra(EXTRA_AI_BUILD_IDEA);
        reopen.removeExtra(EXTRA_AI_BUILD_ROUNDS);
        reopen.removeExtra(EXTRA_AI_FIX);
        reopen.removeExtra(EXTRA_OPEN_BLOCK);
        reopen.removeExtra(EXTRA_OPEN_LOCATION);
        reopen.removeExtra(EXTRA_APPLY_CHANGES);
        reopen.putExtra("sc_id", sc_id);
        if (sheetOpen) reopen.putExtra(EXTRA_AI_BUILD_SHEET, true);
        B = true;
        reopening = true;
        finish();
        startActivity(reopen);
        overridePendingTransition(0, 0);
    }

    @Override
    public void onAiBuilderStateChanged() {
        updateAiBuilderChip();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null || (intent.getBundleExtra(EXTRA_OPEN_BLOCK) == null
                && intent.getBundleExtra(EXTRA_OPEN_LOCATION) == null
                && !intent.getBooleanExtra(EXTRA_APPLY_CHANGES, false)
                && !intent.getBooleanExtra(EXTRA_AI_FIX, false))) return;
        String requested = intent.getStringExtra("sc_id");
        if (requested != null && requested.equals(sc_id)) {
            setIntent(intent);
            maybeOpenPendingBlock();
        } else if (requested != null) {
            // Another project is open: its unsaved changes are already kept (onSaveInstanceState), reopen
            finish();
            startActivity(new Intent(intent).setFlags(0));
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_BLOCK_REFACTOR && resultCode == RESULT_OK) {
            onProjectRenamed();
        }
    }

    private void maybeOpenPendingBlock() {
        Intent pending = getIntent();
        if (pending.getBooleanExtra(EXTRA_APPLY_CHANGES, false)) {
            pending.removeExtra(EXTRA_APPLY_CHANGES);
            applyChanges(ApplyChanges.Mode.AUTO);
            return;
        }
        if (pending.getBooleanExtra(EXTRA_AI_FIX_BUILD, false)) {
            pending.removeExtra(EXTRA_AI_FIX_BUILD);
            buildForAiFix();
            return;
        }
        if (pending.getBooleanExtra(EXTRA_AI_FIX, false)) {
            pending.removeExtra(EXTRA_AI_FIX);
            startAiFix();
            return;
        }
        Bundle location = pending.getBundleExtra(EXTRA_OPEN_LOCATION);
        if (location != null) {
            pending.removeExtra(EXTRA_OPEN_LOCATION);
            openLocation(location);
            return;
        }
        Bundle open = getIntent().getBundleExtra(EXTRA_OPEN_BLOCK);
        if (open == null) return;
        getIntent().removeExtra(EXTRA_OPEN_BLOCK);
        String javaName = open.getString("java");
        String target = open.getString("target");
        String event = open.getString("event");
        ProjectFileBean file = null;
        java.util.ArrayList<ProjectFileBean> activities = jC.b(sc_id).b();
        if (activities != null) {
            for (ProjectFileBean bean : activities) {
                if (bean.getJavaName().equals(javaName)) {
                    file = bean;
                    break;
                }
            }
        }
        if (file == null || target == null || event == null) {
            SketchwareUtil.toast(getString(R.string.crash_block_not_found));
            return;
        }
        String eventText = pro.sketchware.crash.CrashBlockResolver.describeEvent(target, event);
        String error = open.getString("error");
        String blockText = open.getString("block_text");
        String message = (error != null && !error.isEmpty() ? error : getString(R.string.crash_block_title))
                + (blockText != null ? "\n" + blockText : "");
        Intent intent = new Intent(this, com.besome.sketch.editor.LogicEditorActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("sc_id", sc_id);
        intent.putExtra("id", target);
        intent.putExtra("event", event);
        intent.putExtra("project_file", file);
        intent.putExtra("event_text", eventText);
        intent.putExtra(com.besome.sketch.editor.LogicEditorActivity.EXTRA_HIGHLIGHT_BLOCK, open.getString("block"));
        intent.putExtra(com.besome.sketch.editor.LogicEditorActivity.EXTRA_HIGHLIGHT_MESSAGE, message);
        if (open.getString("import_focus_item") != null) {
            intent.putExtra("import_focus_item", open.getString("import_focus_item"));
            intent.putExtra("import_focus_value", open.getString("import_focus_value"));
            intent.putExtra("import_focus_category", open.getInt("import_focus_category", 0));
        }
        startActivity(intent);
    }

    /** Build error in a layout: shows the View tab with that layout. */
    private void openLocation(Bundle location) {
        String xml = location.getString("xml");
        if (xml == null) return;
        String name = xml.endsWith(".xml") ? xml.substring(0, xml.length() - 4) : xml;
        ProjectFileBean file = jC.b(sc_id).b(name + ".xml");
        if (file == null) file = jC.b(sc_id).b(name);
        if (file == null) {
            // a custom view / drawer layout: its activity's layout is the closest editable place
            java.util.ArrayList<ProjectFileBean> files = jC.b(sc_id).c();
            if (files != null) for (ProjectFileBean bean : files) {
                if (bean.getXmlName().equals(name + ".xml") || bean.fileName.equals(name)) {
                    file = bean;
                    break;
                }
            }
        }
        if (file == null) {
            SketchwareUtil.toast(getString(R.string.error_tree_nothing_to_open));
            return;
        }
        projectFile = file;
        if (viewPager.getCurrentItem() != 0) viewPager.setCurrentItem(0);
        refresh();
        int line = location.getInt("line", 0);
        String message = location.getString("message");
        if (message != null && !message.isEmpty()) {
            Snackbar.make(coordinatorLayout, file.getXmlName() + (line > 0 ? ":" + line : "") + "\n" + message, Snackbar.LENGTH_LONG).show();
        }
    }

    /** Saves the project (like the Save menu) on a background thread, then runs {@code then} on the UI thread. */
    private void saveProjectThen(Runnable then) {
        k();
        new Thread(() -> {
            try {
                jC.d(sc_id).a();
                jC.b(sc_id).m();
                jC.a(sc_id).j();
                jC.d(sc_id).x();
                saveVersionCodeInformationToProject();
                takeResourceSnapshot();
            } catch (Exception e) {
                LogUtil.e("DesignActivity", "Saving before the AI agent failed", e);
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                // the progress shown while saving must not stay over Design when the user comes back
                h();
                then.run();
            });
        }, "save-before-agent").start();
    }

    /** "AI Agent" in the drawer. */
    void toAiAgent() {
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
            SketchwareUtil.toast(getString(R.string.ai_agent_wait_build));
            return;
        }
        pro.sketchware.ai.AiAssistant.ensureConfigured(this, () -> saveProjectThen(() ->
                openAiAgent.launch(pro.sketchware.ai.agent.AiAgentActivity.intent(this, sc_id, false))));
    }

    void toStringsTranslator() {
        Intent intent = new Intent(this, pro.sketchware.activities.translation.StringsTranslateActivity.class);
        intent.putExtra(pro.sketchware.activities.translation.StringsTranslateActivity.EXTRA_SC_ID, sc_id);
        startActivity(intent);
    }

    void toAndroidLogcat() {
        Intent intent = new Intent(this, pro.sketchware.activities.logcat.LogcatActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
    }

    /** "AI Fix" (compile log): asks how many attempts, then the agent fixes → build → … until it works. */
    private void startAiFix() {
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
            SketchwareUtil.toast(getString(R.string.ai_agent_wait_build));
            return;
        }
        // 0 = no limit: the agent builds the APK itself in its chat (it picks the method), until an APK is produced
        String[] choices = {"0", "3", "5", "8", "12"};
        int[] picked = {0};
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ai_fix_title)
                .setSingleChoiceItems(new String[]{getString(R.string.ai_fix_unlimited),
                        getString(R.string.ai_fix_attempts, 3), getString(R.string.ai_fix_attempts, 5),
                        getString(R.string.ai_fix_attempts, 8), getString(R.string.ai_fix_attempts, 12)}, 0, (d, w) -> picked[0] = w)
                .setView(aiEngineChooserView())
                .setPositiveButton(R.string.ai_fix_start, (d, w) -> pro.sketchware.ai.AiAssistant.ensureConfigured(this, () -> {
                    if (pro.sketchware.ai.agent.AgentEngine.opencodeSelected(this)
                            && !pro.sketchware.ai.agent.AgentEngine.useOpencode(this)) {
                        SketchwareUtil.toast(getString(R.string.ai_engine_opencode_fallback));
                    }
                    int max = Integer.parseInt(choices[picked[0]]);
                    if (max == 0) {
                        pro.sketchware.ai.agent.AiFixLoop.stop();
                        saveProjectThen(() -> openAiAgent.launch(pro.sketchware.ai.agent.AiAgentActivity.buildIntent(this, sc_id)));
                        return;
                    }
                    pro.sketchware.ai.agent.AiFixLoop.start(sc_id, max);
                    launchAiFixAgent();
                }))
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** "Engine: Sketchware AI | opencode" for the AI Fix dialog. */
    private View aiEngineChooserView() {
        android.widget.FrameLayout frame = new android.widget.FrameLayout(this);
        int h = (int) (24 * getResources().getDisplayMetrics().density);
        frame.setPadding(h, h / 3, h, 0);
        frame.addView(pro.sketchware.ai.agent.AgentEngine.chooser(this));
        return frame;
    }

    private void launchAiFixAgent() {
        saveProjectThen(() -> openAiAgent.launch(pro.sketchware.ai.agent.AiAgentActivity.intent(this, sc_id, true)));
    }

    /** The agent applied a fix: build again with Sketchware to see whether it worked. */
    private void buildForAiFix() {
        if (!pro.sketchware.ai.agent.AiFixLoop.isActive(sc_id)) return;
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) return;
        SketchwareUtil.toast(getString(R.string.ai_fix_building, pro.sketchware.ai.agent.AiFixLoop.attempt(),
                pro.sketchware.ai.agent.AiFixLoop.maxAttempts()));
        BuildTask buildTask = new BuildTask(this, null);
        buildTask.aiFixCheck = true;
        currentBuildTask = buildTask;
        buildTask.execute();
    }

    /** A build failed (the log is saved): AI Fix continues, or the usual "Show compile log" snackbar. */
    private void onBuildFailed(boolean aiFixCheck) {
        pro.sketchware.projects.manager.ProjectMeta.recordBuild(sc_id, false);
        if (isFinishing() || isDestroyed()) return;
        if (!aiFixCheck || !pro.sketchware.ai.agent.AiFixLoop.isActive(sc_id)) {
            showCompileErrorSnackbar();
            return;
        }
        if (pro.sketchware.ai.agent.AiFixLoop.canRetry()) {
            pro.sketchware.ai.agent.AiFixLoop.next();
            SketchwareUtil.toast(getString(R.string.ai_fix_still_failing, pro.sketchware.ai.agent.AiFixLoop.attempt(),
                    pro.sketchware.ai.agent.AiFixLoop.maxAttempts()));
            launchAiFixAgent();
            return;
        }
        int done = pro.sketchware.ai.agent.AiFixLoop.attempt();
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ai_fix_title)
                .setMessage(getString(R.string.ai_fix_gave_up, done) + summaries())
                .setPositiveButton(R.string.ai_fix_more, (d, w) -> {
                    pro.sketchware.ai.agent.AiFixLoop.extend(sc_id, 3);
                    launchAiFixAgent();
                })
                .setNeutralButton(R.string.common_word_show, (d, w) -> {
                    pro.sketchware.ai.agent.AiFixLoop.stop();
                    Intent intent = new Intent(getApplicationContext(), CompileLogActivity.class);
                    intent.putExtra("sc_id", sc_id);
                    startActivity(intent);
                })
                .setNegativeButton(R.string.ai_agent_stop, (d, w) -> pro.sketchware.ai.agent.AiFixLoop.stop())
                .setCancelable(false)
                .show();
    }

    /** A build succeeded: ends AI Fix with a summary. */
    private void onBuildSucceeded(boolean aiFixCheck) {
        pro.sketchware.projects.manager.ProjectMeta.recordBuild(sc_id, true);
        if (!aiFixCheck || !pro.sketchware.ai.agent.AiFixLoop.isActive(sc_id)) return;
        int attempts = pro.sketchware.ai.agent.AiFixLoop.attempt();
        String text = getString(R.string.ai_fix_success, attempts) + summaries();
        pro.sketchware.ai.agent.AiFixLoop.stop();
        if (isFinishing() || isDestroyed()) return;
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.ai_fix_title)
                .setMessage(text)
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.history_title, (d, w) -> openVersionHistory.launch(
                        pro.sketchware.history.ProjectHistoryActivity.intent(this, sc_id, null, true)))
                .show();
    }

    private static String summaries() {
        java.util.List<String> list = pro.sketchware.ai.agent.AiFixLoop.summaries();
        if (list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n");
        for (String s : list) sb.append("\n• ").append(s.length() > 400 ? s.substring(0, 400) + "…" : s);
        return sb.toString();
    }

    /** The same project is reopened (history restore, AI fix): its emulators stay. */
    private boolean reopening;

    @Override
    public void finish() {
        jC.a();
        cC.a();
        bC.a();
        setResult(RESULT_CANCELED, getIntent());
        super.finish();
    }

    private void checkForUnsavedProjectData() {
        if (jC.c(sc_id).g() || jC.b(sc_id).g() || jC.d(sc_id).q() || jC.a(sc_id).d() || jC.a(sc_id).c()) {
            askIfToRestoreOldUnsavedProjectData();
        }
    }

    /**
     * Opens the debug APK to install.
     */
    /** Install / emulator run of a GitHub Actions build that finished while Sketchware was in the background. */
    private Runnable pendingGithubAction;

    private void installBuiltApk() {
        RemoteDebugSettings settings = new RemoteDebugSettings(this);
        if (settings.isRemote(sc_id)) {
            try {
                installBuiltApk(settings.getTarget());
            } catch (IllegalArgumentException missingDevice) {
                SketchwareUtil.toast(getString(R.string.remote_debug_configure));
                toRemoteDebug();
            }
        } else installBuiltApk(null);
    }

    private void installBuiltApk(RemoteDeviceTarget runTarget) {
        if (runTarget != null) {
            if (!RemoteDebugManager.get(this).deploy(runTarget, new File(q.finalToInstallApkPath), q.packageName)) {
                SketchwareUtil.toast(getString(R.string.remote_debug_busy));
            }
            toRemoteDebug();
            return;
        }
        if (!ConfigActivity.isSettingEnabled(ConfigActivity.SETTING_ROOT_AUTO_INSTALL_PROJECTS)) {
            requestPackageInstallerInstall();
        } else {
            File apkUri = new File(q.finalToInstallApkPath);
            long length = apkUri.length();
            Shell.getShell(shell -> {
                if (shell.isRoot()) {
                    List<String> stdout = new LinkedList<>();
                    List<String> stderr = new LinkedList<>();

                    Shell.cmd("cat " + apkUri + " | pm install -S " + length).to(stdout, stderr).submit(result -> {
                        if (result.isSuccess()) {
                            SketchwareUtil.toast(Helper.getResString(R.string.design_package_installed));
                            if (ConfigActivity.isSettingEnabled(ConfigActivity.SETTING_ROOT_AUTO_OPEN_AFTER_INSTALLING)) {
                                Intent launcher = getPackageManager().getLaunchIntentForPackage(q.packageName);
                                if (launcher != null) {
                                    startActivity(launcher);
                                } else {
                                    SketchwareUtil.toastError(Helper.getResString(R.string.design_couldnt_launch_project));
                                }
                            }
                        } else {
                            String sharedErrorMessage = "Failed to install package, result code: " + result.getCode() + ". ";
                            String toastMessage = Helper.getResString(R.string.design_install_failed_result_code, result.getCode());
                            if (new ProguardHandler(sc_id).isDebugModeEnabled()) {
                                String debugLogsHint = "Logs: " + SketchwarePaths.resolve("debug.txt");
                                sharedErrorMessage += debugLogsHint;
                                toastMessage += " " + debugLogsHint;
                            }
                            SketchwareUtil.toastError(toastMessage, Toast.LENGTH_LONG);
                            LogUtil.e("DesignActivity", sharedErrorMessage + "stdout: " + stdout + ", stderr: " + stderr);
                        }
                    });
                } else {
                    SketchwareUtil.toastError(Helper.getResString(R.string.design_no_root_access));
                    requestPackageInstallerInstall();
                }
            });
        }
    }

    private void requestPackageInstallerInstall() {
        Intent intent = new Intent(Intent.ACTION_VIEW);
        Uri apkUri = FileProvider.getUriForFile(getApplicationContext(), getApplicationContext().getPackageName() + ".provider", new File(q.finalToInstallApkPath));
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        intent.addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);
        intent.setDataAndType(apkUri, "application/vnd.android.package-archive");

        startActivity(intent);

        Snackbar.make(coordinatorLayout, R.string.design_install_prompt_launched, Snackbar.LENGTH_INDEFINITE)
                .setAction(R.string.design_open_app, v -> {
                    Intent launchIntent = getPackageManager().getLaunchIntentForPackage(q.packageName);
                    if (launchIntent != null) {
                        startActivity(launchIntent);
                    } else {
                        SketchwareUtil.toast(Helper.getResString(R.string.design_app_not_installed_or_no_launcher));
                    }
                })
                .show();
    }

    public void hideViewPropertyView() {
        viewTabAdapter.a(false);
    }

    private void saveChangesAndCloseProject() {
        k();
        SaveChangesProjectCloser saveChangesProjectCloser = new SaveChangesProjectCloser(this);
        saveChangesProjectCloser.execute();
    }

    private void saveProject() {
        if (codeMode != null && codeMode.isActive() && codeMode.hasEdits()) {
            codeMode.apply(this::saveProject);
            return;
        }
        k();
        ProjectSaver projectSaver = new ProjectSaver(this);
        projectSaver.execute();
    }

    @Override
    public void onCreate(Bundle savedInstanceState) {
        enableEdgeToEdgeNoContrast();
        super.onCreate(savedInstanceState);
        binding = DesignBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        if (!isStoragePermissionGranted()) {
            finish();
            return;
        }

        if (savedInstanceState == null) {
            sc_id = getIntent().getStringExtra("sc_id");
        } else {
            sc_id = savedInstanceState.getString("sc_id");
        }

        r = new DB(getApplicationContext(), "P1");
        t = new DB(getApplicationContext(), "P12");

        Toolbar toolbar = binding.toolbar;
        renameHost = new java.lang.ref.WeakReference<>(this);
        toolbar.setSubtitle(sc_id);
        setSupportActionBar(toolbar);
        toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (codeMode != null && codeMode.isActive()) {
                    // Sketchware Arena: Back leaves Code mode first (the code becomes views / blocks)
                    toggleCodeMode();
                    return;
                }
                if (drawer.isDrawerOpen(GravityCompat.END)) {
                    drawer.closeDrawer(GravityCompat.END);
                } else if (viewTabAdapter.isPropertyViewVisible()) {
                    hideViewPropertyView();
                } else {
                    if (currentTabNumber > 0) {
                        currentTabNumber--;
                        viewPager.setCurrentItem(currentTabNumber);
                    } else if (t.c("P12I2")) {
                        k();
                        saveChangesAndCloseProject();
                    } else {
                        showSaveBeforeQuittingDialog();
                    }
                }
            }
        });

        drawer = binding.drawerLayout;
        drawer.setDrawerLockMode(DrawerLayout.LOCK_MODE_LOCKED_CLOSED);

        Insetter.builder().margin(WindowInsetsCompat.Type.navigationBars()).applyToView(binding.container);

        coordinatorLayout = binding.layoutCoordinator;
        fileName = binding.fileName;

        binding.fileNameContainer.setOnClickListener(this);

        btnRun = binding.btnRun;
        btnRun.setOnClickListener(v -> {
            if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
                currentBuildTask.cancelBuild();
                return;
            }
            if (codeMode != null && codeMode.isActive() && codeMode.hasEdits()) {
                // Sketchware Arena: Code mode — the edited code is converted first, the build uses it
                codeMode.apply(() -> btnRun.performClick());
                return;
            }
            if (webMode) {
                // Sketchware Arena: web project — build the website and preview it (no APK)
                saveProjectThen(() -> pro.sketchware.web.WebPreviewActivity.open(this, sc_id, currentWebScreen()));
                return;
            }
            startRunLogs();

            RemoteDeviceTarget runTarget = null;
            RemoteDebugSettings settings = new RemoteDebugSettings(this);
            if (settings.isRemote(sc_id)) {
                if (RemoteDebugManager.get(this).isBusy()) {
                    SketchwareUtil.toast(getString(R.string.remote_debug_busy));
                    return;
                }
                try {
                    runTarget = settings.getTarget();
                } catch (IllegalArgumentException missingDevice) {
                    SketchwareUtil.toast(getString(R.string.remote_debug_configure));
                    toRemoteDebug();
                    return;
                }
            }
            BuildTask buildTask = new BuildTask(this, runTarget);
            // Sketchware Arena: Run starts the app with the debugger attached whenever ADB to the device is available
            if (!RemoteDebugManager.get(this).isBusy()) buildTask.autoDebugTarget = autoDebugTarget(runTarget);
            currentBuildTask = buildTask;
            buildTask.execute();
        });
        btnRun.setOnLongClickListener(v -> {
            if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
                return false;
            }
            if (webMode) {
                pro.sketchware.web.WebFilesSheet.show(this, sc_id,
                        () -> saveProjectThen(() -> pro.sketchware.web.WebPreviewActivity.open(this, sc_id, currentWebScreen())));
                return true;
            }
            showBuildSystemSheet();
            return true;
        });
        /* Sketchware Arena: background build (checks every second for changes) */
        pro.sketchware.build.BackgroundPrebuild.register(getApplication());
        prebuildHandler.postDelayed(prebuildTick, 1000);

        btnOptions = binding.btnOptions;
        btnOptions.setOnClickListener(v -> {
            MenuItem stopHotReload = bottomMenu.findItem(28);
            if (stopHotReload != null) {
                stopHotReload.setVisible(pro.sketchware.flutter.FlutterHotReload.isRunning(sc_id));
            }
            MenuItem codeModeItem = bottomMenu.findItem(50);
            if (codeModeItem != null) {
                codeModeItem.setTitle(codeMode != null && codeMode.isActive() ? R.string.code_mode_exit : R.string.code_mode_title);
            }
            // Sketchware Arena: a bottom sheet with big, grouped options instead of the long drop-down menu
            btnOptions.setChecked(true);
            new pro.sketchware.menu.RunOptionsSheet(this, bottomMenu, sc_id).show(() -> btnOptions.setChecked(false));
        });

        bottomPopupMenu = new PopupMenu(this, btnOptions);
        bottomMenu = bottomPopupMenu.getMenu();
        if (ProjectLanguage.isFlutter(sc_id)) {
            // Sketchware Arena: Flutter Hot Reload / Hot Restart through the Ubuntu terminal session
            bottomMenu.add(Menu.NONE, 26, Menu.NONE, R.string.flutter_hot_reload).setOnMenuItemClickListener(item -> {
                flutterHotReload(false);
                return true;
            });
            bottomMenu.add(Menu.NONE, 27, Menu.NONE, R.string.flutter_hot_restart).setOnMenuItemClickListener(item -> {
                flutterHotReload(true);
                return true;
            });
            bottomMenu.add(Menu.NONE, 28, Menu.NONE, R.string.flutter_hot_reload_stop).setOnMenuItemClickListener(item -> {
                pro.sketchware.flutter.FlutterHotReload.stop(sc_id);
                SketchwareUtil.toast(getString(R.string.flutter_hot_reload_stopping));
                return true;
            });
        }
        bottomMenu.add(Menu.NONE, 9, Menu.NONE, getString(R.string.remote_debug_title)).setOnMenuItemClickListener(item -> {
            toRemoteDebug();
            return true;
        });
        // Sketchware Arena: Device Manager (default device, saved / nearby devices, device tools)
        bottomMenu.add(Menu.NONE, 49, Menu.NONE, R.string.devices_title).setOnMenuItemClickListener(item -> {
            if (q == null) return true;
            openDeviceManager.launch(pro.sketchware.devices.DeviceManagerActivity.intent(this, sc_id, q.packageName,
                    getSupportActionBar() != null && getSupportActionBar().getTitle() != null
                            ? getSupportActionBar().getTitle().toString() : null));
            return true;
        });
        if (!ProjectLanguage.isFlutter(sc_id) && !ProjectLanguage.isWeb(sc_id)) {
            // Sketchware Arena: Jetpack Compose @Preview functions (and setting Compose up)
            bottomMenu.add(Menu.NONE, 42, Menu.NONE, R.string.compose_preview_title).setOnMenuItemClickListener(item -> {
                openComposePreview(false);
                return true;
            });
            // Sketchware Arena: Layout Inspector (views, attributes, 3D) of the running debug app
            bottomMenu.add(Menu.NONE, 43, Menu.NONE, R.string.inspector_title).setOnMenuItemClickListener(item -> {
                if (q != null) {
                    startActivity(pro.sketchware.inspector.LayoutInspectorActivity.intent(this, sc_id, q.packageName,
                            q.layoutFilesPath));
                }
                return true;
            });
            // Sketchware Arena: Profiler (CPU, memory, network, frames, CPU recordings, heap dumps) of the running debug app
            bottomMenu.add(Menu.NONE, 44, Menu.NONE, R.string.profiler_title).setOnMenuItemClickListener(item -> {
                if (q != null) {
                    startActivity(pro.sketchware.profiler.ProfilerActivity.intent(this, sc_id, q.packageName));
                }
                return true;
            });
            // Sketchware Arena: Database & Network Inspector (SQLite, SharedPreferences, requests, files) of the debug app
            bottomMenu.add(Menu.NONE, 45, Menu.NONE, R.string.data_title).setOnMenuItemClickListener(item -> {
                if (q != null) {
                    startActivity(pro.sketchware.datainspector.DataInspectorActivity.intent(this, sc_id, q.packageName));
                }
                return true;
            });
            // Sketchware Arena: Java debugger (breakpoints, stepping, variables) through Wireless debugging.
            // Run debugs automatically (see autoDebugTarget), so only "Attach" is left here.
            bottomMenu.add(Menu.NONE, 41, Menu.NONE, R.string.debugger_attach).setOnMenuItemClickListener(item -> {
                debugApp(true);
                return true;
            });
        }
        bottomMenu.add(Menu.NONE, 1, Menu.NONE, R.string.common_word_build_settings).setOnMenuItemClickListener(item -> {
            BuildSettingsBottomSheet sheet = BuildSettingsBottomSheet.newInstance(sc_id);
            sheet.show(getSupportFragmentManager(), BuildSettingsBottomSheet.TAG);
            return true;
        });
        bottomMenu.add(Menu.NONE, 10, Menu.NONE, R.string.design_run_as_emulator).setOnMenuItemClickListener(item -> {
            runAsEmulator();
            return true;
        });
        bottomMenu.add(Menu.NONE, 29, Menu.NONE, R.string.wasmdroid_menu).setOnMenuItemClickListener(item -> {
            runOnWasmdroid();
            return true;
        });
        bottomMenu.add(Menu.NONE, 18, Menu.NONE, R.string.cloud_emulator_menu).setOnMenuItemClickListener(item -> {
            runOnCloudEmulator();
            return true;
        });
        bottomMenu.add(Menu.NONE, 48, Menu.NONE, R.string.junit_title).setOnMenuItemClickListener(item -> {
            startActivity(pro.sketchware.tests.junit.UnitTestsActivity.intent(this, sc_id,
                    getSupportActionBar() != null && getSupportActionBar().getTitle() != null
                            ? getSupportActionBar().getTitle().toString() : null));
            return true;
        });
        bottomMenu.add(Menu.NONE, 25, Menu.NONE, R.string.tests_menu).setOnMenuItemClickListener(item -> {
            if (q == null) return true;
            openRecordedTests.launch(pro.sketchware.tests.RecordedTestsActivity.intent(this, sc_id, q.packageName));
            return true;
        });
        bottomMenu.add(Menu.NONE, 19, Menu.NONE, R.string.play_publish).setOnMenuItemClickListener(item -> {
            saveProject();
            pro.sketchware.activities.github.PlayPublishActivity.open(this, sc_id);
            return true;
        });
        SubMenu applyChangesMenu = bottomMenu.addSubMenu(Menu.NONE, 11, Menu.NONE, R.string.apply_changes_title);
        applyChangesMenu.add(Menu.NONE, 12, Menu.NONE, R.string.apply_changes_auto).setOnMenuItemClickListener(item -> {
            applyChanges(ApplyChanges.Mode.AUTO);
            return true;
        });
        applyChangesMenu.add(Menu.NONE, 13, Menu.NONE, R.string.apply_changes_emulator).setOnMenuItemClickListener(item -> {
            applyChanges(ApplyChanges.Mode.EMULATOR);
            return true;
        });
        applyChangesMenu.add(Menu.NONE, 14, Menu.NONE, R.string.apply_changes_adb).setOnMenuItemClickListener(item -> {
            applyChanges(ApplyChanges.Mode.ADB);
            return true;
        });
        applyChangesMenu.add(Menu.NONE, 15, Menu.NONE, R.string.apply_changes_instant).setOnMenuItemClickListener(item -> {
            applyChanges(ApplyChanges.Mode.INSTANT);
            return true;
        });
        bottomMenu.add(Menu.NONE, 50, Menu.NONE, R.string.code_mode_title).setOnMenuItemClickListener(item -> {
            toggleCodeMode();
            return true;
        });
        bottomMenu.add(Menu.NONE, 17, Menu.NONE, R.string.history_title).setOnMenuItemClickListener(item -> {
            openVersionHistory.launch(pro.sketchware.history.ProjectHistoryActivity.intent(this, sc_id,
                    getSupportActionBar() != null && getSupportActionBar().getTitle() != null
                            ? getSupportActionBar().getTitle().toString() : null, true));
            return true;
        });
        bottomMenu.add(Menu.NONE, 47, Menu.NONE, R.string.git_title).setOnMenuItemClickListener(item -> {
            // save first so the commit has the latest changes; the editor reloads if Git changes the project
            String title = getSupportActionBar() != null && getSupportActionBar().getTitle() != null
                    ? getSupportActionBar().getTitle().toString() : null;
            afterSave = () -> openVersionHistory.launch(pro.sketchware.git.GitActivity.intent(this, sc_id, title));
            saveProject();
            return true;
        });
        bottomMenu.add(Menu.NONE, 2, Menu.NONE, R.string.design_clean_temp_files).setVisible(false).setOnMenuItemClickListener(item -> {
            new Thread(() -> {
                FileUtil.deleteFile(q.projectMyscPath);
                updateBottomMenu();
                runOnUiThread(() -> SketchwareUtil.toast(Helper.getResString(R.string.design_done_cleaning_temp_files)));
            }).start();
            return true;
        });
        bottomMenu.add(Menu.NONE, 3, Menu.NONE, R.string.design_show_last_compile_error).setOnMenuItemClickListener(item -> {
            new CompileErrorSaver(sc_id).showLastErrors(this);
            return true;
        });
        bottomMenu.add(Menu.NONE, 5, Menu.NONE, R.string.design_show_source_code).setOnMenuItemClickListener(item -> {
            showCurrentActivitySrcCode();
            return true;
        });
        bottomMenu.add(Menu.NONE, 4, Menu.NONE, R.string.design_install_last_built_apk).setVisible(false).setOnMenuItemClickListener(item -> {
            if (FileUtil.isExistFile(q.finalToInstallApkPath)) {
                installBuiltApk();
            } else SketchwareUtil.toast(Helper.getResString(R.string.design_apk_doesnt_exist));
            return true;
        });
        bottomMenu.add(Menu.NONE, 6, Menu.NONE, R.string.design_show_apk_signatures).setVisible(false).setOnMenuItemClickListener(item -> {
            ApkSignatures apkSignatures = new ApkSignatures(this, q.finalToInstallApkPath);
            apkSignatures.showSignaturesDialog();
            return true;
        });
        bottomMenu.add(Menu.NONE, 7, Menu.NONE, R.string.design_direct_xml_editor).setOnMenuItemClickListener(item -> {
            toViewCodeEditor();
            return true;
        });
        bottomMenu.add(Menu.NONE, 20, Menu.NONE, R.string.layout_import_title).setOnMenuItemClickListener(item -> {
            toViewCodeEditor(true);
            return true;
        });
        bottomMenu.add(Menu.NONE, 21, Menu.NONE, R.string.device_preview_title).setOnMenuItemClickListener(item -> {
            if (projectFile == null) return true;
            pro.sketchware.activities.preview.DevicePreviewActivity.open(this, sc_id, projectFile.getXmlName(),
                    projectFile.getXmlName());
            return true;
        });
        bottomMenu.add(Menu.NONE, 46, Menu.NONE, R.string.variants_title).setOnMenuItemClickListener(item -> {
            pro.sketchware.variants.BuildVariantsActivity.open(this, sc_id);
            return true;
        });
        bottomMenu.add(Menu.NONE, 23, Menu.NONE, R.string.apk_analyzer_title).setOnMenuItemClickListener(item -> {
            pro.sketchware.apk.ApkAnalyzerActivity.open(this, sc_id,
                    q != null && FileUtil.isExistFile(q.finalToInstallApkPath) ? q.finalToInstallApkPath : null);
            return true;
        });
        bottomMenu.add(Menu.NONE, 24, Menu.NONE, R.string.ai_settings_title).setOnMenuItemClickListener(item -> {
            pro.sketchware.ai.AiAssistant.showSettings(this, null);
            return true;
        });
        // Sketchware Arena: the project's AI rules (read in every AI conversation) and AI-written project texts
        bottomMenu.add(Menu.NONE, 30, Menu.NONE, R.string.ai_rules_title).setOnMenuItemClickListener(item -> {
            pro.sketchware.ai.AiRules.edit(this, sc_id);
            return true;
        });
        bottomMenu.add(Menu.NONE, 31, Menu.NONE, R.string.ai_docs_title).setOnMenuItemClickListener(item -> {
            saveProjectThen(() -> pro.sketchware.ai.AiProjectDocs.show(this, sc_id));
            return true;
        });
        if (!ProjectLanguage.isFlutter(sc_id) && !ProjectLanguage.isWeb(sc_id)) {
            bottomMenu.add(Menu.NONE, 51, Menu.NONE, R.string.usage_title).setOnMenuItemClickListener(item -> {
                pro.sketchware.refactor.ProjectUsageUi.show(this, sc_id);
                return true;
            });
        }
        bottomMenu.add(Menu.NONE, 22, Menu.NONE, R.string.refactor_title).setOnMenuItemClickListener(item -> {
            pro.sketchware.refactor.BlockRefactorActivity.open(this, sc_id,
                    projectFile == null ? null : projectFile.getJavaName(), REQUEST_BLOCK_REFACTOR);
            return true;
        });
        bottomPopupMenu.setOnDismissListener(menu -> btnOptions.setChecked(false));

        xmlLayoutOrientation = binding.imgOrientation;
        viewPager = binding.viewpager;
        viewPager.setAdapter(new ViewPagerAdapter(getSupportFragmentManager()));
        viewPager.setOffscreenPageLimit(3);
        viewPager.addOnPageChangeListener(new ViewPager.OnPageChangeListener() {

            @Override
            public void onPageScrollStateChanged(int state) {
            }

            @Override
            public void onPageScrolled(int position, float positionOffset, int positionOffsetPixels) {
            }

            @Override
            public void onPageSelected(int position) {
                if (webMode && position != 0) {
                    // Sketchware Arena: web project — the logic is the screen's JavaScript file, not blocks
                    viewPager.post(() -> {
                        viewPager.setCurrentItem(0, false);
                        pro.sketchware.web.WebFilesSheet.openJs(DesignActivity.this, sc_id, currentWebScreen());
                    });
                    return;
                }
                if (currentTabNumber == 1) {
                    if (eventTabAdapter != null) {
                        eventTabAdapter.c();
                    }
                } else if (currentTabNumber == 2 && componentTabAdapter != null) {
                    componentTabAdapter.unselectAll();
                }
                if (position == 0) {
                    bottomMenu.findItem(7).setVisible(true); bottomMenu.findItem(20).setVisible(true); bottomMenu.findItem(21).setVisible(true);
                    if (viewTabAdapter != null) {
                        viewTabAdapter.showHidePropertyView(true);
                        xmlLayoutOrientation.setImageResource(R.drawable.ic_mtrl_screen);
                    }
                } else if (position == 1) {
                    bottomMenu.findItem(7).setVisible(false); bottomMenu.findItem(20).setVisible(false); bottomMenu.findItem(21).setVisible(false);
                    if (viewTabAdapter != null) {
                        xmlLayoutOrientation.setImageResource(R.drawable.ic_mtrl_code);
                        viewTabAdapter.showHidePropertyView(false);
                        if (eventTabAdapter != null) {
                            eventTabAdapter.refreshEvents();
                        }
                    }
                } else {
                    bottomMenu.findItem(7).setVisible(false); bottomMenu.findItem(20).setVisible(false); bottomMenu.findItem(21).setVisible(false);
                    if (viewTabAdapter != null) {
                        xmlLayoutOrientation.setImageResource(R.drawable.ic_mtrl_code);
                        viewTabAdapter.showHidePropertyView(false);
                        if (componentTabAdapter != null) {
                            componentTabAdapter.refreshData();
                        }
                    }
                }
                refresh();
                currentTabNumber = position;
                if (position != 1 && eventTabAdapter != null) {
                    eventTabAdapter.hideSearchKeyboard();
                }
                invalidateOptionsMenu();
            }
        });
        viewPager.getAdapter().notifyDataSetChanged();
        binding.tabLayout.setupWithViewPager(viewPager);
        webMode = ProjectLanguage.isWeb(sc_id);
        if (webMode) applyWebTabs();
        codeMode = new CodeModeController(this, sc_id, new CodeModeController.Host() {
            @Override
            public void onCodeApplied(boolean viewsChanged, boolean logicChanged) {
                if (viewsChanged && viewTabAdapter != null) viewTabAdapter.i();
                if (logicChanged || viewsChanged) {
                    refreshEventTabAdapter();
                    refreshComponentTabAdapter();
                }
            }

            @Override
            public void showProgress(boolean show) {
                if (show) k();
                else h();
            }
        }, binding.tabLayout, viewPager, coordinatorLayout);

        IntentFilter filter = new IntentFilter(BuildTask.ACTION_CANCEL_BUILD);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(buildCancelReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            registerReceiver(buildCancelReceiver, filter);
        }
        buildCancelReceiverRegistered = true;

        fProgress = new FloatingProgressWindow();
    }

    private boolean isDebugApkExists() {
        if (q != null) {
            return FileUtil.isExistFile(q.finalToInstallApkPath);
        }
        return false;
    }

    private void updateBottomMenu() {
        if (bottomMenu != null) {
            handler.post(() -> {
                bottomMenu.findItem(2).setVisible(q != null && FileUtil.isExistFile(q.projectMyscPath));
                var isDebugApkExists = isDebugApkExists();
                bottomMenu.findItem(4).setVisible(isDebugApkExists);
                bottomMenu.findItem(6).setVisible(isDebugApkExists);
            });
        }
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        if (isFinishing() && !isChangingConfigurations() && !reopening) {
            // Sketchware Arena: leaving the project closes its emulators (BlackBox apps and Cloud sessions)
            try {
                pro.sketchware.blackbox.EmbeddedBlackBox.stopAll(this);
                pro.sketchware.activities.github.CloudEmulatorActivity.stopAll(this);
            } catch (Throwable ignored) {
            }
        }
        prebuildStopped = true;
        prebuildHandler.removeCallbacks(prebuildTick);
        if (prebuildTask != null) prebuildTask.canceled = true;
        prebuildWatcher.shutdown();
        pro.sketchware.ai.agent.AiBuilder aiBuilder = pro.sketchware.ai.agent.AiBuilder.forProject(sc_id);
        if (aiBuilder != null) aiBuilder.clearHost(this);
        if (aiBuilderSheet != null && aiBuilderSheet.isShowing()) aiBuilderSheet.dismiss();
        if (buildCancelReceiverRegistered) {
            unregisterReceiver(buildCancelReceiver);
            buildCancelReceiverRegistered = false;
        }
        if (fProgress != null) {
            fProgress.exit();
        }
    }

    @Override
    protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        maybeShowFloatingBuildProgress();
    }

    private void maybeShowFloatingBuildProgress() {
        if (currentBuildTask != null
                && !currentBuildTask.canceled
                && !currentBuildTask.isBuildFinished
                && ConfigActivity.isSettingEnabled(ConfigActivity.SETTING_BACKGROUND_BUILDING)
                && Settings.canDrawOverlays(getApplicationContext())) {
            fProgress.start(getApplicationContext());
        }
    }

    public pro.sketchware.clipboard.ProjectClipboardUi.Host clipboardHost() {
        return new pro.sketchware.clipboard.ProjectClipboardUi.Host() {
            @Override public String project(){return sc_id;}
            @Override public ProjectFileBean file(){return projectFile;}
            @Override public String selectedView(){return viewTabAdapter==null||viewTabAdapter.viewEditor==null?null:viewTabAdapter.viewEditor.getClipboardSelectedView();}
            @Override public void sync(){
                if(projectFile==null)throw new IllegalStateException(getString(R.string.clipboard_open_screen));
                if(codeMode!=null&&codeMode.isActive())throw new IllegalStateException(getString(R.string.clipboard_exit_code_mode));
            }
            @Override public void changed(pro.sketchware.clipboard.ClipboardPastePlan plan){
                if(!plan.views.isEmpty()) {
                    a.a.a.cC.c(sc_id).a(projectFile.getXmlName(),a.a.a.eC.a(plan.views));
                    refreshViewTabAdapter();
                }
                refreshEventTabAdapter();refreshComponentTabAdapter();invalidateOptionsMenu();
            }
        };
    }

    public void copyClipboardMember(ProjectFileBean source,com.besome.sketch.beans.EventBean event) {
        if(projectFile!=null&&projectFile.getJavaName().equals(source.getJavaName()))
            pro.sketchware.clipboard.ProjectClipboardUi.copyMember(this,clipboardHost(),event);
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        getMenuInflater().inflate(R.menu.design_menu, menu);
        MenuItem searchItem = menu.findItem(R.id.design_option_menu_search);
        if (searchItem != null) {
            searchItem.setVisible(currentTabNumber == 1);
        }
        return true;
    }

    @Override
    public boolean onPrepareOptionsMenu(Menu menu) {
        MenuItem searchItem = menu.findItem(R.id.design_option_menu_search);
        if (searchItem != null) {
            searchItem.setVisible(currentTabNumber == 1);
            updateSearchMenuItem(searchItem);
        }
        return super.onPrepareOptionsMenu(menu);
    }

    private void updateSearchMenuItem(MenuItem item) {
        boolean expanded = eventTabAdapter != null && eventTabAdapter.isSearchBarVisible();
        item.setIcon(expanded ? R.drawable.ic_mtrl_close : R.drawable.ic_mtrl_search);
        item.setTitle(expanded ? R.string.common_word_close : R.string.logic_search_events);
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int itemId = item.getItemId();
        if (itemId == R.id.project_clipboard_open) {
            pro.sketchware.clipboard.ProjectClipboardUi.show(this,clipboardHost());return true;
        } else if (itemId == R.id.design_actionbar_titleopen_drawer) {
            if (!drawer.isDrawerOpen(GravityCompat.END)) {
                drawer.openDrawer(GravityCompat.END);
            }
        } else if (itemId == R.id.design_option_menu_title_save_project) {
            saveProject();
        } else if (itemId == R.id.design_option_menu_search) {
            if (eventTabAdapter != null) {
                eventTabAdapter.toggleSearchBar();
                updateSearchMenuItem(item);
                invalidateOptionsMenu();
            }
            return true;
        }

        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onPostCreate(Bundle savedInstanceState) {
        super.onPostCreate(savedInstanceState);
        k();

        loadedAiVersion = pro.sketchware.ai.agent.AiBuilder.appliedVersion(sc_id);
        HashMap<String, Object> projectInfo = lC.b(sc_id);
        getSupportActionBar().setTitle(MapUtils.c(projectInfo, "my_ws_name"));
        q = new yq(getApplicationContext(), wq.d(sc_id), projectInfo);

        try {
            ProjectLoader projectLoader = new ProjectLoader(this, savedInstanceState);
            projectLoader.execute();
        } catch (Exception e) {
            crashlytics.log("ProjectLoader failed");
            crashlytics.recordException(e);
        } finally {
            SystemLogPrinter.stop();
        }
    }

    @Override
    public void onPause() {
        super.onPause();
        pro.sketchware.projects.manager.ProjectMeta.sessionEnd(sc_id);
    }

    @Override
    public void onResume() {
        super.onResume();
        if (!isStoragePermissionGranted()) {
            finish();
            return;
        }
        pro.sketchware.ai.AiRules.setCurrent(sc_id);
        // Sketchware Arena: the AI Agent ran in its own task (it keeps working in the background): its result waits here
        Intent agentResult = pro.sketchware.ai.agent.AiAgentActivity.takeResult(sc_id);
        if (agentResult != null) getWindow().getDecorView().post(() -> {
            if (!isFinishing()) onAiAgentResult(agentResult);
        });
        // Project Manager: "Continue where you left off" and the time spent in the stats
        pro.sketchware.projects.manager.ProjectMeta.recordOpened(sc_id);
        pro.sketchware.projects.manager.ProjectMeta.sessionStart(sc_id);

        long freeMegabytes = DeviceUtils.c();
        if (freeMegabytes < 100L && freeMegabytes > 0L) {
            warnAboutInsufficientStorageSpace();
        }

        maybeOfferTerminalBuildOutput();

        if (pendingGithubAction != null) {
            Runnable action = pendingGithubAction;
            pendingGithubAction = null;
            pro.sketchware.activities.github.GitHubBuildNotifier.cancel(this);
            SketchwareUtil.toast(Helper.getResString(R.string.build_system_github_done));
            action.run();
        }

        if (fProgress != null) {
            fProgress.stop();
        }

        pro.sketchware.ai.agent.AiBuilder aiBuilder = pro.sketchware.ai.agent.AiBuilder.forProject(sc_id);
        if (aiBuilder != null) {
            aiBuilder.setHost(this);
            if (projectLoaded && pro.sketchware.ai.agent.AiBuilder.appliedVersion(sc_id) > loadedAiVersion) {
                reloadForAiBuilder();
                return;
            }
        }
        updateAiBuilderChip();
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        outState.putString("sc_id", sc_id);
        super.onSaveInstanceState(outState);
        if (!isStoragePermissionGranted()) {
            finish();
            return;
        }

        if (!B) {
            UnsavedChangesSaver unsavedChangesSaver = new UnsavedChangesSaver(this);
            unsavedChangesSaver.execute();
        }
    }

    @Override
    public void onClick(View view) {
        if (view.getId() == R.id.file_name_container) {
            int tab = codeMode != null && codeMode.isActive() ? codeMode.selectedTab() : viewPager.getCurrentItem();
            if (tab == 0) {
                showAvailableViews();
            } else {
                showAvailableJavaFiles();
            }
        }
    }

    /**
     * Show a dialog asking about saving the project before quitting.
     */
    private void showSaveBeforeQuittingDialog() {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this);
        dialog.setTitle(R.string.design_quit_title_exit_projet);
        dialog.setIcon(R.drawable.ic_mtrl_exit);
        dialog.setMessage(R.string.design_quit_message_confirm_save);
        dialog.setPositiveButton(R.string.design_quit_button_save_and_exit, (v, which) -> {
            if (!UiUtils.a()) {
                v.dismiss();
                try {
                    saveChangesAndCloseProject();
                } catch (Exception e) {
                    crashlytics.recordException(e);
                    h();
                }
            }
        });
        dialog.setNegativeButton(R.string.common_word_exit, (v, which) -> {
            if (!UiUtils.a()) {
                v.dismiss();
                try {
                    k();
                    DiscardChangesProjectCloser discardChangesProjectCloser = new DiscardChangesProjectCloser(this);
                    discardChangesProjectCloser.execute();
                } catch (Exception e) {
                    crashlytics.recordException(e);
                    h();
                }
            }
        });
        dialog.setNeutralButton(R.string.common_word_cancel, null);
        dialog.show();
    }

    /**
     * Show a dialog warning the user about low free space.
     */
    private void warnAboutInsufficientStorageSpace() {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this);
        dialog.setTitle(R.string.common_word_warning);
        dialog.setIcon(R.drawable.break_warning_96_red);
        dialog.setMessage(R.string.common_message_insufficient_storage_space);
        dialog.setPositiveButton(R.string.common_word_ok, null);
        dialog.show();
    }

    private void askIfToRestoreOldUnsavedProjectData() {
        B = true;
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this);
        dialog.setIcon(R.drawable.ic_mtrl_history);
        dialog.setTitle(R.string.design_restore_data_title);
        dialog.setMessage(R.string.design_restore_data_message_confirm);
        dialog.setPositiveButton(R.string.common_word_restore, (v, which) -> {
            if (!UiUtils.a()) {
                boolean g = jC.c(sc_id).g();
                boolean g2 = jC.b(sc_id).g();
                boolean q = jC.d(sc_id).q();
                boolean d = jC.a(sc_id).d();
                boolean c = jC.a(sc_id).c();
                if (g) {
                    jC.c(sc_id).h();
                }
                if (g2) {
                    jC.b(sc_id).h();
                }
                if (q) {
                    jC.d(sc_id).r();
                }
                if (d) {
                    jC.a(sc_id).h();
                }
                if (c) {
                    jC.a(sc_id).f();
                }
                if (g) {
                    jC.b(sc_id).a(jC.c(sc_id));
                    jC.a(sc_id).a(jC.c(sc_id).d());
                }
                if (g2 || g) {
                    jC.a(sc_id).a(jC.b(sc_id));
                }
                if (q) {
                    jC.a(sc_id).c(jC.d(sc_id));
                    jC.a(sc_id).a(jC.d(sc_id));
                }
                refresh();
                B = false;
                v.dismiss();
            }
        });
        dialog.setNegativeButton(R.string.common_word_no, (v, which) -> {
            B = false;
            v.dismiss();
        });
        dialog.setCancelable(false);
        dialog.show();
    }

    /** Sketchware Arena (web projects): the tabs are View + JavaScript (the Component tab doesn't apply). */
    private void applyWebTabs() {
        com.google.android.material.tabs.TabLayout.Tab js = binding.tabLayout.getTabAt(1);
        if (js != null) js.setText(R.string.web_tab_js);
        com.google.android.material.tabs.TabLayout.Tab components = binding.tabLayout.getTabAt(2);
        if (components != null) components.view.setVisibility(View.GONE);
    }

    /** Sketchware Arena (web projects): the screen shown in the Designer ({@code main}, {@code second}…). */
    private String currentWebScreen() {
        if (projectFile != null && projectFile.fileName != null && !projectFile.fileName.isEmpty()) return projectFile.fileName;
        return "main";
    }

    private void showCurrentActivitySrcCode() {
        if (projectFile == null) return;
        if (ProjectLanguage.isFlutter(sc_id) || ProjectLanguage.isWeb(sc_id)) {
            // the screens of a Flutter project are Dart (lib/main.dart), shown by the source viewer
            toSourceCodeViewer();
            return;
        }
        k();
        new Thread(() -> {
            var filename = Helper.getText(fileName);
            var code = new yq(getApplicationContext(), sc_id).getFileSrc(filename, jC.b(sc_id), jC.a(sc_id), jC.c(sc_id));
            runOnUiThread(() -> {
                if (isFinishing()) return;
                h();
                if (code.isEmpty()) {
                    SketchwareUtil.toast(Helper.getResString(R.string.design_failed_to_generate_source));
                    return;
                }
                var scheme = filename.endsWith(".xml") ? CodeViewerActivity.SCHEME_XML
                        : filename.endsWith(".kt") ? CodeViewerActivity.SCHEME_KOTLIN : CodeViewerActivity.SCHEME_JAVA;
                launchActivity(CodeViewerActivity.class, null, new Pair<>("code", code), new Pair<>("sc_id", sc_id), new Pair<>("scheme", scheme));
            });
        }).start();
    }

    private void showAvailableJavaFiles() {
        var dialog = new MaterialAlertDialogBuilder(this).create();
        dialog.setTitle(R.string.design_file_selector_title_java);
        dialog.setIcon(R.drawable.ic_mtrl_java);
        FileSelectorPopupSelectJavaBinding popupBinding = FileSelectorPopupSelectJavaBinding.inflate(getLayoutInflater());
        RecyclerView recyclerView = popupBinding.fileList;
        recyclerView.setLayoutManager(new LinearLayoutManager(getApplicationContext(), RecyclerView.VERTICAL, false));
        var adapter = new JavaFileAdapter(sc_id);
        adapter.setOnItemClickListener(projectFileBean -> {
            projectFile = projectFileBean;
            refreshFileSelector();
            refreshEventTabAdapter();
            refreshComponentTabAdapter();
            dialog.dismiss();
        });
        recyclerView.setAdapter(adapter);
        dialog.setView(popupBinding.getRoot());
        dialog.show();
    }

    private void showAvailableViews() {
        Intent intent = new Intent(getApplicationContext(), ViewSelectorActivity.class);
        intent.putExtra("sc_id", sc_id);
        intent.putExtra("current_xml", projectFile.getXmlName());
        intent.putExtra("is_custom_view", projectFile.fileType == 1 || projectFile.fileType == 2);
        changeOpenFile.launch(intent);
    }

    /**
     * Opens {@link ViewCodeEditorActivity}.
     */
    void toViewCodeEditor() {
        toViewCodeEditor(false);
    }

    /** Opens the XML editor; with {@code importLayout} it asks for an Android Studio layout to import. */
    void toViewCodeEditor(boolean importLayout) {
        if (projectFile == null) return;
        k();
        new Thread(() -> {
            String filename = Helper.getText(fileName);
            // var yq = new yq(getApplicationContext(), sc_id);
            var xmlGenerator = new Ox(q.N, projectFile);
            var projectDataManager = jC.a(sc_id);
            var viewBeans = projectDataManager.d(filename);
            var viewFab = projectDataManager.h(filename);
            xmlGenerator.setExcludeAppCompat(true);
            xmlGenerator.a(eC.a(viewBeans), viewFab);
            String content = xmlGenerator.b();
            runOnUiThread(() -> {
                if (isFinishing()) return;
                h();
                launchActivity(ViewCodeEditorActivity.class, openViewCodeEditor, new Pair<>("title", filename), new Pair<>("content", content),
                        new Pair<>(ViewCodeEditorActivity.EXTRA_IMPORT_LAYOUT, importLayout ? "1" : "0"));
            });
        }).start();
    }

    /**
     * Opens the Ubuntu terminal embedded in Sketchware (sideprojects/UbuntuTerminal, built as a library).
     */
    void toTerminalAndroid() {
        startActivity(new Intent(this, com.example.ubuntuterminal.MainActivity.class));
    }

    /**
     * Apps installed in the embedded BlackBox engine.
     */
    void toEmulatorApps() {
        startActivity(new Intent(this, EmulatorAppsActivity.class));
    }

    /** Started time of the last "Terminal Android" build (0 = none pending). */
    private long terminalBuildStartedAt;
    /** Target of the last Flutter terminal build (GradleBuildMode.TARGET_*). */
    private String terminalBuildTarget = GradleBuildMode.TARGET_ANDROID;

    /** Back from the terminal: offer to install the APK the Terminal Android build produced. */
    private void maybeOfferTerminalBuildOutput() {
        if (terminalBuildStartedAt == 0 || q == null) return;
        boolean flutter = ProjectLanguage.isFlutter(sc_id);
        if (flutter && GradleBuildMode.TARGET_WEB.equals(terminalBuildTarget)) {
            File web = pro.sketchware.flutter.FlutterProject.outputWeb(sc_id);
            File marker = new File(web, ".sketchware-built");
            if (!marker.isFile() || marker.lastModified() < terminalBuildStartedAt) return;
            terminalBuildStartedAt = 0;
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.build_target_web_done)
                    .setMessage(getString(R.string.build_target_web_done_message, web.getAbsolutePath()))
                    .setNegativeButton(R.string.common_word_close, null)
                    .setPositiveButton(R.string.build_target_open_browser, (d, w) -> openFlutterWebBuild(web))
                    .show();
            return;
        }
        if (flutter && GradleBuildMode.TARGET_LINUX.equals(terminalBuildTarget)) {
            File bundle = pro.sketchware.flutter.FlutterProject.outputLinux(sc_id);
            if (!bundle.isFile() || bundle.lastModified() < terminalBuildStartedAt) return;
            terminalBuildStartedAt = 0;
            File saved = bundle;
            try {
                File copy = new File(pro.sketchware.activities.github.GitHubClient.downloadsFolder(),
                        outputBaseName(q.applicationName) + "-linux-arm64.tar.gz");
                java.nio.file.Files.copy(bundle.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                saved = copy;
            } catch (Exception e) {
                android.util.Log.w("DesignActivity", "Couldn't copy the Linux bundle", e);
            }
            showBuiltFileDialog(saved, GradleBuildMode.TARGET_LINUX, "arm64");
            return;
        }
        if (flutter && GradleBuildMode.TARGET_WINDOWS.equals(terminalBuildTarget)) {
            File zip = pro.sketchware.flutter.FlutterProject.outputWindows(sc_id);
            if (!zip.isFile() || zip.lastModified() < terminalBuildStartedAt) return;
            terminalBuildStartedAt = 0;
            File saved = zip;
            String windowsMode = "debug";
            try {
                File modeFile = new File(zip.getParentFile(), "windows-x64.mode");
                if (modeFile.isFile() && new String(java.nio.file.Files.readAllBytes(modeFile.toPath())).trim().equals("release")) {
                    windowsMode = "release";
                }
            } catch (Exception ignored) {
            }
            try {
                File copy = new File(pro.sketchware.activities.github.GitHubClient.downloadsFolder(),
                        outputBaseName(q.applicationName) + "-windows-x64-" + windowsMode + ".zip");
                java.nio.file.Files.copy(zip.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                saved = copy;
            } catch (Exception e) {
                android.util.Log.w("DesignActivity", "Couldn't copy the Windows app", e);
            }
            showBuiltFileDialog(saved, GradleBuildMode.TARGET_WINDOWS, null);
            return;
        }
        if (flutter && GradleBuildMode.TARGET_IOS.equals(terminalBuildTarget)) {
            File ipa = pro.sketchware.flutter.FlutterProject.outputIos(sc_id);
            if (!ipa.isFile() || ipa.lastModified() < terminalBuildStartedAt) return;
            terminalBuildStartedAt = 0;
            File saved = ipa;
            try {
                File copy = new File(pro.sketchware.activities.github.GitHubClient.downloadsFolder(),
                        outputBaseName(q.applicationName) + "-ios-unsigned.ipa");
                java.nio.file.Files.copy(ipa.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                saved = copy;
            } catch (Exception e) {
                android.util.Log.w("DesignActivity", "Couldn't copy the iOS app", e);
            }
            showBuiltFileDialog(saved, GradleBuildMode.TARGET_IOS, null);
            return;
        }
        if (flutter && GradleBuildMode.TARGET_MACOS.equals(terminalBuildTarget)) {
            File app = pro.sketchware.flutter.FlutterProject.outputMacos(sc_id);
            if (!app.isFile() || app.lastModified() < terminalBuildStartedAt) return;
            terminalBuildStartedAt = 0;
            File saved = app;
            try {
                File copy = new File(pro.sketchware.activities.github.GitHubClient.downloadsFolder(),
                        outputBaseName(q.applicationName) + "-macos.zip");
                java.nio.file.Files.copy(app.toPath(), copy.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                saved = copy;
            } catch (Exception e) {
                android.util.Log.w("DesignActivity", "Couldn't copy the macOS app", e);
            }
            showBuiltFileDialog(saved, GradleBuildMode.TARGET_MACOS, null);
            return;
        }
        File apk = flutter ? pro.sketchware.flutter.FlutterProject.outputApk(sc_id) : TerminalBuild.outputApk(sc_id);
        if (!apk.isFile() || apk.lastModified() < terminalBuildStartedAt) return;
        terminalBuildStartedAt = 0;
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.build_system_terminal_done)
                .setMessage(getString(R.string.build_system_terminal_done_message, apk.getAbsolutePath()))
                .setNegativeButton(R.string.common_word_cancel, null)
                .setNeutralButton(R.string.design_run_as_emulator, (d, w) -> {
                    if (adoptTerminalOutput(flutter) && EmbeddedBlackBox.checkAllFilesAccess(this)) openBuiltApkInEmulator();
                })
                .setPositiveButton(R.string.build_system_terminal_install, (d, w) -> {
                    if (adoptTerminalOutput(flutter)) installBuiltApk(null);
                })
                .show();
    }

    private boolean adoptTerminalOutput(boolean flutter) {
        return flutter ? pro.sketchware.flutter.FlutterBuild.adoptOutput(sc_id, new File(q.finalToInstallApkPath))
                : TerminalBuild.adoptOutput(sc_id, q);
    }

    /**
     * Long press on Run: pick the build system (Sketchware Default / Gradle Android / Terminal Android) and build.
     */
    private void showBuildSystemSheet() {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        BottomSheetBuildSystemBinding sheet = BottomSheetBuildSystemBinding.inflate(getLayoutInflater());
        dialog.setContentView(sheet.getRoot());
        boolean gradle = GradleBuildMode.isGradle(sc_id);
        boolean terminal = GradleBuildMode.isTerminal(sc_id);
        sheet.checkSketchware.setVisibility(gradle || terminal || GradleBuildMode.isGitHub(sc_id) ? View.INVISIBLE : View.VISIBLE);
        sheet.checkGradle.setVisibility(gradle ? View.VISIBLE : View.INVISIBLE);
        boolean github = GradleBuildMode.isGitHub(sc_id);
        sheet.checkTerminal.setVisibility(terminal ? View.VISIBLE : View.INVISIBLE);
        sheet.checkGithub.setVisibility(github ? View.VISIBLE : View.INVISIBLE);
        sheet.buildGithub.setOnClickListener(v -> {
            dialog.dismiss();
            GradleBuildMode.setBuildSystem(sc_id, GradleBuildMode.BUILD_SYSTEM_GITHUB);
            SketchwareUtil.toast(getString(R.string.build_system_now, getString(R.string.build_system_github)));
            if (!GitHubClient.get(this).isSignedIn()) {
                SketchwareUtil.toast(getString(R.string.build_system_github_sign_in));
                startActivity(new Intent(this, GitHubActivity.class));
                return;
            }
            btnRun.performClick();
        });
        sheet.buildTerminal.setOnClickListener(v -> {
            dialog.dismiss();
            GradleBuildMode.setBuildSystem(sc_id, GradleBuildMode.BUILD_SYSTEM_TERMINAL);
            SketchwareUtil.toast(getString(R.string.build_system_now, getString(R.string.build_system_terminal)));
            btnRun.performClick();
        });
        sheet.buildSketchware.setOnClickListener(v -> {
            dialog.dismiss();
            GradleBuildMode.setGradle(sc_id, false);
            SketchwareUtil.toast(getString(R.string.build_system_now, getString(R.string.build_system_sketchware)));
            btnRun.performClick();
        });
        sheet.buildGradle.setOnClickListener(v -> {
            dialog.dismiss();
            GradleBuildMode.setGradle(sc_id, true);
            SketchwareUtil.toast(getString(R.string.build_system_now, getString(R.string.build_system_gradle)));
            btnRun.performClick();
        });
        if (ProjectLanguage.isFlutter(sc_id)) {
            // Flutter projects only build with the Flutter SDK: in the terminal or on GitHub Actions
            sheet.buildSketchware.setVisibility(View.GONE);
            sheet.buildGradle.setVisibility(View.GONE);
            sheet.buildTerminal.setBackgroundResource(R.drawable.project_item_shape_top);
            sheet.terminalDesc.setText(R.string.build_system_terminal_flutter_desc);
            sheet.githubDesc.setText(R.string.build_system_github_flutter_desc);
            // every non-GitHub build system is built in the terminal for Flutter
            sheet.checkTerminal.setVisibility(github ? View.INVISIBLE : View.VISIBLE);
            sheet.openBuildLog.setVisibility(View.GONE);
            sheet.resetGradle.setVisibility(View.GONE);
        }
        // Sketchware Arena: long press on a build system -> Release / Debug for it
        Object[][] typeRows = {
                {sheet.buildSketchware, sheet.typeSketchware, GradleBuildMode.BUILD_SYSTEM_SKETCHWARE, R.string.build_system_sketchware},
                {sheet.buildGradle, sheet.typeGradle, GradleBuildMode.BUILD_SYSTEM_GRADLE, R.string.build_system_gradle},
                {sheet.buildTerminal, sheet.typeTerminal, GradleBuildMode.BUILD_SYSTEM_TERMINAL, R.string.build_system_terminal},
                {sheet.buildGithub, sheet.typeGithub, GradleBuildMode.BUILD_SYSTEM_GITHUB, R.string.build_system_github},
        };
        for (Object[] row : typeRows) {
            View item = (View) row[0];
            android.widget.TextView label = (android.widget.TextView) row[1];
            String system = (String) row[2];
            int nameRes = (int) row[3];
            // Flutter projects: Terminal / GitHub build several targets (APK, web, Linux, iOS, Windows)
            boolean targets = GradleBuildMode.getTargets(sc_id, system).length > 1;
            Runnable refreshLabel = () -> label.setText(targets
                    ? getString(R.string.build_target_label, buildTargetName(system))
                    : getString(R.string.build_type_label,
                    getString(GradleBuildMode.isRelease(sc_id, system) ? R.string.build_type_release : R.string.build_type_debug)));
            refreshLabel.run();
            item.setOnLongClickListener(v -> {
                if (targets) {
                    showBuildTargetSheet(system, getString(nameRes), refreshLabel);
                } else {
                    showBuildTypeSheet(system, getString(nameRes), refreshLabel);
                }
                return true;
            });
        }
        sheet.githubSigning.setVisibility(github ? View.VISIBLE : View.GONE);
        sheet.githubSigning.setText(pro.sketchware.activities.github.GitHubSigning.load(this, sc_id).enabled
                ? R.string.github_signing_title_on : R.string.github_signing_title);
        sheet.githubSigning.setOnClickListener(v -> {
            dialog.dismiss();
            pro.sketchware.activities.github.GitHubSigning.showDialog(this, sc_id);
        });
        sheet.openBuildLog.setOnClickListener(v -> {
            dialog.dismiss();
            startActivity(new Intent(this, GradleBuildLogActivity.class));
        });
        File gradleDir = GradleBuildMode.getGradleProjectDir(sc_id);
        boolean originalProject = !ProjectLanguage.isFlutter(sc_id) && GradleBuildMode.isOriginalProject(sc_id);
        if (!ProjectLanguage.isFlutter(sc_id)) {
            sheet.resetGradle.setVisibility(gradleDir.exists() ? View.VISIBLE : View.GONE);
        }
        if (originalProject) {
            // imported Android Studio project: Terminal / GitHub build the original sources, Sketchware the converted project
            sheet.terminalDesc.setText(R.string.build_system_terminal_original_desc);
            sheet.githubDesc.setText(R.string.build_system_github_original_desc);
            sheet.resetGradle.setText(R.string.build_system_reset_original);
        }
        sheet.resetGradle.setOnClickListener(v -> {
            dialog.dismiss();
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.build_system_reset_gradle)
                    .setMessage(getString(originalProject ? R.string.build_system_reset_original_confirm
                            : R.string.build_system_reset_confirm, gradleDir.getAbsolutePath()))
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                        FileUtil.deleteFile(gradleDir.getAbsolutePath());
                        SketchwareUtil.toast(getString(R.string.build_system_reset_done));
                    })
                    .show();
        });
        dialog.show();
    }

    /**
     * Sketchware Arena: Flutter Hot Reload ({@code restart} false) or Hot Restart. The first time it starts the
     * session in the Ubuntu terminal and opens the app; then every request (and every save) updates the running app.
     */
    private void flutterHotReload(boolean restart) {
        if (q == null) return;
        if (!pro.sketchware.flutter.FlutterBuild.isReady(this)) {
            SketchwareUtil.toast(getString(R.string.flutter_hot_reload_need_sdk));
            return;
        }
        String packageName = q.packageName;
        String appName = q.applicationName;
        boolean running = pro.sketchware.flutter.FlutterHotReload.isRunning(sc_id);
        if (!running && !ApplyChanges.isInstalled(this, packageName)) {
            SketchwareUtil.toast(getString(R.string.flutter_hot_reload_need_install));
            return;
        }
        saveProjectThen(() -> new Thread(() -> {
            try {
                File flutterDir = pro.sketchware.flutter.FlutterProject.export(sc_id);
                if (pro.sketchware.flutter.FlutterHotReload.isRunning(sc_id)) {
                    sendHotReload(restart, packageName, true);
                    return;
                }
                if (!TerminalBuild.isReachableFromTerminal(flutterDir)) {
                    throw new IOException("The project folder " + flutterDir.getAbsolutePath()
                            + " is not on the shared storage, the Ubuntu terminal can't reach it.");
                }
                String command = pro.sketchware.flutter.FlutterHotReload.prepare(sc_id, appName, flutterDir);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    SketchwareUtil.toast(getString(R.string.flutter_hot_reload_starting));
                    TerminalBuild.launch(this, command);
                    // the app reports its VM service to the session; a cold start also gets a fixed service port
                    handler.postDelayed(() -> pro.sketchware.flutter.FlutterHotReload.launchApp(
                            getApplicationContext(), packageName, true), 4000);
                });
            } catch (Exception e) {
                runOnUiThread(() -> SketchwareUtil.toastError(String.valueOf(e.getMessage())));
            }
        }, "flutter-hot-reload").start());
    }

    /** Sends a request to the running session and shows the result (background thread). */
    private void sendHotReload(boolean restart, String packageName, boolean bringAppToFront) throws IOException {
        String[] current = pro.sketchware.flutter.FlutterHotReload.status(sc_id);
        if (current != null && ("waiting".equals(current[0]) || "attaching".equals(current[0]))) {
            // not connected to the app yet: open it so it reports its VM service to the session (not on save)
            if (!bringAppToFront) return;
            runOnUiThread(() -> {
                SketchwareUtil.toast(getString(R.string.flutter_hot_reload_waiting));
                pro.sketchware.flutter.FlutterHotReload.launchApp(getApplicationContext(), packageName, true);
            });
            return;
        }
        runOnUiThread(() -> SketchwareUtil.toast(getString(restart ? R.string.flutter_hot_restarting : R.string.flutter_hot_reloading)));
        long at = pro.sketchware.flutter.FlutterHotReload.request(sc_id, restart);
        String[] result = pro.sketchware.flutter.FlutterHotReload.awaitResult(sc_id, at, 120_000);
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            switch (result[0]) {
                case "reloaded", "restarted" -> {
                    SketchwareUtil.toast(result[2].isEmpty()
                            ? getString(restart ? R.string.flutter_hot_restarted : R.string.flutter_hot_reloaded) : result[2]);
                    if (bringAppToFront) {
                        pro.sketchware.flutter.FlutterHotReload.launchApp(getApplicationContext(), packageName, false);
                    }
                }
                case "error" -> new MaterialAlertDialogBuilder(this)
                        .setTitle(restart ? R.string.flutter_hot_restart : R.string.flutter_hot_reload)
                        .setMessage(result[2].replace('|', '\n'))
                        .setPositiveButton(R.string.common_word_ok, null)
                        .show();
                case "waiting" -> SketchwareUtil.toast(getString(R.string.flutter_hot_reload_waiting));
                default -> SketchwareUtil.toast(getString(R.string.flutter_hot_reload_no_answer));
            }
        });
    }

    /** Reload on save: a save updates the running app when a hot reload session is connected. */
    void hotReloadAfterSave() {
        if (q == null || !ProjectLanguage.isFlutter(sc_id) || !pro.sketchware.flutter.FlutterHotReload.isRunning(sc_id)) return;
        String packageName = q.packageName;
        new Thread(() -> {
            try {
                pro.sketchware.flutter.FlutterProject.export(sc_id);
                sendHotReload(false, packageName, false);
            } catch (Exception e) {
                runOnUiThread(() -> SketchwareUtil.toastError(String.valueOf(e.getMessage())));
            }
        }, "flutter-reload-on-save").start();
    }

    /**
     * Sketchware Arena: wasmdroid, Android 17 in Chrome, served by {@code node local/run.mjs} in the Ubuntu terminal
     * (offline after the first run). The built APK is copied to Download/Sketchware Arena for the page's picker.
     */
    private void runOnWasmdroid() {
        String apkPath = q == null ? null : q.finalToInstallApkPath;
        String appName = q == null ? null : q.applicationName;
        new Thread(() -> {
            java.io.File apk = pro.sketchware.wasmdroid.Wasmdroid.exportApk(apkPath, appName);
            boolean running = pro.sketchware.wasmdroid.Wasmdroid.isRunning();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                SketchwareUtil.toast(apk != null ? getString(R.string.wasmdroid_apk_ready, apk.getName())
                        : getString(R.string.wasmdroid_no_apk));
                if (running) {
                    pro.sketchware.wasmdroid.Wasmdroid.openPage(getApplicationContext());
                    return;
                }
                try {
                    pro.sketchware.wasmdroid.Wasmdroid.launchServer(this);
                } catch (Exception e) {
                    SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    return;
                }
                SketchwareUtil.toast(getString(R.string.wasmdroid_starting));
                waitForWasmdroid();
            });
        }, "wasmdroid").start();
    }

    /** Opens the page once the server answers (the first run downloads ~1.3 GB: waits up to 90 minutes). */
    private void waitForWasmdroid() {
        android.content.Context app = getApplicationContext();
        new Thread(() -> {
            long end = System.currentTimeMillis() + 90L * 60L * 1000L;
            while (System.currentTimeMillis() < end) {
                if (pro.sketchware.wasmdroid.Wasmdroid.isRunning()) {
                    handler.post(() -> {
                        SketchwareUtil.toast(app.getString(R.string.wasmdroid_ready));
                        pro.sketchware.wasmdroid.Wasmdroid.openPage(app);
                    });
                    return;
                }
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException e) {
                    return;
                }
            }
        }, "wasmdroid-wait").start();
    }

    /** Option of the build target sheet: target + build type, as GradleBuildMode stores them. */
    private static final class BuildTargetOption {
        final String target;
        final boolean release;
        final int title;
        final int desc;
        final int icon;

        BuildTargetOption(String target, boolean release, int title, int desc, int icon) {
            this.target = target;
            this.release = release;
            this.title = title;
            this.desc = desc;
            this.icon = icon;
        }
    }

    private java.util.List<BuildTargetOption> buildTargetOptions(String buildSystem) {
        java.util.List<BuildTargetOption> options = new java.util.ArrayList<>();
        if (GradleBuildMode.BUILD_SYSTEM_GITHUB.equals(buildSystem)) {
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_IOS, true, R.string.build_target_ios,
                    R.string.build_target_github_ios_desc, R.drawable.ic_mtrl_phone_iphone));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_MACOS, true, R.string.build_target_macos,
                    R.string.build_target_github_macos_desc, R.drawable.ic_mtrl_laptop_mac));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_WINDOWS, true, R.string.build_target_windows,
                    R.string.build_target_github_windows_desc, R.drawable.ic_mtrl_desktop_windows));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_LINUX, true, R.string.build_target_linux,
                    R.string.build_target_github_linux_desc, R.drawable.ic_mtrl_terminal));
            // Sketchware Arena: GitHub Actions builds Release only
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_ANDROID, true, R.string.build_target_android_release,
                    R.string.build_target_github_android_release_desc, R.drawable.ic_mtrl_verified_user));
        } else {
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_ANDROID, false, R.string.build_target_apk_debug,
                    R.string.build_target_terminal_apk_debug_desc, R.drawable.ic_mtrl_bug_report));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_ANDROID, true, R.string.build_target_apk_release,
                    R.string.build_target_terminal_apk_release_desc, R.drawable.ic_mtrl_verified_user));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_WEB, false, R.string.build_target_web,
                    R.string.build_target_terminal_web_desc, R.drawable.ic_mtrl_language));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_LINUX, false, R.string.build_target_linux,
                    R.string.build_target_terminal_linux_desc, R.drawable.ic_mtrl_terminal));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_WINDOWS, false, R.string.build_target_windows_debug,
                    R.string.build_target_terminal_windows_desc, R.drawable.ic_mtrl_desktop_windows));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_WINDOWS, true, R.string.build_target_windows_release,
                    R.string.build_target_terminal_windows_release_desc, R.drawable.ic_mtrl_desktop_windows));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_IOS, true, R.string.build_target_ios,
                    R.string.build_target_terminal_ios_desc, R.drawable.ic_mtrl_phone_iphone));
            options.add(new BuildTargetOption(GradleBuildMode.TARGET_MACOS, true, R.string.build_target_macos,
                    R.string.build_target_terminal_macos_desc, R.drawable.ic_mtrl_laptop_mac));
        }
        // the platforms chosen on the Create project page (the current target always stays)
        java.util.List<String> platforms = pro.sketchware.projects.create.NewProjectOptions.flutterPlatforms(sc_id);
        if (platforms != null) {
            String current = GradleBuildMode.getTarget(sc_id, buildSystem);
            java.util.List<BuildTargetOption> chosen = new java.util.ArrayList<>();
            for (BuildTargetOption option : options) {
                if (platforms.contains(option.target) || option.target.equals(current)) chosen.add(option);
            }
            if (!chosen.isEmpty()) return chosen;
        }
        return options;
    }

    private boolean isCurrentBuildTarget(String buildSystem, BuildTargetOption option) {
        String target = GradleBuildMode.getTarget(sc_id, buildSystem);
        if (!option.target.equals(target)) return false;
        return !targetHasBuildType(buildSystem, target) || option.release == GradleBuildMode.isRelease(sc_id, buildSystem);
    }

    /** Targets with a Debug and a Release entry: Android, and Windows in the Terminal. */
    private static boolean targetHasBuildType(String buildSystem, String target) {
        return GradleBuildMode.TARGET_ANDROID.equals(target) || (GradleBuildMode.TARGET_WINDOWS.equals(target)
                && GradleBuildMode.BUILD_SYSTEM_TERMINAL.equals(buildSystem));
    }

    /** Name of the current target of a build system, e.g. "APK Debug", "Web", "iOS". */
    private String buildTargetName(String buildSystem) {
        for (BuildTargetOption option : buildTargetOptions(buildSystem)) {
            if (isCurrentBuildTarget(buildSystem, option)) return getString(option.title);
        }
        return getString(GradleBuildMode.isRelease(sc_id, buildSystem) ? R.string.build_type_release : R.string.build_type_debug);
    }

    /**
     * Target of Terminal / GitHub Actions for a Flutter project (long press on it in the build sheet).
     * Terminal: APK Debug, APK Release, Web (opened in the browser), Linux. GitHub: iOS, Windows, Linux, Android.
     */
    private void showBuildTargetSheet(String buildSystem, String systemName, Runnable onChanged) {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        pro.sketchware.databinding.BottomSheetBuildTypeBinding sheet =
                pro.sketchware.databinding.BottomSheetBuildTypeBinding.inflate(getLayoutInflater());
        dialog.setContentView(sheet.getRoot());
        sheet.title.setText(R.string.build_target_title);
        sheet.subtitle.setText(getString(R.string.build_type_subtitle, systemName));
        sheet.release.setVisibility(View.GONE);
        sheet.debug.setVisibility(View.GONE);
        android.view.ViewGroup container = (android.view.ViewGroup) sheet.release.getParent();
        java.util.List<BuildTargetOption> options = buildTargetOptions(buildSystem);
        int insertAt = container.indexOfChild(sheet.note);
        for (int i = 0; i < options.size(); i++) {
            BuildTargetOption option = options.get(i);
            View row = getLayoutInflater().inflate(R.layout.item_build_target, container, false);
            row.setBackgroundResource(i == 0 ? R.drawable.project_item_shape_top
                    : i == options.size() - 1 ? R.drawable.project_item_shape_bottom : R.drawable.project_item_shape_middle);
            if (i == 0) {
                ((android.view.ViewGroup.MarginLayoutParams) row.getLayoutParams()).topMargin = 0;
            }
            ((android.widget.ImageView) row.findViewById(R.id.target_icon)).setImageResource(option.icon);
            ((android.widget.TextView) row.findViewById(R.id.target_title)).setText(option.title);
            ((android.widget.TextView) row.findViewById(R.id.target_desc)).setText(option.desc);
            row.findViewById(R.id.target_check).setVisibility(isCurrentBuildTarget(buildSystem, option) ? View.VISIBLE : View.INVISIBLE);
            row.setOnClickListener(v -> {
                dialog.dismiss();
                GradleBuildMode.setTarget(sc_id, buildSystem, option.target);
                if (targetHasBuildType(buildSystem, option.target)) {
                    GradleBuildMode.setBuildType(sc_id, buildSystem,
                            option.release ? GradleBuildMode.BUILD_TYPE_RELEASE : GradleBuildMode.BUILD_TYPE_DEBUG);
                }
                SketchwareUtil.toast(getString(R.string.build_type_now, systemName, getString(option.title)));
                onChanged.run();
            });
            container.addView(row, insertAt + i);
        }
        sheet.note.setVisibility(View.VISIBLE);
        sheet.note.setText(GradleBuildMode.BUILD_SYSTEM_GITHUB.equals(buildSystem)
                ? R.string.build_target_github_note : R.string.build_target_terminal_note);
        // the whole list (up to iOS at the end) opened at once, scrollable on small screens
        dialog.getBehavior().setSkipCollapsed(true);
        dialog.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
        dialog.show();
    }

    /** Opens the Flutter web build of the terminal in the browser (served by Sketchware on 127.0.0.1). */
    private void openFlutterWebBuild(File webDir) {
        new Thread(() -> {
            try {
                String url = pro.sketchware.flutter.WebPreviewServer.start(webDir);
                runOnUiThread(() -> {
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                .addCategory(Intent.CATEGORY_BROWSABLE));
                    } catch (android.content.ActivityNotFoundException e) {
                        SketchwareUtil.toast(getString(R.string.build_target_no_browser, url));
                    }
                });
            } catch (IOException e) {
                runOnUiThread(() -> SketchwareUtil.toastError(String.valueOf(e.getMessage())));
            }
        }, "flutter-web-open").start();
    }

    /** File-name-safe app name for build outputs. */
    private static String outputBaseName(String appName) {
        return (appName == null || appName.trim().isEmpty() ? sc_id : appName.trim()).replaceAll("[\\/:*?\"<>|]", "_");
    }

    /** A non-APK build (iOS .ipa, macOS / Windows zip, Linux tar.gz): where it was saved, plus Share. */
    private void showBuiltFileDialog(File file, String target, String linuxArch) {
        if (isFinishing() || isDestroyed()) return;
        String targetName;
        String hint;
        switch (target) {
            case GradleBuildMode.TARGET_IOS:
                targetName = getString(R.string.build_target_ios);
                hint = getString(R.string.build_target_ios_hint);
                break;
            case GradleBuildMode.TARGET_MACOS:
                targetName = getString(R.string.build_target_macos);
                hint = getString(R.string.build_target_macos_hint);
                break;
            case GradleBuildMode.TARGET_WINDOWS:
                targetName = getString(R.string.build_target_windows);
                hint = getString(R.string.build_target_windows_hint);
                break;
            default:
                targetName = getString(R.string.build_target_linux);
                hint = getString(R.string.build_target_linux_hint, linuxArch);
                break;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.build_target_file_done, targetName))
                .setMessage(getString(R.string.build_target_file_saved, file.getAbsolutePath()) + "\n\n" + hint)
                .setNegativeButton(R.string.common_word_close, null)
                .setPositiveButton(R.string.common_word_share, (d, w) -> {
                    try {
                        Uri uri = FileProvider.getUriForFile(getApplicationContext(),
                                getApplicationContext().getPackageName() + ".provider", file);
                        Intent share = new Intent(Intent.ACTION_SEND)
                                .setType("application/octet-stream")
                                .putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(share, file.getName()));
                    } catch (Exception e) {
                        SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    }
                })
                .show();
    }

    /** Release / Debug of one build system, opened with a long press on it in the build sheet. */
    private void showBuildTypeSheet(String buildSystem, String systemName, Runnable onChanged) {
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        pro.sketchware.databinding.BottomSheetBuildTypeBinding sheet =
                pro.sketchware.databinding.BottomSheetBuildTypeBinding.inflate(getLayoutInflater());
        dialog.setContentView(sheet.getRoot());
        sheet.subtitle.setText(getString(R.string.build_type_subtitle, systemName));
        boolean release = GradleBuildMode.isRelease(sc_id, buildSystem);
        sheet.checkRelease.setVisibility(release ? View.VISIBLE : View.INVISIBLE);
        sheet.checkDebug.setVisibility(release ? View.INVISIBLE : View.VISIBLE);
        boolean flutter = ProjectLanguage.isFlutter(sc_id);
        boolean github = GradleBuildMode.BUILD_SYSTEM_GITHUB.equals(buildSystem);
        boolean flutterTerminal = flutter && !github;
        // Sketchware Arena: GitHub Actions builds Release only
        if (github) sheet.debug.setVisibility(View.GONE);
        if (flutterTerminal) {
            sheet.note.setVisibility(View.VISIBLE);
            sheet.note.setText(R.string.build_type_flutter_terminal_note);
            sheet.release.setAlpha(0.5f);
        } else if (github && !flutter) {
            sheet.note.setVisibility(View.VISIBLE);
            sheet.note.setText(pro.sketchware.activities.github.GitHubSigning.load(this, sc_id).enabled
                    ? R.string.build_type_github_signed_note : R.string.build_type_github_note);
        } else if (!github && !GradleBuildMode.BUILD_SYSTEM_TERMINAL.equals(buildSystem)) {
            sheet.note.setVisibility(View.VISIBLE);
            sheet.note.setText(R.string.build_type_sketchware_note);
        } else {
            sheet.note.setVisibility(View.VISIBLE);
            sheet.note.setText(R.string.build_type_terminal_note);
        }
        sheet.release.setOnClickListener(v -> {
            if (flutterTerminal) {
                SketchwareUtil.toast(getString(R.string.build_type_flutter_terminal_note));
                return;
            }
            dialog.dismiss();
            GradleBuildMode.setBuildType(sc_id, buildSystem, GradleBuildMode.BUILD_TYPE_RELEASE);
            SketchwareUtil.toast(getString(R.string.build_type_now, systemName, getString(R.string.build_type_release)));
            onChanged.run();
        });
        sheet.debug.setOnClickListener(v -> {
            dialog.dismiss();
            GradleBuildMode.setBuildType(sc_id, buildSystem, GradleBuildMode.BUILD_TYPE_DEBUG);
            SketchwareUtil.toast(getString(R.string.build_type_now, systemName, getString(R.string.build_type_debug)));
            onChanged.run();
        });
        dialog.show();
    }

    /**
     * Opens the project's APK in the BlackBox engine embedded in Sketchware, building it first if it
     * wasn't built yet or the project changed since the last build.
     */
    private void runAsEmulator() {
        if (!EmbeddedBlackBox.checkAllFilesAccess(this)) return;
        startRunLogs();
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
            SketchwareUtil.toast(getString(R.string.design_run_as_emulator_building));
            currentBuildTask.runInEmulator = true;
            return;
        }
        if (q == null) return;
        if (isBuiltApkUpToDate()) {
            openBuiltApkInEmulator();
            return;
        }
        SketchwareUtil.toast(getString(R.string.design_run_as_emulator_building));
        BuildTask buildTask = new BuildTask(this, null);
        buildTask.runInEmulator = true;
        currentBuildTask = buildTask;
        buildTask.execute();
    }

    /** Run ▾ → Run on Cloud Emulator: build, then run the APK on an emulator in GitHub Actions. */
    /** Sketchware Arena: Run starts recording the logs (Log Reader, LogCat Android) in the background. */
    private void startRunLogs() {
        try {
            pro.sketchware.logs.DebugLogBuffer.get(this).start();
            pro.sketchware.activities.logcat.LogcatRecorder.startForRun(this);
        } catch (Throwable ignored) {
        }
    }

    private void runOnCloudEmulator() {
        cloudTestsToRun = null;
        startRunLogs();
        if (!pro.sketchware.activities.github.GitHubClient.get(this).isSignedIn()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.cloud_emulator_title)
                    .setMessage(R.string.cloud_emulator_github_needed)
                    .setPositiveButton(R.string.common_word_ok, null)
                    .show();
            return;
        }
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
            SketchwareUtil.toast(getString(R.string.cloud_emulator_building));
            currentBuildTask.runInEmulator = false;
            currentBuildTask.runInCloud = true;
            return;
        }
        if (q == null) return;
        if (pro.sketchware.activities.github.CloudEmulatorActivity.runningSession(q.packageName) != null) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.cloud_emulator_running_title)
                    .setMessage(R.string.cloud_emulator_running_message)
                    .setPositiveButton(R.string.cloud_emulator_open_app, (d, w) -> openInRunningCloudSession())
                    .setNeutralButton(R.string.cloud_emulator_new_build, (d, w) -> startCloudBuild())
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
            return;
        }
        startCloudBuild();
    }

    /** Set while building for the running cloud emulator: the APK is installed there instead of a new session. */
    private boolean cloudInstallInSession;

    /** "Open" on a running cloud emulator: open the app directly, or build first when the project changed. */
    private void openInRunningCloudSession() {
        if (GradleBuildMode.isGitHub(sc_id)) {
            pro.sketchware.activities.github.CloudEmulatorActivity.reconnect(this);
            return;
        }
        if (isBuiltApkUpToDate()) {
            pro.sketchware.activities.github.CloudEmulatorActivity.openInSession(this,
                    new File(q.finalToInstallApkPath), q.packageName);
            return;
        }
        SketchwareUtil.toast(getString(R.string.cloud_emulator_building));
        cloudInstallInSession = true;
        BuildTask buildTask = new BuildTask(this, null);
        buildTask.runInCloud = true;
        currentBuildTask = buildTask;
        buildTask.execute();
    }

    private void startCloudBuild() {
        cloudInstallInSession = false;
        if (isBuiltApkUpToDate() && !GradleBuildMode.isGitHub(sc_id)) {
            openBuiltApkInCloud();
            return;
        }
        SketchwareUtil.toast(getString(R.string.cloud_emulator_building));
        BuildTask buildTask = new BuildTask(this, null);
        buildTask.runInCloud = true;
        currentBuildTask = buildTask;
        buildTask.execute();
    }

    /** Builds the app (like Run on Cloud Emulator), then runs the recorded UI tests on CI. */
    private void runRecordedTests(String[] tests) {
        if (q == null) return;
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
            SketchwareUtil.toast(getString(R.string.cloud_emulator_building));
            return;
        }
        cloudTestsToRun = tests;
        startCloudBuild();
    }

    private void openBuiltApkInCloud() {
        if (cloudInstallInSession && cloudTestsToRun == null) {
            cloudInstallInSession = false;
            if (pro.sketchware.activities.github.CloudEmulatorActivity.runningSession(q.packageName) != null) {
                pro.sketchware.activities.github.CloudEmulatorActivity.openInSession(this,
                        new File(q.finalToInstallApkPath), q.packageName);
                return;
            }
        }
        if (cloudTestsToRun != null) {
            String[] tests = cloudTestsToRun;
            cloudTestsToRun = null;
            pro.sketchware.tests.RecordedTestsActivity.runWith(this, sc_id, q.packageName,
                    new File(q.finalToInstallApkPath), null, tests, true);
            return;
        }
        String name = getSupportActionBar() != null && getSupportActionBar().getTitle() != null
                ? getSupportActionBar().getTitle().toString() : null;
        pro.sketchware.activities.github.CloudEmulatorActivity.launch(this, sc_id, name,
                new File(q.finalToInstallApkPath), null, q.packageName);
    }

    private void openGradleProjectInCloud(File gradleDir) {
        if (cloudTestsToRun != null) {
            String[] tests = cloudTestsToRun;
            cloudTestsToRun = null;
            pro.sketchware.tests.RecordedTestsActivity.runWith(this, sc_id, q.packageName, null, gradleDir, tests, true);
            return;
        }
        String name = getSupportActionBar() != null && getSupportActionBar().getTitle() != null
                ? getSupportActionBar().getTitle().toString() : null;
        pro.sketchware.activities.github.CloudEmulatorActivity.launch(this, sc_id, name, null, gradleDir, q.packageName);
    }

    private void openBuiltApkInEmulator() {
        EmbeddedBlackBox.runApk(this, new File(q.finalToInstallApkPath));
    }

    /** Apply Changes ⚡: quick incremental build, then deploy and reopen the same Activity. */
    private void applyChanges(ApplyChanges.Mode mode) {
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
            SketchwareUtil.toast(getString(R.string.apply_changes_busy));
            return;
        }
        if (q == null) return;
        RemoteDebugSettings settings = new RemoteDebugSettings(this);
        if (mode == ApplyChanges.Mode.AUTO) {
            if (settings.isRemote(sc_id)) {
                mode = ApplyChanges.Mode.ADB;
            } else if (!ApplyChanges.isInstalled(this, q.packageName) && isInstalledInEmulator(q.packageName)) {
                mode = ApplyChanges.Mode.EMULATOR;
            } else {
                mode = ApplyChanges.Mode.INSTANT;
            }
        }
        if (mode == ApplyChanges.Mode.EMULATOR && !EmbeddedBlackBox.checkAllFilesAccess(this)) return;
        RemoteDeviceTarget target = null;
        if (mode == ApplyChanges.Mode.ADB) {
            if (RemoteDebugManager.get(this).isBusy()) {
                SketchwareUtil.toast(getString(R.string.remote_debug_busy));
                return;
            }
            try {
                target = settings.getTarget();
            } catch (IllegalArgumentException missingDevice) {
                SketchwareUtil.toast(getString(R.string.remote_debug_configure));
                toRemoteDebug();
                return;
            }
        }
        int modeName = switch (mode) {
            case EMULATOR -> R.string.apply_changes_emulator;
            case ADB -> R.string.apply_changes_adb;
            default -> R.string.apply_changes_instant;
        };
        SketchwareUtil.toast(getString(R.string.apply_changes_building, getString(modeName)));
        BuildTask buildTask = new BuildTask(this, target);
        buildTask.applyMode = mode;
        currentBuildTask = buildTask;
        buildTask.execute();
    }

    private static boolean isInstalledInEmulator(String packageName) {
        try {
            for (android.content.pm.ApplicationInfo info : EmbeddedBlackBox.installedApps()) {
                if (packageName.equals(info.packageName)) return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private void deliverAppliedChanges(ApplyChanges.Mode mode, RemoteDeviceTarget target, File output) {
        File apk = output != null ? output : new File(q.finalToInstallApkPath);
        boolean isPatch = !apk.getAbsolutePath().equals(new File(q.finalToInstallApkPath).getAbsolutePath());
        switch (mode) {
            case EMULATOR -> EmbeddedBlackBox.hotSwap(this, apk, ApplyChanges.EXTRA_RESTORE);
            case ADB -> {
                if (target == null) {
                    SketchwareUtil.toast(getString(R.string.remote_debug_configure));
                    toRemoteDebug();
                    return;
                }
                if (!RemoteDebugManager.get(this).deploy(target, apk, q.packageName, true)) {
                    SketchwareUtil.toast(getString(R.string.remote_debug_busy));
                }
                toRemoteDebug();
            }
            default -> {
                SketchwareUtil.toast(getString(R.string.apply_changes_sending));
                ApplyChanges.instantRun(this, apk, q.packageName, reason -> {
                    if (isFinishing() || isDestroyed()) return;
                    SketchwareUtil.toast(getString(R.string.apply_changes_needs_install, reason), Toast.LENGTH_LONG);
                    if (isPatch) {
                        /* The patch can't be applied: package a full APK (everything is cached, so it's quick) and install it */
                        BuildTask buildTask = new BuildTask(this, null);
                        buildTask.applyMode = ApplyChanges.Mode.INSTANT;
                        buildTask.fullApkInstall = true;
                        currentBuildTask = buildTask;
                        buildTask.execute();
                    } else {
                        installBuiltApk(null);
                    }
                });
            }
        }
    }

    /**
     * @return true if the last built APK exists and no project file was saved after it
     */
    private boolean isBuiltApkUpToDate() {
        File apk = new File(q.finalToInstallApkPath);
        if (!apk.isFile()) return false;
        long builtAt = apk.lastModified();
        return newestModification(new File(wq.b(sc_id))) <= builtAt
                && newestModification(new File(wq.getAbsolutePathOf(wq.e + File.separator + sc_id))) <= builtAt;
    }

    private static long newestModification(File file) {
        if (!file.exists()) return 0;
        long newest = file.lastModified();
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                newest = Math.max(newest, newestModification(child));
            }
        }
        return newest;
    }

    /**
     * Opens {@link LogReaderActivity}.
     */
    void toLogReader() {
        Intent intent = new Intent(getApplicationContext(), LogReaderActivity.class);
        intent.putExtra(LogReaderActivity.EXTRA_REMOTE, new RemoteDebugSettings(this).isRemote(sc_id));
        intent.putExtra("package_name", q.packageName);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("sc_id", sc_id);
        startActivity(intent);
    }

    /** Debug (build a debuggable APK, install, start it waiting for the debugger) or attach to the running app. */
    private void debugApp(boolean attachOnly) {
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
            SketchwareUtil.toast(getString(R.string.debugger_build_running));
            return;
        }
        RemoteDeviceTarget target;
        try {
            target = new RemoteDebugSettings(this).getTarget();
        } catch (IllegalArgumentException missingDevice) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.debugger_title)
                    .setMessage(R.string.debugger_needs_wireless_debugging)
                    .setPositiveButton(R.string.remote_debug_title, (d, w) -> toRemoteDebug())
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
            return;
        }
        if (RemoteDebugManager.get(this).isBusy()) {
            SketchwareUtil.toast(getString(R.string.remote_debug_busy));
            return;
        }
        if (attachOnly) {
            startDebugSession(target, null);
            return;
        }
        if (GradleBuildMode.isGradle(sc_id) || GradleBuildMode.isTerminal(sc_id) || GradleBuildMode.isGitHub(sc_id)) {
            SketchwareUtil.toast(getString(R.string.debugger_builtin_builder_only));
            return;
        }
        BuildTask buildTask = new BuildTask(this, target);
        buildTask.debug = true;
        currentBuildTask = buildTask;
        buildTask.execute();
    }

    /**
     * Compose Preview: without Compose in the project, offers to set it up; otherwise shows the @Preview functions
     * of the last built APK ({@code afterBuild}: right after a Compose Preview build).
     */
    void openComposePreview(boolean afterBuild) {
        if (q == null) return;
        if (!pro.sketchware.compose.ComposeSupport.projectUsesCompose(sc_id)) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.compose_preview_title)
                    .setMessage(R.string.compose_setup_message)
                    .setPositiveButton(R.string.compose_setup_action, (d, w) ->
                            pro.sketchware.compose.ComposeSupport.setUp(this, sc_id, q.packageName, null))
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
            return;
        }
        Intent intent = pro.sketchware.compose.ComposePreviewActivity.intent(this, sc_id,
                new File(q.finalToInstallApkPath), afterBuild);
        composePreviewLauncher.launch(intent);
    }

    /** The Compose Preview screen asked for a new build. */
    private void buildForComposePreview() {
        if (currentBuildTask != null && !currentBuildTask.canceled && !currentBuildTask.isBuildFinished) {
            SketchwareUtil.toast(getString(R.string.debugger_build_running));
            return;
        }
        if (GradleBuildMode.isGradle(sc_id) || GradleBuildMode.isTerminal(sc_id) || GradleBuildMode.isGitHub(sc_id)) {
            SketchwareUtil.toast(getString(R.string.compose_preview_builtin_only));
            return;
        }
        BuildTask buildTask = new BuildTask(this, null);
        buildTask.composePreview = true;
        currentBuildTask = buildTask;
        buildTask.execute();
    }

    private final androidx.activity.result.ActivityResultLauncher<Intent> composePreviewLauncher = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == pro.sketchware.compose.ComposePreviewActivity.RESULT_BUILD) {
                    buildForComposePreview();
                } else if (result.getResultCode() == pro.sketchware.compose.ComposePreviewActivity.RESULT_OPEN_FILE
                        && result.getData() != null) {
                    openComposeSource(result.getData().getStringExtra("file"), result.getData().getIntExtra("line", 0));
                }
            });

    /** Opens a Kotlin file of the project at a line (the @Preview function). */
    private void openComposeSource(String path, int line) {
        if (path == null) return;
        Intent intent = new Intent(this, mod.hey.studios.code.SrcCodeEditor.class);
        intent.putExtra("title", new File(path).getName());
        intent.putExtra("content", path);
        intent.putExtra(mod.hey.studios.code.SrcCodeEditor.EXTRA_LINE, line);
        intent.putExtra("java", "");
        intent.putExtra("sc_id", sc_id);
        startActivity(intent);
    }

    /**
     * The device Run debugs on, or null to just run: the built-in builder (not a release build, not Flutter), and
     * the device Run installs on is reachable over ADB — the Wireless debugging device for "run on another
     * device", or this phone itself when Wireless debugging is set up for it.
     */
    @Nullable
    RemoteDeviceTarget autoDebugTarget(@Nullable RemoteDeviceTarget runTarget) {
        if (q == null || ProjectLanguage.isFlutter(sc_id) || ProjectLanguage.isWeb(sc_id)) return null;
        if (GradleBuildMode.isGradle(sc_id) || GradleBuildMode.isTerminal(sc_id) || GradleBuildMode.isGitHub(sc_id)) return null;
        if (GradleBuildMode.isRelease(sc_id, GradleBuildMode.BUILD_SYSTEM_SKETCHWARE)) return null;
        if (runTarget != null) return runTarget;
        try {
            RemoteDeviceTarget target = new RemoteDebugSettings(this).getTarget();
            return pro.sketchware.core.debug.LocalAdb.isSelf(this, target) ? target : null;
        } catch (IllegalArgumentException notSetUp) {
            return null;
        }
    }

    /** Would Run debug now? (the background build then fills the debug build's caches) */
    boolean runDebugs() {
        RemoteDebugSettings settings = new RemoteDebugSettings(this);
        RemoteDeviceTarget runTarget = null;
        if (settings.isRemote(sc_id)) {
            try {
                runTarget = settings.getTarget();
            } catch (IllegalArgumentException missingDevice) {
                return false;
            }
        }
        return autoDebugTarget(runTarget) != null;
    }

    private void startDebugSession(RemoteDeviceTarget target, File apk) {
        startDebugSession(target, apk, true, null);
    }

    /**
     * After a Debug build (apk) or for Attach (null): connect the debugger.
     *
     * @param open      show the Debugger screen now (Run: no, it comes up when the app stops at a breakpoint)
     * @param fallback  Run: install / run the app the normal way when debugging can't even install it
     */
    private void startDebugSession(RemoteDeviceTarget target, File apk, boolean open, @Nullable Runnable fallback) {
        if (target == null) {
            try {
                target = new RemoteDebugSettings(this).getTarget();
            } catch (IllegalArgumentException missingDevice) {
                SketchwareUtil.toast(getString(R.string.remote_debug_configure));
                toRemoteDebug();
                return;
            }
        }
        if (!pro.sketchware.debugger.DebugSession.start(this, sc_id, q.packageName, target, apk, fallback)) {
            if (fallback != null) {
                fallback.run();
            } else {
                SketchwareUtil.toast(getString(R.string.remote_debug_busy));
            }
            return;
        }
        if (!open) {
            SketchwareUtil.toast(getString(R.string.debugger_auto_run));
            return;
        }
        Intent intent = new Intent(this, pro.sketchware.debugger.DebuggerActivity.class);
        intent.putExtra("sc_id", sc_id);
        intent.putExtra("package_name", q.packageName);
        startActivity(intent);
    }

    private void toRemoteDebug() {
        Intent intent = new Intent(this, RemoteDebugActivity.class);
        intent.putExtra("sc_id", sc_id);
        intent.putExtra("package_name", q.packageName);
        startActivity(intent);
    }

    /**
     * Opens {@link ManageCollectionActivity}.
     */
    void toCollectionManager() {
        launchActivity(ManageCollectionActivity.class, openCollectionManager);
    }

    /**
     * Opens {@link AndroidManifestInjection}.
     */
    void toAndroidManifestManager() {
        if (projectFile == null) return;
        launchActivity(AndroidManifestInjection.class, null, new Pair<>("file_name", currentJavaFileName));
    }

    /**
     * Opens {@link ManageAppCompatActivity}.
     */
    void toAppCompatInjectionManager() {
        if (projectFile == null) return;
        launchActivity(ManageAppCompatActivity.class, null, new Pair<>("file_name", projectFile.getXmlName()));
    }

    /**
     * Opens {@link ManageAssetsActivity}.
     */
    void toAssetManager() {
        launchActivity(ManageAssetsActivity.class, null);
    }

    /**
     * Shows a {@link CustomBlocksDialog}.
     */
    void toCustomBlocksViewer() {
        new CustomBlocksDialog().show(this, sc_id);
    }

    /**
     * Opens {@link ManageJavaActivity}.
     */
    void toJavaManager() {
        launchActivity(ManageJavaActivity.class, null, new Pair<>("pkgName", q.packageName));
    }

    /**
     * Opens {@link ManagePermissionActivity}.
     */
    void toPermissionManager() {
        launchActivity(ManagePermissionActivity.class, null);
    }

    /**
     * Opens the unified code shrinking and obfuscation screen.
     */
    void toCodeShrinkingManager() {
        launchActivity(CodeShrinkingActivity.class, null);
    }

    /**
     * Opens {@link ManageResourceActivity}.
     */
    void toResourceManager() {
        launchActivity(ManageResourceActivity.class, openResourcesManager);
    }

    /**
     * Opens {@link ResourcesEditorActivity}.
     */
    void toResourceEditor() {
        launchActivity(ResourcesEditorActivity.class, openResourcesManager);
    }

    /**
     * Opens {@link ManageFontActivity}.
     */
    void toFontManager() {
        launchActivity(ManageFontActivity.class, null);
    }

    /**
     * Opens {@link ManageImageActivity}.
     */
    void toImageManager() {
        launchActivity(ManageImageActivity.class, openImageManager);
    }

    /**
     * Opens {@link ManageLibraryActivity}.
     */
    void toLibraryManager() {
        if (pro.sketchware.project.ProjectLanguage.isFlutter(sc_id)) {
            /* pub.dev packages + Firebase / AdMob of the Flutter project */
            launchActivity(pro.sketchware.flutter.FlutterLibraryActivity.class, null);
            return;
        }
        launchActivity(ManageLibraryActivity.class, openLibraryManager);
    }

    /**
     * Opens {@link ManageViewActivity}.
     */
    void toViewManager() {
        launchActivity(ManageViewActivity.class, openViewManager);
    }

    /**
     * Opens {@link ManageSoundActivity}.
     */
    void toSoundManager() {
        launchActivity(ManageSoundActivity.class, null);
    }

    /**
     * Opens {@link SrcViewerActivity}.
     */
    void toSourceCodeViewer() {
        launchActivity(SrcViewerActivity.class, null, new Pair<>("current", Helper.getText(fileName)));
    }

    /** Drawer → File Manager: the files of this project (sources, data, resources, Gradle / Flutter projects). */
    void toProjectFileManager() {
        Intent intent = new Intent(getApplicationContext(), pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.class);
        intent.putExtra(pro.sketchware.activities.filemanager.SketchwareFileManagerActivity.EXTRA_SC_ID, sc_id);
        startActivity(intent);
    }

    /** Drawer → Android modules: the Gradle modules of the project, each with its file browser. */
    /** Design drawer → APK → Module (decompile an APK into a module of this project or a ZIP). */
    void toApkToModule() {
        startActivity(pro.sketchware.apk.module.ApkToModuleActivity.intent(this, sc_id));
    }

    void toAndroidModules() {
        Intent intent = new Intent(getApplicationContext(), pro.sketchware.modules.AndroidModulesActivity.class);
        intent.putExtra(pro.sketchware.modules.AndroidModulesActivity.EXTRA_SC_ID, sc_id);
        startActivity(intent);
    }

    /**
     * Opens {@link ManageXMLCommandActivity}.
     */
    void toXMLCommandManager() {
        launchActivity(ManageXMLCommandActivity.class, null);
    }

    @SafeVarargs
    private void launchActivity(Class<? extends Activity> toLaunch, ActivityResultLauncher<Intent> optionalLauncher, Pair<String, String>... extras) {
        Intent intent = new Intent(getApplicationContext(), toLaunch);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("sc_id", sc_id);
        for (Pair<String, String> extra : extras) {
            intent.putExtra(extra.first, extra.second);
        }

        if (optionalLauncher == null) {
            startActivity(intent);
        } else {
            optionalLauncher.launch(intent);
        }
    }

    private abstract static class BaseTask {
        protected final WeakReference<DesignActivity> activityRef;

        protected BaseTask(DesignActivity activity) {
            activityRef = new WeakReference<>(activity);
        }

        protected DesignActivity getActivity() {
            return activityRef.get();
        }
    }

    private static class BuildTask extends BaseTask implements BuildProgressReceiver {
        private final RemoteDeviceTarget runTarget;
        /**
         * Open the APK in the BlackBox emulator instead of installing it ("Run As Emulator").
         */
        volatile boolean runInEmulator;
        /** Run on Cloud Emulator after the build */
        volatile boolean runInCloud;
        /** AI Fix: this build checks the agent's fix (failure → next attempt, success → summary). */
        volatile boolean aiFixCheck;
        /** Apply Changes ⚡ build (null = normal Run). */
        volatile ApplyChanges.Mode applyMode;
        /** Debug build: debuggable, with debug info; the debugger attaches after installing. */
        volatile boolean debug;
        /** Run: the device to debug on when it is reachable over ADB (then {@link #autoDebug}), null = just run. */
        volatile RemoteDeviceTarget autoDebugTarget;
        /** This Run debugs automatically (Debugger screen not opened, normal install if debugging fails). */
        volatile boolean autoDebug;
        /** Sketchware Arena: silent background build (no APK) that prepares the fast build's caches. */
        volatile boolean prebuild;
        /** Compose Preview build: a debug APK (no R8) whose @Preview functions are shown afterwards. */
        volatile boolean composePreview;
        /** The project fingerprint the background build was started for. */
        volatile String prebuildSignature;
        /** Apply Changes build that must produce and install a full APK (Instant Run fallback). */
        volatile boolean fullApkInstall;
        /** The file that is delivered for Apply Changes (full APK, or the small Instant Run patch). */
        private volatile File applyOutput;
        /** "Gradle Android" build: builds the Android Studio project in mysc/<sc_id>-gradle. */
        private final boolean gradleMode;
        /** "Terminal Android" build: real Gradle in the embedded Ubuntu terminal. */
        private final boolean terminalMode;
        /** "GitHub Actions" build: real Gradle on GitHub's servers (temporary repository). */
        private final boolean githubMode;
        /** Flutter project (pro.sketchware.flutter): built with the Flutter SDK, in the terminal or on GitHub. */
        private final boolean flutterMode;
        public static final String ACTION_CANCEL_BUILD = "com.besome.sketch.design.ACTION_CANCEL_BUILD";
        private static final String CHANNEL_ID = "build_notification_channel";
        private final ExecutorService executorService = Executors.newSingleThreadExecutor();
        private final NotificationManager notificationManager;
        private final int notificationId = 1;
        private final MaterialButton btnRun;
        private final MaterialButton btnOptions;
        private final LinearLayout progressContainer;
        private final TextView progressText;
        private final LinearProgressIndicator progressBar;
        public volatile boolean canceled;
        private volatile boolean isBuildFinished;
        private boolean isShowingNotification = false;
        private FloatingProgressWindow fProgress;
    private boolean buildCancelReceiverRegistered;

        public BuildTask(DesignActivity activity, RemoteDeviceTarget runTarget) {
            super(activity);
            this.runTarget = runTarget;
            notificationManager = (NotificationManager) activity.getSystemService(Context.NOTIFICATION_SERVICE);
            btnRun = activity.btnRun;
            btnOptions = activity.btnOptions;
            progressContainer = activity.binding.progressContainer;
            progressText = activity.binding.progressText;
            progressBar = activity.binding.progress;
            fProgress = activity.fProgress;
            gradleMode = GradleBuildMode.isGradle(DesignActivity.sc_id);
            terminalMode = GradleBuildMode.isTerminal(DesignActivity.sc_id);
            githubMode = GradleBuildMode.isGitHub(DesignActivity.sc_id);
            flutterMode = ProjectLanguage.isFlutter(DesignActivity.sc_id);
        }

        public void execute() {
            if (gradleMode && !flutterMode) {
                GradleBuildLog.start("Gradle Android build of " + DesignActivity.sc_id
                        + " (" + GradleBuildMode.getGradleProjectDir(DesignActivity.sc_id).getAbsolutePath() + ")");
            }
            onPreExecute();
            executorService.execute(this::runLocked);
        }

        /** Background build: silent, only the steps whose results the next fast build reuses. */
        void executePrebuild() {
            executorService.execute(this::doPrebuild);
        }

        /** A Run waits for a background build that is still running (it reuses its work). */
        private void runLocked() {
            java.util.concurrent.locks.ReentrantLock lock = pro.sketchware.build.BackgroundPrebuild.LOCK;
            if (!lock.tryLock()) {
                onProgress(Helper.getResString(R.string.prebuild_waiting), 1);
                try {
                    lock.lockInterruptibly();
                } catch (InterruptedException e) {
                    DesignActivity activity = getActivity();
                    if (activity != null) activity.runOnUiThread(this::onPostExecute);
                    return;
                }
            }
            try {
                if (canceled) {
                    isBuildFinished = true;
                    DesignActivity activity = getActivity();
                    if (activity != null) activity.runOnUiThread(this::onPostExecute);
                    return;
                }
                doInBackground();
            } finally {
                lock.unlock();
            }
        }

        private void doPrebuild() {
            DesignActivity activity = getActivity();
            if (activity == null) return;
            java.util.concurrent.locks.ReentrantLock lock = pro.sketchware.build.BackgroundPrebuild.LOCK;
            if (!lock.tryLock()) {
                activity.runOnUiThread(() -> {
                    canceled = true;
                    activity.onPrebuildFinished(this, false);
                });
                return;
            }
            // the caches of the build the next Run makes: a debug build when Run debugs automatically
            boolean debugCaches = false;
            try {
                debugCaches = activity.runDebugs();
            } catch (Exception ignored) {
            }
            pro.sketchware.debugger.DebugBuild.setActive(debugCaches);
            boolean success = false;
            long started = android.os.SystemClock.elapsedRealtime();
            try {
                success = prebuildSteps(activity);
            } catch (Throwable t) {
                LogUtil.d("DesignActivity$BuildTask", "Background build: " + t);
            } finally {
                lock.unlock();
                boolean ok = success;
                LogUtil.d("DesignActivity$BuildTask", "Background build " + (canceled ? "canceled" : ok ? "done" : "failed")
                        + " in " + (android.os.SystemClock.elapsedRealtime() - started) + " ms");
                activity.runOnUiThread(() -> activity.onPrebuildFinished(this, ok));
            }
        }

        /**
         * The steps of a fast build that fill its caches: generated code, resources (AAPT2), the changed Java / Kotlin
         * files, the changed classes to DEX. No StringFog / R8, no APK. Returns false when it stopped or failed.
         */
        private boolean prebuildSteps(DesignActivity activity) throws Throwable {
            var q = activity.q;
            var sc_id = DesignActivity.sc_id;
            Context context = activity.getApplicationContext();
            if (q == null || flutterMode || gradleMode || terminalMode || githubMode) return false;
            if (GradleBuildMode.isRelease(sc_id, GradleBuildMode.BUILD_SYSTEM_SKETCHWARE)) return false;
            pro.sketchware.build.BackgroundPrebuild.cleanBuildFolder(q.projectMyscPath);
            // files of the custom blocks (no library downloads in the background)
            pro.sketchware.activities.blocksmanager.BlockAttachments.apply(context, sc_id, false, null);
            if (canceled) return false;

            q.c(context);
            q.a();
            q.a(context, wq.e("600"));
            if (MapUtils.a(lC.b(sc_id), "custom_icon")) {
                q.aa(wq.e() + File.separator + sc_id + File.separator + "mipmaps");
                if (MapUtils.a(lC.b(sc_id), "isIconAdaptive", false)) {
                    q.createLauncherIconXml("""
                            <?xml version="1.0" encoding="utf-8"?>
                            <adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android" >
                            <background android:drawable="@mipmap/ic_launcher_background"/>
                            <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
                            <monochrome android:drawable="@mipmap/ic_launcher_monochrome"/>
                            </adaptive-icon>""");
                } else {
                    q.a(wq.e() + File.separator + sc_id + File.separator + "icon.png");
                }
            }
            kC resources = jC.d(sc_id);
            resources.b(q.resDirectoryPath + File.separator + "drawable-xhdpi");
            resources.c(q.resDirectoryPath + File.separator + "raw");
            resources.a(q.assetsPath + File.separator + "fonts");

            ProjectBuilder builder = new ProjectBuilder(this, context, q);
            var fileManager = jC.b(sc_id);
            var dataManager = jC.a(sc_id);
            var libraryManager = jC.c(sc_id);
            q.a(libraryManager, fileManager, dataManager, yq.ExportType.DEBUG_APP);
            builder.buildBuiltInLibraryInformation();
            q.b(fileManager, dataManager, libraryManager, builder.getBuiltInLibraryManager());
            q.f();
            q.e();
            if (canceled) return false;

            builder.maybeExtractAapt2();
            BuiltInLibraries.extractCompileAssets(this);
            if (canceled || q.N == null || !q.N.isDebugBuild) return false;
            builder.incrementalBuild = true;

            boolean debugCaches = pro.sketchware.debugger.DebugBuild.isActive();
            String resourcesSlot = debugCaches ? "res-debug" : "res-run";
            String resourcesKey = ApplyChanges.resourcesKey(builder);
            if (!ApplyChanges.restoreResources(context, builder, resourcesKey, resourcesSlot)) {
                builder.compileResources();
                ApplyChanges.storeResources(context, builder, resourcesKey, resourcesSlot);
            }
            if (canceled) return false;
            builder.generateViewBinding();
            if (canceled) return false;
            IncrementalCompiler.compile(context, builder, this, debugCaches ? "javac-debug" : "javac-run");
            if (canceled) return false;
            ApplyChanges.dexIncremental(context, builder, this);
            return !canceled;
        }

        private void onPreExecute() {
            DesignActivity activity = getActivity();
            if (activity == null) return;

            activity.runOnUiThread(() -> {
                updateRunButton(true);
                activity.r.a("P1I10", true);
                activity.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

                maybeShowNotification();

                if (gradleMode && !flutterMode) {
                    activity.startActivity(new Intent(activity, GradleBuildLogActivity.class));
                }
            });
        }

        /**
         * Sketchware Arena: the APK of a Flutter build on GitHub Actions is also kept in the Flutter project, where
         * {@code flutter build apk} puts it (build/app/outputs/flutter-apk/app-release.apk) and where the terminal
         * build leaves it (.sketchware/terminal-output.apk), plus a copy in Download/Sketchware Arena/GitHub.
         */
        private void saveFlutterApk(String scId, String appName, File flutterDir, File apk) {
            String name = (appName == null || appName.trim().isEmpty() ? scId : appName.trim())
                    .replaceAll("[\\/:*?\"<>|]", "_");
            File[] targets = {
                    new File(flutterDir, "build/app/outputs/flutter-apk/app-release.apk"),
                    pro.sketchware.flutter.FlutterProject.outputApk(scId),
                    new File(pro.sketchware.activities.github.GitHubClient.downloadsFolder(), name + "-flutter.apk"),
            };
            String saved = null;
            for (File target : targets) {
                try {
                    if (target.getAbsoluteFile().equals(apk.getAbsoluteFile())) continue;
                    File parent = target.getParentFile();
                    if (parent != null && !parent.isDirectory() && !parent.mkdirs()) continue;
                    java.nio.file.Files.copy(apk.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                    if (saved == null) saved = target.getAbsolutePath();
                } catch (Exception e) {
                    android.util.Log.w("DesignActivity", "Couldn't copy the Flutter APK to " + target, e);
                }
            }
            if (saved != null) onProgress(Helper.getResString(R.string.flutter_github_apk_saved, saved), 99);
        }

        /** GitHub Actions build finished: install / run the APK now, or when Sketchware is back in the foreground. */
        private void deliverGithubApk(DesignActivity activity, File apk) {
            applyOutput = apk;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                Runnable action = () -> {
                    if (runInCloud) {
                        activity.openBuiltApkInCloud();
                    } else if (runInEmulator) {
                        activity.openBuiltApkInEmulator();
                    } else {
                        activity.installBuiltApk(runTarget);
                    }
                };
                if (activity.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    SketchwareUtil.toast(Helper.getResString(R.string.build_system_github_done));
                    action.run();
                } else {
                    // Sketchware is in the background: notify, install when the user comes back / taps "Install"
                    activity.pendingGithubAction = action;
                    pro.sketchware.activities.github.GitHubBuildNotifier.apkReady(activity.getApplicationContext(),
                            activity.q.applicationName, apk, activity.getIntent());
                }
            });
            isBuildFinished = true;
        }

        /**
         * Flutter project: the design is converted to a Flutter project (mysc/&lt;sc_id&gt;-flutter) that is built
         * with GitHub Actions (when chosen) or in the Ubuntu terminal (every other build system).
         */
        private void buildFlutter(DesignActivity activity) throws Exception {
            var q = activity.q;
            var sc_id = DesignActivity.sc_id;
            onProgress(Helper.getResString(R.string.flutter_build_preparing), 2);
            File flutterDir = pro.sketchware.flutter.FlutterProject.export(sc_id);
            if (canceled) return;
            if (githubMode) {
                onProgress(Helper.getResString(R.string.build_system_github_preparing), 3);
                String target = GradleBuildMode.getTarget(sc_id, GradleBuildMode.BUILD_SYSTEM_GITHUB);
                if (!GradleBuildMode.TARGET_ANDROID.equals(target)) {
                    buildFlutterGithubTarget(activity, flutterDir, target);
                    return;
                }
                File apk = GitHubActionsBuild.build(activity.getApplicationContext(), sc_id, flutterDir,
                        new File(q.finalToInstallApkPath), new GitHubActionsBuild.Listener() {
                            @Override
                            public void onProgress(String message) {
                                BuildTask.this.onProgress(message, 4);
                            }

                            @Override
                            public boolean isCanceled() {
                                return canceled;
                            }
                        }, true);
                if (canceled) return;
                saveFlutterApk(sc_id, q.applicationName, flutterDir, apk);
                deliverGithubApk(activity, apk);
                return;
            }
            onProgress(Helper.getResString(R.string.build_system_terminal_preparing), 3);
            if (!TerminalBuild.isReachableFromTerminal(flutterDir)) {
                throw new IOException("The project folder " + flutterDir.getAbsolutePath()
                        + " is not on the shared storage, the Ubuntu terminal can't reach it."
                        + " Choose a Sketchware location on the internal storage (Settings).");
            }
            File aapt2 = new File(activity.getCacheDir(), "aapt2");
            try {
                new ProjectBuilder(this, activity.getApplicationContext(), q).maybeExtractAapt2();
            } catch (Exception e) {
                aapt2 = null;
            }
            String target = GradleBuildMode.getTarget(sc_id, GradleBuildMode.BUILD_SYSTEM_TERMINAL);
            boolean release = (GradleBuildMode.TARGET_ANDROID.equals(target) || GradleBuildMode.TARGET_WINDOWS.equals(target))
                    && GradleBuildMode.isRelease(sc_id, GradleBuildMode.BUILD_SYSTEM_TERMINAL);
            String command = pro.sketchware.flutter.FlutterBuild.prepareBuild(sc_id, q.applicationName, flutterDir, aapt2,
                    target, release);
            isBuildFinished = true;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                activity.terminalBuildStartedAt = System.currentTimeMillis();
                activity.terminalBuildTarget = target;
                SketchwareUtil.toast(Helper.getResString(R.string.flutter_build_started));
                TerminalBuild.launch(activity, command);
            });
        }

        /** Flutter iOS / macOS / Windows / Linux on GitHub Actions: the build is saved to Download/Sketchware Arena/GitHub. */
        private void buildFlutterGithubTarget(DesignActivity activity, File flutterDir, String target) throws Exception {
            var q = activity.q;
            File output = new File(pro.sketchware.activities.github.GitHubClient.downloadsFolder(),
                    outputBaseName(q.applicationName) + GitHubActionsBuild.targetOutputSuffix(target));
            File file = GitHubActionsBuild.build(activity.getApplicationContext(), DesignActivity.sc_id, flutterDir, output,
                    new GitHubActionsBuild.Listener() {
                        @Override
                        public void onProgress(String message) {
                            BuildTask.this.onProgress(message, 4);
                        }

                        @Override
                        public boolean isCanceled() {
                            return canceled;
                        }
                    }, true);
            if (canceled) return;
            onProgress(Helper.getResString(R.string.build_target_file_saved, file.getAbsolutePath()), 99);
            String appName = q.applicationName == null ? DesignActivity.sc_id : q.applicationName;
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                Runnable action = () -> activity.showBuiltFileDialog(file, target, "x64");
                if (activity.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    action.run();
                } else {
                    activity.pendingGithubAction = action;
                    pro.sketchware.activities.github.GitHubBuildNotifier.fileReady(activity.getApplicationContext(),
                            appName, file, activity.getIntent());
                }
            });
            isBuildFinished = true;
        }

        private void doInBackground() {
            DesignActivity activity = getActivity();
            if (activity == null) return;

            try {
                var q = activity.q;
                var sc_id = DesignActivity.sc_id;
                boolean applyBuild = applyMode != null && !gradleMode;
                if (autoDebugTarget != null && !debug && applyMode == null && !composePreview && !gradleMode
                        && !flutterMode && !terminalMode && !githubMode) {
                    // ADB to the device must work, otherwise this Run installs the normal way, without the debugger
                    RemoteDebugManager adb = RemoteDebugManager.get(activity);
                    boolean reachable = runTarget != null || adb.isConnected() || pro.sketchware.core.debug.LocalAdb.isPortOpen();
                    if (reachable && !adb.isBusy()) {
                        debug = true;
                        autoDebug = true;
                    }
                }
                pro.sketchware.debugger.DebugBuild.setActive(debug && !gradleMode);
                /* Instant Run to an app that is already installed: only a small patch is built (no full APK, no signing) */
                boolean instantPatch = applyBuild && applyMode == ApplyChanges.Mode.INSTANT && !fullApkInstall
                        && ApplyChanges.isInstalled(activity.getApplicationContext(), q.packageName);
                onProgress(applyBuild ? "⚡ Instant Run: preparing changes" : Helper.getResString(R.string.design_progress_deleting_temp_files), 1);
                FileUtil.deleteFile(q.projectMyscPath);
                // Sketchware Arena: files and libraries of the custom blocks the project uses
                pro.sketchware.activities.blocksmanager.BlockAttachments.apply(activity.getApplicationContext(), sc_id, true,
                        message -> onProgress(message.length() > 120 ? message.substring(0, 120) + "…" : message, 1));

                if (flutterMode) {
                    buildFlutter(activity);
                    return;
                }

                q.c(activity.getApplicationContext());
                q.a();
                q.a(activity.getApplicationContext(), wq.e("600"));
                if (MapUtils.a(lC.b(sc_id), "custom_icon")) {
                    q.aa(wq.e() + File.separator + sc_id + File.separator + "mipmaps");
                    if (MapUtils.a(lC.b(sc_id), "isIconAdaptive", false)) {
                        q.createLauncherIconXml("""
                                <?xml version="1.0" encoding="utf-8"?>
                                <adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android" >
                                <background android:drawable="@mipmap/ic_launcher_background"/>
                                <foreground android:drawable="@mipmap/ic_launcher_foreground"/>
                                <monochrome android:drawable="@mipmap/ic_launcher_monochrome"/>
                                </adaptive-icon>""");
                    } else {
                        q.a(wq.e() + File.separator + sc_id + File.separator + "icon.png");
                    }
                }

                onProgress(Helper.getResString(R.string.design_progress_generating_source), 2);
                kC kC = jC.d(sc_id);
                kC.b(q.resDirectoryPath + File.separator + "drawable-xhdpi");
                kC = jC.d(sc_id);
                kC.c(q.resDirectoryPath + File.separator + "raw");
                kC = jC.d(sc_id);
                kC.a(q.assetsPath + File.separator + "fonts");

                ProjectBuilder builder = new ProjectBuilder(this, activity.getApplicationContext(), q);

                var fileManager = jC.b(sc_id);
                var dataManager = jC.a(sc_id);
                var libraryManager = jC.c(sc_id);
                /* Build type of the build system (long press on it in the build sheet). Release: real AdMob ids, no
                 * logcat reader, merged DEX, no fast build. Apply Changes always builds debug. */
                String buildSystem = terminalMode ? GradleBuildMode.BUILD_SYSTEM_TERMINAL
                        : githubMode ? GradleBuildMode.BUILD_SYSTEM_GITHUB
                        : gradleMode ? GradleBuildMode.BUILD_SYSTEM_GRADLE : GradleBuildMode.BUILD_SYSTEM_SKETCHWARE;
                boolean releaseBuild = applyMode == null && GradleBuildMode.isRelease(sc_id, buildSystem);
                q.a(libraryManager, fileManager, dataManager, releaseBuild ? yq.ExportType.SIGN_APP : yq.ExportType.DEBUG_APP);
                builder.buildBuiltInLibraryInformation();
                q.b(fileManager, dataManager, libraryManager, builder.getBuiltInLibraryManager());
                q.f();
                q.e();
                /* Sketchware Arena: Compose apps get the small class that shows their @Preview functions */
                pro.sketchware.compose.ComposeSupport.updatePreviewHost(sc_id, q.javaFilesPath);

                if (terminalMode && applyMode == null) {
                    onProgress(Helper.getResString(R.string.build_system_terminal_preparing), 3);
                    builder.maybeExtractAapt2();
                    File gradleDir = GradleProjectSync.prepareForTerminal(q, builder);
                    if (!TerminalBuild.isReachableFromTerminal(gradleDir)) {
                        throw new IOException("The project folder " + gradleDir.getAbsolutePath()
                                + " is not on the shared storage, the Ubuntu terminal can't reach it."
                                + " Choose a Sketchware location on the internal storage (Settings).");
                    }
                    String command = TerminalBuild.prepare(activity.getApplicationContext(), q, gradleDir,
                            new File(activity.getCacheDir(), "aapt2"));
                    isBuildFinished = true;
                    activity.runOnUiThread(() -> {
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        activity.terminalBuildStartedAt = System.currentTimeMillis();
                        SketchwareUtil.toast(Helper.getResString(R.string.build_system_terminal_started));
                        TerminalBuild.launch(activity, command);
                    });
                    return;
                }

                if (githubMode && applyMode == null) {
                    onProgress(Helper.getResString(R.string.build_system_github_preparing), 3);
                    File gradleDir = GradleProjectSync.prepareForTerminal(q, builder);
                    if (canceled) {
                        return;
                    }
                    if (runInCloud) {
                        /* One cloud run builds the Gradle project and starts the emulator */
                        isBuildFinished = true;
                        activity.runOnUiThread(() -> {
                            if (activity.isFinishing() || activity.isDestroyed()) return;
                            activity.openGradleProjectInCloud(gradleDir);
                        });
                        return;
                    }
                    File apk = GitHubActionsBuild.build(activity.getApplicationContext(), sc_id, gradleDir,
                            new File(q.finalToInstallApkPath), new GitHubActionsBuild.Listener() {
                                @Override
                                public void onProgress(String message) {
                                    BuildTask.this.onProgress(message, 4);
                                }

                                @Override
                                public boolean isCanceled() {
                                    return canceled;
                                }
                            });
                    if (canceled) {
                        return;
                    }
                    deliverGithubApk(activity, apk);
                    return;
                }

                if (applyBuild) {
                    ApplyChanges.injectAgent(activity.getApplicationContext(), q);
                    builder.applyChangesBuild = true;
                }
                /* Sketchware Arena: debug builds can be looked at with the Layout Inspector */
                try {
                    if (releaseBuild) {
                        pro.sketchware.inspector.LayoutInspector.removeAgent(q);
                    } else {
                        pro.sketchware.inspector.LayoutInspector.injectAgent(activity.getApplicationContext(), q);
                    }
                } catch (Exception e) {
                    LogUtil.e("DesignActivity$BuildTask", "Layout Inspector agent", e);
                }
                /* Sketchware Arena: debug builds can be watched with the Profiler */
                try {
                    if (releaseBuild) {
                        pro.sketchware.profiler.AppProfiler.removeAgent(q);
                    } else {
                        pro.sketchware.profiler.AppProfiler.injectAgent(activity.getApplicationContext(), q);
                    }
                } catch (Exception e) {
                    LogUtil.e("DesignActivity$BuildTask", "Profiler agent", e);
                }
                /* Sketchware Arena: debug builds can be looked at with the Database & Network Inspector */
                try {
                    if (releaseBuild) {
                        pro.sketchware.datainspector.DataInspector.removeAgent(q);
                    } else {
                        pro.sketchware.datainspector.DataInspector.injectAgent(activity.getApplicationContext(), q);
                    }
                } catch (Exception e) {
                    LogUtil.e("DesignActivity$BuildTask", "Data Inspector agent", e);
                }

                if (gradleMode) {
                    onProgress("Syncing Gradle project", 3);
                    GradleProjectSync.prepare(q, builder);
                    if (canceled) {
                        return;
                    }
                }

                builder.maybeExtractAapt2();
                if (canceled) {
                    return;
                }

                onProgress(Helper.getResString(R.string.design_progress_extracting_builtin_libs), 3);
                BuiltInLibraries.extractCompileAssets(this);
                if (canceled) {
                    return;
                }

                /* Fast build: a normal debug build reuses the unchanged resources, classes and DEX files of the previous one */
                boolean fastBuild = !applyBuild && !gradleMode && q.N != null && q.N.isDebugBuild
                        && !"false".equals(new mod.hey.studios.build.BuildSettings(sc_id).getValue(
                        mod.hey.studios.build.BuildSettings.SETTING_INCREMENTAL_BUILD, "true"));
                builder.incrementalBuild = fastBuild;
                /* debug builds (debuggable manifest, -g, DEX debug mode) keep caches of their own */
                String resourcesSlot = applyBuild ? "res" : debug ? "res-debug" : "res-run";

                String resourcesKey = null;
                boolean resourcesReused = false;
                if (applyBuild || fastBuild) {
                    try {
                        resourcesKey = ApplyChanges.resourcesKey(builder);
                        resourcesReused = ApplyChanges.restoreResources(activity.getApplicationContext(), builder, resourcesKey,
                                resourcesSlot);
                    } catch (Exception e) {
                        LogUtil.e("DesignActivity$BuildTask", "Apply Changes: resource cache unavailable", e);
                        resourcesKey = null;
                    }
                }
                if (resourcesReused) {
                    onProgress("⚡ Resources unchanged, reusing AAPT2 output", 8);
                } else {
                    onProgress(Helper.getResString(R.string.design_progress_aapt2_running), 8);
                    builder.compileResources();
                    if (resourcesKey != null) {
                        ApplyChanges.storeResources(activity.getApplicationContext(), builder, resourcesKey, resourcesSlot);
                    }
                }
                if (canceled) {
                    return;
                }

                onProgress(Helper.getResString(R.string.design_progress_generating_view_binding), 11);
                builder.generateViewBinding();
                if (canceled) {
                    return;
                }

                if (applyBuild) {
                    /* Only the changed sources are compiled, against the classes of the previous Apply Changes build */
                    IncrementalCompiler.compile(activity.getApplicationContext(), builder, this);
                } else if (fastBuild) {
                    /* Only the changed sources (and the files using their classes) are compiled */
                    IncrementalCompiler.compile(activity.getApplicationContext(), builder, this, debug ? "javac-debug" : "javac-run");
                } else {
                    KotlinCompilerBridge.compileKotlinCodeIfPossible(this, builder);
                    if (canceled) {
                        return;
                    }

                    onProgress(Helper.getResString(R.string.design_progress_java_compiling), 13);
                    builder.compileJavaCode();
                }
                if (canceled) {
                    return;
                }

                if (applyBuild || debug || composePreview) {
                    /* Apply Changes is a quick debug deploy: no StringFog, no R8/ProGuard (and none when debugging) */
                    builder.shrinkerSkipped = true;
                } else {
                    StringfogHandler stringfogHandler = new StringfogHandler(sc_id);
                    stringfogHandler.start(this, builder);
                    if (canceled) {
                        return;
                    }

                    ProguardHandler proguardHandler = new ProguardHandler(sc_id);
                    proguardHandler.start(this, builder);
                }
                if (canceled) {
                    return;
                }

                onProgress(builder.getDxRunningText(), 17);
                boolean shrunk = !builder.shrinkerSkipped && builder.proguard != null && builder.proguard.isShrinkingEnabled();
                if (applyBuild || (fastBuild && !shrunk)) {
                    try {
                        ApplyChanges.dexIncremental(activity.getApplicationContext(), builder, this);
                    } catch (Throwable e) {
                        LogUtil.e("DesignActivity$BuildTask", "Apply Changes: incremental D8 failed, dexing everything", e);
                        builder.createDexFilesFromClasses();
                    }
                } else {
                    builder.createDexFilesFromClasses();
                }
                if (canceled) {
                    return;
                }

                if (instantPatch) {
                    onProgress("⚡ Packing the Instant Run patch", 20);
                    applyOutput = ApplyChanges.buildPatchApk(builder);
                } else {
                    onProgress(Helper.getResString(R.string.design_progress_merging_dex), 18);
                    builder.getDexFilesReady();
                    if (canceled) {
                        return;
                    }

                    onProgress(Helper.getResString(R.string.design_progress_building_apk), 19);
                    builder.buildApk();
                    if (canceled) {
                        return;
                    }

                    onProgress(Helper.getResString(R.string.design_progress_signing_apk), 20);
                    builder.signDebugApk();
                    applyOutput = new File(q.finalToInstallApkPath);
                }
                if (canceled) {
                    return;
                }

                activity.runOnUiThread(() -> AnalyticsHelper.logExportProject(activity, "debug_apk", activity.sc_id, true));
                if (gradleMode) {
                    GradleBuildLog.finish(GradleBuildLog.State.SUCCESS, "APK: " + q.finalToInstallApkPath);
                }
                activity.runOnUiThread(() -> {
                    if (activity.isFinishing() || activity.isDestroyed()) return;
                    activity.onBuildSucceeded(aiFixCheck);
                    if (applyMode == null && activity.cloudTestsToRun == null && !composePreview) {
                        // Sketchware Arena: the recorded UI tests after every build (when enabled), on several API levels
                        pro.sketchware.tests.MultiApiTests.runAfterBuild(activity, activity.sc_id, q.packageName,
                                new File(q.finalToInstallApkPath));
                    }
                    if (applyMode != null && fullApkInstall) {
                        activity.installBuiltApk(null);
                    } else if (applyMode != null) {
                        activity.deliverAppliedChanges(applyMode, runTarget, applyOutput);
                    } else if (runInCloud) {
                        activity.openBuiltApkInCloud();
                    } else if (runInEmulator) {
                        activity.openBuiltApkInEmulator();
                    } else if (debug && autoDebug) {
                        RemoteDeviceTarget localRun = runTarget;
                        activity.startDebugSession(runTarget != null ? runTarget : autoDebugTarget, new File(q.finalToInstallApkPath),
                                false, () -> {
                                    if (!activity.isFinishing() && !activity.isDestroyed()) activity.installBuiltApk(localRun);
                                });
                    } else if (debug) {
                        activity.startDebugSession(runTarget, new File(q.finalToInstallApkPath));
                    } else if (composePreview) {
                        activity.openComposePreview(true);
                    } else {
                        activity.installBuiltApk(runTarget);
                    }
                });
                isBuildFinished = true;
            } catch (MissingFileException e) {
                activity.runOnUiThread(() -> AnalyticsHelper.logExportProject(activity, "debug_apk", activity.sc_id, false));
                isBuildFinished = true;
                if (gradleMode) {
                    GradleBuildLog.finish(GradleBuildLog.State.FAILED, "Missing " + e.getMissingFile().getAbsolutePath());
                }
                activity.runOnUiThread(() -> {
                    boolean isMissingDirectory = e.isMissingDirectory();

                    MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(activity);
                    if (isMissingDirectory) {
                        dialog.setTitle(R.string.title_missing_directory_detected);
                        dialog.setMessage(Helper.getResString(R.string.design_missing_directory_message, e.getMissingFile().getAbsolutePath()));
                        dialog.setNeutralButton(R.string.common_word_create, (v, which) -> {
                            v.dismiss();
                            if (!e.getMissingFile().mkdirs()) {
                                SketchwareUtil.toastError(Helper.getResString(R.string.design_failed_to_create_directories));
                            }
                        });
                    } else {
                        dialog.setTitle(R.string.title_missing_file_detected);
                        dialog.setMessage(Helper.getResString(R.string.design_missing_file_message, e.getMissingFile().getAbsolutePath()));
                    }
                    dialog.setPositiveButton(R.string.common_word_dismiss, null);
                    if (!aiFixCheck && !activity.isFinishing() && !activity.isDestroyed()) dialog.show();
                });
                // Sketchware Arena: AI Fix used to wait forever here (no log, no next attempt)
                activity.saveCompileLog((e.isMissingDirectory() ? "Missing directory: " : "Missing file: ")
                        + e.getMissingFile().getAbsolutePath() + "\n" + Log.getStackTraceString(e), gradleMode);
                if (aiFixCheck) activity.runOnUiThread(() -> activity.onBuildFailed(true));
            } catch (GitHubActionsBuild.BuildFailedException e) {
                isBuildFinished = true;
                if (!activity.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                    pro.sketchware.activities.github.GitHubBuildNotifier.failed(activity.getApplicationContext(),
                            activity.q.applicationName, activity.getIntent());
                }
                activity.saveCompileLog(e.getMessage());
                activity.runOnUiThread(() -> activity.onBuildFailed(aiFixCheck));
            } catch (java.util.concurrent.CancellationException e) {
                isBuildFinished = true;
            } catch (zy zy) {
                activity.runOnUiThread(() -> AnalyticsHelper.logExportProject(activity, "debug_apk", activity.sc_id, false));
                isBuildFinished = true;
                if (gradleMode) {
                    GradleBuildLog.finish(GradleBuildLog.State.FAILED, zy.getMessage());
                }
                activity.saveCompileLog(zy.getMessage(), gradleMode);
                activity.runOnUiThread(() -> activity.onBuildFailed(aiFixCheck));
            } catch (Throwable tr) {
                activity.runOnUiThread(() -> AnalyticsHelper.logExportProject(activity, "debug_apk", activity.sc_id, false));
                isBuildFinished = true;
                LogUtil.e("DesignActivity$BuildTask", "Failed to build project", tr);
                if (gradleMode) {
                    GradleBuildLog.finish(GradleBuildLog.State.FAILED, Log.getStackTraceString(tr));
                }
                activity.saveCompileLog(Log.getStackTraceString(tr), gradleMode);
                activity.runOnUiThread(() -> activity.onBuildFailed(aiFixCheck));
            } finally {
                activity.runOnUiThread(this::onPostExecute);
            }
        }

        @Override
        public void onProgress(String progress, int step) {
            if (prebuild) return; // background build: silent
            int totalSteps = 20;
            if (gradleMode) {
                GradleBuildLog.append(step > 0 ? "[" + step + "/" + totalSteps + "] " + progress : progress);
            }

            DesignActivity activity = getActivity();
            if (activity == null) return;

            activity.runOnUiThread(() -> {
                progressBar.setIndeterminate(step == -1);
                if (!canceled) {
                    updateNotification(progress + " (" + step + " / " + totalSteps + ")");
                }
                progressText.setText(progress);
                var progressInt = (step * 100) / totalSteps;
                progressBar.setProgress(progressInt, true);
                Log.d("DesignActivity$BuildTask", step + " / " + totalSteps);
            });

            fProgress.updateProgress(step);
        }

        private void onPostExecute() {
            if (gradleMode) {
                GradleBuildLog.finish(canceled ? GradleBuildLog.State.CANCELED : GradleBuildLog.State.FAILED, null);
            }
            DesignActivity activity = getActivity();
            if (activity == null) return;
            fProgress.stop();
            activity.runOnUiThread(() -> {
                if (!activity.isDestroyed()) {
                    if (isShowingNotification) {
                        notificationManager.cancel(notificationId);
                        isShowingNotification = false;
                    }
                    updateRunButton(false);
                    activity.updateBottomMenu();
                    activity.updateRunBadge();
                    activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                }
            });
        }

        public void cancelBuild() {
            canceled = true;
            onProgress(Helper.getResString(R.string.design_progress_canceling_build), -1);
            if (isShowingNotification) {
                notificationManager.cancel(notificationId);
                isShowingNotification = false;
            }
            DesignActivity activity = getActivity();
            if (activity != null) {
                activity.runOnUiThread(() -> {
                    activity.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    btnRun.setEnabled(false);
                });
            }
            fProgress.stop();
        }

        private void maybeShowNotification() {
            DesignActivity activity = getActivity();
            if (activity == null) return;

            if (!isShowingNotification) {
                createNotificationChannelIfNeeded();

                NotificationCompat.Builder builder = new NotificationCompat.Builder(activity, CHANNEL_ID)
                        .setSmallIcon(R.drawable.ic_mtrl_code)
                        .setContentTitle(Helper.getResString(R.string.design_building_project))
                        .setContentText(Helper.getResString(R.string.design_starting_build))
                        .setOngoing(true)
                        .setProgress(0, 0, true)
                        .addAction(R.drawable.ic_cancel_white_96dp, Helper.getResString(R.string.design_cancel_build), getCancelPendingIntent());

                notificationManager.notify(notificationId, builder.build());
                isShowingNotification = true;
            }
        }

        private void updateNotification(String progress) {
            DesignActivity activity = getActivity();
            if (activity == null) return;

            NotificationCompat.Builder builder = new NotificationCompat.Builder(activity, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_mtrl_code)
                    .setContentTitle(Helper.getResString(R.string.design_building_project))
                    .setContentText(progress)
                    .setOngoing(true)
                    .setProgress(0, 0, true)
                    .addAction(R.drawable.ic_cancel_white_96dp, Helper.getResString(R.string.design_cancel_build), getCancelPendingIntent());

            notificationManager.notify(notificationId, builder.build());
        }

        private PendingIntent getCancelPendingIntent() {
            DesignActivity activity = getActivity();
            if (activity == null) return null;

            Intent cancelIntent = new Intent(BuildTask.ACTION_CANCEL_BUILD);
            return PendingIntent.getBroadcast(activity, 0, cancelIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        }

        private void createNotificationChannelIfNeeded() {
            DesignActivity activity = getActivity();
            if (activity == null) return;

            CharSequence name = Helper.getResString(R.string.design_build_notifications);
            String description = Helper.getResString(R.string.design_build_notifications_description);
            int importance = NotificationManager.IMPORTANCE_LOW;
            NotificationChannel channel = new NotificationChannel(CHANNEL_ID, name, importance);
            channel.setDescription(description);
            notificationManager.createNotificationChannel(channel);
        }

        private void updateRunButton(boolean isRunning) {
            var context = getActivity();
            btnRun.setEnabled(true);
            btnRun.setBackgroundTintList(ColorStateList.valueOf(ThemeUtils.getColor(context, isRunning ? R.attr.colorErrorContainer : R.attr.colorPrimary)));
            btnRun.setIcon(ContextCompat.getDrawable(context, isRunning ? R.drawable.ic_mtrl_stop : R.drawable.ic_mtrl_run));
            btnRun.setIconTint(ColorStateList.valueOf(ThemeUtils.getColor(context, isRunning ? R.attr.colorOnErrorContainer : R.attr.colorSurfaceContainerLowest)));
            btnRun.setTextColor(ColorStateList.valueOf(ThemeUtils.getColor(context, isRunning ? R.attr.colorOnErrorContainer : R.attr.colorSurfaceContainerLowest)));
            btnRun.setText(isRunning ? R.string.design_stop : R.string.common_word_run);
            btnOptions.setEnabled(!isRunning);
            progressContainer.setVisibility(isRunning ? View.VISIBLE : View.GONE);
        }
    }

    private static class ProjectLoader extends BaseTask {
        private final Bundle savedInstanceState;
        private final ExecutorService executorService = Executors.newSingleThreadExecutor();

        public ProjectLoader(DesignActivity activity, Bundle savedInstanceState) {
            super(activity);
            this.savedInstanceState = savedInstanceState;
        }

        public void execute() {
            getActivity().k();
            executorService.execute(this::doInBackground);
        }

        private void doInBackground() {
            DesignActivity activity = getActivity();
            if (activity != null) {
                activity.loadProject(savedInstanceState != null);
                activity.runOnUiThread(() -> {
                    activity.updateBottomMenu();
                    activity.refresh();
                    activity.h();
                    if (savedInstanceState == null) {
                        activity.checkForUnsavedProjectData();
                    }
                    activity.projectLoaded = true;
                    activity.maybeOpenPendingBlock();
                    activity.maybeStartAiBuilder();
                });
            }
        }
    }

    private static class DiscardChangesProjectCloser extends BaseTask {
        private final ExecutorService executorService = Executors.newSingleThreadExecutor();

        public DiscardChangesProjectCloser(DesignActivity activity) {
            super(activity);
        }

        public void execute() {
            getActivity().k();
            executorService.execute(this::doInBackground);
        }

        private void doInBackground() {
            DesignActivity activity = getActivity();
            if (activity != null) {
                var sc_id = DesignActivity.sc_id;
                awaitResourceSnapshot();
                pro.sketchware.project.ResourceSnapshot.restore(sc_id, jC.d(sc_id));
                activity.runOnUiThread(() -> {
                    activity.h();
                    activity.finish();
                });
            }
        }
    }

    private static class ProjectSaver extends BaseTask {
        private final ExecutorService executorService = Executors.newSingleThreadExecutor();

        public ProjectSaver(DesignActivity activity) {
            super(activity);
        }

        public void execute() {
            getActivity().k();
            executorService.execute(this::doInBackground);
        }

        private void doInBackground() {
            DesignActivity activity = getActivity();
            if (activity != null) {
                var sc_id = DesignActivity.sc_id;
                jC.d(sc_id).a();
                jC.b(sc_id).m();
                jC.a(sc_id).j();
                jC.d(sc_id).x();
                activity.saveVersionCodeInformationToProject();
                // Sketchware Arena: files of the custom blocks the project uses (their libraries: on building)
                String attached = pro.sketchware.activities.blocksmanager.BlockAttachments.apply(
                        activity.getApplicationContext(), sc_id, false, null);
                if (!attached.isEmpty()) activity.runOnUiThread(() -> SketchwareUtil.toast(attached));
                takeResourceSnapshot();
                pro.sketchware.backup.DriveBackup.onProjectSaved(activity.getApplicationContext(), sc_id);
                pro.sketchware.history.ProjectHistory.onProjectSaved(activity.getApplicationContext(), sc_id);
                activity.runOnUiThread(() -> {
                    bB.a(activity.getApplicationContext(), Helper.getResString(R.string.common_message_complete_save), bB.TOAST_NORMAL).show();
                    activity.h();
                    activity.hotReloadAfterSave();
                    Runnable then = activity.afterSave;
                    activity.afterSave = null;
                    if (then != null) then.run();
                });
            }
        }
    }

    private static class SaveChangesProjectCloser extends BaseTask {
        private final ExecutorService executorService = Executors.newSingleThreadExecutor();

        public SaveChangesProjectCloser(DesignActivity activity) {
            super(activity);
        }

        public void execute() {
            getActivity().k();
            executorService.execute(this::doInBackground);
        }

        private void doInBackground() {
            DesignActivity activity = getActivity();
            if (activity != null) {
                var sc_id = DesignActivity.sc_id;
                jC.d(sc_id).a();
                jC.b(sc_id).m();
                jC.a(sc_id).j();
                jC.d(sc_id).x();
                jC.c(sc_id).l();
                // the copy is kept: opening the project again then only copies what changed
                awaitResourceSnapshot();
                activity.saveVersionCodeInformationToProject();
                pro.sketchware.backup.DriveBackup.onProjectSaved(activity.getApplicationContext(), sc_id);
                pro.sketchware.history.ProjectHistory.onProjectSaved(activity.getApplicationContext(), sc_id);
                activity.runOnUiThread(() -> {
                    bB.a(activity.getApplicationContext(), Helper.getResString(R.string.common_message_complete_save), bB.TOAST_NORMAL).show();
                    activity.h();
                    activity.finish();
                });
            }
        }
    }

    private static class UnsavedChangesSaver extends BaseTask {
        private final ExecutorService executorService = Executors.newSingleThreadExecutor();

        public UnsavedChangesSaver(DesignActivity activity) {
            super(activity);
        }

        public void execute() {
            executorService.execute(this::doInBackground);
        }

        private void doInBackground() {
            DesignActivity activity = getActivity();
            if (activity != null) {
                eC ecInstance = jC.a(sc_id);
                synchronized (ecInstance) {
                    ecInstance.k();
                }
            }
        }
    }

    private class ViewPagerAdapter extends FragmentPagerAdapter {
        private final String[] labels;

        public ViewPagerAdapter(FragmentManager fragmentManager) {
            super(fragmentManager);
            labels = new String[]{
                    Helper.getResString(R.string.common_word_view),
                    Helper.getResString(R.string.property_group_event),
                    Helper.getResString(R.string.common_word_component)};
        }

        @Override
        public int getCount() {
            return 3;
        }

        @Override
        public CharSequence getPageTitle(int position) {
            return labels[position];
        }

        @Override
        @NonNull
        public Object instantiateItem(@NonNull ViewGroup container, int position) {
            Fragment fragment = (Fragment) super.instantiateItem(container, position);
            if (position == 0) {
                viewTabAdapter = (ViewEditorFragment) fragment;
            } else if (position == 1) {
                eventTabAdapter = (rs) fragment;
            } else {
                componentTabAdapter = (br) fragment;
            }

            return fragment;
        }

        @Override
        @NonNull
        public Fragment getItem(int position) {
            if (position == 0) {
                return new ViewEditorFragment();
            } else {
                return position == 1 ? new rs() : new br();
            }
        }
    }
}
