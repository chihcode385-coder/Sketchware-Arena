package pro.sketchware.translation;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONArray;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Translates many strings at once through Google's free translate endpoint.
 * Format specifiers ({@code %1$s}, {@code %d}, ...), {@code {0}} placeholders and line breaks are
 * protected so the translated strings stay valid for {@code String.format()}.
 */
public class GoogleTranslator {

    private static final String[] ENDPOINTS = {
            "https://clients5.google.com/translate_a/t?client=dict-chrome-ex",
            "https://translate.googleapis.com/translate_a/t?client=dict-chrome-ex",
    };
    private static final int MAX_BATCH_CHARS = 3500;
    private static final int MAX_BATCH_ITEMS = 60;
    private static final Pattern PROTECTED = Pattern.compile(
            "%(\\d+\\$)?[-#+ 0,\\(]*\\d*(\\.\\d+)?[a-zA-Z%]|\\{\\d+\\}|\\n|\\$\\{[^\\}]*\\}");
    private static final Pattern TOKEN = Pattern.compile("\\{\\s*(\\p{Nd}+)\\s*\\}");
    private static final Pattern HAS_LETTERS = Pattern.compile("\\p{L}");
    /** class names, package names and file names (e.g. "strings.xml") are kept as they are */
    private static final Pattern TECHNICAL = Pattern.compile("[A-Za-z_][\\w\\$]*(\\.[\\w\\$]+)+");

    public interface Progress {
        /**
         * @return false to cancel
         */
        boolean onProgress(int done, int total);
    }

    public static final class Result {
        /** translations, same order as the input; null where a string couldn't be translated */
        public final String[] translations;
        public int failed;

        Result(int size) {
            translations = new String[size];
        }
    }

    private final String source;
    private final String target;
    private int endpointIndex;

    /**
     * @param source source language code, or "auto"
     * @param target target language code
     */
    public GoogleTranslator(@NonNull String source, @NonNull String target) {
        this.source = source;
        this.target = target;
    }

    /**
     * Translates all {@code texts}. Blocks; call from a background thread.
     *
     * @throws IOException if the translation service can't be reached at all
     */
    @NonNull
    public Result translate(@NonNull List<String> texts, @Nullable Progress progress) throws IOException {
        Result result = new Result(texts.size());
        List<Integer> batch = new ArrayList<>();
        List<Protected> batchItems = new ArrayList<>();
        int batchChars = 0;
        int done = 0;
        boolean anySuccess = false;
        IOException lastError = null;

        for (int i = 0; i <= texts.size(); i++) {
            boolean last = i == texts.size();
            Protected item = null;
            if (!last) {
                String text = texts.get(i);
                if (text == null || !HAS_LETTERS.matcher(text).find() || TECHNICAL.matcher(text.trim()).matches()) {
                    // Nothing to translate (numbers, symbols, empty)
                    result.translations[i] = text;
                    done++;
                    continue;
                }
                item = Protected.of(text);
            }
            if (!batch.isEmpty() && (last || batchChars + item.text.length() > MAX_BATCH_CHARS || batch.size() >= MAX_BATCH_ITEMS)) {
                try {
                    List<String> translated = request(batchItems);
                    anySuccess = true;
                    for (int j = 0; j < batch.size(); j++) {
                        String restored = j < translated.size() ? batchItems.get(j).restore(translated.get(j)) : null;
                        result.translations[batch.get(j)] = restored;
                        if (restored == null) result.failed++;
                    }
                } catch (IOException e) {
                    lastError = e;
                    result.failed += batch.size();
                    if (!anySuccess && done == 0) throw e;
                }
                done += batch.size();
                batch.clear();
                batchItems.clear();
                batchChars = 0;
                if (progress != null && !progress.onProgress(done, texts.size())) {
                    return result;
                }
            }
            if (!last) {
                batch.add(i);
                batchItems.add(item);
                batchChars += item.text.length();
            }
        }
        if (!anySuccess && lastError != null) throw lastError;
        return result;
    }

    @NonNull
    private List<String> request(List<Protected> items) throws IOException {
        StringBuilder body = new StringBuilder();
        for (Protected item : items) {
            if (body.length() > 0) body.append('&');
            body.append("q=").append(URLEncoder.encode(item.text, "UTF-8"));
        }
        IOException error = null;
        for (int attempt = 0; attempt < 4; attempt++) {
            String endpoint = ENDPOINTS[endpointIndex % ENDPOINTS.length]
                    + "&sl=" + URLEncoder.encode(source, "UTF-8")
                    + "&tl=" + URLEncoder.encode(target, "UTF-8");
            try {
                return parse(post(endpoint, body.toString()), items.size());
            } catch (IOException e) {
                error = e;
                endpointIndex++;
                try {
                    Thread.sleep(600L * (attempt + 1));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Interrupted", interrupted);
                }
            }
        }
        throw error;
    }

    private static String post(String url, String body) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(30000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8");
            connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            connection.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(bytes);
            }
            int code = connection.getResponseCode();
            if (code != 200) throw new IOException("HTTP " + code);
            try (InputStream in = connection.getInputStream()) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[16384];
                int read;
                while ((read = in.read(chunk)) != -1) buffer.write(chunk, 0, read);
                return buffer.toString("UTF-8");
            }
        } finally {
            connection.disconnect();
        }
    }

    private static List<String> parse(String json, int expected) throws IOException {
        try {
            Object parsed = new org.json.JSONTokener(json).nextValue();
            List<String> out = new ArrayList<>();
            if (parsed instanceof String single) {
                out.add(single);
                return out;
            }
            if (!(parsed instanceof JSONArray array)) throw new IOException("Unexpected response");
            if (expected == 1 && array.length() == 2 && array.opt(0) instanceof String && array.opt(1) instanceof String) {
                // sl=auto with a single string: ["text", "lang"]
                out.add(array.getString(0));
                return out;
            }
            for (int i = 0; i < array.length(); i++) {
                Object element = array.get(i);
                if (element instanceof JSONArray inner) {
                    out.add(inner.optString(0, null));
                } else {
                    out.add(element == org.json.JSONObject.NULL ? null : String.valueOf(element));
                }
            }
            return out;
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Unexpected response: " + e.getMessage(), e);
        }
    }

    /**
     * A string whose placeholders were replaced by {@code {n}} tokens.
     */
    private static final class Protected {
        final String text;
        final List<String> parts;
        final String leading;
        final String trailing;

        private Protected(String text, List<String> parts, String leading, String trailing) {
            this.text = text;
            this.parts = parts;
            this.leading = leading;
            this.trailing = trailing;
        }

        static Protected of(String original) {
            int start = 0;
            int end = original.length();
            while (start < end && Character.isWhitespace(original.charAt(start))) start++;
            while (end > start && Character.isWhitespace(original.charAt(end - 1))) end--;
            String core = original.substring(start, end);

            List<String> parts = new ArrayList<>();
            StringBuilder sb = new StringBuilder();
            Matcher m = PROTECTED.matcher(core);
            int last = 0;
            while (m.find()) {
                sb.append(core, last, m.start());
                sb.append(m.group().equals("\n") ? " {" + parts.size() + "} " : "{" + parts.size() + "}");
                parts.add(m.group());
                last = m.end();
            }
            sb.append(core.substring(last));
            return new Protected(sb.toString(), parts, original.substring(0, start), original.substring(end));
        }

        @Nullable
        String restore(@Nullable String translated) {
            if (translated == null) return null;
            translated = translated.trim();
            if (translated.isEmpty()) return null;
            StringBuilder sb = new StringBuilder();
            Set<Integer> seen = new HashSet<>();
            Matcher m = TOKEN.matcher(translated);
            int last = 0;
            while (m.find()) {
                int index = parseDigits(m.group(1));
                if (index < 0 || index >= parts.size() || !seen.add(index)) return null;
                String part = parts.get(index);
                String before = translated.substring(last, m.start());
                if (part.equals("\n")) {
                    before = stripTrailingSpaces(before);
                }
                sb.append(before).append(part);
                last = m.end();
                if (part.equals("\n")) {
                    while (last < translated.length() && translated.charAt(last) == ' ') last++;
                }
            }
            sb.append(translated.substring(last));
            if (seen.size() != parts.size()) return null; // a placeholder got lost
            return leading + sb + trailing;
        }

        private static String stripTrailingSpaces(String s) {
            int end = s.length();
            while (end > 0 && s.charAt(end - 1) == ' ') end--;
            return s.substring(0, end);
        }

        private static int parseDigits(String digits) {
            int value = 0;
            for (int i = 0; i < digits.length(); i++) {
                int d = Character.digit(digits.charAt(i), 10);
                if (d < 0) return -1;
                value = value * 10 + d;
                if (value > 100000) return -1;
            }
            return value;
        }
    }
}
