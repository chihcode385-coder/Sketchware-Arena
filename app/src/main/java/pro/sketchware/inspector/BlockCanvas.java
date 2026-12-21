package pro.sketchware.inspector;

import android.content.Context;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.besome.sketch.beans.BlockBean;
import com.besome.sketch.editor.logic.BlockPane;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import a.a.a.Rs;
import a.a.a.Ss;
import a.a.a.Ts;
import pro.sketchware.refactor.BlockRefactor;

/** Code Inspector: blocks drawn like in the logic editor (read-only), see ShowBlockCollectionActivity. */
final class BlockCanvas {

    /** blocks that didn't run in the trace */
    static final float SKIPPED_ALPHA = 0.28f;

    private BlockCanvas() {
    }

    /** The blocks of an event (the chain under the event block), {@code skipped} ones faded. */
    static View chain(Context context, List<BlockBean> beans, @Nullable Set<String> skipped) {
        if (beans.isEmpty()) return new View(context);
        Map<String, BlockBean> byId = byId(beans);
        Set<String> include = new HashSet<>();
        collect(byId, beans.get(0).id, include, true);
        return render(context, beans, include, beans.get(0).id, true, skipped);
    }

    /** A single block with the blocks in its parameters (not the ones below it). */
    static View single(Context context, List<BlockBean> beans, String blockId) {
        Map<String, BlockBean> byId = byId(beans);
        Set<String> include = new HashSet<>();
        collect(byId, blockId, include, false);
        return render(context, beans, include, blockId, false, null);
    }

    private static Map<String, BlockBean> byId(List<BlockBean> beans) {
        Map<String, BlockBean> map = new HashMap<>();
        for (BlockBean bean : beans) map.put(bean.id, bean);
        return map;
    }

    private static void collect(Map<String, BlockBean> byId, String id, Set<String> into, boolean stacks) {
        BlockBean bean = byId.get(id);
        if (bean == null || !into.add(id) || into.size() > 3000) return;
        if (bean.parameters != null) {
            for (String p : bean.parameters) {
                if (p != null && p.length() > 1 && p.charAt(0) == '@') collect(byId, p.substring(1), into, stacks);
            }
        }
        if (stacks) {
            if (bean.subStack1 >= 0) collect(byId, String.valueOf(bean.subStack1), into, true);
            if (bean.subStack2 >= 0) collect(byId, String.valueOf(bean.subStack2), into, true);
            if (bean.nextBlock >= 0) collect(byId, String.valueOf(bean.nextBlock), into, true);
        }
    }

    private static View render(Context context, List<BlockBean> beans, Set<String> include, String rootId,
                               boolean stacks, @Nullable Set<String> skipped) {
        try {
            BlockPane pane = new BlockPane(context);
            pane.setLayoutParams(new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            HashMap<Integer, Rs> blocks = new HashMap<>();
            Rs root = null;
            for (BlockBean bean : beans) {
                if (!include.contains(bean.id)) continue;
                int id = Integer.parseInt(bean.id);
                Rs block = new Rs(context, id, bean.spec, bean.type, bean.typeName, bean.opCode);
                blocks.put(id, block);
                pane.g = Math.max(pane.g, id + 1);
                pane.a(block, 10, 10);
                if (bean.id.equals(rootId)) root = block;
            }
            if (root == null) throw new IllegalStateException("no block " + rootId);
            for (BlockBean bean : beans) {
                if (!include.contains(bean.id)) continue;
                Rs block = blocks.get(Integer.valueOf(bean.id));
                if (block == null) continue;
                if (stacks) {
                    Rs other;
                    if (bean.subStack1 >= 0 && (other = blocks.get(bean.subStack1)) != null) block.e(other);
                    if (bean.subStack2 >= 0 && (other = blocks.get(bean.subStack2)) != null) block.f(other);
                    if (bean.nextBlock >= 0 && (other = blocks.get(bean.nextBlock)) != null) block.b(other);
                }
                ArrayList<String> parameters = bean.parameters;
                if (parameters == null) continue;
                for (int i = 0; i < parameters.size() && i < block.V.size(); i++) {
                    String parameter = parameters.get(i);
                    if (parameter == null || parameter.isEmpty()) continue;
                    if (parameter.charAt(0) == '@') {
                        Rs parameterBlock = blocks.get(Integer.valueOf(parameter.substring(1)));
                        if (parameterBlock != null && block.V.get(i) instanceof Ts ts) block.a(ts, parameterBlock);
                    } else if (block.V.get(i) instanceof Ss ss) {
                        ss.setArgValue(parameter);
                        block.m();
                    }
                }
            }
            root.k();
            pane.b();
            if (skipped != null && !skipped.isEmpty()) {
                Map<String, BlockBean> byId = byId(beans);
                for (String id : skipped) {
                    Set<String> faded = new HashSet<>();
                    collect(byId, id, faded, false);
                    for (String f : faded) {
                        Rs block = blocks.get(Integer.valueOf(f));
                        if (block != null) block.setAlpha(SKIPPED_ALPHA);
                    }
                }
            }
            HorizontalScrollView scroll = new HorizontalScrollView(context);
            scroll.setHorizontalScrollBarEnabled(false);
            scroll.addView(pane);
            pane.post(pane::b);
            return scroll;
        } catch (Throwable t) {
            // drawn as text if a block can't be built here
            TextView text = new TextView(context);
            StringBuilder sb = new StringBuilder();
            for (BlockBean bean : beans) {
                if (!include.contains(bean.id)) continue;
                if (sb.length() > 0) sb.append('\n');
                sb.append(BlockRefactor.blockText(bean));
            }
            text.setText(sb);
            text.setTextIsSelectable(true);
            return text;
        }
    }

    static Set<String> none() {
        return Collections.emptySet();
    }
}
