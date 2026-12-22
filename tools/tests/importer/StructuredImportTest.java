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
       super.onSaveInstanceState(state)
       state.putString("title", title)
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
  check(locals.moreBlocks.stream().noneMatch(b->b.name.startsWith("fetch")||b.name.startsWith("literal")||b.name.startsWith("exact")),"unsafe overload/template/Long converted");
  check(locals.variables.stream().noneMatch(v->v.type==6&&v.name.contains("complex")),"arbitrary Kotlin initializer fed into Java declaration parser");
  check(!locals.warnings.isEmpty(),"unsupported code not explained");
  var early=new JavaLogicConverter(context()).convert("class MainActivity extends Activity { double a=5; double b=observe(); double observe(){return a;} void onCreate(Bundle x){super.onCreate(x);} }","MainActivity");
  check(early.variables.stream().anyMatch(v->v.type==6&&v.name.contains("double a")),"indirect field initializer observer ignored");
  check(mod.hey.studios.moreblock.ReturnMoreblockManager.getMbTypeCode("scale[d|int]").equals("int"),"generator does not preserve exact return type");
  System.out.println("PASS Kotlin/Java: Variables, initial values, lifecycle events, separate MoreBlocks, Int preservation and call adaptation");
 }
}
