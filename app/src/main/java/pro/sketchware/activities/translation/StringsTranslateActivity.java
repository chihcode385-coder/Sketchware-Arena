package pro.sketchware.activities.translation;

import android.os.Bundle;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ArrayAdapter;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.lib.base.BaseAppCompatActivity;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.transform.OutputKeys;
import javax.xml.transform.Transformer;
import javax.xml.transform.TransformerFactory;
import javax.xml.transform.dom.DOMSource;
import javax.xml.transform.stream.StreamResult;

import a.a.a.lC;
import a.a.a.wq;
import dev.pranav.filepicker.FilePickerCallback;
import dev.pranav.filepicker.FilePickerDialogFragment;
import dev.pranav.filepicker.FilePickerOptions;
import pro.sketchware.R;
import pro.sketchware.databinding.ActivityStringsTranslateBinding;
import pro.sketchware.databinding.BottomSheetEditStringBinding;
import pro.sketchware.databinding.ItemStringsTranslateBinding;
import pro.sketchware.translation.GoogleTranslator;
import pro.sketchware.translation.StringsXml;
import pro.sketchware.translation.TranslationLanguages;
import pro.sketchware.utility.SketchwareUtil;

/**
 * "Strings Translate" (drawer): translates every string of a project's strings.xml from one language to
 * another, then saves into the original file or a new values-&lt;language&gt;/strings.xml.
 * Long press a string to edit its value.
 */
public class StringsTranslateActivity extends BaseAppCompatActivity {

    public static final String EXTRA_SC_ID = "sc_id";

    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final List<Item> items = new ArrayList<>();
    private final Adapter adapter = new Adapter();
    private final List<HashMap<String, Object>> projects = new ArrayList<>();
    private ActivityStringsTranslateBinding binding;
    private String[] sourceCodes;
    private String fromCode = TranslationLanguages.AUTO;
    private String toCode = "ar";
    /** The strings.xml being translated (may not exist yet for a project without custom strings). */
    @Nullable
    private File sourceFile;
    private boolean translating;
    private boolean dirty;

    private static final class Item {
        final String name;
        final String original;
        String translation;

        Item(String name, String original) {
            this.name = name;
            this.original = original;
        }
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        binding = ActivityStringsTranslateBinding.inflate(getLayoutInflater());
        setContentView(binding.getRoot());
        binding.toolbar.setNavigationOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());

        Menu menu = binding.toolbar.getMenu();
        menu.add(Menu.NONE, 1, Menu.NONE, R.string.common_word_save).setIcon(R.drawable.ic_mtrl_save)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS);
        String projectScId = getIntent().getStringExtra(EXTRA_SC_ID);
        boolean insideProject = projectScId != null && !projectScId.isEmpty();
        if (!insideProject) menu.add(Menu.NONE, 2, Menu.NONE, R.string.strings_translate_pick_file);
        menu.add(Menu.NONE, 3, Menu.NONE, R.string.strings_translate_many).setIcon(R.drawable.ic_mtrl_translate)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
        binding.toolbar.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == 1) {
                askSave();
                return true;
            } else if (item.getItemId() == 3) {
                pickManyLanguages();
                return true;
            } else if (item.getItemId() == 2) {
                pickFile();
                return true;
            }
            return false;
        });

        binding.list.setLayoutManager(new LinearLayoutManager(this));
        binding.list.setAdapter(adapter);
        binding.fab.setOnClickListener(v -> translate());
        binding.swapLanguages.setOnClickListener(v -> swapLanguages());
        setupLanguagePickers();
        if (insideProject) {
            setupSingleProject(projectScId);
        } else {
            setupProjects(null);
        }
    }

    /** Opened from a project's editor: only that project's strings, no project picker. */
    private void setupSingleProject(String scId) {
        binding.projectLayout.setVisibility(View.GONE);
        HashMap<String, Object> project = null;
        try {
            project = lC.b(scId);
        } catch (Exception ignored) {
        }
        if (project == null) project = new HashMap<>();
        project.put("sc_id", scId);
        String name = value(project, "my_ws_name");
        binding.toolbar.setSubtitle(name.isEmpty() ? scId : name);
        loadProject(project);
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        executor.shutdownNow();
    }

    // ------------------------------------------------------------------ source

    private void setupProjects(@Nullable String preselected) {
        projects.clear();
        try {
            projects.addAll(lC.a());
        } catch (Exception ignored) {
        }
        List<String> names = new ArrayList<>();
        int selected = -1;
        for (int i = 0; i < projects.size(); i++) {
            HashMap<String, Object> project = projects.get(i);
            names.add(value(project, "my_ws_name") + "  (" + value(project, "sc_id") + ")");
            if (value(project, "sc_id").equals(preselected)) selected = i;
        }
        binding.project.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, names));
        binding.project.setOnItemClickListener((parent, view, position, id) -> loadProject(projects.get(position)));
        if (selected < 0 && !projects.isEmpty()) selected = 0;
        if (selected >= 0) {
            binding.project.setText(names.get(selected), false);
            loadProject(projects.get(selected));
        } else {
            showEmpty(getString(R.string.strings_translate_no_projects));
        }
    }

    private static String value(HashMap<String, Object> map, String key) {
        Object value = map.get(key);
        return value == null ? "" : value.toString();
    }

    private void loadProject(HashMap<String, Object> project) {
        String scId = value(project, "sc_id");
        File file = new File(wq.b(scId) + "/files/resource/values/strings.xml");
        LinkedHashMap<String, String> fallback = new LinkedHashMap<>();
        String appName = value(project, "my_app_name");
        if (!appName.isEmpty()) fallback.put("app_name", appName);
        load(file, fallback);
    }

    private void pickFile() {
        FilePickerOptions options = new FilePickerOptions();
        options.setExtensions(new String[]{"xml"});
        options.setTitle(getString(R.string.strings_translate_pick_file));
        new FilePickerDialogFragment(options, new FilePickerCallback() {
            @Override
            public void onFileSelected(@NonNull File file) {
                binding.project.setText(file.getAbsolutePath(), false);
                load(file, new LinkedHashMap<>());
            }
        }).show(getSupportFragmentManager(), "strings_picker");
    }

    private void load(File file, LinkedHashMap<String, String> fallback) {
        sourceFile = file;
        executor.execute(() -> {
            LinkedHashMap<String, String> strings = new LinkedHashMap<>();
            String error = null;
            if (file.isFile()) {
                try {
                    strings = readTranslatable(file);
                } catch (Exception e) {
                    error = e.getMessage();
                }
            } else {
                strings = fallback;
            }
            LinkedHashMap<String, String> result = strings;
            String finalError = error;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                items.clear();
                for (Map.Entry<String, String> entry : result.entrySet()) items.add(new Item(entry.getKey(), entry.getValue()));
                dirty = false;
                adapter.notifyDataSetChanged();
                if (finalError != null) {
                    showEmpty(finalError);
                } else if (items.isEmpty()) {
                    showEmpty(getString(R.string.strings_translate_empty));
                } else {
                    binding.empty.setVisibility(View.GONE);
                }
                updateSummary();
            });
        });
    }

    /** name -> value of every translatable string (translatable="false" strings are skipped). */
    private static LinkedHashMap<String, String> readTranslatable(File file) throws Exception {
        LinkedHashMap<String, String> strings = new LinkedHashMap<>();
        try (InputStream in = new FileInputStream(file)) {
            Document doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in);
            NodeList nodes = doc.getDocumentElement().getElementsByTagName("string");
            for (int i = 0; i < nodes.getLength(); i++) {
                Element element = (Element) nodes.item(i);
                String name = element.getAttribute("name");
                if (name.isEmpty() || "false".equals(element.getAttribute("translatable"))) continue;
                strings.put(name, StringsXml.unescape(element.getTextContent()));
            }
        }
        return strings;
    }

    private void showEmpty(String message) {
        binding.empty.setText(message);
        binding.empty.setVisibility(View.VISIBLE);
    }

    private void updateSummary() {
        int translated = 0;
        for (Item item : items) if (item.translation != null) translated++;
        binding.summary.setText(getString(R.string.strings_translate_summary, items.size(), translated,
                sourceFile == null ? "" : sourceFile.getAbsolutePath()));
    }

    // ------------------------------------------------------------------ languages

    private void setupLanguagePickers() {
        sourceCodes = TranslationLanguages.sourceCodes();
        String[] sourceNames = new String[sourceCodes.length];
        for (int i = 0; i < sourceCodes.length; i++) sourceNames[i] = TranslationLanguages.displayName(this, sourceCodes[i]);
        String[] targetNames = new String[TranslationLanguages.CODES.length];
        for (int i = 0; i < TranslationLanguages.CODES.length; i++) targetNames[i] = TranslationLanguages.displayName(this, TranslationLanguages.CODES[i]);
        binding.fromLanguage.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, sourceNames));
        binding.toLanguage.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_1, targetNames));
        binding.fromLanguage.setText(TranslationLanguages.displayName(this, fromCode), false);
        binding.toLanguage.setText(TranslationLanguages.displayName(this, toCode), false);
        binding.fromLanguage.setOnItemClickListener((parent, view, position, id) -> fromCode = sourceCodes[position]);
        binding.toLanguage.setOnItemClickListener((parent, view, position, id) -> toCode = TranslationLanguages.CODES[position]);
    }

    private void swapLanguages() {
        if (TranslationLanguages.AUTO.equals(fromCode)) {
            SketchwareUtil.toast(getString(R.string.strings_translate_swap_auto));
            return;
        }
        String from = fromCode;
        fromCode = toCode;
        toCode = from;
        binding.fromLanguage.setText(TranslationLanguages.displayName(this, fromCode), false);
        binding.toLanguage.setText(TranslationLanguages.displayName(this, toCode), false);
    }

    // ------------------------------------------------------------------ translate

    private void translate() {
        if (translating || items.isEmpty()) return;
        translating = true;
        binding.fab.setEnabled(false);
        binding.progress.setVisibility(View.VISIBLE);
        binding.progress.setIndeterminate(false);
        binding.progress.setMax(items.size());
        List<String> texts = new ArrayList<>();
        for (Item item : items) texts.add(item.original);
        String from = fromCode;
        String to = toCode;
        executor.execute(() -> {
            GoogleTranslator.Result result = null;
            String error = null;
            try {
                result = new GoogleTranslator(from, to).translate(texts, (done, total) -> {
                    runOnUiThread(() -> binding.progress.setProgressCompat(done, true));
                    return !isFinishing();
                });
            } catch (Exception e) {
                error = e.getMessage();
            }
            GoogleTranslator.Result finalResult = result;
            String finalError = error;
            runOnUiThread(() -> {
                translating = false;
                binding.fab.setEnabled(true);
                binding.progress.setVisibility(View.GONE);
                if (isFinishing() || isDestroyed()) return;
                if (finalResult == null) {
                    SketchwareUtil.toastError(getString(R.string.strings_translate_failed, String.valueOf(finalError)));
                    return;
                }
                for (int i = 0; i < items.size() && i < finalResult.translations.length; i++) {
                    if (finalResult.translations[i] != null) items.get(i).translation = finalResult.translations[i];
                }
                dirty = true;
                adapter.notifyDataSetChanged();
                updateSummary();
                if (finalResult.failed > 0) {
                    SketchwareUtil.toast(getString(R.string.strings_translate_some_failed, finalResult.failed));
                }
            });
        });
    }

    // ------------------------------------------------------------------ Sketchware Arena: many languages at once

    /** Picks the languages (remembered), then translates every string into each one and saves values-xx/strings.xml. */
    private void pickManyLanguages() {
        if (translating || items.isEmpty() || sourceFile == null) return;
        String[] codes = TranslationLanguages.CODES;
        String[] names = new String[codes.length];
        boolean[] checked = new boolean[codes.length];
        java.util.Set<String> saved = getSharedPreferences("strings_translate", MODE_PRIVATE)
                .getStringSet("many_languages", new java.util.HashSet<>(java.util.Arrays.asList("ar", "fr", "es", "de", "tr")));
        for (int i = 0; i < codes.length; i++) {
            names[i] = TranslationLanguages.displayName(this, codes[i]);
            checked[i] = saved.contains(codes[i]);
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.strings_translate_many)
                .setMultiChoiceItems(names, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton(R.string.strings_translate_many_start, (d, w) -> {
                    List<String> picked = new ArrayList<>();
                    for (int i = 0; i < codes.length; i++) if (checked[i]) picked.add(codes[i]);
                    getSharedPreferences("strings_translate", MODE_PRIVATE).edit()
                            .putStringSet("many_languages", new java.util.HashSet<>(picked)).apply();
                    if (!picked.isEmpty()) translateMany(picked);
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    private void translateMany(List<String> languages) {
        translating = true;
        binding.fab.setEnabled(false);
        binding.progress.setVisibility(View.VISIBLE);
        binding.progress.setIndeterminate(false);
        binding.progress.setMax(items.size() * languages.size());
        List<String> names = new ArrayList<>();
        List<String> texts = new ArrayList<>();
        for (Item item : items) {
            names.add(item.name);
            texts.add(item.original);
        }
        File valuesDir = sourceFile.getParentFile();
        File resDir = valuesDir == null ? null : valuesDir.getParentFile();
        String from = fromCode;
        executor.execute(() -> {
            List<String> done = new ArrayList<>();
            List<String> failed = new ArrayList<>();
            for (int l = 0; l < languages.size() && !isFinishing(); l++) {
                String to = languages.get(l);
                int base = l * texts.size();
                try {
                    GoogleTranslator.Result result = new GoogleTranslator(from, to).translate(texts, (n, total) -> {
                        runOnUiThread(() -> binding.progress.setProgressCompat(base + n, true));
                        return !isFinishing();
                    });
                    LinkedHashMap<String, String> values = new LinkedHashMap<>();
                    for (int i = 0; i < names.size(); i++) {
                        String t = i < result.translations.length ? result.translations[i] : null;
                        values.put(names.get(i), t == null ? texts.get(i) : t);
                    }
                    File target = new File(resDir, "values-" + androidQualifier(to) + File.separator + "strings.xml");
                    LinkedHashMap<String, String> merged = new LinkedHashMap<>();
                    if (target.isFile()) {
                        try {
                            merged.putAll(StringsXml.read(target).strings);
                        } catch (Exception ignored) {
                        }
                    }
                    merged.putAll(values);
                    //noinspection ResultOfMethodCallIgnored
                    target.getParentFile().mkdirs();
                    StringsXml.write(target, merged, TranslationLanguages.toLocaleTag(to), null, null);
                    done.add(TranslationLanguages.displayName(this, to));
                } catch (Exception e) {
                    failed.add(TranslationLanguages.displayName(this, to) + ": " + e.getMessage());
                }
            }
            runOnUiThread(() -> {
                translating = false;
                binding.fab.setEnabled(true);
                binding.progress.setVisibility(View.GONE);
                if (isFinishing() || isDestroyed()) return;
                StringBuilder msg = new StringBuilder(getString(R.string.strings_translate_many_done, done.size(), String.join(", ", done)));
                if (!failed.isEmpty()) msg.append("\n\n").append(getString(R.string.strings_translate_many_failed)).append('\n')
                        .append(String.join("\n", failed));
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.strings_translate_many)
                        .setMessage(msg.toString())
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            });
        });
    }

    private void editItem(int position) {
        Item item = items.get(position);
        BottomSheetDialog dialog = new BottomSheetDialog(this);
        BottomSheetEditStringBinding sheet = BottomSheetEditStringBinding.inflate(getLayoutInflater());
        dialog.setContentView(sheet.getRoot());
        sheet.name.setText(item.name);
        sheet.original.setText(item.original);
        sheet.value.setText(item.translation == null ? item.original : item.translation);
        sheet.useOriginal.setOnClickListener(v -> sheet.value.setText(item.original));
        sheet.save.setOnClickListener(v -> {
            item.translation = sheet.value.getText() == null ? "" : sheet.value.getText().toString();
            dirty = true;
            adapter.notifyItemChanged(position);
            updateSummary();
            dialog.dismiss();
        });
        dialog.show();
    }

    // ------------------------------------------------------------------ save

    private void askSave() {
        if (sourceFile == null || items.isEmpty()) return;
        File valuesDir = sourceFile.getParentFile();
        File resDir = valuesDir == null ? null : valuesDir.getParentFile();
        String qualifier = androidQualifier(toCode);
        File languageFile = new File(resDir, "values-" + qualifier + File.separator + "strings.xml");
        String[] options = {
                getString(R.string.strings_translate_save_original, sourceFile.getAbsolutePath()),
                getString(R.string.strings_translate_save_new, "values-" + qualifier + "/strings.xml")
        };
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.common_word_save)
                .setItems(options, (d, which) -> {
                    if (which == 0) {
                        save(sourceFile, true);
                    } else {
                        save(languageFile, false);
                    }
                })
                .setNegativeButton(R.string.common_word_cancel, null)
                .show();
    }

    /** Android resource qualifier: "zh-CN" -> "zh-rCN". */
    static String androidQualifier(String code) {
        int dash = code.indexOf('-');
        if (dash > 0) return code.substring(0, dash) + "-r" + code.substring(dash + 1).toUpperCase(Locale.ROOT);
        return code;
    }

    private void save(File target, boolean replaceInOriginal) {
        LinkedHashMap<String, String> values = new LinkedHashMap<>();
        for (Item item : items) values.put(item.name, item.translation == null ? item.original : item.translation);
        File original = sourceFile;
        executor.execute(() -> {
            String error = null;
            try {
                if (target.isFile() && (replaceInOriginal || target.equals(original))) {
                    patch(target, values);
                } else if (target.isFile()) {
                    /* The language file exists: keep its other strings, update the translated ones */
                    LinkedHashMap<String, String> merged = new LinkedHashMap<>();
                    try {
                        merged.putAll(StringsXml.read(target).strings);
                    } catch (Exception ignored) {
                    }
                    merged.putAll(values);
                    StringsXml.write(target, merged, TranslationLanguages.toLocaleTag(toCode), null, null);
                } else {
                    StringsXml.write(target, values, replaceInOriginal ? null : TranslationLanguages.toLocaleTag(toCode), null, null);
                }
            } catch (Exception e) {
                error = e.getMessage();
            }
            String finalError = error;
            runOnUiThread(() -> {
                if (finalError != null) {
                    SketchwareUtil.toastError(getString(R.string.strings_translate_save_failed, finalError));
                } else {
                    dirty = false;
                    SketchwareUtil.toast(getString(R.string.strings_translate_saved, target.getAbsolutePath()));
                }
            });
        });
    }

    /** Replaces the values of the existing &lt;string&gt; elements, keeping everything else of the file. */
    private static void patch(File file, Map<String, String> values) throws Exception {
        Document doc;
        try (InputStream in = new FileInputStream(file)) {
            doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(in);
        }
        Element root = doc.getDocumentElement();
        NodeList nodes = root.getElementsByTagName("string");
        java.util.Set<String> done = new java.util.HashSet<>();
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            String name = element.getAttribute("name");
            String value = values.get(name);
            if (value == null) continue;
            element.setTextContent(androidEscape(value));
            done.add(name);
        }
        for (Map.Entry<String, String> entry : values.entrySet()) {
            if (done.contains(entry.getKey())) continue;
            Element element = doc.createElement("string");
            element.setAttribute("name", entry.getKey());
            element.setTextContent(androidEscape(entry.getValue()));
            root.appendChild(doc.createTextNode("    "));
            root.appendChild(element);
            root.appendChild(doc.createTextNode("\n"));
        }
        Transformer transformer = TransformerFactory.newInstance().newTransformer();
        transformer.setOutputProperty(OutputKeys.ENCODING, "utf-8");
        File tmp = new File(file.getAbsolutePath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            transformer.transform(new DOMSource(doc), new StreamResult(out));
        }
        if (!file.delete() || !tmp.renameTo(file)) throw new java.io.IOException("Can't write " + file);
    }

    /** Android escaping only (the XML writer escapes &amp; and &lt; itself). */
    private static String androidEscape(String value) {
        return StringsXml.escape(value).replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    // ------------------------------------------------------------------ list

    private final class Adapter extends RecyclerView.Adapter<Adapter.Holder> {

        final class Holder extends RecyclerView.ViewHolder {
            final ItemStringsTranslateBinding item;

            Holder(ItemStringsTranslateBinding item) {
                super(item.getRoot());
                this.item = item;
            }
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(ItemStringsTranslateBinding.inflate(getLayoutInflater(), parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Item item = items.get(position);
            holder.item.name.setText(item.name);
            holder.item.original.setText(item.original);
            holder.item.translation.setText(item.translation == null ? "—" : item.translation);
            holder.item.getRoot().setOnClickListener(v -> SketchwareUtil.toast(getString(R.string.strings_translate_long_press)));
            holder.item.getRoot().setOnLongClickListener(v -> {
                int pos = holder.getBindingAdapterPosition();
                if (pos != RecyclerView.NO_POSITION) editItem(pos);
                return true;
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }
    }
}
