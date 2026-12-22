package pro.sketchware.inspector;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import pro.sketchware.apk.module.ApkDecompiler;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.content.ComponentName;
import android.content.Intent;
import android.content.ServiceConnection;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Serialized IPC/cache client. DEX/JADX work runs only inside InspectorCodeService. */
final class InstalledAppCode {
    static final ExecutorService WORKER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(null, r, "inspector-jadx", 8L << 20);
        t.setDaemon(true);
        return t;
    });
    private static final long MAX_CACHE = 16L << 20;
    private static final long MAX_CLASS = 1L << 20;

    static final class Result {
        final File file;
        final String code;
        Result(File file, String code) { this.file = file; this.code = code; }
    }

    /** Called only from WORKER. IPC carries a path/error, never a multi-MB Java source string. */
    static Result load(Context context, String pkg, String cls, boolean kotlin) throws Exception {
        if (Looper.myLooper() == Looper.getMainLooper()) throw new IllegalStateException("Use the code worker");
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> path = new AtomicReference<>();
        AtomicReference<String> failure = new AtomicReference<>();
        java.util.concurrent.atomic.AtomicBoolean active = new java.util.concurrent.atomic.AtomicBoolean(true);
        AtomicReference<IBinder> remote = new AtomicReference<>();
        IBinder.DeathRecipient death = () -> {
            if (!active.get()) return;
            if (path.get() == null) failure.compareAndSet(null,
                    "Code worker stopped (memory pressure). Sketchware is still running");
            done.countDown();
        };
        Handler receiver = new Handler(Looper.getMainLooper(), message -> {
            if (!active.get()) return true;
            path.set(message.getData().getString("path"));
            failure.set(message.getData().getString("error"));
            done.countDown();
            return true;
        });
        Messenger reply = new Messenger(receiver);
        ServiceConnection connection = new ServiceConnection() {
            @Override public void onServiceConnected(ComponentName name, IBinder binder) {
                if (!active.get()) return;
                try {
                    remote.set(binder);
                    binder.linkToDeath(death, 0);
                    Message request = Message.obtain(null, 1);
                    Bundle data = new Bundle();
                    data.putString("package", pkg);
                    data.putString("class", cls);
                    data.putBoolean("kotlin", kotlin);
                    request.setData(data);
                    request.replyTo = reply;
                    new Messenger(binder).send(request);
                } catch (RemoteException error) {
                    failure.set("Code worker unavailable");
                    done.countDown();
                }
            }
            @Override public void onServiceDisconnected(ComponentName name) {
                if (path.get() == null) failure.compareAndSet(null, "Code worker disconnected (memory pressure)");
                done.countDown();
            }
            @Override public void onBindingDied(ComponentName name) {
                onServiceDisconnected(name);
            }
            @Override public void onNullBinding(ComponentName name) {
                failure.set("Code worker unavailable");
                done.countDown();
            }
        };
        boolean bound = false;
        try {
            bound = context.bindService(new Intent(context, InspectorCodeService.class), connection, Context.BIND_AUTO_CREATE);
            if (!bound) throw new IOException("Cannot start code worker");
            if (!done.await(90, TimeUnit.SECONDS)) throw new IOException("Code inspection timed out (90 seconds)");
            if (failure.get() != null || path.get() == null)
                throw new IOException(failure.get() == null ? "Code worker stopped" : failure.get());
            File file = new File(path.get()).getCanonicalFile();
            File dir = new File(context.getCacheDir(), "inspector-code").getCanonicalFile();
            if (!dir.equals(file.getParentFile()) || file.length() <= 0 || file.length() > MAX_CLASS)
                throw new IOException("Invalid code cache result");
            return new Result(file, new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
        } finally {
            active.set(false);
            IBinder binder = remote.get();
            if (binder != null) binder.unlinkToDeath(death, 0);
            if (bound) context.unbindService(connection);
            receiver.removeCallbacksAndMessages(null);
        }
    }

    static Result loadLocal(Context context, String pkg, String cls, boolean kotlin) throws Exception {
        PackageInfo info = context.getPackageManager().getPackageInfo(pkg, 0);
        ApplicationInfo app = info.applicationInfo;
        List<File> inputs = new ArrayList<>();
        inputs.add(new File(app.sourceDir));
        if (app.splitSourceDirs != null) for (String split : app.splitSourceDirs) inputs.add(new File(split));
        StringBuilder signature = new StringBuilder("inspector-v3-binding|").append(pkg).append('|').append(cls)
                .append('|').append(info.lastUpdateTime).append('|').append((android.os.Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode));
        for (File file : inputs) {
            if (!file.isFile() || !file.canRead()) throw new IOException("APK not readable: " + file.getName());
            signature.append('|').append(file.getPath()).append(':').append(file.length()).append(':').append(file.lastModified());
        }
        byte[] hash = MessageDigest.getInstance("SHA-256").digest(signature.toString().getBytes(StandardCharsets.UTF_8));
        StringBuilder key = new StringBuilder();
        for (byte b : hash) key.append(String.format(java.util.Locale.US, "%02x", b & 255));
        File dir = new File(context.getCacheDir(), "inspector-code");
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("Cannot create code cache");
        File target = new File(dir, key + (kotlin ? ".kt" : ".java"));
        if (target.isFile() && target.length() > 0 && target.length() <= MAX_CLASS) {
            String code = new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
            target.setLastModified(System.currentTimeMillis());
            return new Result(target, code);
        }
        File work = new File(context.getCacheDir(), "inspector-jadx");
        delete(work); // Recover leftovers if the previous disposable process was killed.
        try {
            File slice = InspectorDexSlice.extract(inputs, cls, work);
            String mapping = BindingFieldIndex.comments(slice);
            String code = mapping + ApkDecompiler.inspectSources(slice, InspectorDexSlice.sourceClasses(slice, cls), work, kotlin);
            byte[] bytes = code.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_CLASS) throw new IOException("Decompiled class is too large (over 1 MB)");
            File tmp = new File(dir, key + ".tmp");
            Files.write(tmp.toPath(), bytes);
            if (!tmp.renameTo(target)) { tmp.delete(); throw new IOException("Cannot save code cache"); }
            prune(dir, target);
            return new Result(target, code);
        } finally {
            delete(work);
        }
    }

    private static void prune(File dir, File keep) {
        File[] files = dir.listFiles();
        if (files == null) return;
        Arrays.sort(files, Comparator.comparingLong(File::lastModified).reversed());
        long size = keep.length();
        for (File f : files) if (!f.equals(keep)) {
            size += f.length();
            if (size > MAX_CACHE) { size -= f.length(); f.delete(); }
        }
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File c : children) delete(c);
        file.delete();
    }

    static int resourceId(Context context, String pkg, LayoutInspector.Node node) {
        String full = node.attribute("id");
        if (full == null || !full.contains(":id/")) return 0;
        int colon = full.indexOf(':');
        String owner = full.substring(0, colon);
        String name = full.substring(full.indexOf('/') + 1);
        try {
            Context app = context.createPackageContext(pkg, 0);
            return app.getResources().getIdentifier(name, "id", owner);
        } catch (Exception ignored) {
            return 0; // Compose test tags are not necessarily resource ids.
        }
    }
}
