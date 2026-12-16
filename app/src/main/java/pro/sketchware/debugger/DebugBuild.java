package pro.sketchware.debugger;

/**
 * Whether the build that is running now is a Debug build: debuggable manifest, Java compiled with all debug
 * information (local variables), DEX in debug mode, no shrinking / obfuscation.
 */
public final class DebugBuild {
    private static volatile boolean active;

    private DebugBuild() {
    }

    public static boolean isActive() {
        return active;
    }

    public static void setActive(boolean value) {
        active = value;
    }
}
