package mod.jbk.build.compiler.dex;

import androidx.annotation.Nullable;

import com.android.tools.r8.ClassFileResourceProvider;
import com.android.tools.r8.CompilationFailedException;
import com.android.tools.r8.CompilationMode;
import com.android.tools.r8.D8;
import com.android.tools.r8.D8Command;
import com.android.tools.r8.Diagnostic;
import com.android.tools.r8.DiagnosticsHandler;
import com.android.tools.r8.DirectoryClassFileProvider;
import com.android.tools.r8.OutputMode;
import com.android.tools.r8.ProgramResource;

import java.io.DataInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

/**
 * Per-class DEX cache: each .class file of the project is dexed into its own DEX file (D8's DexFilePerClassFile, which
 * keeps lambdas and other synthetic classes with their class), cached by the hash of the class file. A build only dexes
 * the classes that changed, then merges all pieces (merging DEX files is much cheaper than dexing classes).
 * <p>
 * Falls back to dexing everything when the settings changed (min API, desugaring) or, below API 24, when an interface
 * changed: D8 adds forwarding methods for default methods into the classes implementing it.
 */
public final class IncrementalDexer {

    public static final class Stats {
        public int total;
        public int dexed;
        public boolean full;

        @Override
        public String toString() {
            return full ? "dexed all " + total + " classes" : "dexed " + dexed + " of " + total + " classes (others cached)";
        }
    }

    private static final DiagnosticsHandler QUIET = new DiagnosticsHandler() {
        @Override
        public void warning(Diagnostic diagnostic) {
        }

        @Override
        public void info(Diagnostic diagnostic) {
        }
    };

    private IncrementalDexer() {
    }

    /**
     * @param classesDir    the compiled classes (root of the package folders)
     * @param cacheDir      where the per-class DEX files are kept (bin/dex-cache)
     * @param outputDir     bin/dex (classes.dex, classes2.dex, …)
     * @param libraries     android.jar + the libraries (D8's library files)
     * @param desugarConfig core library desugaring configuration, or null
     */
    public static Stats dex(File classesDir, File cacheDir, File outputDir, int minApi, Collection<Path> libraries,
                            @Nullable String desugarConfig) throws CompilationFailedException, IOException {
        Stats stats = new Stats();
        String settingsKey = "api=" + minApi + ";desugar=" + (desugarConfig == null ? "-" : Integer.toHexString(desugarConfig.hashCode()))
                + (pro.sketchware.debugger.DebugBuild.isActive() ? ";debug" : "");

        File indexFile = new File(cacheDir, "index.properties");
        Properties index = new Properties();
        if (indexFile.isFile()) {
            try (InputStream in = new FileInputStream(indexFile)) {
                index.load(in);
            } catch (IOException e) {
                index.clear();
            }
        }
        boolean full = !settingsKey.equals(index.getProperty("#settings"));

        /* hash every class file */
        Map<String, String> hashes = new LinkedHashMap<>();
        List<String> classFiles = new ArrayList<>();
        collect(classesDir, "", classFiles);
        for (String rel : classFiles) hashes.put(rel, hash(new File(classesDir, rel)));
        stats.total = classFiles.size();

        List<String> changed = new ArrayList<>();
        for (String rel : classFiles) {
            if (full || !hashes.get(rel).equals(index.getProperty(rel)) || !cachedDex(cacheDir, rel).isFile()) changed.add(rel);
        }
        if (!full && minApi < 24) {
            for (String rel : changed) {
                if (index.getProperty(rel) != null && isInterface(new File(classesDir, rel))) {
                    full = true;
                    break;
                }
            }
        }
        if (full) {
            deleteRecursively(cacheDir);
            changed = classFiles;
            index.clear();
        }
        stats.full = full;
        stats.dexed = changed.size();
        cacheDir.mkdirs();

        /* dex the changed classes, each into its own DEX file */
        if (!changed.isEmpty()) {
            File tmp = new File(cacheDir.getParentFile(), cacheDir.getName() + ".tmp");
            deleteRecursively(tmp);
            tmp.mkdirs();
            Set<String> programDescriptors = new HashSet<>();
            List<Path> program = new ArrayList<>();
            for (String rel : changed) {
                program.add(new File(classesDir, rel).toPath());
                programDescriptors.add("L" + rel.substring(0, rel.length() - ".class".length()) + ";");
            }
            D8Command.Builder command = D8Command.builder(QUIET)
                    .setMode(pro.sketchware.debugger.DebugBuild.isActive() ? CompilationMode.DEBUG : CompilationMode.RELEASE)
                    .setIntermediate(true)
                    .setMinApiLevel(minApi)
                    .addLibraryFiles(libraries)
                    .addProgramFiles(program)
                    .setOutput(tmp.toPath(), OutputMode.DexFilePerClassFile);
            if (!full) {
                /* the unchanged classes of the project, for desugaring (lambdas, default methods, …) */
                command.addClasspathResourceProvider(new Excluding(DirectoryClassFileProvider.fromDirectory(classesDir.toPath()),
                        programDescriptors));
            }
            if (desugarConfig != null) command.addDesugaredLibraryConfiguration(desugarConfig);
            D8.run(command.build());
            for (String rel : changed) {
                File cached = cachedDex(cacheDir, rel);
                File produced = new File(tmp, rel.substring(0, rel.length() - ".class".length()) + ".dex");
                if (cached.isFile()) cached.delete();
                File parent = cached.getParentFile();
                if (parent != null) parent.mkdirs();
                if (produced.isFile()) {
                    if (!produced.renameTo(cached)) copy(produced, cached);
                } else {
                    /* D8 produced nothing for it (e.g. module-info): remember an empty piece */
                    Files.write(cached.toPath(), new byte[0]);
                }
                index.setProperty(rel, hashes.get(rel));
            }
            deleteRecursively(tmp);
        }

        /* forget removed classes */
        for (String key : new ArrayList<>(index.stringPropertyNames())) {
            if (!key.startsWith("#") && !hashes.containsKey(key)) {
                index.remove(key);
                cachedDex(cacheDir, key).delete();
            }
        }
        index.setProperty("#settings", settingsKey);

        /* merge all pieces into bin/dex */
        List<Path> pieces = new ArrayList<>();
        for (String rel : classFiles) {
            File dex = cachedDex(cacheDir, rel);
            if (dex.length() > 0) pieces.add(dex.toPath());
        }
        deleteRecursively(outputDir);
        outputDir.mkdirs();
        if (!pieces.isEmpty()) {
            D8Command.Builder merge = D8Command.builder(QUIET)
                    .setMode(pro.sketchware.debugger.DebugBuild.isActive() ? CompilationMode.DEBUG : CompilationMode.RELEASE)
                    .setIntermediate(true)
                    .setMinApiLevel(minApi)
                    .addLibraryFiles(libraries)
                    .addProgramFiles(pieces)
                    .setOutput(outputDir.toPath(), OutputMode.DexIndexed);
            if (desugarConfig != null) merge.addDesugaredLibraryConfiguration(desugarConfig);
            D8.run(merge.build());
        }
        try (OutputStream out = new FileOutputStream(indexFile)) {
            index.store(out, null);
        }
        return stats;
    }

    private static File cachedDex(File cacheDir, String rel) {
        return new File(cacheDir, rel.substring(0, rel.length() - ".class".length()) + ".dex");
    }

    private static void collect(File dir, String prefix, List<String> out) {
        File[] files = dir.listFiles();
        if (files == null) return;
        java.util.Arrays.sort(files);
        for (File f : files) {
            if (f.isDirectory()) collect(f, prefix + f.getName() + "/", out);
            else if (f.getName().endsWith(".class") && !f.getName().equals("module-info.class")) out.add(prefix + f.getName());
        }
    }

    private static String hash(File file) throws IOException {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            md.update(Files.readAllBytes(file.toPath()));
            StringBuilder sb = new StringBuilder();
            for (byte b : md.digest()) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** Reads the access flags behind the constant pool of a class file. */
    static boolean isInterface(File classFile) {
        try (DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(new FileInputStream(classFile)))) {
            if (in.readInt() != 0xCAFEBABE) return false;
            in.readUnsignedShort();
            in.readUnsignedShort();
            int count = in.readUnsignedShort();
            for (int i = 1; i < count; i++) {
                int tag = in.readUnsignedByte();
                switch (tag) {
                    case 1:
                        in.skipBytes(in.readUnsignedShort());
                        break;
                    case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
                        in.skipBytes(4);
                        break;
                    case 5: case 6:
                        in.skipBytes(8);
                        i++;
                        break;
                    case 7: case 8: case 16: case 19: case 20:
                        in.skipBytes(2);
                        break;
                    case 15:
                        in.skipBytes(3);
                        break;
                    default:
                        return true; // unknown: be safe (full dex)
                }
            }
            return (in.readUnsignedShort() & 0x0200) != 0;
        } catch (IOException e) {
            return true;
        }
    }

    private static void copy(File from, File to) throws IOException {
        Files.copy(from.toPath(), to.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
    }

    private static void deleteRecursively(File f) {
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteRecursively(c);
        f.delete();
    }

    /** A classpath provider without the classes that are program input of the same D8 run. */
    private static final class Excluding implements ClassFileResourceProvider {
        private final ClassFileResourceProvider delegate;
        private final Set<String> excluded;

        Excluding(ClassFileResourceProvider delegate, Set<String> excluded) {
            this.delegate = delegate;
            this.excluded = excluded;
        }

        @Override
        public Set<String> getClassDescriptors() {
            Set<String> all = new HashSet<>(delegate.getClassDescriptors());
            all.removeAll(excluded);
            return all;
        }

        @Override
        public ProgramResource getProgramResource(String descriptor) {
            return excluded.contains(descriptor) ? null : delegate.getProgramResource(descriptor);
        }
    }
}
