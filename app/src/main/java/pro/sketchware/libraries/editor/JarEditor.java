package pro.sketchware.libraries.editor;

import org.objectweb.asm.ClassReader;
import org.objectweb.asm.util.TraceClassVisitor;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

/**
 * Sketchware Arena: browses a .jar / .aar / .zip, extracts text entries for editing, shows .class files as readable
 * bytecode (ASM's Textifier, read only) and repacks the archive with the edited entries.
 */
public final class JarEditor {

    public static final class Entry {
        public final String path;
        public final long size;

        Entry(String path, long size) {
            this.path = path;
            this.size = size;
        }

        public String name() {
            String p = path.endsWith("/") ? path.substring(0, path.length() - 1) : path;
            int slash = p.lastIndexOf('/');
            return slash < 0 ? p : p.substring(slash + 1);
        }

        public boolean isClass() {
            return path.endsWith(".class");
        }
    }

    private static final String[] TEXT_EXTENSIONS = {
            "txt", "xml", "json", "properties", "pro", "cfg", "conf", "mf", "sf", "md", "java", "kt", "kts", "gradle",
            "html", "htm", "css", "js", "yml", "yaml", "toml", "ini", "smali", "list", "version", "csv", "sh", "pg",
            "proto", "aidl", "rules", "license", "notice"
    };

    private File archive;
    private final File workDir;
    private final Map<String, Entry> entries = new TreeMap<>();
    /** entry path → edited file in the work dir */
    private final Map<String, File> edited = new LinkedHashMap<>();

    public JarEditor(File archive, File workDir) {
        this.archive = archive;
        this.workDir = workDir;
    }

    public File file() {
        return archive;
    }

    public void load() throws IOException {
        entries.clear();
        try (ZipFile zip = new ZipFile(archive)) {
            Enumeration<? extends ZipEntry> e = zip.entries();
            while (e.hasMoreElements()) {
                ZipEntry z = e.nextElement();
                if (z.isDirectory()) continue;
                entries.put(z.getName(), new Entry(z.getName(), z.getSize()));
            }
        }
        if (!workDir.exists() && !workDir.mkdirs()) throw new IOException("Can't create " + workDir);
    }

    public int entryCount() {
        return entries.size();
    }

    /** Direct children of a folder ("" = root): folders first (paths ending in "/"), then files. */
    public List<Entry> list(String folder) {
        List<Entry> dirs = new ArrayList<>();
        List<Entry> files = new ArrayList<>();
        Map<String, long[]> seenDirs = new TreeMap<>();
        for (Entry entry : entries.values()) {
            if (!entry.path.startsWith(folder)) continue;
            String rest = entry.path.substring(folder.length());
            int slash = rest.indexOf('/');
            if (slash < 0) {
                files.add(entry);
            } else {
                String dir = folder + rest.substring(0, slash + 1);
                long[] count = seenDirs.get(dir);
                if (count == null) seenDirs.put(dir, new long[]{1});
                else count[0]++;
            }
        }
        for (Map.Entry<String, long[]> dir : seenDirs.entrySet()) dirs.add(new Entry(dir.getKey(), dir.getValue()[0]));
        Collections.sort(files, (a, b) -> a.path.compareToIgnoreCase(b.path));
        List<Entry> out = new ArrayList<>(dirs);
        out.addAll(files);
        return out;
    }

    public boolean isEdited(String path) {
        return edited.containsKey(path);
    }

    public boolean hasEdits() {
        return !edited.isEmpty();
    }

    public int editCount() {
        return edited.size();
    }

    public static boolean isText(String path) {
        String name = path.substring(path.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
        int dot = name.lastIndexOf('.');
        if (dot < 0) return true;
        String ext = name.substring(dot + 1);
        for (String t : TEXT_EXTENSIONS) if (t.equals(ext)) return true;
        return false;
    }

    /** True when the bytes look like text (no NUL bytes in the first 8 KB). */
    public static boolean looksLikeText(byte[] bytes) {
        int n = Math.min(bytes.length, 8192);
        for (int i = 0; i < n; i++) if (bytes[i] == 0) return false;
        return true;
    }

    public byte[] read(String path) throws IOException {
        File local = edited.get(path);
        if (local != null) return Files.readAllBytes(local.toPath());
        try (ZipFile zip = new ZipFile(archive)) {
            ZipEntry entry = zip.getEntry(path);
            if (entry == null) throw new IOException("Entry not found: " + path);
            try (InputStream in = zip.getInputStream(entry)) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[16384];
                int r;
                while ((r = in.read(buffer)) > 0) out.write(buffer, 0, r);
                return out.toByteArray();
            }
        }
    }

    private File localFile(String path, String suffix) {
        String safe = path.replaceAll("[^A-Za-z0-9._$-]", "_");
        return new File(workDir, safe + suffix);
    }

    /** Extracts an entry to a file that can be edited (kept between calls so earlier edits stay). */
    public File extract(String path) throws IOException {
        File local = localFile(path, "");
        if (edited.containsKey(path) && local.exists()) return local;
        Files.write(local.toPath(), read(path));
        return local;
    }

    /** Remembers an extracted entry as edited when its text changed. */
    public void markEdited(String path, String originalText, String currentText) {
        if (originalText != null && originalText.equals(currentText)) return;
        edited.put(path, localFile(path, ""));
    }

    /** Readable bytecode of a .class entry (javap -c style), written to a read-only view file. */
    public File classText(String path) throws IOException {
        byte[] bytes = read(path);
        StringWriter text = new StringWriter();
        try {
            ClassReader reader = new ClassReader(bytes);
            reader.accept(new TraceClassVisitor(new PrintWriter(text)), ClassReader.SKIP_FRAMES);
        } catch (RuntimeException e) {
            throw new IOException("Can't read class: " + e.getMessage(), e);
        }
        File out = localFile(path, ".txt");
        Files.write(out.toPath(), ("// " + path + " (bytecode, read only)\n\n" + text).getBytes(StandardCharsets.UTF_8));
        return out;
    }

    /** Writes the archive with every edited entry replaced. */
    public void save(File output) throws IOException {
        File tmp = new File(output.getAbsolutePath() + ".tmp");
        try (ZipFile zip = new ZipFile(archive);
             ZipOutputStream out = new ZipOutputStream(new FileOutputStream(tmp))) {
            Enumeration<? extends ZipEntry> e = zip.entries();
            byte[] buffer = new byte[16384];
            while (e.hasMoreElements()) {
                ZipEntry z = e.nextElement();
                ZipEntry copy = new ZipEntry(z.getName());
                copy.setTime(z.getTime());
                if (z.getComment() != null) copy.setComment(z.getComment());
                out.putNextEntry(copy);
                File local = edited.get(z.getName());
                if (local != null) {
                    out.write(Files.readAllBytes(local.toPath()));
                } else if (!z.isDirectory()) {
                    try (InputStream in = zip.getInputStream(z)) {
                        int r;
                        while ((r = in.read(buffer)) > 0) out.write(buffer, 0, r);
                    }
                }
                out.closeEntry();
            }
        }
        if (output.exists() && !output.delete()) throw new IOException("Can't replace " + output);
        if (!tmp.renameTo(output)) throw new IOException("Can't write " + output);
        edited.clear();
        archive = output;
        load();
    }
}
