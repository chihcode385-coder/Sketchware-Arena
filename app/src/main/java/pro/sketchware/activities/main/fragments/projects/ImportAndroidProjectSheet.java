package pro.sketchware.activities.main.fragments.projects;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import dev.pranav.filepicker.SelectionMode;
import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetImportAndroidProjectBinding;
import pro.sketchware.importer.AndroidProjectImporter;
import pro.sketchware.importer.ImportReviewUi;
import pro.sketchware.importer.ProjectSourceUpdate;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import pro.sketchware.importer.AndroidProjectScanner;
import pro.sketchware.importer.FlutterProjectImporter;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Bottom sheet that imports an Android Studio (Gradle / Eclipse) project into Sketchware:
 * <ol>
 *     <li>the user picks a project folder or a zipped project,</li>
 *     <li>the project is scanned and a configuration (name, app name, package, options) is shown together
 *     with a live configuration/build log,</li>
 *     <li>pressing Import converts layouts to Design views, Java to blocks/events/components/more blocks
 *     and copies everything else as custom files, on a background thread.</li>
 * </ol>
 */
public class ImportAndroidProjectSheet {

    public interface OnImported {
        void onImported(@NonNull String scId);
    }

    private static final Pattern PROJECT_NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,39}");
    private static final Pattern PACKAGE_NAME = Pattern.compile("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+");
    private static final int MAX_LOG_CHARS = 120_000;

    private enum State {IDLE, SCANNING, READY, IMPORTING, DONE, FAILED}

    private final FragmentActivity activity;
    private final FragmentManager fragmentManager;
    private final Context context;
    private final String folderId;
    private final OnImported onImported;
    private final BottomSheetDialog dialog;
    private final BottomSheetImportAndroidProjectBinding binding;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final StringBuilder log = new StringBuilder();

    private State state = State.IDLE;
    @Nullable
    private AndroidProjectScanner.ProjectInfo projectInfo;
    /** A Flutter project (pubspec.yaml + lib/) was picked: imported as is. */
    @Nullable
    private FlutterProjectImporter.Info flutterInfo;
    @Nullable
    private File extractedDir;
    @Nullable
    private String importedScId;
    private volatile boolean dismissed;
    @Nullable private Runnable sourceCleanup;

    public ImportAndroidProjectSheet(@NonNull Fragment fragment, @NonNull String folderId,
                                     @NonNull String locationText, @NonNull OnImported onImported) {
        this(fragment.requireActivity(), fragment.getChildFragmentManager(), folderId, locationText, onImported);
    }

    /** Usable from any activity (e.g. the GitHub screens). */
    public ImportAndroidProjectSheet(@NonNull FragmentActivity activity, @NonNull FragmentManager fragmentManager,
                                     @NonNull String folderId, @NonNull String locationText,
                                     @NonNull OnImported onImported) {
        this.activity = activity;
        this.fragmentManager = fragmentManager;
        this.context = activity;
        this.folderId = folderId;
        this.onImported = onImported;

        dialog = new BottomSheetDialog(activity);
        binding = BottomSheetImportAndroidProjectBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());
        dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        dialog.getBehavior().setSkipCollapsed(true);
        dialog.setCanceledOnTouchOutside(false);

        binding.location.setText(locationText);
        binding.status.setText(R.string.import_android_status_waiting);
        binding.progress.setProgress(0);

        binding.pickFolder.setOnClickListener(v -> pickSource(true));
        binding.pickZip.setOnClickListener(v -> pickSource(false));
        binding.startImport.setOnClickListener(v -> onPrimaryClicked());
        binding.cancel.setOnClickListener(v -> {
            if (state == State.IMPORTING) {
                SketchwareUtil.toast(context.getString(R.string.import_android_running));
                return;
            }
            dialog.dismiss();
        });
        binding.copyLog.setOnClickListener(v -> copyLog());
        dialog.findViewById(R.id.import_project_report).setOnClickListener(v -> {
            if (importedScId != null) ImportReviewUi.savedReport(activity, importedScId, null);
        });
        binding.languageGroup.addOnButtonCheckedListener((group, checkedId, isChecked) -> {
            if (isChecked) {
                binding.languageNote.setVisibility(checkedId == R.id.language_flutter ? View.VISIBLE : View.GONE);
                updateBuildWithVisibility(binding.keepOriginal.getVisibility() == View.VISIBLE);
            }
        });
        binding.keepOriginal.setOnCheckedChangeListener((b, checked) ->
                updateBuildWithVisibility(binding.keepOriginal.getVisibility() == View.VISIBLE));

        dialog.setOnDismissListener(d -> {
            if (dismissed) return;
            dismissed = true;
            // Cleanup of the temporary ZIP extraction directory happens after the running task (if any)
            executor.execute(() -> {
                try { deleteExtractedDir(); }
                finally { if (sourceCleanup != null) sourceCleanup.run(); }
            });
            executor.shutdown();
        });

        appendLog("Sketchware Arena - Android project importer");
        appendLog("Pick an Android Studio project folder (or a .zip of it) to start.");
    }

    public void show() {
        dialog.show();
    }

    /** Shows the sheet and starts scanning an already available project folder or .zip (e.g. downloaded from GitHub). */
    public void showWithSource(@NonNull File source) {
        showWithSource(source, null);
    }

    /** Optional source ownership: cleanup runs off the UI thread, after dismissal AND the last source read. */
    public void showWithSource(@NonNull File source, @Nullable Runnable cleanup) {
        sourceCleanup = cleanup;
        dialog.show();
        onSourcePicked(source, source.isFile());
    }

    /** Host destruction releases windows immediately; queued source cleanup waits for any active import task. */
    public void dismiss() { dialog.dismiss(); }

    // ------------------------------------------------------------------ source picking

    private void pickSource(boolean folder) {
        if (state == State.SCANNING || state == State.IMPORTING) return;
        FilePickerOptions options = new FilePickerOptions();
        if (folder) {
            options.setSelectionMode(SelectionMode.FOLDER);
            options.setTitle(context.getString(R.string.import_android_pick_folder_title));
        } else {
            options.setSelectionMode(SelectionMode.FILE);
            options.setExtensions(new String[]{"zip"});
            options.setTitle(context.getString(R.string.import_android_pick_zip_title));
        }
        FilePickerCallback callback = new FilePickerCallback() {
            @Override
            public void onFileSelected(@NonNull File file) {
                onSourcePicked(file, !folder);
            }

            @Override
            public void onFilesSelected(@NonNull List<? extends File> files) {
                if (!files.isEmpty()) onFileSelected(files.get(0));
            }
        };
        new FilePickerDialogFragment(options, callback).show(fragmentManager, "import_android_picker");
    }

    private void onSourcePicked(File source, boolean isZip) {
        projectInfo = null;
        flutterInfo = null;
        importedScId = null;
        dialog.findViewById(R.id.import_project_report).setVisibility(View.GONE);
        binding.sourcePath.setVisibility(View.VISIBLE);
        binding.sourcePath.setText(source.getAbsolutePath());
        binding.configContainer.setVisibility(View.GONE);
        log.setLength(0);
        binding.logText.setText("");
        setState(State.SCANNING, isZip ? R.string.import_android_status_extracting : R.string.import_android_status_scanning);
        binding.progress.setIndeterminate(true);

        executor.execute(() -> {
            try {
                File root = source;
                if (isZip) {
                    deleteExtractedDir();
                    File importCache = new File(context.getCacheDir(), "android_import");
                    java.nio.file.Files.createDirectories(importCache.toPath());
                    File out = java.nio.file.Files.createTempDirectory(importCache.toPath(), "project-").toFile();
                    postLog("> Extracting " + source.getName() + " ...");
                    extractedDir = out; // Also clean a partially failed extraction when the sheet closes.
                    int count = unzip(source, out);
                    postLog("  " + count + " files extracted");
                    root = out;
                }
                postLog("> Scanning " + root.getAbsolutePath());
                File flutterRoot = FlutterProjectImporter.findRoot(root);
                if (flutterRoot != null) {
                    postLog("pubspec.yaml found: Flutter project " + flutterRoot.getAbsolutePath());
                    FlutterProjectImporter.Info flutter = FlutterProjectImporter.scan(flutterRoot);
                    main.post(() -> onFlutterScanned(flutter));
                    return;
                }
                AndroidProjectScanner.ProjectInfo info = new AndroidProjectScanner(this::postLog).scan(root);
                main.post(() -> onScanned(info));
            } catch (Throwable t) {
                postLog("! " + describe(t));
                main.post(() -> {
                    binding.progress.setIndeterminate(false);
                    binding.progress.setProgress(0);
                    setState(State.FAILED, R.string.import_android_status_failed);
                });
            }
        });
    }

    private void onScanned(AndroidProjectScanner.ProjectInfo info) {
        if (dismissed) return;
        projectInfo = info;
        binding.progress.setIndeterminate(false);
        binding.progress.setProgress(0);

        int kotlin = 0;
        for (AndroidProjectScanner.ActivityInfo a : info.activities) if (a.isKotlin()) kotlin++;
        appendLog("");
        appendLog("Package:      " + info.codePackage());
        appendLog("Application:  " + info.finalApplicationId());
        appendLog("App name:     " + info.appLabel);
        appendLog("Version:      " + info.versionName + " (" + info.versionCode + ")");
        appendLog("SDK:          min " + info.minSdk + ", target " + info.targetSdk);
        appendLog("Activities:   " + info.activities.size() + (kotlin > 0 ? " (" + kotlin + " Kotlin)" : ""));
        for (AndroidProjectScanner.ActivityInfo a : info.activities) {
            appendLog("  - " + a.className + (a.launcher ? "  [launcher]" : ""));
        }
        appendLog("Layouts:      " + info.layouts.size());
        appendLog("Source files: " + info.sourceFiles.size());
        appendLog("Permissions:  " + info.permissions.size());
        appendLog("Dependencies: " + info.dependencies.size());
        for (String dep : info.dependencies) appendLog("  - " + dep);
        if (kotlin > 0) appendLog("Kotlin activities: the project is imported as a Kotlin project (Auto language).");
        if (!info.dependencies.isEmpty()) {
            appendLog("Dependencies are downloaded and enabled as local libraries (Library Manager).");
        }
        try {
            java.util.Map<String, File> includes = pro.sketchware.modules.AndroidModules.settingsIncludes(info.projectRoot);
            String app = info.moduleDir.getCanonicalPath();
            int modules = 0;
            for (java.util.Map.Entry<String, File> e : includes.entrySet()) {
                if (e.getValue().isDirectory() && !e.getValue().getCanonicalPath().equals(app)) {
                    if (modules == 0) appendLog("Gradle modules (kept, Design drawer → Android modules):");
                    appendLog("  - " + e.getKey());
                    modules++;
                }
            }
        } catch (Exception ignored) {
        }
        appendLog("");
        appendLog("Review the configuration, then press Import.");

        binding.summary.setText(context.getString(R.string.import_android_summary,
                info.activities.size(), info.layouts.size(), info.sourceFiles.size(), info.dependencies.size()));
        String appName = TextUtils.isEmpty(info.appLabel) ? "Imported App" : info.appLabel;
        binding.projectName.setText(AndroidProjectImporter.toProjectName(appName));
        binding.appName.setText(appName);
        binding.packageName.setText(info.finalApplicationId());
        binding.projectNameLayout.setError(null);
        binding.packageNameLayout.setError(null);
        setAndroidOptionsVisible(true);
        binding.configContainer.setVisibility(View.VISIBLE);
        setInputsEnabled(true);
        setState(State.READY, R.string.import_android_status_ready);
    }

    private void onFlutterScanned(FlutterProjectImporter.Info info) {
        if (dismissed) return;
        flutterInfo = info;
        binding.progress.setIndeterminate(false);
        binding.progress.setProgress(0);
        appendLog("");
        appendLog("Flutter project: " + info.name);
        if (!info.description.isEmpty()) appendLog("Description:  " + info.description);
        appendLog("Version:      " + info.versionName + " (" + info.versionCode + ")");
        appendLog("Dart files:   " + info.dartFiles);
        appendLog("Android:      " + (info.hasAndroid ? "android/ folder (" + info.packageName + ")" : "none, added by flutter create"));
        appendLog("");
        appendLog("The project is imported as is: its Dart code, pubspec.yaml and assets are kept and edited in the"
                + " file browser (Design drawer → File Manager → Flutter project). Build it with Terminal (Flutter)"
                + " or GitHub Actions.");
        appendLog("Review the configuration, then press Import.");

        binding.summary.setText(context.getString(R.string.import_flutter_summary, info.dartFiles,
                context.getString(info.hasAndroid ? R.string.import_flutter_with_android : R.string.import_flutter_without_android)));
        String appName = !info.appLabel.isEmpty() ? info.appLabel : FlutterProjectImporter.prettyName(info.name);
        binding.projectName.setText(AndroidProjectImporter.toProjectName(appName));
        binding.appName.setText(appName);
        binding.packageName.setText(!info.packageName.isEmpty() ? info.packageName
                : "com.my." + (info.name.isEmpty() ? "flutterapp" : info.name.replaceAll("[^a-z0-9_]", "")));
        binding.projectNameLayout.setError(null);
        binding.packageNameLayout.setError(null);
        setAndroidOptionsVisible(false);
        binding.configContainer.setVisibility(View.VISIBLE);
        setInputsEnabled(true);
        setState(State.READY, R.string.import_android_status_ready);
    }

    /** Language and conversion options only apply to Android projects. */
    private void setAndroidOptionsVisible(boolean visible) {
        int v = visible ? View.VISIBLE : View.GONE;
        binding.languageLabel.setVisibility(v);
        binding.languageGroup.setVisibility(v);
        binding.languageNote.setVisibility(visible && binding.languageGroup.getCheckedButtonId() == R.id.language_flutter
                ? View.VISIBLE : View.GONE);
        binding.convertBlocks.setVisibility(v);
        binding.copyResources.setVisibility(v);
        binding.keepOriginal.setVisibility(v);
        updateBuildWithVisibility(visible);
    }

    /** "Build with" only matters when the original project is kept (and the project isn't converted to Flutter). */
    private void updateBuildWithVisibility(boolean androidOptionsVisible) {
        boolean show = androidOptionsVisible && binding.keepOriginal.isChecked()
                && binding.languageGroup.getCheckedButtonId() != R.id.language_flutter;
        int v = show ? View.VISIBLE : View.GONE;
        binding.buildWithLabel.setVisibility(v);
        binding.buildWithGroup.setVisibility(v);
        binding.buildWithNote.setVisibility(v);
    }

    @Nullable
    private String selectedLanguage() {
        int id = binding.languageGroup.getCheckedButtonId();
        if (id == R.id.language_java) return ProjectLanguage.JAVA;
        if (id == R.id.language_kotlin) return ProjectLanguage.KOTLIN;
        if (id == R.id.language_flutter) return ProjectLanguage.FLUTTER;
        return null;
    }

    // ------------------------------------------------------------------ import

    private void onPrimaryClicked() {
        if (state == State.DONE) {
            dialog.dismiss();
            return;
        }
        if (state != State.READY || (projectInfo == null && flutterInfo == null)) return;

        String projectName = text(binding.projectName.getText());
        String appName = text(binding.appName.getText());
        String packageName = text(binding.packageName.getText());

        boolean valid = true;
        if (!PROJECT_NAME.matcher(projectName).matches()) {
            binding.projectNameLayout.setError(context.getString(R.string.import_android_invalid_name));
            valid = false;
        } else {
            binding.projectNameLayout.setError(null);
        }
        if (!PACKAGE_NAME.matcher(packageName).matches()) {
            binding.packageNameLayout.setError(context.getString(R.string.import_android_invalid_package));
            valid = false;
        } else {
            binding.packageNameLayout.setError(null);
        }
        if (!valid) return;

        AndroidProjectImporter.Options options = new AndroidProjectImporter.Options();
        options.projectName = projectName;
        options.appName = appName.isEmpty() ? projectName : appName;
        options.packageName = packageName;
        options.convertBlocks = binding.convertBlocks.isChecked();
        options.copyResources = binding.copyResources.isChecked();
        options.folderId = folderId;
        options.language = selectedLanguage();
        options.keepOriginal = binding.keepOriginal.isChecked() && !ProjectLanguage.FLUTTER.equals(options.language);
        options.buildWithGradle = options.keepOriginal && binding.buildWithGroup.getCheckedButtonId() == R.id.build_with_gradle;
        if (flutterInfo != null) {
            startFlutterImport(flutterInfo, options);
            return;
        }

        AndroidProjectScanner.ProjectInfo info = projectInfo;
        new MaterialAlertDialogBuilder(activity).setTitle(R.string.import_review_title)
                .setItems(new String[]{context.getString(R.string.import_review_new), context.getString(R.string.import_review_existing)}, (d, which) -> {
                    if (which == 0) prepareNewImport(info, options);
                    else {
                        setInputsEnabled(false); setState(State.IMPORTING, 0);
                        ProjectSourceUpdate.choose(activity, info, options.convertBlocks, () -> {
                            if (!dismissed) { setInputsEnabled(true); setState(State.READY, R.string.import_android_status_waiting); }
                        });
                    }
                }).setNegativeButton(R.string.common_word_cancel, null).show();
    }

    private AndroidProjectImporter newImporter() {
        return new AndroidProjectImporter(context, new AndroidProjectImporter.Listener() {
                @Override
                public void onLog(String message) {
                    postLog(message);
                }

                @Override
                public void onWarning(String message) {
                    postLog("! " + message);
                }

                @Override
                public void onProgress(int percent, String step) {
                    main.post(() -> {
                        if (dismissed) return;
                        binding.progress.setProgressCompat(percent, true);
                        binding.status.setText(context.getString(R.string.import_android_status_importing, percent));
                    });
                }
            });
    }

    private void prepareNewImport(AndroidProjectScanner.ProjectInfo info, AndroidProjectImporter.Options options) {
        setInputsEnabled(false); setState(State.IMPORTING, 0);
        binding.status.setText(R.string.import_review_busy);
        AndroidProjectImporter importer = newImporter();
        executor.execute(() -> {
            try {
                java.util.List<ImportReviewUi.ReportScreen> preview = importer.preview(info, options);
                main.post(() -> {
                    if (dismissed) return;
                    boolean[] started = {false};
                    ImportReviewUi.inventory(activity, null, preview, () -> {
                        started[0] = true;
                        startPreparedImport(info, options, importer);
                    }).setOnDismissListener(d -> {
                        if (!started[0] && !dismissed) { setInputsEnabled(true); setState(State.READY, R.string.import_android_status_waiting); }
                    });
                });
            } catch (Exception error) {
                postLog("! Preview failed, nothing created: " + describe(error));
                main.post(() -> { if (!dismissed) { setInputsEnabled(true); setState(State.READY, R.string.import_android_status_failed); } });
            }
        });
    }

    private void startPreparedImport(AndroidProjectScanner.ProjectInfo info, AndroidProjectImporter.Options options, AndroidProjectImporter importer) {
        setInputsEnabled(false);
        setState(State.IMPORTING, 0);
        binding.status.setText(context.getString(R.string.import_android_status_importing, 0));
        appendLog("");
        appendLog("> Importing as \"" + options.projectName + "\" (" + options.packageName + ")");

        executor.execute(() -> {
            long start = System.currentTimeMillis();
            try {
                AndroidProjectImporter.Report report = importer.run(info, options);
                long took = System.currentTimeMillis() - start;
                main.post(() -> onImportFinished(report, options.projectName, took));
            } catch (Throwable t) {
                postLog("! Import failed: " + describe(t));
                main.post(() -> {
                    if (dismissed) return;
                    setInputsEnabled(true);
                    setState(State.READY, R.string.import_android_status_failed);
                    binding.status.setText(R.string.import_android_status_failed);
                });
            }
        });
    }

    private void startFlutterImport(FlutterProjectImporter.Info info, AndroidProjectImporter.Options options) {
        setInputsEnabled(false);
        setState(State.IMPORTING, 0);
        binding.status.setText(context.getString(R.string.import_android_status_importing, 0));
        appendLog("");
        appendLog("> Importing the Flutter project as \"" + options.projectName + "\" (" + options.packageName + ")");
        executor.execute(() -> {
            long start = System.currentTimeMillis();
            FlutterProjectImporter importer = new FlutterProjectImporter(context, new AndroidProjectImporter.Listener() {
                @Override
                public void onLog(String message) {
                    postLog(message);
                }

                @Override
                public void onWarning(String message) {
                    postLog("! " + message);
                }

                @Override
                public void onProgress(int percent, String step) {
                    main.post(() -> {
                        if (dismissed) return;
                        binding.progress.setProgressCompat(percent, true);
                        binding.status.setText(context.getString(R.string.import_android_status_importing, percent));
                    });
                }
            });
            try {
                FlutterProjectImporter.Report report = importer.run(info, options);
                long took = System.currentTimeMillis() - start;
                main.post(() -> {
                    importedScId = report.scId;
                    if (report.scId != null) onImported.onImported(report.scId);
                    if (dismissed) return;
                    appendLog("");
                    appendLog("==================== IMPORT SUMMARY ====================");
                    appendLog("Project id:   #" + report.scId + " (Flutter)");
                    appendLog("Files:        " + report.files);
                    appendLog("Dart files:   " + report.dartFiles);
                    appendLog(String.format(Locale.US, "Finished in %.1fs", took / 1000f));
                    appendLog("========================================================");
                    binding.progress.setProgressCompat(100, true);
                    setState(State.DONE, R.string.import_android_status_done);
                    binding.startImport.setText(R.string.import_android_done);
                    binding.startImport.setEnabled(true);
                    binding.cancel.setVisibility(View.GONE);
                    binding.pickFolder.setEnabled(true);
                    binding.pickZip.setEnabled(true);
                });
            } catch (Throwable t) {
                postLog("! Import failed: " + describe(t));
                main.post(() -> {
                    if (dismissed) return;
                    setInputsEnabled(true);
                    setState(State.READY, R.string.import_android_status_failed);
                    binding.status.setText(R.string.import_android_status_failed);
                });
            }
        });
    }

    private void onImportFinished(AndroidProjectImporter.Report report, String projectName, long tookMs) {
        importedScId = report.scId;
        // Refresh the list even if the sheet was closed meanwhile
        if (report.scId != null) onImported.onImported(report.scId);
        if (dismissed) return;

        appendLog("");
        appendLog("==================== BUILD SUMMARY ====================");
        appendLog("Project id:        #" + report.scId);
        appendLog("Screens:           " + report.activities);
        appendLog("Custom views:      " + report.customViews);
        appendLog("Views (Design):    " + report.views);
        appendLog("Variables:         " + report.variables);
        appendLog("Lists:             " + report.lists);
        appendLog("Components:        " + report.components);
        appendLog("Events:            " + report.events);
        appendLog("More blocks:       " + report.moreBlocks);
        appendLog("Statements:        " + report.blockStatements + " as blocks, "
                + report.sourceStatements + " as source-code blocks");
        appendLog("Unsupported members kept as source: " + report.rawMembers);
        appendLog("Java files copied: " + report.javaFiles);
        appendLog("Resource files:    " + report.resourceFiles);
        appendLog("Local libraries:   " + report.libraries + " (downloaded like the Library Manager)");
        if (report.modules > 0) appendLog("Android modules:   " + report.modules + " (Design drawer → Android modules)");
        if (report.originalFiles > 0) appendLog("Original project:  " + report.originalFiles + " files kept for Terminal / GitHub builds");
        appendLog("Warnings:          " + report.warnings.size());
        appendLog(String.format(Locale.US, "Finished in %.1fs", tookMs / 1000f));
        appendLog("=======================================================");

        dialog.findViewById(R.id.import_project_report).setVisibility(View.VISIBLE);
        binding.progress.setProgressCompat(100, true);
        setState(State.DONE, R.string.import_android_status_done);
        binding.startImport.setText(R.string.import_android_done);
        binding.startImport.setEnabled(true);
        binding.cancel.setVisibility(View.GONE);
        binding.pickFolder.setEnabled(true);
        binding.pickZip.setEnabled(true);
        SketchwareUtil.toast(context.getString(R.string.import_android_finished, projectName,
                report.activities, report.blockStatements));
    }

    // ------------------------------------------------------------------ UI helpers

    private void setState(State newState, int statusRes) {
        state = newState;
        if (statusRes != 0) binding.status.setText(statusRes);
        binding.startImport.setEnabled(newState == State.READY || newState == State.DONE);
        if (newState != State.DONE) binding.startImport.setText(R.string.import_android_start);
        binding.cancel.setVisibility(View.VISIBLE);
        dialog.setCancelable(newState != State.IMPORTING);
    }

    private void setInputsEnabled(boolean enabled) {
        binding.projectName.setEnabled(enabled);
        binding.appName.setEnabled(enabled);
        binding.packageName.setEnabled(enabled);
        binding.convertBlocks.setEnabled(enabled);
        binding.copyResources.setEnabled(enabled);
        binding.keepOriginal.setEnabled(enabled);
        for (int i = 0; i < binding.buildWithGroup.getChildCount(); i++) {
            binding.buildWithGroup.getChildAt(i).setEnabled(enabled);
        }
        for (int i = 0; i < binding.languageGroup.getChildCount(); i++) {
            binding.languageGroup.getChildAt(i).setEnabled(enabled);
        }
        binding.pickFolder.setEnabled(enabled);
        binding.pickZip.setEnabled(enabled);
    }

    private void postLog(String line) {
        main.post(() -> appendLog(line));
    }

    private void appendLog(String line) {
        if (dismissed) return;
        log.append(line).append('\n');
        if (log.length() > MAX_LOG_CHARS) {
            int cut = log.indexOf("\n", log.length() - MAX_LOG_CHARS);
            log.delete(0, cut < 0 ? log.length() - MAX_LOG_CHARS : cut + 1);
        }
        binding.logText.setText(log);
        binding.logScroll.post(() -> binding.logScroll.fullScroll(View.FOCUS_DOWN));
    }

    private void copyLog() {
        ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard == null) return;
        clipboard.setPrimaryClip(ClipData.newPlainText("Import log", log.toString()));
        SketchwareUtil.toast(context.getString(R.string.import_android_log_copied));
    }

    private static String text(@Nullable Editable editable) {
        return editable == null ? "" : editable.toString().trim();
    }

    private static String describe(Throwable t) {
        String msg = t.getMessage();
        return t.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
    }

    // ------------------------------------------------------------------ ZIP handling

    private static int unzip(File zip, File outDir) throws IOException {
        if (!outDir.mkdirs() && !outDir.isDirectory()) throw new IOException("Can't create " + outDir);
        String canonicalOut = outDir.getCanonicalPath() + File.separator;
        int count = 0;
        byte[] buffer = new byte[64 * 1024];
        // Use the same central-directory entries as the validated download. A second, sequential
        // ZIP interpretation could see hidden/local-header-only entries that were never reviewed.
        try (ZipFile archive = new ZipFile(zip)) {
            java.util.Enumeration<? extends ZipEntry> entries = archive.entries();
            while (entries.hasMoreElements()) {
                ZipEntry entry = entries.nextElement();
                String name = entry.getName();
                // Skip build outputs and IDE folders, they're big and never needed
                if (isJunkEntry(name)) continue;
                File target = new File(outDir, name);
                if (!target.getCanonicalPath().startsWith(canonicalOut)) {
                    throw new IOException("Unsafe ZIP entry: " + name);
                }
                if (entry.isDirectory()) {
                    target.mkdirs();
                    continue;
                }
                File parent = target.getParentFile();
                if (parent != null) parent.mkdirs();
                try (InputStream in = archive.getInputStream(entry); OutputStream os = new FileOutputStream(target)) {
                    int read;
                    while ((read = in.read(buffer)) != -1) os.write(buffer, 0, read);
                }
                count++;
            }
        }
        return count;
    }

    /**
     * Build outputs and IDE folders are big and never needed. A "build" folder inside a source set
     * (e.g. a Java package called build) is kept.
     */
    static boolean isJunkEntry(String name) {
        if (name.startsWith("__MACOSX/")) return true;
        String[] parts = name.split("/");
        for (int i = 0; i < parts.length - (name.endsWith("/") ? 0 : 1); i++) {
            String part = parts[i];
            if (part.equals("src") || part.equals("res") || part.equals("assets")) return false;
            if (part.equals("build") || part.equals(".gradle") || part.equals(".idea") || part.equals(".git")
                    || part.equals(".cxx") || part.equals(".externalNativeBuild")) {
                return true;
            }
        }
        return false;
    }

    private void deleteExtractedDir() {
        File dir = extractedDir;
        extractedDir = null;
        if (dir != null) deleteRecursively(dir);
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteRecursively(child);
        //noinspection ResultOfMethodCallIgnored
        file.delete();
    }
}
