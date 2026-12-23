package pro.sketchware.activities.blocksmanager;

import com.google.gson.Gson;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Deterministic round-trip and real-file rollback coverage; no Android picker/device/network. */
public final class BlockFolderJsonTest {
    static int checks;
    static final Gson JSON=new Gson();
    static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
    interface Checked {void run()throws Exception;}
    static void reject(Checked fn,String why)throws Exception {try{fn.run();throw new AssertionError("Accepted "+why);}catch(IOException expected){checks++;}}
    static HashMap<String,Object> map(Object... pairs){HashMap<String,Object> out=new HashMap<>();for(int i=0;i<pairs.length;i+=2)out.put((String)pairs[i],pairs[i+1]);return out;}
    static HashMap<String,Object> folder(String id,String name,String parent){return map("id",id,"name",name,"parent",parent);}
    static HashMap<String,Object> block(String name,String palette,String folder){return map("name",name,"spec","show %s.text","type"," ","code","System.out.println(%1$s);","color","#8a55d7","language","java","palette",palette,"folder",folder);}
    static HashMap<String,Object> emptyNode(String name){return map("name",name,"blocks",List.of(),"palettes",List.of(),"folders",List.of());}
    static String bundle(Object node){return JSON.toJson(map("format",BlockFolderJson.FORMAT,"version",1,"folder",node));}
    public static void main(String[] args)throws Exception {
        var folders=new ArrayList<HashMap<String,Object>>(List.of(folder("r","My folder",""),folder("c","Child","r"),folder("e","Empty","r"),folder("outside","Outside","")));
        var palettes=new ArrayList<HashMap<String,Object>>(List.of(map("name","Legacy","color","#123456","folder","r"),map("name","Unrelated","color","#654321","folder","outside")));
        var root=block("rootBlock","-2","r");root.put("files",List.of(map("name","Helper.java","content","class Helper {}")));root.put("dependencies","a.b:lib:1.0");root.put("imports","java.util.List");
        root.put("translations",map("kotlin",map("code","println(%1$s)")));root.put("aiChat","private-chat");root.put("aiId","private-id");
        var child=block("childBlock","-2","c");child.put("language","kotlin");child.put("code","println(%1$s)");
        var blocks=new ArrayList<HashMap<String,Object>>(List.of(root,child,block("legacyBlock","9.0",""),block("excluded","10",""),block("excludedDirect","-2","outside")));
        String original=JSON.toJson(List.of(blocks,palettes,folders));
        String exported=BlockFolderJson.export("r",blocks,palettes,folders);
        check(!exported.contains("excluded"),"unrelated blocks not exported");
        check(!exported.contains("private-chat")&&!exported.contains("private-id"),"no AI chat identities in portable file");
        var restored=BlockFolderJson.parse(exported);
        check(restored.blockCount==3,"direct + child + legacy blocks all included");check(restored.folderCount==3,"includes empty child folder");check(restored.paletteCount==1,"includes legacy palette");
        check(restored.folder.blocks.size()==1,"direct root blocks exported");
        check(restored.folder.folders.get(0).blocks.size()==1,"child direct blocks exported");
        check(restored.folder.palettes.get(0).blocks.get(0).get("name").equals("legacyBlock"),"numeric legacy palette index recognized");
        for(String key:List.of("code","imports","language","dependencies","files","translations","spec"))check(root.get(key).equals(restored.folder.blocks.get(0).get(key)),"preserves "+key);
        check(original.equals(JSON.toJson(List.of(blocks,palettes,folders))),"export never mutates source data");
        var existingFolders=new ArrayList<HashMap<String,Object>>(List.of(folder("d","Destination",""),folder("collision","My folder","d")));
        var existingPalettes=new ArrayList<HashMap<String,Object>>(List.of(map("name","Already here","color","#ffffff")));
        var existingBlocks=new ArrayList<HashMap<String,Object>>(List.of(block("rootBlock","-2","d")));
        var plan=BlockFolderJson.plan(restored,existingBlocks,existingPalettes,existingFolders,"d",List.of());
        check(plan.added==2&&plan.duplicates==1,"duplicate block skipped, not renamed or overwritten");
        check(plan.folderCount==3&&plan.paletteCount==1,"folder/palette restore counts");
        check("My folder (2)".equals(plan.rootName),"colliding root folder renamed instead of merged");
        check(plan.folders.get(2).get("parent").equals("d"),"restores beneath selected folder");
        check(!Set.of("r","c","e","d","collision").contains(plan.rootId),"fresh local folder ids");
        var importedChild=plan.blocks.stream().filter(b->"childBlock".equals(b.get("name"))).findFirst().orElseThrow();
        var childFolder=plan.folders.stream().filter(f->"Child".equals(f.get("name"))).findFirst().orElseThrow();
        check(importedChild.get("folder").equals(childFolder.get("id")),"child block remapped to child id");
        check(childFolder.get("parent").equals(plan.rootId),"child hierarchy remapped");
        var importedPalette=plan.palettes.get(1);check(importedPalette.get("folder").equals(plan.rootId),"palette remapped to restored folder");
        var importedLegacy=plan.blocks.stream().filter(b->"legacyBlock".equals(b.get("name"))).findFirst().orElseThrow();
        check(importedLegacy.get("palette").equals("10"),"palette index rebased after existing palettes");
        check(plan.blocks.get(0).equals(existingBlocks.get(0)),"existing block kept unchanged");
        check(existingFolders.size()==2&&existingPalettes.size()==1&&existingBlocks.size()==1,"preview has no mutation/write");
        var allPlan=BlockFolderJson.plan(restored,List.of(),List.of(),List.of(),"",List.of());
        var roundTrip=BlockFolderJson.parse(BlockFolderJson.export(allPlan.rootId,allPlan.blocks,allPlan.palettes,allPlan.folders));
        check(JSON.toJson(roundTrip.folder).equals(JSON.toJson(restored.folder)),"export/import/export exact portable tree roundtrip");
        var second=BlockFolderJson.plan(restored,allPlan.blocks,allPlan.palettes,allPlan.folders,"",List.of());
        check(second.added==0&&second.duplicates==3,"repeated import skips every existing block");
        check(second.rootName.equals("My folder (2)"),"repeated import adds separately named folder");
        check(BlockFolderJson.plan(restored,List.of(),List.of(),List.of(),"",List.of("rootBlock","childBlock","legacyBlock")).added==0,"bundled/reserved block names are protected");
        reject(()->BlockFolderJson.plan(restored,List.of(),List.of(),List.of(),"missing",List.of()),"missing destination folder");
        reject(()->BlockFolderJson.parse(exported.replace("\"version\":1","\"version\":2")),"unsupported version");
        reject(()->BlockFolderJson.parse(exported.replace("\"version\":1","\"version\":1.5")),"fractional version");
        reject(()->BlockFolderJson.parse(exported.replace(BlockFolderJson.FORMAT,"other-format")),"unrecognized envelope");
        reject(()->BlockFolderJson.parse("[]"),"plain block array as folder");
        reject(()->BlockFolderJson.parse(bundle(map("name","X","blocks",null,"palettes",List.of(),"folders",List.of()))),"missing blocks array");
        reject(()->BlockFolderJson.parse(bundle(emptyNode(" "))),"empty folder name");
        var duplicate=emptyNode("Dup");duplicate.put("blocks",List.of(block("same","-2","")));var duplicateChild=emptyNode("Child");duplicateChild.put("blocks",List.of(block("same","-2","")));duplicate.put("folders",List.of(duplicateChild));
        reject(()->BlockFolderJson.parse(bundle(duplicate)),"duplicate block names across folders");
        var badPalette=emptyNode("X");badPalette.put("palettes",List.of(map("name","P","color","red","blocks",List.of())));
        reject(()->BlockFolderJson.parse(bundle(badPalette)),"bad palette color");
        var deep=emptyNode("0");var cursor=deep;for(int i=1;i<15;i++){var n=emptyNode("level"+i);cursor.put("folders",List.of(n));cursor=n;}final var tooDeep=deep;
        reject(()->BlockFolderJson.parse(bundle(tooDeep)),"folder depth limit");
        var many=emptyNode("Root");many.put("folders",Collections.nCopies(256,emptyNode("Empty")));
        reject(()->BlockFolderJson.parse(bundle(many)),"total folder limit");
        var large=emptyNode("Large");List<Object> manyBlocks=new ArrayList<>();for(int i=0;i<2001;i++)manyBlocks.add(block("block"+i,"-2",""));large.put("blocks",manyBlocks);
        reject(()->BlockFolderJson.parse(bundle(large)),"aggregate block limit");
        var cycle=List.of(folder("r","R","c"),folder("c","C","r"));reject(()->BlockFolderJson.export("r",List.of(),List.of(),cycle),"export hierarchy cycle");
        reject(()->BlockFolderJson.export("absent",blocks,palettes,folders),"export unknown folder");
        fileTransaction();
        System.out.println("BlockFolderJsonTest PASS ("+checks+" checks)");
    }
    static void fileTransaction()throws Exception {
        Path dir=Files.createTempDirectory("block-folder-files");
        try {
            File blocks=dir.resolve("blocks.json").toFile(),palettes=dir.resolve("palettes.json").toFile(),folders=dir.resolve("folders.json").toFile();
            Files.writeString(blocks.toPath(),"old blocks");Files.writeString(palettes.toPath(),"old palettes");
            LinkedHashMap<File,String> files=new LinkedHashMap<>();files.put(blocks,"new blocks");files.put(palettes,"new palettes");files.put(folders,"new folders");
            int[] calls={0};
            reject(()->BlockFolderFiles.commit(files,(stage,target)->{Files.move(stage,target,StandardCopyOption.REPLACE_EXISTING);if(++calls[0]==2)throw new IOException("injected after replacing second file");}),"mid-commit injected failure");
            check(Files.readString(blocks.toPath()).equals("old blocks"),"rollback restores block data");
            check(Files.readString(palettes.toPath()).equals("old palettes"),"rollback restores palette data even after post-move failure");
            check(!folders.exists(),"failed import creates no folder data");
            calls[0]=0;reject(()->BlockFolderFiles.commit(files,(stage,target)->{Files.move(stage,target,StandardCopyOption.REPLACE_EXISTING);if(++calls[0]==3)throw new IOException("third write failure");}),"failure after new folder file created");
            check(!folders.exists(),"rollback deletes newly created destination");
            BlockFolderFiles.commit(files);
            check(Files.readString(blocks.toPath()).equals("new blocks")&&Files.readString(palettes.toPath()).equals("new palettes")&&Files.readString(folders.toPath()).equals("new folders"),"successful multi-file commit");
            File nonDir=dir.resolve("not-a-directory").toFile();Files.writeString(nonDir.toPath(),"x");
            var failStage=new LinkedHashMap<File,String>();failStage.put(blocks,"should never appear");failStage.put(new File(nonDir,"bad.json"),"bad");
            reject(()->BlockFolderFiles.commit(failStage),"staging failure");check(Files.readString(blocks.toPath()).equals("new blocks"),"staging failure leaves destinations untouched");
            try(var paths=Files.list(dir)){check(paths.noneMatch(p->p.getFileName().toString().startsWith(".block-folder-")),"no staged temporary files left");}
        } finally {try(var paths=Files.walk(dir)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    }
}
