package pro.sketchware.ai.agent;

import android.content.Context;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.util.Locale;

import pro.sketchware.ai.AiClient;

/**
 * opencode (https://opencode.ai, the open source coding agent) as an engine of the AI Agent chat.
 * <p>
 * It is installed in the embedded Ubuntu of Terminal Android ({@link #installCommand}, run visibly in the terminal)
 * and then run headless by the agent chat in the project's workspace:
 * {@code opencode run --format json [--auto] [-m provider/model] [--session id] "<prompt>"}. Its JSON events
 * (text, reasoning, tool_use, step_start, error) are shown in the chat as answers and terminal cards.
 * <p>
 * The model comes from the AI Assistant settings (provider + key passed as environment variables, a custom
 * OpenAI-compatible endpoint as a generated config) or from opencode's own login ({@code opencode auth login}).
 */
public final class OpencodeAgent {

    /** Model id prefix of the custom OpenAI-compatible provider generated from the AI settings. */
    static final String CUSTOM_ID = "sketchware";
    /** Inside Ubuntu: /root is filesDir/ubuntu-home. */
    private static final String DIR_IN_UBUNTU = "/root/.sketchware/opencode";

    private OpencodeAgent() {
    }

    public interface Listener {
        /** A text part of opencode's answer (reader thread). */
        void onText(String text);

        /** A reasoning part. */
        void onThinking(String text);

        /** A tool call finished: {@code label} is the command (bash) or "⚙ tool · target". */
        void onTool(String label, String output, int exit);

        /** A new step of the agent started (1, 2, …). */
        void onStep(int step);

        /** An error event of opencode. */
        void onError(String message);

        /**
         * The connection to the AI provider dropped (ECONNRESET, timeout, 5xx, …): opencode is started again in the
         * same session after {@code waitSec} seconds ({@code attempt} of {@code max}).
         */
        default void onReconnect(String cause, int attempt, int max, int waitSec) {
        }

        /** opencode reported the id of its session (reader thread): save it right away, it may crash later. */
        default void onSession(String sessionId) {
        }
    }

    /**
     * A new session title for one chat ("Sketchware &lt;project&gt; &lt;tag&gt; #&lt;random&gt;"): opencode sessions
     * get it, so the chat's session can be found again ({@link #findSession}) when opencode hung or crashed
     * before it said its id.
     */
    public static String newSessionTitle(String scId, String tag) {
        String random = Long.toString(Math.abs(new java.util.Random().nextLong()) % 2176782336L, 36);
        return "Sketchware " + scId + " " + tag + " #" + random;
    }

    private static final String LIST_SCRIPT = """
            #!/bin/bash
            OC=""
            for c in "$(command -v opencode 2>/dev/null)" /root/.opencode/bin/opencode /usr/local/bin/opencode /root/.local/bin/opencode; do
              if [ -n "$c" ] && [ -x "$c" ]; then OC="$c"; break; fi
            done
            [ -z "$OC" ] && exit 127
            export OPENCODE_DISABLE_AUTOUPDATE=1
            exec "$OC" session list --format json -n 100 </dev/null 2>/dev/null
            """;

    /**
     * The newest opencode session of the workspace with this title (see {@link #newSessionTitle}), or null.
     * Blocking (a short opencode call in Ubuntu).
     */
    @Nullable
    public static String findSession(Context context, AgentShell shell, AgentWorkspace workspace, @Nullable String title) {
        if (title == null || title.isEmpty()) return null;
        try {
            File d = dir(context);
            if (!d.isDirectory() && !d.mkdirs()) return null;
            Files.write(new File(d, "list.sh").toPath(), LIST_SCRIPT.getBytes(StandardCharsets.UTF_8));
            AgentShell.Result r = shell.run("bash " + DIR_IN_UBUNTU + "/list.sh", workspace.dir, workspace.binds(), 60, null);
            String out = r.output == null ? "" : r.output;
            int start = out.indexOf('[');
            int end = out.lastIndexOf(']');
            if (start < 0 || end <= start) return null;
            org.json.JSONArray list = new org.json.JSONArray(out.substring(start, end + 1));
            String best = null;
            long bestTime = Long.MIN_VALUE;
            for (int i = 0; i < list.length(); i++) {
                JSONObject s = list.optJSONObject(i);
                if (s == null || !title.equals(s.optString("title", "").trim())) continue;
                String id = s.optString("id", "");
                if (id.isEmpty()) continue;
                long time = s.optLong("updated", s.optLong("updatedAt", 0));
                JSONObject t = s.optJSONObject("time");
                if (t != null) time = Math.max(time, t.optLong("updated", t.optLong("created", 0)));
                if (best == null || time > bestTime) { // the list is newest first: equal times keep the first
                    best = id;
                    bestTime = time;
                }
            }
            return best;
        } catch (Exception e) {
            return null;
        }
    }

    /** Stop check of the caller (the user pressed Stop). */
    public interface StopCheck {
        boolean stopped();
    }

    /** Reconnect attempts after a dropped connection, and the waits between them (seconds). */
    private static final int[] RECONNECT_WAITS = {3, 10, 20, 40, 60};

    /** Network / provider errors that are worth retrying (lower case). */
    private static final String[] NETWORK_ERRORS = {
            "econnreset", "socket connection was closed", "socket hang up", "etimedout", "econnrefused",
            "econnaborted", "epipe", "enetunreach", "ehostunreach", "enetdown", "eai_again", "enotfound",
            "fetch failed", "network error", "networkerror", "connection reset", "connection closed",
            "connection error", "unable to connect", "connectionrefused", "timed out", "timeout error",
            "bad gateway", "service unavailable", "gateway timeout", "overloaded", "rate limit", "too many requests",
            "status 429", "status code 429", "status 502", "status 503", "status 504", " 429 ", " 502 ", " 503 ", " 504 ",
            "transport:"
    };

    static boolean isNetworkError(String text) {
        String t = " " + text.toLowerCase(Locale.ROOT) + " ";
        for (String e : NETWORK_ERRORS) if (t.contains(e)) return true;
        return false;
    }

    private static final String RESUME_PROMPT = "The connection to the AI provider dropped in the middle of your work "
            + "(%s). Continue the same task exactly where you stopped: check what is already done in the files, don't "
            + "redo finished steps, then finish with your summary.";

    /**
     * {@link #run} that survives dropped connections: on a network error (ECONNRESET, socket closed, timeouts, 5xx,
     * rate limits) opencode is started again in the same session with "continue where you stopped", up to 5 times
     * with growing waits. The texts of all attempts are kept in the result.
     */
    public static Result runWithReconnect(Context context, AgentShell shell, AgentWorkspace workspace, String prompt,
                                          @Nullable String session, @Nullable AiClient settings, @Nullable String model,
                                          long timeoutSec, Listener listener, StopCheck stop) {
        return runWithReconnect(context, shell, workspace, prompt, session, settings, model, timeoutSec, listener, stop, null);
    }

    /** @param title title of a new session ({@link #newSessionTitle}), to find it again after a crash */
    public static Result runWithReconnect(Context context, AgentShell shell, AgentWorkspace workspace, String prompt,
                                          @Nullable String session, @Nullable AiClient settings, @Nullable String model,
                                          long timeoutSec, Listener listener, StopCheck stop, @Nullable String title) {
        StringBuilder earlierText = new StringBuilder();
        String currentPrompt = prompt;
        String currentSession = session;
        Result r = null;
        for (int attempt = 0; ; attempt++) {
            r = run(context, shell, workspace, currentPrompt, currentSession, settings, model, timeoutSec, listener, title);
            if (r.sessionId == null && currentSession == null && title != null && !r.notInstalled && !stop.stopped()) {
                // opencode hung / crashed before it said its session: find it by its title
                String found = findSession(context, shell, workspace, title);
                if (found != null) {
                    r.sessionId = found;
                    listener.onSession(found);
                }
            }
            if (earlierText.length() > 0) {
                String now = r.text.toString();
                r.text.setLength(0);
                r.text.append(earlierText);
                if (!now.trim().isEmpty()) r.text.append("\n\n").append(now);
                if (r.lastText.trim().isEmpty()) r.lastText = lastParagraph(earlierText.toString());
            }
            if (r.notInstalled || r.sessionMissing || r.timedOut || stop.stopped()) return r;
            String errors = r.errors.toString();
            boolean network = !errors.trim().isEmpty() ? isNetworkError(errors)
                    : r.exitCode != 0 && isNetworkError(r.raw.toString());
            if (!network) return r;
            r.networkError = true;
            if (attempt >= RECONNECT_WAITS.length) return r;
            int wait = RECONNECT_WAITS[attempt];
            String cause = firstLine(errors.trim().isEmpty() ? r.raw.toString() : errors);
            listener.onReconnect(cause, attempt + 1, RECONNECT_WAITS.length, wait);
            for (int i = 0; i < wait * 10 && !stop.stopped(); i++) {
                try {
                    Thread.sleep(100);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return r;
                }
            }
            if (stop.stopped()) return r;
            earlierText.setLength(0);
            earlierText.append(r.text);
            if (r.sessionId != null) currentSession = r.sessionId;
            // with a session opencode has the conversation: just continue; without one the task is sent again
            currentPrompt = currentSession != null ? String.format(Locale.ROOT, RESUME_PROMPT, cut(cause, 200)) : prompt;
        }
    }

    private static String firstLine(String s) {
        for (String line : s.split("\n")) if (!line.trim().isEmpty()) return line.trim();
        return s.trim();
    }

    private static String lastParagraph(String s) {
        String[] parts = s.trim().split("\n\n");
        return parts.length == 0 ? "" : parts[parts.length - 1].trim();
    }

    private static String cut(String s, int max) {
        return s.length() > max ? s.substring(0, max) + "…" : s;
    }

    public static final class Result {
        public int exitCode;
        public boolean timedOut;
        public boolean notInstalled;
        public boolean sessionMissing;
        /** the run ended because the connection to the AI provider dropped (also after the reconnect attempts) */
        public boolean networkError;
        @Nullable
        public String sessionId;
        @Nullable
        public String version;
        /** All text parts of the answer. */
        public final StringBuilder text = new StringBuilder();
        /** The last text part (the final answer of the run). */
        public String lastText = "";
        public final StringBuilder errors = new StringBuilder();
        /** Output that wasn't a JSON event (opencode's log / error messages). */
        public final StringBuilder raw = new StringBuilder();

        /** Why the run failed, for the failure card. */
        public String cause() {
            String e = errors.toString().trim();
            String r = raw.toString().trim();
            if (r.length() > 3000) r = "…" + r.substring(r.length() - 3000);
            String out = e.isEmpty() ? r : r.isEmpty() ? e : e + "\n" + r;
            if (timedOut) out = "timeout\n" + out;
            return out.isEmpty() ? "exit " + exitCode : out;
        }
    }

    // ------------------------------------------------------------------ paths

    private static File home(Context context) {
        return new File(context.getFilesDir(), "ubuntu-home");
    }

    private static File rootfs(Context context) {
        return new File(context.getFilesDir(), "ubuntu-rootfs");
    }

    /** filesDir/ubuntu-home/.sketchware/opencode = /root/.sketchware/opencode inside Ubuntu. */
    private static File dir(Context context) {
        return new File(home(context), ".sketchware/opencode");
    }

    private static boolean exists(File f) {
        // /usr/local/bin/opencode is a link to /root/…: it only resolves inside Ubuntu
        return Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS);
    }

    /** Whether the opencode CLI is installed in the Ubuntu of Terminal Android. */
    public static boolean isInstalled(Context context) {
        if (!AgentShell.isUbuntuInstalled(context)) return false;
        File h = home(context);
        File r = rootfs(context);
        return exists(new File(h, ".opencode/bin/opencode")) || exists(new File(r, "usr/local/bin/opencode"))
                || exists(new File(r, "usr/bin/opencode")) || exists(new File(h, ".local/bin/opencode"))
                || exists(new File(r, "root/.opencode/bin/opencode"));
    }

    // ------------------------------------------------------------------ install (Terminal Android)

    static final String INSTALL_SCRIPT = """
            #!/bin/bash
            # Installs opencode (https://opencode.ai) in this Ubuntu for the AI Agent of Sketchware.
            step() { printf '\\n\\033[1;36m==> %s\\033[0m\\n' "$1"; }
            ok() { printf '\\033[1;32m✓ %s\\033[0m\\n' "$1"; }
            fail() { printf '\\n\\033[1;31m✗ %s\\033[0m\\n' "$1"; exit 1; }
            export HOME=/root
            cd /root || fail "No /root"

            NEED=""
            for t in curl tar gzip git; do command -v "$t" >/dev/null 2>&1 || NEED="$NEED $t"; done
            command -v rg >/dev/null 2>&1 || NEED="$NEED ripgrep"
            if [ -n "$NEED" ]; then
              step "Installing:$NEED"
              apt-get update || { rm -rf /var/lib/apt/lists/partial/* /var/cache/apt/*.bin; apt-get update; } \\
                || fail "apt-get update failed (check the internet connection)"
              apt-get install -y $NEED ca-certificates || apt-get install -y curl tar gzip ca-certificates \\
                || fail "apt-get install failed"
            fi

            case "$(uname -m)" in
              aarch64|arm64) ARCH=arm64 ;;
              x86_64|amd64) ARCH=x64 ;;
              *) fail "opencode has no Linux build for $(uname -m) (it needs a 64-bit ARM or x86 phone)" ;;
            esac

            find_oc() {
              OC=""
              for c in /root/.opencode/bin/opencode /root/.local/bin/opencode "$(command -v opencode 2>/dev/null)"; do
                if [ -n "$c" ] && [ -x "$c" ] && [ "$c" != /usr/local/bin/opencode ]; then OC="$(readlink -f "$c")"; return 0; fi
              done
              return 1
            }

            step "Installing opencode with the official installer"
            for url in https://opencode.ai/v2/install https://opencode.ai/install; do
              if curl -fsSL "$url" -o /tmp/opencode-install.sh; then
                bash /tmp/opencode-install.sh </dev/null && break
              fi
            done
            rm -f /tmp/opencode-install.sh

            if ! find_oc; then
              step "Installer didn't work: downloading the Linux $ARCH binary"
              mkdir -p /root/.opencode/bin /tmp/opencode-dl
              curl -fL --progress-bar -o /tmp/opencode-dl/oc.tar.gz \\
                "https://opencode.ai/update/api/latest/cli/opencode/opencode-linux-$ARCH.tar.gz" \\
                || fail "Download failed (check the internet connection)"
              tar -xzf /tmp/opencode-dl/oc.tar.gz -C /tmp/opencode-dl || fail "Couldn't unpack opencode"
              BIN=$(find /tmp/opencode-dl -type f -name opencode | head -1)
              [ -n "$BIN" ] || fail "No opencode binary in the download"
              install -m 755 "$BIN" /root/.opencode/bin/opencode || fail "Couldn't install the binary"
              rm -rf /tmp/opencode-dl
              find_oc || fail "opencode wasn't installed"
            fi

            ln -sf "$OC" /usr/local/bin/opencode 2>/dev/null
            grep -q '.opencode/bin' /root/.bashrc 2>/dev/null || echo 'export PATH="$HOME/.opencode/bin:$PATH"' >> /root/.bashrc
            export PATH="$(dirname "$OC"):$PATH"

            step "Checking opencode"
            VER=$("$OC" --version 2>&1 | tail -1)
            if [ -z "$VER" ]; then
              fail "opencode is installed in $OC but doesn't start in this Ubuntu"
            fi
            ok "opencode $VER installed: $OC"
            echo
            echo "Use it from the AI Agent chat: Engine → opencode."
            echo "It uses the provider and key of the AI Assistant settings, or your own opencode login:"
            echo "  opencode auth login      (sign in to a provider)"
            echo "  opencode models          (list the models you can use)"
            echo "You can also use opencode here directly: cd to a project and run  opencode"
            """;

    /** Writes the install script and returns the command that runs it in Terminal Android. */
    public static String installCommand(Context context) throws IOException {
        File d = dir(context);
        if (!d.isDirectory() && !d.mkdirs()) throw new IOException("Can't create " + d);
        File script = new File(d, "install.sh");
        Files.write(script.toPath(), INSTALL_SCRIPT.getBytes(StandardCharsets.UTF_8));
        return "clear; bash " + DIR_IN_UBUNTU + "/install.sh";
    }

    // ------------------------------------------------------------------ model

    /** opencode provider id for the AI settings, null when opencode can't use them (Manus). */
    @Nullable
    static String providerId(@Nullable AiClient c) {
        if (c == null) return null;
        if (c.provider != AiClient.Provider.CUSTOM && c.provider != AiClient.Provider.COPILOT
                && c.provider.openAiCompatible() && c.baseUrl != null
                && !c.baseUrl.trim().isEmpty() && !strip(c.baseUrl).equals(strip(c.provider.defaultBaseUrl))) {
            return CUSTOM_ID; // an own endpoint for an OpenAI-compatible provider (proxy, …)
        }
        return switch (c.provider) {
            case OPENAI -> "openai";
            case GEMINI -> "google";
            case ANTHROPIC -> "anthropic";
            case OPENROUTER -> "openrouter";
            case GROQ -> "groq";
            case DEEPSEEK -> "deepseek";
            case COPILOT -> "github-copilot";
            case CUSTOM, OFFLINE, ARENA -> CUSTOM_ID;
            case MANUS -> null;
        };
    }

    private static String strip(String url) {
        String u = url.trim();
        while (u.endsWith("/")) u = u.substring(0, u.length() - 1);
        if (u.endsWith("/chat/completions")) u = u.substring(0, u.length() - "/chat/completions".length());
        return u;
    }

    private static String modelOf(AiClient c) {
        return c.model == null || c.model.trim().isEmpty() ? c.provider.defaultModel : c.model.trim();
    }

    /**
     * The model reference opencode gets with -m: the user's override, the AI settings' model, or null (opencode's
     * own default).
     */
    @Nullable
    public static String modelRef(@Nullable AiClient settings, @Nullable String override) {
        if (override != null && !override.trim().isEmpty()) return override.trim();
        String id = providerId(settings);
        return id == null ? null : id + "/" + modelOf(settings);
    }

    private static String q(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private static void export(StringBuilder sb, String name, @Nullable String value) {
        if (value == null || value.isEmpty()) return;
        sb.append("export ").append(name).append('=').append(q(value)).append('\n');
    }

    // ------------------------------------------------------------------ run

    private static final String RUN_SCRIPT = """
            #!/bin/bash
            D=/root/.sketchware/opencode
            OC=""
            for c in "$(command -v opencode 2>/dev/null)" /root/.opencode/bin/opencode /usr/local/bin/opencode /root/.local/bin/opencode; do
              if [ -n "$c" ] && [ -x "$c" ]; then OC="$c"; break; fi
            done
            if [ -z "$OC" ]; then echo "SKETCHWARE_OPENCODE_MISSING"; exit 127; fi
            export PATH="$(dirname "$(readlink -f "$OC")"):$PATH"
            [ -f "$D/env" ] && . "$D/env"
            rm -f "$D/env"
            export OPENCODE_DISABLE_AUTOUPDATE=1
            VER=$("$OC" --version 2>/dev/null | grep -oE '[0-9]+\\.[0-9]+\\.[0-9]+' | head -1)
            echo "SKETCHWARE_OPENCODE_VERSION ${VER:-unknown}"
            MAJOR=${VER%%.*}
            if [ -n "$SKW_OC_CUSTOM" ]; then
              if [ "${MAJOR:-2}" -ge 2 ] 2>/dev/null; then CFG="$D/custom-v2.json"; else CFG="$D/custom-v1.json"; fi
              export OPENCODE_CONFIG="$CFG"
              export OPENCODE_CONFIG_CONTENT="$(cat "$CFG")"
            fi
            HELP=$("$OC" run --help 2>&1)
            ARGS=(run --format json)
            if printf '%s' "$HELP" | grep -q -- '--auto'; then ARGS+=(--auto)
            elif printf '%s' "$HELP" | grep -q -- '--dangerously-skip-permissions'; then ARGS+=(--dangerously-skip-permissions)
            fi
            [ -n "$SKW_OC_MODEL" ] && ARGS+=(-m "$SKW_OC_MODEL")
            [ -n "$SKW_OC_SESSION" ] && ARGS+=(--session "$SKW_OC_SESSION")
            if [ -z "$SKW_OC_SESSION" ] && [ -n "$SKW_OC_TITLE" ] && printf '%s' "$HELP" | grep -q -- '--title'; then
              ARGS+=(--title "$SKW_OC_TITLE")
            fi
            PROMPT="$(cat "$D/prompt.md")"
            exec "$OC" "${ARGS[@]}" "$PROMPT" </dev/null
            """;

    /**
     * Runs one opencode turn in the workspace and waits for it.
     *
     * @param settings the AI Assistant settings (provider, key, model) or null for opencode's own login
     * @param model    the -m model reference, or null
     */
    public static Result run(Context context, AgentShell shell, AgentWorkspace workspace, String prompt,
                             @Nullable String session, @Nullable AiClient settings, @Nullable String model,
                             long timeoutSec, Listener listener) {
        return run(context, shell, workspace, prompt, session, settings, model, timeoutSec, listener, null);
    }

    public static Result run(Context context, AgentShell shell, AgentWorkspace workspace, String prompt,
                             @Nullable String session, @Nullable AiClient settings, @Nullable String model,
                             long timeoutSec, Listener listener, @Nullable String title) {
        Result result = new Result();
        File d = dir(context);
        try {
            if (!d.isDirectory() && !d.mkdirs()) throw new IOException("Can't create " + d);
            StringBuilder env = new StringBuilder();
            String id = providerId(settings);
            if (settings != null && id != null) {
                String key = settings.apiKey == null ? "" : settings.apiKey.trim();
                switch (id) {
                    case "openai" -> export(env, "OPENAI_API_KEY", key);
                    case "google" -> {
                        export(env, "GOOGLE_GENERATIVE_AI_API_KEY", key);
                        export(env, "GEMINI_API_KEY", key);
                    }
                    case "anthropic" -> export(env, "ANTHROPIC_API_KEY", key);
                    case "openrouter" -> export(env, "OPENROUTER_API_KEY", key);
                    case "groq" -> export(env, "GROQ_API_KEY", key);
                    case "deepseek" -> export(env, "DEEPSEEK_API_KEY", key);
                    case "github-copilot" -> writeCopilotAuth(context, key);
                    default -> {
                        export(env, "SKW_OC_KEY", key.isEmpty() ? "none" : key);
                        export(env, "SKW_OC_CUSTOM", "1");
                        writeCustomConfigs(d, strip(settings.baseUrl == null || settings.baseUrl.trim().isEmpty()
                                ? settings.provider.defaultBaseUrl : settings.baseUrl), modelOf(settings));
                    }
                }
            }
            export(env, "SKW_OC_MODEL", model);
            export(env, "SKW_OC_SESSION", session);
            export(env, "SKW_OC_TITLE", title);
            File envFile = new File(d, "env");
            Files.write(envFile.toPath(), env.toString().getBytes(StandardCharsets.UTF_8));
            //noinspection ResultOfMethodCallIgnored
            envFile.setReadable(false, false);
            //noinspection ResultOfMethodCallIgnored
            envFile.setReadable(true, true);
            Files.write(new File(d, "prompt.md").toPath(), prompt.getBytes(StandardCharsets.UTF_8));
            Files.write(new File(d, "run.sh").toPath(), RUN_SCRIPT.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            result.exitCode = -2;
            result.errors.append("Couldn't prepare opencode: ").append(e.getMessage());
            return result;
        }
        int[] steps = {0};
        AgentShell.Result r;
        // the screen turning off (Doze / Wi-Fi sleep) cuts opencode's connection to the AI provider after a while
        android.os.PowerManager.WakeLock wakeLock = null;
        android.net.wifi.WifiManager.WifiLock wifiLock = null;
        try {
            android.os.PowerManager pm = (android.os.PowerManager) context.getApplicationContext()
                    .getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                wakeLock = pm.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "sketchware:opencode");
                wakeLock.setReferenceCounted(false);
                wakeLock.acquire(Math.max(60, timeoutSec + 60) * 1000L);
            }
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) context.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                //noinspection deprecation
                wifiLock = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "sketchware:opencode");
                wifiLock.setReferenceCounted(false);
                wifiLock.acquire();
            }
        } catch (Throwable ignored) {
            // locks are best effort
        }
        try {
            r = shell.run("bash " + DIR_IN_UBUNTU + "/run.sh", workspace.dir, workspace.binds(), timeoutSec,
                    line -> onLine(line, result, steps, listener));
        } finally {
            try {
                if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
                if (wifiLock != null && wifiLock.isHeld()) wifiLock.release();
            } catch (Throwable ignored) {
            }
        }
        //noinspection ResultOfMethodCallIgnored
        new File(d, "env").delete();
        result.exitCode = r.exitCode;
        result.timedOut = r.timedOut;
        String all = (result.raw + "\n" + result.errors).toLowerCase(Locale.ROOT);
        if (session != null && all.contains("session") && (all.contains("not found") || all.contains("notfound")
                || all.contains("does not exist") || all.contains("no session"))) {
            result.sessionMissing = true;
        }
        return result;
    }

    /**
     * Sketchware Arena: GitHub Copilot in opencode. opencode keeps its logins in ~/.local/share/opencode/auth.json;
     * the GitHub token of the AI settings' device login is written there for its built-in "github-copilot" provider
     * (opencode gets the Copilot token itself), the other logins of the file are kept.
     */
    private static void writeCopilotAuth(Context context, String githubToken) throws Exception {
        if (githubToken == null || githubToken.isEmpty()) throw new IOException("Log in with GitHub first (AI settings → GitHub Copilot)");
        File file = new File(home(context), ".local/share/opencode/auth.json");
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) throw new IOException("Can't create " + parent);
        JSONObject auth;
        try {
            auth = file.isFile() ? new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)) : new JSONObject();
        } catch (Exception e) {
            auth = new JSONObject();
        }
        JSONObject current = auth.optJSONObject("github-copilot");
        if (current != null && githubToken.equals(current.optString("refresh"))) return; // opencode refreshes its access token
        auth.put("github-copilot", new JSONObject().put("type", "oauth").put("refresh", githubToken)
                .put("access", "").put("expires", 0));
        Files.write(file.toPath(), auth.toString(2).getBytes(StandardCharsets.UTF_8));
        //noinspection ResultOfMethodCallIgnored
        file.setReadable(false, false);
        //noinspection ResultOfMethodCallIgnored
        file.setReadable(true, true);
    }

    private static void writeCustomConfigs(File d, String baseUrl, String model) throws Exception {
        // opencode 2.x: "providers" with a package + settings; 1.x: "provider" with an AI SDK npm package + options
        JSONObject v2 = new JSONObject().put("providers", new JSONObject().put(CUSTOM_ID, new JSONObject()
                .put("name", "Sketchware AI")
                .put("env", new org.json.JSONArray().put("SKW_OC_KEY"))
                .put("package", "@opencode/ai/providers/openai-compatible")
                .put("settings", new JSONObject().put("baseURL", baseUrl))
                .put("models", new JSONObject().put(model, new JSONObject().put("name", model)))));
        JSONObject v1 = new JSONObject().put("$schema", "https://opencode.ai/config.json")
                .put("provider", new JSONObject().put(CUSTOM_ID, new JSONObject()
                        .put("npm", "@ai-sdk/openai-compatible")
                        .put("name", "Sketchware AI")
                        .put("options", new JSONObject().put("baseURL", baseUrl).put("apiKey", "{env:SKW_OC_KEY}"))
                        .put("models", new JSONObject().put(model, new JSONObject().put("name", model)))));
        Files.write(new File(d, "custom-v2.json").toPath(), v2.toString(2).getBytes(StandardCharsets.UTF_8));
        Files.write(new File(d, "custom-v1.json").toPath(), v1.toString(2).getBytes(StandardCharsets.UTF_8));
    }

    private static void onLine(String line, Result result, int[] steps, Listener listener) {
        String t = line.trim();
        if (t.isEmpty()) return;
        if (t.equals("SKETCHWARE_OPENCODE_MISSING")) {
            result.notInstalled = true;
            return;
        }
        if (t.startsWith("SKETCHWARE_OPENCODE_VERSION ")) {
            result.version = t.substring("SKETCHWARE_OPENCODE_VERSION ".length()).trim();
            return;
        }
        JSONObject event = null;
        if (t.startsWith("{")) {
            try {
                event = new JSONObject(t);
            } catch (Exception ignored) {
            }
        }
        if (event == null || !event.has("type")) {
            synchronized (result.raw) {
                result.raw.append(stripAnsi(line)).append('\n');
                if (result.raw.length() > 20000) result.raw.delete(0, result.raw.length() - 20000);
            }
            return;
        }
        String sid = event.optString("sessionID", "");
        JSONObject part = event.optJSONObject("part");
        if (sid.isEmpty() && part != null) sid = part.optString("sessionID", "");
        if (!sid.isEmpty() && !sid.equals(result.sessionId)) {
            result.sessionId = sid;
            listener.onSession(sid);
        }
        switch (event.optString("type")) {
            case "text" -> {
                String text = part == null ? "" : part.optString("text", "");
                if (text.trim().isEmpty()) return;
                if (result.text.length() > 0) result.text.append("\n\n");
                result.text.append(text.trim());
                result.lastText = text.trim();
                listener.onText(text.trim());
            }
            case "reasoning" -> {
                String text = part == null ? "" : part.optString("text", "");
                if (!text.trim().isEmpty()) listener.onThinking(text.trim() + "\n");
            }
            case "step_start" -> listener.onStep(++steps[0]);
            case "tool_use" -> {
                if (part == null) return;
                JSONObject state = part.optJSONObject("state");
                if (state == null) state = new JSONObject();
                String tool = part.optString("tool", "tool");
                JSONObject input = state.optJSONObject("input");
                if (input == null) input = new JSONObject();
                String label;
                if (tool.equals("bash") || tool.equals("shell")) {
                    label = input.optString("command", state.optString("title", tool));
                } else {
                    String target = firstNonEmpty(input.optString("filePath"), input.optString("path"),
                            input.optString("pattern"), input.optString("url"), input.optString("query"),
                            state.optString("title"), input.optString("description"));
                    label = "⚙ " + tool + (target.isEmpty() ? "" : " · " + target);
                }
                boolean error = "error".equals(state.optString("status"));
                String output = error ? state.optString("error", state.optString("output", ""))
                        : state.optString("output", "");
                JSONObject meta = state.optJSONObject("metadata");
                int exit = error ? 1 : 0;
                if (meta != null && meta.has("exit") && !meta.isNull("exit")) exit = meta.optInt("exit", exit);
                if (output.length() > 20000) output = "…\n" + output.substring(output.length() - 20000);
                listener.onTool(label, output, exit);
            }
            case "error" -> {
                JSONObject error = event.optJSONObject("error");
                String message = "";
                if (error != null) {
                    JSONObject data = error.optJSONObject("data");
                    message = data != null ? data.optString("message", "") : "";
                    if (message.isEmpty()) message = error.optString("message", error.optString("name", error.toString()));
                } else {
                    message = event.optString("message", t);
                }
                result.errors.append(message).append('\n');
                listener.onError(message);
            }
            default -> {
            }
        }
    }

    private static String firstNonEmpty(String... values) {
        for (String v : values) if (v != null && !v.trim().isEmpty()) return v.trim();
        return "";
    }

    private static String stripAnsi(String s) {
        return s.replaceAll("\u001B\\[[0-9;?]*[ -/]*[@-~]", "");
    }
}
