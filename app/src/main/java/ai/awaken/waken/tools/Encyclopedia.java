package ai.awaken.waken.tools;

import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.zip.GZIPInputStream;

/**
 * Offline encyclopedia: 241k Simple English Wikipedia article introductions in an SQLite FTS4 index.
 * Shipped compressed inside the APK (assets/wiki) and unpacked once on first launch.
 * Used as offline retrieval (RAG) for every brain, inspired by Awesome-RAG-Reasoning / awesome-llm-knowledge-bases.
 */
public class Encyclopedia {
    public static class Article { public String title, body; }

    private final Context ctx;
    private SQLiteDatabase db;
    private volatile boolean unpacking = false;

    public Encyclopedia(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    private File dbFile() { return ctx.getDatabasePath("simplewiki.db"); }

    public boolean ready() { return db != null || (!unpacking && dbFile().exists() && open()); }

    public boolean isUnpacking() { return unpacking; }

    /** Unpack the bundled database once (runs in the background, ~227 MB). */
    public synchronized void ensureUnpacked() {
        if (dbFile().exists() && dbFile().length() > 100_000_000L) { open(); return; }
        unpacking = true;
        try {
            String[] parts = ctx.getAssets().list("wiki");
            List<String> names = new ArrayList<>();
            if (parts != null) for (String p : parts) if (p.startsWith("simplewiki.db.gz.part")) names.add(p);
            Collections.sort(names);
            if (names.isEmpty()) return;
            List<InputStream> streams = new ArrayList<>();
            for (String n : names) streams.add(ctx.getAssets().open("wiki/" + n));
            File tmp = new File(dbFile().getAbsolutePath() + ".tmp");
            if (tmp.getParentFile() != null) tmp.getParentFile().mkdirs();
            try (InputStream in = new GZIPInputStream(new SequenceInputStream(Collections.enumeration(streams)), 1 << 16);
                 FileOutputStream os = new FileOutputStream(tmp)) {
                byte[] buf = new byte[1 << 16];
                int r;
                while ((r = in.read(buf)) > 0) os.write(buf, 0, r);
            }
            if (!tmp.renameTo(dbFile())) throw new RuntimeException("rename failed");
            unpacking = false;
            open();
        } catch (Exception ignored) {
        } finally {
            unpacking = false;
        }
    }

    private synchronized boolean open() {
        if (db != null) return true;
        try {
            db = SQLiteDatabase.openDatabase(dbFile().getAbsolutePath(), null, SQLiteDatabase.OPEN_READONLY);
            return true;
        } catch (Exception e) { return false; }
    }

    private static final Set<String> STOP = new HashSet<>(Arrays.asList(
            "the", "a", "an", "is", "was", "are", "were", "who", "what", "where", "when", "why", "how", "of", "in", "on", "at",
            "to", "for", "and", "or", "me", "about", "tell", "you", "do", "does", "did", "can", "know", "please", "explain", "describe"));

    static String ftsQuery(String q) {
        StringBuilder b = new StringBuilder();
        for (String w : q.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() < 2 || STOP.contains(w)) continue;
            if (b.length() > 0) b.append(' ');
            b.append(w);
        }
        return b.toString();
    }

    /** Best matching articles for a free-text question. */
    public List<Article> search(String query, int k) {
        List<Article> out = new ArrayList<>();
        if (!ready()) return out;
        String fq = ftsQuery(query);
        if (fq.isEmpty()) return out;
        try {
            // 1. exact title
            try (Cursor c = db.rawQuery("SELECT title, body FROM wiki WHERE wiki MATCH ? LIMIT 40", new String[]{"title:\"" + fq + "\""})) {
                while (c.moveToNext()) {
                    String t = c.getString(0).toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N} ]", "").trim();
                    if (t.equals(fq)) { Article a = new Article(); a.title = c.getString(0); a.body = c.getString(1); out.add(a); break; }
                }
            }
            // 2. all words in the title, then all words anywhere
            String[] qs = {"title:" + fq.replace(" ", " title:"), fq};
            for (String q : qs) {
                if (out.size() >= k) break;
                try (Cursor c = db.rawQuery("SELECT title, body FROM wiki WHERE wiki MATCH ? LIMIT " + (k * 3), new String[]{q})) {
                    while (c.moveToNext() && out.size() < k) {
                        String t = c.getString(0);
                        boolean dup = false;
                        for (Article a : out) if (a.title.equals(t)) { dup = true; break; }
                        if (dup) continue;
                        Article a = new Article(); a.title = t; a.body = c.getString(1); out.add(a);
                    }
                }
            }
        } catch (Exception ignored) {}
        return out;
    }

    /**
     * Short spoken-style answer, only when an article title really matches the question
     * (prevents random articles for chit-chat like "who created you").
     */
    public String answer(String query) {
        String fq = ftsQuery(query);
        if (fq.isEmpty()) return null;
        List<Article> r = search(query, 3);
        String[] words = fq.split(" ");
        for (Article a : r) {
            String t = a.title.toLowerCase(Locale.ROOT);
            int hit = 0;
            for (String w : words) if (t.contains(w)) hit++;
            if (hit * 2 >= words.length && hit > 0) return firstSentences(a.body, 3) + "\n(Offline encyclopedia: " + a.title + ")";
        }
        return null;
    }

    static String firstSentences(String body, int n) {
        String b = body.replaceAll("\\s+", " ").trim();
        int idx = 0;
        for (int i = 0; i < n; i++) {
            int dot = b.indexOf(". ", idx);
            if (dot < 0) return b.length() > 600 ? b.substring(0, 600) + "…" : b;
            idx = dot + 2;
        }
        return b.substring(0, idx).trim();
    }

    public String context(String query, int k) {
        StringBuilder b = new StringBuilder();
        for (Article a : search(query, k)) {
            String body = a.body.length() > 600 ? a.body.substring(0, 600) + "…" : a.body;
            b.append("[").append(a.title).append("] ").append(body).append('\n');
        }
        return b.toString().trim();
    }
}
