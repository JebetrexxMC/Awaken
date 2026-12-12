package ai.awaken.waken;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import ai.awaken.waken.brain.Brain;
import ai.awaken.waken.brain.LocalLlm;
import ai.awaken.waken.ui.Avatar;
import ai.awaken.waken.voice.Voice;

/**
 * Home screen: just Awaken, a Launch button, a Stop button and the settings gear.
 * Talking happens hands-free by voice with the on-screen overlay after launching.
 */
public class MainActivity extends Activity {
    static final int C_BG = 0xFF0B1026, C_CARD = 0xFF141B3D, C_RED = 0xFFE11D48, C_BLUE = 0xFF38BDF8, C_NAVY = 0xFF1E3A8A, C_TEXT = 0xFFF1F5F9, C_MUTED = 0xFF94A3B8;
    private static final int REQ_OVERLAY = 12;

    private Brain brain;
    private Voice voice;
    private ImageView avatar;
    private TextView status;
    private Button launch, stop;
    private int heroH;
    private final Handler h = new Handler(Looper.getMainLooper());
    private String pendingAsk;

    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }
    SharedPreferences prefs() { return getSharedPreferences("awaken_settings", MODE_PRIVATE); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        brain = Brain.get(this);
        voice = Voice.get(this);
        if (getSharedPreferences("awaken_settings", MODE_PRIVATE).getString("voice_preload", "instant").equals("instant"))
            voice.prepare(brain.cacheableLines());
        heroH = (int) (getResources().getDisplayMetrics().heightPixels * 0.62f);
        setContentView(build());
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS, Manifest.permission.RECORD_AUDIO}, 1);
        } else if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2);
        }
        handleShare(getIntent());
    }

    @Override protected void onNewIntent(Intent i) { super.onNewIntent(i); handleShare(i); }

    /** Text or links shared to Waken are passed to her overlay. */
    private void handleShare(Intent i) {
        if (i != null && Intent.ACTION_SEND.equals(i.getAction())) {
            String t = i.getStringExtra(Intent.EXTRA_TEXT);
            if (t != null) {
                pendingAsk = t.startsWith("http") ? "Read and summarize " + t : t;
                launchOverlay();
            }
        }
    }

    @Override protected void onResume() {
        super.onResume();
        refresh();
    }

    @Override protected void onPause() { super.onPause(); h.removeCallbacksAndMessages(null); }

    @Override protected void onUserLeaveHint() {
        super.onUserLeaveHint();
        if (prefs().getBoolean("auto_overlay", true) && Settings.canDrawOverlays(this) && !OverlayService.running) startOverlay(null);
    }

    private View build() {
        FrameLayout root = new FrameLayout(this);
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF1E3A8A, 0xFF3B1240, C_BG}));

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(20), dp(24), dp(20), dp(28));

        avatar = new ImageView(this);
        avatar.setAdjustViewBounds(true);
        avatar.setScaleType(ImageView.ScaleType.FIT_CENTER);
        Avatar.setExpression(avatar, "neutral", heroH);
        Avatar.startIdle(avatar);
        avatar.setOnClickListener(v -> {
            Avatar.hop(avatar);
            String[] r = {"Hehe, hi! Tap Launch and I'll stay on your screen.", "That tickles!", "I'm ready when you are.", "Let's go! Press Launch."};
            String s = r[(int) (Math.random() * r.length)];
            Avatar.setExpression(avatar, "happy", heroH);
            status.setText(s);
            voice.speak(s);
        });
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, 0, 1);
        col.addView(avatar, alp);

        TextView name = new TextView(this);
        name.setText("Awaken");
        name.setTextColor(C_TEXT);
        name.setTextSize(32);
        name.setTypeface(Typeface.DEFAULT_BOLD);
        name.setGravity(Gravity.CENTER);
        col.addView(name);

        status = new TextView(this);
        status.setTextColor(C_MUTED);
        status.setTextSize(13);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(4), 0, dp(16));
        col.addView(status);

        launch = bigButton("▶  Launch", C_RED);
        launch.setOnClickListener(v -> launchOverlay());
        col.addView(launch, btnLp());
        stop = bigButton("■  Stop", C_NAVY);
        stop.setOnClickListener(v -> {
            startService(new Intent(this, OverlayService.class).setAction(OverlayService.ACTION_STOP));
            h.postDelayed(this::refresh, 2200);
            Avatar.setExpression(avatar, "sad", heroH);
        });
        LinearLayout.LayoutParams slp = btnLp();
        slp.topMargin = dp(10);
        col.addView(stop, slp);
        root.addView(col, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        TextView gear = new TextView(this);
        gear.setText("⚙");
        gear.setTextSize(28);
        gear.setTextColor(Color.WHITE);
        gear.setPadding(dp(16), dp(10), dp(16), dp(10));
        gear.setContentDescription("Settings");
        gear.setOnClickListener(v -> startActivity(new Intent(this, SettingsActivity.class)));
        root.addView(gear, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.END));
        return root;
    }

    private LinearLayout.LayoutParams btnLp() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
    }

    private Button bigButton(String text, int color) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(18);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(28));
        b.setBackground(d);
        return b;
    }

    private void refresh() {
        boolean on = OverlayService.running;
        launch.setAlpha(on ? 0.6f : 1f);
        launch.setText(on ? "▶  Launched (tap to bring her back)" : "▶  Launch");
        stop.setEnabled(on);
        stop.setAlpha(on ? 1f : 0.45f);
        String mode = prefs().getString("brain_mode", "auto");
        boolean cloud = !prefs().getString("llm_base", "").isEmpty() && !prefs().getString("llm_model", "").isEmpty();
        String brainTxt;
        if (mode.equals("offline")) brainTxt = "Offline mode";
        else if (cloud && (mode.equals("auto") || mode.equals("cloud"))) brainTxt = "Cloud brain: " + prefs().getString("llm_model", "");
        else if (brain.cloud.chatConfigured() && brain.cloud.onlineEnabled()) brainTxt = "Online brain (24/7 GitHub worker)";
        else if (LocalLlm.installedModel(this) != null) brainTxt = "On-device brain";
        else brainTxt = "Offline brain + web search";
        String wiki = brain.wiki.isUnpacking() ? " · unpacking encyclopedia…" : "";
        status.setText(brainTxt + " · mood: " + brain.emotion.moodLine().split(" \\(")[0] + wiki);
        if (brain.wiki.isUnpacking()) h.postDelayed(this::refresh, 4000);
    }

    private void launchOverlay() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Allow \"Display over other apps\" so Awaken can stand on your screen", Toast.LENGTH_LONG).show();
            startActivityForResult(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())), REQ_OVERLAY);
            return;
        }
        startOverlay(pendingAsk);
        pendingAsk = null;
        moveTaskToBack(true);
    }

    private void startOverlay(String ask) {
        Intent i = new Intent(this, OverlayService.class);
        if (ask != null) i.setAction(OverlayService.ACTION_ASK).putExtra("text", ask);
        startForegroundService(i);
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_OVERLAY && Settings.canDrawOverlays(this)) launchOverlay();
    }
}
