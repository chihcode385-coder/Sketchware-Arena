package pro.sketchware.projects.manager;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ShortcutInfo;
import android.content.pm.ShortcutManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Icon;
import android.os.Build;

import androidx.annotation.Nullable;

import com.besome.sketch.design.DesignActivity;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;

import a.a.a.MapUtils;
import a.a.a.lC;
import a.a.a.wq;
import mod.hey.studios.project.ProjectTracker;
import pro.sketchware.R;
import pro.sketchware.activities.main.activities.MainActivity;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Home-screen shortcuts that open a project directly, plus dynamic launcher shortcuts (long-press the app icon) for the
 * most recently opened projects.
 */
public final class ProjectShortcuts {

    public static final String ACTION_OPEN_PROJECT = "pro.sketchware.action.OPEN_PROJECT";
    public static final String EXTRA_SC_ID = "sc_id";

    private ProjectShortcuts() {
    }

    private static Intent intent(Context context, String scId) {
        Intent intent = new Intent(context, MainActivity.class);
        intent.setAction(ACTION_OPEN_PROJECT);
        intent.putExtra(EXTRA_SC_ID, scId);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return intent;
    }

    private static Icon icon(Context context, String scId) {
        File iconFile = new File(wq.e() + File.separator + scId, "icon.png");
        Bitmap source = iconFile.isFile() ? BitmapFactory.decodeFile(iconFile.getAbsolutePath()) : null;
        if (source == null) {
            return Icon.createWithResource(context, R.mipmap.ic_launcher);
        }
        // adaptive icons crop ~1/3 of the bitmap: draw the project icon in the safe zone
        int size = 216;
        Bitmap out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(out);
        canvas.drawColor(0xFFFFFFFF);
        Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
        float inset = size * 0.22f;
        canvas.drawBitmap(source, new Rect(0, 0, source.getWidth(), source.getHeight()),
                new RectF(inset, inset, size - inset, size - inset), paint);
        return Icon.createWithAdaptiveBitmap(out);
    }

    @Nullable
    private static HashMap<String, Object> project(String scId) {
        for (HashMap<String, Object> p : lC.a()) if (scId.equals(MapUtils.c(p, "sc_id"))) return p;
        return null;
    }

    private static ShortcutInfo info(Context context, String scId, String name, int rank) {
        String label = name == null || name.isEmpty() ? scId : name;
        return new ShortcutInfo.Builder(context, "project-" + scId)
                .setShortLabel(label.length() > 24 ? label.substring(0, 23) + "…" : label)
                .setLongLabel(label)
                .setIcon(icon(context, scId))
                .setIntent(intent(context, scId))
                .setRank(rank)
                .build();
    }

    /** Asks the launcher to pin a shortcut for the project. */
    public static void pin(Activity activity, String scId, String name) {
        ShortcutManager manager = activity.getSystemService(ShortcutManager.class);
        if (manager == null || !manager.isRequestPinShortcutSupported()) {
            SketchwareUtil.toastError(activity.getString(R.string.pm_shortcut_unsupported));
            return;
        }
        PmUi.background(activity, activity.getString(R.string.pm_shortcut_creating), () -> info(activity, scId, name, 0), info -> {
            try {
                if (manager.requestPinShortcut(info, null)) {
                    SketchwareUtil.toast(activity.getString(R.string.pm_shortcut_requested));
                } else {
                    SketchwareUtil.toastError(activity.getString(R.string.pm_shortcut_unsupported));
                }
            } catch (Exception e) {
                SketchwareUtil.toastError(e.getMessage());
            }
        });
    }

    /** Publishes the most recent projects as dynamic launcher shortcuts. Background-safe. */
    public static void updateDynamic(Context context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N_MR1) return;
        try {
            ShortcutManager manager = context.getSystemService(ShortcutManager.class);
            if (manager == null) return;
            int max = Math.min(4, manager.getMaxShortcutCountPerActivity());
            List<ShortcutInfo> list = new ArrayList<>();
            List<String> recent = ProjectMeta.recentProjects(max);
            for (int i = 0; i < recent.size(); i++) {
                String scId = recent.get(i);
                HashMap<String, Object> p = project(scId);
                if (p == null || ProjectLock.isLocked(scId)) continue;
                list.add(info(context, scId, MapUtils.c(p, "my_ws_name"), i));
            }
            manager.setDynamicShortcuts(list);
        } catch (Exception ignored) {
        }
    }

    /** Disables the pinned shortcut of a deleted project. */
    public static void disable(Context context, String scId) {
        try {
            ShortcutManager manager = context.getSystemService(ShortcutManager.class);
            if (manager == null) return;
            List<String> ids = Collections.singletonList("project-" + scId);
            manager.removeDynamicShortcuts(ids);
            manager.disableShortcuts(ids, context.getString(R.string.pm_shortcut_deleted));
        } catch (Exception ignored) {
        }
    }

    /** Called by MainActivity: opens the project of a shortcut intent. Returns true when the intent was one. */
    public static boolean handle(Activity activity, @Nullable Intent intent) {
        if (intent == null || !ACTION_OPEN_PROJECT.equals(intent.getAction())) return false;
        String scId = intent.getStringExtra(EXTRA_SC_ID);
        intent.setAction(Intent.ACTION_MAIN);
        if (scId == null) return true;
        if (project(scId) == null) {
            SketchwareUtil.toastError(activity.getString(R.string.pm_shortcut_deleted));
            disable(activity, scId);
            return true;
        }
        ProjectLock.runUnlocked(activity, scId, () -> {
            Intent design = new Intent(activity, DesignActivity.class);
            ProjectTracker.setScId(scId);
            design.putExtra("sc_id", scId);
            design.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
            activity.startActivity(design);
        });
        return true;
    }
}
