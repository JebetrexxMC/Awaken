package ai.awaken.waken.tools;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.util.Iterator;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Offline knowledge pack bundled in assets/knowledge (chemistry, deep time, astronomy, physics). */
public class KnowledgeBase {
    private JSONArray elements, geo, planets;
    private JSONObject constants;

    public KnowledgeBase(Context ctx) {
        try {
            elements = load(ctx, "periodic_table.json").getJSONArray("elements");
            geo = load(ctx, "geologic_time.json").getJSONArray("intervals");
            planets = load(ctx, "solar_system.json").getJSONArray("planets");
            constants = load(ctx, "constants.json");
        } catch (Exception ignored) {}
    }

    private static JSONObject load(Context ctx, String f) throws Exception {
        try (InputStream in = ctx.getAssets().open("knowledge/" + f)) {
            return new JSONObject(Http.readAll(in, 5_000_000));
        }
    }

    public String tryAnswer(String q) {
        if (elements == null) return null;
        String t = q.toLowerCase(Locale.ROOT).replaceAll("[?!.]", " ").trim();
        try {
            // periodic table
            Matcher m = Pattern.compile("\\b(?:element|atomic number)\\s*(?:number\\s*)?(\\d{1,3})\\b").matcher(t);
            if (m.find()) {
                int n = Integer.parseInt(m.group(1));
                if (n >= 1 && n <= elements.length()) return element(elements.getJSONObject(n - 1));
            }
            boolean chem = t.matches(".*\\b(element|atomic|symbol|chemical|periodic|melting|boiling|electron configuration)\\b.*");
            for (int i = 0; i < elements.length(); i++) {
                JSONObject e = elements.getJSONObject(i);
                String name = e.getString("name").toLowerCase(Locale.ROOT);
                if (t.matches(".*\\b" + Pattern.quote(name) + "\\b.*") && (chem || t.startsWith("what is " + name) || t.equals(name))) return element(e);
                if (chem && t.matches(".*\\bsymbol (?:of )?" + ".*") && t.matches(".*\\b" + Pattern.quote(e.getString("symbol").toLowerCase(Locale.ROOT)) + "\\b.*") && t.contains("element")) return element(e);
            }
            // geologic time
            for (int i = 0; i < geo.length(); i++) {
                JSONObject g = geo.getJSONObject(i);
                String name = g.getString("name").toLowerCase(Locale.ROOT);
                if (t.matches(".*\\b" + name + "\\b.*") && t.matches(".*\\b(period|era|eon|epoch|when|what|years|ago|age)\\b.*")) {
                    return "The " + g.getString("name") + " " + g.getString("rank") + " spans " + g.get("start_ma") + " to "
                            + g.get("end_ma") + " million years ago. " + g.getString("note");
                }
            }
            // planets
            for (int i = 0; i < planets.length(); i++) {
                JSONObject p = planets.getJSONObject(i);
                String name = p.getString("name").toLowerCase(Locale.ROOT);
                if (t.matches(".*\\bplanet\\b.*\\b" + name + "\\b.*|.*\\b" + name + "\\b.*\\b(planet|moons|orbit|diameter|far|distance)\\b.*")) {
                    return p.getString("name") + ": " + p.getString("note") + " Diameter " + p.get("diameter_km") + " km, orbit "
                            + p.get("orbit_days") + " days, " + p.get("au") + " AU from the Sun, " + p.get("moons") + " known moons.";
                }
            }
            // constants
            Iterator<String> it = constants.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (t.contains(k) && t.matches(".*\\b(what|value|how|is)\\b.*")) return "The " + k + " is " + constants.getString(k) + ".";
            }
        } catch (Exception ignored) {}
        return null;
    }

    private static String element(JSONObject e) throws Exception {
        String s = e.getString("name") + " (" + e.getString("symbol") + "), atomic number " + e.get("number")
                + ", atomic mass " + e.get("atomic_mass") + ". Category: " + e.optString("category") + ", phase: " + e.optString("phase")
                + ". Electron configuration: " + e.optString("electron_configuration_semantic") + ". ";
        String sum = e.optString("summary");
        if (sum.length() > 320) sum = sum.substring(0, 320) + "…";
        return s + sum;
    }
}
