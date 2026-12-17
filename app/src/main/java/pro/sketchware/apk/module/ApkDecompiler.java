package pro.sketchware.apk.module;

import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import jadx.api.JadxArgs;
import jadx.api.JadxDecompiler;
import jadx.api.ResourceFile;
import jadx.api.plugins.JadxPlugin;
import jadx.api.plugins.loader.JadxPluginLoader;
import jadx.api.security.JadxSecurityFlag;
import jadx.api.security.impl.JadxSecurity;
import jadx.core.export.ExportGradleType;
import jadx.core.plugins.files.IJadxFilesGetter;
import jadx.core.xmlgen.ResContainer;
import jadx.plugins.input.dex.DexInputPlugin;

/**
 * APK → Android Studio project with jadx: Java sources from the DEX files, decoded resources (binary XML,
 * resources.arsc → res/values), the manifest and Gradle scripts. Pure Java (the 9-patch decoding needs Android's
 * Bitmap, so it comes in through {@link NinePatchConverter}).
 * <p>
 * jadx's own 9-patch decoder uses java.awt (missing on Android) and only catches Exceptions, so a
 * {@link NoClassDefFoundError} would escape: every {@code .9.png} goes through our converter instead (custom
 * resource container factories are asked first).
 */
public final class ApkDecompiler {

    /** Progress of a decompilation (any thread). */
    public interface Listener {
        void stage(String stage);

        void progress(long done, long total);
    }

    /** Compiled 9-patch PNG (npTc chunk, no border) → source 9-patch (1px black border); null if it can't. */
    public interface NinePatchConverter {
        byte[] toSource(byte[] compiledPng, NinePatch chunk) throws Exception;
    }

    public static final class Result {
        /** root of the Gradle project jadx wrote (settings.gradle, app/) */
        public File projectDir;
        /** its app module (build.gradle, src/main/…) */
        public File appDir;
        public int classes;
        public int errors;
        public int warnings;
        public int ninePatches;
        public int ninePatchFailures;
        public long millis;
    }

    private ApkDecompiler() {
    }

    /**
     * Decompiles {@code apk} into {@code outDir} (made empty first) as a Gradle project.
     *
     * @param workDir jadx's config / cache / temp folders
     * @param threads decompiler threads (memory grows with them)
     */
    public static Result decompile(File apk, File outDir, File workDir, int threads, NinePatchConverter ninePatch,
                                   Listener listener) throws IOException {
        long start = System.currentTimeMillis();
        deleteRecursively(outDir);
        if (!outDir.mkdirs() && !outDir.isDirectory()) throw new IOException("Can't create " + outDir);
        Path config = dir(new File(workDir, "config"));
        Path cache = dir(new File(workDir, "cache"));
        Path temp = dir(new File(workDir, "temp"));

        JadxArgs args = new JadxArgs();
        args.setInputFile(apk);
        args.setOutDir(outDir);
        args.setThreadsCount(Math.max(1, threads));
        args.setExportAsGradleProject(true);
        args.setExportGradleType(ExportGradleType.ANDROID_APP);
        args.setShowInconsistentCode(true);
        args.setDeobfuscationOn(false);
        args.setRespectBytecodeAccModifiers(true);
        args.setFilesGetter(new IJadxFilesGetter() {
            @Override
            public Path getConfigDir() {
                return config;
            }

            @Override
            public Path getCacheDir() {
                return cache;
            }

            @Override
            public Path getTempDir() {
                return temp;
            }
        });
        /* the secure XML parser sets Xerces features Android's parser rejects */
        Set<JadxSecurityFlag> flags = EnumSet.allOf(JadxSecurityFlag.class);
        flags.remove(JadxSecurityFlag.SECURE_XML_PARSER);
        args.setSecurity(new JadxSecurity(flags));
        /* no ServiceLoader (R8 / Android): the DEX input is the only plugin */
        List<JadxPlugin> plugins = new ArrayList<>();
        plugins.add(new DexInputPlugin());
        args.setPluginLoader(new JadxPluginLoader() {
            @Override
            public List<JadxPlugin> load() {
                return plugins;
            }

            @Override
            public void close() {
            }
        });

        Result result = new Result();
        AtomicInteger ninePatches = new AtomicInteger();
        AtomicInteger ninePatchFailures = new AtomicInteger();
        try (JadxDecompiler jadx = new JadxDecompiler(args)) {
            jadx.getResourcesLoader().addResContainerFactory((ResourceFile file, InputStream in) -> {
                String name = file.getDeobfName();
                if (!name.endsWith(".9.png")) return null;
                ninePatches.incrementAndGet();
                byte[] png = readAll(in);
                try {
                    NinePatch chunk = NinePatch.find(png);
                    if (chunk != null && ninePatch != null) {
                        byte[] source = ninePatch.toSource(png, chunk);
                        if (source != null) return ResContainer.decodedData(name, source);
                    }
                } catch (Exception | LinkageError ignored) {
                    /* below */
                }
                ninePatchFailures.incrementAndGet();
                /* a compiled 9-patch has no border, aapt2 would reject it as .9.png: keep it as a plain image */
                return ResContainer.decodedData(name.substring(0, name.length() - ".9.png".length()) + ".png", png);
            });
            if (listener != null) listener.stage("load");
            jadx.load();
            result.classes = jadx.getClassesWithInners().size();
            if (listener != null) listener.stage("save");
            jadx.save(500, (done, total) -> {
                if (listener != null) listener.progress(done, total);
            });
            result.errors = jadx.getErrorsCount();
            result.warnings = jadx.getWarnsCount();
        }
        result.projectDir = outDir;
        result.appDir = new File(outDir, "app");
        if (!new File(result.appDir, "src/main").isDirectory()) result.appDir = outDir;
        result.ninePatches = ninePatches.get();
        result.ninePatchFailures = ninePatchFailures.get();
        result.millis = System.currentTimeMillis() - start;
        return result;
    }

    /** The npTc chunk of a compiled 9-patch PNG (big-endian, like the rest of PNG). */
    public static final class NinePatch {
        public int[] xDivs;
        public int[] yDivs;
        public int paddingLeft;
        public int paddingRight;
        public int paddingTop;
        public int paddingBottom;

        /** The npTc chunk of a PNG, or null. */
        public static NinePatch find(byte[] png) throws IOException {
            if (png.length < 8 || (png[0] & 0xFF) != 0x89 || png[1] != 'P' || png[2] != 'N' || png[3] != 'G') return null;
            int offset = 8;
            while (offset + 8 <= png.length) {
                int length = readInt(png, offset);
                if (length < 0 || offset + 12 + (long) length > png.length) return null;
                String type = new String(png, offset + 4, 4, java.nio.charset.StandardCharsets.ISO_8859_1);
                if (type.equals("npTc")) return parse(png, offset + 8, length);
                if (type.equals("IEND")) return null;
                offset += 12 + length;
            }
            return null;
        }

        static NinePatch parse(byte[] data, int offset, int length) throws IOException {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(data, offset, length));
            NinePatch p = new NinePatch();
            in.readUnsignedByte(); // wasDeserialized
            int xCount = in.readUnsignedByte();
            int yCount = in.readUnsignedByte();
            in.readUnsignedByte(); // numColors
            in.readInt(); // xDivsOffset
            in.readInt(); // yDivsOffset
            p.paddingLeft = in.readInt();
            p.paddingRight = in.readInt();
            p.paddingTop = in.readInt();
            p.paddingBottom = in.readInt();
            in.readInt(); // colorsOffset
            p.xDivs = new int[xCount];
            for (int i = 0; i < xCount; i++) p.xDivs[i] = in.readInt();
            p.yDivs = new int[yCount];
            for (int i = 0; i < yCount; i++) p.yDivs[i] = in.readInt();
            return p;
        }

        /**
         * Black pixels of the source border for an image of {@code width} × {@code height}: index 0 top row
         * (stretchable x ranges), 1 left column (stretchable y), 2 bottom row (content x), 3 right column (content y).
         * Each entry is a list of [start, end) pairs in image coordinates (add 1 for the bordered image).
         */
        public List<List<int[]>> border(int width, int height) {
            List<List<int[]>> out = new ArrayList<>();
            out.add(pairs(xDivs, width));
            out.add(pairs(yDivs, height));
            out.add(Collections.singletonList(new int[]{clamp(paddingLeft, width), clamp(width - paddingRight, width)}));
            out.add(Collections.singletonList(new int[]{clamp(paddingTop, height), clamp(height - paddingBottom, height)}));
            return out;
        }

        private static List<int[]> pairs(int[] divs, int size) {
            List<int[]> out = new ArrayList<>();
            for (int i = 0; i + 1 < divs.length; i += 2) {
                int a = clamp(divs[i], size);
                int b = clamp(divs[i + 1], size);
                if (b > a) out.add(new int[]{a, b});
            }
            return out;
        }

        private static int clamp(int v, int size) {
            return Math.max(0, Math.min(size, v));
        }

        private static int readInt(byte[] b, int o) {
            return ((b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
        }
    }

    // ------------------------------------------------------------------ files

    private static Path dir(File f) throws IOException {
        if (!f.mkdirs() && !f.isDirectory()) throw new IOException("Can't create " + f);
        return f.toPath();
    }

    static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        return out.toByteArray();
    }

    public static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.isDirectory() && !java.nio.file.Files.isSymbolicLink(f.toPath()) ? f.listFiles() : null;
        if (children != null) for (File c : children) deleteRecursively(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
