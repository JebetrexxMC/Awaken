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
import android.graphics.Shader;
import android.util.LruCache;
import android.view.Choreographer;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.HashMap;
import java.util.Random;

/**
 * Awaken's VTuber body as a real-time deformation rig (Live2D-like), not frame swapping.
 *
 * Timing: every frame is driven by the display's vsync (Choreographer), so at 120 Hz she
 * really animates 120 times per second, with the exact vsync timestamp as the clock (no jitter).
 *
 * Drawing: everything is GPU meshes (drawBitmapMesh) - body, mouth, eyelids - with no software
 * compositing, no texture uploads and no allocations per frame, so it fits the 8.3 ms budget.
 *
 *  - head: 3D-ish turn (AngleX/AngleY parallax), tilt (AngleZ), nods on stressed syllables,
 *  - body: breathing (chest + shoulders), weight shift and sway pivoting at her feet,
 *  - hair: spring physics lagging behind the head, reacting to window drags,
 *  - eyes: Live2D-style eye-open parameter (eye squashes toward the lash line) + glances,
 *  - mouth: continuous openness from her real voice, interpolated between 10 ms envelope
 *    samples at the audio hardware's own clock, with fast-open / softer-close dynamics.
 */
public class AvatarView extends View implements Choreographer.FrameCallback {
    public static final String[] EXPRESSIONS = {"neutral", "happy", "sad", "surprised", "thinking", "sleepy", "angry", "gaming", "shy"};
    public static final int SRC_W = 1086, SRC_H = 1448; // must match art/sprites.json "size"

    /** Where her voice loudness comes from (0..1), or a negative value when unknown. */
    public interface LevelSource { float level(); }

    // ---- rig geometry in source pixels ----
    private static final float CX = 543f, FACE_Y = 405f, NECK_X = 545f, NECK_Y = 600f;
    private static final float MOUTH_X = 554f, MOUTH_Y = 488f;
    private static final float EYE_ANCHOR = 80f; // lower lash line inside the blink patch (source px)
    private static final int COLS = 26, ROWS = 36;
    private static final int PC = 6, PR = 4; // patch meshes

    private static LruCache<String, Bitmap> cache;
    private static JSONObject patches;
    private static final HashMap<String, int[]> patchXY = new HashMap<>();

    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Paint pGlow = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint pFps = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Random rnd = new Random();

    private String expr = "neutral", prevExpr = null;
    private double fadeStartT = -10;
    private boolean talking = false, listening = false, showFps = false;
    private int sample = 1;
    private LevelSource levelSource;
    private long minFrameNs = 0; // 0 = every vsync
    private boolean attached = false;

    // ---- meshes: body vertex weights are precomputed once (they only depend on the source pixel) ----
    private final float[] meshBody = new float[(COLS + 1) * (ROWS + 1) * 2];
    private final float[][] wBody = new float[(COLS + 1) * (ROWS + 1)][];
    private final float[] meshPatch = new float[(PC + 1) * (PR + 1) * 2];
    private final float[] w = new float[9];
    private final float[] pt = new float[2];

    // ---- per-frame rig values (computed once per frame, used by every vertex) ----
    private float fBreathe, fBreAmp, fAx, fAy, fCos, fSin, fAz, fJolt, fHairX, fHairY, fHairWave, fBodyX, fBob;

    // ---- animation state ----
    private long frameNs = 0, lastNs = 0;
    private double time = 0;
    private final Spring angX = new Spring(7), angY = new Spring(7), angZ = new Spring(6), bodyX = new Spring(4),
            bob = new Spring(9), hairX = new Spring(5.5f, 0.35f), hairY = new Spring(6, 0.45f);
    private float mouthX = 0f, mouthV = 0f; // asymmetric spring
    private float talkBlend = 0f;           // 0 = her painted expression mouth, 1 = the talking mouth rig
    private float lid = 0f;                 // 0 open .. 1 closed
    private double blinkAt = 0, blinkT = -1;
    private boolean doubleBlink = false;
    private double noBlinkUntil = 0, nextLookAt = 0;
    private float lookX = 0, lookY = 0;
    private double lastWordAt = -10, sylEnd = 0, sylStart = 0, lastAccent = 0;
    private float sylPeak = 0.8f, lvlSlow = 0f;
    private boolean anyWord = false;
    private float nod = 0, dragVX = 0, dragVY = 0, jolt = 0;
    // fps meter
    private float fpsEma = 0f;

    /** Critically damped (or under-damped) spring for smooth, frame-rate independent motion. */
    private static final class Spring {
        float x, v, target; final float wn, zeta;
        Spring(float omega) { this(omega, 1f); }
        Spring(float omega, float damping) { wn = omega; zeta = damping; }
        void step(float dt) {
            int n = Math.max(1, (int) Math.ceil(dt / 0.004f));
            float h = dt / n;
            for (int i = 0; i < n; i++) {
                float a = wn * wn * (target - x) - 2f * zeta * wn * v;
                v += a * h; x += v * h;
            }
        }
    }

    public AvatarView(Context c) {
        super(c);
        if (cache == null) cache = new LruCache<String, Bitmap>(72 * 1024 * 1024) {
            @Override protected int sizeOf(String k, Bitmap b) { return b.getByteCount(); }
        };
        if (patches == null) {
            try (InputStream in = c.getAssets().open("art/sprites.json")) {
                java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
                byte[] b = new byte[8192]; int n;
                while ((n = in.read(b)) > 0) bo.write(b, 0, n);
                patches = new JSONObject(bo.toString("UTF-8")).getJSONObject("patches");
            } catch (Exception e) { patches = new JSONObject(); }
            for (java.util.Iterator<String> it = patches.keys(); it.hasNext(); ) {
                String k = it.next();
                JSONArray a = patches.optJSONArray(k);
                if (a != null) patchXY.put(k, new int[]{a.optInt(0), a.optInt(1)});
            }
        }
        pFps.setColor(0xCCFFFFFF);
        pFps.setShadowLayer(4f, 0, 0, 0xFF000000);
        // precompute body mesh weights
        int k = 0;
        for (int j = 0; j <= ROWS; j++) for (int i = 0; i <= COLS; i++) {
            float x = SRC_W * (float) i / COLS, y = SRC_H * (float) j / ROWS;
            float[] ww = new float[11];
            weights(x, y, ww);
            ww[9] = x; ww[10] = y;
            wBody[k++] = ww;
        }
        scheduleBlink(1.5);
    }

    /** Height of the figure on screen; width follows the sprite ratio. */
    public void setFigureHeight(int px) {
        int s = 1;
        while (SRC_H / (s * 2) >= px) s *= 2;
        sample = s;
        requestLayout();
    }

    /** 0 = follow the screen refresh (60/90/120/144 fps). Otherwise cap, e.g. 120, 60 or 30. */
    public void setMaxFps(int fps) { minFrameNs = fps <= 0 ? 0 : (long) (1e9 / fps * 0.9); }

    public void setShowFps(boolean b) { showFps = b; }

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
        fadeStartT = time;
        if (e.equals("surprised")) { jolt = 1f; noBlinkUntil = time + 1.2; bob.v -= 60f; }
        else if (e.equals("angry")) { angZ.v += 25f; }
        else if (e.equals("happy")) { bob.v -= 35f; }
        else if (e.equals("shy")) { angX.v += 6f; }
    }

    public void setTalking(boolean t) {
        if (talking == t) return;
        talking = t;
        if (t) { anyWord = false; lastWordAt = time; startSyllable(); }
    }

    /** Called on each spoken word (phone voice) so her mouth and head follow the rhythm. */
    public void onWord() {
        if (!talking) return;
        anyWord = true;
        lastWordAt = time;
        startSyllable();
        if (rnd.nextInt(3) == 0) nod += 0.6f + rnd.nextFloat() * 0.6f;
    }

    public void setListening(boolean l) { listening = l; }

    /** The overlay window is being dragged: hair and body react with inertia. */
    public void onDragVelocity(float vx, float vy) { dragVX = vx; dragVY = vy; }

    // ------------------------------------------------------------------ vsync loop

    @Override protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        attached = true;
        lastNs = 0;
        Choreographer.getInstance().postFrameCallback(this);
    }

    @Override protected void onDetachedFromWindow() {
        attached = false;
        Choreographer.getInstance().removeFrameCallback(this);
        super.onDetachedFromWindow();
    }

    @Override public void doFrame(long vsyncNs) {
        if (!attached) return;
        Choreographer.getInstance().postFrameCallback(this);
        if (getVisibility() != VISIBLE) { lastNs = 0; return; }
        if (minFrameNs > 0 && lastNs != 0 && vsyncNs - lastNs < minFrameNs) return;
        frameNs = vsyncNs;
        float dt = lastNs == 0 ? 1f / 60f : Math.min(0.05f, (vsyncNs - lastNs) / 1e9f);
        if (lastNs != 0 && dt > 0) fpsEma = fpsEma == 0 ? 1f / dt : fpsEma * 0.95f + 0.05f / dt;
        lastNs = vsyncNs;
        update(dt);
        invalidate();
    }

    // ------------------------------------------------------------------ timeline

    private void scheduleBlink(double inSec) { blinkAt = time + inSec; blinkT = -1; }

    private void startSyllable() {
        sylStart = time;
        sylEnd = time + 0.11 + rnd.nextDouble() * 0.11;
        sylPeak = 0.45f + rnd.nextFloat() * 0.55f;
    }

    private static float smooth(float e0, float e1, float x) {
        float t = (x - e0) / (e1 - e0);
        t = t < 0f ? 0f : (t > 1f ? 1f : t);
        return t * t * (3f - 2f * t);
    }

    private static float bump(float x, float a, float peak, float b) {
        return x < peak ? smooth(a, peak, x) : 1f - smooth(peak, b, x);
    }

    private static float noise(double t, double seed) {
        return (float) (0.55 * Math.sin(t * 0.61 + seed) + 0.30 * Math.sin(t * 1.37 + seed * 2.3) + 0.15 * Math.sin(t * 2.71 + seed * 4.1));
    }

    private void update(float dt) {
        time += dt;
        double t = time;
        boolean sleepy = expr.equals("sleepy");

        // ---- voice level first: it drives the mouth and speech accents ----
        float lvl = levelSource != null && talking ? levelSource.level() : -1f;
        if (lvl >= 0f) {
            // stressed syllable (sharp rise over the recent average) -> small nod / emphasis, like people do
            if (lvl - lvlSlow > 0.32f && t - lastAccent > 0.22) {
                lastAccent = t;
                nod += 0.35f + rnd.nextFloat() * 0.5f;
                angX.v += (rnd.nextFloat() - 0.5f) * 2.4f;
            }
            lvlSlow += (lvl - lvlSlow) * (1f - (float) Math.exp(-dt * 6.0));
        } else lvlSlow *= (float) Math.exp(-dt * 6.0);

        // ---- idle head motion + expression pose ----
        float ax = noise(t * 0.55, 1.3) * 0.55f, ay = noise(t * 0.45, 7.1) * 0.35f, az = noise(t * 0.35, 3.7) * 1.6f;
        if (t > nextLookAt) {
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
        if (talking) { ax *= 1.3f; az += 0.9f * (float) Math.sin(t * 1.9); ay += lvlSlow * 0.25f; }
        if (listening && !talking) { az += 2.0f; ay += 0.1f; }
        nod *= (float) Math.exp(-dt * 5.0);
        angX.target = ax; angY.target = ay - nod * 0.6f; angZ.target = az;
        angX.step(dt); angY.step(dt); angZ.step(dt);

        // ---- body ----
        float bx = noise(t * 0.3, 11.0) + (expr.equals("shy") ? 1.2f * (float) Math.sin(t * 1.3) : 0f);
        bodyX.target = bx - dragVX * 0.0025f;
        bodyX.step(dt);
        float sinceFade = (float) (t - fadeStartT);
        float hop = expr.equals("happy") ? (float) Math.max(0, Math.sin(t * 5.2)) * 4f * (sinceFade < 2.5f ? 1f : 0.25f) : 0f;
        bob.target = -hop - (talking ? 1.6f * lvlSlow : 0f);
        bob.step(dt);
        jolt *= (float) Math.exp(-dt * 6.0);

        // ---- hair ----
        float headVel = angX.v * 6f + angZ.v * 1.8f;
        hairX.target = -(angX.x * 6f + angZ.x * 2.2f) * 0.6f - dragVX * 0.012f;
        hairX.v -= headVel * dt * 4f;
        hairX.step(dt);
        hairY.target = -dragVY * 0.006f + bob.x * 0.5f;
        hairY.step(dt);
        float dd = (float) Math.exp(-dt * 8.0);
        dragVX *= dd; dragVY *= dd;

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

        // ---- mouth ----
        float target = 0f;
        if (talking) {
            if (lvl >= 0f) target = Math.min(1f, lvl);
            else {
                boolean pause = anyWord && t - lastWordAt > 0.65;
                if (t > sylEnd) startSyllable();
                float u = (float) ((t - sylStart) / (sylEnd - sylStart));
                target = pause ? 0f : sylPeak * (float) Math.sin(Math.PI * Math.min(1f, Math.max(0f, u)));
            }
        }
        // jaws open fast and close a little softer (like real speech), critically damped, sub-stepped
        float wn = target > mouthX ? 38f : 24f;
        int n = Math.max(1, (int) Math.ceil(dt / 0.002f));
        float h = dt / n;
        for (int i = 0; i < n; i++) {
            float a = wn * wn * (target - mouthX) - 2f * wn * mouthV;
            mouthV += a * h; mouthX += mouthV * h;
        }
        if (mouthX < 0) { mouthX = 0; mouthV = 0; }
        // swap between the painted mouth and the talking mouth quickly but smoothly (~70 ms)
        talkBlend += ((talking ? 1f : 0f) - talkBlend) * (1f - (float) Math.exp(-dt * 16.0));
        if (!talking && talkBlend < 0.01f) talkBlend = 0f;
        if (mouthX > 1.1f) { mouthX = 1.1f; mouthV = 0; }

        // ---- per-frame rig constants ----
        fBreAmp = sleepy ? 1.5f : 1f;
        fBreathe = (float) Math.sin(t * (sleepy ? 1.7 : 2.4));
        fAx = angX.x; fAy = angY.x; fAz = angZ.x;
        fJolt = jolt;
        fHairX = hairX.x; fHairY = hairY.x;
        fHairWave = (float) t;
        fBodyX = bodyX.x; fBob = bob.x;
    }

    // ------------------------------------------------------------------ deformation

    /** Static per-pixel rig weights: 0 chest, 1 lift, 2 head, 3 parallax, 4 hair, 5 depth, 6 height, 7 bob, 8 dx. */
    private static void weights(float x, float y, float[] o) {
        float dx = x - CX, adx = Math.abs(dx);
        o[0] = bump(y, 620f, 820f, 1080f);
        o[1] = smooth(1440f, 650f, y);
        float central = 1f - smooth(520f, 650f, y), side = 1f - smooth(520f, 1050f, y);
        float wh = central + (side - central) * smooth(170f, 300f, adx);
        o[2] = wh;
        float gx = x - CX, gy = y - FACE_Y;
        o[3] = (float) Math.exp(-(gx * gx) / (2f * 175f * 175f) - (gy * gy) / (2f * 200f * 200f)) * wh;
        o[4] = smooth(210f, 420f, adx) * bump(y, 460f, 1050f, 1400f);
        o[5] = smooth(460f, 1250f, y);
        o[6] = (SRC_H - y) / SRC_H;
        o[7] = smooth(1448f, 900f, y);
        o[8] = dx;
    }

    /** Maps a source pixel to view space using its weights and this frame's rig values. */
    private void deform(float x, float y, float[] o, float s) {
        x += o[8] * 0.007f * fBreathe * fBreAmp * o[0];
        y -= fBreathe * fBreAmp * 3.2f * o[1];
        float wh = o[2], g = o[3];
        x += fAx * 10f * g + fAx * 3f * wh;
        y += -fAy * 7f * g - fAy * 2f * wh;
        if (wh > 0f) {
            // small-angle rotation around the neck (|angle| < 8 deg: error < 0.1 px)
            float a = (float) Math.toRadians(fAz * wh);
            float a2 = a * a, sn = a - a * a2 / 6f, cs = 1f - a2 / 2f;
            float rx = x - NECK_X, ry = y - NECK_Y;
            x = NECK_X + rx * cs - ry * sn;
            y = NECK_Y + rx * sn + ry * cs;
            y -= fJolt * 6f * wh;
        }
        float wHair = o[4], depth = o[5];
        if (wHair > 0f) {
            x += fHairX * wHair * (0.4f + depth * 1.6f) + (float) Math.sin(fHairWave * 1.1 + y * 0.008) * 1.4f * wHair * depth;
            y += fHairY * wHair * depth * 0.6f;
        }
        x += fBodyX * 4f * o[6];
        y += fBob * o[7];
        pt[0] = x * s; pt[1] = y * s;
    }

    private void buildBodyMesh(float s) {
        int k = 0;
        for (float[] o : wBody) { deform(o[9], o[10], o, s); meshBody[k++] = pt[0]; meshBody[k++] = pt[1]; }
    }

    private void buildPatchMesh(float l, float tp, float r, float b, float s) {
        int k = 0;
        for (int j = 0; j <= PR; j++) {
            float y = tp + (b - tp) * j / PR;
            for (int i = 0; i <= PC; i++) {
                float x = l + (r - l) * i / PC;
                weights(x, y, w);
                deform(x, y, w, s);
                meshPatch[k++] = pt[0]; meshPatch[k++] = pt[1];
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
            if (b != null) { b.prepareToDraw(); cache.put(key, b); }
        } catch (Exception ignored) {}
        return b;
    }

    /** The open eyes cut out of the base sprite (no hair above them), cached per expression. */
    private Bitmap eyeLayer(String e, Bitmap base, Bitmap blinkPatch, int[] xy) {
        String key = e + "_eye@" + sample;
        Bitmap b = cache.get(key);
        if (b != null || blinkPatch == null || xy == null) return b;
        int bw = blinkPatch.getWidth(), bh = blinkPatch.getHeight();
        b = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(b);
        int x0 = xy[0] / sample, y0 = xy[1] / sample;
        c.drawBitmap(base, new Rect(x0, y0, x0 + bw, y0 + bh), new Rect(0, 0, bw, bh), null);
        Paint in = new Paint(Paint.FILTER_BITMAP_FLAG);
        in.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        c.drawBitmap(blinkPatch, 0, 0, in);
        Paint ramp = new Paint();
        ramp.setShader(new LinearGradient(0, 15f / sample, 0, 35f / sample, 0x00000000, 0xFF000000, Shader.TileMode.CLAMP));
        ramp.setXfermode(new PorterDuffXfermode(PorterDuff.Mode.DST_IN));
        c.drawRect(0, 0, bw, bh, ramp);
        b.prepareToDraw();
        cache.put(key, b);
        return b;
    }

    private void patch(Canvas c, Bitmap b, float l, float t, float r, float bt, int alpha, float s) {
        if (alpha <= 2) return;
        buildPatchMesh(l, t, r, bt, s);
        paint.setAlpha(alpha);
        c.drawBitmapMesh(b, PC, PR, meshPatch, 0, null, 0, paint);
    }

    private void drawFrame(Canvas c, String e, int alpha, float s) {
        Bitmap base = load(e);
        if (base == null) return;
        float a = alpha / 255f;
        paint.setAlpha(alpha);
        buildBodyMesh(s);
        c.drawBitmapMesh(base, COLS, ROWS, meshBody, 0, null, 0, paint);

        float m = mouthX, l = lid;
        // mouth (v1.6): while she talks, her painted expression mouth is covered with skin first, so only ONE
        // mouth is ever visible. Before, a half-transparent squashed mouth moved on top of the painted one and
        // looked like something wriggling inside her mouth. Closed lips fade out as the solid open mouth grows.
        float tb = talkBlend;
        if (tb > 0.01f || m > 0.02f) {
            tb = Math.max(tb, Math.min(1f, m * 4f));
            Bitmap cover = load(e + "_mouth");
            int[] cxy = patchXY.get(e + "_mouth");
            Bitmap tp = load(e + "_talk2");
            int[] xy = patchXY.get(e + "_talk2");
            boolean legacy = tp == null || xy == null || cover == null || cxy == null;
            if (legacy) { tp = load(e + "_talk"); xy = patchXY.get(e + "_talk"); }
            if (!legacy) {
                patch(c, cover, cxy[0], cxy[1], cxy[0] + cover.getWidth() * sample, cxy[1] + cover.getHeight() * sample, (int) (255 * a * tb), s);
                Bitmap lips = load("lips");
                int[] lxy = patchXY.get("lips");
                if (lips != null && lxy != null)
                    patch(c, lips, lxy[0], lxy[1], lxy[0] + lips.getWidth() * sample, lxy[1] + lips.getHeight() * sample,
                            (int) (255 * a * tb * (1f - smooth(0.06f, 0.3f, m))), s);
            }
            if (tp != null && xy != null && m > 0.02f) {
                float pw = tp.getWidth() * sample, ph = tp.getHeight() * sample;
                float mm = Math.min(1f, m);
                float sy = 0.28f + 0.72f * mm, sx = 0.86f + 0.14f * mm;
                // the jaw drops: the shape opens mostly downward from the upper lip, like a real mouth
                float top = xy[1] + ph * 0.25f * (1f - sy);
                patch(c, tp, MOUTH_X + (xy[0] - MOUTH_X) * sx, top,
                        MOUTH_X + (xy[0] + pw - MOUTH_X) * sx, top + ph * sy,
                        (int) (255 * a * (legacy ? smooth(0.02f, 0.38f, m) : smooth(0.02f, 0.14f, m))), s);
            }
        }
        // eyes: the open eye squashes toward the lower lash line over the closed-eye art
        if (l > 0.01f && !e.equals("sleepy")) {
            String k = e + "_blink";
            Bitmap bp = load(k);
            int[] xy = patchXY.get(k);
            Bitmap eye = eyeLayer(e, base, bp, xy);
            if (bp != null && eye != null) {
                float pw = bp.getWidth() * sample, ph = bp.getHeight() * sample;
                patch(c, bp, xy[0], xy[1], xy[0] + pw, xy[1] + ph, (int) (255 * a * smooth(0f, 0.12f, l)), s);
                float open = 1f - smooth(0.74f, 0.92f, l);
                if (open > 0.01f) {
                    float sy = 1f - 0.88f * l, top = xy[1] + EYE_ANCHOR - EYE_ANCHOR * sy;
                    patch(c, eye, xy[0], top, xy[0] + pw, top + ph * sy, (int) (255 * a * open), s);
                }
            }
        }
        paint.setAlpha(255);
    }

    @Override protected void onDraw(Canvas c) {
        float s = getHeight() / (float) SRC_H;
        float since = (float) (time - fadeStartT);
        if (prevExpr != null && since < 0.28f) {
            float u = since / 0.28f; u = u * u * (3f - 2f * u);
            drawFrame(c, prevExpr, 255, s);
            drawFrame(c, expr, (int) (255 * u), s);
        } else {
            prevExpr = null;
            drawFrame(c, expr, 255, s);
        }
        if (listening && !talking) {
            float r = getWidth() * 0.03f * (1f + 0.25f * (float) Math.sin(time * 4.0));
            pGlow.setColor(0x5538BDF8);
            weights(300f, 385f, w); deform(300f, 385f, w, s); c.drawCircle(pt[0], pt[1], r, pGlow);
            weights(790f, 385f, w); deform(790f, 385f, w, s); c.drawCircle(pt[0], pt[1], r, pGlow);
        }
        if (showFps) {
            pFps.setTextSize(getWidth() * 0.06f);
            c.drawText(Math.round(fpsEma) + " fps", getWidth() * 0.04f, getWidth() * 0.09f, pFps);
        }
    }
}
