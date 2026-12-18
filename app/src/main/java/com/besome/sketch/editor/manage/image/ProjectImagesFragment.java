package com.besome.sketch.editor.manage.image;

import android.app.Activity;
import android.content.ContentResolver;
import android.content.Intent;
import android.content.res.Configuration;
import android.database.Cursor;
import android.net.Uri;
import android.provider.DocumentsContract;
import android.graphics.Bitmap;
import android.graphics.PorterDuff;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuInflater;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.besome.sketch.beans.ProjectResourceBean;
import com.besome.sketch.editor.manage.image.ManageImageActivity;
import com.besome.sketch.editor.manage.common.AddResourceActivity;
import com.besome.sketch.editor.manage.common.ResourceType;
import com.bumptech.glide.Glide;
import com.bumptech.glide.load.engine.bitmap_recycle.BitmapPool;
import com.bumptech.glide.load.resource.bitmap.BitmapTransformation;
import com.bumptech.glide.load.MultiTransformation;
import com.bumptech.glide.load.resource.bitmap.CenterCrop;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.floatingactionbutton.FloatingActionButton;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.Map;
import java.util.Objects;

import a.a.a.iB;
import a.a.a.jC;
import a.a.a.kC;
import a.a.a.oB;
import a.a.a.qA;
import a.a.a.bB;

import pro.sketchware.R;
import pro.sketchware.activities.importicon.ImportIconActivity;
import pro.sketchware.databinding.FrManageImageListBinding;
import pro.sketchware.databinding.ManageImageListItemBinding;
import pro.sketchware.utility.FilePathUtil;
import pro.sketchware.utility.SvgUtils;

public class ProjectImagesFragment extends qA {

    private final FilePathUtil fpu = new FilePathUtil();
    public boolean isSelecting = false;
    public SvgUtils svgUtils;
    Map<Integer, Map<String, Object>> colorMap = new HashMap<>();
    private FrManageImageListBinding binding;
    private String sc_id;
    private ArrayList<ProjectResourceBean> images;
    private MaterialCardView actionButtonContainer;
    private FloatingActionButton fab;
    private String projectImagesDirectory = "";
    private Adapter adapter = null;
    private final ActivityResultLauncher<Intent> openImportIconActivity = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == Activity.RESULT_OK) {
            var data = result.getData();
            assert data != null;
            ProjectResourceBean icon = new ProjectResourceBean(
                    ProjectResourceBean.PROJECT_RES_TYPE_FILE,
                    data.getStringExtra("iconName"), data.getStringExtra("iconPath")
            );
            icon.savedPos = 2;
            icon.isNew = true;

            int selectedColor = data.getIntExtra("iconColor", -1);
            String selectedColorHex = data.getStringExtra("iconColorHex");
            addNewColorFilterInfo(selectedColorHex, selectedColor, images.size());

            addImage(icon);
            bB.a(requireActivity(), getString(R.string.design_manager_message_add_complete), bB.TOAST_NORMAL).show();
        }
    });
    private final ActivityResultLauncher<Intent> showAddImageDialog = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == Activity.RESULT_OK) {
            assert result.getData() != null;
            ArrayList<ProjectResourceBean> addedImages;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                addedImages = result.getData().getParcelableArrayListExtra("images", ProjectResourceBean.class);
            } else {
                addedImages = result.getData().getParcelableArrayListExtra("images");
            }
            images.addAll(addedImages);
            adapter.notifyItemRangeInserted(images.size() - addedImages.size(), addedImages.size());
            updateGuideVisibility();
            ((ManageImageActivity) requireActivity()).l().refreshData();
            bB.a(requireActivity(), getString(R.string.design_manager_message_add_complete), bB.TOAST_NORMAL).show();
            deletePendingImageImportFolder();
        } else {
            deletePendingImageImportFolder();
        }
    });
    private final ActivityResultLauncher<String[]> selectImages = registerForActivityResult(
            new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
                if (uris != null && !uris.isEmpty()) importImageUris(uris);
            });
    private final ActivityResultLauncher<Uri> selectImageFolder = registerForActivityResult(
            new ActivityResultContracts.OpenDocumentTree(), uri -> {
                if (uri != null) importImageFolder(uri);
            });
    private File pendingImageImportFolder;
    private final ActivityResultLauncher<Intent> showImageDetailsDialog = registerForActivityResult(new ActivityResultContracts.StartActivityForResult(), result -> {
        if (result.getResultCode() == Activity.RESULT_OK) {
            assert result.getData() != null;
            ProjectResourceBean editedImage;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                editedImage = result.getData().getParcelableExtra("image", ProjectResourceBean.class);
            } else {
                editedImage = result.getData().getParcelableExtra("image");
            }
            kC.z();
            for (ProjectResourceBean image : images) {
                if (image.resName.equals(editedImage.resName)) {
                    image.copy(editedImage);
                    adapter.notifyItemChanged(images.indexOf(image));
                    break;
                }
            }
            updateGuideVisibility();
            ((ManageImageActivity) requireActivity()).l().refreshData();
            bB.a(requireActivity(), getString(R.string.design_manager_message_edit_complete), bB.TOAST_NORMAL).show();
        }
    });

    public static void copyFile(String srcPath, String destPath) throws IOException {
        File srcFile = new File(srcPath);
        File destFile = new File(destPath);

        try (FileInputStream fis = new FileInputStream(srcFile);
             FileOutputStream fos = new FileOutputStream(destFile)) {
            byte[] buffer = new byte[1024];
            int length;
            while ((length = fis.read(buffer)) > 0) {
                fos.write(buffer, 0, length);
            }
        }
    }

    public ArrayList<ProjectResourceBean> d() {
        return images;
    }

    private void initialize() {
        sc_id = requireActivity().getIntent().getStringExtra("sc_id");
        projectImagesDirectory = jC.d(sc_id).l();
        ArrayList<ProjectResourceBean> arrayList = jC.d(sc_id).b;
        svgUtils = new SvgUtils(requireContext());
        svgUtils.initImageLoader();
        if (arrayList != null) {
            for (ProjectResourceBean next : arrayList) {
                if (next.flipVertical == 0) {
                    next.flipVertical = 1;
                }
                if (next.flipHorizontal == 0) {
                    next.flipHorizontal = 1;
                }
                next.savedPos = 0;
                images.add(next);
            }
        }
    }

    private void unselectAll() {
        for (ProjectResourceBean projectResourceBean : images) {
            projectResourceBean.isSelected = false;
        }
    }

    private void deleteSelected() {
        for (int i = images.size() - 1; i >= 0; i--) {
            if (images.get(i).isSelected) {
                images.remove(i);
            }
        }
        adapter.notifyDataSetChanged();
    }

    public void saveImages() {


        Path svgDir = Paths.get(fpu.getPathSvg(sc_id));
        try {
            if (!Files.exists(svgDir)) {
                Files.createDirectories(svgDir);
            }
        } catch (IOException error) {
            Log.d("ProjectImagesFragment.java", "Failed to create directory for saving svgs at: " + fpu.getPathResource(sc_id));
        }
        int index = 0;
        for (ProjectResourceBean image : images) {
            if (image.isNew || image.isEdited) {
                try {
                    String path;
                    if (image.savedPos == 0) {
                        path = a(image);
                    } else {
                        path = image.resFullName;
                    }


                    String str = projectImagesDirectory + File.separator + image.resName;
                    Log.d("svg", "full name : " + image.resFullName);
                    if (image.resFullName.endsWith(".svg")) {
                        // convert the svg to vectors
                        String svgPath = fpu.getSvgFullPath(sc_id, image.resName);
                        copyFile(path, svgPath);
                        svgUtils.convert(svgPath, projectImagesDirectory, readColorHex(index));
                    } else if (image.resFullName.endsWith(".xml")) {
                        // Vector drawable produced from a previously saved SVG.
                        // Regenerate it from the source SVG (covers renames and
                        // color-filter changes); the raster re-encoding below
                        // cannot read vector files.
                        String svgPath = fpu.getSvgFullPath(sc_id, image.resName);
                        if (new File(svgPath).exists()) {
                            svgUtils.convert(svgPath, projectImagesDirectory, readColorHex(index));
                        }
                    } else {
                        iB.a(path, image.isNinePatch() ? str + ".9.png" : str + ".png", image.rotate, image.flipHorizontal, image.flipVertical);
                    }
                } catch (Exception e) {
                    e.printStackTrace();
                }
            }
            index++;
        }
        for (int i = 0; i < images.size(); i++) {
            ProjectResourceBean image = images.get(i);
            if (image.isNew || image.isEdited) {

                // Determine the correct file extension based on image type
                String fileExtension;
                if (image.isNinePatch()) {
                    fileExtension = ".9.png";
                } else if (image.isSvg()) {
                    fileExtension = ".xml";
                } else {
                    fileExtension = ".png";
                }

                // Set the new ProjectResourceBean with the correct file extension
                images.set(i, new ProjectResourceBean(
                        ProjectResourceBean.PROJECT_RES_TYPE_FILE,
                        image.resName,
                        image.resName + fileExtension
                ));
            }
        }
        jC.d(sc_id).b(images);
        jC.d(sc_id).y();

        // This method is replaces not exist images to default_image, I removed it because it changes vector images to default_images
        // jC.a(sc_id).b(jC.d(sc_id));

        jC.a(sc_id).k();
    }

    /**
     * Color-filter hex for a list position, or {@code null} when the item has
     * no filter (no recoloring). {@code colorMap} only holds entries for
     * icon-imported items, so a missing entry must not crash the save.
     */
    private String readColorHex(int index) {
        Map<String, Object> colorItem = colorMap.get(index);
        if (colorItem == null) {
            return null;
        }
        String colorHex = (String) colorItem.get("colorHex");
        return colorHex != null ? colorHex : "#FFFFFF";
    }

    private void updateGuideVisibility() {
        if (images.isEmpty()) {
            binding.tvGuide.setVisibility(View.VISIBLE);
            binding.imageList.setVisibility(View.GONE);
        } else {
            binding.imageList.setVisibility(View.VISIBLE);
            binding.tvGuide.setVisibility(View.GONE);
        }
    }

    private void showAddImageDialog() {
        Intent intent = new Intent(requireContext(), AddResourceActivity.class);
        intent.putExtra(ResourceType.EXTRA_RESOURCE_TYPE, ResourceType.IMAGE.name());
        intent.putParcelableArrayListExtra("images", images);
        intent.putExtra("sc_id", sc_id);
        intent.putExtra("dir_path", projectImagesDirectory);
        showAddImageDialog.launch(intent);
    }

    private void showImageSourceSheet() {
        new pro.sketchware.utility.OptionsBottomSheet(requireContext())
                .setTitle(getString(R.string.image_manager_add_source_title))
                .setSubtitle(getString(R.string.image_manager_add_source_subtitle))
                .addOption(R.drawable.ic_mtrl_image, R.string.image_manager_choose_images,
                        R.string.image_manager_choose_images_desc, () -> selectImages.launch(new String[]{"image/*"}))
                .addOption(R.drawable.ic_mtrl_folder, R.string.image_manager_choose_folder,
                        R.string.image_manager_choose_folder_desc, () -> selectImageFolder.launch(null))
                .show();
    }

    private void importImageUris(List<Uri> uris) {
        final android.content.Context context = requireContext().getApplicationContext();
        File destination = new File(context.getCacheDir(), "image-manager-import-" + System.currentTimeMillis());
        pendingImageImportFolder = destination;
        new Thread(() -> {
            ArrayList<String> paths = new ArrayList<>();
            Set<String> names = new HashSet<>();
            for (int i = 0; i < uris.size(); i++) {
                Uri uri = uris.get(i);
                try {
                    String name = imageDisplayName(context.getContentResolver(), uri, i + 1);
                    String mime = context.getContentResolver().getType(uri);
                    if (!isSupportedImage(name, mime)) continue;
                    if (name.lastIndexOf('.') <= 0) name += imageExtensionForMime(mime);
                    File target = uniqueImageTarget(destination, name, names);
                    try (InputStream in = context.getContentResolver().openInputStream(uri);
                         FileOutputStream out = new FileOutputStream(target)) {
                        if (in == null) throw new IOException("Image could not be read");
                        byte[] buffer = new byte[64 * 1024];
                        int read;
                        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                    }
                    paths.add(target.getAbsolutePath());
                } catch (Exception e) {
                    Log.w("ImageManager", "Unable to copy selected image " + uri, e);
                }
            }
            postImageImportResult(destination, paths, null);
        }, "image-file-import").start();
    }

    private void importImageFolder(Uri treeUri) {
        final android.content.Context context = requireContext().getApplicationContext();
        File destination = new File(context.getCacheDir(), "image-manager-import-" + System.currentTimeMillis());
        pendingImageImportFolder = destination;
        new Thread(() -> {
            ArrayList<String> paths = new ArrayList<>();
            String failure = null;
            try {
                String rootId = DocumentsContract.getTreeDocumentId(treeUri);
                copyImageTree(context.getContentResolver(), treeUri, rootId, destination, paths, new HashSet<>());
            } catch (Exception e) {
                failure = e.getMessage();
            }
            postImageImportResult(destination, paths, failure);
        }, "image-folder-import").start();
    }

    private void postImageImportResult(File destination, ArrayList<String> paths, String failure) {
        if (!isAdded()) {
            deleteTree(destination);
            return;
        }
        requireActivity().runOnUiThread(() -> {
            if (!isAdded()) {
                deleteTree(destination);
                return;
            }
            if (failure != null) {
                Log.e("ImageManager", "Folder image import failed", new IOException(failure));
                deletePendingImageImportFolder();
                pro.sketchware.utility.SketchwareUtil.toastError(getString(R.string.image_manager_folder_import_failed));
                return;
            }
            if (paths.isEmpty()) {
                deletePendingImageImportFolder();
                pro.sketchware.utility.SketchwareUtil.toast(getString(R.string.image_manager_folder_no_images));
                return;
            }
            Intent intent = new Intent(requireContext(), AddResourceActivity.class);
            intent.putExtra(ResourceType.EXTRA_RESOURCE_TYPE, ResourceType.IMAGE.name());
            intent.putParcelableArrayListExtra("images", images);
            intent.putExtra("sc_id", sc_id);
            intent.putExtra("dir_path", projectImagesDirectory);
            intent.putStringArrayListExtra("picked_image_paths", paths);
            showAddImageDialog.launch(intent);
        });
    }

    private static String imageDisplayName(ContentResolver resolver, Uri uri, int index) {
        String name = null;
        try (Cursor cursor = resolver.query(uri, new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst()) name = cursor.getString(0);
        } catch (Exception ignored) { }
        if (name == null || name.trim().isEmpty()) {
            name = "image_" + index + imageExtensionForMime(resolver.getType(uri));
        }
        return name;
    }

    private void copyImageTree(ContentResolver resolver, Uri treeUri, String documentId, File destination,
                               ArrayList<String> paths, Set<String> usedNames) throws IOException {
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId);
        try (Cursor cursor = resolver.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (cursor == null) throw new IOException("The selected folder could not be read");
            while (cursor.moveToNext() && paths.size() < 1000) {
                String id = cursor.getString(0);
                String name = cursor.getString(1) == null ? "image" : cursor.getString(1);
                String mime = cursor.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    copyImageTree(resolver, treeUri, id, destination, paths, usedNames);
                } else if (isSupportedImage(name, mime)) {
                    if (name.lastIndexOf('.') <= 0) name += imageExtensionForMime(mime);
                    File target = uniqueImageTarget(destination, name, usedNames);
                    Uri source = DocumentsContract.buildDocumentUriUsingTree(treeUri, id);
                    try (InputStream in = resolver.openInputStream(source);
                         FileOutputStream out = new FileOutputStream(target)) {
                        if (in == null) throw new IOException("Image could not be read");
                        byte[] buffer = new byte[64 * 1024];
                        int read;
                        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
                        paths.add(target.getAbsolutePath());
                    } catch (Exception e) {
                        // Skip unreadable files; the other selected images can still be added.
                        Log.w("ImageManager", "Unable to copy image from selected folder: " + source, e);
                        target.delete();
                    }
                }
            }
        }
    }

    private static boolean isSupportedImage(String name, String mime) {
        String lower = name.toLowerCase(java.util.Locale.ROOT);
        return lower.endsWith(".png") || lower.endsWith(".jpg") || lower.endsWith(".jpeg")
                || lower.endsWith(".webp") || lower.endsWith(".gif") || lower.endsWith(".bmp")
                || lower.endsWith(".svg") || lower.endsWith(".9.png")
                || !imageExtensionForMime(mime).isEmpty();
    }

    @NonNull
    private static String imageExtensionForMime(@Nullable String mime) {
        if (mime == null) return "";
        return switch (mime.toLowerCase(java.util.Locale.ROOT)) {
            case "image/png" -> ".png";
            case "image/jpeg", "image/jpg" -> ".jpg";
            case "image/webp" -> ".webp";
            case "image/gif" -> ".gif";
            case "image/bmp", "image/x-bmp" -> ".bmp";
            case "image/svg+xml" -> ".svg";
            default -> "";
        };
    }

    private static File uniqueImageTarget(File folder, String sourceName, Set<String> usedNames) {
        folder.mkdirs();
        String safe = sourceName.replace('/', '_').replace('\\', '_').trim();
        if (safe.isEmpty()) safe = "image.png";
        String base = safe;
        String extension = "";
        int dot = safe.lastIndexOf('.');
        if (dot > 0) { base = safe.substring(0, dot); extension = safe.substring(dot); }
        String candidate = safe;
        int suffix = 2;
        while (!usedNames.add(candidate.toLowerCase(java.util.Locale.ROOT))) candidate = base + "_" + suffix++ + extension;
        return new File(folder, candidate);
    }

    private void deletePendingImageImportFolder() {
        if (pendingImageImportFolder != null) deleteTree(pendingImageImportFolder);
        pendingImageImportFolder = null;
    }

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) return;
        File[] children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        file.delete();
    }

    private void openImportIconActivity() {
        Intent intent = new Intent(requireActivity(), ImportIconActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra("sc_id", sc_id);
        intent.putStringArrayListExtra("imageNames", getAllImageNames());
        openImportIconActivity.launch(intent);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        if (savedInstanceState == null) {
            initialize();
        } else {
            sc_id = savedInstanceState.getString("sc_id");
            projectImagesDirectory = savedInstanceState.getString("dir_path");
            images = savedInstanceState.getParcelableArrayList("images");
        }
        // mkdirs
        new oB().f(projectImagesDirectory);
        adapter.notifyDataSetChanged();
        updateGuideVisibility();
    }

    @Override
    public void onConfigurationChanged(@NonNull Configuration configuration) {
        super.onConfigurationChanged(configuration);
        if (binding.imageList.getLayoutManager() instanceof GridLayoutManager manager) {
            manager.setSpanCount(ManageImageActivity.getImageGridColumnCount(requireContext()));
        }
        binding.imageList.requestLayout();
    }

    @Override
    public void onCreateOptionsMenu(@NonNull Menu menu, @NonNull MenuInflater inflater) {
        super.onCreateOptionsMenu(menu, inflater);
        inflater.inflate(R.menu.manage_image_menu, menu);
        menu.findItem(R.id.menu_image_delete).setVisible(!isSelecting);
        // Sketchware Arena: an image from a description (AI)
        menu.add(Menu.NONE, MENU_AI_IMAGE, Menu.NONE, R.string.ai_drawable_title)
                .setIcon(R.drawable.ic_mtrl_ai)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM);
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle savedInstanceState) {
        binding = FrManageImageListBinding.inflate(inflater, container, false);
        setHasOptionsMenu(true);
        images = new ArrayList<>();
        binding.imageList.setHasFixedSize(true);
        binding.imageList.setLayoutManager(new GridLayoutManager(requireActivity(), ManageImageActivity.getImageGridColumnCount(requireContext())));
        adapter = new Adapter(binding.imageList);
        binding.imageList.setAdapter(adapter);
        binding.tvGuide.setText(R.string.design_manager_image_description_guide_add_image);
        actionButtonContainer = requireActivity().findViewById(R.id.layout_btn_group);
        MaterialButton delete = requireActivity().findViewById(R.id.btn_delete);
        MaterialButton cancel = requireActivity().findViewById(R.id.btn_cancel);
        delete.setOnClickListener(view -> {
            if (isSelecting) {
                deleteSelected();
                a(false);
                updateGuideVisibility();
                bB.a(requireActivity(), getString(R.string.common_message_complete_delete), bB.TOAST_WARNING).show();
                fab.show();
            }
        });
        cancel.setOnClickListener(view -> {
            if (isSelecting) {
                a(false);
            }
        });
        fab = requireActivity().findViewById(R.id.fab);
        fab.setVisibility(View.VISIBLE);
        fab.setOnClickListener(view -> {
            a(false);
            showImageSourceSheet();
        });
        kC.z();
        return binding.getRoot();
    }

    @Override
    public void onDestroyView() {
        super.onDestroyView();
        if (binding != null) {
            binding.imageList.setAdapter(null);
        }
        binding = null;
        actionButtonContainer = null;
        fab = null;
    }

    @Override
    public boolean onOptionsItemSelected(@NonNull MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.menu_image_delete) {
            a(!isSelecting);
        } else if (id == R.id.menu_image_import) {
            openImportIconActivity();
        } else if (id == MENU_AI_IMAGE) {
            pro.sketchware.ai.AiImageGenerator.showCreateSheet(requireActivity(), true, this::addAiImage);
        }
        return super.onOptionsItemSelected(item);
    }

    @Override
    public void onSaveInstanceState(Bundle outState) {
        outState.putString("sc_id", sc_id);
        outState.putString("dir_path", projectImagesDirectory);
        outState.putParcelableArrayList("images", images);
        super.onSaveInstanceState(outState);
    }

    private void showImageDetailsDialog(ProjectResourceBean projectResourceBean) {
        Intent intent = new Intent(requireContext(), AddResourceActivity.class);
        intent.putParcelableArrayListExtra("images", images);
        intent.putExtra("sc_id", sc_id);
        intent.putExtra("dir_path", projectImagesDirectory);
        intent.putExtra("edit_target", projectResourceBean);
        showImageDetailsDialog.launch(intent);
    }

    private ArrayList<String> getAllImageNames() {
        ArrayList<String> names = new ArrayList<>();
        names.add("app_icon");
        for (ProjectResourceBean projectResourceBean : images) {
            names.add(projectResourceBean.resName);
        }
        return names;
    }

    public void a(ArrayList<ProjectResourceBean> arrayList) {
        ArrayList<ProjectResourceBean> imagesToAdd = new ArrayList<>();
        ArrayList<String> duplicateNames = new ArrayList<>();
        for (ProjectResourceBean next : arrayList) {
            String imageName = next.resName;
            if (isImageNameDuplicate(imageName)) {
                duplicateNames.add(imageName);
            } else {
                ProjectResourceBean image = new ProjectResourceBean(ProjectResourceBean.PROJECT_RES_TYPE_FILE, imageName, next.resFullName);
                image.savedPos = 1;
                image.isNew = true;
                image.rotate = 0;
                image.flipVertical = 1;
                image.flipHorizontal = 1;
                imagesToAdd.add(image);
            }
        }
        addImages(imagesToAdd);
        if (!duplicateNames.isEmpty()) {
            bB.a(requireActivity(), getString(R.string.common_message_name_unavailable) + "\n" +
                    "[" + String.join(", ", duplicateNames) + "]", bB.TOAST_WARNING).show();
        } else {
            bB.a(requireActivity(), getString(R.string.design_manager_message_import_complete), bB.TOAST_WARNING).show();
        }
        adapter.notifyDataSetChanged();
        updateGuideVisibility();
    }

    private boolean isImageNameDuplicate(String imageName) {
        for (ProjectResourceBean image : images) {
            if (image.resName.equals(imageName)) {
                return true;
            }
        }
        return false;
    }

    private String a(ProjectResourceBean projectResourceBean) {
        return projectImagesDirectory + File.separator + projectResourceBean.resFullName;
    }

    public void a(boolean isSelecting) {
        this.isSelecting = isSelecting;
        requireActivity().invalidateOptionsMenu();
        unselectAll();
        actionButtonContainer.setVisibility(this.isSelecting ? View.VISIBLE : View.GONE);
        adapter.notifyDataSetChanged();
    }

    private static final int MENU_AI_IMAGE = 0x5A11;

    /** Sketchware Arena: asks a resource name for the AI image and adds it like an imported icon (saved on Save). */
    private void addAiImage(android.graphics.Bitmap bitmap) {
        if (!isAdded()) return;
        java.util.Set<String> taken = new java.util.HashSet<>();
        for (ProjectResourceBean image : images) taken.add(image.resName);
        String suggested = "ai_image";
        for (int n = 1; taken.contains(suggested); n++) suggested = "ai_image_" + n;
        com.google.android.material.textfield.TextInputLayout layout = new com.google.android.material.textfield.TextInputLayout(requireContext());
        layout.setHint(getString(R.string.ai_drawable_name));
        com.google.android.material.textfield.TextInputEditText input = new com.google.android.material.textfield.TextInputEditText(layout.getContext());
        input.setSingleLine(true);
        input.setText(suggested);
        layout.addView(input);
        int pad = (int) (20 * getResources().getDisplayMetrics().density);
        android.widget.FrameLayout box = new android.widget.FrameLayout(requireContext());
        box.setPadding(pad, pad / 2, pad, 0);
        box.addView(layout);
        androidx.appcompat.app.AlertDialog dialog = new com.google.android.material.dialog.MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.ai_drawable_title)
                .setView(box)
                .setPositiveButton(R.string.common_word_save, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        dialog.setOnShowListener(d -> dialog.getButton(android.content.DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = input.getText() == null ? "" : input.getText().toString().trim();
            if (!name.matches("[a-z][a-z0-9_]*")) {
                layout.setError(getString(R.string.ai_drawable_name_invalid));
                return;
            }
            if (taken.contains(name)) {
                layout.setError(getString(R.string.ai_drawable_name_taken));
                return;
            }
            try {
                File temp = new File(requireContext().getCacheDir(), "ai_image_" + System.currentTimeMillis() + ".png");
                try (java.io.FileOutputStream out = new java.io.FileOutputStream(temp)) {
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out);
                }
                ProjectResourceBean image = new ProjectResourceBean(ProjectResourceBean.PROJECT_RES_TYPE_FILE, name, temp.getAbsolutePath());
                image.savedPos = 2;
                image.isNew = true;
                addImage(image);
                ((ManageImageActivity) requireActivity()).l().refreshData();
                dialog.dismiss();
                bB.a(requireActivity(), getString(R.string.design_manager_message_add_complete), bB.TOAST_NORMAL).show();
            } catch (Exception e) {
                layout.setError(String.valueOf(e.getMessage()));
            }
        }));
        dialog.show();
    }

    private void addImage(ProjectResourceBean projectResourceBean) {
        images.add(projectResourceBean);
        adapter.notifyDataSetChanged();
        adapter.notifyItemInserted(adapter.getItemCount());
        updateGuideVisibility();
    }

    private void addNewColorFilterInfo(String colorHex, int color, int forPosition) {
        Map<String, Object> colorItem1 = new HashMap<>();
        colorItem1.put("colorHex", colorHex);
        colorItem1.put("color", color);

        colorMap.put(forPosition, colorItem1);
        Log.d("color filter", "new color filter item at " + forPosition + ": " + colorHex + " " + color);
    }

    private void addImages(ArrayList<ProjectResourceBean> arrayList) {
        images.addAll(arrayList);
    }

    private class Adapter extends RecyclerView.Adapter<Adapter.ViewHolder> {
        public Adapter(RecyclerView recyclerView) {
            if (recyclerView.getLayoutManager() instanceof LinearLayoutManager) {
                recyclerView.addOnScrollListener(new RecyclerView.OnScrollListener() {
                    @Override
                    public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                        super.onScrolled(recyclerView, dx, dy);
                        if (dy > 2) {
                            if (fab.isEnabled()) {
                                fab.hide();
                            }
                        } else if (dy < -2) {
                            if (fab.isEnabled()) {
                                fab.show();
                            }
                        }
                    }
                });
            }
        }

        @Override
        public void onBindViewHolder(@NonNull ViewHolder holder, int position) {
            ProjectResourceBean image = images.get(position);

            holder.binding.deleteImgContainer.setVisibility(isSelecting ? View.VISIBLE : View.GONE);
            holder.binding.imgNinePatch.setVisibility(image.isNinePatch() ? View.VISIBLE : View.GONE);
            holder.binding.imgDelete.setImageResource(image.isSelected ? R.drawable.ic_checkmark_green_48dp
                    : R.drawable.ic_trashcan_white_48dp);
            holder.binding.chkSelect.setChecked(image.isSelected);
            holder.binding.tvImageName.setText(image.resName);

            if (colorMap.get(position) != null) {
                int color = Objects.requireNonNullElse((int) colorMap.get(position).get("color"), 0xFFFFFFFF);
                Log.d("Applying filter to " + position, String.valueOf(color));
                holder.binding.img.setColorFilter(color, PorterDuff.Mode.SRC_IN);
            } else {
                holder.binding.img.clearColorFilter();
            }

            if (svgUtils == null) {
                svgUtils = new SvgUtils(requireContext());
                svgUtils.initImageLoader();
            }

            if (image.resFullName.endsWith(".svg")) {
                svgUtils.loadImage(holder.binding.img, image.isNew ? image.resFullName : String.join(File.separator, projectImagesDirectory, image.resFullName));
            } else if (image.resFullName.endsWith(".xml")) {
                Log.d("loading converted vector: ", fpu.getSvgFullPath(sc_id, image.resName));
                svgUtils.loadImage(holder.binding.img, image.isNew ? image.resFullName : fpu.getSvgFullPath(sc_id, image.resName));
            } else {
                Glide.with(requireActivity())
                        .asBitmap()
                        .load(image.savedPos == 0 ? projectImagesDirectory + File.separator + image.resFullName
                                : images.get(position).resFullName)
                        .transform(new MultiTransformation<>(
                            new BitmapTransformation() {

                                final String ID = "my-transformation";
                                final byte[] ID_BYTES = ID.getBytes(StandardCharsets.UTF_8);

                                @Override
                                protected Bitmap transform(@NonNull BitmapPool pool, @NonNull Bitmap toTransform, int outWidth, int outHeight) {
                                    return iB.a(toTransform, image.rotate, image.flipHorizontal, image.flipVertical);
                                }

                                @Override
                                public void updateDiskCacheKey(@NonNull MessageDigest messageDigest) {
                                    messageDigest.update(ID_BYTES);
                                    byte[] orientationData = ByteBuffer.allocate(12)
                                            .putInt(image.rotate)
                                            .putInt(image.flipHorizontal)
                                            .putInt(image.flipVertical)
                                            .array();
                                    messageDigest.update(orientationData);
                                }
                            },
                            new CenterCrop()
                        ))
                        .signature(kC.n())
                        .error(R.drawable.ic_remove_grey600_24dp)
                        .into(holder.binding.img);
            }
        }

        @Override
        @NonNull
        public ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            ManageImageListItemBinding binding = ManageImageListItemBinding.inflate(LayoutInflater.from(parent.getContext()), parent, false);
            return new ViewHolder(binding);
        }

        @Override
        public int getItemCount() {
            return images.size();
        }

        private class ViewHolder extends RecyclerView.ViewHolder {
            private final ManageImageListItemBinding binding;

            public ViewHolder(@NonNull ManageImageListItemBinding binding) {
                super(binding.getRoot());
                this.binding = binding;

                binding.img.setOnClickListener(v -> {
                    if (!isSelecting) {
                        // Vector items are editable too: the dialog previews
                        // the source SVG and saveImages() regenerates the
                        // converted vector.
                        showImageDetailsDialog(images.get(getLayoutPosition()));
                    } else {
                        binding.chkSelect.setChecked(!binding.chkSelect.isChecked());
                        images.get(getLayoutPosition()).isSelected = binding.chkSelect.isChecked();
                        notifyItemChanged(getLayoutPosition());
                    }
                });

                binding.img.setOnLongClickListener(v -> {
                    a(true);
                    binding.chkSelect.setChecked(!binding.chkSelect.isChecked());
                    images.get(getLayoutPosition()).isSelected = binding.chkSelect.isChecked();
                    return true;
                });
            }
        }
    }
}