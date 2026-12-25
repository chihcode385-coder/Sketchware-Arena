package pro.sketchware.projects.manager;

import a.a.a.*;
import com.google.gson.Gson;
import com.besome.sketch.beans.ViewBean;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import mod.hey.studios.project.backup.BackupFactory;
import pro.sketchware.activities.main.fragments.projects.ProjectFoldersManager;
import pro.sketchware.ai.agent.AgentWorkspace;
import pro.sketchware.utility.SketchwarePaths;

/** Real ZIP/SWB files, the real restore engine and real folder persistence; no Android UI or device. */
public final class ProjectFolderArchiveTest {
    static int checks;static final Gson JSON=new Gson();
    static void check(boolean value,String why){checks++;if(!value)throw new AssertionError(why);}
    interface Checked{void run()throws Exception;}
    static void reject(Checked work,String why)throws Exception{try{work.run();throw new AssertionError("Accepted "+why);}catch(IOException expected){checks++;}}
    static byte[] bytes(String value){return value.getBytes(StandardCharsets.UTF_8);}
    static void zip(File target,Map<String,byte[]> files)throws IOException{
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(target))){
            for(var file:files.entrySet()){zip.putNextEntry(new ZipEntry(file.getKey()));zip.write(file.getValue());zip.closeEntry();}
        }
    }
    static void storedZip(File target,Map<String,byte[]> files)throws IOException {
        try(ZipOutputStream zip=new ZipOutputStream(new FileOutputStream(target))){
            for(var file:files.entrySet()){
                var entry=new ZipEntry(file.getKey());CRC32 crc=new CRC32();crc.update(file.getValue());
                entry.setMethod(ZipEntry.STORED);entry.setSize(file.getValue().length);entry.setCompressedSize(file.getValue().length);entry.setCrc(crc.getValue());
                zip.putNextEntry(entry);zip.write(file.getValue());zip.closeEntry();
            }
        }
    }
    static void corrupt(File file,String from,String to)throws IOException {
        String raw=new String(Files.readAllBytes(file.toPath()),StandardCharsets.ISO_8859_1);
        if(!raw.contains(from)||from.length()!=to.length())throw new AssertionError("corruption fixture");
        Files.write(file.toPath(),raw.replace(from,to).getBytes(StandardCharsets.ISO_8859_1));
    }
    static Map<String,byte[]> contents(File zip)throws IOException{
        Map<String,byte[]> out=new LinkedHashMap<>();try(ZipFile in=new ZipFile(zip)){var entries=in.entries();while(entries.hasMoreElements()){var entry=entries.nextElement();try(InputStream stream=in.getInputStream(entry)){out.put(entry.getName(),stream.readAllBytes());}}}return out;
    }
    static ProjectFolderArchive.Manifest manifest(){
        var manifest=new ProjectFolderArchive.Manifest();
        manifest.folders.add(new ProjectFolderArchive.Folder("f0","","مشاريعي"));
        manifest.folders.add(new ProjectFolderArchive.Folder("f1","f0","Games"));
        manifest.folders.add(new ProjectFolderArchive.Folder("f2","f0","Empty"));
        manifest.folders.add(new ProjectFolderArchive.Folder("f3","f1","Nested"));
        manifest.folders.get(0).icon="icons/f0.png";
        manifest.projects.add(new ProjectFolderArchive.Project("projects/p0.swb","f0"));
        manifest.projects.add(new ProjectFolderArchive.Project("projects/p1.swb","f3"));return manifest;
    }
    static File swb(File directory,String name,String marker,boolean libs)throws Exception{
        File file=new File(directory,name);var files=new LinkedHashMap<String,byte[]>();
        files.put("project",AgentWorkspace.encrypt(JSON.toJson(Map.of("sc_id","original","my_ws_name",marker,"my_app_name",marker,"my_sc_pkg_name","fixture.app","sc_ver_name","1.0","sc_ver_code","1"))));
        eC logic=new eC("fixture");logic.c("MainActivity.java",2,marker);File encoded=new File(directory,marker+"-logic");logic.m(encoded.getPath());files.put("data/logic",Files.readAllBytes(encoded.toPath()));
        var view=new ViewBean("label",ViewBean.VIEW_TYPE_WIDGET_TEXTVIEW);view.parent="root";view.parentType=0;view.text.text=marker;
        logic.c.put("main.xml",new ArrayList<>(List.of(view)));File design=new File(directory,marker+"-view");logic.n(design.getPath());files.put("data/view",Files.readAllBytes(design.toPath()));
        files.put("data/files/java/Local.java",bytes("class Local { /* "+marker+" */ }"));
        files.put("resources/images/image.png",new byte[]{1,2,3,4});
        if(libs)files.put("local_libs/test-library/config",bytes("fixture"));zip(file,files);return file;
    }
    static final class Backend implements ProjectFolderArchive.Restorer {
        final ProjectFoldersManager manager;final String destination;int next,calls,failAt=-1;boolean failInstall;
        final List<String> rolled=new ArrayList<>();final Map<String,String> assigned=new LinkedHashMap<>();
        Backend(ProjectFoldersManager manager,String destination,int next){this.manager=manager;this.destination=destination;this.next=next;}
        @Override public String restore(ProjectFolderArchive.Project project,File swb)throws Exception{
            if(calls++==failAt)throw new IOException("injected restore failure");
            String sc=Integer.toString(next++);BackupFactory backup=new BackupFactory(sc);backup.setBackupLocalLibs(false);backup.restore(swb);
            if(!backup.isRestoreSuccess())throw new IOException("SWB restore failed: "+backup.getError());assigned.put(project.entry,sc);return sc;
        }
        @Override public void rollback(String sc)throws Exception{
            rolled.add(sc);ProjectFolderArchive.delete(new File(wq.c(sc)));ProjectFolderArchive.delete(new File(wq.b(sc)));
            for(String type:List.of("images","icons","sounds","fonts"))ProjectFolderArchive.delete(new File(SketchwarePaths.getRoot(),"resources/"+type+"/"+sc));
        }
        @Override public void install(ProjectFolderArchive.Manifest tree,Map<String,String> projects,Map<String,File> icons)throws Exception{
            if(failInstall)throw new IOException("injected install failure");manager.importTree(tree,projects,icons,destination);
        }
    }
    public static void main(String[] args)throws Exception{
        Path temp=Files.createTempDirectory("project-folder-archive-");
        var rootField=SketchwarePaths.class.getDeclaredField("cachedRoot");rootField.setAccessible(true);Object oldRoot=rootField.get(null);rootField.set(null,temp.resolve("sketchware").toString());
        var singleton=ProjectFoldersManager.class.getDeclaredField("instance");singleton.setAccessible(true);Object oldManager=singleton.get(null);singleton.set(null,null);
        try{
            var manager=ProjectFoldersManager.getInstance();var destination=manager.createFolder("","Destination");
            var existing=manager.createFolder(destination.id,"مشاريعي");manager.setProjectFolder("9",existing.id);
            File untouched=new File(wq.b("9"),"view");Files.createDirectories(untouched.getParentFile().toPath());Files.writeString(untouched.toPath(),"existing Designer");
            var manifest=manifest();Map<String,File> payloads=new LinkedHashMap<>();
            payloads.put("projects/p0.swb",swb(temp.toFile(),"first.swb","alpha",false));
            payloads.put("projects/p1.swb",swb(temp.toFile(),"second.swb","beta",true));
            File icon=temp.resolve("icon.png").toFile();Files.write(icon.toPath(),Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jF9kAAAAASUVORK5CYII="));payloads.put("icons/f0.png",icon);
            File archive=temp.resolve("folder.zip").toFile();ProjectFolderArchive.write(archive,manifest,payloads);
            check(archive.isFile(),"export created ZIP");check(contents(archive).size()==4,"exact manifest, icon and two SWBs");
            check(!new String(contents(archive).get(ProjectFolderArchive.MANIFEST),StandardCharsets.UTF_8).contains(destination.id),"local folder IDs never exported");
            try(var staged=ProjectFolderArchive.read(archive,temp.toFile())){
                check(staged.manifest.folders.size()==4&&staged.manifest.projects.size()==2,"subfolders + empty folder + projects staged");
                check(staged.localLibraries,"nested SWB library opt-in detected");
                check(Arrays.equals(Files.readAllBytes(staged.projects.get("projects/p0.swb").toPath()),Files.readAllBytes(payloads.get("projects/p0.swb").toPath())),"SWB byte preservation");
                check(Files.readString(untouched.toPath()).equals("existing Designer"),"preview never changes existing project");
                Backend backend=new Backend(manager,destination.id,700);check(ProjectFolderArchive.restore(staged,backend)==2,"both projects restored");
                String importedRoot=manager.getProjectFolder("700"),nested=manager.getProjectFolder("701");
                check(!importedRoot.equals("f0")&&!importedRoot.equals(existing.id),"fresh folder IDs, no existing-folder merge");
                check(manager.getFolder(importedRoot).parentId.equals(destination.id),"import goes into selected folder");
                check(manager.getFolder(importedRoot).name.equals("مشاريعي (2)"),"collision-safe root name");
                check(manager.getFolder(nested).name.equals("Nested"),"nested project assigned to its exact subfolder");
                check(manager.getPathNames(nested).equals(List.of("Destination","مشاريعي (2)","Games","Nested")),"entire hierarchy retained");
                check(manager.getChildFolders(importedRoot).stream().anyMatch(f->f.name.equals("Empty")),"empty folder restored");
                check(Arrays.equals(Files.readAllBytes(manager.getIconFile(manager.getFolder(importedRoot)).toPath()),Files.readAllBytes(icon.toPath())),"folder icon restored");
                check(manager.getProjectFolder("9").equals(existing.id)&&Files.readString(untouched.toPath()).equals("existing Designer"),"existing project mapping/Designer preserved");
                for(String sc:List.of("700","701")){
                    eC model=new eC(sc);model.e();check(model.e.get("MainActivity.java")!=null&&!model.e.get("MainActivity.java").isEmpty(),"restored Logic reopens "+sc);
                    eC design=new eC(sc);design.g();check(design.c.get("main.xml").get(0).text.text.equals(sc.equals("700")?"alpha":"beta"),"restored Designer reopens "+sc);
                    check(Files.readString(Path.of(wq.b(sc),"files/java/Local.java")).contains(sc.equals("700")?"alpha":"beta"),"project helper file retained "+sc);
                    check(Files.isRegularFile(Path.of(SketchwarePaths.getRoot().getPath(),"resources/images/"+sc+"/image.png")),"project resource retained "+sc);
                }
                manager.invalidate();check(manager.getProjectFolder("701").equals(nested),"mapping survives fresh disk reload");
                check(manager.getFolder(importedRoot).name.equals("مشاريعي (2)"),"folder survives fresh disk reload");
                File realExport=ProjectFiles.createSwb(null,"700",temp.resolve("reexport.swb").toFile());
                check(realExport.isFile(),"real ProjectFiles/BackupFactory export succeeds");
                try(var backupZip=new ZipFile(realExport)) {
                    check(backupZip.getEntry("data/view")!=null&&backupZip.getEntry("data/logic")!=null,"real exported SWB retains Designer + Logic");
                }
                File builtDir=temp.resolve("ui-export").toFile();Files.createDirectory(builtDir.toPath());
                var built=ProjectFolderTransfer.prepareExport(null,importedRoot,builtDir);
                check(built.projects==2,"real folder export includes exactly the subtree projects");
                try(var builtStage=ProjectFolderArchive.read(built.file,temp.toFile())) {
                    check(builtStage.manifest.folders.size()==4,"real folder exporter retains empty and nested folders");
                    check(builtStage.manifest.projects.size()==2,"real folder exporter carries independent SWBs");
                    check(builtStage.manifest.folders.get(0).name.equals("مشاريعي (2)"),"real folder exporter selects requested root, not whole manager");
                    check(builtStage.icons.size()==1,"real folder exporter includes custom folder icon");
                }
                Backend repeat=new Backend(manager,destination.id,800);ProjectFolderArchive.restore(staged,repeat);
                check(manager.getFolder(manager.getProjectFolder("800")).name.equals("مشاريعي (3)"),"repeat import creates separate subtree");
                check(manager.getProjectFolder("700").equals(importedRoot),"repeat import never remaps previous projects");
                int beforeUi=manager.getFolderTree().size();
                check(ProjectFolderTransfer.restoreStaged(staged,destination.id,false)==2,"exact production import path restores both projects");
                check(manager.getFolderTree().size()==beforeUi+4,"production import path installs full subtree");
                check(manager.getProjectFolder("700").equals(importedRoot)&&Files.readString(untouched.toPath()).equals("existing Designer"),"production allocator never overwrites existing IDs");
                Set<String> beforeFailure=new TreeSet<>();for(var project:lC.a())beforeFailure.add(String.valueOf(project.get("sc_id")));
                File badMetadata=temp.resolve("bad-metadata.swb").toFile();zip(badMetadata,Map.of("project",bytes("invalid metadata"),"data/view",bytes("invalid")));
                File second=staged.projects.put("projects/p1.swb",badMetadata);
                boolean productionFailed=false;
                try{ProjectFolderTransfer.restoreStaged(staged,destination.id,false);}catch(Exception expected){productionFailed=true;}
                finally{staged.projects.put("projects/p1.swb",second);}
                check(productionFailed,"production path surfaces an invalid SWB restore");
                Set<String> afterFailure=new TreeSet<>();for(var project:lC.a())afterFailure.add(String.valueOf(project.get("sc_id")));
                check(beforeFailure.equals(afterFailure),"production failure rolls back newly published projects");
                check(Files.readString(untouched.toPath()).equals("existing Designer"),"production failure never touches existing Designer");
                Backend fail=new Backend(manager,destination.id,900);fail.failAt=1;
                byte[] metadata=Files.readAllBytes(Path.of(SketchwarePaths.getRoot().getPath(),"data/system/project_folders.json"));
                reject(()->ProjectFolderArchive.restore(staged,fail),"second project restore failure");
                check(fail.rolled.equals(List.of("900"))&&!new File(wq.c("900")).exists()&&!new File(wq.b("900")).exists(),"partial import rolled back only new IDs");
                check(Arrays.equals(metadata,Files.readAllBytes(Path.of(SketchwarePaths.getRoot().getPath(),"data/system/project_folders.json"))),"restore failure never changes metadata");
                Backend noInstall=new Backend(manager,destination.id,910);noInstall.failInstall=true;
                reject(()->ProjectFolderArchive.restore(staged,noInstall),"metadata commit failure");
                check(noInstall.rolled.equals(List.of("911","910")),"reverse rollback after all restores");
                check(Files.readString(untouched.toPath()).equals("existing Designer"),"rollback never touches existing projects");
                reject(()->manager.importTree(staged.manifest,Map.of(),staged.icons,destination.id),"incomplete restore mapping");
                reject(()->manager.importTree(staged.manifest,Map.of("projects/p0.swb","920","projects/p1.swb","921"),staged.icons,"deleted-folder"),"deleted destination");
                int count=manager.getFolderTree().size();Path metadataPath=Path.of(SketchwarePaths.getRoot().getPath(),"data/system/project_folders.json");
                Path saved=metadataPath.resolveSibling("saved.json");Files.move(metadataPath,saved);Files.createDirectory(metadataPath);Files.writeString(metadataPath.resolve("blocker"),"force write failure");
                reject(()->manager.importTree(staged.manifest,Map.of("projects/p0.swb","930","projects/p1.swb","931"),staged.icons,destination.id),"real metadata IO failure");
                check(manager.getFolderTree().size()==count&&manager.getProjectFolder("930").isEmpty(),"metadata IO rollback restores in-memory folders/mappings");
                Files.delete(metadataPath.resolve("blocker"));Files.delete(metadataPath);Files.move(saved,metadataPath);manager.invalidate();
            }
            try(var files=Files.list(temp)){check(files.noneMatch(p->p.getFileName().toString().startsWith("project-folder-import-")),"staged temporary files cleaned");}
            var emptyFolder=manager.createFolder("","Empty export");manager.createFolder(emptyFolder.id,"Empty child");
            File emptyWork=temp.resolve("empty-export").toFile();Files.createDirectory(emptyWork.toPath());
            var emptyExport=ProjectFolderTransfer.prepareExport(null,emptyFolder.id,emptyWork);
            check(emptyExport.projects==0,"empty folder export succeeds");
            try(var emptyStage=ProjectFolderArchive.read(emptyExport.file,temp.toFile())){
                check(emptyStage.manifest.folders.size()==2,"empty folder descendants retained");
                check(ProjectFolderTransfer.restoreStaged(emptyStage,"",false)==0,"empty folder import succeeds without projects");
                check(manager.getChildFolders("").stream().anyMatch(f->f.name.equals("Empty export (2)")),"empty folder installed as separate subtree");
            }
            var invalid=manifest();invalid.folders.get(1).parent="f3";var cycle=invalid;reject(()->ProjectFolderArchive.validate(cycle),"cycle/forward parent");
            invalid=manifest();invalid.folders.get(1).id="f0";var duplicateFolder=invalid;reject(()->ProjectFolderArchive.validate(duplicateFolder),"duplicate folder ID");
            invalid=manifest();invalid.folders.get(1).parent="";var secondRoot=invalid;reject(()->ProjectFolderArchive.validate(secondRoot),"multiple roots");
            invalid=manifest();invalid.projects.get(0).folder="outside";var missingFolder=invalid;reject(()->ProjectFolderArchive.validate(missingFolder),"project folder outside tree");
            invalid=manifest();invalid.projects.get(1).entry="projects/p0.swb";var duplicateProject=invalid;reject(()->ProjectFolderArchive.validate(duplicateProject),"duplicate project path");
            for(String path:List.of("../escape.swb","/projects/p0.swb","projects/../p0.swb","projects\\p0.swb","projects/p0.SWB")){
                var bad=manifest();bad.projects.get(0).entry=path;reject(()->ProjectFolderArchive.validate(bad),"unsafe/noncanonical project path "+path);
            }
            for(String name:List.of(""," ","x".repeat(51),"bad\nname")){
                var bad=manifest();bad.folders.get(0).name=name;reject(()->ProjectFolderArchive.validate(bad),"invalid folder name");
            }
            for(String kind:List.of("missing","extra","unsafe","badSwb","badJson","duplicateJson","version","versionType","incomplete","duplicateZip")){
                var data=contents(archive);
                switch(kind){
                    case "missing":data.remove("projects/p0.swb");break;
                    case "extra":data.put("unrelated.txt",bytes("unexpected"));break;
                    case "unsafe":data.put("../escape",bytes("unsafe"));break;
                    case "badSwb":data.put("projects/p0.swb",bytes("not a backup"));break;
                    case "badJson":data.put(ProjectFolderArchive.MANIFEST,bytes("{ invalid }"));break;
                    case "duplicateJson":data.put(ProjectFolderArchive.MANIFEST,bytes("{\"format\":\"a\",\"format\":\"b\"}"));break;
                    case "versionType":data.put(ProjectFolderArchive.MANIFEST,bytes(JSON.toJson(manifest).replace("\"version\":1","\"version\":\"1\"")));break;
                    case "version":data.put(ProjectFolderArchive.MANIFEST,bytes(JSON.toJson(manifest).replace("\"version\":1","\"version\":2")));break;
                    case "incomplete":data.put(ProjectFolderArchive.MANIFEST,bytes("{\"format\":\"sketchware-project-folder\",\"version\":1}"));break;
                }
                File bad=temp.resolve(kind+".zip").toFile();zip(bad,data);
                if(kind.equals("duplicateZip")){
                    byte[] raw=Files.readAllBytes(bad.toPath());String rawNames=new String(raw,StandardCharsets.ISO_8859_1);
                    Files.write(bad.toPath(),rawNames.replace("projects/p1.swb","projects/p0.swb").getBytes(StandardCharsets.ISO_8859_1));
                }
                reject(()->{try(var staged=ProjectFolderArchive.read(bad,temp.toFile())){}},kind+" archive");
            }
            File corruptSwb=temp.resolve("corrupt.swb").toFile();storedZip(corruptSwb,Map.of("project",bytes("project metadata"),"data/raw",bytes("crc-sentinel")));
            corrupt(corruptSwb,"crc-sentinel","crc-sentineX");var corruptContents=contents(archive);corruptContents.put("projects/p0.swb",Files.readAllBytes(corruptSwb.toPath()));
            File innerCrc=temp.resolve("inner-crc.zip").toFile();zip(innerCrc,corruptContents);
            boolean crcRejected=false;try(var ignored=ProjectFolderArchive.read(innerCrc,temp.toFile())){}catch(IOException expected){crcRejected=expected.getMessage().contains("Corrupt ZIP payload");}
            check(crcRejected,"inner SWB CRC checked before restoring any project");
            var outerContents=contents(archive);outerContents.put(ProjectFolderArchive.MANIFEST,bytes(new String(outerContents.get(ProjectFolderArchive.MANIFEST),StandardCharsets.UTF_8).replace("\"format\"","\"note\":\"crc-sentinel\",\"format\"")));
            File outerCrc=temp.resolve("outer-crc.zip").toFile();storedZip(outerCrc,outerContents);corrupt(outerCrc,"crc-sentinel","crc-sentineX");
            crcRejected=false;try(var ignored=ProjectFolderArchive.read(outerCrc,temp.toFile())){}catch(IOException expected){crcRejected=expected.getMessage().contains("Corrupt ZIP payload");}
            check(crcRejected,"outer manifest CRC checked");
            byte[] original=Files.readAllBytes(archive.toPath());Map<String,File> missing=new LinkedHashMap<>(payloads);missing.remove("projects/p1.swb");
            reject(()->ProjectFolderArchive.write(archive,manifest,missing),"missing export payload");check(Arrays.equals(original,Files.readAllBytes(archive.toPath())),"failed export preserves previous ZIP");
            Map<String,File> unreadable=new LinkedHashMap<>(payloads);unreadable.put("projects/p1.swb",temp.resolve("does-not-exist").toFile());
            reject(()->ProjectFolderArchive.write(archive,manifest,unreadable),"IO error halfway through export");
            check(Arrays.equals(original,Files.readAllBytes(archive.toPath())),"partial export IO error preserves old ZIP");
            var tooDeep=new ProjectFolderArchive.Manifest();for(int i=0;i<66;i++)tooDeep.folders.add(new ProjectFolderArchive.Folder("f"+i,i==0?"":"f"+(i-1),"Level"));
            reject(()->ProjectFolderArchive.validate(tooDeep),"excessive folder depth");
            var badIcon=manifest();badIcon.folders.get(0).icon="../icon.png";reject(()->ProjectFolderArchive.validate(badIcon),"unsafe icon path");
            InputStream failure=new InputStream(){int n;@Override public int read()throws IOException{if(n++>100)throw new IOException("provider read failed");return 1;}};
            reject(()->ProjectFolderArchive.stageInput(failure,temp.toFile()),"provider read failure");
            try(var files=Files.list(temp)){check(files.noneMatch(p->p.getFileName().toString().startsWith("project-folder-")),"failure staging cleaned");}
            System.out.println("ProjectFolderArchiveTest: "+checks+" checks PASS (real SWB restore, Designer/Logic/resources, ZIP hierarchy/icons, collision-safe import, rollback and validation)");
        }finally{singleton.set(null,oldManager);rootField.set(null,oldRoot);ProjectFolderArchive.delete(temp.toFile());}
    }
}
