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
    public interface Listener {
        void onSpeaking(boolean speaking);
        default void onWord() {}
        /** Sound is really coming out of the speaker now (used to arm interrupt-to-listen). */
        default void onAudioStart() {}
    }

    private static Voice instance;
    private TextToSpeech tts;
    private boolean ready;
    private final SharedPreferences prefs;
    private Listener listener;
    private final Context app;
    private final ExecutorService net = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private MediaPlayer mp;
    private volatile float[] env;           // loudness envelope of the neural voice, 100 values per second
    private float envAt = 0f;
    private int generation = 0;
    private final android.media.AudioManager am;
    private android.media.AudioFocusRequest focus;
    private volatile String lastEngine = "none";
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
        am = (android.media.AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
        // "Instant" voice start-up: load her voice as soon as the app opens, before Launch is even tapped
        if (prefs.getString("voice_engine", "builtin").equals("builtin")
                && prefs.getString("voice_preload", "instant").equals("instant")) NeuralVoice.get(ctx).warmUp();
        tts = new TextToSpeech(ctx, status -> {
            ready = status == TextToSpeech.SUCCESS;
            if (ready) {
                tts.setLanguage(Locale.US);
                chooseFemaleVoice();
                try {
                    tts.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
                } catch (Exception ignored) {}
                tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                    @Override public void onStart(String id) { if (listener != null) { listener.onSpeaking(true); listener.onAudioStart(); } }
                    @Override public void onDone(String id) { releaseFocus(); if (listener != null) listener.onSpeaking(false); }
                    @Override public void onError(String id) { releaseFocus(); if (listener != null) listener.onSpeaking(false); }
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
        if (text.contains(" Su  Mo  Tu")) text = "Here's the calendar for " + text.split("\n")[0] + ".";
        String server = prefs.getString("companion_url", "").trim();
        String engine = prefs.getString("voice_engine", "builtin");
        ensureAudible();
        if (engine.equals("builtin")) {
            NeuralVoice nv = NeuralVoice.get(app);
            String clean = cleanForSpeech(text);
            if (clean.isEmpty()) return false;
            String vk = prefs.getString("neural_voice", "heart");
            float sp = prefs.getFloat("neural_speed", 1.0f);
            // her real voice: cached lines play instantly; if the model is still loading and the line isn't
            // cached, use the phone voice for this one reply instead of making you wait in silence
            boolean neuralNow = nv.isAvailable() && (nv.isReady() || nv.canSayInstantly(clean, vk, sp) || !ready);
            if (!nv.isReady() && nv.isAvailable()) nv.warmUp();
            if (neuralNow) {
                final int gen = ++generation;
                stopPlayer();
                if (tts != null) tts.stop();
                requestFocus();
                lastEngine = "neural";
                if (listener != null) listener.onSpeaking(true);
                nv.speak(clean, vk, sp, tonePitch(),
                        new NeuralVoice.Callback() {
                            @Override public void onStart() { main.post(() -> { if (listener != null) listener.onAudioStart(); }); }
                            @Override public void onDone() { main.post(() -> { releaseFocus(); if (listener != null) listener.onSpeaking(false); }); }
                            @Override public void onFail() {
                                // neural voice produced nothing: never stay silent, say it with the phone voice
                                main.post(() -> {
                                    if (gen != generation) return;
                                    if (ready) speakAndroid(clean);
                                    else { releaseFocus(); if (listener != null) listener.onSpeaking(false); }
                                });
                            }
                        });
                return true;
            }
            // model failed to load on this phone (or is still loading): fall back to the phone voice
        }
        if (!server.isEmpty() && !engine.equals("android") && !engine.equals("builtin")) {
            String clean = cleanForSpeech(text);
            if (clean.isEmpty()) return false;
            speakNeural(server, engine, clean);
            return true;
        }
        if (!ready) return false;
        String clean = cleanForSpeech(text);
        if (clean.isEmpty()) return false;
        generation++;
        stopPlayer();
        speakAndroid(clean);
        return true;
    }

    /** Which voice spoke last: "neural", "phone", "companion" or "none" (shown by Settings > Test her voice). */
    public String lastEngine() { return lastEngine; }

    /** Busy talking or getting ready to talk. */
    public boolean isBusy() { return NeuralVoice.get(app).isBusy() || mp != null || (tts != null && ready && tts.isSpeaking()); }

    /** Why she might be silent, in plain words, or null if sound should work. */
    public String soundProblem() {
        if (!prefs.getBoolean("voice_on", true)) return "\"Speak replies out loud\" is off in Settings.";
        if (am == null) return null;
        try {
            if (am.isStreamMute(android.media.AudioManager.STREAM_MUSIC)) return "Your media volume is muted.";
            if (am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0) return "Your media volume is at 0. Turn it up with the volume buttons.";
        } catch (Exception ignored) {}
        return null;
    }

    /**
     * Older versions muted media for a moment to hide the mic beep; if the app was closed at the wrong time
     * the media volume could stay muted and she was silent. Always unmute before she talks.
     */
    private void ensureAudible() {
        if (am == null) return;
        try {
            if (am.isStreamMute(android.media.AudioManager.STREAM_MUSIC))
                am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_UNMUTE, 0);
            if (prefs.getBoolean("auto_volume", true) && am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0) {
                int max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC);
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, Math.max(1, max / 3), 0);
            }
        } catch (Exception ignored) {}
    }

    /** Ask other apps to duck (music gets quieter) while she talks. */
    private void requestFocus() {
        if (am == null) return;
        try {
            if (focus == null) focus = new android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setOnAudioFocusChangeListener(f -> {})
                    .build();
            am.requestAudioFocus(focus);
        } catch (Exception ignored) {}
    }

    private void releaseFocus() {
        if (am == null || focus == null) return;
        try { am.abandonAudioFocusRequest(focus); } catch (Exception ignored) {}
    }

    /** Loads her voice now (Launch) unless the low-memory option is on, and pre-records common lines. */
    public void prepare(java.util.List<String> lines) {
        if (!prefs.getString("voice_engine", "builtin").equals("builtin")) return;
        NeuralVoice nv = NeuralVoice.get(app);
        String mode = prefs.getString("voice_preload", "instant");
        if (!mode.equals("low")) nv.warmUp();
        if (lines != null && !mode.equals("low")) nv.setPrecache(lines, prefs.getString("neural_voice", "heart"), prefs.getFloat("neural_speed", 1.0f));
    }

    /** Low-memory option: free the voice model when she leaves the screen. */
    public void releaseIfLowMemory() {
        if (prefs.getString("voice_preload", "instant").equals("low")) NeuralVoice.get(app).release();
    }

    private float tonePitch() {
        switch (prefs.getString("voice_tone", "light")) {
            case "natural": return 1.0f;
            case "anime": return 1.09f;
            case "cute": return 1.14f;
            default: return 1.045f;
        }
    }

    /** "2 + 2 = 4" -> "2 plus 2 equals 4", "7 × 8" -> "7 times 8", "√144" -> "the square root of 144". */
    static String mathToWords(String t) {
        if (!t.matches("(?s).*\\d\\s*[=+×÷*/^%√∛-].*|(?s).*[√∛]\\s*\\d.*")) return t;
        boolean eq = t.matches("(?s).*[\\d)]\\s*=\\s*[-\\d(].*");
        String d = "(?<=[\\d)])\\s*", n = "\\s*(?=[-\\d(√∛])";
        t = t.replaceAll("√\\s*", "the square root of ").replaceAll("∛\\s*", "the cube root of ")
                .replaceAll(d + "[×✕]" + n, " times ").replaceAll(d + "÷" + n, " divided by ")
                .replaceAll(d + "\\^" + n, " to the power of ").replaceAll("(?<=\\d)%", " percent");
        if (eq) {
            t = t.replaceAll(d + "\\*" + n, " times ").replaceAll(d + "/" + n, " divided by ")
                    .replaceAll(d + "\\+" + n, " plus ").replaceAll(d + "-\\s*(?=[\\d(])", " minus ")
                    .replaceAll(d + "=" + n, " equals ").replaceAll("(?<=\\s|^)-(?=\\d)", "minus ");
        }
        return t;
    }

    private static String cleanForSpeech(String text) {
        if (text.contains(" Su  Mo  Tu")) text = "Here's the calendar for " + text.split("\n")[0] + ".";
        text = mathToWords(text);
        String c = text.replaceAll("```[\\s\\S]*?```", " I put the code on screen. ")
                .replaceAll("https?://\\S+", "")
                .replaceAll("\\*[^*]{1,40}\\*", "")
                .replaceAll("\\[[a-zA-Z_ ]{2,20}\\]", "")
                .replaceAll("\\(Offline encyclopedia:[^)]*\\)", "")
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
            env = envelope(f);
            mp.setDataSource(f.getAbsolutePath());
            mp.setOnCompletionListener(m -> { stopPlayer(); if (listener != null) listener.onSpeaking(false); });
            mp.setOnErrorListener((m, w, x) -> { stopPlayer(); if (listener != null) listener.onSpeaking(false); return true; });
            mp.prepare();
            mp.start();
            lastEngine = "companion";
            if (listener != null) listener.onAudioStart();
            main.post(wordTick);
        } catch (Exception e) {
            stopPlayer();
            if (listener != null) listener.onSpeaking(false);
        }
    }

    /**
     * Mouth openness 0..1 from her real voice (neural WAV) at the current playback position,
     * or -1 when unknown (phone voice): the avatar then uses its word-timed syllable model.
     */
    public float mouthLevel() {
        float nl = NeuralVoice.get(app).level();
        if (nl >= 0f) return nl;
        MediaPlayer m = mp;
        float[] e = env;
        if (m == null || e == null) return -1f;
        try {
            int i = (int) (m.getCurrentPosition() / 10L) + 3; // ~30 ms lead so the lips aren't late
            if (i < 0 || i >= e.length) return 0f;
            return e[i];
        } catch (Exception ex) { return -1f; }
    }

    /** RMS envelope (10 ms windows) of a 16-bit PCM WAV, normalised to 0..1 with a noise gate. */
    static float[] envelope(File f) {
        try (java.io.RandomAccessFile r = new java.io.RandomAccessFile(f, "r")) {
            byte[] hdr = new byte[12];
            r.readFully(hdr);
            if (hdr[0] != 'R' || hdr[1] != 'I' || hdr[8] != 'W') return null;
            int ch = 1, rate = 24000, bits = 16;
            long dataPos = -1, dataLen = 0;
            while (r.getFilePointer() + 8 <= r.length()) {
                byte[] id = new byte[4]; r.readFully(id);
                long len = Integer.reverseBytes(r.readInt()) & 0xFFFFFFFFL;
                String sid = new String(id, "US-ASCII");
                if (sid.equals("fmt ")) {
                    byte[] fm = new byte[(int) len]; r.readFully(fm);
                    java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(fm).order(java.nio.ByteOrder.LITTLE_ENDIAN);
                    int fmt = bb.getShort(0) & 0xFFFF; ch = bb.getShort(2); rate = bb.getInt(4); bits = bb.getShort(14);
                    if (fmt != 1 && fmt != 0xFFFE) return null;
                } else if (sid.equals("data")) { dataPos = r.getFilePointer(); dataLen = Math.min(len, r.length() - dataPos); break; }
                else r.seek(r.getFilePointer() + len + (len & 1));
            }
            if (dataPos < 0 || bits != 16 || ch < 1) return null;
            byte[] pcm = new byte[(int) Math.min(dataLen, 60L * rate * ch * 2)];
            r.seek(dataPos); r.readFully(pcm);
            int frame = ch * 2, win = Math.max(1, rate / 100);
            int n = pcm.length / frame / win;
            float[] e = new float[n];
            float[] sorted = new float[n];
            for (int i = 0; i < n; i++) {
                double sum = 0;
                for (int k = 0; k < win; k++) {
                    int o = (i * win + k) * frame;
                    short v = (short) ((pcm[o] & 0xFF) | (pcm[o + 1] << 8));
                    sum += (double) v * v;
                }
                e[i] = (float) Math.sqrt(sum / win);
                sorted[i] = e[i];
            }
            java.util.Arrays.sort(sorted);
            float hi = n > 0 ? Math.max(500f, sorted[(int) (n * 0.95f)]) : 1f, gate = hi * 0.08f;
            for (int i = 0; i < n; i++) {
                float x = Math.max(0f, (e[i] - gate) / (hi - gate));
                e[i] = (float) Math.min(1.0, Math.pow(x, 0.7)); // perceptual curve: small sounds still move the lips
            }
            return e;
        } catch (Exception ex) { return null; }
    }

    private void stopPlayer() {
        env = null;
        main.removeCallbacks(wordTick);
        if (mp != null) { try { mp.release(); } catch (Exception ignored) {} mp = null; }
    }

    private void speakAndroid(String clean) {
        if (tts == null) return;
        lastEngine = "phone";
        requestFocus();
        tts.setPitch(prefs.getFloat("voice_pitch", 1.25f));
        tts.setSpeechRate(prefs.getFloat("voice_rate", 1.05f));
        tts.speak(clean, TextToSpeech.QUEUE_FLUSH, null, "awaken-" + System.nanoTime());
    }

    public void stop() {
        generation++;
        NeuralVoice.get(app).stop();
        stopPlayer();
        if (tts != null) tts.stop();
    }
}
