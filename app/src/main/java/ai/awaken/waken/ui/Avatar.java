package ai.awaken.waken.ui;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.util.LruCache;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.ImageView;

import java.io.InputStream;

/** Loads Awaken's expression sprites and gives her a living idle animation (breathing + bobbing). */
public final class Avatar {
    private Avatar() {}

    private static final LruCache<String, Bitmap> cache = new LruCache<>(12);

    public static Bitmap sprite(Context ctx, String expression, int targetHeightPx) {
        String key = expression + "@" + targetHeightPx;
        Bitmap b = cache.get(key);
        if (b != null) return b;
        try (InputStream in = ctx.getAssets().open("art/awaken_" + expression + ".png")) {
            BitmapFactory.Options o = new BitmapFactory.Options();
            int sample = 1;
            while (1536 / (sample * 2) >= targetHeightPx) sample *= 2;
            o.inSampleSize = sample;
            b = BitmapFactory.decodeStream(in, null, o);
        } catch (Exception e) {
            if (!expression.equals("neutral")) return sprite(ctx, "neutral", targetHeightPx);
        }
        if (b != null) cache.put(key, b);
        return b;
    }

    public static void setExpression(ImageView v, String expression, int targetHeightPx) {
        Bitmap b = sprite(v.getContext(), expression, targetHeightPx);
        if (b == null) return;
        v.animate().cancel();
        v.setImageBitmap(b);
        v.setAlpha(0.75f);
        v.animate().alpha(1f).setDuration(180).start();
    }

    /** Breathing (scaleY) and gentle floating (translationY), like a Live2D idle loop. */
    public static void startIdle(ImageView v) {
        v.post(() -> {
            v.setPivotY(v.getHeight());
            v.setPivotX(v.getWidth() / 2f);
            ObjectAnimator breathe = ObjectAnimator.ofFloat(v, "scaleY", 1f, 1.012f);
            breathe.setDuration(1900);
            breathe.setRepeatMode(ValueAnimator.REVERSE);
            breathe.setRepeatCount(ValueAnimator.INFINITE);
            breathe.setInterpolator(new AccelerateDecelerateInterpolator());
            breathe.start();
            ObjectAnimator sway = ObjectAnimator.ofFloat(v, "rotation", -0.6f, 0.6f);
            sway.setDuration(3400);
            sway.setRepeatMode(ValueAnimator.REVERSE);
            sway.setRepeatCount(ValueAnimator.INFINITE);
            sway.setInterpolator(new AccelerateDecelerateInterpolator());
            sway.start();
        });
    }

    /** Little hop used when she's talking or reacting. */
    public static void hop(ImageView v) {
        v.animate().translationYBy(-18).setDuration(120).withEndAction(() ->
                v.animate().translationYBy(18).setDuration(160).start()).start();
    }
}
