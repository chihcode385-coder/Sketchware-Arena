package pro.sketchware.fragments.settings.events;

import android.os.Environment;

import java.io.File;
import pro.sketchware.utility.SketchwarePaths;

public class EventsManagerConstants {
    public static final File EVENT_EXPORT_LOCATION = new File(SketchwarePaths.getRoot(), "data/system/export/events/");
    public static final File EVENTS_FILE = new File(SketchwarePaths.getRoot(), "data/system/events.json");
    public static final File LISTENERS_FILE = new File(SketchwarePaths.getRoot(), "data/system/listeners.json");
}