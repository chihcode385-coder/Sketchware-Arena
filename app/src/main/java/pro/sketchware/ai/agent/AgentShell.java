package pro.sketchware.ai.agent;

import android.content.Context;

import androidx.annotation.Nullable;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Runs the AI agent's commands in the terminal of Sketchware: the embedded Ubuntu (bash in PRoot, same
 * container as "Terminal Android") when it's installed, otherwise Android's own shell (toybox sh).
 * Output is streamed line by line; a command can be stopped at any time.
 */
public final class AgentShell {

    public interface Output {
        void onLine(String line);
    }

    public static final class Result {
        public final int exitCode;
        public final String output;
        public final boolean timedOut;

        Result(int exitCode, String output, boolean timedOut) {
            this.exitCode = exitCode;
            this.output = output;
            this.timedOut = timedOut;
        }
    }

    private static final int MAX_OUTPUT = 256 * 1024;

    private final Context app;
    private final boolean ubuntu;
    private volatile Process process;
    private volatile boolean stopped;

    public AgentShell(Context context) {
        app = context.getApplicationContext();
        ubuntu = isUbuntuInstalled(app);
    }

    public static boolean isUbuntuInstalled(Context context) {
        File rootfs = new File(context.getFilesDir(), "ubuntu-rootfs");
        File proot = new File(context.getApplicationInfo().nativeLibraryDir, "libproot.so");
        return proot.isFile() && new File(rootfs, "usr/bin/bash").isFile()
                && new File(rootfs, "etc").isDirectory() && new File(rootfs, "bin").isDirectory();
    }

    public boolean usesUbuntu() {
        return ubuntu;
    }

    /** Stops the running command (any thread). */
    public void stop() {
        stopped = true;
        Process p = process;
        if (p != null) p.destroyForcibly();
    }

    /**
     * Runs {@code command} with {@code cwd} as working directory and waits for it.
     *
     * @param binds extra folders that must be visible inside Ubuntu at the same path
     */
    public Result run(String command, File cwd, List<File> binds, long timeoutSec, @Nullable Output out) {
        stopped = false;
        StringBuilder sb = new StringBuilder();
        try {
            ProcessBuilder pb = ubuntu ? ubuntuProcess(command, cwd, binds) : androidProcess(command, cwd);
            pb.redirectErrorStream(true);
            Process p = pb.start();
            process = p;
            p.getOutputStream().close(); // no stdin: commands must not wait for input
            Thread reader = new Thread(() -> readLines(p.getInputStream(), sb, out), "agent-shell-out");
            reader.setDaemon(true);
            reader.start();
            boolean done = p.waitFor(timeoutSec, TimeUnit.SECONDS);
            if (!done) {
                p.destroyForcibly();
                reader.join(2000);
                return new Result(-1, sb + "\n(stopped after " + timeoutSec + " s: timeout)", true);
            }
            reader.join(3000);
            if (stopped) return new Result(-1, sb + "\n(stopped by the user)", false);
            return new Result(p.exitValue(), sb.toString(), false);
        } catch (InterruptedException e) {
            stop();
            Thread.currentThread().interrupt();
            return new Result(-1, sb + "\n(interrupted)", false);
        } catch (Exception e) {
            return new Result(-2, sb + "\nCouldn't start the shell: " + e.getMessage(), false);
        } finally {
            process = null;
        }
    }

    private static void readLines(InputStream in, StringBuilder sb, @Nullable Output out) {
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            StringBuilder line = new StringBuilder();
            char[] buf = new char[4096];
            int n;
            while ((n = reader.read(buf)) != -1) {
                for (int i = 0; i < n; i++) {
                    char c = buf[i];
                    if (c == '\n') {
                        emit(line.toString(), sb, out);
                        line.setLength(0);
                    } else if (c != '\r') {
                        line.append(c);
                    }
                }
            }
            if (line.length() > 0) emit(line.toString(), sb, out);
        } catch (Exception ignored) {
        }
    }

    private static void emit(String line, StringBuilder sb, @Nullable Output out) {
        synchronized (sb) {
            sb.append(line).append('\n');
            if (sb.length() > MAX_OUTPUT) sb.delete(0, sb.length() - MAX_OUTPUT);
        }
        if (out != null) out.onLine(line);
    }

    private ProcessBuilder androidProcess(String command, File cwd) {
        ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", command);
        pb.directory(cwd);
        Map<String, String> env = pb.environment();
        env.put("HOME", cwd.getAbsolutePath());
        env.put("TMPDIR", app.getCacheDir().getAbsolutePath());
        env.put("WORKSPACE", cwd.getAbsolutePath());
        return pb;
    }

    /** Same container as the terminal (see TerminalManager in the Ubuntu terminal module). */
    private ProcessBuilder ubuntuProcess(String command, File cwd, List<File> binds) {
        File rootfs = new File(app.getFilesDir(), "ubuntu-rootfs");
        File home = new File(app.getFilesDir(), "ubuntu-home");
        //noinspection ResultOfMethodCallIgnored
        home.mkdirs();
        String nativeDir = app.getApplicationInfo().nativeLibraryDir;
        File proot = new File(nativeDir, "libproot.so");
        List<String> args = new ArrayList<>();
        args.add(proot.getAbsolutePath());
        args.add("--kill-on-exit");
        args.add("-0");
        args.add("--link2symlink");
        args.add("-r");
        args.add(rootfs.getAbsolutePath());
        args.add("-b");
        args.add("/dev");
        args.add("-b");
        args.add("/proc");
        args.add("-b");
        args.add("/sys");
        args.add("-b");
        args.add(home.getAbsolutePath() + ":/root");
        Set<String> bound = new LinkedHashSet<>();
        File external = new File("/storage/emulated/0");
        if (external.isDirectory()) {
            args.add("-b");
            args.add(external.getAbsolutePath() + ":/sdcard");
            // also at its real path: the workspace, the project data and the README all use /storage/emulated/0/…
            // (without this every such path was "No such file or directory" inside Ubuntu)
            args.add("-b");
            args.add(external.getAbsolutePath() + ":" + external.getAbsolutePath());
            bound.add(external.getAbsolutePath());
        }
        List<File> all = new ArrayList<>(binds);
        all.add(cwd);
        for (File b : all) {
            String path = b.getAbsolutePath();
            boolean covered = false;
            for (String already : bound) if (path.equals(already) || path.startsWith(already + "/")) covered = true;
            if (!covered && b.exists()) bound.add(path);
        }
        for (String path : bound) {
            args.add("-b");
            args.add(path + ":" + path);
        }
        args.add("-w");
        args.add(cwd.getAbsolutePath());
        String[] envVars = {
                "HOME=/root", "USER=root", "LOGNAME=root", "SHELL=/bin/bash",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
                "TERM=dumb", "LANG=C.UTF-8", "DEBIAN_FRONTEND=noninteractive",
                "WORKSPACE=" + cwd.getAbsolutePath()};
        boolean envUsable = new File(rootfs, "usr/bin/env").canExecute();
        if (envUsable) {
            args.add("/usr/bin/env");
            args.add("-i");
            for (String v : envVars) args.add(v);
        }
        args.add("/bin/bash");
        args.add("-c");
        args.add(command);
        ProcessBuilder pb = new ProcessBuilder(args);
        pb.directory(app.getFilesDir());
        Map<String, String> env = pb.environment();
        env.put("LD_LIBRARY_PATH", nativeDir);
        env.put("PROOT_TMP_DIR", app.getCacheDir().getAbsolutePath());
        // no PROOT_NO_SECCOMP: on x86_64 it makes rename() fail with ENOSYS (termux/proot#390)
        env.remove("PROOT_NO_SECCOMP");
        env.put("PROOT_LOADER", new File(nativeDir, "libproot-loader.so").getAbsolutePath());
        File loader32 = new File(nativeDir, "libproot-loader32.so");
        if (loader32.isFile()) env.put("PROOT_LOADER_32", loader32.getAbsolutePath());
        if (!envUsable) {
            for (String v : envVars) {
                int eq = v.indexOf('=');
                env.put(v.substring(0, eq), v.substring(eq + 1));
            }
        }
        return pb;
    }
}
