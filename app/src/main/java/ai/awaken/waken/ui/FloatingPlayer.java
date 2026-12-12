package ai.awaken.waken.ui;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * A floating, draggable YouTube window that stays on top of every app (multitasking / picture-in-picture style),
 * so Awaken can play videos while you keep using your phone. Optional "desktop YouTube" mode loads the full
 * desktop site inside the window.
 */
public class FloatingPlayer {
    public interface Listener { void onEnded(); void onClosed(); }

    private static final String DESKTOP_UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Safari/537.36";

    private final Context ctx;
    private final WindowManager wm;
    private final Listener listener;
    private final Handler h = new Handler(Looper.getMainLooper());
    private LinearLayout root;
    private WebView web;
    private TextView title;
    private WindowManager.LayoutParams lp;
    private int sizeLevel = 1; // 0 small, 1 medium, 2 large
    private boolean desktop;
    private String videoId;
    private boolean playing;

    public FloatingPlayer(Context ctx, WindowManager wm, Listener l) {
        this.ctx = ctx; this.wm = wm; this.listener = l;
    }

    private int dp(float v) { return Math.round(v * ctx.getResources().getDisplayMetrics().density); }

    public boolean isShowing() { return root != null; }
    public boolean isPlaying() { return root != null && playing; }

    @SuppressLint("SetJavaScriptEnabled")
    public void play(String id, String videoTitle, boolean desktopMode) {
        videoId = id;
        desktop = desktopMode;
        if (root == null) build();
        title.setText(videoTitle == null ? "YouTube" : videoTitle);
        WebSettings s = web.getSettings();
        s.setUserAgentString(desktop ? DESKTOP_UA : null);
        s.setUseWideViewPort(desktop);
        s.setLoadWithOverviewMode(desktop);
        if (desktop) {
            web.loadUrl("https://www.youtube.com/watch?v=" + id);
        } else {
            web.loadDataWithBaseURL("https://jebetrexxmc.github.io/Awaken/", embedHtml(id), "text/html", "utf-8", null);
        }
        playing = true;
        applySize();
    }

    private String embedHtml(String id) {
        return "<!doctype html><html><head><meta name=viewport content='width=device-width,initial-scale=1'>"
                + "<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{width:100%;height:100%}</style></head><body>"
                + "<div id=p></div><script src='https://www.youtube.com/iframe_api'></script><script>"
                + "var player;function onYouTubeIframeAPIReady(){player=new YT.Player('p',{width:'100%',height:'100%',videoId:'" + id + "',"
                + "playerVars:{autoplay:1,playsinline:1,rel:0,modestbranding:1,fs:0},"
                + "events:{onReady:function(e){e.target.playVideo()},"
                + "onError:function(e){location.href='https://m.youtube.com/watch?v=" + id + "'},"
                + "onStateChange:function(e){if(e.data==0&&window.Awk)Awk.ended();if(window.Awk)Awk.state(e.data)}}})}"
                + "window.awk={pause:function(){player&&player.pauseVideo()},play:function(){player&&player.playVideo()},"
                + "vol:function(v){player&&player.setVolume(v)}};</script></body></html>";
    }

    @SuppressLint({"SetJavaScriptEnabled", "ClickableViewAccessibility", "AddJavascriptInterface"})
    private void build() {
        root = new LinearLayout(ctx);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xF0101626); bg.setCornerRadius(dp(14)); bg.setStroke(dp(1), 0xFF3B82F6);
        root.setBackground(bg);
        root.setPadding(dp(4), dp(2), dp(4), dp(4));
        root.setClipToOutline(true);

        LinearLayout bar = new LinearLayout(ctx);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        title = new TextView(ctx);
        title.setTextColor(Color.WHITE); title.setTextSize(12); title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END); title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(8), 0, dp(4), 0);
        bar.addView(title, new LinearLayout.LayoutParams(0, dp(34), 1f));
        title.setGravity(Gravity.CENTER_VERTICAL);
        bar.addView(button("\u2212", v -> { sizeLevel = Math.max(0, sizeLevel - 1); applySize(); }));
        bar.addView(button("\u25A1", v -> { sizeLevel = Math.min(2, sizeLevel + 1); applySize(); }));
        bar.addView(button(desktopLabel(), v -> { if (videoId != null) play(videoId, title.getText().toString(), !desktop); ((TextView) v).setText(desktopLabel()); }));
        bar.addView(button("\u2197", v -> {
            ai.awaken.waken.tools.MediaCommands.openUrl(ctx, "https://www.youtube.com/watch?v=" + videoId, "com.google.android.youtube");
            close();
        }));
        bar.addView(button("\u2715", v -> close()));
        root.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(34)));

        web = new WebView(ctx);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        web.setBackgroundColor(Color.BLACK);
        web.setWebChromeClient(new WebChromeClient());
        web.setWebViewClient(new WebViewClient());
        web.addJavascriptInterface(new Object() {
            @JavascriptInterface public void ended() { h.post(() -> { playing = false; if (listener != null) listener.onEnded(); }); }
            @JavascriptInterface public void state(int st) { h.post(() -> playing = st == 1 || st == 3 || st == -1); }
        }, "Awk");
        FrameLayout frame = new FrameLayout(ctx);
        frame.addView(web, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        int type = Build.VERSION.SDK_INT >= 26 ? WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY : WindowManager.LayoutParams.TYPE_PHONE;
        lp = new WindowManager.LayoutParams(dp(300), dp(200), type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(10);
        lp.y = dp(72);
        attachDrag(bar);
        attachDrag(title);
        wm.addView(root, lp);
    }

    private String desktopLabel() { return desktop ? "M" : "PC"; }

    private TextView button(String t, View.OnClickListener l) {
        TextView b = new TextView(ctx);
        b.setText(t); b.setTextColor(0xFFE2E8F0); b.setTextSize(15); b.setGravity(Gravity.CENTER);
        b.setOnClickListener(l);
        b.setLayoutParams(new LinearLayout.LayoutParams(dp(36), dp(34)));
        return b;
    }

    private void applySize() {
        if (root == null) return;
        DisplayMetrics dm = ctx.getResources().getDisplayMetrics();
        boolean landscape = dm.widthPixels > dm.heightPixels;
        float frac = sizeLevel == 0 ? 0.55f : sizeLevel == 1 ? 0.82f : 1f;
        int w = (int) ((landscape ? dm.widthPixels * 0.6f : dm.widthPixels) * frac) - (sizeLevel == 2 ? 0 : dp(8));
        float aspect = desktop ? 0.75f : 0.5625f;
        int hgt = (int) (w * aspect) + dp(40);
        if (sizeLevel == 2 && !landscape && desktop) hgt = (int) (dm.heightPixels * 0.6f);
        lp.width = w;
        lp.height = hgt;
        lp.x = Math.max(0, Math.min(lp.x, dm.widthPixels - w));
        try { wm.updateViewLayout(root, lp); } catch (Exception ignored) {}
    }

    public void bigger() { sizeLevel = Math.min(2, sizeLevel + 1); applySize(); }
    public void smaller() { sizeLevel = Math.max(0, sizeLevel - 1); applySize(); }

    private void js(String code) { if (web != null) web.evaluateJavascript(code, null); }

    public void pause() {
        playing = false;
        js("(window.awk?awk.pause():(document.querySelector('video')||{pause:function(){}}).pause())");
    }

    public void resume() {
        playing = true;
        js("(window.awk?awk.play():(document.querySelector('video')||{play:function(){}}).play())");
    }

    /** Lower the video while Awaken talks, like a real person turning the volume down. */
    public void duck(boolean on) {
        js("(function(){var v=" + (on ? 25 : 100) + ";if(window.awk)awk.vol(v);var e=document.querySelector('video');if(e)e.volume=v/100;})()");
    }

    @SuppressLint("ClickableViewAccessibility")
    private void attachDrag(View handle) {
        handle.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN: sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; moved = false; return true;
                    case MotionEvent.ACTION_MOVE:
                        int dx = (int) (e.getRawX() - sx), dy = (int) (e.getRawY() - sy);
                        if (Math.abs(dx) + Math.abs(dy) > dp(4)) moved = true;
                        lp.x = ox + dx; lp.y = Math.max(0, oy + dy);
                        try { wm.updateViewLayout(root, lp); } catch (Exception ignored) {}
                        return true;
                    case MotionEvent.ACTION_UP:
                        if (!moved) v.performClick();
                        return true;
                }
                return false;
            }
        });
    }

    public void close() {
        if (root == null) return;
        playing = false;
        try { web.loadUrl("about:blank"); web.destroy(); } catch (Exception ignored) {}
        try { wm.removeView(root); } catch (Exception ignored) {}
        root = null; web = null;
        if (listener != null) listener.onClosed();
    }
}
