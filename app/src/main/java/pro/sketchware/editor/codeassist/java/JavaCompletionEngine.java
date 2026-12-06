package pro.sketchware.editor.codeassist.java;

import org.eclipse.jdt.internal.compiler.Compiler;
import org.eclipse.jdt.internal.compiler.DefaultErrorHandlingPolicies;
import org.eclipse.jdt.internal.compiler.ICompilerRequestor;
import org.eclipse.jdt.internal.compiler.ast.CompilationUnitDeclaration;
import org.eclipse.jdt.internal.compiler.classfmt.ClassFileConstants;
import org.eclipse.jdt.internal.compiler.impl.CompilerOptions;
import org.eclipse.jdt.internal.compiler.problem.DefaultProblemFactory;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import io.github.rosemoe.sora.lang.completion.CompletionItemKind;
import pro.sketchware.editor.codeassist.ClasspathIndex;
import pro.sketchware.editor.codeassist.CodeAssistItem;
import pro.sketchware.editor.codeassist.CodeAssistProject;
import pro.sketchware.editor.codeassist.CompletionEngine;
import pro.sketchware.editor.codeassist.PrefixMatcher;
import pro.sketchware.editor.codeassist.java.JdtContextAnalyzer.Context;
import pro.sketchware.editor.codeassist.java.JdtContextAnalyzer.Kind;

/**
 * Java completion ported from CodeAssist's {@code JdtCompletion}: splices a marker identifier at the
 * caret, resolves the unit with ecj's internal compiler over {@link JdtNameEnvironment} (statement
 * recovery on, so broken code still resolves), analyzes the marker's context, then collects and ranks
 * candidates. Several splice forms are tried because ecj drops statements it has to recover around
 * lambdas. Also offers keywords and a few live templates.
 * <p>
 * In snippet mode (code typed in a logic-editor block), the text is wrapped in a synthetic Activity
 * method first.
 */
public final class JavaCompletionEngine implements CompletionEngine {

    private static final Pattern PACKAGE = Pattern.compile("^\\s*package\\s+([\\w.]+)\\s*;", Pattern.MULTILINE);
    private static final String[] KEYWORDS = {
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "null", "package",
            "private", "protected", "public", "return", "short", "static", "super", "switch", "synchronized",
            "this", "throw", "throws", "transient", "true", "false", "try", "var", "void", "volatile", "while"
    };
    private static final String SNIPPET_CLASS = "__CodeAssistSnippet";
    private static final String SNIPPET_HEADER = "import android.app.*; import android.content.*; import android.os.*; "
            + "import android.view.*; import android.widget.*; import android.graphics.*; import android.net.*; "
            + "import android.util.*; import java.util.*; import java.io.*; "
            + "public class " + SNIPPET_CLASS + " extends Activity { public void __snippet() {\n";
    private static final String SNIPPET_FOOTER = "\n} }";

    private final CodeAssistProject project;
    private final File file;
    private final boolean snippet;

    public JavaCompletionEngine(CodeAssistProject project, File file, boolean snippet) {
        this.project = project;
        this.file = file;
        this.snippet = snippet;
    }

    @Override
    public List<CodeAssistItem> complete(String text, int offset) {
        offset = Math.max(0, Math.min(offset, text.length()));
        String prefix = identifierPrefix(text, offset);
        if (inCommentOrString(text, offset - prefix.length())) return Collections.emptyList();
        List<CodeAssistItem> declaredName = typeDeclarationName(text, offset, prefix);
        if (declaredName != null) return declaredName;
        ClasspathIndex index = project.index();
        List<CodeAssistItem> best = Collections.emptyList();
        int bestRank = -1;
        Kind bestKind = Kind.NONE;

        String fullText = snippet ? SNIPPET_HEADER + text + SNIPPET_FOOTER : text;
        int shift = snippet ? SNIPPET_HEADER.length() : 0;
        int replaceStart = offset - prefix.length() + shift;
        int caret = offset + shift;
        String fqcn = snippet ? SNIPPET_CLASS : focalFqcn(text);
        boolean appendParens = !alreadyFollowedByArgList(fullText, caret);
        int importOffset = snippet ? -1 : -2;

        if (!index.isEmpty()) {
            for (String spliced : spliceVariants(fullText, replaceStart, caret)) {
                if (Thread.currentThread().isInterrupted()) return Collections.emptyList();
                CompilationUnitDeclaration cud = resolve(index, fqcn, spliced);
                if (cud == null) continue;
                Context ctx = JdtContextAnalyzer.analyze(cud, replaceStart, prefix);
                if (ctx.kind == Kind.NONE) continue;
                if (importOffset == -2) importOffset = importOffset(ctx.unit.importAnchorEnd, text);
                List<CodeAssistItem> items = JdtCandidates.collect(ctx, index, importOffset, appendParens);
                int rank = switch (ctx.kind) {
                    case MEMBER_ACCESS, PACKAGE_REFERENCE, IMPORT_REFERENCE, TYPE_REFERENCE -> 2;
                    case NAME_REFERENCE -> 1;
                    default -> 0;
                };
                if (!items.isEmpty() && (best.isEmpty() || rank > bestRank)) {
                    best = items;
                    bestRank = rank;
                    bestKind = ctx.kind;
                }
                if (rank == 2 && !items.isEmpty()) break;
            }
        }

        List<CodeAssistItem> out = new ArrayList<>(best);
        if (snippet) out = qualifyInsteadOfImport(out);
        boolean afterDot = precededByDot(text, offset - prefix.length());
        if (!afterDot && bestKind != Kind.MEMBER_ACCESS && bestKind != Kind.PACKAGE_REFERENCE
                && bestKind != Kind.IMPORT_REFERENCE && !prefix.isEmpty()) {
            out.addAll(keywordsAndTemplates(prefix));
        }
        return out;
    }

    private CompilationUnitDeclaration resolve(ClasspathIndex index, String fqcn, String text) {
        HashSet<String> excluded = new HashSet<>();
        excluded.add(fqcn);
        JdtNameEnvironment env = new JdtNameEnvironment(index, project.sourceRoots, excluded);
        CompilerOptions options = new CompilerOptions();
        options.complianceLevel = ClassFileConstants.JDK11;
        options.originalComplianceLevel = ClassFileConstants.JDK11;
        options.sourceLevel = ClassFileConstants.JDK11;
        options.originalSourceLevel = ClassFileConstants.JDK11;
        options.targetJDK = ClassFileConstants.JDK11;
        options.performMethodsFullRecovery = true;
        options.performStatementsRecovery = true;
        options.storeAnnotations = false;
        ICompilerRequestor requestor = result -> {
        };
        Compiler compiler = new Compiler(env, DefaultErrorHandlingPolicies.proceedWithAllProblems(), options,
                requestor, new DefaultProblemFactory(Locale.getDefault()));
        try {
            return compiler.resolve(new JdtNameEnvironment.JdtSourceUnit(fqcn, text.toCharArray()), true, true, false);
        } catch (Throwable e) {
            return null;
        } finally {
            env.cleanup();
        }
    }

    private String focalFqcn(String text) {
        String name = file != null ? file.getName() : "Main.java";
        int dot = name.lastIndexOf('.');
        if (dot > 0) name = name.substring(0, dot);
        Matcher m = PACKAGE.matcher(text);
        return m.find() ? m.group(1) + "." + name : name;
    }

    /** Snippets can't hold imports: insert the fully-qualified name instead. */
    private static List<CodeAssistItem> qualifyInsteadOfImport(List<CodeAssistItem> items) {
        List<CodeAssistItem> out = new ArrayList<>(items.size());
        for (CodeAssistItem item : items) {
            if (item.importText == null) {
                out.add(item);
                continue;
            }
            String fqn = item.importText.replace("import", "").replace(";", "").trim();
            CodeAssistItem qualified = new CodeAssistItem(item.label.toString(), item.desc == null ? null : item.desc.toString(),
                    item.kind, item.prefixLength, fqn).score(item.score);
            out.add(qualified);
        }
        return out;
    }

    private static final Pattern TYPE_DECLARATION = Pattern.compile("\\b(?:class|interface|enum|record)\\s+(\\w*)$");

    /**
     * Right after {@code class} / {@code interface} / {@code enum}: a new name is being typed, so offer
     * the file's name (the public type must be named like the file) instead of existing types.
     */
    private List<CodeAssistItem> typeDeclarationName(String text, int offset, String prefix) {
        if (snippet) return null;
        int lineStart = text.lastIndexOf('\n', Math.max(0, offset - 1)) + 1;
        Matcher matcher = TYPE_DECLARATION.matcher(text.substring(lineStart, offset));
        if (!matcher.find()) return null;
        List<CodeAssistItem> out = new ArrayList<>();
        if (file != null) {
            String name = file.getName();
            int dot = name.lastIndexOf('.');
            if (dot > 0) name = name.substring(0, dot);
            if (!name.isEmpty() && name.toLowerCase(Locale.ROOT).startsWith(prefix.toLowerCase(Locale.ROOT))) {
                out.add(new CodeAssistItem(name, "file name", CompletionItemKind.Class, prefix.length(), name));
                out.add(new CodeAssistItem(name + " {}", "class body", CompletionItemKind.Snippet, prefix.length(),
                        name + " {\n    \n}").caret(name.length() + 7));
            }
        }
        return out;
    }

    private static List<CodeAssistItem> keywordsAndTemplates(String prefix) {
        List<CodeAssistItem> out = new ArrayList<>();
        PrefixMatcher matcher = new PrefixMatcher(prefix);
        for (String keyword : KEYWORDS) {
            int grade = matcher.grade(keyword);
            if (grade <= PrefixMatcher.PREFIX_CI) {
                out.add(new CodeAssistItem(keyword, "keyword", CompletionItemKind.Keyword, prefix.length(), keyword).score(900 + grade));
            }
        }
        String[][] templates = {
                {"sout", "System.out.println();", "19"},
                {"toast", "Toast.makeText(getApplicationContext(), \"\", Toast.LENGTH_SHORT).show();", "40"},
                {"logd", "Log.d(\"TAG\", \"\");", "14"},
                {"fori", "for (int i = 0; i < ; i++) {\n}", "20"},
                {"foreach", "for ( : ) {\n}", "5"},
                {"ifn", "if ( == null) {\n}", "4"},
                {"trycatch", "try {\n} catch (Exception e) {\n}", "6"},
                {"runui", "runOnUiThread(() -> {\n});", "23"},
                {"thread", "new Thread(() -> {\n}).start();", "20"},
        };
        for (String[] t : templates) {
            if (t[0].startsWith(prefix.toLowerCase())) {
                out.add(new CodeAssistItem(t[0], "template", CompletionItemKind.Snippet, prefix.length(), t[1])
                        .caret(Integer.parseInt(t[2])).score(950));
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- splice helpers (CodeAssist)

    private static List<String> spliceVariants(String text, int replaceStart, int offset) {
        String head = text.substring(0, replaceStart);
        String tail = text.substring(offset);
        boolean afterDot = precededByDot(text, replaceStart);
        String marker = JdtContextAnalyzer.MARKER;
        String token = afterDot ? marker + "()" : marker;
        List<String> out = new ArrayList<>();
        out.add(head + marker + tail);
        out.add(head + marker + ";" + tail);
        if (afterDot) {
            out.add(head + token + tail);
            out.add(head + token + ";" + tail);
        }
        out.add(head + token + balancedTail(head));
        return out;
    }

    private static boolean precededByDot(String text, int start) {
        int i = start - 1;
        while (i >= 0 && Character.isWhitespace(text.charAt(i))) i--;
        return i >= 0 && text.charAt(i) == '.';
    }

    private static String balancedTail(String head) {
        StringBuilder stack = new StringBuilder();
        int i = 0;
        int n = head.length();
        while (i < n) {
            char c = head.charAt(i);
            if (c == '/' && i + 1 < n && head.charAt(i + 1) == '/') {
                i += 2;
                while (i < n && head.charAt(i) != '\n') i++;
            } else if (c == '/' && i + 1 < n && head.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < n && !(head.charAt(i) == '*' && head.charAt(i + 1) == '/')) i++;
                i += 2;
            } else if (c == '"' || c == '\'') {
                i++;
                while (i < n && head.charAt(i) != c) {
                    if (head.charAt(i) == '\\') i++;
                    i++;
                }
                i++;
            } else if (c == '(' || c == '[' || c == '{') {
                stack.append(c);
                i++;
            } else if (c == ')' || c == ']' || c == '}') {
                if (stack.length() > 0) stack.setLength(stack.length() - 1);
                i++;
            } else {
                i++;
            }
        }
        StringBuilder sb = new StringBuilder();
        boolean terminated = false;
        for (int k = stack.length() - 1; k >= 0; k--) {
            char b = stack.charAt(k);
            if (b == '(') sb.append(')');
            else if (b == '[') sb.append(']');
            else {
                if (!terminated) {
                    sb.append(';');
                    terminated = true;
                }
                sb.append('}');
            }
        }
        return sb.toString();
    }

    static String identifierPrefix(String text, int offset) {
        int i = offset;
        while (i > 0 && (Character.isLetterOrDigit(text.charAt(i - 1)) || text.charAt(i - 1) == '_' || text.charAt(i - 1) == '$')) i--;
        return text.substring(i, offset);
    }

    private static boolean alreadyFollowedByArgList(String text, int offset) {
        int i = offset;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) i++;
        return i < text.length() && text.charAt(i) == '(';
    }

    private static int importOffset(int anchorEnd, String text) {
        if (anchorEnd >= 0 && anchorEnd < text.length()) {
            int nl = text.indexOf('\n', anchorEnd);
            return nl < 0 ? text.length() : nl + 1;
        }
        return 0;
    }

    /** True if {@code offset} is inside a comment or a string / char literal. */
    static boolean inCommentOrString(String text, int offset) {
        int i = 0;
        while (i < offset) {
            char c = text.charAt(i);
            if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '/') {
                int end = text.indexOf('\n', i);
                if (end < 0 || end >= offset) return true;
                i = end + 1;
            } else if (c == '/' && i + 1 < text.length() && text.charAt(i + 1) == '*') {
                int end = text.indexOf("*/", i + 2);
                if (end < 0 || end + 2 > offset) return true;
                i = end + 2;
            } else if (c == '"' || c == '\'') {
                int j = i + 1;
                while (j < text.length() && text.charAt(j) != c && text.charAt(j) != '\n') {
                    if (text.charAt(j) == '\\') j++;
                    j++;
                }
                if (j >= offset) return true;
                i = j + 1;
            } else {
                i++;
            }
        }
        return false;
    }
}
