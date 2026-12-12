package ai.awaken.waken.brain;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Long-term memory, inspired by cognee, supermemory, honcho, agent-memory and memvid.
 * Stores facts about the user plus the conversation log, and retrieves the most
 * relevant memories with a lightweight lexical + recency score (fully offline).
 */
public class MemoryStore extends SQLiteOpenHelper {
    public static class Memory {
        public long id; public String kind; public String text; public long created; public float score;
    }
    public static class Message {
        public String role; public String text; public long created;
    }

    private static final Set<String> STOP = new HashSet<>();
    static {
        for (String s : ("a an the i me my you your is are was were be to of and or in on at for with it this that "
                + "do does did can could would should what who how why when where which am im i'm about just so "
                + "please tell know like").split(" ")) STOP.add(s);
    }

    private static final Pattern[] FACT_PATTERNS = {
            Pattern.compile("\\bmy name is ([\\p{L} .'-]{2,40})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bcall me ([\\p{L} .'-]{2,30})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bi (?:really )?(?:like|love|enjoy|adore) ([^.!?]{2,80})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bi (?:hate|dislike|can't stand) ([^.!?]{2,80})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bi(?: am|'m) (?:a |an )?((?:student|developer|programmer|engineer|teacher|nurse|doctor|gamer|builder|designer|artist|writer)[^.!?]{0,60})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bi live in ([^.!?]{2,60})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bmy birthday is ([^.!?]{2,40})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bmy favou?rite ([^.!?]{2,80})", Pattern.CASE_INSENSITIVE),
            Pattern.compile("\\bremember (?:that )?([^!?]{3,200})", Pattern.CASE_INSENSITIVE),
    };

    public MemoryStore(Context ctx) { super(ctx, "awaken_memory.db", null, 1); }

    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE memories(id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT, text TEXT, created INTEGER, hits INTEGER DEFAULT 0)");
        db.execSQL("CREATE TABLE messages(id INTEGER PRIMARY KEY AUTOINCREMENT, role TEXT, text TEXT, created INTEGER)");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int o, int n) {}

    /** Extract and store facts from a user message. Returns the facts learned. */
    public List<String> observe(String userText) {
        List<String> learned = new ArrayList<>();
        for (int i = 0; i < FACT_PATTERNS.length; i++) {
            Matcher m = FACT_PATTERNS[i].matcher(userText);
            while (m.find()) {
                String v = m.group(1).trim().replaceAll("\\s+", " ");
                String fact;
                switch (i) {
                    case 0: case 1: fact = "The user's name is " + capitalize(firstWords(v, 3)) + "."; break;
                    case 2: fact = "The user likes " + v + "."; break;
                    case 3: fact = "The user dislikes " + v + "."; break;
                    case 4: fact = "The user is " + v + "."; break;
                    case 5: fact = "The user lives in " + v + "."; break;
                    case 6: fact = "The user's birthday is " + v + "."; break;
                    case 7: fact = "The user's favorite " + v + "."; break;
                    default: fact = "User asked me to remember: " + v + "."; break;
                }
                if (add(i <= 1 ? "identity" : "fact", fact)) learned.add(fact);
            }
        }
        return learned;
    }

    private static String firstWords(String s, int n) {
        String[] p = s.split(" ");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(n, p.length); i++) {
            String w = p[i];
            if (STOP.contains(w.toLowerCase(Locale.ROOT)) || w.equalsIgnoreCase("and") || w.equalsIgnoreCase("but")) break;
            if (b.length() > 0) b.append(' ');
            b.append(w);
        }
        return b.length() == 0 ? p[0] : b.toString();
    }

    private static String capitalize(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    public boolean add(String kind, String text) {
        SQLiteDatabase db = getWritableDatabase();
        try (Cursor c = db.rawQuery("SELECT id FROM memories WHERE lower(text)=lower(?)", new String[]{text})) {
            if (c.moveToFirst()) return false;
        }
        if (kind.equals("identity")) db.delete("memories", "kind='identity'", null);
        ContentValues v = new ContentValues();
        v.put("kind", kind); v.put("text", text); v.put("created", System.currentTimeMillis());
        db.insert("memories", null, v);
        return true;
    }

    public String userName() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT text FROM memories WHERE kind='identity' ORDER BY id DESC LIMIT 1", null)) {
            if (c.moveToFirst()) {
                String t = c.getString(0);
                return t.replace("The user's name is ", "").replace(".", "").trim();
            }
        }
        return null;
    }

    static Set<String> tokens(String s) {
        Set<String> out = new HashSet<>();
        for (String w : s.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() > 2 && !STOP.contains(w)) out.add(w.endsWith("s") && w.length() > 4 ? w.substring(0, w.length() - 1) : w);
        }
        return out;
    }

    /** Return the top-k relevant memories for a query. Identity is always included. */
    public List<Memory> recall(String query, int k) {
        Set<String> q = tokens(query);
        List<Memory> all = all();
        long now = System.currentTimeMillis();
        for (Memory m : all) {
            Set<String> t = tokens(m.text);
            int overlap = 0;
            for (String w : q) if (t.contains(w)) overlap++;
            float recency = (float) Math.exp(-(now - m.created) / (1000f * 60 * 60 * 24 * 30));
            m.score = overlap * 2f + recency * 0.5f + (m.kind.equals("identity") ? 10f : 0f);
        }
        all.sort((a, b) -> Float.compare(b.score, a.score));
        return all.subList(0, Math.min(k, all.size()));
    }

    public String recallText(String query, int k) {
        StringBuilder b = new StringBuilder();
        for (Memory m : recall(query, k)) b.append("- ").append(m.text).append('\n');
        return b.toString().trim();
    }

    public List<Memory> all() {
        List<Memory> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT id,kind,text,created FROM memories ORDER BY id DESC", null)) {
            while (c.moveToNext()) {
                Memory m = new Memory();
                m.id = c.getLong(0); m.kind = c.getString(1); m.text = c.getString(2); m.created = c.getLong(3);
                out.add(m);
            }
        }
        return out;
    }

    public void delete(long id) { getWritableDatabase().delete("memories", "id=?", new String[]{String.valueOf(id)}); }

    public void clearAll() {
        getWritableDatabase().delete("memories", null, null);
        getWritableDatabase().delete("messages", null, null);
    }

    public void log(String role, String text) {
        ContentValues v = new ContentValues();
        v.put("role", role); v.put("text", text); v.put("created", System.currentTimeMillis());
        getWritableDatabase().insert("messages", null, v);
        // keep the log bounded
        getWritableDatabase().execSQL("DELETE FROM messages WHERE id <= (SELECT id FROM messages ORDER BY id DESC LIMIT 1 OFFSET 2000)");
    }

    /** Most recent messages in chronological order. */
    public List<Message> recent(int n) {
        List<Message> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT role,text,created FROM messages ORDER BY id DESC LIMIT " + n, null)) {
            while (c.moveToNext()) {
                Message m = new Message();
                m.role = c.getString(0); m.text = c.getString(1); m.created = c.getLong(2);
                out.add(0, m);
            }
        }
        return out;
    }

    public int messageCount() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT count(*) FROM messages", null)) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }
}
