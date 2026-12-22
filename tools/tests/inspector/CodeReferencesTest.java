package pro.sketchware.inspector;
import java.util.regex.Pattern;
public class CodeReferencesTest {
 static void check(boolean b) { if (!b) throw new AssertionError(); }
 public static void main(String[] args) {
  int id=0x7f080123;
  Pattern p=Pattern.compile(CodeReferences.query("button1",id));
  check(p.matcher("findViewById(R.id.button1)").find());
  check(!p.matcher("R.id.button10").find());
  check(p.matcher("findViewById("+id+")").find());
  check(!p.matcher(""+id+"0").find());
  check(p.matcher("0X7F080123").find());
  check(!p.matcher("0x7f0801230").find());
  check(!Pattern.compile(CodeReferences.query(null,0)).matcher("null").find());
  StringBuilder code=new StringBuilder("class Demo {\nvoid init() {\nthis.b = (Button) findViewById(0x7f080123);\n");
  for(int i=0;i<15;i++)code.append("// gap\n");
  code.append("this.b.setOnClickListener(new View.OnClickListener() {\n public void onClick(View v) {\n doSomething();\n }\n});\n}\n}");
  var refs=CodeReferences.find(code.toString(),"button1",id);
  check(refs.size()==2);
  check(refs.get(0).line==3);
  check(refs.get(1).excerpt.contains("doSomething();"));
  check(CodeReferences.find("R.id.button10", "button1",id).isEmpty());
  check(CodeReferences.find("findViewById(R.id.button1)","button1",0).size()==1);
  System.out.println("CodeReferences tests passed");
 }
}
