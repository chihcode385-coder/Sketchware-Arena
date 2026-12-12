package pro.sketchware.ai.agent;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;

/**
 * "AI Builder": writes a whole app from a description, then keeps adding features round after round in the
 * background while the user is in the editor (Design). Every round is a normal AI Agent run (shell commands on the
 * decrypted project data, see {@link AgentWorkspace}); when it reports DONE the changes are applied to the project and
 * the editor reloads them. The user can chat with it: a message becomes the task of the next round.
 * <p>
 * One builder per process ({@link #current()}); it survives the Design screen being recreated.
 */
public final class AiBuilder {

    /** Unlimited rounds stop after this many. */
    public static final int MAX_ROUNDS = 40;
    private static final int MAX_STEPS = 30;
    private static final long COMMAND_TIMEOUT = 900;
    private static final Pattern CODE = Pattern.compile("```(?:bash|sh|shell|console)?[ \\t]*\\r?\\n(.*?)```", Pattern.DOTALL);

    public static final int NOTE = 0;
    public static final int USER = 1;
    public static final int AI = 2;
    public static final int COMMAND = 3;
    public static final int ROUND = 4;
    public static final int ERROR = 5;
    public static final int DONE = 6;

    /** One line of the chat. Only changed on the main thread. */
    public static final class Entry {
        public final int kind;
        public String text;
        /** Command output (COMMAND) */
        public String output = "";
        public Integer exitCode;

        Entry(int kind, String text) {
            this.kind = kind;
            this.text = text;
        }
    }

    /** The chat UI (main thread). */
    public interface Listener {
        void onEntryAdded(Entry entry);

        void onEntryChanged(Entry entry);

        void onStateChanged();
    }

    /** The Design screen of the project (main thread). */
    public interface Host {
        /** Saves the editor's in-memory project to disk, then runs {@code then} (any thread is fine). */
        void saveForAiBuilder(Runnable then);

        /** The builder wrote new project data: the editor must reload it (now or when it comes back). */
        void reloadForAiBuilder();

        /** Running / round / status changed. */
        void onAiBuilderStateChanged();
    }

    private static AiBuilder current;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context app;
    public final String scId;
    public final String idea;
    private final List<Entry> entries = new ArrayList<>();
    private final LinkedBlockingQueue<String> userMessages = new LinkedBlockingQueue<>();
    private final List<String> summaries = new ArrayList<>();
    private final List<Listener> listeners = new ArrayList<>();
    private WeakReference<Host> host = new WeakReference<>(null);

    private volatile int maxRounds;
    private volatile int round;
    private volatile boolean running;
    private volatile boolean stopped;
    private volatile String status = "";
    private volatile int appliedVersion;
    private volatile AiClient client;
    private volatile AgentShell shell;
    private Thread thread;
    /** The rounds are done by opencode (Terminal Android's Ubuntu) instead of the built-in loop. */
    private volatile boolean opencode;
    /** opencode session of this builder: the rounds continue the same conversation. */
    private volatile String opencodeSession;
    private static final long OPENCODE_TIMEOUT = 3600;

    private AiBuilder(Context context, String scId, String idea, int maxRounds) {
        app = context.getApplicationContext();
        this.scId = scId;
        this.idea = idea;
        this.maxRounds = maxRounds;
        // the builder of a project keeps its opencode chat (also after a crash or a restart of the app)
        android.content.SharedPreferences p = sessions();
        if (String.valueOf(idea == null ? "" : idea.trim()).equals(p.getString("idea_" + scId, null))) {
            opencodeSession = p.getString("session_" + scId, null);
            opencodeTitle = p.getString("title_" + scId, null);
        }
        if (opencodeTitle == null) opencodeTitle = OpencodeAgent.newSessionTitle(scId, "builder");
        saveSession();
    }

    private volatile String opencodeTitle;

    private android.content.SharedPreferences sessions() {
        return app.getSharedPreferences("ai_builder_opencode", Context.MODE_PRIVATE);
    }

    private void saveSession() {
        sessions().edit()
                .putString("idea_" + scId, idea == null ? "" : idea.trim())
                .putString("session_" + scId, opencodeSession)
                .putString("title_" + scId, opencodeTitle)
                .apply();
    }

    // ------------------------------------------------------------------ public API (main thread)

    @Nullable
    public static synchronized AiBuilder current() {
        return current;
    }

    /** The builder of this project, if there is one. */
    @Nullable
    public static synchronized AiBuilder forProject(@Nullable String scId) {
        return current != null && current.scId.equals(scId) ? current : null;
    }

    /** How many times a builder applied changes to this project (the editor reloads when it changes). */
    public static int appliedVersion(@Nullable String scId) {
        AiBuilder b = forProject(scId);
        return b == null ? 0 : b.appliedVersion;
    }

    /**
     * Starts building {@code idea} into project {@code scId}: the first round writes the app, then {@code featureRounds}
     * rounds add features ({@code -1} = until stopped).
     */
    public static synchronized AiBuilder start(Context context, String scId, String idea, int featureRounds) {
        if (current != null) current.stop();
        int rounds = featureRounds < 0 ? MAX_ROUNDS : 1 + featureRounds;
        current = new AiBuilder(context, scId, idea, rounds);
        current.add(USER, idea);
        current.launch();
        return current;
    }

    /** Forgets the builder of this project (after it stopped). */
    public static synchronized void close(String scId) {
        if (current != null && current.scId.equals(scId)) {
            current.stop();
            current = null;
        }
    }

    public List<Entry> entries() {
        return entries;
    }

    public boolean isRunning() {
        return running;
    }

    public int round() {
        return round;
    }

    public int maxRounds() {
        return maxRounds;
    }

    public String status() {
        return status;
    }

    public void addListener(Listener listener) {
        if (!listeners.contains(listener)) listeners.add(listener);
    }

    public void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public void setHost(@Nullable Host h) {
        host = new WeakReference<>(h);
    }

    public void clearHost(Host h) {
        if (host.get() == h) host = new WeakReference<>(null);
    }

    /** A chat message: the next round does what it asks (starts a new round when the builder is idle). */
    public void send(String text) {
        add(USER, text);
        if (running) {
            userMessages.offer(text);
            add(NOTE, "The next round will do this.");
        } else {
            userMessages.offer(text);
            maxRounds = round + 1;
            launch();
        }
    }

    /** Keeps adding features after the planned rounds ended. */
    public void continueRounds(int more) {
        if (running) {
            maxRounds = Math.min(MAX_ROUNDS + round, maxRounds + more);
            changed();
            return;
        }
        maxRounds = round + more;
        launch();
    }

    public void stop() {
        stopped = true;
        AiClient c = client;
        if (c != null) c.cancel();
        AgentShell s = shell;
        if (s != null) s.stop();
        userMessages.offer("");
    }

    // ------------------------------------------------------------------ the rounds (worker thread)

    private void launch() {
        if (running) return;
        stopped = false;
        running = true;
        changed();
        thread = new Thread(this::runRounds, "ai-builder");
        thread.start();
    }

    private void runRounds() {
        try {
            client = AiAssistant.client(app);
            opencode = AgentEngine.useOpencode(app);
            if (AgentEngine.opencodeSelected(app) && !opencode) {
                add(ERROR, "opencode isn't installed (AI Agent → Engine → opencode → Install in Terminal): Sketchware AI is used.");
            }
            if (client == null && !opencode) {
                add(ERROR, "Set up the AI first (drawer → AI Agent → settings).");
                return;
            }
            if (opencode) add(NOTE, "Engine: opencode (Terminal Android's Ubuntu)");
            while (!stopped && round < maxRounds) {
                round++;
                String request = drainMessages();
                String task;
                if (round == 1 && summaries.isEmpty()) {
                    task = firstTask(request);
                    add(ROUND, "Round " + round + " · writing the app");
                } else if (!request.isEmpty()) {
                    task = requestTask(request);
                    add(ROUND, "Round " + round + " · your request");
                } else {
                    task = featureTask();
                    add(ROUND, "Round " + round + " · adding a feature");
                }
                setStatus("Saving the project");
                saveProject();
                if (stopped) break;
                AgentWorkspace workspace;
                try {
                    setStatus("Preparing the workspace");
                    workspace = AgentWorkspace.prepare(app, scId, AgentWorkspace.Mode.SKETCHWARE);
                } catch (Exception e) {
                    add(ERROR, "❌ " + e.getMessage());
                    break;
                }
                shell = new AgentShell(app);
                String summary = opencode ? runRoundOpencode(task, workspace) : runRound(task, workspace);
                if (stopped) break;
                if (summary == null) {
                    if (workspace.changedFiles().isEmpty() || workspace.validate() != null) {
                        add(ERROR, "The AI didn't finish this round; nothing was applied.");
                        continue;
                    }
                    summary = "(unfinished round, the valid changes were kept)";
                }
                try {
                    setStatus("Applying the changes");
                    List<String> changedFiles = workspace.apply(app);
                    synchronized (summaries) {
                        summaries.add(summary);
                    }
                    add(DONE, summary + (changedFiles.isEmpty() ? "" : "\n(" + String.join(", ", changedFiles) + ")"));
                    if (!changedFiles.isEmpty()) {
                        appliedVersion++;
                        main.post(() -> {
                            Host h = host.get();
                            if (h != null) h.reloadForAiBuilder();
                        });
                        sleep(2500); // let the editor reload before the next round saves it
                    }
                } catch (Exception e) {
                    add(ERROR, "❌ " + e.getMessage());
                }
            }
        } finally {
            running = false;
            shell = null;
            boolean wasStopped = stopped;
            add(NOTE, wasStopped ? "Stopped." : "Finished " + round + " round(s). Send a message for more, or tap Continue.");
            setStatus(wasStopped ? "Stopped" : "Idle");
        }
    }

    private String drainMessages() {
        StringBuilder sb = new StringBuilder();
        String m;
        while ((m = userMessages.poll()) != null) {
            if (m.isEmpty()) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(m);
        }
        return sb.toString();
    }

    private String firstTask(String extra) {
        return "Build this app from scratch in the Sketchware project (it is new: only the empty main screen exists):\n\n"
                + idea + (extra.isEmpty() || extra.equals(idea) ? "" : "\n\nAlso: " + extra) + "\n\n"
                + "Design the screens (layouts in `view`), add the screens you need to `file` (copy the existing main line "
                + "and change names), the variables, events and blocks (`logic`) so the app really works. Keep it buildable: "
                + "use only blocks / views you see in the README and in existing data, valid JSON on one line each. "
                + "Make a nice, usable first version; later rounds will add more features.";
    }

    private String requestTask(String request) {
        return "The app: " + idea + "\nDone so far:\n" + done() + "\nThe user now asks:\n" + request
                + "\n\nDo exactly that in the project data, keep everything else working.";
    }

    private String featureTask() {
        return "The app: " + idea + "\nFeatures done so far (rounds):\n" + done()
                + "\nPick ONE new useful feature or clear improvement that fits this app and isn't done yet (for example a "
                + "settings screen, saving data with SharedPreferences, a list, a dialog, input validation, a nicer layout), "
                + "implement it completely in the project data and keep the app buildable. Start your DONE: summary with "
                + "the feature's name.";
    }

    private String done() {
        StringBuilder sb = new StringBuilder();
        synchronized (summaries) {
            if (summaries.isEmpty()) return "- (nothing yet)\n";
            for (int i = 0; i < summaries.size(); i++) {
                String s = summaries.get(i);
                sb.append("- ").append(s.length() > 300 ? s.substring(0, 300) + "…" : s).append('\n');
            }
        }
        return sb.toString();
    }

    private void saveProject() {
        CountDownLatch latch = new CountDownLatch(1);
        main.post(() -> {
            Host h = host.get();
            if (h == null) {
                latch.countDown();
            } else {
                h.saveForAiBuilder(latch::countDown);
            }
        });
        try {
            latch.await(60, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** One AI Agent run; returns the DONE summary or null. */
    @Nullable
    private String runRound(String task, AgentWorkspace workspace) {
        String system = systemPrompt(workspace);
        List<AiClient.Message> messages = new ArrayList<>();
        messages.add(AiClient.Message.user("Task:\n" + task + "\n\nStart by looking at the workspace (the README is above)."));
        int nudges = 0;
        for (int step = 1; step <= MAX_STEPS && !stopped; step++) {
            setStatus(String.format(Locale.US, "Round %d · step %d/%d · thinking", round, step, MAX_STEPS));
            Entry bubble = add(AI, "…");
            StringBuilder partial = new StringBuilder();
            boolean[] pending = {false};
            String answer;
            try {
                answer = client.chatStream(system, compact(messages), piece -> {
                    synchronized (partial) {
                        partial.append(piece);
                    }
                    main.post(() -> {
                        if (pending[0]) return;
                        pending[0] = true;
                        main.postDelayed(() -> {
                            pending[0] = false;
                            synchronized (partial) {
                                bubble.text = AiAssistant.plainText(partial.toString());
                            }
                            entryChanged(bubble);
                        }, 120);
                    });
                });
            } catch (Exception e) {
                if (stopped) return null;
                String msg = String.valueOf(e.getMessage());
                add(ERROR, "❌ " + msg);
                if (msg.contains("HTTP 429") || msg.contains("HTTP 5")) {
                    setStatus("Waiting to retry");
                    sleep(8000);
                    step--;
                    if (++nudges > 6) return null;
                    continue;
                }
                return null;
            }
            String finalAnswer = answer;
            main.post(() -> {
                bubble.text = AiAssistant.plainText(finalAnswer);
                entryChanged(bubble);
            });
            messages.add(AiClient.Message.assistant(answer));

            Matcher m = CODE.matcher(answer);
            if (m.find()) {
                String command = m.group(1).trim();
                if (command.isEmpty()) continue;
                setStatus(String.format(Locale.US, "Round %d · step %d/%d · running a command", round, step, MAX_STEPS));
                Entry term = add(COMMAND, command);
                StringBuilder shown = new StringBuilder();
                boolean[] termPending = {false};
                AgentShell.Result result = shell.run(command, workspace.dir, workspace.binds(), COMMAND_TIMEOUT, line -> {
                    synchronized (shown) {
                        shown.append(line).append('\n');
                        if (shown.length() > 4000) shown.delete(0, shown.length() - 4000);
                    }
                    main.post(() -> {
                        if (termPending[0]) return;
                        termPending[0] = true;
                        main.postDelayed(() -> {
                            termPending[0] = false;
                            synchronized (shown) {
                                term.output = shown.toString();
                            }
                            entryChanged(term);
                        }, 200);
                    });
                });
                if (stopped) return null;
                main.post(() -> {
                    term.output = tail(result.output, 4000);
                    term.exitCode = result.exitCode;
                    entryChanged(term);
                });
                String out = tail(result.output, 7000);
                messages.add(AiClient.Message.user("Exit code: " + result.exitCode + (result.timedOut ? " (timeout)" : "")
                        + "\nOutput" + (result.output.length() > 7000 ? " (last 7000 characters)" : "") + ":\n```\n"
                        + (out.trim().isEmpty() ? "(no output)" : out) + "\n```"));
                nudges = 0;
                continue;
            }

            String done = AiAgentActivity.lineStarting(answer, "DONE:");
            if (done != null) {
                String problems = workspace.validate();
                if (problems != null) {
                    add(ERROR, "Sketchware found problems in the edited files:\n" + problems);
                    messages.add(AiClient.Message.user("Sketchware checked the edited files and found problems. Fix them, then reply DONE: again.\n"
                            + problems));
                    continue;
                }
                return done.trim();
            }
            String ask = AiAgentActivity.lineStarting(answer, "ASK:");
            if (ask != null) {
                String reply = drainMessages();
                messages.add(AiClient.Message.user(reply.isEmpty()
                        ? "The user is busy: decide yourself (keep what fits the app) and continue." : reply));
                continue;
            }
            if (++nudges > 2) return null;
            messages.add(AiClient.Message.user("Reply with exactly one ```bash block to run, or a line starting with DONE: when the task is complete."));
        }
        return null;
    }

    /** One round done by opencode; returns its summary or null. */
    @Nullable
    private String runRoundOpencode(String task, AgentWorkspace workspace) {
        AiClient settings = AgentEngine.opencodeSettings(app);
        String model = AgentEngine.opencodeModel(app, settings);
        if (opencodeSession == null) {
            String found = OpencodeAgent.findSession(app, shell, workspace, opencodeTitle);
            if (found != null) {
                opencodeSession = found;
                saveSession();
            }
        }
        String prompt = opencodePrompt(task, opencodeSession == null);
        int checks = 0;
        for (int attempt = 0; attempt < 8 && !stopped; attempt++) {
            setStatus(String.format(Locale.US, "Round %d · opencode is working", round));
            OpencodeAgent.Result r = OpencodeAgent.runWithReconnect(app, shell, workspace, prompt, opencodeSession, settings,
                    model, OPENCODE_TIMEOUT, new OpencodeAgent.Listener() {
                        @Override
                        public void onText(String text) {
                            if (!text.trim().isEmpty()) add(AI, AiAssistant.plainText(text));
                        }

                        @Override
                        public void onThinking(String text) {
                        }

                        @Override
                        public void onTool(String label, String output, int exit) {
                            Entry term = add(COMMAND, label);
                            String shown = tail(output == null ? "" : output, 4000);
                            main.post(() -> {
                                term.output = shown;
                                term.exitCode = exit;
                                entryChanged(term);
                            });
                        }

                        @Override
                        public void onStep(int step) {
                            setStatus(String.format(Locale.US, "Round %d · opencode · step %d", round, step));
                        }

                        @Override
                        public void onError(String message) {
                            add(ERROR, "❌ " + message);
                        }

                        @Override
                        public void onSession(String sessionId) {
                            if (!sessionId.equals(opencodeSession)) {
                                opencodeSession = sessionId;
                                saveSession();
                            }
                        }

                        @Override
                        public void onReconnect(String cause, int attempt, int max, int waitSec) {
                            add(NOTE, String.format(Locale.US, "🔄 Connection to the AI dropped, reconnecting in %d s (%d/%d)…",
                                    waitSec, attempt, max));
                        }
                    }, () -> stopped, opencodeSession == null ? opencodeTitle : null);
            if (stopped) return null;
            if (r.notInstalled) {
                add(ERROR, "opencode isn't installed (AI Agent → Engine → opencode → Install in Terminal).");
                return null;
            }
            if (r.sessionMissing && opencodeSession != null) {
                opencodeSession = null;
                opencodeTitle = OpencodeAgent.newSessionTitle(scId, "builder");
                saveSession();
                prompt = opencodePrompt(task, true);
                continue;
            }
            if (r.sessionId != null && !r.sessionId.equals(opencodeSession)) {
                opencodeSession = r.sessionId;
                saveSession();
            }
            if (r.exitCode != 0 || r.timedOut || r.networkError || (r.text.toString().trim().isEmpty() && r.errors.length() > 0)) {
                String cause = r.cause();
                add(ERROR, "opencode failed: " + (cause.length() > 1500 ? "…" + cause.substring(cause.length() - 1500) : cause));
                return null;
            }
            String problems = workspace.validate();
            List<String> adopted = workspace.takeAdoptedFiles();
            if (!adopted.isEmpty()) add(NOTE, "Moved into the Designer / blocks:\n" + String.join("\n", adopted));
            if (problems != null && ++checks <= 4) {
                add(ERROR, "Sketchware found problems in the edited files:\n" + problems);
                prompt = "Sketchware checked the edited files and found problems. Fix them, then finish with your summary:\n"
                        + problems + (adopted.isEmpty() ? "" : "\nFiles you wrote in the wrong place were moved (write there "
                        + "directly next time):\n" + String.join("\n", adopted) + "\n");
                continue;
            }
            String summary = r.lastText.trim();
            if (summary.length() > 1500) summary = summary.substring(0, 1500) + "…";
            return summary.isEmpty() ? "(opencode finished the round)" : summary;
        }
        return null;
    }

    /** What opencode gets: Sketchware's instructions (first message of the session) and the round's task. */
    private String opencodePrompt(String task, boolean intro) {
        String language = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH);
        StringBuilder sb = new StringBuilder();
        if (intro) {
            sb.append("You work for the Sketchware Pro app (an Android app builder) on the user's phone, in Ubuntu (PRoot). ")
                    .append("You build and extend an app made with Sketchware, round after round, while the user keeps using the ")
                    .append("editor. The working directory is the workspace of the project ").append(scId).append(". ")
                    .append("Read README.md first: it explains the files and which ones you may edit. Work only inside the ")
                    .append("working directory and the folders the README names as editable; never touch other files of the phone. ")
                    .append("Nobody can answer questions while you work: make reasonable assumptions instead of asking. Run no ")
                    .append("interactive programs. Read the existing data before you edit and write valid data.\n")
                    .append(AgentWorkspace.SKETCHWARE_EDIT_RULES)
                    .append("Design (screens, look, buttons, fields, …): edit layouts/<screen>.xml — never create or style views from ")
                    .append("Java code. Logic: write it in blocks/<Activity>.java so it becomes real blocks; use addSourceDirectly ")
                    .append("only for code that has no block equivalent.\n")
                    .append("If the task says to reply DONE:, don't write that: just do the work and finish with a short summary ")
                    .append("of what you added, written in ").append(language)
                    .append(". Sketchware then checks the files and applies them to the project itself.\n\nTask:\n");
        } else {
            sb.append("NEW ROUND. The workspace was prepared again from the current project (the user may have changed it in the ")
                    .append("editor): look at the files again before editing (README.md). Finish with a short summary, no DONE:.\n\n");
        }
        return sb.append(task).toString();
    }

    private String systemPrompt(AgentWorkspace workspace) {
        String language = Locale.getDefault().getDisplayLanguage(Locale.ENGLISH);
        String shellInfo = shell.usesUbuntu()
                ? "Ubuntu bash inside PRoot (you are root; apt-get install -y works if a tool is missing, e.g. python3)"
                : "Android's toybox sh (no python, no apt): use grep, sed, awk, cat, head, tail, ls, cp, mv, mkdir, rm";
        return "You are the Sketchware AI Builder. You build and extend an Android app made with Sketchware Pro by running shell "
                + "commands on the user's phone, while the user keeps using the editor.\nShell: " + shellInfo
                + ".\nWorking directory: " + workspace.dir.getAbsolutePath() + "\n\n"
                + "Every reply is EITHER:\n"
                + "1) one or two short sentences saying what you do next, then exactly ONE ```bash block with the commands. You then "
                + "get the exit code and the output.\n"
                + "2) or, when the task is complete, a line starting with `DONE:` and a short summary of what you added (no code block).\n"
                + "\nRules: work only inside the working directory and the folders the README names as editable. No interactive "
                + "programs. Keep outputs short. Read the existing data before you edit, write valid data, check your edit "
                + "(grep / sed -n) before DONE. Prefer several small edits over one huge command. Write explanations in "
                + language + ".\n\nREADME of the workspace:\n" + workspace.readme();
    }

    private static List<AiClient.Message> compact(List<AiClient.Message> messages) {
        List<AiClient.Message> out = new ArrayList<>(messages.size());
        int keepFrom = Math.max(1, messages.size() - 8);
        for (int i = 0; i < messages.size(); i++) {
            AiClient.Message m = messages.get(i);
            if (i > 0 && i < keepFrom && m.content.length() > 1800) {
                String c = m.content;
                out.add(new AiClient.Message(m.role, c.substring(0, 600) + "\n…(shortened)…\n" + c.substring(c.length() - 900)));
            } else {
                out.add(m);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ helpers

    /** Adds an entry (any thread); the returned entry is filled in on the main thread. */
    private Entry add(int kind, String text) {
        Entry e = new Entry(kind, text);
        Runnable r = () -> {
            entries.add(e);
            if (entries.size() > 600) entries.remove(0);
            for (Listener l : new ArrayList<>(listeners)) l.onEntryAdded(e);
        };
        if (Looper.myLooper() == Looper.getMainLooper()) r.run();
        else main.post(r);
        return e;
    }

    private void entryChanged(Entry e) {
        for (Listener l : new ArrayList<>(listeners)) l.onEntryChanged(e);
    }

    private void setStatus(String s) {
        status = s;
        changed();
    }

    private void changed() {
        main.post(() -> {
            for (Listener l : new ArrayList<>(listeners)) l.onStateChanged();
            Host h = host.get();
            if (h != null) h.onAiBuilderStateChanged();
        });
    }

    private static String tail(String s, int max) {
        return s.length() <= max ? s : s.substring(s.length() - max);
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
