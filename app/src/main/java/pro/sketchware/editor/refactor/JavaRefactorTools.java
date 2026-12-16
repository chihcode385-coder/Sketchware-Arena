package pro.sketchware.editor.refactor;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.text.Editable;
import android.text.InputType;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextWatcher;
import android.text.style.StyleSpan;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

import a.a.a.wq;
import io.github.rosemoe.sora.text.CharPosition;
import io.github.rosemoe.sora.text.Content;
import io.github.rosemoe.sora.widget.CodeEditor;
import mod.hey.studios.build.BuildSettings;
import mod.hey.studios.code.SrcCodeEditor;
import pro.sketchware.R;
import pro.sketchware.editor.codeassist.ClasspathIndex;
import pro.sketchware.editor.codeassist.CodeAssistProject;
import pro.sketchware.editor.codeassist.java.JavaProblemFinder;
import pro.sketchware.editor.codeassist.java.JavaRefactoring;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Find Usages, Go to Definition and Rename Symbol in the Java code editor (Android Studio's Alt+F7, Ctrl+B and
 * Shift+F6). The project's Java files are searched; the code Sketchware generates from blocks is searched too, but
 * never changed (the next build would overwrite it).
 */
public final class JavaRefactorTools {

    private static final int MAX_FILES = 600;

    private final Activity activity;
    private final CodeEditor editor;
    @Nullable
    private final String scId;
    private final File file;
    private final CodeAssistProject project;
    private final long level;
    @Nullable
    private final File generatedRoot;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "java-refactor");
        t.setDaemon(true);
        return t;
    });

    private JavaRefactorTools(Activity activity, CodeEditor editor, @Nullable String scId, File file) {
        this.activity = activity;
        this.editor = editor;
        this.file = file.getAbsoluteFile();
        project = CodeAssistProject.get(scId, file);
        this.scId = project.scId;
        String javaVersion = BuildSettings.SETTING_JAVA_VERSION_1_7;
        File generated = null;
        if (this.scId != null && !this.scId.isEmpty()) {
            try {
                javaVersion = new BuildSettings(this.scId).getValue(BuildSettings.SETTING_JAVA_VERSION, BuildSettings.SETTING_JAVA_VERSION_1_7);
            } catch (Throwable ignored) {
            }
            generated = new File(wq.d(this.scId)).getAbsoluteFile();
        }
        level = JavaProblemFinder.level(javaVersion);
        generatedRoot = generated;
    }

    /** For a Java file of a project; null when it isn't one. */
    @Nullable
    public static JavaRefactorTools attach(Activity activity, CodeEditor editor, @Nullable String scId, @Nullable File file) {
        if (file == null || !file.getName().endsWith(".java")) return null;
        return new JavaRefactorTools(activity, editor, scId, file);
    }

    public void shutdown() {
        worker.shutdownNow();
    }

    // ------------------------------------------------------------------ actions

    public void findUsages() {
        withSymbol(R.string.jrefactor_find_usages, symbol -> searchUsages(symbol, result -> showUsages(symbol, result)));
    }

    public void goToDefinition() {
        withSymbol(R.string.jrefactor_go_to_definition, symbol -> {
            if (symbol.library) {
                info(R.string.jrefactor_go_to_definition, activity.getString(R.string.jrefactor_in_library, symbol.description));
                return;
            }
            searchUsages(symbol, result -> {
                JavaRefactoring.Occurrence declaration = JavaRefactoring.declaration(result);
                if (declaration == null) {
                    SketchwareUtil.toast(activity.getString(R.string.jrefactor_no_declaration));
                } else {
                    open(declaration);
                }
            });
        });
    }

    public void rename() {
        withSymbol(R.string.jrefactor_rename, symbol -> {
            if (symbol.library) {
                info(R.string.jrefactor_rename, activity.getString(R.string.jrefactor_cant_rename_library, symbol.description));
                return;
            }
            if (symbol.overridesLibrary) {
                info(R.string.jrefactor_rename, activity.getString(R.string.jrefactor_cant_rename_override, symbol.description));
                return;
            }
            askNewName(symbol);
        });
    }

    // ------------------------------------------------------------------ steps

    private interface SymbolCallback {
        void on(JavaRefactoring.Symbol symbol);
    }

    private interface UsagesCallback {
        void on(JavaRefactoring.Result result);
    }

    private void withSymbol(int titleRes, SymbolCallback callback) {
        String text = editor.getText().toString();
        int offset = editor.getCursor().getLeft();
        Progress progress = new Progress(titleRes);
        worker.execute(() -> {
            JavaRefactoring.Symbol symbol = null;
            Throwable error = null;
            try {
                symbol = JavaRefactoring.symbolAt(index(), project.sourceRoots, file, text, offset, level);
            } catch (Throwable t) {
                error = t;
            }
            JavaRefactoring.Symbol found = symbol;
            Throwable failure = error;
            activity.runOnUiThread(() -> {
                if (!progress.close()) return;
                if (failure != null) {
                    SketchwareUtil.toastError(String.valueOf(failure));
                } else if (found == null) {
                    SketchwareUtil.toast(activity.getString(R.string.jrefactor_no_symbol));
                } else {
                    callback.on(found);
                }
            });
        });
    }

    private void searchUsages(JavaRefactoring.Symbol symbol, UsagesCallback callback) {
        String text = editor.getText().toString();
        Progress progress = new Progress(R.string.jrefactor_searching);
        worker.execute(() -> {
            JavaRefactoring.Result result = null;
            Throwable error = null;
            try {
                result = JavaRefactoring.usages(index(), project.sourceRoots, symbol, projectFiles(), file, text, level,
                        progress::isCancelled);
            } catch (Throwable t) {
                error = t;
            }
            JavaRefactoring.Result found = result;
            Throwable failure = error;
            activity.runOnUiThread(() -> {
                if (!progress.close()) return;
                if (failure != null) {
                    SketchwareUtil.toastError(String.valueOf(failure));
                } else {
                    callback.on(found);
                }
            });
        });
    }

    private ClasspathIndex index() {
        return project.index();
    }

    /** The project's Java files: the first copy of a path wins (custom Java before the generated copy of it). */
    private List<File> projectFiles() {
        Map<String, File> byRelative = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        for (File root : project.sourceRoots) collect(root, root, byRelative, seen);
        return new ArrayList<>(byRelative.values());
    }

    private static void collect(File root, File dir, Map<String, File> out, Set<String> seen) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File child : children) {
            if (out.size() >= MAX_FILES) return;
            if (child.isDirectory()) {
                if (!child.getName().startsWith(".")) collect(root, child, out, seen);
            } else if (child.getName().endsWith(".java")) {
                String absolute;
                try {
                    absolute = child.getCanonicalPath();
                } catch (IOException e) {
                    absolute = child.getAbsolutePath();
                }
                if (!seen.add(absolute)) continue;
                String relative = child.getAbsolutePath().substring(root.getAbsolutePath().length());
                if (!out.containsKey(relative)) out.put(relative, child.getAbsoluteFile());
            }
        }
    }

    private boolean isGenerated(File f) {
        return generatedRoot != null && f.getAbsolutePath().startsWith(generatedRoot.getPath() + File.separator);
    }

    private boolean isCurrent(File f) {
        return f.getAbsoluteFile().equals(file);
    }

    // ------------------------------------------------------------------ usages list

    private void showUsages(JavaRefactoring.Symbol symbol, JavaRefactoring.Result result) {
        List<Object> rows = new ArrayList<>();
        File last = null;
        int files = 0;
        for (JavaRefactoring.Occurrence o : result.occurrences) {
            if (!o.file.equals(last)) {
                rows.add(o.file);
                last = o.file;
                files++;
            }
            rows.add(o);
        }
        int secondary = MaterialColors.getColor(editor, android.R.attr.textColorSecondary);
        int primary = MaterialColors.getColor(editor, androidx.appcompat.R.attr.colorPrimary);
        int pad = SketchwareUtil.dpToPx(16);
        ArrayAdapter<Object> adapter = new ArrayAdapter<Object>(activity, 0, rows) {
            @Override
            public boolean isEnabled(int position) {
                return getItem(position) instanceof JavaRefactoring.Occurrence;
            }

            @Override
            public boolean areAllItemsEnabled() {
                return false;
            }

            @NonNull
            @Override
            public View getView(int position, @Nullable View convertView, @NonNull ViewGroup parent) {
                TextView view = convertView instanceof TextView ? (TextView) convertView : new TextView(activity);
                Object item = getItem(position);
                if (item instanceof File f) {
                    view.setPadding(pad, SketchwareUtil.dpToPx(12), pad, SketchwareUtil.dpToPx(4));
                    view.setTypeface(Typeface.DEFAULT_BOLD);
                    view.setTextSize(14);
                    view.setTextColor(primary);
                    view.setSingleLine(true);
                    view.setText(isGenerated(f) ? activity.getString(R.string.jrefactor_generated_file, f.getName()) : f.getName());
                } else {
                    JavaRefactoring.Occurrence o = (JavaRefactoring.Occurrence) item;
                    view.setPadding(pad + SketchwareUtil.dpToPx(8), SketchwareUtil.dpToPx(6), pad, SketchwareUtil.dpToPx(6));
                    view.setTypeface(Typeface.MONOSPACE);
                    view.setTextSize(13);
                    view.setTextColor(MaterialColors.getColor(editor, android.R.attr.textColorPrimary));
                    view.setSingleLine(false);
                    view.setMaxLines(2);
                    SpannableStringBuilder sb = new SpannableStringBuilder();
                    sb.append(String.valueOf(o.line)).append("  ");
                    int s = sb.length();
                    String tag = o.declaration ? activity.getString(R.string.jrefactor_tag_declaration)
                            : o.write ? activity.getString(R.string.jrefactor_tag_write) : "";
                    if (!tag.isEmpty()) {
                        sb.append(tag).append("  ");
                        sb.setSpan(new StyleSpan(Typeface.BOLD), s, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    }
                    sb.append(o.lineText);
                    view.setText(sb);
                }
                return view;
            }
        };
        ListView list = new ListView(activity);
        list.setAdapter(adapter);
        list.setDivider(null);
        TextView header = new TextView(activity);
        header.setPadding(pad, SketchwareUtil.dpToPx(4), pad, SketchwareUtil.dpToPx(4));
        header.setTextColor(secondary);
        header.setTextSize(13);
        header.setText(activity.getString(R.string.jrefactor_usages_summary, symbol.description,
                result.occurrences.size(), files));
        list.addHeaderView(header, null, false);

        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.jrefactor_usages_title, symbol.name))
                .setView(list)
                .setNegativeButton(R.string.common_word_close, null);
        if (symbol.isRenamable()) builder.setPositiveButton(R.string.jrefactor_rename, (d, w) -> askNewName(symbol));
        AlertDialog dialog = builder.show();
        list.setOnItemClickListener((parent, view, position, id) -> {
            Object item = parent.getItemAtPosition(position);
            if (item instanceof JavaRefactoring.Occurrence o) {
                dialog.dismiss();
                open(o);
            }
        });
    }

    /** Selects the name in this editor, or opens the other file at its line. */
    private void open(JavaRefactoring.Occurrence o) {
        if (isCurrent(o.file)) {
            select(o.start, o.end);
            return;
        }
        Intent intent;
        if (isGenerated(o.file) && scId != null) {
            // code generated from the blocks: the read-only viewer of the generated sources
            intent = new Intent(activity, com.besome.sketch.common.SrcViewerActivity.class);
            intent.putExtra("sc_id", scId);
            intent.putExtra("current", o.file.getName());
            intent.putExtra(com.besome.sketch.common.SrcViewerActivity.EXTRA_LINE, o.line);
        } else {
            intent = new Intent(activity, SrcCodeEditor.class);
            intent.putExtra("java", "");
            intent.putExtra("title", o.file.getName());
            intent.putExtra("content", o.file.getAbsolutePath());
            if (scId != null) intent.putExtra("sc_id", scId);
            intent.putExtra(SrcCodeEditor.EXTRA_LINE, o.line);
        }
        activity.startActivity(intent);
    }

    private void select(int start, int end) {
        try {
            Content content = editor.getText();
            int length = content.length();
            CharPosition s = content.getIndexer().getCharPosition(Math.min(start, length));
            CharPosition e = content.getIndexer().getCharPosition(Math.min(end, length));
            editor.setSelectionRegion(s.line, s.column, e.line, e.column);
            editor.ensureSelectionVisible();
        } catch (Exception ignored) {
        }
    }

    // ------------------------------------------------------------------ rename

    private void askNewName(JavaRefactoring.Symbol symbol) {
        if (symbol.kind == JavaRefactoring.TYPE && !symbol.declaringType.contains("$")
                && symbol.declaringType.substring(symbol.declaringType.lastIndexOf('.') + 1)
                .equals(file.getName().replace(".java", ""))) {
            info(R.string.jrefactor_rename, activity.getString(R.string.jrefactor_cant_rename_this_class, symbol.name));
            return;
        }
        int pad = SketchwareUtil.dpToPx(20);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, SketchwareUtil.dpToPx(8), pad, 0);
        TextView what = new TextView(activity);
        what.setText(symbol.description);
        what.setTextColor(MaterialColors.getColor(editor, android.R.attr.textColorSecondary));
        what.setPadding(0, 0, 0, SketchwareUtil.dpToPx(8));
        box.addView(what);
        TextInputLayout layout = new TextInputLayout(activity);
        layout.setHint(activity.getString(R.string.jrefactor_new_name));
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        input.setTypeface(Typeface.MONOSPACE);
        input.setText(symbol.name);
        input.setSelectAllOnFocus(true);
        layout.addView(input);
        box.addView(layout);

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.jrefactor_rename)
                .setView(box)
                .setPositiveButton(R.string.jrefactor_rename, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
        View ok = dialog.getButton(Dialog.BUTTON_POSITIVE);
        Runnable validate = () -> {
            String name = String.valueOf(input.getText()).trim();
            boolean valid = JavaRefactoring.isValidName(name);
            layout.setError(valid || name.isEmpty() ? null : activity.getString(R.string.jrefactor_invalid_name));
            ok.setEnabled(valid && !name.equals(symbol.name));
        };
        input.addTextChangedListener(new TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(Editable s) {
                validate.run();
            }
        });
        validate.run();
        input.requestFocus();
        ok.setOnClickListener(v -> {
            String name = String.valueOf(input.getText()).trim();
            dialog.dismiss();
            searchUsages(symbol, result -> confirmRename(symbol, result, name));
        });
    }

    private void confirmRename(JavaRefactoring.Symbol symbol, JavaRefactoring.Result result, String newName) {
        List<JavaRefactoring.Occurrence> editable = new ArrayList<>();
        int generated = 0;
        Set<File> files = new HashSet<>();
        boolean onlyHere = true;
        for (JavaRefactoring.Occurrence o : result.occurrences) {
            if (isGenerated(o.file) && !isCurrent(o.file)) {
                generated++;
                continue;
            }
            editable.add(o);
            files.add(o.file);
            if (!isCurrent(o.file)) onlyHere = false;
        }
        if (editable.isEmpty()) {
            info(R.string.jrefactor_rename, activity.getString(R.string.jrefactor_nothing_to_rename));
            return;
        }
        boolean checkHere = onlyHere;
        String text = editor.getText().toString();
        Progress progress = new Progress(R.string.jrefactor_checking);
        int generatedCount = generated;
        worker.execute(() -> {
            // a rename inside this file only: compare the errors before and after (a clash with another name)
            int newErrors = 0;
            if (checkHere) {
                try {
                    String renamed = JavaRefactoring.applyRename(text, file, editable, newName);
                    newErrors = errors(renamed) - errors(text);
                } catch (Throwable ignored) {
                }
            }
            int clash = Math.max(0, newErrors);
            activity.runOnUiThread(() -> {
                if (!progress.close()) return;
                StringBuilder message = new StringBuilder(activity.getString(R.string.jrefactor_confirm,
                        symbol.name, newName, editable.size(), files.size()));
                if (generatedCount > 0) {
                    message.append("\n\n").append(activity.getString(R.string.jrefactor_generated_warning, generatedCount));
                }
                if (clash > 0) {
                    message.append("\n\n").append(activity.getString(R.string.jrefactor_clash_warning, clash));
                }
                new MaterialAlertDialogBuilder(activity)
                        .setTitle(R.string.jrefactor_rename)
                        .setMessage(message)
                        .setPositiveButton(R.string.jrefactor_rename, (d, w) -> applyRename(symbol, editable, newName))
                        .setNegativeButton(R.string.common_word_cancel, null)
                        .show();
            });
        });
    }

    private int errors(String text) {
        int n = 0;
        for (JavaProblemFinder.Found f : JavaProblemFinder.find(index(), project.sourceRoots, file, text, false, level)) {
            if (f.error) n++;
        }
        return n;
    }

    private void applyRename(JavaRefactoring.Symbol symbol, List<JavaRefactoring.Occurrence> occurrences, String newName) {
        // this file: one undoable edit
        List<JavaRefactoring.Occurrence> here = new ArrayList<>();
        Map<File, List<JavaRefactoring.Occurrence>> others = new LinkedHashMap<>();
        for (JavaRefactoring.Occurrence o : occurrences) {
            if (isCurrent(o.file)) {
                here.add(o);
            } else {
                List<JavaRefactoring.Occurrence> list = others.get(o.file);
                if (list == null) others.put(o.file, list = new ArrayList<>());
                list.add(o);
            }
        }
        String current = editor.getText().toString();
        Content content = editor.getText();
        if (!here.isEmpty()) {
            content.beginBatchEdit();
            try {
                for (int i = here.size() - 1; i >= 0; i--) {
                    JavaRefactoring.Occurrence o = here.get(i);
                    if (o.end > current.length() || !current.startsWith(symbol.name, o.start)) continue;
                    content.replace(o.start, o.end, newName);
                }
            } finally {
                content.endBatchEdit();
            }
        }
        int failed = 0;
        int changedFiles = here.isEmpty() ? 0 : 1;
        for (Map.Entry<File, List<JavaRefactoring.Occurrence>> entry : others.entrySet()) {
            File f = entry.getKey();
            try {
                String text = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
                String renamed = JavaRefactoring.applyRename(text, f, entry.getValue(), newName);
                Files.write(f.toPath(), renamed.getBytes(StandardCharsets.UTF_8));
                changedFiles++;
                // a top-level class keeps its file name
                if (symbol.kind == JavaRefactoring.TYPE && !symbol.declaringType.contains("$")
                        && f.getName().equals(symbol.name + ".java")) {
                    File target = new File(f.getParentFile(), newName + ".java");
                    if (!target.exists() && !f.renameTo(target)) failed++;
                }
            } catch (IOException e) {
                failed++;
            }
        }
        String done = activity.getString(R.string.jrefactor_done, occurrences.size(), changedFiles);
        if (failed > 0) {
            SketchwareUtil.toastError(done + " · " + activity.getString(R.string.jrefactor_failed_files, failed));
        } else {
            SketchwareUtil.toast(done);
        }
        if (!here.isEmpty() && !others.isEmpty()) {
            SketchwareUtil.toast(activity.getString(R.string.jrefactor_save_reminder));
        }
    }

    private void info(int titleRes, String message) {
        new MaterialAlertDialogBuilder(activity)
                .setTitle(titleRes)
                .setMessage(message)
                .setPositiveButton(android.R.string.ok, null)
                .show();
    }

    /** A small "working…" dialog that appears only when the work takes a moment, and can be cancelled. */
    private final class Progress {
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicBoolean finished = new AtomicBoolean();
        private AlertDialog dialog;
        private final Runnable show;

        Progress(int titleRes) {
            show = () -> {
                if (finished.get() || activity.isFinishing()) return;
                LinearLayout row = new LinearLayout(activity);
                row.setGravity(Gravity.CENTER_VERTICAL);
                int pad = SketchwareUtil.dpToPx(24);
                row.setPadding(pad, pad / 2, pad, 0);
                ProgressBar bar = new ProgressBar(activity);
                row.addView(bar, new LinearLayout.LayoutParams(SketchwareUtil.dpToPx(32), SketchwareUtil.dpToPx(32)));
                TextView label = new TextView(activity);
                label.setPadding(pad / 2, 0, 0, 0);
                label.setText(R.string.jrefactor_working);
                row.addView(label);
                dialog = new MaterialAlertDialogBuilder(activity)
                        .setTitle(titleRes)
                        .setView(row)
                        .setNegativeButton(R.string.common_word_cancel, (d, w) -> cancelled.set(true))
                        .setOnCancelListener(d -> cancelled.set(true))
                        .show();
            };
            editor.postDelayed(show, 350);
        }

        boolean isCancelled() {
            return cancelled.get();
        }

        /** @return false when the user cancelled */
        boolean close() {
            finished.set(true);
            editor.removeCallbacks(show);
            if (dialog != null && dialog.isShowing()) {
                try {
                    dialog.dismiss();
                } catch (Exception ignored) {
                }
            }
            return !cancelled.get() && !activity.isFinishing();
        }
    }
}
