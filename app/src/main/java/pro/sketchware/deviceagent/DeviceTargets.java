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
import pro.sketchware.blackbox.EmbeddedBlackBox;

/** Where the project's app runs right now, for the AI: the cloud emulator, this phone, or the embedded BlackBox. */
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

    /** Where the AI tests the app (AI Agent settings): automatic, BlackBox, this phone, or the cloud emulator. */
    public static final String PREFS = "ai_agent";
    public static final String KEY_TARGET = "test_device";
    public static final String TARGET_AUTO = "auto";
    public static final String TARGET_BLACKBOX = "blackbox";
    public static final String TARGET_PHONE = "phone";
    public static final String TARGET_CLOUD = "cloud";

    public static String target(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_TARGET, TARGET_AUTO);
    }

    public static void setTarget(Context context, String target) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_TARGET, target).apply();
    }

    /**
     * A device running the project's app, or null. Automatic: a running cloud emulator session, else this phone
     * (when Shizuku or Wireless debugging is set up), else BlackBox (when the app was run in it). Background thread.
     */
    @Nullable
    public static AgentDevice find(Context context, String scId) {
        String pkg = packageOf(scId);
        if (pkg.isEmpty()) return null;
        String target = target(context);
        if (target.equals(TARGET_AUTO) || target.equals(TARGET_CLOUD)) {
            CloudEmulator.Session session = CloudEmulatorActivity.runningSession(pkg);
            if (session != null && session.url != null) return new CloudAgentDevice(session, pkg);
            if (target.equals(TARGET_CLOUD)) return null;
        }
        if (target.equals(TARGET_AUTO) || target.equals(TARGET_PHONE)) {
            try {
                AgentDevice phone = PhoneAgentDevice.create(context, pkg);
                if (phone != null) return phone;
            } catch (Throwable ignored) {
            }
            if (target.equals(TARGET_PHONE)) return null;
        }
        // the embedded emulator, when the app was run in it
        try {
            if (EmbeddedBlackBox.isInstalled(pkg)) return new BlackBoxAgentDevice(context, pkg);
        } catch (Throwable ignored) {
        }
        return null;
    }

    /**
     * The end of a test: the app under test is closed (BlackBox: stopped, this phone: force-stopped). The cloud
     * emulator keeps running (starting it again takes minutes); its app stays as it is. Background thread.
     */
    public static void closeApp(AgentDevice device) {
        try {
            if (device instanceof BlackBoxAgentDevice) {
                EmbeddedBlackBox.stop(device.packageName());
            } else if (device instanceof PhoneAgentDevice phone) {
                phone.closeApp();
            }
        } catch (Throwable ignored) {
        }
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
