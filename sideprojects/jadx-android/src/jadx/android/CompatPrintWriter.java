package jadx.android;

import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.Charset;

/** The PrintWriter constructors with a Charset (Java 10, Android API 33+). */
public class CompatPrintWriter extends PrintWriter {

    public CompatPrintWriter(File file, Charset charset) throws IOException {
        super(new BufferedWriter(new OutputStreamWriter(new FileOutputStream(file), charset)));
    }

    public CompatPrintWriter(OutputStream out, boolean autoFlush, Charset charset) {
        super(new BufferedWriter(new OutputStreamWriter(out, charset)), autoFlush);
    }
}
