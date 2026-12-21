package pro.sketchware.inspector;

import android.util.Pair;

import androidx.annotation.Nullable;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.EventBean;
import com.besome.sketch.beans.ProjectFileBean;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import a.a.a.eC;
import a.a.a.jC;

/**
 * Code Inspector: the blocks of a Sketchware project that belong to a view (its events) or use it (blocks of other
 * events that name it), found by the view's id — the same name the widget has in Sketchware.
 */
final class CodeIndex {

    private CodeIndex() {
    }

    /** The blocks of one event of a screen. */
    static final class EventCode {
        final ProjectFileBean screen;
        final String target;
        final String event;
        final ArrayList<BlockBean> blocks;

        EventCode(ProjectFileBean screen, String target, String event, ArrayList<BlockBean> blocks) {
            this.screen = screen;
            this.target = target;
            this.event = event;
            this.blocks = blocks;
        }

        String key() {
            return target + "_" + event;
        }
    }

    /** A block of another event that names the view. */
    static final class Usage {
        final EventCode event;
        final BlockBean block;

        Usage(EventCode event, BlockBean block) {
            this.event = event;
            this.block = block;
        }
    }

    static final class Result {
        final List<EventCode> events = new ArrayList<>();
        final List<Usage> usages = new ArrayList<>();
    }

    static ArrayList<ProjectFileBean> screens(String scId) {
        ArrayList<ProjectFileBean> list = new ArrayList<>();
        try {
            ArrayList<ProjectFileBean> activities = jC.b(scId).b();
            if (activities != null) list.addAll(activities);
        } catch (Throwable ignored) {
        }
        return list;
    }

    /** The screen of an Activity class name of the running app ("com.my.app.MainActivity"). */
    @Nullable
    static ProjectFileBean screenOf(String scId, @Nullable String activityClass) {
        if (activityClass == null) return null;
        String simple = activityClass.substring(activityClass.lastIndexOf('.') + 1);
        int dollar = simple.indexOf('$');
        if (dollar > 0) simple = simple.substring(0, dollar);
        return screenByJava(scId, simple + ".java");
    }

    @Nullable
    static ProjectFileBean screenByJava(String scId, @Nullable String javaName) {
        if (javaName == null) return null;
        for (ProjectFileBean bean : screens(scId)) {
            if (javaName.equals(bean.getJavaName())) return bean;
        }
        return null;
    }

    static ArrayList<BlockBean> blocks(String scId, String javaName, String target, String event) {
        try {
            ArrayList<BlockBean> list = jC.a(scId).a(javaName, target + "_" + event);
            if (list != null) return list;
        } catch (Throwable ignored) {
        }
        return new ArrayList<>();
    }

    /** All events of a screen with their blocks, in the order of the Event tab. */
    static List<EventCode> events(String scId, ProjectFileBean screen) {
        String javaName = screen.getJavaName();
        eC data = jC.a(scId);
        Map<String, Pair<String, String>> known = new LinkedHashMap<>();
        known.put("onCreate_initializeLogic", Pair.create("onCreate", "initializeLogic"));
        ArrayList<EventBean> beans = data.g(javaName);
        if (beans != null) {
            for (EventBean e : beans) known.put(e.targetId + "_" + e.eventName, Pair.create(e.targetId, e.eventName));
        }
        ArrayList<Pair<String, String>> moreBlocks = data.i(javaName);
        if (moreBlocks != null) {
            for (Pair<String, String> mb : moreBlocks) known.put(mb.first + "_moreBlock", Pair.create(mb.first, "moreBlock"));
        }
        HashMap<String, ArrayList<BlockBean>> all = data.b(javaName);
        if (all == null) all = new HashMap<>();
        List<EventCode> list = new ArrayList<>();
        for (Map.Entry<String, Pair<String, String>> e : known.entrySet()) {
            ArrayList<BlockBean> blocks = all.get(e.getKey());
            list.add(new EventCode(screen, e.getValue().first, e.getValue().second, blocks == null ? new ArrayList<>() : blocks));
        }
        for (Map.Entry<String, ArrayList<BlockBean>> e : all.entrySet()) {
            if (known.containsKey(e.getKey()) || e.getValue() == null) continue;
            int i = e.getKey().lastIndexOf('_');
            if (i <= 0) continue;
            list.add(new EventCode(screen, e.getKey().substring(0, i), e.getKey().substring(i + 1), e.getValue()));
        }
        return list;
    }

    static boolean isOwnTarget(String target, String viewId) {
        return target.equals(viewId) || target.equals("_drawer_" + viewId);
    }

    /** The events of the view {@code viewId} on {@code screen} and the blocks of other events that use it. */
    static Result find(String scId, ProjectFileBean screen, String viewId) {
        Result result = new Result();
        Pattern word = Pattern.compile("(?<![A-Za-z0-9_$])" + Pattern.quote(viewId) + "(?![A-Za-z0-9_$])");
        for (EventCode event : events(scId, screen)) {
            if (isOwnTarget(event.target, viewId)) {
                result.events.add(event);
                continue;
            }
            for (BlockBean block : event.blocks) {
                if (uses(block, viewId, word)) result.usages.add(new Usage(event, block));
            }
        }
        return result;
    }

    private static boolean uses(BlockBean block, String viewId, Pattern word) {
        if (block.parameters == null) return false;
        List<String> tokens = paramTypes(block.spec);
        boolean code = isCodeBlock(block);
        for (int i = 0; i < block.parameters.size(); i++) {
            String p = block.parameters.get(i);
            if (p == null || p.isEmpty() || p.charAt(0) == '@') continue;
            if (code) {
                if (word.matcher(p).find()) return true;
            } else if (i < tokens.size() && tokens.get(i).startsWith("%m.") && isOwnTarget(p, viewId)) {
                return true;
            }
        }
        return false;
    }

    private static List<String> paramTypes(@Nullable String spec) {
        List<String> list = new ArrayList<>();
        if (spec == null) return list;
        for (String token : spec.split(" ")) {
            if (token.startsWith("%")) list.add(token);
        }
        return list;
    }

    static boolean isCodeBlock(BlockBean block) {
        String op = block.opCode == null ? "" : block.opCode.toLowerCase(Locale.ROOT);
        return op.contains("addsourcedirectly") || op.startsWith("asd") || op.equals("addcustomcode");
    }

    /** "onClick", "onCreate", "More Block calc"… */
    static String eventLabel(String target, String event) {
        if ("moreBlock".equals(event)) return "More Block " + target;
        if ("initializeLogic".equals(event)) return "onCreate";
        if (target.equals(event)) return event;
        return target + " · " + event;
    }
}
