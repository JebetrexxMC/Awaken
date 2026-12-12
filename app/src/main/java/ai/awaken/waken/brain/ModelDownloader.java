package ai.awaken.waken.brain;

import android.content.Context;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/** Resumable downloader for on-device models. */
public class ModelDownloader {
    public interface Progress { void update(long done, long total); }

    public static File download(Context ctx, int index, Progress cb) throws Exception {
        String[] m = LocalLlm.MODELS[index];
        File dest = new File(LocalLlm.modelDir(ctx), m[1]);
        File part = new File(dest.getAbsolutePath() + ".part");
        long have = part.exists() ? part.length() : 0;
        String url = m[2];
        HttpURLConnection c = null;
        for (int hop = 0; hop < 6; hop++) { // follow cross-host redirects manually
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(20000);
            c.setReadTimeout(60000);
            if (have > 0) c.setRequestProperty("Range", "bytes=" + have + "-");
            int code = c.getResponseCode();
            if (code >= 300 && code < 400) {
                String loc = c.getHeaderField("Location");
                url = new URL(new URL(url), loc).toString();
                c.disconnect();
                continue;
            }
            break;
        }
        int code = c.getResponseCode();
        if (code == 200) have = 0; // server ignored range
        else if (code != 206) throw new Exception("Download failed: HTTP " + code);
        long total = c.getContentLengthLong() + have;
        try (InputStream in = c.getInputStream(); FileOutputStream os = new FileOutputStream(part, have > 0)) {
            byte[] buf = new byte[1 << 16];
            long done = have, lastCb = 0;
            int n;
            while ((n = in.read(buf)) > 0) {
                os.write(buf, 0, n);
                done += n;
                if (done - lastCb > 2_000_000) { cb.update(done, total); lastCb = done; }
            }
            cb.update(done, total);
        }
        if (!part.renameTo(dest)) throw new Exception("Could not save model");
        return dest;
    }
}
