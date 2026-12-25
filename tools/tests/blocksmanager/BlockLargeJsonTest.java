package pro.sketchware.activities.blocksmanager;

import com.google.gson.Gson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Large block code/attachments are data; do not execute them or download their dependencies. */
public final class BlockLargeJsonTest {
    private static int checks;
    private static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
    public static void main(String[] args)throws Exception {
        Gson json=new Gson();String code="// large source\n"+"x".repeat(9*1024*1024);
        var block=new HashMap<String,Object>();block.put("name","largeSource");block.put("spec","large block");
        block.put("type"," ");block.put("code",code);block.put("language","java");block.put("palette","-2");block.put("folder","r");
        block.put("files",List.of(Map.of("name","Info.txt","content","محتوى عربي")));
        String text=json.toJson(List.of(block));
        check(text.getBytes(StandardCharsets.UTF_8).length>8*1024*1024,"fixture exceeds old byte limit");
        check(text.length()>8*1024*1024,"fixture exceeds old char limit too");
        String read=BlockJsonImport.read(new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8)));
        check(read.equals(text),"large UTF-8 stream changed");
        var parsed=BlockJsonImport.parse(read);check(code.equals(parsed.get(0).get("code")),"large block code changed");
        check(((Map<?,?>)((List<?>)parsed.get(0).get("files")).get(0)).get("content").equals("محتوى عربي"),"UTF-8 attached text changed");
        var folder=new HashMap<String,Object>();folder.put("id","r");folder.put("name","Large folder");folder.put("parent","");
        String bundle=BlockFolderJson.export("r",List.of(block),List.of(),List.of(folder));
        check(bundle.length()>8*1024*1024,"large folder exported");
        var imported=BlockFolderJson.parse(bundle);
        check(imported.blockCount==1&&imported.folderCount==1,"large folder counts");
        check(code.equals(imported.folder.blocks.get(0).get("code")),"large folder payload changed");
        var plan=BlockFolderJson.plan(imported,List.of(),List.of(),List.of(),"",List.of());
        check(plan.added==1&&plan.hasChanges,"large folder plans normally");
        Path temp=Files.createTempDirectory("large-block-json-");
        try {
            String blocks=temp.resolve("blocks.json").toString(),palettes=temp.resolve("palettes.json").toString();
            BlockManagerState state=new BlockManagerState();state.blocks=plan.blocks;state.palettes=plan.palettes;state.folders=plan.folders;
            BlockFolderFiles.commit(state.files(blocks,palettes));
            var reopened=BlockManagerState.read(blocks,palettes);
            check(reopened.blocks.size()==1&&code.equals(reopened.blocks.get(0).get("code")),"large imported file reopens without truncation");
            check(new BlockFoldersStore(palettes).storageFile().isFile(),"large import retained folder metadata");
            check(code.equals(BlockFolderJson.parse(BlockFolderJson.export(plan.rootId,reopened.blocks,reopened.palettes,reopened.folders)).folder.blocks.get(0).get("code")),"large export/import/re-export");
            // A multibyte stream can exceed 8 MiB even if it contains fewer than 8M characters.
            String multi=json.toJson(Map.of("name","unicode","spec","unicode","code","ع".repeat(5*1024*1024)));
            check(multi.length()<8*1024*1024&&multi.getBytes(StandardCharsets.UTF_8).length>8*1024*1024,"multibyte fixture boundaries");
            check(BlockJsonImport.parse(BlockJsonImport.read(new ByteArrayInputStream(multi.getBytes(StandardCharsets.UTF_8)))).get(0).get("code").equals("ع".repeat(5*1024*1024)),"large multibyte JSON accepted");
        } finally {try(var files=Files.walk(temp)){for(Path file:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(file);}}
        System.out.println("BlockLargeJsonTest: "+checks+" checks PASS (9 MiB source, UTF-8, folder export/import, persistence/reopen)");
    }
}
