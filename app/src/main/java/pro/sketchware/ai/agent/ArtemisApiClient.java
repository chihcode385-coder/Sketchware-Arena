package pro.sketchware.ai.agent;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/** Minimal client for ARTEMIS's documented JSON daemon API. Never attempts to run ADB on the phone. */
public final class ArtemisApiClient {
    private final String baseUrl;
    private final String token;
    private final String deviceSerial;
    private final String profile;

    public ArtemisApiClient(Context context) {
        this(ArtemisConfig.endpoint(context), ArtemisConfig.token(context), ArtemisConfig.device(context), ArtemisConfig.profile(context));
    }

    public ArtemisApiClient(String endpoint, String bearerToken, String serial, String selectedProfile) {
        baseUrl = endpoint == null ? "" : endpoint.trim().replaceAll("/+$", "");
        token = bearerToken == null ? "" : bearerToken.trim();
        deviceSerial = serial == null ? "" : serial.trim();
        profile = "pro".equalsIgnoreCase(selectedProfile) ? "pro" : "flash";
    }

    public JSONObject health() throws Exception {
        return request("GET", "/api/status", null);
    }

    /** Queues a natural-language test on the device connected to the configured Artemis host. */
    public JSONObject submit(String goal, String packageName, String hostApkPath) throws Exception {
        if (goal == null || goal.trim().isEmpty()) throw new IllegalArgumentException("Test goal is empty");
        String taskId = UUID.randomUUID().toString();
        JSONObject payload = new JSONObject();
        payload.put("goal", goal.trim());
        payload.put("profile", profile);
        payload.put("session_id", taskId);
        payload.put("ingress", "sketchware_arena");
        if (!deviceSerial.isEmpty()) payload.put("device_serial", deviceSerial);
        if (packageName != null && !packageName.trim().isEmpty()) payload.put("locked_app_package", packageName.trim());
        if (hostApkPath != null && !hostApkPath.trim().isEmpty()) payload.put("app_path", hostApkPath.trim());
        JSONObject response = request("POST", "/api/run", payload);
        String status = response.optString("status", "");
        if ("rejected".equalsIgnoreCase(status)) {
            throw new IllegalStateException(response.optString("error", "ARTEMIS rejected the test"));
        }
        JSONArray tasks = response.optJSONArray("tasks");
        if (tasks == null || tasks.length() == 0) throw new IllegalStateException("ARTEMIS returned no task ID");
        JSONObject task = tasks.optJSONObject(0);
        if (task == null) throw new IllegalStateException("ARTEMIS returned an invalid task response");
        task.put("session_id", task.optString("session_id", taskId));
        task.put("admission_status", status);
        return task;
    }

    public JSONObject getTask(String sessionId) throws Exception {
        return request("GET", "/api/sessions/" + java.net.URLEncoder.encode(sessionId, "UTF-8").replace("+", "%20"), null);
    }

    private JSONObject request(String method, String path, JSONObject body) throws Exception {
        if (baseUrl.isEmpty()) throw new IllegalStateException("Configure the ARTEMIS server URL in AI Agent settings first.");
        URL url = new URL(baseUrl + path);
        String protocol = url.getProtocol();
        if (!("http".equalsIgnoreCase(protocol) || "https".equalsIgnoreCase(protocol))) {
            throw new IllegalArgumentException("ARTEMIS URL must use HTTP or HTTPS");
        }
        if (!token.isEmpty() && !"https".equalsIgnoreCase(protocol)) {
            throw new IllegalArgumentException("Use HTTPS when a bearer token is configured; credentials must not be sent over plain HTTP.");
        }
        if (url.getUserInfo() != null || url.getQuery() != null || url.getRef() != null) {
            throw new IllegalArgumentException("Put credentials in the token field, not in the ARTEMIS URL.");
        }
        HttpURLConnection connection = (HttpURLConnection) url.openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(12000);
        connection.setReadTimeout(20000);
        connection.setRequestProperty("Accept", "application/json");
        connection.setRequestProperty("User-Agent", "Sketchware-Arena-ARTEMIS/1.0");
        if (!token.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + token);
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream out = connection.getOutputStream()) { out.write(bytes); }
        }
        try {
            int code = connection.getResponseCode();
            InputStream stream = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = stream == null ? "{}" : readLimited(stream, 1024 * 1024);
            JSONObject response;
            try { response = new JSONObject(text); }
            catch (Exception e) { throw new IllegalStateException("ARTEMIS returned invalid JSON (HTTP " + code + ")"); }
            if (code < 200 || code >= 300) {
                String message = response.optString("detail", response.optString("error", response.optString("message", "HTTP " + code)));
                throw new IllegalStateException(message);
            }
            return response;
        } finally {
            connection.disconnect();
        }
    }

    private static String readLimited(InputStream input, int limit) throws Exception {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int total = 0;
            int count;
            while ((count = in.read(buffer)) != -1) {
                total += count;
                if (total > limit) throw new IllegalStateException("ARTEMIS response is too large");
                out.write(buffer, 0, count);
            }
            return out.toString("UTF-8");
        }
    }
}
