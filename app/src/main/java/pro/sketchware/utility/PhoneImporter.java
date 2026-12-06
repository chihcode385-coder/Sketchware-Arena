package pro.sketchware.utility;

import android.content.ContentResolver;
import android.content.Context;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.util.Log;

import androidx.activity.result.ActivityResultCaller;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * Imports files (several at once) or a whole folder from the phone through the system file picker
 * (Storage Access Framework), into a folder of Sketchware. Must be created while the activity /
 * fragment is being created (it registers activity-result launchers).
 */
public final class PhoneImporter {

    private static final String TAG = "PhoneImporter";

    /** Optional content transformation (e.g. fix the package of imported Java files). */
    public interface Transformer {
        @NonNull
        byte[] transform(@NonNull File target, @NonNull byte[] content);
    }

    public interface Callback {
        /** Called on the main thread with the files written and the errors (if any). */
        void onImported(@NonNull List<File> files, @NonNull List<String> errors);
    }

    private final Supplier<Context> context;
    private final Supplier<File> targetFolder;
    private final Transformer transformer;
    private final Callback callback;
    private final ActivityResultLauncher<String[]> filesLauncher;
    private final ActivityResultLauncher<Uri> folderLauncher;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    public PhoneImporter(@NonNull ActivityResultCaller caller, @NonNull Supplier<Context> context,
                         @NonNull Supplier<File> targetFolder, @Nullable Transformer transformer, @NonNull Callback callback) {
        this.context = context;
        this.targetFolder = targetFolder;
        this.transformer = transformer;
        this.callback = callback;
        filesLauncher = caller.registerForActivityResult(new ActivityResultContracts.OpenMultipleDocuments(), uris -> {
            if (uris != null && !uris.isEmpty()) importUris(uris);
        });
        folderLauncher = caller.registerForActivityResult(new ActivityResultContracts.OpenDocumentTree(), uri -> {
            if (uri != null) importTree(uri);
        });
    }

    /** Opens the system picker to choose one or several files. */
    public void pickFiles(@Nullable String... mimeTypes) {
        filesLauncher.launch(mimeTypes == null || mimeTypes.length == 0 ? new String[]{"*/*"} : mimeTypes);
    }

    /** Opens the system picker to choose a folder (imported with everything inside). */
    public void pickFolder() {
        folderLauncher.launch(null);
    }

    private void importUris(List<Uri> uris) {
        File folder = targetFolder.get();
        Context ctx = context.get();
        new Thread(() -> {
            List<File> written = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            ContentResolver resolver = ctx.getContentResolver();
            for (Uri uri : uris) {
                String name = displayName(resolver, uri);
                try {
                    written.add(copy(resolver, uri, new File(folder, safeName(name))));
                } catch (Exception e) {
                    Log.e(TAG, "Import failed: " + uri, e);
                    errors.add(name + ": " + e.getMessage());
                }
            }
            mainHandler.post(() -> callback.onImported(written, errors));
        }, "PhoneImporter").start();
    }

    private void importTree(Uri treeUri) {
        File folder = targetFolder.get();
        Context ctx = context.get();
        new Thread(() -> {
            List<File> written = new ArrayList<>();
            List<String> errors = new ArrayList<>();
            ContentResolver resolver = ctx.getContentResolver();
            try {
                String rootId = DocumentsContract.getTreeDocumentId(treeUri);
                Uri rootDocument = DocumentsContract.buildDocumentUriUsingTree(treeUri, rootId);
                String rootName = displayName(resolver, rootDocument);
                File target = new File(folder, safeName(rootName));
                copyTree(resolver, treeUri, rootId, target, written, errors);
            } catch (Exception e) {
                Log.e(TAG, "Folder import failed", e);
                errors.add(e.toString());
            }
            mainHandler.post(() -> callback.onImported(written, errors));
        }, "PhoneImporter").start();
    }

    private void copyTree(ContentResolver resolver, Uri treeUri, String documentId, File target,
                          List<File> written, List<String> errors) {
        target.mkdirs();
        Uri children = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, documentId);
        try (Cursor cursor = resolver.query(children, new String[]{
                DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                DocumentsContract.Document.COLUMN_MIME_TYPE}, null, null, null)) {
            if (cursor == null) return;
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                String name = safeName(cursor.getString(1));
                String mime = cursor.getString(2);
                if (DocumentsContract.Document.MIME_TYPE_DIR.equals(mime)) {
                    copyTree(resolver, treeUri, id, new File(target, name), written, errors);
                } else {
                    try {
                        written.add(copy(resolver, DocumentsContract.buildDocumentUriUsingTree(treeUri, id), new File(target, name)));
                    } catch (Exception e) {
                        errors.add(name + ": " + e.getMessage());
                    }
                }
            }
        } catch (Exception e) {
            errors.add(target.getName() + ": " + e.getMessage());
        }
    }

    private File copy(ContentResolver resolver, Uri uri, File target) throws IOException {
        File parent = target.getParentFile();
        if (parent != null) parent.mkdirs();
        try (InputStream in = resolver.openInputStream(uri)) {
            if (in == null) throw new IOException("Cannot open " + uri);
            if (transformer != null) {
                ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                byte[] chunk = new byte[64 * 1024];
                int read;
                while ((read = in.read(chunk)) != -1) buffer.write(chunk, 0, read);
                byte[] data = transformer.transform(target, buffer.toByteArray());
                try (OutputStream out = new FileOutputStream(target)) {
                    out.write(data);
                }
            } else {
                try (OutputStream out = new FileOutputStream(target)) {
                    byte[] chunk = new byte[64 * 1024];
                    int read;
                    while ((read = in.read(chunk)) != -1) out.write(chunk, 0, read);
                }
            }
        }
        return target;
    }

    public static String displayName(ContentResolver resolver, Uri uri) {
        try (Cursor cursor = resolver.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (cursor != null && cursor.moveToFirst() && cursor.getString(0) != null) return cursor.getString(0);
        } catch (Exception ignored) {
        }
        String last = uri.getLastPathSegment();
        if (last == null) return "imported";
        int slash = last.lastIndexOf('/');
        int colon = last.lastIndexOf(':');
        return last.substring(Math.max(slash, colon) + 1);
    }

    private static String safeName(String name) {
        if (name == null || name.trim().isEmpty()) return "imported";
        return name.replace('/', '_').replace('\\', '_').trim();
    }
}
