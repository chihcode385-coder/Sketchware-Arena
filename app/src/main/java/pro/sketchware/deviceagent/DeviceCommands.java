package pro.sketchware.deviceagent;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The {@code sk-device} command of the AI Agent: the AI controls the test device with short commands
 * ({@code sk-device tap 3}) and every action answers with the new screen and any new crash. Pure Java over
 * {@link AgentDevice} (tested on the JVM with a fake device).
 * <p>
 * Only the app under test may be controlled: when another app is on screen the actions are refused (the AI can still
 * press back or restart the app).
 */
public final class DeviceCommands {

    public static final String COMMAND = "sk-device";
    private static final String SEP_AND = "\0&&";
    private static final String SEP_SEMI = "\0;";

    public static final class Output {
        public final String text;
        public final int exitCode;
        /** A screenshot (PNG/JPEG) for the AI, or null. */
        public final byte[] image;

        Output(String text, int exitCode, byte[] image) {
            this.text = text;
            this.exitCode = exitCode;
            this.image = image;
        }
    }

    private static final class Failure extends Exception {
        final int code;

        Failure(int code, String message) {
            super(message);
            this.code = code;
        }
    }

    private final AgentDevice device;
    private final Supplier<File> apk;
    private UiTree lastTree;
    private long lastTreeAt;
    private String knownCrash;
    /** Milliseconds to wait after an action before reading the screen. */
    long settleMs = 1200;

    /** @param apk the APK {@code install} installs (the project's latest build), may return null */
    public DeviceCommands(AgentDevice device, Supplier<File> apk) {
        this.device = device;
        this.apk = apk;
    }

    public AgentDevice device() {
        return device;
    }

    /** The instructions for the AI. */
    public static String help(String deviceLabel, String packageName) {
        return "TEST DEVICE: " + deviceLabel + " is running the app " + packageName + ". You can use it like a person with the "
                + COMMAND + " command, to check that the app works, reproduce a bug or verify a fix:\n"
                + "  sk-device ui                  the elements on screen: index: type #id \"text\" flags [bounds]\n"
                + "  sk-device screenshot          see the screen as an image (layout, colors, images, custom-drawn views)\n"
                + "  sk-device tap 3               tap element 3 of the latest list (or: sk-device tap 540 1200)\n"
                + "  sk-device longpress 3\n"
                + "  sk-device type 5 \"hello\"      tap field 5, clear it and type; without an index it types into the focused field\n"
                + "  sk-device scroll down         up / down / left / right; add an index to scroll inside that element\n"
                + "  sk-device swipe x1 y1 x2 y2 [ms]\n"
                + "  sk-device key back            back / enter / tab / delete\n"
                + "  sk-device wait 2              seconds (max 30), e.g. while something loads\n"
                + "  sk-device launch              restart the app\n"
                + "  sk-device install             install the project's latest built APK and start it\n"
                + "  sk-device crash               the app's crash log since it was started\n"
                + "  sk-device logcat [lines]      the app's recent log (default 80)\n"
                + "Every action answers with the new element list and any new crash, so `ui` is rarely needed after it. Element "
                + "numbers always refer to the latest list. Only " + packageName + " can be controlled: when another app is on "
                + "screen use `key back` or `launch`. Put only sk-device lines in a ```bash block (several are fine, one per line): "
                + "the app runs them itself and screenshots reach you as images.\n";
    }

    // ------------------------------------------------------------------ parsing

    /**
     * The commands of a shell script that only runs {@code sk-device} (lines, {@code &&} / {@code ;} chains, comments),
     * or null when it runs anything else.
     */
    public static List<List<String>> parseScript(String script) {
        List<List<String>> commands = new ArrayList<>();
        for (String raw : script.split("\n")) {
            String line = raw.trim();
            if (line.isEmpty() || line.startsWith("#")) continue;
            List<String> words = words(line);
            if (words == null) return null;
            List<String> current = new ArrayList<>();
            for (String w : words) {
                if (w.equals(SEP_AND) || w.equals(SEP_SEMI)) {
                    if (!add(commands, current)) return null;
                    current = new ArrayList<>();
                } else {
                    current.add(w);
                }
            }
            if (!add(commands, current)) return null;
        }
        return commands.isEmpty() ? null : commands;
    }

    private static boolean add(List<List<String>> commands, List<String> words) {
        if (words.isEmpty()) return true;
        String first = words.get(0);
        if (!first.equals(COMMAND) && !first.endsWith("/" + COMMAND)) return false;
        commands.add(new ArrayList<>(words.subList(1, words.size())));
        return true;
    }

    /** Shell words (quotes, backslashes); {@code &&} and {@code ;} become separator tokens; null for pipes and the like. */
    static List<String> words(String line) {
        List<String> out = new ArrayList<>();
        StringBuilder w = new StringBuilder();
        boolean inWord = false;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == '\'') {
                int end = line.indexOf('\'', i + 1);
                if (end < 0) return null;
                w.append(line, i + 1, end);
                i = end;
                inWord = true;
            } else if (c == '"') {
                int j = i + 1;
                for (; j < line.length() && line.charAt(j) != '"'; j++) {
                    char d = line.charAt(j);
                    if (d == '\\' && j + 1 < line.length() && "\"\\$`".indexOf(line.charAt(j + 1)) >= 0) {
                        w.append(line.charAt(++j));
                    } else if (d == '$' || d == '`') {
                        return null; // expansions: let the shell run it
                    } else {
                        w.append(d);
                    }
                }
                if (j >= line.length()) return null;
                i = j;
                inWord = true;
            } else if (c == '\\' && i + 1 < line.length()) {
                w.append(line.charAt(++i));
                inWord = true;
            } else if (c == ' ' || c == '\t') {
                if (inWord) out.add(w.toString());
                w.setLength(0);
                inWord = false;
            } else if (c == ';' || (c == '&' && i + 1 < line.length() && line.charAt(i + 1) == '&')) {
                if (inWord) out.add(w.toString());
                w.setLength(0);
                inWord = false;
                out.add(c == ';' ? SEP_SEMI : SEP_AND);
                if (c == '&') i++;
            } else if (c == '#' && !inWord) {
                break;
            } else if ("|&<>$`(){}*?".indexOf(c) >= 0) {
                return null;
            } else {
                w.append(c);
                inWord = true;
            }
        }
        if (inWord) out.add(w.toString());
        return out;
    }

    // ------------------------------------------------------------------ running

    /** Runs the commands one after the other (stops at the first failure); the last screenshot is returned. */
    public synchronized Output runAll(List<List<String>> commands) {
        StringBuilder text = new StringBuilder();
        byte[] image = null;
        int code = 0;
        for (List<String> args : commands) {
            Output o = run(args);
            if (commands.size() > 1) text.append("$ sk-device ").append(String.join(" ", args)).append('\n');
            text.append(o.text);
            if (!o.text.endsWith("\n")) text.append('\n');
            if (o.image != null) image = o.image;
            code = o.exitCode;
            if (code != 0) break;
        }
        return new Output(text.toString(), code, image);
    }

    public synchronized Output run(List<String> args) {
        try {
            return execute(args);
        } catch (Failure f) {
            return new Output(f.getMessage() + "\n", f.code, null);
        } catch (IOException e) {
            return new Output("sk-device: " + device.label() + ": " + (e.getMessage() == null ? e.toString() : e.getMessage()) + "\n", 1, null);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Output("sk-device: stopped\n", 130, null);
        }
    }

    /** A command that used the device ran (not just help / status): the app is closed at the end of the task. */
    private volatile boolean used;

    public boolean wasUsed() {
        return used;
    }

    private Output execute(List<String> args) throws Failure, IOException, InterruptedException {
        String cmd = args.isEmpty() ? "help" : args.get(0).toLowerCase(Locale.ROOT);
        if (!cmd.equals("help") && !cmd.equals("-h") && !cmd.equals("--help") && !cmd.equals("status")) used = true;
        List<String> a = args.isEmpty() ? new ArrayList<>() : args.subList(1, args.size());
        switch (cmd) {
            case "help", "-h", "--help" -> {
                return ok(help(device.label(), device.packageName()));
            }
            case "status" -> {
                UiTree tree = refresh();
                return ok("Device: " + device.label() + "\nApp under test: " + device.packageName() + "\nOn screen: "
                        + (tree.foregroundPackage.isEmpty() ? "?" : tree.foregroundPackage) + "\n");
            }
            case "ui", "screen", "elements" -> {
                return ok(refresh().format() + crashNote());
            }
            case "screenshot", "shot" -> {
                byte[] png = device.screenshot();
                if (png == null) throw new Failure(1, "sk-device: this device can't take screenshots: use `sk-device ui`");
                int[] size = device.screenSize();
                return new Output("Screenshot of the screen (" + size[0] + "x" + size[1] + " px) attached.\n", 0, png);
            }
            case "tap", "click", "longpress", "long-press", "long_press" -> {
                boolean longPress = !cmd.equals("tap") && !cmd.equals("click");
                int[] point;
                String what;
                if (a.size() >= 2 && isInt(a.get(0)) && isInt(a.get(1))) {
                    point = new int[]{Integer.parseInt(a.get(0)), Integer.parseInt(a.get(1))};
                    what = "at " + point[0] + "," + point[1];
                } else {
                    UiTree.Node n = element(a, 0);
                    point = new int[]{n.cx(), n.cy()};
                    what = n.index + " " + n.label();
                }
                guard();
                if (longPress) device.longPress(point[0], point[1]);
                else device.tap(point[0], point[1]);
                return after((longPress ? "Long-pressed " : "Tapped ") + what);
            }
            case "type", "input" -> {
                if (a.isEmpty()) throw new Failure(2, "usage: sk-device type [index] \"text\"");
                UiTree.Node field = null;
                List<String> rest = a;
                if (a.size() >= 2 && isInt(a.get(0))) {
                    field = element(a, 0);
                    rest = a.subList(1, a.size());
                }
                String text = String.join(" ", rest);
                if (!device.canType(text)) {
                    throw new Failure(2, "sk-device: " + device.label() + " can only type plain ASCII letters, digits and "
                            + "symbols (no %): use other text");
                }
                guard();
                if (field != null) {
                    device.tap(field.cx(), field.cy());
                    Thread.sleep(400);
                }
                device.type(text, field != null);
                return after("Typed \"" + text + "\"" + (field == null ? "" : " into " + field.index + " " + field.label()));
            }
            case "scroll" -> {
                String dir = a.isEmpty() ? "down" : a.get(0).toLowerCase(Locale.ROOT);
                int[] size = device.screenSize();
                int left = 0, top = 0, right = size[0], bottom = size[1];
                if (a.size() >= 2) {
                    UiTree.Node n = element(a, 1);
                    left = n.x1;
                    top = n.y1;
                    right = n.x2;
                    bottom = n.y2;
                }
                int cx = (left + right) / 2, cy = (top + bottom) / 2, w = right - left, h = bottom - top;
                guard();
                switch (dir) {
                    case "up" -> device.swipe(cx, top + h * 3 / 10, cx, top + h * 7 / 10, 350);
                    case "left" -> device.swipe(left + w * 2 / 10, cy, left + w * 8 / 10, cy, 350);
                    case "right" -> device.swipe(left + w * 8 / 10, cy, left + w * 2 / 10, cy, 350);
                    case "down" -> device.swipe(cx, top + h * 7 / 10, cx, top + h * 3 / 10, 350);
                    default -> throw new Failure(2, "usage: sk-device scroll up|down|left|right [index]");
                }
                return after("Scrolled " + dir);
            }
            case "swipe" -> {
                if (a.size() < 4 || !isInt(a.get(0)) || !isInt(a.get(1)) || !isInt(a.get(2)) || !isInt(a.get(3))) {
                    throw new Failure(2, "usage: sk-device swipe x1 y1 x2 y2 [ms]");
                }
                int ms = a.size() >= 5 && isInt(a.get(4)) ? Integer.parseInt(a.get(4)) : 300;
                guard();
                device.swipe(Integer.parseInt(a.get(0)), Integer.parseInt(a.get(1)), Integer.parseInt(a.get(2)),
                        Integer.parseInt(a.get(3)), Math.min(5000, ms));
                return after("Swiped");
            }
            case "back" -> {
                device.key("back");
                return after("Pressed back");
            }
            case "key", "press" -> {
                String key = a.isEmpty() ? "" : a.get(0).toLowerCase(Locale.ROOT);
                if (key.equals("backspace") || key.equals("del")) key = "delete";
                if (!Arrays.asList("back", "enter", "tab", "delete").contains(key)) {
                    throw new Failure(2, "usage: sk-device key back|enter|tab|delete");
                }
                if (!key.equals("back")) guard();
                device.key(key);
                return after("Pressed " + key);
            }
            case "wait", "sleep" -> {
                double s = a.isEmpty() ? 1 : parseDouble(a.get(0), 1);
                Thread.sleep((long) (Math.max(0, Math.min(30, s)) * 1000));
                return ok(refresh().format() + crashNote());
            }
            case "launch", "restart", "start", "open" -> {
                device.clearCrashes();
                knownCrash = "";
                device.launch();
                Thread.sleep(2500);
                return after("Restarted " + device.packageName(), 0);
            }
            case "install" -> {
                File file = apk.get();
                if (file == null || !file.isFile()) {
                    throw new Failure(1, "sk-device: the project has no built APK yet: build it first");
                }
                device.clearCrashes();
                knownCrash = "";
                String result = device.install(file);
                Thread.sleep(2500);
                return after("Installed " + file.getName() + " (" + result + ") and started it", 0);
            }
            case "crash", "crashes" -> {
                String crash = device.crashes();
                knownCrash = crash;
                return ok(crash.isEmpty() ? "No crash of " + device.packageName() + " since it was started.\n" : shorten(crash, 6000) + "\n");
            }
            case "logcat", "log" -> {
                int lines = !a.isEmpty() && isInt(a.get(0)) ? Math.max(1, Math.min(400, Integer.parseInt(a.get(0)))) : 80;
                String log = device.logcat(lines);
                return ok(log.trim().isEmpty() ? "(no log lines of " + device.packageName() + ")\n" : shorten(log, 9000));
            }
            default -> throw new Failure(2, "sk-device: unknown command \"" + cmd + "\". Run `sk-device help`.");
        }
    }

    private static Output ok(String text) {
        return new Output(text, 0, null);
    }

    private Output after(String done) throws IOException, InterruptedException {
        return after(done, settleMs);
    }

    /** After an action: the new screen, whether it changed, and any new crash. */
    private Output after(String done, long settle) throws IOException, InterruptedException {
        String before = lastTree == null ? null : lastTree.signature();
        if (settle > 0) Thread.sleep(settle);
        String crash = newCrash();
        UiTree tree = refresh();
        StringBuilder sb = new StringBuilder("OK: ").append(done).append('\n');
        if (before != null && before.equals(tree.signature()) && !done.startsWith("Restarted") && !done.startsWith("Installed")) {
            sb.append("(the screen didn't change)\n");
        }
        if (!crash.isEmpty()) {
            sb.append("\nTHE APP CRASHED:\n").append(shorten(crash, 5000)).append("\n\n");
        }
        if (!tree.foregroundPackage.isEmpty() && !allowed(tree.foregroundPackage)) {
            sb.append("NOTE: ").append(tree.foregroundPackage).append(" is on screen now, not ").append(device.packageName())
                    .append(": use `sk-device key back` or `sk-device launch`.\n");
        }
        sb.append(tree.format());
        return new Output(sb.toString(), 0, null);
    }

    private UiTree refresh() throws IOException {
        lastTree = device.ui();
        lastTreeAt = System.currentTimeMillis();
        return lastTree;
    }

    private UiTree.Node element(List<String> a, int position) throws Failure {
        if (a.size() <= position || !isInt(a.get(position))) throw new Failure(2, "sk-device: give an element number (from `sk-device ui`)");
        if (lastTree == null) throw new Failure(2, "sk-device: run `sk-device ui` first to get the element numbers");
        int index = Integer.parseInt(a.get(position));
        UiTree.Node n = lastTree.get(index);
        if (n == null) {
            throw new Failure(2, "sk-device: there is no element " + index + " (the latest list has " + lastTree.nodes.size()
                    + "): run `sk-device ui` again");
        }
        return n;
    }

    /** Refuses to act on another app than the one under test. */
    private void guard() throws Failure, IOException {
        UiTree tree = lastTree;
        if (tree == null || System.currentTimeMillis() - lastTreeAt > 8_000) tree = refresh();
        String pkg = tree.foregroundPackage;
        if (!pkg.isEmpty() && !allowed(pkg)) {
            throw new Failure(3, "sk-device: refused: " + pkg + " is on screen, and only " + device.packageName() + " may be "
                    + "controlled. Use `sk-device key back` or `sk-device launch`.");
        }
    }

    boolean allowed(String pkg) {
        return isAllowed(pkg, device.packageName());
    }

    /** The app, and the system dialogs it opens (permissions, chooser, "app isn't responding"…). */
    public static boolean isAllowed(String pkg, String appPackage) {
        return pkg.isEmpty() || pkg.equals(appPackage) || pkg.equals("android") || pkg.endsWith(".permissioncontroller")
                || pkg.endsWith(".packageinstaller") || pkg.contains("inputmethod") || pkg.endsWith(".documentsui")
                || pkg.equals("com.android.intentresolver");
    }

    private String crashNote() throws IOException {
        String crash = newCrash();
        return crash.isEmpty() ? "" : "\nTHE APP CRASHED:\n" + shorten(crash, 5000) + "\n";
    }

    /** Crash lines that weren't reported yet. */
    private String newCrash() throws IOException {
        String crash = device.crashes();
        if (knownCrash == null) {
            // the first call only remembers what was already there
            knownCrash = crash;
            return "";
        }
        if (crash.isEmpty() || crash.equals(knownCrash)) {
            if (crash.isEmpty()) knownCrash = "";
            return "";
        }
        String fresh = !knownCrash.isEmpty() && crash.startsWith(knownCrash) ? crash.substring(knownCrash.length()).trim() : crash;
        knownCrash = crash;
        return fresh;
    }

    private static final Pattern EXCEPTION = Pattern.compile("([a-zA-Z0-9_.$]+(?:Exception|Error)\\b[^\\n]*)");

    /** The first exception line, for a title. */
    public static String firstException(String log) {
        Matcher m = EXCEPTION.matcher(log);
        return m.find() ? UiTree.cut(m.group(1), 140) : "FATAL EXCEPTION";
    }

    static String shorten(String s, int max) {
        if (s.length() <= max) return s;
        return s.substring(0, max * 2 / 3) + "\n…\n" + s.substring(s.length() - max / 3);
    }

    private static boolean isInt(String s) {
        if (s == null || s.isEmpty() || s.length() > 6) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (!(Character.isDigit(c) || (i == 0 && c == '-' && s.length() > 1))) return false;
        }
        return true;
    }

    private static double parseDouble(String s, double fallback) {
        try {
            return Double.parseDouble(s);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
