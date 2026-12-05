package pro.sketchware.translation;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.view.LayoutInflater;

/**
 * Context wrapper that applies the user's translation (see {@link TranslationOverrides}).
 * It behaves exactly like its base context while no translation is installed.
 */
public class TranslatedContext extends ContextWrapper {

    private Resources wrappedBase;
    private TranslatedResources resources;
    private LayoutInflater inflater;

    public TranslatedContext(Context base) {
        super(base);
    }

    @Override
    public Resources getResources() {
        Resources base = super.getResources();
        if (!TranslationOverrides.isActive() || base == null) return base;
        if (resources == null || wrappedBase != base) {
            resources = new TranslatedResources(base);
            wrappedBase = base;
        } else {
            resources.syncWithBase();
        }
        return resources;
    }

    @Override
    public Object getSystemService(String name) {
        if (LAYOUT_INFLATER_SERVICE.equals(name) && TranslationOverrides.isActive()) {
            if (inflater == null) {
                LayoutInflater original = (LayoutInflater) super.getSystemService(name);
                if (original == null) return null;
                inflater = new TranslatingLayoutInflater(original, this);
            }
            return inflater;
        }
        return super.getSystemService(name);
    }

    @Override
    public Context createConfigurationContext(Configuration overrideConfiguration) {
        // AppCompat (night mode / per-app locales) builds its context from this, keep it translated
        return new TranslatedContext(super.createConfigurationContext(overrideConfiguration));
    }
}
