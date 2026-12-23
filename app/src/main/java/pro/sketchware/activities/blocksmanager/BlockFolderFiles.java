package pro.sketchware.activities.blocksmanager;

import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Stages every file before changing any destination; restores originals on a reported write failure. */
public final class BlockFolderFiles {
    private BlockFolderFiles() {}
    interface Replace { void move(Path stage,Path target) throws IOException; }
    public static void commit(LinkedHashMap<File,String> files)throws IOException {
        commit(files,(stage,target)->Files.move(stage,target,StandardCopyOption.REPLACE_EXISTING));
    }
    static void commit(LinkedHashMap<File,String> files,Replace replace)throws IOException {
        LinkedHashMap<Path,byte[]> originals=new LinkedHashMap<>();
        LinkedHashMap<Path,Path> stages=new LinkedHashMap<>();
        List<Path> attempted=new ArrayList<>();
        try {
            for(var entry:files.entrySet()) {
                Path path=entry.getKey().getCanonicalFile().toPath();
                if(originals.containsKey(path))throw new IOException("Folder import destinations overlap");
                Path parent=path.getParent();if(parent==null)throw new IOException("Missing destination parent");Files.createDirectories(parent);
                originals.put(path,Files.exists(path)?Files.readAllBytes(path):null);
                Path stage=Files.createTempFile(parent,".block-folder-",".tmp");stages.put(path,stage);
                write(stage,entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            for(var entry:stages.entrySet()){attempted.add(entry.getKey());replace.move(entry.getValue(),entry.getKey());}
        } catch(IOException | RuntimeException failure) {
            Collections.reverse(attempted);
            for(Path target:attempted) {
                Path recovery=null;
                try {
                    byte[] old=originals.get(target);
                    if(old==null)Files.deleteIfExists(target);
                    else {
                        recovery=Files.createTempFile(target.getParent(),".block-folder-recovery-",".bak");write(recovery,old);
                        Files.move(recovery,target,StandardCopyOption.REPLACE_EXISTING);
                    }
                } catch(Exception rollback) {failure.addSuppressed(new IOException("Recovery copy: "+recovery,rollback));}
            }
            throw new IOException("Folder import failed; originals were restored where possible. "+failure.getMessage(),failure);
        } finally {
            for(Path stage:stages.values())try{Files.deleteIfExists(stage);}catch(IOException ignored){}
        }
    }
    private static void write(Path path,byte[] bytes)throws IOException {
        try(FileOutputStream out=new FileOutputStream(path.toFile())){out.write(bytes);out.getFD().sync();}
    }
}
