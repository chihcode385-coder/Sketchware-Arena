package a.a.a;

import com.besome.sketch.beans.ProjectFileBean;
import com.google.gson.Gson;
import java.io.File;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import pro.sketchware.importer.*;
import pro.sketchware.utility.CustomVariableUtil;

/** Reproduction of the user's SAF launcher + empty setupButtons, through the real models and generator. */
public final class KotlinCallbackImportTest {
    static void check(boolean value,String why) { if(!value)throw new AssertionError(why); }
    static JavaLogicConverter.Context context() {
        var ctx=new JavaLogicConverter.Context();ctx.activityName="MainActivity";ctx.targetPackage="fixture";
        return ctx;
    }
    public static void main(String[] args)throws Exception {
        Path temp=Files.createTempDirectory("kotlin-callback-import-");
        var field=pro.sketchware.utility.SketchwarePaths.class.getDeclaredField("cachedRoot");
        field.setAccessible(true);Object previous=field.get(null);field.set(null,temp.toString());
        try {
            String source="""
                package fixture
                class MainActivity : Activity() {
                    private val first = mark("first")
                    private val safLauncher =
                        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
                            if (uri != null) onSafTreePicked(uri)
                            else Toast.makeText(this, "لم يتم اختيار مجلد", Toast.LENGTH_SHORT).show()
                        }
                    private val initialCaption = "Folder ${echo("init")}"
                    private var optionalUri: Uri? = null
                    private lateinit var currentUri: Uri
                    private val candidates: MutableList<Uri> = mutableListOf()
                    private val cached by lazy { mark("lazy") }
                    override fun onCreate(savedInstanceState: Bundle?) {
                        super.onCreate(savedInstanceState)
                        setupButtons()
                    }
                    private fun setupButtons() {}
                    private fun echo(message: String): String { return "Folder $message" }
                    private fun onSafTreePicked(uri: Uri) { optionalUri = uri }
                }
                """;
            var conversion=ActivityImportPipeline.convert(context(),source,"MainActivity",true);
            var r=conversion.logic;
            check(r.moreBlocks.stream().anyMatch(m->m.name.equals("setupButtons")&&m.blocks.isEmpty()),"empty setupButtons grouped as importedMembers: "+r.warnings);
            check(r.moreBlocks.stream().anyMatch(m->m.name.equals("echo[String]")),"unrelated string template disabled all functions");
            check(r.initializeLogic.stream().anyMatch(b->b.opCode.equals("definedFunc")&&b.spec.startsWith("setupButtons")),"setupButtons call not rewritten");
            var saf=r.variables.stream().filter(v->"safLauncher".equals(CustomVariableUtil.getVariableName(v.name))).findFirst().orElseThrow(()->new AssertionError("launcher not a Variable: "+r.warnings));
            check(saf.type==6&&KotlinPropertyDeclaration.parse(saf.name).source.contains("registerForActivityResult")&&KotlinPropertyDeclaration.parse(saf.name).source.contains("uri: Uri? ->"),"callback initializer lost");
            check("Object".equals(CustomVariableUtil.getVariableType(saf.name)),"unknown inferred type must use object slot, not String/Double");
            check(CustomVariableUtil.getVariableModifier(saf.name).contains("final"),"val mutability metadata lost");
            for(String name:List.of("first","initialCaption","optionalUri","currentUri","candidates","cached"))
                check(r.variables.stream().anyMatch(v->name.equals(CustomVariableUtil.getVariableName(v.name))),"missing custom Variable: "+name);
            check(r.initializeLogic.stream().noneMatch(b->b.parameters.toString().contains("registerForActivityResult")),"registration moved to onCreate");
            String raw=r.moreBlocks.stream().filter(m->m.name.equals("importedMembers")).flatMap(m->m.blocks.stream()).flatMap(b->b.parameters.stream()).reduce("",(a,b)->a+b);
            check(!raw.contains("val safLauncher")&&!raw.contains("fun setupButtons"),"supported declarations still in importedMembers");
            check(raw.contains("fun onSafTreePicked"),"unsupported Uri parameter method not preserved");
            String originalResult=new Gson().toJson(r);
            eC model=new eC("fixture");String screen="MainActivity.java";
            ImportedLogicWriter.applyResult(model,screen,r,true);
            check(model.k(screen).stream().anyMatch(p->p.first==6&&p.second.equals(saf.name)),"model did not store the actual Kotlin Variable");
            check(model.i(screen).stream().anyMatch(p->p.first.equals("setupButtons")),"empty function definition not persisted");
            check(!saf.name.contains("\n")&&!saf.name.contains("\r"),"Variable storage contains unescaped physical lines");
            StringBuffer stored=new StringBuffer();model.a(stored);
            eC reopened=new eC("fixture");reopened.a(new java.io.BufferedReader(new java.io.StringReader(stored.toString())));
            check(reopened.k(screen).stream().anyMatch(p->p.first==6&&p.second.equals(saf.name)),"multiline property corrupted on serialization/reopen");
            check(reopened.i(screen).stream().anyMatch(p->p.first.equals("setupButtons")),"empty MoreBlock missing after reopen");
            check(reopened.k(screen).size()==model.k(screen).size(),"Variable count changed on reopen");
            model=reopened;
            var generator=new KotlinComponentGenerator(null,new ProjectFileBean(ProjectFileBean.PROJECT_FILE_TYPE_ACTIVITY,"main"),model,false);
            List<String> generatedFields=generator.getFields();
            check(generatedFields.contains(KotlinPropertyDeclaration.parse(saf.name).source),"generator translated/dropped the raw Kotlin initializer");
            check(generatedFields.stream().noneMatch(s->s.contains("TODO")||s.contains("not converted")),"custom property still unconverted: "+generatedFields);
            String funcs=String.join("\n",generator.getMoreBlocks());
            check(funcs.contains("fun _setupButtons()"),"empty function not generated");
            check(funcs.contains("val message = _message")&&funcs.contains("Folder $message"),"template parameter alias broken: "+funcs);
            check(generatedFields.indexOf(KotlinPropertyDeclaration.parse(saf.name).source)>0&&generatedFields.get(0).contains("mark(\"first\")"),"field construction order changed");
            Path phone=temp.resolve("phone/app/src/main");Files.createDirectories(phone.resolve("kotlin/fixture"));
            Files.writeString(phone.resolve("kotlin/fixture/MainActivity.kt"),source);
            Files.writeString(phone.resolve("AndroidManifest.xml"),"<manifest xmlns:android=\"http://schemas.android.com/apk/res/android\" package=\"fixture\"><application><activity android:name=\".MainActivity\"/></application></manifest>");
            var info=new AndroidProjectScanner(null).scan(temp.resolve("phone").toFile());
            var fromPhone=ActivityImportPipeline.convertFile(context(),info.activities.get(0).sourceFile,"MainActivity");
            check(originalResult.equals(new Gson().toJson(fromPhone.logic)),"phone project differs from code import");
            Path zip=temp.resolve("github.zip"),unpacked=temp.resolve("github");
            try(ZipOutputStream out=new ZipOutputStream(Files.newOutputStream(zip));var paths=Files.walk(temp.resolve("phone"))) {
                for(Path p:paths.filter(Files::isRegularFile).toList()) {
                    out.putNextEntry(new ZipEntry("repo-main/"+temp.resolve("phone").relativize(p).toString().replace(File.separatorChar,'/')));Files.copy(p,out);out.closeEntry();
                }
            }
            pro.sketchware.activities.github.GitHubImportRouteTest.check(zip.toFile());
            try(ZipInputStream in=new ZipInputStream(Files.newInputStream(zip))) {
                for(ZipEntry e;(e=in.getNextEntry())!=null;) { Path p=unpacked.resolve(e.getName());Files.createDirectories(p.getParent());Files.copy(in,p); }
            }
            var gi=new AndroidProjectScanner(null).scan(unpacked.toFile());
            var fromGithub=ActivityImportPipeline.convertFile(context(),gi.activities.get(0).sourceFile,"MainActivity");
            check(originalResult.equals(new Gson().toJson(fromGithub.logic)),"GitHub project differs from code import");
            check(KotlinPropertyDeclaration.parse("private val bad = call( }")==null,"accepted malformed property");
            check(KotlinPropertyDeclaration.parse("private val x = 1\nprivate fun f() {}") == null,"swallowed following method");
            check("Object".equals(KotlinPropertyDeclaration.parse("private var count: Int? = null").paletteType()),"nullable primitive assigned to non-null Number slot");
            check("ActivityResultLauncher<Uri>".equals(KotlinPropertyDeclaration.parse("private lateinit var typed: ActivityResultLauncher<Uri?>").paletteType()),"explicit custom generic metadata lost");
            check(KotlinPropertyDeclaration.parse("/*@sw.kotlin.property.v1 corrupt!*/")==null,"invalid stored property accepted");
            check("count".equals(CustomVariableUtil.getVariableName("private int count = 5")),"Java Variables regressed");
            if(args.length>0) {
                Path dest=Path.of(args[0]);Files.createDirectories(dest.getParent());
                String app="package fixture\nclass MainActivity : Activity() {\n"+String.join("\n",generatedFields)+"\n"+funcs
                    +"\n"+raw+"\nfun launchForTest(uri: Uri?) { safLauncher.launch(uri) }\nfun captionForTest() = initialCaption\nfun selectedForTest() = optionalUri\nfun lazyForTest() = cached\n}\n";
                Files.writeString(dest,app);
            }
            System.out.println("PASS SAF callback Kotlin Variable, nullable/generic/delegated properties, empty MoreBlock, template scope, model read-back, real Kotlin generation, phone/GitHub parity");
        } finally {
            field.set(null,previous);
            try(var paths=Files.walk(temp)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
        }
    }
}
