package pro.sketchware.refactor;

import a.a.a.eC;
import a.a.a.hC;
import android.util.Pair;
import com.besome.sketch.beans.*;
import com.google.gson.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.CancellationException;
import pro.sketchware.refactor.ProjectUsageIndex.*;

/** Production index, real eC/hC models and temp-file export. Not Android UI or instrumentation. */
public final class ProjectUsageTest {
    static int checks;
    interface Work {void run()throws Exception;}
    static void check(boolean ok,String why){checks++;if(!ok)throw new AssertionError(why);}
    static void reject(Work work,Class<? extends Exception> type,String why)throws Exception{
        try{work.run();throw new AssertionError("Accepted "+why);}catch(Exception e){if(!type.isInstance(e))throw e;checks++;}
    }
    static Block b(String id,String opcode,String spec,String... params){return new Block(id,opcode,spec,Arrays.asList(params));}
    static Graph g(String screen,String key,Block... blocks){
        String target=key.endsWith("_moreBlock")?key.substring(0,key.length()-10):"onCreate",event=key.endsWith("_moreBlock")?"moreBlock":"initializeLogic";
        return new Graph(screen,key,target,event,true,Arrays.asList(blocks));
    }
    static Symbol symbol(ProjectUsageIndex index,String screen,Kind kind,String name){return index.symbols().stream().filter(s->s.screen.equals(screen)&&s.kind==kind&&s.name.equals(name)).findFirst().orElseThrow(()->new AssertionError("Missing "+screen+" "+kind+" "+name));}
    static ProjectUsageIndex index(Snapshot snapshot){return ProjectUsageIndex.build(snapshot,()->false);}
    static void analysis()throws Exception {
        Snapshot s=new Snapshot();s.screen("Main.java");s.screen("Second.java");s.screen("Empty.java");
        for(String screen:List.of("Main.java","Second.java")){s.symbol(screen,Kind.VARIABLE,"count");s.symbol(screen,Kind.LIST,"items");s.symbol(screen,Kind.VIEW,"items");s.symbol(screen,Kind.COMPONENT,"intent1");s.moreBlock(screen,"worker[d]");}
        s.symbol("Main.java",Kind.VARIABLE,"count2");s.symbol("Main.java",Kind.VARIABLE,"a$b");
        s.graph(g("Main.java","onCreate_initializeLogic",b("1","getVar","count"),b("2","setVar","set %m.varInt to %d","count","1"),
                b("3","listLength","length of %m.listStr","items"),b("4","setView","set %m.listview value %s","items","count"),
                b("5","startActivity","start %m.intent","intent1"),b("6","definedFunc","worker %d.amount","@1"),
                b("7","addSourceDirectly","code %s","count++; count++; _worker(); // count2 a$b", "count"),
                b("8","showMessage","message %s","count"),b("9","getArg","count"),
                b("10","customOpcode","custom %m.unknown","count")));
        s.graph(new Graph("Main.java","items_onClick","items","onClick",true,List.of()));
        s.graph(g("Main.java","worker[d]_moreBlock",b("11","definedFunc","worker %d.amount","1")));
        s.graph(g("Second.java","onCreate_initializeLogic",b("1","getVar","count"),b("2","customOpcode","custom")));
        ProjectUsageIndex index=index(s);Symbol count=symbol(index,"Main.java",Kind.VARIABLE,"count");
        check(index.screenCount==3&&index.blockCount==13,"all screens counted, empty included; blocks not duplicated");
        check(index.references(count).size()==3,"getter, typed setter and one possible text reference per block");
        check(index.references(count).stream().filter(r->r.evidence==Evidence.STRUCTURED).count()==2,"structured separated from possible text");
        check(index.references(count).stream().filter(r->r.evidence==Evidence.POSSIBLE_TEXT).count()==1,"raw code duplicates and parameters deduplicated");
        check(index.references(symbol(index,"Second.java",Kind.VARIABLE,"count")).size()==1,"same-name symbols remain screen scoped");
        check(index.references(symbol(index,"Main.java",Kind.LIST,"items")).size()==1,"list menu does not consume listview reference");
        check(index.references(symbol(index,"Main.java",Kind.VIEW,"items")).size()==2,"view menu plus empty registered target event");
        check(index.references(symbol(index,"Main.java",Kind.VIEW,"items")).stream().anyMatch(r->r.evidence==Evidence.EVENT_TARGET&&r.blockId.isEmpty()),"event-target reference opens event not a guessed block");
        check(index.references(symbol(index,"Main.java",Kind.COMPONENT,"intent1")).size()==1,"component menu indexed");
        check(index.references(symbol(index,"Main.java",Kind.VARIABLE,"a$b")).size()==1,"dollar identifier handled literally");
        check(index.references(symbol(index,"Main.java",Kind.VARIABLE,"count2")).size()==1,"identifier boundaries prevent count2 from becoming count");
        check(index.references(symbol(index,"",Kind.BLOCK_OPCODE,"customOpcode")).size()==2,"opcode usages span screens including custom opcodes");
        check(index.filter("COUNT",null,Kind.VARIABLE).size()==3,"case-insensitive query and type filtering");
        check(index.filter("customOpcode","Second.java",Kind.BLOCK_OPCODE).size()==1,"global opcode appears in selected usage screen");
        check(index.filter("customOpcode","Empty.java",null).isEmpty(),"opcode absent from empty screen is not shown there");
        check(index.screens().equals(List.of("Empty.java","Main.java","Second.java")),"deterministic screen ordering");
        check(index.symbol(count.key)==count,"constant-time symbol lookup returns actual declaration");
        check(index.calls().size()==2,"call graph contains structured calls including self recursion, not code text");
        Symbol worker=symbol(index,"Main.java",Kind.MORE_BLOCK,"worker");
        check(worker.definitionEventKey.equals("worker[d]_moreBlock"),"return annotation retained in destination graph key");
        check(index.walk(worker,true,true,100).calls.size()==2,"incoming recursive walk terminates and includes event caller");
        check(index.walk(worker,false,true,100).calls.size()==1,"outgoing walk resolves annotated MoreBlock definition");
        check(index.walk(worker,true,false,100).calls.size()==2,"direct incoming includes self and event caller");
        check(index.walk(worker,true,true,1).limited&&index.walk(worker,true,true,1).calls.size()==1,"hierarchy truncation is explicit");
        check(!index.walk(worker,false,true,1).limited,"exactly-full hierarchy is not falsely marked truncated");
        check(index.walk(symbol(index,"Second.java",Kind.MORE_BLOCK,"worker"),true,true,100).calls.isEmpty(),"same-name MoreBlock in other screen not conflated");
        reject(()->index.walk(count,true,true,100),IllegalArgumentException.class,"hierarchy for non-MoreBlock");
        reject(()->index.walk(worker,true,true,0),IllegalArgumentException.class,"invalid hierarchy budget");
        reject(()->ProjectUsageIndex.build(s,()->true),CancellationException.class,"index cancelled before publication");
        int old=index.symbols().size();s.symbol("Main.java",Kind.VARIABLE,"later");check(index.symbols().size()==old,"built index detached from builder");
        reject(()->index.symbols().clear(),UnsupportedOperationException.class,"immutable symbol list");
        reject(()->index.references(count).clear(),UnsupportedOperationException.class,"immutable reference list");
        reject(()->s.graph(g("Main.java","onCreate_initializeLogic")),IllegalArgumentException.class,"duplicate graph");
        Snapshot ambiguous=new Snapshot();ambiguous.moreBlock("a","f");reject(()->ambiguous.moreBlock("a","f[d]"),IllegalArgumentException.class,"ambiguous annotated declaration");
        Snapshot ids=new Snapshot();ids.screen("a");ids.symbol("a",Kind.VARIABLE,"v");
        ids.graph(g("a","onCreate_initializeLogic",b("1","getVar","v"),b("1","getVar","v"),b("bad","getVar","v")));
        ProjectUsageIndex bad=index(ids);check(bad.references(symbol(bad,"a",Kind.VARIABLE,"v")).stream().noneMatch(r->r.navigable),"duplicate/invalid block IDs cannot highlight wrong block");
        Snapshot orphan=new Snapshot();orphan.screen("a");orphan.symbol("a",Kind.VARIABLE,"v");orphan.graph(new Graph("a","unknown_key_with_underscores","","",false,List.of(b("1","getVar","v"))));
        ProjectUsageIndex unknown=index(orphan);Reference unregistered=unknown.references(symbol(unknown,"a",Kind.VARIABLE,"v")).get(0);
        check(!unregistered.navigable&&unregistered.event.isEmpty(),"unknown event routes are not split/guessed");
        Snapshot text=new Snapshot();text.screen("a");text.symbol("a",Kind.VARIABLE,"x");text.symbol("a",Kind.VARIABLE,"y");
        text.graph(g("a","onCreate_initializeLogic",b("1","addSourceDirectly","code %s","x2 _x $x xx"),b("2","addSourceDirectly","code %s","// y\nString s=\"y\";")));
        ProjectUsageIndex words=index(text);check(words.references(symbol(words,"a",Kind.VARIABLE,"x")).isEmpty(),"word boundaries do not confuse prefixes or dollars");
        check(words.references(symbol(words,"a",Kind.VARIABLE,"y")).size()==1&&words.references(symbol(words,"a",Kind.VARIABLE,"y")).get(0).evidence==Evidence.POSSIBLE_TEXT,"comments/strings remain explicitly possible, never resolved");
        Snapshot distinct=new Snapshot();distinct.screen("a:b");distinct.screen("a");distinct.symbol("a:b",Kind.VARIABLE,"c");distinct.symbol("a",Kind.VARIABLE,"b:c");check(index(distinct).symbols().size()==2,"length-prefixed identities avoid delimiter collisions");
        Snapshot context=new Snapshot();context.screen("main");context.screen("cell");context.symbol("main",Kind.VIEW,"title");context.symbol("cell",Kind.VIEW,"title");
        context.graph(new Graph("main","list_onBindCustomView","list","onBindCustomView",true,List.of(b("1","setText","set %m.textview","title")),"cell"));
        ProjectUsageIndex binding=index(context);check(binding.references(symbol(binding,"main",Kind.VIEW,"title")).isEmpty(),"same-named main view not used for Custom View binding");
        check(binding.references(symbol(binding,"cell",Kind.VIEW,"title")).size()==1,"Custom View child reference retains declaration scope and Activity call site");
        Snapshot noBinding=new Snapshot();noBinding.screen("main");noBinding.symbol("main",Kind.VIEW,"title");noBinding.graph(new Graph("main","list_onBindCustomView","list","onBindCustomView",true,List.of(b("1","setText","set %m.textview","title")),""));
        ProjectUsageIndex no=index(noBinding);check(no.references(symbol(no,"main",Kind.VIEW,"title")).isEmpty(),"unknown Custom View binding produces no false confirmed main-layout reference");
    }
    static void deep()throws Exception {
        Snapshot s=new Snapshot();s.screen("a");int depth=2000;
        for(int n=0;n<depth;n++)s.moreBlock("a","f"+n+(n%2==0?"[d]":""));
        for(int n=0;n<depth;n++){String key="f"+n+(n%2==0?"[d]":"")+"_moreBlock";s.graph(g("a",key,b("1","definedFunc","f"+((n+1)%depth))));}
        ProjectUsageIndex index=index(s);Symbol root=symbol(index,"a",Kind.MORE_BLOCK,"f0");
        check(index.walk(root,false,true,5000).calls.size()==depth,"2000-node mutual cycle traversed without Java recursion");
        check(index.walk(root,true,true,5000).calls.size()==depth,"deep incoming cycle traversed without stack overflow");
        check(index.walk(root,false,false,5000).calls.size()==1,"direct call hierarchy does not expand to transitive");
        check(index.walk(root,false,true,1000).limited,"deep walk respects edge budget");
        Snapshot large=new Snapshot();large.screen("a");List<Block> blocks=new ArrayList<>();
        for(int i=0;i<=ProjectUsageIndex.MAX_BLOCKS;i++)blocks.add(b(""+i,"op","op"));
        reject(()->large.graph(g("a","onCreate_initializeLogic",blocks.toArray(new Block[0]))),IllegalArgumentException.class,"over-budget complete snapshot");
        Snapshot chars=new Snapshot();reject(()->chars.symbol("a",Kind.VARIABLE,"x".repeat(ProjectUsageIndex.MAX_CHARS+1)),IllegalArgumentException.class,"over-budget symbol text");
        Snapshot symbols=new Snapshot();for(int i=0;i<ProjectUsageIndex.MAX_SYMBOLS;i++)symbols.symbol("a",Kind.VARIABLE,"v"+i);
        reject(()->symbols.symbol("a",Kind.VARIABLE,"extra"),IllegalArgumentException.class,"symbol budget");
        Snapshot graphLimit=new Snapshot();for(int i=0;i<ProjectUsageIndex.MAX_GRAPHS;i++)graphLimit.graph(new Graph("a","e"+i,"","",false,List.of()));
        reject(()->graphLimit.graph(new Graph("a","extra","","",false,List.of())),IllegalArgumentException.class,"empty event graph budget");
    }
    static BlockBean bean(int id,String opcode,String spec,String... values){BlockBean b=new BlockBean();b.id=""+id;b.opCode=opcode;b.spec=spec;b.type=" ";b.parameters.addAll(Arrays.asList(values));return b;}
    static ViewBean view(String id,int type){ViewBean v=new ViewBean(id,type);v.parent="root";v.parentType=-1;v.index=0;return v;}
    static String[] serialize(eC model,hC files){StringBuffer logic=new StringBuffer(),view=new StringBuffer(),file=new StringBuffer();model.a(logic);model.b(view);files.a(file);return new String[]{logic.toString(),view.toString(),file.toString()};}
    static void modelAndExport(Path root)throws Exception {
        eC model=new eC("176");hC files=new hC("176");files.c.clear();files.d.clear();
        ProjectFileBean main=new ProjectFileBean(0,"main"),second=new ProjectFileBean(0,"second"),cell=new ProjectFileBean(1,"cell");files.a(main);files.a(second);files.a(cell);
        String java=main.getJavaName(),cellJava=ProjectUsageCapture.screenKey(cell);
        model.e.put(java,new ArrayList<>(List.of(new Pair<>(1,"count"),new Pair<>(6,"private String caption = \"PRIVATE_VALUE\""),new Pair<>(6,"val greeting: String = \"PRIVATE_VALUE\""),new Pair<>(9,"java.util.List"))));
        model.f.put(java,new ArrayList<>(List.of(new Pair<>(2,"items"))));model.g.put(java,new ArrayList<>(List.of(new Pair<>("worker[d]","worker[d] %d.amount"))));
        model.h.put(java,new ArrayList<>(List.of(new ComponentBean(1,"intent1","PRIVATE_VALUE"))));
        model.i.put(java,new ArrayList<>(List.of(new EventBean(1,3,"button1","onClick"),new EventBean(1,9,"list1","onBindCustomView"),new EventBean(1,3,"_drawer_button1","onClick"))));
        ViewBean button=view("button1",3);button.text.text="PRIVATE_LAYOUT_TEXT";ViewBean list=view("list1",9);list.customView="cell";
        model.c.put(main.getXmlName(),new ArrayList<>(List.of(button,list,view("title",3))));
        model.c.put(cell.getXmlName(),new ArrayList<>(List.of(view("title",3))));
        model.c.put("_drawer_"+main.getXmlName(),new ArrayList<>(List.of(view("button1",3))));
        BlockBean getter=bean(1,"getVar","count");model.a(java,"button1_onClick",new ArrayList<>(List.of(getter,bean(2,"definedFunc","worker %d.amount","5"))));
        model.a(java,"worker[d]_moreBlock",new ArrayList<>(List.of(bean(3,"getVar","caption"),bean(4,"getVar","greeting"))));
        model.a(java,"list1_onBindCustomView",new ArrayList<>(List.of(bean(5,"setText","set %m.textview to %s","title","PRIVATE_VALUE"))));
        String[] original=serialize(model,files);Snapshot snap=ProjectUsageCapture.capture(model,files);ProjectUsageIndex index=index(snap);
        check(Arrays.equals(original,serialize(model,files)),"real model capture/index never changes Logic/Designer/catalog serialization");
        check(index.screenCount==3,"real activity and Custom View catalog captured");
        check(index.symbols().stream().noneMatch(s->s.name.equals("java.util.List")),"import declarations are not Variables");
        check(index.references(symbol(index,java,Kind.VARIABLE,"caption")).size()==1,"Java custom type-6 Variable name parsed");
        check(index.references(symbol(index,java,Kind.VARIABLE,"greeting")).size()==1,"Kotlin property name parsed");
        check(index.references(symbol(index,cellJava,Kind.VIEW,"title")).size()==1,"real Custom View onBind routing finds cell child");
        check(index.references(symbol(index,java,Kind.VIEW,"title")).isEmpty(),"real main child with same id not conflated with cell child");
        check(index.references(symbol(index,java,Kind.VIEW,"_drawer_button1")).size()==1,"drawer target namespace distinct from main view");
        Reference ref=index.references(symbol(index,java,Kind.VARIABLE,"count")).get(0);
        check(ProjectUsageCapture.resolve(ref,model,files)==main,"real registered destination resolves without loading or saving");
        getter.parameters.add("changed");reject(()->ProjectUsageCapture.resolve(ref,model,files),IllegalArgumentException.class,"stale block parameters");getter.parameters.clear();
        getter.spec="count2";reject(()->ProjectUsageCapture.resolve(ref,model,files),IllegalArgumentException.class,"reused block ID with new definition");getter.spec="count";
        model.d.get(java).get("button1_onClick").add(getter);reject(()->ProjectUsageCapture.resolve(ref,model,files),IllegalArgumentException.class,"duplicate live block ID");model.d.get(java).get("button1_onClick").remove(2);
        Reference binding=index.references(symbol(index,cellJava,Kind.VIEW,"title")).get(0);list.customView="missing";
        reject(()->ProjectUsageCapture.resolve(binding,model,files),IllegalArgumentException.class,"changed Custom View binding");list.customView="cell";
        model.i.get(java).remove(0);reject(()->ProjectUsageCapture.resolve(ref,model,files),IllegalArgumentException.class,"removed event route");model.i.get(java).add(0,new EventBean(1,3,"button1","onClick"));
        reject(()->ProjectUsageCapture.capture(model,new hC("other")),IllegalArgumentException.class,"different model/catalog projects");
        getter.spec="count2";check(index.references(symbol(index,java,Kind.VARIABLE,"count")).size()==1,"index retains detached original values after live model change");getter.spec="count";
        eC reopened=new eC("176");hC catalog=new hC("176");try(BufferedReader reader=new BufferedReader(new StringReader(original[0]))){reopened.a(reader);}try(BufferedReader reader=new BufferedReader(new StringReader(original[1]))){reopened.b(reader);}try(BufferedReader reader=new BufferedReader(new StringReader(original[2]))){catalog.a(reader);}
        ProjectUsageIndex reindex=index(ProjectUsageCapture.capture(reopened,catalog));
        check(reindex.blockCount==index.blockCount&&reindex.screenCount==index.screenCount,"real serialized model reopen preserves complete snapshot counts");
        check(reindex.calls().size()==index.calls().size(),"annotated MoreBlock calls survive real saved-model reload");
        Path folder=root.resolve("reports");Path first=ProjectUsageReport.export(index,"176",folder,()->false),secondReport=ProjectUsageReport.export(index,"176",folder,()->false);
        check(!first.equals(secondReport)&&Files.isRegularFile(first)&&Files.isRegularFile(secondReport),"collision-safe reports coexist without replacing existing reports");
        String json=Files.readString(first);JsonObject report=JsonParser.parseString(json).getAsJsonObject();
        check(report.get("version").getAsInt()==1&&report.get("format").getAsString().equals("sketchware-project-usages"),"versioned JSON format");
        check(report.get("projectId").getAsString().equals("176")&&report.get("source").getAsString().equals("open-project-model"),"report scope explicitly identifies in-memory snapshot");
        check(report.getAsJsonArray("symbols").size()==index.symbols().size()&&report.getAsJsonArray("calls").size()==index.calls().size(),"full JSON report includes all declarations and call sites");
        check(!json.contains("PRIVATE_VALUE")&&!json.contains("PRIVATE_LAYOUT_TEXT"),"report excludes parameter values, variable initializers, component params and layout text");
        check(json.contains("STRUCTURED")&&json.contains("EVENT_TARGET")&&json.contains("limitations"),"report retains evidence classes and limitations");
        reject(()->ProjectUsageReport.export(index,"176",folder,()->true),CancellationException.class,"cancelled report export");
        Path blocker=root.resolve("not-a-folder");Files.writeString(blocker,"KEEP");reject(()->ProjectUsageReport.export(index,"176",blocker,()->false),IOException.class,"invalid report destination");check(Files.readString(blocker).equals("KEEP"),"failed export does not overwrite unrelated file");
        reject(()->ProjectUsageReport.write(index,"176",new OutputStream(){public void write(int b)throws IOException{throw new IOException("disk full");}},()->false),IOException.class,"write failure cannot become successful report");
        try(var stream=Files.list(folder)){check(stream.noneMatch(path->path.getFileName().toString().endsWith(".tmp")),"staged export cleanup after success/cancel");}
        check(Arrays.equals(original,serialize(model,files)),"index/navigation/export leaves real project serialization byte-identical");
    }
    static void edgeCases()throws Exception {
        eC model=new eC("176");hC files=new hC("176");files.c.clear();files.d.clear();
        ProjectFileBean main=new ProjectFileBean(0,"main"),cell=new ProjectFileBean(1,"cell"),other=new ProjectFileBean(1,"other");files.a(main);files.a(cell);files.a(other);
        model.c.put(cell.getXmlName(),new ArrayList<>(List.of(view("title",3))));model.c.put(other.getXmlName(),new ArrayList<>(List.of(view("title",3))));
        model.c.put(main.getXmlName(),new ArrayList<>(List.of(view("title",3))));
        model.i.put(main.getJavaName(),new ArrayList<>(List.of(new EventBean(1,3,"a_b","c"),new EventBean(1,3,"a","b_c"))));
        model.e.put(main.getJavaName(),new ArrayList<>(List.of(new Pair<>(1,"n"))));
        model.a(main.getJavaName(),"a_b_c",new ArrayList<>(List.of(bean(1,"getVar","n"))));
        model.a(main.getJavaName(),"unregistered_key_with_underscores",new ArrayList<>(List.of(bean(2,"getVar","n"))));
        ProjectUsageIndex index=index(ProjectUsageCapture.capture(model,files));
        check(!ProjectUsageCapture.screenKey(cell).equals(ProjectUsageCapture.screenKey(other)),"distinct Custom Views never share empty Java-name scope");
        check(symbol(index,ProjectUsageCapture.screenKey(cell),Kind.VIEW,"title")!=symbol(index,ProjectUsageCapture.screenKey(other),Kind.VIEW,"title"),"same child IDs in separate Custom Views remain separate declarations");
        check(index.references(symbol(index,main.getJavaName(),Kind.VARIABLE,"n")).stream().noneMatch(r->r.navigable),"ambiguous and unregistered underscore event keys cannot be guessed");
        Reference orphan=index.references(symbol(index,main.getJavaName(),Kind.VARIABLE,"n")).get(0);
        reject(()->ProjectUsageCapture.resolve(orphan,model,files),IllegalArgumentException.class,"non-navigable route");
        Snapshot blank=new Snapshot();reject(()->blank.moreBlock("a",""),IllegalArgumentException.class,"empty MoreBlock name");
        Snapshot cancelled=new Snapshot();cancelled.screen("a");List<Block> blocks=new ArrayList<>();for(int i=0;i<100;i++)blocks.add(b(""+i,"x","x"));cancelled.graph(g("a","onCreate_initializeLogic",blocks.toArray(new Block[0])));
        final int[] visited={0};reject(()->ProjectUsageIndex.build(cancelled,()->++visited[0]>10),CancellationException.class,"cancellation during indexing");
        check(visited[0]>10,"long builds observe cancellation between blocks");
        Snapshot mutable=new Snapshot();mutable.screen("a");mutable.symbol("a",Kind.VARIABLE,"n");List<String> input=new ArrayList<>(List.of("n"));Block detached=new Block("1","set","set %m.varInt",input);input.set(0,"other");mutable.graph(g("a","onCreate_initializeLogic",detached));
        ProjectUsageIndex detachedIndex=index(mutable);check(detachedIndex.references(symbol(detachedIndex,"a",Kind.VARIABLE,"n")).size()==1,"Block parameter list detached from caller");
        Snapshot named=new Snapshot();named.screen("a");named.symbol("a",Kind.VARIABLE,"n");named.symbol("a",Kind.LIST,"items");named.symbol("a",Kind.VIEW,"input");named.symbol("a",Kind.COMPONENT,"camera1");
        named.graph(g("a","onCreate_initializeLogic",b("1","set","set %m.varInt.value","n"),b("2","list","list %m.listStr.input","items"),b("3","hint","hint %m.edittext.target","input"),b("4","picture","capture %m.camera.target","camera1"),b("5","custom","custom %m.varUnresolved.label","n")));
        ProjectUsageIndex namedIndex=index(named);
        check(namedIndex.references(symbol(namedIndex,"a",Kind.VARIABLE,"n")).size()==1,"named variable menus work; arbitrary var-prefixed custom menus are not confirmed references");
        check(namedIndex.references(symbol(namedIndex,"a",Kind.LIST,"items")).size()==1,"named list menu suffix is not mistaken for a new menu type");
        check(namedIndex.references(symbol(namedIndex,"a",Kind.VIEW,"input")).size()==1,"named edittext menu resolves to its view");
        check(namedIndex.references(symbol(namedIndex,"a",Kind.COMPONENT,"camera1")).size()==1,"named camera menu resolves to its component");
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();ProjectUsageReport.write(detachedIndex,"176",bytes,()->false);JsonObject json=JsonParser.parseString(bytes.toString("UTF-8")).getAsJsonObject();
        check(json.get("snapshotAt").getAsLong()==detachedIndex.capturedAt&&json.get("createdAt").getAsLong()>=detachedIndex.capturedAt,"report distinguishes snapshot time from export time");
        byte[] before=bytes.toByteArray();bytes.write(32);check(bytes.size()==before.length+1,"report writer leaves caller stream open");
    }
    static void reportBudget()throws Exception {
        Snapshot s=new Snapshot();s.screen("a");for(int i=0;i<8;i++)s.symbol("a",Kind.VARIABLE,"v"+i);
        String spec="label "+"x".repeat(250)+" %m.varInt".repeat(8);List<Block> blocks=new ArrayList<>();String[] params={"v0","v1","v2","v3","v4","v5","v6","v7"};
        for(int i=0;i<30000;i++)blocks.add(b(""+i,"set",spec,params));s.graph(g("a","onCreate_initializeLogic",blocks.toArray(new Block[0])));
        ProjectUsageIndex index=index(s);check(index.referenceCount==270000,"large real index retains all references before explicit report-size enforcement");
        final long[] written={0};OutputStream count=new OutputStream(){public void write(int b){written[0]++;}public void write(byte[] b,int off,int n){written[0]+=n;}};
        reject(()->ProjectUsageReport.write(index,"176",count,()->false),IOException.class,"streamed report byte budget");
        check(written[0]<=ProjectUsageReport.MAX_BYTES&&written[0]>ProjectUsageReport.MAX_BYTES-32768,"stream never writes beyond 64 MiB or publishes silently truncated JSON");
    }
    public static void main(String[] args)throws Exception {
        Path root=Files.createTempDirectory("project-usage-");var field=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");field.setAccessible(true);Object old=field.get(null);field.set(null,root.toString());
        try{analysis();deep();modelAndExport(root);edgeCases();reportBudget();}finally{field.set(null,old);try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toArray(Path[]::new))Files.deleteIfExists(p);}}
        System.out.println("ProjectUsageTest: "+checks+" checks PASS (real index, call graph, eC/hC snapshots, stale navigation and bounded JSON export; not device UI)");
    }
}
