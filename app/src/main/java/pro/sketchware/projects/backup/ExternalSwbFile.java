package pro.sketchware.projects.backup;

import java.io.*;
import java.util.*;
import java.util.zip.*;

/** Private, unique staging of external documents. Inspection never extracts or changes a project. */
public final class ExternalSwbFile {
    private static final long MAX_BYTES = 2L * 1024 * 1024 * 1024;
    private static final int MAX_ENTRIES = 50_000;
    public final File file;
    public final String name;
    public final boolean localLibraries;
    private ExternalSwbFile(File file, String name, boolean libraries) { this.file=file;this.name=name;localLibraries=libraries; }

    public static ExternalSwbFile stage(InputStream input, File cache, String displayName) throws IOException {
        if (input == null) throw new IOException("The document provider did not return a stream");
        File target = null;
        try (InputStream in = input) {
            if (!cache.isDirectory() && !cache.mkdirs()) throw new IOException("Cannot create private backup cache");
            target = File.createTempFile("external-backup-", ".swb", cache);
            try (OutputStream out = new BufferedOutputStream(new FileOutputStream(target))) {
                byte[] buffer = new byte[64 * 1024]; long total = 0; int count;
                while ((count = in.read(buffer)) != -1) {
                    total += count;
                    if (total > MAX_BYTES) throw new IOException("Backup exceeds the 2 GiB import limit");
                    out.write(buffer, 0, count);
                }
                if (total == 0) throw new IOException("The backup file is empty");
            }
            boolean project=false, data=false, libraries=false; long expanded=0; int entries=0;
            Set<String> names = new HashSet<>();
            try (ZipFile zip = new ZipFile(target)) {
                Enumeration<? extends ZipEntry> all = zip.entries();
                while (all.hasMoreElements()) {
                    ZipEntry entry = all.nextElement(); String name = entry.getName();
                    if (++entries > MAX_ENTRIES) throw new IOException("Too many backup entries");
                    if (name.startsWith("/") || name.contains("\\") || name.matches("^[A-Za-z]:.*")
                            || Arrays.asList(name.split("/")).contains("..") || Arrays.asList(name.split("/")).contains(".") || !names.add(name)) throw new IOException("Unsafe/duplicate backup entry");
                    if (entry.getSize() < 0 || entry.getSize() > MAX_BYTES - expanded) throw new IOException("Backup expanded size exceeds 2 GiB");
                    expanded += entry.getSize();
                    if (name.equals("project") && !entry.isDirectory() && entry.getSize() > 0) project=true;
                    if (name.startsWith("data/") && !entry.isDirectory()) data=true;
                    if (name.startsWith("local_libs/")) libraries=true;
                }
            }
            if (!project || !data) throw new IOException("This file is not a Sketchware SWB project backup");
            String name = displayName == null ? "project.swb" : new File(displayName.replace('\\', '/')).getName();
            if (name.isBlank()) name = "project.swb";
            return new ExternalSwbFile(target, name, libraries);
        } catch (IOException | RuntimeException error) {
            if (target != null) target.delete();
            throw error;
        }
    }
}
