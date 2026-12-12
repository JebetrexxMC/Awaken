package ai.awaken.waken.tools;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebSettings;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Extension system. Skills are small JavaScript files (assets/skills/*.js bundled, plus
 * user skills in files/skills/*.js) that register triggers with the global `Awaken` object.
 * They run inside a sandboxed, network-less WebView JavaScript engine.
 */
public class SkillRuntime {
    private final Context ctx;
    private final Handler main = new Handler(Looper.getMainLooper());
    private WebView web;
    private volatile boolean ready = false;

    public SkillRuntime(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        main.post(this::init);
    }

    public File userDir() {
        File d = new File(ctx.getFilesDir(), "skills");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    @SuppressLint("SetJavaScriptEnabled")
    private void init() {
        try {
            web = new WebView(ctx);
            WebSettings s = web.getSettings();
            s.setJavaScriptEnabled(true);
            s.setAllowFileAccess(false);
            s.setAllowContentAccess(false);
            s.setBlockNetworkLoads(true);
            web.loadDataWithBaseURL(null, "<html><body></body></html>", "text/html", "utf-8", null);
            StringBuilder js = new StringBuilder();
            String[] bundled = ctx.getAssets().list("skills");
            List<String> order = new ArrayList<>();
            if (bundled != null) for (String f : bundled) if (f.endsWith(".js")) order.add(f);
            order.sort((a, b) -> a.equals("core.js") ? -1 : b.equals("core.js") ? 1 : a.compareTo(b));
            for (String f : order) {
                try (InputStream in = ctx.getAssets().open("skills/" + f)) {
                    js.append("\n;try{\n").append(Http.readAll(in, 2_000_000)).append("\n}catch(e){console.log('skill ").append(f).append(" failed '+e)}\n");
                }
            }
            File[] user = userDir().listFiles();
            if (user != null) for (File f : user) if (f.getName().endsWith(".js")) {
                try (InputStream in = new java.io.FileInputStream(f)) {
                    js.append("\n;try{\n").append(Http.readAll(in, 2_000_000)).append("\n}catch(e){}\n");
                }
            }
            final String code = js.toString();
            main.postDelayed(() -> web.evaluateJavascript(code, v -> ready = true), 300);
        } catch (Exception ignored) {}
    }

    /** Reload all skills (after the user adds one). */
    public void reload() {
        main.post(() -> { if (web != null) web.destroy(); ready = false; init(); });
    }

    public void saveUserSkill(String name, String code) throws Exception {
        String safe = name.replaceAll("[^a-zA-Z0-9_-]", "_");
        try (FileOutputStream os = new FileOutputStream(new File(userDir(), safe + ".js"))) {
            os.write(code.getBytes(StandardCharsets.UTF_8));
        }
        reload();
    }

    /** Called from a background thread. Returns the skill's answer or null. */
    public String dispatch(String input, String userName) {
        for (int i = 0; i < 20 && !ready; i++) {
            try { Thread.sleep(100); } catch (InterruptedException ignored) {}
        }
        if (!ready || web == null) return null;
        final String[] out = {null};
        CountDownLatch latch = new CountDownLatch(1);
        String call = "(function(){try{var r=Awaken.dispatch(" + JSONObject.quote(input) + "," + JSONObject.quote(userName == null ? "" : userName)
                + ");return r==null?null:String(r);}catch(e){return null;}})()";
        main.post(() -> web.evaluateJavascript(call, v -> {
            try {
                Object o = new JSONArray("[" + v + "]").opt(0);
                if (o instanceof String) out[0] = (String) o;
            } catch (Exception ignored) {}
            latch.countDown();
        }));
        try { latch.await(4, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return out[0];
    }

    /** List of installed skill names. */
    public List<String> list() {
        List<String> names = new ArrayList<>();
        if (!ready) return names;
        CountDownLatch latch = new CountDownLatch(1);
        main.post(() -> web.evaluateJavascript("JSON.stringify(Awaken.list())", v -> {
            try {
                JSONArray a = new JSONArray(new JSONArray("[" + v + "]").getString(0));
                for (int i = 0; i < a.length(); i++) names.add(a.getString(i));
            } catch (Exception ignored) {}
            latch.countDown();
        }));
        try { latch.await(3, TimeUnit.SECONDS); } catch (InterruptedException ignored) {}
        return names;
    }
}
