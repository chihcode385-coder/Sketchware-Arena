package pro.sketchware.flutter;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Sketchware Arena: a small static HTTP server (127.0.0.1 only) for the Flutter web build of the terminal, so the
 * phone's browser can open it ({@code http://127.0.0.1:<port>/}). Missing paths fall back to index.html (Flutter
 * web routes). One server at a time: starting another root stops the previous one.
 */
public final class WebPreviewServer {

    private static final String TAG = "WebPreviewServer";
    private static ServerSocket server;
    private static File root;
    private static ExecutorService workers;

    private WebPreviewServer() {
    }

    /** Serves {@code dir} and returns the URL to open. */
    public static synchronized String start(File dir) throws IOException {
        File canonical = dir.getCanonicalFile();
        if (!new File(canonical, "index.html").isFile()) throw new IOException("No index.html in " + canonical);
        if (server != null && !server.isClosed() && canonical.equals(root)) return url();
        stop();
        ServerSocket socket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"));
        server = socket;
        root = canonical;
        workers = Executors.newFixedThreadPool(6);
        ExecutorService pool = workers;
        File served = canonical;
        Thread acceptor = new Thread(() -> {
            while (!socket.isClosed()) {
                try {
                    Socket client = socket.accept();
                    pool.execute(() -> handle(client, served));
                } catch (IOException e) {
                    if (!socket.isClosed()) Log.w(TAG, "accept failed", e);
                } catch (RuntimeException e) {
                    // pool shut down
                    return;
                }
            }
        }, "flutter-web-preview");
        acceptor.setDaemon(true);
        acceptor.start();
        return url();
    }

    public static synchronized void stop() {
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
            }
            server = null;
        }
        if (workers != null) {
            workers.shutdownNow();
            workers = null;
        }
        root = null;
    }

    private static String url() {
        return "http://127.0.0.1:" + server.getLocalPort() + "/";
    }

    private static void handle(Socket client, File base) {
        try (Socket socket = client) {
            socket.setSoTimeout(15000);
            InputStream in = new BufferedInputStream(socket.getInputStream());
            String requestLine = readLine(in);
            if (requestLine == null) return;
            //noinspection StatementWithEmptyBody
            while (true) {
                String header = readLine(in);
                if (header == null || header.isEmpty()) break;
            }
            OutputStream out = new BufferedOutputStream(socket.getOutputStream());
            String[] parts = requestLine.split(" ");
            if (parts.length < 2 || !("GET".equals(parts[0]) || "HEAD".equals(parts[0]))) {
                writeHead(out, "405 Method Not Allowed", "text/plain", 0);
                out.flush();
                return;
            }
            boolean head = "HEAD".equals(parts[0]);
            String path = parts[1];
            int query = path.indexOf('?');
            if (query >= 0) path = path.substring(0, query);
            int fragment = path.indexOf('#');
            if (fragment >= 0) path = path.substring(0, fragment);
            path = URLDecoder.decode(path, "UTF-8");
            File file = new File(base, path).getCanonicalFile();
            if (!file.getPath().equals(base.getPath()) && !file.getPath().startsWith(base.getPath() + File.separator)) {
                writeHead(out, "403 Forbidden", "text/plain", 0);
                out.flush();
                return;
            }
            if (file.isDirectory()) file = new File(file, "index.html");
            if (!file.isFile()) {
                // Flutter web routes (/#/page uses the fragment, path URLs need the app's index.html)
                boolean asset = path.substring(path.lastIndexOf('/') + 1).contains(".");
                if (asset) {
                    byte[] body = ("Not found: " + path).getBytes(StandardCharsets.UTF_8);
                    writeHead(out, "404 Not Found", "text/plain; charset=utf-8", body.length);
                    if (!head) out.write(body);
                    out.flush();
                    return;
                }
                file = new File(base, "index.html");
            }
            writeHead(out, "200 OK", mimeType(file.getName()), file.length());
            if (!head) {
                try (InputStream fileIn = new FileInputStream(file)) {
                    byte[] buffer = new byte[64 * 1024];
                    int read;
                    while ((read = fileIn.read(buffer)) != -1) out.write(buffer, 0, read);
                }
            }
            out.flush();
        } catch (IOException e) {
            Log.d(TAG, "request failed: " + e.getMessage());
        }
    }

    private static void writeHead(OutputStream out, String status, String type, long length) throws IOException {
        String head = "HTTP/1.1 " + status + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + length + "\r\n"
                + "Cache-Control: no-cache\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String readLine(InputStream in) throws IOException {
        StringBuilder sb = new StringBuilder();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') sb.append((char) c);
            if (sb.length() > 16 * 1024) throw new IOException("Header too long");
        }
        if (c == -1 && sb.length() == 0) return null;
        return sb.toString();
    }

    static String mimeType(String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String ext = dot < 0 ? "" : lower.substring(dot + 1);
        switch (ext) {
            case "html":
            case "htm":
                return "text/html; charset=utf-8";
            case "js":
            case "mjs":
                return "text/javascript; charset=utf-8";
            case "css":
                return "text/css; charset=utf-8";
            case "json":
                return "application/json";
            case "wasm":
                return "application/wasm";
            case "png":
                return "image/png";
            case "jpg":
            case "jpeg":
                return "image/jpeg";
            case "gif":
                return "image/gif";
            case "webp":
                return "image/webp";
            case "svg":
                return "image/svg+xml";
            case "ico":
                return "image/x-icon";
            case "ttf":
                return "font/ttf";
            case "otf":
                return "font/otf";
            case "woff":
                return "font/woff";
            case "woff2":
                return "font/woff2";
            case "mp3":
                return "audio/mpeg";
            case "wav":
                return "audio/wav";
            case "mp4":
                return "video/mp4";
            case "txt":
                return "text/plain; charset=utf-8";
            default:
                return "application/octet-stream";
        }
    }
}
