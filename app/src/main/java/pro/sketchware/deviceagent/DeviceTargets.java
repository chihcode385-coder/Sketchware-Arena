package pro.sketchware.deviceagent;

import android.content.Context;

import androidx.annotation.Nullable;

import java.io.File;
import java.util.HashMap;

import a.a.a.lC;
import a.a.a.wq;
import a.a.a.yq;
import pro.sketchware.activities.github.CloudEmulator;
import pro.sketchware.activities.github.CloudEmulatorActivity;

/** Where the project's app runs right now, for the AI: the cloud emulator (BlackBox and this phone come next). */
public final class DeviceTargets {

    private DeviceTargets() {
    }

    /** The package name of the project ("" if unknown). */
    public static String packageOf(String scId) {
        try {
            HashMap<String, Object> meta = lC.b(scId);
            Object p = meta == null ? null : meta.get("my_sc_pkg_name");
            return p == null ? "" : p.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    /** A device running the project's app, or null. */
    @Nullable
    public static AgentDevice find(Context context, String scId) {
        String pkg = packageOf(scId);
        if (pkg.isEmpty()) return null;
        CloudEmulator.Session session = CloudEmulatorActivity.runningSession(pkg);
        if (session != null && session.url != null) return new CloudAgentDevice(session, pkg);
        return null;
    }

    /** The APK of the project's latest build (may not exist). */
    @Nullable
    public static File latestApk(Context context, String scId) {
        try {
            return new File(new yq(context, wq.d(scId), lC.b(scId)).finalToInstallApkPath);
        } catch (Throwable e) {
            return null;
        }
    }
}
