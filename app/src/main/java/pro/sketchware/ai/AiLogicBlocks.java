package pro.sketchware.ai;

import android.app.Activity;
import android.util.Pair;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ComponentBean;
import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ViewBean;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.function.Consumer;

import a.a.a.eC;
import a.a.a.jC;
import a.a.a.lC;
import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.importer.JavaLogicConverter;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: the AI in the Logic editor (blocks):
 * <ul>
 *     <li>blocks from a description: the AI writes the Java of the event, the Java→blocks converter turns it into
 *     real Sketchware blocks that are dropped into the editor;</li>
 *     <li>explain the blocks of the event in the user's language, or find the mistakes in them.</li>
 * </ul>
 */
public final class AiLogicBlocks {

    private AiLogicBlocks() {
    }

    /** What the screen has (views, variables, lists, components, More Blocks), for the AI. */
    static String screenInfo(String scId, ProjectFileBean screen) {
        StringBuilder sb = new StringBuilder();
        String jn = screen.getJavaName();
        eC dm = jC.a(scId);
        try {
            ArrayList<ViewBean> views = dm.d(screen.getXmlName());
            if (views != null && !views.isEmpty()) {
                sb.append("Views (id: type): ");
                for (ViewBean v : views) sb.append(v.id).append(": ").append(ViewBean.getViewTypeName(v.type)).append(", ");
                sb.append('\n');
            }
        } catch (Throwable ignored) {
        }
        try {
            ArrayList<Pair<Integer, String>> vars = dm.k(jn);
            if (vars != null && !vars.isEmpty()) {
                sb.append("Variables: ");
                for (Pair<Integer, String> v : vars) sb.append(javaType(v.first, false)).append(' ').append(varName(v.second)).append(", ");
                sb.append('\n');
            }
            ArrayList<Pair<Integer, String>> lists = dm.j(jn);
            if (lists != null && !lists.isEmpty()) {
                sb.append("Lists: ");
                for (Pair<Integer, String> v : lists) sb.append(javaType(v.first, true)).append(' ').append(v.second).append(", ");
                sb.append('\n');
            }
            ArrayList<ComponentBean> components = dm.e(jn);
            if (components != null && !components.isEmpty()) {
                sb.append("Components: ");
                for (ComponentBean c : components) sb.append(c.componentId).append(" (")
                        .append(ComponentBean.getComponentTypeName(c.type)).append("), ");
                sb.append('\n');
            }
            ArrayList<Pair<String, String>> moreBlocks = dm.i(jn);
            if (moreBlocks != null && !moreBlocks.isEmpty()) {
                sb.append("More Blocks (call as _name(...)): ");
                for (Pair<String, String> mb : moreBlocks) sb.append(mb.first).append(" [").append(mb.second).append("], ");
                sb.append('\n');
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    /** Custom variables are saved as "Type name" (e.g. "String s = ..."): the name is the last word. */
    private static String varName(String saved) {
        String s = saved.trim();
        int eq = s.indexOf('=');
        if (eq > 0) s = s.substring(0, eq).trim();
        int sp = s.lastIndexOf(' ');
        return sp >= 0 ? s.substring(sp + 1) : s;
    }

    private static String javaType(int type, boolean list) {
        if (list) return switch (type) {
            case 1 -> "ArrayList<Double>";
            case 2 -> "ArrayList<String>";
            default -> "ArrayList<HashMap<String, Object>>";
        };
        return switch (type) {
            case 0 -> "boolean";
            case 1 -> "double";
            case 2 -> "String";
            case 3 -> "HashMap<String, Object>";
            default -> "Object";
        };
    }

    /** Field declarations of the screen's variables and lists, so the converter makes variable blocks for them. */
    private static String fields(String scId, ProjectFileBean screen) {
        StringBuilder sb = new StringBuilder();
        eC dm = jC.a(scId);
        String jn = screen.getJavaName();
        try {
            ArrayList<Pair<Integer, String>> vars = dm.k(jn);
            if (vars != null) for (Pair<Integer, String> v : vars) {
                if (v.first > 3) continue;
                sb.append("    private ").append(javaType(v.first, false)).append(' ').append(varName(v.second))
                        .append(v.first == 2 ? " = \"\"" : v.first == 3 ? " = new HashMap<>()" : "").append(";\n");
            }
            ArrayList<Pair<Integer, String>> lists = dm.j(jn);
            if (lists != null) for (Pair<Integer, String> v : lists) {
                sb.append("    private ").append(javaType(v.first, true)).append(' ').append(v.second).append(" = new ArrayList<>();\n");
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    /**
     * Asks a description, the AI writes the event's Java, the converter makes blocks.
     *
     * @param eventTitle e.g. "button1 onClick"
     * @param onBlocks   gets the blocks to drop into the editor (main thread)
     */
    public static void blocksFromDescription(Activity activity, String scId, ProjectFileBean screen, String eventTitle,
                                             String currentCode, Consumer<ArrayList<BlockBean>> onBlocks) {
        AiAssistant.ensureConfigured(activity, () -> AiAssistant.promptDialog(activity, activity.getString(R.string.ai_blocks_title),
                activity.getString(R.string.ai_blocks_hint), prompt -> {
                    String activityName = screen.getActivityName();
                    String system = "You write the logic of ONE event of a Sketchware Pro screen (Android, Java). The code "
                            + "you write is converted to Sketchware blocks, so: output ONLY plain Java statements for the "
                            + "body of the event (no class, no method signature, no imports, no fields), in one ```java "
                            + "block. Use the screen's existing views by id (e.g. textview1.setText(\"Hi\")), its variables "
                            + "and lists by name, and simple Android APIs: SketchwareUtil.showMessage(getApplicationContext(), "
                            + "\"text\") for toasts, intent.setClass(getApplicationContext(), OtherActivity.class); "
                            + "startActivity(intent); for an Intent component, if/else, for loops, String/Double math. "
                            + "Prefer simple statements that map to blocks; avoid lambdas, anonymous classes and streams. "
                            + "If something needs a variable that doesn't exist, use a local variable.";
                    String user = "Screen: " + activityName + "\nEvent: " + eventTitle + "\n" + screenInfo(scId, screen)
                            + (currentCode.trim().isEmpty() ? "" : "\nThe event's blocks are currently this code:\n```java\n"
                            + clip(currentCode) + "\n```\n") + "\nWhat the event must do: " + prompt;
                    AiAssistant.run(activity, activity.getString(R.string.ai_generating), system, AiClient.Message.user(user), "java",
                            answer -> {
                                String body = AiClient.extractCode(answer, "java");
                                if (body.trim().isEmpty()) {
                                    AiAssistant.showText(activity, activity.getString(R.string.ai_blocks_title), answer);
                                    return;
                                }
                                convert(activity, scId, screen, body, onBlocks);
                            });
                }));
    }

    private static void convert(Activity activity, String scId, ProjectFileBean screen, String body,
                                Consumer<ArrayList<BlockBean>> onBlocks) {
        convert(activity, scId, screen, body, onBlocks, true);
    }

    private static void convert(Activity activity, String scId, ProjectFileBean screen, String body,
                                Consumer<ArrayList<BlockBean>> onBlocks, boolean added) {
        String activityName = screen.getActivityName();
        String pkg = "com.my.newproject";
        try {
            HashMap<String, Object> meta = lC.b(scId);
            Object p = meta == null ? null : meta.get("my_sc_pkg_name");
            if (p != null && !p.toString().isEmpty()) pkg = p.toString();
        } catch (Throwable ignored) {
        }
        String source = "package " + pkg + ";\n\n"
                + "import android.os.*;\nimport android.view.*;\nimport android.widget.*;\nimport android.content.*;\n"
                + "import android.app.*;\nimport java.util.*;\nimport androidx.appcompat.app.AppCompatActivity;\n\n"
                + "public class " + activityName + " extends AppCompatActivity {\n"
                + fields(scId, screen)
                + "    @Override\n    protected void onCreate(Bundle _savedInstanceState) {\n"
                + "        super.onCreate(_savedInstanceState);\n"
                + "        setContentView(R.layout." + screen.getXmlName().replaceAll("\\.xml$", "") + ");\n"
                + body + "\n    }\n}\n";
        JavaLogicConverter.Context ctx = new JavaLogicConverter.Context();
        ctx.activityName = activityName;
        ctx.targetPackage = pkg;
        ctx.convertBlocks = true;
        try {
            ArrayList<ViewBean> views = jC.a(scId).d(screen.getXmlName());
            if (views != null) for (ViewBean view : views) ctx.views.put(view.id, view.type);
            for (ProjectFileBean file : jC.b(scId).b()) ctx.screenNames.add(file.getActivityName());
        } catch (Throwable ignored) {
        }
        JavaLogicConverter.Result result;
        try {
            result = new JavaLogicConverter(ctx).convert(source, activityName);
        } catch (Throwable e) {
            AiAssistant.showText(activity, activity.getString(R.string.ai_blocks_title),
                    activity.getString(R.string.ai_blocks_failed, String.valueOf(e.getMessage())) + "\n\n" + body);
            return;
        }
        ArrayList<BlockBean> blocks = result.initializeLogic;
        if (blocks == null || blocks.isEmpty()) {
            AiAssistant.showText(activity, activity.getString(R.string.ai_blocks_title),
                    activity.getString(R.string.ai_blocks_empty) + "\n\n" + body);
            return;
        }
        List<String> notes = new ArrayList<>(result.warnings);
        onBlocks.accept(blocks);
        SketchwareUtil.toast(Helper.getResString(added ? R.string.ai_blocks_added : R.string.ai_blocks_fixed) + (notes.isEmpty() ? ""
                : " (" + notes.size() + " ⚠)"));
    }

    /** Explains the event's blocks (from their generated code) or looks for mistakes in them. */
    public static void explain(Activity activity, String scId, ProjectFileBean screen, String eventTitle, String code, boolean mistakes) {
        if (code.trim().isEmpty()) {
            SketchwareUtil.toast(activity.getString(R.string.ai_blocks_none));
            return;
        }
        String lang = AiAssistant.userLanguage();
        String system = mistakes
                ? "You review the blocks of a Sketchware Pro event. You get the Java code generated from the blocks. Find the "
                + "mistakes (crashes, wrong logic, missing checks, wrong order, things that won't work in Android) and for "
                + "each say which block is wrong and how to fix it WITH BLOCKS (name the Sketchware blocks to use), simply. "
                + "If it's fine, say so. Answer in " + lang + "."
                : "You explain the blocks of a Sketchware Pro event to a beginner. You get the Java code generated from the "
                + "blocks. Explain what happens step by step, talking about blocks (not Java), in simple words. Answer in "
                + lang + ".";
        String user = "Screen: " + screen.getActivityName() + "\nEvent: " + eventTitle + "\n" + screenInfo(scId, screen)
                + "\nCode generated from the blocks:\n```java\n" + clip(code) + "\n```";
        AiAssistant.chat(activity, activity.getString(mistakes ? R.string.ai_blocks_mistakes : R.string.ai_blocks_explain),
                system, AiClient.Message.user(user), null, null);
    }

    /**
     * Sketchware Arena: finds the mistakes in the event's blocks and FIXES them: the AI explains what was wrong and
     * writes the fixed event, which is converted to blocks that replace the event's blocks (with undo).
     *
     * @param onFixedBlocks gets the fixed blocks (main thread)
     */
    public static void fixMistakes(Activity activity, String scId, ProjectFileBean screen, String eventTitle, String code,
                                   Consumer<ArrayList<BlockBean>> onFixedBlocks) {
        if (code.trim().isEmpty()) {
            SketchwareUtil.toast(activity.getString(R.string.ai_blocks_none));
            return;
        }
        String lang = AiAssistant.userLanguage();
        String system = "You fix the blocks of ONE event of a Sketchware Pro screen (Android, Java). You get the Java "
                + "code generated from the blocks. Find the mistakes (crashes, wrong logic, missing checks, wrong order, "
                + "things that won't work in Android) and fix them. Answer in this format:\n"
                + "1) A short list of the mistakes and what you changed, in " + lang + ", talking about blocks.\n"
                + "2) The COMPLETE fixed body of the event in one ```java block: only plain Java statements (no class, no "
                + "method signature, no imports, no fields), because it is converted back to Sketchware blocks. Keep "
                + "everything that was right. Use the screen's views by id, its variables and lists by name, "
                + "SketchwareUtil.showMessage(getApplicationContext(), \"text\") for toasts; avoid lambdas, anonymous "
                + "classes and streams.\n"
                + "If there are no mistakes, say so and don't write a code block.";
        String user = "Screen: " + screen.getActivityName() + "\nEvent: " + eventTitle + "\n" + screenInfo(scId, screen)
                + "\nCode generated from the blocks:\n```java\n" + clip(code) + "\n```";
        AiAssistant.run(activity, activity.getString(R.string.ai_blocks_fixing), system, AiClient.Message.user(user), "java", answer -> {
            String body = AiClient.extractCode(answer, "java");
            String explanation = answer.replaceAll("(?s)```[a-zA-Z]*\\n.*?```", "").trim();
            if (body.trim().isEmpty()) {
                AiAssistant.showText(activity, activity.getString(R.string.ai_blocks_mistakes),
                        explanation.isEmpty() ? activity.getString(R.string.ai_blocks_fix_none) : explanation);
                return;
            }
            new com.google.android.material.dialog.MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.ai_blocks_fix_title)
                    .setMessage(explanation.isEmpty() ? activity.getString(R.string.ai_blocks_fix_ready) : explanation)
                    .setPositiveButton(R.string.ai_blocks_fix_apply, (d, w) -> convert(activity, scId, screen, body, blocks -> {
                        onFixedBlocks.accept(blocks);
                    }, false))
                    .setNeutralButton(R.string.ai_blocks_fix_show_code, (d, w) ->
                            AiAssistant.showText(activity, activity.getString(R.string.ai_blocks_fix_title), body))
                    .setNegativeButton(android.R.string.cancel, null)
                    .show();
        });
    }

    private static String clip(String code) {
        return code.length() > 16000 ? code.substring(0, 16000) + "\n// …" : code;
    }
}
