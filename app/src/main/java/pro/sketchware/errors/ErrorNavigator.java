package pro.sketchware.errors;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;

import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.design.DesignActivity;
import com.besome.sketch.editor.LogicEditorActivity;

import java.util.ArrayList;

import a.a.a.jC;
import mod.hey.studios.code.SrcCodeEditor;
import pro.sketchware.R;
import pro.sketchware.crash.CrashBlockResolver;
import pro.sketchware.utility.SketchwareUtil;

/** Opens the place of a build error: the block, the event / More Block, the layout, the file... */
public final class ErrorNavigator {

    private ErrorNavigator() {
    }

    /** @return false if the error has no place to open */
    public static boolean open(Activity activity, String scId, ErrorLocator.Location loc, BuildErrorParser.BuildError error) {
        switch (loc.kind) {
            case BLOCK, EVENT -> {
                ProjectFileBean file = activityFile(scId, loc.javaName);
                if (file == null) return openSource(activity, scId, loc);
                String eventText = CrashBlockResolver.describeEvent(loc.target, loc.event);
                Intent intent = new Intent(activity, LogicEditorActivity.class);
                intent.putExtra("sc_id", scId);
                intent.putExtra("id", loc.target);
                intent.putExtra("event", loc.event);
                intent.putExtra("project_file", file);
                intent.putExtra("event_text", eventText);
                if (loc.blockId != null) {
                    intent.putExtra(LogicEditorActivity.EXTRA_HIGHLIGHT_BLOCK, loc.blockId);
                    intent.putExtra(LogicEditorActivity.EXTRA_HIGHLIGHT_MESSAGE, firstLine(error.message)
                            + (loc.blockText != null ? "\n" + loc.blockText : ""));
                }
                activity.startActivity(intent);
                return true;
            }
            case ACTIVITY_SOURCE, SOURCE -> {
                return openSource(activity, scId, loc);
            }
            case CUSTOM_FILE, GRADLE_FILE -> {
                if (loc.file == null) return false;
                Intent intent = new Intent(activity, SrcCodeEditor.class);
                intent.putExtra("title", loc.file.getName());
                intent.putExtra("content", loc.file.getAbsolutePath());
                intent.putExtra("sc_id", scId);
                intent.putExtra(SrcCodeEditor.EXTRA_LINE, loc.line);
                activity.startActivity(intent);
                return true;
            }
            case LAYOUT -> {
                Bundle open = new Bundle();
                open.putString("kind", "layout");
                open.putString("xml", loc.xmlName);
                open.putInt("line", loc.line);
                if (error != null) open.putString("message", error.message);
                activity.startActivity(new Intent(activity, DesignActivity.class)
                        .putExtra("sc_id", scId)
                        .putExtra(DesignActivity.EXTRA_OPEN_LOCATION, open)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
                return true;
            }
            case MANIFEST -> {
                if (loc.file != null) {
                    Intent intent = new Intent(activity, SrcCodeEditor.class);
                    intent.putExtra("title", loc.file.getName());
                    intent.putExtra("content", loc.file.getAbsolutePath());
                    intent.putExtra("sc_id", scId);
                    intent.putExtra(SrcCodeEditor.EXTRA_LINE, loc.line);
                    activity.startActivity(intent);
                    return true;
                }
                Intent intent = new Intent(activity, mod.hilal.saif.activities.android_manifest.AndroidManifestInjection.class);
                intent.putExtra("sc_id", scId);
                intent.putExtra("file_name", ProjectFileBean.DEFAULT_JAVA_NAME);
                activity.startActivity(intent);
                return true;
            }
            default -> {
                return false;
            }
        }
    }

    /** Generated code of the last build, scrolled to the line. */
    public static boolean openSource(Activity activity, String scId, ErrorLocator.Location loc) {
        String name = loc.sourceName != null ? loc.sourceName : loc.javaName;
        if (name == null) {
            SketchwareUtil.toast(activity.getString(R.string.error_tree_nothing_to_open));
            return false;
        }
        Intent intent = new Intent(activity, com.besome.sketch.common.SrcViewerActivity.class);
        intent.putExtra("sc_id", scId);
        intent.putExtra("current", name);
        intent.putExtra(com.besome.sketch.common.SrcViewerActivity.EXTRA_LINE, loc.line);
        activity.startActivity(intent);
        return true;
    }

    private static ProjectFileBean activityFile(String scId, String javaName) {
        if (javaName == null) return null;
        try {
            ArrayList<ProjectFileBean> files = jC.b(scId).b();
            if (files != null) for (ProjectFileBean b : files) if (javaName.equals(b.getJavaName())) return b;
        } catch (Throwable ignored) {
        }
        return null;
    }

    static String firstLine(String s) {
        if (s == null) return "";
        int nl = s.indexOf('\n');
        return nl < 0 ? s : s.substring(0, nl);
    }
}
