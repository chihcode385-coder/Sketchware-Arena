package pro.sketchware.ai;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Minimal chat client for the user's own API key: OpenAI-compatible APIs (OpenAI, OpenRouter, Groq,
 * DeepSeek, Mistral, local servers, ...), Google Gemini and Anthropic Claude. Pure Java + org.json.
 */
public final class AiClient {

    public enum Provider {
        OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
        GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.0-flash"),
        ANTHROPIC("Anthropic Claude", "https://api.anthropic.com/v1", "claude-3-5-haiku-latest"),
        OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini"),
        GROQ("Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
        DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
        CUSTOM("Custom (OpenAI-compatible)", "http://192.168.1.10:11434/v1", "llama3.1");

        public final String label;
        public final String defaultBaseUrl;
        public final String defaultModel;

        Provider(String label, String defaultBaseUrl, String defaultModel) {
            this.label = label;
            this.defaultBaseUrl = defaultBaseUrl;
            this.defaultModel = defaultModel;
        }

        public boolean openAiCompatible() {
            return this != GEMINI && this != ANTHROPIC;
        }
    }

    public static final class Message {
        public final String role;
        public final String content;

        public Message(String role, String content) {
            this.role = role;
            this.content = content;
        }

        public static Message user(String content) {
            return new Message("user", content);
        }

        public static Message assistant(String content) {
            return new Message("assistant", content);
        }
    }

    public static final class AiException extends IOException {
        public final int code;

        AiException(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    public Provider provider = Provider.OPENAI;
    public String baseUrl;
    public String model;
    public String apiKey;
    public double temperature = 0.2;
    public int maxTokens = 4096;
    public int timeoutMs = 120000;

    public AiClient() {
    }

    public AiClient(Provider provider, String baseUrl, String model, String apiKey) {
        this.provider = provider;
        this.baseUrl = baseUrl;
        this.model = model;
        this.apiKey = apiKey;
    }

    private String base() {
        String b = baseUrl == null || baseUrl.trim().isEmpty() ? provider.defaultBaseUrl : baseUrl.trim();
        return b.endsWith("/") ? b.substring(0, b.length() - 1) : b;
    }

    private String modelName() {
        return model == null || model.trim().isEmpty() ? provider.defaultModel : model.trim();
    }

    /** Sends the conversation and returns the assistant's answer. */
    public String chat(String system, List<Message> messages) throws IOException {
        try {
            return switch (provider) {
                case GEMINI -> gemini(system, messages);
                case ANTHROPIC -> anthropic(system, messages);
                default -> openAi(system, messages);
            };
        } catch (JSONException e) {
            throw new IOException("Unexpected answer from " + provider.label + ": " + e.getMessage(), e);
        }
    }

    public String ask(String system, String prompt) throws IOException {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.user(prompt));
        return chat(system, messages);
    }

    private String openAi(String system, List<Message> messages) throws IOException, JSONException {
        JSONArray array = new JSONArray();
        if (system != null) array.put(new JSONObject().put("role", "system").put("content", system));
        for (Message m : messages) array.put(new JSONObject().put("role", m.role).put("content", m.content));
        JSONObject body = new JSONObject().put("model", modelName()).put("messages", array).put("temperature", temperature);
        if (maxTokens > 0) body.put("max_tokens", maxTokens);
        String[] headers = provider == Provider.OPENROUTER
                ? new String[]{"Authorization", "Bearer " + apiKey, "HTTP-Referer", "https://github.com/Sketchware-Pro", "X-Title", "Sketchware Arena"}
                : new String[]{"Authorization", "Bearer " + (apiKey == null ? "" : apiKey)};
        JSONObject response = new JSONObject(post(base() + "/chat/completions", body.toString(), headers));
        JSONArray choices = response.getJSONArray("choices");
        if (choices.length() == 0) throw new IOException("Empty answer");
        JSONObject message = choices.getJSONObject(0).getJSONObject("message");
        Object content = message.opt("content");
        if (content instanceof JSONArray parts) {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) sb.append(parts.getJSONObject(i).optString("text"));
            return sb.toString();
        }
        return message.optString("content", "");
    }

    private String gemini(String system, List<Message> messages) throws IOException, JSONException {
        JSONArray contents = new JSONArray();
        for (Message m : messages) {
            contents.put(new JSONObject()
                    .put("role", m.role.equals("assistant") ? "model" : "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", m.content))));
        }
        JSONObject body = new JSONObject().put("contents", contents)
                .put("generationConfig", new JSONObject().put("temperature", temperature).put("maxOutputTokens", maxTokens));
        if (system != null) {
            body.put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))));
        }
        String url = base() + "/models/" + modelName() + ":generateContent?key=" + URLEncoder.encode(apiKey == null ? "" : apiKey, "UTF-8");
        JSONObject response = new JSONObject(post(url, body.toString()));
        JSONArray candidates = response.optJSONArray("candidates");
        if (candidates == null || candidates.length() == 0) {
            JSONObject feedback = response.optJSONObject("promptFeedback");
            throw new IOException("No answer" + (feedback != null ? ": " + feedback.optString("blockReason") : ""));
        }
        JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
        if (content == null) throw new IOException("No answer (" + candidates.getJSONObject(0).optString("finishReason") + ")");
        JSONArray parts = content.getJSONArray("parts");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject part = parts.getJSONObject(i);
            if (!part.optBoolean("thought")) sb.append(part.optString("text"));
        }
        return sb.toString();
    }

    private String anthropic(String system, List<Message> messages) throws IOException, JSONException {
        JSONArray array = new JSONArray();
        for (Message m : messages) array.put(new JSONObject().put("role", m.role).put("content", m.content));
        JSONObject body = new JSONObject().put("model", modelName()).put("messages", array)
                .put("max_tokens", maxTokens > 0 ? maxTokens : 4096).put("temperature", temperature);
        if (system != null) body.put("system", system);
        JSONObject response = new JSONObject(post(base() + "/messages", body.toString(),
                "x-api-key", apiKey == null ? "" : apiKey, "anthropic-version", "2023-06-01"));
        JSONArray content = response.getJSONArray("content");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < content.length(); i++) {
            JSONObject part = content.getJSONObject(i);
            if ("text".equals(part.optString("type"))) sb.append(part.optString("text"));
        }
        return sb.toString();
    }

    /** Model ids the key can use, for the settings picker. */
    public List<String> listModels() throws IOException {
        List<String> models = new ArrayList<>();
        try {
            if (provider == Provider.GEMINI) {
                JSONObject response = new JSONObject(get(base() + "/models?pageSize=200&key=" + URLEncoder.encode(apiKey == null ? "" : apiKey, "UTF-8")));
                JSONArray array = response.optJSONArray("models");
                if (array != null) for (int i = 0; i < array.length(); i++) {
                    JSONObject m = array.getJSONObject(i);
                    JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                    if (methods != null && !methods.toString().contains("generateContent")) continue;
                    models.add(m.optString("name").replaceFirst("^models/", ""));
                }
            } else if (provider == Provider.ANTHROPIC) {
                JSONObject response = new JSONObject(get(base() + "/models?limit=100", "x-api-key", apiKey == null ? "" : apiKey,
                        "anthropic-version", "2023-06-01"));
                JSONArray array = response.optJSONArray("data");
                if (array != null) for (int i = 0; i < array.length(); i++) models.add(array.getJSONObject(i).optString("id"));
            } else {
                JSONObject response = new JSONObject(get(base() + "/models", "Authorization", "Bearer " + (apiKey == null ? "" : apiKey)));
                JSONArray array = response.optJSONArray("data");
                if (array != null) for (int i = 0; i < array.length(); i++) models.add(array.getJSONObject(i).optString("id"));
            }
        } catch (JSONException e) {
            throw new IOException("Unexpected answer: " + e.getMessage(), e);
        }
        models.removeIf(String::isEmpty);
        Collections.sort(models);
        return models;
    }

    // ------------------------------------------------------------------ HTTP

    private String post(String url, String body, String... headers) throws IOException {
        return request("POST", url, body, headers);
    }

    private String get(String url, String... headers) throws IOException {
        return request("GET", url, null, headers);
    }

    private String request(String method, String url, String body, String... headers) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setRequestMethod(method);
        connection.setConnectTimeout(20000);
        connection.setReadTimeout(timeoutMs);
        connection.setRequestProperty("Accept", "application/json");
        for (int i = 0; i + 1 < headers.length; i += 2) connection.setRequestProperty(headers[i], headers[i + 1]);
        if (body != null) {
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
        }
        int code = connection.getResponseCode();
        InputStream in = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
        String text = in == null ? "" : read(in);
        connection.disconnect();
        if (code >= 400) throw new AiException(code, describeError(code, text));
        return text;
    }

    private static String read(InputStream in) throws IOException {
        try (InputStream input = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read;
            while ((read = input.read(buffer)) != -1) out.write(buffer, 0, read);
            return out.toString("UTF-8");
        }
    }

    static String describeError(int code, String body) {
        String message = body;
        try {
            JSONObject json = new JSONObject(body);
            Object error = json.opt("error");
            if (error instanceof JSONObject e) message = e.optString("message", body);
            else if (error instanceof String s) message = s;
            else if (json.has("message")) message = json.optString("message");
        } catch (JSONException ignored) {
        }
        if (message.length() > 400) message = message.substring(0, 400) + "…";
        String hint = switch (code) {
            case 401, 403 -> " (check the API key)";
            case 404 -> " (check the model name and base URL)";
            case 429 -> " (rate limit or no credit left)";
            default -> "";
        };
        return "HTTP " + code + hint + ": " + message;
    }

    // ------------------------------------------------------------------ answers

    private static final Pattern FENCE = Pattern.compile("```([\\w+-]*)[ \\t]*\\r?\\n(.*?)```", Pattern.DOTALL);

    /** The first fenced code block (preferring one tagged with {@code language}), or the whole answer. */
    public static String extractCode(String answer, String language) {
        if (answer == null) return "";
        Matcher m = FENCE.matcher(answer);
        String first = null;
        while (m.find()) {
            String tag = m.group(1).toLowerCase();
            String code = m.group(2).trim();
            if (language != null && tag.equals(language)) return code;
            if (first == null) first = code;
        }
        if (first != null) return first;
        /* Unterminated fence (answer cut off) */
        int open = answer.indexOf("```");
        if (open >= 0) {
            int newline = answer.indexOf('\n', open);
            if (newline > 0) return answer.substring(newline + 1).trim();
        }
        return answer.trim();
    }
}
