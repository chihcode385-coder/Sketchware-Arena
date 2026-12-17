package pro.sketchware.git;

import org.eclipse.jgit.diff.DiffAlgorithm;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.EditList;
import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.RawTextComparator;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Unified diff of two texts (JGit histogram diff). */
public final class TextDiff {

    private TextDiff() {
    }

    public static String unified(String path, String before, String after) {
        try {
            RawText a = new RawText(before.getBytes(StandardCharsets.UTF_8));
            RawText b = new RawText(after.getBytes(StandardCharsets.UTF_8));
            EditList edits = DiffAlgorithm.getAlgorithm(DiffAlgorithm.SupportedAlgorithm.HISTOGRAM)
                    .diff(RawTextComparator.DEFAULT, a, b);
            if (edits.isEmpty()) return "";
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(("--- a/" + path + "\n+++ b/" + path + "\n").getBytes(StandardCharsets.UTF_8));
            try (DiffFormatter formatter = new DiffFormatter(out)) {
                formatter.format(edits, a, b);
            }
            return out.toString("UTF-8");
        } catch (Exception e) {
            return "";
        }
    }
}
