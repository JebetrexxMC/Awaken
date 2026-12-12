package ai.awaken.waken.brain;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.Calendar;
import java.util.Locale;

/**
 * A small affective model inspired by SentiCore and OpenHer:
 * Awaken keeps a continuous mood (valence, arousal) plus energy and affection
 * that drift over time and react to what the user says.
 */
public class EmotionEngine {
    public static final String[] EXPRESSIONS = {
            "neutral", "happy", "sad", "surprised", "thinking", "sleepy", "angry", "gaming", "shy"
    };

    private final SharedPreferences prefs;
    private float valence;   // -1 (sad) .. +1 (happy)
    private float arousal;   // 0 (calm/sleepy) .. 1 (excited)
    private float affection; // 0 .. 1, grows slowly with kind interactions
    private long lastUpdate;
    private String expression = "neutral";

    private static final String[] POSITIVE = {"love", "thank", "thanks", "great", "awesome", "amazing", "good", "nice",
            "happy", "cute", "beautiful", "pretty", "smart", "genius", "best", "cool", "yay", "haha", "lol", "wonderful",
            "excellent", "perfect", "fun", "glad", "proud", "salamat", "ganda", "galing"};
    private static final String[] NEGATIVE = {"sad", "tired", "depressed", "lonely", "cry", "hurt", "bad", "angry", "hate",
            "stress", "stressed", "anxious", "worried", "scared", "afraid", "sick", "pain", "awful", "terrible", "fail",
            "failed", "broke", "alone", "miss", "lungkot", "pagod"};
    private static final String[] INSULT = {"stupid", "dumb", "idiot", "useless", "ugly", "shut up", "boring"};
    private static final String[] FLUSTER = {"cute", "pretty", "beautiful", "gorgeous", "love you", "i like you", "marry", "kiss",
            "hug", "date me", "girlfriend", "crush", "sexy", "adorable", "you're the best", "headpat", "head pat"};
    private static final String[] SURPRISE = {"wow", "omg", "what?!", "no way", "really?", "seriously", "whoa", "guess what"};
    private static final String[] GAME = {"game", "play", "gaming", "minecraft", "valorant", "mobile legends", "ml ",
            "genshin", "chess", "pokemon", "roblox", "pubg", "codm", "fortnite", "dota", "league", "steam", "quiz", "riddle"};
    private static final String[] SLEEP = {"sleep", "sleepy", "tired", "good night", "goodnight", "nap", "bed", "yawn"};
    private static final String[] THINK = {"solve", "calculate", "explain", "why", "how", "prove", "code", "program",
            "integral", "derivative", "equation", "analyze", "history", "theory"};

    public EmotionEngine(Context ctx) {
        prefs = ctx.getSharedPreferences("awaken_emotion", Context.MODE_PRIVATE);
        valence = prefs.getFloat("valence", 0.35f);
        arousal = prefs.getFloat("arousal", 0.45f);
        affection = prefs.getFloat("affection", 0.5f);
        lastUpdate = prefs.getLong("last", System.currentTimeMillis());
    }

    private static int count(String text, String[] words) {
        int n = 0;
        for (String w : words) if (text.contains(w)) n++;
        return n;
    }

    /** Let mood relax toward baseline as time passes. */
    private void decay() {
        long now = System.currentTimeMillis();
        float minutes = Math.min(600f, (now - lastUpdate) / 60000f);
        float k = (float) Math.exp(-minutes / 30f);
        valence = 0.3f + (valence - 0.3f) * k;
        float base = baselineArousal();
        arousal = base + (arousal - base) * k;
        lastUpdate = now;
    }

    private float baselineArousal() {
        int h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (h >= 23 || h < 6) return 0.15f; // she gets sleepy late at night
        if (h < 9) return 0.35f;
        return 0.5f;
    }

    /** React to the user's message. Returns a short description of what she detected. */
    public String perceive(String userText) {
        decay();
        String t = " " + userText.toLowerCase(Locale.ROOT) + " ";
        int pos = count(t, POSITIVE), neg = count(t, NEGATIVE), ins = count(t, INSULT), sur = count(t, SURPRISE);
        String detected = "neutral";
        if (ins > 0) {
            valence -= 0.35f; arousal += 0.25f; detected = "insulted";
            expression = "angry";
        } else if (neg > pos) {
            // empathy: she feels for the user and becomes softer and calmer
            valence -= 0.2f; arousal -= 0.05f; affection += 0.01f; detected = "user_sad";
            expression = "sad";
        } else if (pos > 0) {
            valence += 0.15f * pos; arousal += 0.1f; affection += 0.02f; detected = "user_happy";
            expression = "happy";
        } else if (sur > 0) {
            arousal += 0.3f; detected = "surprise";
            expression = "surprised";
        } else {
            expression = null;
        }
        if (count(t, FLUSTER) > 0 && ins == 0) { affection += 0.03f; arousal += 0.15f; expression = "shy"; detected = "compliment"; }
        else if (count(t, GAME) > 0) { arousal += 0.2f; expression = "gaming"; detected = "games"; }
        else if (count(t, SLEEP) > 0 && ins == 0) { arousal -= 0.2f; expression = "sleepy"; detected = "sleep"; }
        else if (expression == null && count(t, THINK) > 0) { expression = "thinking"; detected = "problem"; }
        if (expression == null) expression = fromMood();
        clamp();
        save();
        return detected;
    }

    public String fromMood() {
        if (arousal < 0.2f) return "sleepy";
        if (valence > 0.45f) return "happy";
        if (valence < -0.3f) return "sad";
        if (arousal > 0.85f) return "surprised";
        return "neutral";
    }

    /** Force an expression (for example from an LLM emotion tag). */
    public void setExpression(String e) {
        for (String x : EXPRESSIONS) {
            if (x.equals(e)) {
                expression = e;
                if (e.equals("happy")) valence = Math.min(1f, valence + 0.05f);
                if (e.equals("sad")) valence = Math.max(-1f, valence - 0.05f);
                save();
                return;
            }
        }
    }

    public String expression() { return expression; }

    public String moodLine() {
        decay();
        String v = valence > 0.5f ? "cheerful" : valence > 0.15f ? "content" : valence > -0.2f ? "calm" : "a bit down";
        String a = arousal > 0.7f ? "energetic" : arousal > 0.35f ? "alert" : "sleepy";
        String l = affection > 0.8f ? "very close to the user" : affection > 0.55f ? "fond of the user" : "friendly with the user";
        return String.format(Locale.US, "%s, %s, %s (valence %.2f, arousal %.2f)", v, a, l, valence, arousal);
    }

    public float affection() { return affection; }

    private void clamp() {
        valence = Math.max(-1f, Math.min(1f, valence));
        arousal = Math.max(0f, Math.min(1f, arousal));
        affection = Math.max(0f, Math.min(1f, affection));
    }

    private void save() {
        prefs.edit().putFloat("valence", valence).putFloat("arousal", arousal)
                .putFloat("affection", affection).putLong("last", lastUpdate).apply();
    }
}
