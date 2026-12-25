package pro.sketchware.projects.manager;

import com.google.gson.Gson;
import com.google.gson.*;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import pro.sketchware.projects.backup.ExternalSwbFile;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Portable project-folder ZIP: a checked manifest plus independent SWB files; never raw local project IDs. */
public final class ProjectFolderArchive {
    public static final String FORMAT = "sketchware-project-folder", MANIFEST = "project-folder.json";
    public static final long MAX_BYTES = 2L * 1024 * 1024 * 1024;
    public static final int MAX_FOLDERS = 4096, MAX_PROJECTS = 10000;
    private static final Gson JSON = new Gson();
    private ProjectFolderArchive() { }

    public static final class Folder {
        public String id, parent, name, icon;
        public Folder(String id, String parent, String name) { this.id=id; this.parent=parent; this.name=name; }
    }
    public static final class Project {
        public String entry, folder;
        public Project(String entry, String folder) { this.entry=entry; this.folder=folder; }
    }
    public static final class Manifest {
        public String format=FORMAT;
        public int version=1;
        public List<Folder> folders=new ArrayList<>();
        public List<Project> projects=new ArrayList<>();
    }

    /** Parent-before-child order is part of v1. All paths are generated, not names supplied by users. */
    public static Set<String> validate(Manifest manifest) throws IOException {
        if (manifest==null || !FORMAT.equals(manifest.format) || manifest.version!=1
                || manifest.folders==null || manifest.folders.isEmpty() || manifest.folders.size()>MAX_FOLDERS
                || manifest.projects==null || manifest.projects.size()>MAX_PROJECTS) throw new IOException("Invalid project-folder manifest/version");
        Map<String,Integer> depths=new HashMap<>(); Set<String> paths=new LinkedHashSet<>(); paths.add(MANIFEST);
        for (int i=0;i<manifest.folders.size();i++) {
            Folder f=manifest.folders.get(i);
            if (f==null || f.id==null || !f.id.matches("f[0-9]+") || depths.containsKey(f.id)
                    || f.parent==null || (i==0 ? !f.parent.isEmpty() : !depths.containsKey(f.parent))
                    || f.name==null || f.name.trim().isEmpty() || f.name.length()>50
                    || f.name.chars().anyMatch(c->c<32)) throw new IOException("Invalid folder hierarchy/name");
            int depth=i==0?0:depths.get(f.parent)+1;
            if (depth>64) throw new IOException("Project folders exceed 64 levels");
            depths.put(f.id,depth);
            if (f.icon!=null && !f.icon.isEmpty()) {
                if (!f.icon.equals("icons/"+f.id+".png") || !paths.add(f.icon)) throw new IOException("Invalid folder icon path");
            }
        }
        for (Project p:manifest.projects) {
            if (p==null || p.entry==null || !p.entry.matches("projects/p[0-9]+\\.swb")
                    || !depths.containsKey(p.folder) || !paths.add(p.entry)) throw new IOException("Invalid/duplicate project entry");
        }
        return paths;
    }

    public static void write(File target, Manifest manifest, Map<String,File> payloads) throws IOException {
        Set<String> expected=validate(manifest); expected.remove(MANIFEST);
        if (!expected.equals(payloads.keySet())) throw new IOException("Missing/unexpected archive payloads");
        File parent=target.getAbsoluteFile().getParentFile(); Files.createDirectories(parent.toPath());
        Path temp=Files.createTempFile(parent.toPath(),"project-folder-", ".tmp"); long[] bytes={0};
        try {
            try (ZipOutputStream zip=new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(temp)))) {
                byte[] metadata=JSON.toJson(manifest).getBytes(StandardCharsets.UTF_8);
                if (metadata.length>4*1024*1024) throw new IOException("Manifest too large");
                zip.putNextEntry(new ZipEntry(MANIFEST)); zip.write(metadata); zip.closeEntry();bytes[0]=metadata.length;
                for (String name:expected) {
                    File file=payloads.get(name);
                    if (file==null || !file.isFile()) throw new IOException("Missing archive payload: "+name);
                    if (name.startsWith("icons/") && file.length()>1024*1024) throw new IOException("Folder icon exceeds 1 MiB");
                    zip.putNextEntry(new ZipEntry(name));
                    try (InputStream in=new FileInputStream(file)) { copy(in,zip,bytes,MAX_BYTES,null); }
                    zip.closeEntry();
                }
            }
            if (Files.size(temp)>MAX_BYTES) throw new IOException("Folder ZIP exceeds 2 GiB");
            try { Files.move(temp,target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ignored) { Files.move(temp,target.toPath(),StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }

    public static File stageInput(InputStream input, File cache) throws IOException {
        if (input==null) throw new IOException("Cannot open selected ZIP");
        File target=null;
        try (InputStream in=input) {
            Files.createDirectories(cache.toPath());target=File.createTempFile("project-folder-", ".zip",cache);
            try(OutputStream out=new FileOutputStream(target)){copy(in,out,new long[]{0},MAX_BYTES,null);}
            return target;
        } catch (IOException|RuntimeException e) { if(target!=null)target.delete(); throw e; }
    }

    public static final class Staged implements AutoCloseable {
        public final Manifest manifest;
        public final Map<String,File> projects=new LinkedHashMap<>(), icons=new LinkedHashMap<>();
        public boolean localLibraries;
        private final File directory;
        private Staged(Manifest manifest,File directory) { this.manifest=manifest;this.directory=directory; }
        @Override public void close() throws IOException { delete(directory); }
    }

    /** Validate and stage EVERY payload before the caller changes any local project or folder. */
    public static Staged read(File archive,File cache) throws IOException {
        if (!archive.isFile() || archive.length()>MAX_BYTES) throw new IOException("Invalid/oversized folder ZIP");
        Files.createDirectories(cache.toPath());
        File directory=Files.createTempDirectory(cache.toPath(),"project-folder-import-").toFile();
        try (ZipFile zip=new ZipFile(archive)) {
            Map<String,ZipEntry> entries=new LinkedHashMap<>(); long declared=0;
            Enumeration<? extends ZipEntry> all=zip.entries();
            while (all.hasMoreElements()) {
                ZipEntry e=all.nextElement();
                if (entries.size()>=MAX_FOLDERS+MAX_PROJECTS+1 || e.isDirectory() || entries.put(e.getName(),e)!=null
                        || e.getSize()<0 || e.getSize()>MAX_BYTES-declared) throw new IOException("Invalid/duplicate/oversized ZIP entry");
                declared+=e.getSize();
            }
            ZipEntry header=entries.get(MANIFEST);
            if (header==null || header.getSize()>4*1024*1024) throw new IOException("Select an exported project-folder ZIP");
            ByteArrayOutputStream metadata=new ByteArrayOutputStream();
            try (InputStream in=zip.getInputStream(header)) { checkedCopy(in,metadata,header,new long[]{0},4*1024*1024); }
            Manifest manifest;
            try (JsonReader reader=new JsonReader(new StringReader(metadata.toString(StandardCharsets.UTF_8.name())))) {
                reader.setLenient(false);
                var tree=readJson(reader,0);
                if (reader.peek()!=JsonToken.END_DOCUMENT || !tree.isJsonObject()
                        || !tree.getAsJsonObject().has("format") || !tree.getAsJsonObject().has("version")
                        || !tree.getAsJsonObject().has("folders") || !tree.getAsJsonObject().has("projects")
                        || !tree.getAsJsonObject().get("version").isJsonPrimitive()
                        || !tree.getAsJsonObject().getAsJsonPrimitive("version").isNumber()
                        || tree.getAsJsonObject().get("version").getAsBigDecimal().compareTo(java.math.BigDecimal.ONE)!=0)
                    throw new IOException("Invalid manifest envelope");
                manifest=JSON.fromJson(tree,Manifest.class);
            } catch (RuntimeException bad) { throw new IOException("Invalid folder manifest",bad); }
            if (!validate(manifest).equals(entries.keySet())) throw new IOException("Missing/unexpected archive entries");
            Staged staged=new Staged(manifest,directory);long[] actual={header.getSize()};
            for (Folder f:manifest.folders) if (f.icon!=null && !f.icon.isEmpty()) {
                ZipEntry e=entries.get(f.icon);File file=File.createTempFile("icon-", ".png",directory);
                if (e.getSize()>1024*1024) throw new IOException("Folder icon exceeds 1 MiB");
                try (InputStream in=zip.getInputStream(e); OutputStream out=new FileOutputStream(file)) { checkedCopy(in,out,e,actual,MAX_BYTES); }
                staged.icons.put(f.icon,file);
            }
            long[] expandedSwbs={0};
            for (Project p:manifest.projects) {
                ZipEntry e=entries.get(p.entry);File file=File.createTempFile("payload-", ".swb",directory);
                try (InputStream in=zip.getInputStream(e);OutputStream out=new FileOutputStream(file)) { checkedCopy(in,out,e,actual,MAX_BYTES); }
                var inspected=ExternalSwbFile.stage(new FileInputStream(file),directory,p.entry);
                verifySwb(inspected.file,expandedSwbs);
                Files.delete(file.toPath());staged.projects.put(p.entry,inspected.file);staged.localLibraries|=inspected.localLibraries;
            }
            return staged;
        } catch (IOException|RuntimeException bad) {
            try { delete(directory); } catch (IOException cleanup) { bad.addSuppressed(cleanup); }
            throw bad;
        }
    }
    private static JsonElement readJson(JsonReader reader,int depth)throws IOException {
        if(depth>16)throw new IOException("Manifest nesting is too deep");
        switch(reader.peek()) {
            case BEGIN_OBJECT: {
                JsonObject object=new JsonObject();reader.beginObject();
                while(reader.hasNext()){
                    String key=reader.nextName();if(object.has(key))throw new IOException("Duplicate manifest key");
                    object.add(key,readJson(reader,depth+1));
                }
                reader.endObject();return object;
            }
            case BEGIN_ARRAY: {
                JsonArray array=new JsonArray();reader.beginArray();
                while(reader.hasNext())array.add(readJson(reader,depth+1));reader.endArray();return array;
            }
            case STRING:return new JsonPrimitive(reader.nextString());
            case NUMBER:return new JsonPrimitive(new java.math.BigDecimal(reader.nextString()));
            case BOOLEAN:return new JsonPrimitive(reader.nextBoolean());
            case NULL:reader.nextNull();return JsonNull.INSTANCE;
            default:throw new IOException("Invalid manifest JSON");
        }
    }
    private static void verifySwb(File swb,long[] expanded)throws IOException {
        OutputStream discard=new OutputStream(){@Override public void write(int b){} @Override public void write(byte[] b,int o,int n){}};
        try(ZipFile zip=new ZipFile(swb)) {
            Enumeration<? extends ZipEntry> entries=zip.entries();
            while(entries.hasMoreElements()) {
                ZipEntry entry=entries.nextElement();
                if(entry.getSize()>MAX_BYTES-expanded[0])throw new IOException("Projects exceed 2 GiB expanded data in total");
                try(InputStream in=zip.getInputStream(entry)){checkedCopy(in,discard,entry,expanded,MAX_BYTES);}
            }
        }
    }
    public interface Restorer {
        /** Must allocate a fresh ID and clean up that ID itself if this call fails. */
        String restore(Project project,File swb) throws Exception;
        void rollback(String newId) throws Exception;
        /** Atomically publish new folders/mappings, or leave existing folder metadata unchanged. */
        void install(Manifest manifest,Map<String,String> restored,Map<String,File> icons) throws Exception;
    }
    public static int restore(Staged staged,Restorer backend) throws Exception {
        Map<String,String> restored=new LinkedHashMap<>();
        try {
            for (Project p:staged.manifest.projects) {
                String id=backend.restore(p,staged.projects.get(p.entry));
                if (id==null || id.isEmpty() || restored.containsValue(id)) throw new IOException("Restore did not allocate a unique project ID");
                restored.put(p.entry,id);
            }
            backend.install(staged.manifest,restored,staged.icons);
            return restored.size();
        } catch (Exception failed) {
            List<String> ids=new ArrayList<>(restored.values());Collections.reverse(ids);
            for (String id:ids) try { backend.rollback(id); } catch (Exception error) { failed.addSuppressed(error); }
            throw failed;
        }
    }
    private static void checkedCopy(InputStream in,OutputStream out,ZipEntry entry,long[] bytes,long limit) throws IOException {
        CRC32 crc=new CRC32();long count=copy(in,out,bytes,limit,crc);
        if (count!=entry.getSize() || crc.getValue()!=entry.getCrc()) throw new IOException("Corrupt ZIP payload: "+entry.getName());
    }
    private static long copy(InputStream in,OutputStream out,long[] bytes,long limit,CRC32 crc) throws IOException {
        byte[] buffer=new byte[65536];int n;long count=0;
        while ((n=in.read(buffer))!=-1) {
            if (n>limit-bytes[0]) throw new IOException("Folder ZIP exceeds its size limit");
            out.write(buffer,0,n);bytes[0]+=n;count+=n;if(crc!=null)crc.update(buffer,0,n);
        }
        return count;
    }
    public static void delete(File file) throws IOException {
        if (!file.exists()) return;
        if (Files.isSymbolicLink(file.toPath())) { Files.delete(file.toPath());return; }
        if (file.isDirectory()) {
            File[] children=file.listFiles();if(children==null)throw new IOException("Cannot list "+file);
            for(File child:children)delete(child);
        }
        Files.delete(file.toPath());
    }
}
