package <?package_name?>;

import java.io.IOException;
import java.nio.charset.Charset;

import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;

/**
 * Sketchware "Network Inspector": records the requests of RequestNetwork (debug builds of the built-in builder
 * only) for the Database &amp; Network Inspector. It doesn't change the requests or their answers.
 */
public class SketchNetworkInterceptor implements Interceptor {

    private static final long MAX_REQUEST = 256 * 1024;
    private static final long MAX_RESPONSE = 512 * 1024;
    private static final Charset UTF_8 = Charset.forName("UTF-8");

    @Override
    public Response intercept(Chain chain) throws IOException {
        Request request = chain.request();
        Object call = null;
        try {
            String body = null;
            long size = -1;
            String type = null;
            RequestBody requestBody = request.body();
            if (requestBody != null) {
                size = requestBody.contentLength();
                MediaType mediaType = requestBody.contentType();
                type = mediaType == null ? null : mediaType.toString();
                if (size >= 0 && size <= MAX_REQUEST && (type == null || !type.startsWith("multipart/"))) {
                    Buffer buffer = new Buffer();
                    requestBody.writeTo(buffer);
                    size = buffer.size();
                    byte[] bytes = buffer.readByteArray();
                    body = isText(type, bytes) ? new String(bytes, charset(mediaType)) : "(binary, " + bytes.length + " bytes)";
                } else if (size > MAX_REQUEST) {
                    body = "(too big to show: " + size + " bytes)";
                } else if (type != null && type.startsWith("multipart/")) {
                    body = "(multipart body" + (size >= 0 ? ", " + size + " bytes" : "") + ")";
                }
            }
            call = SketchDataAgent.begin(request.method(), request.url().toString(), request.headers().toString(),
                    body, type, size);
        } catch (Throwable ignored) {
        }

        Response response;
        try {
            response = chain.proceed(request);
        } catch (IOException e) {
            SketchDataAgent.fail(call, String.valueOf(e));
            throw e;
        } catch (RuntimeException e) {
            SketchDataAgent.fail(call, String.valueOf(e));
            throw e;
        }

        try {
            String body = null;
            String type = null;
            long size = -1;
            boolean truncated = false;
            ResponseBody original = response.body();
            if (original != null) {
                MediaType mediaType = original.contentType();
                type = mediaType == null ? null : mediaType.toString();
                size = original.contentLength();
                ResponseBody peek = response.peekBody(MAX_RESPONSE);
                byte[] bytes = peek.bytes();
                if (size < 0) size = bytes.length;
                truncated = bytes.length >= MAX_RESPONSE;
                body = isText(type, bytes) ? new String(bytes, charset(mediaType)) : "(binary, " + size + " bytes)";
            }
            SketchDataAgent.end(call, response.code(), response.message(), String.valueOf(response.protocol()),
                    response.headers().toString(), body, type, size, truncated);
        } catch (Throwable t) {
            SketchDataAgent.end(call, response.code(), response.message(), String.valueOf(response.protocol()),
                    response.headers().toString(), "(could not read: " + t + ")", null, -1, false);
        }
        return response;
    }

    private static Charset charset(MediaType type) {
        try {
            Charset charset = type == null ? null : type.charset(UTF_8);
            return charset == null ? UTF_8 : charset;
        } catch (Throwable t) {
            return UTF_8;
        }
    }

    private static boolean isText(String type, byte[] bytes) {
        if (type != null) {
            String t = type.toLowerCase();
            if (t.startsWith("text/") || t.contains("json") || t.contains("xml") || t.contains("javascript")
                    || t.contains("x-www-form-urlencoded") || t.contains("html") || t.contains("csv")) return true;
            if (t.startsWith("image/") || t.startsWith("audio/") || t.startsWith("video/") || t.contains("octet-stream")
                    || t.contains("zip") || t.contains("pdf") || t.contains("protobuf")) return false;
        }
        // no (known) type: text when the first bytes have no control characters
        int checked = Math.min(bytes.length, 512);
        for (int i = 0; i < checked; i++) {
            int b = bytes[i] & 0xFF;
            if (b < 0x09 || (b > 0x0D && b < 0x20 && b != 0x1B)) return false;
        }
        return true;
    }
}
