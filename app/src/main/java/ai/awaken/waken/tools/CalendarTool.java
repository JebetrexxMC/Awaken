package ai.awaken.waken.tools;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Year;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.time.temporal.ChronoUnit;
import java.time.temporal.IsoFields;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Awaken's calendar and clock: she always knows today's date and time where you are (your phone's time zone and
 * country), the time in any city or country, what weekday a date falls on, countdowns to dates and holidays,
 * Philippine and international holidays, leap years, week numbers and a month calendar.
 * (Tool-calling calendar idea from JebetrexxMC/ai-assistant, intent routing from Python-ai-assistant.)
 */
public final class CalendarTool {
    private CalendarTool() {}

    private static final Locale L = Locale.US;
    private static final DateTimeFormatter FULL = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy", L);
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("h:mm a", L);

    // ------------------------------------------------------------------ where am I
    public static ZoneId zone(String regionOverride) {
        if (regionOverride != null && !regionOverride.isEmpty()) {
            ZoneId z = findZone(regionOverride.toLowerCase(L));
            if (z != null) return z;
        }
        try { return ZoneId.of(TimeZone.getDefault().getID()); } catch (Exception e) { return ZoneId.systemDefault(); }
    }

    public static String country(String regionOverride) {
        String c = Locale.getDefault().getCountry();
        if (regionOverride != null && !regionOverride.isEmpty()) return capital(regionOverride);
        if (c == null || c.isEmpty()) {
            String id = TimeZone.getDefault().getID();
            return id.equals("Asia/Manila") ? "the Philippines" : id.replaceAll(".*/", "").replace('_', ' ');
        }
        String name = new Locale("", c).getDisplayCountry(L);
        return c.equals("PH") ? "the Philippines" : c.equals("US") ? "the US" : c.equals("GB") ? "the UK" : name;
    }

    private static boolean philippines(String regionOverride) {
        String r = regionOverride == null ? "" : regionOverride.toLowerCase(L);
        return r.contains("phil") || r.equals("ph") || Locale.getDefault().getCountry().equals("PH")
                || TimeZone.getDefault().getID().equals("Asia/Manila");
    }

    /** One line for her system prompt so the LLM always knows the real date. */
    public static String contextLine(String region) {
        ZonedDateTime now = ZonedDateTime.now(zone(region));
        StringBuilder b = new StringBuilder("Today is ").append(now.format(FULL)).append(", ").append(now.format(TIME))
                .append(" in ").append(country(region)).append(" (time zone ").append(now.getZone().getId()).append(").");
        String hol = holidayOn(now.toLocalDate(), philippines(region));
        if (hol != null) b.append(" Today is ").append(hol).append('.');
        return b.toString();
    }

    // ------------------------------------------------------------------ places -> time zones
    private static final Map<String, String> PLACES = new HashMap<>();
    static {
        String[][] p = {
                {"philippines", "Asia/Manila"}, {"manila", "Asia/Manila"}, {"cagayan de oro", "Asia/Manila"}, {"cebu", "Asia/Manila"},
                {"davao", "Asia/Manila"}, {"quezon city", "Asia/Manila"}, {"ph", "Asia/Manila"}, {"pinas", "Asia/Manila"},
                {"japan", "Asia/Tokyo"}, {"tokyo", "Asia/Tokyo"}, {"osaka", "Asia/Tokyo"}, {"korea", "Asia/Seoul"}, {"south korea", "Asia/Seoul"},
                {"seoul", "Asia/Seoul"}, {"china", "Asia/Shanghai"}, {"beijing", "Asia/Shanghai"}, {"shanghai", "Asia/Shanghai"},
                {"hong kong", "Asia/Hong_Kong"}, {"taiwan", "Asia/Taipei"}, {"taipei", "Asia/Taipei"}, {"singapore", "Asia/Singapore"},
                {"malaysia", "Asia/Kuala_Lumpur"}, {"kuala lumpur", "Asia/Kuala_Lumpur"}, {"indonesia", "Asia/Jakarta"}, {"jakarta", "Asia/Jakarta"},
                {"bali", "Asia/Makassar"}, {"thailand", "Asia/Bangkok"}, {"bangkok", "Asia/Bangkok"}, {"vietnam", "Asia/Ho_Chi_Minh"},
                {"hanoi", "Asia/Bangkok"}, {"india", "Asia/Kolkata"}, {"delhi", "Asia/Kolkata"}, {"mumbai", "Asia/Kolkata"},
                {"pakistan", "Asia/Karachi"}, {"bangladesh", "Asia/Dhaka"}, {"nepal", "Asia/Kathmandu"}, {"dubai", "Asia/Dubai"},
                {"uae", "Asia/Dubai"}, {"saudi arabia", "Asia/Riyadh"}, {"riyadh", "Asia/Riyadh"}, {"qatar", "Asia/Qatar"},
                {"doha", "Asia/Qatar"}, {"kuwait", "Asia/Kuwait"}, {"israel", "Asia/Jerusalem"}, {"turkey", "Europe/Istanbul"},
                {"istanbul", "Europe/Istanbul"}, {"russia", "Europe/Moscow"}, {"moscow", "Europe/Moscow"},
                {"uk", "Europe/London"}, {"england", "Europe/London"}, {"london", "Europe/London"}, {"united kingdom", "Europe/London"},
                {"ireland", "Europe/Dublin"}, {"france", "Europe/Paris"}, {"paris", "Europe/Paris"}, {"germany", "Europe/Berlin"},
                {"berlin", "Europe/Berlin"}, {"spain", "Europe/Madrid"}, {"madrid", "Europe/Madrid"}, {"italy", "Europe/Rome"},
                {"rome", "Europe/Rome"}, {"netherlands", "Europe/Amsterdam"}, {"amsterdam", "Europe/Amsterdam"}, {"sweden", "Europe/Stockholm"},
                {"norway", "Europe/Oslo"}, {"poland", "Europe/Warsaw"}, {"greece", "Europe/Athens"}, {"ukraine", "Europe/Kyiv"},
                {"egypt", "Africa/Cairo"}, {"nigeria", "Africa/Lagos"}, {"kenya", "Africa/Nairobi"}, {"south africa", "Africa/Johannesburg"},
                {"usa", "America/New_York"}, {"us", "America/New_York"}, {"america", "America/New_York"}, {"united states", "America/New_York"},
                {"new york", "America/New_York"}, {"washington", "America/New_York"}, {"florida", "America/New_York"}, {"chicago", "America/Chicago"},
                {"texas", "America/Chicago"}, {"denver", "America/Denver"}, {"california", "America/Los_Angeles"},
                {"los angeles", "America/Los_Angeles"}, {"la", "America/Los_Angeles"}, {"san francisco", "America/Los_Angeles"},
                {"seattle", "America/Los_Angeles"}, {"las vegas", "America/Los_Angeles"}, {"hawaii", "Pacific/Honolulu"}, {"alaska", "America/Anchorage"},
                {"canada", "America/Toronto"}, {"toronto", "America/Toronto"}, {"vancouver", "America/Vancouver"}, {"mexico", "America/Mexico_City"},
                {"brazil", "America/Sao_Paulo"}, {"argentina", "America/Argentina/Buenos_Aires"}, {"chile", "America/Santiago"},
                {"peru", "America/Lima"}, {"colombia", "America/Bogota"}, {"australia", "Australia/Sydney"}, {"sydney", "Australia/Sydney"},
                {"melbourne", "Australia/Melbourne"}, {"perth", "Australia/Perth"}, {"new zealand", "Pacific/Auckland"}, {"auckland", "Pacific/Auckland"},
                {"guam", "Pacific/Guam"}, {"utc", "UTC"}, {"gmt", "GMT"}
        };
        for (String[] x : p) PLACES.put(x[0], x[1]);
    }

    static ZoneId findZone(String place) {
        String p = place.trim().toLowerCase(L).replaceAll("^(the|in)\\s+", "").replaceAll("[?.!]+$", "").trim();
        String id = PLACES.get(p);
        if (id == null) {
            String u = p.replace(' ', '_');
            for (String z : ZoneId.getAvailableZoneIds()) {
                String city = z.substring(z.lastIndexOf('/') + 1).toLowerCase(L);
                if (city.equals(u)) { id = z; break; }
            }
        }
        try { return id == null ? null : ZoneId.of(id); } catch (Exception e) { return null; }
    }

    // ------------------------------------------------------------------ holidays
    public static LocalDate easter(int y) {
        int a = y % 19, b = y / 100, c = y % 100, d = b / 4, e = b % 4, f = (b + 8) / 25, g = (b - f + 1) / 3,
                h = (19 * a + b - d - g + 15) % 30, i = c / 4, k = c % 4, l = (32 + 2 * e + 2 * i - h - k) % 7,
                m = (a + 11 * h + 22 * l) / 451, month = (h + l - 7 * m + 114) / 31, day = ((h + l - 7 * m + 114) % 31) + 1;
        return LocalDate.of(y, month, day);
    }

    /** Holidays for a year, in date order. */
    public static LinkedHashMap<String, LocalDate> holidays(int y, boolean ph) {
        LinkedHashMap<String, LocalDate> m = new LinkedHashMap<>();
        m.put("New Year's Day", LocalDate.of(y, 1, 1));
        m.put("Valentine's Day", LocalDate.of(y, 2, 14));
        if (ph) m.put("EDSA People Power Anniversary", LocalDate.of(y, 2, 25));
        LocalDate e = easter(y);
        if (ph) { m.put("Maundy Thursday", e.minusDays(3)); }
        m.put("Good Friday", e.minusDays(2));
        if (ph) m.put("Black Saturday", e.minusDays(1));
        m.put("Easter Sunday", e);
        if (ph) m.put("Araw ng Kagitingan (Day of Valor)", LocalDate.of(y, 4, 9));
        m.put("Labor Day", ph ? LocalDate.of(y, 5, 1) : LocalDate.of(y, 9, 1).with(TemporalAdjusters.firstInMonth(DayOfWeek.MONDAY)));
        m.put("Mother's Day", LocalDate.of(y, 5, 1).with(TemporalAdjusters.dayOfWeekInMonth(2, DayOfWeek.SUNDAY)));
        if (ph) m.put("Philippine Independence Day", LocalDate.of(y, 6, 12));
        m.put("Father's Day", LocalDate.of(y, 6, 1).with(TemporalAdjusters.dayOfWeekInMonth(3, DayOfWeek.SUNDAY)));
        if (!ph) m.put("US Independence Day", LocalDate.of(y, 7, 4));
        if (ph) m.put("Ninoy Aquino Day", LocalDate.of(y, 8, 21));
        if (ph) m.put("National Heroes Day", LocalDate.of(y, 8, 31).with(TemporalAdjusters.lastInMonth(DayOfWeek.MONDAY)));
        m.put("Halloween", LocalDate.of(y, 10, 31));
        m.put("All Saints' Day", LocalDate.of(y, 11, 1));
        m.put("All Souls' Day", LocalDate.of(y, 11, 2));
        if (!ph) m.put("Thanksgiving (US)", LocalDate.of(y, 11, 1).with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY)));
        if (ph) m.put("Bonifacio Day", LocalDate.of(y, 11, 30));
        if (ph) m.put("Feast of the Immaculate Conception", LocalDate.of(y, 12, 8));
        if (ph) m.put("Simbang Gabi starts", LocalDate.of(y, 12, 16));
        m.put("Christmas Eve", LocalDate.of(y, 12, 24));
        m.put("Christmas Day", LocalDate.of(y, 12, 25));
        if (ph) m.put("Rizal Day", LocalDate.of(y, 12, 30));
        m.put("New Year's Eve", LocalDate.of(y, 12, 31));
        return m;
    }

    static String holidayOn(LocalDate d, boolean ph) {
        for (Map.Entry<String, LocalDate> e : holidays(d.getYear(), ph).entrySet()) if (e.getValue().equals(d)) return e.getKey();
        return null;
    }

    private static final String[][] HOLIDAY_WORDS = {
            {"christmas eve", "Christmas Eve"}, {"christmas", "Christmas Day"}, {"pasko", "Christmas Day"}, {"xmas", "Christmas Day"},
            {"new year's eve", "New Year's Eve"}, {"new years eve", "New Year's Eve"}, {"new year", "New Year's Day"},
            {"valentine", "Valentine's Day"}, {"easter", "Easter Sunday"}, {"good friday", "Good Friday"}, {"holy week", "Maundy Thursday"},
            {"halloween", "Halloween"}, {"undas", "All Saints' Day"}, {"all saints", "All Saints' Day"}, {"mother's day", "Mother's Day"},
            {"mothers day", "Mother's Day"}, {"father's day", "Father's Day"}, {"fathers day", "Father's Day"},
            {"independence day", "Philippine Independence Day"}, {"rizal day", "Rizal Day"}, {"bonifacio day", "Bonifacio Day"},
            {"heroes day", "National Heroes Day"}, {"labor day", "Labor Day"}, {"labour day", "Labor Day"}, {"thanksgiving", "Thanksgiving (US)"},
            {"simbang gabi", "Simbang Gabi starts"}
    };

    // ------------------------------------------------------------------ date parsing
    private static final Pattern ISO = Pattern.compile("\\b(\\d{4})-(\\d{1,2})-(\\d{1,2})\\b");
    private static final Pattern MDY = Pattern.compile("\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\.?\\s+(\\d{1,2})(?:st|nd|rd|th)?(?:,?\\s+(\\d{3,4}))?\\b");
    private static final Pattern DMY = Pattern.compile("\\b(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?(jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\\.?(?:,?\\s+(\\d{3,4}))?\\b");
    private static final Pattern SLASH = Pattern.compile("\\b(\\d{1,2})/(\\d{1,2})/(\\d{2,4})\\b");
    private static final Pattern REL = Pattern.compile("\\bin\\s+(\\d+)\\s+(day|days|week|weeks|month|months|year|years)\\b");
    private static final Pattern NEXT_DOW = Pattern.compile("\\b(next|this|last)\\s+(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b");

    private static int month(String m) {
        String[] ms = {"jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec"};
        String k = m.substring(0, 3);
        for (int i = 0; i < 12; i++) if (ms[i].equals(k)) return i + 1;
        return 1;
    }

    /** Finds a date in the text, or null. Dates without a year mean the next time it comes around. */
    static LocalDate parseDate(String t, LocalDate today, boolean ph) {
        Matcher m;
        try {
            if ((m = ISO.matcher(t)).find()) return LocalDate.of(Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)));
            if ((m = MDY.matcher(t)).find()) return withYear(today, month(m.group(1)), Integer.parseInt(m.group(2)), m.group(3));
            if ((m = DMY.matcher(t)).find()) return withYear(today, month(m.group(2)), Integer.parseInt(m.group(1)), m.group(3));
            if ((m = SLASH.matcher(t)).find()) {
                int y = Integer.parseInt(m.group(3)); if (y < 100) y += 2000;
                int a = Integer.parseInt(m.group(1)), b = Integer.parseInt(m.group(2));
                return a > 12 ? LocalDate.of(y, b, a) : LocalDate.of(y, a, b); // US style m/d unless impossible
            }
        } catch (Exception ignored) { return null; }
        if (t.matches(".*\\btomorrow\\b.*")) return today.plusDays(1);
        if (t.matches(".*\\byesterday\\b.*")) return today.minusDays(1);
        if (t.matches(".*\\bday after tomorrow\\b.*")) return today.plusDays(2);
        if ((m = REL.matcher(t)).find()) {
            int n = Integer.parseInt(m.group(1));
            String u = m.group(2);
            return u.startsWith("day") ? today.plusDays(n) : u.startsWith("week") ? today.plusWeeks(n) : u.startsWith("month") ? today.plusMonths(n) : today.plusYears(n);
        }
        if ((m = NEXT_DOW.matcher(t)).find()) {
            DayOfWeek d = DayOfWeek.valueOf(m.group(2).toUpperCase(L));
            if (m.group(1).equals("last")) return today.with(TemporalAdjusters.previous(d));
            return today.with(m.group(1).equals("next") ? TemporalAdjusters.next(d) : TemporalAdjusters.nextOrSame(d));
        }
        for (String[] h : HOLIDAY_WORDS) {
            if (t.contains(h[0])) {
                LocalDate d = holidays(today.getYear(), true).get(h[1]);
                if (d == null) d = holidays(today.getYear(), false).get(h[1]);
                if (d != null && d.isBefore(today)) {
                    LocalDate n = holidays(today.getYear() + 1, true).get(h[1]);
                    if (n == null) n = holidays(today.getYear() + 1, false).get(h[1]);
                    d = n;
                }
                return d;
            }
        }
        return null;
    }

    private static LocalDate withYear(LocalDate today, int mo, int d, String y) {
        if (y != null) return LocalDate.of(Integer.parseInt(y), mo, d);
        LocalDate x = LocalDate.of(today.getYear(), mo, d);
        return x.isBefore(today) ? x.plusYears(1) : x;
    }

    // ------------------------------------------------------------------ answers
    private static final Pattern TIME_IN = Pattern.compile("\\b(?:what(?:'s| is)? (?:the )?(?:time|date|day)|what time is it|time (?:is it )?now|current time)\\s+(?:is it\\s+)?(?:right now\\s+)?in\\s+([a-z .']+?)(?:\\s+(?:right )?now)?$");
    private static final Pattern NOW_TIME = Pattern.compile(".*\\b(what time is it|what's the time|whats the time|what is the time|current time|time now|time is it)\\b.*");
    private static final Pattern NOW_DATE = Pattern.compile(".*\\b(what(?:'s| is)? (?:the )?date|today's date|todays date|date today|what day is (?:it|today)|what(?:'s| is) today|what day of the week is (?:it|today)|anong petsa)\\b.*");
    private static final Pattern YEAR_NOW = Pattern.compile(".*\\bwhat year is it\\b.*");
    private static final Pattern MONTH_NOW = Pattern.compile(".*\\bwhat month is it\\b.*");
    private static final Pattern WEEKDAY_OF = Pattern.compile(".*\\bwhat day (?:of the week )?(?:is|was|will be|falls on|does)\\b.*|.*\\b(?:which|what) (?:week)?day (?:is|was)\\b.*");
    private static final Pattern UNTIL = Pattern.compile(".*\\b(how many days|how long|how many weeks)\\b.*\\b(until|till|til|before|to|left)\\b.*|.*\\bdays (?:until|till|to|left (?:until|till|before))\\b.*|.*\\bcountdown\\b.*");
    private static final Pattern SINCE = Pattern.compile(".*\\bhow (?:many days|long) (?:has it been )?(?:since|ago)\\b.*");
    private static final Pattern BETWEEN = Pattern.compile(".*\\bdays between\\b.*");
    private static final Pattern LEAP = Pattern.compile(".*\\bis (\\d{4}) (?:a )?leap year\\b.*|.*\\bleap year\\b.*");
    private static final Pattern CAL = Pattern.compile(".*\\b(show (?:me )?(?:the )?calendar|calendar (?:for|of)|this month'?s? calendar|open (?:the )?calendar|the calendar)\\b.*");
    private static final Pattern HOLIDAY_TODAY = Pattern.compile(".*\\b(holiday (?:today|tomorrow)|is (?:today|tomorrow) a holiday|any holiday|what holiday)\\b.*");
    private static final Pattern NEXT_HOLIDAY = Pattern.compile(".*\\b(next holiday|upcoming holidays?|holidays (?:this|next) month|list (?:of )?holidays)\\b.*");
    private static final Pattern WHEN_IS = Pattern.compile(".*\\bwhen is\\b.*");
    private static final Pattern WEEK_NO = Pattern.compile(".*\\bwhat week (?:number )?is it\\b.*|.*\\bweek number\\b.*");

    /** Returns a casual spoken answer, or null if this isn't a date/time question. */
    public static String tryAnswer(String raw, String region) {
        String t = raw.toLowerCase(L).replaceAll("[?!]+", "").replaceAll("\\s+", " ").trim();
        ZoneId z = zone(region);
        ZonedDateTime now = ZonedDateTime.now(z);
        LocalDate today = now.toLocalDate();
        boolean ph = philippines(region);
        Matcher m;

        if ((m = TIME_IN.matcher(t)).find()) {
            ZoneId other = findZone(m.group(1));
            if (other != null) {
                ZonedDateTime there = ZonedDateTime.now(other);
                long diffMin = Math.round(ChronoUnit.SECONDS.between(now.toLocalDateTime(), there.toLocalDateTime()) / 900.0) * 15;
                double hrs = Math.abs(diffMin) / 60.0;
                String hs = hrs == Math.floor(hrs) ? String.valueOf((long) hrs) : String.format(L, "%.1f", hrs);
                String rel = Math.abs(diffMin) < 1 ? "the same time as you"
                        : hs + (hrs == 1 ? " hour" : " hours") + (diffMin > 0 ? " ahead of you" : " behind you");
                return "In " + capital(m.group(1)) + " it's " + there.format(TIME) + " on " + there.format(DateTimeFormatter.ofPattern("EEEE, MMMM d", L))
                        + ", " + rel + ".";
            }
        }
        if (WEEKDAY_OF.matcher(t).matches()) {
            LocalDate d = parseDate(t, today, ph);
            if (d != null && !d.equals(today)) {
                String verb = d.isBefore(today) ? "was" : "is";
                return capital(d.format(DateTimeFormatter.ofPattern("MMMM d, yyyy", L))) + " " + verb + " a " + d.getDayOfWeek().getDisplayName(TextStyle.FULL, L) + ".";
            }
        }
        if (NOW_TIME.matcher(t).matches() && !t.contains(" in ")) {
            return "It's " + now.format(TIME) + " — " + now.format(FULL) + ".";
        }
        if (NOW_DATE.matcher(t).matches()) {
            String hol = holidayOn(today, ph);
            return "Today is " + now.format(FULL) + " here in " + country(region) + "." + (hol != null ? " And it's " + hol + "!" : "");
        }
        if (YEAR_NOW.matcher(t).matches()) return "It's " + today.getYear() + ".";
        if (MONTH_NOW.matcher(t).matches()) return "It's " + today.getMonth().getDisplayName(TextStyle.FULL, L) + " " + today.getYear() + ".";
        if (WEEK_NO.matcher(t).matches()) return "It's week " + today.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR) + " of " + today.getYear() + ".";
        if (BETWEEN.matcher(t).matches()) {
            String[] parts = t.split("\\band\\b");
            if (parts.length >= 2) {
                LocalDate a = parseDate(parts[0], today, ph), b = parseDate(parts[1], today, ph);
                if (a != null && b != null) return "There are " + Math.abs(ChronoUnit.DAYS.between(a, b)) + " days between them.";
            }
        }
        if (SINCE.matcher(t).matches()) {
            LocalDate d = parseDate(t, today.plusYears(5), ph); // allow past dates with a year
            if (d != null) {
                long days = ChronoUnit.DAYS.between(d, today);
                if (days >= 0) return "It's been " + days + " days since " + d.format(DateTimeFormatter.ofPattern("MMMM d, yyyy", L)) + ".";
            }
        }
        if (UNTIL.matcher(t).matches()) {
            LocalDate d = parseDate(t, today, ph);
            if (d != null) {
                long days = ChronoUnit.DAYS.between(today, d);
                if (days == 0) return "That's today!";
                if (days < 0) return "That was " + (-days) + " days ago.";
                String w = days >= 14 ? " That's about " + (days / 7) + " weeks." : "";
                return days + (days == 1 ? " day" : " days") + " to go, it's on " + d.format(FULL) + "." + w;
            }
        }
        if (LEAP.matcher(t).matches()) {
            Matcher y = Pattern.compile("(\\d{4})").matcher(t);
            int yr = y.find() ? Integer.parseInt(y.group(1)) : today.getYear();
            boolean leap = Year.isLeap(yr);
            return yr + (leap ? " is a leap year, so February has 29 days." : " isn't a leap year. February has 28 days.");
        }
        if (HOLIDAY_TODAY.matcher(t).matches()) {
            LocalDate d = t.contains("tomorrow") ? today.plusDays(1) : today;
            String h = holidayOn(d, ph);
            if (h != null) return (d.equals(today) ? "Yes, today is " : "Tomorrow is ") + h + ".";
            Map.Entry<String, LocalDate> next = nextHoliday(today, ph);
            return "Nope, no holiday " + (d.equals(today) ? "today" : "tomorrow") + ". The next one is " + next.getKey() + " on "
                    + next.getValue().format(DateTimeFormatter.ofPattern("EEEE, MMMM d", L)) + ".";
        }
        if (NEXT_HOLIDAY.matcher(t).matches()) {
            StringBuilder b = new StringBuilder("Coming up: ");
            int n = 0;
            for (int y = today.getYear(); y <= today.getYear() + 1 && n < 4; y++)
                for (Map.Entry<String, LocalDate> e : holidays(y, ph).entrySet())
                    if (!e.getValue().isBefore(today) && n < 4) {
                        if (n++ > 0) b.append("; ");
                        b.append(e.getKey()).append(" (").append(e.getValue().format(DateTimeFormatter.ofPattern("MMM d", L))).append(")");
                    }
            return b.append('.').toString();
        }
        if (WHEN_IS.matcher(t).matches()) {
            for (String[] h : HOLIDAY_WORDS) if (t.contains(h[0])) {
                LocalDate d = parseDate(h[0], today, ph);
                if (d != null) {
                    long days = ChronoUnit.DAYS.between(today, d);
                    return h[1] + " is on " + d.format(FULL) + (days == 0 ? ", that's today!" : ", " + days + " days from now.");
                }
            }
        }
        if (CAL.matcher(t).matches()) {
            LocalDate d = today;
            Matcher mm = Pattern.compile("\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*(?:\\s+(\\d{4}))?").matcher(t);
            if (mm.find() && !t.contains("this month")) d = LocalDate.of(mm.group(2) != null ? Integer.parseInt(mm.group(2)) : today.getYear(), month(mm.group(1)), 1);
            if (t.contains("next month")) d = today.plusMonths(1);
            return monthGrid(d, today, ph);
        }
        return null;
    }

    static Map.Entry<String, LocalDate> nextHoliday(LocalDate today, boolean ph) {
        for (int y = today.getYear(); y <= today.getYear() + 1; y++)
            for (Map.Entry<String, LocalDate> e : holidays(y, ph).entrySet()) if (e.getValue().isAfter(today)) return e;
        return null;
    }

    /** A small month calendar for the speech bubble; today is marked with [ ]. */
    public static String monthGrid(LocalDate any, LocalDate today, boolean ph) {
        LocalDate first = any.withDayOfMonth(1);
        StringBuilder b = new StringBuilder();
        b.append(first.getMonth().getDisplayName(TextStyle.FULL, L)).append(' ').append(first.getYear()).append('\n');
        b.append(" Su  Mo  Tu  We  Th  Fr  Sa\n");
        int pad = first.getDayOfWeek().getValue() % 7;
        for (int i = 0; i < pad; i++) b.append("    ");
        int len = first.lengthOfMonth();
        for (int d = 1; d <= len; d++) {
            LocalDate x = first.withDayOfMonth(d);
            String s = x.equals(today) ? "[" + (d < 10 ? " " : "") + d + "]" : (d < 10 ? "  " : " ") + d + " ";
            b.append(s);
            if ((pad + d) % 7 == 0) b.append('\n');
        }
        List<String> hs = new ArrayList<>();
        for (Map.Entry<String, LocalDate> e : holidays(first.getYear(), ph).entrySet())
            if (e.getValue().getMonth() == first.getMonth()) hs.add(e.getValue().getDayOfMonth() + " " + e.getKey());
        if (!hs.isEmpty()) b.append("\n\n").append(String.join(", ", hs));
        return b.toString().trim();
    }

    private static String capital(String s) {
        String[] w = s.trim().split("\\s+");
        StringBuilder b = new StringBuilder();
        for (String x : w) {
            if (x.isEmpty()) continue;
            if (b.length() > 0) b.append(' ');
            b.append(x.length() <= 3 && x.matches("(?i)us|uk|uae|la|ph|usa|utc|gmt") ? x.toUpperCase(L) : Character.toUpperCase(x.charAt(0)) + x.substring(1));
        }
        return b.toString();
    }
}
