package pro.sketchware.gradle;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;

import androidx.annotation.Nullable;

import com.besome.sketch.lib.base.BaseAppCompatActivity;

import pro.sketchware.R;
import pro.sketchware.databinding.ActivityGradleBuildLogBinding;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Live log of the "Gradle Android" build.
 */
public class GradleBuildLogActivity extends BaseAppCompatActivity implements GradleBuildLog.Listener {

    private static final int MENU_COPY = 1;
    private ActivityGradleBuildLogBinding binding;

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityGradleBuildLogBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
        Menu menu = binding.toolbar.getMenu();
        MenuItem copy = menu.add(Menu.NONE, MENU_COPY, Menu.NONE, R.string.gradle_build_log_copy);
        copy.setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == MENU_COPY) {
                ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (clipboard != null) {
                    clipboard.setPrimaryClip(ClipData.newPlainText("Gradle build log", GradleBuildLog.getLog()));
                    SketchwareUtil.toast(getString(R.string.gradle_build_log_copied));
                }
                return true;
            }
            return false;
        });
    }

    @Override
    public void onStart() {
        super.onStart();
        GradleBuildLog.addListener(this);
    }

    @Override
    public void onStop() {
        GradleBuildLog.removeListener(this);
        super.onStop();
    }

    @Override
    public void onLogChanged(String fullLog, GradleBuildLog.State state) {
        if (binding == null) return;
        boolean empty = fullLog.isEmpty();
        binding.log.setText(empty ? getString(R.string.gradle_build_log_empty) : fullLog);
        binding.progress.setVisibility(state == GradleBuildLog.State.RUNNING ? View.VISIBLE : View.GONE);
        if (state == GradleBuildLog.State.SUCCESS || state == GradleBuildLog.State.FAILED) {
            binding.toolbar.setSubtitle(state == GradleBuildLog.State.SUCCESS ? "BUILD SUCCESSFUL" : "BUILD FAILED");
        } else if (state == GradleBuildLog.State.RUNNING) {
            binding.toolbar.setSubtitle(null);
        }
        binding.scroll.post(() -> binding.scroll.fullScroll(View.FOCUS_DOWN));
    }
}
