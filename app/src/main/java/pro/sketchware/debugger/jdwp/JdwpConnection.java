package pro.sketchware.debugger.jdwp;

import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * The Java Debug Wire Protocol on a byte stream (an ADB {@code jdwp:<pid>} stream on the phone, or a socket):
 * the handshake, numbered command packets with blocking replies, and incoming event packets.
 * No Android classes, so it can be tested against a desktop JVM.
 */
public final class JdwpConnection implements Closeable {

    public interface EventSink {
        /** An Event.Composite command packet from the VM (called on the reader thread). */
        void onEvent(Reader data);

        /** The stream ended or failed (called once). */
        void onClosed(Throwable reason);
    }

    public static final class JdwpException extends IOException {
        public final int errorCode;

        JdwpException(int errorCode, int set, int command) {
            super("JDWP error " + errorCode + " (" + errorName(errorCode) + ") for command " + set + "." + command);
            this.errorCode = errorCode;
        }
    }

    public static final int ERROR_INVALID_SLOT = 35;
    public static final int ERROR_ABSENT_INFORMATION = 101;
    public static final int ERROR_INVALID_OBJECT = 20;
    public static final int ERROR_THREAD_NOT_SUSPENDED = 13;
    public static final int ERROR_NOT_IMPLEMENTED = 99;

    private static final byte[] HANDSHAKE = "JDWP-Handshake".getBytes(StandardCharsets.US_ASCII);
    private static final int FLAG_REPLY = 0x80;

    private final InputStream input;
    private final OutputStream output;
    private final Closeable closeable;
    private final EventSink sink;
    private final AtomicInteger ids = new AtomicInteger(1);
    private final Map<Integer, Pending> pending = new ConcurrentHashMap<>();
    private final Object writeLock = new Object();
    private volatile boolean closed;
    private volatile Throwable closeReason;

    int objectIdSize = 8, referenceTypeIdSize = 8, methodIdSize = 8, fieldIdSize = 8, frameIdSize = 8;

    private static final class Pending {
        final CountDownLatch done = new CountDownLatch(1);
        volatile int error;
        volatile byte[] data;
    }

    public JdwpConnection(InputStream input, OutputStream output, Closeable closeable, EventSink sink) {
        // buffered: read() of the buffer is always unsigned (and far fewer tiny reads over ADB)
        this.input = new java.io.BufferedInputStream(input, 64 * 1024);
        this.output = output;
        this.closeable = closeable;
        this.sink = sink;
    }

    /** Handshake, start reading, ask for the ID sizes. */
    public void start() throws IOException {
        output.write(HANDSHAKE);
        output.flush();
        byte[] answer = new byte[HANDSHAKE.length];
        new DataInputStream(input).readFully(answer);
        for (int i = 0; i < answer.length; i++) {
            if (answer[i] != HANDSHAKE[i]) throw new IOException("Not a JDWP connection (is the app debuggable?)");
        }
        Thread reader = new Thread(this::readLoop, "JDWP-Reader");
        reader.setDaemon(true);
        reader.start();
        Reader sizes = command(1, 7, new Writer(this));
        fieldIdSize = sizes.readInt();
        methodIdSize = sizes.readInt();
        objectIdSize = sizes.readInt();
        referenceTypeIdSize = sizes.readInt();
        frameIdSize = sizes.readInt();
    }

    public boolean isClosed() {
        return closed;
    }

    public Writer writer() {
        return new Writer(this);
    }

    /** Sends a command and waits (up to 20 s) for its reply. */
    public Reader command(int set, int command, Writer data) throws IOException {
        if (closed) throw new IOException("Debugger disconnected", closeReason);
        int id = ids.getAndIncrement();
        Pending p = new Pending();
        pending.put(id, p);
        byte[] body = data.toByteArray();
        // Sketchware Arena: header and body in ONE write. Over ADB every write() is its own packet and an empty
        // write still uses up the stream's "ready" turn, which left later commands stuck.
        byte[] packet = new byte[11 + body.length];
        putInt(packet, 0, 11 + body.length);
        putInt(packet, 4, id);
        packet[8] = 0;
        packet[9] = (byte) set;
        packet[10] = (byte) command;
        System.arraycopy(body, 0, packet, 11, body.length);
        try {
            synchronized (writeLock) {
                if (closed) throw new IOException("Debugger disconnected", closeReason);
                output.write(packet, 0, packet.length);
                output.flush();
            }
            if (!p.done.await(20, TimeUnit.SECONDS)) throw new IOException("The app didn't answer the debugger (" + set + "." + command + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Interrupted");
        } finally {
            pending.remove(id);
        }
        if (p.data == null) throw new IOException("Debugger disconnected", closeReason);
        if (p.error != 0) throw new JdwpException(p.error, set, command);
        return new Reader(this, p.data);
    }

    private void readLoop() {
        Throwable reason = null;
        try {
            DataInputStream in = new DataInputStream(input);
            while (!closed) {
                int length = in.readInt();
                if (length < 11 || length > 64 * 1024 * 1024) throw new IOException("Bad JDWP packet length " + length);
                int id = in.readInt();
                int flags = in.readUnsignedByte();
                byte[] body;
                if ((flags & FLAG_REPLY) != 0) {
                    int error = in.readUnsignedShort();
                    body = new byte[length - 11];
                    in.readFully(body);
                    Pending p = pending.get(id);
                    if (p != null) {
                        p.error = error;
                        p.data = body;
                        p.done.countDown();
                    }
                } else {
                    int set = in.readUnsignedByte();
                    int command = in.readUnsignedByte();
                    body = new byte[length - 11];
                    in.readFully(body);
                    if (set == 64 && command == 100) {
                        try {
                            sink.onEvent(new Reader(this, body));
                        } catch (Throwable t) {
                            // a broken event must not stop the connection
                        }
                    }
                }
            }
        } catch (EOFException e) {
            reason = null;
        } catch (Throwable t) {
            reason = t;
        }
        closeInternal(reason);
    }

    private void closeInternal(Throwable reason) {
        if (closed) return;
        closed = true;
        closeReason = reason;
        for (Pending p : pending.values()) p.done.countDown();
        try {
            closeable.close();
        } catch (Exception ignored) {
        }
        sink.onClosed(reason);
    }

    @Override
    public void close() {
        closeInternal(null);
    }

    private static void putInt(byte[] b, int at, int v) {
        b[at] = (byte) (v >>> 24);
        b[at + 1] = (byte) (v >>> 16);
        b[at + 2] = (byte) (v >>> 8);
        b[at + 3] = (byte) v;
    }

    static String errorName(int code) {
        switch (code) {
            case 10: return "INVALID_THREAD";
            case 13: return "THREAD_NOT_SUSPENDED";
            case 20: return "INVALID_OBJECT";
            case 21: return "INVALID_CLASS";
            case 23: return "INVALID_METHODID";
            case 24: return "INVALID_LOCATION";
            case 30: return "INVALID_FRAMEID";
            case 32: return "OPAQUE_FRAME";
            case 34: return "TYPE_MISMATCH";
            case 35: return "INVALID_SLOT";
            case 99: return "NOT_IMPLEMENTED";
            case 101: return "ABSENT_INFORMATION";
            case 102: return "INVALID_EVENT_TYPE";
            case 112: return "VM_DEAD";
            default: return String.valueOf(code);
        }
    }

    // ------------------------------------------------------------------ packet data

    public static final class Writer {
        private final JdwpConnection c;
        private final ByteArrayOutputStream out = new ByteArrayOutputStream(64);

        Writer(JdwpConnection c) {
            this.c = c;
        }

        public Writer b(int v) {
            out.write(v);
            return this;
        }

        public Writer bool(boolean v) {
            return b(v ? 1 : 0);
        }

        public Writer i(int v) {
            out.write(v >>> 24);
            out.write(v >>> 16);
            out.write(v >>> 8);
            out.write(v);
            return this;
        }

        public Writer l(long v) {
            i((int) (v >>> 32));
            return i((int) v);
        }

        private Writer sized(long v, int size) {
            for (int s = size - 1; s >= 0; s--) out.write((int) (v >>> (s * 8)));
            return this;
        }

        public Writer object(long id) {
            return sized(id, c.objectIdSize);
        }

        public Writer type(long id) {
            return sized(id, c.referenceTypeIdSize);
        }

        public Writer method(long id) {
            return sized(id, c.methodIdSize);
        }

        public Writer field(long id) {
            return sized(id, c.fieldIdSize);
        }

        public Writer frame(long id) {
            return sized(id, c.frameIdSize);
        }

        public Writer str(String s) {
            byte[] bytes = s.getBytes(StandardCharsets.UTF_8);
            i(bytes.length);
            out.write(bytes, 0, bytes.length);
            return this;
        }

        public Writer location(JdwpDebugger.Location l) {
            b(l.typeTag);
            type(l.classId);
            method(l.methodId);
            return l(l.index);
        }

        /** A tagged value (for SetValues): the tag, then the value in its size. */
        public Writer value(byte tag, long raw) {
            b(tag);
            return untagged(tag, raw);
        }

        public Writer untagged(byte tag, long raw) {
            switch (tag) {
                case 'Z':
                case 'B':
                    return b((int) raw);
                case 'C':
                case 'S':
                    out.write((int) (raw >>> 8));
                    out.write((int) raw);
                    return this;
                case 'I':
                case 'F':
                    return i((int) raw);
                case 'J':
                case 'D':
                    return l(raw);
                case 'V':
                    return this;
                default:
                    return object(raw);
            }
        }

        byte[] toByteArray() {
            return out.toByteArray();
        }
    }

    public static final class Reader {
        private final JdwpConnection c;
        private final byte[] d;
        private int p;

        Reader(JdwpConnection c, byte[] d) {
            this.c = c;
            this.d = d;
        }

        public int b() {
            return d[p++] & 0xff;
        }

        public boolean bool() {
            return b() != 0;
        }

        public int readInt() {
            int v = ((d[p] & 0xff) << 24) | ((d[p + 1] & 0xff) << 16) | ((d[p + 2] & 0xff) << 8) | (d[p + 3] & 0xff);
            p += 4;
            return v;
        }

        public long l() {
            long hi = readInt() & 0xffffffffL;
            long lo = readInt() & 0xffffffffL;
            return (hi << 32) | lo;
        }

        private long sized(int size) {
            long v = 0;
            for (int i = 0; i < size; i++) v = (v << 8) | (d[p++] & 0xff);
            return v;
        }

        public long object() {
            return sized(c.objectIdSize);
        }

        public long type() {
            return sized(c.referenceTypeIdSize);
        }

        public long method() {
            return sized(c.methodIdSize);
        }

        public long field() {
            return sized(c.fieldIdSize);
        }

        public long frame() {
            return sized(c.frameIdSize);
        }

        public String str() {
            int n = readInt();
            String s = new String(d, p, n, StandardCharsets.UTF_8);
            p += n;
            return s;
        }

        public JdwpDebugger.Location location() {
            byte tag = (byte) b();
            long cls = type();
            long m = method();
            long index = l();
            return new JdwpDebugger.Location(tag, cls, m, index);
        }

        public JdwpDebugger.Value value() {
            byte tag = (byte) b();
            return new JdwpDebugger.Value(tag, untagged(tag));
        }

        public long untagged(byte tag) {
            switch (tag) {
                case 'Z':
                case 'B':
                    return (byte) b();
                case 'C':
                    return ((b() << 8) | b()) & 0xffff;
                case 'S':
                    return (short) ((b() << 8) | b());
                case 'I':
                case 'F':
                    return readInt();
                case 'J':
                case 'D':
                    return l();
                case 'V':
                    return 0;
                default:
                    return object();
            }
        }
    }
}
