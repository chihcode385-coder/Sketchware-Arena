package dev.aldi.sayuti.editor.manage;

import static android.net.ConnectivityManager.NetworkCallback;

import android.app.Activity;
import android.content.Context;
import android.net.ConnectivityManager;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.widget.CheckBox;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.widget.NestedScrollView;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.View;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;

import com.google.android.material.bottomsheet.BottomSheetDialogFragment;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.gson.Gson;


import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import mod.hey.studios.build.BuildSettings;
import mod.hey.studios.util.Helper;
import mod.jbk.build.BuiltInLibraries;
import pro.sketchware.libraries.resolver.LibraryInstaller;
import pro.sketchware.libraries.resolver.LibraryResolver;
import pro.sketchware.R;
import pro.sketchware.databinding.LibraryDownloaderDialogBinding;
import pro.sketchware.utility.FileUtil;
import pro.sketchware.utility.SketchwareUtil;

public class LibraryDownloaderDialogFragment extends BottomSheetDialogFragment {
    private LibraryDownloaderDialogBinding binding;

    private DependencyDownloadAdapter dependencyAdapter;
    private final List<DependencyDownloadItem> downloadItems = new ArrayList<>();
    private ExecutorService downloadExecutor;

    private final Gson gson = new Gson();
    private BuildSettings buildSettings;
    private int minSdk = 21;
    private CheckBox builtInCheck;
    private CheckBox upgradeBuiltInCheck;

    private boolean notAssociatedWithProject;
    private String dependencyName;
    private String localLibFile;
    private OnLibraryDownloadedTask onLibraryDownloadedTask;

    private ConnectivityManager connectivityManager;
    private NetworkCallback networkCallback;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        binding = LibraryDownloaderDialogBinding.inflate(inflater, container, false);
        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (downloadExecutor != null && !downloadExecutor.isShutdown()) {
            downloadExecutor.shutdownNow();
        }
        unregisterNetworkCallback();
        binding = null;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        if (getArguments() == null) return;

        dependencyAdapter = new DependencyDownloadAdapter();
        binding.dependenciesRecyclerView.setAdapter(dependencyAdapter);
        binding.dependenciesRecyclerView.setLayoutManager(new LinearLayoutManager(getContext()));

        downloadExecutor = Executors.newSingleThreadExecutor();

        notAssociatedWithProject = getArguments().getBoolean("notAssociatedWithProject", false);
        buildSettings = (BuildSettings) getArguments().getSerializable("buildSettings");
        localLibFile = getArguments().getString("localLibFile");
        minSdk = getArguments().getInt("minSdk", 21);

        binding.btnDownload.setOnClickListener(v -> initDownloadFlow());

        // Sketchware Arena: AppCompat / Material libraries Sketchware has built in aren't downloaded again
        builtInCheck = new CheckBox(requireContext());
        builtInCheck.setText(R.string.library_downloader_use_built_in);
        builtInCheck.setChecked(isAppCompatEnabled(getArguments().getString("scId")));
        ViewGroup checkParent = (ViewGroup) binding.cbSkipSubdependencies.getParent();
        checkParent.addView(builtInCheck, checkParent.indexOfChild(binding.cbSkipSubdependencies) + 1,
                binding.cbSkipSubdependencies.getLayoutParams());
        // like Gradle: a dependency that needs a newer version than the built-in one replaces it
        upgradeBuiltInCheck = new CheckBox(requireContext());
        upgradeBuiltInCheck.setText(R.string.library_downloader_upgrade_built_in);
        upgradeBuiltInCheck.setChecked(true);
        upgradeBuiltInCheck.setVisibility(notAssociatedWithProject ? View.GONE : View.VISIBLE);
        checkParent.addView(upgradeBuiltInCheck, checkParent.indexOfChild(builtInCheck) + 1,
                binding.cbSkipSubdependencies.getLayoutParams());
        builtInCheck.setOnCheckedChangeListener((b, checked) -> upgradeBuiltInCheck.setEnabled(checked));

        /* Coming from the Maven search screen: the library and its version were already chosen */
        String preset = getArguments().getString("dependency");
        if (preset != null) {
            binding.dependencyInput.setText(preset);
            binding.cbSkipSubdependencies.setChecked(getArguments().getBoolean("skipDependencies", false));
            LibraryResolver.Coord coord = LibraryResolver.Coord.parse(preset);
            if (coord == null) coord = pro.sketchware.libraries.resolver.GradleText.single(preset);
            if (coord != null) {
                dependencyName = coord.toString();
                binding.dependencyInput.setText(dependencyName);
                LibraryResolver.Coord presetCoord = coord;
                view.post(() -> {
                    if (isAdded() && binding != null) startDownloadProcess(presetCoord.group, presetCoord.artifact, presetCoord.version);
                });
            }
        }

        connectivityManager = (ConnectivityManager) requireContext().getSystemService(Context.CONNECTIVITY_SERVICE);
        registerNetworkCallback();
    }

    private static boolean isAppCompatEnabled(@Nullable String scId) {
        if (scId == null) return true;
        try {
            return a.a.a.jC.c(scId).c().isEnabled();
        } catch (Throwable t) {
            return true;
        }
    }

    private void registerNetworkCallback() {
        networkCallback = new NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                super.onAvailable(network);
                Activity activity = getActivity();
                if (isAdded() && activity != null && binding != null) {
                    activity.runOnUiThread(() -> {
                        if (isAdded() && binding != null) {
                            binding.btnDownload.setEnabled(true);
                        }
                    });
                }
            }

            @Override
            public void onLost(@NonNull Network network) {
                super.onLost(network);
                Activity activity = getActivity();
                if (isAdded() && activity != null && binding != null) {
                    activity.runOnUiThread(() -> {
                        if (isAdded() && binding != null) {
                            binding.btnDownload.setEnabled(false);
                        }
                    });
                }
            }
        };
        connectivityManager.registerDefaultNetworkCallback(networkCallback);
        // Initial check
        binding.btnDownload.setEnabled(isNetworkAvailable());
    }

    private void unregisterNetworkCallback() {
        if (connectivityManager != null && networkCallback != null) {
            connectivityManager.unregisterNetworkCallback(networkCallback);
        }
    }

    public void setOnLibraryDownloadedTask(OnLibraryDownloadedTask onLibraryDownloadedTask) {
        this.onLibraryDownloadedTask = onLibraryDownloadedTask;
    }

    private void initDownloadFlow() {
        dependencyName = Helper.getText(binding.dependencyInput);
        if (dependencyName.isEmpty()) {
            binding.dependencyInputLayout.setError(Helper.getResString(R.string.library_downloader_enter_dependency));
            binding.dependencyInputLayout.setErrorEnabled(true);
            return;
        }

        LibraryResolver.Coord coord = LibraryResolver.Coord.parse(dependencyName);
        if (coord == null) {
            /* Sketchware Arena: a pasted Gradle line, Maven <dependency> or whole pom.xml */
            coord = pro.sketchware.libraries.resolver.GradleText.single(dependencyName);
            if (coord != null) {
                dependencyName = coord.toString();
                binding.dependencyInput.setText(dependencyName);
            }
        }
        if (coord == null) {
            binding.dependencyInputLayout.setError(Helper.getResString(R.string.library_downloader_invalid_dependency_format));
            binding.dependencyInputLayout.setErrorEnabled(true);
            return;
        }

        // Sketchware Arena: the dependency tree is shown before downloading (instead of a plain confirmation)
        startDownloadProcess(coord.group, coord.artifact, coord.version);
    }

    private void showDownloadConfirmationDialog(String group, String artifact, String version) {
        boolean skipSubdependencies = binding.cbSkipSubdependencies.isChecked();

        String message;
        if (skipSubdependencies) {
            message = Helper.getResString(R.string.library_downloader_confirm_download_dependency, dependencyName);
        } else {
            message = Helper.getResString(R.string.library_downloader_confirm_download_dependency_with_subs, dependencyName);
        }

        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.common_word_confirm_download)
                .setMessage(message)
                .setPositiveButton(R.string.common_word_download, (dialog, which) -> startDownloadProcess(group, artifact, version))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void startDownloadProcess(String group, String artifact, String version) {
        binding.dependencyInputLayout.setErrorEnabled(false);

        binding.dependencyInfo.setVisibility(View.GONE);
        binding.overallProgress.setVisibility(View.VISIBLE);
        binding.overallProgress.setIndeterminate(true);
        binding.dependenciesRecyclerView.setVisibility(View.VISIBLE);

        setDownloadState(true);

        LibraryResolver.Coord parsed = LibraryResolver.Coord.parse(dependencyName);
        LibraryResolver.Coord root = parsed != null ? parsed : new LibraryResolver.Coord(group, artifact, version, "", "");
        LibraryResolver.Options options = new LibraryResolver.Options();
        options.minSdk = minSdk;
        options.skipDependencies = binding.cbSkipSubdependencies.isChecked();
        options.useBuiltIn = builtInCheck == null || builtInCheck.isChecked();
        if (!notAssociatedWithProject) {
            options.existing.putAll(LibraryInstaller.projectLibraries(localLibFile));
            String scId = getArguments().getString("scId");
            if (scId != null) {
                options.excludedBuiltIns.addAll(mod.jbk.editor.manage.library.ExcludeBuiltInLibrariesActivity.excludedLibraryNames(scId));
                options.upgradeBuiltIns = upgradeBuiltInCheck != null && upgradeBuiltInCheck.isChecked();
            }
        }

        var handler = new Handler(Looper.getMainLooper());
        DependencyDownloadItem resolving = itemFor("resolve:" + root, Helper.getResString(R.string.library_downloader_resolving_tree, root.toString()));
        resolving.setState(DependencyDownloadItem.DownloadState.RESOLVING);
        dependencyAdapter.updateDependency(resolving);

        downloadExecutor.execute(() -> {
            try {
                BuiltInLibraries.maybeExtractAndroidJar((message, progress) -> {
                });
                BuiltInLibraries.maybeExtractCoreLambdaStubsJar();
                LibraryResolver resolver = new LibraryResolver(line -> handler.post(() -> {
                    if (!isAdded() || binding == null) return;
                    resolving.setState(DependencyDownloadItem.DownloadState.RESOLVING, line.trim());
                    dependencyAdapter.updateDependency(resolving);
                }));
                LibraryResolver.Resolution resolution = resolver.resolve(List.of(root), options);
                handler.post(() -> {
                    if (!isAdded() || binding == null) return;
                    showPlan(resolution, root);
                });
            } catch (InterruptedException ignored) {
            } catch (Throwable t) {
                handler.post(() -> {
                    if (!isAdded() || binding == null) return;
                    setDownloadState(false);
                    SketchwareUtil.showAnErrorOccurredDialog(getActivity(),
                            Helper.getResString(R.string.library_downloader_failed_to_resolve_dependency, dependencyName, Log.getStackTraceString(t)));
                });
            }
        });
    }

    /** The dependency tree, versions picked in conflicts and warnings, before anything is downloaded. */
    private void showPlan(LibraryResolver.Resolution resolution, LibraryResolver.Coord root) {
        Context context = requireContext();
        int pad = (int) (16 * context.getResources().getDisplayMetrics().density);
        LinearLayout content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(pad, pad / 2, pad, 0);

        TextView summary = new TextView(context);
        summary.setText(Helper.getResString(R.string.library_downloader_plan_summary,
                resolution.count(LibraryResolver.Status.DOWNLOAD), resolution.count(LibraryResolver.Status.CACHED),
                resolution.count(LibraryResolver.Status.BUILT_IN), resolution.count(LibraryResolver.Status.PROJECT)));
        content.addView(summary);

        int replaced = 0;
        int conflicts = 0;
        for (LibraryResolver.Node n : resolution.nodes.values()) {
            if (n.replaces != null) replaced++;
            if (n.requested.size() > 1) conflicts++;
        }
        if (!resolution.upgradedBuiltIns.isEmpty()) {
            TextView upgraded = new TextView(context);
            upgraded.setText(Helper.getResString(R.string.library_downloader_plan_upgraded_built_in,
                    TextUtils.join(", ", resolution.upgradedBuiltIns)));
            upgraded.setPadding(0, pad / 3, 0, 0);
            content.addView(upgraded);
        }
        if (conflicts > 0 || replaced > 0) {
            TextView info = new TextView(context);
            info.setText(Helper.getResString(R.string.library_downloader_plan_conflicts, conflicts, replaced));
            info.setPadding(0, pad / 3, 0, 0);
            content.addView(info);
        }
        List<String> problems = new ArrayList<>();
        for (String e : resolution.errors) problems.add("✗ " + e);
        for (String w : resolution.warnings) problems.add("⚠ " + w);
        if (!problems.isEmpty()) {
            TextView warnings = new TextView(context);
            warnings.setText(TextUtils.join("\n\n", problems));
            warnings.setTextColor(resolution.errors.isEmpty() ? 0xFFE65100 : 0xFFD32F2F);
            warnings.setPadding(0, pad / 2, 0, 0);
            warnings.setTextIsSelectable(true);
            content.addView(warnings);
        }
        /* Sketchware Arena: versions / coordinates that exist instead of the ones that weren't found */
        androidx.appcompat.app.AlertDialog[] planDialog = new androidx.appcompat.app.AlertDialog[1];
        if (!resolution.suggestions.isEmpty()) {
            TextView title = new TextView(context);
            title.setText(R.string.t95_lib_suggestions);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setPadding(0, pad / 2, 0, pad / 4);
            content.addView(title);
            for (String suggestion : resolution.suggestions) {
                com.google.android.material.button.MaterialButton button = new com.google.android.material.button.MaterialButton(
                        context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
                button.setText(suggestion);
                button.setAllCaps(false);
                button.setOnClickListener(v -> {
                    if (planDialog[0] != null) planDialog[0].dismiss();
                    LibraryResolver.Coord c = LibraryResolver.Coord.parse(suggestion);
                    if (c == null || !isAdded() || binding == null) return;
                    dependencyName = suggestion;
                    binding.dependencyInput.setText(suggestion);
                    downloadItems.clear();
                    dependencyAdapter.setDependencies(new ArrayList<>());
                    startDownloadProcess(c.group, c.artifact, c.version);
                });
                content.addView(button, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));
            }
        }

        TextView treeTitle = new TextView(context);
        treeTitle.setText(R.string.library_downloader_plan_tree);
        treeTitle.setTypeface(Typeface.DEFAULT_BOLD);
        treeTitle.setPadding(0, pad / 2, 0, pad / 4);
        content.addView(treeTitle);
        String tree = resolution.tree();
        TextView treeText = new TextView(context);
        treeText.setTypeface(Typeface.MONOSPACE);
        treeText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        treeText.setText(tree);
        treeText.setTextIsSelectable(true);
        HorizontalScrollView horizontal = new HorizontalScrollView(context);
        horizontal.addView(treeText);
        content.addView(horizontal);

        NestedScrollView scroll = new NestedScrollView(context);
        scroll.addView(content);

        int toAdd = 0;
        for (LibraryResolver.Node n : resolution.nodes.values()) {
            if (n.hasArtifact()) toAdd++;
        }
        boolean nothing = toAdd == 0;
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(context)
                .setTitle(root.toString())
                .setView(scroll)
                .setNeutralButton(R.string.library_downloader_plan_copy, null)
                .setNegativeButton(R.string.common_word_cancel, (d, w) -> setDownloadState(false));
        if (resolution.rootFailed()) {
            builder.setTitle(R.string.library_downloader_plan_failed);
        } else if (nothing) {
            builder.setPositiveButton(R.string.library_downloader_plan_enable, (d, w) -> install(resolution, root));
        } else {
            builder.setPositiveButton(Helper.getResString(R.string.library_downloader_plan_download, toAdd),
                    (d, w) -> install(resolution, root));
        }
        androidx.appcompat.app.AlertDialog dialog = builder.create();
        planDialog[0] = dialog;
        dialog.setCanceledOnTouchOutside(false);
        dialog.setOnCancelListener(d -> setDownloadState(false));
        dialog.setOnShowListener(d -> dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener(v -> {
            ((ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("dependencies", tree));
            SketchwareUtil.toast(Helper.getResString(R.string.library_downloader_plan_copied));
        }));
        dialog.show();
    }

    private void install(LibraryResolver.Resolution resolution, LibraryResolver.Coord root) {
        if (!isAdded() || binding == null) return;
        downloadItems.clear();
        dependencyAdapter.setDependencies(new ArrayList<>());
        binding.overallProgress.setIndeterminate(false);
        binding.overallProgress.setProgress(0);
        java.util.Map<LibraryResolver.Node, DependencyDownloadItem> items = new java.util.HashMap<>();
        for (LibraryResolver.Node n : resolution.nodes.values()) {
            if (!n.hasArtifact()) continue;
            DependencyDownloadItem item = itemFor(n.coordinate(), n.artifact + " " + n.version);
            item.setState(DependencyDownloadItem.DownloadState.PENDING, n.repoName() == null ? "" : n.repoName());
            items.put(n, item);
        }
        var handler = new Handler(Looper.getMainLooper());
        LibraryInstaller.Listener listener = new LibraryInstaller.Listener() {
            @Override
            public void state(LibraryResolver.Node node, String state, String message) {
                handler.post(() -> {
                    if (!isAdded() || binding == null) return;
                    DependencyDownloadItem item = items.get(node);
                    if (item == null) return;
                    switch (state) {
                        case "download" -> {
                            item.setState(DependencyDownloadItem.DownloadState.DOWNLOADING, message);
                            item.setProgress(percent(message));
                        }
                        case "unzip" -> item.setState(DependencyDownloadItem.DownloadState.UNZIPPING);
                        case "dex" -> item.setState(DependencyDownloadItem.DownloadState.DEXING);
                        case "done", "cached" -> item.setState(DependencyDownloadItem.DownloadState.COMPLETED,
                                state.equals("cached") ? Helper.getResString(R.string.library_downloader_downloaded_before) : "");
                        case "error" -> item.setError(message);
                        default -> {
                        }
                    }
                    dependencyAdapter.updateDependency(item);
                    updateOverallProgress();
                });
            }

            @Override
            public void log(String line) {
            }
        };
        downloadExecutor.execute(() -> {
            try {
                LibraryInstaller.Result result = LibraryInstaller.install(resolution, buildSettings, listener);
                handler.post(() -> finishInstall(result, root));
            } catch (InterruptedException ignored) {
            } catch (Throwable t) {
                handler.post(() -> {
                    if (!isAdded() || binding == null) return;
                    setDownloadState(false);
                    SketchwareUtil.showAnErrorOccurredDialog(getActivity(), Log.getStackTraceString(t));
                });
            }
        });
    }

    private static int percent(String message) {
        // "1.2 MB / 3.4 MB"
        try {
            String[] parts = message.split(" / ");
            if (parts.length != 2) return 0;
            double done = bytesOf(parts[0]), total = bytesOf(parts[1]);
            return total > 0 ? (int) (done * 100 / total) : 0;
        } catch (Exception e) {
            return 0;
        }
    }

    private static double bytesOf(String text) {
        String[] p = text.trim().split(" ");
        double v = Double.parseDouble(p[0]);
        return p.length < 2 ? v : switch (p[1]) {
            case "KB" -> v * 1024;
            case "MB" -> v * 1048576;
            default -> v;
        };
    }

    private void finishInstall(LibraryInstaller.Result result, LibraryResolver.Coord root) {
        if (!notAssociatedWithProject && !result.names.isEmpty()) {
            LibraryInstaller.enable(localLibFile, result, root.toString());
        }
        String scId = getArguments() == null ? null : getArguments().getString("scId");
        if (!notAssociatedWithProject && scId != null && !result.upgradedBuiltIns.isEmpty()) {
            mod.jbk.editor.manage.library.ExcludeBuiltInLibrariesActivity.excludeLibraries(scId, result.upgradedBuiltIns);
            SketchwareUtil.toast(Helper.getResString(R.string.library_downloader_built_in_replaced,
                    TextUtils.join(", ", result.upgradedBuiltIns)));
        }
        if (!isAdded() || getActivity() == null || binding == null) return;
        List<String> problems = new ArrayList<>();
        for (String f : result.failed) problems.add("✗ " + f);
        for (String w : result.warnings) problems.add("⚠ " + w);
        if (problems.isEmpty()) {
            SketchwareUtil.toast(Helper.getResString(R.string.library_downloader_library_downloaded));
            dismiss();
            if (onLibraryDownloadedTask != null) onLibraryDownloadedTask.invoke();
            return;
        }
        String message = Helper.getResString(R.string.library_downloader_done_with_notes, result.names.size(),
                result.replaced.size()) + "\n\n" + TextUtils.join("\n\n", problems);
        new MaterialAlertDialogBuilder(requireContext())
                .setTitle(result.failed.isEmpty() ? R.string.library_downloader_library_downloaded : R.string.library_downloader_done_failed)
                .setMessage(message)
                .setPositiveButton(R.string.common_word_ok, null)
                .setOnDismissListener(d -> {
                    if (!isAdded()) return;
                    dismiss();
                    if (onLibraryDownloadedTask != null) onLibraryDownloadedTask.invoke();
                })
                .show();
    }

    private DependencyDownloadItem itemFor(String name, String displayName) {
        for (DependencyDownloadItem item : downloadItems) {
            if (item.getName().equals(name)) return item;
        }
        DependencyDownloadItem item = new DependencyDownloadItem(name, displayName);
        downloadItems.add(item);
        dependencyAdapter.addDependency(item);
        return item;
    }

    private void updateOverallProgress() {
        int completed = 0;
        for (DependencyDownloadItem item : downloadItems) {
            if (item.isCompleted()) completed++;
        }

        if (!downloadItems.isEmpty()) {
            binding.overallProgress.setIndeterminate(false);
            binding.overallProgress.setProgress((completed * 100) / downloadItems.size());
        }
    }

    private void setDownloadState(boolean downloading) {
        if (downloading) {
            binding.btnDownload.setVisibility(View.GONE);
        } else {
            binding.btnDownload.setVisibility(View.VISIBLE);
            binding.btnDownload.setEnabled(true);
        }

        binding.dependencyInput.setEnabled(!downloading);
        binding.cbSkipSubdependencies.setEnabled(!downloading);
        if (builtInCheck != null) builtInCheck.setEnabled(!downloading);
        setCancelable(!downloading);

        if (!downloading) {
            binding.dependencyInfo.setVisibility(View.VISIBLE);
            binding.overallProgress.setVisibility(View.GONE);
            binding.dependenciesRecyclerView.setVisibility(View.GONE);
            binding.dependencyInfo.setText(R.string.local_library_manager_dependency_info);

            downloadItems.clear();
            dependencyAdapter.setDependencies(new ArrayList<>());
        }
    }

    private boolean isNetworkAvailable() {
        NetworkCapabilities capabilities = connectivityManager.getNetworkCapabilities(connectivityManager.getActiveNetwork());
        return capabilities != null && (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
    }

    public interface OnLibraryDownloadedTask {
        void invoke();
    }
}
