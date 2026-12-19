package pro.sketchware.activities.github;

import android.net.Uri;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Talks to the device tools of a running cloud emulator (cloud-screen.py, behind the session's password):
 * adb commands, logcat, performance, files, app data (SQL), clipboard, screenshots and screen recordings.
 * All calls block: use a background thread.
 */
public final class CloudDevice {

    /** The session was started by an older version of the workflow (no device tools). */
    public static final class OldSessionException extends IOException {
        OldSessionException() {
            super("This cloud emulator was started by an older version and has no device tools. Start a new one.");
        }
    }

    public static final class Result {
        public final int code;
        public final String output;

        Result(int code, String output) {
            this.code = code;
            this.output = output;
        }

        public boolean ok() {
            return code == 0;
        }
    }

    private final CloudEmulator.Session session;

    public CloudDevice(CloudEmulator.Session session) {
        this.session = session;
    }

    public CloudEmulator.Session session() {
        return session;
    }

    /** Single-quotes a value for the device shell. */
    public static String q(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    // ------------------------------------------------------------------ adb

    /** {@code adb <args>} on the runner, e.g. {@code adb("shell", "wm size reset")} or {@code adb("emu", "geo", "fix", …)}. */
    public Result adb(int timeoutSeconds, String... args) throws IOException {
        try {
            JSONArray array = new JSONArray();
            for (String a : args) array.put(a);
            JSONObject body = new JSONObject().put("args", array).put("timeout", timeoutSeconds);
            JSONObject result = new JSONObject(new String(request("POST", "/adb", null,
                    body.toString().getBytes(StandardCharsets.UTF_8), "application/json", timeoutSeconds + 30), StandardCharsets.UTF_8));
            return new Result(result.optInt("code", -1), result.optString("output"));
        } catch (org.json.JSONException e) {
            throw new IOException(e.getMessage(), e);
        }
    }

    public Result shell(String command) throws IOException {
        return adb(90, "shell", command);
    }

    // ------------------------------------------------------------------ JSON endpoints

    public JSONObject getJson(String path, @Nullable Map<String, String> query, int timeoutSeconds) throws IOException {
        try {
            return new JSONObject(new String(request("GET", path, query, null, null, timeoutSeconds), StandardCharsets.UTF_8));
        } catch (org.json.JSONException e) {
            throw new IOException("Unexpected answer from the emulator", e);
        }
    }

    public JSONObject postJson(String path, JSONObject body, int timeoutSeconds) throws IOException {
        try {
            return new JSONObject(new String(request("POST", path, null, body.toString().getBytes(StandardCharsets.UTF_8),
                    "application/json", timeoutSeconds), StandardCharsets.UTF_8));
        } catch (org.json.JSONException e) {
            throw new IOException("Unexpected answer from the emulator", e);
        }
    }

    public byte[] getBytes(String path, @Nullable Map<String, String> query, int timeoutSeconds) throws IOException {
        return failOnError(request("GET", path, query, null, null, timeoutSeconds));
    }

    public byte[] postBytes(String path, @Nullable Map<String, String> query, byte[] body, int timeoutSeconds) throws IOException {
        return failOnError(request("POST", path, query, body, "application/octet-stream", timeoutSeconds));
    }

    /** POST with a file as the body (streamed, e.g. an APK for /install). */
    public JSONObject postFile(String path, @Nullable Map<String, String> query, java.io.File file, int timeoutSeconds) throws IOException {
        if (session.url == null) throw new IOException("The emulator isn't online yet");
        StringBuilder url = new StringBuilder(session.url.replaceAll("/+$", "")).append(path)
                .append("?k=").append(Uri.encode(session.password));
        if (query != null) {
            for (Map.Entry<String, String> e : query.entrySet()) {
                url.append('&').append(Uri.encode(e.getKey())).append('=').append(Uri.encode(e.getValue() == null ? "" : e.getValue()));
            }
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(url.toString()).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(30_000);
            connection.setReadTimeout(Math.max(20, timeoutSeconds) * 1000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/octet-stream");
            connection.setFixedLengthStreamingMode(file.length());
            try (InputStream in = new java.io.FileInputStream(file); OutputStream out = connection.getOutputStream()) {
                byte[] buffer = new byte[1 << 16];
                int n;
                while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            }
            int code = connection.getResponseCode();
            if (code == 404 || code == 405) throw new OldSessionException();
            InputStream in = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
            try {
                return new JSONObject(text);
            } catch (org.json.JSONException e) {
                throw new IOException("HTTP " + code + ": " + (text.length() > 300 ? text.substring(0, 300) : text));
            }
        } finally {
            connection.disconnect();
        }
    }

    /** The server answers errors as {"ok": false, "error": …} with status 200, also for binary endpoints. */
    private static byte[] failOnError(byte[] data) throws IOException {
        if (data.length > 0 && data.length < 100_000 && data[0] == '{') {
            try {
                JSONObject json = new JSONObject(new String(data, StandardCharsets.UTF_8));
                if (json.has("ok") && !json.optBoolean("ok")) {
                    String error = json.optString("error", json.optString("output"));
                    throw new IOException(error.isEmpty() ? "failed" : error);
                }
            } catch (org.json.JSONException ignored) {
            }
        }
        return data;
    }

    // ------------------------------------------------------------------ HTTP

    private byte[] request(String method, String path, @Nullable Map<String, String> query, @Nullable byte[] body,
                           @Nullable String contentType, int timeoutSeconds) throws IOException {
        if (session.url == null) throw new IOException("The emulator isn't online yet");
        StringBuilder url = new StringBuilder(session.url.replaceAll("/+$", "")).append(path)
                .append("?k=").append(Uri.encode(session.password));
        if (query != null) {
            for (Map.Entry<String, String> e : query.entrySet()) {
                url.append('&').append(Uri.encode(e.getKey())).append('=').append(Uri.encode(e.getValue() == null ? "" : e.getValue()));
            }
        }
        HttpURLConnection connection = (HttpURLConnection) new URL(url.toString()).openConnection();
        try {
            connection.setRequestMethod(method);
            connection.setConnectTimeout(30_000);
            connection.setReadTimeout(Math.max(20, timeoutSeconds) * 1000);
            if ("POST".equals(method)) {
                connection.setDoOutput(true);
                if (contentType != null) connection.setRequestProperty("Content-Type", contentType);
                byte[] data = body == null ? new byte[0] : body;
                connection.setFixedLengthStreamingMode(data.length);
                try (OutputStream out = connection.getOutputStream()) {
                    out.write(data);
                }
            }
            int code = connection.getResponseCode();
            if (code == 404 && !"/pull".equals(path)) throw new OldSessionException();
            if (code == 405) throw new OldSessionException();
            InputStream in = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            byte[] data = in == null ? new byte[0] : readAll(in);
            if (code >= 400) {
                String text = new String(data, StandardCharsets.UTF_8);
                try {
                    String error = new JSONObject(text).optString("error");
                    if (!error.isEmpty()) throw new IOException(error);
                } catch (org.json.JSONException ignored) {
                }
                throw new IOException("HTTP " + code + ": " + (text.length() > 300 ? text.substring(0, 300) : text));
            }
            return data;
        } finally {
            connection.disconnect();
        }
    }

    static byte[] readAll(InputStream input) throws IOException {
        try (InputStream in = input) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[1 << 16];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toByteArray();
        }
    }
}
