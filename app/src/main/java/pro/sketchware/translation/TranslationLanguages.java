package pro.sketchware.translation;

import android.content.Context;

import androidx.annotation.NonNull;

import java.util.Locale;

import pro.sketchware.R;

/**
 * Languages offered by the "Sketchware translation" screen (Google Translate codes).
 */
public final class TranslationLanguages {

    public static final String AUTO = "auto";

    public static final String[] CODES = {
            "en", "ar", "fr", "de", "es", "it", "pt", "ru", "tr", "fa", "ur", "hi", "bn", "id", "ms",
            "zh-CN", "zh-TW", "ja", "ko", "vi", "th", "tl", "nl", "pl", "uk", "ro", "hu", "cs", "sk",
            "bg", "sr", "hr", "el", "sv", "no", "da", "fi", "iw", "az", "uz", "kk", "ku", "ps", "sw",
            "am", "ha", "so", "ta", "te", "ml", "mr", "gu", "pa", "ne", "si", "my", "km", "ka", "hy"
    };

    private TranslationLanguages() {
    }

    /** Source languages: "auto" first, then {@link #CODES}. */
    @NonNull
    public static String[] sourceCodes() {
        String[] codes = new String[CODES.length + 1];
        codes[0] = AUTO;
        System.arraycopy(CODES, 0, codes, 1, CODES.length);
        return codes;
    }

    @NonNull
    public static String displayName(@NonNull Context context, @NonNull String code) {
        if (AUTO.equals(code)) return context.getString(R.string.translation_auto_detect);
        Locale locale = Locale.forLanguageTag("iw".equals(code) ? "he" : code);
        Locale display = context.getResources().getConfiguration().getLocales().get(0);
        String name = locale.getDisplayName(display);
        if (name.isEmpty() || name.equalsIgnoreCase(code)) return code;
        return Character.toUpperCase(name.charAt(0)) + name.substring(1) + " (" + code + ")";
    }

    /** Locale tag for a Google code, used for Android resources. */
    @NonNull
    public static String toLocaleTag(@NonNull String code) {
        return "iw".equals(code) ? "he" : code;
    }
}
