package <?package_name?>;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.SpannableStringBuilder;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.io.ByteArrayOutputStream;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class DebugActivity extends Activity {

    private static final Map<String, String> exceptionMap = new HashMap<String, String>() {{
        put("StringIndexOutOfBoundsException", "Invalid string operation\n");
        put("IndexOutOfBoundsException", "Invalid list operation\n");
        put("ArithmeticException", "Invalid arithmetical operation\n");
        put("NumberFormatException", "Invalid toNumber block operation\n");
        put("ActivityNotFoundException", "Invalid intent operation\n");
    }};

    /** Written by Sketchware for debug builds: generated line -> block (see BlockLineMap in Sketchware). */
    private static final String BLOCK_MAP_ASSET = "sketchware/blockmap.json";
    private static final String ACTION_OPEN_BLOCK = "pro.sketchware.action.OPEN_BLOCK";
    private static final Pattern FRAME = Pattern.compile("\\(([A-Za-z0-9_$]+)\\.(?:java|kt):(\\d+)\\)");

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        SpannableStringBuilder formattedMessage = new SpannableStringBuilder();
        Intent intent = getIntent();
        String errorMessage = "";

        if (intent != null) {
            errorMessage = intent.getStringExtra("error");
        }
        if (errorMessage == null) {
            errorMessage = "";
        }

        if (!errorMessage.isEmpty()) {
            String[] split = errorMessage.split("\n");

            String exceptionType = split[0];
            String message = exceptionMap.containsKey(exceptionType) ? exceptionMap.get(exceptionType) : "";

            if (!message.isEmpty()) {
                formattedMessage.append(message);
            }

            for (int i = 1; i < split.length; i++) {
                formattedMessage.append(split[i]);
                formattedMessage.append("\n");
            }
        } else {
            formattedMessage.append("No error message available.");
        }

        setTitle(getTitle() + " Crashed");

        float density = getResources().getDisplayMetrics().density;
        int pad = (int) (12 * density);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        BlockLocation[] found = findBlocks(errorMessage);
        if (found != null) {
            final BlockLocation where = found[0];
            BlockLocation caller = found[1];

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(pad, pad, pad, pad);
            card.setBackgroundColor(Color.argb(40, 229, 83, 75));

            TextView title = new TextView(this);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setTextSize(16);
            title.setText("Error in block:");
            card.addView(title);

            TextView block = new TextView(this);
            block.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            block.setTextSize(15);
            block.setPadding(0, (int) (4 * density), 0, (int) (4 * density));
            block.setText(where.text);
            card.addView(block);

            StringBuilder details = new StringBuilder();
            details.append("inside ").append(describeEvent(where.target, where.event))
                    .append(" (").append(where.file.replace(".java", "")).append(")");
            if (caller != null) {
                details.append("\ncalled from block ").append(caller.text)
                        .append("\nin ").append(describeEvent(caller.target, caller.event));
            }
            TextView info = new TextView(this);
            info.setText(details.toString());
            card.addView(info);

            if (where.scId != null && !where.scId.isEmpty()) {
                Button open = new Button(this);
                open.setText("Open this block in Sketchware");
                open.setAllCaps(false);
                final String error = errorMessage;
                open.setOnClickListener(new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Intent openBlock = new Intent(ACTION_OPEN_BLOCK);
                        openBlock.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        openBlock.putExtra("sc_id", where.scId);
                        openBlock.putExtra("java", where.file);
                        openBlock.putExtra("target", where.target);
                        openBlock.putExtra("event", where.event);
                        openBlock.putExtra("block", where.blockId);
                        openBlock.putExtra("block_text", where.text);
                        openBlock.putExtra("error", error);
                        try {
                            startActivity(openBlock);
                        } catch (Exception e) {
                            Toast.makeText(DebugActivity.this, "Sketchware isn't installed on this device", Toast.LENGTH_SHORT).show();
                        }
                    }
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lp.topMargin = (int) (8 * density);
                card.addView(open, lp);
            }
            root.addView(card, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        TextView errorView = new TextView(this);
        errorView.setText(formattedMessage);
        errorView.setTextIsSelectable(true);
        errorView.setPadding(pad, pad, pad, pad);

        HorizontalScrollView hscroll = new HorizontalScrollView(this);
        ScrollView vscroll = new ScrollView(this);

        hscroll.addView(vscroll);
        vscroll.addView(errorView);

        root.addView(hscroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        setContentView(root);
    }

    private static final class BlockLocation {
        String scId;
        String file;
        String target;
        String event;
        String blockId;
        String text;
    }

    private static String describeEvent(String target, String event) {
        if ("moreBlock".equals(event)) return "the More Block " + target;
        if ("initializeLogic".equals(event)) return "the onCreate event";
        if ("onBindCustomView".equals(event)) return "onBindCustomView of " + target;
        if (target.equals(event)) return "the " + event + " event";
        return "the " + event + " event of " + target;
    }

    /** @return {crash location, calling block (may be null)} or null if the crash isn't in a block */
    private BlockLocation[] findBlocks(String trace) {
        if (trace == null || trace.isEmpty()) return null;
        JSONObject map;
        try {
            InputStream in = getAssets().open(BLOCK_MAP_ASSET);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) > 0) out.write(buffer, 0, n);
            in.close();
            map = new JSONObject(out.toString("UTF-8"));
        } catch (Exception e) {
            return null;
        }
        String scId = map.optString("sc_id");
        JSONObject files = map.optJSONObject("files");
        if (files == null) return null;
        // The deepest "Caused by" is the real error; look there first
        String[] sections = trace.split("\nCaused by: ");
        for (int s = sections.length - 1; s >= 0; s--) {
            BlockLocation first = null;
            Matcher m = FRAME.matcher(sections[s]);
            while (m.find()) {
                // Kotlin screens (MainActivity.kt) are stored under their Java name too
                JSONObject file = files.optJSONObject(m.group(1) + ".java");
                if (file == null) continue;
                BlockLocation loc = lookup(file, Integer.parseInt(m.group(2)));
                if (loc == null) continue;
                loc.scId = scId;
                loc.file = m.group(1) + ".java";
                if (first == null) {
                    first = loc;
                } else if (!(loc.target.equals(first.target) && loc.event.equals(first.event) && loc.blockId.equals(first.blockId))) {
                    return new BlockLocation[]{first, loc};
                }
            }
            if (first != null) return new BlockLocation[]{first, null};
        }
        return null;
    }

    private static BlockLocation lookup(JSONObject file, int line) {
        JSONArray events = file.optJSONArray("events");
        JSONArray blocks = file.optJSONArray("blocks");
        if (events == null || blocks == null) return null;
        int event = -1;
        int eventStart = -1;
        for (int i = 0; i < events.length(); i++) {
            JSONArray e = events.optJSONArray(i);
            if (e == null) continue;
            int start = e.optInt(0);
            int end = e.optInt(1);
            // innermost event containing the line
            if (start <= line && line <= end && start > eventStart) {
                event = i;
                eventStart = start;
            }
        }
        if (event < 0) return null;
        JSONArray best = null;
        for (int i = 0; i < blocks.length(); i++) {
            JSONArray b = blocks.optJSONArray(i);
            if (b == null || b.optInt(1) != event) continue;
            int blockLine = b.optInt(0);
            if (blockLine <= line && (best == null || blockLine >= best.optInt(0))) best = b;
        }
        if (best == null) return null;
        JSONArray e = events.optJSONArray(event);
        BlockLocation loc = new BlockLocation();
        loc.target = e.optString(2);
        loc.event = e.optString(3);
        loc.blockId = best.optString(2);
        loc.text = best.optString(3);
        return loc;
    }
}
