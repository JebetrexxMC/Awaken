package ai.awaken.waken;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.Locale;

import ai.awaken.waken.brain.Brain;
import ai.awaken.waken.tools.MediaCommands;
import ai.awaken.waken.ui.AvatarView;
import ai.awaken.waken.ui.FloatingPlayer;
import ai.awaken.waken.voice.BargeIn;
import ai.awaken.waken.voice.Voice;

/**
 * Awaken standing on the bottom edge of your screen like a desktop VTuber (riko / AIRI style), on top of every app.
 * Hands-free: she listens all the time and answers with her voice. The only touch interaction is dragging her.
 * Stop / mute / hide from the notification.
 */
public class OverlayService extends Service {
    public static final String ACTION_STOP = "ai.awaken.waken.STOP";
    public static final String ACTION_TOGGLE = "ai.awaken.waken.TOGGLE";
    public static final String ACTION_MUTE = "ai.awaken.waken.MUTE";
    public static final String ACTION_SAY = "ai.awaken.waken.SAY";
    public static final String ACTION_ASK = "ai.awaken.waken.ASK";
    private static final String CHANNEL = "awaken_overlay";
    public static volatile boolean running = false;

    private WindowManager wm;
    private WindowManager.LayoutParams lp, blp;
    private AvatarView avatar;
    private TextView bubble;
    private final Handler h = new Handler(Looper.getMainLooper());
    private Brain brain;
    private Voice voice;
    private AudioManager audio;
    private SpeechRecognizer recognizer;
    private FloatingPlayer player;
    private final BargeIn bargeIn = new BargeIn();
    private boolean externalMedia = false; // music/video from another app, sampled while she is quiet
    private int figH, figW;
    private boolean hidden = false, leaving = false, micMuted = false, speaking = false, thinking = false, listeningNow = false;
    private int failStreak = 0;
    private long lastHeard = System.currentTimeMillis();

    private final Runnable hideBubble = () -> { if (bubble != null) bubble.animate().alpha(0f).setDuration(300).withEndAction(() -> bubble.setVisibility(View.GONE)).start(); };
    private final Runnable restartListen = this::listen;
    private final Runnable idle = new Runnable() {
        @Override public void run() {
            boolean quiet = System.currentTimeMillis() - lastHeard > 3 * 60_000L;
            if (prefs().getBoolean("idle_chat", true) && !hidden && !speaking && !thinking && quiet) {
                String line = brain.idleLine();
                String expr = line.replaceAll("^\\[(\\w+)].*", "$1");
                say(line.replaceFirst("^\\[\\w+]\\s*", ""), expr, true);
            }
            h.postDelayed(this, (4 + (long) (Math.random() * 6)) * 60_000L);
        }
    };

    private SharedPreferences prefs() { return getSharedPreferences("awaken_settings", MODE_PRIVATE); }
    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        brain = Brain.get(this);
        voice = Voice.get(this);
        voice.prepare(brain != null ? brain.cacheableLines() : null);
        audio = (AudioManager) getSystemService(AUDIO_SERVICE);
        unmuteMedia(); // v1.5 and older could leave media muted (mic-beep trick), which made her silent
    }

    private void unmuteMedia() {
        try {
            if (audio != null && audio.isStreamMute(AudioManager.STREAM_MUSIC))
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0);
        } catch (Exception ignored) {}
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) { leave(); return START_NOT_STICKY; }
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY; }
        if (ACTION_MUTE.equals(action)) { micMuted = !micMuted; if (micMuted) stopListening(); else listenSoon(300); }
        startInForeground();
        boolean fresh = avatar == null;
        if (fresh) createOverlay();
        if (ACTION_TOGGLE.equals(action)) toggleHidden();
        else if (!fresh && hidden && !ACTION_MUTE.equals(action)) toggleHidden();
        if (ACTION_ASK.equals(action) && intent.getStringExtra("text") != null) {
            final String q = intent.getStringExtra("text");
            h.postDelayed(() -> ask(q), fresh ? 2600 : 0);
        }
        if (ACTION_SAY.equals(action) && intent.getStringExtra("text") != null) {
            say(intent.getStringExtra("text"), intent.getStringExtra("expr"), true);
        }
        running = true;
        return START_STICKY;
    }

    private boolean hasMic() { return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED; }

    private void startInForeground() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm.getNotificationChannel(CHANNEL) == null) {
            NotificationChannel ch = new NotificationChannel(CHANNEL, "Awaken on screen", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows while Awaken is standing on your screen");
            nm.createNotificationChannel(ch);
        }
        int pf = PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, OverlayService.class).setAction(ACTION_STOP), pf);
        PendingIntent toggle = PendingIntent.getService(this, 2, new Intent(this, OverlayService.class).setAction(ACTION_TOGGLE), pf);
        PendingIntent mute = PendingIntent.getService(this, 4, new Intent(this, OverlayService.class).setAction(ACTION_MUTE), pf);
        PendingIntent open = PendingIntent.getActivity(this, 3, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), pf);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_awaken)
                .setContentTitle("Awaken is on your screen")
                .setContentText(micMuted ? "Mic muted · drag her to move · Stop here anytime" : "Just talk to her · drag her to move · Stop here anytime")
                .setContentIntent(open)
                .setOngoing(true)
                .setColor(0xFFE11D48)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .addAction(new Notification.Action.Builder(null, micMuted ? "Unmute mic" : "Mute mic", mute).build())
                .addAction(new Notification.Action.Builder(null, "Hide / Show", toggle).build())
                .build();
        if (Build.VERSION.SDK_INT >= 34) {
            int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
            if (hasMic()) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            try { startForeground(7, n, type); }
            catch (Exception e) { startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE); }
        } else if (Build.VERSION.SDK_INT >= 30 && hasMic()) {
            startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
        } else startForeground(7, n);
    }

    private float maxRefreshRate() {
        try {
            android.view.Display d = ((android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE)).getDisplay(android.view.Display.DEFAULT_DISPLAY);
            float best = d.getRefreshRate();
            for (android.view.Display.Mode m : d.getSupportedModes()) best = Math.max(best, m.getRefreshRate());
            String cap = prefs().getString("anim_fps", "0");
            return cap.equals("30") || cap.equals("60") ? 0f : best;
        } catch (Exception e) { return 0f; }
    }

    /** Display mode with the highest refresh rate at the current resolution (0 = leave it to the system). */
    private int maxRefreshModeId() {
        try {
            String cap = prefs().getString("anim_fps", "0");
            if (cap.equals("60") || cap.equals("30")) return 0;
            android.view.Display d = ((android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE)).getDisplay(android.view.Display.DEFAULT_DISPLAY);
            android.view.Display.Mode cur = d.getMode(), best = cur;
            for (android.view.Display.Mode m : d.getSupportedModes())
                if (m.getPhysicalWidth() == cur.getPhysicalWidth() && m.getPhysicalHeight() == cur.getPhysicalHeight()
                        && m.getRefreshRate() > best.getRefreshRate()) best = m;
            return best.getModeId();
        } catch (Exception e) { return 0; }
    }

    private void createOverlay() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int pct = Math.max(25, Math.min(85, prefs().getInt("overlay_height_pct", 52)));
        figH = Math.max(dp(220), dm.heightPixels * pct / 100);
        figW = figH * AvatarView.SRC_W / AvatarView.SRC_H;

        // ---- her body: the only touchable window (drag to move) ----
        avatar = new AvatarView(this);
        avatar.setFigureHeight(figH);
        avatar.setExpression(startExpression());
        avatar.setLevelSource(() -> voice != null ? voice.mouthLevel() : -1f);
        avatar.setMaxFps(Integer.parseInt(prefs().getString("anim_fps", "0")));
        avatar.setShowFps(prefs().getBoolean("show_fps", false));
        lp = new WindowManager.LayoutParams(figW, figH,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.BOTTOM | Gravity.START;
        lp.preferredRefreshRate = maxRefreshRate(); // run her animation at the screen's top rate (60/90/120 Hz)
        int mode = maxRefreshModeId();
        if (mode != 0) lp.preferredDisplayModeId = mode;
        if (Build.VERSION.SDK_INT >= 28) lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
        lp.x = clampX(prefs().getInt("overlay_px", dm.widthPixels - figW + figW / 8));
        lp.y = prefs().getBoolean("stand_on_edge", true) ? edgeY() : prefs().getInt("overlay_py", 0);
        wm.addView(avatar, lp);

        // ---- subtitle bubble above her head: click-through ----
        bubble = new TextView(this);
        bubble.setTextColor(Color.parseColor("#0F172A"));
        bubble.setTextSize(14f);
        bubble.setMaxLines(6);
        bubble.setEllipsize(TextUtils.TruncateAt.END);
        bubble.setPadding(dp(12), dp(8), dp(12), dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#F8FAFC"));
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(2), Color.parseColor("#38BDF8"));
        bubble.setBackground(bg);
        bubble.setVisibility(View.GONE);
        blp = new WindowManager.LayoutParams(Math.min(dm.widthPixels - dp(16), Math.max(dp(200), (int) (figW * 1.05f))), WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        blp.gravity = Gravity.BOTTOM | Gravity.START;
        blp.alpha = 0.8f; // ≤ 0.8 lets touches pass through to the app underneath (Android 12+ rule)
        placeBubble();
        wm.addView(bubble, blp);

        attachDrag();
        runIn();
        voice.setListener(new Voice.Listener() {
            @Override public void onSpeaking(boolean s) { h.post(() -> onVoice(s)); }
            @Override public void onWord() { h.post(() -> { if (avatar != null) avatar.onWord(); }); }
            @Override public void onAudioStart() { h.post(() -> onAudioStarted()); }
        });
        h.postDelayed(idle, 4 * 60_000L);
    }

    /** y offset from the bottom so her figure stands on the bottom edge of the screen (under the nav bar). */
    private int edgeY() { return -dp(2); }

    private int clampX(int x) {
        int w = getResources().getDisplayMetrics().widthPixels;
        return Math.max(-figW / 3, Math.min(w - figW * 2 / 3, x));
    }

    private void placeBubble() {
        if (blp == null) return;
        int w = getResources().getDisplayMetrics().widthPixels;
        blp.x = Math.max(dp(6), Math.min(w - blp.width - dp(6), lp.x + figW / 2 - blp.width / 2));
        blp.y = lp.y + (int) (figH * 0.975f);
        try { wm.updateViewLayout(bubble, blp); } catch (Exception ignored) {}
    }

    private String startExpression() {
        int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return (hr >= 23 || hr < 5) ? "sleepy" : "happy";
    }

    /** She walks in from the screen edge and greets you. */
    private void runIn() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        final int target = lp.x;
        boolean fromRight = target > dm.widthPixels / 2 - figW / 2;
        int start = fromRight ? dm.widthPixels + dp(20) : -figW - dp(20);
        slideX(start, target, 1200, () -> say(brain.greeting(), startExpression(), true));
    }

    private void slideX(int from, int to, long ms, Runnable end) {
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(from, to);
        va.setDuration(ms);
        va.setInterpolator(new android.view.animation.DecelerateInterpolator());
        va.addUpdateListener(a -> {
            if (avatar == null) return;
            lp.x = (int) a.getAnimatedValue();
            try { wm.updateViewLayout(avatar, lp); } catch (Exception ignored) {}
            placeBubble();
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { if (end != null) end.run(); }
        });
        va.start();
    }

    /** She waves and walks off the screen, then the service stops. */
    private void leave() {
        if (leaving) return;
        leaving = true;
        stopListening();
        voice.stop();
        if (avatar == null) { shutdown(); return; }
        avatar.setExpression("happy");
        showBubble(brain.goodbye());
        voice.speak(bubble.getText().toString());
        DisplayMetrics dm = getResources().getDisplayMetrics();
        boolean right = lp.x + figW / 2 > dm.widthPixels / 2;
        h.postDelayed(() -> slideX(lp.x, right ? dm.widthPixels + dp(20) : -figW - dp(20), 1000, this::shutdown), 1400);
    }

    private void shutdown() {
        running = false;
        unmuteMedia();
        bargeIn.stop();
        h.removeCallbacksAndMessages(null);
        destroyRecognizer();
        removeWindows();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void removeWindows() {
        if (wm == null) return;
        if (avatar != null) { try { wm.removeView(avatar); } catch (Exception ignored) {} }
        if (bubble != null) { try { wm.removeView(bubble); } catch (Exception ignored) {} }
        if (player != null) { player.close(); player = null; }
        avatar = null; bubble = null;
    }

    private void toggleHidden() {
        hidden = !hidden;
        avatar.setVisibility(hidden ? View.GONE : View.VISIBLE);
        bubble.setVisibility(View.GONE);
        if (hidden) stopListening(); else listenSoon(400);
    }

    /** Drag is the only touch interaction. She keeps standing on the bottom edge unless "stand on edge" is off. */
    private void attachDrag() {
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        avatar.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy, lx, ly; long lt; int ox, oy; boolean moved; String before;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; moved = false;
                        lx = sx; ly = sy; lt = e.getEventTime();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - sx, dy = e.getRawY() - sy;
                        if (!moved && Math.hypot(dx, dy) > slop) { moved = true; before = avatar.expression(); avatar.setExpression("surprised"); }
                        long dtm = Math.max(1, e.getEventTime() - lt);
                        avatar.onDragVelocity((e.getRawX() - lx) * 1000f / dtm, (e.getRawY() - ly) * 1000f / dtm);
                        lx = e.getRawX(); ly = e.getRawY(); lt = e.getEventTime();
                        if (moved) {
                            lp.x = clampX(ox + (int) dx);
                            lp.y = Math.max(edgeY(), oy - (int) dy); // gravity is BOTTOM, so y grows upward
                            wm.updateViewLayout(avatar, lp);
                            placeBubble();
                        }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        if (moved) {
                            if (prefs().getBoolean("stand_on_edge", true) && lp.y != edgeY()) dropToEdge();
                            prefs().edit().putInt("overlay_px", lp.x).putInt("overlay_py", lp.y).apply();
                            h.postDelayed(() -> { if (avatar != null) avatar.setExpression(before != null ? before : brain.emotion.expression()); }, 500);
                        }
                        return true;
                }
                return false;
            }
        });
    }

    /** Lands back on the bottom edge with a little bounce. */
    private void dropToEdge() {
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(lp.y, edgeY());
        va.setDuration(Math.min(600, 200 + lp.y / 4));
        va.setInterpolator(new android.view.animation.BounceInterpolator());
        va.addUpdateListener(a -> {
            if (avatar == null) return;
            lp.y = (int) a.getAnimatedValue();
            try { wm.updateViewLayout(avatar, lp); } catch (Exception ignored) {}
            placeBubble();
        });
        va.start();
    }

    // ------------------------------------------------------------------ voice loop
    private void onVoice(boolean s) {
        speaking = s;
        if (player != null && player.isShowing()) player.duck(s);
        if (!s) { h.removeCallbacks(armBargeIn); bargeIn.stop(); }
        if (avatar != null) avatar.setTalking(s);
        if (s) stopListening();
        else listenSoon(450);
    }

    /**
     * Interrupt-to-listen is armed only after her sound has really started (and a short moment later), so the
     * mic learns how loud her own voice is in the room. Before, it armed while her voice was still loading,
     * learned "silence", then heard her own first word as you talking and cut her off: no sound at all.
     */
    private final Runnable armBargeIn = () -> { if (speaking && canBargeIn()) bargeIn.start(this::interrupted); };

    private void onAudioStarted() {
        h.removeCallbacks(armBargeIn);
        h.postDelayed(armBargeIn, 350);
    }

    /** Talk over her and she stops mid-sentence to listen, like a real conversation. */
    private boolean canBargeIn() {
        // her own voice also counts as "music active", so use the value sampled before she started talking
        boolean mediaOn = (player != null && player.isPlaying()) || externalMedia;
        return prefs().getBoolean("barge_in", true) && hasMic() && !micMuted && !hidden && !leaving && handsFree() && !mediaOn;
    }

    // v1.7: a bare "hey" / "Awaken?" is held for a moment so the real question that follows isn't lost
    private String pendingCallOut = null;
    private String lastPartial = "";
    private final Runnable answerCallOut = () -> {
        String c = pendingCallOut;
        pendingCallOut = null;
        if (c != null && !speaking && !thinking) ask(c);
    };

    /** Handle one thing the user said (final result, or the last partial when the recogniser gave up). */
    private void heard(String heard) {
        lastPartial = "";
        if (heard == null || heard.trim().isEmpty() || !addressed(heard)) { listenSoon(200); return; }
        lastHeard = System.currentTimeMillis();
        heard = heard.trim();
        if (ai.awaken.waken.brain.Conversation.isCallOut(heard)) {
            if (pendingCallOut == null) {
                // just "hey": look up, wait for the rest instead of talking over it
                pendingCallOut = heard;
                if (avatar != null) avatar.setExpression("surprised");
                showBubble("Hm?");
                h.removeCallbacks(answerCallOut);
                h.postDelayed(answerCallOut, 3500);
                listenSoon(60);
                return;
            }
            // said "hey" twice: answer now
            h.removeCallbacks(answerCallOut);
            pendingCallOut = null;
            ask(heard);
            return;
        }
        h.removeCallbacks(answerCallOut);
        pendingCallOut = null;
        ask(stripWakeWord(heard));
    }

    private void interrupted() {
        if (!speaking || avatar == null) return;
        voice.stop();
        speaking = false;
        avatar.setTalking(false);
        if (player != null && player.isShowing()) player.duck(false);
        avatar.setExpression("surprised");
        // just stop and listen - no "go ahead / I'm listening" lines that loop and hide what you said
        showBubble("Mm?");
        h.postDelayed(() -> { if (avatar != null) avatar.setExpression(brain.emotion.expression()); }, 900);
        listenSoon(80);
    }

    private void listenSoon(long ms) {
        h.removeCallbacks(restartListen);
        h.postDelayed(restartListen, ms);
    }

    private boolean handsFree() { return prefs().getBoolean("hands_free", true); }

    private void listen() {
        if (avatar == null || leaving || hidden || micMuted || speaking || thinking || !handsFree()) return;
        if (!hasMic()) {
            if (failStreak++ == 0) say("Um... I can't hear you. Open Waken once and allow the microphone, okay?", "sad", true);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            if (failStreak++ == 0) say("Your phone doesn't have speech recognition... install Google app or Speech Services and I'll hear you.", "sad", true);
            return;
        }
        if (recognizer == null) {
            recognizer = SpeechRecognizer.createSpeechRecognizer(this);
            recognizer.setRecognitionListener(new RecognitionListener() {
                @Override public void onReadyForSpeech(Bundle b) { listeningNow = true; if (avatar != null) avatar.setListening(true); }
                @Override public void onBeginningOfSpeech() {}
                @Override public void onRmsChanged(float v) {}
                @Override public void onBufferReceived(byte[] b) {}
                @Override public void onEndOfSpeech() { if (avatar != null) avatar.setListening(false); }
                @Override public void onError(int e) {
                    listeningNow = false;
                    if (avatar != null) avatar.setListening(false);
                    if (e == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) return;
                    if (e == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || e == SpeechRecognizer.ERROR_CLIENT) {
                        destroyRecognizer(); listenSoon(1200); return;
                    }
                    if (e == SpeechRecognizer.ERROR_NETWORK || e == SpeechRecognizer.ERROR_NETWORK_TIMEOUT || e == SpeechRecognizer.ERROR_SERVER) {
                        failStreak++; listenSoon(Math.min(30000, 2000L * failStreak)); return;
                    }
                    // the recogniser timed out but already caught some words: use them instead of dropping them
                    if ((e == SpeechRecognizer.ERROR_NO_MATCH || e == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) && !lastPartial.isEmpty()) {
                        heard(lastPartial); return;
                    }
                    if (pendingCallOut != null) { listenSoon(60); return; }
                    listenSoon(250); // no match / silence: keep listening
                }
                @Override public void onResults(Bundle b) {
                    listeningNow = false;
                    failStreak = 0;
                    if (avatar != null) avatar.setListening(false);
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    String got = r != null && !r.isEmpty() ? r.get(0).trim() : "";
                    heard(got.isEmpty() ? lastPartial : got);
                }
                @Override public void onPartialResults(Bundle b) {
                    ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                    if (r != null && !r.isEmpty() && !r.get(0).trim().isEmpty()) {
                        lastPartial = r.get(0).trim();
                        if (pendingCallOut != null) h.removeCallbacks(answerCallOut); // they're still talking
                    }
                }
                @Override public void onEvent(int t, Bundle b) {}
            });
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        lastPartial = "";
        String lang = prefs().getString("listen_lang", "");
        if (lang != null && !lang.isEmpty()) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1500L);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 1200L);
        silenceBeep();
        try { recognizer.startListening(i); } catch (Exception e) { destroyRecognizer(); listenSoon(1500); }
    }

    /** The recogniser beeps every time it restarts; mute media for a moment when nothing else is playing. */
    private void silenceBeep() {
        // off by default since v1.6: muting media could silence her own voice (she speaks on the media stream)
        if (!prefs().getBoolean("silence_beep_v2", false) || audio == null || audio.isMusicActive() || speaking || voice.isBusy()) return;
        try {
            audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_MUTE, 0);
            h.postDelayed(() -> { try { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_UNMUTE, 0); } catch (Exception ignored) {} }, 600);
        } catch (Exception ignored) {}
    }

    private boolean addressed(String heard) {
        // While music or a video is playing she only reacts to her name, so song lyrics don't trigger her.
        boolean mediaOn = (player != null && player.isPlaying()) || (audio != null && audio.isMusicActive());
        if (!prefs().getBoolean("wake_word", false) && !mediaOn) return true;
        String l = heard.toLowerCase(Locale.ROOT);
        return l.contains("awaken") || l.contains("a wake in") || l.contains("awake in") || l.contains("waken");
    }

    private static String stripWakeWord(String s) {
        String t = s.replaceFirst("(?i)^\\s*(hey|hi|okay|ok)?\\s*(awaken|a wake in|awake in|waken)[,!.]?\\s*", "").trim();
        return t.isEmpty() ? s : t;
    }

    private void stopListening() {
        h.removeCallbacks(restartListen);
        if (recognizer != null && listeningNow) { try { recognizer.cancel(); } catch (Exception ignored) {} }
        listeningNow = false;
        if (avatar != null) avatar.setListening(false);
    }

    private void destroyRecognizer() {
        if (recognizer != null) { try { recognizer.destroy(); } catch (Exception ignored) {} }
        recognizer = null;
        listeningNow = false;
    }

    // ------------------------------------------------------------------ talking
    private void ask(String t) {
        if (avatar == null) return;
        thinking = true;
        stopListening();
        avatar.setExpression("thinking");
        showBubble("“" + t + "”");
        brain.ask(t, r -> {
            thinking = false;
            say(r.text, r.expression, true);
            if (r.action != null) h.postDelayed(() -> runAction(r.action), r.action.startsWith("control") ? 0 : 1800);
        });
    }

    // ------------------------------------------------------------------ music & videos
    private void runAction(String action) {
        String[] a = action.split("\t", 3);
        String pc = prefs().getString("companion_url", "").trim();
        if (prefs().getBoolean("play_on_pc", false) && !pc.isEmpty() && (a[0].equals("spotify") || a[0].equals("youtube")
                || (a[0].equals("control") && !a[1].matches("bigger|smaller|close")))) {
            final String path = a[0].equals("spotify") ? "/media/spotify/play" : a[0].equals("youtube") ? "/media/youtube/play" : "/media/control";
            final String body = a[0].equals("control") ? "{\"verb\":" + org.json.JSONObject.quote(a[1]) + "}"
                    : "{\"q\":" + org.json.JSONObject.quote(a[0].equals("youtube") && a.length > 2 ? a[2] : a[1]) + "}";
            new Thread(() -> {
                try { ai.awaken.waken.tools.Http.post(pc.replaceAll("/+$", "") + path, null, body, 30000); }
                catch (Exception e) { h.post(() -> say("Hmm, your PC isn't answering... is the companion server running?", "sad", true)); }
            }).start();
            return;
        }
        switch (a[0]) {
            case "spotify":
                if (!MediaCommands.playOnSpotify(this, a[1])) {
                    MediaCommands.openUrl(this, "https://open.spotify.com/search/" + android.net.Uri.encode(a[1]), null);
                }
                break;
            case "youtube":
                if (player == null) player = new FloatingPlayer(this, wm, new FloatingPlayer.Listener() {
                    @Override public void onEnded() {
                        if (avatar != null && !speaking && !thinking) say(pickEnd(), "happy", true);
                    }
                    @Override public void onClosed() { listenSoon(400); }
                });
                try { player.play(a[1], a.length > 2 ? a[2] : "YouTube", prefs().getBoolean("yt_desktop", false)); }
                catch (Exception e) { MediaCommands.openUrl(this, "https://www.youtube.com/watch?v=" + a[1], "com.google.android.youtube"); }
                break;
            case "control":
                boolean video = player != null && player.isShowing();
                switch (a[1]) {
                    case "close": if (video) player.close(); else MediaCommands.mediaKey(this, "pause"); break;
                    case "pause": if (video) player.pause(); else MediaCommands.mediaKey(this, "pause"); break;
                    case "resume": if (video) player.resume(); else MediaCommands.mediaKey(this, "resume"); break;
                    case "bigger": if (video) player.bigger(); break;
                    case "smaller": if (video) player.smaller(); break;
                    default: if (!video) MediaCommands.mediaKey(this, a[1]); break;
                }
                break;
        }
    }

    private String pickEnd() {
        String[] s = {"That was nice... want me to play something else?", "Aww, it ended. Another one?", "Hehe, I liked that. What next?"};
        return s[(int) (Math.random() * s.length)];
    }

    private void say(String text, String expr, boolean speak) {
        if (avatar == null) return;
        if (!speaking) externalMedia = audio != null && audio.isMusicActive();
        if (expr != null) avatar.setExpression(expr);
        showBubble(text);
        boolean spoke = speak && voice.speak(text);
        if (!spoke) {
            // no sound: keep her lips still (a mouth moving with no voice looks wrong); just let you read it
            avatar.setTalking(false);
            listenSoon(Math.min(6000, 500 + text.length() * 45L));
        }
    }

    private void showBubble(String text) {
        if (bubble == null) return;
        h.removeCallbacks(hideBubble);
        bubble.setText(text);
        bubble.setTypeface(text.contains(" Su  Mo  Tu") || text.startsWith("Times table") ? android.graphics.Typeface.MONOSPACE : android.graphics.Typeface.DEFAULT);
        if (hidden) return;
        bubble.setVisibility(View.VISIBLE);
        bubble.setAlpha(0f);
        bubble.animate().alpha(1f).setDuration(200).start();
        placeBubble();
        h.postDelayed(hideBubble, Math.min(20000, 4000 + text.length() * 60L));
    }

    @Override public void onDestroy() {
        running = false;
        bargeIn.stop();
        h.removeCallbacksAndMessages(null);
        destroyRecognizer();
        removeWindows();
        if (voice != null) voice.releaseIfLowMemory();
        super.onDestroy();
    }
}
