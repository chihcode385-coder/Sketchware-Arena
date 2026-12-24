package pro.sketchware.activities.blocksmanager;

import com.google.gson.Gson;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Restore vs duplicate-name regression; optional local bundle argument is data only, never compiled/run. */
public final class BlockFolderRestoreTest {
    static final Gson JSON=new Gson();static int checks;
    static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
    static HashMap<String,Object> block(String name,String palette,String code){
        var b=new HashMap<String,Object>();b.put("name",name);b.put("spec",name);b.put("type"," ");b.put("code",code);b.put("palette",palette);b.put("color","#123456");return b;
    }
    static BlockFolderJson.Bundle bundle(List<HashMap<String,Object>> blocks)throws Exception {
        return BlockFolderJson.parse(JSON.toJson(Map.of("format",BlockFolderJson.FORMAT,"version",1,"folder",
                Map.of("name","Restore","blocks",blocks,"palettes",List.of(),"folders",List.of()))));
    }
    static HashMap<String,Object> named(List<HashMap<String,Object>> blocks,String name){return blocks.stream().filter(b->name.equals(b.get("name"))).findFirst().orElseThrow();}
    public static void main(String[]args)throws Exception {
        var backup=bundle(List.of(block("deleted","-2","backup deleted"),block("active","-2","backup active"),block("fresh","-2","backup fresh")));
        var deleted=block("deleted","-1.0","old deleted");deleted.put("folder","gone");
        var active=block("active","9","live user code");active.put("files",List.of(Map.of("name","User.java","content","user helper")));active.put("aiChat","keep-chat");
        var existing=new ArrayList<HashMap<String,Object>>(List.of(deleted,active));String snapshot=JSON.toJson(existing);
        var plan=BlockFolderJson.plan(backup,existing,List.of(),List.of(),"",List.of());
        check(plan.restored==1&&plan.added==1&&plan.duplicates==1&&plan.movableDuplicates==1,"deleted restored, active skipped, new added");
        check(plan.hasChanges,"real restoration changes exist");check(plan.blocks.size()==3,"no duplicate-name append for deleted row");
        check(named(plan.blocks,"deleted").get("code").equals("backup deleted"),"deleted block definition restored from backup");
        check(BlockLanguages.isDirect(named(plan.blocks,"deleted")),"restored row no longer in recycle bin");
        check(named(plan.blocks,"deleted").get("folder").equals(plan.rootId),"restored row bound to new folder");
        check(named(plan.blocks,"active").equals(active),"active definition/location untouched without consent");
        check(JSON.toJson(existing).equals(snapshot),"preview never mutates source rows");
        var moved=BlockFolderJson.plan(backup,existing,List.of(),List.of(),"",List.of(),true);
        check(moved.moved==1&&moved.restored==1&&moved.added==1&&moved.duplicates==0,"explicit move uses existing active blocks");
        check(named(moved.blocks,"active").get("code").equals("live user code"),"move never overwrites active code with backup");
        check(named(moved.blocks,"active").get("files").equals(active.get("files")),"active helper content preserved");
        check(named(moved.blocks,"active").get("aiChat").equals("keep-chat"),"same active block keeps chat identity");
        check(named(moved.blocks,"active").get("folder").equals(moved.rootId),"active membership moved only with consent");
        var allActive=new ArrayList<HashMap<String,Object>>();for(var b:backup.folder.blocks){var row=new HashMap<>(b);row.put("palette","-2");allActive.add(row);}
        var skipped=BlockFolderJson.plan(backup,allActive,List.of(),List.of(),"",List.of());
        check(!skipped.hasChanges&&skipped.rootId==null,"all-active duplicates are an explicit no-op");
        check(skipped.folderCount==0&&skipped.folders.isEmpty()&&skipped.palettes.isEmpty(),"all-skipped creates no empty shells");
        check(skipped.blocks.equals(allActive),"all-skipped retains original block data");
        var blocked=BlockFolderJson.plan(backup,existing,List.of(),List.of(),"",List.of("deleted","active","fresh"),true);
        check(!blocked.hasChanges&&blocked.restored==0&&blocked.moved==0&&blocked.duplicates==3,"built-ins protected even with move option");
        var empty=BlockFolderJson.plan(bundle(List.of()),List.of(),List.of(),List.of(),"",List.of());
        check(empty.hasChanges&&empty.folderCount==1,"genuinely empty backup folders still restore");
        var clash=new ArrayList<HashMap<String,Object>>(List.of(block("active","-1","old tombstone"),active));
        var protectedLive=BlockFolderJson.plan(bundle(List.of(block("active","-2","backup"))),clash,List.of(),List.of(),"",List.of());
        check(!protectedLive.hasChanges&&protectedLive.restored==0,"active copy takes priority over recycled duplicate in legacy data");
        var numeric=block("deleted","-1","old");numeric.put("palette",-1.0);
        check(BlockFolderJson.plan(bundle(List.of(block("deleted","-2","backup"))),List.of(numeric),List.of(),List.of(),"",List.of()).restored==1,"numeric recycle marker recognized");
        persistenceReadback(backup);
        if(args.length>0) realBundle(Path.of(args[0]));
        System.out.println("BlockFolderRestoreTest PASS ("+checks+" checks)");
    }
    static void persistenceReadback(BlockFolderJson.Bundle bundle)throws Exception {
        Path dir=Files.createTempDirectory("folder-restore-readback");
        try {
            File blocks=dir.resolve("blocks.json").toFile(),palettes=dir.resolve("palettes.json").toFile();
            var deleted=new ArrayList<HashMap<String,Object>>();for(var b:bundle.folder.blocks){var row=new HashMap<>(b);row.put("palette","-1");deleted.add(row);}
            var store=new BlockFoldersStore(palettes.getPath());
            var plan=BlockFolderJson.plan(bundle,deleted,List.of(),store.snapshotRecords(),"",List.of());
            var files=new LinkedHashMap<File,String>();files.put(blocks,JSON.toJson(plan.blocks));files.put(palettes,JSON.toJson(plan.palettes));files.put(store.storageFile(),JSON.toJson(Map.of("folders",plan.folders)));BlockFolderFiles.commit(files);
            var fresh=new BlockFoldersStore(palettes.getPath());
            @SuppressWarnings("unchecked") ArrayList<HashMap<String,Object>> loaded=JSON.fromJson(Files.readString(blocks.toPath()),new com.google.gson.reflect.TypeToken<ArrayList<HashMap<String,Object>>>(){}.getType());
            long visible=loaded.stream().filter(b->BlockLanguages.isDirect(b)&&plan.rootId.equals(BlockLanguages.folderOf(b,fresh))).count();
            check(visible==bundle.blockCount,"real fresh-store/UI filter sees every restored block");
        } finally {try(var paths=Files.walk(dir)){for(var p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    }
    static void realBundle(Path path)throws Exception {
        BlockFolderJson.Bundle bundle;
        try(InputStream in=Files.newInputStream(path)){bundle=BlockFolderJson.parse(BlockJsonImport.read(in));}
        check(bundle.blockCount>0,"local attachment contains blocks");
        var clean=BlockFolderJson.plan(bundle,List.of(),List.of(),List.of(),"",List.of());
        check(clean.added==bundle.blockCount,"local attachment clean import count");
        var deleted=new ArrayList<HashMap<String,Object>>();for(var b:clean.blocks){var row=new HashMap<>(b);row.put("palette","-1");deleted.add(row);}
        var restore=BlockFolderJson.plan(bundle,deleted,List.of(),List.of(),"",List.of());
        check(restore.restored==bundle.blockCount&&restore.added==0&&restore.duplicates==0,"local attachment restores all recycled entries");
        check(restore.blocks.size()==bundle.blockCount,"local attachment no duplicate rows");
        for(int i=0;i<clean.blocks.size();i++){
            var a=new HashMap<>(clean.blocks.get(i));var b=new HashMap<>(restore.blocks.get(i));a.remove("folder");b.remove("folder");
            check(a.equals(b),"local attachment block payload kept exactly");
        }
        var live=BlockFolderJson.plan(bundle,clean.blocks,List.of(),clean.folders,"",List.of());
        check(!live.hasChanges&&live.folderCount==0,"local attachment all-active skip creates no empty folder");
        var move=BlockFolderJson.plan(bundle,clean.blocks,List.of(),clean.folders,"",List.of(),true);
        check(move.moved==bundle.blockCount&&move.blocks.size()==bundle.blockCount,"local attachment explicit existing move count");
        persistenceReadback(bundle);
        System.out.println("Local bundle verified: blocks="+bundle.blockCount+", clean="+clean.added+", recycled_restored="+restore.restored+", explicit_moved="+move.moved);
    }
}
