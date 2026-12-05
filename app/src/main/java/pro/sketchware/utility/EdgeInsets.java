package pro.sketchware.utility;

import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/**
 * Applies system bar insets for edge-to-edge screens: the app bar gets top/side padding, the scrolling
 * content gets bottom padding and the FAB is lifted above the navigation bar.
 */
public final class EdgeInsets {

    private EdgeInsets() {
    }

    public static void apply(@NonNull View appBar, @Nullable View scrollingContent, @Nullable View fab) {
        {
            int left = appBar.getPaddingLeft();
            int top = appBar.getPaddingTop();
            int right = appBar.getPaddingRight();
            int bottom = appBar.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(appBar, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(left + insets.left, top + insets.top, right + insets.right, bottom);
                return i;
            });
        }
        if (scrollingContent != null) {
            int left = scrollingContent.getPaddingLeft();
            int top = scrollingContent.getPaddingTop();
            int right = scrollingContent.getPaddingRight();
            int bottom = scrollingContent.getPaddingBottom();
            ViewCompat.setOnApplyWindowInsetsListener(scrollingContent, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                v.setPadding(left + insets.left, top, right + insets.right, bottom + insets.bottom);
                return i;
            });
        }
        if (fab != null && fab.getLayoutParams() instanceof ViewGroup.MarginLayoutParams params) {
            int bottomMargin = params.bottomMargin;
            int endMargin = params.getMarginEnd();
            ViewCompat.setOnApplyWindowInsetsListener(fab, (v, i) -> {
                Insets insets = i.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
                ViewGroup.MarginLayoutParams lp = (ViewGroup.MarginLayoutParams) v.getLayoutParams();
                lp.bottomMargin = bottomMargin + insets.bottom;
                lp.setMarginEnd(endMargin + Math.max(insets.left, insets.right));
                v.setLayoutParams(lp);
                return i;
            });
        }
    }
}
