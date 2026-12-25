package pro.sketchware.activities.github;

import android.content.SharedPreferences;
import android.os.Handler;
import org.json.JSONObject;
import java.io.*;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import okhttp3.*;
import okio.Buffer;

/** Real codec/client/model tests with scripted HTTP, no GitHub account or Android device. */
public class GitHubFileEditorTest {
    static int checks;
    interface Throwing { void run() throws Exception; }
    static void check(boolean b, String why) { checks++; if (!b) throw new AssertionError(why); }
    static void reject(Throwing code, boolean large) throws Exception {
        try { code.run(); throw new AssertionError("Expected rejection"); }
        catch (GitHubTextFile.UnsupportedFileException e) { check(e.tooLarge == large, "rejection type"); }
    }
    static class Reply {
        final int status; final String body; final java.util.function.Consumer<Request> inspect;
        Reply(int status, String body, java.util.function.Consumer<Request> inspect) { this.status=status; this.body=body; this.inspect=inspect; }
    }
    static final Queue<Reply> replies = new ConcurrentLinkedQueue<>();
    static volatile CountDownLatch hold;
    static int requests;
    static GitHubClient client() throws Exception {
        Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
        Field uf = unsafeClass.getDeclaredField("theUnsafe"); uf.setAccessible(true);
        GitHubClient client = (GitHubClient) unsafeClass.getMethod("allocateInstance", Class.class).invoke(uf.get(null), GitHubClient.class);
        SharedPreferences prefs = (SharedPreferences) Proxy.newProxyInstance(GitHubFileEditorTest.class.getClassLoader(), new Class[]{SharedPreferences.class},
                (proxy, method, args) -> method.getName().equals("getString") ? null : null);
        Field pf=GitHubClient.class.getDeclaredField("prefs"); pf.setAccessible(true); pf.set(client,prefs);
        OkHttpClient http = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests++;
            Reply reply=replies.poll();
            if(reply == null) throw new AssertionError("Unexpected network request: "+chain.request().url());
            CountDownLatch latch=hold;
            if(latch != null) try { if(!latch.await(10,TimeUnit.SECONDS)) throw new AssertionError("Held request timed out"); }
            catch(InterruptedException e) { throw new IOException(e); }
            if(reply.inspect != null) reply.inspect.accept(chain.request());
            if(reply.status == 0) throw new IOException("offline");
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(reply.status).message("scripted").body(ResponseBody.create(reply.body,MediaType.parse("application/json"))).build();
        }).build();
        Field hf=GitHubClient.class.getDeclaredField("http"); hf.setAccessible(true); hf.set(client,http);
        return client;
    }
    static void reply(int status,String body) { replies.add(new Reply(status,body,null)); }
    static String metadata(String sha,int size) throws Exception { return new JSONObject().put("type","file").put("sha",sha).put("size",size).toString(); }
    static void load(String sha, String text) throws Exception {
        byte[] b=text.getBytes(StandardCharsets.UTF_8);
        replies.add(new Reply(200,metadata(sha,b.length),r->{
            check(r.method().equals("GET"),"load method");
            check(r.url().encodedPath().endsWith("/contents/folder/a%20%23.txt"),"path encoding");
            check("feature/topic".equals(r.url().queryParameter("ref")),"branch ref");
        }));
        replies.add(new Reply(200,new JSONObject().put("size",b.length).put("encoding","base64")
                .put("content",java.util.Base64.getEncoder().encodeToString(b)).toString(),r -> check(r.url().encodedPath().endsWith("/git/blobs/"+sha),"pinned blob")));
    }
    static void saved(String expected,String next,String text) throws Exception {
        replies.add(new Reply(200,new JSONObject().put("content",new JSONObject().put("sha",next)).toString(),r->{
            try {
                check("PUT".equals(r.method()),"save uses guarded contents update");
                check(r.url().encodedPath().endsWith("/contents/folder/a%20%23.txt"),"save encoded path");
                Buffer b=new Buffer(); r.body().writeTo(b); JSONObject json=new JSONObject(b.readUtf8());
                check(expected.equals(json.getString("sha")),"expected version SHA");
                check("feature/topic".equals(json.getString("branch")),"save exact branch");
                check("test commit".equals(json.getString("message")),"commit message");
                check(text.equals(GitHubTextFile.decode(java.util.Base64.getDecoder().decode(json.getString("content")))),"uploaded UTF-8 bytes");
            } catch(Exception e) { throw new AssertionError(e); }
        }));
    }
    public static void main(String[] args) throws Exception {
        for(String text: new String[]{"", "hello", "العربية 😀", "\uFEFFbom\r\nline\r\n", "a\rb\n\t", "last line\n"}) {
            check(GitHubTextFile.decode(GitHubTextFile.encode(text)).equals(text),"lossless text");
        }
        for(int c=0;c<32;c++) if(c!=9 && c!=10 && c!=13) { final int v=c; reject(()->GitHubTextFile.decode(new byte[]{65,(byte)v}),false); }
        reject(()->GitHubTextFile.decode(new byte[]{(byte)0xC0,(byte)0xAF}),false);
        reject(()->GitHubTextFile.decode(new byte[]{(byte)0xFF,(byte)0xFE}),false);
        reject(()->GitHubTextFile.encode("bad\uD800"),false);
        reject(()->GitHubTextFile.encode("\0"),false);
        reject(()->GitHubTextFile.decode(new byte[GitHubTextFile.MAX_BYTES+1]),true);
        check(GitHubTextFile.encode("x".repeat(GitHubTextFile.MAX_BYTES)).length==GitHubTextFile.MAX_BYTES,"exact limit");
        reject(()->GitHubTextFile.encode("x".repeat(GitHubTextFile.MAX_BYTES+1)),true);
        reject(()->GitHubTextFile.encode("ا".repeat(GitHubTextFile.MAX_BYTES/2+1)),true);
        reject(()->GitHubTextFile.checkSize(-1),true);
        check(GitHubTextFile.readBounded(new ByteArrayInputStream(new byte[10000]),10000).length==10000,"bounded exact");
        reject(()->GitHubTextFile.readBounded(new ByteArrayInputStream(new byte[10001]),10000),true);
        GitHubClient c=client();
        load("one","original\r\n");
        GitHubClient.EditorFile f=c.loadEditorFile("owner/repo","folder/a #.txt","feature/topic");
        check("one".equals(f.sha) && "original\r\n".equals(f.text),"download original version");
        saved("one","two","edited العربية\r\n");
        check("two".equals(c.saveEditorFile("owner/repo","folder/a #.txt","feature/topic","one","edited العربية\r\n","test commit")),"new SHA");
        int before=requests;
        try { c.saveEditorFile("o/r","f","main","", "text","message"); throw new AssertionError(); }
        catch(IOException expected) { check(requests==before,"missing SHA blocks write"); }
        reply(200,"{\"type\":\"symlink\"}"); reject(()->c.loadEditorFile("o/r","f","b"),false);
        reply(200,"{\"type\":\"file\",\"submodule_git_url\":\"git\"}"); reject(()->c.loadEditorFile("o/r","f","b"),false);
        reply(200,metadata("large",GitHubTextFile.MAX_BYTES+1)); reject(()->c.loadEditorFile("o/r","f","b"),true);
        reply(200,"x".repeat(2*1024*1024+1)); reject(()->c.loadEditorFile("o/r","f","b"),true);
        reply(200,metadata("invalid",1)); reply(200,"{\"size\":1,\"encoding\":\"utf-8\"}"); reject(()->c.loadEditorFile("o/r","f","b"),false);
        GitHubFileEditorModel m=new GitHubFileEditorModel();
        load("base","start"); m.init(c,"owner/repo","feature/topic","folder/a #.txt",false);
        check(m.busy && !m.loaded,"loading guard"); Handler.drainOne(); check(m.loaded && !m.dirty(),"loaded clean");
        before=requests; m.save(c,"ignored"); check(requests==before,"no-op not uploaded");
        m.init(c,"ignored","ignored","ignored",true); check(m.path.equals("folder/a #.txt") && !m.readOnly,"recreation keeps session");
        m.draft="draft";
        for(int status: new int[]{409,422,403,401,0}) {
            reply(status,"{\"message\":\"rejected\"}"); m.save(c,"test commit"); Handler.drainOne();
            check(m.dirty() && m.original.equals("start") && m.sha.equals("base") && m.draft.equals("draft") && m.saves==0 && m.error!=null,"failed save retains draft/version "+status);
        }
        saved("base","saved1","draft"); hold=new CountDownLatch(1); m.save(c,"test commit"); m.save(c,"duplicate");
        check(m.busy,"busy during save"); hold.countDown(); Handler.drainOne(); hold=null;
        check(!m.busy && !m.dirty() && m.saves==1 && m.sha.equals("saved1") && m.error==null,"confirmed save updates baseline");
        m.draft="second"; saved("saved1","saved2","second"); m.save(c,"test commit"); Handler.drainOne();
        check(m.saves==2 && !m.dirty(),"repeat save uses new SHA");
        m.draft="unsaved"; reply(0,""); m.reload(c); Handler.drainOne();
        check(m.dirty() && m.draft.equals("unsaved") && m.original.equals("second"),"failed reload retains draft");
        load("remote","fresh"); m.reload(c); Handler.drainOne();
        check(!m.dirty() && m.draft.equals("fresh") && m.sha.equals("remote"),"reload gets latest version");
        GitHubFileEditorModel ro=new GitHubFileEditorModel(); load("readonly","read");
        ro.init(c,"owner/repo","feature/topic","folder/a #.txt",true); Handler.drainOne(); ro.draft="attempt";
        before=requests; ro.save(c,"test commit"); check(requests==before && ro.saves==0,"read-only model never writes");
        check(replies.isEmpty(),"all scripted HTTP consumed, no duplicate save");
        System.out.println("GitHubFileEditorTest: "+checks+" checks PASS (real codec/client/model; scripted HTTP, not live GitHub/device)");
    }
}
