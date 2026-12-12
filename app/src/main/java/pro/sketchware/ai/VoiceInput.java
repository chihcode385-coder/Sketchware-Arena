package pro.sketchware.ai;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.util.TypedValue;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena: talk to the AI instead of typing. A microphone at the start of a text field: Android's speech
 * recognition (the phone's language, Arabic too) writes what was said into the field.
 */
public final class VoiceInput {

    private static final int REQUEST_MIC = 0x5E11;

    private VoiceInput() {
    }

    /** Adds the microphone to {@code layout} (its start icon). */
    public static void attach(Activity activity, TextInputLayout layout) {
        layout.setStartIconDrawable(R.drawable.ic_mtrl_mic);
        layout.setStartIconContentDescription(activity.getString(R.string.ai_voice_input));
        layout.setStartIconOnClickListener(v -> {
            EditText edit = layout.getEditText();
            if (edit != null) listen(activity, edit);
        });
    }

    /** Listens once and inserts the text at the cursor of {@code edit}. */
    public static void listen(Activity activity, EditText edit) {
        if (ContextCompat.checkSelfPermission(activity, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity, new String[]{Manifest.permission.RECORD_AUDIO}, REQUEST_MIC);
            SketchwareUtil.toast(activity.getString(R.string.ai_voice_permission));
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            new MaterialAlertDialogBuilder(activity)
                    .setTitle(R.string.ai_voice_input)
                    .setMessage(R.string.ai_voice_unavailable)
                    .setPositiveButton(android.R.string.ok, null)
                    .show();
            return;
        }
        SpeechRecognizer recognizer = SpeechRecognizer.createSpeechRecognizer(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 24, activity.getResources().getDisplayMetrics());
        box.setPadding(pad, pad / 3, pad, 0);
        LinearProgressIndicator bar = new LinearProgressIndicator(activity);
        bar.setIndeterminate(true);
        box.addView(bar);
        TextView heard = new TextView(activity);
        heard.setText(R.string.ai_voice_speak_now);
        heard.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        heard.setPadding(0, pad / 2, 0, pad / 3);
        box.addView(heard);
        boolean[] done = {false};
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_voice_input)
                .setView(box)
                .setNegativeButton(android.R.string.cancel, (d, w) -> recognizer.cancel())
                .setPositiveButton(R.string.ai_voice_done, (d, w) -> recognizer.stopListening())
                .create();
        dialog.setOnDismissListener(d -> {
            if (!done[0]) {
                // results may still come after "Done": keep the recognizer until then
                heard.postDelayed(() -> {
                    if (!done[0]) {
                        done[0] = true;
                        recognizer.destroy();
                    }
                }, 4000);
            }
        });
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override
            public void onReadyForSpeech(Bundle params) {
            }

            @Override
            public void onBeginningOfSpeech() {
            }

            @Override
            public void onRmsChanged(float rmsdB) {
            }

            @Override
            public void onBufferReceived(byte[] buffer) {
            }

            @Override
            public void onEndOfSpeech() {
                bar.setIndeterminate(false);
            }

            @Override
            public void onError(int error) {
                if (done[0]) return;
                done[0] = true;
                recognizer.destroy();
                if (dialog.isShowing()) dialog.dismiss();
                if (error != SpeechRecognizer.ERROR_CLIENT) {
                    SketchwareUtil.toast(activity.getString(error == SpeechRecognizer.ERROR_NO_MATCH
                            || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT ? R.string.ai_voice_nothing : R.string.ai_voice_error, error));
                }
            }

            @Override
            public void onResults(Bundle results) {
                if (done[0]) return;
                done[0] = true;
                ArrayList<String> list = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                recognizer.destroy();
                if (dialog.isShowing()) dialog.dismiss();
                if (list == null || list.isEmpty()) return;
                insert(edit, list.get(0));
            }

            @Override
            public void onPartialResults(Bundle partialResults) {
                ArrayList<String> list = partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (list != null && !list.isEmpty() && !list.get(0).isEmpty()) heard.setText(list.get(0));
            }

            @Override
            public void onEvent(int eventType, Bundle params) {
            }
        });
        Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        intent.putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag());
        intent.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        intent.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        dialog.show();
        try {
            recognizer.startListening(intent);
        } catch (Exception e) {
            done[0] = true;
            recognizer.destroy();
            dialog.dismiss();
            SketchwareUtil.toast(String.valueOf(e.getMessage()));
        }
    }

    private static void insert(EditText edit, String text) {
        CharSequence current = edit.getText();
        int start = Math.max(0, edit.getSelectionStart());
        int end = Math.max(0, edit.getSelectionEnd());
        if (current == null) {
            edit.setText(text);
            return;
        }
        int a = Math.min(start, end), b = Math.max(start, end);
        String before = current.subSequence(0, Math.min(a, current.length())).toString();
        String piece = (before.isEmpty() || before.endsWith(" ") || before.endsWith("\n") ? "" : " ") + text;
        edit.getText().replace(Math.min(a, current.length()), Math.min(b, current.length()), piece);
        edit.setSelection(Math.min(edit.getText().length(), a + piece.length()));
    }
}
