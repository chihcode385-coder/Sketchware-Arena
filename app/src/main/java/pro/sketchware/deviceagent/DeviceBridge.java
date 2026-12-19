package pro.sketchware.deviceagent;

import android.content.Context;
import android.util.Log;

import androidx.annotation.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Makes {@code sk-device} a real command in the Ubuntu of Terminal Android (for opencode, and for scripts of the
 * built-in agent that mix it with other commands): /usr/local/bin/sk-device sends its arguments with curl to this
 * small HTTP server on 127.0.0.1 (random port, secret token in a file only Sketchware and its Ubuntu can read).
 * Screenshots are saved as /root/.sketchware/device/screen-N.png for the AI's file-reading tool.
 */
public final class DeviceBridge {

    private static final String TAG = "DeviceBridge";
    /** filesDir/ubuntu-home = /root in Ubuntu */
    private static final String DIR = ".sketchware/device";
    private static final String DIR_IN_UBUNTU = "/root/" + DIR;

    private static final String SCRIPT = """
            #!/bin/bash
            # Sketchware AI Agent: controls the test device of the project (written by Sketchware, don't edit).
            E=@DIR@/bridge.env
            if [ ! -f "$E" ]; then
              echo "sk-device: no test device is connected to the AI Agent now (start the app on the cloud emulator first)"
              exit 3
            fi
            . "$E"
            if ! command -v curl >/dev/null 2>&1; then echo "sk-device: curl is missing: apt-get install -y curl"; exit 4; fi
            OUT=$(printf '%s\\n' "$@" | curl -sS --max-time 600 -H "X-Token: $SKW_DEVICE_TOKEN" --data-binary @- "$SKW_DEVICE_URL/run")
            RC=$?
            if [ $RC -ne 0 ]; then echo "sk-device: Sketchware didn't answer (curl $RC): is the AI Agent still open?"; exit 5; fi
            CODE=$(printf '%s\\n' "$OUT" | head -n 1 | sed -n 's/^exit=//p')
            printf '%s\\n' "$OUT" | tail -n +2
            exit ${CODE:-0}
            """.replace("@DIR@", DIR_IN_UBUNTU);

    @Nullable
    private static DeviceBridge running;

    private final File home;
    private final ServerSocket server;
    private final String token;
    private volatile DeviceCommands commands;
    private int shots;

    private DeviceBridge(Context context, DeviceCommands commands) throws IOException {
        this.home = new File(context.getFilesDir(), "ubuntu-home");
        this.commands = commands;
        byte[] random = new byte[24];
        new SecureRandom().nextBytes(random);
        StringBuilder t = new StringBuilder();
        for (byte b : random) t.append(String.format(Locale.US, "%02x", b & 0xFF));
        token = t.toString();
        server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        Thread accept = new Thread(this::acceptLoop, "sk-device-bridge");
        accept.setDaemon(true);
        accept.start();
    }

    /** Starts the bridge (or points the running one at these commands) and installs the command in Ubuntu. */
    public static synchronized void start(Context context, DeviceCommands commands) {
        try {
            if (running == null) running = new DeviceBridge(context.getApplicationContext(), commands);
            else running.commands = commands;
            running.writeFiles(context);
        } catch (Exception e) {
            Log.w(TAG, "can't start the sk-device bridge", e);
        }
    }

    public static synchronized void stop() {
        DeviceBridge b = running;
        running = null;
        if (b == null) return;
        try {
            b.server.close();
        } catch (IOException ignored) {
        }
        //noinspection ResultOfMethodCallIgnored
        new File(b.dir(), "bridge.env").delete();
    }

    private File dir() {
        return new File(home, DIR);
    }

    private void writeFiles(Context context) throws IOException {
        File d = dir();
        if (!d.isDirectory() && !d.mkdirs()) throw new IOException("Can't create " + d);
        File env = new File(d, "bridge.env");
        Files.write(env.toPath(), ("SKW_DEVICE_URL=http://127.0.0.1:" + server.getLocalPort() + "\nSKW_DEVICE_TOKEN=" + token + "\n")
                .getBytes(StandardCharsets.UTF_8));
        //noinspection ResultOfMethodCallIgnored
        env.setReadable(false, false);
        //noinspection ResultOfMethodCallIgnored
        env.setReadable(true, true);
        File bin = new File(context.getFilesDir(), "ubuntu-rootfs/usr/local/bin");
        if (bin.isDirectory() || (new File(context.getFilesDir(), "ubuntu-rootfs/usr").isDirectory() && bin.mkdirs())) {
            File script = new File(bin, DeviceCommands.COMMAND);
            byte[] data = SCRIPT.getBytes(StandardCharsets.UTF_8);
            if (!script.isFile() || script.length() != data.length) Files.write(script.toPath(), data);
            //noinspection ResultOfMethodCallIgnored
            script.setExecutable(true, false);
        }
    }

    // ------------------------------------------------------------------ HTTP

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket socket = server.accept();
                Thread t = new Thread(() -> handle(socket), "sk-device-call");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (!server.isClosed()) Log.w(TAG, "accept", e);
            }
        }
    }

    private void handle(Socket socket) {
        try (Socket s = socket) {
            s.setSoTimeout(30_000);
            InputStream in = s.getInputStream();
            String requestLine = readLine(in);
            if (requestLine == null) return;
            int length = 0;
            String auth = "";
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                if (colon <= 0) continue;
                String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String value = line.substring(colon + 1).trim();
                if (name.equals("content-length")) {
                    try {
                        length = Integer.parseInt(value);
                    } catch (NumberFormatException ignored) {
                    }
                } else if (name.equals("x-token")) {
                    auth = value;
                }
            }
            if (length < 0 || length > 1 << 20) length = 0;
            byte[] body = new byte[length];
            int read = 0;
            while (read < length) {
                int n = in.read(body, read, length - read);
                if (n < 0) break;
                read += n;
            }
            s.setSoTimeout(0);
            String text;
            if (!token.equals(auth) || !requestLine.startsWith("POST /run")) {
                text = "exit=1\nsk-device: refused\n";
            } else {
                text = run(new String(body, 0, read, StandardCharsets.UTF_8));
            }
            byte[] out = text.getBytes(StandardCharsets.UTF_8);
            OutputStream os = s.getOutputStream();
            os.write(("HTTP/1.1 200 OK\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: " + out.length
                    + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            os.write(out);
            os.flush();
        } catch (Exception e) {
            Log.w(TAG, "call", e);
        }
    }

    private String run(String body) {
        List<String> args = new ArrayList<>();
        for (String a : body.split("\n", -1)) args.add(a);
        if (!args.isEmpty() && args.get(args.size() - 1).isEmpty()) args.remove(args.size() - 1);
        DeviceCommands.Output o = commands.run(args);
        StringBuilder text = new StringBuilder(o.image != null ? o.text.replace(" attached.", " taken.") : o.text);
        if (o.image != null) {
            try {
                int n;
                synchronized (this) {
                    n = shots = shots % 5 + 1;
                }
                File file = new File(dir(), "screen-" + n + ".png");
                Files.write(file.toPath(), o.image);
                text.append("Saved as ").append(DIR_IN_UBUNTU).append("/screen-").append(n)
                        .append(".png: open it with your file-reading tool to see the screen.\n");
            } catch (IOException e) {
                text.append("(the screenshot couldn't be saved: ").append(e.getMessage()).append(")\n");
            }
        }
        return "exit=" + o.exitCode + "\n" + text;
    }

    @Nullable
    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) >= 0) {
            if (c == '\n') break;
            if (c != '\r') line.write(c);
            if (line.size() > 8192) break;
        }
        if (c < 0 && line.size() == 0) return null;
        return line.toString("UTF-8");
    }
}
