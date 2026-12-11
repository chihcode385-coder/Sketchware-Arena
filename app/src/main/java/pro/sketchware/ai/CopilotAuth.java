package pro.sketchware.ai;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Sketchware Arena: GitHub Copilot as an AI provider (AI Assistant, Agent and opencode).
 * <p>
 * Login is GitHub's device flow (the user opens github.com/login/device and types a code) with the Copilot app of
 * VS Code, which gives a GitHub user token. That token is exchanged for a short-lived Copilot token
 * (api.github.com/copilot_internal/v2/token) that works with the OpenAI-compatible Copilot API
 * (api.githubcopilot.com/chat/completions). Personal access tokens don't work with Copilot. Needs a Copilot plan
 * (Copilot Free is enough for its models).
 */
public final class CopilotAuth {

    public static final String CLIENT_ID = "Iv1.b507a08c87ecfe98";
    public static final String DEFAULT_API = "https://api.githubcopilot.com";
    private static final String DEVICE_CODE_URL = "https://github.com/login/device/code";
    private static final String ACCESS_TOKEN_URL = "https://github.com/login/oauth/access_token";
    private static final String TOKEN_URL = "https://api.github.com/copilot_internal/v2/token";

    public static final String[] HEADERS = {
            "User-Agent", "GitHubCopilotChat/0.26.7",
            "Editor-Version", "vscode/1.99.3",
            "Editor-Plugin-Version", "copilot-chat/0.26.7",
            "Copilot-Integration-Id", "vscode-chat",
    };

    private CopilotAuth() {
    }

    // ------------------------------------------------------------------ device flow

    public static final class DeviceCode {
        public String deviceCode;
        public String userCode;
        public String verificationUri;
        public int interval;
        public int expiresIn;
    }

    public interface Canceled {
        boolean isCanceled();
    }

    public static DeviceCode startLogin() throws IOException {
        JSONObject body = new JSONObject();
        try {
            body.put("client_id", CLIENT_ID).put("scope", "read:user");
            JSONObject json = new JSONObject(request("POST", DEVICE_CODE_URL, body.toString(),
                    "Accept", "application/json", "Content-Type", "application/json", "User-Agent", HEADERS[1]));
            DeviceCode code = new DeviceCode();
            code.deviceCode = json.getString("device_code");
            code.userCode = json.getString("user_code");
            code.verificationUri = json.optString("verification_uri", "https://github.com/login/device");
            code.interval = Math.max(1, json.optInt("interval", 5));
            code.expiresIn = json.optInt("expires_in", 900);
            return code;
        } catch (org.json.JSONException e) {
            throw new IOException("Unexpected answer from GitHub: " + e.getMessage(), e);
        }
    }

    /** Waits until the user typed the code on GitHub; returns the GitHub token, or null if canceled. */
    public static String waitForLogin(DeviceCode code, Canceled canceled) throws IOException {
        long end = System.currentTimeMillis() + code.expiresIn * 1000L;
        int interval = code.interval;
        while (System.currentTimeMillis() < end) {
            try {
                Thread.sleep(interval * 1000L);
            } catch (InterruptedException e) {
                return null;
            }
            if (canceled.isCanceled()) return null;
            try {
                JSONObject body = new JSONObject().put("client_id", CLIENT_ID).put("device_code", code.deviceCode)
                        .put("grant_type", "urn:ietf:params:oauth:grant-type:device_code");
                JSONObject json = new JSONObject(request("POST", ACCESS_TOKEN_URL, body.toString(),
                        "Accept", "application/json", "Content-Type", "application/json", "User-Agent", HEADERS[1]));
                String token = json.optString("access_token", "");
                if (!token.isEmpty()) return token;
                String error = json.optString("error", "");
                switch (error) {
                    case "authorization_pending", "" -> {
                    }
                    case "slow_down" -> interval += 5;
                    case "expired_token" -> throw new IOException("The code expired, try again");
                    case "access_denied" -> throw new IOException("The login was canceled on GitHub");
                    default -> throw new IOException(json.optString("error_description", error));
                }
            } catch (org.json.JSONException e) {
                throw new IOException("Unexpected answer from GitHub: " + e.getMessage(), e);
            }
        }
        throw new IOException("The code expired, try again");
    }

    // ------------------------------------------------------------------ Copilot token

    public static final class Session {
        public final String token;
        public final String api;
        final long expiresAtMs;

        Session(String token, String api, long expiresAtMs) {
            this.token = token;
            this.api = api;
            this.expiresAtMs = expiresAtMs;
        }
    }

    private static String cachedFor;
    private static Session cached;

    /**
     * The Copilot token for a GitHub token, cached until a minute before it expires. When the exchange isn't possible
     * (an OAuth token of another app), the GitHub token itself is used: the Copilot API accepts it for its main models.
     */
    public static synchronized Session session(String githubToken) throws IOException {
        String token = githubToken == null ? "" : githubToken.trim();
        if (token.isEmpty()) throw new IOException("Log in with GitHub first (AI settings → GitHub Copilot)");
        if (cached != null && token.equals(cachedFor) && System.currentTimeMillis() < cached.expiresAtMs - 60_000) {
            return cached;
        }
        String[] headers = withHeaders("Authorization", "token " + token, "Accept", "application/json");
        HttpURLConnection connection = open("GET", TOKEN_URL, headers);
        int code = connection.getResponseCode();
        String text = read(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
        connection.disconnect();
        if (code == 401) throw new IOException("GitHub login expired, log in with GitHub again");
        if (code == 403) {
            throw new IOException("This GitHub account has no Copilot plan (github.com/settings/copilot): " + shorten(text));
        }
        if (code >= 400) {
            // e.g. 404 for tokens of other OAuth apps
            cached = new Session(token, DEFAULT_API, System.currentTimeMillis() + 30 * 60_000L);
            cachedFor = token;
            return cached;
        }
        try {
            JSONObject json = new JSONObject(text);
            String api = DEFAULT_API;
            JSONObject endpoints = json.optJSONObject("endpoints");
            if (endpoints != null && !endpoints.optString("api", "").isEmpty()) api = endpoints.getString("api");
            while (api.endsWith("/")) api = api.substring(0, api.length() - 1);
            long expires = json.optLong("expires_at", 0) * 1000L;
            if (expires <= 0) expires = System.currentTimeMillis() + 20 * 60_000L;
            cached = new Session(json.getString("token"), api, expires);
            cachedFor = token;
            return cached;
        } catch (org.json.JSONException e) {
            throw new IOException("Unexpected answer from GitHub: " + shorten(text), e);
        }
    }

    public static synchronized void forget() {
        cached = null;
        cachedFor = null;
    }

    /** The headers of a Copilot API request. */
    public static String[] apiHeaders(Session session) {
        return withHeaders("Authorization", "Bearer " + session.token, "Openai-Intent", "conversation-panel",
                "X-Initiator", "user");
    }

    /** The chat models of the account (the ones Copilot shows in its model picker). */
    public static List<String> models(String githubToken) throws IOException {
        Session session = session(githubToken);
        HttpURLConnection connection = open("GET", session.api + "/models", apiHeaders(session));
        int code = connection.getResponseCode();
        String text = read(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
        connection.disconnect();
        if (code >= 400) throw new IOException("Copilot: HTTP " + code + " " + shorten(text));
        List<String> models = new ArrayList<>();
        try {
            JSONArray data = new JSONObject(text).optJSONArray("data");
            if (data == null) return models;
            for (int i = 0; i < data.length(); i++) {
                JSONObject model = data.getJSONObject(i);
                JSONObject capabilities = model.optJSONObject("capabilities");
                if (capabilities != null && !"chat".equals(capabilities.optString("type", "chat"))) continue;
                if (model.has("model_picker_enabled") && !model.optBoolean("model_picker_enabled")) continue;
                String id = model.optString("id", "");
                if (!id.isEmpty() && !models.contains(id)) models.add(id);
            }
        } catch (org.json.JSONException e) {
            throw new IOException("Unexpected answer from Copilot: " + shorten(text), e);
        }
        return models;
    }

    // ------------------------------------------------------------------ http

    private static String[] withHeaders(String... extra) {
        String[] all = new String[HEADERS.length + extra.length];
        System.arraycopy(HEADERS, 0, all, 0, HEADERS.length);
        System.arraycopy(extra, 0, all, HEADERS.length, extra.length);
        return all;
    }

    private static HttpURLConnection open(String method, String url, String... headers) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(30000);
        connection.setReadTimeout(60000);
        for (int i = 0; i + 1 < headers.length; i += 2) connection.setRequestProperty(headers[i], headers[i + 1]);
        return connection;
    }

    private static String request(String method, String url, String body, String... headers) throws IOException {
        HttpURLConnection connection = open(method, url, headers);
        if (body != null) {
            connection.setDoOutput(true);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = connection.getResponseCode();
        String text = read(code >= 400 ? connection.getErrorStream() : connection.getInputStream());
        connection.disconnect();
        if (code >= 400) throw new IOException("GitHub: HTTP " + code + " " + shorten(text));
        return text;
    }

    private static String read(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream input = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = input.read(buffer)) > 0) out.write(buffer, 0, n);
            return out.toString("UTF-8");
        }
    }

    private static String shorten(String text) {
        String t = text == null ? "" : text.trim();
        return t.length() > 300 ? t.substring(0, 300) + "…" : t;
    }
}
