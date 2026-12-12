package ai.awaken.waken.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffXfermode;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;

import org.json.JSONObject;

import java.io.InputStream;
import java.util.Random;

/**
 * Awaken's VTuber body as a real-time deformation rig (Live2D-like), not frame swapping.
 *
 * Every display refresh (60/90/120 Hz, vsync-driven) the sprite is warped through a mesh:
 *  - head: smooth 3D-ish turn (AngleX/AngleY parallax), tilt (AngleZ) and bob around the neck,
 *  - body: breathing (chest + shoulders), weight shift and sway pivoting at her feet,
 *  - hair: spring physics that lags behind head motion, sway and window drags,
 *  - eyes: an eyelid that slides down and back up with eased timing (not an on/off frame),
 *  - mouth: a continuous openness 0..1 driven by her real voice loudness (neural voice WAV envelope)
 *    or a word-timed syllable model (phone voice), smoothed by a critically damped spring.
 * All motion runs on springs with real time steps, so it stays smooth at any frame rate.
 */
public class AvatarView extends View {
    public static final String[] EXPRESSIONS = {"neutral", "happy", "sad", "surprised", "thinking", "sleepy", "angry", "gaming", "shy"};
    public static final int SRC_W = 1086, SRC_H = 1448; // must match art/sprites.json "size"

    /** Where her voice loudness comes from (0..1), or a negative value when unknown. */
    public interface LevelSource { float level(); }

    // ---- rig geometry in source pixels ----
    private static final float CX = 543f, FACE_Y = 405f, NECK_X = 545f, NECK_Y = 600f;
    private static final float MOUTH_X = 554f, MOUTH_Y = 488f;
    private static final Rect FACE = new Rect(385, 315, 735, 545); // composited eyes + mouth region
    private static final int COLS = 22, ROWS = 30;
    private static final float EYE_ANCHOR = 80f; // lower lash line inside the blink patch (source px)

    private static LruCache<String, Bitmap> cache;
    private static JSONObject patches;

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint pPatch = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint pGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random rnd = new Random();

    private String expr = "neutral", prevExpr = null;
    private long fadeStart = 0;
    private boolean talking = false, listening = false;
    private int sample = 1;
    private LevelSource levelSource;
    private int minFrameMs = 0; // 0 = every vsync

    // ---- face composite buffers (one per expression being drawn this frame) ----
    private final Bitmap[] buf = new Bitmap[2];
    private final Canvas[] bufC = new Canvas[2];
    private final String[] bufKey = new String[2];

    // ---- mesh buffers ----
    private final float[] meshBody = new float[(COLS + 1) * (ROWS + 1) * 2];
    private final float[] meshFace = new float[(8 + 1) * (8 + 1) * 2];
    private final float[] pt = new float[2];

    // ---- animation state ----
    private long lastNs = 0, lastFrameMs = 0;
    private double time = 0;
    private final Spring angX = new Spring(7), angY = new Spring(7), angZ = new Spring(6), bodyX = new Spring(4),
            bob = new Spring(9), mouth = new Spring(30), hairX = new Spring(5.5f, 0.35f), hairY = new Spring(6, 0.45f);
    private float lid = 0f;                 // 0 open .. 1 closed
    private double blinkAt = 0, blinkT = -1; // blink timeline (seconds)
    private boolean doubleBlink = false;
    private double noBlinkUntil = 0;
    private double nextLookAt = 0;
    private float lookX = 0, lookY = 0;
    // syllable model for the phone voice
    private double lastWordAt = -10, sylEnd = 0, sylStart = 0;
    private float sylPeak = 0.8f;
    private boolean anyWord = false;
    private float nod = 0;                  // talking nod impulse
    private float dragVX = 0, dragVY = 0;   // window drag velocity (px/s, view space)
    private float jolt = 0;                 // expression-change impulse

    /** Critically damped (or under-damped) spring for smooth, frame-rate independent motion. */
    private static final class Spring {
        float x, v, target; final float w, zeta;
        Spring(float omega) { this(omega, 1f); }
        Spring(float omega, float damping) { w = omega; zeta = damping; }
        void step(float dt) {
            // semi-implicit Euler, sub-stepped for stability on slow frames
            int n = Math.max(1, (int) Math.ceil(dt / 0.008f));
            float h = dt / n;
            for (int i = 0; i < n; i++) {
                float a = w * w * (target - x) - 2f * zeta * w * v;
                v += a * h; x += v * h;
            }
        }
    }

    public AvatarView(Context c) {
        super(c);
        if (cache == null) cache = new LruCache<String, Bitmap>(64 * 1024 * 1024) {
            @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
        };
        if (patches == null) {
            try (InputStream in = c.getAssets().open("art/sprites.json")) {
                byte[] b = new byte[in.available()];
                int n = in.read(b);
                patches = new JSONObject(new String(b, 0, n, "UTF-8")).getJSONObject("patches");
            } catch (Exception e) { patches = new JSONObject(); }
        }
        scheduleBlink(1.5);
    }

    /** Height of the figure on screen; width follows the sprite ratio. */
    public void setFigureHeight(int px) {
        int s = 1;
        while (SRC_H / (s * 2) >= px) s *= 2;
        if (s != sample) { sample = s; for (int i = 0; i < 2; i++) { buf[i] = null; bufKey[i] = null; } }
        requestLayout();
    }

    /** 0 = follow the screen refresh (60/90/120 fps). Otherwise cap, e.g. 60 or 30. */
    public void setMaxFps(int fps) { minFrameMs = fps <= 0 ? 0 : Math.max(1, 1000 / fps - 1); }

    public void setLevelSource(LevelSource s) { levelSource = s; }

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
        if (e.equals("surprised")) { jolt = 1f; noBlinkUntil = time + 1.2; bob.v -= 60f; }
        else if (e.equals("angry")) { angZ.v += 25f; }
        else if (e.equals("happy")) { bob.v -= 35f; }
        else if (e.equals("shy")) { angX.v += 6f; }
        invalidate();
    }

    public void setTalking(boolean t) {
        if (talking == t) return;
        talking = t;
        if (t) { anyWord = false; lastWordAt = time; startSyllable(); }
        invalidate();
    }

    /** Called on each spoken word so her mouth and head follow the voice rhythm. */
    public void onWord() {
        if (!talking) return;
        anyWord = true;
        lastWordAt = time;
        startSyllable();
        if (rnd.nextInt(3) == 0) nod += 0.6f + rnd.nextFloat() * 0.6f;
    }

    public void setListening(boolean l) { listening = l; invalidate(); }

    /** The overlay window is being dragged: hair and body react with inertia. */
    public void onDragVelocity(float vx, float vy) { dragVX = vx; dragVY = vy; }

    // ------------------------------------------------------------------ timeline

    private void scheduleBlink(double inSec) { blinkAt = time + inSec; blinkT = -1; }

    private void startSyllable() {
        sylStart = time;
        sylEnd = time + 0.11 + rnd.nextDouble() * 0.11;
        sylPeak = 0.45f + rnd.nextFloat() * 0.55f;
    }

    private static float smooth(float e0, float e1, float x) {
        float t = Math.max(0f, Math.min(1f, (x - e0) / (e1 - e0)));
        return t * t * (3f - 2f * t);
    }

    private static float bump(float x, float a, float peak, float b) {
        return x < peak ? smooth(a, peak, x) : 1f - smooth(peak, b, x);
    }

    /** Smooth pseudo-noise: sum of incommensurate sines (no repeating loop you can notice). */
    private static float noise(double t, double seed) {
        return (float) (0.55 * Math.sin(t * 0.61 + seed) + 0.30 * Math.sin(t * 1.37 + seed * 2.3) + 0.15 * Math.sin(t * 2.71 + seed * 4.1));
    }

    private void update(float dt) {
        time += dt;
        double t = time;
        boolean sleepy = expr.equals("sleepy");

        // ---- idle head motion + expression pose ----
        float ax = noise(t * 0.55, 1.3) * 0.55f, ay = noise(t * 0.45, 7.1) * 0.35f, az = noise(t * 0.35, 3.7) * 1.6f;
        if (t > nextLookAt) { // little glances, like a person
            nextLookAt = t + 1.8 + rnd.nextDouble() * 3.5;
            lookX = (rnd.nextFloat() - 0.5f) * 0.9f; lookY = (rnd.nextFloat() - 0.5f) * 0.5f;
            if (rnd.nextInt(3) == 0) { lookX = 0; lookY = 0; }
        }
        ax += lookX; ay += lookY;
        switch (expr) {
            case "happy":     az += 2.2f; ay += 0.15f; break;
            case "sad":       ay -= 0.8f; az -= 1.2f; break;
            case "surprised": ay += 0.35f; break;
            case "thinking":  ax -= 0.7f; ay += 0.55f; az -= 3.2f; break;
            case "sleepy":    ay -= 0.6f + 0.5f * (float) Math.max(0, Math.sin(t * 0.9)); az += 2.5f * (float) Math.sin(t * 0.45); break;
            case "angry":     ay -= 0.25f; az -= 0.6f; break;
            case "gaming":    ay -= 0.35f; ax += 0.2f * (float) Math.sin(t * 2.4); break;
            case "shy":       ax += 0.8f; ay -= 0.55f; az += 3.0f + 1.2f * (float) Math.sin(t * 1.3); break;
            default: break;
        }
        if (talking) { ax *= 1.3f; az += 0.9f * (float) Math.sin(t * 1.9); }
        if (listening && !talking) { az += 2.0f; ay += 0.1f; } // tilts her head while listening
        nod *= (float) Math.exp(-dt * 5.0);
        angX.target = ax; angY.target = ay - nod * 0.6f; angZ.target = az;
        angX.step(dt); angY.step(dt); angZ.step(dt);

        // ---- body: weight shift / sway, happy bounce ----
        float bx = noise(t * 0.3, 11.0) * 1.0f + (expr.equals("shy") ? 1.2f * (float) Math.sin(t * 1.3) : 0f);
        bodyX.target = bx - dragVX * 0.0025f;
        bodyX.step(dt);
        float sinceFade = (SystemClock.uptimeMillis() - fadeStart) / 1000f;
        float hop = expr.equals("happy") ? (float) Math.max(0, Math.sin(t * 5.2)) * 4f * (sinceFade < 2.5f ? 1f : 0.25f) : 0f;
        bob.target = -hop - (talking ? 1.2f * (float) Math.abs(Math.sin(t * 6.0)) : 0f);
        bob.step(dt);
        jolt *= (float) Math.exp(-dt * 6.0);

        // ---- hair: lags behind the head and reacts to drags ----
        float headVel = angX.v * 6f + angZ.v * 1.8f;
        hairX.target = -(angX.x * 6f + angZ.x * 2.2f) * 0.6f - dragVX * 0.012f;
        hairX.v -= headVel * dt * 4f;
        hairX.step(dt);
        hairY.target = -dragVY * 0.006f + bob.x * 0.5f;
        hairY.step(dt);
        dragVX *= (float) Math.exp(-dt * 8.0); dragVY *= (float) Math.exp(-dt * 8.0);

        // ---- eyelids: eased close (75 ms) - hold (35 ms) - open (150 ms) ----
        if (blinkT < 0 && t >= blinkAt && !sleepy && t >= noBlinkUntil) blinkT = 0;
        if (blinkT >= 0) {
            blinkT += dt;
            double c = 0.075, hold = 0.035, o = 0.15;
            if (blinkT < c) { float u = (float) (blinkT / c); lid = u * u; }
            else if (blinkT < c + hold) lid = 1f;
            else if (blinkT < c + hold + o) { float u = (float) ((blinkT - c - hold) / o); lid = (1f - u) * (1f - u); }
            else {
                lid = 0f;
                if (!doubleBlink && rnd.nextInt(5) == 0) { doubleBlink = true; scheduleBlink(0.12); }
                else { doubleBlink = false; scheduleBlink(2.2 + rnd.nextDouble() * 4.0 - (talking ? 0.8 : 0)); }
            }
        } else lid = 0f;

        // ---- mouth: real voice loudness when we have it, else word-timed syllables ----
        float target = 0f;
        float lvl = levelSource != null && talking ? levelSource.level() : -1f;
        if (talking) {
            if (lvl >= 0f) target = Math.min(1f, lvl);
            else {
                boolean pause = anyWord && t - lastWordAt > 0.65; // comma / sentence pause
                if (t > sylEnd) startSyllable();
                double span = sylEnd - sylStart;
                float u = (float) ((t - sylStart) / span);
                target = pause ? 0f : sylPeak * (float) Math.sin(Math.PI * Math.min(1f, Math.max(0f, u)));
                if (!pause && u > 0.85f && rnd.nextInt(4) == 0) target *= 0.3f; // consonant closure
            }
        }
        mouth.target = target;
        mouth.step(dt);
        if (mouth.x < 0) { mouth.x = 0; mouth.v = 0; }
        if (mouth.x > 1.1f) { mouth.x = 1.1f; mouth.v = 0; }
    }

    // ------------------------------------------------------------------ deformation

    /** Maps a source pixel (x, y) to view space, applying the whole rig. Result in pt[]. */
    private void deform(float x, float y, float s) {
        float dx = x - CX;
        float adx = Math.abs(dx);
        double t = time;
        float breathe = (float) Math.sin(t * (expr.equals("sleepy") ? 1.7 : 2.4));
        float breAmp = expr.equals("sleepy") ? 1.5f : 1f;

        // breathing: chest expands, shoulders and everything above rise (feet stay planted)
        float chest = bump(y, 620f, 820f, 1080f);
        x += dx * 0.007f * breathe * breAmp * chest;
        y -= breathe * breAmp * 3.2f * smooth(1440f, 650f, y);

        // head weight: whole head; side hair follows the head further down
        float central = 1f - smooth(520f, 650f, y);
        float side = 1f - smooth(520f, 1050f, y);
        float wHead = central + (side - central) * smooth(170f, 300f, adx);

        // AngleX / AngleY parallax: face features move more than the outline -> 3D head turn
        float gx = x - CX, gy = y - FACE_Y;
        float g = (float) Math.exp(-(gx * gx) / (2f * 175f * 175f) - (gy * gy) / (2f * 200f * 200f)) * wHead;
        x += angX.x * 10f * g + angX.x * 3f * wHead;
        y += -angY.x * 7f * g - angY.x * 2f * wHead;

        // AngleZ tilt around the neck + head bob
        if (wHead > 0f) {
            double a = Math.toRadians(angZ.x * wHead);
            float rx = x - NECK_X, ry = y - NECK_Y;
            float cs = (float) Math.cos(a), sn = (float) Math.sin(a);
            x = NECK_X + rx * cs - ry * sn;
            y = NECK_Y + rx * sn + ry * cs;
            y -= jolt * 6f * wHead;
        }

        // hair physics on the long side locks (and a little on sleeves, like they swing)
        float wHair = smooth(210f, 420f, adx) * bump(y, 460f, 1050f, 1400f);
        float depth = smooth(460f, 1250f, y);
        x += hairX.x * wHair * (0.4f + depth * 1.6f) + (float) Math.sin(t * 1.1 + y * 0.008) * 1.4f * wHair * depth;
        y += hairY.x * wHair * depth * 0.6f;

        // body sway / weight shift pivoting at her feet, and the bob
        float hFrac = (SRC_H - y) / SRC_H;
        x += bodyX.x * 4f * hFrac;
        y += bob.x * smooth(1448f, 900f, y);

        pt[0] = x * s; pt[1] = y * s;
    }

    private void buildMesh(float[] out, float l, float tp, float r, float b, int cols, int rows, float s) {
        int k = 0;
        for (int j = 0; j <= rows; j++) {
            float y = tp + (b - tp) * j / rows;
            for (int i = 0; i <= cols; i++) {
                float x = l + (r - l) * i / cols;
                deform(x, y, s);
                out[k++] = pt[0]; out[k++] = pt[1];
            }
        }
    }

    // ------------------------------------------------------------------ drawing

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

    /** Composites eyes (sliding eyelid) and mouth (continuous openness) for one expression. */
    private Bitmap composeFace(int slot, String e, Bitmap base) {
        int w = FACE.width() / sample, h = FACE.height() / sample;
        if (buf[slot] == null || buf[slot].getWidth() != w) {
            buf[slot] = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
            bufC[slot] = new Canvas(buf[slot]);
            bufKey[slot] = null;
        }
        float m = mouth.x, l = lid;
        String key = e + "|" + Math.round(m * 200) + "|" + Math.round(l * 200);
        if (key.equals(bufKey[slot])) return buf[slot];
        bufKey[slot] = key;
        Canvas c = bufC[slot];
        c.drawColor(0, PorterDuff.Mode.CLEAR);
        Rect src = new Rect(FACE.left / sample, FACE.top / sample, FACE.left / sample + w, FACE.top / sample + h);
        c.drawBitmap(base, src, new Rect(0, 0, w, h), null);

        // mouth: open shape grows from the lips' centre, fading in as it opens
        if (m > 0.02f) {
            Bitmap tp = load(e + "_talk");
            org.json.JSONArray xy = patches.optJSONArray(e + "_talk");
            if (tp != null && xy != null) {
                float px = (xy.optInt(0) - FACE.left) / (float) sample, py = (xy.optInt(1) - FACE.top) / (float) sample;
                float pw = tp.getWidth(), ph = tp.getHeight();
                float mx = (MOUTH_X - FACE.left) / sample, my = (MOUTH_Y - FACE.top) / sample;
                float sy = 0.35f + 0.65f * Math.min(1f, m), sx = 0.9f + 0.1f * Math.min(1f, m);
                pPatch.setAlpha((int) (255 * smooth(0.02f, 0.38f, m)));
                RectF dst = new RectF(mx + (px - mx) * sx, my + (py - my) * sy, mx + (px + pw - mx) * sx, my + (py + ph - my) * sy);
                c.drawBitmap(tp, null, dst, pPatch);
            }
        }
        // eyes: like a Live2D eye-open parameter, the open eye squashes toward the lower lash line
        // while the closed-eye art fades in underneath, then takes over at the very end
        if (l > 0.01f && !e.equals("sleepy")) {
            Bitmap bp = load(e + "_blink");
            Bitmap eye = eyeLayer(e, base, bp);
            org.json.JSONArray xy = patches.optJSONArray(e + "_blink");
            if (bp != null && eye != null && xy != null) {
                float px = (xy.optInt(0) - FACE.left) / (float) sample, py = (xy.optInt(1) - FACE.top) / (float) sample;
                pPatch.setAlpha((int) (255 * smooth(0f, 0.12f, l)));
                c.drawBitmap(bp, px, py, pPatch);
                float open = 1f - smooth(0.74f, 0.92f, l);
                if (open > 0.01f) {
                    float sy = 1f - 0.88f * l, an = EYE_ANCHOR / (float) sample;
                    pPatch.setAlpha((int) (255 * open));
                    c.drawBitmap(eye, null, new RectF(px, py + an - an * sy, px + eye.getWidth(), py + an - an * sy + eye.getHeight() * sy), pPatch);
                }
            }
        }
        return buf[slot];
    }

    /** The open eyes cut out of the base sprite (no hair above them), cached per expression. */
    private Bitmap eyeLayer(String e, Bitmap base, Bitmap blinkPatch) {
        String key = e + "_eye@" + sample;
        Bitmap b = cache.get(key);
        if (b != null || blinkPatch == null) return b;
        org.json.JSONArray xy = patches.optJSONArray(e + "_blink");
        if (xy == null) return null;
        int w = blinkPatch.getWidth(), h = blinkPatch.getHeight();
        b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int x0 = xy.optInt(0) / sample, y0 = xy.optInt(1) / sample;
        c.drawBitmap(base, new Rect(x0, y0, x0 + w, y0 + h), new Rect(0, 0, w, h), null);
        Paint in = new Paint(Paint.FILTER_BITMAP_FLAG);
        in.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        c.drawBitmap(blinkPatch, 0, 0, in);
        Paint ramp = new Paint();
        ramp.setShader(new LinearGradient(0, 15f / sample, 0, 35f / sample, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP));
        ramp.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        c.drawRect(0, 0, w, h, ramp);
        cache.put(key, b);
        return b;
    }

    private void drawFrame(Canvas c, int slot, String e, int alpha) {
        Bitmap base = load(e);
        if (base == null) return;
        float s = getHeight() / (float) SRC_H;
        paint.setAlpha(alpha);
        buildMesh(meshBody, 0, 0, SRC_W, SRC_H, COLS, ROWS, s);
        c.drawBitmapMesh(base, COLS, ROWS, meshBody, 0, null, 0, paint);
        Bitmap face = composeFace(slot, e, base);
        buildMesh(meshFace, FACE.left, FACE.top, FACE.left + face.getWidth() * sample, FACE.top + face.getHeight() * sample, 8, 8, s);
        c.drawBitmapMesh(face, 8, 8, meshFace, 0, null, 0, paint);
        paint.setAlpha(255);
    }

    @Override protected void onDraw(Canvas c) {
        long now = System.nanoTime();
        long ms = SystemClock.uptimeMillis();
        if (minFrameMs > 0 && lastFrameMs > 0 && ms - lastFrameMs < minFrameMs) {
            // frame cap: skip this vsync but keep the last pose on screen
            drawPose(c);
            postInvalidateOnAnimation();
            return;
        }
        float dt = lastNs == 0 ? 1f / 60f : Math.min(0.05f, (now - lastNs) / 1e9f);
        lastNs = now; lastFrameMs = ms;
        update(dt);
        drawPose(c);
        postInvalidateOnAnimation(); // next vsync: 60 / 90 / 120 fps depending on the screen
    }

    private void drawPose(Canvas c) {
        long since = SystemClock.uptimeMillis() - fadeStart;
        if (prevExpr != null && since < 280) {
            float u = since / 280f; u = u * u * (3f - 2f * u);
            drawFrame(c, 1, prevExpr, 255);
            drawFrame(c, 0, expr, (int) (255 * u));
        } else {
            prevExpr = null;
            drawFrame(c, 0, expr, 255);
        }
        if (listening && !talking) {
            // sky-blue "I'm listening" glow on her headset, riding along with her head
            float s = getHeight() / (float) SRC_H;
            float r = getWidth() * 0.03f * (1f + 0.25f * (float) Math.sin(time * 4.0));
            pGlow.setColor(0x5538BDF8);
            deform(300f, 385f, s); c.drawCircle(pt[0], pt[1], r, pGlow);
            deform(790f, 385f, s); c.drawCircle(pt[0], pt[1], r, pGlow);
        }
    }

    @Override protected void onDetachedFromWindow() {
        super.onDetachedFromWindow();
        lastNs = 0;
    }
}
