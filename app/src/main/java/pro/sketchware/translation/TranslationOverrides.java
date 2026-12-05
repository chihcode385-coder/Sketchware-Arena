package pro.sketchware.translation;

import android.app.Activity;
import android.app.Application;
import android.content.ComponentCallbacks;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.os.Bundle;
import android.util.Log;
import android.util.SparseArray;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.Toolbar;

import com.google.android.material.appbar.CollapsingToolbarLayout;
import com.google.android.material.tabs.TabLayout;
import com.google.android.material.textfield.TextInputLayout;

import java.io.File;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

import pro.sketchware.utility.SketchwarePaths;

/**
 * Runtime engine for the "Sketchware translation" feature.
 * <p>
 * The user's translation is a complete strings.xml stored in the Sketchware folder. When it exists, every
 * app string is replaced by its translated value:
 * <ul>
 *     <li>{@code getString()/getText()} calls go through {@link TranslatedResources} (contexts are wrapped
 *     with {@link TranslatedContext});</li>
 *     <li>text coming from layout XML is replaced right after inflation by {@link TranslatingLayoutInflater};</li>
 *     <li>activity titles are replaced when activities start.</li>
 * </ul>
 * Nothing is wrapped or hooked while no translation is installed.
 */
public final class TranslationOverrides {

    private static final String TAG = "TranslationOverrides";
    private static final String MISS = new String("<miss>");

    private static volatile boolean active;
    private static volatile Map<String, String> overrides = Collections.emptyMap();
    private static final SparseArray<String> idCache = new SparseArray<>();
    private static final Map<String, Map<String, String>> reverseByLocale = new HashMap<>();
    private static final Set<TranslatedResources> liveResources = Collections.newSetFromMap(new WeakHashMap<>());
    private static String packageName = "pro.sketchware";

    private TranslationOverrides() {
    }

    /**
     * @return the translation file: {@code <Sketchware folder>/localization/strings.xml}
     */
    @NonNull
    public static File getTranslationFile() {
        return new File(SketchwarePaths.resolve("localization/strings.xml"));
    }

    public static boolean isActive() {
        return active;
    }

    /**
     * Loads the installed translation, if any. Call from {@code Application#onCreate}.
     */
    public static void init(@NonNull Application app) {
        packageName = app.getPackageName();
        File file = getTranslationFile();
        if (!file.isFile()) return;
        try {
            StringsXml.Content content = StringsXml.read(file);
            if (content.strings.isEmpty()) return;
            overrides = content.strings;
            active = true;
        } catch (Throwable t) {
            Log.e(TAG, "Couldn't load the translation " + file, t);
            return;
        }

        app.registerComponentCallbacks(new ComponentCallbacks() {
            @Override
            public void onConfigurationChanged(@NonNull Configuration newConfig) {
                syncAllResources();
            }

            @Override
            public void onLowMemory() {
            }
        });
        app.registerActivityLifecycleCallbacks(new Application.ActivityLifecycleCallbacks() {
            @Override
            public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
            }

            @Override
            public void onActivityStarted(@NonNull Activity activity) {
                try {
                    Map<String, String> reverse = reverseMap(activity);
                    CharSequence title = activity.getTitle();
                    if (title != null) {
                        String translated = reverse.get(title.toString());
                        if (translated != null) activity.setTitle(translated);
                    }
                    View decor = activity.getWindow() == null ? null : activity.getWindow().peekDecorView();
                    if (decor != null) translateTree(decor, reverse);
                } catch (Throwable t) {
                    Log.w(TAG, "Couldn't translate " + activity, t);
                }
            }

            @Override
            public void onActivityResumed(@NonNull Activity activity) {
            }

            @Override
            public void onActivityPaused(@NonNull Activity activity) {
            }

            @Override
            public void onActivityStopped(@NonNull Activity activity) {
            }

            @Override
            public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
            }

            @Override
            public void onActivityDestroyed(@NonNull Activity activity) {
            }
        });
    }

    /**
     * Wraps a context so that its resources and layout inflater apply the translation.
     */
    @NonNull
    public static Context wrap(@NonNull Context base) {
        if (!active || base instanceof TranslatedContext) return base;
        return new TranslatedContext(base);
    }

    /**
     * Wraps the application base context. The translation isn't loaded yet at that point, the wrapper
     * starts applying it once {@link #init(Application)} ran.
     */
    @NonNull
    public static Context wrapApplication(@NonNull Context base) {
        return base instanceof TranslatedContext ? base : new TranslatedContext(base);
    }

    /**
     * @return the untranslated resources behind {@code res}
     */
    @NonNull
    public static Resources raw(@NonNull Resources res) {
        return res instanceof TranslatedResources translated ? translated.getBase() : res;
    }

    // ------------------------------------------------------------------ lookups

    /**
     * @return the translated value of a string resource id, or null if it isn't translated
     */
    @Nullable
    static String lookup(@NonNull Resources raw, int id) {
        if (!active || (id >>> 24) != 0x7f) return null;
        synchronized (idCache) {
            int index = idCache.indexOfKey(id);
            if (index >= 0) {
                String cached = idCache.valueAt(index);
                //noinspection StringEquality
                return cached == MISS ? null : cached;
            }
        }
        String value = null;
        try {
            if ("string".equals(raw.getResourceTypeName(id))) {
                value = overrides.get(raw.getResourceEntryName(id));
            }
        } catch (Resources.NotFoundException ignored) {
        }
        synchronized (idCache) {
            idCache.put(id, value == null ? MISS : value);
        }
        return value;
    }

    /**
     * original text (in the current configuration) -> translated text, used for inflated views.
     */
    @NonNull
    static Map<String, String> reverseMap(@NonNull Context context) {
        if (!active) return Collections.emptyMap();
        Resources raw = raw(context.getResources());
        String localeKey = raw.getConfiguration().getLocales().toLanguageTags();
        synchronized (reverseByLocale) {
            Map<String, String> cached = reverseByLocale.get(localeKey);
            if (cached != null) return cached;
            Map<String, String> reverse = new HashMap<>(overrides.size() * 2);
            for (Map.Entry<String, String> entry : overrides.entrySet()) {
                int id = raw.getIdentifier(entry.getKey(), "string", packageName);
                if (id == 0) continue;
                try {
                    String original = raw.getText(id).toString();
                    String translated = entry.getValue();
                    if (!original.isEmpty() && !original.equals(translated) && !reverse.containsKey(original)) {
                        reverse.put(original, translated);
                    }
                } catch (Resources.NotFoundException ignored) {
                }
            }
            reverseByLocale.put(localeKey, reverse);
            return reverse;
        }
    }

    // ------------------------------------------------------------------ views

    static void translateInflated(@NonNull Context context, @Nullable View view) {
        if (!active || view == null) return;
        try {
            translateTree(view, reverseMap(context));
        } catch (Throwable t) {
            Log.w(TAG, "Couldn't translate inflated view", t);
        }
    }

    static void translateTree(@NonNull View view, @NonNull Map<String, String> reverse) {
        if (reverse.isEmpty()) return;
        if (view instanceof TextView textView) {
            if (!(view instanceof EditText)) {
                String text = translate(reverse, textView.getText());
                if (text != null) textView.setText(text);
            }
            String hint = translate(reverse, textView.getHint());
            if (hint != null) textView.setHint(hint);
        }
        if (view instanceof TextInputLayout layout) {
            String hint = translate(reverse, layout.getHint());
            if (hint != null) layout.setHint(hint);
            String helper = translate(reverse, layout.getHelperText());
            if (helper != null) layout.setHelperText(helper);
        }
        if (view instanceof Toolbar toolbar) {
            String title = translate(reverse, toolbar.getTitle());
            if (title != null) toolbar.setTitle(title);
            String subtitle = translate(reverse, toolbar.getSubtitle());
            if (subtitle != null) toolbar.setSubtitle(subtitle);
        }
        if (view instanceof CollapsingToolbarLayout collapsing) {
            String title = translate(reverse, collapsing.getTitle());
            if (title != null) collapsing.setTitle(title);
        }
        if (view instanceof TabLayout tabs) {
            for (int i = 0; i < tabs.getTabCount(); i++) {
                TabLayout.Tab tab = tabs.getTabAt(i);
                if (tab == null) continue;
                String text = translate(reverse, tab.getText());
                if (text != null) tab.setText(text);
            }
        }
        String description = translate(reverse, view.getContentDescription());
        if (description != null) view.setContentDescription(description);

        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                translateTree(group.getChildAt(i), reverse);
            }
        }
    }

    @Nullable
    private static String translate(Map<String, String> reverse, @Nullable CharSequence text) {
        if (text == null || text.length() == 0) return null;
        return reverse.get(text.toString());
    }

    // ------------------------------------------------------------------ resources bookkeeping

    static void register(@NonNull TranslatedResources resources) {
        synchronized (liveResources) {
            liveResources.add(resources);
        }
    }

    private static void syncAllResources() {
        TranslatedResources[] all;
        synchronized (liveResources) {
            all = liveResources.toArray(new TranslatedResources[0]);
        }
        for (TranslatedResources res : all) {
            if (res != null) res.syncWithBase();
        }
    }
}
