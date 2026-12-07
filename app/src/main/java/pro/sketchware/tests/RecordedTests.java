package pro.sketchware.tests;

import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import pro.sketchware.utility.SketchwarePaths;

/**
 * UI tests recorded on the cloud emulator, one JSON file per test under {@code .sketchware/tests/<sc_id>/}.
 * The results of the last CI run are kept next to them ({@code .last-run/}).
 */
public final class RecordedTests {

    private RecordedTests() {
    }

    public static File dir(String scId) {
        return new File(SketchwarePaths.getRoot(), "tests/" + scId);
    }

    /** Folder of the last CI run: results.json, summary.txt, run.txt and the screenshots. */
    public static File lastRunDir(String scId) {
        return new File(dir(scId), ".last-run");
    }

    public static List<File> list(String scId) {
        File[] files = dir(scId).listFiles((d, name) -> name.endsWith(".json") && !name.startsWith("."));
        if (files == null) return new ArrayList<>();
        Arrays.sort(files, (a, b) -> Long.compare(a.lastModified(), b.lastModified()));
        return new ArrayList<>(Arrays.asList(files));
    }

    public static int count(String scId) {
        return list(scId).size();
    }

    @Nullable
    public static JSONObject load(File file) {
        try {
            return new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } catch (IOException | JSONException e) {
            return null;
        }
    }

    public static String nameOf(File file) {
        JSONObject test = load(file);
        String name = test == null ? null : test.optString("name", null);
        return name == null || name.isEmpty() ? file.getName().replaceFirst("\\.json$", "") : name;
    }

    /** "Test 1", "Test 2", … the first name not used yet. */
    public static String suggestName(String scId) {
        List<String> used = new ArrayList<>();
        for (File f : list(scId)) used.add(nameOf(f).toLowerCase(Locale.ROOT));
        for (int i = 1; ; i++) {
            String name = "Test " + i;
            if (!used.contains(name.toLowerCase(Locale.ROOT))) return name;
        }
    }

    public static File save(String scId, JSONObject test) throws IOException {
        File dir = dir(scId);
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
        String base = fileName(test.optString("name", "test"));
        File file = new File(dir, base + ".json");
        for (int i = 2; file.exists(); i++) file = new File(dir, base + "-" + i + ".json");
        write(file, test);
        return file;
    }

    public static void write(File file, JSONObject test) throws IOException {
        try {
            Files.write(file.toPath(), test.toString(1).getBytes(StandardCharsets.UTF_8));
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** Renames the test (inside the file; the file name follows). */
    public static File rename(String scId, File file, String name) throws IOException {
        JSONObject test = load(file);
        if (test == null) throw new IOException("Can't read " + file.getName());
        try {
            test.put("name", name);
        } catch (JSONException e) {
            throw new IOException(e);
        }
        File target = new File(file.getParentFile(), fileName(name) + ".json");
        if (!target.equals(file)) {
            for (int i = 2; target.exists(); i++) target = new File(file.getParentFile(), fileName(name) + "-" + i + ".json");
        }
        write(target, test);
        if (!target.equals(file)) {
            long modified = file.lastModified();
            //noinspection ResultOfMethodCallIgnored
            file.delete();
            //noinspection ResultOfMethodCallIgnored
            target.setLastModified(modified);
        }
        return target;
    }

    static String fileName(String name) {
        String s = name.trim().replaceAll("[^\\p{L}\\p{N}._ -]+", "_").replace(' ', '_');
        if (s.length() > 60) s = s.substring(0, 60);
        return s.isEmpty() || s.startsWith(".") ? "test" + s : s;
    }
}
