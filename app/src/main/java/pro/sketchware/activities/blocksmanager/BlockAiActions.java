package pro.sketchware.activities.blocksmanager;

import android.app.Activity;
import android.graphics.Typeface;
import android.util.TypedValue;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.utility.OptionsBottomSheet;

/**
 * Sketchware Arena: AI actions on a block of the Block Manager (long press): modify it in the AI Block chat, send an
 * error to the AI to fix it, test it in a dummy project.
 */
public final class BlockAiActions {

    private BlockAiActions() {
    }

    private static int dp(Activity a, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, a.getResources().getDisplayMetrics());
    }

    /** Opens the block in the AI Block chat: the next messages change it. */
    public static void modify(@NonNull Activity activity, @NonNull String blocksPath, @NonNull Map<String, Object> block) {
        AiBlockChatActivity.start(activity, blocksPath, null, String.valueOf(block.get("name")), null);
    }

    /** The user pastes the error the block gives (build log, crash…), the AI fixes the block. */
    public static void fixError(@NonNull Activity activity, @NonNull String blocksPath, @NonNull Map<String, Object> block) {
        String name = String.valueOf(block.get("name"));
        OptionsBottomSheet.showTextInputDialog(activity, activity.getString(R.string.block_ai_fix_title, name),
                activity.getString(R.string.block_ai_fix_hint), null, true, text -> {
                    String error = text.trim();
                    if (error.isEmpty()) return activity.getString(R.string.block_ai_fix_needed);
                    AiBlockChatActivity.start(activity, blocksPath, null, name,
                            "This block gives this error. Find the cause and fix the block:\n" + error);
                    return null;
                });
    }

    /** Compiles the block in a dummy project and shows the result; errors can be sent to the AI. */
    public static void test(@NonNull Activity activity, @NonNull String blocksPath, @NonNull Map<String, Object> block) {
        test(activity, blocksPath, block, true);
    }

    /** @param allowFix offer "Fix with AI" (not for a translation: the chat changes the block's own code) */
    public static void test(@NonNull Activity activity, @NonNull String blocksPath, @NonNull Map<String, Object> block, boolean allowFix) {
        String name = String.valueOf(block.get("name"));
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 24), dp(activity, 8), dp(activity, 24), 0);
        TextView log = new TextView(activity);
        log.setTypeface(Typeface.MONOSPACE);
        log.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        box.addView(log);
        LinearProgressIndicator progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(activity, 12);
        box.addView(progress, lp);
        AlertDialog wait = new MaterialAlertDialogBuilder(activity)
                .setTitle(activity.getString(R.string.block_ai_testing, name))
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
        StringBuilder lines = new StringBuilder();
        new Thread(() -> {
            BlockTester.Result result = BlockTester.test(activity, block, line -> activity.runOnUiThread(() -> {
                lines.append(line).append('\n');
                log.setText(lines.toString().trim());
            }));
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (!wait.isShowing()) return; // cancelled
                wait.dismiss();
                showResult(activity, blocksPath, name, result, allowFix);
            });
        }, "block-test").start();
    }

    private static void showResult(Activity activity, String blocksPath, String name, BlockTester.Result result, boolean allowFix) {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(activity).setPositiveButton(android.R.string.ok, null);
        if (result.ok) {
            dialog.setIcon(R.drawable.ic_mtrl_check).setTitle(R.string.block_ai_test_ok_title)
                    .setMessage(activity.getString(R.string.block_ai_test_ok, name));
        } else if (result.skipped) {
            dialog.setTitle(R.string.block_ai_test_skipped_title).setMessage(result.errors);
        } else {
            TextView t = new TextView(activity);
            t.setText(result.errors);
            t.setTypeface(Typeface.MONOSPACE);
            t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
            t.setTextIsSelectable(true);
            t.setPadding(dp(activity, 24), dp(activity, 8), dp(activity, 24), dp(activity, 8));
            HorizontalScrollView hs = new HorizontalScrollView(activity);
            hs.addView(t);
            NestedScrollView vs = new NestedScrollView(activity);
            vs.addView(hs);
            dialog.setIcon(R.drawable.ic_mtrl_bug_report).setTitle(R.string.block_ai_test_errors_title).setView(vs);
            if (allowFix) dialog.setNeutralButton(R.string.block_ai_fix_with_ai, (d, w) -> AiBlockChatActivity.start(activity, blocksPath, null, name,
                            "The block doesn't compile in the test project. Fix these compiler errors:\n" + result.errors));
        }
        dialog.show();
    }
}
