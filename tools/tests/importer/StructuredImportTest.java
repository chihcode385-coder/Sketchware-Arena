package pro.sketchware.importer;
import java.util.*;
import com.besome.sketch.beans.BlockBean;
public class StructuredImportTest {
 static void check(boolean b, String s) { if(!b)throw new AssertionError(s); }
 static JavaLogicConverter.Context context() { var c=new JavaLogicConverter.Context();c.activityName="MainActivity";c.targetPackage="demo";return c; }
 public static void main(String[] args)throws Exception {
  String src="""
   package demo
   class MainActivity : Activity() {
     private var score: Double = 2.5
     private var title: String = "hello"
     private var ready: Boolean = true
     private var count: Int = 5
     override fun onCreate(savedInstanceState: Bundle?) {
       super.onCreate(savedInstanceState)
       score = sum(1.0, 2.0)
       refresh("next")
       println(scale(2))
     }
     override fun onResume() {
       super.onResume()
       score = score + 1.0
     }
     override fun onSaveInstanceState(state: Bundle) {
       state.putString("title", title)
       super.onSaveInstanceState(state)
     }
     private fun refresh(label: String) {
       title = label
     }
     private fun sum(x: Double, y: Double): Double {
       return x + y
     }
     private fun scale(value: Int): Int {
       return value + 1
     }
   }
   """;
  var r=new SourceActivityConverter(context(),true).convert(src,"MainActivity");
  check(r.variables.stream().anyMatch(v->v.type==1&&v.name.equals("score")),"missing score variable: "+r.warnings+r.variables.stream().map(v->v.type+":"+v.name).toList());
  check(r.variables.stream().anyMatch(v->v.type==2&&v.name.equals("title")),"missing title");
  check(r.variables.stream().anyMatch(v->v.type==0&&v.name.equals("ready")),"missing bool");
  check(r.variables.stream().anyMatch(v->v.type==6&&v.name.contains("int count = 5")),"int not kept as typed Variable");
  var resume=r.events.stream().filter(e->e.bean.eventName.equals("onResume")).findFirst().orElseThrow();
  check(resume.blocks.stream().anyMatch(b->b.opCode.equals("setVarInt")),"onResume did not use native assignment");
  check(resume.blocks.stream().noneMatch(b->b.parameters.toString().contains("super.onResume")),"duplicate super");
  check(r.events.stream().anyMatch(e->e.bean.eventName.equals("onSaveInstanceState")),"save event missing");
  check(r.moreBlocks.stream().anyMatch(b->b.name.equals("sum[double]")),"sum missing: "+r.warnings);
  check(r.moreBlocks.stream().anyMatch(b->b.name.equals("scale[d|int]")),"int MoreBlock missing");
  check(r.moreBlocks.stream().noneMatch(b->b.name.equals("importedMembers")),"ordinary members still grouped: "+r.warnings);
  check(r.initializeLogic.stream().anyMatch(b->b.opCode.equals("definedFunc")),"native MoreBlock call missing: "+r.initializeLogic.stream().map(b->b.opCode+":"+b.parameters).toList());
  check(r.initializeLogic.stream().anyMatch(b->b.parameters.toString().contains("_scale((2).toDouble())")),"Kotlin raw call not adapted to numeric MoreBlock parameter");
  check(r.moreBlocks.stream().filter(b->b.name.equals("sum[double]")).findFirst().get().blocks.stream().anyMatch(b->b.opCode.equals("returnNumber")),"native return missing");
  String java="class MainActivity extends Activity { private double score=2.5; private String title=\"hi\"; void onCreate(Bundle b){super.onCreate(b);} protected void onResume(){super.onResume();score=3.0;} int scale(int value){return value+1;} }";
  var j=new JavaLogicConverter(context()).convert(java,"MainActivity");
  check(j.variables.stream().anyMatch(v->v.type==1&&v.name.equals("score")),"Java initialized Number not native");
  check(j.moreBlocks.stream().anyMatch(b->b.name.equals("scale[d|int]")),"Java integral return not MoreBlock");
  check(j.initializeLogic.stream().anyMatch(b->b.opCode.equals("setVarInt")),"Java initial assignment missing");
  var safe=new JavaLogicConverter(context()).convert("class MainActivity extends Activity { double a=5; double b=a; void onCreate(Bundle x){super.onCreate(x);} }","MainActivity");
  check(safe.variables.stream().anyMatch(v->v.type==6&&v.name.contains("double a")),"dependent field initialization incorrectly moved");
  var locals=new SourceActivityConverter(context(),true).convert("""
   class MainActivity : Activity() {
     private var score: Double = 2.5
     override fun onCreate(savedInstanceState: Bundle?) {
       super.onCreate(savedInstanceState)
       var score: Double = 7.0
       score = 9.0
     }
     private fun literal(value: String): String { return "$value" }
     private fun fetch(x: Int): Int { return x }
     private fun fetch(x: String = "hello"): Int { return 1 }
     private fun exact(n: Long): Unit { println(n) }
     private val complex: Int = produce().toInt()
   }
   ""","MainActivity");
  check(locals.initializeLogic.stream().noneMatch(b->b.opCode.equals("setVarInt")&&b.parameters.contains("9.0")),"local shadow assigned to project field");
  check(locals.moreBlocks.stream().noneMatch(b->b.name.startsWith("fetch")||b.name.startsWith("exact")),"unsafe overload/Long converted");
  check(locals.variables.stream().anyMatch(v->v.type==6&&KotlinPropertyDeclaration.parse(v.name)!=null&&KotlinPropertyDeclaration.parse(v.name).source.contains("complex: Int = produce().toInt()")),"complex Kotlin initializer not stored losslessly as a native property");
  check(locals.moreBlocks.stream().anyMatch(b->b.name.equals("literal[String]")),"template function not retained as a MoreBlock with local aliases");
  check(!locals.warnings.isEmpty(),"unsupported code not explained");
  var early=new JavaLogicConverter(context()).convert("class MainActivity extends Activity { double a=5; double b=observe(); double observe(){return a;} void onCreate(Bundle x){super.onCreate(x);} }","MainActivity");
  check(early.variables.stream().anyMatch(v->v.type==6&&v.name.contains("double a")),"indirect field initializer observer ignored");
  var ordering=new JavaLogicConverter(context()).convert("class MainActivity extends Activity { double a=5; { a=7; } double b=a; void onCreate(Bundle x){super.onCreate(x);} }","MainActivity");
  check(ordering.variables.stream().noneMatch(v->v.name.contains("a")||v.name.contains("b")),"Java initializer order split across fields and raw members");
  String orderedSource=ordering.moreBlocks.stream().flatMap(b->b.blocks.stream()).flatMap(b->b.parameters.stream()).reduce("",(a,b)->a+b);
  check(orderedSource.indexOf("a = 5") < orderedSource.indexOf("a = 7") && orderedSource.indexOf("a = 7") < orderedSource.indexOf("b = a"),"Java construction order changed");
  var ktOrder=new SourceActivityConverter(context(),true).convert("""
   class MainActivity : Activity() {
     private var a: Double = 5.0
     init { a = 7.0 }
     private var b: Double = a
     override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState) }
   }
   ""","MainActivity");
  check(ktOrder.variables.stream().noneMatch(v->v.name.equals("a")||v.name.contains("double a")),"Kotlin init order split");
  var superOrder=new SourceActivityConverter(context(),true).convert("""
   class MainActivity : Activity() {
     override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState) }
     override fun onResume() { println("before"); super.onResume() }
     override fun onSaveInstanceState(state: Bundle) { super.onSaveInstanceState(state); state.clear() }
   }
   ""","MainActivity");
  check(superOrder.events.stream().noneMatch(e->e.bean.eventName.equals("onResume")||e.bean.eventName.equals("onSaveInstanceState")),"non-template super ordering silently changed");
  check(mod.hey.studios.moreblock.ReturnMoreblockManager.getMbTypeCode("scale[d|int]").equals("int"),"generator does not preserve exact return type");
  System.out.println("PASS Kotlin/Java: Variables, initial values, lifecycle events, separate MoreBlocks, Int preservation and call adaptation");
 }
}
