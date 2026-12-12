package ai.awaken.waken.tools;

import android.text.Html;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Web search, inspired by SearXNG, Vane (Perplexica), ask-search and local-llm-searxng-agent.
 * Order: user's own SearXNG instance (if set) -> DuckDuckGo HTML -> Wikipedia.
 * No API key required.
 */
public final class WebSearch {
    private WebSearch() {}

    public static class Result {
        public String title, url, snippet;
        public Result(String t, String u, String s) { title = t; url = u; snippet = s; }
    }

    public static List<Result> search(String query, String searxngUrl, int max) {
        List<Result> out = new ArrayList<>();
        if (searxngUrl != null && !searxngUrl.trim().isEmpty()) {
            try { out.addAll(searxng(query, searxngUrl.trim(), max)); } catch (Exception ignored) {}
        }
        if (out.isEmpty()) {
            try { out.addAll(duckduckgo(query, max)); } catch (Exception ignored) {}
        }
        if (out.size() < 2) {
            try { out.addAll(wikipedia(query, Math.max(2, max - out.size()))); } catch (Exception ignored) {}
        }
        return out.size() > max ? out.subList(0, max) : out;
    }

    static String enc(String s) {
        try { return URLEncoder.encode(s, "UTF-8"); } catch (Exception e) { return s; }
    }

    static List<Result> searxng(String q, String base, int max) throws Exception {
        if (base.endsWith("/")) base = base.substring(0, base.length() - 1);
        JSONObject j = new JSONObject(Http.get(base + "/search?format=json&q=" + enc(q), null));
        JSONArray arr = j.optJSONArray("results");
        List<Result> out = new ArrayList<>();
        for (int i = 0; arr != null && i < arr.length() && out.size() < max; i++) {
            JSONObject r = arr.getJSONObject(i);
            out.add(new Result(r.optString("title"), r.optString("url"), r.optString("content")));
        }
        return out;
    }

    private static final Pattern DDG_LINK = Pattern.compile("<a[^>]+class=\"result__a\"[^>]+href=\"([^\"]+)\"[^>]*>(.*?)</a>", Pattern.DOTALL);
    private static final Pattern DDG_SNIP = Pattern.compile("class=\"result__snippet\"[^>]*>(.*?)</a>", Pattern.DOTALL);

    static List<Result> duckduckgo(String q, int max) throws Exception {
        Map<String, String> h = new HashMap<>();
        h.put("Content-Type", "application/x-www-form-urlencoded");
        String html = Http.post("https://html.duckduckgo.com/html/", h, "q=" + enc(q), 20000);
        Matcher ml = DDG_LINK.matcher(html), ms = DDG_SNIP.matcher(html);
        List<Result> out = new ArrayList<>();
        while (ml.find() && out.size() < max) {
            String url = ml.group(1);
            int uddg = url.indexOf("uddg=");
            if (uddg >= 0) {
                String u = url.substring(uddg + 5);
                int amp = u.indexOf('&');
                if (amp > 0) u = u.substring(0, amp);
                url = URLDecoder.decode(u, "UTF-8");
            }
            if (url.startsWith("//")) url = "https:" + url;
            if (url.contains("duckduckgo.com/y.js")) continue; // ads
            String snippet = ms.find() ? strip(ms.group(1)) : "";
            out.add(new Result(strip(ml.group(2)), url, snippet));
        }
        return out;
    }

    public static List<Result> wikipedia(String q, int max) throws Exception {
        String api = "https://en.wikipedia.org/w/api.php?action=query&list=search&format=json&srlimit=" + max + "&srsearch=" + enc(q);
        JSONObject j = new JSONObject(Http.get(api, null));
        JSONArray arr = j.getJSONObject("query").getJSONArray("search");
        List<Result> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject r = arr.getJSONObject(i);
            String title = r.getString("title");
            out.add(new Result(title + " — Wikipedia", "https://en.wikipedia.org/wiki/" + title.replace(' ', '_'), strip(r.optString("snippet"))));
        }
        return out;
    }

    /** Short encyclopedic summary of the best Wikipedia match, or null. */
    public static String wikiSummary(String q) {
        try {
            List<Result> r = wikipedia(q, 1);
            if (r.isEmpty()) return null;
            String title = r.get(0).url.substring(r.get(0).url.lastIndexOf('/') + 1);
            JSONObject s = new JSONObject(Http.get("https://en.wikipedia.org/api/rest_v1/page/summary/" + enc(title).replace("+", "%20"), null));
            String extract = s.optString("extract");
            return extract.isEmpty() ? null : extract + "\n(Wikipedia: " + r.get(0).url + ")";
        } catch (Exception e) {
            return null;
        }
    }

    public static String format(List<Result> results) {
        StringBuilder sb = new StringBuilder();
        int i = 1;
        for (Result r : results) {
            sb.append(i++).append(". ").append(r.title).append("\n   ").append(r.url);
            if (!r.snippet.isEmpty()) sb.append("\n   ").append(r.snippet);
            sb.append('\n');
        }
        return sb.toString().trim();
    }

    static String strip(String html) {
        return Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString().replaceAll("\\s+", " ").trim();
    }
}
