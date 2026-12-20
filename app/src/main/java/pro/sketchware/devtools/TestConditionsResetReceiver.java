package pro.sketchware.devtools;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.widget.Toast;

import pro.sketchware.R;
import pro.sketchware.deviceagent.PhoneAgentDevice;

/** Sketchware Arena — "Reset" in the Test conditions notification: the phone's own settings come back. */
public class TestConditionsResetReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Context app = context.getApplicationContext();
        PendingResult result = goAsync();
        new Thread(() -> {
            boolean ok = false;
            try {
                PhoneAgentDevice.Shell shell = PhoneAgentDevice.openShell(app);
                if (shell != null) {
                    TestConditions.resetAll(app, shell);
                    ok = true;
                }
            } catch (Throwable ignored) {
            }
            boolean done = ok;
            new android.os.Handler(android.os.Looper.getMainLooper()).post(() -> {
                Toast.makeText(app, done ? R.string.devtools_conditions_reset_done : R.string.devtools_conditions_no_shell,
                        Toast.LENGTH_LONG).show();
                result.finish();
            });
        }, "test-conditions-reset").start();
    }
}
