package ai.awaken.waken;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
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
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;

import ai.awaken.waken.brain.Brain;
import ai.awaken.waken.ui.Avatar;
import ai.awaken.waken.voice.Voice;

/**
 * Awaken as a 2D VTuber overlay that stays on top of every app.
 * Tap her to talk, drag her anywhere, long-press to open Waken, stop her from the notification.
 */
public class OverlayService extends Service {
    public static final String ACTION_STOP = "ai.awaken.waken.STOP";
    public static final String ACTION_TOGGLE = "ai.awaken.waken.TOGGLE";
    public static final String ACTION_SAY = "ai.awaken.waken.SAY";
    public static final String ACTION_ASK = "ai.awaken.waken.ASK";
    private static final String CHANNEL = "awaken_overlay";
    public static volatile boolean running = false;

    private WindowManager wm;
    private WindowManager.LayoutParams lp;
    private LinearLayout root, panel;
    private TextView bubble;
    private ImageView avatar;
    private EditText input;
    private final Handler h = new Handler(Looper.getMainLooper());
    private Brain brain;
    private Voice voice;
    private SpeechRecognizer recognizer;
    private int spriteH;
    private boolean hidden = false, leaving = false;
    private final Runnable hideBubble = () -> bubble.animate().alpha(0f).setDuration(300).withEndAction(() -> bubble.setVisibility(View.GONE)).start();
    private final Runnable idle = new Runnable() {
        @Override public void run() {
            if (prefs().getBoolean("idle_chat", true) && panel.getVisibility() != View.VISIBLE && !hidden) {
                String line = brain.idleLine();
                String expr = line.replaceAll("^\\[(\\w+)].*", "$1");
                say(line.replaceFirst("^\\[\\w+]\\s*", ""), expr, false);
            }
            h.postDelayed(this, (4 + (long) (Math.random() * 5)) * 60_000L);
        }
    };

    private SharedPreferences prefs() { return getSharedPreferences("awaken_settings", MODE_PRIVATE); }
    private int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        brain = Brain.get(this);
        voice = Voice.get(this);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        String action = intent == null ? null : intent.getAction();
        if (ACTION_STOP.equals(action)) { leave(); return START_NOT_STICKY; }
        startInForeground();
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return START_NOT_STICKY; }
        boolean fresh = root == null;
        if (fresh) createOverlay();
        if (ACTION_TOGGLE.equals(action)) toggleHidden();
        else if (!fresh && hidden) toggleHidden(); // "Launch" again brings her back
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
        PendingIntent open = PendingIntent.getActivity(this, 3, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), pf);
        Notification n = new Notification.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_awaken)
                .setContentTitle("Awaken is on your screen")
                .setContentText("Tap her to talk · drag to move · Stop here anytime")
                .setContentIntent(open)
                .setOngoing(true)
                .setColor(0xFFE11D48)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .addAction(new Notification.Action.Builder(null, "Hide / Show", toggle).build())
                .addAction(new Notification.Action.Builder(null, "Open Waken", open).build())
                .build();
        if (Build.VERSION.SDK_INT >= 34) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        else startForeground(7, n);
    }

    private void createOverlay() {
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        spriteH = dp(prefs().getInt("overlay_size", 230));

        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);

        bubble = new TextView(this);
        bubble.setTextColor(Color.parseColor("#0F172A"));
        bubble.setTextSize(13.5f);
        bubble.setMaxWidth(dp(250));
        bubble.setMaxLines(9);
        bubble.setEllipsize(TextUtils.TruncateAt.END);
        bubble.setPadding(dp(12), dp(9), dp(12), dp(9));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#F8FAFC"));
        bg.setCornerRadius(dp(16));
        bg.setStroke(dp(2), Color.parseColor("#38BDF8"));
        bubble.setBackground(bg);
        bubble.setVisibility(View.GONE);
        bubble.setOnClickListener(v -> {
            // tap to expand long answers, tap again to shrink
            boolean expand = bubble.getMaxLines() < 30;
            bubble.setMaxLines(expand ? 40 : 9);
            bubble.setMaxWidth(dp(expand ? 300 : 250));
            h.removeCallbacks(hideBubble);
            h.postDelayed(hideBubble, expand ? 60000 : 8000);
        });
        bubble.setOnLongClickListener(v -> {
            android.content.ClipboardManager cm = (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(android.content.ClipData.newPlainText("Awaken", bubble.getText()));
            android.widget.Toast.makeText(this, "Copied", android.widget.Toast.LENGTH_SHORT).show();
            return true;
        });
        root.addView(bubble, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.HORIZONTAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable pbg = new GradientDrawable();
        pbg.setColor(Color.parseColor("#E60B1026"));
        pbg.setCornerRadius(dp(22));
        pbg.setStroke(dp(1), Color.parseColor("#E11D48"));
        panel.setBackground(pbg);
        panel.setPadding(dp(6), dp(4), dp(6), dp(4));
        input = new EditText(this);
        input.setHint("Talk to Awaken…");
        input.setHintTextColor(Color.parseColor("#94A3B8"));
        input.setTextColor(Color.WHITE);
        input.setTextSize(14);
        input.setSingleLine(true);
        input.setImeOptions(EditorInfo.IME_ACTION_SEND);
        input.setBackground(null);
        input.setOnEditorActionListener((v, id, ev) -> {
            if (id == EditorInfo.IME_ACTION_SEND || (ev != null && ev.getKeyCode() == KeyEvent.KEYCODE_ENTER)) { send(); return true; }
            return false;
        });
        panel.addView(input, new LinearLayout.LayoutParams(dp(170), LinearLayout.LayoutParams.WRAP_CONTENT));
        panel.addView(smallButton("🎤", v -> listen()));
        panel.addView(smallButton("➤", v -> send()));
        panel.addView(smallButton("✕", v -> closePanel()));
        panel.setVisibility(View.GONE);
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(4);
        root.addView(panel, plp);

        avatar = new ImageView(this);
        avatar.setAdjustViewBounds(true);
        avatar.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Avatar.setExpression(avatar, startExpression(), spriteH);
        root.addView(avatar, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, spriteH));

        lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        DisplayMetrics dm = getResources().getDisplayMetrics();
        lp.x = prefs().getInt("overlay_x", dm.widthPixels - dp(170));
        lp.y = prefs().getInt("overlay_y", dm.heightPixels - spriteH - dp(180));
        wm.addView(root, lp);
        attachTouch();
        Avatar.startIdle(avatar);
        runIn();
        voice.setListener(speaking -> h.post(() -> { if (speaking && avatar != null) Avatar.hop(avatar); }));
        h.postDelayed(idle, 3 * 60_000L);
    }

    private String startExpression() {
        int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        return (hr >= 23 || hr < 5) ? "sleepy" : "happy";
    }

    private Button smallButton(String label, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setTextSize(15);
        b.setBackground(null);
        b.setMinWidth(0); b.setMinimumWidth(0); b.setPadding(dp(8), 0, dp(8), 0);
        b.setOnClickListener(l);
        return b;
    }

    /** She runs in from the side of the screen with little hops. */
    private void runIn() {
        DisplayMetrics dm = getResources().getDisplayMetrics();
        final int target = lp.x;
        boolean fromRight = target > dm.widthPixels / 2;
        int start = fromRight ? dm.widthPixels + dp(40) : -dp(260);
        slideX(start, target, 1100, () -> {
            Avatar.hop(avatar);
            say(greeting(brain.userName()), startExpression(), true);
        });
        for (int i = 0; i < 5; i++) h.postDelayed(() -> Avatar.hop(avatar), i * 220L);
    }

    private void slideX(int from, int to, long ms, Runnable end) {
        android.animation.ValueAnimator va = android.animation.ValueAnimator.ofInt(from, to);
        va.setDuration(ms);
        va.addUpdateListener(a -> {
            if (root == null) return;
            lp.x = (int) a.getAnimatedValue();
            try { wm.updateViewLayout(root, lp); } catch (Exception ignored) {}
        });
        va.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { if (end != null) end.run(); }
        });
        va.start();
    }

    private String greeting(String n) {
        String c = n == null ? "" : ", " + n;
        int hr = Calendar.getInstance().get(Calendar.HOUR_OF_DAY);
        if (hr >= 23 || hr < 5) return "*yawn* I'm here" + c + "... tap me if you need anything.";
        if (hr < 12) return "Good morning" + c + "! I'll stay right here. Tap me to talk.";
        if (hr < 18) return "I'm here" + c + "! Tap me anytime.";
        return "Good evening" + c + "! I'll keep you company.";
    }

    /** She waves and runs off the screen, then the service stops. */
    private void leave() {
        if (leaving) return;
        leaving = true;
        voice.stop();
        if (avatar == null || root == null) { shutdown(); return; }
        Avatar.setExpression(avatar, "happy", spriteH);
        showBubble("Bye bye! Call me anytime.");
        DisplayMetrics dm = getResources().getDisplayMetrics();
        boolean right = lp.x > dm.widthPixels / 2;
        h.postDelayed(() -> {
            for (int i = 0; i < 4; i++) h.postDelayed(() -> Avatar.hop(avatar), i * 200L);
            slideX(lp.x, right ? dm.widthPixels + dp(40) : -dp(300), 900, this::shutdown);
        }, 900);
    }

    private void shutdown() {
        running = false;
        h.removeCallbacksAndMessages(null);
        if (root != null && wm != null) { try { wm.removeView(root); } catch (Exception ignored) {} }
        root = null;
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void toggleHidden() {
        hidden = !hidden;
        root.setVisibility(hidden ? View.GONE : View.VISIBLE);
    }

    private void attachTouch() {
        final int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        avatar.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy; boolean moved, longPressed;
            final Runnable longPress = () -> { longPressed = true; openApp(); };
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; moved = false; longPressed = false;
                        h.postDelayed(longPress, 650);
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - sx, dy = e.getRawY() - sy;
                        if (!moved && Math.hypot(dx, dy) > slop) { moved = true; h.removeCallbacks(longPress); Avatar.setExpression(avatar, "surprised", spriteH); }
                        if (moved) { lp.x = ox + (int) dx; lp.y = oy + (int) dy; wm.updateViewLayout(root, lp); }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        h.removeCallbacks(longPress);
                        if (moved) {
                            prefs().edit().putInt("overlay_x", lp.x).putInt("overlay_y", lp.y).apply();
                            Avatar.setExpression(avatar, brain.emotion.expression(), spriteH);
                        } else if (!longPressed) {
                            onTapped();
                        }
                        return true;
                }
                return false;
            }
        });
    }

    private void onTapped() {
        Avatar.hop(avatar);
        if (panel.getVisibility() == View.VISIBLE) { closePanel(); return; }
        panel.setVisibility(View.VISIBLE);
        lp.flags &= ~WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        wm.updateViewLayout(root, lp);
        input.requestFocus();
        h.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        }, 150);
        String[] hellos = {"Yes? I'm listening.", "Hm? What's up?", "Need me?", "Hehe, that tickles. What is it?"};
        say(hellos[(int) (Math.random() * hellos.length)], "happy", false);
    }

    private void closePanel() {
        panel.setVisibility(View.GONE);
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
        lp.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        wm.updateViewLayout(root, lp);
    }

    private void send() {
        String t = input.getText().toString().trim();
        if (t.isEmpty()) return;
        input.setText("");
        ask(t);
    }

    private void ask(String t) {
        Avatar.setExpression(avatar, "thinking", spriteH);
        showBubble("…");
        brain.ask(t, r -> say(r.text, r.expression, true));
    }

    private void listen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            say("I need microphone permission first. Open Waken and tap the mic once.", "sad", true);
            return;
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) { say("Speech recognition isn't available on this phone.", "sad", true); return; }
        if (recognizer == null) recognizer = SpeechRecognizer.createSpeechRecognizer(this);
        recognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle b) { showBubble("🎤 Listening…"); Avatar.setExpression(avatar, "surprised", spriteH); }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float v) {}
            @Override public void onBufferReceived(byte[] b) {}
            @Override public void onEndOfSpeech() {}
            @Override public void onError(int e) { say("Sorry, I didn't catch that.", "sad", false); }
            @Override public void onResults(Bundle b) {
                ArrayList<String> r = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
                if (r != null && !r.isEmpty()) ask(r.get(0));
            }
            @Override public void onPartialResults(Bundle b) {}
            @Override public void onEvent(int t, Bundle b) {}
        });
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        recognizer.startListening(i);
    }

    private void say(String text, String expr, boolean speak) {
        if (root == null) return;
        if (expr != null) Avatar.setExpression(avatar, expr, spriteH);
        showBubble(text);
        Avatar.hop(avatar);
        if (speak) voice.speak(text);
    }

    private void showBubble(String text) {
        h.removeCallbacks(hideBubble);
        bubble.setMaxLines(9);
        bubble.setText(text);
        bubble.setVisibility(View.VISIBLE);
        bubble.setAlpha(0f);
        bubble.animate().alpha(1f).setDuration(200).start();
        h.postDelayed(hideBubble, Math.min(20000, 5000 + text.length() * 45L));
    }

    private void openApp() {
        startActivity(new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP));
    }

    @Override public void onDestroy() {
        running = false;
        h.removeCallbacksAndMessages(null);
        if (recognizer != null) recognizer.destroy();
        if (root != null && wm != null) { try { wm.removeView(root); } catch (Exception ignored) {} }
        super.onDestroy();
    }
}
