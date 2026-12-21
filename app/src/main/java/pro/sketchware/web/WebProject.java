package pro.sketchware.web;

import androidx.annotation.NonNull;

import com.besome.sketch.beans.ProjectFileBean;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import a.a.a.jC;
import a.a.a.kC;
import a.a.a.wq;
import pro.sketchware.flutter.FlutterGenerator;
import pro.sketchware.flutter.FlutterProject;
import pro.sketchware.project.ProjectLanguage;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Sketchware Arena: files of a web project.
 * <ul>
 *     <li>The user's code: {@code .sketchware/data/<sc_id>/files/web/} — one {@code <screen>.js} per screen (created
 *     once, never overwritten) plus any other file the user or the AI Agent puts there ({@code style.css},
 *     {@code common.js}, JSON data, libraries…). It is part of the project, so backups and the AI Agent see it.</li>
 *     <li>The website: {@code .sketchware/mysc/<sc_id>-web/} — rebuilt on every Run from the Designer (pages + CSS),
 *     the images / fonts of the project and the web folder above.</li>
 * </ul>
 */
public final class WebProject {

    private WebProject() {
    }

    /** {@code MainActivity.java} → {@code main.html} (the page of the screen). */
    @NonNull
    public static String pageFileName(@NonNull String javaFileName) {
        return screenName(javaFileName) + ".html";
    }

    /** {@code MainActivity.java} → {@code main}; {@code SecondPageActivity.java} → {@code second_page}. */
    @NonNull
    public static String screenName(@NonNull String javaFileName) {
        String dart = ProjectLanguage.dartFileName(javaFileName);
        return dart.substring(0, dart.length() - ".dart".length());
    }

    /** The folder of the user's JavaScript / CSS files. */
    @NonNull
    public static File codeDir(@NonNull String scId) {
        return new File(SketchwarePaths.getRoot(), "data/" + scId + "/files/web");
    }

    /** The generated website. */
    @NonNull
    public static File outputDir(@NonNull String scId) {
        return new File(wq.d(scId) + "-web");
    }

    @NonNull
    public static File jsFile(@NonNull String scId, @NonNull String screen) {
        return new File(codeDir(scId), screen + ".js");
    }

    /** The screens of the project (xml base names), main first. */
    @NonNull
    public static List<String> screens(@NonNull String scId) {
        List<String> out = new ArrayList<>();
        try {
            for (ProjectFileBean f : jC.b(scId).b()) {
                if ("main".equals(f.fileName)) out.add(0, f.fileName);
                else out.add(f.fileName);
            }
        } catch (Exception ignored) {
        }
        if (out.isEmpty()) out.add("main");
        return out;
    }

    /** Creates the JavaScript file of a screen the first time; returns it. */
    @NonNull
    public static File ensureJs(@NonNull String scId, @NonNull String screen) throws IOException {
        File f = jsFile(scId, screen);
        if (!f.isFile()) {
            File dir = f.getParentFile();
            if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
            write(f, jsTemplate(screen));
        }
        return f;
    }

    @NonNull
    static String jsTemplate(@NonNull String screen) {
        return "// " + screen + ".js — the code of " + screen + ".html (Sketchware Arena web project)\n"
                + "//\n"
                + "// Every widget of the Designer is a plain HTML element whose id is its name in Sketchware:\n"
                + "//   const button1 = document.getElementById(\"button1\");\n"
                + "// CheckBox / Switch / RadioButton: the <input> has the id, its text is \"<id>-label\".\n"
                + "// ListView / GridView items: <template id=\"sw-item-<custom view>\">, the views in it have class=\"<name>\".\n"
                + "// Other screens are normal pages: location.href = \"second.html\";\n"
                + "// Your own CSS: style.css in the Files tab (linked by every page). Shared code: common.js.\n"
                + "\n"
                + "// button1.addEventListener(\"click\", () => {\n"
                + "//   textview1.textContent = \"Hello from " + screen + ".js\";\n"
                + "// });\n";
    }

    /**
     * Builds the website in {@link #outputDir}. Background thread.
     *
     * @return the output folder
     */
    @NonNull
    public static File generate(@NonNull String scId) throws IOException {
        FlutterGenerator.Project project = FlutterProject.load(scId);
        File out = outputDir(scId);
        if (out.exists()) deleteRecursive(out);
        if (!out.mkdirs()) throw new IOException("Can't create " + out);

        /* the user's files (created for every screen the first time) */
        for (FlutterGenerator.Screen s : project.screens) ensureJs(scId, s.fileName);
        File code = codeDir(scId);
        Set<String> extra = new HashSet<>();
        String[] names = code.list();
        if (names != null) for (String n : names) extra.add(n);

        /* pages + CSS from the Designer */
        Map<String, String> files = new WebGenerator(project, extra).generate();
        for (Map.Entry<String, String> e : files.entrySet()) {
            if (extra.contains(e.getKey())) continue; // the user's own file wins (e.g. a hand-written index.html)
            write(new File(out, e.getKey()), e.getValue());
        }
        copyDir(code, out);

        /* images and fonts of the project */
        kC resources = jC.d(scId);
        for (Map.Entry<String, String> image : project.images.entrySet()) {
            try {
                String path = resources.f(image.getKey());
                if (path != null && new File(path).isFile()) copy(new File(path), new File(out, "images/" + image.getValue()));
            } catch (Exception ignored) {
            }
        }
        for (Map.Entry<String, String> font : project.fonts.entrySet()) {
            try {
                String path = resources.d(font.getKey());
                if (path != null && new File(path).isFile()) copy(new File(path), new File(out, "fonts/" + font.getValue()));
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** "Show source code": the page, CSS and JavaScript of every screen. */
    @NonNull
    public static LinkedHashMap<String, String> sources(@NonNull String scId) {
        LinkedHashMap<String, String> out = new LinkedHashMap<>();
        FlutterGenerator.Project project = FlutterProject.load(scId);
        Set<String> extra = new HashSet<>();
        String[] names = codeDir(scId).list();
        if (names != null) for (String n : names) extra.add(n);
        WebGenerator generator = new WebGenerator(project, extra);
        for (FlutterGenerator.Screen s : project.screens) {
            String[] page = generator.screen(s);
            out.put(s.fileName + ".html", page[0]);
            out.put(s.fileName + ".css", page[1]);
            File js = jsFile(scId, s.fileName);
            try {
                out.put(s.fileName + ".js", js.isFile() ? read(js) : jsTemplate(s.fileName));
            } catch (IOException e) {
                out.put(s.fileName + ".js", "// " + e.getMessage());
            }
        }
        return out;
    }

    /** Zips the website (call {@link #generate} first). */
    public static void zip(@NonNull File site, @NonNull File zip) throws IOException {
        try (ZipOutputStream zos = new ZipOutputStream(new FileOutputStream(zip))) {
            zipDir(site, "", zos);
        }
    }

    private static void zipDir(File dir, String prefix, ZipOutputStream zos) throws IOException {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String name = prefix + f.getName();
            if (f.isDirectory()) {
                zipDir(f, name + "/", zos);
            } else {
                zos.putNextEntry(new ZipEntry(name));
                try (InputStream in = new FileInputStream(f)) {
                    byte[] buf = new byte[64 * 1024];
                    int r;
                    while ((r = in.read(buf)) != -1) zos.write(buf, 0, r);
                }
                zos.closeEntry();
            }
        }
    }

    // ------------------------------------------------------------------ files

    static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    static void write(File f, String text) throws IOException {
        File dir = f.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
        try (OutputStream o = new FileOutputStream(f)) {
            o.write(text.getBytes(StandardCharsets.UTF_8));
        }
    }

    private static void copy(File from, File to) throws IOException {
        File dir = to.getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("Can't create " + dir);
        try (InputStream in = new FileInputStream(from); OutputStream o = new FileOutputStream(to)) {
            byte[] buf = new byte[64 * 1024];
            int r;
            while ((r = in.read(buf)) != -1) o.write(buf, 0, r);
        }
    }

    private static void copyDir(File from, File to) throws IOException {
        File[] files = from.listFiles();
        if (files == null) return;
        for (File f : files) {
            File target = new File(to, f.getName());
            if (f.isDirectory()) copyDir(f, target);
            else copy(f, target);
        }
    }

    static void deleteRecursive(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteRecursive(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
