package pro.sketchware.inspector;

import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.regex.Pattern;

import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.EditorSearcher;
import pro.sketchware.R;
import pro.sketchware.utility.EditorUtils;
import pro.sketchware.utility.UI;

/** Private, read-only viewer. Never edits the installed APK, and never passes source through Intent extras. */
public class DecompiledClassActivity extends AppCompatActivity {
    private CodeEditor editor;
    private TextView status;
    private MaterialButton javaButton;
    private MaterialButton kotlinButton;
    private boolean loading;
    private boolean displayedKotlin;
    private boolean hasSource;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(getIntent().getStringExtra("class"));
        toolbar.setNavigationIcon(androidx.appcompat.R.drawable.abc_ic_ab_back_material);
        toolbar.setNavigationOnClickListener(v -> finish());
        root.addView(toolbar);
        UI.addSystemWindowInsetToPadding(toolbar, true, true, true, false);
        status = new TextView(this);
        status.setText(R.string.code_apk_disclaimer);
        root.addView(status);
        LinearLayout languages = new LinearLayout(this);
        javaButton = new MaterialButton(this);
        javaButton.setText("Java");
        javaButton.setAllCaps(false);
        javaButton.setOnClickListener(v -> changeLanguage(false));
        kotlinButton = new MaterialButton(this);
        kotlinButton.setText(R.string.code_apk_kotlin);
        kotlinButton.setAllCaps(false);
        kotlinButton.setOnClickListener(v -> changeLanguage(true));
        languages.addView(javaButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        languages.addView(kotlinButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        root.addView(languages);
        MaterialButton next = new MaterialButton(this);
        next.setText(R.string.code_apk_next);
        next.setAllCaps(false);
        next.setOnClickListener(v -> { if (editor.getSearcher().hasQuery()) editor.getSearcher().gotoNext(); });
        root.addView(next);
        editor = new CodeEditor(this);
        editor.setEditable(false);
        editor.setTypefaceText(EditorUtils.getTypeface(this));
        EditorUtils.loadJavaConfig(editor);
        editor.setColorScheme(EditorUtils.getMaterialStyledScheme(editor));
        root.addView(editor, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));
        UI.addSystemWindowInsetToPadding(editor, true, false, true, true);
        setContentView(root);
        String path = getIntent().getStringExtra("path");
        busy(true);
        InstalledAppCode.WORKER.execute(() -> {
            try {
                File dir = new File(getCacheDir(), "inspector-code").getCanonicalFile();
                File file = new File(path == null ? "" : path).getCanonicalFile();
                if (!dir.equals(file.getParentFile()) || !(file.getName().endsWith(".java") || file.getName().endsWith(".kt"))
                        || !file.isFile() || file.length() > (1L << 20))
                    throw new IOException("Code cache unavailable; reopen from Inspector");
                String code = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                String query = getIntent().getStringExtra("query");
                int line = getIntent().getIntExtra("line", 1);
                boolean kotlin = file.getName().endsWith(".kt");
                runOnUiThread(() -> showCode(code, kotlin, query, line));
            } catch (Exception | LinkageError | OutOfMemoryError error) {
                failed(error);
            }
        });
    }

    private void busy(boolean value) {
        loading = value;
        javaButton.setEnabled(!value);
        kotlinButton.setEnabled(!value);
    }

    private void changeLanguage(boolean kotlin) {
        if (loading) return;
        if (hasSource && displayedKotlin == kotlin) {
            status.setText(kotlin ? R.string.code_apk_kotlin_note : R.string.code_apk_disclaimer);
            return;
        }
        String pkg = getIntent().getStringExtra("package");
        String cls = getIntent().getStringExtra("class");
        if (pkg == null || pkg.isEmpty() || cls == null) return;
        busy(true);
        status.setText(R.string.code_apk_loading);
        InstalledAppCode.WORKER.execute(() -> {
            try {
                InstalledAppCode.Result result = InstalledAppCode.load(getApplicationContext(), pkg, cls, kotlin);
                String query = CodeReferences.query(result.code, getIntent().getStringExtra("resource_name"),
                        getIntent().getIntExtra("resource_id", 0));
                // Jump by the selected reference, NEVER by the previous language's line number.
                int line = 1;
                String[] lines = result.code.split("\n", -1);
                Pattern pattern = Pattern.compile(query);
                for (int i = 0; i < lines.length; i++) {
                    if (!lines[i].trim().startsWith("//") && pattern.matcher(lines[i]).find()) { line = i + 1; break; }
                }
                int target = line;
                runOnUiThread(() -> {
                    getIntent().putExtra("path", result.file.getAbsolutePath());
                    getIntent().putExtra("query", query);
                    getIntent().putExtra("line", target);
                    showCode(result.code, kotlin, query, target);
                });
            } catch (Exception | LinkageError | OutOfMemoryError error) {
                failed(error);
            }
        });
    }

    private void showCode(String code, boolean kotlin, String query, int line) {
        if (isFinishing() || isDestroyed()) return;
        hasSource = true;
        displayedKotlin = kotlin;
        busy(false);
        editor.getSearcher().stopSearch();
        if (kotlin) EditorUtils.loadKotlinConfig(editor);
        else EditorUtils.loadJavaConfig(editor);
        editor.setColorScheme(EditorUtils.getMaterialStyledScheme(editor));
        editor.setText(code);
        status.setText(kotlin ? R.string.code_apk_kotlin_note : R.string.code_apk_disclaimer);
        if (query != null) editor.getSearcher().search(query,
                new EditorSearcher.SearchOptions(EditorSearcher.SearchOptions.TYPE_REGULAR_EXPRESSION, false));
        int target = Math.max(0, Math.min(line - 1, editor.getText().getLineCount() - 1));
        editor.post(() -> { if (!isDestroyed()) editor.setSelection(target, 0); });
    }

    private void failed(Throwable error) {
        String detail = String.valueOf(error.getMessage());
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            busy(false);
            status.setText(getString(R.string.code_apk_failed, detail));
        });
    }

    @Override
    protected void onDestroy() {
        if (editor != null) editor.release();
        super.onDestroy();
    }
}
