package pro.sketchware.ai.agent;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.widget.NestedScrollView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.bottomsheet.BottomSheetDragHandleView;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.HashMap;
import java.util.Map;

import pro.sketchware.R;
import pro.sketchware.utility.ThemeUtils;

/**
 * Chat of the {@link AiBuilder} as a bottom sheet in Design. "Run in background" only hides the sheet: the builder
 * keeps working and the editor reloads when a round is applied.
 */
public final class AiBuilderSheet implements AiBuilder.Listener {

    private final Activity activity;
    private final AiBuilder builder;
    private final BottomSheetDialog dialog;
    private final Map<AiBuilder.Entry, TextView> views = new HashMap<>();
    private LinearLayout transcript;
    private NestedScrollView scroll;
    private TextView statusText;
    private LinearProgressIndicator progress;
    private MaterialButton stopButton;
    private MaterialButton continueButton;

    private AiBuilderSheet(Activity activity, AiBuilder builder) {
        this.activity = activity;
        this.builder = builder;
        dialog = new BottomSheetDialog(activity);
        dialog.setContentView(build());
        dialog.setOnShowListener(d -> {
            View sheet = dialog.findViewById(R.id.design_bottom_sheet);
            if (sheet != null) {
                ViewGroup.LayoutParams lp = sheet.getLayoutParams();
                lp.height = (int) (activity.getResources().getDisplayMetrics().heightPixels * 0.85f);
                sheet.setLayoutParams(lp);
            }
            BottomSheetBehavior<FrameLayout> behavior = dialog.getBehavior();
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
            scrollDown();
        });
        dialog.setOnDismissListener(d -> builder.removeListener(this));
    }

    public static AiBuilderSheet show(Activity activity, AiBuilder builder) {
        AiBuilderSheet sheet = new AiBuilderSheet(activity, builder);
        builder.addListener(sheet);
        sheet.dialog.show();
        return sheet;
    }

    public boolean isShowing() {
        return dialog.isShowing();
    }

    public void dismiss() {
        dialog.dismiss();
    }

    private View build() {
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.addView(new BottomSheetDragHandleView(activity));

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), 0, dp(8), 0);
        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView title = new TextView(activity);
        title.setText(R.string.ai_builder_title);
        title.setTextAppearance(R.style.TextAppearance_Material3_TitleLarge);
        titles.addView(title);
        statusText = new TextView(activity);
        statusText.setTextAppearance(R.style.TextAppearance_Material3_BodySmall);
        statusText.setTextColor(ThemeUtils.getColor(activity, R.attr.colorOnSurfaceVariant));
        titles.addView(statusText);
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        stopButton = new MaterialButton(activity, null, R.attr.borderlessButtonStyle);
        stopButton.setText(R.string.ai_agent_stop);
        stopButton.setOnClickListener(v -> builder.stop());
        header.addView(stopButton);
        continueButton = new MaterialButton(activity, null, R.attr.borderlessButtonStyle);
        continueButton.setText(R.string.ai_builder_continue);
        continueButton.setOnClickListener(v -> builder.continueRounds(3));
        header.addView(continueButton);
        root.addView(header);

        progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        plp.setMargins(dp(16), dp(4), dp(16), 0);
        root.addView(progress, plp);

        TextView hint = new TextView(activity);
        hint.setText(R.string.ai_builder_hint);
        hint.setTextAppearance(R.style.TextAppearance_Material3_BodySmall);
        hint.setTextColor(ThemeUtils.getColor(activity, R.attr.colorOnSurfaceVariant));
        hint.setPadding(dp(16), dp(6), dp(16), 0);
        root.addView(hint);

        scroll = new NestedScrollView(activity);
        transcript = new LinearLayout(activity);
        transcript.setOrientation(LinearLayout.VERTICAL);
        transcript.setPadding(dp(12), dp(4), dp(12), dp(12));
        scroll.addView(transcript);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1));

        LinearLayout inputRow = new LinearLayout(activity);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(dp(12), dp(4), dp(12), dp(4));
        TextInputLayout til = new TextInputLayout(activity, null, R.attr.textInputOutlinedStyle);
        til.setHint(activity.getString(R.string.ai_builder_message_hint));
        TextInputEditText input = new TextInputEditText(til.getContext());
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setMaxLines(4);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        til.addView(input);
        inputRow.addView(til, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialButton send = new MaterialButton(activity, null, R.attr.materialIconButtonFilledStyle);
        send.setIconResource(R.drawable.ic_mtrl_send);
        send.setContentDescription(activity.getString(R.string.ai_builder_send));
        Runnable doSend = () -> {
            String text = input.getText() == null ? "" : input.getText().toString().trim();
            if (text.isEmpty()) return;
            input.setText("");
            builder.send(text);
        };
        send.setOnClickListener(v -> doSend.run());
        input.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                doSend.run();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.setMarginStart(dp(8));
        inputRow.addView(send, slp);
        root.addView(inputRow);

        MaterialButton background = new MaterialButton(activity, null, R.attr.materialButtonOutlinedStyle);
        background.setText(R.string.ai_builder_background);
        background.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMargins(dp(12), 0, dp(12), dp(12));
        root.addView(background, blp);

        for (AiBuilder.Entry e : builder.entries()) onEntryAdded(e);
        onStateChanged();
        return root;
    }

    // ------------------------------------------------------------------ AiBuilder.Listener

    @Override
    public void onEntryAdded(AiBuilder.Entry entry) {
        TextView view = new TextView(activity);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, entry.kind == AiBuilder.COMMAND ? 12 : 14);
        view.setTextIsSelectable(true);
        view.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(8);
        View container = view;
        switch (entry.kind) {
            case AiBuilder.USER -> {
                MaterialCardView card = card(R.attr.colorPrimaryContainer);
                view.setTextColor(ThemeUtils.getColor(activity, R.attr.colorOnPrimaryContainer));
                card.addView(view);
                lp.setMarginStart(dp(40));
                container = card;
            }
            case AiBuilder.AI -> {
                MaterialCardView card = card(R.attr.colorSurfaceContainerHigh);
                card.addView(view);
                lp.setMarginEnd(dp(24));
                container = card;
            }
            case AiBuilder.COMMAND -> {
                MaterialCardView card = card(R.attr.colorSurfaceContainerHighest);
                view.setTypeface(Typeface.MONOSPACE);
                view.setMaxLines(14);
                card.addView(view);
                container = card;
            }
            case AiBuilder.ROUND -> {
                view.setTypeface(Typeface.DEFAULT_BOLD);
                view.setTextColor(ThemeUtils.getColor(activity, R.attr.colorPrimary));
                view.setGravity(Gravity.CENTER);
                lp.topMargin = dp(16);
            }
            case AiBuilder.DONE -> {
                MaterialCardView card = card(R.attr.colorTertiaryContainer);
                view.setTextColor(ThemeUtils.getColor(activity, R.attr.colorOnTertiaryContainer));
                card.addView(view);
                container = card;
            }
            case AiBuilder.ERROR -> view.setTextColor(ThemeUtils.getColor(activity, R.attr.colorError));
            default -> view.setTextColor(ThemeUtils.getColor(activity, R.attr.colorOnSurfaceVariant));
        }
        views.put(entry, view);
        render(entry, view);
        transcript.addView(container, lp);
        while (transcript.getChildCount() > 300) transcript.removeViewAt(0);
        scrollDown();
    }

    @Override
    public void onEntryChanged(AiBuilder.Entry entry) {
        TextView view = views.get(entry);
        if (view != null) {
            render(entry, view);
            scrollDown();
        }
    }

    @Override
    public void onStateChanged() {
        boolean running = builder.isRunning();
        String round = builder.round() > 0 ? activity.getString(R.string.ai_builder_round, builder.round(),
                builder.maxRounds() >= AiBuilder.MAX_ROUNDS ? "∞" : String.valueOf(builder.maxRounds())) : "";
        statusText.setText(round.isEmpty() ? builder.status() : round + " · " + builder.status());
        progress.setVisibility(running ? View.VISIBLE : View.GONE);
        stopButton.setVisibility(running ? View.VISIBLE : View.GONE);
        continueButton.setVisibility(running ? View.GONE : View.VISIBLE);
    }

    private void render(AiBuilder.Entry entry, TextView view) {
        if (entry.kind == AiBuilder.COMMAND) {
            String out = entry.output == null ? "" : entry.output.trim();
            view.setText("$ " + entry.text + (out.isEmpty() ? "" : "\n" + out)
                    + (entry.exitCode == null ? "" : "\n[exit " + entry.exitCode + "]"));
        } else if (entry.kind == AiBuilder.DONE) {
            view.setText("✅ " + entry.text);
        } else {
            view.setText(entry.text);
        }
    }

    private MaterialCardView card(int colorAttr) {
        MaterialCardView card = new MaterialCardView(activity);
        card.setCardBackgroundColor(ThemeUtils.getColor(activity, colorAttr));
        card.setStrokeWidth(0);
        return card;
    }

    private void scrollDown() {
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.getResources().getDisplayMetrics());
    }
}
