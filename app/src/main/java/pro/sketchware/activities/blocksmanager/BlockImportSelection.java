package pro.sketchware.activities.blocksmanager;

import java.util.*;
import java.io.IOException;

/** Per-block import decisions. UPDATE is only set after an explicit comparison/confirmation in the UI. */
public final class BlockImportSelection {
    public static final String SKIP="skip",IMPORT="import",UPDATE="update",MOVE="move";
    private BlockImportSelection(){}
    public static final class Item {
        public String name,path,status,action;
        public HashMap<String,Object> incoming,current;
        public boolean protectedName,ambiguousName;
        public int matches;
    }
    public static List<Item> items(List<HashMap<String,Object>> incoming,List<HashMap<String,Object>> current,Set<String> reserved){
        List<Item> out=new ArrayList<>();for(var b:incoming)out.add(item(b,"",current,reserved));return out;
    }
    public static List<Item> items(BlockFolderJson.Bundle bundle,List<HashMap<String,Object>> current,Set<String> reserved){
        List<Item> out=new ArrayList<>();collect(bundle.folder,"",current,reserved,out);return out;
    }
    private static void collect(BlockFolderJson.Node node,String parent,List<HashMap<String,Object>> current,Set<String> reserved,List<Item> out){
        String path=parent.isEmpty()?node.name:parent+"/"+node.name;for(var b:node.blocks)out.add(item(b,path,current,reserved));
        for(var p:node.palettes)for(var b:p.blocks)out.add(item(b,path+"/"+p.metadata.get("name"),current,reserved));
        for(var child:node.folders)collect(child,path,current,reserved,out);
    }
    private static Item item(HashMap<String,Object> incoming,String path,List<HashMap<String,Object>> current,Set<String> reserved){
        Item item=new Item();item.incoming=incoming;item.path=path;item.name=String.valueOf(incoming.get("name"));item.action=IMPORT;
        for(var b:current)if(item.name.equals(b.get("name"))){item.matches++;if(item.current==null)item.current=BlockManagerState.copyRow(b);}
        item.ambiguousName=item.matches>1;if(item.ambiguousName)item.current=null;
        item.protectedName=reserved.contains(item.name);
        if(item.protectedName){item.status="protected";item.action=SKIP;}
        else if(item.ambiguousName){item.status="ambiguous";item.action=SKIP;}
        else if(item.current==null)item.status="new";
        else if(BlockManagerState.paletteIndex(item.current.get("palette"))==-1)item.status="restore";
        else{item.status="existing";item.action=SKIP;}return item;
    }
    public static Map<String,String> decisions(List<Item> items){Map<String,String> out=new LinkedHashMap<>();for(var item:items)if(!SKIP.equals(item.action)&&!item.protectedName&&!item.ambiguousName)out.put(item.name,item.action);return out;}
    /** Refuse an update/move if the user edited/deleted the compared row while review was open. */
    public static void verify(List<Item> reviewed,List<HashMap<String,Object>> current,Map<String,String> actions)throws IOException {
        for(Item item:reviewed)if(actions.containsKey(item.name)){
            int matches=0;HashMap<String,Object> now=null;for(var b:current)if(item.name.equals(b.get("name"))){matches++;now=b;}
            if(item.protectedName||item.ambiguousName||matches>1||matches!=item.matches||!BlockManagerState.same(item.current,now))throw new IOException(item.name+": changed since review. Reopen the import preview.");
        }
    }
    public static BlockFolderJson.Bundle filtered(BlockFolderJson.Bundle input,Map<String,String> actions){
        var out=new BlockFolderJson.Bundle();out.folder=filter(input.folder,actions,out);return out;
    }
    private static BlockFolderJson.Node filter(BlockFolderJson.Node input,Map<String,String> actions,BlockFolderJson.Bundle bundle){
        var out=new BlockFolderJson.Node();out.name=input.name;bundle.folderCount++;
        for(var b:input.blocks)if(actions.containsKey(b.get("name"))){out.blocks.add(b);bundle.blockCount++;}
        for(var p:input.palettes){var palette=new BlockFolderJson.Palette();palette.metadata=new HashMap<>(p.metadata);palette.blocks=new ArrayList<>();for(var b:p.blocks)if(actions.containsKey(b.get("name"))){palette.blocks.add(b);bundle.blockCount++;}out.palettes.add(palette);bundle.paletteCount++;}
        for(var child:input.folders)out.folders.add(filter(child,actions,bundle));return out;
    }
    public static final class FlatPlan {
        public ArrayList<HashMap<String,Object>> blocks;
        public int added,restored,updated,skipped;
    }
    public static FlatPlan flat(List<HashMap<String,Object>> incoming,List<HashMap<String,Object>> current,String folder,Set<String> reserved,Map<String,String> actions)throws IOException {
        Set<String> ambiguous=BlockManagerState.ambiguousNames(current);
        FlatPlan out=new FlatPlan();out.blocks=new ArrayList<>();Map<String,Integer> index=new HashMap<>();
        for(var b:current){String key=BlockManagerState.blockName(b);if(key!=null)index.put(key,out.blocks.size());out.blocks.add(BlockManagerState.copyRow(b));}
        for(var input:incoming){String name=(String)input.get("name"),action=actions.getOrDefault(name,SKIP);Integer at=index.get(name);
            if(SKIP.equals(action)||reserved.contains(name)||ambiguous.contains(name)){out.skipped++;continue;}
            if(at!=null&&BlockManagerState.paletteIndex(out.blocks.get(at).get("palette"))!=-1&&!UPDATE.equals(action)){out.skipped++;continue;}
            var row=new HashMap<>(input);row.remove("aiId");row.remove("aiChat");
            if(at!=null){var old=out.blocks.get(at);for(String key:List.of("aiId","aiChat"))if(old.containsKey(key))row.put(key,old.get(key));
                if(BlockManagerState.paletteIndex(old.get("palette"))==-1){row.put("palette",BlockLanguages.DIRECT_PALETTE_VALUE);BlockLanguages.setFolder(row,folder);out.restored++;}
                else{for(String key:List.of("palette","folder")){row.remove(key);if(old.containsKey(key))row.put(key,old.get(key));}out.updated++;}out.blocks.set(at,row);
            }else{row.put("palette",BlockLanguages.DIRECT_PALETTE_VALUE);BlockLanguages.setFolder(row,folder);index.put(name,out.blocks.size());out.blocks.add(row);out.added++;}
        }return out;
    }
}
