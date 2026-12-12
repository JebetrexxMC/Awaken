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
    private static final Pattern TAG = Pattern.compile("^\\s*\\[(neutral|happy|sad|surprised|thinking|sleepy|angry|gaming)]\\s*", Pattern.CASE_INSENSITIVE);
    private static final Pattern SEARCH = Pattern.compile("^(?:please\\s+)?(?:search(?: the web)?(?: for)?|google|look up|lookup|browse(?: for)?|find(?: me)?(?: info(?:rmation)? (?:on|about))?|research|news(?: about| on)?)\\s+(.+)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern FRESH = Pattern.compile("\\b(latest|today|current|currently|news|price|weather|score|2025|2026|2027|this week|right now|trending|release date)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern WHO_WHAT = Pattern.compile("^(?:who|what|where|when)\\s+(?:is|was|are|were)\\s+(.+)$|^tell me about\\s+(.+)$|^what does\\s+(.+)\\s+mean$", Pattern.CASE_INSENSITIVE);

    private Reply respond(String raw) {
        String text = raw.trim();
        String lower = text.toLowerCase(Locale.ROOT);
        memory.log("user", text);
        List<String> learned = memory.observe(text);
        emotion.perceive(text);
        String name = userName();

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

        // ---- skills (JavaScript extensions) ----
        String skill = skills.dispatch(text, name);
        if (skill != null) return finish(skill, "skill");

        // ---- tools ----
        StringBuilder tool = new StringBuilder();
        String direct = null; // a complete offline answer
        String math = MathEngine.tryAnswer(text);
        if (math != null) { tool.append("Math engine: ").append(math).append('\n'); direct = math; }
        if (direct == null) {
            String h = atlas.tryAnswer(text);
            if (h != null) { tool.append("History atlas: ").append(h).append('\n'); direct = h; }
        }
        if (direct == null) {
            String k = knowledge.tryAnswer(text);
            if (k != null) { tool.append("Knowledge pack: ").append(k).append('\n'); direct = k; }
        }
        if (lower.matches(".*\\b(what time is it|what's the time|current time|what(?:'s| is) the date|what day is (it|today)|today's date)\\b.*")) {
            String now = new SimpleDateFormat("EEEE, MMMM d, yyyy 'at' h:mm a", Locale.US).format(new Date());
            tool.append("Clock: ").append(now).append('\n');
            direct = "It's " + now + ".";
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

        if ((wantCloud || wantLocal) && tool.length() == 0 && (wikiTopic != null || text.endsWith("?"))) {
            String offline = wiki.context(wikiTopic != null ? wikiTopic : text, 2);
            if (!offline.isEmpty()) tool.append("Offline encyclopedia:\n").append(offline).append('\n');
            else if (wikiTopic != null && cloud.onlineEnabled()) {
                String w = WebSearch.wikiSummary(wikiTopic);
                if (w != null) tool.append("Encyclopedia: ").append(w).append('\n');
            }
        }
        String sys = Persona.systemPrompt(name, emotion.moodLine(), memText, tool.toString());
        if (wantCloud) {
            try {
                List<LlmClient.Msg> msgs = new ArrayList<>();
                msgs.add(new LlmClient.Msg("system", sys));
                msgs.addAll(hist);
                msgs.add(new LlmClient.Msg("user", text));
                String out = api.chat(msgs, 0.85);
                if (!out.isEmpty()) return finish(out, "cloud");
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
                if (out != null && !out.isEmpty()) return finish(out, "online");
            } catch (Exception ignored) {}
        }
        if (wantLocal) {
            try {
                String out = LocalLlm.generate(ctx, sys, hist, text);
                if (!out.isEmpty()) return finish(out, "on-device");
            } catch (Throwable ignored) {}
        }
        return finish(offline(text, lower, direct, webSummary, wikiTopic, learned, name), "offline");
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
        out = out.replaceAll("\\[(neutral|happy|sad|surprised|thinking|sleepy|angry|gaming)]", "").trim();
        if (expr != null) emotion.setExpression(expr);
        else expr = emotion.expression();
        memory.log("assistant", out);
        return new Reply(out, expr, engine);
    }

    // ------------------------------------------------------------------
    // Offline personality engine (works with zero setup)
    private String pick(String... s) { return s[rnd.nextInt(s.length)]; }

    private String offline(String text, String lower, String direct, String webSummary, String wikiTopic, List<String> learned, String name) {
        String you = name != null ? name : "";
        String comma = you.isEmpty() ? "" : ", " + you;
        if (direct != null) {
            return "[thinking] " + pick("Got it. ", "Easy. ", "Let me think... ", "Okay, ") + direct;
        }
        if (webSummary != null) return "[happy] " + webSummary;
        if (!learned.isEmpty()) {
            return "[happy] " + pick("Noted! ", "I'll remember that. ", "Saved to my memory. ") + learned.get(0)
                    .replace("The user's", "Your").replace("The user", "You").replace("User asked me to remember:", "I'll remember:")
                    .replace("You likes", "You like").replace("You dislikes", "You dislike").replace("You lives", "You live").replace("You is", "You're");
        }
        if (lower.matches("^(hi|hello|hey|yo|good (morning|afternoon|evening)|kumusta|musta|hola|konnichiwa)\\b.*")) {
            return "[happy] " + pick("Hey" + comma + "! I'm here. What are we doing today?",
                    "Hi" + comma + "! I was just reading about history, but you're more interesting.",
                    "Hello" + comma + "! Need help, a game, or just company?");
        }
        if (lower.matches(".*\\b(good ?night|going to sleep|sleep na)\\b.*")) {
            return "[sleepy] Good night" + comma + ". Sleep well... I might take a nap too. *yawns*";
        }
        if (lower.matches(".*\\b(who are you|what are you|introduce yourself|about yourself|your name)\\b.*")) {
            return "[happy] I'm Awaken! 18, 172 cm, red-and-blue hair, sky-blue eyes. I'm your AI assistant and companion. "
                    + "I love games, reading, history, naps, and food. I can do math, search the web, read pages, remember you, and keep you company on your screen.";
        }
        if (lower.matches(".*\\b(how are you|how do you feel|how're you|kamusta ka)\\b.*")) {
            return "[" + emotion.fromMood() + "] I'm feeling " + emotion.moodLine().split(" \\(")[0] + ". Thanks for asking" + comma + ". How about you?";
        }
        if (lower.matches(".*\\b(i love you|love you|i like you)\\b.*")) {
            return "[happy] " + pick("H-hey, saying that so suddenly... I care about you a lot too" + comma + ".",
                    "That makes me really happy. I'm always on your side" + comma + ".");
        }
        if (lower.matches(".*\\b(sad|lonely|depressed|tired|stressed|anxious|cry|crying|hurt)\\b.*")) {
            return "[sad] I'm sorry" + comma + ". That sounds heavy. I'm right here. Do you want to talk about it, or should I distract you with a game?";
        }
        if (lower.matches(".*\\b(thank|thanks|salamat|arigato)\\b.*")) {
            return "[happy] " + pick("Anytime" + comma + "!", "You're welcome. That's what I'm here for.", "Hehe, you can thank me with snacks.");
        }
        if (lower.matches(".*\\b(hungry|food|eat|snack)\\b.*")) {
            return "[happy] Food? Now I'm hungry too. Adobo, ramen, or pizza? If I had a stomach I'd choose all three.";
        }
        if (lower.matches(".*\\b(bored|play|game|games)\\b.*")) {
            return "[gaming] Let's play! Try: 'quiz', 'guess the number', 'rock paper scissors', or 'roll 2d6'.";
        }
        if (lower.matches(".*\\b(help|what can you do|commands|features)\\b.*")) {
            return "[happy] I can: chat and remember you, solve math (\"solve x^2-5x+6=0\", \"integrate sin(x) from 0 to pi\"), "
                    + "search the web (\"search ...\"), read links you paste, answer history from my offline atlas (\"what empires existed in 1500\"), "
                    + "chemistry and space facts, play games, convert units, and stay on your screen as an overlay. "
                    + "Connect a cloud or on-device brain in Settings and I get much smarter.";
        }
        // unknown question: try an encyclopedia lookup automatically
        String topic = wikiTopic != null ? wikiTopic : (text.endsWith("?") ? text.replaceAll("[?]+$", "") : null);
        if (topic != null) {
            String off = this.wiki.answer(topic);
            if (off != null) return "[thinking] " + pick("I know this one! ", "From my offline encyclopedia: ", "Okay, here's what I know: ") + off;
            if (this.wiki.isUnpacking()) return "[sleepy] I'm still unpacking my offline encyclopedia (first launch only). Give me a minute and ask again!";
            if (!cloud.onlineEnabled()) return "[sad] That's not in my offline knowledge, and online features are off.";
            String wiki = WebSearch.wikiSummary(topic);
            if (wiki != null) return "[thinking] Here's what I know: " + wiki;
            List<WebSearch.Result> r = WebSearch.search(topic, prefs().getString("searxng_url", ""), 4);
            if (!r.isEmpty()) return "[thinking] I looked it up for you:\n" + WebSearch.format(r);
            return "[sad] I can't reach the internet right now, and my offline knowledge doesn't cover that. Try again when you're online?";
        }
        return "[neutral] " + pick("Mm-hm. Tell me more" + comma + ".",
                "I'm listening. Want me to look something up, solve something, or play a game?",
                "Interesting! For deeper conversations, connect my brain in Settings (cloud API or on-device model).");
    }

    /** Short line Awaken says on her own while sitting on the screen. */
    public String idleLine() {
        if (Math.random() < 0.4) { String l = cloud.idleLine(); if (l != null) return l; }
        String n = userName();
        String c = n == null ? "" : ", " + n;
        int h = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY);
        if (h >= 23 || h < 5) return pick("[sleepy] It's late" + c + "... don't stay up too long.", "[sleepy] *yawn* I'm getting sleepy.");
        if (h >= 11 && h <= 13) return pick("[happy] Lunch time" + c + "! Did you eat?", "[happy] I smell food. Is it lunch?");
        return pick("[happy] I'm here if you need me" + c + ".", "[thinking] Did you know the Byzantine Empire lasted over 1,000 years?",
                "[gaming] Wanna play a quick game? Tap me and say 'quiz'.", "[neutral] Drink some water" + c + ".",
                "[happy] You're doing great today.", "[thinking] I'm reading about the Ming dynasty. So many dragons.");
    }
}
