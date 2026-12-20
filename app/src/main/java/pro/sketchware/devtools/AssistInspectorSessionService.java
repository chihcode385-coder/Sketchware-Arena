package pro.sketchware.devtools;

import android.os.Bundle;
import android.service.voice.VoiceInteractionSession;
import android.service.voice.VoiceInteractionSessionService;

/** Sketchware Arena — creates the sessions of {@link AssistInspectorService}. */
public class AssistInspectorSessionService extends VoiceInteractionSessionService {
    @Override
    public VoiceInteractionSession onNewSession(Bundle args) {
        return new AssistInspectorSession(this);
    }
}
