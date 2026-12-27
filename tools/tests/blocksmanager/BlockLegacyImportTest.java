package pro.sketchware.activities.blocksmanager;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.math.BigDecimal;

/** Regression for imports blocked by unrelated legacy duplicate/header rows. Real plans/files/history. */
public final class BlockLegacyImportTest {
    static int checks;
    interface Work {void run()throws Exception;}
    static void check(boolean ok,String message){checks++;if(!ok)throw new AssertionError(message);}
    static void reject(Work work,String message)throws Exception{try{work.run();throw new AssertionError("Accepted "+message);}catch(IOException expected){checks++;}}
    static HashMap<String,Object> row(Object... args){var row=new HashMap<String,Object>();for(int i=0;i<args.length;i+=2)row.put((String)args[i],args[i+1]);return row;}
    static HashMap<String,Object> block(String name,String palette,String code){return row("name",name,"palette",palette,"spec",name,"type"," ","color","#123456","code",code);}
    static BlockManagerState fixture()throws Exception{
        BlockManagerState state=new BlockManagerState();state.palettes.add(row("name","Original","color","#123456"));
        state.blocks.add(block("duplicate","9","first active"));state.blocks.add(block("duplicate","-1","recycled same name"));
        state.blocks.add(block("pair","9","first"));state.blocks.add(block("pair","9","second"));
        state.blocks.add(block("deadPair","-1","first deleted"));state.blocks.add(block("deadPair","-1","second deleted"));
        state.blocks.add(row("type","h","spec","Unnamed header","palette","9","metadata",row("precise",new BigDecimal("12345678901234567890.12345678901234567890"),"optional",null)));
        state.blocks.add(row("name","","type","h","spec","Empty-name header","palette","9"));
        state.blocks.add(row("name",null,"type","h","spec","Null-name header","palette","9"));
        state.blocks.add(row("name",new BigDecimal("321"),"type","h","spec","Legacy numeric-name header","palette","9"));
        state.blocks.add(block("unique","9","old unique"));state.blocks.add(block("restoreMe","-1","old deleted"));
        state.ensurePaletteIds();return state;
    }
    static List<HashMap<String,Object>> incoming(){return List.of(block("duplicate","-2","bad replacement"),block("pair","-2","bad replacement"),block("deadPair","-2","bad restore"),block("fresh","-2","fresh code"),block("unique","-2","new unique"),block("restoreMe","-2","restored code"));}
    static BlockManagerState flat(BlockManagerState before,Map<String,String> actions)throws Exception{
        var plan=BlockImportSelection.flat(incoming(),before.blocks,"",Set.of(),actions);var after=before.copy();after.blocks=plan.blocks;return after;
    }
    static HashMap<String,Object> named(BlockManagerState state,String name){return state.blocks.stream().filter(b->name.equals(b.get("name"))).findFirst().orElseThrow();}
    static BlockFolderJson.Bundle bundle(){
        var bundle=new BlockFolderJson.Bundle();bundle.folder=new BlockFolderJson.Node();bundle.folder.name="Imported folder";
        var p=new BlockFolderJson.Palette();p.metadata=row("name","Imported palette","color","#abcdef");p.blocks=new ArrayList<>(incoming());bundle.folder.palettes.add(p);
        bundle.blockCount=incoming().size();bundle.folderCount=1;bundle.paletteCount=1;return bundle;
    }
    static BlockImportHistory.Record record(BlockManagerState before,BlockManagerState after){var record=new BlockImportHistory.Record();record.before=before;record.after=after;return record;}
    static void reviewAndFlat()throws Exception{
        var before=fixture();String original=BlockManagerState.canonical(before);var items=BlockImportSelection.items(incoming(),before.blocks,Set.of());
        for(int n=0;n<3;n++){
            var item=items.get(n);check(item.ambiguousName&&item.matches==2&&item.current==null,"duplicate group never represented as an arbitrary single destination row");
            check(item.status.equals("ambiguous")&&item.action.equals(BlockImportSelection.SKIP),"active/recycled/only-recycled duplicate conflicts are skipped in preview");
        }
        var actions=BlockImportSelection.decisions(items);check(actions.equals(Map.of("fresh",BlockImportSelection.IMPORT,"restoreMe",BlockImportSelection.IMPORT)),"safe selections remain importable despite unrelated anomalies");
        items.get(0).action=BlockImportSelection.UPDATE;check(!BlockImportSelection.decisions(items).containsKey("duplicate"),"editing an ambiguous item action cannot include it in decisions");
        var protectedItems=BlockImportSelection.items(incoming(),before.blocks,Set.of("fresh"));check(!BlockImportSelection.decisions(protectedItems).containsKey("fresh"),"built-in protection is unchanged");
        BlockImportSelection.verify(items,before.blocks,actions);check(original.equals(BlockManagerState.canonical(before)),"review and verification are read-only");
        reject(()->BlockImportSelection.verify(items,before.blocks,Map.of("duplicate",BlockImportSelection.UPDATE)),"forged ambiguous update even before data changes");
        var forced=new LinkedHashMap<String,String>();for(var input:incoming())forced.put((String)input.get("name"),BlockImportSelection.UPDATE);
        var plan=BlockImportSelection.flat(incoming(),before.blocks,"",Set.of(),forced);
        check(plan.added==1&&plan.updated==1&&plan.restored==1&&plan.skipped==3,"flat planner independently skips all ambiguous names while importing/updating/restoring unambiguous rows");
        check(BlockManagerState.same(before.blocks.subList(0,10),plan.blocks.subList(0,10)),"all pre-existing duplicate rows and unnamed/invalid-name headers preserved in order");
        check(plan.blocks.size()==before.blocks.size()+1,"flat import adds exactly the selected new name, no hidden dedupe/rename");
        check(original.equals(BlockManagerState.canonical(before)),"flat planning never changes original library");
        var after=before.copy();after.blocks=plan.blocks;BlockManagerState.validateImportTransition(before,after);
        var undo=BlockImportHistory.preview(record(before,after),after);check(BlockManagerState.same(before,undo.state),"three-way Undo tolerates untouched legacy groups and reverses safe flat changes");
        check(undo.conflicts==0,"untouched duplicate/header rows do not create false undo conflicts");
        var nullBlock=block("null","-2","a real named block");var nullPlan=BlockImportSelection.flat(List.of(nullBlock),before.blocks,"",Set.of(),Map.of("null",BlockImportSelection.IMPORT));
        check(nullPlan.added==1&&BlockManagerState.same(before.blocks,nullPlan.blocks.subList(0,before.blocks.size())),"unnamed/null headers never masquerade as a block literally named null");
        var copied=before.copy();((Map<String,Object>)copied.blocks.get(6).get("metadata")).put("optional","changed");
        check(((Map<?,?>)before.blocks.get(6).get("metadata")).get("optional")==null,"state copy detaches nested header metadata without lossy number conversion");
    }
    static void folders()throws Exception{
        var before=fixture();var bundle=bundle();var items=BlockImportSelection.items(bundle,before.blocks,Set.of());
        check(items.get(0).ambiguousName&&items.get(0).path.equals("Imported folder/Imported palette"),"folder import exposes ambiguity at the correct nested path");
        Map<String,String> actions=Map.of("duplicate",BlockImportSelection.MOVE,"pair",BlockImportSelection.UPDATE,"deadPair",BlockImportSelection.IMPORT,"fresh",BlockImportSelection.IMPORT,"unique",BlockImportSelection.UPDATE,"restoreMe",BlockImportSelection.IMPORT);
        var plan=BlockFolderJson.plan(bundle,before.blocks,before.palettes,before.folders,"",Set.of(),true,actions);
        check(plan.added==1&&plan.updated==1&&plan.restored==1&&plan.moved==0&&plan.duplicates==3,"folder planner skips duplicate destinations even with explicit move/update/restore choices");
        check(BlockManagerState.same(before.blocks.subList(0,10),plan.blocks.subList(0,10)),"folder import preserves all legacy rows and palette membership");
        var after=new BlockManagerState();after.blocks=plan.blocks;after.palettes=plan.palettes;after.folders=plan.folders;after.ensurePaletteIds();
        BlockManagerState.validateImportTransition(before,after);var undo=BlockImportHistory.preview(record(before,after),after);
        check(BlockManagerState.same(before,undo.state),"folder Undo restores unique rows and removes unused imported containers despite legacy duplicates");
        var collisionOnly=new BlockFolderJson.Bundle();collisionOnly.folder=new BlockFolderJson.Node();collisionOnly.folder.name="Only conflicts";collisionOnly.folder.blocks.addAll(incoming().subList(0,3));collisionOnly.blockCount=3;
        var skipped=BlockFolderJson.plan(collisionOnly,before.blocks,before.palettes,before.folders,"",Set.of(),true,actions);
        check(!skipped.hasChanges&&skipped.rootId==null&&skipped.folderCount==0,"all ambiguous folder import is a no-op without empty folder shells");
        var nullBundle=new BlockFolderJson.Bundle();nullBundle.folder=new BlockFolderJson.Node();nullBundle.folder.name="Null name edge case";nullBundle.folder.blocks.add(block("null","-2","real code"));nullBundle.blockCount=1;
        check(BlockFolderJson.plan(nullBundle,before.blocks,before.palettes,before.folders,"",Set.of()).added==1,"folder index never aliases unnamed header with literal null name");
    }
    static void staleAndUndo()throws Exception{
        var before=fixture();var items=BlockImportSelection.items(incoming(),before.blocks,Set.of());
        var later=before.copy();later.blocks.add(new HashMap<>(named(later,"unique")));
        reject(()->BlockImportSelection.verify(items,later.blocks,Map.of("unique",BlockImportSelection.UPDATE)),"second same-name row created during review");
        var renamed=before.copy();named(renamed,"unique").put("code","edited");reject(()->BlockImportSelection.verify(items,renamed.blocks,Map.of("unique",BlockImportSelection.UPDATE)),"compared unique row edited during review");
        named(before,"unique").put("code","edited in-place");var editedInPlace=before;reject(()->BlockImportSelection.verify(items,editedInPlace.blocks,Map.of("unique",BlockImportSelection.UPDATE)),"review row is detached rather than aliased to mutable library");
        var created=before.copy();created.blocks.add(block("fresh","-2","created later"));reject(()->BlockImportSelection.verify(items,created.blocks,Map.of("fresh",BlockImportSelection.IMPORT)),"new destination name appeared after preview");
        before=fixture();var after=flat(before,Map.of("unique",BlockImportSelection.UPDATE,"fresh",BlockImportSelection.IMPORT));
        var duplicated=after.copy();duplicated.blocks.add(block("unique","9","later second copy"));var undo=BlockImportHistory.preview(record(before,after),duplicated);
        check(undo.conflicts>0&&undo.notes.stream().anyMatch(n->n.contains("ambiguous")),"later duplication of a changed name is reported as undo conflict");
        check(undo.state.blocks.stream().filter(b->"unique".equals(b.get("name"))).count()==2&&named(undo.state,"unique").get("code").equals("new unique"),"Undo never guesses which newer duplicate to overwrite");
        check(undo.state.blocks.stream().noneMatch(b->"fresh".equals(b.get("name"))),"other unambiguous imported additions still undo safely");
        var editedLegacy=after.copy();editedLegacy.blocks.get(0).put("code","later legacy edit");editedLegacy.blocks.get(6).put("spec","later header edit");
        undo=BlockImportHistory.preview(record(before,after),editedLegacy);
        check(undo.state.blocks.get(0).get("code").equals("later legacy edit")&&undo.state.blocks.get(6).get("spec").equals("later header edit"),"unrelated later edits to duplicate/header rows remain untouched by Undo");
        var introduced=before.copy();introduced.blocks.add(block("unique","9","unreviewed duplicate"));var origin=before;reject(()->BlockManagerState.validateImportTransition(origin,introduced),"new duplicate destination group in commit");
        var altered=before.copy();altered.blocks.get(0).put("code","overwrite legacy");reject(()->BlockManagerState.validateImportTransition(origin,altered),"modified legacy duplicate row at commit boundary");
        var header=before.copy();header.blocks.remove(6);reject(()->BlockManagerState.validateImportTransition(origin,header),"deleted unnamed row at commit boundary");
        var invalid=before.copy();invalid.blocks.add(row("type","h","spec","new unnamed row"));reject(()->BlockManagerState.validateImportTransition(origin,invalid),"new unnamed incoming row");
    }
    static void disk()throws Exception{
        Path root=Files.createTempDirectory("legacy-block-import-");try{
            String blocks=root.resolve("blocks.json").toString(),palettes=root.resolve("palettes.json").toString();File history=root.resolve("private/history.json").toFile();
            var initial=fixture();BlockFolderFiles.commit(initial.files(blocks,palettes));byte[] old=Files.readAllBytes(Path.of(blocks));
            reject(()->BlockManagerState.read(blocks,palettes),"old strict path reproduces screenshot error on this fixture");
            var before=BlockManagerState.readForImport(blocks,palettes);check(before.blocks.size()==12,"import-specific reader accepts existing duplicate/header rows without repairing them");
            var items=BlockImportSelection.items(incoming(),before.blocks,Set.of());BlockImportSelection.verify(items,before.blocks,BlockImportSelection.decisions(items));
            check(Arrays.equals(old,Files.readAllBytes(Path.of(blocks)))&&!history.exists(),"cancelling after read/preview leaves library bytes and history untouched");
            var after=flat(before,Map.of("unique",BlockImportSelection.UPDATE,"restoreMe",BlockImportSelection.IMPORT,"fresh",BlockImportSelection.IMPORT));
            BlockImportHistory.commit(history,blocks,palettes,before,after);var reopened=BlockManagerState.readForImport(blocks,palettes);
            check(BlockManagerState.same(before.blocks.subList(0,10),reopened.blocks.subList(0,10)),"durable import preserves every legacy row/metadata/number/null on disk");
            check(named(reopened,"unique").get("code").equals("new unique")&&named(reopened,"fresh").get("code").equals("fresh code"),"unambiguous additions and explicit updates survive real disk reopen");
            var record=BlockImportHistory.load(history,blocks,palettes);check(BlockManagerState.same(before,record.before),"durable history preserves precise numeric metadata and null fields");
            var result=BlockImportHistory.undo(history,blocks,palettes);var restored=BlockManagerState.readForImport(blocks,palettes);
            check(BlockManagerState.same(before,restored)&&result.conflicts==0,"real disk Undo exactly restores library containing legacy anomalies");
            reject(()->BlockImportHistory.load(history,blocks,palettes),"durable Undo consumed once");
            var bad=before.copy();bad.blocks.add(block("unique","9","bad"));byte[] stable=Files.readAllBytes(Path.of(blocks)),checkpoint=Files.readAllBytes(history.toPath());
            reject(()->BlockImportHistory.commit(history,blocks,palettes,before,bad),"commit refuses introduced duplicate before writing any file");
            check(Arrays.equals(stable,Files.readAllBytes(Path.of(blocks)))&&Arrays.equals(checkpoint,Files.readAllBytes(history.toPath())),"rejected import transition leaves both manager and checkpoint bytes unchanged");
            var badFolders=before.copy();badFolders.folders.add(row("id","broken","name","broken","parent","missing"));BlockFolderFiles.commit(badFolders.files(blocks,palettes));
            reject(()->BlockManagerState.readForImport(blocks,palettes),"relaxed block identities do not relax broken folder validation");
            Files.writeString(Path.of(blocks),"[not json");reject(()->BlockManagerState.readForImport(blocks,palettes),"malformed manager JSON still refused");
        }finally{try(var paths=Files.walk(root)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);}}
    }
    public static void main(String[] args)throws Exception{
        reviewAndFlat();folders();staleAndUndo();disk();
        System.out.println("BlockLegacyImportTest: "+checks+" checks PASS (real review/plans, preservation, precise metadata, stale guards and durable Undo; not user library/device UI)");
    }
}
