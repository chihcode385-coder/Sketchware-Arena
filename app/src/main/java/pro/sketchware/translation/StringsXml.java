package pro.sketchware.translation;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import javax.xml.parsers.DocumentBuilderFactory;

/**
 * Reads and writes Android {@code strings.xml} files, handling the Android string escaping rules
 * ({@code \'}, {@code \"}, {@code \n}, unicode escapes, quoted whitespace, ...).
 */
public final class StringsXml {

    public static final String TOOLS_NS = "http://schemas.android.com/tools";

    private StringsXml() {
    }

    public static final class Content {
        /** name -> unescaped value, in file order */
        public final LinkedHashMap<String, String> strings = new LinkedHashMap<>();
        /** value of tools:locale on the root element, or null */
        @Nullable
        public String locale;
        /** value of the sourceLocale attribute written by Sketchware, or null */
        @Nullable
        public String sourceLocale;
    }

    @NonNull
    public static Content read(@NonNull File file) throws IOException {
        try (InputStream in = new FileInputStream(file)) {
            return read(in);
        }
    }

    @NonNull
    public static Content read(@NonNull InputStream in) throws IOException {
        Content content = new Content();
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            Document doc = factory.newDocumentBuilder().parse(in);
            Element root = doc.getDocumentElement();
            String locale = root.getAttributeNS(TOOLS_NS, "locale");
            if (locale != null && !locale.isEmpty()) content.locale = locale;
            String source = root.getAttributeNS(TOOLS_NS, "sourceLocale");
            if (source != null && !source.isEmpty()) content.sourceLocale = source;

            NodeList nodes = root.getElementsByTagName("string");
            for (int i = 0; i < nodes.getLength(); i++) {
                Element element = (Element) nodes.item(i);
                String name = element.getAttribute("name");
                if (name.isEmpty()) continue;
                content.strings.put(name, unescape(element.getTextContent()));
            }
        } catch (IOException e) {
            throw e;
        } catch (Exception e) {
            throw new IOException("Invalid strings.xml: " + e.getMessage(), e);
        }
        return content;
    }

    /**
     * Writes a complete strings.xml. Values are plain (unescaped) strings.
     */
    public static void write(@NonNull File file, @NonNull Map<String, String> strings,
                             @Nullable String locale, @Nullable String sourceLocale, @Nullable String comment) throws IOException {
        File parent = file.getParentFile();
        if (parent != null && !parent.isDirectory() && !parent.mkdirs()) {
            throw new IOException("Can't create " + parent);
        }
        File tmp = new File(file.getAbsolutePath() + ".tmp");
        try (Writer w = new OutputStreamWriter(new FileOutputStream(tmp), StandardCharsets.UTF_8)) {
            w.write("<?xml version=\"1.0\" encoding=\"utf-8\"?>\n");
            if (comment != null) {
                w.write("<!-- " + comment.replace("--", "- -") + " -->\n");
            }
            w.write("<resources xmlns:tools=\"" + TOOLS_NS + "\"");
            if (locale != null) w.write(" tools:locale=\"" + escapeXmlAttr(locale) + "\"");
            if (sourceLocale != null) w.write(" tools:sourceLocale=\"" + escapeXmlAttr(sourceLocale) + "\"");
            w.write(">\n");
            for (Map.Entry<String, String> entry : strings.entrySet()) {
                w.write("    <string name=\"");
                w.write(escapeXmlAttr(entry.getKey()));
                w.write("\">");
                w.write(escape(entry.getValue()));
                w.write("</string>\n");
            }
            w.write("</resources>\n");
        }
        if (file.exists() && !file.delete()) {
            //noinspection ResultOfMethodCallIgnored
            tmp.delete();
            throw new IOException("Can't replace " + file);
        }
        if (!tmp.renameTo(file)) throw new IOException("Can't write " + file);
    }

    // ------------------------------------------------------------------ escaping

    /**
     * Android resource string unescaping (on the already XML-decoded text).
     */
    @NonNull
    public static String unescape(@NonNull String raw) {
        StringBuilder out = new StringBuilder(raw.length());
        boolean inQuotes = false;
        boolean pendingSpace = false;
        int len = raw.length();
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c == '\\' && i + 1 < len) {
                if (pendingSpace) {
                    out.append(' ');
                    pendingSpace = false;
                }
                char n = raw.charAt(++i);
                switch (n) {
                    case 'n' -> out.append('\n');
                    case 't' -> out.append('\t');
                    case 'u' -> {
                        if (i + 4 < len) {
                            try {
                                out.append((char) Integer.parseInt(raw.substring(i + 1, i + 5), 16));
                                i += 4;
                            } catch (NumberFormatException e) {
                                out.append('u');
                            }
                        } else {
                            out.append('u');
                        }
                    }
                    default -> out.append(n); // \' \" \\ \@ \?
                }
                continue;
            }
            if (c == '"') {
                inQuotes = !inQuotes;
                continue;
            }
            if (!inQuotes && Character.isWhitespace(c)) {
                // Collapse whitespace runs outside quotes
                pendingSpace = out.length() > 0;
                continue;
            }
            if (pendingSpace) {
                out.append(' ');
                pendingSpace = false;
            }
            out.append(c);
        }
        return out.toString();
    }

    /**
     * Escapes a plain string for use as Android string resource text inside XML.
     */
    @NonNull
    public static String escape(@NonNull String value) {
        StringBuilder out = new StringBuilder(value.length() + 16);
        boolean needsQuotes = !value.isEmpty() && (Character.isWhitespace(value.charAt(0))
                || Character.isWhitespace(value.charAt(value.length() - 1)) || value.contains("  "));
        if (needsQuotes) out.append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '\'' -> out.append("\\'");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\t' -> out.append("\\t");
                case '&' -> out.append("&amp;");
                case '<' -> out.append("&lt;");
                case '>' -> out.append("&gt;");
                case '@', '?' -> {
                    if (i == 0 && !needsQuotes) out.append('\\');
                    out.append(c);
                }
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        if (needsQuotes) out.append('"');
        return out.toString();
    }

    private static String escapeXmlAttr(String s) {
        return s.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
