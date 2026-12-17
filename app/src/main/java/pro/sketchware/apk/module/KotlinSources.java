package pro.sketchware.apk.module;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import pro.sketchware.apk.module.kotlin.JavaToKotlin;

/**
 * APK → Module in Kotlin: turns the Java jadx wrote (src/main/java) into Kotlin (src/main/kotlin, same packages)
 * with the offline {@link JavaToKotlin} converter. A file it can't convert (code jadx couldn't restore, Java-only
 * constructs) stays Java next to the Kotlin files, so the module is mixed but complete; Gradle and the in-app build
 * compile both. Libraries (androidx, kotlin, com.google…) stay Java unless asked for; the {@code kotlin} packages
 * always do (only the Kotlin standard library may declare them).
 */
public final class KotlinSources {

    public interface Listener {
        /** @param phase "scan" (reading what the project declares) or "convert" */
        void progress(String phase, int done, int total, int converted, int keptJava);

        void current(String file);

        void log(String line);
    }

    public static final class Result {
        /** files now Kotlin */
        public int converted;
        /** files that stay Java because the converter couldn't handle them */
        public int keptJava;
        /** library files left as Java */
        public int libraries;
        public long millis;
    }

    private KotlinSources() {
    }

    /** Converts the sources of the app module jadx wrote ({@link ApkProjects#fixSourceSet} done). */
    public static Result convert(File appDir, boolean libraries, int threads, Listener listener)
            throws IOException, InterruptedException {
        long started = System.currentTimeMillis();
        Result result = new Result();
        File javaDir = new File(appDir, "src/main/java");
        File kotlinDir = new File(appDir, "src/main/kotlin");
        List<String> all = new ArrayList<>();
        list(javaDir, "", all);
        Collections.sort(all);
        List<String> files = new ArrayList<>();
        for (String rel : all) {
            String dir = rel.lastIndexOf('/') < 0 ? "" : rel.substring(0, rel.lastIndexOf('/'));
            boolean kotlinPackage = dir.equals("kotlin") || dir.startsWith("kotlin/");
            if (kotlinPackage || (!libraries && ApkProjects.inLibraryPackage(dir))) result.libraries++;
            else files.add(rel);
        }
        listener.log("Kotlin: " + files.size() + " files to convert, " + result.libraries + " library files stay Java"
                + ", up to " + JavaToKotlin.maxSourceChars() / 1000 + "k characters per file");

        /* 1. what the project declares (interfaces, open classes, member types, nullability) — all files, libraries
         * too: the app's code calls them */
        JavaToKotlin.Project project = new JavaToKotlin.Project();
        AtomicInteger scanned = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(Math.max(1, threads));
        try {
            List<Future<?>> jobs = new ArrayList<>();
            for (String rel : all) {
                jobs.add(pool.submit(() -> {
                    try {
                        project.scan(read(new File(javaDir, rel)));
                    } catch (IOException | RuntimeException | StackOverflowError ignored) {
                        /* that file just adds nothing */
                    }
                    int n = scanned.incrementAndGet();
                    if (n % 50 == 0 || n == all.size()) listener.progress("scan", n, all.size(), 0, 0);
                }));
            }
            await(jobs);

            /* 2. convert */
            AtomicInteger done = new AtomicInteger();
            AtomicInteger converted = new AtomicInteger();
            AtomicInteger kept = new AtomicInteger();
            List<String> failures = Collections.synchronizedList(new ArrayList<>());
            jobs.clear();
            for (String rel : files) {
                jobs.add(pool.submit(() -> {
                    File source = new File(javaDir, rel);
                    try {
                        String java = read(source);
                        if (JavaToKotlin.keepAsJava(rel, java)) {
                            kept.incrementAndGet();
                        } else {
                            String kotlin = JavaToKotlin.convert(java, project);
                            File target = new File(kotlinDir, rel.substring(0, rel.length() - ".java".length()) + ".kt");
                            File parent = target.getParentFile();
                            if (parent != null && !parent.isDirectory() && !parent.mkdirs() && !parent.isDirectory()) {
                                throw new IOException("Can't create " + parent);
                            }
                            Files.write(target.toPath(), kotlin.getBytes(StandardCharsets.UTF_8));
                            Files.delete(source.toPath());
                            converted.incrementAndGet();
                        }
                    } catch (JavaToKotlin.ConversionException | RuntimeException | StackOverflowError e) {
                        kept.incrementAndGet();
                        if (failures.size() < 40) failures.add(rel + ": " + firstLine(e.getMessage()));
                    } catch (IOException e) {
                        kept.incrementAndGet();
                        if (failures.size() < 40) failures.add(rel + ": " + e);
                    }
                    int n = done.incrementAndGet();
                    if (n % 10 == 0 || n == files.size()) {
                        listener.progress("convert", n, files.size(), converted.get(), kept.get());
                        listener.current(rel);
                    }
                }));
            }
            await(jobs);
            result.converted = converted.get();
            result.keptJava = kept.get();
            for (String f : failures) listener.log("  stays Java: " + f);
            if (result.keptJava > failures.size()) listener.log("  … " + (result.keptJava - failures.size()) + " more stay Java");
        } finally {
            pool.shutdownNow();
        }
        deleteEmptyDirs(javaDir);
        result.millis = System.currentTimeMillis() - started;
        listener.log("Kotlin: " + result.converted + " files converted, " + result.keptJava + " stay Java, "
                + result.libraries + " library files stay Java (" + result.millis / 1000 + " s)");
        return result;
    }

    private static void await(List<Future<?>> jobs) throws InterruptedException, IOException {
        for (Future<?> f : jobs) {
            try {
                f.get();
            } catch (java.util.concurrent.ExecutionException e) {
                Throwable cause = e.getCause();
                if (cause instanceof OutOfMemoryError oom) throw oom;
                throw new IOException(cause);
            }
        }
    }

    private static String firstLine(String s) {
        if (s == null) return "?";
        int nl = s.indexOf('\n');
        String line = nl < 0 ? s : s.substring(0, nl);
        return line.length() > 160 ? line.substring(0, 160) + "…" : line;
    }

    private static void list(File dir, String rel, List<String> out) {
        File[] children = dir.listFiles();
        if (children == null) return;
        for (File c : children) {
            String path = rel.isEmpty() ? c.getName() : rel + "/" + c.getName();
            if (c.isDirectory()) list(c, path, out);
            else if (c.getName().endsWith(".java")) out.add(path);
        }
    }

    private static String read(File f) throws IOException {
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    /** @return whether {@code dir} is gone (it had no files left) */
    private static boolean deleteEmptyDirs(File dir) {
        File[] children = dir.listFiles();
        if (children == null) return false;
        boolean empty = true;
        for (File c : children) {
            if (c.isDirectory()) {
                if (!deleteEmptyDirs(c)) empty = false;
            } else {
                empty = false;
            }
        }
        return empty && dir.delete();
    }

}
