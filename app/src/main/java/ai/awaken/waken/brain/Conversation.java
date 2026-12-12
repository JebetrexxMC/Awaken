package ai.awaken.waken.brain;

import java.util.Locale;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Follows what you actually say, like a person in a conversation (v1.7).
 *
 * Before, anything that started with "hey" got a greeting and the rest of the sentence was thrown away, and
 * anything she didn't recognise got a generic "tell me more" / "and then what happened?" that ignored your
 * words. This keeps track of the conversation (what she asked you, what you said last) and answers using
 * your own words: reflections ("You went to the mall? How was it?"), answers to her questions, opinions for
 * "do you like...", honest answers for "can you...", and yes/no replies that follow her last question.
 *
 * Pure Java (no Android), so it's unit-testable.
 */
public final class Conversation {
    private final Random rnd = new Random();

    /** What she asked last, so an answer like "Minecraft" or "yes" can be understood. */
    public String askedTopic = null;      // name, games, food, live, music, day, feel, generic
    public String lastAssistant = "";
    public String lastUser = "";
    public String prevUser = "";
    public String topic = null;           // what we're talking about (a noun phrase from the user)

    private static final Pattern OPENER = Pattern.compile(
            "^(?:(?:hey|hi|hello|hiya|yo|oi|ok|okay|um+|uh+|erm|so|well|oh|ah|listen|excuse me|psst)(?:\\s+there)?[\\s,!.?]+)*"
                    + "(?:(?:hey\\s+)?(?:awaken|waken|a wake in|awake in|awaking)[\\s,!.?]*)?", Pattern.CASE_INSENSITIVE);

    /** "hey Awaken, what's the date" -> "what's the date". Returns "" when it was only a call-out ("hey", "Awaken?"). */
    public static String stripOpener(String text) {
        String t = text.trim();
        String single = t.toLowerCase(Locale.ROOT).replaceAll("[\\s,!.?]+$", "");
        if (single.matches("(hey|hi|hello|hiya|yo|oi|ok|okay|um+|uh+|excuse me|psst|listen)(\\s+there)?(\\s+(awaken|waken|a wake in|awake in))?"
                + "|(awaken|waken|a wake in|awake in)|(are you there|you there|can you hear me)(\\s+(awaken|waken))?")) return "";
        Matcher m = OPENER.matcher(t);
        if (m.lookingAt() && m.end() > 0 && m.end() < t.length()) {
            String rest = t.substring(m.end()).trim();
            // keep real greetings like "hey how are you" intact enough to be understood
            if (!rest.isEmpty()) return rest;
        }
        return t;
    }

    /** True for "hey", "hi Awaken", "Awaken?", "are you there" - she should just answer briefly and listen. */
    public static boolean isCallOut(String text) { return stripOpener(text).isEmpty(); }

    public String callOutReply(String name) {
        String c = name == null ? "" : ", " + name;
        askedTopic = "generic";
        return pick("[happy] Hm? Yeah" + c + "?", "[happy] I'm here" + c + ". What's up?", "[neutral] Mm? What is it?",
                "[happy] Yes" + c + "? Tell me.", "[happy] Hehe, hi" + c + ". What's on your mind?");
    }

    /** Remember the turn (call after every reply). */
    public void turn(String user, String assistant) {
        prevUser = lastUser;
        lastUser = user;
        lastAssistant = assistant == null ? "" : assistant;
        askedTopic = topicOf(lastAssistant);
    }

    /** She said something on her own (greeting, idle line): remember it so the user's answer makes sense. */
    public void said(String assistant) {
        if (assistant == null) return;
        lastAssistant = assistant.replaceAll("\\[\\w+]\\s*", "");
        askedTopic = topicOf(lastAssistant);
    }

    /** Which of her own questions the last line was, if any. */
    static String topicOf(String a) {
        if (a == null || !a.contains("?")) return null;
        // only her LAST question counts ("...I can play music. Want one of those?" is not a music question)
        String q = a.substring(0, a.lastIndexOf('?') + 1);
        int cut = Math.max(Math.max(q.lastIndexOf(". "), q.lastIndexOf("! ")), Math.max(q.lastIndexOf("... "), q.lastIndexOf("? ", q.length() - 2)));
        if (cut >= 0) q = q.substring(cut + 1);
        String l = q.toLowerCase(Locale.ROOT);
        if (l.matches(".*\\b(your name|can i ask your name|what's your name|call you)\\b.*")) return "name";
        if (l.matches(".*\\bwhat games\\b.*|.*\\bgames do you\\b.*")) return "games";
        if (l.matches(".*\\b(favorite food|what are you having|what'?s your favorite)\\b.*")) return "food";
        if (l.matches(".*\\bwhere do you live\\b.*")) return "live";
        if (l.matches(".*\\b(music|song)\\b.*")) return "music";
        if (l.matches(".*\\b(how was your day|how'?s your day|long day|what happened|did something happen|how was it)\\b.*")) return "day";
        if (l.matches(".*\\b(how about you|what about you|and you)\\b.*")) return "aboutyou";
        if (l.matches(".*\\b(want to talk|wanna talk|should i distract you|what'?s been weighing)\\b.*")) return "feel";
        if (l.matches(".*\\b(what are we doing|what do you need|what'?s up|what is it|what'?s on your mind|tell me)\\b.*")) return "generic";
        return "question";
    }

    // ------------------------------------------------------------------ the reply

    /**
     * A reply that follows the user's words, or null to let the other offline answers handle it.
     * @param memory callback to save facts (may be null)
     */
    public String reply(String text, String name, Saver memory) {
        String r = early(text, name, memory);
        return r != null ? r : late(text, name, memory);
    }

    /** Things that must win over keyword replies: answers to her question, yes/no, "what did I say". */
    public String early(String text, String name, Saver memory) {
        String t = text.trim().replaceAll("[.!]+$", "");
        String l = t.toLowerCase(Locale.ROOT).replace("’", "'");
        String c = name == null ? "" : ", " + name;

        // ---- meta: "what did I say", "what were we talking about", "you're not listening" ----
        if (l.matches(".*\\bwhat did i (just )?(say|said)\\b.*")) {
            return lastUser.isEmpty() ? "[thinking] Hmm, you haven't said much yet... I'm all ears."
                    : "[thinking] You said: \"" + lastUser + "\". Did I get it right?";
        }
        if (l.matches(".*\\bwhat (are|were) we (talking|talkin) about\\b.*")) {
            return topic != null ? "[thinking] We were talking about " + topic + ". Want to keep going?"
                    : "[thinking] Hmm, nothing big yet. Pick a topic?";
        }
        if (l.matches(".*\\b(you'?re not listening|you are not listening|you didn'?t listen|that'?s not what i (said|asked|meant)|you ignored me|listen to me|you misunderstood)\\b.*")) {
            askedTopic = "generic";
            return "[sad] Ah, sorry" + c + "... I got that wrong. Say it one more time? I'm really listening now.";
        }
        if (l.matches("^(nevermind|never mind|forget it|nothing|nvm)$")) return "[neutral] Okay, okay. I'm here if you need me.";

        // ---- answers to the question she just asked ----
        String asked = askedTopic;
        boolean isQ = isQuestion(l);
        if (asked != null && !isQ) {
            String a = answerTo(asked, t, l, c, memory);
            if (a != null) return a;
        }

        Matcher pm = Pattern.compile("^i(?: mostly| usually)? (?:play|am playing|'m playing|main) (.+)$").matcher(l);
        if (pm.find()) {
            String g = clean(pm.group(1)); topic = g;
            if (memory != null) memory.save("The user plays " + g + ".");
            return "[gaming] You play " + reflect(g) + "? Ooh! What do you like most about it?";
        }

        // ---- yes / no / short reactions, in the context of what she said last ----
        if (l.matches("^(yes|yeah|yep|yup|sure|of course|ok|okay|alright|right|correct|true|mhm|uh huh|oo|opo|oo naman)( (please|i do|it is|sure))?$")) {
            if (asked != null && !asked.equals("generic") && lastAssistant.matches("(?is).*\\b(want|wanna|should i|shall we|let's|play)\\b.*"))
                return "[happy] Yay! Okay, let's do it then.";
            return pick("[happy] Hehe, okay! So what's next?", "[happy] Mm-hm! I knew it.", "[happy] Okay! Tell me what you're thinking.");
        }
        if (l.matches("^(no|nope|nah|not really|no thanks|not now|hindi|ayoko)( (thanks|thank you))?$")) {
            return pick("[neutral] Oh, okay. That's fine.", "[neutral] Alright, no pressure.", "[neutral] Okay! Just tell me if you change your mind.");
        }
        if (l.matches("^(lol|haha+|hehe+|lmao|xd)$")) return pick("[happy] Hehe, what's so funny?", "[happy] Ha ha, I made you laugh?");
        if (l.matches("^(wow|whoa|cool|nice|awesome|great|amazing)$")) return pick("[happy] Right?!", "[happy] Hehe, I know!");
        if (l.matches("^(why|why not|how come)$")) {
            return lastAssistant.isEmpty() ? "[thinking] Why what? Hehe." : "[thinking] Hmm, why? Because... honestly, I just feel that way. What do you think?";
        }
        if (l.matches("^(what|huh|hmm|what do you mean|what\\?)$")) {
            return lastAssistant.isEmpty() ? "[thinking] Hm? What's up?" : "[thinking] Sorry, let me say it simpler: " + shorten(lastAssistant);
        }

        return null;
    }

    /** Reflections and opinions: used after her caring / keyword replies had a chance. */
    public String late(String text, String name, Saver memory) {
        String t = text.trim().replaceAll("[.!]+$", "");
        String l = t.toLowerCase(Locale.ROOT).replace("’", "'");
        String c = name == null ? "" : ", " + name;
        // ---- questions about her opinions and abilities ----
        Matcher m;
        if ((m = Pattern.compile("^do you (?:like|love|enjoy) (.+)$").matcher(l)).find()) {
            String x = clean(m.group(1)); topic = x;
            return "[happy] " + pick("Hmm, " + x + "? Yeah, I think I do! What about you, do you like " + x + "?",
                    cap(x) + "? Ooh, I kinda like it. Why do you ask? Do you?",
                    "Honestly? " + cap(x) + "... yeah, I'm into that. Is it your thing?");
        }
        if ((m = Pattern.compile("^do you (?:hate|dislike) (.+)$").matcher(l)).find()) {
            String x = clean(m.group(1)); topic = x;
            return "[thinking] Hate " + x + "? Nah, I don't really hate stuff. Do you?";
        }
        if ((m = Pattern.compile("^what do you think (?:about|of) (.+)$").matcher(l)).find()) {
            String x = clean(m.group(1)); topic = x;
            return "[thinking] " + pick("Hmm, " + x + "... I think it's interesting. What do you think about it?",
                    "My honest take on " + x + "? I need to know more. Tell me your opinion first, hehe.");
        }
        if ((m = Pattern.compile("^(?:can|could|will|would) you (.+)$").matcher(l)).find()) {
            String x = clean(m.group(1)); topic = x;
            if (x.matches("(?s).*\\b(hear me|understand me|see me|listen)\\b.*")) return "[happy] Yes, I can hear you" + c + "! Go ahead.";
            if (x.matches("(?s).*\\b(help|talk|chat|play|sing|tell)\\b.*")) return null; // other handlers / skills
            return "[thinking] " + pick("Hmm, " + reflect(x) + "? I'm not sure I can do that yet... but I'll try my best. What do you need exactly?",
                    "I can't " + reflect(x) + " on my own yet, sorry. I can do math, look things up, play music, remember stuff, and talk. Want one of those?");
        }
        if ((m = Pattern.compile("^(?:are you|r u|are u) (.+)$").matcher(l)).find()) {
            String x = clean(m.group(1));
            if (x.matches("(?s).*\\b(ok|okay|fine|good|alright|there|awake|listening|here)\\b.*")) return "[happy] Yeah, I'm here and I'm okay" + c + ". What's up?";
            return "[thinking] Am I " + x + "? Hmm... maybe a little, hehe. Why, do I seem " + x + "?";
        }
        if (l.matches("^(what are you doing|what'?re you doing|wyd|what you doing|ano ginagawa mo)$")) {
            return "[happy] " + pick("Just standing here on your screen, thinking about history. And talking to you!", "Waiting for you to talk to me, hehe. What are you doing?");
        }
        if (l.matches("^(what'?s up|sup|wassup|whats up)$")) return "[happy] Not much! Just here with you. What's up with you?";

        // ---- statements about the user: reflect them back and ask about it ----
        if ((m = Pattern.compile("^i (?:just |really |kinda |kind of )?(went|go|did|made|saw|watched|played|ate|bought|got|finished|started|met|visited|tried|learned|built|won|lost|passed|failed) (.+)$").matcher(l)).find()) {
            String verb = m.group(1), what = clean(m.group(2)); topic = what;
            String v = verb.equals("go") ? "go" : verb;
            if (verb.matches("won|passed|finished|built|made|got|learned")) return "[happy] Wait, you " + v + " " + reflect(what) + "? That's awesome! How do you feel about it?";
            if (verb.matches("lost|failed")) return "[sad] Aww, you " + v + " " + reflect(what) + "? I'm sorry... are you okay?";
            return "[happy] " + pick("You " + v + " " + reflect(what) + "? Ooh, how was it?", "Oh, you " + v + " " + reflect(what) + "! Was it fun?");
        }
        if ((m = Pattern.compile("^i (?:want|wanna|need|would like|'d like) (?:to )?(.+)$").matcher(l)).find()) {
            String x = clean(m.group(1)); topic = x;
            return "[thinking] " + pick("You want to " + reflect(x) + "? How come?", "Oh, " + reflect(x) + "? I can help if you want. What's stopping you?")
                    .replace("want to to ", "want to ");
        }
        if ((m = Pattern.compile("^i (?:think|guess|believe|feel like) (.+)$").matcher(l)).find()) {
            String x = clean(m.group(1)); topic = x;
            return "[thinking] " + pick("Hmm, you think " + reflect(x) + "? Why's that?", "Oh? What makes you think " + reflect(x) + "?");
        }
        if ((m = Pattern.compile("^i (?:can'?t|cannot|couldn'?t) (.+)$").matcher(l)).find()) {
            String x = clean(m.group(1)); topic = x;
            return "[sad] You can't " + reflect(x) + "? What's making it hard? Maybe I can help.";
        }
        if ((m = Pattern.compile("^i(?:'m| am) (?:going to|gonna) (.+)$").matcher(l)).find()) {
            String x = clean(m.group(1)); topic = x;
            return "[happy] Ooh, you're going to " + reflect(x) + "? When?";
        }
        if ((m = Pattern.compile("^i(?:'m| am) (?:so |really |very |kinda )?(\\w+)$").matcher(l)).find()) {
            String x = m.group(1);
            if (x.matches("happy|excited|good|great|fine|okay|ok|glad")) return "[happy] Yay, you're " + x + "! What happened?";
            if (x.matches("bored")) return null; // game suggestion handler
            return "[thinking] You're " + x + "? Hmm, how come?";
        }
        if ((m = Pattern.compile("^my (\\w+(?: \\w+)?) (?:is|are|was|were) (.+)$").matcher(l)).find()) {
            String what = m.group(1), v = clean(m.group(2)); topic = "your " + what;
            if (memory != null) memory.save("The user's " + what + " is " + v + ".");
            return "[happy] Your " + what + " is " + reflect(v) + "? Ooh, tell me about it. I'll remember that.";
        }
        if ((m = Pattern.compile("^(?:my|our) (.+)$").matcher(l)).find() && l.split("\\s+").length >= 3) {
            String x = clean(m.group(1)); topic = "your " + firstWords(x, 3);
            return "[thinking] Your " + reflect(x) + "? Hmm... what happened?";
        }
        if ((m = Pattern.compile("^(?:because|cause|coz|kasi) (.+)$").matcher(l)).find()) {
            String x = clean(m.group(1));
            return "[thinking] Oh, because " + reflect(x) + "... that makes sense. Then what?";
        }
        return null;
    }

    /** Fallback when nothing else knew what to say: still uses the user's own words. */
    public String fallback(String text, String name) {
        String t = text.trim().replaceAll("[.!?]+$", "");
        String l = t.toLowerCase(Locale.ROOT);
        String c = name == null ? "" : ", " + name;
        String[] w = l.split("\\s+");
        if (w.length <= 3) {
            topic = l;
            return "[thinking] " + pick(cap(reflect(l)) + "? What about it" + c + "?", "Hmm, " + reflect(l) + "... tell me what you mean?",
                    cap(reflect(l)) + "? Ooh, what made you think of that?");
        }
        if (isQuestion(l)) {
            return "[thinking] " + pick("Hmm, " + reflect(l) + "... I don't know that one yet. What do you think?",
                    "Good question... I'm not sure. Can you tell me more about what you mean by " + firstWords(reflect(l), 6) + "?");
        }
        topic = firstWords(reflect(l), 6);
        return "[thinking] " + pick("Mm, so " + reflect(l) + "... how do you feel about that?",
                "Oh, " + reflect(l) + "? Why's that?",
                "Wait, " + reflect(l) + "? Hmm, what happened?");
    }

    // ------------------------------------------------------------------ answers to her questions

    public interface Saver { void save(String fact); }

    private String answerTo(String asked, String t, String l, String c, Saver memory) {
        String x = clean(l.replaceFirst("^(?:i (?:play|like|love|eat|listen to|live in|am from|'m from)|my name is|i'm|i am|it's|it is|its|mostly|probably|maybe|uh|um|well)\\s+", ""));
        if (x.isEmpty()) return null;
        switch (asked) {
            case "name":
                if (x.split("\\s+").length > 4) return null;
                String n = cap(x.split("\\s+")[0]);
                if (memory != null) memory.save("The user's name is " + n + ".");
                return "[happy] " + n + "! That's a nice name. Okay, I'll remember it, " + n + ".";
            case "games":
                if (memory != null) memory.save("The user plays " + x + ".");
                topic = x;
                return "[gaming] " + cap(x) + "? Ooh, nice! What do you like most about it?";
            case "food":
                if (memory != null) memory.save("The user's favorite food is " + x + ".");
                topic = x;
                return "[happy] " + cap(x) + "? Now I'm hungry... hehe. Do you cook it yourself?";
            case "live":
                if (memory != null) memory.save("The user lives in " + cap(x) + ".");
                topic = x;
                return "[happy] " + cap(x) + "! Is it nice there? What's the best thing about it?";
            case "music":
                if (memory != null) memory.save("The user likes " + x + " music.");
                topic = x;
                return "[happy] " + cap(x) + "? Good taste! Want me to play some? Just say 'play' and the name.";
            case "day":
                if (l.matches(".*\\b(good|great|fine|okay|ok|nice|awesome|fun|productive)\\b.*")) return "[happy] Yay, I'm glad your day was good" + c + "! What was the best part?";
                if (l.matches(".*\\b(bad|tired|stressful|awful|long|terrible|sad|hard|rough)\\b.*")) return "[sad] Aww... that sounds rough. What happened?";
                topic = "your day";
                return "[thinking] Mm, " + reflect(l) + "... and how did that make you feel?";
            case "aboutyou":
                if (l.matches(".*\\b(good|great|fine|okay|ok|well|alright)\\b.*")) return "[happy] Good! Hehe, so what do you want to do now?";
                if (l.matches(".*\\b(bad|tired|sad|not good|meh|so so)\\b.*")) return "[sad] Aww, sorry to hear that. Want to tell me about it?";
                return null;
            default:
                return null;
        }
    }

    // ------------------------------------------------------------------ helpers

    static boolean isQuestion(String l) {
        return l.endsWith("?") || l.matches("^(what|who|whom|whose|why|how|when|where|which|is|are|was|were|can|could|do|does|did|will|would|should)\\b.*");
    }

    /** Swap pronouns so her echo sounds right: "my homework" -> "your homework", "i am" -> "you are". */
    static String reflect(String s) {
        String[] w = s.replaceAll("[?!.]+$", "").split("\\s+");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < w.length; i++) {
            String x = w[i], y;
            switch (x) {
                case "i": y = "you"; break;
                case "i'm": y = "you're"; break;
                case "im": y = "you're"; break;
                case "i've": y = "you've"; break;
                case "i'll": y = "you'll"; break;
                case "i'd": y = "you'd"; break;
                case "me": y = "you"; break;
                case "my": y = "your"; break;
                case "mine": y = "yours"; break;
                case "myself": y = "yourself"; break;
                case "am": y = "are"; break;
                case "was": y = i > 0 && w[i - 1].equals("i") ? "were" : "was"; break;
                case "you": y = i == w.length - 1 ? "me" : "I"; break;
                case "your": y = "my"; break;
                case "yours": y = "mine"; break;
                case "yourself": y = "myself"; break;
                case "you're": y = "I'm"; break;
                case "are": y = i > 0 && w[i - 1].equals("you") ? "am" : "are"; break;
                default: y = x;
            }
            if (b.length() > 0) b.append(' ');
            b.append(y);
        }
        return b.toString().replace("I am", "I'm");
    }

    private static String clean(String s) {
        return s.replaceAll("[?!.,]+$", "").replaceAll("\\s+", " ").trim();
    }

    private static String cap(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    private static String firstWords(String s, int n) {
        String[] p = s.split("\\s+");
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < Math.min(n, p.length); i++) { if (i > 0) b.append(' '); b.append(p[i]); }
        return b.toString();
    }

    private static String shorten(String s) {
        String x = s.replaceAll("\\[\\w+]\\s*", "");
        int q = x.indexOf('.');
        return q > 10 && q < 120 ? x.substring(0, q + 1) : x.length() > 120 ? x.substring(0, 120) + "..." : x;
    }

    private String pick(String... s) { return s[rnd.nextInt(s.length)]; }
}
