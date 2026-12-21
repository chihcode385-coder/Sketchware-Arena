package pro.sketchware.web;

import android.app.Activity;
import android.content.Intent;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import mod.hey.studios.code.SrcCodeEditor;
import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetOptionsBinding;
import pro.sketchware.databinding.ItemSheetOptionBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: the code of a web project — one JavaScript file per screen plus the user's other files
 * (style.css, common.js, data…). Tapping a file opens it in the code editor.
 */
public final class WebFilesSheet {

    private WebFilesSheet() {
    }

    /** Opens the JavaScript file of a screen in the code editor (created the first time). */
    public static void openJs(@NonNull Activity activity, @NonNull String scId, @NonNull String screen) {
        try {
            open(activity, scId, WebProject.ensureJs(scId, screen));
        } catch (IOException e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    static void open(@NonNull Activity activity, @NonNull String scId, @NonNull File file) {
        Intent intent = new Intent(activity, SrcCodeEditor.class);
        intent.putExtra("title", file.getName());
        intent.putExtra("content", file.getAbsolutePath());
        intent.putExtra("sc_id", scId);
        activity.startActivity(intent);
    }

    public static void show(@NonNull Activity activity, @NonNull String scId, @Nullable Runnable onPreview) {
        BottomSheetDialog dialog = new BottomSheetDialog(activity);
        BottomSheetOptionsBinding binding = BottomSheetOptionsBinding.inflate(LayoutInflater.from(activity));
        dialog.setContentView(binding.getRoot());
        binding.title.setText(R.string.web_files_title);
        binding.subtitle.setText(activity.getString(R.string.web_files_subtitle, WebProject.codeDir(scId).getAbsolutePath()));

        List<String> screens = WebProject.screens(scId);
        List<File> files = new ArrayList<>();
        for (String s : screens) files.add(WebProject.jsFile(scId, s));
        File[] others = WebProject.codeDir(scId).listFiles();
        if (others != null) {
            Arrays.sort(others, (a, b) -> a.getName().compareToIgnoreCase(b.getName()));
            for (File f : others) if (f.isFile() && !files.contains(f)) files.add(f);
        }

        if (onPreview != null) {
            add(activity, binding, R.drawable.ic_mtrl_web, activity.getString(R.string.web_preview_title),
                    activity.getString(R.string.web_preview_desc), v -> {
                        dialog.dismiss();
                        onPreview.run();
                    });
        }
        for (File f : files) {
            String screen = f.getName().endsWith(".js") ? f.getName().substring(0, f.getName().length() - 3) : null;
            boolean isScreen = screen != null && screens.contains(screen);
            String desc = isScreen ? activity.getString(R.string.web_files_screen_js, screen + ".html")
                    : f.isFile() ? pro.sketchware.projects.manager.ProjectFiles.formatSize(f.length()) : "";
            View item = add(activity, binding, isScreen ? R.drawable.ic_mtrl_code : R.drawable.ic_mtrl_file, f.getName(), desc, v -> {
                dialog.dismiss();
                if (isScreen) openJs(activity, scId, screen);
                else open(activity, scId, f);
            });
            if (!isScreen) {
                item.setOnLongClickListener(v -> {
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(f.getName())
                            .setMessage(R.string.web_files_delete_confirm)
                            .setNegativeButton(R.string.common_word_cancel, null)
                            .setPositiveButton(R.string.common_word_delete, (d, w) -> {
                                //noinspection ResultOfMethodCallIgnored
                                f.delete();
                                dialog.dismiss();
                                show(activity, scId, onPreview);
                            })
                            .show();
                    return true;
                });
            }
        }
        add(activity, binding, R.drawable.ic_mtrl_add, activity.getString(R.string.web_files_new),
                activity.getString(R.string.web_files_new_desc), v -> {
                    dialog.dismiss();
                    newFile(activity, scId);
                });
        dialog.show();
    }

    private static View add(Activity activity, BottomSheetOptionsBinding binding, int icon, String title, String desc,
                            View.OnClickListener click) {
        ItemSheetOptionBinding item = ItemSheetOptionBinding.inflate(LayoutInflater.from(activity), binding.optionsContainer, false);
        item.icon.setImageResource(icon);
        item.optionTitle.setText(title);
        item.optionDesc.setText(desc);
        item.optionDesc.setVisibility(desc == null || desc.isEmpty() ? View.GONE : View.VISIBLE);
        item.getRoot().setOnClickListener(click);
        binding.optionsContainer.addView(item.getRoot());
        return item.getRoot();
    }

    private static void newFile(Activity activity, String scId) {
        EditText input = new EditText(activity);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setHint("style.css");
        input.setSingleLine(true);
        FrameLayout box = new FrameLayout(activity);
        int pad = (int) (20 * activity.getResources().getDisplayMetrics().density);
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(input);
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.web_files_new)
                .setMessage(R.string.web_files_new_message)
                .setView(box)
                .setNegativeButton(R.string.common_word_cancel, null)
                .setPositiveButton(R.string.common_word_create, (d, w) -> {
                    String name = input.getText().toString().trim();
                    if (name.isEmpty()) name = "style.css";
                    if (!name.matches("[A-Za-z0-9_.\\-]+") || name.startsWith(".")) {
                        SketchwareUtil.toastError(activity.getString(R.string.web_files_bad_name));
                        return;
                    }
                    File f = new File(WebProject.codeDir(scId), name);
                    try {
                        if (!f.isFile()) WebProject.write(f, starter(name));
                        open(activity, scId, f);
                    } catch (IOException e) {
                        SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    }
                })
                .show();
    }

    private static String starter(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        if (n.equals("style.css")) return "/* style.css — your CSS, linked by every page after the generated CSS */\n\n";
        if (n.equals("common.js")) return "// common.js — loaded by every page before the page's own JavaScript\n\n";
        if (n.endsWith(".css")) return "/* " + name + " — link it from your JavaScript or a page */\n\n";
        if (n.endsWith(".js")) return "// " + name + "\n\n";
        if (n.endsWith(".json")) return "{}\n";
        if (n.endsWith(".html")) return "<!DOCTYPE html>\n<html>\n<head>\n<meta charset=\"utf-8\">\n"
                + "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n<title></title>\n</head>\n<body>\n\n</body>\n</html>\n";
        return "";
    }
}
