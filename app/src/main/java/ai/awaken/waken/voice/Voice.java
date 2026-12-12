package ai.awaken.waken.voice;

import android.content.Context;
import android.content.SharedPreferences;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;

import java.util.Locale;
import java.util.Set;

/**
 * Awaken's speaking voice using Android text-to-speech with a youthful female voice profile.
 * (kokoro-onnx / fish-speech can be used through the companion server for neural voices.)
 */
public class Voice {
    public interface Listener { void onSpeaking(boolean speaking); default void onWord() {} }

    private static Voice instance;
    private TextToSpeech tts;
    private boolean ready;
    private final SharedPreferences prefs;
    private Listener listener;

    public static synchronized Voice get(Context ctx) {
        if (instance == null) instance = new Voice(ctx.getApplicationContext());
        return instance;
    }

    private Voice(Context ctx) {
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
        if (!ready || !prefs.getBoolean("voice_on", true)) return false;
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

    public void stop() { if (tts != null) tts.stop(); }
}
