package pro.sketchware.devtools;

import android.content.ComponentName;
import android.content.Context;
import android.os.Bundle;
import android.service.voice.VoiceInteractionService;
import android.service.voice.VoiceInteractionSession;

import androidx.annotation.Nullable;

/**
 * Sketchware Arena — Dev Tools → Layout Inspector for the whole phone. When Sketchware is the default digital
 * assistant, long-pressing Home (or the assistant gesture, or the floating bubble) in ANY app hands Sketchware the
 * view structure of the screen (Android's assist API) and a screenshot; {@link AssistInspectorSession} turns them
 * into a Layout Inspector snapshot.
 */
public class AssistInspectorService extends VoiceInteractionService {

    @Nullable
    private static volatile AssistInspectorService instance;

    @Override
    public void onReady() {
        super.onReady();
        instance = this;
    }

    @Override
    public void onShutdown() {
        instance = null;
        super.onShutdown();
    }

    /** Sketchware is the default assistant app. */
    public static boolean isActive(Context context) {
        try {
            return VoiceInteractionService.isActiveService(context, new ComponentName(context, AssistInspectorService.class));
        } catch (Throwable e) {
            return false;
        }
    }

    /** Inspects the screen now (the app on screen). False when Sketchware isn't the assistant (or not ready yet). */
    public static boolean inspect() {
        AssistInspectorService service = instance;
        if (service == null) return false;
        try {
            Bundle args = new Bundle();
            args.putBoolean(AssistInspectorSession.ARG_FROM_SKETCHWARE, true);
            service.showSession(args, VoiceInteractionSession.SHOW_WITH_ASSIST | VoiceInteractionSession.SHOW_WITH_SCREENSHOT);
            return true;
        } catch (Throwable e) {
            return false;
        }
    }
}
