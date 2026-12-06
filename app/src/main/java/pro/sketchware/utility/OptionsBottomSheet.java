package pro.sketchware.utility;

import android.content.Context;
import android.text.InputType;
import android.view.LayoutInflater;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.List;

import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetOptionsBinding;
import pro.sketchware.databinding.DialogTextInputBinding;
import pro.sketchware.databinding.ItemSheetOptionBinding;

/**
 * Small builder for "list of options" bottom sheets, styled like the other Sketchware Arena sheets.
 */
public class OptionsBottomSheet {

    private final Context context;
    private final List<Option> options = new ArrayList<>();
    private CharSequence title;
    private CharSequence subtitle;

    public OptionsBottomSheet(@NonNull Context context) {
        this.context = context;
    }

    public OptionsBottomSheet setTitle(@Nullable CharSequence title) {
        this.title = title;
        return this;
    }

    public OptionsBottomSheet setSubtitle(@Nullable CharSequence subtitle) {
        this.subtitle = subtitle;
        return this;
    }

    public OptionsBottomSheet addOption(@DrawableRes int icon, @StringRes int title, @StringRes int description, @NonNull Runnable action) {
        options.add(new Option(icon, context.getString(title), description == 0 ? null : context.getString(description), action));
        return this;
    }

    public OptionsBottomSheet addOption(@DrawableRes int icon, @NonNull CharSequence title, @Nullable CharSequence description, @NonNull Runnable action) {
        options.add(new Option(icon, title.toString(), description == null ? null : description.toString(), action));
        return this;
    }

    public void show() {
        BottomSheetDialog dialog = new BottomSheetDialog(context);
        BottomSheetOptionsBinding binding = BottomSheetOptionsBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());

        binding.title.setText(title);
        binding.title.setVisibility(title == null ? View.GONE : View.VISIBLE);
        binding.subtitle.setText(subtitle);
        binding.subtitle.setVisibility(subtitle == null ? View.GONE : View.VISIBLE);

        for (int i = 0; i < options.size(); i++) {
            Option option = options.get(i);
            ItemSheetOptionBinding item = ItemSheetOptionBinding.inflate(LayoutInflater.from(context), binding.optionsContainer, false);
            item.icon.setImageResource(option.icon);
            item.optionTitle.setText(option.title);
            item.optionDesc.setText(option.description);
            item.optionDesc.setVisibility(option.description == null ? View.GONE : View.VISIBLE);
            int background;
            if (options.size() == 1) {
                background = R.drawable.project_item_shape_alone;
            } else if (i == 0) {
                background = R.drawable.project_item_shape_top;
            } else if (i == options.size() - 1) {
                background = R.drawable.project_item_shape_bottom;
            } else {
                background = R.drawable.project_item_shape_middle;
            }
            item.getRoot().setBackgroundResource(background);
            item.getRoot().setOnClickListener(v -> {
                dialog.dismiss();
                option.action.run();
            });
            binding.optionsContainer.addView(item.getRoot());
        }
        dialog.show();
    }

    private record Option(int icon, String title, String description, Runnable action) {
    }

    // ------------------------------------------------------------------ text input dialog

    public interface TextCallback {
        /**
         * @return an error message to show in the field, or null to accept the value and close the dialog
         */
        @Nullable
        String onText(@NonNull String text);
    }

    /**
     * Shows a dialog with one text field.
     */
    public static void showTextInputDialog(@NonNull Context context, @NonNull CharSequence title, @NonNull CharSequence hint,
                                           @Nullable String initialValue, boolean multiLine, @NonNull TextCallback callback) {
        DialogTextInputBinding binding = DialogTextInputBinding.inflate(LayoutInflater.from(context));
        binding.textInputLayout.setHint(hint);
        if (multiLine) {
            binding.inputText.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            binding.inputText.setMinLines(2);
            binding.inputText.setMaxLines(8);
        } else {
            binding.inputText.setInputType(InputType.TYPE_CLASS_TEXT);
            binding.inputText.setSingleLine(true);
            binding.inputText.setImeOptions(EditorInfo.IME_ACTION_DONE);
        }
        if (initialValue != null) {
            binding.inputText.setText(initialValue);
            if (!multiLine) {
                int dot = initialValue.lastIndexOf('.');
                binding.inputText.setSelection(0, dot > 0 ? dot : initialValue.length());
            }
        }

        androidx.appcompat.app.AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setTitle(title)
                .setView(binding.getRoot())
                .setPositiveButton(R.string.common_word_save, null)
                .setNegativeButton(R.string.common_word_cancel, null)
                .create();
        dialog.setOnShowListener(d -> {
            View.OnClickListener submit = v -> {
                String text = binding.inputText.getText() == null ? "" : binding.inputText.getText().toString();
                String error = callback.onText(text);
                if (error == null) {
                    dialog.dismiss();
                } else {
                    binding.textInputLayout.setError(error);
                }
            };
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE).setOnClickListener(submit);
            if (!multiLine) {
                binding.inputText.setOnEditorActionListener((v, actionId, event) -> {
                    submit.onClick(v);
                    return true;
                });
            }
            binding.inputText.requestFocus();
        });
        if (dialog.getWindow() != null) {
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        }
        dialog.show();
    }
}
