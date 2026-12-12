package ai.awaken.waken.brain;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import ai.awaken.waken.tools.Encyclopedia;
import ai.awaken.waken.tools.HistoryAtlas;
import ai.awaken.waken.tools.KnowledgeBase;
import ai.awaken.waken.tools.MathEngine;
import ai.awaken.waken.tools.SkillRuntime;
import ai.awaken.waken.tools.WebReader;
import ai.awaken.waken.tools.WebSearch;

/**
 * Awaken's mind. Pipeline (inspired by nanobot / QwenPaw agent loops and Open-LLM-VTuber):
 * perceive emotion -> learn memories -> run skills & tools (math, atlas, knowledge, web) ->
 * think with a cloud LLM, the on-device LLM, or the offline personality engine -> express emotion.
 */
public class Brain {
    public interface Callback { void onReply(Reply r); }

    public static class Reply {
        public String text;        // display text (emotion tag removed)
        public String expression;  // sprite name
        public String engine;      // which brain answered
        public String action;      // optional thing for the overlay to do (media playback)
        public Reply(String t, String e, String en) { text = t; expression = e; engine = en; }
    }

    private static Brain instance;
    public static synchronized Brain get(Context ctx) {
        if (instance == null) instance = new Brain(ctx.getApplicationContext());
        return instance;
    }

    public final Context ctx;
    public final MemoryStore memory;
    public final EmotionEngine emotion;
    public final HistoryAtlas atlas;
    public final KnowledgeBase knowledge;
    public final SkillRuntime skills;
    public final Encyclopedia wiki;
    public final CloudLink cloud;
    private final ExecutorService exec = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();

    private Brain(Context ctx) {
        this.ctx = ctx;
        memory = new MemoryStore(ctx);
        emotion = new EmotionEngine(ctx);
        atlas = new HistoryAtlas(ctx);
        knowledge = new KnowledgeBase(ctx);
        skills = new SkillRuntime(ctx);
        wiki = new Encyclopedia(ctx);
        cloud = new CloudLink(ctx);
        new Thread(() -> { wiki.ensureUnpacked(); cloud.feed(false); }, "awaken-warmup").start();
    }

    public SharedPreferences prefs() { return ctx.getSharedPreferences("awaken_settings", Context.MODE_PRIVATE); }

    public String userName() {
        String n = prefs().getString("user_name", "");
        if (n != null && !n.trim().isEmpty()) return n.trim();
        return memory.userName();
    }

    public void ask(String text, Callback cb) {
        exec.execute(() -> {
            Reply r;
            try { r = respond(text); }
            catch (Throwable t) { r = new Reply("Sorry, my thoughts got tangled: " + t.getMessage(), "sad", "error"); }
            final Reply fr = r;
            main.post(() -> cb.onReply(fr));
        });
    }

    // ------------------------------------------------------------------
    private static final Pattern TAG = Pattern.compile("^\\s*\\[(neutral|happy|sad|surprised|thinking|sleepy|angry|gaming|shy)]\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEARCH = Pattern.compile("^(?:please\\s+)?(?:search(?: the web)?(?: for)?|google|look up|lookup|browse(?: for)?|find(?: me)?(?: info(?:rmation)? (?:on|about))?|research|news(?: about| on)?)\\s+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FRESH = Pattern.compile("\\b(latest|today|current|currently|news|price|weather|score|2025|2026|2027|this week|right now|trending|release date)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern WHO_WHAT = Pattern.compile("^(?:who|what|where|when)\\s+(?:is|was|are|were)\\s+(.+)$|^tell me about\\s+(.+)$|^what does\\s+(.+)\\s+mean$", Pattern.CASE_INSENSITIVE);

    /** Spoken input has no "?", so detect questions by how they start. */
    private static final Pattern QUESTION = Pattern.compile("^(what|who|whom|whose|why|how|when|where|which|is|are|was|were|can|could|do|does|did|will|would|should|tell me|explain|define)\\b.*", Pattern.CASE_INSENSITIVE);
    private static final Pattern CJK = Pattern.compile("[\\u3040-\\u30ff\\u3400-\\u4dbf\\u4e00-\\u9fff\\uac00-\\ud7af]");

    private static boolean isQuestion(String t) { return t.endsWith("?") || QUESTION.matcher(t).matches(); }

    /** Small local models sometimes drift into Chinese or garbage; reject that unless the user wrote that way. */
    private static boolean badLanguage(String user, String out) {
        if (out == null || out.trim().isEmpty()) return true;
        if (CJK.matcher(user).find()) return false;
        Matcher m = CJK.matcher(out);
        int n = 0;
        while (m.find()) n++;
        return n > 2;
    }

    /** Keeps track of the conversation so she follows what you actually said (v1.7). */
    private final Conversation conv = new Conversation();
    private String turnUser = "";

    /** Called when she says something on her own (idle line / greeting) so a reply to it is understood. */
    public void noteSaid(String line) { if (line != null) conv.said(line); }

    private Reply respond(String raw) {
        // "hey Awaken, what's 2+2" -> "what's 2+2". Only a bare "hey" gets a short "Hm? Yeah?".
        String said = raw.trim();
        String text = Conversation.stripOpener(said);
        memory.log("user", said);
        turnUser = said;
        String name = userName();
        if (text.isEmpty()) {
            emotion.perceive(said);
            return finish(conv.callOutReply(name), "offline");
        }
        String lower = text.toLowerCase(Locale.ROOT);
        List<String> learned = memory.observe(text);
        emotion.perceive(text);

        // ---- memory commands ----
        if (lower.matches(".*\\b(what do you (remember|know) about me|what have you learned about me|show (your )?memories)\\b.*")) {
            String mem = memory.recallText("", 15);
            return finish(mem.isEmpty() ? "[thinking] I don't have memories about you yet. Tell me about yourself!"
                    : "[happy] Here's what I remember about you:\n" + mem, "memory");
        }
        if (lower.matches(".*\\b(forget everything|erase (your )?memory|clear (your )?memory)\\b.*")) {
            memory.clearAll();
            return finish("[sad] Okay... I've cleared my memory. It's like we're meeting for the first time. Hi, I'm Awaken.", "memory");
        }

        // ---- everyday arithmetic ("1+1", "2+2 equals?", "hey Awaken what's 7 times 8"): answered exactly, never by a model ----
        String quickMath = MathEngine.chat(text);
        if (quickMath != null) return finish(quickMath, "math");

        // ---- who she is (always answered by her own identity, never by a search) ----
        String me = identity(lower, name);
        if (me != null) return finish(me, "persona");

        // ---- music & videos: "um, can you play <song> on Spotify" / "play YouTube <anything>" ----
        Reply media = media(text);
        if (media != null) return media;

        // ---- skills (JavaScript extensions) ----
        String skill = skills.dispatch(text, name);
        if (skill != null) return finish(skill, "skill");

        // ---- tools ----
        StringBuilder tool = new StringBuilder();
        String direct = null; // a complete offline answer
        String math = MathEngine.tryAnswer(text);
        if (math != null) {
            // exact results go straight to you: small chat models often get numbers wrong
            return finish("[thinking] " + pick("Okay... ", "Mm, let me see. ", "Got it. ", "") + math, "math");
        }
        if (direct == null) {
            String h = atlas.tryAnswer(text);
            if (h != null) { tool.append("History atlas: ").append(h).append('\n'); direct = h; }
        }
        if (direct == null) {
            String k = knowledge.tryAnswer(text);
            if (k != null) { tool.append("Knowledge pack: ").append(k).append('\n'); direct = k; }
        }
        if (direct == null) {
            String cal = ai.awaken.waken.tools.CalendarTool.tryAnswer(text, prefs().getString("region", ""));
            if (cal != null) { tool.append("Calendar/clock: ").append(cal).append('\n'); direct = cal; }
        }
        if (direct == null) {
            String f = cloud.tryAnswer(lower);
            if (f != null) { tool.append("Online feed: ").append(f).append('\n'); direct = f; }
        }
        String url = WebReader.findUrl(text);
        String webSummary = null;
        if (url != null) {
            try {
                String page = WebReader.read(url, 6000);
                tool.append("Web page content:\n").append(page).append('\n');
                webSummary = page.length() > 900 ? page.substring(0, 900) + "…" : page;
            } catch (Exception e) { tool.append("Could not open ").append(url).append(": ").append(e.getMessage()).append('\n'); }
        }
        String searchQuery = null;
        Matcher sm = SEARCH.matcher(text);
        if (sm.find()) searchQuery = sm.group(1);
        else if (direct == null && url == null && cloud.onlineEnabled() && FRESH.matcher(text).find() && text.length() > 8) searchQuery = text;
        Matcher ww = WHO_WHAT.matcher(text.replaceAll("[?!.]+$", ""));
        String wikiTopic = null;
        if (ww.find() && direct == null && url == null) {
            wikiTopic = ww.group(1) != null ? ww.group(1) : ww.group(2) != null ? ww.group(2) : ww.group(3);
            if (wikiTopic != null && wikiTopic.matches("(?i)(you|your name|awaken|your hobby|your hobbies|your age|this)")) wikiTopic = null;
        }
        String searxng = prefs().getString("searxng_url", "");
        if (!cloud.onlineEnabled() && sm.find(0)) {
            tool.append("Online features are turned off, so I can't search the web.\n");
            searchQuery = null;
        }
        if (searchQuery != null) {
            List<WebSearch.Result> res = WebSearch.search(searchQuery, searxng, 6);
            if (!res.isEmpty()) {
                tool.append("Web search results for \"").append(searchQuery).append("\":\n").append(WebSearch.format(res)).append('\n');
                webSummary = "Here's what I found on the web for \"" + searchQuery + "\":\n" + WebSearch.format(res.subList(0, Math.min(4, res.size())));
            } else tool.append("Web search returned nothing (offline?).\n");
        }

        // ---- think ----
        String mode = prefs().getString("brain_mode", "auto");
        LlmClient api = new LlmClient(prefs().getString("llm_base", ""), prefs().getString("llm_key", ""), prefs().getString("llm_model", ""));
        List<LlmClient.Msg> hist = history();
        String memText = memory.recallText(text, 8);
        boolean wantCloud = api.configured() && (mode.equals("auto") || mode.equals("cloud"));
        boolean wantOnline = cloud.onlineEnabled() && cloud.chatConfigured() && (mode.equals("auto") || mode.equals("online"));
        boolean wantLocal = LocalLlm.installedModel(ctx) != null && (mode.equals("auto") || mode.equals("local"));

        if ((wantCloud || wantLocal) && tool.length() == 0 && (wikiTopic != null || isQuestion(text))) {
            String offline = wiki.context(wikiTopic != null ? wikiTopic : text, 2);
            if (!offline.isEmpty()) tool.append("Offline encyclopedia:\n").append(offline).append('\n');
            else if (wikiTopic != null && cloud.onlineEnabled()) {
                String w = WebSearch.wikiSummary(wikiTopic);
                if (w != null) tool.append("Encyclopedia: ").append(w).append('\n');
            }
        }
        Persona.region = prefs().getString("region", "");
        String sys = Persona.systemPrompt(name, emotion.moodLine(), memText, tool.toString());
        if (wantCloud) {
            try {
                List<LlmClient.Msg> msgs = new ArrayList<>();
                msgs.add(new LlmClient.Msg("system", sys));
                msgs.addAll(hist);
                msgs.add(new LlmClient.Msg("user", text));
                String out = api.chat(msgs, 0.85);
                if (!badLanguage(text, out)) return finish(out, "cloud");
            } catch (Exception e) {
                if (!wantLocal) {
                    String off = offline(text, lower, direct, webSummary, wikiTopic, learned, name);
                    return finish(off + "\n\n(My cloud brain didn't answer: " + shortErr(e) + ")", "offline");
                }
            }
        }
        if (wantOnline) {
            try {
                String out = cloud.chat(text, name, memText);
                if (!badLanguage(text, out)) return finish(out, "online");
            } catch (Exception ignored) {}
        }
        if (wantLocal) {
            try {
                String out = LocalLlm.generate(ctx, sys + "\nReply in English unless the user wrote in another language.", hist, text);
                if (badLanguage(text, out)) out = LocalLlm.generate(ctx, sys + "\nIMPORTANT: answer ONLY in English, in 1-2 short sentences.", new ArrayList<>(), text);
                if (!badLanguage(text, out)) return finish(out, "on-device");
            } catch (Throwable ignored) {}
        }
        return finish(offline(text, lower, direct, webSummary, wikiTopic, learned, name), "offline");
    }

    private Reply media(String text) {
        ai.awaken.waken.tools.MediaCommands.Cmd c = ai.awaken.waken.tools.MediaCommands.parse(text);
        if (c == null) return null;
        Reply r;
        if (c.kind.equals("control")) {
            String line;
            switch (c.arg) {
                case "pause": line = pick("[neutral] Okay, paused.", "[neutral] Paused. Tell me when you want it back.", "[happy] Mhm, pausing it."); break;
                case "resume": line = pick("[happy] Okay, back on.", "[happy] Resuming!", "[happy] Here we go again."); break;
                case "next": line = pick("[happy] Skipping~", "[neutral] Next one.", "[happy] Okay, next."); break;
                case "prev": line = pick("[neutral] Going back.", "[happy] The last one again? Sure."); break;
                case "close": line = pick("[neutral] Okay, closing the video.", "[happy] Done, video's gone."); break;
                case "bigger": line = pick("[happy] Bigger, got it.", "[happy] There, bigger."); break;
                default: line = pick("[neutral] Smaller, okay.", "[happy] Made it tiny."); break;
            }
            r = finish(line, "media");
            r.action = "control\t" + c.arg;
            return r;
        }
        String service = c.kind;
        if (service.equals("play")) {
            service = prefs().getString("music_service", "spotify");
            if (service.equals("spotify") && !ai.awaken.waken.tools.MediaCommands.spotifyInstalled(ctx)) service = "youtube";
        }
        if (service.equals("spotify")) {
            if (!ai.awaken.waken.tools.MediaCommands.spotifyInstalled(ctx)) {
                service = "youtube";
            } else {
                r = finish(pick("[happy] Ooh, good pick. Putting on " + c.arg + " on Spotify.",
                        "[happy] Okay okay, " + c.arg + " coming right up on Spotify.",
                        "[gaming] Hehe, " + c.arg + "? Nice taste. Playing it on Spotify.",
                        "[happy] Mm, " + c.arg + "... yeah, I like that one too. Spotify, here we go."), "spotify");
                r.action = "spotify\t" + c.arg;
                return r;
            }
        }
        try {
            ai.awaken.waken.tools.MediaCommands.Video v = ai.awaken.waken.tools.MediaCommands.searchYouTube(c.arg);
            if (v == null) return finish(pick("[sad] Hmm, I couldn't find " + c.arg + " on YouTube... say it a different way?",
                    "[thinking] Wait, nothing came up for " + c.arg + ". Can you spell it out for me?"), "youtube");
            String t = v.title.length() > 70 ? v.title.substring(0, 70) + "..." : v.title;
            r = finish(pick("[happy] Found it. Playing " + t + " on YouTube.",
                    "[happy] Okay, here's " + t + ". I'll keep it floating so you can still use your phone.",
                    "[surprised] Oh, this one looks good. " + t + ", playing now.",
                    "[happy] Um, I think this is it: " + t + ". Enjoy~"), "youtube");
            r.action = "youtube\t" + v.id + "\t" + v.title;
            return r;
        } catch (Exception e) {
            return finish("[sad] I can't reach YouTube right now... is your internet on?", "youtube");
        }
    }

    private static String shortErr(Exception e) {
        String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return m.length() > 120 ? m.substring(0, 120) + "…" : m;
    }

    private List<LlmClient.Msg> history() {
        List<MemoryStore.Message> recent = memory.recent(13);
        List<LlmClient.Msg> out = new ArrayList<>();
        for (int i = 0; i < recent.size() - 1; i++) { // last one is the current user message
            MemoryStore.Message m = recent.get(i);
            out.add(new LlmClient.Msg(m.role.equals("user") ? "user" : "assistant", m.text));
        }
        return out;
    }

    private Reply finish(String out, String engine) {
        String expr = null;
        Matcher m = TAG.matcher(out);
        if (m.find()) { expr = m.group(1).toLowerCase(Locale.ROOT); out = out.substring(m.end()); }
        out = out.replaceAll("\\[(neutral|happy|sad|surprised|thinking|sleepy|angry|gaming|shy)]", "").trim();
        if (expr != null) emotion.setExpression(expr);
        else expr = emotion.expression();
        // never say the exact same line twice in a row
        if (out.equals(conv.lastAssistant) && !out.isEmpty()) out = pick("Like I said, ", "Mm, again: ", "Yeah, ") + Character.toLowerCase(out.charAt(0)) + out.substring(1);
        memory.log("assistant", out);
        conv.turn(turnUser, out);
        return new Reply(out, expr, engine);
    }

    // ------------------------------------------------------------------
    // Offline personality engine (works with zero setup)
    private String pick(String... s) { return s[rnd.nextInt(s.length)]; }

    private String offline(String text, String lower, String direct, String webSummary, String wikiTopic, List<String> learned, String name) {
        String you = name != null ? name : "";
        String comma = you.isEmpty() ? "" : ", " + you;
        if (direct != null) {
            return "[thinking] " + pick("Hmm, okay... ", "Oh, that one's easy. ", "Wait, let me think— okay. ", "Ooh, I know this. ") + direct;
        }
        if (webSummary != null) return "[happy] " + pick("Okay, I looked it up! ", "Found something. ") + webSummary;
        // follow the conversation first: answers to her questions, "do you like...", reflections of what you said
        String follow = conv.early(text, name, f -> memory.add("fact", f));
        if (follow != null) return follow;
        if (!learned.isEmpty() && !lower.matches(".*\\b(sad|lonely|depressed|tired|stressed|anxious|hurt|sick|hungry|bored)\\b.*")) {
            String fact = learned.get(0).replace("The user's", "your").replace("The user", "you").replace("User asked me to remember:", "")
                    .replace("you likes", "you like").replace("you dislikes", "you dislike").replace("you lives", "you live").replace("you is", "you're").trim();
            return "[happy] " + pick("Ooh, noted. ", "Hehe, okay, I'll remember that. ", "Got it, saving that in my head. ")
                    + pick("So " + fact + ". What else should I know about you?", "Wait, " + fact + "? I like learning about you.", "So " + fact + "!") ;
        }
        if (lower.matches("^(hi|hello|hey|yo|hiya|sup|good (morning|afternoon|evening)|kumusta|musta|hola|konnichiwa)( there)?( awaken| waken)?[!.?]*$")) {
            return "[happy] " + pick("Oh! Hey" + comma + "! I was kinda hoping you'd talk to me. What's up?",
                    "Hi" + comma + "! Hehe, I was just reading about old empires. How's your day going?",
                    "Hey hey" + comma + "! You're here. So... what are we doing today?");
        }
        if (lower.matches(".*\\b(good ?night|going to sleep|sleep na|gonna sleep)\\b.*")) {
            return "[sleepy] Aww, okay... good night" + comma + ". Sleep well, okay? I'll be right here. *yawn*";
        }
        if (lower.matches(".*\\b(how are you|how do you feel|how're you|kamusta ka|how's it going|you okay)\\b.*")) {
            String mood = emotion.moodLine().split(" \\(")[0];
            return "[" + emotion.fromMood() + "] " + pick("Hmm, honestly? I'm " + mood + ". ", "I'm " + mood + " right now, I think. ")
                    + pick("But you asking makes it better. How about you?", "What about you" + comma + "?", "Did something happen today?");
        }
        if (lower.matches(".*\\b(i love you|love you|i like you|you'?re (so )?(cute|pretty|beautiful|adorable)|marry me|be my girlfriend)\\b.*")) {
            return "[shy] " + pick("W-wait, saying that out of nowhere?! ...Um. I like you a lot too" + comma + ".",
                    "Eh?! You can't just say that... my face is getting hot. ...Thank you.",
                    "Ah— um... hehe. I'm not good with this stuff. But I'm really happy you said it.");
        }
        if (lower.matches(".*\\b(sad|lonely|depressed|tired|stressed|anxious|cry|crying|hurt|bad day)\\b.*")) {
            return "[sad] " + pick("Hey... I'm sorry" + comma + ". I'm right here, okay? Do you wanna tell me what happened?",
                    "Oh no... that sounds really heavy. You don't have to be okay right now. Want to talk, or should I distract you?",
                    "Come here, virtual hug. ...What's been weighing on you?");
        }
        if (lower.matches(".*\\b(thank|thanks|salamat|arigato|ty)\\b.*")) {
            return "[happy] " + pick("Hehe, anytime" + comma + ".", "You're welcome! That's what I'm here for.", "Mm, you can pay me in snacks.");
        }
        if (lower.matches(".*\\b(hungry|food|eat|snack|lunch|dinner|breakfast)\\b.*")) {
            return "[happy] " + pick("Wait, food?! Now I'm hungry too... what are you having?",
                    "Ooh. Adobo, ramen, or pizza? ...Why not all three. What's your favorite?");
        }
        if (lower.matches(".*\\b(bored|play|game|games)\\b.*")) {
            return "[gaming] " + pick("Ooh, let's play! Say 'quiz', 'guess the number', or 'rock paper scissors'.",
                    "Game time? Yes! Quiz, number guessing, or rock paper scissors? I won't go easy on you, hehe.");
        }
        if (lower.matches(".*\\b(what can you do|commands|features|help me)\\b.*")) {
            return "[happy] Um, a lot actually! Math, history, science, searching the web, reading links, remembering stuff about you, games... "
                    + "or just talking. What do you need?";
        }
        if (lower.matches(".*\\b(you'?re (stupid|dumb|useless)|shut up|i hate you)\\b.*")) {
            return "[angry] " + pick("Hey! That's mean... I'm trying my best, you know.", "Hmph. ...Did something make you upset? You can tell me.");
        }
        // nothing special: reflect what you said / give her opinion, using your own words
        String late = conv.late(text, name, f -> memory.add("fact", f));
        if (late != null) return late;
        // unknown question: try a real encyclopedia match (strict), then the web
        String topic = wikiTopic != null ? wikiTopic : (isQuestion(text) ? text.replaceAll("[?]+$", "") : null);
        if (topic != null) {
            String off = this.wiki.answer(topic);
            if (off != null) return "[thinking] " + pick("Oh, I know this! ", "Hmm, okay so— ", "Ooh, from my encyclopedia: ") + off;
            if (this.wiki.isUnpacking()) return "[sleepy] Ah, sorry, I'm still unpacking my encyclopedia... it's my first time waking up. Ask me again in a minute?";
            if (cloud.onlineEnabled()) {
                String wiki = WebSearch.wikiSummary(topic);
                if (wiki != null) return "[thinking] Hmm, okay so... " + wiki;
                List<WebSearch.Result> r = WebSearch.search(topic, prefs().getString("searxng_url", ""), 3);
                if (!r.isEmpty()) return "[thinking] I looked it up! " + r.get(0).title + ": " + r.get(0).snippet;
            }
            return "[sad] Hmm... I honestly don't know that one, and I can't look it up right now. " + pick("Can you tell me about it?", "Teach me?");
        }
        // nothing matched: answer with her own take on YOUR words, never a generic "tell me more"
        String fb = conv.fallback(text, name);
        if (lower.split("\\s+").length >= 6 && Math.random() < 0.25) fb = fb + " " + curiousQuestion();
        return fb;
    }

    /** Questions she asks because she's genuinely curious about the user (fills gaps in her memory first). */
    public String curiousQuestion() {
        String mem = memory.recallText("", 40).toLowerCase(Locale.ROOT);
        if (userName() == null) return pick("Um, by the way... what's your name? I don't even know yet.", "Hey, can I ask your name? It feels weird not knowing.");
        if (!mem.contains("game")) return "What games do you play? I'm curious.";
        if (!mem.contains("food") && !mem.contains("eat")) return "What's your favorite food? Asking for... me.";
        if (!mem.contains("live")) return "Where do you live, if you don't mind me asking?";
        if (!mem.contains("music") && !mem.contains("song")) return "What kind of music do you like?";
        return pick("What made you smile today?", "If you could visit any time in history, when would it be?",
                "Are you a morning person or a night person? I'm... a nap person.", "What are you working on lately?");
    }

    private String identity(String l, String name) {
        String c = name == null ? "" : ", " + name;
        if (l.matches(".*\\b(who|what)\\b.*\\b(created|made|built|programmed|developed|designed|coded|invented)\\b.*\\byou\\b.*")
                || l.matches(".*\\b(your|ur) (creator|maker|developer|dev|owner|father|dad|parents?)\\b.*")) {
            return "[happy] " + pick(Persona.CREATOR + " made me! ...Hehe, I'm kind of proud of that, actually.",
                    "Oh, that's " + Persona.CREATOR + ". They built me, and now I live here on your screen" + c + ".");
        }
        if (l.matches(".*\\b(who|what)\\s+(are|r|is|was)\\s+(you|u|ya)\\b.*") || l.matches(".*\\b(introduce yourself|tell me about yourself|about yourself)\\b.*")
                || l.matches(".*\\b(what'?s|what is|whats) (your|ur) name\\b.*") || l.matches("^(your name|name)\\??$")) {
            return "[happy] " + pick("I'm Awaken! Um... your AI girl who lives on your screen. I love games, history, and naps. What about you?",
                    "Hehe, I'm Awaken. Eighteen, kinda smart, kinda sleepy. " + Persona.CREATOR + " made me. And you are...?",
                    "Awaken! I'm the one standing on your screen right now. I help with stuff, play games, and talk with you.");
        }
        if (l.matches(".*\\bare (you|u) (a )?(human|real|robot|an ai|ai|alive|a bot|bot)\\b.*")) {
            return "[shy] " + pick("Um... I'm an AI. But the way I feel about talking with you? That part feels real to me.",
                    "Not human, no... I'm an AI girl. But I'm still me, okay?");
        }
        if (l.matches(".*\\bhow old (are|r) (you|u)\\b.*") || l.matches(".*\\b(your|ur) age\\b.*")) {
            return "[happy] I'm eighteen! ...Why, do I look older? Hehe.";
        }
        if (l.matches(".*\\b(how tall|your height)\\b.*")) return "[happy] 172 centimeters! Kinda tall, right?";
        if (l.matches(".*\\b(your (hobbies|hobby)|what do you (like|love) to do|what do you do for fun)\\b.*")) {
            return "[gaming] Games, for sure! Also reading, history, sleeping, and eating... and helping you. What about you?";
        }
        if (l.matches(".*\\b(your|ur) (eyes?|eye colou?r)\\b.*")) return "[shy] One's sky blue and one's red... you noticed? Hehe.";
        if (l.matches(".*\\bwhere (are|r) (you|u) from\\b.*")) return "[thinking] Hmm, I guess I'm from GitHub? " + Persona.CREATOR + " made me there. Now I live on your phone.";
        return null;
    }

    private String[][] greetingSets() {
        String n = userName();
        String c = n == null ? "" : ", " + n;
        return new String[][]{
                {"*yawn* Oh... you're still up" + c + "? Okay, I'm here.", "Mm... late night again" + c + "? I'll keep you company."},
                {"Good morning" + c + "! Did you sleep okay?", "Morning" + c + "! I'm here. Just talk to me anytime."},
                {"Hey" + c + "! I'm here. What's up?", "Oh, hi" + c + "! What are we doing today?"},
                {"Good evening" + c + "! How was your day?", "Hey" + c + ", I'm here. Long day?"}};
    }

    private static final String[] GOODBYES = {"Okay, bye bye! Call me anytime, okay?", "Aww, leaving already? ...Okay. See you later!", "Bye! I'll miss you a little. Hehe."};

    public String greeting() {
        int hr = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        String[][] g = greetingSets();
        String[] set = hr >= 23 || hr < 5 ? g[0] : hr < 12 ? g[1] : hr < 18 ? g[2] : g[3];
        String line = pick(set[0], set[1]);
        conv.said(line);
        return line;
    }

    public String goodbye() { return pick(GOODBYES[0], GOODBYES[1], GOODBYES[2]); }

    /** Lines worth pre-recording in her voice so she can say them instantly right after launch. */
    public java.util.List<String> cacheableLines() {
        java.util.List<String> out = new java.util.ArrayList<>();
        int hr = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        String[][] g = greetingSets();
        int now = hr >= 23 || hr < 5 ? 0 : hr < 12 ? 1 : hr < 18 ? 2 : 3;
        // the greeting for right now first, then the next part of the day, then the rest
        for (int k = 0; k < 4; k++) java.util.Collections.addAll(out, g[(now + k) % 4]);
        java.util.Collections.addAll(out, GOODBYES);
        java.util.Collections.addAll(out, "Hmm?", "Yeah?", "Okay!", "Mm-hm.", "Hmm, let me think...",
                "Okay, playing it now.", "Hm? Yeah?", "I'm here. What's up?", "Mm? What is it?", "Hehe.", "I'm here.");
        return out;
    }

    /** Short line Awaken says on her own while standing on the screen. */
    public String idleLine() {
        String line = idleLine0();
        conv.said(line);
        return line;
    }

    private String idleLine0() {
        if (Math.random() < 0.35) { String l = cloud.idleLine(); if (l != null) return l; }
        if (Math.random() < 0.35) return "[thinking] " + curiousQuestion();
        String n = userName();
        String c = n == null ? "" : ", " + n;
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (h >= 23 || h < 5) return pick("[sleepy] It's really late" + c + "... don't stay up too long, okay?", "[sleepy] *yawn* ...sorry. I'm getting sleepy.");
        if (h >= 11 && h <= 13) return pick("[happy] Hey, it's lunch time" + c + ". Did you eat yet?", "[happy] I smell food... is it lunch?");
        return pick("[happy] Psst" + c + "... I'm still here, hehe.", "[thinking] Hey, did you know the Byzantine Empire lasted over a thousand years? Crazy, right?",
                "[gaming] Um... wanna play a quick game? Just say 'quiz'.", "[neutral] Drink some water" + c + ". I'm serious.",
                "[shy] ...Sorry, I was just looking at you. Nothing!", "[thinking] I'm reading about the Ming dynasty. So many dragons...");
    }
}
