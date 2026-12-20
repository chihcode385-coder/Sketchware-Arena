package pro.sketchware.ai.agent;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.MimeTypeMap;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.activity.ComponentActivity;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.FileProvider;
import androidx.exifinterface.media.ExifInterface;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

import pro.sketchware.R;
import pro.sketchware.ai.AiClient;
import pro.sketchware.utility.SketchwarePaths;
import pro.sketchware.utility.SketchwareUtil;

/**
 * Sketchware Arena — pictures the user sends to the AI Agent with a message (gallery or camera). Each one is kept as
 * a file in {@code .sketchware/agent_attachments/<sc_id>} (the AI can copy it into the project, e.g. as an icon) and
 * sent to vision models as a JPEG of at most {@link #MAX_SIDE} px.
 */
public final class AgentAttachments {

    public static final int MAX_IMAGES = 4;
    /** Pictures + files of one message. */
    public static final int MAX_ITEMS = 8;
    /** Text files up to this size are also put in the message (the AI reads them without a tool). */
    private static final long MAX_INLINE_TEXT = 48L << 10;
    private static final java.util.Set<String> TEXT_EXT = new java.util.HashSet<>(java.util.Arrays.asList(
            "txt", "md", "java", "kt", "kts", "xml", "json", "gradle", "properties", "pro", "csv", "tsv", "log", "html", "htm",
            "css", "js", "ts", "py", "sh", "bat", "yml", "yaml", "toml", "ini", "cfg", "conf", "c", "h", "cpp", "hpp", "cc",
            "swift", "dart", "go", "rs", "rb", "php", "sql", "smali", "gitignore", "env", "svg", "mk", "cmake", "lua", "srt"));
    /** Long side of the copy the model gets (bigger costs tokens without helping). */
    private static final int MAX_SIDE = 1568;
    private static final long MAX_BYTES = 30L << 20;

    /** One picture (the saved original, and what the model gets) or one file (saved copy, text preview). */
    public static final class Attachment {
        public final File file;
        public final int width;
        public final int height;
        final String jpegBase64;
        final Bitmap thumb;
        /** Files only: the name the user's file had, its type, and its text when it is a small text file. */
        @Nullable
        public final String originalName;
        @Nullable
        public final String mime;
        @Nullable
        final String text;

        Attachment(File file, int width, int height, String jpegBase64, Bitmap thumb) {
            this.file = file;
            this.width = width;
            this.height = height;
            this.jpegBase64 = jpegBase64;
            this.thumb = thumb;
            this.originalName = null;
            this.mime = null;
            this.text = null;
        }

        Attachment(File file, String originalName, @Nullable String mime, @Nullable String text) {
            this.file = file;
            this.width = 0;
            this.height = 0;
            this.jpegBase64 = null;
            this.thumb = null;
            this.originalName = originalName;
            this.mime = mime;
            this.text = text;
        }

        public boolean isImage() {
            return jpegBase64 != null;
        }

        public AiClient.Image image() {
            return new AiClient.Image("image/jpeg", jpegBase64, true);
        }
    }

    public interface Listener {
        /** The list changed (send button, warnings). {@code added}: a picture was just added. */
        void onAttachmentsChanged(boolean added);
    }

    private final ComponentActivity activity;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Attachment> items = new ArrayList<>();
    private final ActivityResultLauncher<PickVisualMediaRequest> pickImages;
    private final ActivityResultLauncher<Uri> takePicture;
    private final ActivityResultLauncher<String[]> pickFiles;
    @Nullable
    private File pendingPhoto;
    private String scId = "agent";
    @Nullable
    private Listener listener;
    private int loading;

    private HorizontalScrollView stripScroll;
    private LinearLayout strip;

    /** Call while the activity is being created (field initializer / before onStart): it registers the pickers. */
    public AgentAttachments(@NonNull ComponentActivity activity) {
        this.activity = activity;
        pickImages = activity.registerForActivityResult(new ActivityResultContracts.PickMultipleVisualMedia(MAX_IMAGES), uris -> {
            if (uris == null) return;
            for (Uri uri : uris) add(uri);
        });
        takePicture = activity.registerForActivityResult(new ActivityResultContracts.TakePicture(), ok -> {
            File photo = pendingPhoto;
            pendingPhoto = null;
            if (Boolean.TRUE.equals(ok) && photo != null && photo.length() > 0) add(Uri.fromFile(photo));
        });
        pickFiles = activity.registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
            if (uris == null) return;
            for (Uri uri : uris) addFile(uri);
        });
    }

    public void setProject(String scId, @Nullable Listener listener) {
        this.scId = scId == null || scId.isEmpty() ? "agent" : scId;
        this.listener = listener;
    }

    public boolean isEmpty() {
        return items.isEmpty();
    }

    public boolean isLoading() {
        return loading > 0;
    }

    public int size() {
        return items.size();
    }

    public boolean hasImages() {
        for (Attachment a : items) if (a.isImage()) return true;
        return false;
    }

    private int imageCount() {
        int n = 0;
        for (Attachment a : items) if (a.isImage()) n++;
        return n;
    }

    // ------------------------------------------------------------------ picking

    /** The attach button: gallery, camera or any file. */
    public void showPicker() {
        if (items.size() + loading >= MAX_ITEMS) {
            SketchwareUtil.toast(activity.getString(R.string.ai_attach_max_items, MAX_ITEMS));
            return;
        }
        new pro.sketchware.utility.OptionsBottomSheet(activity)
                .setTitle(activity.getString(R.string.ai_attach_title_any))
                .setSubtitle(activity.getString(R.string.ai_attach_subtitle_any))
                .addOption(R.drawable.ic_mtrl_file, activity.getString(R.string.ai_attach_files),
                        activity.getString(R.string.ai_attach_files_desc), this::pickAnyFiles)
                .addOption(R.drawable.ic_mtrl_image, activity.getString(R.string.ai_attach_gallery),
                        activity.getString(R.string.ai_attach_gallery_desc, MAX_IMAGES), this::pickFromGallery)
                .addOption(R.drawable.ic_mtrl_camera, activity.getString(R.string.ai_attach_camera),
                        activity.getString(R.string.ai_attach_camera_desc), this::takePhoto)
                .show();
    }

    private void pickFromGallery() {
        try {
            pickImages.launch(new PickVisualMediaRequest.Builder()
                    .setMediaType(ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE)
                    .build());
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    private void pickAnyFiles() {
        try {
            pickFiles.launch(new String[]{"*/*"});
        } catch (Exception e) {
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    private void takePhoto() {
        try {
            File dir = new File(folder(), ".camera");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            pendingPhoto = new File(dir, "photo_" + System.currentTimeMillis() + ".jpg");
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", pendingPhoto);
            takePicture.launch(uri);
        } catch (Exception e) {
            pendingPhoto = null;
            SketchwareUtil.toastError(String.valueOf(e.getMessage()));
        }
    }

    private File folder() {
        File dir = new File(SketchwarePaths.getRoot(), "agent_attachments/" + scId);
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        return dir;
    }

    /** Copies the picture into the project's attachment folder and makes the model's copy (background thread). */
    private void add(Uri uri) {
        if (items.size() + loading >= MAX_ITEMS) {
            SketchwareUtil.toast(activity.getString(R.string.ai_attach_max_items, MAX_ITEMS));
            return;
        }
        if (imageCount() + loading >= MAX_IMAGES) {
            SketchwareUtil.toast(activity.getString(R.string.ai_attach_max, MAX_IMAGES));
            return;
        }
        loading++;
        new Thread(() -> {
            Attachment a = null;
            String error = null;
            try {
                a = load(uri);
            } catch (Throwable t) {
                error = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            Attachment done = a;
            String err = error;
            main.post(() -> {
                loading--;
                if (done != null) {
                    items.add(done);
                    refreshStrip();
                    if (listener != null) listener.onAttachmentsChanged(true);
                } else {
                    SketchwareUtil.toastError(activity.getString(R.string.ai_attach_failed, err));
                }
            });
        }, "agent-attach").start();
    }

    /**
     * A file from the documents picker: pictures go the picture way (the AI sees them), everything else is copied
     * into the attachment folder and named in the message (small text files with their text).
     */
    private void addFile(Uri uri) {
        if (items.size() + loading >= MAX_ITEMS) {
            SketchwareUtil.toast(activity.getString(R.string.ai_attach_max_items, MAX_ITEMS));
            return;
        }
        String type = null;
        try {
            type = activity.getContentResolver().getType(uri);
        } catch (Exception ignored) {
        }
        if (type != null && type.startsWith("image/") && !type.contains("svg") && imageCount() + loading < MAX_IMAGES) {
            add(uri);
            return;
        }
        loading++;
        String mime = type;
        new Thread(() -> {
            Attachment a = null;
            String error = null;
            try {
                a = loadFile(uri, mime);
            } catch (Throwable t) {
                error = t.getMessage() == null ? t.toString() : t.getMessage();
            }
            Attachment done = a;
            String err = error;
            main.post(() -> {
                loading--;
                if (done != null) {
                    items.add(done);
                    refreshStrip();
                    if (listener != null) listener.onAttachmentsChanged(false);
                } else {
                    SketchwareUtil.toastError(activity.getString(R.string.ai_attach_file_failed, err));
                }
            });
        }, "agent-attach-file").start();
    }

    private String displayName(Uri uri) {
        String name = null;
        try (android.database.Cursor c = activity.getContentResolver().query(uri,
                new String[]{android.provider.OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (c != null && c.moveToFirst() && !c.isNull(0)) name = c.getString(0);
        } catch (Exception ignored) {
        }
        if (name == null || name.trim().isEmpty()) name = uri.getLastPathSegment();
        if (name == null || name.trim().isEmpty()) name = "file";
        int slash = name.lastIndexOf('/');
        if (slash >= 0) name = name.substring(slash + 1);
        return name.trim();
    }

    private Attachment loadFile(Uri uri, @Nullable String mime) throws Exception {
        String name = displayName(uri);
        String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (safe.length() > 120) safe = safe.substring(safe.length() - 120);
        File dir = new File(folder(), "files_" + System.currentTimeMillis());
        //noinspection ResultOfMethodCallIgnored
        dir.mkdirs();
        File out = new File(dir, safe.isEmpty() ? "file" : safe);
        long total = 0;
        try (InputStream in = activity.getContentResolver().openInputStream(uri); OutputStream os = new FileOutputStream(out)) {
            if (in == null) throw new java.io.IOException("can't open the file");
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                total += n;
                if (total > MAX_BYTES) throw new java.io.IOException(activity.getString(R.string.ai_attach_too_big));
                os.write(buffer, 0, n);
            }
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            //noinspection ResultOfMethodCallIgnored
            dir.delete();
            throw e;
        }
        String text = null;
        if (total <= MAX_INLINE_TEXT && looksLikeText(name, mime)) text = readText(out);
        return new Attachment(out, name, mime, text);
    }

    private static boolean looksLikeText(String name, @Nullable String mime) {
        if (mime != null && (mime.startsWith("text/") || mime.contains("json") || mime.contains("xml")
                || mime.contains("javascript") || mime.contains("x-sh"))) return true;
        String lower = name.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String ext = dot >= 0 ? lower.substring(dot + 1) : lower;
        return TEXT_EXT.contains(ext);
    }

    /** UTF-8 text of a small file, or null when it is binary. */
    @Nullable
    private static String readText(File f) {
        try (InputStream in = new java.io.FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buffer = new byte[16 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) bos.write(buffer, 0, n);
            byte[] bytes = bos.toByteArray();
            int zeros = 0;
            for (byte b : bytes) if (b == 0) zeros++;
            if (zeros > 0) return null;
            return new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    public static String formatSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", bytes / 1024f);
        return String.format(Locale.US, "%.1f MB", bytes / (1024f * 1024f));
    }

    private Attachment load(Uri uri) throws Exception {
        String mime = activity.getContentResolver().getType(uri);
        String ext = mime == null ? null : MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
        if (ext == null) {
            String path = uri.getLastPathSegment() == null ? "" : uri.getLastPathSegment();
            int dot = path.lastIndexOf('.');
            ext = dot >= 0 ? path.substring(dot + 1).toLowerCase(Locale.ROOT) : "jpg";
        }
        if (ext.equals("jpeg")) ext = "jpg";
        File out = new File(folder(), "image_" + System.currentTimeMillis() + "_" + (items.size() + 1) + "." + ext);
        long total = 0;
        try (InputStream in = activity.getContentResolver().openInputStream(uri); OutputStream os = new FileOutputStream(out)) {
            if (in == null) throw new java.io.IOException("can't open the picture");
            byte[] buffer = new byte[64 * 1024];
            int n;
            while ((n = in.read(buffer)) > 0) {
                total += n;
                if (total > MAX_BYTES) throw new java.io.IOException(activity.getString(R.string.ai_attach_too_big));
                os.write(buffer, 0, n);
            }
        } catch (Exception e) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw e;
        }
        // the camera's temporary file isn't needed anymore (the copy is in the folder)
        if ("file".equals(uri.getScheme()) && uri.getPath() != null && uri.getPath().contains("/.camera/")) {
            //noinspection ResultOfMethodCallIgnored
            new File(uri.getPath()).delete();
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(out.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            //noinspection ResultOfMethodCallIgnored
            out.delete();
            throw new java.io.IOException(activity.getString(R.string.ai_attach_not_image));
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= MAX_SIDE) sample *= 2;
        options.inSampleSize = sample;
        Bitmap bitmap = BitmapFactory.decodeFile(out.getAbsolutePath(), options);
        if (bitmap == null) throw new java.io.IOException(activity.getString(R.string.ai_attach_not_image));
        bitmap = rotated(bitmap, out);
        float scale = Math.min(1f, MAX_SIDE / (float) Math.max(bitmap.getWidth(), bitmap.getHeight()));
        if (scale < 1f) {
            Bitmap s = Bitmap.createScaledBitmap(bitmap, Math.round(bitmap.getWidth() * scale), Math.round(bitmap.getHeight() * scale), true);
            if (s != bitmap) bitmap.recycle();
            bitmap = s;
        }
        // transparent pixels become white in the JPEG (not black)
        Bitmap opaque = Bitmap.createBitmap(bitmap.getWidth(), bitmap.getHeight(), Bitmap.Config.ARGB_8888);
        android.graphics.Canvas canvas = new android.graphics.Canvas(opaque);
        canvas.drawColor(Color.WHITE);
        canvas.drawBitmap(bitmap, 0, 0, null);
        ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
        opaque.compress(Bitmap.CompressFormat.JPEG, 85, jpeg);
        opaque.recycle();
        int thumbSide = (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 160, activity.getResources().getDisplayMetrics());
        float ts = Math.min(1f, thumbSide / (float) Math.max(bitmap.getWidth(), bitmap.getHeight()));
        Bitmap thumb = Bitmap.createScaledBitmap(bitmap, Math.max(1, Math.round(bitmap.getWidth() * ts)),
                Math.max(1, Math.round(bitmap.getHeight() * ts)), true);
        if (thumb != bitmap) bitmap.recycle();
        return new Attachment(out, bounds.outWidth, bounds.outHeight, Base64.encodeToString(jpeg.toByteArray(), Base64.NO_WRAP), thumb);
    }

    private static Bitmap rotated(Bitmap bitmap, File file) {
        try {
            int o = new ExifInterface(file.getAbsolutePath()).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
            int degrees = switch (o) {
                case ExifInterface.ORIENTATION_ROTATE_90 -> 90;
                case ExifInterface.ORIENTATION_ROTATE_180 -> 180;
                case ExifInterface.ORIENTATION_ROTATE_270 -> 270;
                default -> 0;
            };
            if (degrees == 0) return bitmap;
            Matrix m = new Matrix();
            m.postRotate(degrees);
            Bitmap r = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(), bitmap.getHeight(), m, true);
            if (r != bitmap) bitmap.recycle();
            return r;
        } catch (Throwable t) {
            return bitmap;
        }
    }

    // ------------------------------------------------------------------ sending

    /** The pictures of the message being sent; the bar is emptied. */
    public List<Attachment> take() {
        List<Attachment> out = new ArrayList<>(items);
        items.clear();
        refreshStrip();
        if (listener != null) listener.onAttachmentsChanged(false);
        return out;
    }

    /** What the AI reads about the pictures (the paths stay in the chat, the images themselves aren't saved). */
    public static String describe(List<Attachment> all) {
        List<Attachment> list = new ArrayList<>();
        List<Attachment> files = new ArrayList<>();
        for (Attachment a : all) (a.isImage() ? list : files).add(a);
        return describeImages(list) + describeFiles(files);
    }

    private static String describeFiles(List<Attachment> files) {
        if (files.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n\n[The user attached ").append(files.size() == 1 ? "a file" : files.size() + " files")
                .append(" to this message (saved on the phone, read or copy them with your file tools / the terminal):\n");
        for (int i = 0; i < files.size(); i++) {
            Attachment a = files.get(i);
            sb.append(i + 1).append(". ").append(a.file.getAbsolutePath()).append(" (\"").append(a.originalName).append("\", ")
                    .append(formatSize(a.file.length()));
            if (a.mime != null) sb.append(", ").append(a.mime);
            sb.append(")\n");
        }
        for (Attachment a : files) {
            if (a.text == null) continue;
            sb.append("\n--- ").append(a.originalName).append(" ---\n").append(a.text);
            if (!a.text.endsWith("\n")) sb.append('\n');
            sb.append("--- end of ").append(a.originalName).append(" ---\n");
        }
        sb.append("Use them for what the user asks (e.g. code to add to the project, a library/archive to import, data or a "
                + "document to follow). Archives (zip, aar, jar, apk) can be listed or extracted in the terminal.]");
        return sb.toString();
    }

    private static String describeImages(List<Attachment> list) {
        if (list.isEmpty()) return "";
        StringBuilder sb = new StringBuilder("\n\n[The user attached ").append(list.size() == 1 ? "a picture" : list.size() + " pictures")
                .append(" to this message (if you can read images, they are attached in this order):\n");
        for (int i = 0; i < list.size(); i++) {
            Attachment a = list.get(i);
            sb.append(i + 1).append(". ").append(a.file.getAbsolutePath()).append(" (").append(a.width).append('×').append(a.height)
                    .append(" px)\n");
        }
        sb.append("Use them for what the user asks: e.g. a design to rebuild in layouts/, an error screenshot, or a picture to put "
                + "in the app (copy the file into the project's resources: drawable names are lowercase letters, digits and _).]");
        return sb.toString();
    }

    public static List<AiClient.Image> images(List<Attachment> list) {
        if (list.isEmpty()) return Collections.emptyList();
        List<AiClient.Image> out = new ArrayList<>(list.size());
        for (Attachment a : list) if (a.isImage()) out.add(a.image());
        return out;
    }

    // ------------------------------------------------------------------ views

    private int dp(float v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, activity.getResources().getDisplayMetrics());
    }

    /** The row of pictures above the message bar (hidden while empty). */
    public View stripView() {
        if (stripScroll != null) return stripScroll;
        stripScroll = new HorizontalScrollView(activity);
        stripScroll.setHorizontalScrollBarEnabled(false);
        stripScroll.setVisibility(View.GONE);
        strip = new LinearLayout(activity);
        strip.setPadding(dp(4), dp(6), dp(4), dp(2));
        stripScroll.addView(strip);
        return stripScroll;
    }

    private void refreshStrip() {
        if (strip == null) return;
        strip.removeAllViews();
        for (Attachment a : new ArrayList<>(items)) {
            if (!a.isImage()) {
                strip.addView(fileChip(a), fileChipParams());
                continue;
            }
            FrameLayout frame = new FrameLayout(activity);
            ImageView image = new ImageView(activity);
            image.setImageBitmap(a.thumb);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setClipToOutline(true);
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(dp(12));
            shape.setColor(0x22000000);
            image.setBackground(shape);
            image.setContentDescription(a.file.getName());
            image.setOnClickListener(v -> openImage(activity, a.file));
            frame.addView(image, new FrameLayout.LayoutParams(dp(68), dp(68)));
            ImageView remove = new ImageView(activity);
            remove.setImageResource(R.drawable.ic_mtrl_close);
            remove.setColorFilter(Color.WHITE);
            GradientDrawable circle = new GradientDrawable();
            circle.setShape(GradientDrawable.OVAL);
            circle.setColor(0xCC000000);
            remove.setBackground(circle);
            remove.setPadding(dp(3), dp(3), dp(3), dp(3));
            remove.setContentDescription(activity.getString(R.string.ai_attach_remove));
            remove.setOnClickListener(v -> {
                items.remove(a);
                //noinspection ResultOfMethodCallIgnored
                a.file.delete();
                refreshStrip();
                if (listener != null) listener.onAttachmentsChanged(false);
            });
            FrameLayout.LayoutParams rlp = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP | Gravity.END);
            rlp.setMargins(0, dp(3), dp(3), 0);
            frame.addView(remove, rlp);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(68), dp(68));
            lp.setMarginEnd(dp(8));
            strip.addView(frame, lp);
        }
        stripScroll.setVisibility(items.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private LinearLayout.LayoutParams fileChipParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(68));
        lp.setMarginEnd(dp(8));
        return lp;
    }

    /** A file in the bar: icon, name, size and a remove button. */
    private View fileChip(Attachment a) {
        LinearLayout chip = fileCard(activity, a.file, a.originalName, true);
        ImageView remove = new ImageView(activity);
        remove.setImageResource(R.drawable.ic_mtrl_close);
        remove.setColorFilter(Color.WHITE);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xCC000000);
        remove.setBackground(circle);
        remove.setPadding(dp(3), dp(3), dp(3), dp(3));
        remove.setContentDescription(activity.getString(R.string.ai_attach_remove_file));
        remove.setOnClickListener(v -> {
            items.remove(a);
            File dir = a.file.getParentFile();
            //noinspection ResultOfMethodCallIgnored
            a.file.delete();
            if (dir != null && dir.getName().startsWith("files_")) //noinspection ResultOfMethodCallIgnored
                dir.delete();
            refreshStrip();
            if (listener != null) listener.onAttachmentsChanged(false);
        });
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(22), dp(22));
        rlp.setMarginStart(dp(6));
        rlp.gravity = Gravity.TOP;
        chip.addView(remove, rlp);
        return chip;
    }

    /** A file as a small card (the bar and the user's bubble); tap opens it. */
    static LinearLayout fileCard(ComponentActivity activity, File f, @Nullable String name, boolean inBar) {
        float d = activity.getResources().getDisplayMetrics().density;
        LinearLayout card = new LinearLayout(activity);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding((int) (10 * d), (int) (6 * d), (int) (6 * d), (int) (6 * d));
        GradientDrawable shape = new GradientDrawable();
        shape.setCornerRadius(12 * d);
        shape.setColor(0x22000000);
        card.setBackground(shape);
        ImageView icon = new ImageView(activity);
        icon.setImageResource(R.drawable.ic_mtrl_file);
        icon.setColorFilter(0xFF607D8B);
        card.addView(icon, new LinearLayout.LayoutParams((int) (28 * d), (int) (28 * d)));
        LinearLayout texts = new LinearLayout(activity);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding((int) (8 * d), 0, 0, 0);
        android.widget.TextView title = new android.widget.TextView(activity);
        String label = name == null ? f.getName() : name;
        title.setText(label);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        title.setSingleLine(true);
        title.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        title.setMaxWidth((int) ((inBar ? 150 : 190) * d));
        title.setTextColor(0xFF37474F);
        texts.addView(title, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        android.widget.TextView size = new android.widget.TextView(activity);
        size.setText(f.isFile() ? formatSize(f.length()) : "—");
        size.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        size.setTextColor(0xFF78909C);
        texts.addView(size, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(texts, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.setContentDescription(label);
        card.setOnClickListener(v -> openFile(activity, f));
        return card;
    }

    private static boolean isImageFile(File f) {
        String n = f.getName().toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png") || n.endsWith(".webp") || n.endsWith(".gif")
                || n.endsWith(".bmp") || n.endsWith(".heic") || n.endsWith(".heif");
    }

    /** Opens a sent file with an app of the phone. */
    public static void openFile(ComponentActivity activity, File f) {
        try {
            String ext = MimeTypeMap.getFileExtensionFromUrl(Uri.fromFile(f).toString());
            String type = ext == null ? null : MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext.toLowerCase(Locale.ROOT));
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", f);
            android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(uri, type == null ? "*/*" : type).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(android.content.Intent.createChooser(intent, f.getName()));
        } catch (Exception e) {
            SketchwareUtil.toast(f.getAbsolutePath());
        }
    }

    /** Thumbnails of a sent message's pictures (in the user's bubble, also for a restored chat). */
    public static View thumbnails(ComponentActivity activity, List<File> files) {
        float density = activity.getResources().getDisplayMetrics().density;
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.END);
        int pictures = 0;
        for (File f : files) if (isImageFile(f)) pictures++;
        for (File f : files) {
            if (!isImageFile(f)) {
                LinearLayout card = fileCard(activity, f, null, false);
                LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                flp.setMarginStart((int) (4 * density));
                flp.bottomMargin = (int) (4 * density);
                flp.gravity = Gravity.CENTER_VERTICAL;
                row.addView(card, flp);
                continue;
            }
            Bitmap bitmap = decodeThumb(f, (int) (180 * density));
            ImageView image = new ImageView(activity);
            if (bitmap != null) image.setImageBitmap(bitmap);
            else image.setImageResource(R.drawable.ic_mtrl_image);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setClipToOutline(true);
            GradientDrawable shape = new GradientDrawable();
            shape.setCornerRadius(10 * density);
            shape.setColor(0x22000000);
            image.setBackground(shape);
            image.setContentDescription(f.getName());
            image.setOnClickListener(v -> openImage(activity, f));
            int side = (int) ((pictures == 1 ? 200 : 96) * density);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(side, pictures == 1 && bitmap != null
                    ? Math.min((int) (260 * density), Math.round(side * bitmap.getHeight() / (float) bitmap.getWidth())) : side);
            lp.setMarginStart((int) (4 * density));
            lp.bottomMargin = (int) (4 * density);
            row.addView(image, lp);
        }
        HorizontalScrollView scroll = new HorizontalScrollView(activity);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.addView(row, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    @Nullable
    private static Bitmap decodeThumb(File f, int side) {
        if (!f.isFile()) return null;
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeFile(f.getAbsolutePath(), bounds);
        if (bounds.outWidth <= 0) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        int sample = 1;
        while (Math.max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2;
        o.inSampleSize = sample;
        Bitmap b = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
        return b == null ? null : rotated(b, f);
    }

    /** Opens the picture in the phone's viewer. */
    public static void openImage(ComponentActivity activity, File f) {
        try {
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".provider", f);
            android.content.Intent intent = new android.content.Intent(android.content.Intent.ACTION_VIEW)
                    .setDataAndType(uri, "image/*").addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION);
            activity.startActivity(intent);
        } catch (Exception e) {
            SketchwareUtil.toast(f.getAbsolutePath());
        }
    }
}
