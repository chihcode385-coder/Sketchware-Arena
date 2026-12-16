package pro.sketchware.ai;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.text.InputType;
import android.util.Base64;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import pro.sketchware.R;
import pro.sketchware.databinding.BottomSheetAiIconBinding;

/**
 * Generates app icons from a description with an image model ("AI Create" in the Icon Creator).
 * Its settings (provider, API key, model) are separate from the chat AI's ("AI Image settings"); when no key
 * was set here, the chat AI's key of the same provider is used.
 */
public final class AiImageGenerator {

    public enum Provider {
        OPENAI("OpenAI", "https://api.openai.com/v1", "gpt-image-2.6-flare"),
        GEMINI("Google Gemini", "https://generativelanguage.googleapis.com/v1beta", "gemini-3.1-flash-image"),
        CUSTOM("Custom (OpenAI-compatible)", "https://openrouter.ai/api/v1", "gpt-image-2.6-flare");

        public final String label;
        public final String defaultBaseUrl;
        public final String defaultModel;

        Provider(String label, String defaultBaseUrl, String defaultModel) {
            this.label = label;
            this.defaultBaseUrl = defaultBaseUrl;
            this.defaultModel = defaultModel;
        }
    }

    private static final String PREFS = "ai_image";
    /** the chat AI's settings (AiAssistant): their keys are used when no image key was set */
    private static final String CHAT_PREFS = "ai_assistant";
    private static final int ICON_SIZE = 256;

    private final Provider provider;
    private final String baseUrl;
    private final String model;
    private final String key;

    private AiImageGenerator(Provider provider, String baseUrl, String model, String key) {
        this.provider = provider;
        this.baseUrl = trimSlash(baseUrl);
        this.model = model;
        this.key = key;
    }

    // ------------------------------------------------------------------ settings

    private static Provider providerOf(String name) {
        try {
            return Provider.valueOf(name);
        } catch (Exception e) {
            return Provider.OPENAI;
        }
    }

    private static Provider selectedProvider(SharedPreferences prefs) {
        return providerOf(prefs.getString("provider", Provider.OPENAI.name()));
    }

    private static String keyOf(Context context, Provider provider) {
        String key = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("key_" + provider.name(), "");
        if (key.isEmpty() && provider != Provider.CUSTOM) {
            key = context.getSharedPreferences(CHAT_PREFS, Context.MODE_PRIVATE).getString("key_" + provider.name(), "");
        }
        return key;
    }

    /** The configured generator, or null if it has no API key yet. */
    @Nullable
    public static AiImageGenerator get(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        Provider provider = selectedProvider(prefs);
        String key = keyOf(context, provider);
        if (key.isEmpty() && provider != Provider.CUSTOM) return null;
        String model = prefs.getString("model_" + provider.name(), "");
        String base = prefs.getString("base_" + provider.name(), "");
        return new AiImageGenerator(provider, base.isEmpty() ? provider.defaultBaseUrl : base,
                model.isEmpty() ? provider.defaultModel : model, key);
    }

    /** "AI Image settings": the provider, API key, model (and the endpoint of a custom provider). */
    public static void showSettings(Activity activity, @Nullable Runnable onSaved) {
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final Provider[] selected = {selectedProvider(prefs)};

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        box.setPadding(pad, dp(activity, 8), pad, 0);

        MaterialButton providerButton = new MaterialButton(activity, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        box.addView(providerButton);
        String[] labels = new String[Provider.values().length];
        for (int i = 0; i < labels.length; i++) labels[i] = Provider.values()[i].label;

        TextInputLayout keyLayout = field(activity, box, activity.getString(R.string.ai_image_api_key));
        keyLayout.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        TextInputEditText keyInput = (TextInputEditText) keyLayout.getEditText();
        keyInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        TextInputLayout modelLayout = field(activity, box, activity.getString(R.string.ai_image_model));
        TextInputEditText modelInput = (TextInputEditText) modelLayout.getEditText();
        TextInputLayout baseLayout = field(activity, box, activity.getString(R.string.ai_image_base_url));
        TextInputEditText baseInput = (TextInputEditText) baseLayout.getEditText();

        Runnable load = () -> {
            Provider p = selected[0];
            providerButton.setText(activity.getString(R.string.ai_image_provider, p.label));
            keyInput.setText(prefs.getString("key_" + p.name(), ""));
            keyLayout.setHelperText(p == Provider.CUSTOM ? null : activity.getString(R.string.ai_image_key_helper));
            String model = prefs.getString("model_" + p.name(), "");
            modelInput.setText(model.isEmpty() ? p.defaultModel : model);
            String base = prefs.getString("base_" + p.name(), "");
            baseInput.setText(base.isEmpty() ? p.defaultBaseUrl : base);
            baseLayout.setVisibility(p == Provider.CUSTOM ? View.VISIBLE : View.GONE);
        };
        providerButton.setOnClickListener(v -> new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_image_settings)
                .setSingleChoiceItems(labels, selected[0].ordinal(), (d, which) -> {
                    selected[0] = Provider.values()[which];
                    load.run();
                    d.dismiss();
                })
                .show());
        load.run();

        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_image_settings)
                .setView(box)
                .setPositiveButton(R.string.ai_settings_save, (d, w) -> {
                    Provider p = selected[0];
                    prefs.edit()
                            .putString("provider", p.name())
                            .putString("key_" + p.name(), text(keyInput))
                            .putString("model_" + p.name(), text(modelInput))
                            .putString("base_" + p.name(), p == Provider.CUSTOM ? text(baseInput) : "")
                            .apply();
                    if (onSaved != null) onSaved.run();
                })
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    private static TextInputLayout field(Activity activity, LinearLayout box, String hint) {
        TextInputLayout layout = new TextInputLayout(activity);
        layout.setHint(hint);
        TextInputEditText input = new TextInputEditText(layout.getContext());
        input.setSingleLine(true);
        layout.addView(input);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(activity, 12);
        box.addView(layout, params);
        return layout;
    }

    // ------------------------------------------------------------------ the "AI Create" sheet

    /** The bottom sheet: description + "AI Image settings" beside it, Generate, a preview and "Use this icon". */
    public static void showCreateSheet(Activity activity, Consumer<Bitmap> onIcon) {
        showCreateSheet(activity, false, onIcon);
    }

    /** @param drawable an image for the project's drawables (512 px, transparent background) instead of a launcher icon */
    public static void showCreateSheet(Activity activity, boolean drawable, Consumer<Bitmap> onIcon) {
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        BottomSheetAiIconBinding binding = BottomSheetAiIconBinding.inflate(LayoutInflater.from(activity));
        if (drawable) {
            binding.description.setHint(R.string.ai_drawable_hint);
            binding.useIcon.setText(R.string.ai_drawable_use);
            android.view.ViewGroup parent = (android.view.ViewGroup) binding.providerInfo.getParent();
            int i = parent.indexOfChild(binding.providerInfo);
            if (i > 0 && parent.getChildAt(i - 1) instanceof android.widget.TextView t) t.setText(R.string.ai_drawable_title);
        }
        sheet.setContentView(binding.getRoot());
        sheet.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED);
        sheet.getBehavior().setSkipCollapsed(true);

        ExecutorService executor = Executors.newSingleThreadExecutor();
        final Bitmap[] result = {null};
        final boolean[] closed = {false};
        sheet.setOnDismissListener(d -> {
            closed[0] = true;
            executor.shutdownNow();
        });

        // without an image model (or by choice): the chat AI draws the icon as SVG / vector XML
        SharedPreferences iconPrefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        LinearLayout vectorBox = new LinearLayout(activity);
        vectorBox.setOrientation(LinearLayout.VERTICAL);
        vectorBox.setPadding(dp(activity, 16), dp(activity, 4), dp(activity, 16), 0);
        com.google.android.material.materialswitch.MaterialSwitch vectorSwitch =
                new com.google.android.material.materialswitch.MaterialSwitch(activity);
        vectorSwitch.setText(R.string.ai_icon_vector_mode);
        vectorBox.addView(vectorSwitch);
        com.google.android.material.chip.ChipGroup formats = new com.google.android.material.chip.ChipGroup(activity);
        formats.setSingleSelection(true);
        formats.setSelectionRequired(true);
        String savedFormat = iconPrefs.getString("vector_format", AiVectorIcon.SVG_FORMAT);
        for (String f : new String[]{AiVectorIcon.SVG_FORMAT, AiVectorIcon.XML_FORMAT}) {
            com.google.android.material.chip.Chip chip = new com.google.android.material.chip.Chip(activity);
            chip.setText(f.equals(AiVectorIcon.SVG_FORMAT) ? "SVG" : "Vector XML");
            chip.setTag(f);
            chip.setCheckable(true);
            chip.setChecked(f.equals(savedFormat));
            chip.setOnClickListener(c -> iconPrefs.edit().putString("vector_format", f).apply());
            formats.addView(chip);
        }
        vectorBox.addView(formats);
        android.view.ViewGroup previewFrame = (android.view.ViewGroup) binding.previewCard.getParent();
        android.view.ViewGroup sheetRoot = (android.view.ViewGroup) previewFrame.getParent();
        sheetRoot.addView(vectorBox, sheetRoot.indexOfChild(previewFrame));
        vectorSwitch.setChecked(iconPrefs.getBoolean("vector", false) || get(activity) == null);
        final String[] format = {savedFormat};

        Runnable updateInfo = () -> {
            AiImageGenerator generator = get(activity);
            boolean vector = vectorSwitch.isChecked() || generator == null;
            formats.setVisibility(vector ? View.VISIBLE : View.GONE);
            for (int i = 0; i < formats.getChildCount(); i++) {
                View c = formats.getChildAt(i);
                if (c instanceof com.google.android.material.chip.Chip chip && chip.isChecked()) format[0] = String.valueOf(chip.getTag());
            }
            if (vector) {
                AiClient client = AiAssistant.client(activity);
                binding.providerInfo.setText(client == null ? activity.getString(R.string.ai_icon_vector_no_ai)
                        : activity.getString(R.string.ai_icon_vector_info, client.provider.label + " · " + client.model));
            } else {
                binding.providerInfo.setText(generator.provider.label + " · " + generator.model);
            }
        };
        vectorSwitch.setOnCheckedChangeListener((b, checked) -> {
            iconPrefs.edit().putBoolean("vector", checked).apply();
            updateInfo.run();
        });
        formats.setOnCheckedStateChangeListener((g, ids) -> updateInfo.run());
        updateInfo.run();
        binding.settings.setOnClickListener(v -> showSettings(activity, updateInfo));

        binding.generate.setOnClickListener(v -> {
            String description = binding.description.getText() == null ? "" : binding.description.getText().toString().trim();
            if (description.isEmpty()) {
                binding.tilDescription.setError(activity.getString(R.string.ai_icon_description_empty));
                return;
            }
            binding.tilDescription.setError(null);
            AiImageGenerator generator = get(activity);
            boolean vector = vectorSwitch.isChecked() || generator == null;
            AiClient client = vector ? AiAssistant.client(activity) : null;
            if (vector && client == null) {
                AiAssistant.showSettings(activity, updateInfo);
                return;
            }
            if (client != null) client.maxTokens = Math.max(client.maxTokens, 8192);
            updateInfo.run();
            String chosenFormat = format[0];
            binding.generate.setEnabled(false);
            binding.useIcon.setEnabled(false);
            binding.progress.setVisibility(View.VISIBLE);
            binding.status.setVisibility(View.VISIBLE);
            binding.status.setText(vector ? activity.getString(R.string.ai_icon_vector_drawing, chosenFormat)
                    : activity.getString(R.string.ai_icon_generating));
            executor.execute(() -> {
                Bitmap bitmap = null;
                String error = null;
                try {
                    if (vector) {
                        bitmap = AiVectorIcon.generate(client, description, drawable, chosenFormat, drawable ? 512 : ICON_SIZE,
                                message -> activity.runOnUiThread(() -> {
                                    if (!closed[0]) binding.status.setText(activity.getString(R.string.ai_icon_vector_fixing, message));
                                }));
                    } else {
                        bitmap = drawable ? generator.generate(drawablePrompt(description), 512)
                                : generator.generate(iconPrompt(description));
                    }
                } catch (Exception e) {
                    error = e.getMessage() == null ? e.toString() : e.getMessage();
                }
                Bitmap finalBitmap = bitmap;
                String finalError = error;
                activity.runOnUiThread(() -> {
                    if (closed[0] || activity.isFinishing()) return;
                    binding.generate.setEnabled(true);
                    binding.progress.setVisibility(View.GONE);
                    if (finalBitmap != null) {
                        result[0] = finalBitmap;
                        binding.previewCard.setVisibility(View.VISIBLE);
                        binding.preview.setImageBitmap(finalBitmap);
                        binding.useIcon.setEnabled(true);
                        binding.generate.setText(R.string.ai_icon_regenerate);
                        binding.status.setVisibility(View.GONE);
                    } else {
                        binding.status.setText(activity.getString(R.string.ai_icon_failed, finalError));
                    }
                });
            });
        });
        binding.useIcon.setOnClickListener(v -> {
            if (result[0] == null) return;
            sheet.dismiss();
            onIcon.accept(result[0]);
        });
        sheet.show();
    }

    /** The description as an in-app image request (icon / illustration on a transparent background). */
    static String drawablePrompt(String description) {
        return "An image for use inside a mobile app: " + description + ". Square 1:1, centered subject, clean modern "
                + "style, plain transparent or pure white background, no text unless asked, no frame, no mockup.";
    }

    /** The description as a launcher-icon request. */
    public static String iconPrompt(String description) {
        return "An app launcher icon: " + description + ". Square 1:1 image, one simple centered subject that fills"
                + " most of the canvas, bold modern flat design, clean solid or gradient background that reaches all"
                + " edges, no text or letters unless asked, no rounded-corner frame, no device mockup, no border.";
    }

    // ------------------------------------------------------------------ generation (blocking: not on the main thread)

    @NonNull
    public Bitmap generate(String prompt) throws Exception {
        return generate(prompt, ICON_SIZE);
    }

    /** The image as a {@code size}×{@code size} bitmap (center square). */
    @NonNull
    public Bitmap generate(String prompt, int size) throws Exception {
        byte[] image = switch (provider) {
            case GEMINI -> gemini(prompt);
            case OPENAI, CUSTOM -> openAi(prompt);
        };
        Bitmap bitmap = BitmapFactory.decodeByteArray(image, 0, image.length);
        if (bitmap == null) throw new Exception("the response isn't an image");
        if (bitmap.getWidth() != size || bitmap.getHeight() != size) {
            // center square, scaled to the size the Icon Creator works with
            int side = Math.min(bitmap.getWidth(), bitmap.getHeight());
            Bitmap square = Bitmap.createBitmap(bitmap, (bitmap.getWidth() - side) / 2, (bitmap.getHeight() - side) / 2, side, side);
            Bitmap scaled = Bitmap.createScaledBitmap(square, size, size, true);
            if (square != bitmap) square.recycle();
            if (scaled != bitmap) bitmap.recycle();
            bitmap = scaled;
        }
        return bitmap;
    }

    /** POST {base}/images/generations (OpenAI and compatible APIs): b64_json or url. */
    private byte[] openAi(String prompt) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("prompt", prompt);
        body.put("n", 1);
        body.put("size", "1024x1024");
        String m = model.toLowerCase(java.util.Locale.ROOT);
        if (m.contains("gpt-image") || m.contains("chatgpt-image")) {
            body.put("quality", "medium");
        } else if (m.startsWith("dall-e")) {
            body.put("response_format", "b64_json");
        }
        JSONObject response = new JSONObject(post(baseUrl + "/images/generations", body.toString(),
                key.isEmpty() ? null : "Authorization", "Bearer " + key));
        JSONArray data = response.optJSONArray("data");
        if (data == null || data.length() == 0) throw new Exception("no image in the response: " + shorten(response.toString()));
        JSONObject first = data.getJSONObject(0);
        String b64 = first.optString("b64_json", "");
        if (!b64.isEmpty()) return Base64.decode(b64, Base64.DEFAULT);
        String url = first.optString("url", "");
        if (!url.isEmpty()) return download(url);
        throw new Exception("no image in the response: " + shorten(first.toString()));
    }

    /** Gemini image models: models/{model}:generateContent with the IMAGE modality → inlineData. */
    private byte[] gemini(String prompt) throws Exception {
        JSONObject body = new JSONObject()
                .put("contents", new JSONArray().put(new JSONObject()
                        .put("parts", new JSONArray().put(new JSONObject().put("text", prompt)))))
                .put("generationConfig", new JSONObject()
                        .put("responseModalities", new JSONArray().put("TEXT").put("IMAGE"))
                        .put("imageConfig", new JSONObject().put("aspectRatio", "1:1")));
        JSONObject response = new JSONObject(post(baseUrl + "/models/" + model + ":generateContent", body.toString(),
                "x-goog-api-key", key));
        JSONArray candidates = response.optJSONArray("candidates");
        StringBuilder text = new StringBuilder();
        if (candidates != null) {
            for (int c = 0; c < candidates.length(); c++) {
                JSONObject content = candidates.getJSONObject(c).optJSONObject("content");
                JSONArray parts = content == null ? null : content.optJSONArray("parts");
                if (parts == null) continue;
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject part = parts.getJSONObject(i);
                    JSONObject inline = part.optJSONObject("inlineData");
                    if (inline == null) inline = part.optJSONObject("inline_data");
                    if (inline != null && !inline.optString("data", "").isEmpty()) {
                        return Base64.decode(inline.getString("data"), Base64.DEFAULT);
                    }
                    text.append(part.optString("text", ""));
                }
            }
        }
        throw new Exception("no image in the response" + (text.length() > 0 ? ": " + shorten(text.toString()) : ": "
                + shorten(response.toString())));
    }

    private static String post(String url, String json, @Nullable String header, String value) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setConnectTimeout(30_000);
            // image models can take a minute or more
            connection.setReadTimeout(300_000);
            connection.setDoOutput(true);
            connection.setRequestProperty("Content-Type", "application/json");
            if (header != null) connection.setRequestProperty(header, value);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(json.getBytes(StandardCharsets.UTF_8));
            }
            int code = connection.getResponseCode();
            InputStream in = code >= 400 ? connection.getErrorStream() : connection.getInputStream();
            String text = in == null ? "" : new String(readAll(in), StandardCharsets.UTF_8);
            if (code >= 400) throw new Exception("HTTP " + code + ": " + errorMessage(text));
            return text;
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] download(String url) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(30_000);
            connection.setReadTimeout(120_000);
            if (connection.getResponseCode() >= 400) throw new Exception("HTTP " + connection.getResponseCode() + " downloading the image");
            try (InputStream in = connection.getInputStream()) {
                return readAll(in);
            }
        } finally {
            connection.disconnect();
        }
    }

    private static byte[] readAll(InputStream in) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[16384];
        int n;
        while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
        return out.toByteArray();
    }

    /** error.message of an API error, or the start of the body. */
    private static String errorMessage(String body) {
        try {
            JSONObject json = new JSONObject(body);
            JSONObject error = json.optJSONObject("error");
            if (error != null && !error.optString("message", "").isEmpty()) return error.getString("message");
        } catch (Exception ignored) {
        }
        return shorten(body);
    }

    private static String shorten(String s) {
        return s.length() > 300 ? s.substring(0, 300) + "…" : s;
    }

    private static String trimSlash(String s) {
        String v = s == null ? "" : s.trim();
        while (v.endsWith("/")) v = v.substring(0, v.length() - 1);
        return v;
    }

    private static String text(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString().trim();
    }

    private static int dp(Context context, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.getResources().getDisplayMetrics());
    }
}
