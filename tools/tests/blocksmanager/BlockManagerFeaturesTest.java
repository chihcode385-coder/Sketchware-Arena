package pro.sketchware.activities.blocksmanager;

import com.google.gson.Gson;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.*;

/** Pure planning + actual temp-file history/read-back; never executes attachment code or calls an AI. */
public final class BlockManagerFeaturesTest {
    static final Gson JSON=new Gson();static int checks;
    static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
    interface Checked {void run()throws Exception;}
    static void reject(Checked fn,String why)throws Exception{try{fn.run();throw new AssertionError("Accepted "+why);}catch(IOException expected){checks++;}}
    static HashMap<String,Object> row(Object... pairs){var out=new HashMap<String,Object>();for(int i=0;i<pairs.length;i+=2)out.put((String)pairs[i],pairs[i+1]);return out;}
    static HashMap<String,Object> block(String name,String palette,String code){return row("name",name,"spec",name,"type"," ","palette",palette,"code",code,"color","#123456");}
    static HashMap<String,Object> named(List<HashMap<String,Object>> rows,String name){return rows.stream().filter(b->name.equals(b.get("name"))).findFirst().orElseThrow();}
    static BlockManagerState initial()throws Exception{
        var state=new BlockManagerState();state.folders.add(row("id","original","name","Original","parent",""));
        state.palettes.add(row("name","Original palette","color","#123456","folder","original"));
        var active=block("active","9","user original");active.put("files",List.of(row("name","Helper.java","content","line1\nneedle here")));active.put("aiChat","local-chat");state.blocks.add(active);
        state.blocks.add(block("deleted","-1","deleted old"));state.ensurePaletteIds();return state;
    }
    static BlockFolderJson.Bundle incoming()throws Exception{
        var active=block("active","9","imported update");active.put("files",List.of(row("name","Helper.java","content","updated helper")));
        return BlockFolderJson.parse(JSON.toJson(Map.of("format",BlockFolderJson.FORMAT,"version",1,"folder",Map.of("name","Imported","blocks",List.of(block("newBlock","-2","new body"),block("deleted","-2","restored body")),"palettes",List.of(Map.of("name","Imported palette","color","#123456","blocks",List.of(active))),"folders",List.of()))));
    }
    static BlockManagerState imported(BlockManagerState before,Map<String,String> actions)throws Exception{
        var bundle=BlockImportSelection.filtered(incoming(),actions);
        var p=BlockFolderJson.plan(bundle,before.blocks,before.palettes,before.folders,"",Set.of(),false,actions);
        BlockManagerState after=new BlockManagerState();after.blocks=p.blocks;after.palettes=p.palettes;after.folders=p.folders;after.ensurePaletteIds();return after;
    }
    static BlockImportHistory.Record record(BlockManagerState before,BlockManagerState after){var r=new BlockImportHistory.Record();r.before=before;r.after=after;return r;}
    public static void main(String[] args)throws Exception{
        selection();undo();tools();batch();fileHistory();if(args.length>0)attachment(Path.of(args[0]));
        System.out.println("BlockManagerFeaturesTest PASS ("+checks+" checks)");
    }
    static void selection()throws Exception {
        var before=initial();var bundle=incoming();String original=JSON.toJson(bundle);
        var items=BlockImportSelection.items(bundle,before.blocks,Set.of());
        check(items.size()==3,"every imported block reviewed");var decisions=BlockImportSelection.decisions(items);
        check(decisions.keySet().equals(Set.of("newBlock","deleted")),"new/deleted selected, existing not silently updated");
        check(items.stream().filter(i->"active".equals(i.name)).findFirst().orElseThrow().path.equals("Imported/Imported palette"),"preview contains hierarchy path");
        var identities=new BlockManagerState();identities.palettes.add(row("name","Foo","color","#123456"));identities.palettes.add(row("name","Foo","color","#123456",BlockManagerState.PALETTE_ID,"legacy-0-Foo"));identities.ensurePaletteIds();
        check(!identities.palettes.get(0).get(BlockManagerState.PALETTE_ID).equals(identities.palettes.get(1).get(BlockManagerState.PALETTE_ID)),"new legacy palette cannot collide with an existing stable identity");
        check(identities.palettes.get(1).get(BlockManagerState.PALETTE_ID).equals("legacy-0-Foo"),"explicit palette identity never reassigned");
        var protectedItems=BlockImportSelection.items(bundle,before.blocks,Set.of("deleted"));check(!BlockImportSelection.decisions(protectedItems).containsKey("deleted"),"built-in protected in preview");
        var filtered=BlockImportSelection.filtered(bundle,Map.of("newBlock",BlockImportSelection.IMPORT));
        check(filtered.blockCount==1&&filtered.folder.blocks.size()==1&&filtered.folder.palettes.get(0).blocks.isEmpty(),"selective folder filtering");
        check(JSON.toJson(bundle).equals(original),"preview/filter do not mutate bundle");
        var selected=imported(before,Map.of("newBlock",BlockImportSelection.IMPORT));check(selected.blocks.size()==3&&named(selected.blocks,"active").get("code").equals("user original"),"unselected active code unchanged");
        var updated=imported(before,Map.of("active",BlockImportSelection.UPDATE));
        check(named(updated.blocks,"active").get("code").equals("imported update"),"explicit incoming update applied");
        check(named(updated.blocks,"active").get("aiChat").equals("local-chat"),"local chat identity retained on update");
        var moved=imported(before,Map.of("active",BlockImportSelection.MOVE));check(named(moved.blocks,"active").get("code").equals("user original"),"move-existing keeps live code");
        BlockImportSelection.verify(items,before.blocks,decisions);
        var stale=before.copy();named(stale.blocks,"deleted").put("code","later edit");reject(()->BlockImportSelection.verify(items,stale.blocks,decisions),"stale deleted row review");
        var created=before.copy();created.blocks.add(block("newBlock","-2","created meanwhile"));reject(()->BlockImportSelection.verify(items,created.blocks,decisions),"new name created while reviewing");
        var flat=BlockImportSelection.flat(bundle.folder.blocks,before.blocks,"original",Set.of(),decisions);
        check(flat.added==1&&flat.restored==1&&flat.blocks.size()==3,"flat file also restores selected deleted block");
        var flatUpdate=BlockImportSelection.flat(bundle.folder.palettes.get(0).blocks,before.blocks,"",Set.of(),Map.of("active",BlockImportSelection.UPDATE));
        check(named(flatUpdate.blocks,"active").get("palette").equals("9")&&named(flatUpdate.blocks,"active").get("code").equals("imported update"),"flat update preserves existing membership");
        check(BlockImportSelection.flat(bundle.folder.blocks,before.blocks,"",Set.of("newBlock","deleted"),decisions).added==0,"flat built-ins not overwritten");
    }
    static void undo()throws Exception {
        var before=initial();var after=imported(before,Map.of("active",BlockImportSelection.UPDATE,"deleted",BlockImportSelection.IMPORT,"newBlock",BlockImportSelection.IMPORT));
        var r=record(before,after);var result=BlockImportHistory.preview(r,after);
        check(BlockManagerState.same(result.state,before),"unchanged import exactly reversible including folder/palette cleanup");
        var edited=after.copy();named(edited.blocks,"active").put("code","later user edit");
        var safe=BlockImportHistory.preview(r,edited);
        check(named(safe.state.blocks,"active").get("code").equals("later user edit"),"later code edit never overwritten");
        check(named(safe.state.blocks,"active").get("palette").equals("9"),"safe unrelated location reverted");
        check(safe.conflicts>0,"later edit reported as conflict");
        var editedNew=after.copy();named(editedNew.blocks,"newBlock").put("code","later new code");
        var keepNew=BlockImportHistory.preview(r,editedNew);
        check(named(keepNew.state.blocks,"newBlock").get("code").equals("later new code"),"new block edited later retained whole");
        String retainedFolder=String.valueOf(named(keepNew.state.blocks,"newBlock").get("folder"));check(keepNew.state.folders.stream().anyMatch(f->retainedFolder.equals(f.get("id"))),"retained new block keeps needed parent folder");
        var addedLater=after.copy();String newFolder=String.valueOf(named(addedLater.blocks,"newBlock").get("folder"));var extra=block("extraLater","-2","later");extra.put("folder",newFolder);addedLater.blocks.add(extra);
        var retainParent=BlockImportHistory.preview(r,addedLater);check(retainParent.state.folders.stream().anyMatch(f->newFolder.equals(f.get("id"))),"later foreign content protects folder");
        var deletedLater=after.copy();deletedLater.blocks.removeIf(b->"active".equals(b.get("name")));
        check(BlockImportHistory.preview(r,deletedLater).state.blocks.stream().noneMatch(b->"active".equals(b.get("name"))),"later user deletion not resurrected");
        var relocated=after.copy();named(relocated.blocks,"active").put("palette","-2");named(relocated.blocks,"active").put("folder","original");
        var keepLocation=BlockImportHistory.preview(r,relocated);check(named(keepLocation.state.blocks,"active").get("folder").equals("original")&&named(keepLocation.state.blocks,"active").get("palette").equals("-2"),"later location pair kept atomically");
        var missingOriginal=after.copy();missingOriginal.palettes.remove(0);for(var b:missingOriginal.blocks)if("10".equals(b.get("palette")))b.put("palette","9");
        var missing=BlockImportHistory.preview(r,missingOriginal);check(named(missing.state.blocks,"active").get("palette").equals("9"),"deleted original palette does not orphan block on undo");
        check(missing.state.palettes.size()==1&&missing.conflicts>0,"in-use imported palette retained when original gone");
        var reorder=after.copy();Collections.swap(reorder.palettes,0,1);for(var b:reorder.blocks){if("9".equals(b.get("palette")))b.put("palette","10");else if("10".equals(b.get("palette")))b.put("palette","9");}
        var reordered=BlockImportHistory.preview(r,reorder);check(reordered.state.palettes.size()==1&&named(reordered.state.blocks,"active").get("palette").equals("9"),"stable palette identity survives reorder and index rebasing");
        var addedPalette=after.copy();addedPalette.palettes.add(row("name","Later palette","color","#123456",BlockManagerState.PALETTE_ID,"later"));addedPalette.blocks.add(block("inLater","11","later"));
        var later=BlockImportHistory.preview(r,addedPalette);check(later.state.palettes.size()==2&&named(later.state.blocks,"inLater").get("palette").equals("10"),"later palette and block preserved with safe numeric rebase");
        var rename=after.copy();rename.folders.get(1).put("name","User renamed");var renamed=BlockImportHistory.preview(r,rename);check(renamed.state.folders.stream().anyMatch(f->"User renamed".equals(f.get("name"))),"later folder rename preserved");
        var newChild=after.copy();newChild.folders.add(row("id","later-child","name","Later child","parent",newFolder));
        var child=BlockImportHistory.preview(r,newChild);check(child.state.folders.stream().anyMatch(f->newFolder.equals(f.get("id"))),"later subfolder protects ancestor");
    }
    static void tools()throws Exception {
        var state=initial();named(state.blocks,"active").put("imports","java.net.URL");named(state.blocks,"active").put("dependencies","example:needle:1.0");
        named(state.blocks,"active").put("translations",row("kotlin",row("code","println(\"Needle\")","files",List.of(row("name","Helper.kt","content","needle kotlin file")))));
        var hits=BlockManagerTools.search(state.blocks,"needle",false,200);
        check(hits.stream().anyMatch(h->h.field.equals("files/Helper.java")&&h.line==2),"search helper source with line number");
        check(hits.stream().anyMatch(h->h.field.equals("dependencies")),"search dependencies");check(hits.stream().anyMatch(h->h.field.equals("translations/kotlin/code")),"search translation code");
        check(hits.stream().anyMatch(h->h.field.equals("translations/kotlin/files/Helper.kt")),"search translation helpers");
        check(BlockManagerTools.search(state.blocks,"url",false,200).get(0).field.equals("imports"),"case insensitive imports search");
        check(BlockManagerTools.search(state.blocks,"deleted old",false,200).isEmpty(),"recycle excluded by default");check(BlockManagerTools.search(state.blocks,"deleted old",true,200).size()==1,"optional recycle inclusion");
        check(BlockManagerTools.search(state.blocks,"needle",false,1).size()==1,"bounded search results");check(BlockManagerTools.search(state.blocks," ",true,200).isEmpty(),"empty query not a match-all freeze");
        var unicode=block("unicode","-2","İİİİ\nneedle");check(BlockManagerTools.search(List.of(unicode),"needle",false,2).get(0).line==2,"Unicode case handling does not shift original offsets");
        var changed=new HashMap<>(named(state.blocks,"active"));changed.put("code","new code");changed.put("imports","new.Import");changed.put("files",List.of(row("name","Other.java","content","new helper")));
        String diff=BlockManagerTools.diff(named(state.blocks,"active"),changed);
        for(String key:List.of("@@ code @@","@@ imports @@","@@ files/Helper.java @@","@@ files/Other.java @@","+ new code","- user original"))check(diff.contains(key),"diff includes "+key);
        check(BlockManagerTools.diff(changed,changed).contains("Identical"),"identical code honest");
        String huge="long line".repeat(10000);var hugeMap=block("huge","-2",huge);check(BlockManagerTools.diff(hugeMap,block("huge","-2","short")).contains("truncated"),"long diff explicitly display-truncated");check(hugeMap.get("code").equals(huge),"diff never truncates saved data");
        state.folders.add(row("id","child","name","Child","parent","original"));var direct=block("direct","-2","x");direct.put("folder","child");state.blocks.add(direct);state.blocks.add(block("outside","-2","x"));
        var inventory=BlockManagerTools.inventory("original",state);check(inventory.size()==2&&inventory.stream().anyMatch(b->"direct".equals(b.get("name"))),"folder inventory includes descendants and palette blocks, not recycled/outside");
        check(BlockManagerTools.inventory("",state).size()==3,"root folder test spans entire tree");
    }
    static void batch()throws Exception {
        var inputs=new ArrayList<HashMap<String,Object>>();for(int i=0;i<4;i++)inputs.add(block("b"+i,"-2","code"));AtomicInteger running=new AtomicInteger(),max=new AtomicInteger(),done=new AtomicInteger();
        var report=BlockBatchRunner.run(inputs,new AtomicBoolean(),b->{int n=running.incrementAndGet();max.set(Math.max(max.get(),n));int i=Integer.parseInt(b.get("name").toString().substring(1));running.decrementAndGet();return new BlockTester.Result(i==0,i==2,i==0?"":"diagnostic","");},(n,total,e)->done.incrementAndGet());
        check(report.size()==4&&max.get()==1&&done.get()==4,"serial complete batch with progress");check(report.get(0).state.equals("ok")&&report.get(1).state.equals("errors")&&report.get(2).state.equals("skipped"),"passed/error/not-tested distinguished");
        var selected=BlockBatchRunner.failedUnchanged(report,inputs);check(selected.size()==2,"only failed unchanged rows eligible for AI");
        inputs.get(1).put("code","later edit");check(BlockBatchRunner.failedUnchanged(report,inputs).size()==1,"stale test errors cannot repair changed code");
        AtomicBoolean cancelled=new AtomicBoolean();var stopped=BlockBatchRunner.run(inputs,cancelled,b->{cancelled.set(true);return new BlockTester.Result(true,false,"","");},(n,t,e)->{});check(stopped.isEmpty(),"cancel current result not mislabeled as completed");
        check(BlockBatchRunner.run(inputs,new AtomicBoolean(true),b->{throw new AssertionError("must not run");},(n,t,e)->{}).isEmpty(),"cancel before first test");
        var nested=block("nested","-2","code");var file=row("name","Helper.java","content","before");nested.put("files",List.of(file));
        var nestedReport=BlockBatchRunner.run(List.of(nested),new AtomicBoolean(),b->new BlockTester.Result(false,false,"error",""),(n,t,e)->{});
        file.put("content","after");check(BlockBatchRunner.failedUnchanged(nestedReport,List.of(nested)).isEmpty(),"nested helper changes invalidate a deep test snapshot");
        check(BlockBatchRunner.run(List.of(inputs.get(0)),new AtomicBoolean(),b->{throw new IOException("compiler unavailable");},(n,t,e)->{}).get(0).state.equals("skipped"),"tester unavailable not success");
    }
    static void fileHistory()throws Exception {
        Path dir=Files.createTempDirectory("block-import-history");try{
            String blocks=dir.resolve("blocks.json").toString(),palettes=dir.resolve("palettes.json").toString();File history=dir.resolve("private/last.json").toFile();
            var before=initial();BlockFolderFiles.commit(before.files(blocks,palettes));var after=imported(before,Map.of("newBlock",BlockImportSelection.IMPORT,"active",BlockImportSelection.UPDATE));
            BlockImportHistory.commit(history,blocks,palettes,before,after);var loaded=BlockManagerState.read(blocks,palettes);check(named(loaded.blocks,"active").get("code").equals("imported update"),"import commits state to actual files");
            check(BlockImportHistory.load(history,blocks,palettes).after.blocks.size()==3,"history persisted and reloadable");
            named(loaded.blocks,"active").put("code","later disk edit");BlockFolderFiles.commit(loaded.files(blocks,palettes));
            var result=BlockImportHistory.undo(history,blocks,palettes);var restored=BlockManagerState.read(blocks,palettes);
            check(named(restored.blocks,"active").get("code").equals("later disk edit"),"durable undo retains later edit");check(restored.blocks.size()==2&&result.conflicts>0,"durable undo removes only safe imported additions");
            reject(()->BlockImportHistory.load(history,blocks,palettes),"repeat undo already consumed");
            BlockImportHistory.commit(history,blocks,palettes,before,after);reject(()->BlockImportHistory.load(history,blocks+"different",palettes),"history from another manager path");
            reject(()->BlockManagerState.read(blocks,blocks),"overlapping manager file paths");
            reject(()->BlockImportHistory.commit(new File(blocks),blocks,palettes,before,after),"history overlaps block data");
            var invalid=before.copy();invalid.folders.add(row("id","bad","name","Bad","parent","missing"));final var brokenGraph=invalid;reject(()->brokenGraph.validate(),"broken folder graph");
            var duplicateState=before.copy();duplicateState.blocks.add(new HashMap<>(duplicateState.blocks.get(0)));final var duplicates=duplicateState;reject(()->duplicates.validate(),"duplicate row identities cannot safely checkpoint");
        }finally{try(var paths=Files.walk(dir)){for(var p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    }
    static void attachment(Path path)throws Exception {
        BlockFolderJson.Bundle bundle;try(var in=Files.newInputStream(path)){bundle=BlockFolderJson.parse(BlockJsonImport.read(in));}
        var before=new BlockManagerState();before.ensurePaletteIds();var items=BlockImportSelection.items(bundle,before.blocks,Set.of());check(items.size()==bundle.blockCount,"private local bundle every row reviewable");
        Map<String,String> actions=BlockImportSelection.decisions(items);var one=new LinkedHashMap<String,String>();one.put(items.get(0).name,actions.get(items.get(0).name));
        var filtered=BlockImportSelection.filtered(bundle,one);var plan=BlockFolderJson.plan(filtered,List.of(),List.of(),List.of(),"",Set.of(),false,one);check(plan.added==1&&plan.blocks.size()==1,"private local bundle selective import only one selected block");
        var after=new BlockManagerState();after.blocks=plan.blocks;after.palettes=plan.palettes;after.folders=plan.folders;after.ensurePaletteIds();
        check(BlockImportHistory.preview(record(before,after),after).state.blocks.isEmpty(),"private local selective import undo");
        var allActions=BlockImportSelection.decisions(items);var all=BlockFolderJson.plan(BlockImportSelection.filtered(bundle,allActions),List.of(),List.of(),List.of(),"",Set.of(),false,allActions);
        var whole=new BlockManagerState();whole.blocks=all.blocks;whole.palettes=all.palettes;whole.folders=all.folders;whole.ensurePaletteIds();
        check(all.added==bundle.blockCount,"private full bundle all rows selected");
        check(BlockImportHistory.preview(record(before,whole),whole).state.blocks.isEmpty(),"private full bundle undo removes unchanged imports");
        var edited=whole.copy();edited.blocks.get(0).put("code","later local edit");
        var kept=BlockImportHistory.preview(record(before,whole),edited);
        check(kept.state.blocks.size()==1&&kept.state.blocks.get(0).get("code").equals("later local edit"),"private full bundle undo preserves only later edited block and its parent");
        String diff=BlockManagerTools.diff(items.get(0).incoming,items.get(0).incoming);check(diff.contains("Identical"),"private bundle diff compares original data without executing helpers");
    }
}
