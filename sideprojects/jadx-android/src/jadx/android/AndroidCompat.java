package jadx.android;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.Charset;
import java.util.zip.Inflater;

/**
 * Java 9-11 APIs jadx calls that Android only has from API 33 (and core library desugaring doesn't cover).
 * PatchJadx redirects jadx's calls here, so it runs on Android 8+.
 */
public final class AndroidCompat {

    private AndroidCompat() {
    }

    /** InputStream.readAllBytes() */
    public static byte[] readAllBytes(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
        return out.toByteArray();
    }

    /** InputStream.readNBytes(int): up to len bytes, fewer only at the end of the stream. */
    public static byte[] readNBytes(InputStream in, int len) throws IOException {
        if (len < 0) throw new IllegalArgumentException("len < 0");
        byte[] buf = new byte[len];
        int total = 0;
        while (total < len) {
            int n = in.read(buf, total, len - total);
            if (n < 0) break;
            total += n;
        }
        if (total == len) return buf;
        byte[] out = new byte[total];
        System.arraycopy(buf, 0, out, 0, total);
        return out;
    }

    /** ByteArrayOutputStream.toString(Charset) */
    public static String toString(ByteArrayOutputStream out, Charset charset) {
        return new String(out.toByteArray(), charset);
    }

    /** Inflater.setInput(ByteBuffer): the buffer's remaining bytes (jadx inflates them in one call). */
    public static void setInput(Inflater inflater, ByteBuffer input) {
        byte[] bytes = new byte[input.remaining()];
        input.get(bytes);
        inflater.setInput(bytes);
    }
}
