package pro.sketchware.apk.module;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.radiobutton.MaterialRadioButton;
import com.google.android.material.slider.Slider;

import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.devices.DeviceUi;

/**
 * The decompiler settings of APK → Module (bottom sheet): which decompiler, the dex → class converter of the class
 * decompilers, heap, threads, classes per part, and whether libraries are decompiled too. 0 = automatic.
 */
final class ApkDecompileSettings {

    static final String PREF_ENGINE = "engine";
    static final String PREF_CONVERTER = "converter";
    static final String PREF_HEAP_MB = "heap_mb";
    static final String PREF_THREADS = "threads";
    static final String PREF_CHUNK = "chunk";
    static final String PREF_LIBRARIES = "libraries";

    static final String[] ENGINES = {ClassEngines.JADX, ClassEngines.CFR, ClassEngines.PROCYON, ClassEngines.VINEFLOWER,
            ClassEngines.FERNFLOWER, ClassEngines.ANDROGUARD};
    private static final int[] ENGINE_NAMES = {R.string.apkmod_engine_jadx, R.string.apkmod_engine_cfr,
            R.string.apkmod_engine_procyon, R.string.apkmod_engine_vineflower, R.string.apkmod_engine_fernflower,
            R.string.apkmod_engine_androguard};
    private static final int[] ENGINE_HELP = {R.string.apkmod_engine_jadx_help, R.string.apkmod_engine_cfr_help,
            R.string.apkmod_engine_procyon_help, R.string.apkmod_engine_vineflower_help,
            R.string.apkmod_engine_fernflower_help, R.string.apkmod_engine_androguard_help};

    private static final int MAX_CHUNK = 5000;

    private ApkDecompileSettings() {
    }

    static String engine(SharedPreferences p) {
        String e = p.getString(PREF_ENGINE, ClassEngines.JADX);
        for (String known : ENGINES) if (known.equals(e)) return e;
        return ClassEngines.JADX;
    }

    static String converter(SharedPreferences p) {
        return ClassEngines.ENJARIFY.equals(p.getString(PREF_CONVERTER, "")) ? ClassEngines.ENJARIFY : ClassEngines.DEX2JAR;
    }

    /** The request part of the settings (see the KEY_SET_* of the service). */
    static void putInto(Bundle data, SharedPreferences p) {
        data.putString(ApkDecompileService.KEY_ENGINE, engine(p));
        data.putString(ApkDecompileService.KEY_CONVERTER, converter(p));
        data.putInt(ApkDecompileService.KEY_SET_HEAP_MB, p.getInt(PREF_HEAP_MB, 0));
        data.putInt(ApkDecompileService.KEY_SET_THREADS, p.getInt(PREF_THREADS, 0));
        data.putInt(ApkDecompileService.KEY_SET_CHUNK, p.getInt(PREF_CHUNK, 0));
        data.putBoolean(ApkDecompileService.KEY_LIBRARIES, p.getBoolean(PREF_LIBRARIES, true));
    }

    /** True if the settings need the embedded Ubuntu (Androguard, Enjarify). */
    static boolean needsUbuntu(SharedPreferences p) {
        String e = engine(p);
        return ClassEngines.ANDROGUARD.equals(e) || (ClassEngines.readsClasses(e) && ClassEngines.ENJARIFY.equals(converter(p)));
    }

    static String engineName(Context c, @Nullable String engine) {
        for (int i = 0; i < ENGINES.length; i++) if (ENGINES[i].equals(engine)) return c.getString(ENGINE_NAMES[i]);
        return engine == null ? "" : engine;
    }

    /** One line for the options sheet: "CFR · dex2jar · auto". */
    static String summary(Context c, SharedPreferences p) {
        String e = engine(p);
        StringBuilder s = new StringBuilder(engineName(c, e));
        if (ClassEngines.readsClasses(e)) s.append(" · ").append(converter(p));
        int heap = p.getInt(PREF_HEAP_MB, 0);
        int threads = p.getInt(PREF_THREADS, 0);
        int chunk = p.getInt(PREF_CHUNK, 0);
        if (heap == 0 && threads == 0 && chunk == 0) {
            s.append(" · ").append(c.getString(R.string.apkmod_set_auto));
        } else {
            if (heap > 0) s.append(" · ").append(heap).append(" MB");
            if (threads > 0) s.append(" · ").append(c.getString(R.string.apkmod_set_threads_n, threads));
            if (chunk > 0) s.append(" · ").append(c.getString(R.string.apkmod_set_chunk_n, chunk));
        }
        return s.toString();
    }

    /** Heap limit of the decompiler process (MB): the app has largeHeap, so Android's large memory class. */
    static int heapLimitMb(Context c) {
        ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
        return am == null ? (int) (Runtime.getRuntime().maxMemory() >> 20) : am.getLargeMemoryClass();
    }

    static void show(Activity a, SharedPreferences p, @Nullable Runnable changed) {
        BottomSheetDialog sheet = new BottomSheetDialog(a);
        LinearLayout content = new LinearLayout(a);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = DeviceUi.dp(a, 16);
        content.setPadding(pad, pad, pad, pad);
        content.addView(DeviceUi.text(a, a.getString(R.string.apkmod_settings), 20, true));
        content.addView(DeviceUi.secondary(a, a.getString(R.string.apkmod_settings_help)));

        /* the decompiler */
        content.addView(DeviceUi.header(a, a.getString(R.string.apkmod_set_engine)));
        RadioGroup engines = new RadioGroup(a);
        String current = engine(p);
        for (int i = 0; i < ENGINES.length; i++) {
            MaterialRadioButton r = new MaterialRadioButton(a);
            r.setId(View.generateViewId());
            r.setTag(ENGINES[i]);
            r.setText(a.getString(ENGINE_NAMES[i]));
            r.setChecked(ENGINES[i].equals(current));
            engines.addView(r);
            TextView help = DeviceUi.secondary(a, a.getString(ENGINE_HELP[i]));
            help.setPadding(DeviceUi.dp(a, 32), 0, 0, DeviceUi.dp(a, 6));
            engines.addView(help);
        }
        content.addView(engines);

        /* dex → class files (CFR / Procyon / Vineflower / Fernflower) */
        LinearLayout converterBox = new LinearLayout(a);
        converterBox.setOrientation(LinearLayout.VERTICAL);
        converterBox.addView(DeviceUi.header(a, a.getString(R.string.apkmod_set_converter)));
        RadioGroup converters = new RadioGroup(a);
        MaterialRadioButton dex2jar = new MaterialRadioButton(a);
        dex2jar.setId(View.generateViewId());
        dex2jar.setText(R.string.apkmod_converter_dex2jar);
        MaterialRadioButton enjarify = new MaterialRadioButton(a);
        enjarify.setId(View.generateViewId());
        enjarify.setText(R.string.apkmod_converter_enjarify);
        converters.addView(dex2jar);
        converters.addView(enjarify);
        (ClassEngines.ENJARIFY.equals(converter(p)) ? enjarify : dex2jar).setChecked(true);
        converterBox.addView(converters);
        converterBox.addView(DeviceUi.secondary(a, a.getString(R.string.apkmod_converter_help)));
        content.addView(converterBox);

        MaterialCheckBox libraries = new MaterialCheckBox(a);
        libraries.setText(R.string.apkmod_set_libraries);
        libraries.setChecked(p.getBoolean(PREF_LIBRARIES, true));
        libraries.setOnCheckedChangeListener((b, checked) -> p.edit().putBoolean(PREF_LIBRARIES, checked).apply());
        content.addView(libraries);
        TextView ubuntu = DeviceUi.secondary(a, a.getString(R.string.apkmod_set_ubuntu));
        content.addView(ubuntu);

        Runnable showEngine = () -> {
            String e = engine(p);
            boolean classes = ClassEngines.readsClasses(e);
            converterBox.setVisibility(classes ? View.VISIBLE : View.GONE);
            libraries.setVisibility(ClassEngines.JADX.equals(e) ? View.GONE : View.VISIBLE);
            boolean needs = needsUbuntu(p);
            ubuntu.setVisibility(needs ? View.VISIBLE : View.GONE);
            ubuntu.setText(UbuntuTools.installed(a) ? R.string.apkmod_set_ubuntu : R.string.apkmod_set_ubuntu_missing);
        };
        engines.setOnCheckedChangeListener((g, id) -> {
            View v = g.findViewById(id);
            if (v != null && v.getTag() instanceof String e) p.edit().putString(PREF_ENGINE, e).apply();
            showEngine.run();
        });
        converters.setOnCheckedChangeListener((g, id) -> {
            p.edit().putString(PREF_CONVERTER, id == enjarify.getId() ? ClassEngines.ENJARIFY : ClassEngines.DEX2JAR).apply();
            showEngine.run();
        });
        showEngine.run();

        /* memory */
        content.addView(DeviceUi.header(a, a.getString(R.string.apkmod_set_memory)));
        ActivityManager am = (ActivityManager) a.getSystemService(Context.ACTIVITY_SERVICE);
        int limit = heapLimitMb(a);
        if (am != null) {
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            content.addView(DeviceUi.secondary(a, a.getString(R.string.apkmod_set_ram,
                    String.format(Locale.US, "%.1f", mi.totalMem / 1073741824.0),
                    String.format(Locale.US, "%.1f", mi.availMem / 1073741824.0), limit)));
        }
        int from = Math.min(128, Math.max(16, limit / 2 / 16 * 16));
        int to = from + Math.max(16, (limit - from) / 16 * 16);
        TextView heapLabel = DeviceUi.text(a, "", 14, false);
        Slider heap = slider(a, from, to, 16);
        int heapValue = p.getInt(PREF_HEAP_MB, 0);
        heap.setValue(heapValue <= 0 ? to : clamp(heapValue, from, to, 16));
        Runnable showHeap = () -> {
            int v = (int) heap.getValue();
            heapLabel.setText(v >= to ? a.getString(R.string.apkmod_set_heap_all, to) : a.getString(R.string.apkmod_set_heap, v));
        };
        heap.addOnChangeListener((s, value, user) -> {
            if (user) p.edit().putInt(PREF_HEAP_MB, (int) value >= to ? 0 : (int) value).apply();
            showHeap.run();
        });
        showHeap.run();
        content.addView(heapLabel);
        content.addView(heap);
        content.addView(DeviceUi.secondary(a, a.getString(R.string.apkmod_set_heap_help)));

        /* threads */
        int cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        int maxThreads = Math.max(2, Math.min(8, cores));
        TextView threadsLabel = DeviceUi.text(a, "", 14, false);
        Slider threads = slider(a, 0, maxThreads, 1);
        threads.setValue(clamp(p.getInt(PREF_THREADS, 0), 0, maxThreads, 1));
        Runnable showThreads = () -> {
            int v = (int) threads.getValue();
            threadsLabel.setText(v == 0 ? a.getString(R.string.apkmod_set_threads_auto, cores)
                    : a.getString(R.string.apkmod_set_threads, v, cores));
        };
        threads.addOnChangeListener((s, value, user) -> {
            if (user) p.edit().putInt(PREF_THREADS, (int) value).apply();
            showThreads.run();
        });
        showThreads.run();
        content.addView(threadsLabel);
        content.addView(threads);

        /* classes per part */
        TextView chunkLabel = DeviceUi.text(a, "", 14, false);
        Slider chunk = slider(a, 0, MAX_CHUNK, 50);
        chunk.setValue(clamp(p.getInt(PREF_CHUNK, 0), 0, MAX_CHUNK, 50));
        Runnable showChunk = () -> {
            int v = (int) chunk.getValue();
            chunkLabel.setText(v == 0 ? a.getString(R.string.apkmod_set_chunk_auto) : a.getString(R.string.apkmod_set_chunk, v));
        };
        chunk.addOnChangeListener((s, value, user) -> {
            if (user) p.edit().putInt(PREF_CHUNK, (int) value).apply();
            showChunk.run();
        });
        showChunk.run();
        content.addView(chunkLabel);
        content.addView(chunk);
        content.addView(DeviceUi.secondary(a, a.getString(R.string.apkmod_set_speed_help)));

        LinearLayout buttons = DeviceUi.buttons(a);
        MaterialButton reset = DeviceUi.textButton(a, R.string.apkmod_set_reset, v -> {
            p.edit().remove(PREF_HEAP_MB).remove(PREF_THREADS).remove(PREF_CHUNK).apply();
            heap.setValue(to);
            threads.setValue(0);
            chunk.setValue(0);
        });
        MaterialButton done = new MaterialButton(a);
        done.setText(R.string.apkmod_set_done);
        done.setOnClickListener(v -> sheet.dismiss());
        buttons.addView(reset);
        buttons.addView(done);
        content.addView(buttons);

        ScrollView scroll = new ScrollView(a);
        scroll.addView(content, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        sheet.setContentView(scroll);
        sheet.setOnDismissListener(d -> {
            if (changed != null) changed.run();
        });
        sheet.getBehavior().setSkipCollapsed(true);
        sheet.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
        sheet.show();
    }

    private static Slider slider(Context c, int from, int to, int step) {
        Slider s = new Slider(c);
        s.setValueFrom(from);
        s.setValueTo(to);
        s.setStepSize(step);
        s.setLabelBehavior(com.google.android.material.slider.LabelFormatter.LABEL_GONE);
        return s;
    }

    private static float clamp(int value, int from, int to, int step) {
        int v = Math.max(from, Math.min(to, value));
        return from + (v - from) / step * step;
    }
}
