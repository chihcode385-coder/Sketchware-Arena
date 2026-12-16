package pro.sketchware.editor.diagnostics;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;

import io.github.rosemoe.sora.widget.CodeEditor;
import pro.sketchware.editor.diagnostics.EditorDiagnostics.Problem;

/**
 * Live XML problems: the first place where the XML isn't well-formed (unclosed tag, bad attribute quote, text
 * outside the root, …), as the build's resource step would report it.
 */
public final class XmlDiagnostics implements EditorDiagnostics.Analyzer {

    private XmlDiagnostics() {
    }

    public static EditorDiagnostics attach(CodeEditor editor, android.widget.TextView status) {
        return EditorDiagnostics.attach(editor, new XmlDiagnostics(), status);
    }

    @Override
    public List<Problem> analyze(String text) {
        List<Problem> out = new ArrayList<>();
        if (text.trim().isEmpty()) return out;
        try {
            XmlPullParser parser = Xml.newPullParser();
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true);
            parser.setInput(new StringReader(text));
            int depth = 0;
            int event;
            while ((event = parser.next()) != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) depth++;
                else if (event == XmlPullParser.END_TAG) depth--;
            }
            if (depth != 0) out.add(new Problem(Math.max(0, text.length() - 1), text.length(), Problem.ERROR, "Unclosed tag"));
        } catch (XmlPullParserException e) {
            int line = Math.max(1, e.getLineNumber());
            int column = Math.max(1, e.getColumnNumber());
            int lineStart = 0;
            for (int l = 1; l < line && lineStart >= 0; l++) {
                int nl = text.indexOf('\n', lineStart);
                lineStart = nl < 0 ? -1 : nl + 1;
            }
            if (lineStart < 0) lineStart = Math.max(0, text.length() - 1);
            int lineEnd = text.indexOf('\n', lineStart);
            if (lineEnd < 0) lineEnd = text.length();
            // mark the line up to the reported column (the parser reports where it noticed the problem)
            int at = Math.min(lineEnd, lineStart + column - 1);
            int start = lineStart;
            while (start < at && Character.isWhitespace(text.charAt(start))) start++;
            int end = Math.max(at, Math.min(lineEnd, start + 1));
            if (end <= start) end = Math.min(text.length(), start + 1);
            String message = e.getMessage() == null ? "XML error" : e.getMessage();
            int position = message.indexOf("(position:");
            if (position > 0) message = message.substring(0, position).trim();
            out.add(new Problem(start, end, Problem.ERROR, message));
        } catch (Exception e) {
            out.add(new Problem(0, Math.min(1, text.length()), Problem.ERROR, String.valueOf(e.getMessage())));
        }
        return out;
    }
}
