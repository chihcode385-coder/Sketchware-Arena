package pro.sketchware.ai.agent;

import java.util.ArrayList;
import java.util.List;

/**
 * State of "AI Fix": the agent fixes the build error in the project → Sketchware builds again → if the
 * build fails, the agent gets the new log, and so on until the build works or the attempts run out.
 * Lives in memory only (one loop at a time).
 */
public final class AiFixLoop {

    public static final int DEFAULT_MAX_ATTEMPTS = 5;

    private static String scId;
    private static int attempt;
    private static int maxAttempts = DEFAULT_MAX_ATTEMPTS;
    private static final List<String> summaries = new ArrayList<>();

    private AiFixLoop() {
    }

    public static synchronized void start(String id, int max) {
        scId = id;
        attempt = 1;
        maxAttempts = Math.max(1, max);
        summaries.clear();
    }

    public static synchronized boolean isActive(String id) {
        return scId != null && scId.equals(id);
    }

    public static synchronized void stop() {
        scId = null;
    }

    public static synchronized int attempt() {
        return attempt;
    }

    public static synchronized int maxAttempts() {
        return maxAttempts;
    }

    public static synchronized boolean canRetry() {
        return attempt < maxAttempts;
    }

    /** The build failed again: next attempt. */
    public static synchronized void next() {
        attempt++;
    }

    /** Gives more attempts after the limit was reached. */
    public static synchronized void extend(String id, int more) {
        if (scId == null) {
            scId = id;
        }
        maxAttempts = attempt + more;
        attempt++;
    }

    /** What the agent changed in the current attempt (shown to the next attempts and at the end). */
    public static synchronized void addSummary(String summary) {
        summaries.add("Attempt " + attempt + ": " + summary);
    }

    public static synchronized List<String> summaries() {
        return new ArrayList<>(summaries);
    }
}
