package pro.sketchware.ai.agent;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import pro.sketchware.ai.AiClient;
import pro.sketchware.utility.SketchwarePaths;

/**
 * The AI Agent chat of one project, kept between tasks and visits: what the AI was told and answered
 * ({@link #messages}, sent again with the next task so it remembers), a short line per finished task, and the
 * transcript shown on screen ({@link #entries}). Saved in .sketchware/agent/chats/&lt;sc_id&gt;.json.
 */
public final class AgentChat {

    private static final int MAX_MESSAGES = 240;
    private static final int MAX_ENTRIES = 400;
    private static final int MAX_TASKS = 60;

    public final String scId;
    /** The conversation with the AI (only the agent thread changes it). */
    public final List<AiClient.Message> messages = new ArrayList<>();
    /** "Task: … → Result: …" of finished tasks, used when old messages don't fit anymore. */
    private final List<String> tasks = new ArrayList<>();
    private final List<JSONObject> entries = new ArrayList<>();
    /** The opencode session of this chat (opencode engine): the next task continues it so opencode remembers. */
    public volatile String opencodeSession;
    /** Title of this chat's opencode sessions, to find the session again if opencode crashed before saying its id. */
    public volatile String opencodeTitle;
    /** Last in-flight task and durable checkpoint, restored as an explicit Resume prompt after process death. */
    private JSONObject executionState;
    /** Ordered pending turns; each item is a JSON object from AiAgentActivity's queue model. */
    private final List<JSONObject> pendingTasks = new ArrayList<>();

    /** File name: the project id, plus "_" + a kind for other chats of the project (e.g. "fix" for AI Fix). */
    private final String fileId;

    private AgentChat(String scId, String fileId) {
        this.scId = scId;
        this.fileId = fileId;
    }

    public static File file(String scId) {
        return new File(SketchwarePaths.getRoot(), "agent/chats/" + scId + ".json");
    }

    /** Another chat of the project (e.g. "fix"), saved next to the main one. */
    public static AgentChat load(String scId, String kind) {
        return loadFile(scId, scId + "_" + kind);
    }

    /**
     * Identifies the project: a project created later with the same id (after deleting this one) must not get
     * its chat.
     */
    private static String stamp(String scId) {
        try {
            HashMap<String, Object> meta = a.a.a.lC.b(scId);
            if (meta == null) return "";
            Object date = meta.get("my_sc_reg_dt");
            Object pkg = meta.get("my_sc_pkg_name");
            return (date == null ? "" : date) + "|" + (pkg == null ? "" : pkg);
        } catch (Throwable e) {
            return "";
        }
    }

    public static AgentChat load(String scId) {
        return loadFile(scId, scId);
    }

    private static AgentChat loadFile(String scId, String fileId) {
        AgentChat chat = new AgentChat(scId, fileId);
        File f = file(fileId);
        if (!f.isFile()) return chat;
        try {
            JSONObject json = new JSONObject(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8));
            String saved = json.optString("stamp", "");
            String now = stamp(scId);
            if (!saved.isEmpty() && !now.isEmpty() && !saved.equals(now)) return chat; // another project
            JSONArray m = json.optJSONArray("messages");
            if (m != null) for (int i = 0; i < m.length(); i++) {
                JSONObject o = m.getJSONObject(i);
                chat.messages.add(new AiClient.Message(o.optString("role", "user"), o.optString("content")));
            }
            JSONArray t = json.optJSONArray("tasks");
            if (t != null) for (int i = 0; i < t.length(); i++) chat.tasks.add(t.optString(i));
            JSONArray e = json.optJSONArray("entries");
            if (e != null) for (int i = 0; i < e.length(); i++) chat.entries.add(e.getJSONObject(i));
            String session = json.optString("opencode_session", "");
            chat.opencodeSession = session.isEmpty() ? null : session;
            String title = json.optString("opencode_title", "");
            chat.opencodeTitle = title.isEmpty() ? null : title;
            JSONObject state = json.optJSONObject("execution_state");
            chat.executionState = state == null ? null : new JSONObject(state.toString());
            JSONArray pending = json.optJSONArray("pending_tasks");
            if (pending != null) for (int i = 0; i < pending.length(); i++) {
                JSONObject task = pending.optJSONObject(i);
                if (task != null) chat.pendingTasks.add(new JSONObject(task.toString()));
            }
        } catch (Exception ignored) {
            // unreadable: start a new chat
        }
        return chat;
    }

    public synchronized boolean isEmpty() {
        return messages.isEmpty() && entries.isEmpty();
    }

    public synchronized void addEntry(JSONObject entry) {
        entries.add(entry);
        while (entries.size() > MAX_ENTRIES) entries.remove(0);
    }

    public synchronized List<JSONObject> entries() {
        return new ArrayList<>(entries);
    }

    public synchronized void setExecutionState(@Nullable JSONObject state) {
        try {
            executionState = state == null ? null : new JSONObject(state.toString());
        } catch (Exception ignored) {
            executionState = null;
        }
    }

    @Nullable
    public synchronized JSONObject executionState() {
        try {
            return executionState == null ? null : new JSONObject(executionState.toString());
        } catch (Exception ignored) {
            return null;
        }
    }

    public synchronized boolean hasInterruptedExecution() {
        return (executionState != null && executionState.optBoolean("active", false)) || !pendingTasks.isEmpty();
    }

    public synchronized void setPendingTasks(List<JSONObject> tasks) {
        pendingTasks.clear();
        for (JSONObject task : tasks) {
            try { pendingTasks.add(new JSONObject(task.toString())); } catch (Exception ignored) {}
        }
    }

    public synchronized List<JSONObject> pendingTasks() {
        List<JSONObject> copy = new ArrayList<>();
        for (JSONObject task : pendingTasks) {
            try { copy.add(new JSONObject(task.toString())); } catch (Exception ignored) {}
        }
        return copy;
    }

    public synchronized void addTask(String task, String result) {
        String t = task.length() > 400 ? task.substring(0, 400) + "…" : task;
        String r = result.length() > 600 ? result.substring(0, 600) + "…" : result;
        tasks.add("Task: " + t.replace('\n', ' ') + " → Result: " + r.replace('\n', ' '));
        while (tasks.size() > MAX_TASKS) tasks.remove(0);
    }

    /** Summary of the earlier tasks, for when the oldest messages are left out. */
    public synchronized String taskSummary() {
        StringBuilder sb = new StringBuilder();
        for (String t : tasks) sb.append("- ").append(t).append('\n');
        return sb.toString();
    }

    public synchronized void clear() {
        messages.clear();
        tasks.clear();
        entries.clear();
        opencodeSession = null;
        opencodeTitle = null;
        executionState = null;
        pendingTasks.clear();
        //noinspection ResultOfMethodCallIgnored
        file(fileId).delete();
    }

    /** Writes the chat (any thread; the file is replaced atomically). */
    public synchronized void save() {
        try {
            JSONObject json = new JSONObject();
            json.put("version", 1);
            json.put("stamp", stamp(scId));
            synchronized (messages) {
                // keep the file small: the oldest messages are covered by the task summary
                while (messages.size() > MAX_MESSAGES) {
                    messages.remove(0);
                    while (!messages.isEmpty() && !"user".equals(messages.get(0).role)) messages.remove(0);
                }
                JSONArray m = new JSONArray();
                for (AiClient.Message msg : messages) m.put(new JSONObject().put("role", msg.role).put("content", msg.content));
                json.put("messages", m);
            }
            json.put("tasks", new JSONArray(tasks));
            JSONArray e = new JSONArray();
            for (JSONObject entry : entries) e.put(entry);
            json.put("entries", e);
            String session = opencodeSession;
            if (session != null) json.put("opencode_session", session);
            String title = opencodeTitle;
            if (title != null) json.put("opencode_title", title);
            if (executionState != null) json.put("execution_state", executionState);
            JSONArray pending = new JSONArray();
            for (JSONObject task : pendingTasks) pending.put(task);
            json.put("pending_tasks", pending);
            File f = file(fileId);
            File dir = f.getParentFile();
            if (dir != null) //noinspection ResultOfMethodCallIgnored
                dir.mkdirs();
            File tmp = new File(f.getPath() + ".tmp");
            Files.write(tmp.toPath(), json.toString().getBytes(StandardCharsets.UTF_8));
            if (!tmp.renameTo(f)) {
                Files.write(f.toPath(), json.toString().getBytes(StandardCharsets.UTF_8));
                //noinspection ResultOfMethodCallIgnored
                tmp.delete();
            }
        } catch (Exception ignored) {
        }
    }
}
