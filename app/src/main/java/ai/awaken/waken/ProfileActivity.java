package ai.awaken.waken;

import android.app.Activity;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import ai.awaken.waken.brain.EmotionEngine;
import ai.awaken.waken.brain.Persona;
import ai.awaken.waken.ui.Avatar;

/** Awaken's character profile and expression gallery. */
public class ProfileActivity extends Activity {
    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        ScrollView sv = new ScrollView(this);
        sv.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0xFF1E3A8A, 0xFF3B1240, MainActivity.C_BG}));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        col.setPadding(dp(18), dp(18), dp(18), dp(30));
        sv.addView(col);
        int big = (int) (getResources().getDisplayMetrics().heightPixels * 0.55f);
        ImageView hero = new ImageView(this);
        hero.setAdjustViewBounds(true);
        Avatar.setExpression(hero, "neutral", big);
        col.addView(hero, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, big));
        Avatar.startIdle(hero);
        TextView name = new TextView(this);
        name.setText("Awaken");
        name.setTextSize(30); name.setTypeface(Typeface.DEFAULT_BOLD); name.setTextColor(MainActivity.C_TEXT);
        col.addView(name);
        TextView info = new TextView(this);
        info.setText(Persona.profileText());
        info.setTextColor(MainActivity.C_TEXT); info.setTextSize(15); info.setLineSpacing(0, 1.25f);
        info.setPadding(dp(16), dp(12), dp(16), dp(12));
        GradientDrawable d = new GradientDrawable(); d.setColor(0xCC141B3D); d.setCornerRadius(dp(16)); d.setStroke(dp(1), MainActivity.C_RED);
        info.setBackground(d);
        col.addView(info, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView g = new TextView(this);
        g.setText("Expressions · tap to preview");
        g.setTextColor(MainActivity.C_BLUE); g.setPadding(0, dp(16), 0, dp(6));
        col.addView(g);
        HorizontalScrollView hs = new HorizontalScrollView(this);
        LinearLayout row = new LinearLayout(this);
        for (String e : EmotionEngine.EXPRESSIONS) {
            LinearLayout cell = new LinearLayout(this);
            cell.setOrientation(LinearLayout.VERTICAL);
            cell.setGravity(Gravity.CENTER_HORIZONTAL);
            ImageView iv = new ImageView(this);
            iv.setAdjustViewBounds(true);
            Avatar.setExpression(iv, e, dp(150));
            iv.setOnClickListener(v -> Avatar.setExpression(hero, e, big));
            cell.addView(iv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(150)));
            TextView l = new TextView(this);
            l.setText(e); l.setTextColor(MainActivity.C_MUTED);
            cell.addView(l);
            row.addView(cell);
        }
        hs.addView(row);
        col.addView(hs);
        setContentView(sv);
    }
}
