package pro.sketchware.projects.create;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.Nullable;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.util.HashMap;

import a.a.a.lC;
import a.a.a.wq;
import mod.jbk.util.LogUtil;
import pro.sketchware.ai.AiAssistant;
import pro.sketchware.ai.AiClient;
import pro.sketchware.ai.AiImageGenerator;

/**
 * The launcher icon of a project created with AI ("Create with AI"), made without asking:
 * <ol>
 *     <li>the image AI draws it from the description (when an image provider / key is set up),</li>
 *     <li>otherwise the chat AI picks an emoji and a color for it,</li>
 *     <li>otherwise the app name's first letters on a color.</li>
 * </ol>
 * Runs in the background; the project gets {@code custom_icon} like an icon made in the Icon Creator.
 */
public final class AutoAppIcon {

    private static final String TAG = "AutoAppIcon";
    private static final int SIZE = 512;
    private static final int[] FALLBACK_COLORS = {0xFF3F51B5, 0xFF009688, 0xFFE91E63, 0xFFFF9800, 0xFF673AB7,
            0xFF4CAF50, 0xFF2196F3, 0xFFF44336};

    private AutoAppIcon() {
    }

    /** {@code onDone} runs on the main thread with true when the icon was saved. */
    public static void createAsync(Context context, String scId, String appName, String idea,
                                   @Nullable java.util.function.Consumer<Boolean> onDone) {
        Context app = context.getApplicationContext();
        Handler main = new Handler(Looper.getMainLooper());
        new Thread(() -> {
            boolean ok = false;
            try {
                Bitmap icon = make(app, appName, idea);
                save(scId, icon);
                ok = true;
            } catch (Throwable e) {
                LogUtil.e(TAG, "Couldn't make the app icon", e);
            }
            boolean saved = ok;
            if (onDone != null) main.post(() -> onDone.accept(saved));
        }, "auto-app-icon").start();
    }

    static Bitmap make(Context context, String appName, String idea) {
        // 1. a drawn icon
        try {
            AiImageGenerator images = AiImageGenerator.get(context);
            if (images != null) {
                Bitmap drawn = images.generate(AiImageGenerator.iconPrompt(
                        "for an app called \"" + appName + "\": " + idea), SIZE);
                return IconMaker.square(drawn, SIZE);
            }
        } catch (Throwable e) {
            LogUtil.w(TAG, "Image AI failed, using an emoji icon: " + e.getMessage());
        }
        // 2. an emoji the chat AI picks
        try {
            AiClient client = AiAssistant.client(context);
            if (client != null) {
                String answer = AiClient.stripThinking(client.ask(
                        "You design Android launcher icons. Answer with only a JSON object, no other text.",
                        "Choose ONE emoji that best represents this app and a background color that suits it "
                                + "(not white, not black). Answer: {\"emoji\":\"…\",\"color\":\"#RRGGBB\"}\n"
                                + "App name: " + appName + "\nApp description: " + idea));
                int start = answer.indexOf('{'), end = answer.lastIndexOf('}');
                if (start >= 0 && end > start) {
                    JSONObject o = new JSONObject(answer.substring(start, end + 1));
                    String emoji = o.optString("emoji").trim();
                    int color = Color.parseColor(o.optString("color", "#3F51B5").trim());
                    if (!emoji.isEmpty() && emoji.codePointCount(0, emoji.length()) <= 4) {
                        return IconMaker.textIcon(emoji, color | 0xFF000000, SIZE);
                    }
                }
            }
        } catch (Throwable e) {
            LogUtil.w(TAG, "Chat AI failed, using a letter icon: " + e.getMessage());
        }
        // 3. letters
        int color = FALLBACK_COLORS[Math.abs(appName.hashCode()) % FALLBACK_COLORS.length];
        return IconMaker.textIcon(IconMaker.firstLetters(appName), color, SIZE);
    }

    /** Where the project settings page saves a custom icon: icon.png, mipmaps/ and the custom_icon flag. */
    static void save(String scId, Bitmap icon) throws Exception {
        File dir = new File(wq.e() + File.separator + scId);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        try (FileOutputStream out = new FileOutputStream(new File(dir, "icon.png"))) {
            icon.compress(Bitmap.CompressFormat.PNG, 100, out);
        }
        IconMaker.writeMipmapsTo(new File(dir, "mipmaps").getAbsolutePath(), icon);
        HashMap<String, Object> metadata = lC.b(scId);
        if (metadata == null) throw new Exception("project " + scId + " not found");
        metadata.put("custom_icon", true);
        metadata.put("isIconAdaptive", false);
        lC.b(scId, metadata);
    }
}
