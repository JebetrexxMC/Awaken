package ai.awaken.waken.tools;

import android.content.Context;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline world-history atlas built on the historical-basemaps dataset
 * (aourednik/historical-basemaps, GPL-3.0), bundled in assets/atlas/geojson.
 * Lets Awaken answer "what empires existed in 1500?" or "when did the Ottoman Empire exist?" offline.
 */
public class HistoryAtlas {
    private final Context ctx;
    private final TreeMap<Integer, String> files = new TreeMap<>();
    private final Map<Integer, List<String>> cache = new HashMap<>();
    private static final Pattern NAME = Pattern.compile("\"NAME\"\\s*:\\s*\"([^\"]+)\"");

    public HistoryAtlas(Context ctx) {
        this.ctx = ctx.getApplicationContext();
        try {
            String[] list = this.ctx.getAssets().list("atlas/geojson");
            if (list != null) for (String f : list) {
                Integer y = yearOf(f);
                if (y != null) files.put(y, f);
            }
        } catch (Exception ignored) {}
    }

    static Integer yearOf(String f) {
        Matcher m = Pattern.compile("^world_(bc)?(\\d+)\\.geojson$").matcher(f);
        if (!m.find()) return null;
        int y = Integer.parseInt(m.group(2));
        return m.group(1) != null ? -y : y;
    }

    public TreeMap<Integer, String> years() { return files; }

    public static String label(int y) { return y < 0 ? (-y) + " BC" : y + " AD"; }

    public int nearestYear(int year) {
        if (files.isEmpty()) return year;
        Integer lo = files.floorKey(year), hi = files.ceilingKey(year);
        if (lo == null) return hi;
        if (hi == null) return lo;
        return (year - lo) <= (hi - year) ? lo : hi;
    }

    public synchronized List<String> polities(int year) {
        int y = nearestYear(year);
        List<String> c = cache.get(y);
        if (c != null) return c;
        TreeSet<String> names = new TreeSet<>();
        try (InputStream in = ctx.getAssets().open("atlas/geojson/" + files.get(y))) {
            String json = Http.readAll(in, 64_000_000);
            Matcher m = NAME.matcher(json);
            while (m.find()) names.add(m.group(1));
        } catch (Exception ignored) {}
        List<String> out = new ArrayList<>(names);
        cache.put(y, out);
        return out;
    }

    public String geojson(int year) {
        int y = nearestYear(year);
        try (InputStream in = ctx.getAssets().open("atlas/geojson/" + files.get(y))) {
            return Http.readAll(in, 64_000_000);
        } catch (Exception e) {
            return "{\"type\":\"FeatureCollection\",\"features\":[]}";
        }
    }

    /** Natural-language entry point. Returns null when the question isn't an atlas question. */
    public String tryAnswer(String q) {
        if (files.isEmpty()) return null;
        String t = q.toLowerCase(Locale.ROOT);
        Matcher ym = Pattern.compile("\\b(?:in|year|around|circa)\\s+(\\d{1,6})\\s*(bc|bce|ad|ce)?\\b").matcher(t);
        boolean asksPolities = t.matches(".*\\b(empire|empires|kingdom|kingdoms|countries|country|nations|states|civilization|civilizations|world map|map of the world|ruled|existed|powers)\\b.*");
        if (ym.find() && asksPolities) {
            int y = Integer.parseInt(ym.group(1));
            if (ym.group(2) != null && ym.group(2).startsWith("b")) y = -y;
            int near = nearestYear(y);
            List<String> p = polities(near);
            StringBuilder sb = new StringBuilder();
            sb.append("From my offline history atlas (historical-basemaps), the closest map is ").append(label(near))
              .append(". It shows ").append(p.size()).append(" polities/regions, including: ");
            List<String> major = new ArrayList<>();
            for (String n : p) if (n.matches(".*(Empire|Kingdom|Sultanate|Caliphate|Dynasty|Republic|Khanate|Shogunate|Confederacy|Union).*")) major.add(n);
            List<String> show = major.size() >= 5 ? major : p;
            for (int i = 0; i < Math.min(40, show.size()); i++) { if (i > 0) sb.append(", "); sb.append(show.get(i)); }
            if (show.size() > 40) sb.append(" … and more");
            sb.append(". Open the History Atlas to see the map.");
            return sb.toString();
        }
        Matcher wm = Pattern.compile("when (?:did|was) (?:the )?(.+?) (?:exist|exists|existed|around|rule|ruled|appear|on the map)").matcher(t);
        if (wm.find()) {
            String target = wm.group(1).trim();
            List<Integer> seen = new ArrayList<>();
            for (int y : files.keySet()) {
                for (String n : polities(y)) if (n.toLowerCase(Locale.ROOT).contains(target)) { seen.add(y); break; }
            }
            if (seen.isEmpty()) return null;
            StringBuilder sb = new StringBuilder("In my atlas, \"" + target + "\" appears on the maps for: ");
            for (int i = 0; i < seen.size(); i++) { if (i > 0) sb.append(", "); sb.append(label(seen.get(i))); }
            sb.append(".");
            return sb.toString();
        }
        return null;
    }
}
