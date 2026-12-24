package pro.sketchware.importer;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import pro.sketchware.projects.backup.ExternalSwbFile;

/** Pure-JVM external document staging/inspection. Does not decrypt, extract, or restore project data. */
public final class ExternalSwbFileTest {
    private static int checks;
    private static void check(boolean yes,String why){checks++;if(!yes)throw new AssertionError(why);}
    private static byte[] archive(Map<String,String> entries)throws IOException{
        var bytes=new ByteArrayOutputStream();try(var zip=new ZipOutputStream(bytes)){for(var e:entries.entrySet()){zip.putNextEntry(new ZipEntry(e.getKey()));zip.write(e.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));zip.closeEntry();}}return bytes.toByteArray();
    }
    private static void rejected(File cache,byte[] bytes,String why)throws Exception{
        int count=Objects.requireNonNull(cache.list()).length;boolean failed=false;
        try{ExternalSwbFile.stage(new ByteArrayInputStream(bytes),cache,"file.swb");}catch(IOException expected){failed=true;}
        check(failed,why);check(Objects.requireNonNull(cache.list()).length==count,"failed staging left a temporary backup");
    }
    private static void manifestRoutes()throws Exception{
        String ns="http://schemas.android.com/apk/res/android";
        var factory=javax.xml.parsers.DocumentBuilderFactory.newInstance();factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
        var doc=factory.newDocumentBuilder().parse(new File("app/src/main/AndroidManifest.xml"));
        var activities=doc.getElementsByTagName("activity");org.w3c.dom.Element main=null;
        for(int i=0;i<activities.getLength();i++){
            var element=(org.w3c.dom.Element)activities.item(i);
            if(element.getAttributeNS(ns,"name").equals("pro.sketchware.activities.main.activities.MainActivity"))main=element;
        }
        check(main!=null&&main.getAttributeNS(ns,"exported").equals("true"),"SWB entry Activity is not exported");
        check(main.getAttributeNS(ns,"launchMode").equals("singleTop"),"existing MainActivity cannot receive onNewIntent");
        List<android.content.IntentFilter> filters=new ArrayList<>();var all=main.getElementsByTagName("intent-filter");
        for(int i=0;i<all.getLength();i++){
            var node=(org.w3c.dom.Element)all.item(i);var filter=new android.content.IntentFilter();
            for(var child=node.getFirstChild();child!=null;child=child.getNextSibling())if(child instanceof org.w3c.dom.Element e){
                if(e.getTagName().equals("action"))filter.addAction(e.getAttributeNS(ns,"name"));
                if(e.getTagName().equals("category"))filter.addCategory(e.getAttributeNS(ns,"name"));
                if(e.getTagName().equals("data")){
                    String scheme=e.getAttributeNS(ns,"scheme"),type=e.getAttributeNS(ns,"mimeType"),host=e.getAttributeNS(ns,"host"),pattern=e.getAttributeNS(ns,"pathPattern");
                    if(!scheme.isEmpty())filter.addDataScheme(scheme);
                    if(!type.isEmpty())filter.addDataType(type);
                    if(!host.isEmpty())filter.addDataAuthority(host,null);
                    if(!pattern.isEmpty())filter.addDataPath(pattern.replace("\\\\","\\"),android.os.PatternMatcher.PATTERN_SIMPLE_GLOB);
                }
            }
            filters.add(filter);
        }
        String[][] accepted={
            {"content://documents/document/42","application/octet-stream"},
            {"content://documents/document/42","application/zip"},
            {"content://documents/document/42","application/x-zip-compressed"},
            {"content://documents/document/42","application/x-swb"},
            {"content://documents/document/42","application/swb"},
            {"content://documents/document/42","application/vnd.sketchware.project"},
            {"file:///storage/emulated/0/Download/my.project.swb","application/octet-stream"},
            {"content://files/path/my.project.swb","text/plain"},
            {"content://files/path/my.project.SWB","text/plain"}
        };
        for(String[] item:accepted)check(matches(filters,item[0],item[1]),"manifest will not offer Open with Sketchware: "+Arrays.toString(item));
        check(!matches(filters,"https://example.invalid/project.swb","application/octet-stream"),"network URL unexpectedly handled as an external local backup");
        check(!matches(filters,"content://documents/document/42","image/png"),"opaque unrelated image routed into SWB import");
        check(!matches(filters,"content://documents/document/42","text/plain"),"opaque unrelated text routed into SWB import");
    }
    private static boolean matches(List<android.content.IntentFilter> filters,String value,String type){
        var uri=android.net.Uri.parse(value);
        for(var filter:filters)if(filter.match(android.content.Intent.ACTION_VIEW,type,uri.getScheme(),uri,
                Set.of(android.content.Intent.CATEGORY_DEFAULT,android.content.Intent.CATEGORY_BROWSABLE),"SWB regression")>=0)return true;
        return false;
    }
    public static void main(String[] args)throws Exception{
        Path temp=Files.createTempDirectory("external-swb-");File cache=temp.resolve("private-cache").toFile();cache.mkdirs();
        try{
            manifestRoutes();
            byte[] bytes=archive(Map.of("project","project metadata","data/view","saved design","data/logic","saved blocks"));
            var first=ExternalSwbFile.stage(new ByteArrayInputStream(bytes),cache,"my.project.SWB");
            var second=ExternalSwbFile.stage(new ByteArrayInputStream(bytes),cache,"my.project.SWB");
            check(first.file.isFile()&&second.file.isFile(),"valid backup structure not staged");check(!first.file.equals(second.file),"same external display name overwrote another pending import");
            check(first.name.equals("my.project.SWB"),"display name not retained");check(!first.localLibraries,"phantom library warning");check(Arrays.equals(bytes,Files.readAllBytes(first.file.toPath())),"staging changed archive contents");
            var privateName=ExternalSwbFile.stage(new ByteArrayInputStream(bytes),cache,"../../outside/project.swb");check(privateName.name.equals("project.swb")&&privateName.file.getCanonicalPath().startsWith(cache.getCanonicalPath()+File.separator),"provider display name escaped cache");
            var unknownName=ExternalSwbFile.stage(new ByteArrayInputStream(bytes),cache,null);check(unknownName.name.equals("project.swb"),"opaque content URI needs a display name to work");
            var libraries=ExternalSwbFile.stage(new ByteArrayInputStream(archive(Map.of("project","metadata","data/file","screens","local_libs/sample/config","library"))),cache,"file.swb");check(libraries.localLibraries,"local-library confirmation would be skipped");
            rejected(cache,new byte[0],"empty document accepted");rejected(cache,"not a zip".getBytes(),"non-ZIP accepted");
            rejected(cache,archive(Map.of("app/src/main/AndroidManifest.xml","Android project")),"ordinary Android source ZIP mistaken for SWB");
            rejected(cache,archive(Map.of("project","metadata")),"missing project data accepted");
            rejected(cache,archive(Map.of("project","","data/view","view")),"empty project metadata accepted");
            for(String name:List.of("../escape","/absolute","data/../project","data/./view","data\\view","C:/escape")){
                Map<String,String> entries=new LinkedHashMap<>();entries.put("project","metadata");entries.put("data/view","view");entries.put(name,"unsafe");rejected(cache,archive(entries),"unsafe ZIP path accepted: "+name);
            }
            int count=Objects.requireNonNull(cache.list()).length;boolean failed=false;
            try{ExternalSwbFile.stage(new InputStream(){public int read()throws IOException{throw new IOException("provider disconnected");}},cache,"file.swb");}catch(IOException expected){failed=true;}
            check(failed&&Objects.requireNonNull(cache.list()).length==count,"provider IO error leaked a temp file");
            check(!Files.exists(temp.resolve("escape")),"inspection extracted archive entries");
            System.out.println("ExternalSwbFileTest: "+checks+" checks PASS (private staging, opaque names, structural validation, libraries, unsafe archives and failure cleanup)");
        }finally{try(var paths=Files.walk(temp)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}}
    }
}
