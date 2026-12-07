package pro.sketchware.crash;

import android.app.Activity;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

import com.besome.sketch.design.DesignActivity;

import java.io.File;

import mod.hey.studios.project.ProjectTracker;
import pro.sketchware.utility.SketchwarePaths;

/**
 * Entry point of "Open this block in Sketchware" (action {@value #ACTION}) from the crash screen of a
 * debug build. Opens the project and then the event with the crashing block highlighted.
 * Extras: sc_id, java, target, event, block, block_text, error. When only sc_id and error are given,
 * the block is looked up in the map of the last build.
 */
public class OpenBlockActivity extends Activity {

    public static final String ACTION = "pro.sketchware.action.OPEN_BLOCK";

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        String scId = in.getStringExtra("sc_id");
        if (scId == null || !scId.matches("\\d{1,9}")
                || !new File(SketchwarePaths.getRoot(), "mysc/list/" + scId + "/project").isFile()) {
            Toast.makeText(this, "Project not found in Sketchware", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        String error = in.getStringExtra("error");
        String java = in.getStringExtra("java");
        String target = in.getStringExtra("target");
        String event = in.getStringExtra("event");
        String block = in.getStringExtra("block");
        String blockText = in.getStringExtra("block_text");
        if ((java == null || target == null || event == null) && error != null) {
            CrashBlockResolver.Location loc = CrashBlockResolver.resolve(scId, error);
            if (loc != null) {
                java = loc.javaName;
                target = loc.target;
                event = loc.event;
                block = loc.blockId;
                blockText = loc.blockText;
            }
        }
        if (java == null || target == null || event == null) {
            Toast.makeText(this, "The crash isn't inside a block", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        Bundle open = new Bundle();
        open.putString("java", java);
        open.putString("target", target);
        open.putString("event", event);
        open.putString("block", block);
        open.putString("block_text", blockText);
        open.putString("error", firstLine(error));

        ProjectTracker.setScId(scId);
        Intent design = new Intent(this, DesignActivity.class)
                .putExtra("sc_id", scId)
                .putExtra(DesignActivity.EXTRA_OPEN_BLOCK, open)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(design);
        finish();
    }

    static String firstLine(String error) {
        if (error == null) return null;
        String[] lines = error.trim().split("\n");
        // prefer the deepest cause
        String best = lines.length > 0 ? lines[0] : "";
        for (String line : lines) {
            if (line.startsWith("Caused by: ")) best = line.substring("Caused by: ".length());
        }
        return best.trim();
    }
}
