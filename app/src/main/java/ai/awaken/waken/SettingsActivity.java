package ai.awaken.waken;

import android.app.Activity;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.List;
import java.util.Locale;

import ai.awaken.waken.brain.Brain;
import ai.awaken.waken.brain.LocalLlm;
import ai.awaken.waken.brain.ModelDownloader;

public class SettingsActivity extends Activity {
    private LinearLayout col;
    private EditText base, key, model, searx, userName, ghToken, chatKey, repo, companion, region;
    private SharedPreferences p;

    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        p = getSharedPreferences("awaken_settings", MODE_PRIVATE);
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(MainActivity.C_BG);
        col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(18), dp(18), dp(40));
        sv.addView(col);
        setContentView(sv);

        header("Settings");
        LinearLayout nav = new LinearLayout(this);
        String[][] navs = {{"About her", "p"}, {"Memories", "m"}, {"History Atlas", "a"}};
        for (String[] n : navs) {
            Button nb = small(n[0]);
            nb.setOnClickListener(v -> startActivity(new android.content.Intent(this,
                    n[1].equals("p") ? ProfileActivity.class : n[1].equals("m") ? MemoryActivity.class : AtlasActivity.class)));
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(0, dp(42), 1);
            nlp.rightMargin = dp(6);
            nav.addView(nb, nlp);
        }
        LinearLayout.LayoutParams navLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        navLp.topMargin = dp(12);
        col.addView(nav, navLp);
        section("You");
        userName = field("Your name (Awaken also learns it from chat)", p.getString("user_name", ""), false);

        section("Brain");
        note("Awaken works offline out of the box. For genius-level conversation connect any OpenAI-compatible API "
                + "(OpenAI, OpenRouter, Groq, DeepSeek, Qwen) or a local server on your PC (Ollama, LM Studio), "
                + "or download an on-device model below.");
        RadioGroup rg = new RadioGroup(this);
        String[][] modes = {{"auto", "Auto (cloud → on-device → offline)"}, {"cloud", "Cloud / PC server only"}, {"online", "Online brain only (24/7 GitHub worker)"}, {"local", "On-device model only"}, {"offline", "Offline personality engine only"}};
        String cur = p.getString("brain_mode", "auto");
        for (String[] m : modes) {
            RadioButton r = new RadioButton(this);
            r.setText(m[1]); r.setTextColor(MainActivity.C_TEXT); r.setTag(m[0]);
            rg.addView(r);
            if (m[0].equals(cur)) r.setChecked(true);
        }
        rg.setOnCheckedChangeListener((g, id) -> p.edit().putString("brain_mode", (String) g.findViewById(id).getTag()).apply());
        col.addView(rg);

        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.VERTICAL);
        String[][] ps = {
                {"OpenAI", "https://api.openai.com/v1", "gpt-4o-mini"},
                {"OpenRouter", "https://openrouter.ai/api/v1", "qwen/qwen-2.5-72b-instruct"},
                {"Groq", "https://api.groq.com/openai/v1", "llama-3.3-70b-versatile"},
                {"DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"},
                {"Ollama on PC", "http://192.168.1.100:11434/v1", "qwen2.5:7b"},
                {"LM Studio on PC", "http://192.168.1.100:1234/v1", "local-model"},
        };
        LinearLayout row = null;
        for (int i = 0; i < ps.length; i++) {
            if (i % 3 == 0) { row = new LinearLayout(this); presets.addView(row); }
            String[] pr = ps[i];
            Button bt = small(pr[0]);
            bt.setOnClickListener(v -> { base.setText(pr[1]); model.setText(pr[2]); Toast.makeText(this, pr[0] + " preset filled — add your key if needed", Toast.LENGTH_SHORT).show(); });
            row.addView(bt, new LinearLayout.LayoutParams(0, dp(38), 1));
        }
        col.addView(presets);
        base = field("API base URL", p.getString("llm_base", ""), false);
        key = field("API key (stored only on this phone)", p.getString("llm_key", ""), true);
        model = field("Model name", p.getString("llm_model", ""), false);

        section("On-device brain (offline AI)");
        File inst = LocalLlm.installedModel(this);
        note(inst == null ? "No model downloaded yet. Uses Wi-Fi; needs a phone with 4 GB+ RAM (6 GB+ for 1.5B)."
                : "Installed: " + inst.getName() + String.format(Locale.US, " (%.0f MB)", inst.length() / 1e6));
        ProgressBar bar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        TextView prog = note("");
        for (int i = 0; i < LocalLlm.MODELS.length; i++) {
            final int idx = i;
            Button d = small("Download " + LocalLlm.MODELS[i][0]);
            d.setOnClickListener(v -> {
                d.setEnabled(false);
                new Thread(() -> {
                    try {
                        ModelDownloader.download(this, idx, (done, total) -> runOnUiThread(() -> {
                            bar.setProgress(total > 0 ? (int) (done * 1000 / total) : 0);
                            prog.setText(String.format(Locale.US, "%.0f / %.0f MB", done / 1e6, total / 1e6));
                        }));
                        runOnUiThread(() -> { prog.setText("Done! Awaken can now think offline."); d.setEnabled(true); });
                    } catch (Exception e) {
                        runOnUiThread(() -> { prog.setText("Download paused/failed: " + e.getMessage() + " — tap again to resume."); d.setEnabled(true); });
                    }
                }).start();
            });
            col.addView(d, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        }
        col.addView(bar);

        section("Online (24/7 GitHub worker)");
        note("Awaken has an online self that runs non-stop on GitHub Actions in your repo. It refreshes news, "
                + "\"on this day\" history, new skills and app updates, and can answer chats with GitHub Models. "
                + "Turn this off for 100% offline use.");
        check("Online features (web search, live feed, online brain)", "online_on", true);
        repo = field("GitHub repo running her worker", p.getString("online_repo", ai.awaken.waken.brain.CloudLink.DEFAULT_REPO), false);
        ghToken = field("GitHub token (fine-grained, Issues: read & write on that repo)", p.getString("gh_token", ""), true);
        chatKey = field("Online chat key (same as the AWAKEN_CHAT_KEY repo secret)", p.getString("chat_key", ""), true);
        Brain br = Brain.get(this);
        TextView onlineStatus = note(br.cloud.status());
        Button refreshFeed = small("Check online status now");
        refreshFeed.setOnClickListener(v -> new Thread(() -> {
            br.cloud.feed(true);
            runOnUiThread(() -> onlineStatus.setText(br.cloud.status()));
        }).start());
        col.addView(refreshFeed, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        section("Web search");
        note("Uses DuckDuckGo and Wikipedia with no key. Optionally point to your own SearXNG instance (see server/ in the GitHub repo).");
        searx = field("SearXNG URL (optional), e.g. http://192.168.1.100:8888", p.getString("searxng_url", ""), false);

        section("Date, time & calendar");
        note("She uses your phone's time zone and country for today's date, holidays and the calendar. "
                + "Ask: \"what's the date today\", \"what time is it in Tokyo\", \"how many days until Christmas\", \"show me the calendar\".");
        region = field("Your country or city (optional), e.g. Philippines or Cagayan de Oro", p.getString("region", ""), false);

        section("Voice & overlay");
        note("Hands-free: she listens all the time while she's on screen and answers out loud. Just talk. "
                + "Mute the mic or stop her from the notification. Drag her to move her.");
        check("Hands-free voice chat (always listening)", "hands_free", true);
        choice("Animation smoothness", "anim_fps", new String[]{"0", "120", "60", "30"},
                new String[]{"Max: your screen's top rate (up to 120 / 144 fps)", "120 fps", "60 fps", "30 fps (battery saver)"}, "0");
        check("Show frame rate on her (for testing smoothness)", "show_fps", false);
        check("Let me interrupt her: when I talk while she's speaking, she stops and listens", "barge_in", true);
        check("Only answer when I say \"Awaken\" (for noisy places)", "wake_word", false);
        check("Hide the mic beep (mutes media for a moment; can make her quiet on some phones)", "silence_beep_v2", false);
        check("Turn media volume up a little if it's at 0 when she talks", "auto_volume", true);
        check("Stand on the bottom edge of the screen", "stand_on_edge", true);
        check("Speak replies out loud", "voice_on", true);
        check("Appear on screen automatically when you leave the app", "auto_overlay", true);
        check("Let her talk on her own sometimes (idle chatter)", "idle_chat", true);
        slider("Voice pitch", "voice_pitch", 0.6f, 2.0f, 1.25f);
        slider("Voice speed", "voice_rate", 0.6f, 1.8f, 1.05f);
        sliderInt("Her height on screen (% of screen)", "overlay_height_pct", 25, 85, 52);

        section("Music & videos");
        note("Just say it: \"hey Awaken, um, can you play Blinding Lights on Spotify\" or \"play YouTube lofi study\". "
                + "Also: pause, resume, next, previous, bigger, smaller, close the video. YouTube plays in a floating window "
                + "you can drag while you use other apps. While something plays she only answers when you say \"Awaken\".");
        choice("When I just say \"play ...\", use", "music_service", new String[]{"spotify", "youtube"},
                new String[]{"Spotify app", "YouTube (floating player)"}, "spotify");
        check("Desktop YouTube in the floating window (full desktop site)", "yt_desktop", false);
        check("Play on my PC instead (needs the companion server below)", "play_on_pc", false);

        section("Her voice");
        note("Awaken's own voice is a neural voice built into the app (works offline). It sounds like a real girl talking, "
                + "with natural pauses and pace. It takes a few seconds to load the first time she launches.");
        choice("Voice", "neural_voice", ai.awaken.waken.voice.NeuralVoice.VOICE_KEYS, ai.awaken.waken.voice.NeuralVoice.VOICE_LABELS, "heart");
        choice("Voice start-up", "voice_preload", new String[]{"instant", "normal", "low"},
                new String[]{"Instant (recommended): loads when you open the app and pre-records her greetings, so she talks right after Launch",
                        "Normal: loads when you tap Launch", "Low memory: loads when she first talks, freed when you stop her"}, "instant");
        ai.awaken.waken.voice.NeuralVoice nvs = ai.awaken.waken.voice.NeuralVoice.get(this);
        note(nvs.isReady() ? "Her voice is loaded (took " + nvs.loadMillis() + " ms)." : nvs.isLoading() ? "Her voice is loading..." : !nvs.isAvailable() ? "Her voice couldn't load on this phone, so she uses the phone voice." : "Her voice isn't loaded yet.");
        choice("Tone", "voice_tone", new String[]{"natural", "light", "anime", "cute"},
                new String[]{"Natural", "Light anime (default)", "Anime", "Extra cute"}, "light");
        Button test = new Button(this);
        test.setText("Test her voice");
        TextView testInfo = note("");
        test.setOnClickListener(v -> {
            ai.awaken.waken.voice.Voice vc = ai.awaken.waken.voice.Voice.get(this);
            boolean ok = vc.speak("Hi, it's me, Awaken. Um, does my voice sound okay? Hehe, I practiced a little.");
            String why = vc.soundProblem();
            testInfo.setText(!ok ? "She couldn't speak: " + (why != null ? why : "no voice engine is ready yet, try again in a few seconds.")
                    : why != null ? why : "Playing... if you hear nothing, check the media volume (not the ringer).");
            testInfo.postDelayed(() -> {
                String e = vc.lastEngine();
                String w = vc.soundProblem();
                testInfo.setText((e.equals("neural") ? "She spoke with her own neural voice." : e.equals("phone") ? "She spoke with the phone voice (her neural voice wasn't ready)." : e.equals("companion") ? "She spoke with the companion server voice." : "No voice played.")
                        + (w != null ? " " + w : ""));
            }, 4000);
        });
        col.addView(test);

        section("Human voice (companion server, optional)");
        note("Optional: run server/companion from the GitHub repo on your PC (F5-TTS, Sesame CSM or kokoro) "
                + "and put its address here. If the server is off she uses her built-in voice.");
        companion = field("Companion server URL, e.g. http://192.168.1.100:8765", p.getString("companion_url", ""), false);
        choice("Voice engine", "voice_engine", new String[]{"builtin", "android", "f5", "csm", "kokoro"},
                new String[]{"Awaken's own voice (built in, offline, recommended)", "Phone voice (robotic, offline)",
                        "F5-TTS on companion (cloned voice)", "Sesame CSM on companion (conversational)", "Kokoro on companion"}, "builtin");

        section("Skills (extensions)");
        TextView skillList = note("Loading skills…");
        new Thread(() -> {
            List<String> s = Brain.get(this).skills.list();
            runOnUiThread(() -> skillList.setText(s.isEmpty() ? "No skills loaded yet." : "Installed: \n• " + String.join("\n• ", s)));
        }).start();
        note("Add your own JavaScript skill. Example:\nAwaken.register({name:'hello', triggers:[/konnichiwa/i], run:function(i,m,ctx){return '[happy] Konnichiwa!';}});");
        EditText sName = field("Skill name", "", false);
        EditText sCode = field("Skill JavaScript code", "", false);
        sCode.setMinLines(5);
        sCode.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        sCode.setTypeface(Typeface.MONOSPACE);
        Button addSkill = small("Install skill");
        addSkill.setOnClickListener(v -> {
            try {
                if (sName.getText().length() == 0 || sCode.getText().length() == 0) throw new Exception("Name and code are required");
                Brain.get(this).skills.saveUserSkill(sName.getText().toString(), sCode.getText().toString());
                Toast.makeText(this, "Skill installed", Toast.LENGTH_SHORT).show();
                sName.setText(""); sCode.setText("");
            } catch (Exception e) { Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show(); }
        });
        col.addView(addSkill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        section("About & version");
        String ver = "?";
        long code = 0;
        try {
            android.content.pm.PackageInfo pi = getPackageManager().getPackageInfo(getPackageName(), 0);
            ver = pi.versionName; code = android.os.Build.VERSION.SDK_INT >= 28 ? pi.getLongVersionCode() : pi.versionCode;
        } catch (Exception ignored) {}
        note("Waken " + ver + " (build " + code + ")\nAwaken — your AI companion. Package ai.awaken.waken.\n"
                + "Offline: personality + emotions, memory, math engine, 241k-article encyclopedia, history atlas (123,000 BC–2010), "
                + "chemistry/space knowledge, games & JavaScript skills.\n"
                + "Online: web search, page reading, cloud/PC LLMs, 24/7 online brain, live feed, auto-installed skills, update check.");
        TextView upd = note("");
        final long myCode = code;
        Button checkUpd = small("Check for updates");
        checkUpd.setOnClickListener(v -> new Thread(() -> {
            br.cloud.feed(true);
            org.json.JSONObject rel = br.cloud.latestRelease();
            runOnUiThread(() -> {
                if (rel == null) { upd.setText("No release info yet."); return; }
                long latest = rel.optLong("code", 0);
                if (latest > myCode) {
                    upd.setText("Update available: " + rel.optString("version") + " — opening download…");
                    startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(rel.optString("apk"))));
                } else upd.setText("You have the latest version (" + rel.optString("version", "?") + ").");
            });
        }).start());
        col.addView(checkUpd, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));
        Button gh = small("Open project on GitHub");
        gh.setOnClickListener(v -> startActivity(new android.content.Intent(android.content.Intent.ACTION_VIEW,
                android.net.Uri.parse("https://github.com/" + ai.awaken.waken.brain.CloudLink.DEFAULT_REPO))));
        LinearLayout.LayoutParams ghLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        ghLp.topMargin = dp(6);
        col.addView(gh, ghLp);
        note("Built on ideas and data from: riko_project, AIRI, Open-LLM-VTuber, Soul-of-Waifu, OpenHer, SentiCore, "
                + "cognee, supermemory, honcho, agent-memory, memvid, nanobot, QwenPaw, Vane, SearXNG, ask-search, "
                + "local-llm-searxng-agent, crawl4ai, firecrawl, kokoro-onnx, fish-speech, DeepTimeKB, historical-basemaps, "
                + "Awesome-RAG-Reasoning, awesome-llm-knowledge-bases, awesome-ai-vtubers. Encyclopedia: Simple English Wikipedia (CC BY-SA). "
                + "On-device models: Qwen2.5 via MediaPipe.");

        Button save = small("Save settings");
        GradientDrawable sd = new GradientDrawable(); sd.setColor(MainActivity.C_RED); sd.setCornerRadius(dp(22));
        save.setBackground(sd);
        save.setOnClickListener(v -> { saveAll(); finish(); });
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        slp.topMargin = dp(24);
        col.addView(save, slp);
    }

    @Override protected void onPause() { super.onPause(); saveAll(); }

    private void saveAll() {
        p.edit().putString("llm_base", base.getText().toString().trim())
                .putString("llm_key", key.getText().toString().trim())
                .putString("llm_model", model.getText().toString().trim())
                .putString("searxng_url", searx.getText().toString().trim())
                .putString("user_name", userName.getText().toString().trim())
                .putString("online_repo", repo.getText().toString().trim())
                .putString("gh_token", ghToken.getText().toString().trim())
                .putString("chat_key", chatKey.getText().toString().trim())
                .putString("companion_url", companion.getText().toString().trim())
                .putString("region", region.getText().toString().trim())
                .apply();
    }

    private void header(String t) {
        TextView v = new TextView(this);
        v.setText(t); v.setTextColor(MainActivity.C_TEXT); v.setTextSize(24); v.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(v);
    }

    private void section(String t) {
        TextView v = new TextView(this);
        v.setText(t); v.setTextColor(MainActivity.C_BLUE); v.setTextSize(16); v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setPadding(0, dp(20), 0, dp(6));
        col.addView(v);
    }

    private TextView note(String t) {
        TextView v = new TextView(this);
        v.setText(t); v.setTextColor(MainActivity.C_MUTED); v.setTextSize(13);
        v.setPadding(0, dp(2), 0, dp(6));
        col.addView(v);
        return v;
    }

    private EditText field(String hint, String value, boolean password) {
        EditText e = new EditText(this);
        e.setHint(hint); e.setText(value);
        e.setTextColor(MainActivity.C_TEXT); e.setHintTextColor(0xFF64748B); e.setTextSize(14);
        if (password) e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        GradientDrawable d = new GradientDrawable(); d.setColor(MainActivity.C_CARD); d.setCornerRadius(dp(12));
        e.setBackground(d);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(8);
        col.addView(e, lp);
        return e;
    }

    private Button small(String t) {
        Button b = new Button(this);
        b.setText(t); b.setAllCaps(false); b.setTextColor(Color.WHITE); b.setTextSize(13);
        GradientDrawable d = new GradientDrawable(); d.setColor(MainActivity.C_NAVY); d.setCornerRadius(dp(14));
        b.setBackground(d);
        b.setPadding(dp(8), 0, dp(8), 0);
        return b;
    }

    private void check(String label, String k, boolean def) {
        CheckBox c = new CheckBox(this);
        c.setText(label); c.setTextColor(MainActivity.C_TEXT);
        c.setChecked(p.getBoolean(k, def));
        c.setOnCheckedChangeListener((v, on) -> p.edit().putBoolean(k, on).apply());
        col.addView(c);
    }

    private void slider(String label, String k, float min, float max, float def) {
        TextView t = note("");
        SeekBar s = new SeekBar(this);
        s.setMax(100);
        float cur = p.getFloat(k, def);
        s.setProgress((int) ((cur - min) / (max - min) * 100));
        t.setText(String.format(Locale.US, "%s: %.2f", label, cur));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int pr, boolean u) {
                float v = min + (max - min) * pr / 100f;
                t.setText(String.format(Locale.US, "%s: %.2f", label, v));
                p.edit().putFloat(k, v).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        col.addView(s);
    }

    private void sliderInt(String label, String k, int min, int max, int def) {
        TextView t = note("");
        SeekBar s = new SeekBar(this);
        s.setMax(max - min);
        int cur = p.getInt(k, def);
        s.setProgress(cur - min);
        t.setText(label + ": " + cur + " (restart overlay to apply)");
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int pr, boolean u) {
                t.setText(label + ": " + (min + pr) + " (restart overlay to apply)");
                p.edit().putInt(k, min + pr).apply();
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {}
        });
        col.addView(s);
    }

    private void choice(String label, String k, String[] values, String[] labels, String def) {
        note(label);
        RadioGroup g = new RadioGroup(this);
        String cur = p.getString(k, def);
        for (int i = 0; i < values.length; i++) {
            RadioButton b = new RadioButton(this);
            b.setText(labels[i]); b.setTextColor(MainActivity.C_TEXT); b.setId(1000 + i);
            g.addView(b);
            if (values[i].equals(cur)) b.setChecked(true);
        }
        g.setOnCheckedChangeListener((gr, id) -> p.edit().putString(k, values[id - 1000]).apply());
        col.addView(g);
    }
}
