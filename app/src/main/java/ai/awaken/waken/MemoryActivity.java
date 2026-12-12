package ai.awaken.waken;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.DateFormat;
import java.util.Date;

import ai.awaken.waken.brain.Brain;
import ai.awaken.waken.brain.MemoryStore;

/** View, add and delete what Awaken remembers about you. */
public class MemoryActivity extends Activity {
    private LinearLayout list;
    private MemoryStore mem;
    int dp(float v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        mem = Brain.get(this).memory;
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(MainActivity.C_BG);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setPadding(dp(18), dp(18), dp(18), dp(30));
        sv.addView(col);
        TextView h = new TextView(this);
        h.setText("Awaken's memories of you");
        h.setTextColor(MainActivity.C_TEXT); h.setTextSize(22); h.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(h);
        TextView n = new TextView(this);
        n.setText("Everything stays on your phone. She learns from things like \"my name is…\", \"I love…\", \"remember that…\".");
        n.setTextColor(MainActivity.C_MUTED); n.setPadding(0, dp(4), 0, dp(10));
        col.addView(n);
        EditText add = new EditText(this);
        add.setHint("Teach her something about you…");
        add.setTextColor(MainActivity.C_TEXT); add.setHintTextColor(0xFF64748B);
        col.addView(add);
        LinearLayout row = new LinearLayout(this);
        Button save = btn("Remember this", MainActivity.C_NAVY);
        save.setOnClickListener(v -> { if (add.getText().length() > 0) { mem.add("fact", add.getText().toString().trim()); add.setText(""); refresh(); } });
        Button clear = btn("Forget everything", MainActivity.C_RED);
        clear.setOnClickListener(v -> new AlertDialog.Builder(this).setMessage("Erase all memories and chat history?")
                .setPositiveButton("Erase", (d, w) -> { mem.clearAll(); refresh(); }).setNegativeButton("Cancel", null).show());
        row.addView(save, new LinearLayout.LayoutParams(0, dp(44), 1));
        row.addView(clear, new LinearLayout.LayoutParams(0, dp(44), 1));
        col.addView(row);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(12), 0, 0);
        col.addView(list);
        setContentView(sv);
        refresh();
    }

    private Button btn(String t, int c) {
        Button b = new Button(this);
        b.setText(t); b.setAllCaps(false); b.setTextColor(0xFFFFFFFF);
        GradientDrawable d = new GradientDrawable(); d.setColor(c); d.setCornerRadius(dp(14));
        b.setBackground(d);
        return b;
    }

    private void refresh() {
        list.removeAllViews();
        for (MemoryStore.Memory m : mem.all()) {
            TextView t = new TextView(this);
            t.setText(m.text + "\n" + DateFormat.getDateTimeInstance().format(new Date(m.created)) + " · long-press to delete");
            t.setTextColor(MainActivity.C_TEXT); t.setTextSize(14);
            t.setPadding(dp(12), dp(10), dp(12), dp(10));
            GradientDrawable d = new GradientDrawable(); d.setColor(MainActivity.C_CARD); d.setCornerRadius(dp(12));
            t.setBackground(d);
            t.setOnLongClickListener(v -> { mem.delete(m.id); refresh(); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.bottomMargin = dp(8);
            list.addView(t, lp);
        }
        if (list.getChildCount() == 0) {
            TextView t = new TextView(this);
            t.setText("No memories yet. Chat with her!");
            t.setTextColor(MainActivity.C_MUTED);
            list.addView(t);
        }
    }
}
