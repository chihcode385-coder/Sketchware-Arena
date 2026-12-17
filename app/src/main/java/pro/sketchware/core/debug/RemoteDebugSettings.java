package pro.sketchware.core.debug;

import android.content.Context;
import android.content.SharedPreferences;

public final class RemoteDebugSettings {
    private final SharedPreferences preferences;

    public RemoteDebugSettings(Context context) {
        preferences = context.getSharedPreferences("remote_debug", Context.MODE_PRIVATE);
    }

    public String getHost() { return preferences.getString("host", ""); }
    public int getPort() { return preferences.getInt("port", 0); }

    public RemoteEndpoint getEndpoint() {
        return new RemoteEndpoint(getHost(), getPort());
    }

    public void saveEndpoint(RemoteEndpoint endpoint) {
        preferences.edit().putString("host", endpoint.host).putInt("port", endpoint.port).apply();
    }

    public RemoteDeviceTarget getTarget() {
        RemoteDeviceTarget target = new RemoteDeviceTarget(getHost(), getPort(),
                preferences.getString("service", ""), preferences.getString("serial", ""),
                preferences.getString("guid", ""), preferences.getString("label", ""),
                preferences.getBoolean("automatic", true));
        if (!target.isConfigured()) throw new IllegalArgumentException("No selected device");
        return target;
    }

    public void remember(RemoteDeviceTarget target, RemoteDeviceTarget requested, boolean select) {
        if (!select) {
            try { if (!getTarget().sameDevice(requested)) return; }
            catch (IllegalArgumentException error) { return; }
        }
        preferences.edit().putString("host", target.host).putInt("port", target.port)
                .putString("service", target.serviceName).putString("serial", target.serial)
                .putString("guid", target.guid).putString("label", target.label)
                .putBoolean("automatic", target.automatic).apply();
        addToHistory(target);
    }

    /** Makes a saved device the default one (Run, Debugger, tests use it). */
    public void select(RemoteDeviceTarget target) {
        remember(target, null, true);
    }

    // ---- Device Manager: devices used before (newest first)

    private static final int HISTORY_SIZE = 12;

    public java.util.List<RemoteDeviceTarget> history() {
        java.util.List<RemoteDeviceTarget> list = new java.util.ArrayList<>();
        try {
            org.json.JSONArray array = new org.json.JSONArray(preferences.getString("history", "[]"));
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject o = array.optJSONObject(i);
                if (o == null) continue;
                try {
                    RemoteDeviceTarget t = new RemoteDeviceTarget(o.optString("host"), o.optInt("port"), o.optString("service"),
                            o.optString("serial"), o.optString("guid"), o.optString("label"), o.optBoolean("automatic", true));
                    if (t.isConfigured()) list.add(t);
                } catch (IllegalArgumentException ignored) {
                }
            }
        } catch (org.json.JSONException ignored) {
        }
        try {
            RemoteDeviceTarget current = getTarget();
            boolean known = false;
            for (RemoteDeviceTarget t : list) known |= t.sameDevice(current);
            if (!known) list.add(0, current);
        } catch (IllegalArgumentException ignored) {
        }
        return list;
    }

    public void forget(RemoteDeviceTarget target) {
        java.util.List<RemoteDeviceTarget> list = history();
        list.removeIf(t -> t.sameDevice(target));
        saveHistory(list);
    }

    /** A name the user gave a device (e.g. "Test tablet"); empty clears it. */
    public void rename(RemoteDeviceTarget target, String name) {
        try {
            org.json.JSONObject names = new org.json.JSONObject(preferences.getString("names", "{}"));
            String clean = name == null ? "" : name.trim();
            if (clean.isEmpty()) names.remove(identity(target));
            else names.put(identity(target), clean);
            preferences.edit().putString("names", names.toString()).apply();
        } catch (org.json.JSONException ignored) {
        }
    }

    /** The user's name for the device, else what the connection knows (model / serial / address). */
    public String nameOf(RemoteDeviceTarget target) {
        try {
            String custom = new org.json.JSONObject(preferences.getString("names", "{}")).optString(identity(target), "");
            if (!custom.isEmpty()) return custom;
        } catch (org.json.JSONException ignored) {
        }
        return target.displayName();
    }

    private static String identity(RemoteDeviceTarget t) {
        return !t.guid.isEmpty() ? "g:" + t.guid : !t.serial.isEmpty() ? "s:" + t.serial
                : !t.serviceName.isEmpty() ? "n:" + t.serviceName : "h:" + t.host;
    }

    private void addToHistory(RemoteDeviceTarget target) {
        if (target == null || !target.isConfigured()) return;
        java.util.List<RemoteDeviceTarget> list = history();
        RemoteDeviceTarget merged = target;
        for (RemoteDeviceTarget t : list) {
            /* keep a name the user gave the device when the connection doesn't bring one */
            if (t.sameDevice(target) && target.label.isEmpty() && !t.label.isEmpty()) {
                merged = new RemoteDeviceTarget(target.host, target.port, target.serviceName, target.serial, target.guid,
                        t.label, target.automatic);
            }
        }
        list.removeIf(t -> t.sameDevice(target));
        list.add(0, merged);
        while (list.size() > HISTORY_SIZE) list.remove(list.size() - 1);
        saveHistory(list);
    }

    private void saveHistory(java.util.List<RemoteDeviceTarget> list) {
        org.json.JSONArray array = new org.json.JSONArray();
        for (RemoteDeviceTarget t : list) {
            try {
                array.put(new org.json.JSONObject().put("host", t.host).put("port", t.port).put("service", t.serviceName)
                        .put("serial", t.serial).put("guid", t.guid).put("label", t.label).put("automatic", t.automatic));
            } catch (org.json.JSONException ignored) {
            }
        }
        preferences.edit().putString("history", array.toString()).apply();
    }

    public boolean isRemote(String projectId) {
        return projectId != null && preferences.getBoolean("project:" + projectId, false);
    }

    public void setRemote(String projectId, boolean enabled) {
        if (projectId != null) preferences.edit().putBoolean("project:" + projectId, enabled).apply();
    }
}
