package pro.sketchware.inspector;

import android.os.Bundle;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

import io.github.rosemoe.sora.widget.CodeEditor;
import io.github.rosemoe.sora.widget.EditorSearcher;
import pro.sketchware.R;
import pro.sketchware.utility.EditorUtils;
import pro.sketchware.utility.UI;

/** Private, read-only viewer. Never edits the installed APK, and never passes source through Intent extras. */
public class DecompiledClassActivity extends AppCompatActivity {
    private CodeEditor editor;
    private TextView status;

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
        InstalledAppCode.WORKER.execute(() -> {
            try {
                File dir = new File(getCacheDir(), "inspector-code").getCanonicalFile();
                File file = new File(path == null ? "" : path).getCanonicalFile();
                if (!dir.equals(file.getParentFile()) || !file.getName().endsWith(".java")
                        || file.length() > (4L << 20)) throw new java.io.IOException("Code cache unavailable; reopen from Inspector");
                String code = new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    editor.setText(code);
                    String query = getIntent().getStringExtra("query");
                    if (query != null) editor.getSearcher().search(query,
                            new EditorSearcher.SearchOptions(EditorSearcher.SearchOptions.TYPE_REGULAR_EXPRESSION, false));
                    int line = Math.max(0, Math.min(getIntent().getIntExtra("line", 1) - 1,
                            editor.getText().getLineCount() - 1));
                    editor.post(() -> { if (!isDestroyed()) editor.setSelection(line, 0); });
                });
            } catch (Exception | LinkageError | OutOfMemoryError error) {
                runOnUiThread(() -> { if (!isDestroyed()) status.setText(getString(R.string.code_apk_failed, String.valueOf(error.getMessage()))); });
            }
        });
    }

    @Override
    protected void onDestroy() {
        if (editor != null) editor.release();
        super.onDestroy();
    }
}
