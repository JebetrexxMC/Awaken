package ai.awaken.waken.tools;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** Minimal HTTP client (no third-party dependencies). */
public final class Http {
    private Http() {}

    public static final String UA = "Mozilla/5.0 (Linux; Android 14; Waken) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36";

    public static String get(String url, Map<String, String> headers) throws IOException {
        return request("GET", url, headers, null, 20000);
    }

    public static String post(String url, Map<String, String> headers, String body, int timeoutMs) throws IOException {
        return request("POST", url, headers, body, timeoutMs);
    }

    public static String request(String method, String url, Map<String, String> headers, String body, int timeoutMs) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setRequestMethod(method);
        c.setConnectTimeout(15000);
        c.setReadTimeout(timeoutMs);
        c.setInstanceFollowRedirects(true);
        c.setRequestProperty("User-Agent", UA);
        c.setRequestProperty("Accept-Language", "en-US,en;q=0.9");
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        if (body != null) {
            c.setDoOutput(true);
            if (headers == null || !headers.containsKey("Content-Type")) c.setRequestProperty("Content-Type", "application/json");
            try (OutputStream os = c.getOutputStream()) { os.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        int code = c.getResponseCode();
        InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
        String text = in == null ? "" : readAll(in, 3_000_000);
        c.disconnect();
        if (code >= 400) throw new IOException("HTTP " + code + ": " + (text.length() > 300 ? text.substring(0, 300) : text));
        return text;
    }

    public static String readAll(InputStream in, int max) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n, total = 0;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
            total += n;
            if (total > max) break;
        }
        in.close();
        return bos.toString("UTF-8");
    }
}
