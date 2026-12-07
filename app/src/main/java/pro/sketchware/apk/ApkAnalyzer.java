package pro.sketchware.apk;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Looks inside an APK: size of each part, DEX method / class counts per package, native libraries per
 * ABI, big images and assets, and turns that into concrete tips to make the APK smaller. Pure Java.
 */
public final class ApkAnalyzer {

    public static final int DEX_METHOD_LIMIT = 65536;

    public enum Category {
        CODE("Code (DEX)", 0xFF42A5F5),
        RESOURCES("Resources (res/)", 0xFF66BB6A),
        ARSC("resources.arsc", 0xFF26A69A),
        ASSETS("Assets", 0xFFFFA726),
        NATIVE("Native libraries", 0xFFEF5350),
        KOTLIN("Kotlin metadata", 0xFFAB47BC),
        SIGNATURE("META-INF / signature", 0xFF8D6E63),
        OTHER("Other", 0xFF90A4AE);

        public final String label;
        public final int color;

        Category(String label, int color) {
            this.label = label;
            this.color = color;
        }
    }

    public static final class Entry {
        public final String name;
        public final long size;
        public final long compressed;
        public final Category category;

        Entry(String name, long size, long compressed, Category category) {
            this.name = name;
            this.size = size;
            this.compressed = compressed;
            this.category = category;
        }
    }

    public static final class Dex {
        public String name;
        public long size;
        public int methods, fields, classes, strings;
        /** Methods defined in the DEX (not only referenced) */
        public int definedMethods;
    }

    public static final class PackageStats {
        public final String name;
        public int classes;
        public int methods;

        PackageStats(String name) {
            this.name = name;
        }
    }

    public static final class Tip {
        public final String title;
        public final String detail;
        /** Estimated bytes saved, 0 if unknown */
        public final long saving;
        /** Optional action id understood by the UI */
        public final String action;

        Tip(String title, String detail, long saving, String action) {
            this.title = title;
            this.detail = detail;
            this.saving = saving;
            this.action = action;
        }
    }

    public static final class Report {
        public File file;
        public long fileSize;
        public long uncompressedSize;
        public int entryCount;
        public final Map<Category, long[]> categories = new LinkedHashMap<>();
        public final List<Entry> entries = new ArrayList<>();
        public final List<Dex> dexFiles = new ArrayList<>();
        public int totalMethods, totalDefinedMethods, totalClasses, totalFields;
        public final List<PackageStats> packages = new ArrayList<>();
        public final Map<String, Long> abis = new TreeMap<>();
        public final List<Entry> largeImages = new ArrayList<>();
        public long imageBytes;
        public int imageCount;
        public final Map<String, Long> densities = new TreeMap<>();
        public final List<Tip> tips = new ArrayList<>();
        public boolean signedV1;
        public boolean hasKotlin;

        public long size(Category c) {
            long[] v = categories.get(c);
            return v == null ? 0 : v[0];
        }

        public long compressed(Category c) {
            long[] v = categories.get(c);
            return v == null ? 0 : v[1];
        }

        public List<Entry> largest(int count) {
            List<Entry> sorted = new ArrayList<>(entries);
            sorted.sort((a, b) -> Long.compare(b.compressed, a.compressed));
            return sorted.size() > count ? sorted.subList(0, count) : sorted;
        }
    }

    /** Facts the analyzer can't see in the APK, provided by the caller. */
    public static final class Context {
        public Boolean shrinkingEnabled;
        public Boolean debuggable;
        public int minSdk;
    }

    private ApkAnalyzer() {
    }

    public static Report analyze(File apk, Context context) throws IOException {
        Report report = new Report();
        report.file = apk;
        report.fileSize = apk.length();
        for (Category c : Category.values()) report.categories.put(c, new long[2]);
        Map<String, PackageStats> packages = new HashMap<>();

        try (ZipFile zip = new ZipFile(apk)) {
            Enumeration<? extends ZipEntry> entries = zip.entries();
            while (entries.hasMoreElements()) {
                ZipEntry e = entries.nextElement();
                if (e.isDirectory()) continue;
                String name = e.getName();
                long size = Math.max(0, e.getSize());
                long compressed = e.getCompressedSize() >= 0 ? e.getCompressedSize() : size;
                Category category = categorize(name);
                Entry entry = new Entry(name, size, compressed, category);
                report.entries.add(entry);
                report.entryCount++;
                report.uncompressedSize += size;
                long[] totals = report.categories.get(category);
                totals[0] += size;
                totals[1] += compressed;

                if (category == Category.NATIVE) {
                    String[] parts = name.split("/");
                    if (parts.length >= 3) report.abis.merge(parts[1], compressed, Long::sum);
                } else if (category == Category.KOTLIN) {
                    report.hasKotlin = true;
                } else if (category == Category.SIGNATURE) {
                    String upper = name.toUpperCase(Locale.ROOT);
                    if (upper.endsWith(".RSA") || upper.endsWith(".DSA") || upper.endsWith(".EC")) report.signedV1 = true;
                } else if (category == Category.RESOURCES && isBitmap(name)) {
                    report.imageCount++;
                    report.imageBytes += compressed;
                    String folder = name.substring(4, Math.max(4, name.indexOf('/', 4)));
                    String density = density(folder);
                    if (density != null) report.densities.merge(density, compressed, Long::sum);
                    if (compressed >= 60 * 1024 && !name.endsWith(".9.png")) report.largeImages.add(entry);
                } else if (category == Category.CODE) {
                    try (InputStream in = zip.getInputStream(e)) {
                        Dex dex = parseDex(name, readAll(in, size), packages);
                        if (dex != null) {
                            dex.size = size;
                            report.dexFiles.add(dex);
                            report.totalMethods += dex.methods;
                            report.totalDefinedMethods += dex.definedMethods;
                            report.totalClasses += dex.classes;
                            report.totalFields += dex.fields;
                        }
                    } catch (RuntimeException ignored) {
                        /* a damaged DEX shouldn't stop the rest of the report */
                    }
                }
            }
        }
        report.dexFiles.sort((a, b) -> a.name.compareTo(b.name));
        report.packages.addAll(packages.values());
        report.packages.sort((a, b) -> Integer.compare(b.methods, a.methods));
        report.largeImages.sort((a, b) -> Long.compare(b.compressed, a.compressed));
        buildTips(report, context == null ? new Context() : context);
        return report;
    }

    static Category categorize(String name) {
        if (name.matches("classes\\d*\\.dex")) return Category.CODE;
        if (name.equals("resources.arsc")) return Category.ARSC;
        if (name.startsWith("res/")) return Category.RESOURCES;
        if (name.startsWith("assets/")) return Category.ASSETS;
        if (name.startsWith("lib/")) return Category.NATIVE;
        if (name.startsWith("kotlin/") || name.endsWith(".kotlin_module") || name.endsWith(".kotlin_builtins")) return Category.KOTLIN;
        if (name.startsWith("META-INF/")) return Category.SIGNATURE;
        return Category.OTHER;
    }

    private static boolean isBitmap(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg") || lower.endsWith(".webp") || lower.endsWith(".gif");
    }

    private static String density(String folder) {
        for (String d : new String[]{"xxxhdpi", "xxhdpi", "xhdpi", "hdpi", "mdpi", "ldpi", "nodpi", "anydpi", "tvdpi"}) {
            if (folder.contains("-" + d)) return d;
        }
        return folder.startsWith("drawable") || folder.startsWith("mipmap") ? "default" : null;
    }

    private static byte[] readAll(InputStream in, long expected) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream(expected > 0 && expected < Integer.MAX_VALUE ? (int) expected : 65536);
        byte[] buffer = new byte[65536];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ DEX

    static Dex parseDex(String name, byte[] data, Map<String, PackageStats> packages) {
        if (data.length < 0x70 || data[0] != 'd' || data[1] != 'e' || data[2] != 'x') return null;
        ByteBuffer b = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        Dex dex = new Dex();
        dex.name = name;
        int stringIdsSize = b.getInt(0x38), stringIdsOff = b.getInt(0x3C);
        int typeIdsSize = b.getInt(0x40), typeIdsOff = b.getInt(0x44);
        dex.fields = b.getInt(0x50);
        int methodIdsSize = b.getInt(0x58), methodIdsOff = b.getInt(0x5C);
        int classDefsSize = b.getInt(0x60), classDefsOff = b.getInt(0x64);
        dex.strings = stringIdsSize;
        dex.methods = methodIdsSize;
        dex.classes = classDefsSize;

        /* Which types are defined in this DEX, and their package */
        Map<Integer, String> definedTypes = new HashMap<>();
        for (int i = 0; i < classDefsSize; i++) {
            int typeIdx = b.getInt(classDefsOff + i * 32);
            if (typeIdx < 0 || typeIdx >= typeIdsSize) continue;
            int descriptorIdx = b.getInt(typeIdsOff + typeIdx * 4);
            String descriptor = string(b, data, stringIdsOff, descriptorIdx);
            String pkg = packageOf(descriptor);
            definedTypes.put(typeIdx, pkg);
            packages.computeIfAbsent(pkg, PackageStats::new).classes++;
        }
        Set<Integer> unknown = new HashSet<>();
        for (int i = 0; i < methodIdsSize; i++) {
            int classIdx = b.getShort(methodIdsOff + i * 8) & 0xFFFF;
            String pkg = definedTypes.get(classIdx);
            if (pkg != null) {
                dex.definedMethods++;
                packages.computeIfAbsent(pkg, PackageStats::new).methods++;
            } else {
                unknown.add(classIdx);
            }
        }
        return dex;
    }

    private static String string(ByteBuffer b, byte[] data, int stringIdsOff, int index) {
        int offset = b.getInt(stringIdsOff + index * 4);
        /* skip the uleb128 length */
        while ((data[offset] & 0x80) != 0) offset++;
        offset++;
        int end = offset;
        while (end < data.length && data[end] != 0) end++;
        return new String(data, offset, end - offset, java.nio.charset.StandardCharsets.UTF_8);
    }

    /** "Lcom/google/gson/Gson;" → "com.google.gson" (at most 3 segments so libraries group together). */
    static String packageOf(String descriptor) {
        if (descriptor == null || descriptor.length() < 3 || descriptor.charAt(0) != 'L') return "(default)";
        String cls = descriptor.substring(1, descriptor.length() - 1);
        int slash = cls.lastIndexOf('/');
        if (slash < 0) return "(default)";
        String[] parts = cls.substring(0, slash).split("/");
        int keep = Math.min(parts.length, parts.length > 0 && (parts[0].equals("androidx") || parts[0].equals("kotlin")
                || parts[0].equals("kotlinx")) ? 2 : 3);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keep; i++) {
            if (i > 0) sb.append('.');
            sb.append(parts[i]);
        }
        return sb.toString();
    }

    // ------------------------------------------------------------------ tips

    private static void buildTips(Report r, Context c) {
        long code = r.compressed(Category.CODE);
        if (Boolean.FALSE.equals(c.shrinkingEnabled) && r.totalMethods > 15000) {
            r.tips.add(new Tip("Turn on R8 / ProGuard",
                    "Code shrinking is off and the app has " + r.totalMethods + " methods. R8 removes unused classes and methods from "
                            + "the libraries you added; typical apps lose 30–60% of their DEX size.",
                    (long) (code * 0.4), "shrinking"));
        }
        if (Boolean.TRUE.equals(c.debuggable)) {
            r.tips.add(new Tip("This is a debug build",
                    "Debug builds aren't shrunk or optimized. Measure the release (signed) APK or the AAB for the real size.", 0, null));
        }
        if (r.dexFiles.size() > 1) {
            r.tips.add(new Tip("Multidex: " + r.dexFiles.size() + " DEX files",
                    "The app passed the 64K method limit of one DEX file (" + r.totalMethods + " methods referenced). That's fine on "
                            + "Android 5+, but every library you can drop makes the app smaller and faster to start.", 0, "shrinking"));
        }
        if (!r.packages.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            int shown = 0;
            for (PackageStats p : r.packages) {
                if (p.methods < 2000) break;
                if (sb.length() > 0) sb.append(", ");
                sb.append(p.name).append(" (").append(p.methods).append(')');
                if (++shown == 4) break;
            }
            if (shown > 0) {
                r.tips.add(new Tip("Heaviest libraries",
                        "These packages define the most methods: " + sb + ". Remove the ones you don't use, or replace big ones with "
                                + "lighter alternatives.", 0, null));
            }
        }
        if (r.abis.size() > 1) {
            long total = 0, keep = 0;
            for (Map.Entry<String, Long> e : r.abis.entrySet()) {
                total += e.getValue();
                if (e.getKey().equals("arm64-v8a") || e.getKey().equals("armeabi-v7a")) keep += e.getValue();
            }
            if (keep == 0) keep = r.abis.values().iterator().next();
            if (total - keep > 64 * 1024) {
                r.tips.add(new Tip("Native code for " + r.abis.size() + " CPU types",
                        "The APK carries libraries for " + String.join(", ", r.abis.keySet()) + ". Phones only need arm64-v8a "
                                + "(and armeabi-v7a for old ones); x86/x86_64 are for emulators. Upload an AAB to Google Play so each "
                                + "device downloads only its own, or remove the extra folders from the native libs.",
                        total - keep, "aab"));
            }
        }
        if (!r.largeImages.isEmpty()) {
            long saving = 0;
            StringBuilder sb = new StringBuilder();
            int n = 0;
            for (Entry e : r.largeImages) {
                boolean png = e.name.toLowerCase(Locale.ROOT).endsWith(".png");
                boolean webp = e.name.toLowerCase(Locale.ROOT).endsWith(".webp");
                if (!webp) saving += (long) (e.compressed * (png ? 0.6 : 0.3));
                if (n++ < 5) sb.append("\n• ").append(e.name.substring(e.name.lastIndexOf('/') + 1)).append("  ").append(format(e.compressed));
            }
            r.tips.add(new Tip(r.largeImages.size() + " large images",
                    "Convert big PNG/JPG images to WebP (often 25–80% smaller) or scale them down to the size they're shown at:" + sb,
                    saving, null));
        }
        if (r.densities.size() > 2) {
            Long xxx = r.densities.get("xxxhdpi");
            if (xxx != null && xxx > 100 * 1024) {
                r.tips.add(new Tip("Images for every screen density",
                        "There are copies of the images for " + r.densities.size() + " densities; xxxhdpi alone is " + format(xxx)
                                + ". One xxhdpi copy (or a vector drawable) is usually enough.", xxx / 2, null));
            }
        }
        long assets = r.compressed(Category.ASSETS);
        if (assets > 1024 * 1024) {
            List<Entry> big = new ArrayList<>();
            for (Entry e : r.entries) if (e.category == Category.ASSETS) big.add(e);
            big.sort((a, b) -> Long.compare(b.compressed, a.compressed));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < Math.min(4, big.size()); i++) {
                sb.append("\n• ").append(big.get(i).name.substring(7)).append("  ").append(format(big.get(i).compressed));
            }
            r.tips.add(new Tip("Assets take " + format(assets),
                    "Compress videos/audio, download big files at first launch instead of shipping them, and remove unused fonts:" + sb,
                    0, null));
        }
        long kotlin = r.compressed(Category.KOTLIN);
        if (kotlin > 20 * 1024) {
            r.tips.add(new Tip("Kotlin metadata files",
                    "kotlin/*.kotlin_builtins and *.kotlin_module files (" + format(kotlin) + ") are only needed for reflection and can "
                            + "be excluded.", kotlin, null));
        }
        long stored = 0;
        for (Entry e : r.entries) {
            if (e.category == Category.RESOURCES && e.size == e.compressed && e.size > 32 * 1024 && e.name.endsWith(".xml")) stored += e.size;
        }
        if (stored > 256 * 1024) {
            r.tips.add(new Tip("Uncompressed XML resources", format(stored) + " of XML is stored without compression.", stored / 2, null));
        }
        if (r.tips.isEmpty()) {
            r.tips.add(new Tip("Looks good", "Nothing obvious to trim. Building an AAB lets Google Play serve smaller per-device APKs.", 0, null));
        }
        r.tips.sort((a, b) -> Long.compare(b.saving, a.saving));
    }

    public static String format(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024.0);
        return String.format(Locale.US, "%.2f MB", bytes / (1024.0 * 1024.0));
    }
}
