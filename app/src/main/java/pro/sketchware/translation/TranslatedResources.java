package pro.sketchware.translation;

import android.content.res.Configuration;
import android.content.res.Resources;
import android.util.DisplayMetrics;

import androidx.annotation.NonNull;

/**
 * Resources that return the user's translation for app strings and delegate everything else.
 * <p>
 * It shares the AssetManager of the original resources and is kept in sync with its configuration
 * (activities that handle configuration changes themselves keep their Resources object).
 */
@SuppressWarnings("deprecation")
public class TranslatedResources extends Resources {

    private final Resources base;

    public TranslatedResources(@NonNull Resources base) {
        super(base.getAssets(), base.getDisplayMetrics(), base.getConfiguration());
        this.base = base;
        TranslationOverrides.register(this);
    }

    @NonNull
    public Resources getBase() {
        return base;
    }

    void syncWithBase() {
        Configuration baseConfig = base.getConfiguration();
        if (!super.getConfiguration().equals(baseConfig)) {
            super.updateConfiguration(baseConfig, base.getDisplayMetrics());
        }
    }

    @NonNull
    @Override
    public CharSequence getText(int id) throws NotFoundException {
        String translated = TranslationOverrides.lookup(base, id);
        return translated != null ? translated : base.getText(id);
    }

    @Override
    public CharSequence getText(int id, CharSequence def) {
        String translated = TranslationOverrides.lookup(base, id);
        return translated != null ? translated : base.getText(id, def);
    }

    @NonNull
    @Override
    public String getString(int id) throws NotFoundException {
        return getText(id).toString();
    }

    @NonNull
    @Override
    public String getString(int id, Object... formatArgs) throws NotFoundException {
        return String.format(getConfiguration().getLocales().get(0), getString(id), formatArgs);
    }

    @Override
    public void updateConfiguration(Configuration config, DisplayMetrics metrics) {
        super.updateConfiguration(config, metrics);
        // Called by AppCompat (e.g. night mode changes handled in place): keep the real resources in sync
        if (base != null && base != this) base.updateConfiguration(config, metrics);
    }

    @Override
    public Configuration getConfiguration() {
        return base.getConfiguration();
    }

    @Override
    public DisplayMetrics getDisplayMetrics() {
        return base.getDisplayMetrics();
    }
}
