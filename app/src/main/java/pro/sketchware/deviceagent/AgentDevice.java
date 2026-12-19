package pro.sketchware.deviceagent;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.IOException;

/**
 * A device the AI can use like a person: read the screen, tap, type, scroll, start the app and read its crashes.
 * One implementation per place the app runs: the cloud emulator, BlackBox, this phone. All calls block (background
 * thread). Coordinates are screen pixels.
 */
public interface AgentDevice {

    /** Shown to the user and the AI, e.g. "Cloud emulator (Android API 34)". */
    String label();

    /** The app under test: the only app the AI may control. */
    String packageName();

    /** Width and height of the screen in pixels. */
    int[] screenSize() throws IOException;

    /** The elements on screen. */
    UiTree ui() throws IOException;

    /** A PNG or JPEG of the screen, or null when this device can't take screenshots. */
    @Nullable
    byte[] screenshot() throws IOException;

    void tap(int x, int y) throws IOException;

    void longPress(int x, int y) throws IOException;

    void swipe(int x1, int y1, int x2, int y2, int durationMs) throws IOException;

    /** Types into the focused field; {@code clear}: deletes its current text first. */
    void type(String text, boolean clear) throws IOException;

    /** Whether {@link #type} can type this text (some devices only type ASCII). */
    boolean canType(String text);

    /** back, enter, tab or delete. */
    void key(String key) throws IOException;

    /** (Re)starts the app. */
    void launch() throws IOException;

    /** Installs this APK of the app and starts it (the result line of the installer). */
    String install(File apk) throws IOException;

    /** Forgets the crashes so far: {@link #crashes} then only returns new ones. */
    void clearCrashes() throws IOException;

    /** The crash log of the app ("" when it didn't crash). */
    String crashes() throws IOException;

    /** The last lines of the app's log. */
    String logcat(int lines) throws IOException;
}
