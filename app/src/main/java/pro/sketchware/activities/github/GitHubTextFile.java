package pro.sketchware.activities.github;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;

/** Lossless text boundary for the repository editor; never guess a binary file's encoding. */
public final class GitHubTextFile {
    public static final int MAX_BYTES = 1024 * 1024;

    private GitHubTextFile() {
    }

    public static final class UnsupportedFileException extends IOException {
        public final boolean tooLarge;

        UnsupportedFileException(boolean tooLarge) {
            super(tooLarge ? "Text editor limit: 1 MiB" : "Only UTF-8 text files can be edited");
            this.tooLarge = tooLarge;
        }
    }

    public static void checkSize(long size) throws UnsupportedFileException {
        if (size < 0 || size > MAX_BYTES) throw new UnsupportedFileException(true);
    }

    public static byte[] readBounded(InputStream in, int maxBytes) throws IOException {
        if (maxBytes < 0) throw new IllegalArgumentException("Negative limit");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int count;
        while ((count = in.read(buffer)) != -1) {
            if (count > maxBytes - out.size()) throw new UnsupportedFileException(true);
            out.write(buffer, 0, count);
        }
        return out.toByteArray();
    }

    public static String decode(byte[] bytes) throws IOException {
        checkSize(bytes.length);
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(bytes)).toString();
            checkText(text);
            return text;
        } catch (CharacterCodingException e) {
            throw new UnsupportedFileException(false);
        }
    }

    public static byte[] encode(String text) throws IOException {
        // Bound the UTF-16 input before allocating its UTF-8 representation.
        if (text.length() > MAX_BYTES) throw new UnsupportedFileException(true);
        checkText(text);
        try {
            ByteBuffer buffer = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(text));
            checkSize(buffer.remaining());
            byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            return bytes;
        } catch (CharacterCodingException e) {
            throw new UnsupportedFileException(false);
        }
    }

    private static void checkText(String text) throws UnsupportedFileException {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c < 32 && c != '\t' && c != '\r' && c != '\n') || c == 127) {
                throw new UnsupportedFileException(false);
            }
        }
    }
}
