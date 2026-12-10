package pro.sketchware.flutter;

import com.besome.sketch.beans.ViewBean;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Converts the Java code of "add source directly" blocks to Dart where it's a known pattern: Sketchware has no blocks
 * for the user operations of FirebaseAuth (update email / password / profile, delete user, verification email) and
 * for FirebasePhoneAuth, their events are used with Java code like
 * {@code FirebaseAuth.getInstance().getCurrentUser().updateEmail(_email).addOnCompleteListener(auth_updateEmailListener);}.
 * <p>
 * Code whose first line is {@code // dart} is Dart already and is used as it is.
 */
final class JavaSnippetConverter {

    private static final String USER = "(?:FirebaseAuth\\.getInstance\\(\\)|(\\w+))\\.getCurrentUser\\(\\)";
    private static final Pattern USER_VAR = Pattern.compile("(?:final\\s+)?FirebaseUser\\s+(\\w+)\\s*=\\s*" + USER);
    private static final Pattern USER_OP = Pattern.compile("(?:" + USER + "|(\\w+))"
            + "\\.(updateEmail|verifyBeforeUpdateEmail|updatePassword|sendEmailVerification|delete|updateProfile)\\(");
    private static final Pattern LISTENER = Pattern.compile(
            "(?:\\.addOnCompleteListener\\((?:\\w+\\.this\\s*,\\s*|this\\s*,\\s*)?(\\w+)\\))?");
    private static final Pattern PROFILE_VAR = Pattern.compile(
            "(?:final\\s+)?UserProfileChangeRequest\\s+(\\w+)\\s*=\\s*(new\\s+UserProfileChangeRequest\\.Builder\\(\\).*\\.build\\(\\))");
    private static final Pattern CREDENTIAL_VAR = Pattern.compile(
            "(?:final\\s+)?(?:PhoneAuthCredential|AuthCredential)\\s+(\\w+)\\s*=\\s*PhoneAuthProvider\\.getCredential\\((.*)\\)");
    private static final Pattern SIGN_IN = Pattern.compile("(?:FirebaseAuth\\.getInstance\\(\\)|(\\w+))\\.signInWithCredential\\((.*?)\\)"
            + "(?:\\.addOnCompleteListener\\((?:\\w+\\.this\\s*,\\s*|this\\s*,\\s*)?(\\w+)\\))?");
    private static final Pattern VERIFY_OLD = Pattern.compile("PhoneAuthProvider\\.getInstance\\(\\)\\.verifyPhoneNumber\\((.*)\\)");
    private static final Pattern OPTIONS_VAR = Pattern.compile(
            "(?:final\\s+)?PhoneAuthOptions\\s+(\\w+)\\s*=\\s*(PhoneAuthOptions\\.newBuilder\\(.*\\)\\.build\\(\\))");
    private static final Pattern VERIFY_NEW = Pattern.compile("PhoneAuthProvider\\.verifyPhoneNumber\\((.*)\\)");
    private static final Pattern RESEND_TOKEN = Pattern.compile("(\\w+)_resendToken\\s*=\\s*_token");
    private static final Pattern SETTER = Pattern.compile("\\.(set\\w+)\\(");
    private static final Pattern CONTEXT_MENU = Pattern.compile("(?:\\w+\\.this\\.|this\\.)?registerForContextMenu\\((?:binding\\.)?(\\w+)\\)");
    private static final Pattern MENU_ADD = Pattern.compile("(?:_?menu)\\.add\\((.*)\\)");
    private static final Pattern MENU_HEADER = Pattern.compile("(?:_?menu)\\.setHeaderTitle\\((.*)\\)");

    private final FlutterGenerator gen;
    /** Java local variable → Dart */
    private final Map<String, String> users = new HashMap<>();
    private final Map<String, String[]> profiles = new HashMap<>();
    private final Map<String, Map<String, List<String>>> options = new HashMap<>();
    private final Map<String, String> locals = new HashMap<>();
    int unconverted;

    JavaSnippetConverter(FlutterGenerator gen) {
        this.gen = gen;
    }

    /** Dart of the Java code, or null if nothing of it is known (the caller keeps it as a comment). */
    String convert(String source) {
        String code = source.replace("\r", "");
        String trimmed = code.trim();
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("// dart") || trimmed.toLowerCase(Locale.ROOT).startsWith("//dart")) {
            int nl = trimmed.indexOf('\n');
            return nl < 0 ? "" : trimmed.substring(nl + 1).trim();
        }
        String stripped = stripComments(code);
        if (hasBlock(stripped)) return null;
        List<String> statements = split(stripped, ';');
        List<String> out = new ArrayList<>();
        boolean any = false;
        unconverted = 0;
        for (String st : statements) {
            /* one line, no spaces around the dots of method chains */
            String s = st.trim().replaceAll("\\s+", " ").replaceAll("\\s*\\.\\s*(?=[A-Za-z_])", ".");
            if (s.isEmpty()) continue;
            String dart = statement(s);
            if (dart == null) {
                unconverted++;
                out.add("// TODO: Java code, write it in Dart: " + s + ";");
            } else {
                any = true;
                if (!dart.isEmpty()) out.add(dart);
            }
        }
        return any ? String.join("\n", out) : null;
    }

    private String statement(String s) {
        Matcher m;
        if ((m = CONTEXT_MENU.matcher(s)).matches()) {
            /* the long press of the view opens the context menu */
            return gen.registerContextMenu(m.group(1)) ? "// registerForContextMenu(" + m.group(1) + "): a long press opens its context menu" : null;
        }
        if (gen.inContextMenu() && (m = MENU_ADD.matcher(s)).matches()) {
            /* menu.add(title) / menu.add(groupId, itemId, order, title) in onCreateContextMenu */
            List<String> args = split(m.group(1), ',');
            if (args.size() != 1 && args.size() != 4) return null;
            String title = expr(args.get(args.size() - 1));
            String id = args.size() == 4 ? expr(args.get(1)) : "contextMenu.length";
            if (id == null || title == null) return null;
            String menu = gen.contextMenuField();
            return menu + ".add((id: " + id + ", title: " + title + "));";
        }
        if (gen.inContextMenu() && (m = MENU_HEADER.matcher(s)).matches()) {
            String title = expr(m.group(1));
            if (title == null) return null;
            gen.contextMenuField();
            return "contextMenuTitle = " + title + ";";
        }
        if ((m = USER_VAR.matcher(s)).matches()) {
            users.put(m.group(1), authOf(m.group(2)));
            return "";
        }
        if ((m = PROFILE_VAR.matcher(s)).matches()) {
            String[] profile = profile(m.group(2));
            if (profile == null) return null;
            profiles.put(m.group(1), profile);
            return "";
        }
        if ((m = USER_OP.matcher(s)).lookingAt()) {
            int close = matching(s, m.end() - 1);
            if (close < 0) return null;
            Matcher l = LISTENER.matcher(s.substring(close + 1));
            if (!l.matches()) return null;
            String argument = s.substring(m.end(), close).trim();
            String auth;
            if (m.group(2) != null) {
                if (!users.containsKey(m.group(2))) return null;
                auth = users.get(m.group(2));
            } else {
                auth = authOf(m.group(1));
            }
            String listener = l.group(1);
            if (listener != null) {
                int u = listener.lastIndexOf('_');
                if (u > 0 && gen.isFirebaseAuth(listener.substring(0, u))) auth = listener.substring(0, u);
            }
            return userOp(auth, m.group(3), argument);
        }
        if ((m = CREDENTIAL_VAR.matcher(s)).matches()) {
            List<String> args = split(m.group(2), ',');
            if (args.size() != 2) return null;
            String id = expr(args.get(0)), code = expr(args.get(1));
            if (id == null || code == null) return null;
            gen.useFirebaseAuth();
            String name = FlutterGenerator.ident(m.group(1));
            locals.put(m.group(1), name);
            return "final " + name + " = PhoneAuthProvider.credential(verificationId: " + id + ", smsCode: " + code + ");";
        }
        if ((m = SIGN_IN.matcher(s)).matches()) {
            String credential = m.group(2).trim();
            String c;
            if (credential.startsWith("PhoneAuthProvider.getCredential(") && credential.endsWith(")")) {
                List<String> args = split(credential.substring("PhoneAuthProvider.getCredential(".length(), credential.length() - 1), ',');
                if (args.size() != 2 || expr(args.get(0)) == null || expr(args.get(1)) == null) return null;
                c = "PhoneAuthProvider.credential(verificationId: " + expr(args.get(0)) + ", smsCode: " + expr(args.get(1)) + ")";
            } else {
                c = expr(credential);
            }
            if (c == null) return null;
            String auth = authOf(m.group(1));
            String listener = m.group(3);
            if (listener != null) {
                int u = listener.lastIndexOf('_');
                if (u > 0 && gen.isFirebaseAuth(listener.substring(0, u))) auth = listener.substring(0, u);
            }
            gen.useFirebaseAuth();
            String method = auth == null ? null : gen.firebaseAuthUserOp(auth, "SignInWithPhone");
            return method != null ? method + "(" + c + ");" : "FirebaseAuth.instance.signInWithCredential(" + c + ");";
        }
        if ((m = VERIFY_OLD.matcher(s)).matches()) {
            /* verifyPhoneNumber(phone, timeout, TimeUnit, activity, callbacks[, token]) */
            List<String> args = split(m.group(1), ',');
            if (args.size() < 5) return null;
            return verify(args.get(4).trim(), args.get(0), seconds(args.get(1), args.get(2)), args.size() > 5);
        }
        if ((m = OPTIONS_VAR.matcher(s)).matches()) {
            Map<String, List<String>> setters = setters(m.group(2));
            if (setters == null) return null;
            options.put(m.group(1), setters);
            return "";
        }
        if ((m = VERIFY_NEW.matcher(s)).matches()) {
            String arg = m.group(1).trim();
            Map<String, List<String>> setters = options.containsKey(arg) ? options.get(arg)
                    : arg.startsWith("PhoneAuthOptions.newBuilder(") ? setters(arg) : null;
            if (setters == null || !setters.containsKey("setPhoneNumber") || !setters.containsKey("setCallbacks")) return null;
            List<String> timeout = setters.get("setTimeout");
            String t = timeout == null ? "60" : timeout.size() == 2 ? seconds(timeout.get(0), timeout.get(1)) : null;
            return verify(setters.get("setCallbacks").get(0).trim(), setters.get("setPhoneNumber").get(0), t,
                    setters.containsKey("setForceResendingToken"));
        }
        if ((m = RESEND_TOKEN.matcher(s)).matches()) {
            /* the token of onCodeSent is kept by the verify method */
            return gen.isPhoneAuth(m.group(1)) ? "// " + FlutterGenerator.ident(m.group(1)) + "ResendToken = token (kept by "
                    + FlutterGenerator.ident(m.group(1)) + "Verify)" : null;
        }
        return null;
    }

    private String verify(String callbacks, String phone, String seconds, boolean resend) {
        String method = gen.phoneAuthVerify(callbacks);
        String p = expr(phone);
        if (method == null || p == null || seconds == null) return null;
        return method + "(" + p + ", " + seconds + (resend ? ", resend: true" : "") + ");";
    }

    /** timeout + TimeUnit → seconds */
    private String seconds(String amount, String unit) {
        String a = expr(amount);
        if (a == null) return null;
        String u = unit.trim().replace("TimeUnit.", "");
        return switch (u) {
            case "SECONDS" -> a;
            case "MILLISECONDS" -> "(" + a + " ~/ 1000)";
            case "MINUTES" -> "(" + a + " * 60)";
            default -> null;
        };
    }

    private String userOp(String auth, String op, String arg) {
        String dartOp;
        String args;
        switch (op) {
            case "updateEmail", "verifyBeforeUpdateEmail" -> {
                dartOp = "UpdateEmail";
                args = expr(arg);
            }
            case "updatePassword" -> {
                dartOp = "UpdatePassword";
                args = expr(arg);
            }
            case "sendEmailVerification" -> {
                dartOp = "SendEmailVerification";
                args = arg.isEmpty() ? "" : null;
            }
            case "delete" -> {
                dartOp = "DeleteUser";
                args = arg.isEmpty() ? "" : null;
            }
            default -> {
                dartOp = "UpdateProfile";
                String[] profile = profiles.containsKey(arg) ? profiles.get(arg) : profile(arg);
                if (profile == null) return null;
                List<String> named = new ArrayList<>();
                if (profile[0] != null) named.add("displayName: " + profile[0]);
                if (profile[1] != null) named.add("photoUrl: " + profile[1]);
                args = String.join(", ", named);
            }
        }
        if (args == null) return null;
        String method = auth == null ? null : gen.firebaseAuthUserOp(auth, dartOp);
        if (method != null) return method + "(" + args + ");";
        /* no FirebaseAuth component: the operation without an event */
        gen.useFirebaseAuth();
        String call = switch (dartOp) {
            case "UpdateEmail" -> "verifyBeforeUpdateEmail(" + args + ")";
            case "UpdatePassword" -> "updatePassword(" + args + ")";
            case "SendEmailVerification" -> "sendEmailVerification()";
            case "DeleteUser" -> "delete()";
            default -> "updateProfile(" + args.replace("photoUrl:", "photoURL:") + ")";
        };
        return "FirebaseAuth.instance.currentUser?." + call + ";";
    }

    /** new UserProfileChangeRequest.Builder().setDisplayName(..).setPhotoUri(Uri.parse(..)).build() → {name, photo} */
    private String[] profile(String builder) {
        if (!builder.startsWith("new UserProfileChangeRequest.Builder()")) return null;
        Map<String, List<String>> setters = setters(builder);
        if (setters == null) return null;
        String[] out = new String[2];
        for (Map.Entry<String, List<String>> e : setters.entrySet()) {
            if (e.getValue().size() != 1) return null;
            String value = e.getValue().get(0).trim();
            switch (e.getKey()) {
                case "setDisplayName" -> out[0] = expr(value);
                case "setPhotoUri" -> {
                    if (value.startsWith("Uri.parse(") && value.endsWith(")")) value = value.substring(10, value.length() - 1);
                    out[1] = expr(value);
                    if (out[1] == null) return null;
                }
                default -> {
                    return null;
                }
            }
            if (e.getKey().equals("setDisplayName") && out[0] == null) return null;
        }
        return out;
    }

    /** The setters of a builder chain: setX(a, b) → setX: [a, b]; null if it can't be parsed. */
    private static Map<String, List<String>> setters(String chain) {
        Map<String, List<String>> out = new HashMap<>();
        Matcher m = SETTER.matcher(chain);
        int from = 0;
        while (m.find(from)) {
            int open = m.end() - 1;
            int close = matching(chain, open);
            if (close < 0) return null;
            out.put(m.group(1), split(chain.substring(open + 1, close), ','));
            from = close + 1;
        }
        return out;
    }

    /** FirebaseAuth component of "auth.getCurrentUser()" or the screen's first one. */
    private String authOf(String instance) {
        if (instance != null && gen.isFirebaseAuth(instance)) return instance;
        return gen.firstComponentName(FlutterGenerator.Component.FIREBASE_AUTH);
    }

    private static final Pattern STRING = Pattern.compile("\"((?:[^\"\\\\]|\\\\.)*)\"");
    private static final Pattern GET_TEXT = Pattern.compile("(\\w+)\\.getText\\(\\)\\.toString\\(\\)(\\.trim\\(\\))?");

    /** A simple Java expression (strings, variables, event parameters, EditText text, concatenation) → Dart, or null. */
    String expr(String java) {
        String e = java.trim();
        if (e.isEmpty()) return null;
        List<String> parts = split(e, '+');
        if (parts.size() > 1) {
            StringBuilder sb = new StringBuilder("'");
            for (String part : parts) {
                String p = part.trim();
                Matcher m = STRING.matcher(p);
                if (m.matches()) {
                    String lit = FlutterGenerator.str(unescape(m.group(1)));
                    sb.append(lit, 1, lit.length() - 1);
                } else {
                    String d = expr(p);
                    if (d == null) return null;
                    sb.append("${").append(d).append('}');
                }
            }
            return sb.append("'").toString();
        }
        Matcher m;
        if ((m = STRING.matcher(e)).matches()) return FlutterGenerator.str(unescape(m.group(1)));
        if ((m = GET_TEXT.matcher(e)).matches()) {
            ViewBean v = gen.logicView(m.group(1));
            if (v == null || !FlutterGenerator.isTextInput(v)) return null;
            return FlutterGenerator.ident(v.id) + ".text" + (m.group(2) != null ? ".trim()" : "");
        }
        if (e.matches("\\d+[lL]?")) return e.replaceAll("[lL]$", "");
        if (e.matches("_\\w+")) return FlutterGenerator.ident(e.substring(1));
        if (e.matches("[A-Za-z]\\w*")) {
            if (locals.containsKey(e)) return locals.get(e);
            if (e.equals("null") || e.equals("true") || e.equals("false")) return e;
            return FlutterGenerator.ident(e);
        }
        if (e.startsWith("(") && matching(e, 0) == e.length() - 1) return expr(e.substring(1, e.length() - 1));
        return null;
    }

    private static String unescape(String s) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                sb.append(switch (n) {
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    default -> n;
                });
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** Index of the bracket closing the one at open, or -1. */
    private static int matching(String s, int open) {
        int depth = 0;
        boolean str = false;
        char q = 0;
        for (int i = open; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                if (c == '\\') i++;
                else if (c == q) str = false;
                continue;
            }
            if (c == '"' || c == '\'') {
                str = true;
                q = c;
            } else if (c == '(') {
                depth++;
            } else if (c == ')') {
                if (--depth == 0) return i;
            }
        }
        return -1;
    }

    /** Splits at a separator outside strings and brackets. */
    static List<String> split(String s, char sep) {
        List<String> out = new ArrayList<>();
        int depth = 0;
        boolean str = false;
        char q = 0;
        StringBuilder cur = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                cur.append(c);
                if (c == '\\' && i + 1 < s.length()) cur.append(s.charAt(++i));
                else if (c == q) str = false;
                continue;
            }
            if (c == '"' || c == '\'') {
                str = true;
                q = c;
            } else if (c == '(' || c == '[' || c == '{' || c == '<' && sep == ',') {
                depth++;
            } else if (c == ')' || c == ']' || c == '}' || c == '>' && sep == ',' && depth > 0) {
                depth--;
            } else if (c == sep && depth == 0) {
                out.add(cur.toString());
                cur.setLength(0);
                continue;
            }
            cur.append(c);
        }
        if (cur.toString().trim().length() > 0 || !out.isEmpty()) out.add(cur.toString());
        out.removeIf(x -> x.trim().isEmpty() && sep == ';');
        return out;
    }

    /** Removes // and block comments outside strings. */
    private static String stripComments(String s) {
        StringBuilder sb = new StringBuilder();
        boolean str = false;
        char q = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                sb.append(c);
                if (c == '\\' && i + 1 < s.length()) sb.append(s.charAt(++i));
                else if (c == q) str = false;
                continue;
            }
            if (c == '"' || c == '\'') {
                str = true;
                q = c;
                sb.append(c);
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '/') {
                while (i < s.length() && s.charAt(i) != '\n') i++;
                sb.append('\n');
            } else if (c == '/' && i + 1 < s.length() && s.charAt(i + 1) == '*') {
                int end = s.indexOf("*/", i + 2);
                i = end < 0 ? s.length() : end + 1;
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    /** The code has blocks ({ }) outside strings: if / loops / anonymous classes aren't converted. */
    private static boolean hasBlock(String s) {
        boolean str = false;
        char q = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                if (c == '\\') i++;
                else if (c == q) str = false;
                continue;
            }
            if (c == '"' || c == '\'') {
                str = true;
                q = c;
            } else if (c == '{' || c == '}') {
                return true;
            }
        }
        return false;
    }
}
