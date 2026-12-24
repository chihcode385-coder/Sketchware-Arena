package pro.sketchware.importer;

import a.a.a.eC;
import a.a.a.oB;
import a.a.a.wq;
import java.io.*;
import java.nio.file.*;
import java.util.*;

/** Source update must NEVER call eC.j()/k(): those also overwrite Designer data and discard its recovery copy. */
final class LogicOnlyProjectSave {
    private final File main, recovery;
    private final Map<File, byte[]> before = new LinkedHashMap<>();
    private final Set<File> touched = new LinkedHashSet<>();
    private byte[] installed;

    LogicOnlyProjectSave(String sc) throws IOException {
        main = new File(wq.b(sc), "logic"); recovery = new File(wq.a(sc), "logic");
        for (File f : new File[]{main, recovery, new File(wq.b(sc), "view"), new File(wq.a(sc), "view"),
                new File(wq.b(sc), "view_root"), new File(wq.b(sc), "file"), new File(wq.a(sc), "file")}) {
            if (f.exists() && !f.isFile()) throw new IOException("Invalid project data path: " + f);
            before.put(f, f.isFile() ? Files.readAllBytes(f.toPath()) : null);
        }
    }
    void verify() throws IOException {
        for (var item : before.entrySet()) {
            byte[] now = item.getKey().isFile() ? Files.readAllBytes(item.getKey().toPath()) : null;
            if (!Arrays.equals(item.getValue(), now)) throw new IOException("Project data changed after preview: " + item.getKey().getName() + ". Preview again; nothing was changed.");
        }
    }
    void backup(File destination) throws IOException {
        int n = 0;List<Object> manifest=new ArrayList<>();
        File directory=new File(destination,"original-project-data");
        for (var item : before.entrySet()) {
            String name=n++ + "-" + item.getKey().getName();
            manifest.add(Map.of("original",item.getKey().getAbsolutePath(),"backup",name,"existed",item.getValue()!=null));
            if(item.getValue()!=null)atomic(new File(directory,name),item.getValue());
        }
        atomic(new File(directory,"index.json"),ImportReviewModel.JSON.toJson(manifest).getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    void save(eC model) throws IOException {
        Files.createDirectories(main.getParentFile().toPath());
        Path stage = Files.createTempFile(main.getParentFile().toPath(), "import-logic-", ".tmp");
        try {
            // Use the existing project persistence API/codec unchanged; verify its complete read-back before replacement.
            Files.delete(stage); model.m(stage.toString());
            if (!Files.isRegularFile(stage) || Files.size(stage) == 0) throw new IOException("Could not stage project Logic");
            eC loaded = read(model.a, stage.toFile());
            if (!ImportReviewModel.logicState(model).equals(ImportReviewModel.logicState(loaded)))
                throw new IOException("Complete Logic save verification failed; project data was not replaced");
            byte[] bytes = Files.readAllBytes(stage);
            verify(); installed=bytes;
            touched.add(main); atomic(main, bytes);
            touched.add(recovery); atomic(recovery, bytes);
        } finally { Files.deleteIfExists(stage); }
    }
    void restore() throws IOException {
        IOException error = null;
        for (File f : touched) try {
            byte[] current=f.isFile()?Files.readAllBytes(f.toPath()):null;
            if (!Arrays.equals(current, installed) && !Arrays.equals(current, before.get(f)))
                throw new IOException("Project Logic changed during rollback; kept newer data: " + f);
            byte[] bytes = before.get(f);
            if (bytes == null) Files.deleteIfExists(f.toPath()); else atomic(f, bytes);
        } catch (IOException failed) { if (error == null) error = failed; else error.addSuppressed(failed); }
        if (error != null) throw error;
    }
    static eC read(String sc, File file) throws IOException {
        try {
            String text = new oB().a(Files.readAllBytes(file.toPath()));
            if (text == null) throw new IOException("Unreadable project Logic: " + file);
            eC model = new eC(sc);
            model.a(new BufferedReader(new StringReader(text)));
            StringBuffer roundTrip=new StringBuffer();model.a(roundTrip);
            if(!sections(text).equals(sections(roundTrip.toString())))throw new IOException("Unrecognized or incomplete Logic sections");
            return model;
        } catch (Exception bad) { throw new IOException("Project Logic could not be read completely; no update was applied: " + file, bad); }
    }
    private static Set<String> sections(String text) throws IOException {
        Set<String> headers=new LinkedHashSet<>(),nonempty=new TreeSet<>();String header=null;
        for(String line:text.split("\\R")){
            if(line.isEmpty())continue;
            if(line.charAt(0)=='@'){
                header=line.substring(1);
                if(!headers.add(header))throw new IOException("Duplicate Logic section");
            }else{
                if(header==null)throw new IOException("Logic content outside a section");
                nonempty.add(header);
            }
        }
        return nonempty;
    }
    private static void atomic(File target, byte[] bytes) throws IOException {
        Files.createDirectories(target.getParentFile().toPath());
        Path temp = Files.createTempFile(target.getParentFile().toPath(), "import-data-", ".tmp");
        try {
            Files.write(temp, bytes);
            try { Files.move(temp, target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); }
            catch (AtomicMoveNotSupportedException ignored) { Files.move(temp, target.toPath(), StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }
}
