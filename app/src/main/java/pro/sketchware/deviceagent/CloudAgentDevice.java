package pro.sketchware.deviceagent;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.activities.github.CloudDevice;
import pro.sketchware.activities.github.CloudEmulator;

/** The cloud emulator (GitHub Actions) through the device tools of its screen server (adb behind the session password). */
public final class CloudAgentDevice implements AgentDevice {

    private final CloudDevice device;
    private final String packageName;
    @Nullable
    private int[] size;

    public CloudAgentDevice(CloudEmulator.Session session, String packageName) {
        this.device = new CloudDevice(session);
        this.packageName = packageName;
    }

    public CloudDevice cloud() {
        return device;
    }

    @Override
    public String label() {
        int api = device.session().api;
        return "Cloud emulator" + (api > 0 ? " (Android API " + api + ")" : "");
    }

    @Override
    public String packageName() {
        return packageName;
    }

    @Override
    public int[] screenSize() throws IOException {
        if (size != null) return size;
        String out = device.shell("wm size").output;
        Matcher m = Pattern.compile("(\\d+)x(\\d+)").matcher(out.contains("Override") ? out.substring(out.indexOf("Override")) : out);
        size = m.find() ? new int[]{Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2))} : new int[]{1080, 1920};
        return size;
    }

    @Override
    public UiTree ui() throws IOException {
        IOException last = null;
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                String xml = new String(device.getBytes("/ui", null, 60), StandardCharsets.UTF_8);
                return UiTree.parseUiAutomator(xml, 80);
            } catch (CloudDevice.OldSessionException e) {
                throw e;
            } catch (IOException e) {
                // uiautomator can't dump while the screen animates: try once more
                last = e;
                sleep(800);
            }
        }
        throw last;
    }

    @Nullable
    @Override
    public byte[] screenshot() throws IOException {
        return device.getBytes("/screenshot", null, 60);
    }

    @Override
    public void tap(int x, int y) throws IOException {
        device.shell("input tap " + x + " " + y);
    }

    @Override
    public void longPress(int x, int y) throws IOException {
        device.shell("input swipe " + x + " " + y + " " + x + " " + y + " 900");
    }

    @Override
    public void swipe(int x1, int y1, int x2, int y2, int durationMs) throws IOException {
        device.shell("input swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + Math.max(50, durationMs));
    }

    @Override
    public void type(String text, boolean clear) throws IOException {
        if (clear) {
            StringBuilder del = new StringBuilder();
            for (int i = 0; i < 60; i++) del.append(i == 0 ? "" : " ").append("67");
            device.shell("input keyevent KEYCODE_MOVE_END; input keyevent " + del);
        }
        String t = text.replace("%", "");
        if (!t.isEmpty()) device.shell("input text " + CloudDevice.q(t.replace(" ", "%s")));
    }

    @Override
    public boolean canType(String text) {
        // "input text" only types ASCII (and no %)
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c < 0x20 || c > 0x7E || c == '%') return false;
        }
        return true;
    }

    @Override
    public void key(String key) throws IOException {
        int code = switch (key) {
            case "enter" -> 66;
            case "tab" -> 61;
            case "delete" -> 67;
            default -> 4;
        };
        device.shell("input keyevent " + code);
    }

    @Override
    public void launch() throws IOException {
        device.shell("am force-stop " + packageName + "; monkey -p " + packageName
                + " -c android.intent.category.LAUNCHER 1 > /dev/null 2>&1");
    }

    @Override
    public String install(File apk) throws IOException {
        JSONObject result = device.postFile("/install", Collections.singletonMap("pkg", packageName), apk, 400);
        String out = result.optString("output").trim();
        if (!result.optBoolean("ok")) throw new IOException(out.isEmpty() ? "install failed" : out);
        String[] lines = out.split("\n");
        return lines.length == 0 ? "Success" : lines[lines.length - 1].trim();
    }

    @Override
    public void clearCrashes() throws IOException {
        device.adb(30, "logcat", "-b", "crash", "-c");
    }

    @Override
    public String crashes() throws IOException {
        return device.getJson("/crash", Collections.singletonMap("pkg", packageName), 30).optString("text").trim();
    }

    @Override
    public String logcat(int lines) throws IOException {
        JSONArray array = device.getJson("/logcat", Collections.singletonMap("pkg", packageName), 30).optJSONArray("lines");
        if (array == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = Math.max(0, array.length() - lines); i < array.length(); i++) sb.append(array.optString(i)).append('\n');
        return sb.toString();
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
