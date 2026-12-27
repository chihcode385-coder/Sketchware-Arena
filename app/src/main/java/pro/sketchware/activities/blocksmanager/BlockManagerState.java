package pro.sketchware.activities.blocksmanager;

import com.google.gson.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.*;

/** Complete manager state with stable palette identities, used only for import/undo transactions. */
public final class BlockManagerState {
    public static final String PALETTE_ID="_swManagerId";
    private static final Gson JSON=new GsonBuilder().serializeNulls().create();
    public ArrayList<HashMap<String,Object>> blocks=new ArrayList<>(),palettes=new ArrayList<>(),folders=new ArrayList<>();
    public static BlockManagerState read(String blockPath,String palettePath)throws IOException {
        return readInternal(blockPath,palettePath,true);
    }
    /** Legacy maintenance must preserve unrelated duplicate/header rows, not demand a destructive repair. */
    public static BlockManagerState readForPaletteMaintenance(String blockPath,String palettePath)throws IOException {
        return readInternal(blockPath,palettePath,false);
    }
    /** Reviewed imports preserve legacy headers/duplicate groups and never choose an ambiguous row. */
    public static BlockManagerState readForImport(String blockPath,String palettePath)throws IOException {
        return readInternal(blockPath,palettePath,false);
    }
    private static BlockManagerState readInternal(String blockPath,String palettePath,boolean strict)throws IOException {
        validatePaths(blockPath,palettePath);
        BlockManagerState state=new BlockManagerState();state.blocks=readRows(new File(blockPath),false);
        state.palettes=readRows(new File(palettePath),false);
        state.folders=readRows(new BlockFoldersStore(palettePath).storageFile(),true);state.ensurePaletteIds();if(strict)state.validate();else state.validateFolders();return state;
    }
    private static ArrayList<HashMap<String,Object>> readRows(File file,boolean wrapper)throws IOException {
        if(!file.exists())return new ArrayList<>();
        String text=new String(Files.readAllBytes(file.toPath()),StandardCharsets.UTF_8);
        Object decoded=BlockJsonImport.decode(text);
        if(wrapper){if(!(decoded instanceof Map<?,?> map))throw new IOException("Invalid folder file");decoded=map.get("folders");}
        if(!(decoded instanceof List<?> list))throw new IOException("Invalid manager file: "+file.getName());
        ArrayList<HashMap<String,Object>> rows=new ArrayList<>();
        for(Object item:list){if(!(item instanceof Map<?,?> map))throw new IOException("Invalid row in "+file.getName());var row=new HashMap<String,Object>();for(var e:map.entrySet())row.put((String)e.getKey(),e.getValue());rows.add(row);}
        return rows;
    }
    /** Deterministic for old files; persisted on the next import and kept through palette reorder/edit. */
    public void ensurePaletteIds()throws IOException {
        Set<String> ids=new HashSet<>();
        for(var p:palettes)if(p.get(PALETTE_ID) instanceof String id&&!id.isEmpty())
            if(!ids.add(id))throw new IOException("Duplicate palette identity");
        for(int i=0;i<palettes.size();i++){
            var p=palettes.get(i);Object value=p.get(PALETTE_ID);
            if(value instanceof String id&&!id.isEmpty())continue;
            String base="legacy-"+i+"-"+String.valueOf(p.get("name")),id=base;
            for(int n=2;ids.contains(id);n++)id=base+"-"+n;
            ids.add(id);p.put(PALETTE_ID,id);
        }
    }
    public void validate()throws IOException {
        Set<String> names=new HashSet<>();
        for(var b:blocks)if(!(b.get("name") instanceof String n)||n.isEmpty()||!names.add(n))throw new IOException("Invalid or duplicate block name in destination; repair the manager file first");
        validateFolders();
    }
    public void validateFolders()throws IOException {
        Set<String> ids=new HashSet<>();
        Map<String,String> parents=new HashMap<>();
        for(var f:folders){if(!(f.get("id") instanceof String id)||id.isEmpty()||!ids.add(id)||!(f.get("name") instanceof String))throw new IOException("Invalid folder identity");parents.put(id,String.valueOf(f.getOrDefault("parent","")));}
        for(String id:ids){Set<String> seen=new HashSet<>();String p=id;while(!p.isEmpty()){if(!seen.add(p)||!parents.containsKey(p))throw new IOException("Broken folder hierarchy");p=parents.get(p);}}
    }
    public static HashMap<String,Object> copyRow(Map<String,Object> input){
        HashMap<String,Object> out=new HashMap<>();for(var e:input.entrySet())out.put(e.getKey(),copyValue(e.getValue()));return out;
    }
    private static Object copyValue(Object value){
        if(value instanceof Map<?,?> map){Map<String,Object> out=new HashMap<>();for(var e:map.entrySet())out.put(String.valueOf(e.getKey()),copyValue(e.getValue()));return out;}
        if(value instanceof List<?> list){List<Object> out=new ArrayList<>();for(var item:list)out.add(copyValue(item));return out;}return value;
    }
    public BlockManagerState copy(){
        BlockManagerState out=new BlockManagerState();
        for(var row:blocks)out.blocks.add(copyRow(row));for(var row:palettes)out.palettes.add(copyRow(row));for(var row:folders)out.folders.add(copyRow(row));return out;
    }
    static String blockName(Map<String,Object> row){return row.get("name") instanceof String name&&!name.isEmpty()?name:null;}
    static Set<String> ambiguousNames(List<HashMap<String,Object>> rows){
        Set<String> names=new HashSet<>(),duplicates=new HashSet<>();for(var row:rows){String name=blockName(row);if(name!=null&&!names.add(name))duplicates.add(name);}return duplicates;
    }
    private static List<HashMap<String,Object>> legacyRows(List<HashMap<String,Object>> rows){
        Set<String> duplicates=ambiguousNames(rows);List<HashMap<String,Object>> out=new ArrayList<>();
        for(var row:rows){String name=blockName(row);if(name==null||duplicates.contains(name))out.add(row);}return out;
    }
    /** Allow existing anomalies only if every such row is retained unchanged, in its relative order. */
    static void validateImportTransition(BlockManagerState before,BlockManagerState after)throws IOException {
        before.validateFolders();after.validateFolders();
        if(!same(legacyRows(before.blocks),legacyRows(after.blocks)))throw new IOException("Import must preserve existing duplicate/unnamed rows and cannot introduce new ones");
    }
    public LinkedHashMap<File,String> files(String blocksPath,String palettesPath)throws IOException {
        validatePaths(blocksPath,palettesPath);
        LinkedHashMap<File,String> out=new LinkedHashMap<>();out.put(new File(blocksPath),JSON.toJson(blocks));out.put(new File(palettesPath),JSON.toJson(palettes));
        out.put(new BlockFoldersStore(palettesPath).storageFile(),JSON.toJson(Map.of("folders",folders)));return out;
    }
    private static void validatePaths(String blocks,String palettes)throws IOException {
        Set<String> paths=new HashSet<>();for(File f:List.of(new File(blocks),new File(palettes),new BlockFoldersStore(palettes).storageFile()))
            if(!paths.add(f.getCanonicalPath()))throw new IOException("Block, palette and folder files must be different");
    }
    public static String canonical(Object value){return JSON.toJson(sort(JSON.toJsonTree(value)));}
    private static JsonElement sort(JsonElement e){
        if(e.isJsonObject()){JsonObject o=new JsonObject();var keys=new TreeSet<String>();for(var en:e.getAsJsonObject().entrySet())keys.add(en.getKey());for(String key:keys)o.add(key,sort(e.getAsJsonObject().get(key)));return o;}
        if(e.isJsonArray()){JsonArray a=new JsonArray();for(var item:e.getAsJsonArray())a.add(sort(item));return a;}return e;
    }
    public static boolean same(Object a,Object b){return canonical(a).equals(canonical(b));}
    public static int paletteIndex(Object value){try{double n=Double.parseDouble(String.valueOf(value));return n==(int)n?(int)n:Integer.MIN_VALUE;}catch(Exception e){return Integer.MIN_VALUE;}}
    /** Logical references survive later palette reordering/removal. Never write this form to block.json. */
    public BlockManagerState logical()throws IOException {
        BlockManagerState out=copy();out.ensurePaletteIds();
        for(var b:out.blocks){int i=paletteIndex(b.get("palette"))-9;if(i>=0&&i<out.palettes.size())b.put("palette","@palette:"+out.palettes.get(i).get(PALETTE_ID));}
        return out;
    }
    public void materialize()throws IOException {
        Map<String,String> keys=new HashMap<>();for(int i=0;i<palettes.size();i++)keys.put("@palette:"+palettes.get(i).get(PALETTE_ID),String.valueOf(i+9));
        for(var b:blocks){Object p=b.get("palette");if(p instanceof String s&&s.startsWith("@palette:")){String key=keys.get(s);if(key==null)throw new IOException("Missing palette for "+b.get("name"));b.put("palette",key);}}
    }
}
