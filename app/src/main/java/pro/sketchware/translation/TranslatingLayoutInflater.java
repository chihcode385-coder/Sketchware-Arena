package pro.sketchware.translation;

import android.content.Context;
import android.util.AttributeSet;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;

import org.xmlpull.v1.XmlPullParser;

/**
 * LayoutInflater that replaces texts coming from layout XML with the user's translation right after
 * inflation. View creation itself is unchanged (it mirrors the framework's PhoneLayoutInflater).
 */
public class TranslatingLayoutInflater extends LayoutInflater {

    private static final String[] CLASS_PREFIXES = {"android.widget.", "android.webkit.", "android.app."};

    protected TranslatingLayoutInflater(LayoutInflater original, Context newContext) {
        super(original, newContext);
    }

    @Override
    public LayoutInflater cloneInContext(Context newContext) {
        return new TranslatingLayoutInflater(this, newContext);
    }

    @Override
    protected View onCreateView(String name, AttributeSet attrs) throws ClassNotFoundException {
        for (String prefix : CLASS_PREFIXES) {
            try {
                View view = createView(name, prefix, attrs);
                if (view != null) return view;
            } catch (ClassNotFoundException ignored) {
                // try the next prefix
            }
        }
        return super.onCreateView(name, attrs);
    }

    @Override
    public View inflate(XmlPullParser parser, ViewGroup root, boolean attachToRoot) {
        int childrenBefore = root != null && attachToRoot ? root.getChildCount() : 0;
        View result = super.inflate(parser, root, attachToRoot);
        if (TranslationOverrides.isActive()) {
            if (root != null && attachToRoot) {
                for (int i = childrenBefore; i < root.getChildCount(); i++) {
                    TranslationOverrides.translateInflated(getContext(), root.getChildAt(i));
                }
            } else {
                TranslationOverrides.translateInflated(getContext(), result);
            }
        }
        return result;
    }
}
