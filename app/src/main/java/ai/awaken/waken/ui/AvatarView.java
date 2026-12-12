package ai.awaken.waken.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.Random;

/**
 * Awaken's VTuber body, drawn like a lightweight Live2D rig:
 * base expression sprite + eye (blink) and mouth (talk) patches composited at runtime,
 * breathing and a gentle body sway pivoting at her feet (bottom edge), random blinking,
 * lip-sync while her voice is speaking and a soft cross-fade between expressions.
 */
public class AvatarView extends View {
    public static final String[] EXPRESSIONS = {"neutral", "happy", "sad", "surprised", "thinking", "sleepy", "angry", "gaming", "shy"};
    private static final int SRC_W = 1024, SRC_H = 1536;

    private static LruCache<String, Bitmap> cache;
    private static JSONObject patches;

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();
    private String expr = "neutral", prevExpr = null;
    private long fadeStart = 0;
    private boolean blinking = false, mouthOpen = false, talking = false, listening = false;
    private int sample = 1;
    private final long born = SystemClock.uptimeMillis();

    public AvatarView(Context c) {
        super(c);
        if (cache == null) cache = new LruCache<String, Bitmap>(48 * 1024 * 1024) {
            @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
        };
        if (patches == null) {
            try (InputStream in = c.getAssets().open("art/sprites.json")) {
                byte[] buf = new byte[in.available()];
                int n = in.read(buf);
                patches = new JSONObject(new String(buf, 0, n, "UTF-8")).getJSONObject("patches");
            } catch (Exception e) { patches = new JSONObject(); }
        }
        scheduleBlink();
        postInvalidateOnAnimation();
    }

    /** Height of the figure on screen; width follows the 2:3 sprite ratio. */
    public void setFigureHeight(int px) {
        sample = 1;
        while (SRC_H / (sample * 2) >= px) sample *= 2;
        requestLayout();
    }

    @Override protected void onMeasure(int wms, int hms) {
        int hpx = MeasureSpec.getSize(hms);
        setMeasuredDimension(hpx * SRC_W / SRC_H, hpx);
    }

    public String expression() { return expr; }

    public void setExpression(String e) {
        if (e == null) return;
        boolean ok = false;
        for (String x : EXPRESSIONS) if (x.equals(e)) { ok = true; break; }
        if (!ok || e.equals(expr)) return;
        prevExpr = expr;
        expr = e;
        fadeStart = SystemClock.uptimeMillis();
        invalidate();
    }

    public void setTalking(boolean t) {
        if (talking == t) return;
        talking = t;
        if (t) flap(); else { mouthOpen = false; invalidate(); }
    }

    /** Called on each spoken word so her mouth follows the voice. */
    public void onWord() { if (talking) { mouthOpen = true; invalidate(); } }

    public void setListening(boolean l) { listening = l; invalidate(); }

    private void flap() {
        if (!talking) return;
        mouthOpen = !mouthOpen || rnd.nextInt(5) == 0;
        invalidate();
        h.postDelayed(this::flap, mouthOpen ? 90 + rnd.nextInt(90) : 60 + rnd.nextInt(80));
    }

    private void scheduleBlink() {
        h.postDelayed(() -> {
            blinking = true; invalidate();
            h.postDelayed(() -> {
                blinking = false; invalidate();
                if (rnd.nextInt(5) == 0) h.postDelayed(() -> { blinking = true; invalidate(); h.postDelayed(() -> { blinking = false; invalidate(); }, 110); }, 180);
                scheduleBlink();
            }, 120);
        }, 2200 + rnd.nextInt(3800));
    }

    private Bitmap load(String name) {
        String key = name + "@" + sample;
        Bitmap b = cache.get(key);
        if (b != null) return b;
        try (InputStream in = getContext().getAssets().open("art/awaken_" + name + ".png")) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inSampleSize = sample;
            b = BitmapFactory.decodeStream(in, null, o);
            if (b != null) cache.put(key, b);
        } catch (Exception ignored) {}
        return b;
    }

    private void drawFrame(Canvas c, String e, int alpha) {
        Bitmap base = load(e);
        if (base == null) return;
        float s = getHeight() / (float) SRC_H;
        paint.setAlpha(alpha);
        c.drawBitmap(base, null, new RectF(0, 0, getWidth(), getHeight()), paint);
        String layer = mouthOpen && talking ? "talk" : null;
        if (layer != null) drawPatch(c, e + "_talk", s);
        if (blinking && !e.equals("sleepy")) drawPatch(c, e + "_blink", s);
        paint.setAlpha(255);
    }

    private void drawPatch(Canvas c, String name, float s) {
        Bitmap p = load(name);
        org.json.JSONArray xy = patches.optJSONArray(name);
        if (p == null || xy == null) return;
        float x = xy.optInt(0) * s, y = xy.optInt(1) * s;
        c.drawBitmap(p, null, new RectF(x, y, x + p.getWidth() * sample * s, y + p.getHeight() * sample * s), paint);
    }

    @Override protected void onDraw(Canvas c) {
        long t = SystemClock.uptimeMillis() - born;
        // breathing + sway, pivot at her feet (bottom centre) so she stays standing on the edge
        float breathe = (float) Math.sin(t / 1900.0 * Math.PI) * 0.010f;
        float sway = (float) Math.sin(t / 3700.0 * Math.PI) * (talking ? 1.1f : 0.6f);
        float px = getWidth() / 2f, py = getHeight();
        c.save();
        c.rotate(sway, px, py);
        c.scale(1f - breathe * 0.3f, 1f + breathe, px, py);
        long since = SystemClock.uptimeMillis() - fadeStart;
        if (prevExpr != null && since < 220) {
            drawFrame(c, prevExpr, 255);
            drawFrame(c, expr, (int) (255 * since / 220f));
        } else {
            prevExpr = null;
            drawFrame(c, expr, 255);
        }
        c.restore();
        if (listening && !talking) {
            // tiny sky-blue "I'm listening" glow on her headset
            paint.setColor(0x6638BDF8);
            float r = getWidth() * 0.035f * (1f + 0.25f * (float) Math.sin(t / 300.0));
            c.drawCircle(getWidth() * 0.30f, getHeight() * 0.205f, r, paint);
            c.drawCircle(getWidth() * 0.70f, getHeight() * 0.205f, r, paint);
        }
        postInvalidateDelayed(33); // ~30 fps keeps the battery happy
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        h.removeCallbacksAndMessages(null);
    }
}
