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
  String viewCode = "int viewId = 2131231011;\nTextView label = findViewById(viewId);\nlabel.setText(\"x\");\nconsume(label);";
  Pattern allCalls = Pattern.compile(CodeReferences.query(viewCode, "button1", id));
  check(allCalls.matcher("label.getText()").find());
  check(allCalls.matcher("label.setVisibility(8)").find());
  check(allCalls.matcher("consume(label)").find());
  check(!allCalls.matcher("labelOther.setText(\"x\")").find());
  String kotlin = "val label: TextView = findViewById<TextView>(2131231011)\nlabel.text = \"x\"";
  Pattern kotlinCalls = Pattern.compile(CodeReferences.query(kotlin, "button1", id));
  check(kotlinCalls.matcher("label.text").find());
  String binding = "// Inspector ViewBinding: 2131231011 demo.ScreenBinding.confirmAction\nval selected: Button = binding.confirmAction\nselected.text = \"x\"";
  Pattern bindingCalls = Pattern.compile(CodeReferences.query(binding, "button1", id));
  check(bindingCalls.matcher("selected.setOnLongClickListener(listener)").find());
  check(bindingCalls.matcher("binding.confirmAction.isEnabled").find());
  check(!bindingCalls.matcher("binding.confirmActionOther").find());
  String notView = "int viewId = R.id.button1;";
  check(!Pattern.compile(CodeReferences.query(notView, "button1", id)).matcher("viewId.toString()").find());
  System.out.println("CodeReferences tests passed");
 }
}
