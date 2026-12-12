package ai.awaken.waken;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONArray;

import ai.awaken.waken.brain.Brain;
import ai.awaken.waken.tools.HistoryAtlas;

/** Interactive offline world-history atlas (123,000 BC → 2010 AD) rendered in a WebView canvas. */
public class AtlasActivity extends Activity {
    private HistoryAtlas atlas;

    public class Bridge {
        @JavascriptInterface public String years() {
            JSONArray a = new JSONArray();
            for (int y : atlas.years().keySet()) a.put(y);
            return a.toString();
        }
        @JavascriptInterface public String geojson(int year) { return atlas.geojson(year); }
    }

    @SuppressLint({"SetJavaScriptEnabled", "AddJavascriptInterface"})
    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        atlas = Brain.get(this).atlas;
        WebView w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setAllowFileAccess(true);
        s.setBuiltInZoomControls(false);
        w.setBackgroundColor(MainActivity.C_BG);
        w.addJavascriptInterface(new Bridge(), "Atlas");
        w.loadUrl("file:///android_asset/atlas/index.html");
        setContentView(w);
    }
}
