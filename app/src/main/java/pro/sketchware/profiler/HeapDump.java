package pro.sketchware.profiler;

import androidx.annotation.Nullable;

import java.io.Closeable;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Reads an Android heap dump (HPROF 1.0.3 with ART's extra records): objects per class, Activities that were
 * destroyed but are still in memory, and the bitmaps.
 */
public final class HeapDump {

    public interface Progress {
        void onProgress(int percent);
    }

    public static final class ClassStat {
        public String name = "";
        public long count, size, appCount, appSize;
        int instanceSize = -1;
        long fieldBytes, appFieldBytes;
        boolean instances;

        public long count(boolean appOnly) {
            return appOnly ? appCount : count;
        }

        public long size(boolean appOnly) {
            return appOnly ? appSize : size;
        }
    }

    public static final class ActivityStat {
        public String name = "";
        public int instances, destroyed, finishing;
    }

    public static final class BitmapStat {
        public int width, height;
        /** estimated: width × height × 4 */
        public long bytes;
    }

    public long totalSize, appSize, totalObjects, appObjects;
    public boolean hasHeaps;
    public final List<ClassStat> classes = new ArrayList<>();
    public final List<ActivityStat> activities = new ArrayList<>();
    public final List<BitmapStat> bitmaps = new ArrayList<>();

    // ------------------------------------------------------------------ reading

    private static final int HEAP_APP = 'A';

    private static final class ClassInfo {
        long id, superId;
        int instanceSize;
        long[] fieldNames;
        byte[] fieldTypes;
        /** for Activities: offsets of mDestroyed / mFinished in an instance's data, for Bitmaps: mWidth / mHeight */
        int kind;
        int offsetA = -1, offsetB = -1;
    }

    private static final int KIND_ACTIVITY = 1;
    private static final int KIND_BITMAP = 2;

    private int idSize = 4;
    private final Map<Long, String> strings = new HashMap<>();
    private final Map<Long, Long> classNameIds = new HashMap<>();
    private final Map<Long, ClassInfo> classInfos = new HashMap<>();
    private final Map<Long, ClassStat> stats = new HashMap<>();
    private final Map<Long, ActivityStat> activityStats = new HashMap<>();
    private boolean appHeap = true;

    private HeapDump() {
    }

    public static HeapDump read(File file, @Nullable Progress progress) throws IOException {
        HeapDump dump = new HeapDump();
        dump.scan(file, 1, progress);
        boolean interesting = dump.resolve();
        if (interesting) dump.scan(file, 2, progress);
        dump.finish();
        if (progress != null) progress.onProgress(100);
        return dump;
    }

    private void scan(File file, int pass, @Nullable Progress progress) throws IOException {
        try (Reader r = new Reader(file)) {
            StringBuilder header = new StringBuilder();
            int c;
            while ((c = r.u1()) != 0) {
                header.append((char) c);
                if (header.length() > 64) throw new IOException("Not a heap dump");
            }
            if (!header.toString().startsWith("JAVA PROFILE")) throw new IOException("Not a heap dump: " + header);
            idSize = r.u4();
            if (idSize != 4 && idSize != 8) throw new IOException("Unsupported id size " + idSize);
            r.reader = this;
            r.u8();
            appHeap = true;
            long size = r.size;
            int lastPercent = -1;
            while (r.position() < size) {
                int tag = r.u1();
                r.u4();
                long length = r.u4() & 0xFFFFFFFFL;
                if (tag == 0x01 && pass == 1) {
                    long id = r.id();
                    strings.put(id, r.utf8((int) (length - idSize)));
                } else if (tag == 0x02 && pass == 1) {
                    r.u4();
                    long classId = r.id();
                    r.u4();
                    classNameIds.put(classId, r.id());
                } else if (tag == 0x0C || tag == 0x1C) {
                    segment(r, r.position() + length, pass);
                } else {
                    r.skip(length);
                }
                if (progress != null) {
                    int percent = (int) (r.position() * (pass == 1 ? 80 : 20) / Math.max(1, size)) + (pass == 1 ? 0 : 80);
                    if (percent != lastPercent) {
                        lastPercent = percent;
                        progress.onProgress(percent);
                    }
                }
            }
        }
    }

    private int typeSize(int type) {
        switch (type) {
            case 2:
                return idSize;
            case 4:
            case 8:
                return 1;
            case 5:
            case 9:
                return 2;
            case 6:
            case 10:
                return 4;
            case 7:
            case 11:
                return 8;
            default:
                throw new IllegalArgumentException("Unknown type " + type);
        }
    }

    private static final String[] PRIMITIVE_NAMES = {null, null, null, null, "boolean[]", "char[]", "float[]",
            "double[]", "byte[]", "short[]", "int[]", "long[]"};

    private ClassStat stat(long key) {
        ClassStat stat = stats.get(key);
        if (stat == null) {
            stat = new ClassStat();
            stats.put(key, stat);
        }
        return stat;
    }

    private void segment(Reader r, long end, int pass) throws IOException {
        while (r.position() < end) {
            int sub = r.u1();
            switch (sub) {
                case 0xFF, 0x05, 0x07, 0x89, 0x8A, 0x8B, 0x8C, 0x8D, 0x90 -> r.skip(idSize);
                case 0x01 -> r.skip(idSize * 2L);
                case 0x02, 0x03, 0x08, 0x8E -> r.skip(idSize + 8L);
                case 0x04, 0x06 -> r.skip(idSize + 4L);
                case 0xFE -> {
                    int heap = r.u4();
                    r.id();
                    hasHeaps = true;
                    appHeap = heap == HEAP_APP;
                }
                case 0x20 -> classDump(r, pass);
                case 0x21 -> {
                    r.id();
                    r.u4();
                    long classId = r.id();
                    int bytes = r.u4();
                    if (pass == 1) {
                        ClassStat stat = stat(classId);
                        stat.instances = true;
                        stat.count++;
                        stat.fieldBytes += bytes;
                        if (appHeap) {
                            stat.appCount++;
                            stat.appFieldBytes += bytes;
                        }
                        r.skip(bytes);
                    } else {
                        ClassInfo info = classInfos.get(classId);
                        if (info != null && info.kind != 0) {
                            instance(info, classId, r.bytes(bytes));
                        } else {
                            r.skip(bytes);
                        }
                    }
                }
                case 0x22 -> {
                    r.id();
                    r.u4();
                    int length = r.u4();
                    long classId = r.id();
                    r.skip((long) length * idSize);
                    if (pass == 1) {
                        ClassStat stat = stat(classId);
                        long size = (long) length * idSize + 12;
                        stat.count++;
                        stat.size += size;
                        if (appHeap) {
                            stat.appCount++;
                            stat.appSize += size;
                        }
                    }
                }
                case 0x23, 0xC3 -> {
                    r.id();
                    r.u4();
                    int length = r.u4();
                    int type = r.u1();
                    long size = (long) length * typeSize(type);
                    if (sub == 0x23) r.skip(size);
                    if (pass == 1) {
                        ClassStat stat = stat(-type);
                        stat.name = PRIMITIVE_NAMES[type];
                        stat.count++;
                        stat.size += size + 12;
                        if (appHeap) {
                            stat.appCount++;
                            stat.appSize += size + 12;
                        }
                    }
                }
                default -> throw new IOException("Unknown heap record 0x" + Integer.toHexString(sub)
                        + " at " + (r.position() - 1));
            }
        }
    }

    private void classDump(Reader r, int pass) throws IOException {
        ClassInfo info = new ClassInfo();
        info.id = r.id();
        r.u4();
        info.superId = r.id();
        r.skip(idSize * 5L);
        info.instanceSize = r.u4();
        int constants = r.u2();
        for (int i = 0; i < constants; i++) {
            r.u2();
            r.skip(typeSize(r.u1()));
        }
        int statics = r.u2();
        for (int i = 0; i < statics; i++) {
            r.id();
            r.skip(typeSize(r.u1()));
        }
        int fields = r.u2();
        info.fieldNames = new long[fields];
        info.fieldTypes = new byte[fields];
        for (int i = 0; i < fields; i++) {
            info.fieldNames[i] = r.id();
            info.fieldTypes[i] = (byte) r.u1();
        }
        if (pass == 1) {
            classInfos.put(info.id, info);
            stat(info.id).instanceSize = info.instanceSize;
        }
    }

    private String className(long classId) {
        Long nameId = classNameIds.get(classId);
        String name = nameId == null ? null : strings.get(nameId);
        return name == null ? "0x" + Long.toHexString(classId) : normalize(name);
    }

    /** "[Ljava/lang/String;" → "java.lang.String[]" */
    static String normalize(String name) {
        if (!name.startsWith("[")) return name.replace('/', '.');
        int dims = 0;
        while (dims < name.length() && name.charAt(dims) == '[') dims++;
        String element = name.substring(dims);
        String base = switch (element) {
            case "Z" -> "boolean";
            case "C" -> "char";
            case "F" -> "float";
            case "D" -> "double";
            case "B" -> "byte";
            case "S" -> "short";
            case "I" -> "int";
            case "J" -> "long";
            default -> element.startsWith("L") && element.endsWith(";")
                    ? element.substring(1, element.length() - 1).replace('/', '.') : element.replace('/', '.');
        };
        StringBuilder builder = new StringBuilder(base);
        for (int i = 0; i < dims; i++) builder.append("[]");
        return builder.toString();
    }

    /** Finds the Activity and Bitmap classes and where their fields are; true when there are any. */
    private boolean resolve() {
        boolean any = false;
        for (ClassInfo info : classInfos.values()) {
            int offset = 0;
            ClassInfo current = info;
            int guard = 0;
            while (current != null && guard++ < 64) {
                String name = className(current.id);
                if (name.equals("android.app.Activity")) {
                    info.kind = KIND_ACTIVITY;
                    info.offsetA = offsetOf(current, offset, "mDestroyed");
                    info.offsetB = offsetOf(current, offset, "mFinished");
                    break;
                }
                if (name.equals("android.graphics.Bitmap")) {
                    info.kind = KIND_BITMAP;
                    info.offsetA = offsetOf(current, offset, "mWidth");
                    info.offsetB = offsetOf(current, offset, "mHeight");
                    break;
                }
                for (byte type : current.fieldTypes) offset += typeSize(type);
                current = classInfos.get(current.superId);
            }
            if (info.kind != 0) any = true;
        }
        return any;
    }

    private int offsetOf(ClassInfo info, int start, String field) {
        int offset = start;
        for (int i = 0; i < info.fieldNames.length; i++) {
            if (field.equals(strings.get(info.fieldNames[i]))) return offset;
            offset += typeSize(info.fieldTypes[i]);
        }
        return -1;
    }

    private void instance(ClassInfo info, long classId, byte[] data) {
        if (info.kind == KIND_ACTIVITY) {
            ActivityStat stat = activityStats.get(classId);
            if (stat == null) {
                stat = new ActivityStat();
                stat.name = className(classId);
                activityStats.put(classId, stat);
            }
            stat.instances++;
            if (info.offsetA >= 0 && info.offsetA < data.length && data[info.offsetA] != 0) stat.destroyed++;
            if (info.offsetB >= 0 && info.offsetB < data.length && data[info.offsetB] != 0) stat.finishing++;
        } else if (info.kind == KIND_BITMAP && info.offsetA >= 0 && info.offsetB >= 0
                && info.offsetA + 4 <= data.length && info.offsetB + 4 <= data.length) {
            BitmapStat bitmap = new BitmapStat();
            bitmap.width = ByteBuffer.wrap(data, info.offsetA, 4).getInt();
            bitmap.height = ByteBuffer.wrap(data, info.offsetB, 4).getInt();
            bitmap.bytes = (long) bitmap.width * bitmap.height * 4;
            bitmaps.add(bitmap);
        }
    }

    private void finish() {
        for (Map.Entry<Long, ClassStat> entry : stats.entrySet()) {
            long key = entry.getKey();
            ClassStat stat = entry.getValue();
            if (stat.name.isEmpty()) stat.name = key < 0 ? "?" : className(key);
            if (stat.instances) {
                if (stat.instanceSize > 0) {
                    stat.size += stat.count * stat.instanceSize;
                    stat.appSize += stat.appCount * stat.instanceSize;
                } else {
                    stat.size += stat.fieldBytes + 8 * stat.count;
                    stat.appSize += stat.appFieldBytes + 8 * stat.appCount;
                }
            }
            if (stat.count == 0) continue;
            classes.add(stat);
            totalSize += stat.size;
            appSize += stat.appSize;
            totalObjects += stat.count;
            appObjects += stat.appCount;
        }
        if (!hasHeaps) {
            appSize = totalSize;
            appObjects = totalObjects;
        }
        Collections.sort(classes, (a, b) -> Long.compare(b.size, a.size));
        activities.addAll(activityStats.values());
        Collections.sort(activities, (a, b) -> b.destroyed != a.destroyed ? b.destroyed - a.destroyed
                : b.instances - a.instances);
        Collections.sort(bitmaps, (a, b) -> Long.compare(b.bytes, a.bytes));
        strings.clear();
        classInfos.clear();
    }

    // ------------------------------------------------------------------ file access

    private static final class Reader implements Closeable {
        final FileInputStream stream;
        final FileChannel channel;
        final ByteBuffer buffer = ByteBuffer.allocate(1 << 20).order(ByteOrder.BIG_ENDIAN);
        final long size;
        long base;
        HeapDump reader;

        Reader(File file) throws IOException {
            stream = new FileInputStream(file);
            channel = stream.getChannel();
            size = channel.size();
            buffer.limit(0);
        }

        long position() {
            return base + buffer.position();
        }

        private void fill(int n) throws IOException {
            if (buffer.remaining() >= n) return;
            base += buffer.position();
            buffer.compact();
            while (buffer.position() < n) {
                if (channel.read(buffer) < 0) break;
            }
            buffer.flip();
            if (buffer.remaining() < n) throw new EOFException("Heap dump ends too early");
        }

        int u1() throws IOException {
            fill(1);
            return buffer.get() & 0xFF;
        }

        int u2() throws IOException {
            fill(2);
            return buffer.getShort() & 0xFFFF;
        }

        int u4() throws IOException {
            fill(4);
            return buffer.getInt();
        }

        long u8() throws IOException {
            fill(8);
            return buffer.getLong();
        }

        long id() throws IOException {
            return reader != null && reader.idSize == 8 ? u8() : u4() & 0xFFFFFFFFL;
        }

        void skip(long n) throws IOException {
            if (n <= buffer.remaining()) {
                buffer.position(buffer.position() + (int) n);
                return;
            }
            long target = base + buffer.limit() + (n - buffer.remaining());
            if (target > size) throw new EOFException("Heap dump ends too early");
            channel.position(target);
            base = target;
            buffer.clear();
            buffer.limit(0);
        }

        byte[] bytes(int n) throws IOException {
            byte[] bytes = new byte[n];
            int done = 0;
            while (done < n) {
                fill(1);
                int chunk = Math.min(n - done, buffer.remaining());
                buffer.get(bytes, done, chunk);
                done += chunk;
            }
            return bytes;
        }

        String utf8(int n) throws IOException {
            return new String(bytes(n), StandardCharsets.UTF_8);
        }

        @Override
        public void close() throws IOException {
            stream.close();
        }
    }
}
