package pro.sketchware.inspector;
import java.io.File;
import java.util.*;
import java.util.regex.Pattern;
import pro.sketchware.apk.module.ApkDecompiler;
public class BindingKotlinTest {
 public static void main(String[] args) throws Exception {
  File work=new File(args[2]);
  File dex=InspectorDexSlice.extract(Arrays.asList(new File(args[0]),new File(args[1])),"demo.BindingActivity",work);
  List<String> names=InspectorDexSlice.sourceClasses(dex,"demo.BindingActivity");
  check(names.size()==2 && names.contains("demo.databinding.ScreenBinding"),names.toString());
  int classCount = com.android.tools.smali.dexlib2.DexFileFactory.loadDexFile(dex,
    com.android.tools.smali.dexlib2.Opcodes.getDefault()).getClasses().size();
  check(classCount == 2, "Unreferenced class included: " + classCount);
  String mapping=BindingFieldIndex.comments(dex);
  check(mapping.contains("2131231011 demo.databinding.ScreenBinding.confirmAction"),mapping);
  check(!mapping.contains("rootView"),mapping);
  for(boolean kotlin:new boolean[]{false,true}) {
   String code=mapping+ApkDecompiler.inspectSources(dex,names,work,kotlin);
   check(code.contains(kotlin?"fun updateView":"void updateView"),code);
   String query=CodeReferences.query(code,"button1",0x7f080123);
   check(Pattern.compile(query).matcher("binding.confirmAction.setText(\"x\")").find(),query);
   check(!Pattern.compile(query).matcher("binding.rootView").find(),query);
   check(Pattern.compile(query).matcher("button.setVisibility(8)").find(),query);
   check(!CodeReferences.find(code,"button1",0x7f080123).isEmpty(),code);
   System.out.println((kotlin?"Kotlin":"Java")+" sources="+code.length()+" chars, references="+CodeReferences.find(code,"button1",0x7f080123).size());
   java.nio.file.Files.write(new File(work,kotlin?"preview.kt":"preview.java").toPath(),code.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }
  System.out.println("PASS: referenced Binding slicing, numeric id -> constructor field, Java + approximate Kotlin, reference remap");
 }
 static void check(boolean value,String message) { if(!value)throw new AssertionError(message); }
}
