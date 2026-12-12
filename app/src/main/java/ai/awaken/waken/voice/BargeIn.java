package ai.awaken.waken.voice;

import android.annotation.SuppressLint;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.media.audiofx.NoiseSuppressor;
import android.os.Handler;
import android.os.Looper;

/**
 * Lets you interrupt Awaken like a real person: while she is talking, the mic keeps listening (with echo
 * cancellation so she doesn't hear herself). When your voice is clearly louder than her own echo for a moment,
 * she stops mid-sentence and listens to you.
 */
public class BargeIn {
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private Thread thread;
    private float sensitivity = 1f;

    /** 0.5 = needs you to talk loud, 2 = very sensitive. */
    public void setSensitivity(float s) { sensitivity = Math.max(0.3f, Math.min(3f, s)); }

    @SuppressLint("MissingPermission")
    public synchronized void start(Runnable onUserSpeech) {
        stop();
        running = true;
        thread = new Thread(() -> {
            final int rate = 16000;
            int min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord rec = null;
            AcousticEchoCanceler aec = null;
            NoiseSuppressor ns = null;
            try {
                rec = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate, AudioFormat.CHANNEL_IN_MONO,
                        AudioFormat.ENCODING_PCM_16BIT, Math.max(min, rate / 5));
                if (rec.getState() != AudioRecord.STATE_INITIALIZED) return;
                if (AcousticEchoCanceler.isAvailable()) { aec = AcousticEchoCanceler.create(rec.getAudioSessionId()); if (aec != null) aec.setEnabled(true); }
                if (NoiseSuppressor.isAvailable()) { ns = NoiseSuppressor.create(rec.getAudioSessionId()); if (ns != null) ns.setEnabled(true); }
                rec.startRecording();
                short[] buf = new short[rate / 50]; // 20 ms frames
                double floor = -1;
                int frames = 0, loud = 0;
                long started = System.currentTimeMillis();
                while (running) {
                    int n = rec.read(buf, 0, buf.length);
                    if (n <= 0) continue;
                    double sum = 0;
                    for (int i = 0; i < n; i++) sum += (double) buf[i] * buf[i];
                    double rms = Math.sqrt(sum / n);
                    frames++;
                    // learn how loud her own echo + the room are during the first ~0.5 s
                    if (System.currentTimeMillis() - started < 500) {
                        floor = floor < 0 ? rms : Math.max(floor * 0.9 + rms * 0.1, floor);
                        continue;
                    }
                    floor = Math.max(60, floor);
                    double need = Math.max(900 / sensitivity, floor * (3.2 / sensitivity));
                    if (rms > need) loud++;
                    else { loud = Math.max(0, loud - 1); floor = floor * 0.98 + rms * 0.02; }
                    if (loud >= 12) { // ~240 ms of clear speech
                        running = false;
                        main.post(onUserSpeech);
                        break;
                    }
                }
            } catch (Exception ignored) {
            } finally {
                try { if (aec != null) aec.release(); } catch (Exception ignored) {}
                try { if (ns != null) ns.release(); } catch (Exception ignored) {}
                if (rec != null) { try { rec.stop(); } catch (Exception ignored) {} rec.release(); }
            }
        }, "awaken-barge-in");
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (thread != null) {
            try { thread.join(300); } catch (InterruptedException ignored) {}
            thread = null;
        }
    }
}
