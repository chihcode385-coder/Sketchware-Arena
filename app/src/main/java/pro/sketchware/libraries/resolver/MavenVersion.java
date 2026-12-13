package pro.sketchware.libraries.resolver;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Version ordering like Gradle / Maven: 1.0 = 1.0.0, 1.0-alpha1 &lt; 1.0-beta &lt; 1.0-rc1 &lt; 1.0 &lt; 1.0.1, numbers compare
 * numerically (1.10 &gt; 1.9), plus version specs: soft "1.2", exact "[1.2]", ranges "[1.0,2.0)" and dynamic "1.+".
 */
public final class MavenVersion implements Comparable<MavenVersion> {

    public final String text;
    private final List<Object> items = new ArrayList<>();

    public MavenVersion(@NonNull String text) {
        this.text = text;
        StringBuilder token = new StringBuilder();
        Boolean digits = null;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '.' || c == '-' || c == '_' || c == '+') {
                flush(token, digits);
                digits = null;
                continue;
            }
            boolean d = Character.isDigit(c);
            if (digits != null && d != digits) flush(token, digits);
            digits = d;
            token.append(c);
        }
        flush(token, digits);
        // trailing zeros / release qualifiers don't matter: 1.0.0 = 1.0 = 1
        while (!items.isEmpty()) {
            Object last = items.get(items.size() - 1);
            if ((last instanceof Long l && l == 0) || (last instanceof String s && qualifierRank(s) == RELEASE)) {
                items.remove(items.size() - 1);
            } else {
                break;
            }
        }
    }

    private void flush(StringBuilder token, Boolean digits) {
        if (token.length() == 0) return;
        String t = token.toString();
        token.setLength(0);
        if (Boolean.TRUE.equals(digits) && t.length() <= 18) {
            items.add(Long.parseLong(t));
        } else {
            items.add(t.toLowerCase(Locale.ROOT));
        }
    }

    private static final int RELEASE = 6;

    private static int qualifierRank(String q) {
        return switch (q) {
            case "dev" -> 0;
            case "alpha", "a" -> 1;
            case "beta", "b" -> 2;
            case "milestone", "m" -> 3;
            case "rc", "cr", "preview", "pre" -> 4;
            case "snapshot" -> 5;
            case "", "ga", "final", "release" -> RELEASE;
            case "sp" -> 7;
            default -> -1;
        };
    }

    @Override
    public int compareTo(MavenVersion o) {
        int n = Math.max(items.size(), o.items.size());
        for (int i = 0; i < n; i++) {
            Object a = i < items.size() ? items.get(i) : null;
            Object b = i < o.items.size() ? o.items.get(i) : null;
            int c = compareItems(a, b);
            if (c != 0) return c;
        }
        return 0;
    }

    private static int compareItems(@Nullable Object a, @Nullable Object b) {
        if (a == null && b == null) return 0;
        if (a == null) return -compareItems(b, null);
        if (a instanceof Long la) {
            if (b == null) return la == 0 ? 0 : 1;
            if (b instanceof Long lb) return Long.compare(la, lb);
            return 1; // 1.0.1 > 1.0-rc
        }
        String sa = (String) a;
        if (b == null) return compareQualifiers(sa, "");
        if (b instanceof Long) return -1;
        return compareQualifiers(sa, (String) b);
    }

    private static int compareQualifiers(String a, String b) {
        int ra = qualifierRank(a), rb = qualifierRank(b);
        if (ra >= 0 && rb >= 0) return Integer.compare(ra, rb);
        // unknown qualifiers ("android", "jre", …): after rc, before the release; among themselves alphabetically
        if (ra < 0 && rb < 0) return a.compareTo(b);
        if (ra < 0) return rb <= 4 ? 1 : -1;
        return ra <= 4 ? -1 : 1;
    }

    /** No alpha / beta / rc / snapshot / dev qualifier. */
    public boolean isStable() {
        for (Object item : items) {
            if (item instanceof String s) {
                int r = qualifierRank(s);
                if (r >= 0 && r < RELEASE) return false;
                if (s.startsWith("alpha") || s.startsWith("beta") || s.startsWith("rc") || s.startsWith("snapshot")) {
                    return false;
                }
            }
        }
        return true;
    }

    public static int compare(String a, String b) {
        return new MavenVersion(a).compareTo(new MavenVersion(b));
    }

    /** The higher of two versions (null-safe). */
    @Nullable
    public static String max(@Nullable String a, @Nullable String b) {
        if (a == null || a.isEmpty()) return b;
        if (b == null || b.isEmpty()) return a;
        return compare(a, b) >= 0 ? a : b;
    }

    @NonNull
    @Override
    public String toString() {
        return text;
    }

    // ------------------------------------------------------------------ version specs

    /** A requested version: soft ("1.2"), exact ("[1.2]"), a range ("[1.0,2.0)") or dynamic ("1.+", "+", "latest.release"). */
    public static final class Spec {
        public final String text;
        @Nullable
        final String soft;
        private final List<String[]> ranges = new ArrayList<>(); // {lowerIncl?, lower, upper, upperIncl?}
        @Nullable
        private final String prefix;
        private final boolean latest;

        public Spec(@Nullable String spec) {
            String s = spec == null ? "" : spec.trim();
            text = s;
            String softValue = null;
            String prefixValue = null;
            boolean latestValue = false;
            if (s.isEmpty() || s.equals("+") || s.startsWith("latest.")) {
                latestValue = true;
            } else if (s.endsWith(".+") || s.endsWith("+") && !s.startsWith("[") && !s.startsWith("(")) {
                prefixValue = s.substring(0, s.length() - 1);
            } else if (s.startsWith("[") || s.startsWith("(")) {
                // one or more ranges: [1,2),[3,4]
                int i = 0;
                while (i < s.length()) {
                    char open = s.charAt(i);
                    if (open != '[' && open != '(') {
                        i++;
                        continue;
                    }
                    int close = i + 1;
                    while (close < s.length() && s.charAt(close) != ']' && s.charAt(close) != ')') close++;
                    if (close >= s.length()) break;
                    String inner = s.substring(i + 1, close);
                    boolean lowerIncl = open == '[';
                    boolean upperIncl = s.charAt(close) == ']';
                    int comma = inner.indexOf(',');
                    if (comma < 0) {
                        ranges.add(new String[]{"1", inner.trim(), inner.trim(), "1"});
                    } else {
                        ranges.add(new String[]{lowerIncl ? "1" : "0", inner.substring(0, comma).trim(),
                                inner.substring(comma + 1).trim(), upperIncl ? "1" : "0"});
                    }
                    i = close + 1;
                }
                if (ranges.size() == 1 && ranges.get(0)[1].equals(ranges.get(0)[2]) && !ranges.get(0)[1].isEmpty()) {
                    softValue = ranges.get(0)[1];
                    ranges.clear();
                }
            } else {
                softValue = s;
            }
            soft = softValue;
            prefix = prefixValue;
            latest = latestValue;
        }

        /** Needs the list of available versions (maven-metadata.xml). */
        public boolean isDynamic() {
            return soft == null;
        }

        @Nullable
        public String fixed() {
            return soft;
        }

        public boolean accepts(String version) {
            if (soft != null) return soft.equals(version);
            if (latest) return true;
            if (prefix != null) return version.startsWith(prefix);
            MavenVersion v = new MavenVersion(version);
            for (String[] r : ranges) {
                boolean ok = true;
                if (!r[1].isEmpty()) {
                    int c = v.compareTo(new MavenVersion(r[1]));
                    ok = r[0].equals("1") ? c >= 0 : c > 0;
                }
                if (ok && !r[2].isEmpty()) {
                    int c = v.compareTo(new MavenVersion(r[2]));
                    ok = r[3].equals("1") ? c <= 0 : c < 0;
                }
                if (ok) return true;
            }
            return false;
        }

        /** The highest available version the spec accepts (stable ones preferred for "+" / latest), or null. */
        @Nullable
        public String pick(List<String> available) {
            String best = null, bestStable = null;
            for (String v : available) {
                if (v.toLowerCase(Locale.ROOT).contains("snapshot") || !accepts(v)) continue;
                best = max(best, v);
                if (new MavenVersion(v).isStable()) bestStable = max(bestStable, v);
            }
            if ((latest || prefix != null) && bestStable != null) return bestStable;
            return best != null ? best : (ranges.isEmpty() ? null : lowerBound());
        }

        /** "[1.2,2.0)" without a version list: 1.2. */
        @Nullable
        public String lowerBound() {
            for (String[] r : ranges) if (!r[1].isEmpty()) return r[1];
            return null;
        }
    }
}
