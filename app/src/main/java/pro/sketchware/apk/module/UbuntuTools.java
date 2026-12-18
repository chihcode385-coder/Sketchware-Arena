package pro.sketchware.apk.module;

import android.content.Context;

import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Androguard (DAD) and Enjarify are Python tools: they run in the embedded Ubuntu (the same PRoot container as
 * "Terminal Android"). The first use installs Python and the tool there (apt / pip / a download from GitHub).
 */
final class UbuntuTools {

    /** inside the container (its /root is the Ubuntu home) */
    private static final String TOOLS = "/root/.sketchware/apk-decompilers";
    private static final String ENJARIFY_ZIP = "https://github.com/Storyyeller/enjarify/archive/refs/heads/master.zip";

    interface Lines {
        void line(String line);
    }

    private static volatile Process running;

    private UbuntuTools() {
    }

    static boolean installed(Context context) {
        return new File(context.getFilesDir(), "ubuntu-rootfs/usr/bin/bash").isFile();
    }

    /** Ends the tool that is running (cancel). */
    static void stop() {
        Process p = running;
        if (p != null) p.destroyForcibly();
    }

    /** Python 3 + venv, then the tool ({@code androguard} or {@code enjarify}); does nothing when already there. */
    static void setup(Context context, String tool, Lines out) throws IOException {
        String py = "if ! python3 -c 'import venv, ensurepip' >/dev/null 2>&1; then\n"
                + "  echo 'apt-get install python3 python3-venv'\n"
                + "  apt-get update -q && DEBIAN_FRONTEND=noninteractive apt-get install -y -q python3 python3-venv python3-pip ca-certificates || exit 3\n"
                + "fi\n"
                + "mkdir -p " + TOOLS + "\n";
        String install;
        if (ClassEngines.ANDROGUARD.equals(tool)) {
            install = "if ! " + TOOLS + "/venv/bin/python3 -c 'import androguard' >/dev/null 2>&1; then\n"
                    + "  echo 'pip install androguard'\n"
                    + "  python3 -m venv " + TOOLS + "/venv || exit 4\n"
                    + "  " + TOOLS + "/venv/bin/pip install -q --disable-pip-version-check --progress-bar off androguard || exit 5\n"
                    + "fi\n";
        } else {
            install = "if [ ! -f " + TOOLS + "/enjarify-master/enjarify/main.py ]; then\n"
                    + "  echo 'download enjarify'\n"
                    + "  python3 - <<'EOF' || exit 6\n"
                    + "import io, urllib.request, zipfile\n"
                    + "data = urllib.request.urlopen('" + ENJARIFY_ZIP + "', timeout=120).read()\n"
                    + "zipfile.ZipFile(io.BytesIO(data)).extractall('" + TOOLS + "')\n"
                    + "EOF\n"
                    + "fi\n";
        }
        int code = run(context, "set -o pipefail\n" + py + install + "echo ready", new ArrayList<>(), 3600, out);
        if (code != 0) throw new IOException("Ubuntu: installing " + tool + " failed (exit " + code + ")");
    }

    /**
     * Androguard's decompiler straight to {@code srcDir} (one .java per top-level class). The script prints
     * "TOTAL n" / "PROGRESS done total class" / "DONE written errors".
     */
    static int[] androguard(Context context, File apk, File srcDir, File workDir, List<String> skippedPackages,
                            ClassEngines.Listener listener) throws IOException {
        File script = new File(workDir, "androguard_decompile.py");
        try (InputStream in = context.getAssets().open("apk_module/androguard_decompile.py")) {
            Files.copy(in, script.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        if (!srcDir.isDirectory() && !srcDir.mkdirs()) throw new IOException("Can't create " + srcDir);
        String skip = skippedPackages.isEmpty() ? "-" : String.join(",", skippedPackages);
        int[] result = new int[3];
        List<File> binds = new ArrayList<>();
        binds.add(apk);
        binds.add(workDir);
        binds.add(srcDir);
        int code = run(context, TOOLS + "/venv/bin/python3 -u " + q(script.getAbsolutePath()) + " " + q(apk.getAbsolutePath())
                + " " + q(srcDir.getAbsolutePath()) + " " + q(skip), binds, 6 * 3600, line -> {
            if (line.startsWith("PROGRESS ")) {
                String[] p = line.split(" ", 4);
                try {
                    result[0] = Integer.parseInt(p[1]);
                    result[2] = Integer.parseInt(p[2]);
                    listener.progress(result[0], result[2], result[1]);
                    if (p.length > 3) listener.current(p[3]);
                } catch (NumberFormatException ignored) {
                }
            } else if (line.startsWith("TOTAL ")) {
                try {
                    result[2] = Integer.parseInt(line.substring(6).trim());
                    listener.progress(0, result[2], 0);
                } catch (NumberFormatException ignored) {
                }
                listener.log("Androguard: " + line.substring(6).trim() + " classes");
            } else if (line.startsWith("DONE ")) {
                String[] p = line.split(" ");
                try {
                    result[0] = Integer.parseInt(p[1]);
                    result[1] = Integer.parseInt(p[2]);
                } catch (RuntimeException ignored) {
                }
            } else if (!line.startsWith("STAGE ")) {
                listener.log(line);
            }
        });
        if (code != 0) throw new IOException("Androguard failed (exit " + code + ")");
        return result;
    }

    /** Enjarify: the APK's dex → a jar of class files. */
    static File enjarify(Context context, File apk, File workDir, ClassEngines.Listener listener) throws IOException {
        File jar = new File(workDir, "enjarify.jar");
        //noinspection ResultOfMethodCallIgnored
        jar.delete();
        List<File> binds = new ArrayList<>();
        binds.add(apk);
        binds.add(workDir);
        int code = run(context, "cd " + TOOLS + "/enjarify-master && python3 -O -u -m enjarify.main " + q(apk.getAbsolutePath())
                + " -o " + q(jar.getAbsolutePath()) + " -f", binds, 6 * 3600, listener::log);
        if (code != 0 || !jar.isFile()) throw new IOException("Enjarify failed (exit " + code + ")");
        return jar;
    }

    private static String q(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** One command in the Ubuntu container (see AgentShell / TerminalManager), output line by line. */
    private static int run(Context context, String command, List<File> binds, long timeoutSec, Lines out) throws IOException {
        File rootfs = new File(context.getFilesDir(), "ubuntu-rootfs");
        if (!new File(rootfs, "usr/bin/bash").isFile()) throw new IOException("ubuntu");
        File home = new File(context.getFilesDir(), "ubuntu-home");
        //noinspection ResultOfMethodCallIgnored
        home.mkdirs();
        String nativeDir = context.getApplicationInfo().nativeLibraryDir;
        List<String> args = new ArrayList<>();
        args.add(new File(nativeDir, "libproot.so").getAbsolutePath());
        args.add("--kill-on-exit");
        args.add("-0");
        args.add("--link2symlink");
        args.add("-r");
        args.add(rootfs.getAbsolutePath());
        for (String d : new String[]{"/dev", "/proc", "/sys"}) {
            args.add("-b");
            args.add(d);
        }
        args.add("-b");
        args.add(home.getAbsolutePath() + ":/root");
        Set<String> bound = new LinkedHashSet<>();
        for (File b : binds) {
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
        args.add("/root");
        String[] envVars = {"HOME=/root", "USER=root", "LOGNAME=root", "SHELL=/bin/bash",
                "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin", "TERM=dumb", "LANG=C.UTF-8",
                "DEBIAN_FRONTEND=noninteractive", "PYTHONUNBUFFERED=1"};
        boolean envUsable = new File(rootfs, "usr/bin/env").canExecute();
        if (envUsable) {
            args.add("/usr/bin/env");
            args.add("-i");
            for (String v : envVars) args.add(v);
        }
        args.add("/bin/bash");
        args.add("-c");
        args.add(command);
        ProcessBuilder pb = new ProcessBuilder(args).redirectErrorStream(true);
        pb.directory(context.getFilesDir());
        Map<String, String> env = pb.environment();
        env.put("LD_LIBRARY_PATH", nativeDir);
        env.put("PROOT_TMP_DIR", context.getCacheDir().getAbsolutePath());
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
        Process p = pb.start();
        running = p;
        try {
            Thread reader = new Thread(() -> {
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    for (String line; (line = r.readLine()) != null; ) {
                        String t = line.trim();
                        if (!t.isEmpty()) out.line(t.length() > 500 ? t.substring(0, 500) + "…" : t);
                    }
                } catch (IOException ignored) {
                }
            }, "ubuntu-tool-output");
            reader.setDaemon(true);
            reader.start();
            if (!p.waitFor(timeoutSec, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException("timeout after " + timeoutSec + " s");
            }
            reader.join(3000);
            return p.exitValue();
        } catch (InterruptedException e) {
            p.destroyForcibly();
            throw new IOException(e);
        } finally {
            running = null;
        }
    }
}
