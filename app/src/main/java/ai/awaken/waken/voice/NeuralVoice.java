package ai.awaken.waken.voice;

import android.content.Context;
import android.content.res.AssetManager;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.PlaybackParams;
import android.util.Log;

import com.k2fsa.sherpa.onnx.GeneratedAudio;
import com.k2fsa.sherpa.onnx.OfflineTts;
import com.k2fsa.sherpa.onnx.OfflineTtsConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig;
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Awaken's own human-sounding voice, fully on-device and offline:
 * Kokoro-82M v1.0 (int8) through sherpa-onnx, with an espeak-ng fallback so she can say any word or name.
 *
 * Feels like a person talking instead of a robot reading:
 *  - streams sentence by sentence (she starts talking while the rest is still being made),
 *  - small natural variation in pace per sentence, real pauses after commas, "...", "?" and "!",
 *  - optional "anime tone" (higher pitch at the same speed, via AudioTrack time-stretch),
 *  - exact loudness envelope of what's playing, so her lips match her voice.
 */
public final class NeuralVoice {
    private static final String TAG = "AwakenVoice";
    private static NeuralVoice instance;

    public interface Callback { void onStart(); void onDone(); }

    /** Voices (Kokoro v1.0 speaker ids) offered in Settings. */
    public static final String[] VOICE_KEYS = {"heart", "bella", "nicole", "sky", "nova", "jessica", "alpha"};
    public static final int[] VOICE_IDS = {3, 2, 6, 10, 7, 4, 37};
    public static final String[] VOICE_LABELS = {
            "Heart: warm, natural (default)", "Bella: bright and lively", "Nicole: soft, a bit whispery",
            "Sky: young and light", "Nova: clear and calm", "Jessica: cheerful", "Alpha: Japanese anime accent"};

    private final Context app;
    private final ExecutorService gen = Executors.newSingleThreadExecutor();
    private final ExecutorService loader = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "awaken-voice-load");
        t.setPriority(Thread.MAX_PRIORITY);
        return t;
    });
    private final java.util.concurrent.atomic.AtomicInteger pending = new java.util.concurrent.atomic.AtomicInteger();
    private volatile List<String> precacheLines = new ArrayList<>();
    private volatile String precacheVoice = "heart";
    private volatile float precacheSpeed = 1.0f;
    private final android.media.AudioTimestamp ats = new android.media.AudioTimestamp();
    private long loadMs = -1;
    private final Object genLock = new Object();
    private final ExecutorService play = Executors.newSingleThreadExecutor();
    private volatile LinkedBlockingQueue<float[]> queue = new LinkedBlockingQueue<>();
    private static final float[] END = new float[0];
    private final Random rnd = new Random();
    private volatile OfflineTts tts;
    private volatile boolean loading = false, failed = false;
    private volatile int generation = 0;
    private AudioTrack track;
    private int rate = 24000;
    // lip-sync envelope: one value per 10 ms of audio in the current utterance
    private final Object envLock = new Object();
    private float[] env = new float[0];
    private int envLen = 0;
    private volatile boolean playing = false;
    private volatile long headBase = 0;
    private volatile float pitchNow = 1f;

    public static synchronized NeuralVoice get(Context c) {
        if (instance == null) instance = new NeuralVoice(c.getApplicationContext());
        return instance;
    }

    private NeuralVoice(Context c) { app = c; }

    public boolean isReady() { return tts != null; }
    public boolean isLoading() { return loading; }
    public long loadMillis() { return loadMs; }

    /** Frees the model (about 300 MB of RAM). Used by the low-memory voice option. */
    public synchronized void release() {
        if (pending.get() > 0) return;
        stop();
        OfflineTts t = tts;
        tts = null;
        if (t != null) gen.execute(() -> { synchronized (genLock) { try { t.release(); } catch (Throwable ignored) {} } });
    }

    // ------------------------------------------------------------------ instant-start phrase cache

    /**
     * Lines she says a lot (greetings, goodbyes, quick replies). They're synthesised in the background
     * once the model is idle and stored on disk, so next launch she can say them instantly, even
     * before the model has finished loading.
     */
    public void setPrecache(List<String> lines, String voice, float speed) {
        precacheLines = new ArrayList<>(lines);
        precacheVoice = voice; precacheSpeed = speed;
        if (tts != null) gen.execute(this::precacheStep);
    }

    private void precacheStep() {
        OfflineTts t = tts;
        if (t == null) return;
        int sid = sidFor(precacheVoice);
        for (String line : precacheLines) {
            for (String[] p : phrases(humanize(line))) {
                if (pending.get() > 0) { // she needs to talk now: pause precaching
                    new Thread(() -> { try { Thread.sleep(2500); } catch (InterruptedException ignored) {} gen.execute(this::precacheStep); }).start();
                    return;
                }
                File f = cacheFile(sid, precacheSpeed, p[0]);
                if (f.exists()) continue;
                try {
                    GeneratedAudio a;
                    synchronized (genLock) { a = t.generate(p[0], sid, precacheSpeed); }
                    if (a.getSamples() != null && a.getSamples().length > 0) writeCache(f, a.getSamples());
                } catch (Throwable e) { return; }
            }
        }
        trimCache();
    }

    private File cacheDir() { return new File(app.getFilesDir(), "voicecache"); }

    private File cacheFile(int sid, float speed, String text) {
        String k = sid + "|" + Math.round(speed * 100) + "|" + text.trim().toLowerCase(java.util.Locale.ROOT);
        String h;
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-1").digest(k.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 10; i++) sb.append(String.format("%02x", d[i]));
            h = sb.toString();
        } catch (Exception e) { h = Integer.toHexString(k.hashCode()); }
        return new File(cacheDir(), h + ".pcm");
    }

    private static void writeCache(File f, float[] s) {
        File d = f.getParentFile();
        if (d != null && !d.exists() && !d.mkdirs()) return;
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.allocate(s.length * 2).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (float v : s) bb.putShort((short) Math.max(-32768, Math.min(32767, Math.round(v * 32767f))));
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream o = new FileOutputStream(tmp)) { o.write(bb.array()); }
        catch (Exception e) { return; }
        if (!tmp.renameTo(f)) Log.w(TAG, "cache rename failed");
    }

    private static float[] readCache(File f) {
        if (!f.exists()) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0, n;
            while (off < b.length && (n = in.read(b, off, b.length - off)) > 0) off += n;
            java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(b, 0, off).order(java.nio.ByteOrder.LITTLE_ENDIAN);
            float[] s = new float[off / 2];
            for (int i = 0; i < s.length; i++) s[i] = bb.getShort() / 32767f;
            if (!f.setLastModified(System.currentTimeMillis())) Log.v(TAG, "touch");
            return s;
        } catch (Exception e) { return null; }
    }

    private void trimCache() {
        File[] fs = cacheDir().listFiles();
        if (fs == null) return;
        java.util.Arrays.sort(fs, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
        long total = 0;
        for (File f : fs) { total += f.length(); if (total > 40L * 1024 * 1024 && !f.delete()) Log.v(TAG, "keep"); }
    }

    private static int sidFor(String key) {
        for (int i = 0; i < VOICE_KEYS.length; i++) if (VOICE_KEYS[i].equals(key)) return VOICE_IDS[i];
        return 3;
    }
    public boolean isAvailable() { return !failed; }

    /** Loads the model in the background (a few seconds, once). */
    public synchronized void warmUp() {
        if (tts != null || loading || failed) return;
        loading = true;
        loader.execute(() -> {
            long t0 = android.os.SystemClock.elapsedRealtime();
            try {
                AssetManager am = app.getAssets();
                String[] probe = am.list("tts");
                if (probe == null || probe.length == 0) throw new IllegalStateException("voice model not bundled");
                File data = copyEspeakData(am);
                OfflineTtsKokoroModelConfig k = new OfflineTtsKokoroModelConfig();
                k.setModel("tts/model.int8.onnx");
                k.setVoices("tts/voices.bin");
                k.setTokens("tts/tokens.txt");
                k.setLexicon("tts/lexicon-us-en.txt");
                k.setDataDir(data.getAbsolutePath());
                k.setLang("en-us");
                OfflineTtsModelConfig m = new OfflineTtsModelConfig();
                m.setKokoro(k);
                m.setNumThreads(Math.max(2, Math.min(4, Runtime.getRuntime().availableProcessors() / 2)));
                m.setProvider("cpu");
                m.setDebug(false);
                OfflineTtsConfig cfg = new OfflineTtsConfig();
                cfg.setModel(m);
                cfg.setMaxNumSentences(1);
                tts = new OfflineTts(am, cfg);
                rate = tts.sampleRate();
                // first inference is the slowest (kernel setup); do it now so her first real line is fast
                try { synchronized (genLock) { tts.generate("Hi.", 3, 1.0f); } } catch (Throwable ignored) {}
                loadMs = android.os.SystemClock.elapsedRealtime() - t0;
                Log.i(TAG, "neural voice ready in " + loadMs + " ms, " + tts.numSpeakers() + " speakers @" + rate);
                gen.execute(this::precacheStep);
            } catch (Throwable t) {
                failed = true;
                Log.w(TAG, "neural voice unavailable, using phone voice", t);
            } finally { loading = false; }
        });
    }

    private File copyEspeakData(AssetManager am) throws Exception {
        File root = new File(app.getFilesDir(), "tts");
        File dir = new File(root, "espeak-ng-data");
        File marker = new File(root, ".v1");
        if (marker.exists()) return dir;
        copyAssetDir(am, "tts/espeak-ng-data", dir);
        if (!marker.createNewFile()) Log.w(TAG, "marker exists");
        return dir;
    }

    private static void copyAssetDir(AssetManager am, String path, File out) throws Exception {
        String[] kids = am.list(path);
        if (kids == null || kids.length == 0) { // a file
            File p = out.getParentFile();
            if (p != null && !p.exists() && !p.mkdirs()) throw new IllegalStateException("mkdir " + p);
            try (InputStream in = am.open(path); OutputStream os = new FileOutputStream(out)) {
                byte[] b = new byte[64 * 1024]; int n;
                while ((n = in.read(b)) > 0) os.write(b, 0, n);
            }
            return;
        }
        if (!out.exists() && !out.mkdirs()) throw new IllegalStateException("mkdir " + out);
        for (String k : kids) copyAssetDir(am, path + "/" + k, new File(out, k));
    }

    // ------------------------------------------------------------------ speaking

    /** Splits a reply into speakable phrases with the pause (ms) that should follow each one. */
    static List<String[]> phrases(String text) {
        List<String[]> out = new ArrayList<>();
        Matcher m = Pattern.compile("[^.!?…]+(?:\\.\\.\\.|…|[.!?]+)?[\"')\\]]*\\s*").matcher(text);
        while (m.find()) {
            String s = m.group().trim();
            if (s.isEmpty()) continue;
            // very long sentences: break at a comma so she starts talking sooner
            while (s.length() > 140) {
                int cut = s.lastIndexOf(", ", 120);
                if (cut < 40) cut = s.indexOf(' ', 110);
                if (cut < 0) break;
                out.add(new String[]{s.substring(0, cut + 1).trim(), "160"});
                s = s.substring(cut + 1).trim();
            }
            if (out.isEmpty() && s.length() > 48) { // keep the first phrase short so she starts talking sooner
                int cut = s.indexOf(", ");
                if (cut >= 12 && cut <= 60) { out.add(new String[]{s.substring(0, cut + 1).trim(), "150"}); s = s.substring(cut + 1).trim(); }
            }
            int pause = s.endsWith("...") || s.endsWith("…") ? 420 : s.endsWith("?") ? 330 : s.endsWith("!") ? 280 : s.endsWith(".") ? 300 : 180;
            out.add(new String[]{s, String.valueOf(pause)});
        }
        return out;
    }

    /** Makes text sound spoken: interjections the model reads well, no symbols it would spell out. */
    static String humanize(String s) {
        return s.replaceAll("(?i)\\bhehe+\\b", "heh heh")
                .replaceAll("(?i)\\bhaha+\\b", "ha ha")
                .replaceAll("(?i)\\bumm+\\b", "um")
                .replaceAll("(?i)\\buhh+\\b", "uh")
                .replaceAll("(?i)\\bhmm+\\b", "hmm")
                .replaceAll("(?i)\\bAI\\b", "A.I.")
                .replaceAll("~+", "")
                .replaceAll("\\s*-{2,}\\s*|\\s+—\\s+", ", ")
                .replaceAll("[\\[\\]{}<>]", " ")
                .replaceAll("\\s{2,}", " ")
                .trim();
    }

    /** True if every phrase of this text is already cached (she can say it with no model loaded). */
    public boolean canSayInstantly(String text, String voiceKey, float speed) {
        int sid = sidFor(voiceKey);
        for (String[] p : phrases(humanize(text))) if (!cacheFile(sid, speed, p[0]).exists()) return false;
        return true;
    }

    public void speak(String text, String voiceKey, float speed, float pitch, Callback cb) {
        final int g = ++generation;
        stopAudio();
        final int speaker = sidFor(voiceKey);
        synchronized (envLock) { envLen = 0; }
        final List<String[]> parts = phrases(humanize(text));
        final LinkedBlockingQueue<float[]> q = new LinkedBlockingQueue<>();
        queue = q;
        pending.incrementAndGet();
        play.execute(() -> playLoop(g, q, pitch, cb));
        Runnable job = () -> {
            try {
                for (String[] p : parts) {
                    if (g != generation) break;
                    File cf = cacheFile(speaker, speed, p[0]);
                    float[] s = readCache(cf);
                    if (s == null) {
                        // not cached: wait for the model if it's still loading (a few seconds at most)
                        long until = android.os.SystemClock.elapsedRealtime() + 20000;
                        if (tts == null && !loading && !failed) warmUp();
                        while (tts == null && !failed && g == generation && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(40);
                        OfflineTts t = tts;
                        if (t == null || g != generation) break;
                        // people don't speak at a perfectly constant pace
                        float sp = speed * (0.96f + rnd.nextFloat() * 0.08f);
                        if (p[0].endsWith("?")) sp *= 1.02f;
                        GeneratedAudio a;
                        synchronized (genLock) { a = t.generate(p[0], speaker, sp); }
                        if (g != generation) break;
                        s = a.getSamples();
                        if (s == null || s.length == 0) continue;
                        if (p[0].length() <= 90) { final float[] keep = s; final File f = cf; new Thread(() -> writeCache(f, keep)).start(); }
                    }
                    int pauseMs = Integer.parseInt(p[1]) + rnd.nextInt(80);
                    float[] withPause = new float[s.length + rate * pauseMs / 1000];
                    System.arraycopy(s, 0, withPause, 0, s.length);
                    int f = Math.min(s.length / 2, rate / 200);
                    for (int i = 0; i < f; i++) { float k = i / (float) f; withPause[i] *= k; withPause[s.length - 1 - i] *= k; }
                    appendEnvelope(withPause);
                    q.put(withPause);
                }
            } catch (Throwable e) {
                Log.w(TAG, "speak failed", e);
            } finally {
                pending.decrementAndGet();
                try { q.put(END); } catch (InterruptedException ignored) {}
            }
        };
        // cached lines don't need the model thread, so they start instantly even while it's busy
        if (tts == null || canSayInstantly(text, voiceKey, speed)) new Thread(job, "awaken-say").start();
        else gen.execute(job);
    }

    private void playLoop(int g, LinkedBlockingQueue<float[]> queue, float pitch, Callback cb) {
        boolean started = false;
        long frames = 0;
        try {
            while (g == generation) {
                float[] chunk = queue.poll(200, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (chunk == null) continue;
                if (chunk == END) break;
                AudioTrack tr = ensureTrack(pitch);
                if (!started) {
                    headBase = tr.getPlaybackHeadPosition() & 0xFFFFFFFFL;
                    tr.play();
                    playing = true; started = true;
                    if (cb != null) cb.onStart();
                }
                int off = 0;
                while (off < chunk.length && g == generation) {
                    int n = tr.write(chunk, off, chunk.length - off, AudioTrack.WRITE_BLOCKING);
                    if (n <= 0) break;
                    off += n;
                }
                frames += chunk.length;
            }
            // wait until the last sample has actually been heard
            AudioTrack tr = track;
            while (g == generation && started && tr != null
                    && ((tr.getPlaybackHeadPosition() & 0xFFFFFFFFL) - headBase) < frames - rate / 50) {
                Thread.sleep(15);
            }
        } catch (Throwable e) {
            Log.w(TAG, "playback", e);
        } finally {
            if (g == generation) {
                playing = false;
                if (cb != null) cb.onDone();
            } else if (started) playing = false;
        }
    }

    private AudioTrack ensureTrack(float pitch) {
        if (track == null) {
            int min = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT);
            track = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(rate)
                            .setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                    .setBufferSizeInBytes(Math.max(min * 2, rate)) // ~0.25 s
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build();
        }
        try {
            pitchNow = 1f; // time-stretch keeps speed at 1.0 while changing pitch
            PlaybackParams pp = new PlaybackParams().setSpeed(1f).setPitch(Math.max(0.8f, Math.min(1.3f, pitch)));
            track.setPlaybackParams(pp);
        } catch (Throwable ignored) {}
        return track;
    }

    private void appendEnvelope(float[] s) {
        int win = rate / 100;
        int n = s.length / win;
        synchronized (envLock) {
            if (envLen + n > env.length) {
                float[] e = new float[Math.max(env.length * 2, envLen + n + 256)];
                System.arraycopy(env, 0, e, 0, envLen);
                env = e;
            }
            for (int i = 0; i < n; i++) {
                double sum = 0;
                for (int k = 0; k < win; k++) { float v = s[i * win + k]; sum += v * v; }
                float rms = (float) Math.sqrt(sum / win);
                float x = Math.max(0f, (rms - 0.012f) / 0.16f); // gate + normalise (Kokoro peaks ~0.2-0.3 RMS)
                env[envLen++] = (float) Math.min(1.0, Math.pow(x, 0.65));
            }
        }
    }

    /**
     * Mouth openness for the avatar right now (0..1), or -1 if she isn't speaking with this voice.
     * Uses the audio hardware's timestamp (what the speaker is playing this instant, including output
     * latency) and interpolates between 10 ms envelope samples, so lips stay in sync at 120 fps.
     */
    public float level() {
        AudioTrack tr = track;
        if (!playing || tr == null) return -1f;
        double frame;
        boolean ok = false;
        try { ok = tr.getTimestamp(ats); } catch (Throwable ignored) {}
        if (ok && ats.nanoTime > 0) {
            frame = ats.framePosition + (System.nanoTime() - ats.nanoTime) * (double) rate / 1e9 * Math.max(0.5f, pitchNow);
        } else {
            frame = (tr.getPlaybackHeadPosition() & 0xFFFFFFFFL);
        }
        frame -= headBase;
        double pos = frame / (rate / 100.0) + 2.0; // ~20 ms lead: lips move just before the sound, like people
        if (pos < 0) return 0f;
        int i = (int) pos;
        float fr = (float) (pos - i);
        synchronized (envLock) {
            if (i + 1 < envLen) return env[i] + (env[i + 1] - env[i]) * fr;
            return i < envLen ? env[i] : 0f;
        }
    }

    public boolean isSpeaking() { return playing; }

    public void stop() {
        generation++;
        stopAudio();
    }

    private void stopAudio() {
        queue.clear();
        playing = false;
        AudioTrack tr = track;
        if (tr != null) {
            try { tr.pause(); tr.flush(); } catch (Throwable ignored) {}
        }
    }
}
