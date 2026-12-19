package pro.sketchware.activities.github;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.text.Html;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;

import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.ai.AiCrash;
import pro.sketchware.deviceagent.AgentDevice;
import pro.sketchware.deviceagent.CloudAgentDevice;
import pro.sketchware.deviceagent.DeviceCommands;
import pro.sketchware.deviceagent.DeviceImages;
import pro.sketchware.deviceagent.UiTree;
import pro.sketchware.utility.SketchwareUtil;

/**
 * AI tester: the AI looks at the emulator screen (screenshot + window hierarchy), decides what to tap or type,
 * explores the app on its own and writes a bug report with screenshots (crashes are caught from the logcat).
 */
final class CloudAiExplorer {

    private static final String SYSTEM = "You are a meticulous QA tester exploring an Android app on an emulator. "
            + "Every turn you get a screenshot, the list of UI elements on the screen (index, class, text, bounds) and your previous actions. "
            + "Explore as many different screens and features as possible: tap buttons, menus, tabs, list items, fill forms with realistic "
            + "and with invalid input (empty, very long, emoji, negative numbers), rotate through flows, go back. Don't repeat the same action "
            + "on the same screen more than twice. Report anything that looks wrong: crashes, error messages, overlapping or cut-off text, "
            + "untranslated or placeholder text, buttons that do nothing, broken layouts, missing back navigation, wrong behavior.\n"
            + "Answer with ONE JSON object only, no prose:\n"
            + "{\"thought\":\"short reason\",\"action\":\"tap\",\"element\":3}\n"
            + "{\"thought\":\"…\",\"action\":\"tap_xy\",\"x\":540,\"y\":1200}\n"
            + "{\"thought\":\"…\",\"action\":\"long_press\",\"element\":3}\n"
            + "{\"thought\":\"…\",\"action\":\"type\",\"element\":5,\"text\":\"hello\"}  (taps the field, clears it and types; ASCII only)\n"
            + "{\"thought\":\"…\",\"action\":\"scroll\",\"direction\":\"down\"}  (up/down/left/right)\n"
            + "{\"thought\":\"…\",\"action\":\"back\"}\n"
            + "{\"thought\":\"…\",\"action\":\"bug\",\"severity\":\"high|medium|low\",\"title\":\"…\",\"details\":\"what is wrong and how to reproduce\"}  "
            + "(reports a problem visible on this screen, then continue next turn)\n"
            + "{\"thought\":\"…\",\"action\":\"done\",\"summary\":\"what you tested\"}  (only when everything reachable was explored)";

    private static final class Bug {
        final String severity;
        final String title;
        final String details;
        @Nullable
        final byte[] screenshot;

        Bug(String severity, String title, String details, @Nullable byte[] screenshot) {
            this.severity = severity;
            this.title = title;
            this.details = details;
            this.screenshot = screenshot;
        }
    }

    private final CloudDeviceTools.Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean stopped;
    private final List<Bug> bugs = new ArrayList<>();
    private final List<String> steps = new ArrayList<>();
    private String summary = "";
    private String lastCrash = "";
    private boolean noImages;

    CloudAiExplorer(CloudDeviceTools.Host host) {
        this.host = host;
    }

    private Activity activity() {
        return host.activity();
    }

    private String s(int id, Object... args) {
        return activity().getString(id, args);
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity().getResources().getDisplayMetrics());
    }

    void showStartDialog() {
        if (host.packageName().isEmpty()) {
            SketchwareUtil.toast(s(R.string.emu_tools_no_package));
            return;
        }
        if (host.target() == null || host.target().url == null) {
            SketchwareUtil.toast(s(R.string.cloud_emulator_not_ready));
            return;
        }
        AiAssistant.ensureConfigured(activity(), () -> {
            LinearLayout box = new LinearLayout(activity());
            box.setOrientation(LinearLayout.VERTICAL);
            box.setPadding(dp(20), dp(8), dp(20), 0);
            EditText goal = new EditText(activity());
            goal.setHint(R.string.emu_ai_goal_hint);
            goal.setMinLines(2);
            box.addView(goal);
            TextView label = new TextView(activity());
            label.setText(R.string.emu_ai_steps);
            label.setPadding(0, dp(12), 0, 0);
            box.addView(label);
            RadioGroup group = new RadioGroup(activity());
            group.setOrientation(LinearLayout.HORIZONTAL);
            int[] counts = {10, 25, 50};
            for (int i = 0; i < counts.length; i++) {
                RadioButton r = new RadioButton(activity());
                r.setId(1000 + i);
                r.setText(String.valueOf(counts[i]));
                group.addView(r);
            }
            group.check(1001);
            box.addView(group);
            new MaterialAlertDialogBuilder(activity())
                    .setTitle(R.string.emu_tools_ai_tester)
                    .setMessage(R.string.emu_ai_intro)
                    .setView(box)
                    .setPositiveButton(R.string.emu_ai_start, (d, w) -> {
                        int checked = group.getCheckedRadioButtonId() - 1000;
                        start(goal.getText().toString().trim(), counts[Math.max(0, Math.min(2, checked))]);
                    })
                    .setNegativeButton(R.string.common_word_cancel, null)
                    .show();
        });
    }

    private void start(String goal, int maxSteps) {
        AiClient client = AiAssistant.client(activity());
        CloudEmulator.Session session = host.target();
        if (client == null || session == null) return;
        LinearLayout box = new LinearLayout(activity());
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(24), dp(16), dp(24), dp(8));
        TextView status = new TextView(activity());
        status.setText(R.string.emu_ai_starting);
        box.addView(status);
        LinearProgressIndicator bar = new LinearProgressIndicator(activity());
        bar.setMax(maxSteps);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        box.addView(bar, lp);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_tools_ai_tester)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(R.string.emu_ai_stop, (d, w) -> {
                    stopped = true;
                    client.cancel();
                })
                .show();
        String pkg = host.packageName();
        new Thread(() -> {
            String error = null;
            try {
                run(client, new CloudAgentDevice(session, pkg), pkg, goal, maxSteps, (step, text) -> handler.post(() -> {
                    bar.setProgress(step);
                    status.setText(text);
                }));
            } catch (Exception e) {
                if (!stopped) error = e.getMessage() == null ? e.toString() : e.getMessage();
            }
            String finalError = error;
            handler.post(() -> {
                dialog.dismiss();
                if (!activity().isFinishing()) showReport(finalError);
            });
        }, "ai-explorer").start();
    }

    private interface Progress {
        void update(int step, String text);
    }

    private void run(AiClient client, AgentDevice device, String pkg, String goal, int maxSteps, Progress progress) throws Exception {
        device.clearCrashes();
        device.launch();
        Thread.sleep(2500);
        int[] size = device.screenSize();
        for (int step = 1; step <= maxSteps && !stopped; step++) {
            progress.update(step - 1, s(R.string.emu_ai_looking, step, maxSteps));
            UiTree tree = ensureForeground(device, pkg);
            byte[] png = noImages ? null : device.screenshot();
            StringBuilder prompt = new StringBuilder();
            prompt.append("App package: ").append(pkg).append("\nScreen size: ").append(size[0]).append('x').append(size[1]).append('\n');
            if (!goal.isEmpty()) prompt.append("Focus of this test (from the developer): ").append(goal).append('\n');
            prompt.append("Step ").append(step).append(" of ").append(maxSteps).append(".\nUI elements:\n");
            for (UiTree.Node e : tree.nodes) prompt.append(e.index).append(": ").append(e.label()).append('\n');
            if (tree.nodes.isEmpty()) prompt.append("(none found — use tap_xy, scroll or back)\n");
            prompt.append("\nPrevious actions (latest last):\n");
            for (int i = Math.max(0, steps.size() - 15); i < steps.size(); i++) prompt.append("- ").append(steps.get(i)).append('\n');
            if (!bugs.isEmpty()) {
                prompt.append("\nBugs already reported (don't report again):\n");
                for (Bug b : bugs) prompt.append("- ").append(b.title).append('\n');
            }
            progress.update(step - 1, s(R.string.emu_ai_thinking, step, maxSteps));
            String answer = ask(client, prompt.toString(), png);
            JSONObject action = parseAction(answer);
            if (action == null) {
                steps.add("(invalid answer, pressed back)");
                device.key("back");
                continue;
            }
            String kind = action.optString("action");
            String thought = action.optString("thought");
            progress.update(step, thought.isEmpty() ? kind : thought);
            if ("done".equals(kind)) {
                summary = action.optString("summary");
                break;
            }
            if ("bug".equals(kind)) {
                bugs.add(new Bug(action.optString("severity", "medium"), action.optString("title", "Bug"),
                        action.optString("details"), png));
                steps.add("reported bug: " + action.optString("title"));
                continue;
            }
            String done = perform(device, kind, action, tree, size);
            steps.add(done + (thought.isEmpty() ? "" : "  — " + thought));
            Thread.sleep(1500);
            checkCrash(device, pkg, done);
        }
        if (summary.isEmpty()) summary = s(R.string.emu_ai_summary_default, steps.size());
    }

    private String ask(AiClient client, String prompt, @Nullable byte[] png) throws Exception {
        List<AiClient.Message> messages = new ArrayList<>();
        if (!noImages && png != null) {
            messages.add(AiClient.Message.userWithImage(prompt, "image/jpeg", jpegBase64(png)));
            try {
                return client.chat(SYSTEM, messages);
            } catch (AiClient.AiException e) {
                String m = String.valueOf(e.getMessage()).toLowerCase(Locale.ROOT);
                if (!(m.contains("image") || m.contains("vision") || m.contains("multimodal") || m.contains("400"))) throw e;
                noImages = true;
            }
            messages.clear();
        }
        messages.add(AiClient.Message.user(prompt + "\n(No screenshot available, rely on the UI elements.)"));
        return client.chat(SYSTEM, messages);
    }

    private static String jpegBase64(byte[] png) {
        return DeviceImages.jpegBase64(png, 1100);
    }

    @Nullable
    static JSONObject parseAction(String answer) {
        if (answer == null) return null;
        String text = AiClient.stripThinking(answer);
        int start = text.indexOf('{');
        int end = text.lastIndexOf('}');
        if (start < 0 || end <= start) return null;
        try {
            return new JSONObject(text.substring(start, end + 1));
        } catch (Exception e) {
            // more than one object: take the first one
            int depth = 0;
            for (int i = start; i < text.length(); i++) {
                char c = text.charAt(i);
                if (c == '{') depth++;
                else if (c == '}' && --depth == 0) {
                    try {
                        return new JSONObject(text.substring(start, i + 1));
                    } catch (Exception ignored) {
                        return null;
                    }
                }
            }
            return null;
        }
    }

    private String perform(AgentDevice device, String kind, JSONObject action, UiTree tree, int[] size) throws Exception {
        int index = action.optInt("element", -1);
        UiTree.Node e = tree.get(index);
        switch (kind) {
            case "tap":
                if (e == null) return "tap on missing element " + index;
                device.tap(e.cx(), e.cy());
                return "tapped " + index + " " + e.label();
            case "long_press":
                if (e == null) return "long press on missing element " + index;
                device.longPress(e.cx(), e.cy());
                return "long pressed " + index + " " + e.label();
            case "tap_xy": {
                int x = action.optInt("x"), y = action.optInt("y");
                device.tap(x, y);
                return "tapped at " + x + "," + y;
            }
            case "type": {
                String text = action.optString("text");
                if (!device.canType(text)) text = text.replaceAll("[^\\x20-\\x7E]", "").replace("%", "");
                if (e != null) {
                    device.tap(e.cx(), e.cy());
                    Thread.sleep(400);
                }
                device.type(text, true);
                return "typed \"" + text + "\"" + (e == null ? "" : " into " + index + " " + e.label());
            }
            case "scroll": {
                String dir = action.optString("direction", "down");
                int w = size[0], h = size[1];
                switch (dir) {
                    case "up" -> device.swipe(w / 2, h * 3 / 10, w / 2, h * 7 / 10, 350);
                    case "left" -> device.swipe(w * 2 / 10, h / 2, w * 8 / 10, h / 2, 350);
                    case "right" -> device.swipe(w * 8 / 10, h / 2, w * 2 / 10, h / 2, 350);
                    default -> device.swipe(w / 2, h * 7 / 10, w / 2, h * 3 / 10, 350);
                }
                return "scrolled " + dir;
            }
            case "back":
                device.key("back");
                return "pressed back";
            default:
                device.key("back");
                return "unknown action \"" + kind + "\", pressed back";
        }
    }

    private void checkCrash(AgentDevice device, String pkg, String lastAction) throws Exception {
        String crash = device.crashes();
        if (crash.isEmpty() || crash.equals(lastCrash)) return;
        String fresh = crash.startsWith(lastCrash) ? crash.substring(lastCrash.length()).trim() : crash;
        lastCrash = crash;
        if (fresh.isEmpty()) return;
        byte[] png = null;
        try {
            png = device.screenshot();
        } catch (Exception ignored) {
        }
        String first = fresh.split("\n").length > 1 ? DeviceCommands.firstException(fresh) : fresh;
        bugs.add(new Bug("crash", "Crash: " + first, "After: " + lastAction + "\n\n" + fresh, png));
        steps.add("THE APP CRASHED (" + first + "), restarted it");
        device.launch();
        Thread.sleep(2500);
    }

    /** The screen, after bringing the app back if another app came to the front. */
    private UiTree ensureForeground(AgentDevice device, String pkg) throws Exception {
        UiTree tree = device.ui();
        if (DeviceCommands.isAllowed(tree.foregroundPackage, pkg)) return tree;
        steps.add("(the app left the foreground for " + tree.foregroundPackage + ", brought it back)");
        device.launch();
        Thread.sleep(2000);
        return device.ui();
    }

    // ------------------------------------------------------------------ report

    private void showReport(@Nullable String error) {
        StringBuilder text = new StringBuilder();
        if (error != null) text.append(s(R.string.emu_ai_error, error)).append("\n\n");
        text.append(summary).append("\n\n");
        if (bugs.isEmpty()) text.append(s(R.string.emu_ai_no_bugs));
        else {
            text.append(s(R.string.emu_ai_bugs_found, bugs.size())).append('\n');
            for (Bug b : bugs) text.append("\n• [").append(b.severity).append("] ").append(b.title);
        }
        Uri report = null;
        String name = "ai-test-" + new SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".html";
        try {
            report = CloudDeviceTools.saveMedia(activity(), html().getBytes(StandardCharsets.UTF_8), name, "text/html",
                    android.os.Environment.DIRECTORY_DOWNLOADS);
            text.append("\n\n").append(s(R.string.emu_ai_report_saved, name));
        } catch (Exception e) {
            text.append("\n\n").append(e.getMessage());
        }
        Uri finalReport = report;
        Bug crash = null;
        for (Bug b : bugs) {
            if ("crash".equals(b.severity)) {
                crash = b;
                break;
            }
        }
        Bug finalCrash = crash;
        MaterialAlertDialogBuilder builder = new MaterialAlertDialogBuilder(activity())
                .setTitle(R.string.emu_ai_report)
                .setMessage(text.toString())
                .setPositiveButton(R.string.common_word_close, null);
        if (finalReport != null) {
            builder.setNegativeButton(R.string.emu_ai_open_report, (d, w) -> {
                try {
                    activity().startActivity(new Intent(Intent.ACTION_VIEW).setDataAndType(finalReport, "text/html")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
                } catch (Exception e) {
                    activity().startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/html")
                            .putExtra(Intent.EXTRA_STREAM, finalReport).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), null));
                }
            });
        }
        if (finalCrash != null) {
            builder.setNeutralButton(R.string.logcat_analyze, (d, w) -> AiCrash.analyze(activity(), host.scId(), finalCrash.details));
        }
        builder.show();
    }

    private String html() {
        StringBuilder h = new StringBuilder("<!doctype html><html><head><meta charset='utf-8'><meta name='viewport' content='width=device-width'>"
                + "<title>AI test report</title><style>body{font-family:sans-serif;margin:16px;background:#fafafa;color:#222}"
                + ".bug{background:#fff;border-radius:10px;padding:12px;margin:12px 0;box-shadow:0 1px 3px #0003}"
                + ".sev{display:inline-block;padding:2px 8px;border-radius:8px;color:#fff;font-size:12px;margin-inline-end:6px}"
                + ".crash,.high{background:#d32f2f}.medium{background:#f57c00}.low{background:#757575}"
                + "img{max-width:280px;width:100%;border:1px solid #ccc;border-radius:8px;margin-top:8px}"
                + "pre{white-space:pre-wrap;font-size:11px;background:#f0f0f0;padding:8px;border-radius:6px}</style></head><body>");
        h.append("<h2>AI test report · ").append(Html.escapeHtml(host.packageName())).append("</h2>");
        h.append("<p>").append(Html.escapeHtml(summary)).append("</p>");
        h.append("<h3>Bugs (").append(bugs.size()).append(")</h3>");
        for (Bug b : bugs) {
            h.append("<div class='bug'><span class='sev ").append(Html.escapeHtml(b.severity)).append("'>").append(Html.escapeHtml(b.severity))
                    .append("</span><b>").append(Html.escapeHtml(b.title)).append("</b><pre>").append(Html.escapeHtml(b.details)).append("</pre>");
            if (b.screenshot != null) {
                h.append("<img src='data:image/jpeg;base64,").append(jpegBase64(b.screenshot)).append("'>");
            }
            h.append("</div>");
        }
        h.append("<h3>Steps</h3><ol>");
        for (String step : steps) h.append("<li>").append(Html.escapeHtml(step)).append("</li>");
        h.append("</ol></body></html>");
        return h.toString();
    }
}
