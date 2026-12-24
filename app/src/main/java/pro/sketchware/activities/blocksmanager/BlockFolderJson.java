package pro.sketchware.activities.blocksmanager;

import com.google.gson.Gson;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Portable single-file folder bundle. IDs and palette indices never cross installations. */
public final class BlockFolderJson {
    public static final String FORMAT = "sketchware-block-folder";
    private static final Gson JSON = new Gson();
    private BlockFolderJson() {}
    public static final class Node {
        public String name;
        public ArrayList<HashMap<String,Object>> blocks = new ArrayList<>();
        public List<Palette> palettes = new ArrayList<>();
        public List<Node> folders = new ArrayList<>();
    }
    public static final class Palette {
        public HashMap<String,Object> metadata;
        public ArrayList<HashMap<String,Object>> blocks;
    }
    public static final class Bundle {
        public Node folder;
        public int blockCount, folderCount, paletteCount;
    }
    public static Bundle parse(String json) throws IOException {
        Object raw = BlockJsonImport.decode(json);
        if (!(raw instanceof Map<?,?> map) || !FORMAT.equals(map.get("format"))
                || !(map.get("version") instanceof Number version) || version.intValue()!=1
                || version.doubleValue()!=1.0) throw new IOException("Select a version 1 Sketchware blocks-folder JSON file");
        Bundle bundle = new Bundle();
        bundle.folder = parseNode(map.get("folder"),bundle,new HashSet<>(),0);
        return bundle;
    }
    private static Node parseNode(Object value, Bundle bundle, Set<String> names, int depth) throws IOException {
        if (depth>12 || ++bundle.folderCount>256) throw new IOException("Folder bundle exceeds 12 levels or 256 folders");
        if (!(value instanceof Map<?,?> map)) throw new IOException("Invalid folder object");
        Node node = new Node(); node.name = name(map.get("name"));
        node.blocks = blocks(map.get("blocks"),bundle,names);
        for(Object item:array(map,"palettes")) {
            if (++bundle.paletteCount>256 || !(item instanceof Map<?,?> palette)) throw new IOException("Invalid or too many palettes");
            Palette p = new Palette();p.metadata = new HashMap<>();
            p.metadata.put("name",name(palette.get("name")));
            Object color=palette.get("color");
            if(!(color instanceof String c)||!c.matches("#[0-9a-fA-F]{6}([0-9a-fA-F]{2})?"))throw new IOException("Invalid palette color");
            p.metadata.put("color",color);p.blocks=blocks(palette.get("blocks"),bundle,names);node.palettes.add(p);
        }
        for(Object child:array(map,"folders"))node.folders.add(parseNode(child,bundle,names,depth+1));
        return node;
    }
    private static List<?> array(Map<?,?> map,String key)throws IOException {
        if(!(map.get(key) instanceof List<?> list))throw new IOException(key+" must be an array");return list;
    }
    private static String name(Object value)throws IOException {
        if(!(value instanceof String s)||s.trim().isEmpty()||s.length()>200||s.chars().anyMatch(c->c<32))throw new IOException("Invalid folder/palette name");return s.trim();
    }
    private static ArrayList<HashMap<String,Object>> blocks(Object value,Bundle bundle,Set<String> names)throws IOException {
        if(!(value instanceof List<?> list))throw new IOException("blocks must be an array");
        if(list.isEmpty())return new ArrayList<>();
        var blocks=BlockJsonImport.parse(JSON.toJson(list));
        bundle.blockCount+=blocks.size();
        if(bundle.blockCount>BlockJsonImport.MAX_BLOCKS)throw new IOException("Maximum 2000 blocks in one folder bundle");
        for(var b:blocks)if(!names.add((String)b.get("name")))throw new IOException("Duplicate block name in folder bundle: "+b.get("name"));
        return blocks;
    }
    public static String export(String id,List<HashMap<String,Object>> blocks,List<HashMap<String,Object>> palettes,
                                List<HashMap<String,Object>> folders)throws IOException {
        String json=JSON.toJson(Map.of("format",FORMAT,"version",1,"folder",exportNode(id,blocks,palettes,folders,new HashSet<>(),0)));
        if(json.getBytes(StandardCharsets.UTF_8).length>BlockJsonImport.MAX_BYTES)throw new IOException("Folder bundle exceeds 8 MB");
        parse(json); // Never report success for a bundle that the importer cannot restore.
        return json;
    }
    private static Map<String,Object> exportNode(String id,List<HashMap<String,Object>> blocks,List<HashMap<String,Object>> palettes,
                     List<HashMap<String,Object>> folders,Set<String> visited,int depth)throws IOException {
        if(depth>12||!visited.add(id))throw new IOException("Folder hierarchy is cyclic or too deep");
        Map<String,Object> folder=null;for(var row:folders)if(id.equals(row.get("id"))){folder=row;break;}
        if(folder==null)throw new IOException("Folder not found");
        List<Object> own=new ArrayList<>(),groups=new ArrayList<>(),children=new ArrayList<>();
        for(var block:blocks)if(BlockLanguages.isDirect(block)&&id.equals(block.get("folder")))own.add(portable(block));
        for(int i=0;i<palettes.size();i++){
            var palette=palettes.get(i);if(!id.equals(palette.get("folder")))continue;
            List<Object> members=new ArrayList<>();
            for(var block:blocks)if(paletteNumber(block.get("palette"))==i+9)members.add(portable(block));
            groups.add(Map.of("name",palette.get("name"),"color",palette.get("color"),"blocks",members));
        }
        for(var row:folders)if(id.equals(row.get("parent")))children.add(exportNode((String)row.get("id"),blocks,palettes,folders,visited,depth+1));
        return Map.of("name",folder.get("name"),"blocks",own,"palettes",groups,"folders",children);
    }
    private static int paletteNumber(Object value){try{double n=Double.parseDouble(String.valueOf(value));return n==(int)n?(int)n:Integer.MIN_VALUE;}catch(Exception e){return Integer.MIN_VALUE;}}
    private static HashMap<String,Object> portable(Map<String,Object> input){
        HashMap<String,Object> out=new HashMap<>(input);
        for(String key:List.of("palette","folder","aiId","aiChat"))out.remove(key);return out;
    }
    public static final class Plan {
        public ArrayList<HashMap<String,Object>> blocks,palettes,folders;
        public int added,restored,moved,updated,duplicates,movableDuplicates,folderCount,paletteCount;
        public boolean hasChanges;
        public String rootId,rootName;
    }
    public static Plan plan(Bundle bundle,List<HashMap<String,Object>> blocks,List<HashMap<String,Object>> palettes,
                       List<HashMap<String,Object>> folders,String parent,Collection<String> reserved)throws IOException {
        return plan(bundle,blocks,palettes,folders,parent,reserved,false);
    }

    /** Recycled rows are restored, not treated as active name conflicts. Moving active blocks is opt-in. */
    public static Plan plan(Bundle bundle,List<HashMap<String,Object>> blocks,List<HashMap<String,Object>> palettes,
                       List<HashMap<String,Object>> folders,String parent,Collection<String> reserved,boolean moveExisting)throws IOException {
        return plan(bundle,blocks,palettes,folders,parent,reserved,moveExisting,null);
    }
    public static Plan plan(Bundle bundle,List<HashMap<String,Object>> blocks,List<HashMap<String,Object>> palettes,
                       List<HashMap<String,Object>> folders,String parent,Collection<String> reserved,boolean moveExisting,Map<String,String> actions)throws IOException {
        Plan plan=new Plan();plan.blocks=copy(blocks);plan.palettes=copy(palettes);plan.folders=copy(folders);
        if(!BlockFoldersStore.isRoot(parent)&&folders.stream().noneMatch(f->parent.equals(f.get("id"))))throw new IOException("Destination folder no longer exists");
        Set<String> ids=new HashSet<>(),protectedNames=new HashSet<>(reserved);
        Map<String,Integer> index=new HashMap<>();
        for(int i=0;i<blocks.size();i++) {
            String name=String.valueOf(blocks.get(i).get("name"));
            Integer previous=index.get(name);
            // If corrupt/legacy data has several rows, an active row must never be hidden by a recycled row.
            if(previous==null || (paletteNumber(blocks.get(previous).get("palette"))==-1
                    && paletteNumber(blocks.get(i).get("palette"))!=-1)) index.put(name,i);
        }
        for(var f:folders)ids.add(String.valueOf(f.get("id")));
        String destination=BlockFoldersStore.isRoot(parent)?BlockFoldersStore.ROOT:parent;
        plan.rootId=addNode(bundle.folder,destination,plan,index,protectedNames,ids,moveExisting,actions);
        plan.rootName=(String)plan.folders.get(folders.size()).get("name");
        plan.hasChanges=bundle.blockCount==0 || plan.added+plan.restored+plan.moved+plan.updated>0;
        if(!plan.hasChanges) {
            // Do not claim success or leave empty folder shells when every block was skipped.
            plan.folders=copy(folders);plan.palettes=copy(palettes);plan.folderCount=plan.paletteCount=0;plan.rootId=null;
        }
        return plan;
    }
    private static ArrayList<HashMap<String,Object>> copy(List<HashMap<String,Object>> list){var out=new ArrayList<HashMap<String,Object>>();for(var row:list)out.add(new HashMap<>(row));return out;}
    private static String addNode(Node node,String parent,Plan plan,Map<String,Integer> index,Set<String> reserved,Set<String> ids,boolean moveExisting,Map<String,String> actions){
        String id;do{id=UUID.randomUUID().toString().replace("-","").substring(0,12);}while(!ids.add(id));
        String unique=node.name;for(int i=2;folderNameExists(plan.folders,parent,unique);i++)unique=node.name+" ("+i+")";
        var record=new HashMap<String,Object>();record.put("id",id);record.put("name",unique);record.put("parent",parent);plan.folders.add(record);plan.folderCount++;
        addBlocks(node.blocks,id,null,plan,index,reserved,moveExisting,actions);
        for(Palette palette:node.palettes){
            String key=String.valueOf(plan.palettes.size()+9);var metadata=new HashMap<>(palette.metadata);metadata.put("folder",id);metadata.put(BlockManagerState.PALETTE_ID,UUID.randomUUID().toString());
            plan.palettes.add(metadata);plan.paletteCount++;addBlocks(palette.blocks,id,key,plan,index,reserved,moveExisting,actions);
        }
        for(Node child:node.folders)addNode(child,id,plan,index,reserved,ids,moveExisting,actions);return id;
    }
    private static boolean folderNameExists(List<HashMap<String,Object>> folders,String parent,String name){for(var row:folders)if(parent.equals(row.get("parent"))&&name.equalsIgnoreCase(String.valueOf(row.get("name"))))return true;return false;}
    private static void place(Map<String,Object> block,String folder,String palette) {
        block.put("palette",palette==null?BlockLanguages.DIRECT_PALETTE_VALUE:palette);
        if(palette==null)BlockLanguages.setFolder(block,folder);else block.remove("folder");
    }
    private static void addBlocks(List<HashMap<String,Object>> blocks,String folder,String palette,Plan plan,
                         Map<String,Integer> index,Set<String> reserved,boolean moveExisting,Map<String,String> actions) {
        for(var input:blocks) {
            String name=(String)input.get("name");Integer at=index.get(name);
            String action=actions==null?(moveExisting?BlockImportSelection.MOVE:BlockImportSelection.SKIP):actions.getOrDefault(name,BlockImportSelection.SKIP);
            if((actions!=null&&BlockImportSelection.SKIP.equals(action))||reserved.contains(name)){plan.duplicates++;continue;}
            if(at!=null) {
                HashMap<String,Object> existing=plan.blocks.get(at);
                boolean recycled=paletteNumber(existing.get("palette"))==-1;
                if(!recycled&&!BlockImportSelection.MOVE.equals(action)&&!BlockImportSelection.UPDATE.equals(action)){plan.duplicates++;plan.movableDuplicates++;continue;}
                // Deleted rows restore from backup. Active rows either keep live code (MOVE) or
                // use the compared incoming definition (UPDATE), always by explicit review choice.
                boolean update=!recycled&&BlockImportSelection.UPDATE.equals(action);
                var block=recycled||update?portable(input):new HashMap<>(existing);
                if(update)for(String key:List.of("aiId","aiChat"))if(existing.containsKey(key))block.put(key,existing.get(key));
                place(block,folder,palette);
                plan.blocks.set(at,block);
                if(recycled)plan.restored++;else if(update)plan.updated++;else plan.moved++;
            } else {
                var block=portable(input);place(block,folder,palette);index.put(name,plan.blocks.size());
                plan.blocks.add(block);plan.added++;
            }
        }
    }
}
