package pro.sketchware.activities.blocksmanager;

import java.io.IOException;
import java.util.*;

/** Numeric palette slots are legacy storage references, never folder/adapter positions. */
public final class BlockPaletteOps {
    private BlockPaletteOps() { }
    public static int number(Object value) { return BlockManagerState.paletteIndex(value); }
    public static boolean in(Map<String,Object> block, int palette) { return number(block.get("palette")) == palette; }

    /** Rebase surviving slots once, without ever modifying direct-folder or recycled memberships. */
    public static BlockManagerState delete(BlockManagerState before, Collection<Integer> indexes, boolean recycle) throws IOException {
        before.validateFolders();
        Set<Integer> removed = new TreeSet<>(indexes);
        for (int i : removed) if (i < 0 || i >= before.palettes.size()) throw new IOException("Palette changed; reopen the action");
        BlockManagerState after = before.copy();
        after.palettes.clear();
        Map<Integer,Integer> remap = new HashMap<>();
        for (int i=0;i<before.palettes.size();i++) if (!removed.contains(i)) {
            remap.put(i+9,after.palettes.size()+9);
            after.palettes.add(BlockManagerState.copyRow(before.palettes.get(i)));
        }
        after.blocks.clear();
        for (var source : before.blocks) {
            var block = BlockManagerState.copyRow(source);
            int old = number(block.get("palette"));
            if (removed.contains(old-9)) {
                if (!recycle) continue;
                block.put("palette","-1");
            } else if (remap.containsKey(old)) block.put("palette",String.valueOf(remap.get(old)));
            after.blocks.add(block);
        }
        after.validateFolders();
        return after;
    }

    public static void swap(List<HashMap<String,Object>> blocks,int a,int b) {
        for (var block : blocks) {
            int slot=number(block.get("palette"));
            if (slot==a) block.put("palette",String.valueOf(b));
            else if (slot==b) block.put("palette",String.valueOf(a));
        }
    }

    /** Portable selected blocks: omit local membership/chat identities, retain code and attachments. */
    public static String export(List<HashMap<String,Object>> blocks, Set<String> names) throws IOException {
        List<HashMap<String,Object>> out=new ArrayList<>();
        Set<String> found=new HashSet<>();
        for (var row:blocks) if (names.contains(String.valueOf(row.get("name")))) {
            if (!found.add(String.valueOf(row.get("name")))) throw new IOException("Duplicate selected block name");
            if (in(row,-1)) throw new IOException("A selected block was deleted; select again");
            var copy=BlockManagerState.copyRow(row);
            for (String key:List.of("palette","folder","aiId","aiChat","_swManagerId","_folder","_replaces")) copy.remove(key);
            out.add(copy);
        }
        if (out.isEmpty() || found.size()!=names.size()) throw new IOException("Selected blocks changed; select again");
        String json=new com.google.gson.Gson().toJson(out);
        BlockJsonImport.parse(json); // Must be readable by the existing reviewed JSON importer.
        return json;
    }
}
