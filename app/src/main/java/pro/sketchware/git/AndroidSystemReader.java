package pro.sketchware.git;

import org.eclipse.jgit.lib.Config;
import org.eclipse.jgit.storage.file.FileBasedConfig;
import org.eclipse.jgit.util.FS;
import org.eclipse.jgit.util.SystemReader;

import java.io.File;
import java.util.TimeZone;

/**
 * JGit reads the user / system git config from $HOME and /etc and may try to run a {@code git} binary to find
 * them; on Android there's neither. This keeps all of JGit's configuration inside the app.
 */
final class AndroidSystemReader extends SystemReader {

    private static volatile boolean installed;
    private final File configDir;

    private AndroidSystemReader(File configDir) {
        this.configDir = configDir;
    }

    static synchronized void install(File configDir) {
        if (installed) return;
        configDir.mkdirs();
        System.setProperty("user.home", configDir.getAbsolutePath());
        SystemReader.setInstance(new AndroidSystemReader(configDir));
        try {
            /* measuring the file timestamp resolution of the storage must never block a Git call */
            FS.FileStoreAttributes.setBackground(true);
            FS.DETECTED.setUserHome(configDir);
        } catch (Throwable ignored) {
        }
        installed = true;
    }

    @Override
    public String getHostname() {
        return "android";
    }

    @Override
    public String getenv(String variable) {
        if ("HOME".equals(variable)) return configDir.getAbsolutePath();
        return null;
    }

    @Override
    public String getProperty(String key) {
        return System.getProperty(key);
    }

    @Override
    public FileBasedConfig openUserConfig(Config parent, FS fs) {
        return new FileBasedConfig(parent, new File(configDir, "gitconfig"), fs);
    }

    @Override
    public FileBasedConfig openSystemConfig(Config parent, FS fs) {
        return new FileBasedConfig(parent, new File(configDir, "system-gitconfig"), fs) {
            @Override
            public void load() {
                /* no system config */
            }

            @Override
            public boolean isOutdated() {
                return false;
            }
        };
    }

    @Override
    public FileBasedConfig openJGitConfig(Config parent, FS fs) {
        return new FileBasedConfig(parent, new File(configDir, "jgitconfig"), fs);
    }

    @Override
    public long getCurrentTime() {
        return System.currentTimeMillis();
    }

    @Override
    public int getTimezone(long when) {
        return TimeZone.getDefault().getOffset(when) / (60 * 1000);
    }
}
