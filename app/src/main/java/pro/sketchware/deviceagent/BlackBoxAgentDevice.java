package pro.sketchware.deviceagent;

import android.content.Context;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.util.Base64;
import android.util.DisplayMetrics;

import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;

import pro.sketchware.blackbox.BlackBoxLogcat;
import pro.sketchware.blackbox.EmbeddedBlackBox;

/**
 * The project's app in the embedded BlackBox engine (on this phone, no permission needed): talks to the
 * {@link GuestInspector} running inside the app's process.
 */
public final class BlackBoxAgentDevice implements AgentDevice {

    private static final int MAX_NODES = 300;

    private final Context context;
    private final String packageName;
    private final File crashFile;
    @Nullable
    private String clearedLogcatCrash;
    /** Test behind the AI chat (the user went back to it): the app's screens are kept hidden. */
    private volatile boolean background;
    private volatile int backgroundEpoch;

    /**
     * The user went back to the AI chat during the test (true), or the test is over (false). In the background the app
     * keeps running hidden behind the chat and the AI keeps using it; screens it opens go back behind the chat.
     */
    public void setBackground(boolean background) {
        if (background) backgroundEpoch++;
        this.background = background;
        try {
            call("info"); // tell the app now (it hides its next screens)
        } catch (IOException ignored) {
        }
    }

    public boolean isBackground() {
        return background;
    }

    public BlackBoxAgentDevice(Context context, String packageName) {
        this.context = context.getApplicationContext();
        this.packageName = packageName;
        File files = EmbeddedBlackBox.hostFilesDir();
        crashFile = GuestInspector.crashFile(files != null ? files : this.context.getFilesDir(), packageName);
        try {
            BlackBoxLogcat.get(this.context).start();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public String label() {
        return "BlackBox (embedded emulator)";
    }

    @Override
    public String packageName() {
        return packageName;
    }

    // ------------------------------------------------------------------ inspector calls

    /** Thrown when the app's process doesn't run (closed, crashed, not started). */
    private static final class NotRunning extends IOException {
        NotRunning() {
            super("the app isn't running (it was closed or it crashed): run `sk-device launch`");
        }
    }

    private JSONObject call(JSONObject request, int timeoutMs) throws IOException {
        LocalSocket socket = new LocalSocket();
        try {
            try {
                socket.connect(new LocalSocketAddress(GuestInspector.socketName(packageName)));
            } catch (IOException e) {
                throw new NotRunning();
            }
            socket.setSoTimeout(timeoutMs);
            OutputStream out = socket.getOutputStream();
            out.write((request + "\n").getBytes(StandardCharsets.UTF_8));
            out.flush();
            BufferedReader in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            String line = in.readLine();
            if (line == null) throw new NotRunning();
            JSONObject reply = new JSONObject(line);
            if (!reply.optBoolean("ok")) throw new IOException(reply.optString("error", "failed"));
            return reply;
        } catch (JSONException e) {
            throw new IOException(e.getMessage());
        } finally {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }

    private JSONObject call(String cmd, Object... keyValues) throws IOException {
        try {
            JSONObject request = new JSONObject().put("cmd", cmd).put("bg", background).put("epoch", backgroundEpoch).put("agent", true);
            for (int i = 0; i + 1 < keyValues.length; i += 2) request.put((String) keyValues[i], keyValues[i + 1]);
            return call(request, 40_000);
        } catch (JSONException e) {
            throw new IOException(e.getMessage());
        }
    }

    /** Whether the app's activity is the one on screen (or tested hidden behind the AI chat). */
    private boolean resumed() {
        try {
            return call("info").optBoolean("ready");
        } catch (IOException e) {
            return false;
        }
    }

    // ------------------------------------------------------------------ AgentDevice

    @Override
    public int[] screenSize() throws IOException {
        try {
            JSONObject r = call("size");
            int w = r.optInt("width"), h = r.optInt("height");
            if (w > 0 && h > 0) return new int[]{w, h};
        } catch (IOException ignored) {
        }
        DisplayMetrics m = context.getResources().getDisplayMetrics();
        return new int[]{m.widthPixels, m.heightPixels};
    }

    @Override
    public UiTree ui() throws IOException {
        JSONObject reply;
        try {
            reply = call("ui");
        } catch (NotRunning e) {
            // after a crash: the crash is reported, the empty screen says it
            return new UiTree(new ArrayList<>(), "(" + packageName + " isn't running)", 0);
        }
        if (!reply.optBoolean("ready", reply.optBoolean("resumed"))) {
            return new UiTree(new ArrayList<>(), "another app (" + packageName + " is in the background)", 0);
        }
        UiTree tree = UiTree.parseUiAutomator(reply.optString("xml"), MAX_NODES);
        return new UiTree(new ArrayList<>(tree.nodes), packageName, tree.omitted);
    }

    @Nullable
    @Override
    public byte[] screenshot() throws IOException {
        String jpeg = call("screenshot").optString("jpeg");
        return jpeg.isEmpty() ? null : Base64.decode(jpeg, Base64.DEFAULT);
    }

    @Override
    public void tap(int x, int y) throws IOException {
        call("tap", "x", x, "y", y);
    }

    @Override
    public void longPress(int x, int y) throws IOException {
        call("longpress", "x", x, "y", y);
    }

    @Override
    public void swipe(int x1, int y1, int x2, int y2, int durationMs) throws IOException {
        call("swipe", "x1", x1, "y1", y1, "x2", x2, "y2", y2, "ms", durationMs);
    }

    @Override
    public void type(String text, boolean clear) throws IOException {
        call("type", "text", text, "clear", clear);
    }

    @Override
    public boolean canType(String text) {
        return true; // the text goes straight into the field: any language, any character
    }

    @Override
    public void key(String key) throws IOException {
        if (key.equals("home")) throw new IOException("there's no home key in BlackBox: use `key back` or `launch`");
        call("key", "key", key);
    }

    @Override
    public void launch() throws IOException {
        if (!EmbeddedBlackBox.initializeFromAnyThread()) throw new IOException("the BlackBox engine didn't start");
        EmbeddedBlackBox.stop(packageName);
        String error = EmbeddedBlackBox.launch(context, packageName);
        if (error != null) throw new IOException(error);
        // the app starts in its own process: wait for its screen
        long until = System.currentTimeMillis() + 15_000;
        while (System.currentTimeMillis() < until) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            if (resumed()) return;
        }
        if (!crashes().isEmpty()) return; // crashed while starting: the caller reports it
        throw new IOException("the app didn't come to the screen in 15 s. If Sketchware is in the background, Android may "
                + "block opening it: the user should open Sketchware (or the app from the BlackBox screen)");
    }

    @Override
    public String install(File apk) throws IOException {
        String error = EmbeddedBlackBox.install(context, apk);
        if (error != null) throw new IOException(error);
        launch();
        return "installed in BlackBox";
    }

    @Override
    public void clearCrashes() {
        //noinspection ResultOfMethodCallIgnored
        crashFile.delete();
        try {
            BlackBoxLogcat logcat = BlackBoxLogcat.get(context);
            clearedLogcatCrash = logcat.lastCrash();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public String crashes() throws IOException {
        if (crashFile.isFile()) {
            String text = new String(Files.readAllBytes(crashFile.toPath()), StandardCharsets.UTF_8).trim();
            if (!text.isEmpty()) return text;
        }
        // native crashes and others the inspector couldn't record: the engine's logcat
        try {
            BlackBoxLogcat logcat = BlackBoxLogcat.get(context);
            String crash = logcat.lastCrash();
            if (crash != null && !crash.isEmpty() && packageName.equals(logcat.lastCrashPackage())
                    && !crash.equals(clearedLogcatCrash)) {
                return crash.trim();
            }
        } catch (Throwable ignored) {
        }
        return "";
    }

    @Override
    public String logcat(int lines) {
        try {
            return BlackBoxLogcat.get(context).guestLines(lines);
        } catch (Throwable t) {
            return "";
        }
    }
}
