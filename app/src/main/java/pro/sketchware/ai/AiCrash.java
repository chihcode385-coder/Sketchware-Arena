package pro.sketchware.ai;

import android.app.Activity;
import android.content.Intent;

import androidx.annotation.Nullable;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.crash.CrashBlockResolver;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: crash analysis: the AI reads the crash (stack trace / logcat of the running app), says why it
 * happened and in which block, and one tap sends it to the AI agent, which fixes the project.
 */
public final class AiCrash {

    private AiCrash() {
    }

    /** Whether {@code log} looks like a crash (worth an analysis). */
    public static boolean looksLikeCrash(@Nullable String log) {
        if (log == null) return false;
        String l = log.toLowerCase(Locale.ROOT);
        return l.contains("exception") || l.contains("fatal") || l.contains("error") || l.contains("anr in")
                || l.contains("\tat ") || l.contains("\n at ") || l.contains("caused by");
    }

    /** The crash part of a log: from the last "FATAL EXCEPTION" (or the last exception) to its end, at most ~14k chars. */
    public static String crashPart(String log) {
        int start = log.lastIndexOf("FATAL EXCEPTION");
        if (start < 0) start = log.lastIndexOf("AndroidRuntime");
        if (start < 0) {
            int ex = Math.max(log.lastIndexOf("Exception"), log.lastIndexOf("Error:"));
            if (ex >= 0) start = Math.max(0, log.lastIndexOf('\n', Math.max(0, ex - 1)) - 600);
        }
        String part = start > 0 ? log.substring(Math.max(0, start - 300)) : log;
        return part.length() > 14000 ? part.substring(0, 14000) + "\n…" : part;
    }

    /** The Sketchware project with this package name, or null. */
    @Nullable
    public static String projectOfPackage(@Nullable String packageName) {
        if (packageName == null || packageName.isEmpty()) return null;
        try {
            List<HashMap<String, Object>> projects = lC.a();
            if (projects == null) return null;
            for (HashMap<String, Object> p : projects) {
                if (packageName.equals(String.valueOf(p.get("my_sc_pkg_name")))) return String.valueOf(p.get("sc_id"));
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * The analysis in a chat sheet; the "Fix" button sends the crash to the AI agent of the project.
     *
     * @param scId the project (null: only the explanation)
     */
    public static void analyze(Activity activity, @Nullable String scId, String log) {
        String crash = crashPart(log);
        CrashBlockResolver.Location loc = null;
        if (scId != null) {
            try {
                loc = CrashBlockResolver.resolve(scId, crash);
            } catch (Throwable ignored) {
            }
        }
        StringBuilder user = new StringBuilder();
        if (loc != null) {
            user.append("The crash happens in the block \"").append(loc.blockText).append("\" in ").append(loc.describeEvent())
                    .append(" of ").append(loc.javaName.replace(".java", "")).append(".\n\n");
        }
        user.append("Crash log:\n```\n").append(crash).append("\n```");
        String system = "You analyse crashes of Android apps made with Sketchware Pro (blocks that generate Java). Explain "
                + "simply: 1) what crashed and the real cause (the deepest 'Caused by'), 2) where (screen, event, block if "
                + "known), 3) how to fix it in Sketchware, with blocks where possible (e.g. check that the list isn't empty "
                + "before 'get at', add the permission, initialize the view…). Be short and concrete. Answer in "
                + AiAssistant.userLanguage() + ".";
        CrashBlockResolver.Location finalLoc = loc;
        AiAssistant.chat(activity, activity.getString(R.string.ai_crash_title), system, AiClient.Message.user(user.toString()),
                scId == null ? null : activity.getString(R.string.ai_crash_fix), analysis -> {
                    List<String> options = new ArrayList<>();
                    options.add(activity.getString(R.string.ai_crash_fix_agent));
                    if (finalLoc != null) options.add(activity.getString(R.string.ai_crash_open_block));
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.ai_crash_fix)
                            .setItems(options.toArray(new String[0]), (d, which) -> {
                                if (which == 0) fixWithAgent(activity, scId, crash, analysis, finalLoc);
                                else CrashBlockResolver.open(activity, finalLoc, firstCause(crash));
                            })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show();
                });
    }

    private static void fixWithAgent(Activity activity, String scId, String crash, String analysis,
                                     @Nullable CrashBlockResolver.Location loc) {
        StringBuilder task = new StringBuilder("The app CRASHES when it runs. Fix the cause in the project (blocks, layouts, "
                + "files) so it doesn't crash any more, keeping what the user wanted the code to do.\n");
        if (loc != null) {
            task.append("The crash is in the block id ").append(loc.blockId).append(" \"").append(loc.blockText).append("\" in ")
                    .append(loc.describeEvent()).append(" of ").append(loc.javaName).append(".\n");
        }
        task.append("\nCrash log:\n```\n").append(crash.length() > 8000 ? crash.substring(0, 8000) : crash).append("\n```\n");
        if (analysis != null && !analysis.isEmpty()) task.append("\nAnalysis:\n").append(analysis).append('\n');
        try {
            Intent intent = pro.sketchware.ai.agent.AiAgentActivity.intent(activity, scId, false)
                    .putExtra(pro.sketchware.ai.agent.AiAgentActivity.EXTRA_TASK, task.toString());
            activity.startActivity(intent);
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    @Nullable
    private static String firstCause(String crash) {
        String best = null;
        for (String line : crash.split("\n")) {
            String t = line.trim();
            int i = t.indexOf("Caused by: ");
            if (i >= 0) best = t.substring(i + 11);
            else if (best == null && (t.contains("Exception:") || t.contains("Error:"))) best = t;
        }
        return best;
    }
}
