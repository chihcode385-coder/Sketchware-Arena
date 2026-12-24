package pro.sketchware.importer;

import a.a.a.*;
import com.besome.sketch.beans.*;
import com.github.javaparser.JavaParser;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Real Java/Kotlin converters, class generators and eC read-back; no Android UI/phone. */
public final class ActivityInheritanceTest {
    private static int checks;
    private static void check(boolean yes,String why){checks++;if(!yes)throw new AssertionError(why);}
    private static JavaLogicConverter.Context context(){var c=new JavaLogicConverter.Context();c.activityName="MainActivity";c.targetPackage="fixture";c.classRenames.put("IncomingActivity","MainActivity");c.layoutRenames.put("screen","main");return c;}
    private static JavaLogicConverter.EventDef event(String name,String value){var e=new JavaLogicConverter.EventDef();e.bean=new EventBean(EventBean.EVENT_TYPE_ACTIVITY,-1,name,name);var sink=new JavaLogicConverter.BlockSink();sink.add("addSourceDirectly"," ","","add source directly %s.inputOnly",value);e.blocks=sink.blocks;return e;}
    private static eC model(JavaLogicConverter.Result result)throws Exception{
        eC model=new eC("inheritance");ImportedLogicWriter.applyResult(model,"MainActivity.java",result,true);
        StringBuffer text=new StringBuffer();model.a(text);eC reopened=new eC(model.a);reopened.a(new BufferedReader(new StringReader(text.toString())));
        reopened.c.put("main.xml",new ArrayList<>());reopened.a("main.xml");return reopened;
    }
    private static void inherited(JavaLogicConverter.Result result,String superclass,String interfaces)throws Exception{
        var model=model(result);check(ActivityClassDeclaration.read(model,"MainActivity.java","extends").equals(superclass),"superclass not stored: "+result.notes);
        check(ActivityClassDeclaration.read(model,"MainActivity.java","implements").equals(interfaces),"interfaces not stored: "+result.notes);
        for(var e:result.events)if(ActivityClassDeclaration.isHeader(e.bean.eventName)){check(e.blocks.size()==1,"header source was fragmented/dropped");ActivityClassDeclaration.validateBlocks(e.blocks);}
    }
    public static void main(String[] args)throws Exception{
        Path temp=Files.createTempDirectory("activity-inheritance-");var root=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");root.setAccessible(true);Object old=root.get(null);eC oldModel=jC.a;root.set(null,temp.toString());
        try{
            String java="""
                package fixture;
                import android.app.Activity;
                import android.os.Bundle;
                public class IncomingActivity extends BaseActivity implements Runnable, Marker {
                    @Override protected void onCreate(Bundle state) { super.onCreate(state); setContentView(R.layout.screen); }
                    @Override public void run() { }
                }
                """;
            String kotlin="""
                package fixture
                import android.app.Activity
                import android.os.Bundle
                class IncomingActivity : BaseActivity(), Runnable, Marker {
                    override fun onCreate(state: Bundle?) { super.onCreate(state); setContentView(R.layout.screen) }
                    override fun run() { }
                }
                """;
            var j=ActivityImportPipeline.convert(context(),java,"IncomingActivity",false).logic;
            var k=ActivityImportPipeline.convert(context(),kotlin,"IncomingActivity",true).logic;
            inherited(j,"BaseActivity","Runnable, Marker");inherited(k,"BaseActivity()","Runnable, Marker");
            inherited(new SourceActivityConverter(context(),false).convert(java,"IncomingActivity"),"BaseActivity","Runnable, Marker");
            var constructor=ActivityImportPipeline.convert(context(),"class IncomingActivity : AppCompatActivity(R.layout.screen), Runnable { override fun run() {} }","IncomingActivity",true).logic;
            inherited(constructor,"AppCompatActivity()","Runnable");
            inherited(ActivityImportPipeline.convert(context(),"class IncomingActivity : BaseActivity(make(1, 2)), Comparable<Map<String, Int>>, Runnable { override fun run() {} }","IncomingActivity",true).logic,"BaseActivity(make(1, 2))","Comparable<Map<String, Int>>, Runnable");
            var renamed=context();renamed.classRenames.put("OldBase","BaseActivity");renamed.classRenames.put("OldMarker","Marker");
            inherited(ActivityImportPipeline.convert(renamed,"class IncomingActivity extends OldBase implements OldMarker {}","IncomingActivity",false).logic,"BaseActivity","Marker");
            inherited(ActivityImportPipeline.convert(renamed,"class IncomingActivity : OldBase(), OldMarker {}","IncomingActivity",true).logic,"BaseActivity()","Marker");
            renamed.fqcnRenames.put("legacy.OldBase","fixture.BaseActivity");renamed.fqcnRenames.put("legacy.OldMarker","fixture.Marker");
            inherited(ActivityImportPipeline.convert(renamed,"class IncomingActivity extends legacy.OldBase implements legacy.OldMarker {}","IncomingActivity",false).logic,"fixture.BaseActivity","fixture.Marker");

            jq config=new jq();config.sc_id="inheritance";config.packageName="fixture";config.g=false;
            var file=new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY,"main");eC javaModel=model(j);jC.a=javaModel;
            String generatedJava=new Jx(config,file,javaModel).generateCode(false,config.sc_id);
            var parsed=new JavaParser().parse(generatedJava);check(parsed.isSuccessful(),"generated Java header is not valid source: "+parsed.getProblems());
            var declaration=parsed.getResult().orElseThrow().getClassByName("MainActivity").orElseThrow();
            check(declaration.getExtendedTypes().toString().equals("[BaseActivity]"),"Java generator ignored extends event");check(declaration.getImplementedTypes().toString().equals("[Runnable, Marker]"),"Java generator ignored implements event");
            check(!new Hx(config,file,javaModel).generateActivityLifecycleEventCode().contains("BaseActivity"),"Java emits class-header source as a lifecycle body");
            eC kotlinModel=model(k);jC.a=kotlinModel;String generatedKotlin=new KotlinActivityGenerator(config,file,kotlinModel).generateCode();
            check(generatedKotlin.contains("class MainActivity : BaseActivity(), Runnable, Marker {"),"Kotlin generator ignored inheritance events: "+generatedKotlin);
            var events=new KotlinEventGenerator(config,file,kotlinModel);check(!events.generateNotGeneratedComment(List.of()).contains("extends")&&!events.generateNotGeneratedComment(List.of()).contains("implements"),"Kotlin reports header events as unsupported lifecycle events");
            check(events.generateActivityEvents(Map.of()).isBlank(),"Kotlin emitted class-header data as event methods");

            Set<String> available=new HashSet<>(Arrays.asList(mod.hilal.saif.events.EventsHandler.getActivityEvents()));check(available.containsAll(Set.of("extends","implements")),"Logic event list missing class headers");
            check(mod.hilal.saif.events.EventsHandler.getEventCode("extends","extends","BaseActivity").isEmpty(),"extends emitted as an ordinary event template");
            check(mod.hilal.saif.events.EventsHandler.getEventCode("implements","implements","Runnable").isEmpty(),"implements emitted as an ordinary event template");

            var blank=new eC("blank");check(ActivityClassDeclaration.javaSuperclass(blank,"Main.java","Activity").equals("Activity"),"legacy Java superclass changed");check(ActivityClassDeclaration.kotlinSupertypes(blank,"Main.java","Activity()").equals("Activity()"),"legacy Kotlin superclass changed");
            var generic=new JavaLogicConverter.Result();generic.events.add(event("extends","BaseActivity<Integer>"));generic.events.add(event("implements","Comparable<Integer>, Comparator<Double>"));
            String types=ActivityClassDeclaration.kotlinSupertypes(model(generic),"MainActivity.java","Activity()");check(types.equals("BaseActivity<Int>(), Comparable<Int>, Comparator<Double>"),"Java generic interface type list not converted independently: "+types);
            var readonly=new JavaLogicConverter.Result();readonly.events.add(event("extends","BaseActivity()"));readonly.events.add(event("implements","Comparable<Map<String, Int>>, Runnable"));
            check(ActivityClassDeclaration.kotlinSupertypes(model(readonly),"MainActivity.java","Activity()").equals("BaseActivity(), Comparable<Map<String, Int>>, Runnable"),"native Kotlin read-only collection interface contract was changed");
            var graph=event("implements","Runnable").blocks;var second=event("implements","Marker").blocks.get(0);second.id="2";graph.get(0).nextBlock=2;graph.add(0,second);ActivityClassDeclaration.validateBlocks(graph);
            var chain=new JavaLogicConverter.Result();var chainEvent=event("implements","unused");chainEvent.blocks=graph;chain.events.add(chainEvent);check(ActivityClassDeclaration.read(model(chain),"MainActivity.java","implements").equals("Runnable, Marker"),"header source blocks not read in chain order");
            var invalid=event("extends","BaseActivity").blocks;invalid.get(0).opCode="setVarInt";boolean refused=false;try{ActivityClassDeclaration.validateBlocks(invalid);}catch(IllegalArgumentException expected){refused=true;}check(refused,"non-source block accepted in class-header event");
            graph.get(0).nextBlock=Integer.parseInt(graph.get(1).id);refused=false;try{ActivityClassDeclaration.validateBlocks(graph);}catch(IllegalArgumentException expected){refused=true;}check(refused,"cyclic header accepted");
            var injected=new JavaLogicConverter.Result();injected.events.add(event("extends","BaseActivity { void unexpected() {} }"));refused=false;try{ActivityClassDeclaration.javaSuperclass(model(injected),"MainActivity.java","Activity");}catch(IllegalArgumentException expected){refused=true;}check(refused,"method/class body accepted as a superclass declaration");
            if(args.length>0){Path out=Path.of(args[0]);Files.createDirectories(out);Files.writeString(out.resolve("MainActivity.java"),generatedJava);Files.writeString(out.resolve("MainActivity.kt"),generatedKotlin);}
            System.out.println("ActivityInheritanceTest: "+checks+" checks PASS (Java/Kotlin import, real class generators, model reload, UI event registration, raw-only validation)");
        }finally{jC.a=oldModel;root.set(null,old);try(var paths=Files.walk(temp)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    }
}
