package pro.sketchware.editor.codeassist;

/**
 * Graded name matcher (port of CodeAssist's {@code PrefixMatcher}): exact, prefix, case-insensitive
 * prefix, camel-hump ({@code mDL} → {@code myDynamicList}, {@code lw} → {@code layout_width}) and
 * substring (3+ typed chars).
 */
public final class PrefixMatcher {

    public static final int EXACT = 0;
    public static final int PREFIX = 1;
    public static final int PREFIX_CI = 2;
    public static final int HUMP = 3;
    public static final int SUBSTRING = 4;
    public static final int NONE = 99;

    private final String prefix;
    private final String lowerPrefix;

    public PrefixMatcher(String prefix) {
        this.prefix = prefix == null ? "" : prefix;
        lowerPrefix = this.prefix.toLowerCase();
    }

    public String getPrefix() {
        return prefix;
    }

    public boolean matches(String name) {
        return grade(name) != NONE;
    }

    public int grade(String name) {
        if (prefix.isEmpty()) return PREFIX;
        if (name.equals(prefix)) return EXACT;
        if (name.startsWith(prefix)) return PREFIX;
        if (name.regionMatches(true, 0, prefix, 0, prefix.length())) return PREFIX_CI;
        if (Character.toLowerCase(name.charAt(0)) == Character.toLowerCase(prefix.charAt(0))
                && hump(name, 1, 1)) {
            return HUMP;
        }
        if (prefix.length() >= 3 && name.toLowerCase().contains(lowerPrefix)) return SUBSTRING;
        return NONE;
    }

    /** query[q..] matches name[n..], where name[n-1] matched query[q-1] */
    private boolean hump(String name, int n, int q) {
        if (q == prefix.length()) return true;
        char wanted = Character.toLowerCase(prefix.charAt(q));
        // continue the current run
        if (n < name.length() && Character.toLowerCase(name.charAt(n)) == wanted && hump(name, n + 1, q + 1)) {
            return true;
        }
        // jump to a later hump start
        for (int i = n + 1; i < name.length(); i++) {
            if (isHumpStart(name, i) && Character.toLowerCase(name.charAt(i)) == wanted && hump(name, i + 1, q + 1)) {
                return true;
            }
        }
        return false;
    }

    private static boolean isHumpStart(String name, int i) {
        char c = name.charAt(i);
        char before = name.charAt(i - 1);
        if (before == '_' || before == '.' || before == '-') return true;
        if (Character.isUpperCase(c) && !Character.isUpperCase(before)) return true;
        return Character.isDigit(c) != Character.isDigit(before);
    }
}
