package pro.sketchware.refactor;

import com.google.gson.stream.JsonWriter;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import pro.sketchware.refactor.ProjectUsageIndex.*;

/** Versioned, local report; no parameter values, resource contents, network or source-project writes. */
public final class ProjectUsageReport {
    public static final long MAX_BYTES=64L*1024*1024;
    private ProjectUsageReport() { }
    public static Path export(ProjectUsageIndex index,String project,Path folder,BooleanSupplier cancelled)throws IOException {
        Files.createDirectories(folder);Path temp=Files.createTempFile(folder,".usage-report-",".tmp"),target=folder.resolve("project-usages-"+UUID.randomUUID()+".json");
        try {
            try(FileOutputStream out=new FileOutputStream(temp.toFile())){write(index,project,out,cancelled);out.getFD().sync();}
            check(cancelled);Files.move(temp,target);return target;
        }finally{Files.deleteIfExists(temp);}
    }
    /** Flushes but does not close the caller's stream. Failures never turn into a successful partial report. */
    public static void write(ProjectUsageIndex index,String project,OutputStream output,BooleanSupplier cancelled)throws IOException {
        OutputStream bounded=new FilterOutputStream(output){
            long written;
            private void reserve(int size)throws IOException{check(cancelled);if(size>MAX_BYTES-written)throw new IOException("Usage report exceeds the 64 MiB limit");written+=size;}
            @Override public void write(int b)throws IOException{reserve(1);out.write(b);}
            @Override public void write(byte[] b,int off,int len)throws IOException{reserve(len);out.write(b,off,len);}
        };
        JsonWriter json=new JsonWriter(new BufferedWriter(new OutputStreamWriter(bounded,StandardCharsets.UTF_8)));json.setIndent("  ");
        json.beginObject();json.name("format").value("sketchware-project-usages");json.name("version").value(1);
        json.name("projectId").value(project);json.name("createdAt").value(System.currentTimeMillis());json.name("snapshotAt").value(index.capturedAt);json.name("source").value("open-project-model");
        json.name("limitations").beginArray()
                .value("Snapshot of open Java/Kotlin Sketchware screens and Custom Views; refresh after edits.")
                .value("Text evidence may be a comment, string, local variable or unrelated name; it is not a resolved reference.")
                .value("No arbitrary custom menu semantics, custom block bodies, external source files, reflection or dynamic references are resolved.")
                .value("An empty result is not proof that a declaration is unused. No automatic rename or deletion is authorized.")
                .value("Contains symbol names, locations and block specs; omits parameter values and resource contents.").endArray();
        json.name("screens").value(index.screenCount);json.name("blocks").value(index.blockCount);json.name("references").value(index.referenceCount);
        json.name("symbols").beginArray();
        for(Symbol s:index.symbols()){
            check(cancelled);json.beginObject();json.name("key").value(s.key);json.name("screen").value(s.screen);json.name("kind").value(s.kind.name());json.name("name").value(s.name);
            if(s.kind==Kind.MORE_BLOCK)json.name("definitionEventKey").value(s.definitionEventKey);
            json.name("references").beginArray();for(Reference r:index.references(s))reference(json,r);json.endArray();json.endObject();
        }
        json.endArray();json.name("calls").beginArray();
        for(Call call:index.calls()){
            check(cancelled);json.beginObject();json.name("from").value(call.from);json.name("to").value(call.to);json.name("calleeKey").value(call.calleeKey);
            json.name("site");reference(json,call.site);json.endObject();
        }
        json.endArray();json.endObject();json.flush();check(cancelled);
    }
    private static void reference(JsonWriter json,Reference r)throws IOException {
        json.beginObject();json.name("screen").value(r.screen);json.name("eventKey").value(r.eventKey);json.name("target").value(r.target);json.name("event").value(r.event);
        json.name("blockId").value(r.blockId);json.name("navigable").value(r.navigable);json.name("evidence").value(r.evidence.name());json.name("blockSpec").value(r.snippet);json.endObject();
    }
    private static void check(BooleanSupplier cancelled){if(Thread.currentThread().isInterrupted()||cancelled.getAsBoolean())throw new CancellationException();}
}
