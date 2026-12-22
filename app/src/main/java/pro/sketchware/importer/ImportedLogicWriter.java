package pro.sketchware.importer;

import android.util.Pair;
import androidx.annotation.Nullable;
import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.beans.ComponentBean;
import com.besome.sketch.beans.EventBean;
import java.util.*;
import a.a.a.eC;

/** Shared model persistence for full-project import and single-screen Code import.
 * MoreBlock return tags/specs, event keys and block graphs must be saved identically by every entry point. */
public final class ImportedLogicWriter {
    private ImportedLogicWriter() { }

    public static int applyResult(eC dm, String jn, JavaLogicConverter.Result r, boolean replace) {
        int added = 0;
        // variables / lists / components: only the missing ones
        Set<String> variables = new HashSet<>();
        ArrayList<Pair<Integer, String>> currentVariables = dm.k(jn);
        if (currentVariables != null) for (Pair<Integer, String> v : currentVariables) variables.add(v.second);
        for (JavaLogicConverter.VarDef v : r.variables) {
            if (variables.add(v.name)) dm.c(jn, v.type, v.name);
        }
        Set<String> lists = new HashSet<>();
        ArrayList<Pair<Integer, String>> currentLists = dm.j(jn);
        if (currentLists != null) for (Pair<Integer, String> l : currentLists) lists.add(l.second);
        for (JavaLogicConverter.VarDef l : r.lists) {
            if (lists.add(l.name)) dm.b(jn, l.type, l.name);
        }
        Set<String> components = new HashSet<>();
        ArrayList<ComponentBean> currentComponents = dm.e(jn);
        if (currentComponents != null) for (ComponentBean c : currentComponents) components.add(c.componentId);
        for (JavaLogicConverter.ComponentDef c : r.components) {
            if (components.add(c.id)) {
                dm.h.computeIfAbsent(jn, k -> new ArrayList<>()).add(new ComponentBean(c.type, c.id, c.param1));
            }
        }

        // events
        Set<String> events = existingEventKeys(dm, jn);
        for (JavaLogicConverter.EventDef e : r.events) {
            String key = e.key();
            if (events.contains(key)) {
                dm.a(jn, key, replace ? e.blocks : merge(dm.a(jn, key), e.blocks));
            } else {
                dm.a(jn, e.bean);
                dm.a(jn, key, e.blocks);
                events.add(key);
            }
            added++;
        }

        // More Blocks
        Map<String, String> currentMoreBlocks = new HashMap<>();
        ArrayList<Pair<String, String>> moreBlockPairs = dm.i(jn);
        if (moreBlockPairs != null) for (Pair<String, String> mb : moreBlockPairs) currentMoreBlocks.put(baseName(mb.first), mb.first);
        for (JavaLogicConverter.MoreBlockDef mb : r.moreBlocks) {
            String existing = currentMoreBlocks.get(baseName(mb.name));
            if (existing == null) {
                dm.a(jn, mb.name, mb.spec);
                dm.a(jn, mb.name + "_moreBlock", mb.blocks);
            } else {
                dm.a(jn, existing + "_moreBlock", replace ? mb.blocks : merge(dm.a(jn, existing + "_moreBlock"), mb.blocks));
            }
            added++;
        }

        // onCreate
        if (!r.initializeLogic.isEmpty()) {
            String key = "onCreate_initializeLogic";
            dm.a(jn, key, replace ? r.initializeLogic : merge(dm.a(jn, key), r.initializeLogic));
            added++;
        }
        return added;
    }

    /**
     * Appends {@code added} at the end of the top-level chain of {@code current}, renumbering the new
     * blocks so their ids don't clash with the existing ones.
     */
    static ArrayList<BlockBean> merge(@Nullable ArrayList<BlockBean> current, ArrayList<BlockBean> added) {
        if (current == null || current.isEmpty()) return added;
        if (added.isEmpty()) return current;
        int maxId = 0;
        Map<String, BlockBean> byId = new HashMap<>();
        for (BlockBean b : current) {
            byId.put(b.id, b);
            maxId = Math.max(maxId, toInt(b.id));
        }
        int offset = maxId + 1 - minId(added);
        if (offset < 0) offset = 0;
        ArrayList<BlockBean> renumbered = new ArrayList<>();
        for (BlockBean original : added) {
            BlockBean b = original.clone();
            b.id = String.valueOf(toInt(b.id) + offset);
            if (b.nextBlock >= 0) b.nextBlock += offset;
            if (b.subStack1 >= 0) b.subStack1 += offset;
            if (b.subStack2 >= 0) b.subStack2 += offset;
            if (b.parameters != null) {
                ArrayList<String> parameters = new ArrayList<>();
                for (String p : b.parameters) {
                    if (p != null && p.length() > 1 && p.charAt(0) == '@' && isNumber(p.substring(1))) {
                        parameters.add("@" + (Integer.parseInt(p.substring(1)) + offset));
                    } else {
                        parameters.add(p);
                    }
                }
                b.parameters = parameters;
            }
            renumbered.add(b);
        }
        BlockBean head = head(renumbered);
        BlockBean tail = head(current);
        Set<String> visited = new HashSet<>();
        while (tail != null && tail.nextBlock >= 0 && visited.add(tail.id)) {
            BlockBean next = byId.get(String.valueOf(tail.nextBlock));
            if (next == null) break;
            tail = next;
        }
        ArrayList<BlockBean> merged = new ArrayList<>(current);
        if (tail != null && head != null) {
            tail.nextBlock = toInt(head.id);
        }
        merged.addAll(renumbered);
        return merged;
    }

    /** The first block that no other block refers to (the start of the top-level chain). */
    @Nullable
    private static BlockBean head(List<BlockBean> blocks) {
        Set<String> referenced = new HashSet<>();
        for (BlockBean b : blocks) {
            if (b.nextBlock >= 0) referenced.add(String.valueOf(b.nextBlock));
            if (b.subStack1 >= 0) referenced.add(String.valueOf(b.subStack1));
            if (b.subStack2 >= 0) referenced.add(String.valueOf(b.subStack2));
            if (b.parameters != null) {
                for (String p : b.parameters) {
                    if (p != null && p.length() > 1 && p.charAt(0) == '@') referenced.add(p.substring(1));
                }
            }
        }
        for (BlockBean b : blocks) if (!referenced.contains(b.id)) return b;
        return blocks.isEmpty() ? null : blocks.get(0);
    }

    private static int minId(List<BlockBean> blocks) {
        int min = Integer.MAX_VALUE;
        for (BlockBean b : blocks) min = Math.min(min, toInt(b.id));
        return min == Integer.MAX_VALUE ? 0 : min;
    }

    private static boolean isNumber(String s) {
        if (s.isEmpty() || s.length() > 9) return false;
        for (int i = 0; i < s.length(); i++) if (!Character.isDigit(s.charAt(i))) return false;
        return true;
    }

    private static int toInt(String s) {
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception e) {
            return 0;
        }
    }
    private static Set<String> existingEventKeys(eC dm, String jn) {
        Set<String> keys = new HashSet<>();
        ArrayList<EventBean> events = dm.g(jn);
        if (events != null) for (EventBean e : events) keys.add(e.targetId + "_" + e.eventName);
        return keys;
    }

    private static String baseName(String moreBlockName) {
        int bracket = moreBlockName.indexOf('[');
        return bracket > 0 ? moreBlockName.substring(0, bracket) : moreBlockName;
    }

}
