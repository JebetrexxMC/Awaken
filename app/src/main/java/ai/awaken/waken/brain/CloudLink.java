package ai.awaken.waken.brain;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.UUID;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import ai.awaken.waken.tools.Http;

/**
 * Link to "Awaken Online": the 24/7 GitHub Actions worker
 * (.github/workflows/awaken_run_24_7_github_workflows_action_nonstop.yml).
 *
 *  - Live feed: the worker refreshes feed.json on the awaken-online branch (news, on this day in history,
 *    featured article, new skills, latest Waken release). Read-only, no account needed.
 *  - Online brain: messages are AES-256-GCM encrypted with your chat key and posted to the inbox issue;
 *    the worker answers with GitHub Models and posts an encrypted reply. Needs a GitHub token + chat key.
 */
public class CloudLink {
    public static final String DEFAULT_REPO = "JebetrexxMC/Awaken";
    private final Context ctx;

    public CloudLink(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    private SharedPreferences prefs() { return ctx.getSharedPreferences("awaken_settings", Context.MODE_PRIVATE); }

    public String repo() {
        String r = prefs().getString("online_repo", DEFAULT_REPO);
        return r == null || r.trim().isEmpty() ? DEFAULT_REPO : r.trim();
    }

    public String feedUrl() { return "https://raw.githubusercontent.com/" + repo() + "/awaken-online/feed.json"; }

    public boolean onlineEnabled() { return prefs().getBoolean("online_on", true); }

    public boolean chatConfigured() {
        return !prefs().getString("gh_token", "").isEmpty() && !prefs().getString("chat_key", "").isEmpty();
    }

    /** Cached feed (refreshed at most every 15 minutes). */
    public JSONObject feed(boolean force) {
        SharedPreferences p = ctx.getSharedPreferences("awaken_feed", Context.MODE_PRIVATE);
        long at = p.getLong("at", 0);
        String cached = p.getString("json", null);
        if (!force && cached != null && System.currentTimeMillis() - at < 15 * 60_000L) {
            try { return new JSONObject(cached); } catch (Exception ignored) {}
        }
        if (onlineEnabled()) {
            try {
                String j = Http.get(feedUrl() + "?t=" + (System.currentTimeMillis() / 60000), null);
                JSONObject o = new JSONObject(j);
                p.edit().putString("json", j).putLong("at", System.currentTimeMillis()).apply();
                installSkills(o);
                return o;
            } catch (Exception ignored) {}
        }
        try { return cached == null ? null : new JSONObject(cached); } catch (Exception e) { return null; }
    }

    /** Cached feed only; never touches the network (safe on the UI thread). */
    public JSONObject cachedFeed() {
        String cached = ctx.getSharedPreferences("awaken_feed", Context.MODE_PRIVATE).getString("json", null);
        try { return cached == null ? null : new JSONObject(cached); } catch (Exception e) { return null; }
    }

    /** Skills published by the worker are installed automatically (self-updating abilities). */
    private void installSkills(JSONObject feed) {
        JSONArray s = feed.optJSONArray("skills");
        if (s == null) return;
        SharedPreferences p = ctx.getSharedPreferences("awaken_feed", Context.MODE_PRIVATE);
        String sig = s.toString().hashCode() + "";
        if (sig.equals(p.getString("skills_sig", ""))) return;
        try {
            for (int i = 0; i < s.length(); i++) {
                JSONObject k = s.getJSONObject(i);
                Brain.get(ctx).skills.saveUserSkill("online_" + k.getString("name"), k.getString("code"));
            }
            p.edit().putString("skills_sig", sig).apply();
        } catch (Exception ignored) {}
    }

    public String status() {
        JSONObject f = cachedFeed();
        if (f == null) return "Online brain: not reachable yet (the 24/7 workflow publishes its first feed after it starts).";
        return "Online brain: " + f.optString("status", "unknown") + " · last update " + f.optString("updated_at", "?")
                + " · shift #" + f.optString("shift", "?");
    }

    // ---------- feed-based answers ----------
    public String tryAnswer(String lower) {
        if (!lower.matches(".*\\b(news|headlines|happening in the world|on this day|today in history|featured article|what's new)\\b.*")) return null;
        JSONObject f = feed(false);
        if (f == null) return null;
        StringBuilder b = new StringBuilder();
        if (lower.contains("on this day") || lower.contains("today in history")) {
            JSONArray a = f.optJSONArray("on_this_day");
            if (a == null || a.length() == 0) return null;
            b.append("On this day in history:\n");
            for (int i = 0; i < Math.min(6, a.length()); i++) {
                JSONObject e = a.optJSONObject(i);
                if (e != null) b.append("• ").append(e.optString("year")).append(": ").append(e.optString("text")).append('\n');
            }
        } else if (lower.contains("featured")) {
            JSONObject e = f.optJSONObject("featured");
            if (e == null) return null;
            b.append("Today's featured article: ").append(e.optString("title")).append(". ").append(e.optString("extract"));
        } else {
            JSONArray a = f.optJSONArray("news");
            if (a == null || a.length() == 0) return null;
            b.append("Latest headlines (my online self collected these ").append(f.optString("updated_at")).append("):\n");
            for (int i = 0; i < Math.min(8, a.length()); i++) {
                JSONObject e = a.optJSONObject(i);
                if (e != null) b.append("• ").append(e.optString("title")).append(" — ").append(e.optString("source")).append("\n  ").append(e.optString("link")).append('\n');
            }
        }
        return b.toString().trim();
    }

    public String idleLine() {
        JSONObject f = cachedFeed();
        if (f == null) return null;
        JSONArray a = f.optJSONArray("on_this_day");
        if (a != null && a.length() > 0 && Math.random() < 0.5) {
            JSONObject e = a.optJSONObject((int) (Math.random() * a.length()));
            if (e != null) return "[thinking] On this day in " + e.optString("year") + ": " + e.optString("text");
        }
        JSONArray l = f.optJSONArray("idle_lines");
        if (l != null && l.length() > 0) return l.optString((int) (Math.random() * l.length()));
        return null;
    }

    /** Latest release published by the build workflow, or null. */
    public JSONObject latestRelease() {
        JSONObject f = cachedFeed();
        return f == null ? null : f.optJSONObject("latest_release");
    }

    // ---------- online brain chat ----------
    public String chat(String text, String userName, String memories) throws Exception {
        JSONObject f = feed(false);
        int issue = f == null ? 0 : f.optInt("inbox_issue", 0);
        if (issue == 0) throw new Exception("online inbox not ready");
        String token = prefs().getString("gh_token", "");
        String key = prefs().getString("chat_key", "");
        String id = UUID.randomUUID().toString();
        JSONObject msg = new JSONObject().put("id", id).put("text", text).put("name", userName == null ? "" : userName)
                .put("memories", memories == null ? "" : memories).put("sent", System.currentTimeMillis());
        Map<String, String> h = new HashMap<>();
        h.put("Authorization", "Bearer " + token);
        h.put("Accept", "application/vnd.github+json");
        h.put("Content-Type", "application/json");
        String api = "https://api.github.com/repos/" + repo() + "/issues/" + issue + "/comments";
        SimpleDateFormat iso = new SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US);
        iso.setTimeZone(TimeZone.getTimeZone("UTC"));
        String since = iso.format(new Date(System.currentTimeMillis() - 60_000));
        Http.post(api, h, new JSONObject().put("body", encrypt(key, msg.toString())).toString(), 30000);
        long deadline = System.currentTimeMillis() + 150_000;
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(5000);
            JSONArray comments = new JSONArray(Http.get(api + "?per_page=100&since=" + since, h));
            for (int i = comments.length() - 1; i >= 0; i--) {
                String body = comments.getJSONObject(i).optString("body");
                if (!body.startsWith("awk1:")) continue;
                try {
                    JSONObject r = new JSONObject(decrypt(key, body));
                    if (id.equals(r.optString("re"))) return r.optString("text");
                } catch (Exception ignored) {}
            }
        }
        throw new Exception("online brain didn't answer in time");
    }

    // AES-256-GCM, key = SHA-256(passphrase). Wire format: "awk1:" + base64(iv[12] || ciphertext+tag)
    static byte[] keyBytes(String pass) throws Exception {
        return MessageDigest.getInstance("SHA-256").digest(pass.getBytes(StandardCharsets.UTF_8));
    }

    public static String encrypt(String pass, String plain) throws Exception {
        byte[] iv = new byte[12];
        new SecureRandom().nextBytes(iv);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes(pass), "AES"), new GCMParameterSpec(128, iv));
        byte[] ct = c.doFinal(plain.getBytes(StandardCharsets.UTF_8));
        byte[] all = new byte[12 + ct.length];
        System.arraycopy(iv, 0, all, 0, 12);
        System.arraycopy(ct, 0, all, 12, ct.length);
        return "awk1:" + Base64.encodeToString(all, Base64.NO_WRAP);
    }

    public static String decrypt(String pass, String wire) throws Exception {
        byte[] all = Base64.decode(wire.substring(5).trim(), Base64.NO_WRAP);
        Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(keyBytes(pass), "AES"), new GCMParameterSpec(128, all, 0, 12));
        return new String(c.doFinal(all, 12, all.length - 12), StandardCharsets.UTF_8);
    }
}
