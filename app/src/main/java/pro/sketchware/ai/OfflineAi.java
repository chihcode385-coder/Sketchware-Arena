package pro.sketchware.ai;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.GZIPInputStream;

import pro.sketchware.R;

/**
 * Sketchware Arena: "Offline AI": a small model that runs on the phone itself, without internet, through the
 * llama.cpp server (OpenAI-compatible API on 127.0.0.1). The engine (the Android build of llama.cpp, ~82 MB) and
 * a model (GGUF, 0.7–2.5 GB) are downloaded once; after that it works offline. The server is started when the AI
 * is used ({@link #ensureRunning}) and runs while Sketchware runs.
 */
public final class OfflineAi {

    public static final int PORT = 8090;
    public static final String BASE_URL = "http://127.0.0.1:" + PORT + "/v1";
    public static final String DEFAULT_MODEL = "qwen2.5-coder-1.5b-instruct-q4_k_m.gguf";
    private static final String ENGINE_RELEASES = "https://api.github.com/repos/ggml-org/llama.cpp/releases?per_page=5";
    private static final String FALLBACK_ENGINE_URL =
            "https://github.com/ggml-org/llama.cpp/releases/download/b13171/llama-b13171-bin-android-arm64.tar.gz";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    /** A downloadable model. */
    public static final class Model {
        public final String label;
        public final String file;
        public final String url;
        public final int sizeMb;
        /** Context window the server gets (tokens): bigger models need more memory per token. */
        public final int context;
        public final int noteRes;

        Model(String label, String file, String url, int sizeMb, int context, int noteRes) {
            this.label = label;
            this.file = file;
            this.url = url;
            this.sizeMb = sizeMb;
            this.context = context;
            this.noteRes = noteRes;
        }
    }

    public static final Model[] MODELS = {
            new Model("Qwen2.5 Coder 1.5B", DEFAULT_MODEL,
                    "https://huggingface.co/Qwen/Qwen2.5-Coder-1.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-1.5b-instruct-q4_k_m.gguf",
                    1066, 16384, R.string.offline_ai_model_coder_small),
            new Model("Qwen2.5 Coder 3B", "qwen2.5-coder-3b-instruct-q4_k_m.gguf",
                    "https://huggingface.co/Qwen/Qwen2.5-Coder-3B-Instruct-GGUF/resolve/main/qwen2.5-coder-3b-instruct-q4_k_m.gguf",
                    2008, 12288, R.string.offline_ai_model_coder_big),
            new Model("Qwen3 4B Instruct", "Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                    "https://huggingface.co/unsloth/Qwen3-4B-Instruct-2507-GGUF/resolve/main/Qwen3-4B-Instruct-2507-Q4_K_M.gguf",
                    2382, 8192, R.string.offline_ai_model_best),
            new Model("Qwen3 1.7B", "Qwen3-1.7B-Q4_K_M.gguf",
                    "https://huggingface.co/unsloth/Qwen3-1.7B-GGUF/resolve/main/Qwen3-1.7B-Q4_K_M.gguf",
                    1056, 16384, R.string.offline_ai_model_chat),
            new Model("Gemma 3 1B", "gemma-3-1b-it-Q4_K_M.gguf",
                    "https://huggingface.co/unsloth/gemma-3-1b-it-GGUF/resolve/main/gemma-3-1b-it-Q4_K_M.gguf",
                    769, 16384, R.string.offline_ai_model_fast),
            new Model("Qwen2.5 Coder 0.5B", "qwen2.5-coder-0.5b-instruct-q8_0.gguf",
                    "https://huggingface.co/Qwen/Qwen2.5-Coder-0.5B-Instruct-GGUF/resolve/main/qwen2.5-coder-0.5b-instruct-q8_0.gguf",
                    644, 16384, R.string.offline_ai_model_tiny),
    };

    private static Context app;
    private static Process server;
    private static String serverModel;

    private OfflineAi() {
    }

    public static void init(@Nullable Context context) {
        if (app == null && context != null) app = context.getApplicationContext();
    }

    private static File root() throws IOException {
        if (app == null) throw new IOException("Offline AI isn't set up yet");
        return new File(app.getFilesDir(), "offline-ai");
    }

    private static File binDir() throws IOException {
        return new File(root(), "bin");
    }

    private static File modelsDir() throws IOException {
        return new File(root(), "models");
    }

    public static boolean engineInstalled() {
        try {
            return new File(binDir(), "llama-server").isFile() && new File(binDir(), "libllama.so").isFile();
        } catch (IOException e) {
            return false;
        }
    }

    public static boolean isDownloaded(String file) {
        try {
            return new File(modelsDir(), file).isFile();
        } catch (IOException e) {
            return false;
        }
    }

    /** The downloaded model files (for the model picker of the AI settings). */
    public static List<String> downloadedModels() {
        List<String> list = new ArrayList<>();
        try {
            File[] files = modelsDir().listFiles();
            if (files != null) for (File f : files) if (f.isFile() && f.getName().endsWith(".gguf")) list.add(f.getName());
        } catch (IOException ignored) {
        }
        Collections.sort(list);
        return list;
    }

    @Nullable
    private static Model model(String file) {
        for (Model m : MODELS) if (m.file.equals(file)) return m;
        return null;
    }

    private static boolean supported() {
        for (String abi : Build.SUPPORTED_ABIS) if ("arm64-v8a".equals(abi)) return true;
        return false;
    }

    // ------------------------------------------------------------------ server

    /** Whether a server answers on the port (loaded and ready). */
    public static boolean isRunning() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL("http://127.0.0.1:" + PORT + "/health").openConnection();
            c.setConnectTimeout(800);
            c.setReadTimeout(1500);
            int code = c.getResponseCode();
            c.disconnect();
            return code == 200;
        } catch (Exception e) {
            return false;
        }
    }

    /** Starts the server with {@code modelFile} (or the first downloaded model) unless it already runs with it. */
    public static void ensureRunning(@Nullable String modelFile) throws IOException {
        if (!engineInstalled()) {
            throw new IOException("Offline AI: the engine isn't downloaded yet (AI settings → Offline AI → Download the engine)");
        }
        String file = modelFile;
        if (file == null || !isDownloaded(file)) {
            List<String> downloaded = downloadedModels();
            if (downloaded.isEmpty()) {
                throw new IOException("Offline AI: no model is downloaded yet (AI settings → Offline AI → download a model)");
            }
            file = downloaded.get(0);
        }
        synchronized (OfflineAi.class) {
            boolean ours = server != null && server.isAlive();
            if (isRunning() && (!ours || file.equals(serverModel))) return;
            start(file);
        }
    }

    private static synchronized void start(String file) throws IOException {
        stop();
        File bin = binDir();
        File modelFile = new File(modelsDir(), file);
        File log = new File(root(), "server.log");
        Model m = model(file);
        int context = m != null ? m.context : 8192;
        int threads = Math.max(2, Math.min(6, Runtime.getRuntime().availableProcessors() - 2));
        File exe = new File(bin, "llama-server");
        //noinspection ResultOfMethodCallIgnored
        exe.setExecutable(true, false);
        ProcessBuilder pb = new ProcessBuilder(exe.getAbsolutePath(), "-m", modelFile.getAbsolutePath(),
                "--host", "127.0.0.1", "--port", String.valueOf(PORT), "-c", String.valueOf(context),
                "-t", String.valueOf(threads));
        pb.directory(bin);
        pb.environment().put("LD_LIBRARY_PATH", bin.getAbsolutePath());
        pb.environment().put("HOME", root().getAbsolutePath());
        pb.redirectErrorStream(true);
        pb.redirectOutput(log);
        Process p = pb.start();
        server = p;
        serverModel = file;
        long until = System.currentTimeMillis() + 240_000;
        while (System.currentTimeMillis() < until) {
            if (!p.isAlive()) {
                server = null;
                throw new IOException("Offline AI: the engine stopped (" + p.exitValue() + "): " + tail(log));
            }
            if (isRunning()) return;
            try {
                Thread.sleep(700);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("Offline AI: interrupted while loading the model");
            }
        }
        throw new IOException("Offline AI: the model didn't load in time: " + tail(log));
    }

    public static synchronized void stop() {
        Process p = server;
        server = null;
        serverModel = null;
        if (p != null) p.destroy();
    }

    private static String tail(File log) {
        try {
            byte[] all = java.nio.file.Files.readAllBytes(log.toPath());
            String s = new String(all, StandardCharsets.UTF_8);
            return s.length() > 600 ? s.substring(s.length() - 600) : s;
        } catch (Exception e) {
            return "";
        }
    }

    // ------------------------------------------------------------------ downloads

    public interface Progress {
        /** @param percent 0–100, or -1 when unknown */
        void update(String text, int percent);
    }

    private static String engineUrl() {
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(ENGINE_RELEASES).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("Accept", "application/vnd.github+json");
            if (c.getResponseCode() != 200) return FALLBACK_ENGINE_URL;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = c.getInputStream()) {
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            }
            JSONArray releases = new JSONArray(out.toString("UTF-8"));
            for (int i = 0; i < releases.length(); i++) {
                JSONArray assets = releases.getJSONObject(i).optJSONArray("assets");
                if (assets == null) continue;
                for (int j = 0; j < assets.length(); j++) {
                    JSONObject a = assets.getJSONObject(j);
                    String name = a.optString("name");
                    if (name.endsWith("-bin-android-arm64.tar.gz")) return a.optString("browser_download_url", FALLBACK_ENGINE_URL);
                }
            }
        } catch (Exception ignored) {
        }
        return FALLBACK_ENGINE_URL;
    }

    /** Downloads the llama.cpp engine for Android and keeps the server and its libraries. */
    public static void installEngine(Progress progress, AtomicBoolean cancel) throws IOException {
        if (!supported()) throw new IOException("Offline AI needs a 64-bit ARM phone (arm64-v8a)");
        File root = root();
        if (!root.isDirectory() && !root.mkdirs()) throw new IOException("Can't create " + root);
        progress.update("…", -1);
        String url = engineUrl();
        File archive = new File(root, "engine.tar.gz");
        download(url, archive, progress, cancel, false);
        stop();
        File bin = binDir();
        deleteTree(bin);
        if (!bin.mkdirs()) throw new IOException("Can't create " + bin);
        progress.update("tar", -1);
        try (InputStream in = new GZIPInputStream(new BufferedInputStream(new java.io.FileInputStream(archive), 65536))) {
            extractTar(in, bin, cancel);
        } finally {
            //noinspection ResultOfMethodCallIgnored
            archive.delete();
        }
        if (!new File(bin, "llama-server").isFile()) throw new IOException("The engine archive has no llama-server");
    }

    /** Minimal tar reader: keeps llama-server and the shared libraries, flat in {@code dir}. */
    private static void extractTar(InputStream in, File dir, AtomicBoolean cancel) throws IOException {
        byte[] header = new byte[512];
        String longName = null;
        while (true) {
            if (cancel.get()) throw new IOException("canceled");
            if (!readFully(in, header)) return;
            boolean empty = true;
            for (byte b : header) if (b != 0) {
                empty = false;
                break;
            }
            if (empty) return;
            String name = longName != null ? longName : cString(header, 0, 100);
            longName = null;
            String prefix = cString(header, 345, 155);
            if (!prefix.isEmpty() && name.indexOf('/') < 0) name = prefix + "/" + name;
            long size = Long.parseLong(cString(header, 124, 12).trim().isEmpty() ? "0" : cString(header, 124, 12).trim(), 8);
            char type = (char) header[156];
            long padded = (size + 511) / 512 * 512;
            if (type == 'L') {
                byte[] data = new byte[(int) size];
                if (!readFully(in, data)) return;
                skip(in, padded - size);
                longName = new String(data, StandardCharsets.UTF_8).trim();
                int nul = longName.indexOf('\0');
                if (nul >= 0) longName = longName.substring(0, nul);
                continue;
            }
            String base = name.substring(name.lastIndexOf('/') + 1);
            boolean keep = (type == '0' || type == 0) && (base.equals("llama-server") || base.endsWith(".so"));
            if (keep) {
                File out = new File(dir, base);
                try (OutputStream os = new FileOutputStream(out)) {
                    byte[] buf = new byte[65536];
                    long left = size;
                    while (left > 0) {
                        int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                        if (n < 0) throw new IOException("Truncated engine archive");
                        os.write(buf, 0, n);
                        left -= n;
                    }
                }
                skip(in, padded - size);
                //noinspection ResultOfMethodCallIgnored
                out.setExecutable(true, false);
            } else {
                skip(in, padded);
            }
        }
    }

    private static String cString(byte[] b, int off, int len) {
        int end = off;
        while (end < off + len && b[end] != 0) end++;
        return new String(b, off, end - off, StandardCharsets.UTF_8);
    }

    private static boolean readFully(InputStream in, byte[] buf) throws IOException {
        int read = 0;
        while (read < buf.length) {
            int n = in.read(buf, read, buf.length - read);
            if (n < 0) return false;
            read += n;
        }
        return true;
    }

    private static void skip(InputStream in, long n) throws IOException {
        byte[] buf = new byte[8192];
        while (n > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, n));
            if (r < 0) return;
            n -= r;
        }
    }

    private static void deleteTree(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteTree(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    public static void downloadModel(Model m, Progress progress, AtomicBoolean cancel) throws IOException {
        File dir = modelsDir();
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
        long free = dir.getUsableSpace();
        if (free > 0 && free < (long) m.sizeMb * 1024 * 1024 + 200L * 1024 * 1024) {
            throw new IOException(String.format(Locale.US, "Not enough storage: %d MB free, %d MB needed",
                    free / 1048576, m.sizeMb + 200));
        }
        download(m.url, new File(dir, m.file), progress, cancel, true);
    }

    public static void deleteModel(String file) {
        try {
            if (file.equals(serverModel)) stop();
            //noinspection ResultOfMethodCallIgnored
            new File(modelsDir(), file).delete();
            //noinspection ResultOfMethodCallIgnored
            new File(modelsDir(), file + ".part").delete();
        } catch (IOException ignored) {
        }
    }

    /** Downloads {@code url} to {@code target} (through target.part, resumed when {@code resume}). */
    private static void download(String url, File target, Progress progress, AtomicBoolean cancel, boolean resume) throws IOException {
        File part = new File(target.getPath() + ".part");
        long have = resume && part.isFile() ? part.length() : 0;
        if (!resume) {
            //noinspection ResultOfMethodCallIgnored
            part.delete();
        }
        HttpURLConnection c = null;
        String current = url;
        for (int redirects = 0; redirects < 8; redirects++) {
            c = (HttpURLConnection) new URL(current).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            c.setRequestProperty("User-Agent", "Sketchware-Arena");
            if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String location = c.getHeaderField("Location");
                c.disconnect();
                if (location == null) throw new IOException("Redirect without a location");
                current = new URL(new URL(current), location).toString();
                continue;
            }
            if (code == 416 && have > 0) { // already complete
                c.disconnect();
                if (!part.renameTo(target)) throw new IOException("Can't rename " + part);
                return;
            }
            if (code != 200 && code != 206) {
                c.disconnect();
                throw new IOException("Download failed: HTTP " + code);
            }
            if (code == 200) have = 0;
            break;
        }
        if (c == null) throw new IOException("Too many redirects");
        long length = c.getContentLengthLong();
        long total = length > 0 ? length + have : -1;
        try (InputStream in = c.getInputStream(); RandomAccessFile out = new RandomAccessFile(part, "rw")) {
            out.setLength(have);
            out.seek(have);
            byte[] buf = new byte[262144];
            long done = have;
            long lastReport = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                if (cancel.get()) throw new IOException("canceled");
                out.write(buf, 0, n);
                done += n;
                long now = System.currentTimeMillis();
                if (now - lastReport > 400) {
                    lastReport = now;
                    progress.update(String.format(Locale.US, "%d / %s MB", done / 1048576,
                            total > 0 ? String.valueOf(total / 1048576) : "?"), total > 0 ? (int) (done * 100 / total) : -1);
                }
            }
        } finally {
            c.disconnect();
        }
        if (target.exists()) //noinspection ResultOfMethodCallIgnored
            target.delete();
        if (!part.renameTo(target)) throw new IOException("Can't rename " + part);
    }

    // ------------------------------------------------------------------ the sheet

    /** "Offline AI": download the engine and a model, start / stop, and use it as the AI of Sketchware. */
    public static void showSheet(Activity activity, @Nullable Runnable onUse) {
        init(activity);
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        NestedScrollView scroll = new NestedScrollView(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        box.setPadding(pad, dp(activity, 16), pad, dp(activity, 20));
        scroll.addView(box);
        sheet.setContentView(scroll);
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.getBehavior().setSkipCollapsed(true);

        TextView title = new TextView(activity);
        title.setText(R.string.offline_ai_title);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        TextView info = new TextView(activity);
        info.setText(R.string.offline_ai_info);
        info.setAlpha(0.8f);
        info.setPadding(0, dp(activity, 6), 0, dp(activity, 8));
        box.addView(info);
        TextView status = new TextView(activity);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(status);
        LinearProgressIndicator bar = new LinearProgressIndicator(activity);
        bar.setVisibility(View.GONE);
        box.addView(bar);
        TextView progressText = new TextView(activity);
        progressText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        progressText.setVisibility(View.GONE);
        box.addView(progressText);

        MaterialButton engine = new MaterialButton(activity);
        engine.setIconResource(R.drawable.ic_mtrl_download);
        box.addView(engine);
        MaterialButton server = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        box.addView(server);
        MaterialButton cancelButton = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        cancelButton.setText(android.R.string.cancel);
        cancelButton.setVisibility(View.GONE);
        box.addView(cancelButton);

        TextView modelsTitle = new TextView(activity);
        modelsTitle.setText(R.string.offline_ai_models);
        modelsTitle.setTypeface(Typeface.DEFAULT_BOLD);
        modelsTitle.setPadding(0, dp(activity, 14), 0, dp(activity, 4));
        box.addView(modelsTitle);
        LinearLayout models = new LinearLayout(activity);
        models.setOrientation(LinearLayout.VERTICAL);
        box.addView(models);

        SharedPreferences prefs = activity.getSharedPreferences("ai_assistant", Context.MODE_PRIVATE);
        AtomicBoolean busy = new AtomicBoolean();
        AtomicBoolean cancel = new AtomicBoolean();
        Runnable[] refresh = new Runnable[1];
        cancelButton.setOnClickListener(v -> cancel.set(true));
        sheet.setOnDismissListener(d -> cancel.set(true));

        java.util.function.BiConsumer<Runnable, java.util.concurrent.Callable<Void>> runTask = (after, task) -> {
            if (!busy.compareAndSet(false, true)) return;
            cancel.set(false);
            bar.setVisibility(View.VISIBLE);
            bar.setIndeterminate(true);
            progressText.setVisibility(View.VISIBLE);
            progressText.setText("…");
            cancelButton.setVisibility(View.VISIBLE);
            new Thread(() -> {
                String error = null;
                try {
                    task.call();
                } catch (Exception e) {
                    error = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                String finalError = error;
                MAIN.post(() -> {
                    busy.set(false);
                    if (activity.isFinishing()) return;
                    bar.setVisibility(View.GONE);
                    cancelButton.setVisibility(View.GONE);
                    progressText.setVisibility(finalError == null ? View.GONE : View.VISIBLE);
                    if (finalError != null) progressText.setText("❌ " + finalError);
                    refresh[0].run();
                    if (finalError == null && after != null) after.run();
                });
            }, "offline-ai").start();
        };
        Progress progress = (text, percent) -> MAIN.post(() -> {
            progressText.setText(text);
            if (percent >= 0) {
                bar.setIndeterminate(false);
                bar.setProgressCompat(percent, true);
            } else {
                bar.setIndeterminate(true);
            }
        });

        Runnable use = () -> {
            String selected = prefs.getString("model_OFFLINE", DEFAULT_MODEL);
            if (!isDownloaded(selected)) {
                List<String> downloaded = downloadedModels();
                if (!downloaded.isEmpty()) selected = downloaded.get(0);
            }
            prefs.edit().putString("provider", AiClient.Provider.OFFLINE.name())
                    .putString("model_OFFLINE", selected)
                    .putString("key_OFFLINE", "local")
                    .putString("base_OFFLINE", BASE_URL).apply();
            pro.sketchware.utility.SketchwareUtil.toast(activity.getString(R.string.offline_ai_now_used));
            if (onUse != null) onUse.run();
        };

        refresh[0] = () -> {
            boolean installed = engineInstalled();
            String current = prefs.getString("model_OFFLINE", DEFAULT_MODEL);
            boolean used = AiClient.Provider.OFFLINE.name().equals(prefs.getString("provider", ""));
            status.setText(activity.getString(R.string.offline_ai_status,
                    activity.getString(installed ? R.string.offline_ai_engine_ready : R.string.offline_ai_engine_missing),
                    activity.getString(server_alive() ? R.string.offline_ai_running : R.string.offline_ai_stopped),
                    used ? activity.getString(R.string.offline_ai_used, current) : activity.getString(R.string.offline_ai_not_used)));
            engine.setText(installed ? R.string.offline_ai_engine_update : R.string.offline_ai_engine_download);
            server.setText(server_alive() ? R.string.offline_ai_stop : R.string.offline_ai_start);
            server.setEnabled(installed && !downloadedModels().isEmpty());
            models.removeAllViews();
            for (Model m : MODELS) {
                LinearLayout row = new LinearLayout(activity);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(0, dp(activity, 6), 0, dp(activity, 6));
                TextView name = new TextView(activity);
                boolean downloaded = isDownloaded(m.file);
                name.setText((m.file.equals(current) && used ? "● " : "") + m.label + "  ·  " + m.sizeMb + " MB"
                        + (downloaded ? "  ✓" : ""));
                name.setTypeface(Typeface.DEFAULT_BOLD);
                row.addView(name);
                TextView note = new TextView(activity);
                note.setText(m.noteRes);
                note.setAlpha(0.75f);
                note.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
                row.addView(note);
                LinearLayout buttons = new LinearLayout(activity);
                buttons.setOrientation(LinearLayout.HORIZONTAL);
                if (downloaded) {
                    MaterialButton useButton = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
                    useButton.setText(R.string.offline_ai_use);
                    useButton.setOnClickListener(v -> {
                        prefs.edit().putString("model_OFFLINE", m.file).apply();
                        if (!engineInstalled()) {
                            pro.sketchware.utility.SketchwareUtil.toast(activity.getString(R.string.offline_ai_engine_missing));
                            return;
                        }
                        use.run();
                        refresh[0].run();
                    });
                    buttons.addView(useButton);
                    MaterialButton delete = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
                    delete.setText(R.string.offline_ai_delete);
                    delete.setOnClickListener(v -> new MaterialAlertDialogBuilder(activity)
                            .setTitle(m.label)
                            .setMessage(R.string.offline_ai_delete_confirm)
                            .setPositiveButton(R.string.offline_ai_delete, (d, w) -> {
                                deleteModel(m.file);
                                refresh[0].run();
                            })
                            .setNegativeButton(android.R.string.cancel, null)
                            .show());
                    buttons.addView(delete);
                } else {
                    MaterialButton download = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
                    download.setText(R.string.offline_ai_download);
                    download.setOnClickListener(v -> runTask.accept(() -> {
                        prefs.edit().putString("model_OFFLINE", m.file).apply();
                        if (engineInstalled()) use.run();
                    }, () -> {
                        downloadModel(m, progress, cancel);
                        return null;
                    }));
                    buttons.addView(download);
                }
                row.addView(buttons);
                models.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
        };
        engine.setOnClickListener(v -> runTask.accept(() -> {
            if (!downloadedModels().isEmpty()) use.run();
        }, () -> {
            installEngine(progress, cancel);
            return null;
        }));
        server.setOnClickListener(v -> {
            if (server_alive()) {
                stop();
                refresh[0].run();
                return;
            }
            runTask.accept(null, () -> {
                progress.update(activity.getString(R.string.offline_ai_loading), -1);
                ensureRunning(prefs.getString("model_OFFLINE", DEFAULT_MODEL));
                return null;
            });
        });
        refresh[0].run();
        sheet.show();
    }

    private static boolean server_alive() {
        Process p = server;
        return p != null && p.isAlive();
    }

    private static int dp(Context context, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.getResources().getDisplayMetrics());
    }
}
