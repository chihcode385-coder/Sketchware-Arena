package android.os;
public class Handler {
    private static final java.util.concurrent.BlockingQueue<Runnable> queue = new java.util.concurrent.LinkedBlockingQueue<>();
    public Handler(Looper looper) { }
    public boolean post(Runnable action) { return queue.offer(action); }
    public static void drainOne() throws Exception {
        Runnable r = queue.poll(10, java.util.concurrent.TimeUnit.SECONDS);
        if (r == null) throw new AssertionError("Worker callback timed out");
        r.run();
    }
}
