package pro.sketchware.activities.blocksmanager;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.ToNumberPolicy;
import java.io.*;
import java.nio.file.Files;
import java.util.*;

/** One durable import checkpoint. Field-level three-way undo never overwrites a later user edit. */
public final class BlockImportHistory {
    private static final Gson JSON=new GsonBuilder().serializeNulls().setObjectToNumberStrategy(ToNumberPolicy.BIG_DECIMAL).create();
    private BlockImportHistory(){}
    public static final class Record {
        public int version=1;
        public String blocksPath,palettesPath;
        public long time=System.currentTimeMillis();
        public boolean undone;
        public BlockManagerState before,after;
    }
    public static Record load(File file,String blocks,String palettes)throws IOException {
        if(!file.exists())throw new IOException("No import to undo");
        try {
            Record r=JSON.fromJson(new String(Files.readAllBytes(file.toPath()),java.nio.charset.StandardCharsets.UTF_8),Record.class);
            if(r==null||r.version!=1||r.undone||r.before==null||r.after==null||!new File(blocks).getCanonicalPath().equals(r.blocksPath)
                    ||!new File(palettes).getCanonicalPath().equals(r.palettesPath))throw new IOException("No matching import to undo");
            return r;
        }catch(RuntimeException bad){throw new IOException("Cannot read import history",bad);}
    }
    public static void commit(File history,String blocks,String palettes,BlockManagerState before,BlockManagerState after)throws IOException {
        BlockManagerState.validateImportTransition(before,after);
        before.ensurePaletteIds();after.ensurePaletteIds();Record r=new Record();r.blocksPath=new File(blocks).getCanonicalPath();r.palettesPath=new File(palettes).getCanonicalPath();r.before=before;r.after=after;
        var files=after.files(blocks,palettes);checkHistoryPath(files,history);files.put(history,JSON.toJson(r));BlockFolderFiles.commit(files);
    }
    private static void checkHistoryPath(Map<File,String> files,File history)throws IOException {
        for(File path:files.keySet())if(path.getCanonicalPath().equals(history.getCanonicalPath()))throw new IOException("History file overlaps manager data");
    }
    public static final class Undo {
        public BlockManagerState state;
        public int reverted,conflicts;
        public List<String> notes=new ArrayList<>();
    }
    public static Undo preview(Record r,BlockManagerState current)throws IOException {
        Undo out=new Undo();var before=r.before.logical();var after=r.after.logical();out.state=current.logical();
        var currentFolders=index(out.state.folders,"id");var currentPalettes=index(out.state.palettes,BlockManagerState.PALETTE_ID);
        mergeRows(before.blocks,after.blocks,out.state.blocks,"name",out,(key,value)->{
            if("folder".equals(key)&&value!=null&&!value.toString().isEmpty())return currentFolders.containsKey(value.toString());
            if("palette".equals(key)&&value instanceof String s&&s.startsWith("@palette:"))return currentPalettes.containsKey(s.substring(9));return true;
        });
        // Remove an imported palette only if nobody (including later user blocks) still uses it.
        mergeContainers(before.palettes,after.palettes,out.state.palettes,BlockManagerState.PALETTE_ID,out,
                row->out.state.blocks.stream().anyMatch(b->("@palette:"+row.get(BlockManagerState.PALETTE_ID)).equals(b.get("palette"))));
        // Process child folders first; preserve any parent required by retained/edited contents.
        var reversed=new ArrayList<>(after.folders);Collections.reverse(reversed);
        mergeContainers(before.folders,reversed,out.state.folders,"id",out,row->{
            Object id=row.get("id");return out.state.blocks.stream().anyMatch(b->id.equals(b.get("folder")))
                    ||out.state.palettes.stream().anyMatch(p->id.equals(p.get("folder")))
                    ||out.state.folders.stream().anyMatch(f->!id.equals(f.get("id"))&&id.equals(f.get("parent")));
        });
        out.state.materialize();return out;
    }
    private interface Allowed {boolean test(String key,Object value);}
    private interface Used {boolean test(Map<String,Object> row);}
    private static Map<String,HashMap<String,Object>> index(List<HashMap<String,Object>> rows,String key)throws IOException {
        Map<String,HashMap<String,Object>> out=new LinkedHashMap<>();
        for(var row:rows){Object value=row.get(key);if(value==null||out.put(value.toString(),row)!=null)throw new IOException("Ambiguous manager identity: "+key);}
        return out;
    }
    private static void conflict(Undo out,String text){out.conflicts++;if(out.notes.size()<100)out.notes.add(text);}
    private static void mergeRows(List<HashMap<String,Object>> before,List<HashMap<String,Object>> after,List<HashMap<String,Object>> current,
                           String id,Undo out,Allowed allowed)throws IOException {
        var b=groups(before,id);var a=groups(after,id);var c=groups(current,id);
        for(var entry:a.entrySet()){
            String name=entry.getKey();var oldRows=b.getOrDefault(name,List.of());var importedRows=entry.getValue();var currentRows=c.getOrDefault(name,List.of());
            if(BlockManagerState.same(oldRows,importedRows))continue; // Unrelated legacy duplicates are not an undo error.
            if(oldRows.size()>1||importedRows.size()!=1||currentRows.size()>1){conflict(out,name+": ambiguous identity; all copies kept");continue;}
            var previous=oldRows.isEmpty()?null:oldRows.get(0);var imported=importedRows.get(0);var now=currentRows.isEmpty()?null:currentRows.get(0);
            if(now==null){conflict(out,name+": deleted later; kept deleted");continue;}
            if(previous==null){if(BlockManagerState.same(now,imported)){current.remove(now);out.reverted++;}else conflict(out,name+": edited later; kept");continue;}
            if("name".equals(id)) {
                Map<String,Object> oldLocation=location(previous),importedLocation=location(imported),nowLocation=location(now);
                if(!BlockManagerState.same(oldLocation,importedLocation)) {
                    if(BlockManagerState.same(nowLocation,importedLocation)&&allowed.test("palette",previous.get("palette"))&&allowed.test("folder",previous.get("folder"))) {
                        now.remove("palette");now.remove("folder");now.putAll(oldLocation);out.reverted++;
                    } else conflict(out,name+": location edited or original destination removed; kept");
                }
            }
            Set<String> fields=new HashSet<>(previous.keySet());fields.addAll(imported.keySet());
            for(String key:fields){
                if("name".equals(id)&&("palette".equals(key)||"folder".equals(key)))continue;
                boolean had=previous.containsKey(key),has=imported.containsKey(key);
                if(had==has&&BlockManagerState.same(previous.get(key),imported.get(key)))continue;
                if(now.containsKey(key)==has&&BlockManagerState.same(now.get(key),imported.get(key))&&allowed.test(key,previous.get(key))){
                    if(had)now.put(key,previous.get(key));else now.remove(key);out.reverted++;
                }else conflict(out,name+" / "+key+": later edit or missing destination; kept");
            }
        }
    }
    private static Map<String,List<HashMap<String,Object>>> groups(List<HashMap<String,Object>> rows,String id){
        Map<String,List<HashMap<String,Object>>> out=new LinkedHashMap<>();
        for(var row:rows)if(row.get(id) instanceof String name&&!name.isEmpty())out.computeIfAbsent(name,k->new ArrayList<>()).add(row);
        return out; // Unnamed/header rows have no stable identity and are never modified by name-based Undo.
    }
    private static Map<String,Object> location(Map<String,Object> row){
        Map<String,Object> out=new HashMap<>();for(String key:List.of("palette","folder"))if(row.containsKey(key))out.put(key,row.get(key));return out;
    }
    private static void mergeContainers(List<HashMap<String,Object>> before,List<HashMap<String,Object>> after,List<HashMap<String,Object>> current,
                           String id,Undo out,Used used)throws IOException {
        var b=index(before,id);var c=index(current,id);
        for(var imported:after){String name=String.valueOf(imported.get(id));var previous=b.get(name);var now=c.get(name);
            if(BlockManagerState.same(previous,imported))continue;
            if(now==null)continue;
            if(previous==null){
                if(BlockManagerState.same(now,imported)&&!used.test(now)){current.remove(now);out.reverted++;}
                else conflict(out,String.valueOf(now.get("name"))+": container edited or still in use; kept");
            }else mergeRows(List.of(previous),List.of(imported),current,id,out,(k,v)->true);
        }
    }
    /** Caller previews again at confirmation; never applies a stale undo plan. */
    public static Undo undo(File history,String blocks,String palettes)throws IOException {
        Record record=load(history,blocks,palettes);Undo plan=preview(record,BlockManagerState.readForImport(blocks,palettes));
        record.undone=true;var files=plan.state.files(blocks,palettes);checkHistoryPath(files,history);files.put(history,JSON.toJson(record));BlockFolderFiles.commit(files);return plan;
    }
}
