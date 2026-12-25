package pro.sketchware.activities.main.fragments.projects_store;

import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.zip.*;

/** Content-based routing of Sketchub downloads. Never restores, executes Gradle or extracts archive paths. */
public final class SketchubProjectArchive {
    public static final long MAX_BYTES = 2L * 1024 * 1024 * 1024;
    private static final int MAX_ENTRIES = 50_000, MAX_ARCHIVES = 64, MAX_DEPTH = 3;
    public enum Kind { SWB, ANDROID }
    public static final class Candidate {
        public final Kind kind;
        public final File file;
        public final String name;
        public final boolean localLibraries;
        private Candidate(Kind kind,File file,String name,boolean libraries) {
            this.kind=kind;this.file=file;this.name=name;localLibraries=libraries;
        }
    }
    /** One opaque private directory per download. Ownership can be handed to the import sheet until it closes. */
    public static final class Session implements AutoCloseable {
        private final File directory;
        public final File download;
        private boolean closed;
        private Session(File directory){this.directory=directory;download=new File(directory,"download.zip");}
        public List<Candidate> inspect()throws IOException {
            if(closed)throw new IOException("Download session has closed");
            try {
                List<Candidate> out=new ArrayList<>();visit(download,"download",0,new Budget(),out);
                if(out.isEmpty())throw new IOException("No Sketchware backup or Android Studio source project was found. APK/AAB files cannot be imported as source.");
                return Collections.unmodifiableList(out);
            }catch(IOException|RuntimeException error){close();throw error;}
        }
        private void visit(File archive,String label,int depth,Budget budget,List<Candidate> out)throws IOException {
            if(++budget.archives>MAX_ARCHIVES)throw new IOException("Too many nested project archives");
            if(!archive.isFile()||archive.length()==0||archive.length()>MAX_BYTES)throw new IOException("Invalid/oversized project archive (limit: 2 GiB)");
            List<String> nested=new ArrayList<>();Set<String> files=new HashSet<>(),names=new HashSet<>();
            boolean project=false,data=false,libraries=false;long declared=0;
            try(ZipFile zip=new ZipFile(archive)) {
                Enumeration<? extends ZipEntry> entries=zip.entries();
                while(entries.hasMoreElements()) {
                    ZipEntry entry=entries.nextElement();String name=entry.getName();safeName(name);
                    String key=entry.isDirectory()?name.substring(0,name.length()-1):name;
                    if(++budget.entries>MAX_ENTRIES||!names.add(key))throw new IOException("Too many/duplicate project archive entries");
                    long size=entry.getSize();
                    if(size<0||size>MAX_BYTES-declared||(entry.isDirectory()&&size!=0))throw new IOException("Project archive expanded size exceeds 2 GiB or has invalid entries");
                    declared+=size;
                    if(entry.isDirectory())continue;
                    files.add(name);
                    if(name.equals("project")&&size>0)project=true;
                    if(name.startsWith("data/"))data=true;
                    if(name.startsWith("local_libs/"))libraries=true;
                    if(nestedName(name))nested.add(name);
                }
                for(String name:names) {
                    int at=name.lastIndexOf('/');
                    while(at>=0){if(files.contains(name.substring(0,at)))throw new IOException("A project archive file is also used as a directory");at=name.lastIndexOf('/',at-1);}
                }
                // Read every file, including ignored outputs, before allowing a restore/import. ZipFile alone does not check CRC.
                byte[] buffer=new byte[64*1024];
                for(String name:files) {
                    ZipEntry entry=zip.getEntry(name);CRC32 crc=new CRC32();long actual=0;
                    try(InputStream in=zip.getInputStream(entry)) {
                        int count;while((count=in.read(buffer))!=-1) {
                            actual+=count;budget.expanded+=count;
                            if(actual>entry.getSize()||budget.expanded>MAX_BYTES)throw new IOException("Project archives exceed 2 GiB expanded data in total");
                            crc.update(buffer,0,count);
                        }
                    }
                    if(actual!=entry.getSize()||crc.getValue()!=entry.getCrc())throw new IOException("Incomplete/corrupt project archive entry");
                }
                if(project&&data){out.add(new Candidate(Kind.SWB,archive,label,libraries));return;}
                boolean android=androidSource(files);
                if(android)out.add(new Candidate(Kind.ANDROID,archive,label,false));
                // A source project's assets/dependencies are NOT wrapper archives. Never unwrap their random first ZIP.
                for(String name:nested) {
                    if(android&&name.toLowerCase(Locale.ROOT).endsWith(".zip"))continue;
                    if(depth>=MAX_DEPTH)throw new IOException("Project archive nesting is too deep");
                    File inner=File.createTempFile("project-", ".zip",directory);
                    try(InputStream in=zip.getInputStream(zip.getEntry(name));OutputStream output=new FileOutputStream(inner)){copyDownload(in,output);}
                    int before=out.size();visit(inner,label+" / "+name,depth+1,budget,out);
                    if(before==out.size())inner.delete();
                }
            }catch(ZipException error){throw new IOException("This download is not a readable project ZIP",error);}
        }
        @Override public void close(){
            if(closed)return;closed=true;
            File[] children=directory.listFiles();if(children!=null)for(File child:children)child.delete();
            directory.delete();
        }
    }
    private static final class Budget {long expanded;int entries,archives;}
    private SketchubProjectArchive(){ }
    public static Session create(File cache)throws IOException {
        File parent=new File(cache,"sketchub-projects");
        Files.createDirectories(parent.toPath());return new Session(Files.createTempDirectory(parent.toPath(),"download-").toFile());
    }
    /** Bounded transfer, shared by account and captcha-page downloads; closes neither stream. */
    public static long copyDownload(InputStream in,OutputStream out)throws IOException {
        byte[] bytes=new byte[64*1024];long total=0;int count;
        while((count=in.read(bytes))!=-1){total+=count;if(total>MAX_BYTES)throw new IOException("Project download exceeds 2 GiB");out.write(bytes,0,count);}
        if(total==0)throw new IOException("The project download is empty");return total;
    }
    private static void safeName(String name)throws IOException {
        if(name==null||name.isEmpty()||name.length()>4096||name.startsWith("/")||name.contains("\\")||name.matches("^[A-Za-z]:.*"))throw new IOException("Unsafe project archive path");
        String[] parts=name.split("/",-1);
        if(parts.length>64)throw new IOException("Project archive paths are too deep");
        for(int i=0;i<parts.length;i++)if(parts[i].equals(".")||parts[i].equals("..")||(parts[i].isEmpty()&&i!=parts.length-1))throw new IOException("Unsafe project archive path");
        for(int i=0;i<name.length();i++)if(Character.isISOControl(name.charAt(i)))throw new IOException("Invalid project archive path");
    }
    private static boolean nestedName(String name) {
        String lower=name.toLowerCase(Locale.ROOT);
        if(!(lower.endsWith(".swb")||lower.endsWith(".sh")||lower.endsWith(".zip")))return false;
        String[] parts=name.split("/");
        for(int i=0;i<parts.length-1;i++)if(Set.of("src","res","assets","libs","local_libs","build",".gradle",".git",".idea","__MACOSX").contains(parts[i]))return false;
        return true;
    }
    private static boolean androidSource(Set<String> files) {
        for(String name:files)if(name.endsWith("AndroidManifest.xml")) {
            String module;
            if(name.equals("src/main/AndroidManifest.xml")||name.endsWith("/src/main/AndroidManifest.xml"))module=name.substring(0,name.length()-"src/main/AndroidManifest.xml".length());
            else if(name.equals("AndroidManifest.xml")||name.endsWith("/AndroidManifest.xml"))module=name.substring(0,name.length()-"AndroidManifest.xml".length());
            else continue;
            if(files.contains(module+"build.gradle")||files.contains(module+"build.gradle.kts"))return true;
            for(String source:files)if(source.startsWith(module+"src/")&&(source.endsWith(".java")||source.endsWith(".kt")))return true;
        }
        return false;
    }
}
