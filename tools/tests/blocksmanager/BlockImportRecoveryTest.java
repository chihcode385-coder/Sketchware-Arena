package pro.sketchware.activities.blocksmanager;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import com.google.gson.Gson;
import dev.aldi.sayuti.editor.manage.ProjectLibraryDownloader;

/** Real parser/policy and structured Result regression. No network, model API, picker or phone. */
public final class BlockImportRecoveryTest {
    static int assertions;
    static void check(boolean value,String reason){assertions++;if(!value)throw new AssertionError(reason);}
    interface Checked { void run()throws Exception; }
    static void reject(Checked fn,String reason)throws Exception {try{fn.run();throw new AssertionError("Accepted "+reason);}catch(IOException|IllegalArgumentException expected){assertions++;}}
    static String block(String name){return "{\"name\":\""+name+"\",\"type\":\" \",\"spec\":\"hello %s.text\",\"code\":\"System.out.println(%1$s);\",\"color\":\"#8a55d7\"}";}
    public static void main(String[] args)throws Exception {
        String a=block("hello");
        for(String input:List.of(a,"["+a+"]","{\"reply\":\"ok\",\"blocks\":["+a+"]}")){
            var blocks=BlockJsonImport.parse(input);check(blocks.size()==1,"input format");
            check("java".equals(blocks.get(0).get("language")),"legacy Java default");
        }
        var arrayFields = new HashMap<String,Object>(BlockJsonImport.parse(a).get(0));
        arrayFields.put("imports",List.of("import java.util.Locale;"));arrayFields.put("dependencies",List.of("a.b:lib:1.0","c.d:other:2.0"));
        var normalized=BlockJsonImport.parse(new Gson().toJson(arrayFields)).get(0);
        check("a.b:lib:1.0\nc.d:other:2.0".equals(normalized.get("dependencies")),"AI dependency array normalized");
        check("import java.util.Locale;".equals(normalized.get("imports")),"AI import array normalized");
        HashMap<String,Object> full=BlockJsonImport.parse(a).get(0);
        full.put("type","e");full.put("spec2","else");full.put("typeName","ArrayList<String>");full.put("imports","import java.util.*;");
        full.put("language","kotlin");full.put("palette","14");full.put("folder","old");
        full.put("dependencies","a.b:lib:1.0");
        full.put("files",List.of(Map.of("name","Helper.kt","content","class Helper"),Map.of("name","layout/test.xml","content","<LinearLayout/>")));
        full.put("translations",Map.of("dart",Map.of("code","print(%1$s);","dependencies","http: ^1.2.0","files",List.of(Map.of("name","helper.dart","content","void helper() {}")))));
        full.put("aiId","local-id");full.put("aiChat","private-chat");
        String json=new Gson().toJson(List.of(full));var parsed=BlockJsonImport.parse(json);var imported=parsed.get(0);
        for(String key:List.of("code","imports","spec","spec2","type","typeName","dependencies","language","files","translations"))check(full.get(key).equals(imported.get(key)),"preserve "+key);
        check(!imported.containsKey("aiId")&&!imported.containsKey("aiChat"),"no local chat takeover");
        var plan=BlockJsonImport.plan(parsed,List.of(),"chosen");
        check(plan.added.size()==1&&"-2".equals(plan.added.get(0).get("palette")),"direct block");
        check("chosen".equals(plan.added.get(0).get("folder")),"selected folder");
        check("old".equals(imported.get("folder")),"plan does not mutate source");
        check(!BlockJsonImport.plan(parsed,List.of(),BlockFoldersStore.ROOT).added.get(0).containsKey("folder"),"root relocation");
        plan=BlockJsonImport.plan(parsed,List.of("hello"),"chosen");check(plan.added.isEmpty()&&plan.duplicates==1,"duplicates skipped no overwrite");
        for(String invalid:List.of("", "null", "[]", "{}", "[null]", "[3]", "true",a+"garbage",a+a,"["+a+","+a+"]",
                a.replace("\"name\":\"hello\"","\"name\":\"bad-name\""),a.replace("\"name\":\"hello\"","\"name\":3"),
                a.replace("\"spec\":", "\"spec\":null,\"ignored\":"),a.replace("\"type\":\" \"","\"type\":\"bad\""),
                a.replace("#8a55d7","red"), a.replace("\"code\":","\"code\":{},\"ignored\":"),
                a.replace("\"name\":\"hello\"","\"name\":\"a\",\"name\":\"hello\""),"{/*comment*/\"name\":\"a\"}","{'name':'a'}"))reject(()->BlockJsonImport.parse(invalid),"malformed block "+invalid);
        for(String key:List.of("language","imports","typeName","spec2","translations","files")){
            HashMap<String,Object> bad=new HashMap<>(full);bad.put(key,123);reject(()->BlockJsonImport.parse(new Gson().toJson(bad)),"invalid field "+key);
        }
        for(String path:List.of("../evil.java","/evil.java","x/../../evil.xml","x\\evil.java","a/b.java","C:evil.java","a/./b.xml","")){
            HashMap<String,Object> bad=new HashMap<>(full);bad.put("files",List.of(Map.of("name",path,"content","evil")));
            reject(()->BlockJsonImport.parse(new Gson().toJson(bad)),"unsafe attachment "+path);
        }
        String deep="[".repeat(45)+"0"+"]".repeat(45);reject(()->BlockJsonImport.parse(deep),"nested JSON");
        reject(()->BlockJsonImport.parse("["+String.join(",",Collections.nCopies(2001,a))+"]"),"block count limit");
        check(BlockJsonImport.read(new ByteArrayInputStream((" ".repeat(8*1024*1024+1)).getBytes(StandardCharsets.UTF_8))).length()>8*1024*1024,"large JSON stream is no longer rejected by size");
        reject(()->BlockJsonImport.read(new ByteArrayInputStream(new byte[]{(byte)0xc3,0x28})),"malformed UTF8");
        check(BlockJsonImport.read(new ByteArrayInputStream(a.getBytes(StandardCharsets.UTF_8))).equals(a),"UTF8 read");
        check(BlockDependencyRecovery.coordinates("# comment\na.b:lib:1.0\n// comment\na.b:lib:1.0\nc.d:other:2.0").equals(List.of("a.b:lib:1.0","c.d:other:2.0")),"complete coordinate parsing dedupe");
        for(String dep:List.of("random text", "a:b", "a:b:1 junk", "a:b:1:c", "implementation 'a:b:1'","a:b:1,c:d:2"))reject(()->BlockDependencyRecovery.coordinates(dep),"malformed Maven dependency");
        Set<String> missing=Set.of("a.b:lib:1.0");
        check(BlockDependencyRecovery.stillUses("a.b:lib:2.0",missing),"ban invented version retry");
        check(!BlockDependencyRecovery.stillUses("c.d:other:2.0",missing),"different alternative permitted");
        check(!BlockDependencyRecovery.stillUses("",missing),"self contained alternative permitted");
        String prompt=BlockDependencyRecovery.prompt(missing);
        for(String text:List.of("a.b:lib:1.0","Rewrite the actual implementation","Preserve the requested behavior","imports, helper files and dependencies","no-op","compiled again"))check(prompt.contains(text),"repair prompt "+text);
        Map<String,Object> bad=new HashMap<>();bad.put("dependencies","not a coordinate");
        BlockTester.Result result=BlockTester.checkDependencies(null,bad,null);
        check(!result.ok&&!result.skipped&&!result.unavailableDependencies.isEmpty(),"malformed dependency is failure before compiler prep");
        check(result.errors.contains("Rewrite the actual implementation"),"failure includes fallback instruction");
        result=BlockTester.checkDependencies(null,Map.of(),null);check(result.ok,"no dependency check succeeds without compiler");
        var report=new ProjectLibraryDownloader.DownloadReport();check(report.complete(),"empty checked report succeeds");
        report.names.add("partial");report.failed.add("missing transitive");check(!report.complete(),"partial result never succeeds");
        var r=new BlockTester.Result(false,false,"missing","",missing);rejectMutation(r.unavailableDependencies);
        for (String state : List.of("errors","pending","skipped","")) check(!BlockDependencyRecovery.canPublish(state,true),"unverified recovery is not published: "+state);
        check(!BlockDependencyRecovery.canPublish(null,true),"untested recovery is not published");
        check(BlockDependencyRecovery.canPublish("ok",true),"verified recovery publishable");
        check(!BlockDependencyRecovery.canPublish("pending",false),"stopped before first test is not published");
        check(!BlockDependencyRecovery.canPublish("errors",false),"ordinary compiler failure is not published");
        check(BlockDependencyRecovery.canPublish(null,false),"explicitly disabled auto test remains supported");
        compileRecoveryFixture();
        System.out.println("BlockImportRecoveryTest PASS ("+assertions+" assertions)");
    }
    static void compileRecoveryFixture()throws Exception {
        java.nio.file.Path root=java.nio.file.Files.createTempDirectory("block-rewrite-test");
        try {
            java.nio.file.Path src=java.nio.file.Files.createDirectories(root.resolve("src"));
            List<File> sources=new ArrayList<>();
            Map<String,String> stubs=Map.of(
                "android/os/Bundle.java","package android.os; public class Bundle {}",
                "android/view/View.java","package android.view; public class View {}",
                "androidx/appcompat/app/AppCompatActivity.java","package androidx.appcompat.app; public class AppCompatActivity {protected void onCreate(android.os.Bundle b){}}"
            );
            for(var entry:stubs.entrySet()){var p=src.resolve(entry.getKey());java.nio.file.Files.createDirectories(p.getParent());java.nio.file.Files.writeString(p,entry.getValue());sources.add(p.toFile());}
            var screen=src.resolve("com/arena/blocktest/TestActivity.java");java.nio.file.Files.createDirectories(screen.getParent());sources.add(screen.toFile());
            var classes=java.nio.file.Files.createDirectories(root.resolve("classes"));
            var compile=BlockTester.class.getDeclaredMethod("compile",List.class,File.class,String.class,File.class);compile.setAccessible(true);
            HashMap<String,Object> b=new HashMap<>(Map.of("name","uppercase","spec","uppercase %s.text","type"," ",
                    "code","System.setProperty(\"block.recovery.fixture\", MissingText.upper(%1$s));",
                    "imports","import missing.library.MissingText;","dependencies","missing.library:text:1.0"));
            java.nio.file.Files.writeString(screen,BlockTester.screenSource(b));
            String broken=(String)compile.invoke(null,sources,classes.toFile(),"",root.toFile());check(!broken.isEmpty(),"missing library code fails compiler");
            b.put("dependencies",""); // Removing only coordinates is not a solution.
            java.nio.file.Files.writeString(screen,BlockTester.screenSource(b));
            check(!((String)compile.invoke(null,sources,classes.toFile(),"",root.toFile())).isEmpty(),"dependency deletion alone still fails compiler");
            b.put("imports","import java.util.Locale;");
            b.put("code","System.setProperty(\"block.recovery.fixture\", %1$s.toUpperCase(Locale.ROOT));");
            java.nio.file.Files.writeString(screen,BlockTester.screenSource(b));
            String repaired=(String)compile.invoke(null,sources,classes.toFile(),"",root.toFile());check(repaired.isEmpty(),"rewritten self-contained block compiles: "+repaired);
            try(var loader=new java.net.URLClassLoader(new java.net.URL[]{classes.toUri().toURL()},null)){
                Class<?> activity=loader.loadClass("com.arena.blocktest.TestActivity");Object instance=activity.getConstructor().newInstance();
                var initialize=activity.getDeclaredMethod("initializeLogic");initialize.setAccessible(true);initialize.invoke(instance);
                check("HELLO".equals(System.getProperty("block.recovery.fixture")),"rewritten block retains actual behavior, not no-op");
            }
        } finally {
            System.clearProperty("block.recovery.fixture");
            try(var paths=java.nio.file.Files.walk(root)){for(var p:paths.sorted(Comparator.reverseOrder()).toList())java.nio.file.Files.deleteIfExists(p);}
        }
    }
    static void rejectMutation(Set<String> unavailable){try{unavailable.add("x");throw new AssertionError("mutable failures");}catch(UnsupportedOperationException expected){assertions++;}}
}
