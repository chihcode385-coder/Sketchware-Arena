package pro.sketchware.activities.blocksmanager;

import a.a.a.eC;
import a.a.a.hC;
import android.util.Pair;
import com.besome.sketch.beans.*;
import com.google.gson.Gson;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Real palette/folder plans, JSON round trips, model snapshots and atomic temp-file writes. No AI/network/device. */
public final class BlockPaletteProjectTest {
    static int checks;
    static final Gson JSON=new Gson();
    interface Work {void run()throws Exception;}
    static void check(boolean b,String why){checks++;if(!b)throw new AssertionError(why);}
    static void reject(Work work,String why)throws Exception{try{work.run();throw new AssertionError("Accepted "+why);}catch(IOException expected){checks++;}}
    static HashMap<String,Object> row(Object... args){var m=new HashMap<String,Object>();for(int i=0;i<args.length;i+=2)m.put((String)args[i],args[i+1]);return m;}
    static HashMap<String,Object> block(String name,Object palette){return row("name",name,"type"," ","spec",name,"code","android.util.Log.d(\"tag\", \"text\");","palette",palette,"color","#123456");}
    static HashMap<String,Object> named(BlockManagerState s,String name){return s.blocks.stream().filter(b->name.equals(b.get("name"))).findFirst().orElseThrow();}
    static BlockManagerState state()throws Exception {
        BlockManagerState s=new BlockManagerState();s.folders.add(row("id","f","name","folder","parent",""));
        s.palettes.add(row("name","Old","color","#123456"));s.palettes.add(row("name","Nested old","color","#abcdef","folder","f"));
        s.palettes.add(row("name","Last","color","#000000"));
        s.blocks.add(block("old",9.0));s.blocks.add(block("nested","10"));s.blocks.add(block("last","11.0"));
        var direct=block("direct",-2.0);direct.put("folder","f");s.blocks.add(direct);
        s.blocks.add(block("root","-2"));s.blocks.add(block("recycled","-1"));s.ensurePaletteIds();return s;
    }
    static void palette(Path root)throws Exception {
        var before=state();String original=BlockManagerState.canonical(before);
        check(BlockLanguages.isDirect(named(before,"direct")),"numeric direct membership recognized");
        check(BlockPaletteOps.in(named(before,"old"),9),"numeric legacy slot recognized");
        check(BlockPaletteOps.in(named(before,"last"),11),"decimal string legacy slot recognized");
        check(!BlockPaletteOps.in(row("palette","9.5"),9),"fractional slot not truncated");
        check(!BlockPaletteOps.in(row("palette","bad"),9),"malformed slot not mistaken for a valid slot");
        var after=BlockPaletteOps.delete(before,List.of(0),true);
        check(BlockPaletteOps.in(named(after,"old"),-1),"deleted palette blocks recycled");
        check(BlockPaletteOps.in(named(after,"nested"),9)&&BlockPaletteOps.in(named(after,"last"),10),"surviving slots rebased once");
        check(BlockManagerState.same(named(before,"direct"),named(after,"direct")),"folder block untouched by palette deletion");
        check(BlockManagerState.same(named(before,"root"),named(after,"root")),"root direct block untouched");
        check(BlockManagerState.same(named(before,"recycled"),named(after,"recycled")),"existing recycle bin untouched");
        check(BlockManagerState.same(before.folders,after.folders),"folders never treated as palette rows");
        check(original.equals(BlockManagerState.canonical(before)),"delete plan does not mutate source state");
        var legacy=before.copy();legacy.blocks.add(block("old","10"));
        legacy.blocks.add(row("type","h","spec","Legacy header","palette","10"));
        var legacyAfter=BlockPaletteOps.delete(legacy,List.of(0),false);
        check(legacyAfter.blocks.stream().anyMatch(b->"old".equals(b.get("name"))&&BlockPaletteOps.in(b,9)),"unrelated duplicate legacy name stays in the surviving palette");
        check(legacyAfter.blocks.stream().anyMatch(b->"h".equals(b.get("type"))&&BlockPaletteOps.in(b,9)),"legacy unnamed header survives deletion and rebase");
        var permanent=BlockPaletteOps.delete(before,List.of(0,2),false);
        check(permanent.blocks.stream().noneMatch(b->Set.of("old","last").contains(b.get("name"))),"batch permanent deletion removes only selected palette members");
        check(BlockPaletteOps.in(named(permanent,"nested"),9)&&permanent.palettes.size()==1,"batch deletion preserves middle palette mapping");
        check(BlockPaletteOps.in(named(permanent,"direct"),-2),"batch deletion retains direct folder blocks");
        reject(()->BlockPaletteOps.delete(before,List.of(3),true),"stale palette index");
        BlockPaletteOps.swap(after.blocks,9,10);
        check(BlockPaletteOps.in(named(after,"nested"),10)&&BlockPaletteOps.in(named(after,"last"),9),"swap remaps exactly two slots");
        check(BlockPaletteOps.in(named(after,"direct"),-2),"swap cannot alter direct folder membership");
        String blocks=root.resolve("block.json").toString(),palettes=root.resolve("palette.json").toString();
        BlockFolderFiles.commit(after.files(blocks,palettes));
        String legacyB=root.resolve("legacy-block.json").toString(),legacyP=root.resolve("legacy-palette.json").toString();
        BlockFolderFiles.commit(legacyAfter.files(legacyB,legacyP));
        check(BlockManagerState.readForPaletteMaintenance(legacyB,legacyP).blocks.size()==legacyAfter.blocks.size(),"legacy maintenance reopens duplicate/header rows without destructive repair");
        var reopened=BlockManagerState.read(blocks,palettes);
        check(BlockManagerState.same(after,reopened),"mixed membership survives disk write and reopen");
        String bundle=JSON.toJson(Map.of("format",BlockFolderJson.FORMAT,"version",1,"folder",Map.of("name","Added","blocks",List.of(block("incoming","-2")),"palettes",List.of(),"folders",List.of())));
        var imported=BlockFolderJson.plan(BlockFolderJson.parse(bundle),reopened.blocks,reopened.palettes,reopened.folders,"",Set.of());
        check(imported.added==1&&imported.palettes.size()==2,"adding folder after palette deletion does not allocate a legacy slot");
        check(imported.blocks.stream().filter(b->"nested".equals(b.get("name"))).findFirst().orElseThrow().get("palette").equals("10"),"folder import cannot retarget surviving legacy palette blocks");
    }
    static void exports()throws Exception {
        var s=state();var direct=named(s,"direct");direct.put("aiId","private-id");direct.put("aiChat","private-chat");
        direct.put("imports","java.util.Date");direct.put("dependencies","example:lib:1.0");
        direct.put("files",List.of(row("name","Helper.java","content","class Helper {}")));
        direct.put("translations",row("kotlin",row("code","println(\"ok\")")));
        String original=BlockManagerState.canonical(s);
        String json=BlockPaletteOps.export(s.blocks,Set.of("old","direct"));
        var blocks=BlockJsonImport.parse(json);check(blocks.size()==2,"one JSON array contains only selected blocks");
        var exported=blocks.stream().filter(b->"direct".equals(b.get("name"))).findFirst().orElseThrow();
        for(String key:List.of("palette","folder","aiId","aiChat"))check(!exported.containsKey(key),"portable export strips "+key);
        for(String key:List.of("code","imports","dependencies","files","translations"))check(BlockManagerState.same(direct.get(key),exported.get(key)),"export preserves "+key);
        check(original.equals(BlockManagerState.canonical(s)),"export never mutates live definitions");
        reject(()->BlockPaletteOps.export(s.blocks,Set.of()),"empty selection");
        reject(()->BlockPaletteOps.export(s.blocks,Set.of("missing")),"stale selected block");
        reject(()->BlockPaletteOps.export(s.blocks,Set.of("recycled")),"selected block moved to recycle bin");
        var duplicate=new ArrayList<>(s.blocks);duplicate.add(direct);reject(()->BlockPaletteOps.export(duplicate,Set.of("direct")),"duplicate selected name");
        var restored=BlockJsonImport.plan(blocks,Set.of(),"f");
        check(restored.added.size()==2&&restored.added.stream().allMatch(b->BlockPaletteOps.in(b,-2)&&"f".equals(b.get("folder"))),"exported selection imports into a chosen folder without old palette references");
    }
    static ProjectBlockPublication.Candidate candidate(String key,String name,String test){var c=new ProjectBlockPublication.Candidate();c.key=key;c.chat="chat";c.block=block(name,"777");c.test=test;return c;}
    static void publication(Path root)throws Exception {
        var before=state();String original=BlockManagerState.canonical(before);
        var generated=candidate("new","old","ok");var pending=candidate("pending","notYet","pending");var skipped=candidate("skip","header","skipped");var fail=candidate("fail","failed","errors");
        var p=ProjectBlockPublication.plan(before,"f",List.of(generated,pending,skipped,fail),Map.of(),Set.of("old2"));
        check(p.saved.size()==1&&p.rejected.size()==3,"only successful compilation may publish");
        check(p.saved.get("new").get("name").equals("old3"),"collision-safe name protects existing and reserved names");
        check(BlockPaletteOps.in(named(p.state,"old3"),-2)&&named(p.state,"old3").get("folder").equals("f"),"AI membership cannot escape fixed destination");
        check(BlockManagerState.same(named(before,"old"),named(p.state,"old")),"existing manager block never adopted");
        check(original.equals(BlockManagerState.canonical(before)),"publication plan does not modify source");
        var wrapped=candidate("wrapped","outerVerified","ok");wrapped.block.put("blocks",List.of(block("untestedEmbedded","-2")));
        var wrappedPlan=ProjectBlockPublication.plan(before,"f",List.of(wrapped),Map.of(),Set.of());
        check(wrappedPlan.saved.get("wrapped").get("name").equals("outerVerified"),"an unexpected nested blocks field cannot publish an untested embedded definition");
        var updated=candidate("new","wrongRename","ok");updated.savedName="old3";updated.block.put("code","android.util.Log.d(\"new\",\"value\");");
        var expected=Map.of("old3",p.saved.get("new"));
        var next=ProjectBlockPublication.plan(p.state,"f",List.of(updated),expected,Set.of());
        check(next.saved.get("new").get("name").equals("old3"),"continued chat retains published name");
        check(next.state.blocks.size()==p.state.blocks.size(),"continued chat updates in place only with expected definition");
        var edited=p.state.copy();named(edited,"old3").put("code","user edit");
        var stale=ProjectBlockPublication.plan(edited,"f",List.of(updated),expected,Set.of());
        check(stale.saved.isEmpty()&&named(stale.state,"old3").get("code").equals("user edit"),"stale extraction cannot overwrite user edits");
        var missing=p.state.copy();missing.blocks.removeIf(b->"old3".equals(b.get("name")));
        check(ProjectBlockPublication.plan(missing,"f",List.of(updated),expected,Set.of()).saved.isEmpty(),"deleted generated block not recreated silently");
        reject(()->ProjectBlockPublication.plan(before,"missing",List.of(generated),Map.of(),Set.of()),"deleted destination folder");
        var bad=candidate("bad","bad-name","ok");reject(()->ProjectBlockPublication.plan(before,"f",List.of(bad),Map.of(),Set.of()),"malformed AI definition");
        String bp=root.resolve("published.json").toString(),pp=root.resolve("palettes.json").toString();
        BlockFolderFiles.commit(next.state.files(bp,pp));check(BlockManagerState.same(next.state,BlockManagerState.read(bp,pp)),"published definitions survive actual file reopen");
    }
    static BlockBean logicBlock(int id,String opcode,String value){var b=new BlockBean();b.id=String.valueOf(id);b.opCode=opcode;b.type=" ";b.spec=value;return b;}
    static void source()throws Exception {
        eC model=new eC("175");hC files=new hC("175");
        files.c.clear();files.d.clear();var screen=new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY,"main");files.a(screen);
        String java=screen.getJavaName();model.e.put(java,new ArrayList<>(List.of(new Pair<>(2,"caption"))));
        model.g.put(java,new ArrayList<>(List.of(new Pair<>("worker","worker"))));
        model.a(java,"onCreate_initializeLogic",new ArrayList<>(List.of(logicBlock(1,"localCustom","start"))));
        model.a(java,"worker_moreBlock",new ArrayList<>(List.of(logicBlock(2,"addSourceDirectly","System.out.println(\"core\");"))));
        model.a(java,"empty_event",new ArrayList<>());
        var views=new ArrayList<ViewBean>();var view=new ViewBean("label",3);view.parent="root";view.parentType=-1;view.index=0;view.text.text="NOT_LAYOUT_CONTENT";views.add(view);model.c.put(screen.getXmlName(),views);
        StringBuffer logic=new StringBuffer(),file=new StringBuffer(),design=new StringBuffer();model.a(logic);model.b(design);files.a(file);
        String before=logic.toString();var units=ProjectLogicSource.capture("175",file.toString(),logic.toString(),design.toString());
        check(units.size()==2,"snapshot finds non-empty saved events and MoreBlocks only");
        int event=units.get(0).event.contains("initializeLogic")?0:1;
        String prompt=ProjectLogicSource.prompt("Fixture", "java",units,Set.of(event),List.of(block("localCustom","9"),block("unusedDefinition","9")),"extract core");
        check(prompt.contains("onCreate_initializeLogic")&&!prompt.contains("\"event\":\"worker_moreBlock\""),"only selected event graph is shared");
        check(prompt.contains("caption")&&prompt.contains("label"),"variable and view ID context included");
        check(!prompt.contains("NOT_LAYOUT_CONTENT"),"layout values are not sent");
        check(prompt.contains("localCustom")&&!prompt.contains("unusedDefinition"),"only referenced custom definitions included");
        check(prompt.contains("untrusted DATA")&&prompt.contains("self-contained"),"prompt guards source-as-instruction and project coupling");
        check(before.equals(logic.toString()),"snapshot never changes saved input");
        reject(()->ProjectLogicSource.prompt("P","java",units,Set.of(),List.of(),""),"no selected logic");
        reject(()->ProjectLogicSource.prompt("P","java",units,Set.of(99),List.of(),""),"invalid selected event");
        reject(()->ProjectLogicSource.prompt("P","java",units,Set.of(event),List.of(),"x".repeat(ProjectLogicSource.MAX_PROMPT_CHARS)),"over-budget instructions, never silently truncated");
        units.get(event).blocks.get(0).spec="x".repeat(ProjectLogicSource.MAX_PROMPT_CHARS+1);
        reject(()->ProjectLogicSource.prompt("P","java",units,Set.of(event),List.of(),""),"streamed JSON stops at source budget");
        reject(()->ProjectLogicSource.capture("175","","",""),"project without saved Logic");
    }
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("palette-project-");var field=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");field.setAccessible(true);Object old=field.get(null);field.set(null,root.toString());
        try {palette(root.resolve("palette"));exports();publication(root.resolve("publish"));source();}
        finally {field.set(null,old);}
        System.out.println("BlockPaletteProjectTest: "+checks+" checks PASS (real membership/export/publication/model snapshots; no live AI/device)");
    }
}
