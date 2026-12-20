package pro.sketchware.ai;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.Pair;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.EditorInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.core.widget.NestedScrollView;

import com.besome.sketch.beans.ProjectFileBean;
import com.besome.sketch.beans.ViewBean;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.progressindicator.LinearProgressIndicator;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import a.a.a.MapUtils;
import a.a.a.jC;
import a.a.a.lC;
import pro.sketchware.R;
import pro.sketchware.utility.SketchwareUtil;

/**
 * The AI assistant: uses the user's own API key to explain build errors and logs, generate layouts
 * (Android XML → Sketchware views) and generate a screen's logic (Java → Sketchware blocks).
 */
public final class AiAssistant {

    private static final String PREFS = "ai_assistant";
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private AiAssistant() {
    }

    // ------------------------------------------------------------------ settings

    // ------------------------------------------------------------------ custom AIs

    /** An OpenAI-compatible endpoint added by the user ("Add AI" under Custom). */
    public static final class CustomAi {
        public String id;
        public String name;
        public String url;
        public String key;
        public String model;

        String selectionId() {
            return CUSTOM_PREFIX + id;
        }

        String label() {
            if (name != null && !name.trim().isEmpty()) return name.trim();
            try {
                String host = android.net.Uri.parse(url).getHost();
                if (host != null && !host.isEmpty()) return host;
            } catch (Exception ignored) {
            }
            return url;
        }
    }

    private static final String CUSTOM_PREFIX = "custom:";
    private static final String KEY_CUSTOM_AIS = "custom_ais";

    public static List<CustomAi> customAis(SharedPreferences prefs) {
        List<CustomAi> list = new ArrayList<>();
        try {
            org.json.JSONArray array = new org.json.JSONArray(prefs.getString(KEY_CUSTOM_AIS, "[]"));
            for (int i = 0; i < array.length(); i++) {
                org.json.JSONObject o = array.getJSONObject(i);
                CustomAi ai = new CustomAi();
                ai.id = o.optString("id");
                ai.name = o.optString("name");
                ai.url = o.optString("url");
                ai.key = o.optString("key");
                ai.model = o.optString("model");
                if (!ai.id.isEmpty()) list.add(ai);
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private static void saveCustomAis(SharedPreferences prefs, List<CustomAi> list) {
        org.json.JSONArray array = new org.json.JSONArray();
        for (CustomAi ai : list) {
            try {
                array.put(new org.json.JSONObject()
                        .put("id", ai.id)
                        .put("name", ai.name == null ? "" : ai.name)
                        .put("url", ai.url == null ? "" : ai.url)
                        .put("key", ai.key == null ? "" : ai.key)
                        .put("model", ai.model == null ? "" : ai.model));
            } catch (Exception ignored) {
            }
        }
        prefs.edit().putString(KEY_CUSTOM_AIS, array.toString()).apply();
    }

    @Nullable
    private static CustomAi findCustomAi(SharedPreferences prefs, String selectionId) {
        if (selectionId == null || !selectionId.startsWith(CUSTOM_PREFIX)) return null;
        String id = selectionId.substring(CUSTOM_PREFIX.length());
        for (CustomAi ai : customAis(prefs)) if (ai.id.equals(id)) return ai;
        return null;
    }

    private static AiClient.Provider providerOf(String selectionId) {
        if (selectionId != null && selectionId.startsWith(CUSTOM_PREFIX)) return AiClient.Provider.CUSTOM;
        try {
            return AiClient.Provider.valueOf(selectionId);
        } catch (Exception e) {
            return AiClient.Provider.OPENAI;
        }
    }

    // ------------------------------------------------------------------ settings

    /** The configured client, or null if no API key has been set up yet. */
    @Nullable
    public static AiClient client(Context context) {
        OfflineAi.init(context);
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String selection = prefs.getString("provider", AiClient.Provider.OPENAI.name());
        AiClient c = clientFor(prefs, selection);
        if (c == null) return null;
        // Sketchware Arena: the project's AI rules in every request, and the fallback provider
        c.systemExtra = AiRules.systemText(AiRules.current());
        String fallback = prefs.getString("fallback", "");
        if (!fallback.isEmpty() && !fallback.equals(selection)) {
            AiClient fb = clientFor(prefs, fallback);
            if (fb != null) {
                fb.systemExtra = c.systemExtra;
                c.fallback = fb;
            }
        }
        return c;
    }

    /** The client of a provider / custom AI id (without fallback), or null when it has no key. */
    @Nullable
    private static AiClient clientFor(SharedPreferences prefs, String selection) {
        if (selection.startsWith(CUSTOM_PREFIX)) {
            CustomAi ai = findCustomAi(prefs, selection);
            if (ai == null || ai.url == null || ai.url.trim().isEmpty()) return null;
            return new AiClient(AiClient.Provider.CUSTOM, ai.url, ai.model == null || ai.model.isEmpty()
                    ? AiClient.Provider.CUSTOM.defaultModel : ai.model, ai.key == null ? "" : ai.key);
        }
        AiClient.Provider provider = providerOf(selection);
        String key = prefs.getString("key_" + provider.name(), "");
        if (key.isEmpty() && provider != AiClient.Provider.CUSTOM && provider != AiClient.Provider.OFFLINE) return null;
        return new AiClient(provider, prefs.getString("base_" + provider.name(), provider.defaultBaseUrl),
                prefs.getString("model_" + provider.name(), provider.defaultModel), key);
    }

    public static void ensureConfigured(Activity activity, Runnable then) {
        if (client(activity) != null) then.run();
        else showSettings(activity, then);
    }

    public static void showSettings(Activity activity, @Nullable Runnable onSaved) {
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        final String[] selected = {prefs.getString("provider", AiClient.Provider.OPENAI.name())};
        if (!selected[0].startsWith(CUSTOM_PREFIX)) selected[0] = providerOf(selected[0]).name();
        else if (findCustomAi(prefs, selected[0]) == null) selected[0] = AiClient.Provider.OPENAI.name();

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        box.setPadding(pad, dp(activity, 8), pad, 0);
        MaterialButton providerButton = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        box.addView(providerButton);
        TextInputLayout keyLayout = field(activity, activity.getString(R.string.ai_settings_key));
        TextInputEditText key = (TextInputEditText) keyLayout.getEditText();
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyLayout.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        box.addView(keyLayout);
        // GitHub Copilot: the key is the GitHub token of a device login
        MaterialButton copilotLogin = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        copilotLogin.setText(R.string.ai_copilot_login);
        box.addView(copilotLogin);
        // Sketchware Arena: Offline AI: download the engine / a model and start it
        MaterialButton offlineSetup = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        offlineSetup.setText(R.string.offline_ai_setup);
        offlineSetup.setIconResource(R.drawable.ic_mtrl_downloading);
        box.addView(offlineSetup);
        // Sketchware Arena: Arena API: the key comes from platform.arena.ai
        MaterialButton arenaKey = new MaterialButton(activity, null, com.google.android.material.R.attr.materialButtonOutlinedStyle);
        arenaKey.setText(R.string.ai_arena_get_key);
        arenaKey.setIconResource(R.drawable.ic_mtrl_key);
        arenaKey.setOnClickListener(v -> {
            try {
                activity.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://platform.arena.ai/dashboard/keys")));
            } catch (Exception e) {
                SketchwareUtil.toast("https://platform.arena.ai/dashboard/keys");
            }
        });
        box.addView(arenaKey);
        TextInputLayout modelLayout = field(activity, activity.getString(R.string.ai_settings_model));
        TextInputEditText model = (TextInputEditText) modelLayout.getEditText();
        box.addView(modelLayout);
        // Sketchware Arena: whether the model reads images (pictures in the AI Agent)
        Runnable visionHint = () -> {
            AiClient.Provider p = providerOf(selected[0]);
            Boolean reads = AiClient.readsImages(p, text(model));
            modelLayout.setHelperText(reads == null ? null : activity.getString(reads ? R.string.ai_model_reads_images
                    : R.string.ai_model_text_only));
        };
        model.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
            }

            @Override
            public void afterTextChanged(android.text.Editable e) {
                visionHint.run();
            }
        });
        TextInputLayout baseLayout = field(activity, activity.getString(R.string.ai_settings_base_url));
        TextInputEditText base = (TextInputEditText) baseLayout.getEditText();
        box.addView(baseLayout);
        TextView status = new TextView(activity);
        status.setPadding(0, dp(activity, 6), 0, 0);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        box.addView(status);
        TextView privacy = new TextView(activity);
        privacy.setText(R.string.ai_settings_privacy);
        privacy.setAlpha(0.7f);
        privacy.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        privacy.setPadding(0, dp(activity, 6), 0, 0);
        box.addView(privacy);
        // Sketchware Arena: the provider used when this one fails (no credit, rate limit, no internet…)
        MaterialButton fallbackButton = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        fallbackButton.setAllCaps(false);
        Runnable fillFallback = () -> {
            String fb = prefs.getString("fallback", "");
            fallbackButton.setText(activity.getString(R.string.ai_fallback_button, fb.isEmpty()
                    ? activity.getString(R.string.ai_fallback_none) : selectionLabel(prefs, fb)));
        };
        fillFallback.run();
        fallbackButton.setOnClickListener(v -> pickFallback(activity, prefs, selected[0], fillFallback));
        box.addView(fallbackButton);
        // Sketchware Arena: the project's AI rules (when a project is open)
        if (AiRules.current() != null) {
            MaterialButton rulesButton = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
            rulesButton.setAllCaps(false);
            rulesButton.setText(R.string.ai_rules_title);
            rulesButton.setOnClickListener(v -> AiRules.edit(activity, AiRules.current()));
            box.addView(rulesButton);
        }

        Runnable fill = () -> {
            CustomAi custom = findCustomAi(prefs, selected[0]);
            if (custom != null) {
                providerButton.setText(activity.getString(R.string.ai_settings_provider, custom.label()));
                key.setText(custom.key);
                model.setText(custom.model);
                base.setText(custom.url);
                baseLayout.setVisibility(View.VISIBLE);
            } else {
                AiClient.Provider p = providerOf(selected[0]);
                providerButton.setText(activity.getString(R.string.ai_settings_provider, p.label));
                key.setText(prefs.getString("key_" + p.name(), ""));
                model.setText(prefs.getString("model_" + p.name(), p.defaultModel));
                base.setText(prefs.getString("base_" + p.name(), p.defaultBaseUrl));
                baseLayout.setVisibility(p == AiClient.Provider.CUSTOM || !prefs.getString("base_" + p.name(), p.defaultBaseUrl).equals(p.defaultBaseUrl)
                        ? View.VISIBLE : View.GONE);
            }
            keyLayout.setError(null);
            status.setText("");
            copilotLogin.setVisibility(custom == null && providerOf(selected[0]) == AiClient.Provider.COPILOT
                    ? View.VISIBLE : View.GONE);
            boolean offline = custom == null && providerOf(selected[0]) == AiClient.Provider.OFFLINE;
            offlineSetup.setVisibility(offline ? View.VISIBLE : View.GONE);
            keyLayout.setVisibility(offline ? View.GONE : View.VISIBLE);
            boolean arena = custom == null && providerOf(selected[0]) == AiClient.Provider.ARENA;
            arenaKey.setVisibility(arena ? View.VISIBLE : View.GONE);
            keyLayout.setHelperText(arena ? activity.getString(R.string.ai_arena_key_help) : null);
            visionHint.run();
        };
        fill.run();
        offlineSetup.setOnClickListener(v -> OfflineAi.showSheet(activity, () -> {
            model.setText(prefs.getString("model_OFFLINE", OfflineAi.DEFAULT_MODEL));
            key.setText("local");
        }));
        copilotLogin.setOnClickListener(v -> copilotDeviceLogin(activity, token -> {
            key.setText(token);
            if (text(model).isEmpty()) model.setText(AiClient.Provider.COPILOT.defaultModel);
            status.setText(R.string.ai_copilot_logged_in);
        }));
        providerButton.setOnClickListener(v -> showProviderPicker(activity, prefs, selected[0], id -> {
            selected[0] = id;
            fill.run();
        }, () -> {
            // the selected custom AI was edited or deleted
            if (selected[0].startsWith(CUSTOM_PREFIX) && findCustomAi(prefs, selected[0]) == null) {
                selected[0] = AiClient.Provider.OPENAI.name();
            }
            fill.run();
        }));
        modelLayout.setEndIconMode(TextInputLayout.END_ICON_CUSTOM);
        modelLayout.setEndIconDrawable(R.drawable.ic_mtrl_refresh);
        modelLayout.setEndIconContentDescription(activity.getString(R.string.ai_settings_list_models));
        modelLayout.setEndIconOnClickListener(v -> {
            AiClient probe = new AiClient(providerOf(selected[0]), text(base), text(model), text(key));
            status.setText(R.string.ai_settings_loading_models);
            new Thread(() -> {
                try {
                    List<String> models = probe.listModels();
                    MAIN.post(() -> {
                        status.setText("");
                        if (models.isEmpty()) {
                            status.setText(R.string.ai_settings_no_models);
                            return;
                        }
                        // Sketchware Arena: green / red dot per model (a tiny test request each)
                        ModelPicker.show(activity, probe, models, text(model), picked -> model.setText(picked));
                    });
                } catch (Exception e) {
                    MAIN.post(() -> status.setText(e.getMessage()));
                }
            }).start();
        });

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_settings_title)
                .setView(box)
                .setPositiveButton(R.string.ai_settings_save, null)
                .setNeutralButton(R.string.ai_settings_test, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        Runnable save = () -> {
            CustomAi custom = findCustomAi(prefs, selected[0]);
            if (custom != null) {
                List<CustomAi> all = customAis(prefs);
                for (CustomAi ai : all) {
                    if (ai.id.equals(custom.id)) {
                        ai.key = text(key);
                        ai.model = text(model);
                        if (!text(base).isEmpty()) ai.url = text(base);
                    }
                }
                saveCustomAis(prefs, all);
                prefs.edit().putString("provider", selected[0]).apply();
                return;
            }
            AiClient.Provider p = providerOf(selected[0]);
            prefs.edit()
                    .putString("provider", p.name())
                    .putString("key_" + p.name(), text(key))
                    .putString("model_" + p.name(), text(model).isEmpty() ? p.defaultModel : text(model))
                    .putString("base_" + p.name(), text(base).isEmpty() ? p.defaultBaseUrl : text(base))
                    .apply();
        };
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
                if (text(key).isEmpty() && providerOf(selected[0]) == AiClient.Provider.OFFLINE) key.setText("local");
                if (text(key).isEmpty() && providerOf(selected[0]) != AiClient.Provider.CUSTOM) {
                    keyLayout.setError(activity.getString(R.string.ai_settings_key_needed));
                    return;
                }
                save.run();
                dialog.dismiss();
                if (onSaved != null) onSaved.run();
            });
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
                AiClient test = new AiClient(providerOf(selected[0]), text(base), text(model), text(key));
                test.maxTokens = 20;
                status.setText(R.string.ai_settings_testing);
                new Thread(() -> {
                    try {
                        // Manus: checks the key (user.me) instead of starting a paid agent task
                        String answer = test.provider == AiClient.Provider.MANUS ? test.verifyKey()
                                : test.ask(null, "Reply with the single word: OK");
                        MAIN.post(() -> status.setText(activity.getString(R.string.ai_settings_works, answer.trim())));
                    } catch (Exception e) {
                        MAIN.post(() -> status.setText("❌ " + e.getMessage()));
                    }
                }).start();
            });
        });
        dialog.show();
    }

    /** Name of a provider / custom AI id. */
    private static String selectionLabel(SharedPreferences prefs, String id) {
        CustomAi custom = findCustomAi(prefs, id);
        if (custom != null) return custom.label();
        try {
            return AiClient.Provider.valueOf(id).label;
        } catch (Exception e) {
            return id;
        }
    }

    /** Sketchware Arena: picks the fallback provider among the configured ones (with a key). */
    private static void pickFallback(Activity activity, SharedPreferences prefs, String current, Runnable onPicked) {
        List<String> ids = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        ids.add("");
        labels.add(activity.getString(R.string.ai_fallback_none));
        for (AiClient.Provider p : AiClient.Provider.values()) {
            if (p.name().equals(current) || p == AiClient.Provider.CUSTOM) continue;
            boolean ready = p == AiClient.Provider.OFFLINE ? OfflineAi.engineInstalled()
                    : !prefs.getString("key_" + p.name(), "").isEmpty();
            if (!ready) continue;
            ids.add(p.name());
            labels.add(p.label + " · " + prefs.getString("model_" + p.name(), p.defaultModel));
        }
        for (CustomAi ai : customAis(prefs)) {
            if (ai.selectionId().equals(current)) continue;
            ids.add(ai.selectionId());
            labels.add(ai.label());
        }
        int checked = Math.max(0, ids.indexOf(prefs.getString("fallback", "")));
        new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_fallback_title)
                .setSingleChoiceItems(labels.toArray(new String[0]), checked, (d, which) -> {
                    prefs.edit().putString("fallback", ids.get(which)).apply();
                    d.dismiss();
                    onPicked.run();
                })
                .setMessage(null)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
        if (ids.size() == 1) SketchwareUtil.toast(activity.getString(R.string.ai_fallback_hint));
    }

    /**
     * Sketchware Arena: GitHub's device login for Copilot: shows the code, copies it, opens github.com/login/device and
     * waits until the user approves.
     */
    private static void copilotDeviceLogin(Activity activity, Consumer<String> onToken) {
        AtomicBoolean canceled = new AtomicBoolean();
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 24);
        box.setPadding(pad, dp(activity, 12), pad, 0);
        TextView message = new TextView(activity);
        message.setText(R.string.ai_copilot_starting);
        box.addView(message);
        TextView code = new TextView(activity);
        code.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30);
        code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        code.setGravity(Gravity.CENTER);
        code.setTextIsSelectable(true);
        code.setPadding(0, dp(activity, 16), 0, dp(activity, 16));
        box.addView(code);
        LinearProgressIndicator progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        box.addView(progress);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_copilot_title)
                .setView(box)
                .setPositiveButton(R.string.ai_copilot_open, null)
                .setNegativeButton(android.R.string.cancel, (d, w) -> canceled.set(true))
                .setCancelable(false)
                .create();
        String[] uri = {"https://github.com/login/device"};
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> openGithub(activity, uri[0], code.getText()));
        });
        dialog.show();
        new Thread(() -> {
            try {
                CopilotAuth.DeviceCode device = CopilotAuth.startLogin();
                uri[0] = device.verificationUri;
                MAIN.post(() -> {
                    if (!dialog.isShowing()) return;
                    code.setText(device.userCode);
                    message.setText(activity.getString(R.string.ai_copilot_message, device.verificationUri));
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(true);
                    openGithub(activity, device.verificationUri, device.userCode);
                });
                String token = CopilotAuth.waitForLogin(device, canceled::get);
                if (token == null) return;
                CopilotAuth.forget();
                MAIN.post(() -> {
                    if (dialog.isShowing()) dialog.dismiss();
                    onToken.accept(token);
                });
                // checks the account has Copilot (only a warning: the token itself is fine)
                try {
                    CopilotAuth.session(token);
                } catch (Exception e) {
                    MAIN.post(() -> SketchwareUtil.toastError(e.getMessage()));
                }
            } catch (Exception e) {
                MAIN.post(() -> {
                    if (canceled.get()) return;
                    progress.setVisibility(View.GONE);
                    message.setText("❌ " + e.getMessage());
                });
            }
        }).start();
    }

    private static void openGithub(Activity activity, String uri, CharSequence code) {
        ClipboardManager clipboard = (ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null && code != null && code.length() > 0) {
            clipboard.setPrimaryClip(ClipData.newPlainText("GitHub code", code));
        }
        try {
            activity.startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(uri)));
        } catch (Exception ignored) {
        }
    }

    /**
     * Provider list: the built-in providers, the user's own AIs right under DeepSeek, and "Add AI" under Custom.
     * Long press on an added AI: edit or delete it.
     */
    private static void showProviderPicker(Activity activity, SharedPreferences prefs, String current,
                                           Consumer<String> onPick, Runnable onCustomChanged) {
        NestedScrollView scroll = new NestedScrollView(activity);
        LinearLayout list = new LinearLayout(activity);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(activity, 8), 0, 0);
        scroll.addView(list);
        AlertDialog[] dialog = new AlertDialog[1];

        java.util.function.BiConsumer<String, String[]> addRow = (id, texts) -> {
            android.widget.CheckedTextView row = (android.widget.CheckedTextView) android.view.LayoutInflater.from(activity)
                    .inflate(android.R.layout.simple_list_item_single_choice, list, false);
            CharSequence label = texts[0];
            if (texts.length > 1 && texts[1] != null && !texts[1].isEmpty()) {
                android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(texts[0]).append('\n');
                int start = sb.length();
                sb.append(texts[1]);
                sb.setSpan(new android.text.style.RelativeSizeSpan(0.8f), start, sb.length(), 0);
                sb.setSpan(new android.text.style.ForegroundColorSpan(0x99888888), start, sb.length(), 0);
                label = sb;
                row.setSingleLine(false);
                row.setMinHeight(dp(activity, 56));
            }
            row.setText(label);
            row.setChecked(id.equals(current));
            row.setPadding(dp(activity, 24), row.getPaddingTop(), dp(activity, 16), row.getPaddingBottom());
            row.setOnClickListener(v -> {
                if (dialog[0] != null) dialog[0].dismiss();
                onPick.accept(id);
            });
            if (id.startsWith(CUSTOM_PREFIX)) {
                row.setOnLongClickListener(v -> {
                    CustomAi ai = findCustomAi(prefs, id);
                    if (ai == null) return true;
                    new pro.sketchware.utility.OptionsBottomSheet(activity)
                            .setTitle(ai.label())
                            .setSubtitle(ai.url)
                            .addOption(R.drawable.ic_mtrl_edit, activity.getString(R.string.ai_settings_custom_edit), null, () ->
                                    showCustomAiSheet(activity, prefs, ai, saved -> {
                                        if (dialog[0] != null) dialog[0].dismiss();
                                        onCustomChanged.run();
                                        showProviderPicker(activity, prefs, current, onPick, onCustomChanged);
                                    }))
                            .addOption(R.drawable.ic_mtrl_delete, activity.getString(R.string.ai_settings_custom_delete), null, () -> {
                                List<CustomAi> all = customAis(prefs);
                                all.removeIf(x -> x.id.equals(ai.id));
                                saveCustomAis(prefs, all);
                                if (id.equals(prefs.getString("provider", ""))) {
                                    prefs.edit().putString("provider", AiClient.Provider.OPENAI.name()).apply();
                                }
                                if (dialog[0] != null) dialog[0].dismiss();
                                onCustomChanged.run();
                                showProviderPicker(activity, prefs, id.equals(current) ? AiClient.Provider.OPENAI.name() : current,
                                        onPick, onCustomChanged);
                            })
                            .show();
                    return true;
                });
            }
            list.addView(row);
        };

        for (AiClient.Provider p : AiClient.Provider.values()) {
            addRow.accept(p.name(), new String[]{p.label});
            if (p == AiClient.Provider.DEEPSEEK) {
                for (CustomAi ai : customAis(prefs)) {
                    addRow.accept(ai.selectionId(), new String[]{ai.label(),
                            (ai.model == null || ai.model.isEmpty() ? "" : ai.model + " · ") + ai.url});
                }
            }
        }
        MaterialButton add = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        add.setText(R.string.ai_settings_add_ai);
        add.setIconResource(R.drawable.ic_mtrl_add);
        LinearLayout.LayoutParams addParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        addParams.leftMargin = dp(activity, 16);
        list.addView(add, addParams);
        add.setOnClickListener(v -> showCustomAiSheet(activity, prefs, null, saved -> {
            if (dialog[0] != null) dialog[0].dismiss();
            onPick.accept(saved.selectionId());
        }));
        TextView hint = new TextView(activity);
        hint.setText(R.string.ai_settings_custom_hint);
        hint.setAlpha(0.7f);
        hint.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        hint.setPadding(dp(activity, 24), 0, dp(activity, 24), dp(activity, 8));
        list.addView(hint);

        dialog[0] = new MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.ai_settings_choose_provider)
                .setView(scroll)
                .setNegativeButton(android.R.string.cancel, null)
                .show();
    }

    /** Bottom sheet to add (ai == null) or edit one of the user's own AIs. */
    private static void showCustomAiSheet(Activity activity, SharedPreferences prefs, @Nullable CustomAi ai,
                                          Consumer<CustomAi> onSaved) {
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(activity, 20);
        box.setPadding(pad, pad, pad, pad);
        TextView title = new TextView(activity);
        title.setText(ai == null ? R.string.ai_settings_add_ai : R.string.ai_settings_custom_edit);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        TextInputLayout urlLayout = field(activity, activity.getString(R.string.ai_settings_custom_url));
        TextInputEditText url = (TextInputEditText) urlLayout.getEditText();
        url.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlLayout.setHelperText(activity.getString(R.string.ai_settings_custom_url_help));
        box.addView(urlLayout);
        TextInputLayout keyLayout = field(activity, activity.getString(R.string.ai_settings_key));
        TextInputEditText key = (TextInputEditText) keyLayout.getEditText();
        key.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        keyLayout.setEndIconMode(TextInputLayout.END_ICON_PASSWORD_TOGGLE);
        box.addView(keyLayout);
        TextInputLayout modelLayout = field(activity, activity.getString(R.string.ai_settings_model));
        TextInputEditText model = (TextInputEditText) modelLayout.getEditText();
        box.addView(modelLayout);
        TextInputLayout nameLayout = field(activity, activity.getString(R.string.ai_settings_custom_name));
        TextInputEditText name = (TextInputEditText) nameLayout.getEditText();
        box.addView(nameLayout);
        if (ai != null) {
            url.setText(ai.url);
            key.setText(ai.key);
            model.setText(ai.model);
            name.setText(ai.name);
        }
        MaterialButton save = new MaterialButton(activity);
        save.setText(R.string.ai_settings_save);
        LinearLayout.LayoutParams saveParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        saveParams.topMargin = dp(activity, 16);
        box.addView(save, saveParams);
        save.setOnClickListener(v -> {
            String u = text(url);
            if (!u.startsWith("http://") && !u.startsWith("https://")) {
                urlLayout.setError(activity.getString(R.string.ai_settings_custom_url_invalid));
                return;
            }
            if (text(model).isEmpty()) {
                modelLayout.setError(activity.getString(R.string.ai_settings_custom_model_needed));
                return;
            }
            List<CustomAi> all = customAis(prefs);
            CustomAi target = null;
            if (ai != null) {
                for (CustomAi x : all) if (x.id.equals(ai.id)) target = x;
            }
            if (target == null) {
                target = new CustomAi();
                target.id = Long.toString(System.currentTimeMillis(), 36);
                all.add(target);
            }
            target.url = u;
            target.key = text(key);
            target.model = text(model);
            target.name = text(name);
            saveCustomAis(prefs, all);
            sheet.dismiss();
            onSaved.accept(target);
        });
        NestedScrollView scroll = new NestedScrollView(activity);
        scroll.addView(box);
        sheet.setContentView(scroll);
        sheet.show();
    }

    // ------------------------------------------------------------------ explain

    private static String language() {
        return Locale.getDefault().getDisplayLanguage(Locale.ENGLISH);
    }

    private static final String EXPLAIN_SYSTEM = "You are an expert Android developer helping a user of Sketchware Pro, "
            + "a block-based Android app builder that generates Java (or Kotlin) code, XML layouts and builds APKs on the phone "
            + "(aapt2, javac/ecj, d8/R8) or with Gradle. The user is not necessarily a programmer. Explain errors in plain words: "
            + "1) what went wrong, 2) the most likely cause in a Sketchware project (blocks, add-source-directly code, custom "
            + "views, libraries, permissions, resources), 3) concrete steps to fix it inside Sketchware. Quote the relevant line. "
            + "Be concise. Answer in %s.";

    /** Explains a build error / log / crash and lets the user ask follow-up questions. */
    public static void explain(Activity activity, String title, String log, @Nullable String context) {
        ensureConfigured(activity, () -> openExplainSheet(activity, title, log, context));
    }

    private static void openExplainSheet(Activity activity, String title, String log, @Nullable String context) {
        String trimmed = log.length() > 14000 ? log.substring(0, 4000) + "\n…\n" + log.substring(log.length() - 10000) : log;
        String system = String.format(Locale.US, EXPLAIN_SYSTEM, language());
        chatSheet(activity, activity.getString(R.string.ai_explain_title, title), system,
                AiClient.Message.user((context != null ? context + "\n\n" : "") + title + ":\n```\n" + trimmed + "\n```"), null, null);
    }

    /** Sketchware Arena: an extra button of {@link #chatSheet}: gets the AI's last answer (as written, Markdown). */
    public interface SheetAction {
        void run(String lastAnswer);
    }

    /** Opens {@link #chatSheet} once an AI is configured. */
    public static void chat(Activity activity, String heading, String system, AiClient.Message first,
                            @Nullable String actionLabel, @Nullable SheetAction action) {
        ensureConfigured(activity, () -> chatSheet(activity, heading, system, first, actionLabel, action));
    }

    /** The user's language for answers ("Arabic", "English"…). */
    public static String userLanguage() {
        return language();
    }

    /**
     * A chat in a bottom sheet: the answer to {@code first} streams in, then the user can ask follow-up questions.
     * {@code actionLabel}/{@code action}: an extra button (e.g. save, apply).
     */
    public static void chatSheet(Activity activity, String headingText, String system, AiClient.Message first,
                                 @Nullable String actionLabel, @Nullable SheetAction action) {
        AiClient client = client(activity);
        if (client == null) return;
        List<AiClient.Message> conversation = new ArrayList<>();
        conversation.add(first);

        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 20), dp(activity, 16), dp(activity, 20), dp(activity, 16));
        TextView heading = new TextView(activity);
        heading.setText(headingText);
        heading.setTextSize(TypedValue.COMPLEX_UNIT_SP, 18);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(heading);
        LinearProgressIndicator progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        box.addView(progress);
        NestedScrollView scroll = new NestedScrollView(activity);
        TextView answer = new TextView(activity);
        answer.setTextIsSelectable(true);
        answer.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        answer.setPadding(0, dp(activity, 8), 0, dp(activity, 8));
        scroll.addView(answer);
        box.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 360)));
        LinearLayout askRow = new LinearLayout(activity);
        askRow.setOrientation(LinearLayout.HORIZONTAL);
        askRow.setGravity(Gravity.CENTER_VERTICAL);
        TextInputLayout askLayout = field(activity, activity.getString(R.string.ai_explain_follow_up));
        TextInputEditText ask = (TextInputEditText) askLayout.getEditText();
        VoiceInput.attach(activity, askLayout);
        ask.setImeOptions(EditorInfo.IME_ACTION_SEND);
        askRow.addView(askLayout, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        MaterialButton send = new MaterialButton(activity);
        send.setText(R.string.ai_explain_send);
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendLp.setMarginStart(dp(activity, 8));
        askRow.addView(send, sendLp);
        box.addView(askRow);
        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        MaterialButton copy = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        copy.setText(R.string.ai_copy);
        MaterialButton settings = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
        settings.setText(R.string.ai_settings_title);
        actions.addView(copy);
        actions.addView(settings);
        MaterialButton extra = null;
        if (actionLabel != null && action != null) {
            extra = new MaterialButton(activity, null, androidx.appcompat.R.attr.borderlessButtonStyle);
            extra.setText(actionLabel);
            actions.addView(extra, 0);
        }
        box.addView(actions);
        sheet.setContentView(box);
        sheet.show();

        StringBuilder transcript = new StringBuilder();
        String[] lastAnswer = {""};
        Runnable[] run = new Runnable[1];
        run[0] = () -> {
            progress.setVisibility(View.VISIBLE);
            send.setEnabled(false);
            new Thread(() -> {
                String reply;
                boolean ok = true;
                try {
                    String prefix = transcript.length() > 0 ? transcript + "\n\n" : "";
                    StringBuilder partial = new StringBuilder();
                    reply = client.chatStream(system, conversation, piece -> {
                        partial.append(piece);
                        String shown = prefix + plain(partial.toString());
                        MAIN.post(() -> {
                            if (!sheet.isShowing()) return;
                            answer.setText(shown);
                            scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
                        });
                    }).trim();
                } catch (Exception e) {
                    reply = "❌ " + e.getMessage();
                    ok = false;
                }
                String finalReply = reply;
                boolean finalOk = ok;
                MAIN.post(() -> {
                    if (!sheet.isShowing()) return;
                    progress.setVisibility(View.GONE);
                    send.setEnabled(true);
                    if (finalOk) {
                        conversation.add(AiClient.Message.assistant(finalReply));
                        lastAnswer[0] = AiClient.stripThinking(finalReply).trim();
                    }
                    else if (conversation.size() > 1) conversation.remove(conversation.size() - 1);
                    if (transcript.length() > 0) transcript.append("\n\n");
                    transcript.append(plain(finalReply));
                    answer.setText(transcript);
                    scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
                });
            }).start();
        };
        Runnable sendQuestion = () -> {
            String q = text(ask);
            if (q.isEmpty() || !send.isEnabled()) return;
            ask.setText("");
            conversation.add(AiClient.Message.user(q));
            transcript.append("\n\n▶ ").append(q);
            answer.setText(transcript);
            run[0].run();
        };
        send.setOnClickListener(v -> sendQuestion.run());
        ask.setOnEditorActionListener((v, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_SEND) {
                sendQuestion.run();
                return true;
            }
            return false;
        });
        copy.setOnClickListener(v -> {
            ((ClipboardManager) activity.getSystemService(Context.CLIPBOARD_SERVICE))
                    .setPrimaryClip(ClipData.newPlainText("AI", transcript.toString()));
            SketchwareUtil.toast(activity.getString(R.string.ai_copied));
        });
        settings.setOnClickListener(v -> showSettings(activity, null));
        if (extra != null) extra.setOnClickListener(v -> {
            if (lastAnswer[0].isEmpty()) return;
            action.run(lastAnswer[0]);
        });
        run[0].run();
    }

    /** Light Markdown cleanup for a TextView. */
    /** Markdown answer as readable plain text. */
    public static String plainText(String markdown) {
        return plain(markdown);
    }

    static String plain(String markdown) {
        return markdown.replaceAll("(?m)^#{1,6}\\s*", "")
                .replaceAll("\\*\\*(.+?)\\*\\*", "$1")
                .replaceAll("(?m)^\\s*[*-] ", "• ");
    }

    // ------------------------------------------------------------------ generate layout

    private static final String LAYOUT_SYSTEM = "You write Android XML layouts for Sketchware Pro. Rules: output ONE complete layout "
            + "file in a ```xml block, nothing else. Use only framework widgets and these: LinearLayout, RelativeLayout, FrameLayout, "
            + "ScrollView, HorizontalScrollView, TextView, EditText, Button, ImageView, CheckBox, Switch, SeekBar, ProgressBar, "
            + "ListView, Spinner, WebView, CalendarView, RadioButton, RatingBar, VideoView, SearchView, "
            + "androidx.cardview.widget.CardView, androidx.recyclerview.widget.RecyclerView, androidx.viewpager.widget.ViewPager, "
            + "com.google.android.material.textfield.TextInputLayout, "
            + "com.google.android.material.floatingactionbutton.FloatingActionButton, "
            + "com.google.android.material.bottomnavigation.BottomNavigationView, com.google.android.material.tabs.TabLayout. "
            + "Prefer nested LinearLayouts (no ConstraintLayout). Give every view a short meaningful android:id (@+id/...). "
            + "Use dp/sp values and literal colors (#RRGGBB) or ?attr/ colors; literal strings, not @string. "
            + "Images: use @drawable/ only for names the user listed, otherwise leave android:src out.";

    public static void generateLayout(Activity activity, @Nullable String currentXml, @Nullable List<String> drawables,
                                      Consumer<String> onXml) {
        ensureConfigured(activity, () -> promptDialog(activity, activity.getString(R.string.ai_layout_title),
                activity.getString(R.string.ai_layout_hint), prompt -> {
                    StringBuilder user = new StringBuilder("Layout to create: ").append(prompt);
                    if (drawables != null && !drawables.isEmpty()) user.append("\n\nImages available: ").append(String.join(", ", drawables));
                    if (currentXml != null && currentXml.trim().length() > 40) {
                        user.append("\n\nThe screen currently has this layout, change or replace it as asked:\n```xml\n")
                                .append(currentXml.length() > 12000 ? currentXml.substring(0, 12000) : currentXml).append("\n```");
                    }
                    runWithProgress(activity, activity.getString(R.string.ai_generating), LAYOUT_SYSTEM, user.toString(), "xml", answer -> {
                        String xml = AiClient.extractCode(answer, "xml");
                        if (!xml.trim().startsWith("<")) {
                            showText(activity, activity.getString(R.string.ai_layout_title), answer);
                            return;
                        }
                        onXml.accept(xml);
                    });
                }));
    }

    /**
     * Sketchware Arena: a layout from a picture (screenshot, design, drawing): a vision model writes the XML,
     * the layout importer turns it into Sketchware views.
     */
    /** Sketchware Arena: a picked picture, scaled to ≤ 1280 px, as {mime, base64} for a vision request; null on error. */
    @Nullable
    public static String[] imageForAi(Context context, android.net.Uri uri) {
        try {
            android.graphics.BitmapFactory.Options bounds = new android.graphics.BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (java.io.InputStream in = context.getContentResolver().openInputStream(uri)) {
                android.graphics.BitmapFactory.decodeStream(in, null, bounds);
            }
            int sample = 1;
            while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1280) sample *= 2;
            android.graphics.BitmapFactory.Options opts = new android.graphics.BitmapFactory.Options();
            opts.inSampleSize = sample;
            android.graphics.Bitmap bitmap;
            try (java.io.InputStream in = context.getContentResolver().openInputStream(uri)) {
                bitmap = android.graphics.BitmapFactory.decodeStream(in, null, opts);
            }
            if (bitmap == null) return null;
            int max = Math.max(bitmap.getWidth(), bitmap.getHeight());
            if (max > 1280) {
                float f = 1280f / max;
                bitmap = android.graphics.Bitmap.createScaledBitmap(bitmap, Math.round(bitmap.getWidth() * f),
                        Math.round(bitmap.getHeight() * f), true);
            }
            java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
            bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 85, out);
            return new String[]{"image/jpeg", android.util.Base64.encodeToString(out.toByteArray(), android.util.Base64.NO_WRAP)};
        } catch (Exception e) {
            return null;
        }
    }

    public static void generateLayoutFromImage(Activity activity, String mime, String base64, @Nullable List<String> drawables,
                                               Consumer<String> onXml) {
        ensureConfigured(activity, () -> {
            StringBuilder user = new StringBuilder("Recreate the screen in this picture as an Android layout, as close "
                    + "as possible (structure, order, sizes, colors, texts, spacing). Use the texts you can read in it.");
            if (drawables != null && !drawables.isEmpty()) user.append("\n\nImages available: ").append(String.join(", ", drawables));
            runWithProgress(activity, activity.getString(R.string.ai_generating), LAYOUT_SYSTEM,
                    AiClient.Message.userWithImage(user.toString(), mime, base64), "xml", answer -> {
                        String xml = AiClient.extractCode(answer, "xml");
                        if (!xml.trim().startsWith("<")) {
                            showText(activity, activity.getString(R.string.ai_layout_image_title), answer);
                            return;
                        }
                        onXml.accept(xml);
                    });
        });
    }

    // ------------------------------------------------------------------ generate logic

    private static final String LOGIC_SYSTEM = "You write the Java logic of ONE Android Activity for Sketchware Pro; it is converted "
            + "into Sketchware blocks automatically. Output ONE complete Java file in a ```java block, nothing else. Rules: "
            + "class %1$s extends AppCompatActivity; package %2$s. Declare a private field for each view you use, named exactly "
            + "like its id, and assign it with findViewById(R.id.<id>) inside a method `private void initialize(Bundle _savedInstanceState)`. "
            + "onCreate calls super.onCreate, setContentView(R.layout.%3$s), initialize(_savedInstanceState) and initializeLogic(). "
            + "Register listeners inside initialize() with anonymous classes, e.g. button1.setOnClickListener(new View.OnClickListener() "
            + "{ @Override public void onClick(View _view) { ... } }). Startup code goes in `private void initializeLogic()`. "
            + "Reusable code goes in private void methods named with a leading underscore (_loadData). "
            + "Use simple statements Sketchware has blocks for (if/else, for/while loops, variables of type double/String/boolean/"
            + "HashMap<String, Object>, ArrayList<String>/ArrayList<Double>/ArrayList<HashMap<String, Object>>, setText, getText, "
            + "setVisibility, Toast.makeText(getApplicationContext(), \"...\", Toast.LENGTH_SHORT).show(), Intent + startActivity, "
            + "SharedPreferences, finish()). Use only the views that exist (listed below); don't invent ids. Keep it short and correct.";

    public static void generateLogic(Activity activity, String scId, ProjectFileBean screen, Consumer<String> onJava) {
        ensureConfigured(activity, () -> promptDialog(activity, activity.getString(R.string.ai_logic_title),
                activity.getString(R.string.ai_logic_hint, screen.getJavaName()), prompt -> {
                    String javaName = screen.getJavaName();
                    String className = javaName.endsWith(".java") ? javaName.substring(0, javaName.length() - 5) : javaName;
                    String layout = screen.getXmlName().replace(".xml", "");
                    String packageName = "com.my.newproject";
                    try {
                        HashMap<String, Object> metadata = lC.b(scId);
                        if (metadata != null) packageName = MapUtils.c(metadata, "my_sc_pkg_name");
                    } catch (Exception ignored) {
                    }
                    StringBuilder views = new StringBuilder();
                    try {
                        ArrayList<ViewBean> beans = jC.a(scId).d(screen.getXmlName());
                        if (beans != null) for (ViewBean v : beans) {
                            String type = v.convert != null && !v.convert.isEmpty() ? v.convert : ViewBean.getViewTypeName(v.type);
                            views.append("- ").append(v.id).append(" (").append(type);
                            if (v.text != null && v.text.text != null && !v.text.text.isEmpty()) {
                                String t = v.text.text.length() > 30 ? v.text.text.substring(0, 30) + "…" : v.text.text;
                                views.append(", text \"").append(t.replace('\n', ' ')).append('"');
                            }
                            views.append(")\n");
                        }
                    } catch (Exception ignored) {
                    }
                    StringBuilder variables = new StringBuilder();
                    try {
                        ArrayList<Pair<Integer, String>> vars = jC.a(scId).k(javaName);
                        if (vars != null) for (Pair<Integer, String> v : vars) variables.append(v.second).append(' ');
                    } catch (Exception ignored) {
                    }
                    String system = String.format(Locale.US, LOGIC_SYSTEM, className, packageName, layout);
                    String user = "What the screen should do: " + prompt + "\n\nViews in " + screen.getXmlName() + ":\n"
                            + (views.length() == 0 ? "(none)\n" : views)
                            + (variables.length() > 0 ? "\nExisting variables (reuse them): " + variables.toString().trim() : "");
                    runWithProgress(activity, activity.getString(R.string.ai_generating), system, user, "java", answer -> {
                        // still cut off after the continuations: close the open blocks so it can be converted
                        String java = AiClient.closeOpenBraces(AiClient.extractCode(answer, "java"));
                        if (!java.contains("class ")) {
                            showText(activity, activity.getString(R.string.ai_logic_title), answer);
                            return;
                        }
                        onJava.accept(java);
                    });
                }));
    }

    // ------------------------------------------------------------------ helpers

    public static void promptDialog(Activity activity, String title, String hint, Consumer<String> onPrompt) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 20), dp(activity, 8), dp(activity, 20), 0);
        TextInputLayout layout = field(activity, hint);
        TextInputEditText input = (TextInputEditText) layout.getEditText();
        input.setMinLines(3);
        input.setGravity(Gravity.TOP);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        SharedPreferences prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        input.setText(prefs.getString("last_prompt_" + title.hashCode(), ""));
        box.addView(layout);
        VoiceInput.attach(activity, layout);
        AiPrompts.attach(activity, layout);
        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(title)
                .setView(box)
                .setPositiveButton(R.string.ai_generate, null)
                .setNeutralButton(R.string.ai_settings_title, (d, w) -> showSettings(activity, null))
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String prompt = text(input);
            if (prompt.isEmpty()) {
                layout.setError(activity.getString(R.string.ai_prompt_empty));
                return;
            }
            prefs.edit().putString("last_prompt_" + title.hashCode(), prompt).apply();
            dialog.dismiss();
            onPrompt.accept(prompt);
        }));
        dialog.show();
    }

    /**
     * Runs the request in a dialog that shows what is happening: the steps (sending, waiting, writing,
     * extracting, applying), the answer while it is being written (streamed), its size and the time.
     */
    private static void runWithProgress(Activity activity, String message, String system, String user, Consumer<String> onAnswer) {
        runWithProgress(activity, message, system, user, null, onAnswer);
    }

    /** @param language code block language of the expected answer: cut-off answers are continued automatically */
    private static void runWithProgress(Activity activity, String message, String system, String user, @Nullable String language,
                                        Consumer<String> onAnswer) {
        runWithProgress(activity, message, system, AiClient.Message.user(user), language, onAnswer);
    }

    /** Sketchware Arena: public access for the AI tools (code tools, translation, AI Block…). */
    public static void run(Activity activity, String message, String system, AiClient.Message first, @Nullable String language,
                           Consumer<String> onAnswer) {
        ensureConfigured(activity, () -> runWithProgress(activity, message, system, first, language, onAnswer));
    }

    private static void runWithProgress(Activity activity, String message, String system, AiClient.Message first,
                                        @Nullable String language, Consumer<String> onAnswer) {
        AiClient client = client(activity);
        if (client == null) return;
        AtomicBoolean cancelled = new AtomicBoolean();
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(activity, 24), dp(activity, 8), dp(activity, 24), 0);
        LinearProgressIndicator progress = new LinearProgressIndicator(activity);
        progress.setIndeterminate(true);
        box.addView(progress);
        TextView status = new TextView(activity);
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        status.setTypeface(Typeface.DEFAULT_BOLD);
        status.setPadding(0, dp(activity, 10), 0, 0);
        box.addView(status);
        TextView steps = new TextView(activity);
        steps.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        steps.setLineSpacing(0, 1.15f);
        steps.setPadding(0, dp(activity, 6), 0, 0);
        box.addView(steps);
        TextView stats = new TextView(activity);
        stats.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        stats.setAlpha(0.7f);
        stats.setPadding(0, dp(activity, 6), 0, dp(activity, 4));
        box.addView(stats);
        NestedScrollView scroll = new NestedScrollView(activity);
        TextView live = new TextView(activity);
        live.setTypeface(Typeface.MONOSPACE);
        live.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        live.setTextIsSelectable(true);
        live.setPadding(dp(activity, 10), dp(activity, 8), dp(activity, 10), dp(activity, 8));
        live.setBackgroundColor(pro.sketchware.utility.ThemeUtils.getColor(activity, R.attr.colorSurfaceContainerHigh));
        live.setText(activity.getString(R.string.ai_live_placeholder));
        live.setAlpha(0.6f);
        scroll.addView(live);
        box.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(activity, 260)));

        String[] stepNames = {
                activity.getString(R.string.ai_step_send, client.provider.label, client.model == null ? client.provider.defaultModel : client.model),
                activity.getString(R.string.ai_step_wait),
                activity.getString(R.string.ai_step_write),
                activity.getString(R.string.ai_step_extract),
                activity.getString(R.string.ai_step_apply)};
        int[] step = {0};
        long started = System.currentTimeMillis();
        StringBuilder text = new StringBuilder();
        boolean[] uiPending = {false};
        boolean[] finished = {false};
        Runnable renderSteps = () -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < stepNames.length; i++) {
                sb.append(i < step[0] ? "✓  " : i == step[0] ? "▶  " : "○  ").append(stepNames[i]);
                if (i < stepNames.length - 1) sb.append('\n');
            }
            steps.setText(sb);
            status.setText(stepNames[Math.min(step[0], stepNames.length - 1)]);
        };
        Runnable renderText = () -> {
            uiPending[0] = false;
            String current;
            synchronized (text) {
                current = text.toString();
            }
            if (current.isEmpty()) return;
            boolean atBottom = scroll.getChildAt(0).getBottom() - (scroll.getHeight() + scroll.getScrollY()) < dp(activity, 48);
            live.setAlpha(1f);
            live.setText(current);
            if (atBottom) scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
        };
        Runnable[] tick = new Runnable[1];
        tick[0] = () -> {
            if (finished[0] || cancelled.get()) return;
            int chars;
            int lines;
            synchronized (text) {
                chars = text.length();
                lines = chars == 0 ? 0 : text.toString().split("\n", -1).length;
            }
            stats.setText(activity.getString(R.string.ai_live_stats, chars, lines, (System.currentTimeMillis() - started) / 1000f));
            MAIN.postDelayed(tick[0], 200);
        };
        renderSteps.run();
        tick[0].run();

        AlertDialog dialog = new MaterialAlertDialogBuilder(activity)
                .setTitle(message)
                .setView(box)
                .setCancelable(false)
                .setNegativeButton(android.R.string.cancel, (d, w) -> {
                    cancelled.set(true);
                    client.cancel();
                })
                .show();
        new Thread(() -> {
            String answer = null;
            String error = null;
            try {
                answer = client.askStreamComplete(system, first, language, new AiClient.StreamListener() {
                    @Override
                    public void onDelta(String piece) {
                        synchronized (text) {
                            text.append(piece);
                        }
                        MAIN.post(() -> {
                            if (step[0] < 2) {
                                step[0] = 2;
                                renderSteps.run();
                            }
                            if (!uiPending[0]) {
                                uiPending[0] = true;
                                MAIN.postDelayed(renderText, 80);
                            }
                        });
                    }

                    @Override
                    public void onStatus(String s) {
                        MAIN.post(() -> {
                            int newStep = switch (s) {
                                case "waiting" -> 1;
                                case "receiving" -> 2;
                                default -> 0;
                            };
                            if (newStep > step[0]) {
                                step[0] = newStep;
                                renderSteps.run();
                            }
                        });
                    }
                });
            } catch (Exception e) {
                error = e.getMessage();
            }
            String finalAnswer = answer;
            String finalError = error;
            MAIN.post(() -> {
                if (cancelled.get() || activity.isFinishing()) return;
                if (finalAnswer == null || finalAnswer.trim().isEmpty()) {
                    finished[0] = true;
                    dialog.dismiss();
                    new MaterialAlertDialogBuilder(activity)
                            .setTitle(R.string.ai_failed)
                            .setMessage(finalError != null ? finalError : activity.getString(R.string.ai_empty_answer))
                            .setPositiveButton(android.R.string.ok, null)
                            .setNeutralButton(R.string.ai_settings_title, (d, w) -> showSettings(activity, null))
                            .show();
                    return;
                }
                synchronized (text) {
                    text.setLength(0);
                    text.append(finalAnswer);
                }
                renderText.run();
                step[0] = 3;
                renderSteps.run();
                progress.setIndeterminate(false);
                progress.setProgress(100);
                MAIN.postDelayed(() -> {
                    if (cancelled.get() || activity.isFinishing()) return;
                    step[0] = 4;
                    renderSteps.run();
                    finished[0] = true;
                    stats.setText(activity.getString(R.string.ai_live_done, finalAnswer.length(),
                            (System.currentTimeMillis() - started) / 1000f));
                    MAIN.postDelayed(() -> {
                        if (activity.isFinishing()) return;
                        dialog.dismiss();
                        onAnswer.accept(finalAnswer);
                    }, 450);
                }, 350);
            });
        }, "ai-assistant").start();
    }

    public static void showText(Activity activity, String title, String text) {
        TextView view = new TextView(activity);
        view.setText(plain(text));
        view.setTextIsSelectable(true);
        view.setPadding(dp(activity, 24), dp(activity, 8), dp(activity, 24), 0);
        NestedScrollView scroll = new NestedScrollView(activity);
        scroll.addView(view);
        new MaterialAlertDialogBuilder(activity).setTitle(title).setView(scroll).setPositiveButton(android.R.string.ok, null).show();
    }

    private static TextInputLayout field(Activity activity, String hint) {
        TextInputLayout layout = new TextInputLayout(activity);
        layout.setHint(hint);
        TextInputEditText input = new TextInputEditText(layout.getContext());
        layout.addView(input);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(activity, 8);
        layout.setLayoutParams(lp);
        return layout;
    }

    private static String text(TextInputEditText input) {
        return input.getText() == null ? "" : input.getText().toString().trim();
    }

    private static int dp(Context context, int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, context.getResources().getDisplayMetrics());
    }
}
