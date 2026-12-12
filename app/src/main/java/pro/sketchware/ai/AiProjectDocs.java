package pro.sketchware.ai;

import android.app.Activity;

import com.besome.sketch.beans.ComponentBean;
import com.besome.sketch.beans.ProjectFileBean;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.Set;

import a.a.a.jC;
import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.utility.OptionsBottomSheet;
import pro.sketchware.utility.SketchwarePaths;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: texts about the project written by the AI from what the project contains (names, screens,
 * components): the Google Play description, a privacy policy and a README. Saved in the project's folder and
 * shown in a chat sheet for changes.
 */
public final class AiProjectDocs {

    private AiProjectDocs() {
    }

    public static void show(Activity activity, String scId) {
        new OptionsBottomSheet(activity)
                .setTitle(activity.getString(R.string.ai_docs_title))
                .setSubtitle(activity.getString(R.string.ai_docs_subtitle))
                .addOption(R.drawable.ic_mtrl_article, activity.getString(R.string.ai_docs_play),
                        activity.getString(R.string.ai_docs_play_desc), () -> write(activity, scId, Kind.PLAY))
                .addOption(R.drawable.ic_mtrl_key, activity.getString(R.string.ai_docs_privacy),
                        activity.getString(R.string.ai_docs_privacy_desc), () -> write(activity, scId, Kind.PRIVACY))
                .addOption(R.drawable.ic_mtrl_code, activity.getString(R.string.ai_docs_readme),
                        activity.getString(R.string.ai_docs_readme_desc), () -> write(activity, scId, Kind.README))
                .show();
    }

    private enum Kind {PLAY, PRIVACY, README}

    private static void write(Activity activity, String scId, Kind kind) {
        String info = projectInfo(scId);
        String lang = AiAssistant.userLanguage();
        String system = switch (kind) {
            case PLAY -> "You write Google Play store listings. From the app details, write: an app title (max 30 chars), "
                    + "a short description (max 80 chars) and a full description (max 4000 chars, short paragraphs and a "
                    + "few bullet points of features, no false claims, no keyword stuffing, no emojis spam). Write it in "
                    + lang + ", then the same in English if " + lang + " isn't English. Use the app name as given.";
            case PRIVACY -> "You write privacy policies for small Android apps. From the app details (its components tell "
                    + "what data it may touch: Firebase, location, camera, files, ads, network…), write a clear privacy "
                    + "policy in Markdown that matches Google Play requirements: data collected and why, third-party "
                    + "services (only the ones the components show), storage and security, children, changes, contact "
                    + "(leave [your email] as a placeholder) and an effective date placeholder. Don't invent data uses. "
                    + "Write it in English" + (lang.equals("English") ? "" : ", then a translation in " + lang) + ".";
            case README -> "You write README.md files for GitHub. From the app details write a README in Markdown: title, "
                    + "one-line summary, features, screens, how it is built (Sketchware Pro), how to build (open the project "
                    + "in Sketchware Pro and run, or the exported Gradle project), permissions/services used, license "
                    + "placeholder. Write it in English.";
        };
        String fileName = switch (kind) {
            case PLAY -> "play_listing.md";
            case PRIVACY -> "privacy_policy.md";
            case README -> "README.md";
        };
        String heading = activity.getString(switch (kind) {
            case PLAY -> R.string.ai_docs_play;
            case PRIVACY -> R.string.ai_docs_privacy;
            case README -> R.string.ai_docs_readme;
        });
        AiAssistant.chat(activity, heading, system, AiClient.Message.user("App details:\n" + info),
                activity.getString(R.string.ai_docs_save), transcript -> {
                    File dir = new File(SketchwarePaths.getRoot(), "data/" + scId + "/docs");
                    File out = new File(dir, fileName);
                    try {
                        //noinspection ResultOfMethodCallIgnored
                        dir.mkdirs();
                        Files.write(out.toPath(), transcript.getBytes(StandardCharsets.UTF_8));
                        SketchwareUtil.toast(activity.getString(R.string.ai_docs_saved, out.getAbsolutePath()));
                    } catch (Exception e) {
                        SketchwareUtil.toastError(String.valueOf(e.getMessage()));
                    }
                });
    }

    /** What the AI needs to know about the project. */
    static String projectInfo(String scId) {
        StringBuilder sb = new StringBuilder();
        try {
            HashMap<String, Object> meta = lC.b(scId);
            if (meta != null) {
                sb.append("- App name: ").append(meta.get("my_app_name")).append('\n');
                sb.append("- Project name: ").append(meta.get("my_ws_name")).append('\n');
                sb.append("- Package: ").append(meta.get("my_sc_pkg_name")).append('\n');
                sb.append("- Version: ").append(meta.get("sc_ver_name")).append('\n');
            }
        } catch (Throwable ignored) {
        }
        Set<String> components = new LinkedHashSet<>();
        try {
            ArrayList<ProjectFileBean> files = jC.b(scId).b();
            if (files != null) {
                sb.append("- Screens:");
                for (ProjectFileBean f : files) {
                    sb.append(' ').append(f.getActivityName());
                    try {
                        ArrayList<ComponentBean> list = jC.a(scId).e(f.getJavaName());
                        if (list != null) for (ComponentBean c : list) components.add(ComponentBean.getComponentTypeName(c.type));
                    } catch (Throwable ignored) {
                    }
                }
                sb.append('\n');
            }
        } catch (Throwable ignored) {
        }
        if (!components.isEmpty()) sb.append("- Components used: ").append(String.join(", ", components)).append('\n');
        String rules = AiRules.read(scId);
        if (!rules.trim().isEmpty()) sb.append("- Notes from the developer:\n").append(rules.trim()).append('\n');
        if (sb.length() == 0) sb.append("(no details)");
        return sb.toString();
    }
}
