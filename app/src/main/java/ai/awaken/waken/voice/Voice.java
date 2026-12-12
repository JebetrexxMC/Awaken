package ai.awaken.waken.voice;

import android.content.Context;
import android.content.SharedPreferences;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.media.AudioAttributes;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import java.util.Locale;
import java.util.Set;

/**
 * Awaken's speaking voice using Android text-to-speech with a youthful female voice profile.
 * When a companion server is set in Settings, she speaks with a neural, human-sounding voice instead:
 * F5-TTS (voice cloning), Sesame CSM (conversational speech) or kokoro-onnx, falling back to Android TTS.
 */
public class Voice {
    public interface Listener { void onSpeaking(boolean speaking); default void onWord() {} }

    private static Voice instance;
    private TextToSpeech tts;
    private boolean ready;
    private final SharedPreferences prefs;
    private Listener listener;
    private final Context app;
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaPlayer mp;
    private int generation = 0;
    private final Runnable wordTick = new Runnable() {
        @Override public void run() {
            if (mp == null) return;
            if (listener != null) listener.onWord();
            main.postDelayed(this, 170 + (long) (Math.random() * 120));
        }
    };

    public static synchronized Voice get(Context ctx) {
        if (instance == null) instance = new Voice(ctx.getApplicationContext());
        return instance;
    }

    private Voice(Context ctx) {
        app = ctx;
        prefs = ctx.getSharedPreferences("awaken_settings", Context.MODE_PRIVATE);
        tts = new TextToSpeech(ctx, status -> {
            ready = status == TextToSpeech.SUCCESS;
            if (ready) {
                tts.setLanguage(Locale.US);
                chooseFemaleVoice();
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { if (listener != null) listener.onSpeaking(true); }
                    @Override public void onDone(String id) { if (listener != null) listener.onSpeaking(false); }
                    @Override public void onError(String id) { if (listener != null) listener.onSpeaking(false); }
                    @Override public void onRangeStart(String id, int start, int end, int frame) { if (listener != null) listener.onWord(); }
                });
            }
        });
    }

    private void chooseFemaleVoice() {
        try {
            Set<android.speech.tts.Voice> voices = tts.getVoices();
            if (voices == null) return;
            android.speech.tts.Voice best = null;
            // Google TTS female US voices: sfg, tpf, iog; prefer local (offline) ones
            String[] preferred = {"en-us-x-sfg-local", "en-us-x-tpf-local", "en-us-x-iog-local", "en-us-x-sfg-network", "en-us-x-tpf-network"};
            for (String p : preferred) {
                for (android.speech.tts.Voice v : voices) if (v.getName().equalsIgnoreCase(p)) { best = v; break; }
                if (best != null) break;
            }
            if (best == null) for (android.speech.tts.Voice v : voices) {
                if (v.getName().toLowerCase(Locale.ROOT).contains("female") && v.getLocale().getLanguage().equals("en")) { best = v; break; }
            }
            if (best != null) tts.setVoice(best);
        } catch (Exception ignored) {}
    }

    public void setListener(Listener l) { listener = l; }

    public boolean isReady() { return ready; }

    /** Speaks the text. Returns false (and speaks nothing) when voice is off or TTS isn't ready. */
    public boolean speak(String text) {
        if (!prefs.getBoolean("voice_on", true)) return false;
        String server = prefs.getString("companion_url", "").trim();
        String engine = prefs.getString("voice_engine", "android");
        if (!server.isEmpty() && !engine.equals("android")) {
            String clean = cleanForSpeech(text);
            if (clean.isEmpty()) return false;
            speakNeural(server, engine, clean);
            return true;
        }
        if (!ready) return false;
        String clean = text.replaceAll("```[\\s\\S]*?```", " I put the code on screen. ")
                .replaceAll("https?://\\S+", "")
                .replaceAll("\\*[^*]{1,40}\\*", "")
                .replaceAll("\\(Offline encyclopedia:[^)]*\\)", "")
                .replaceAll("[#*_`>|•]", "")
                .trim();
        if (clean.isEmpty()) return false;
        if (clean.length() > 600) clean = clean.substring(0, 600);
        tts.setPitch(prefs.getFloat("voice_pitch", 1.25f));
        tts.setSpeechRate(prefs.getFloat("voice_rate", 1.05f));
        tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "awaken-" + System.nanoTime());
        return true;
    }

    private static String cleanForSpeech(String text) {
        String c = text.replaceAll("```[\\s\\S]*?```", " I put the code on screen. ")
                .replaceAll("https?://\\S+", "")
                .replaceAll("\\*[^*]{1,40}\\*", "")
                .replaceAll("[#*_`>|•]", "")
                .trim();
        return c.length() > 600 ? c.substring(0, 600) : c;
    }

    private void speakNeural(String server, String engine, String clean) {
        final int gen = ++generation;
        stopPlayer();
        if (listener != null) listener.onSpeaking(true);
        net.execute(() -> {
            File f = new File(app.getCacheDir(), "awaken_voice.wav");
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(server.replaceAll("/+$", "") + "/tts").openConnection();
                c.setConnectTimeout(6000); c.setReadTimeout(45000);
                c.setRequestMethod("POST"); c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json");
                String body = "{\"text\":" + org.json.JSONObject.quote(clean) + ",\"engine\":" + org.json.JSONObject.quote(engine)
                        + ",\"speed\":" + prefs.getFloat("voice_rate", 1.05f) + "}";
                try (OutputStream os = c.getOutputStream()) { os.write(body.getBytes(StandardCharsets.UTF_8)); }
                if (c.getResponseCode() != 200) throw new Exception("HTTP " + c.getResponseCode());
                try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(f)) {
                    byte[] b = new byte[16384]; int n;
                    while ((n = in.read(b)) > 0) out.write(b, 0, n);
                }
                main.post(() -> { if (gen == generation) playFile(f); });
            } catch (Exception e) {
                // server offline: fall back to the phone voice so she never goes silent
                main.post(() -> {
                    if (gen != generation) return;
                    if (ready) { speakAndroid(clean); }
                    else if (listener != null) listener.onSpeaking(false);
                });
            }
        });
    }

    private void playFile(File f) {
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            mp.setDataSource(f.getAbsolutePath());
            mp.setOnCompletionListener(m -> { stopPlayer(); if (listener != null) listener.onSpeaking(false); });
            mp.setOnErrorListener((m, w, x) -> { stopPlayer(); if (listener != null) listener.onSpeaking(false); return true; });
            mp.prepare();
            mp.start();
            main.post(wordTick);
        } catch (Exception e) {
            stopPlayer();
            if (listener != null) listener.onSpeaking(false);
        }
    }

    private void stopPlayer() {
        main.removeCallbacks(wordTick);
        if (mp != null) { try { mp.release(); } catch (Exception ignored) {} mp = null; }
    }

    private void speakAndroid(String clean) {
        tts.setPitch(prefs.getFloat("voice_pitch", 1.25f));
        tts.setSpeechRate(prefs.getFloat("voice_rate", 1.05f));
        tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "awaken-" + System.nanoTime());
    }

    public void stop() {
        generation++;
        stopPlayer();
        if (tts != null) tts.stop();
    }
}
