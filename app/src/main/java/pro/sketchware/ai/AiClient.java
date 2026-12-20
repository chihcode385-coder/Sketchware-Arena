package pro.sketchware.ai;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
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
        /** Arena API (platform.arena.ai): one key for the frontier models, OpenAI-compatible; arena-auto picks one. */
        ARENA("Arena API", "https://api.arena.ai/v1", "arena-auto"),
        OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"),
        GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-2.0-flash"),
        ANTHROPIC("Anthropic Claude", "https://api.anthropic.com/v1", "claude-3-5-haiku-latest"),
        OPENROUTER("OpenRouter", "https://openrouter.ai/api/v1", "openai/gpt-4o-mini"),
        GROQ("Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"),
        DEEPSEEK("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
        /** GitHub Copilot: the "key" is the GitHub token of the device login ({@link CopilotAuth}). */
        COPILOT("GitHub Copilot", CopilotAuth.DEFAULT_API, "gpt-4.1"),
        /** Manus agent (API v2, tasks): the "model" is the agent profile (standard, lite, max, ...). */
        MANUS("Manus", "https://api.manus.ai", "standard"),
        CUSTOM("Custom (OpenAI-compatible)", "http://192.168.1.10:11434/v1", "llama3.1"),
        /** Sketchware Arena: a model running on this phone without internet (llama.cpp server, see {@link OfflineAi}). */
        OFFLINE("Offline AI (on this phone)", OfflineAi.BASE_URL, OfflineAi.DEFAULT_MODEL);

        public final String label;
        public final String defaultBaseUrl;
        public final String defaultModel;

        Provider(String label, String defaultBaseUrl, String defaultModel) {
            this.label = label;
            this.defaultBaseUrl = defaultBaseUrl;
            this.defaultModel = defaultModel;
        }

        public boolean openAiCompatible() {
            return this != GEMINI && this != ANTHROPIC && this != MANUS;
        }
    }

    /** An image sent to a vision model (base64 without the data: prefix). */
    public static final class Image {
        public final String mime;
        public final String base64;
        /** Attached by the user (kept for the task), not a device screenshot (only the newest is kept). */
        public final boolean fromUser;

        public Image(String mime, String base64, boolean fromUser) {
            this.mime = mime == null || mime.isEmpty() ? "image/jpeg" : mime;
            this.base64 = base64;
            this.fromUser = fromUser;
        }
    }

    public static final class Message {
        public final String role;
        public final String content;
        /** Images sent with the message (vision models): screenshots, pictures the user attached. */
        public final List<Image> images;
        /** The first image (base64 without the data: prefix), or null. */
        public final String imageBase64;
        public final String imageMime;

        public Message(String role, String content) {
            this(role, content, Collections.emptyList());
        }

        public Message(String role, String content, String imageMime, String imageBase64) {
            this(role, content, imageBase64 == null || imageBase64.isEmpty() ? Collections.emptyList()
                    : Collections.singletonList(new Image(imageMime, imageBase64, false)));
        }

        public Message(String role, String content, List<Image> images) {
            this.role = role;
            this.content = content;
            this.images = images == null || images.isEmpty() ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(images));
            this.imageBase64 = this.images.isEmpty() ? null : this.images.get(0).base64;
            this.imageMime = this.images.isEmpty() ? null : this.images.get(0).mime;
        }

        public boolean hasImage() {
            return !images.isEmpty();
        }

        /** The same message (same images) with another text. */
        public Message withContent(String text) {
            return new Message(role, text, images);
        }

        /** The same message with more images. */
        public Message plusImages(List<Image> more) {
            List<Image> all = new ArrayList<>(images);
            all.addAll(more);
            return new Message(role, content, all);
        }

        /** A user message with an image (vision models). */
        public static Message userWithImage(String content, String mime, String base64) {
            return new Message("user", content, mime == null ? "image/jpeg" : mime, base64);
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
    /** Sketchware Arena: appended to every system prompt (the project's AI rules, see {@link AiRules}). */
    public volatile String systemExtra;
    /** Sketchware Arena: used when this provider fails (no credit, rate limit, down, no internet). */
    public volatile AiClient fallback;
    /** The fallback that answered the last request (null: this provider answered). */
    public volatile AiClient answeredBy;
    private volatile AiClient activeFallback;

    public AiClient() {
    }

    public AiClient(Provider provider, String baseUrl, String model, String apiKey) {
        this.provider = provider;
        this.baseUrl = baseUrl;
        this.model = model;
        this.apiKey = apiKey;
    }

    private String base() {
        if (provider == Provider.COPILOT && (baseUrl == null || baseUrl.trim().isEmpty()
                || baseUrl.trim().replaceAll("/+$", "").equals(Provider.COPILOT.defaultBaseUrl))) {
            try {
                return CopilotAuth.session(apiKey).api; // the API of the account's plan (individual, business, …)
            } catch (IOException e) {
                return CopilotAuth.DEFAULT_API;
            }
        }
        String b = baseUrl == null || baseUrl.trim().isEmpty() ? provider.defaultBaseUrl : baseUrl.trim();
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        // users often paste the full endpoint of an OpenAI-compatible API
        if (provider.openAiCompatible() && b.endsWith("/chat/completions")) {
            b = b.substring(0, b.length() - "/chat/completions".length());
        }
        return b;
    }

    private String modelName() {
        return model == null || model.trim().isEmpty() ? provider.defaultModel : model.trim();
    }

    /** Whether the configured model reads images (null: unknown), see {@link #readsImages(Provider, String)}. */
    @androidx.annotation.Nullable
    public Boolean readsImages() {
        return readsImages(provider, modelName());
    }

    /** The model id used for the requests. */
    public String modelId() {
        return modelName();
    }

    /** The system prompt with the project's rules. */
    private String withExtra(String system) {
        String extra = systemExtra;
        if (extra == null || extra.trim().isEmpty()) return system;
        return (system == null || system.isEmpty() ? "" : system + "\n\n") + extra.trim();
    }

    /** Whether {@code e} is a failure of the provider (not of the request) that the fallback can work around. */
    private AiClient fallbackFor(IOException e) {
        AiClient fb = fallback;
        if (fb == null || cancelled) return null;
        if (e instanceof AiException ae) {
            int c = ae.code;
            if (c == 401 || c == 402 || c == 403 || c == 404 || c == 408 || c == 409 || c == 429 || c >= 500) return fb;
            String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
            return m.contains("quota") || m.contains("credit") || m.contains("rate limit") || m.contains("insufficient")
                    || m.contains("billing") || m.contains("overloaded") ? fb : null;
        }
        if (e instanceof java.net.SocketTimeoutException || e instanceof java.net.UnknownHostException
                || e instanceof java.net.ConnectException || e instanceof java.net.NoRouteToHostException
                || e instanceof javax.net.ssl.SSLException) return fb;
        String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
        return m.contains("quota") || m.contains("credit") || m.contains("rate limit") || m.contains("insufficient")
                || m.contains("failed to connect") || m.contains("unable to resolve") || m.contains("timeout")
                || m.contains("offline ai") ? fb : null;
    }

    private void prepareFallback(AiClient fb) {
        if (fb.systemExtra == null) fb.systemExtra = systemExtra;
        if (fb.answerReady == null) fb.answerReady = answerReady;
        fb.maxTokens = maxTokens;
        fb.temperature = temperature;
        activeFallback = fb;
    }

    /** Sends the conversation and returns the assistant's answer. */
    public String chat(String system, List<Message> messages) throws IOException {
        answeredBy = null;
        try {
            return chatOnce(withExtra(system), messages);
        } catch (IOException e) {
            AiClient fb = fallbackFor(e);
            if (fb == null) throw e;
            prepareFallback(fb);
            try {
                String answer = fb.chat(system, messages);
                answeredBy = fb;
                return answer;
            } finally {
                activeFallback = null;
            }
        }
    }

    private String chatOnce(String system, List<Message> messages) throws IOException {
        if (provider == Provider.OFFLINE) OfflineAi.ensureRunning(modelName());
        try {
            return switch (provider) {
                case GEMINI -> gemini(system, messages);
                case ANTHROPIC -> anthropic(system, messages);
                case MANUS -> manus(system, messages, null);
                default -> openAi(system, messages);
            };
        } catch (JSONException e) {
            throw new IOException("Unexpected answer from " + provider.label + ": " + e.getMessage(), e);
        }
    }

    /** Receives the answer while it is being written. */
    public interface StreamListener {
        /** A new piece of the answer (call from a background thread). */
        void onDelta(String text);

        /** Status changes: "connecting", "waiting", "receiving". */
        default void onStatus(String status) {
        }

        /** A piece of the model's reasoning ("thinking"), shown apart from the answer and never part of it. */
        default void onThinking(String text) {
        }
    }

    /**
     * Splits a streamed answer into reasoning and answer: many models (DeepSeek R1, Qwen, local servers) write their
     * reasoning inline between {@code <think>} and {@code </think>} instead of in a separate field.
     */
    static final class ThinkSplitter {
        private static final String OPEN = "<think>";
        private static final String CLOSE = "</think>";
        private static final int START = 0, THINK = 1, AFTER = 2, ANSWER = 3;
        private final StreamListener listener;
        private final StringBuilder answer;
        private final StringBuilder pending = new StringBuilder();
        private int state = START;

        ThinkSplitter(StreamListener listener, StringBuilder answer) {
            this.listener = listener;
            this.answer = answer;
        }

        void feed(String piece) {
            pending.append(piece);
            while (true) {
                String buf = pending.toString();
                switch (state) {
                    case START, AFTER -> {
                        String lead = stripLeading(buf);
                        if (lead.isEmpty()) return; // wait for more
                        if (state == START && lead.startsWith(OPEN)) {
                            pending.setLength(0);
                            pending.append(lead.substring(OPEN.length()));
                            state = THINK;
                        } else if (state == START && OPEN.startsWith(lead)) {
                            return; // maybe "<thi" of "<think>"
                        } else {
                            pending.setLength(0);
                            pending.append(lead);
                            state = ANSWER;
                        }
                    }
                    case THINK -> {
                        int at = buf.indexOf(CLOSE);
                        if (at >= 0) {
                            thinking(buf.substring(0, at));
                            pending.delete(0, at + CLOSE.length());
                            state = AFTER;
                            continue;
                        }
                        int keep = 0;
                        for (int k = Math.min(CLOSE.length() - 1, buf.length()); k > 0; k--) {
                            if (buf.endsWith(CLOSE.substring(0, k))) {
                                keep = k;
                                break;
                            }
                        }
                        thinking(buf.substring(0, buf.length() - keep));
                        pending.delete(0, buf.length() - keep);
                        return;
                    }
                    default -> {
                        pending.setLength(0);
                        if (!buf.isEmpty()) {
                            answer.append(buf);
                            listener.onDelta(buf);
                        }
                        return;
                    }
                }
            }
        }

        void finish() {
            String rest = pending.toString();
            pending.setLength(0);
            if (state == THINK) {
                thinking(rest);
            } else if (!rest.trim().isEmpty()) {
                answer.append(rest);
                listener.onDelta(rest);
            }
        }

        private void thinking(String text) {
            if (!text.isEmpty()) listener.onThinking(text);
        }

        private static String stripLeading(String s) {
            int i = 0;
            while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++;
            return s.substring(i);
        }
    }

    /** Removes a leading {@code <think>…</think>} block from a complete answer. */
    public static String stripThinking(String answer) {
        if (answer == null) return null;
        String out = answer.replaceFirst("^\\s*<think>[\\s\\S]*?</think>\\s*", "");
        // some chat templates already contain the opening tag: the answer then only has the closing one
        int close = out.indexOf("</think>");
        if (close >= 0 && !out.substring(0, close).contains("<think>") && !out.substring(0, close).contains("```")) {
            out = out.substring(close + "</think>".length()).replaceFirst("^\\s+", "");
        }
        return out;
    }

    private volatile HttpURLConnection activeConnection;
    private boolean noGeminiThoughts;

    /** Gemini models that think (2.5, 3, …): ask them to send their thoughts. */
    private boolean thinkingModel() {
        String m = modelName().toLowerCase();
        return m.contains("thinking") || m.matches(".*gemini-(2\\.5|[3-9]).*");
    }
    private volatile boolean cancelled;

    /** Aborts the request in progress (any thread). */
    public void cancel() {
        cancelled = true;
        AiClient fb = activeFallback;
        if (fb != null) fb.cancel();
        HttpURLConnection c = activeConnection;
        if (c != null) {
            new Thread(() -> {
                try {
                    c.disconnect();
                } catch (Exception ignored) {
                }
            }).start();
        }
    }

    public boolean isCancelled() {
        return cancelled;
    }

    /**
     * Like {@link #chat} but streams the answer (server-sent events) to {@code listener}. Falls back to a
     * normal request when the server doesn't support streaming. Returns the full answer.
     */
    public String chatStream(String system, List<Message> messages, StreamListener listener) throws IOException {
        cancelled = false;
        answeredBy = null;
        boolean[] got = {false};
        StreamListener wrapped = new StreamListener() {
            @Override
            public void onDelta(String text) {
                got[0] = true;
                listener.onDelta(text);
            }

            @Override
            public void onStatus(String status) {
                listener.onStatus(status);
            }

            @Override
            public void onThinking(String text) {
                listener.onThinking(text);
            }
        };
        try {
            return chatStreamOnce(withExtra(system), messages, wrapped);
        } catch (IOException e) {
            if (got[0]) throw e;
            AiClient fb = fallbackFor(e);
            if (fb == null) throw e;
            prepareFallback(fb);
            listener.onStatus("fallback");
            try {
                String answer = fb.chatStream(system, messages, listener);
                answeredBy = fb;
                return answer;
            } finally {
                activeFallback = null;
            }
        }
    }

    private String chatStreamOnce(String system, List<Message> messages, StreamListener listener) throws IOException {
        if (provider == Provider.OFFLINE) {
            listener.onStatus("connecting");
            OfflineAi.ensureRunning(modelName());
        }
        try {
            return switch (provider) {
                case GEMINI -> geminiStream(system, messages, listener);
                case ANTHROPIC -> anthropicStream(system, messages, listener);
                case MANUS -> manus(system, messages, listener);
                default -> openAiStream(system, messages, listener);
            };
        } catch (AiException e) {
            String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase();
            if (!cancelled && provider == Provider.GEMINI && e.code == 400 && m.contains("think") && !noGeminiThoughts) {
                noGeminiThoughts = true; // this model can't send its thoughts
                return chatStreamOnce(system, messages, listener);
            }
            if (!cancelled && (e.code == 400 || e.code == 404 || e.code == 422 || e.code == 501) && m.contains("stream")) {
                listener.onStatus("waiting");
                String answer = chatOnce(system, messages);
                listener.onDelta(answer);
                return answer;
            }
            throw e;
        } catch (JSONException e) {
            throw new IOException("Unexpected answer from " + provider.label + ": " + e.getMessage(), e);
        }
    }

    public String askStream(String system, String prompt, StreamListener listener) throws IOException {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.user(prompt));
        return chatStream(system, messages, listener);
    }

    // ------------------------------------------------------------------ images (vision models)

    private static boolean hasImage(List<Message> messages) {
        for (Message m : messages) if (m.hasImage()) return true;
        return false;
    }

    private static String dataUri(Image image) {
        return "data:" + image.mime + ";base64," + image.base64;
    }

    /** OpenAI chat content: the text, or text + image_url parts. */
    private static Object openAiContent(Message m) throws JSONException {
        if (!m.hasImage() || m.role.equals("assistant")) return m.content;
        JSONArray parts = new JSONArray().put(new JSONObject().put("type", "text").put("text", m.content));
        for (Image image : m.images) {
            parts.put(new JSONObject().put("type", "image_url").put("image_url", new JSONObject().put("url", dataUri(image))));
        }
        return parts;
    }

    private static JSONArray geminiParts(Message m) throws JSONException {
        JSONArray parts = new JSONArray();
        for (Image image : m.images) {
            parts.put(new JSONObject().put("inline_data", new JSONObject().put("mime_type", image.mime).put("data", image.base64)));
        }
        parts.put(new JSONObject().put("text", m.content));
        return parts;
    }

    private static Object anthropicContent(Message m) throws JSONException {
        if (!m.hasImage() || m.role.equals("assistant")) return m.content;
        JSONArray parts = new JSONArray();
        for (Image image : m.images) {
            parts.put(new JSONObject().put("type", "image").put("source", new JSONObject().put("type", "base64")
                    .put("media_type", image.mime).put("data", image.base64)));
        }
        return parts.put(new JSONObject().put("type", "text").put("text", m.content));
    }

    private static Object responsesContent(Message m) throws JSONException {
        if (!m.hasImage() || m.role.equals("assistant")) return m.content;
        JSONArray parts = new JSONArray().put(new JSONObject().put("type", "input_text").put("text", m.content));
        for (Image image : m.images) parts.put(new JSONObject().put("type", "input_image").put("image_url", dataUri(image)));
        return parts;
    }

    // ------------------------------------------------------------------ which models read images

    /** Model ids the provider's model list marked as reading images (true) or text only (false). */
    private static final java.util.Map<String, Boolean> LISTED_VISION = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * Whether this model reads images: what the provider's model list said, else a guess from the name; null when
     * unknown (the request is sent with the images, and a refusal drops them).
     */
    @androidx.annotation.Nullable
    public static Boolean readsImages(Provider provider, @androidx.annotation.Nullable String model) {
        String id = model == null ? "" : model.trim().toLowerCase(java.util.Locale.ROOT);
        if (id.isEmpty()) id = provider.defaultModel;
        Boolean listed = LISTED_VISION.get(provider.name() + "/" + id);
        if (listed != null) return listed;
        if (provider == Provider.MANUS) return false;
        if (id.contains("arena-auto") || id.contains("vision") || id.contains("-vl") || id.contains("vl-")
                || id.contains("llava") || id.contains("pixtral") || id.contains("gemini") || id.contains("gemma-3")
                || id.contains("claude") || id.contains("gpt-4o") || id.contains("gpt-4.1") || id.contains("gpt-4-turbo")
                || id.contains("gpt-5") || id.contains("gpt-6") || id.matches(".*\\bo[134](-.*)?$") || id.contains("grok-4")
                || id.contains("kimi-k2.5") || id.contains("kimi-k3") || id.contains("llama-4") || id.contains("qwen3-vl")
                || id.contains("mistral-medium") || id.contains("mistral-small-3") || id.contains("moondream")
                || id.contains("minicpm-v")) {
            return true;
        }
        if (id.equals("deepseek-chat") || id.equals("deepseek-reasoner") || id.contains("gpt-3.5") || id.contains("llama-3")
                || id.contains("llama3") || id.contains("qwen2.5-coder") || id.contains("codestral") || id.contains("mixtral")) {
            return false;
        }
        return null;
    }

    /** Remembers "reads images" from a model entry of a /models list (OpenRouter, Arena and others describe it). */
    private void rememberVision(JSONObject m, String id) {
        if (id == null || id.isEmpty()) return;
        String text = "";
        JSONObject architecture = m.optJSONObject("architecture");
        if (architecture != null) {
            text += architecture.optString("input_modalities") + architecture.optString("modality");
        }
        JSONObject modalities = m.optJSONObject("modalities");
        if (modalities != null) text += modalities.optString("input");
        text += m.optString("input_modalities") + m.optString("modalities");
        JSONObject capabilities = m.optJSONObject("capabilities");
        Boolean flag = null;
        if (capabilities != null) {
            if (capabilities.has("vision")) flag = capabilities.optBoolean("vision");
            else if (capabilities.has("image_input")) flag = capabilities.optBoolean("image_input");
            else if (capabilities.optJSONObject("supports") != null && capabilities.optJSONObject("supports").has("vision")) {
                flag = capabilities.optJSONObject("supports").optBoolean("vision");
            }
        }
        if (flag == null && m.has("supports_vision")) flag = m.optBoolean("supports_vision");
        if (flag == null && m.has("vision")) flag = m.optBoolean("vision");
        if (flag == null && !text.isEmpty()) {
            String t = text.toLowerCase(java.util.Locale.ROOT);
            String input = t.contains("->") ? t.substring(0, t.indexOf("->")) : t;
            if (input.contains("image")) flag = true;
            else if (input.contains("text")) flag = false;
        }
        if (flag != null) LISTED_VISION.put(provider.name() + "/" + id.toLowerCase(java.util.Locale.ROOT), flag);
    }

    /** Headers for a request with these messages (Copilot needs a header to accept images). */
    private String[] openAiHeaders(List<Message> messages) throws IOException {
        String[] h = openAiHeaders();
        if (provider != Provider.COPILOT || !hasImage(messages)) return h;
        String[] withVision = java.util.Arrays.copyOf(h, h.length + 2);
        withVision[h.length] = "Copilot-Vision-Request";
        withVision[h.length + 1] = "true";
        return withVision;
    }

    /** Copilot models that only have the Responses API (GPT-5 and later, Grok, …). */
    private boolean copilotResponses() {
        return provider == Provider.COPILOT && CopilotAuth.usesResponses(modelName());
    }

    private JSONObject responsesBody(String system, List<Message> messages, boolean stream) throws JSONException {
        JSONArray input = new JSONArray();
        for (Message m : messages) {
            input.put(new JSONObject().put("role", m.role.equals("assistant") ? "assistant" : "user").put("content", responsesContent(m)));
        }
        JSONObject body = new JSONObject().put("model", modelName()).put("input", input).put("stream", stream);
        if (system != null) body.put("instructions", system);
        if (maxTokens > 0) body.put("max_output_tokens", Math.max(maxTokens, 1024));
        return body;
    }

    private static String parseResponses(JSONObject json) throws JSONException {
        JSONObject response = json.optJSONObject("response");
        if (response != null && !json.has("output")) json = response;
        String direct = json.optString("output_text", "");
        if (!direct.isEmpty()) return direct;
        StringBuilder sb = new StringBuilder();
        JSONArray output = json.optJSONArray("output");
        if (output != null) for (int i = 0; i < output.length(); i++) {
            JSONObject item = output.getJSONObject(i);
            if (!"message".equals(item.optString("type"))) continue;
            JSONArray content = item.optJSONArray("content");
            if (content != null) for (int j = 0; j < content.length(); j++) {
                JSONObject part = content.getJSONObject(j);
                if ("output_text".equals(part.optString("type")) || "text".equals(part.optString("type"))) {
                    sb.append(part.optString("text"));
                }
            }
        }
        return sb.toString();
    }

    /** OpenAI Responses API (Copilot's GPT-5 and later). */
    private String responses(String system, List<Message> messages) throws IOException, JSONException {
        CopilotAuth.enableIfNeeded(apiKey, modelName());
        JSONObject response = new JSONObject(post(base() + "/responses", responsesBody(system, messages, false).toString(),
                openAiHeaders(messages)));
        return stripThinking(parseResponses(response));
    }

    private String responsesStream(String system, List<Message> messages, StreamListener listener) throws IOException, JSONException {
        CopilotAuth.enableIfNeeded(apiKey, modelName());
        StringBuilder answer = new StringBuilder();
        ThinkSplitter splitter = new ThinkSplitter(listener, answer);
        boolean[] gotDelta = {false};
        stream(base() + "/responses", responsesBody(system, messages, true).toString(), listener, data -> {
            if (data.equals("[DONE]")) return;
            JSONObject json = new JSONObject(data);
            String type = json.optString("type");
            switch (type) {
                case "response.output_text.delta" -> {
                    String piece = json.optString("delta", "");
                    if (!piece.isEmpty()) {
                        gotDelta[0] = true;
                        splitter.feed(piece);
                    }
                }
                case "response.reasoning_summary_text.delta", "response.reasoning_text.delta" -> {
                    String piece = json.optString("delta", "");
                    if (!piece.isEmpty()) listener.onThinking(piece);
                }
                case "response.completed" -> {
                    if (!gotDelta[0]) splitter.feed(parseResponses(json));
                }
                case "response.failed", "error" -> {
                    JSONObject error = json.optJSONObject("error");
                    if (error == null && json.optJSONObject("response") != null) {
                        error = json.getJSONObject("response").optJSONObject("error");
                    }
                    throw new IOException(describeError(400, error == null ? data : error.toString()));
                }
                default -> {
                }
            }
        }, full -> splitter.feed(parseResponses(new JSONObject(full))), openAiHeaders(messages));
        splitter.finish();
        return stripThinking(answer.toString());
    }

    private String openAiStream(String system, List<Message> messages, StreamListener listener) throws IOException, JSONException {
        if (copilotResponses()) return responsesStream(system, messages, listener);
        if (provider == Provider.COPILOT) CopilotAuth.enableIfNeeded(apiKey, modelName());
        JSONArray array = new JSONArray();
        if (system != null) array.put(new JSONObject().put("role", "system").put("content", system));
        for (Message m : messages) array.put(new JSONObject().put("role", m.role).put("content", openAiContent(m)));
        JSONObject body = new JSONObject().put("model", modelName()).put("messages", array).put("temperature", temperature).put("stream", true);
        if (maxTokens > 0) body.put("max_tokens", maxTokens);
        if (provider == Provider.OPENROUTER) body.put("include_reasoning", true);
        String[] headers = openAiHeaders(messages);
        StringBuilder answer = new StringBuilder();
        ThinkSplitter splitter = new ThinkSplitter(listener, answer);
        stream(base() + "/chat/completions", body.toString(), listener, data -> {
            if (data.equals("[DONE]")) return;
            JSONObject json = new JSONObject(data);
            if (json.has("error")) throw new IOException(describeError(400, data));
            JSONArray choices = json.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return;
            JSONObject choice = choices.getJSONObject(0);
            JSONObject delta = choice.optJSONObject("delta");
            if (delta == null) delta = choice.optJSONObject("message"); // non-standard servers
            if (delta == null) return;
            // DeepSeek / Qwen / vLLM: reasoning_content, OpenRouter / Groq: reasoning
            for (String field : new String[]{"reasoning_content", "reasoning"}) {
                Object r = delta.opt(field);
                if (r instanceof String rs && !rs.isEmpty()) {
                    listener.onThinking(rs);
                    break;
                }
            }
            Object content = delta.opt("content");
            String piece = content instanceof String s ? s : "";
            if (!piece.isEmpty()) splitter.feed(piece);
        }, full -> {
            JSONObject json = new JSONObject(full);
            JSONArray ch = json.optJSONArray("choices");
            JSONObject msg = ch == null || ch.length() == 0 ? null : ch.getJSONObject(0).optJSONObject("message");
            if (msg != null) {
                String r = msg.optString("reasoning_content", msg.optString("reasoning", ""));
                if (!r.isEmpty() && !r.equals("null")) listener.onThinking(r);
            }
            splitter.feed(parseOpenAi(json));
        }, headers);
        splitter.finish();
        return stripThinking(answer.toString());
    }

    private String geminiStream(String system, List<Message> messages, StreamListener listener) throws IOException, JSONException {
        JSONArray contents = new JSONArray();
        for (Message m : messages) {
            contents.put(new JSONObject()
                    .put("role", m.role.equals("assistant") ? "model" : "user")
                    .put("parts", geminiParts(m)));
        }
        JSONObject body = new JSONObject().put("contents", contents)
                .put("generationConfig", new JSONObject().put("temperature", temperature).put("maxOutputTokens", maxTokens));
        if (system != null) {
            body.put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", system))));
        }
        if (thinkingModel() && !noGeminiThoughts) {
            body.getJSONObject("generationConfig").put("thinkingConfig", new JSONObject().put("includeThoughts", true));
        }
        String url = base() + "/models/" + modelName() + ":streamGenerateContent?alt=sse&key=" + URLEncoder.encode(apiKey == null ? "" : apiKey, "UTF-8");
        StringBuilder answer = new StringBuilder();
        JsonHandler handler = data -> {
            JSONObject json = new JSONObject(data);
            JSONArray candidates = json.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) return;
            JSONObject content = candidates.getJSONObject(0).optJSONObject("content");
            JSONArray parts = content == null ? null : content.optJSONArray("parts");
            if (parts == null) return;
            for (int i = 0; i < parts.length(); i++) {
                JSONObject part = parts.getJSONObject(i);
                if (part.optBoolean("thought")) {
                    String t = part.optString("text");
                    if (!t.isEmpty()) listener.onThinking(t);
                    continue;
                }
                String piece = part.optString("text");
                if (!piece.isEmpty()) {
                    answer.append(piece);
                    listener.onDelta(piece);
                }
            }
        };
        stream(url, body.toString(), listener, handler, full -> {
            String trimmed = full.trim();
            if (trimmed.startsWith("[")) {
                JSONArray chunks = new JSONArray(trimmed);
                for (int i = 0; i < chunks.length(); i++) handler.handle(chunks.getJSONObject(i).toString());
            } else {
                handler.handle(trimmed);
            }
        });
        return answer.toString();
    }

    private String anthropicStream(String system, List<Message> messages, StreamListener listener) throws IOException, JSONException {
        JSONArray array = new JSONArray();
        for (Message m : messages) array.put(new JSONObject().put("role", m.role).put("content", anthropicContent(m)));
        JSONObject body = new JSONObject().put("model", modelName()).put("messages", array)
                .put("max_tokens", maxTokens > 0 ? maxTokens : 4096).put("temperature", temperature).put("stream", true);
        if (system != null) body.put("system", system);
        StringBuilder answer = new StringBuilder();
        stream(base() + "/messages", body.toString(), listener, data -> {
            JSONObject json = new JSONObject(data);
            String type = json.optString("type");
            if (type.equals("error")) {
                JSONObject error = json.optJSONObject("error");
                throw new IOException(error != null ? error.optString("message", data) : data);
            }
            if (!type.equals("content_block_delta")) return;
            JSONObject delta = json.optJSONObject("delta");
            if (delta != null && "thinking_delta".equals(delta.optString("type"))) {
                String t = delta.optString("thinking");
                if (!t.isEmpty()) listener.onThinking(t);
                return;
            }
            if (delta == null || !"text_delta".equals(delta.optString("type"))) return;
            String piece = delta.optString("text");
            if (!piece.isEmpty()) {
                answer.append(piece);
                listener.onDelta(piece);
            }
        }, full -> {
            JSONArray content = new JSONObject(full).getJSONArray("content");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < content.length(); i++) {
                JSONObject part = content.getJSONObject(i);
                if ("text".equals(part.optString("type"))) sb.append(part.optString("text"));
            }
            answer.append(sb);
            listener.onDelta(sb.toString());
        }, "x-api-key", apiKey == null ? "" : apiKey, "anthropic-version", "2023-06-01");
        return answer.toString();
    }

    private interface JsonHandler {
        void handle(String data) throws IOException, JSONException;
    }

    /** POSTs {@code body} and feeds every "data:" line of the event stream to {@code onData}. */
    private void stream(String url, String body, StreamListener listener, JsonHandler onData, JsonHandler onPlainJson,
                        String... headers) throws IOException, JSONException {
        listener.onStatus("connecting");
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        activeConnection = connection;
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(timeoutMs);
            connection.setRequestProperty("Accept", "text/event-stream, application/json");
            for (int i = 0; i + 1 < headers.length; i += 2) connection.setRequestProperty(headers[i], headers[i + 1]);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body.getBytes(StandardCharsets.UTF_8));
            }
            listener.onStatus("waiting");
            int code = connection.getResponseCode();
            if (code >= 400) {
                InputStream err = connection.getErrorStream();
                throw new AiException(code, describeError(code, err == null ? "" : read(err)));
            }
            String type = connection.getContentType() == null ? "" : connection.getContentType().toLowerCase();
            InputStream in = connection.getInputStream();
            if (!type.contains("event-stream")) {
                onPlainJson.handle(read(in));
                return;
            }
            boolean first = true;
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                StringBuilder event = new StringBuilder();
                while ((line = reader.readLine()) != null) {
                    if (cancelled) throw new IOException("Canceled");
                    if (line.startsWith("data:")) {
                        if (event.length() > 0) event.append('\n');
                        event.append(line.substring(5).trim());
                    } else if (line.isEmpty() && event.length() > 0) {
                        if (first) {
                            listener.onStatus("receiving");
                            first = false;
                        }
                        onData.handle(event.toString());
                        event.setLength(0);
                    }
                }
                if (event.length() > 0) onData.handle(event.toString());
            }
        } catch (IOException e) {
            if (cancelled) throw new IOException("Canceled", e);
            throw e;
        } finally {
            activeConnection = null;
            connection.disconnect();
        }
    }

    private static String parseOpenAi(JSONObject response) throws IOException, JSONException {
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

    public String ask(String system, String prompt) throws IOException {
        List<Message> messages = new ArrayList<>();
        messages.add(Message.user(prompt));
        return chat(system, messages);
    }

    /** Headers of the OpenAI-compatible requests. */
    private String[] openAiHeaders() throws IOException {
        if (provider == Provider.OPENROUTER) {
            return new String[]{"Authorization", "Bearer " + apiKey, "HTTP-Referer", "https://github.com/Sketchware-Pro", "X-Title", "Sketchware Arena"};
        }
        if (provider == Provider.COPILOT) return CopilotAuth.apiHeaders(CopilotAuth.session(apiKey));
        return new String[]{"Authorization", "Bearer " + (apiKey == null ? "" : apiKey)};
    }

    private String openAi(String system, List<Message> messages) throws IOException, JSONException {
        if (copilotResponses()) return responses(system, messages);
        if (provider == Provider.COPILOT) CopilotAuth.enableIfNeeded(apiKey, modelName());
        JSONArray array = new JSONArray();
        if (system != null) array.put(new JSONObject().put("role", "system").put("content", system));
        for (Message m : messages) array.put(new JSONObject().put("role", m.role).put("content", openAiContent(m)));
        JSONObject body = new JSONObject().put("model", modelName()).put("messages", array).put("temperature", temperature);
        if (maxTokens > 0) body.put("max_tokens", maxTokens);
        String[] headers = openAiHeaders(messages);
        JSONObject response = new JSONObject(post(base() + "/chat/completions", body.toString(), headers));
        return stripThinking(parseOpenAi(response));
    }

    private String gemini(String system, List<Message> messages) throws IOException, JSONException {
        JSONArray contents = new JSONArray();
        for (Message m : messages) {
            contents.put(new JSONObject()
                    .put("role", m.role.equals("assistant") ? "model" : "user")
                    .put("parts", geminiParts(m)));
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
        for (Message m : messages) array.put(new JSONObject().put("role", m.role).put("content", anthropicContent(m)));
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
        if (provider == Provider.MANUS) return new ArrayList<>(MANUS_PROFILES);
        if (provider == Provider.OFFLINE) return OfflineAi.downloadedModels();
        if (provider == Provider.COPILOT) {
            models.addAll(CopilotAuth.models(apiKey));
            Collections.sort(models);
            return models;
        }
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
                JSONObject response = new JSONObject(get(base() + "/models", openAiHeaders()));
                JSONArray array = response.optJSONArray("data");
                if (array != null) for (int i = 0; i < array.length(); i++) {
                    JSONObject m = array.getJSONObject(i);
                    String id = m.optString("id");
                    models.add(id);
                    rememberVision(m, id);
                }
            }
        } catch (JSONException e) {
            throw new IOException("Unexpected answer: " + e.getMessage(), e);
        }
        models.removeIf(String::isEmpty);
        Collections.sort(models);
        return models;
    }

    // ------------------------------------------------------------------ Manus

    /** Agent profiles of task.create (shown in the model picker). */
    static final List<String> MANUS_PROFILES = List.of("standard", "lite", "max", "max-medium", "max-high", "max-extra",
            "max-ultra", "flex");
    /** Longer prompts are attached as a file (task text is limited to about 5,000 tokens). */
    private static final int MANUS_INLINE_CHARS = 14000;
    private static final long MANUS_POLL_MS = 3000;
    private static final long MANUS_TIMEOUT_MS = 45 * 60 * 1000L;
    private static final String MANUS_RULES = "You are called by the Sketchware Arena app through the API: nobody can"
            + " answer questions or confirm actions while you work. Answer directly in your chat message (put code in"
            + " fenced code blocks with the full code), don't put the answer only in files or attachments, and don't"
            + " ask questions: make reasonable assumptions instead. If the instructions say that the app runs your commands"
            + " on the user's phone: those files and folders (/storage/emulated/0/…) exist ONLY on the phone, not in your"
            + " sandbox. Never try to open them or run the commands yourself and never report that they are missing: just"
            + " write your reply (the next command block) as a message and stop, the app runs it and sends you the output.\n\n";
    private static final Pattern TEXT_FILE = Pattern.compile(
            "(?i).*\\.(java|kt|kts|dart|xml|json|gradle|md|txt|yaml|yml|js|ts|html|css|py|sh|properties|pro)$");

    /**
     * Manus: when an agent message satisfies this (e.g. it contains the next command for the AI Agent), the task is
     * stopped and that message is the answer: Manus must not go on working in its own sandbox.
     */
    @androidx.annotation.Nullable
    public volatile java.util.function.Predicate<String> answerReady;

    private String[] manusAuth() {
        return new String[]{"x-manus-api-key", apiKey == null ? "" : apiKey.trim()};
    }

    private static JSONObject manusJson(String text) throws IOException, JSONException {
        JSONObject json = new JSONObject(text);
        if (!json.optBoolean("ok", true)) {
            JSONObject error = json.optJSONObject("error");
            throw new IOException("Manus: " + (error != null ? error.optString("message", text) : text));
        }
        return json;
    }

    /** Checks the API key without starting a task (user.me), returns the account name. */
    public String verifyKey() throws IOException {
        try {
            if (provider != Provider.MANUS) return ask(null, "Reply with the single word: OK");
            JSONObject me = manusJson(get(base() + "/v2/user.me", manusAuth()));
            String name = me.optString("name", me.optString("email", ""));
            return name.isEmpty() ? "OK" : "OK · " + name;
        } catch (JSONException e) {
            throw new IOException("Unexpected answer from Manus: " + e.getMessage(), e);
        }
    }

    /**
     * Manus is an agent, not a chat completion API: every request creates a task (task.create) with the instructions
     * and the conversation, then polls task.listMessages until the agent stops. Plan steps / tool activity are shown
     * as "thinking", the last message of the agent is the answer (text files it attached are added as code blocks).
     */
    private String manus(String system, List<Message> messages, @androidx.annotation.Nullable StreamListener listener)
            throws IOException, JSONException {
        cancelled = false;
        StringBuilder context = new StringBuilder();
        if (system != null && !system.trim().isEmpty()) context.append("# Instructions\n\n").append(system.trim()).append("\n\n");
        if (messages.size() > 1) {
            context.append("# Conversation so far\n\n");
            for (int i = 0; i < messages.size() - 1; i++) {
                Message m = messages.get(i);
                context.append(m.role.equals("assistant") ? "## Assistant\n" : "## User\n").append(m.content).append("\n\n");
            }
        }
        String last = messages.isEmpty() ? "" : messages.get(messages.size() - 1).content;
        JSONArray content = new JSONArray();
        if (MANUS_RULES.length() + context.length() + last.length() <= MANUS_INLINE_CHARS) {
            String text = MANUS_RULES + (context.length() > 0 ? context + "# Message\n\n" : "") + last;
            content.put(new JSONObject().put("type", "text").put("text", text));
        } else {
            String file = context + "# Message (answer this)\n\n" + last + "\n";
            content.put(new JSONObject().put("type", "text").put("text", MANUS_RULES
                    + "The instructions and the conversation are in the attached file sketchware-context.md: follow its"
                    + " instructions and answer its last message."));
            content.put(new JSONObject().put("type", "file").put("filename", "sketchware-context.md")
                    .put("mime_type", "text/markdown")
                    .put("file_data", "data:text/markdown;base64," + java.util.Base64.getEncoder()
                            .encodeToString(file.getBytes(StandardCharsets.UTF_8))));
        }
        JSONObject body = new JSONObject()
                .put("message", new JSONObject().put("content", content))
                .put("agent_profile", modelName())
                .put("interactive_mode", false)
                .put("title", "Sketchware Arena: " + firstLine(last));
        if (listener != null) listener.onStatus("connecting");
        JSONObject created = manusJson(post(base() + "/v2/task.create", body.toString(), manusAuth()));
        String taskId = created.getString("task_id");
        String taskUrl = created.optString("task_url", "https://manus.im/app/" + taskId);
        if (listener != null) {
            listener.onStatus("waiting");
            listener.onThinking("Manus task: " + taskUrl + "\n");
        }

        java.util.Set<String> seen = new java.util.HashSet<>();
        java.util.function.Predicate<String> ready = answerReady;
        boolean early = false;
        String status = null;
        String waitingFor = "";
        String error = null;
        String answer = null;
        JSONArray answerAttachments = null;
        long deadline = System.currentTimeMillis() + MANUS_TIMEOUT_MS;
        String verbose = listener != null ? "true" : "false";
        while (true) {
            for (long t = 0; t < MANUS_POLL_MS && !cancelled; t += 250) {
                try {
                    Thread.sleep(250);
                } catch (InterruptedException e) {
                    cancelled = true;
                }
            }
            if (cancelled) {
                try {
                    post(base() + "/v2/task.stop", new JSONObject().put("task_id", taskId).toString(), manusAuth());
                } catch (Exception ignored) {
                }
                throw new IOException("Cancelled (the Manus task was stopped)");
            }
            if (System.currentTimeMillis() > deadline) {
                throw new IOException("Manus didn't finish in " + (MANUS_TIMEOUT_MS / 60000) + " minutes, see " + taskUrl);
            }
            String cursor = null;
            do {
                String url = base() + "/v2/task.listMessages?task_id=" + URLEncoder.encode(taskId, "UTF-8")
                        + "&order=asc&limit=200&verbose=" + verbose
                        + (cursor != null ? "&cursor=" + URLEncoder.encode(cursor, "UTF-8") : "");
                JSONObject page;
                try {
                    page = manusJson(get(url, manusAuth()));
                } catch (AiException e) {
                    if (e.code == 429 || e.code >= 500) break; // try again at the next poll
                    throw e;
                }
                JSONArray events = page.optJSONArray("messages");
                if (events != null) for (int i = 0; i < events.length(); i++) {
                    JSONObject event = events.getJSONObject(i);
                    String type = event.optString("type");
                    if (type.equals("status_update")) {
                        JSONObject update = event.optJSONObject("status_update");
                        if (update != null) {
                            status = update.optString("agent_status", status);
                            JSONObject detail = update.optJSONObject("status_detail");
                            waitingFor = detail != null ? detail.optString("waiting_description",
                                    detail.optString("waiting_for_event_type", "")) : "";
                        }
                    }
                    String id = event.optString("id", type + i);
                    if (!seen.add(id)) continue;
                    switch (type) {
                        case "assistant_message" -> {
                            JSONObject m = event.optJSONObject("assistant_message");
                            if (m == null) break;
                            if (answer != null && listener != null && !answer.isEmpty()) listener.onThinking(answer + "\n\n");
                            answer = m.optString("content", "");
                            answerAttachments = m.optJSONArray("attachments");
                            if (ready != null && ready.test(answer)) early = true;
                        }
                        case "error_message" -> {
                            JSONObject m = event.optJSONObject("error_message");
                            if (m != null) error = m.optString("content", m.optString("error_type"));
                        }
                        case "new_plan_step" -> {
                            JSONObject m = event.optJSONObject("new_plan_step");
                            if (m != null && listener != null) listener.onThinking("▸ " + m.optString("title") + "\n");
                        }
                        case "tool_used" -> {
                            JSONObject m = event.optJSONObject("tool_used");
                            String brief = m == null ? "" : m.optString("brief", m.optString("description", ""));
                            if (!brief.isEmpty() && listener != null) listener.onThinking("• " + brief + "\n");
                        }
                        case "explanation" -> {
                            JSONObject m = event.optJSONObject("explanation");
                            if (m != null && listener != null && !m.optString("content").isEmpty()) {
                                listener.onThinking(m.optString("content") + "\n");
                            }
                        }
                        default -> {
                        }
                    }
                    if (early) break;
                }
                cursor = early ? null : page.optBoolean("has_more") ? page.optString("next_cursor", null) : null;
            } while (cursor != null && !cursor.isEmpty());

            if (early) {
                // the reply is there: stop the task before Manus tries to run it in its own sandbox
                try {
                    post(base() + "/v2/task.stop", new JSONObject().put("task_id", taskId).toString(), manusAuth());
                } catch (Exception ignored) {
                }
                break;
            }

            if ("error".equals(status)) {
                throw new IOException("Manus: " + (error != null ? error : "the task failed") + " (" + taskUrl + ")");
            }
            if ("stopped".equals(status) || "waiting".equals(status)) break;
        }

        StringBuilder result = new StringBuilder(answer == null ? "" : answer);
        if (answerAttachments != null) {
            for (int i = 0; i < answerAttachments.length(); i++) {
                JSONObject a = answerAttachments.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("filename");
                String type = a.optString("content_type");
                String url = a.optString("url");
                if (url.isEmpty() || !(type.startsWith("text/") || type.contains("json") || type.contains("xml")
                        || TEXT_FILE.matcher(name).matches())) continue;
                try {
                    String text = get(url);
                    if (text.length() > 300_000) continue;
                    int dot = name.lastIndexOf('.');
                    result.append("\n\n**").append(name).append("**\n```").append(dot >= 0 ? name.substring(dot + 1) : "")
                            .append('\n').append(text).append(text.endsWith("\n") ? "" : "\n").append("```");
                } catch (IOException ignored) {
                }
            }
        }
        if ("waiting".equals(status) && !waitingFor.isEmpty()) {
            result.append("\n\n(Manus is waiting: ").append(waitingFor).append(" - open ").append(taskUrl).append(")");
        }
        if (result.length() == 0) result.append("(Manus finished without a message: ").append(taskUrl).append(")");
        String text = result.toString();
        if (listener != null) {
            listener.onStatus("receiving");
            listener.onDelta(text);
        }
        return text;
    }

    private static String firstLine(String text) {
        String line = text == null ? "" : text.trim();
        int nl = line.indexOf('\n');
        if (nl >= 0) line = line.substring(0, nl);
        return line.length() > 60 ? line.substring(0, 60) + "…" : line;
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
    /**
     * Streams an answer and makes sure it is complete: a bigger output limit (falls back when the provider refuses it)
     * and, when the answer was cut off (open code fence / unbalanced braces), asks the model to continue up to 3 times.
     */
    public String askStreamComplete(String system, String prompt, @androidx.annotation.Nullable String language,
                                    StreamListener listener) throws IOException {
        return askStreamComplete(system, Message.user(prompt), language, listener);
    }

    /** Like {@link #askStreamComplete(String, String, String, StreamListener)} with a message that may hold an image. */
    public String askStreamComplete(String system, Message first, @androidx.annotation.Nullable String language,
                                    StreamListener listener) throws IOException {
        int wanted = Math.max(maxTokens, 8192);
        maxTokens = wanted;
        List<Message> messages = new ArrayList<>();
        messages.add(first);
        String answer;
        try {
            answer = chatStream(system, messages, listener);
        } catch (AiException e) {
            String m = String.valueOf(e.getMessage()).toLowerCase(java.util.Locale.ROOT);
            if (cancelled || e.code != 400 || !(m.contains("max_tokens") || m.contains("maximum") || m.contains("max tokens")
                    || m.contains("maxoutputtokens") || m.contains("range"))) throw e;
            maxTokens = 4096;
            answer = chatStream(system, messages, listener);
        }
        for (int round = 0; round < 3 && !cancelled && isCutOff(answer, language); round++) {
            listener.onDelta("\n");
            List<Message> more = new ArrayList<>(messages);
            more.add(Message.assistant(answer));
            more.add(Message.user("Your answer was cut off. Continue EXACTLY where it stopped: output only the missing rest, "
                    + "without repeating anything, without explanations and without starting a new code block."));
            String rest = chatStream(system, more, listener);
            if (rest == null || rest.trim().isEmpty()) break;
            answer = joinContinuation(answer, rest);
        }
        return answer;
    }

    /** The answer stops inside a code block, or the code in it has unclosed braces / tags. */
    public static boolean isCutOff(@androidx.annotation.Nullable String answer, @androidx.annotation.Nullable String language) {
        if (answer == null || answer.trim().isEmpty()) return false;
        int fences = 0;
        for (int i = answer.indexOf("```"); i >= 0; i = answer.indexOf("```", i + 3)) fences++;
        if (fences % 2 == 1) return true;
        String code = extractCode(answer, language);
        if ("java".equals(language) || "kotlin".equals(language) || "dart".equals(language)) return braceDepth(code) > 0;
        if ("xml".equals(language)) {
            String t = code.trim();
            return t.startsWith("<") && !t.endsWith(">");
        }
        return false;
    }

    /** Glues a continuation to a cut-off answer (drops a code fence the model opened again). */
    static String joinContinuation(String answer, String rest) {
        String r = rest;
        String trimmed = r.stripLeading();
        boolean insideFence = false;
        for (int i = answer.indexOf("```"); i >= 0; i = answer.indexOf("```", i + 3)) insideFence = !insideFence;
        if (insideFence && trimmed.startsWith("```")) {
            int nl = trimmed.indexOf('\n');
            r = nl < 0 ? "" : trimmed.substring(nl + 1);
        }
        if (!answer.endsWith("\n") && !r.startsWith("\n")) {
            // the model usually restarts at a line boundary: avoid gluing two lines
            String lastLine = answer.substring(answer.lastIndexOf('\n') + 1);
            if (lastLine.trim().isEmpty() || r.startsWith(" ") || lastLine.endsWith(";") || lastLine.endsWith("{") || lastLine.endsWith("}")) {
                return answer + "\n" + r;
            }
        }
        return answer + r;
    }

    /** Open { minus closing } outside strings, chars and comments. */
    public static int braceDepth(String code) {
        return openBlocks(code).size();
    }

    /**
     * Scans {@code code} (skipping strings, chars and comments) and returns, for every block that is still open, the
     * number of parentheses that were open when it started (innermost last).
     */
    private static java.util.ArrayDeque<Integer> openBlocks(String code) {
        java.util.ArrayDeque<Integer> blocks = new java.util.ArrayDeque<>();
        int parens = 0;
        int n = code.length();
        for (int i = 0; i < n; i++) {
            char c = code.charAt(i);
            char next = i + 1 < n ? code.charAt(i + 1) : 0;
            if (c == '/' && next == '/') {
                while (i < n && code.charAt(i) != '\n') i++;
            } else if (c == '/' && next == '*') {
                int end = code.indexOf("*/", i + 2);
                i = end < 0 ? n : end + 1;
            } else if (c == '"' && code.startsWith("\"\"\"", i)) {
                int end = code.indexOf("\"\"\"", i + 3);
                i = end < 0 ? n : end + 2;
            } else if (c == '"' || c == '\'') {
                for (i++; i < n && code.charAt(i) != c && code.charAt(i) != '\n'; i++) {
                    if (code.charAt(i) == '\\') i++;
                }
            } else if (c == '(') {
                parens++;
            } else if (c == ')') {
                if (parens > 0) parens--;
            } else if (c == '{') {
                blocks.addLast(parens);
            } else if (c == '}') {
                if (!blocks.isEmpty()) parens = blocks.removeLast();
            }
        }
        return blocks;
    }

    /**
     * Last resort for code that is still cut off: drops the unfinished last statement and closes the open blocks
     * (and the calls they are passed to, e.g. {@code setOnClickListener(new …{ … })}) so it can at least be parsed.
     */
    public static String closeOpenBraces(String code) {
        if (openBlocks(code).isEmpty()) return code;
        String c = code.stripTrailing();
        int cut = Math.max(Math.max(c.lastIndexOf(';'), c.lastIndexOf('{')), c.lastIndexOf('}'));
        if (cut >= 0 && cut < c.length() - 1) c = c.substring(0, cut + 1);
        java.util.ArrayDeque<Integer> blocks = openBlocks(c);
        StringBuilder sb = new StringBuilder(c);
        while (!blocks.isEmpty()) {
            int parensAtOpen = blocks.removeLast();
            int outer = blocks.isEmpty() ? 0 : blocks.peekLast();
            sb.append('\n');
            for (int k = 0; k < blocks.size(); k++) sb.append("    ");
            sb.append('}');
            int calls = parensAtOpen - outer;
            if (calls > 0) {
                for (int k = 0; k < calls; k++) sb.append(')');
                sb.append(';');
            }
        }
        return sb.append('\n').toString();
    }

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
