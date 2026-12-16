package pro.sketchware.editor.codeassist.java;

import org.eclipse.jdt.core.compiler.CategorizedProblem;
import org.eclipse.jdt.core.compiler.IProblem;
import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import pro.sketchware.editor.codeassist.ClasspathIndex;

/**
 * The compile errors and warnings of one Java source, found with ecj (the compiler completion already uses) over
 * the project's classpath and sources, without writing class files. Plain Java (no Android), so it can be tested on
 * a desktop JVM.
 */
public final class JavaProblemFinder {

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);

    /** A problem in the analyzed text (offsets of the original text, end exclusive). */
    public static final class Found {
        public final int id;
        public final int start, end;
        public final boolean error, warning;
        public final boolean syntax;
        public final String message;
        public final String[] arguments;

        Found(CategorizedProblem p, int shift) {
            id = p.getID();
            start = p.getSourceStart() - shift;
            end = p.getSourceEnd() + 1 - shift;
            error = p.isError();
            warning = p.isWarning();
            syntax = p.getCategoryID() == CategorizedProblem.CAT_SYNTAX;
            message = p.getMessage();
            arguments = p.getArguments() == null ? new String[0] : p.getArguments();
        }

        @Override
        public String toString() {
            return (error ? "E" : warning ? "W" : "I") + " " + start + "-" + end + " #" + (id & IProblem.IgnoreCategoriesMask)
                    + " " + message;
        }
    }

    private JavaProblemFinder() {
    }

    /** {@code javaVersion} as in the build settings: "1.7", "1.8", "1.9", "10", "11" (others: 11). */
    public static long level(String javaVersion) {
        if (javaVersion == null) return ClassFileConstants.JDK1_7;
        return switch (javaVersion.trim()) {
            case "1.7", "7" -> ClassFileConstants.JDK1_7;
            case "1.8", "8" -> ClassFileConstants.JDK1_8;
            case "1.9", "9" -> ClassFileConstants.JDK9;
            case "10" -> ClassFileConstants.JDK10;
            default -> ClassFileConstants.JDK11;
        };
    }

    /** FQCN of a file's public type: its package + file name. */
    public static String fqcnOf(String text, File file) {
        String name = file != null ? file.getName() : "Main.java";
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        Matcher m = PACKAGE.matcher(text);
        return m.find() ? m.group(1) + "." + name : name;
    }

    /**
     * @param snippet the text is code of a block: it's analyzed inside the same synthetic Activity method
     *                completion uses, and only problems inside it are returned
     */
    public static List<Found> find(ClasspathIndex index, List<File> sourceRoots, File file, String text,
                                   boolean snippet, long level) {
        String fullText = snippet ? JavaCompletionEngine.SNIPPET_HEADER + text + JavaCompletionEngine.SNIPPET_FOOTER : text;
        int shift = snippet ? JavaCompletionEngine.SNIPPET_HEADER.length() : 0;
        String fqcn = snippet ? JavaCompletionEngine.SNIPPET_CLASS : fqcnOf(text, file);

        HashSet<String> excluded = new HashSet<>();
        excluded.add(fqcn);
        JdtNameEnvironment env = new JdtNameEnvironment(index, sourceRoots, excluded);
        CompilerOptions options = new CompilerOptions();
        options.complianceLevel = level;
        options.originalComplianceLevel = level;
        options.sourceLevel = level;
        options.originalSourceLevel = level;
        options.targetJDK = level;
        options.performMethodsFullRecovery = true;
        options.performStatementsRecovery = true;
        options.storeAnnotations = false;
        options.docCommentSupport = false;
        ICompilerRequestor requestor = result -> {
        };
        Compiler compiler = new Compiler(env, DefaultErrorHandlingPolicies.proceedWithAllProblems(), options,
                requestor, new DefaultProblemFactory(Locale.ENGLISH));
        List<Found> out = new ArrayList<>();
        try {
            CompilationUnitDeclaration cud = compiler.resolve(
                    new JdtNameEnvironment.JdtSourceUnit(fqcn, fullText.toCharArray()), true, true, false);
            if (cud == null || cud.compilationResult == null) return out;
            CategorizedProblem[] problems = cud.compilationResult.getAllProblems();
            if (problems == null) return out;
            HashSet<String> seen = new HashSet<>();
            for (CategorizedProblem p : problems) {
                if (p == null) continue;
                if (p.getCategoryID() == CategorizedProblem.CAT_UNCHECKED_RAW) continue;
                if (p.getID() == IProblem.MissingSerialVersion) continue;
                Found f = new Found(p, shift);
                if (snippet && (f.start < 0 || f.start > text.length())) continue;
                // ecj reports some problems once per recovery attempt
                if (!seen.add(f.id + ":" + f.start + ":" + f.end)) continue;
                out.add(f);
            }
        } finally {
            env.cleanup();
        }
        return out;
    }
}
