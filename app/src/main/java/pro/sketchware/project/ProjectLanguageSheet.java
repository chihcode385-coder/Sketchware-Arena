package pro.sketchware.project;

import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

import com.google.android.material.bottomsheet.BottomSheetDialog;

import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetOptionsBinding;
import pro.sketchware.databinding.ItemSheetOptionBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Bottom sheet for choosing the programming language of a new project.
 */
public class ProjectLanguageSheet {

    public interface OnLanguageSelected {
        void onSelected(@NonNull String language);
    }

    private static final String[] LANGUAGES = {
            ProjectLanguage.JAVA,
            ProjectLanguage.KOTLIN,
            ProjectLanguage.FLUTTER,
            ProjectLanguage.WEB
    };

    public static void show(@NonNull Context context, @NonNull String current, @NonNull OnLanguageSelected callback) {
        BottomSheetDialog dialog = new BottomSheetDialog(context);
        BottomSheetOptionsBinding binding = BottomSheetOptionsBinding.inflate(LayoutInflater.from(context));
        dialog.setContentView(binding.getRoot());

        binding.title.setText(R.string.project_language_sheet_title);
        binding.title.setVisibility(View.VISIBLE);
        binding.subtitle.setText(R.string.project_language_sheet_subtitle);
        binding.subtitle.setVisibility(View.VISIBLE);

        float density = context.getResources().getDisplayMetrics().density;
        for (int i = 0; i < LANGUAGES.length; i++) {
            String language = LANGUAGES[i];
            boolean available = ProjectLanguage.isAvailable(language);
            ItemSheetOptionBinding item = ItemSheetOptionBinding.inflate(LayoutInflater.from(context), binding.optionsContainer, false);
            item.icon.setImageResource(ProjectLanguage.getIcon(language));
            item.optionTitle.setText(ProjectLanguage.getTitle(language));
            item.optionDesc.setText(ProjectLanguage.getDescription(language));
            item.optionDesc.setVisibility(View.VISIBLE);

            int background;
            if (i == 0) {
                background = R.drawable.project_item_shape_top;
            } else if (i == LANGUAGES.length - 1) {
                background = R.drawable.project_item_shape_bottom;
            } else {
                background = R.drawable.project_item_shape_middle;
            }
            item.getRoot().setBackgroundResource(background);

            if (language.equals(current)) {
                ImageView check = new ImageView(context);
                check.setImageResource(R.drawable.ic_mtrl_check);
                int size = (int) (24 * density);
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
                params.setMarginStart((int) (12 * density));
                check.setLayoutParams(params);
                item.getRoot().addView(check);
            }

            if (!available) {
                item.getRoot().setAlpha(0.5f);
            }
            item.getRoot().setOnClickListener(v -> {
                if (!available) {
                    SketchwareUtil.toast(context.getString(R.string.project_language_coming_soon));
                    return;
                }
                dialog.dismiss();
                callback.onSelected(language);
            });
            binding.optionsContainer.addView(item.getRoot());
        }
        dialog.show();
    }
}
