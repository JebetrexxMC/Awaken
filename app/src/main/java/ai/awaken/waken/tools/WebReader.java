package ai.awaken.waken.tools;

import android.text.Html;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads any web page the user asks about and turns it into clean text, inspired by
 * crawl4ai and firecrawl's "page to LLM-ready markdown" approach.
 */
public final class WebReader {
    private WebReader() {}

    public static final Pattern URL = Pattern.compile("(https?://[^\\s)\\]]+)");

    public static String findUrl(String text) {
        Matcher m = URL.matcher(text);
        return m.find() ? m.group(1) : null;
    }

    public static String read(String url, int maxChars) throws Exception {
        String html = Http.get(url, null);
        String title = "";
        Matcher t = Pattern.compile("<title[^>]*>(.*?)</title>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html);
        if (t.find()) title = Html.fromHtml(t.group(1), Html.FROM_HTML_MODE_LEGACY).toString().trim();
        // prefer <article> or <main> if present
        String body = html;
        Matcher a = Pattern.compile("<(article|main)[^>]*>(.*?)</\\1>", Pattern.DOTALL | Pattern.CASE_INSENSITIVE).matcher(html);
        if (a.find() && a.group(2).length() > 500) body = a.group(2);
        body = body.replaceAll("(?is)<(script|style|noscript|svg|nav|footer|header|form|iframe)[^>]*>.*?</\\1>", " ")
                .replaceAll("(?i)<br\\s*/?>", "\n")
                .replaceAll("(?i)</(p|div|h[1-6]|li|tr)>", "\n")
                .replaceAll("(?i)<h[1-6][^>]*>", "\n## ")
                .replaceAll("(?i)<li[^>]*>", "\n- ");
        String text = Html.fromHtml(body, Html.FROM_HTML_MODE_LEGACY).toString()
                .replaceAll("[ \\t\\x0B\\f\\r]+", " ")
                .replaceAll("\\n\\s*\\n+", "\n\n").trim();
        if (text.length() > maxChars) text = text.substring(0, maxChars) + "…";
        return (title.isEmpty() ? "" : "# " + title + "\n") + "Source: " + url + "\n\n" + text;
    }
}
