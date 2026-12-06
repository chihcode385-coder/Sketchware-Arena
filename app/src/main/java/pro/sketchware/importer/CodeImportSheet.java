package pro.sketchware.importer;

import android.app.Activity;
import android.util.Pair;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ComponentBean;
import com.besome.sketch.beans.EventBean;
import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ViewBean;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import a.a.a.MapUtils;
import a.a.a.eC;
import a.a.a.jC;
import a.a.a.lC;
import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetCodeImportBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * "Code import" of the Logic palette: converts the Java source of an Activity into the current screen's
 * Sketchware logic (activity events, view/widget events, More Blocks, blocks, variables, lists and components).
 */
public final class CodeImportSheet {

    private final Fragment fragment;
    private final Activity activity;
    private final String scId;
    private final ProjectFileBean projectFile;
    private final Runnable onImported;
    private final BottomSheetDialog dialog;
    private final BottomSheetCodeImportBinding binding;
    @Nullable
    private File selected;
    @Nullable
    private JavaLogicConverter.Result result;

    private CodeImportSheet(Fragment fragment, String scId, ProjectFileBean projectFile, Runnable onImported) {
        this.fragment = fragment;
        this.activity = fragment.requireActivity();
        this.scId = scId;
        this.projectFile = projectFile;
        this.onImported = onImported;
        dialog = new BottomSheetDialog(activity);
        binding = BottomSheetCodeImportBinding.inflate(activity.getLayoutInflater());
        dialog.setContentView(binding.getRoot());
    }

    public static void show(@NonNull Fragment fragment, @NonNull String scId, @Nullable ProjectFileBean projectFile,
                            @NonNull Runnable onImported) {
        if (projectFile == null) {
            SketchwareUtil.toastError(fragment.getString(R.string.code_import_no_screen));
            return;
        }
        new CodeImportSheet(fragment, scId, projectFile, onImported).show();
    }

    private void show() {
        binding.description.setText(activity.getString(R.string.code_import_description, projectFile.getJavaName()));
        binding.pickFile.setOnClickListener(v -> pickFile());
        binding.convertBlocks.setOnCheckedChangeListener((button, checked) -> {
            if (selected != null) convert(selected);
        });
        binding.cancel.setOnClickListener(v -> dialog.dismiss());
        binding.importButton.setOnClickListener(v -> confirmImport());
        dialog.show();
    }

    private void pickFile() {
        FilePickerOptions options = new FilePickerOptions();
        options.setExtensions(new String[]{"java"});
        options.setTitle(activity.getString(R.string.code_import_pick));
        new FilePickerDialogFragment(options, new FilePickerCallback() {
            @Override
            public void onFileSelected(@NonNull File file) {
                selected = file;
                binding.fileName.setText(file.getAbsolutePath());
                binding.fileName.setVisibility(View.VISIBLE);
                convert(file);
            }
        }).show(fragment.getChildFragmentManager(), "code_import_picker");
    }

    // ------------------------------------------------------------------ convert

    private void convert(File file) {
        result = null;
        binding.importButton.setEnabled(false);
        binding.progress.setVisibility(View.VISIBLE);
        binding.summary.setVisibility(View.GONE);
        boolean convertBlocks = binding.convertBlocks.isChecked();
        JavaLogicConverter.Context ctx = buildContext(convertBlocks);
        new Thread(() -> {
            JavaLogicConverter.Result converted = null;
            String error = null;
            try {
                String source = AndroidProjectScanner.readText(file);
                String simpleName = file.getName().replaceFirst("\\.java$", "");
                ctx.classRenames.put(simpleName, ctx.activityName);
                converted = new JavaLogicConverter(ctx).convert(source, simpleName);
            } catch (Throwable e) {
                error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            JavaLogicConverter.Result finalResult = converted;
            String finalError = error;
            activity.runOnUiThread(() -> {
                if (!dialog.isShowing()) return;
                binding.progress.setVisibility(View.GONE);
                binding.summary.setVisibility(View.VISIBLE);
                if (finalResult == null) {
                    binding.summary.setText(activity.getString(R.string.code_import_failed, finalError));
                    binding.modeLabel.setVisibility(View.GONE);
                    binding.mode.setVisibility(View.GONE);
                    return;
                }
                result = finalResult;
                showSummary(finalResult);
                binding.importButton.setEnabled(true);
            });
        }, "code-import").start();
    }

    private JavaLogicConverter.Context buildContext(boolean convertBlocks) {
        JavaLogicConverter.Context ctx = new JavaLogicConverter.Context();
        String javaName = projectFile.getJavaName();
        ctx.activityName = javaName.endsWith(".java") ? javaName.substring(0, javaName.length() - 5) : javaName;
        String packageName = "";
        try {
            HashMap<String, Object> metadata = lC.b(scId);
            if (metadata != null) packageName = MapUtils.c(metadata, "my_sc_pkg_name");
        } catch (Exception ignored) {
        }
        ctx.targetPackage = packageName == null || packageName.isEmpty() ? "com.my.newproject" : packageName;
        ctx.convertBlocks = convertBlocks;
        try {
            ArrayList<ViewBean> views = jC.a(scId).d(projectFile.getXmlName());
            if (views != null) for (ViewBean view : views) ctx.views.put(view.id, view.type);
        } catch (Exception ignored) {
        }
        try {
            for (ProjectFileBean file : jC.b(scId).b()) {
                String name = file.getJavaName();
                ctx.screenNames.add(name.endsWith(".java") ? name.substring(0, name.length() - 5) : name);
            }
        } catch (Exception ignored) {
        }
        return ctx;
    }

    private void showSummary(JavaLogicConverter.Result r) {
        int activityEvents = 0;
        int viewEvents = 0;
        int componentEvents = 0;
        for (JavaLogicConverter.EventDef e : r.events) {
            if (e.bean.eventType == EventBean.EVENT_TYPE_ACTIVITY) activityEvents++;
            else if (e.bean.eventType == EventBean.EVENT_TYPE_COMPONENT) componentEvents++;
            else viewEvents++;
        }
        StringBuilder sb = new StringBuilder();
        sb.append(activity.getString(R.string.code_import_summary,
                activityEvents + (r.initializeLogic.isEmpty() ? 0 : 1), viewEvents, componentEvents,
                r.moreBlocks.size(), r.variables.size(), r.lists.size(), r.components.size(),
                r.blockStatements, r.sourceStatements));
        if (pro.sketchware.project.ProjectLanguage.isKotlin(scId)) {
            sb.append("\n\n").append(activity.getString(R.string.code_import_kotlin_warning));
        }
        if (!r.warnings.isEmpty()) {
            sb.append("\n\n").append(activity.getString(R.string.code_import_warnings)).append('\n');
            int shown = 0;
            for (String warning : r.warnings) {
                if (shown++ == 30) {
                    sb.append("• …\n");
                    break;
                }
                sb.append("• ").append(warning).append('\n');
            }
        }
        binding.summary.setText(sb.toString().trim());

        int conflicts = conflicts(r);
        binding.modeLabel.setVisibility(conflicts > 0 ? View.VISIBLE : View.GONE);
        binding.mode.setVisibility(conflicts > 0 ? View.VISIBLE : View.GONE);
        if (conflicts > 0) binding.modeLabel.setText(activity.getString(R.string.code_import_existing, conflicts));
    }

    /** Number of imported events / More Blocks that already exist in the screen. */
    private int conflicts(JavaLogicConverter.Result r) {
        eC dm = jC.a(scId);
        String jn = projectFile.getJavaName();
        int count = 0;
        Set<String> events = existingEventKeys(dm, jn);
        for (JavaLogicConverter.EventDef e : r.events) if (events.contains(e.key())) count++;
        Set<String> moreBlocks = existingMoreBlocks(dm, jn);
        for (JavaLogicConverter.MoreBlockDef mb : r.moreBlocks) if (moreBlocks.contains(baseName(mb.name))) count++;
        if (!r.initializeLogic.isEmpty()) {
            ArrayList<BlockBean> current = dm.a(jn, "onCreate_initializeLogic");
            if (current != null && !current.isEmpty()) count++;
        }
        return count;
    }

    private static Set<String> existingEventKeys(eC dm, String jn) {
        Set<String> keys = new HashSet<>();
        ArrayList<EventBean> events = dm.g(jn);
        if (events != null) for (EventBean e : events) keys.add(e.targetId + "_" + e.eventName);
        return keys;
    }

    private static Set<String> existingMoreBlocks(eC dm, String jn) {
        Set<String> names = new HashSet<>();
        ArrayList<Pair<String, String>> moreBlocks = dm.i(jn);
        if (moreBlocks != null) for (Pair<String, String> mb : moreBlocks) names.add(baseName(mb.first));
        return names;
    }

    private static String baseName(String moreBlockName) {
        int bracket = moreBlockName.indexOf('[');
        return bracket > 0 ? moreBlockName.substring(0, bracket) : moreBlockName;
    }

    // ------------------------------------------------------------------ import

    private void confirmImport() {
        JavaLogicConverter.Result r = result;
        if (r == null) return;
        boolean replace = binding.mode.getVisibility() == View.VISIBLE
                && binding.mode.getCheckedButtonId() == R.id.mode_replace;
        if (!replace) {
            apply(r, false);
            return;
        }
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.code_import_replace)
                .setMessage(R.string.code_import_replace_message)
                .setPositiveButton(R.string.code_import_replace, (d, w) -> apply(r, true))
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void apply(JavaLogicConverter.Result r, boolean replace) {
        eC dm = jC.a(scId);
        String jn = projectFile.getJavaName();
        int added = 0;
        try {
            // variables / lists / components: only the missing ones
            Set<String> variables = new HashSet<>();
            ArrayList<Pair<Integer, String>> currentVariables = dm.k(jn);
            if (currentVariables != null) for (Pair<Integer, String> v : currentVariables) variables.add(v.second);
            for (JavaLogicConverter.VarDef v : r.variables) {
                if (variables.add(v.name)) dm.c(jn, v.type, v.name);
            }
            Set<String> lists = new HashSet<>();
            ArrayList<Pair<Integer, String>> currentLists = dm.j(jn);
            if (currentLists != null) for (Pair<Integer, String> l : currentLists) lists.add(l.second);
            for (JavaLogicConverter.VarDef l : r.lists) {
                if (lists.add(l.name)) dm.b(jn, l.type, l.name);
            }
            Set<String> components = new HashSet<>();
            ArrayList<ComponentBean> currentComponents = dm.e(jn);
            if (currentComponents != null) for (ComponentBean c : currentComponents) components.add(c.componentId);
            for (JavaLogicConverter.ComponentDef c : r.components) {
                if (components.add(c.id)) {
                    dm.h.computeIfAbsent(jn, k -> new ArrayList<>()).add(new ComponentBean(c.type, c.id, c.param1));
                }
            }

            // events
            Set<String> events = existingEventKeys(dm, jn);
            for (JavaLogicConverter.EventDef e : r.events) {
                String key = e.key();
                if (events.contains(key)) {
                    dm.a(jn, key, replace ? e.blocks : merge(dm.a(jn, key), e.blocks));
                } else {
                    dm.a(jn, e.bean);
                    dm.a(jn, key, e.blocks);
                    events.add(key);
                }
                added++;
            }

            // More Blocks
            Map<String, String> currentMoreBlocks = new HashMap<>();
            ArrayList<Pair<String, String>> moreBlockPairs = dm.i(jn);
            if (moreBlockPairs != null) for (Pair<String, String> mb : moreBlockPairs) currentMoreBlocks.put(baseName(mb.first), mb.first);
            for (JavaLogicConverter.MoreBlockDef mb : r.moreBlocks) {
                String existing = currentMoreBlocks.get(baseName(mb.name));
                if (existing == null) {
                    dm.a(jn, mb.name, mb.spec);
                    dm.a(jn, mb.name + "_moreBlock", mb.blocks);
                } else {
                    dm.a(jn, existing + "_moreBlock", replace ? mb.blocks : merge(dm.a(jn, existing + "_moreBlock"), mb.blocks));
                }
                added++;
            }

            // onCreate
            if (!r.initializeLogic.isEmpty()) {
                String key = "onCreate_initializeLogic";
                dm.a(jn, key, replace ? r.initializeLogic : merge(dm.a(jn, key), r.initializeLogic));
                added++;
            }
            dm.k();
        } catch (Exception e) {
            SketchwareUtil.toastError(activity.getString(R.string.code_import_failed, String.valueOf(e.getMessage())));
            return;
        }
        dialog.dismiss();
        onImported.run();
        SketchwareUtil.toast(activity.getString(R.string.code_import_done, added));
    }

    /**
     * Appends {@code added} at the end of the top-level chain of {@code current}, renumbering the new
     * blocks so their ids don't clash with the existing ones.
     */
    static ArrayList<BlockBean> merge(@Nullable ArrayList<BlockBean> current, ArrayList<BlockBean> added) {
        if (current == null || current.isEmpty()) return added;
        if (added.isEmpty()) return current;
        int maxId = 0;
        Map<String, BlockBean> byId = new HashMap<>();
        for (BlockBean b : current) {
            byId.put(b.id, b);
            maxId = Math.max(maxId, toInt(b.id));
        }
        int offset = maxId + 1 - minId(added);
        if (offset < 0) offset = 0;
        ArrayList<BlockBean> renumbered = new ArrayList<>();
        for (BlockBean original : added) {
            BlockBean b = original.clone();
            b.id = String.valueOf(toInt(b.id) + offset);
            if (b.nextBlock >= 0) b.nextBlock += offset;
            if (b.subStack1 >= 0) b.subStack1 += offset;
            if (b.subStack2 >= 0) b.subStack2 += offset;
            if (b.parameters != null) {
                ArrayList<String> parameters = new ArrayList<>();
                for (String p : b.parameters) {
                    if (p != null && p.length() > 1 && p.charAt(0) == '@' && isNumber(p.substring(1))) {
                        parameters.add("@" + (Integer.parseInt(p.substring(1)) + offset));
                    } else {
                        parameters.add(p);
                    }
                }
                b.parameters = parameters;
            }
            renumbered.add(b);
        }
        BlockBean head = head(renumbered);
        BlockBean tail = head(current);
        Set<String> visited = new HashSet<>();
        while (tail != null && tail.nextBlock >= 0 && visited.add(tail.id)) {
            BlockBean next = byId.get(String.valueOf(tail.nextBlock));
            if (next == null) break;
            tail = next;
        }
        ArrayList<BlockBean> merged = new ArrayList<>(current);
        if (tail != null && head != null) {
            tail.nextBlock = toInt(head.id);
        }
        merged.addAll(renumbered);
        return merged;
    }

    /** The first block that no other block refers to (the start of the top-level chain). */
    @Nullable
    private static BlockBean head(List<BlockBean> blocks) {
        Set<String> referenced = new HashSet<>();
        for (BlockBean b : blocks) {
            if (b.nextBlock >= 0) referenced.add(String.valueOf(b.nextBlock));
            if (b.subStack1 >= 0) referenced.add(String.valueOf(b.subStack1));
            if (b.subStack2 >= 0) referenced.add(String.valueOf(b.subStack2));
            if (b.parameters != null) {
                for (String p : b.parameters) {
                    if (p != null && p.length() > 1 && p.charAt(0) == '@') referenced.add(p.substring(1));
                }
            }
        }
        for (BlockBean b : blocks) if (!referenced.contains(b.id)) return b;
        return blocks.isEmpty() ? null : blocks.get(0);
    }

    private static int minId(List<BlockBean> blocks) {
        int min = Integer.MAX_VALUE;
        for (BlockBean b : blocks) min = Math.min(min, toInt(b.id));
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    private static boolean isNumber(String s) {
        if (s.isEmpty() || s.length() > 9) return false;
        for (int i = 0; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    private static int toInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }
}
