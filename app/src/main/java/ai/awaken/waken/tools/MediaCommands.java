package ai.awaken.waken.tools;

import android.app.SearchManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.KeyEvent;

import java.net.URLEncoder;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * "Hey Awaken, um, can you play [song] on Spotify" / "play YouTube [anything]".
 *
 * Parses spoken music/video requests, searches YouTube without an API key (same idea as yt-dlp's
 * ytsearch / PyWhatKit's playonyt / mcp-youtube), and asks the Spotify app to search-and-play
 * (Android's standard play-from-search intent, the on-phone equivalent of spotipy / spotify-mcp-server).
 */
public final class MediaCommands {
    private MediaCommands() {}

    public static final String SPOTIFY_PKG = "com.spotify.music";

    /** What the user asked for. */
    public static final class Cmd {
        public final String kind;   // spotify | youtube | play (default service) | control
        public final String arg;    // query, or control verb: pause, resume, next, prev, close, bigger, smaller
        Cmd(String k, String a) { kind = k; arg = a; }
    }

    private static final Pattern FILLER = Pattern.compile(
            "^(?:hey|hi|yo|okay|ok|so|and|awaken|waken|a wake in|uh+m*|u+m+|hm+|hmm+|erm|well|like|please|pls|kindly|"
                    + "can you|could you|would you|will you|can u|could u|would you mind|i want you to|i want to|i wanna|let's|lets|"
                    + "maybe|just|go|quickly)[,.!]?\\s+", Pattern.CASE_INSENSITIVE);
    private static final String VERB = "(?:play|put on|playing|start|blast|queue|watch|show me|open|search(?: for)?|find|look up|listen to|hear)";
    private static final Pattern YT_PREFIX = Pattern.compile("^(?:" + VERB + "\\s+)?(?:on\\s+|in\\s+)?(?:youtube|you tube|yt)\\s+(?:for\\s+|video\\s+|videos\\s+)?(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern YT_SUFFIX = Pattern.compile("^" + VERB + "\\s+(.+?)\\s+(?:on|in|from|using|with|at)\\s+(?:youtube|you tube|yt)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SP_PREFIX = Pattern.compile("^(?:" + VERB + "\\s+)?(?:on\\s+|in\\s+)?spotify\\s+(?:for\\s+|play\\s+)?(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern SP_SUFFIX = Pattern.compile("^" + VERB + "\\s+(.+?)\\s+(?:on|in|from|using|with|at)\\s+spotify$", Pattern.CASE_INSENSITIVE);
    private static final Pattern WATCH = Pattern.compile("^(?:watch|show me)\\s+(?:a\\s+|the\\s+|some\\s+)?(?:video|videos|clip)?\\s*(?:of|about|on)?\\s*(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PLAY = Pattern.compile("^(?:play|put on|blast|queue|listen to|i want to hear|let me hear)\\s+(?:me\\s+)?(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern NOT_MEDIA = Pattern.compile("\\b(game|games|with me|rock paper|chess|tag|pretend|a trick|dead|dumb|along|fair|nice|catch|hide and seek|truth or dare|20 questions|twenty questions|role ?play)\\b", Pattern.CASE_INSENSITIVE);

    private static final Pattern C_PAUSE = Pattern.compile("^(?:pause|stop|hold on|mute)(?: it| that| this)?(?: the)?(?: music| song| video| youtube| spotify| playing| track)?(?: for a (?:sec|second|moment))?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern C_RESUME = Pattern.compile("^(?:resume|continue|unpause|keep playing|play it again|play again)(?: it| the)?(?: music| song| video)?$", Pattern.CASE_INSENSITIVE);
    private static final Pattern C_NEXT = Pattern.compile("^(?:next|skip)(?: it| this| that| the)?(?: one| song| track| video)?$|^(?:play )?(?:the )?next (?:one|song|track|video)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern C_PREV = Pattern.compile("^(?:previous|go back|back|last)(?: one| song| track| video)?$|^play (?:the )?(?:previous|last) (?:one|song|track)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern C_CLOSE = Pattern.compile("^(?:close|exit|hide|turn off|remove|stop)(?: the)? (?:video|youtube|player|you tube|window)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern C_BIG = Pattern.compile("^(?:make (?:it|the video) )?(?:bigger|larger|full ?screen|maximi[sz]e)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern C_SMALL = Pattern.compile("^(?:make (?:it|the video) )?(?:smaller|tiny|mini|minimi[sz]e)$", Pattern.CASE_INSENSITIVE);

    public static String stripFillers(String t) {
        String s = t.trim().replaceAll("[\\s]+", " ");
        for (int i = 0; i < 8; i++) {
            Matcher m = FILLER.matcher(s);
            if (!m.find()) break;
            s = s.substring(m.end()).trim();
        }
        s = s.replaceAll("[?.!]+$", "").trim();
        for (int i = 0; i < 3; i++) s = s.replaceAll("(?i)[,]?\\s+(please|pls|for me|now|right now|thanks|thank you|okay|ok)$", "").trim();
        return s;
    }

    private static String cleanQuery(String q) {
        String s = q.trim()
                .replaceAll("(?i)\\s+(for me|please|pls|now|right now|real quick|thanks|thank you)$", "")
                .replaceAll("(?i)^(the song|the track|a song called|song called|the music|music|song|some|a|the video of|video of)\\s+", "")
                .replaceAll("(?i)\\s+(for me|please)$", "")
                .trim();
        return s;
    }

    public static Cmd parse(String raw) {
        if (raw == null) return null;
        String s = stripFillers(raw);
        if (s.isEmpty()) return null;
        if (C_CLOSE.matcher(s).matches()) return new Cmd("control", "close");
        if (C_PAUSE.matcher(s).matches()) return new Cmd("control", "pause");
        if (C_RESUME.matcher(s).matches()) return new Cmd("control", "resume");
        if (C_NEXT.matcher(s).matches()) return new Cmd("control", "next");
        if (C_PREV.matcher(s).matches()) return new Cmd("control", "prev");
        if (C_BIG.matcher(s).matches()) return new Cmd("control", "bigger");
        if (C_SMALL.matcher(s).matches()) return new Cmd("control", "smaller");
        Matcher m;
        if ((m = YT_SUFFIX.matcher(s)).matches() || (m = YT_PREFIX.matcher(s)).matches()) {
            String q = cleanQuery(m.group(1));
            return q.isEmpty() ? null : new Cmd("youtube", q);
        }
        if ((m = SP_SUFFIX.matcher(s)).matches() || (m = SP_PREFIX.matcher(s)).matches()) {
            String q = cleanQuery(m.group(1));
            return q.isEmpty() ? null : new Cmd("spotify", q);
        }
        if ((m = WATCH.matcher(s)).matches() && !NOT_MEDIA.matcher(s).find()) {
            String q = cleanQuery(m.group(1));
            if (!q.isEmpty() && !q.matches("(?i)(me|out|it|this|that)")) return new Cmd("youtube", q);
        }
        if ((m = PLAY.matcher(s)).matches() && !NOT_MEDIA.matcher(s).find()) {
            String q = cleanQuery(m.group(1));
            if (!q.isEmpty() && !q.matches("(?i)(it|this|that|something|music|a song|some music|anything)")) return new Cmd("play", q);
            if (!q.isEmpty()) return new Cmd("play", "chill hits");
        }
        return null;
    }

    // ------------------------------------------------------------------ YouTube (no API key)
    public static final class Video {
        public final String id, title;
        Video(String i, String t) { id = i; title = t; }
    }

    private static final Pattern YT_ITEM = Pattern.compile("\"videoRenderer\":\\{\"videoId\":\"([\\w-]{11})\".*?\"title\":\\{\"runs\":\\[\\{\"text\":\"((?:[^\"\\\\]|\\\\.)*)\"", Pattern.DOTALL);

    public static Video searchYouTube(String query) throws Exception {
        Map<String, String> h = new HashMap<>();
        h.put("User-Agent", "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36");
        h.put("Accept-Language", "en-US,en;q=0.9");
        String html = Http.get("https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8")
                + "&sp=EgIQAQ%253D%253D", h);
        Matcher m = YT_ITEM.matcher(html);
        if (m.find()) return new Video(m.group(1), unescape(m.group(2)));
        Matcher id = Pattern.compile("\"videoId\":\"([\\w-]{11})\"").matcher(html);
        if (id.find()) return new Video(id.group(1), query);
        return null;
    }

    private static String unescape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < s.length()) {
                char n = s.charAt(++i);
                if (n == 'u' && i + 4 < s.length()) {
                    try { b.append((char) Integer.parseInt(s.substring(i + 1, i + 5), 16)); i += 4; } catch (Exception e) { b.append(n); }
                } else if (n == 'n') b.append(' ');
                else b.append(n);
            } else b.append(c);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ Spotify
    public static boolean spotifyInstalled(Context ctx) {
        try { ctx.getPackageManager().getPackageInfo(SPOTIFY_PKG, 0); return true; }
        catch (PackageManager.NameNotFoundException e) { return false; }
    }

    /** Asks the Spotify app to search and start playing the best match. Returns false if Spotify can't be opened. */
    public static boolean playOnSpotify(Context ctx, String query) {
        if (!spotifyInstalled(ctx)) return false;
        try {
            Intent i = new Intent(MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH);
            i.setPackage(SPOTIFY_PKG);
            i.putExtra(SearchManager.QUERY, query);
            i.putExtra(MediaStore.EXTRA_MEDIA_FOCUS, "vnd.android.cursor.item/*");
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return true;
        } catch (ActivityNotFoundException | SecurityException e) {
            try {
                Intent v = new Intent(Intent.ACTION_VIEW, Uri.parse("spotify:search:" + Uri.encode(query)));
                v.setPackage(SPOTIFY_PKG);
                v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(v);
                return true;
            } catch (Exception e2) { return false; }
        }
    }

    public static void openUrl(Context ctx, String url, String pkg) {
        Intent v = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
        if (pkg != null) v.setPackage(pkg);
        v.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { ctx.startActivity(v); }
        catch (Exception e) { if (pkg != null) openUrl(ctx, url, null); }
    }

    /** Sends a media key to whatever is playing (Spotify, YouTube Music, ...). verb: pause, resume, next, prev. */
    public static void mediaKey(Context ctx, String verb) {
        AudioManager am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        if (am == null) return;
        int code;
        switch (verb) {
            case "pause": code = KeyEvent.KEYCODE_MEDIA_PAUSE; break;
            case "resume": code = KeyEvent.KEYCODE_MEDIA_PLAY; break;
            case "next": code = KeyEvent.KEYCODE_MEDIA_NEXT; break;
            case "prev": code = KeyEvent.KEYCODE_MEDIA_PREVIOUS; break;
            default: return;
        }
        long t = SystemClock.uptimeMillis();
        am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_DOWN, code, 0));
        am.dispatchMediaKeyEvent(new KeyEvent(t, t, KeyEvent.ACTION_UP, code, 0));
    }

    public static String lowerTitle(String t) { return t == null ? "" : t.toLowerCase(Locale.ROOT); }
}
