package pro.sketchware.inspector;

import android.app.Service;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;

/** Disposable private worker process. Its heap/uncaught vendor-monitor OOM cannot crash the IDE process. */
public class InspectorCodeService extends Service {
    public static final String PROCESS_SUFFIX = ":inspector_code";
    private boolean busy;
    private final Messenger endpoint = new Messenger(new Handler(Looper.getMainLooper(), message -> {
        if (busy || message.replyTo == null) return true;
        busy = true;
        String pkg = message.getData().getString("package");
        String cls = message.getData().getString("class");
        boolean kotlin = message.getData().getBoolean("kotlin", false);
        Messenger reply = message.replyTo;
        new Thread(null, () -> {
            Bundle data = new Bundle();
            try {
                InstalledAppCode.Result result = InstalledAppCode.loadLocal(this, pkg, cls, kotlin);
                data.putString("path", result.file.getAbsolutePath());
            } catch (OutOfMemoryError oom) {
                // Reporting may itself fail at zero heap. Binder death is also handled by the caller.
                data.putString("error", "Not enough memory to inspect this Activity");
            } catch (Exception | LinkageError error) {
                data.putString("error", String.valueOf(error.getMessage()));
            }
            try {
                Message response = Message.obtain(null, 1);
                response.setData(data);
                reply.send(response);
            } catch (android.os.RemoteException ignored) {
            }
        }, "inspector-code", 4L << 20).start();
        return true;
    }));

    @Override public IBinder onBind(Intent intent) { return endpoint.getBinder(); }

    @Override public boolean onUnbind(Intent intent) {
        // Drop JADX/DEX heaps even after timeout, screen closure, or a half-failed OOM.
        android.os.Process.killProcess(android.os.Process.myPid());
        return false;
    }
}
