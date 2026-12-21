package com.besome.sketch.design;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.res.ColorStateList;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.google.android.material.divider.MaterialDivider;
import com.google.android.material.shape.MaterialShapeDrawable;
import com.google.android.material.shape.MaterialShapeUtils;
import com.google.android.material.shape.ShapeAppearanceModel;

import mod.hey.studios.util.Helper;
import pro.sketchware.R;
import pro.sketchware.databinding.DesignDrawerItemBinding;
import pro.sketchware.utility.SketchwareUtil;
import pro.sketchware.utility.ThemeUtils;
import pro.sketchware.utility.UI;

public class DesignDrawer extends LinearLayout {
    private final java.util.Map<Integer, DrawerItem> drawerItems = new java.util.HashMap<>();
    private boolean flutterMode;
    private boolean webMode;
    @SuppressLint("NonConstantResourceId")
    private final View.OnClickListener drawerItemClickListener = v -> {
        Activity activity = (Activity) getContext();
        if (!(activity instanceof DesignActivity designActivity)) return;
        int id = v.getId();

        if (id == R.id.item_library_manager) {
            designActivity.toLibraryManager();
        } else if (id == R.id.item_view_manager) {
            designActivity.toViewManager();
        } else if (id == R.id.item_image_manager) {
            designActivity.toImageManager();
        } else if (id == R.id.item_sound_manager) {
            designActivity.toSoundManager();
        } else if (id == R.id.item_font_manager) {
            designActivity.toFontManager();
        } else if (id == R.id.item_java_manager) {
            if (webMode) {
                // Sketchware Arena: web project — JavaScript / CSS files of the website
                pro.sketchware.web.WebFilesSheet.show(activity, DesignActivity.sc_id, null);
            } else {
                designActivity.toJavaManager();
            }
        } else if (id == R.id.item_resource_manager) {
            designActivity.toResourceManager();
        } else if (id == R.id.item_resource_editor) {
            designActivity.toResourceEditor();
        } else if (id == R.id.item_assets_manager) {
            designActivity.toAssetManager();
        } else if (id == R.id.item_permission_manager) {
            designActivity.toPermissionManager();
        } else if (id == R.id.item_appcompat_manager) {
            designActivity.toAppCompatInjectionManager();
        } else if (id == R.id.item_manifest_manager) {
            designActivity.toAndroidManifestManager();
        } else if (id == R.id.item_used_custom_blocks) {
            designActivity.toCustomBlocksViewer();
        } else if (id == R.id.item_code_shrinking_manager) {
            designActivity.toCodeShrinkingManager();
        } else if (id == R.id.item_show_src) {
            designActivity.toSourceCodeViewer();
        } else if (id == R.id.item_file_manager) {
            designActivity.toProjectFileManager();
        } else if (id == R.id.item_android_modules) {
            designActivity.toAndroidModules();
        } else if (id == R.id.item_apk_to_module) {
            designActivity.toApkToModule();
        } else if (id == R.id.item_xml_command_manager) {
            designActivity.toXMLCommandManager();
        } else if (id == R.id.item_logcat_reader) {
            designActivity.toLogReader();
        } else if (id == R.id.item_terminal_android) {
            designActivity.toTerminalAndroid();
        } else if (id == R.id.item_termux_terminal) {
            designActivity.startActivity(new android.content.Intent(designActivity, pro.sketchware.termux.TermuxTerminalActivity.class));
        } else if (id == R.id.item_ai_agent) {
            designActivity.toAiAgent();
        } else if (id == R.id.item_android_logcat) {
            designActivity.toAndroidLogcat();
        } else if (id == R.id.item_strings_translator) {
            designActivity.toStringsTranslator();
        } else if (id == R.id.item_emulator_apps) {
            designActivity.toEmulatorApps();
        } else if (id == R.id.item_dev_tools) {
            designActivity.startActivity(new android.content.Intent(designActivity, pro.sketchware.devtools.DevToolsActivity.class));
        } else if (id == R.id.item_collection_manager) {
            designActivity.toCollectionManager();
        } else {
            throw new IllegalArgumentException("Invalid item id: " + id);
        }
    };

    public DesignDrawer(Context context) {
        this(context, null);
    }

    @SuppressLint("NonConstantResourceId")
    public DesignDrawer(@NonNull Context context, @Nullable AttributeSet attrs) {
        super(context, attrs);
        setOrientation(VERTICAL);
        setFocusable(true);
        setClickable(true);

        ShapeAppearanceModel shape = ShapeAppearanceModel.builder()
                .setTopLeftCornerSize(SketchwareUtil.getDip(24))
                .setBottomLeftCornerSize(SketchwareUtil.getDip(24))
                .build();

        MaterialShapeDrawable background = new MaterialShapeDrawable(shape);
        background.setFillColor(ColorStateList.valueOf(ThemeUtils.getColor(context, R.attr.colorSurfaceContainerLow)));
        background.initializeElevationOverlay(context);
        setBackground(background);
        setElevation(3f);
        setPadding(0, 0, 0, SketchwareUtil.dpToPx(4));

        ScrollView scrollView = new ScrollView(context);
        scrollView.setFillViewport(true);
        scrollView.setClipToPadding(true);
        scrollView.setVerticalScrollBarEnabled(false);
        addView(scrollView, new LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));

        LinearLayout content = new LinearLayout(getContext());
        content.setOrientation(VERTICAL);
        /* ScrollView measures its child with FrameLayout.LayoutParams and gives a
         * param-less child MATCH_PARENT height, which caps the drawer to one screen
         * and leaves the remaining items below the scrollable area. */
        content.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        scrollView.addView(content);

        UI.addSystemWindowInsetToPadding(scrollView, false, true, false, true);
        UI.addSystemWindowInsetToPadding(this, false, false, true, false);

        addDrawerSubheaderItem(R.string.design_drawer_menu_title, content);
        addDrawerItem(R.id.item_library_manager, R.drawable.ic_mtrl_category, R.string.design_actionbar_title_library, R.string.design_drawer_menu_description_library, content);
        addDrawerItem(R.id.item_view_manager, R.drawable.ic_mtrl_devices, R.string.design_drawer_menu_title_view, R.string.design_drawer_menu_description_view, content);
        addDrawerItem(R.id.item_image_manager, R.drawable.ic_mtrl_image, R.string.design_actionbar_title_manager_image, R.string.design_drawer_menu_description_image, content);
        addDrawerItem(R.id.item_sound_manager, R.drawable.ic_mtrl_music, R.string.design_drawer_menu_title_sound, R.string.design_drawer_menu_description_sound, content);
        addDrawerItem(R.id.item_font_manager, R.drawable.ic_mtrl_font, R.string.design_drawer_menu_title_font, R.string.design_drawer_menu_description_font, content);
        addDrawerItem(R.id.item_java_manager, R.drawable.ic_mtrl_java, R.string.text_title_menu_java, R.string.text_subtitle_menu_java, content);
        addDrawerItem(R.id.item_resource_manager, R.drawable.ic_mtrl_folder, R.string.text_title_menu_resource, R.string.text_subtitle_menu_resource, content);
        addDrawerItem(R.id.item_resource_editor, R.drawable.ic_mtrl_folder_code, R.string.text_title_menu_resource_editor, R.string.text_subtitle_menu_resource_editor, content);
        addDrawerItem(R.id.item_assets_manager, R.drawable.ic_mtrl_file_present, R.string.text_title_menu_assets, R.string.text_subtitle_menu_assets, content);
        addDrawerItem(R.id.item_permission_manager, R.drawable.ic_mtrl_shield_check, R.string.text_title_menu_permission, R.string.text_subtitle_menu_permission, content);
        addDrawerItem(R.id.item_appcompat_manager, R.drawable.ic_mtrl_inject, R.string.design_drawer_menu_injection, R.string.design_drawer_menu_injection_subtitle, content);
        addDrawerItem(R.id.item_manifest_manager, R.drawable.ic_mtrl_deployed_code, R.string.design_drawer_menu_androidmanifest, R.string.design_drawer_menu_androidmanifest_subtitle, content);
        addDrawerItem(R.id.item_used_custom_blocks, R.drawable.ic_mtrl_block, R.string.design_drawer_menu_customblocks, R.string.design_drawer_menu_customblocks_subtitle, content);
        addDrawerItem(R.id.item_code_shrinking_manager, R.drawable.ic_mtrl_shield_lock, R.string.design_drawer_menu_proguard, R.string.design_drawer_menu_proguard_subtitle, content);
        addDrawerItem(R.id.item_show_src, R.drawable.ic_mtrl_frame_source, R.string.design_drawer_menu_title_source_code, R.string.design_drawer_menu_description_source_code, content);
        addDrawerItem(R.id.item_file_manager, R.drawable.ic_mtrl_folder_open, R.string.design_drawer_menu_file_manager, R.string.design_drawer_menu_file_manager_subtitle, content);
        addDrawerItem(R.id.item_android_modules, R.drawable.ic_mtrl_category, R.string.design_drawer_menu_android_modules, R.string.design_drawer_menu_android_modules_subtitle, content);
        addDrawerItem(R.id.item_apk_to_module, R.drawable.ic_mtrl_apk_document, R.string.apkmod_title, R.string.apkmod_drawer_subtitle, content);
        addDrawerItem(R.id.item_xml_command_manager, R.drawable.ic_mtrl_code, R.string.design_drawer_menu_title_xml_command, R.string.design_drawer_menu_description_xml_command, content);
        addDrawerItem(R.id.item_strings_translator, R.drawable.ic_mtrl_translate, R.string.strings_translate_title, R.string.design_drawer_menu_strings_translator_subtitle, content);
        addDrawerItem(R.id.item_logcat_reader, R.drawable.ic_mtrl_article, R.string.design_drawer_menu_title_logcat_reader, R.string.design_drawer_menu_subtitle_logcat_reader, content);
        addDrawerItem(R.id.item_android_logcat, R.drawable.ic_mtrl_bug_report, R.string.logcat_title, R.string.design_drawer_menu_android_logcat_subtitle, content);
        addDrawerItem(R.id.item_terminal_android, R.drawable.ic_mtrl_terminal, R.string.side_app_terminal_name, R.string.side_app_terminal_subtitle, content);
        addDrawerItem(R.id.item_termux_terminal, R.drawable.ic_mtrl_terminal, R.string.termux_title, R.string.termux_drawer_subtitle, content);
        addDrawerItem(R.id.item_ai_agent, R.drawable.ic_mtrl_ai, R.string.ai_agent_title, R.string.design_drawer_menu_ai_agent_subtitle, content);
        addDrawerItem(R.id.item_emulator_apps, R.drawable.ic_mtrl_android, R.string.emulator_title, R.string.emulator_subtitle, content);
        addDrawerItem(R.id.item_dev_tools, R.drawable.ic_mtrl_build, R.string.devtools_title, R.string.devtools_drawer_subtitle, content);

        // if you want to show text "Global", uncomment next line
        // addDrawerSubheaderItem(R.string.design_drawer_menu_bottom_title, this);
        addDrawerDivider(content);
        addDrawerItem(R.id.item_collection_manager, R.drawable.ic_mtrl_bookmark, R.string.design_drawer_menu_title_collection, R.string.design_drawer_menu_description_collection, content);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        MaterialShapeUtils.setParentAbsoluteElevation(this);
        applyProjectLanguage();
    }

    @Override
    public void setElevation(float elevation) {
        super.setElevation(elevation);
        MaterialShapeUtils.setElevation(this, elevation);
    }

    @Override
    protected void onMeasure(int widthSpec, int heightSpec) {
        int maxWidth = SketchwareUtil.dpToPx(300);
        switch (MeasureSpec.getMode(widthSpec)) {
            case MeasureSpec.EXACTLY:
                // nothing
                break;
            case MeasureSpec.AT_MOST:
                widthSpec = MeasureSpec.makeMeasureSpec(Math.min(MeasureSpec.getSize(widthSpec), maxWidth), MeasureSpec.EXACTLY);
                break;
            case MeasureSpec.UNSPECIFIED:
                widthSpec = MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.EXACTLY);
                break;
        }
        super.onMeasure(widthSpec, heightSpec);
    }

    private void addDrawerItem(int id, int iconResId, int titleResId, int descriptionResId, ViewGroup view) {
        DrawerItem drawerItem = new DrawerItem(getContext());
        drawerItem.setContent(iconResId, Helper.getResString(drawerItem, titleResId), Helper.getResString(drawerItem, descriptionResId));
        drawerItem.setOnClickListener(id, drawerItemClickListener);
        view.addView(drawerItem);
        drawerItems.put(id, drawerItem);
    }

    /**
     * Flutter projects: the pages work on the Flutter project (Library → pub.dev / Firebase / AdMob,
     * Java manager → Dart files, ...); AppCompat injection and XML commands don't apply and are hidden.
     */
    public void applyProjectLanguage() {
        boolean flutter = pro.sketchware.project.ProjectLanguage.isFlutter(DesignActivity.sc_id);
        boolean web = pro.sketchware.project.ProjectLanguage.isWeb(DesignActivity.sc_id);
        if (web != webMode) {
            webMode = web;
            // Sketchware Arena: web projects have no Android parts (manifest, permissions, libraries, AppCompat…)
            for (int id : new int[]{R.id.item_appcompat_manager, R.id.item_xml_command_manager, R.id.item_android_modules,
                    R.id.item_apk_to_module, R.id.item_library_manager, R.id.item_permission_manager,
                    R.id.item_manifest_manager, R.id.item_code_shrinking_manager, R.id.item_used_custom_blocks}) {
                DrawerItem item = drawerItems.get(id);
                if (item != null) item.setVisibility(web ? GONE : VISIBLE);
            }
            DrawerItem javaItem = drawerItems.get(R.id.item_java_manager);
            if (javaItem != null) {
                javaItem.setContent(web ? R.drawable.ic_mtrl_web : R.drawable.ic_mtrl_java,
                        Helper.getResString(javaItem, web ? R.string.web_files_title : R.string.text_title_menu_java),
                        Helper.getResString(javaItem, web ? R.string.web_files_desc : R.string.text_subtitle_menu_java));
            }
            if (web) return;
        }
        if (flutter == flutterMode) return;
        flutterMode = flutter;
        for (int id : new int[]{R.id.item_appcompat_manager, R.id.item_xml_command_manager, R.id.item_android_modules, R.id.item_apk_to_module}) {
            DrawerItem item = drawerItems.get(id);
            if (item != null) item.setVisibility(flutter ? GONE : VISIBLE);
        }
        DrawerItem library = drawerItems.get(R.id.item_library_manager);
        if (library != null) {
            library.setContent(R.drawable.ic_mtrl_category,
                    Helper.getResString(library, flutter ? R.string.flutter_library_title : R.string.design_actionbar_title_library),
                    Helper.getResString(library, flutter ? R.string.flutter_drawer_library_desc : R.string.design_drawer_menu_description_library));
        }
        DrawerItem java = drawerItems.get(R.id.item_java_manager);
        if (java != null) {
            java.setContent(flutter ? R.drawable.ic_mtrl_code : R.drawable.ic_mtrl_java,
                    Helper.getResString(java, flutter ? R.string.flutter_dart_manager_title : R.string.text_title_menu_java),
                    Helper.getResString(java, flutter ? R.string.flutter_dart_manager_desc : R.string.text_subtitle_menu_java));
        }
    }

    private void addDrawerSubheaderItem(@StringRes int subheaderResId, ViewGroup view) {
        TextView subheader = new TextView(getContext());
        subheader.setEllipsize(TextUtils.TruncateAt.END);
        subheader.setGravity(Gravity.CENTER_VERTICAL);
        subheader.setText(subheaderResId);

        LayoutParams textLp = new LayoutParams(LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textLp.topMargin = SketchwareUtil.dpToPx(8);
        textLp.bottomMargin = SketchwareUtil.dpToPx(8);
        textLp.setMarginStart(SketchwareUtil.dpToPx(20));

        subheader.setLayoutParams(textLp);
        view.addView(subheader);
    }

    private void addDrawerDivider(ViewGroup view) {
        MaterialDivider divider = new MaterialDivider(getContext());
        divider.setDividerInsetEnd(SketchwareUtil.dpToPx(20));
        divider.setDividerInsetStart(SketchwareUtil.dpToPx(20));

        LayoutParams dividerLp = new LayoutParams(LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        dividerLp.topMargin = SketchwareUtil.dpToPx(8);
        dividerLp.bottomMargin = SketchwareUtil.dpToPx(8);

        divider.setLayoutParams(dividerLp);
        view.addView(divider);
    }

    private static class DrawerItem extends LinearLayout {
        private final DesignDrawerItemBinding binding;

        public DrawerItem(Context context) {
            this(context, null);
        }

        public DrawerItem(Context context, AttributeSet attrs) {
            super(context, attrs);
            LayoutInflater inflater = LayoutInflater.from(context);
            binding = DesignDrawerItemBinding.inflate(inflater, this, true);
        }

        public void setContent(int iconResId, String rootTitleText, String subTitleText) {
            binding.imgIcon.setImageResource(iconResId);
            binding.tvRootTitle.setText(rootTitleText);
            binding.tvSubTitle.setText(subTitleText);
        }

        public void setOnClickListener(int id, OnClickListener listener) {
            binding.getRoot().setId(id);
            binding.getRoot().setOnClickListener(listener);
        }
    }
}
