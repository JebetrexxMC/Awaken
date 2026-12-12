package ai.awaken.waken.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Offline math engine: expression evaluator (recursive descent), equation solver,
 * numeric derivative/integral, number theory helpers. Works without internet or an LLM.
 */
public final class MathEngine {
    private MathEngine() {}

    public static class MathException extends RuntimeException {
        public MathException(String m) { super(m); }
    }


    /** Try to handle a natural-language math request. Returns null if it isn't math. */
    public static String tryAnswer(String input) {
        String t = input.trim().toLowerCase(Locale.ROOT).replace("×", "*").replace("÷", "/").replace("−", "-");
        t = t.replaceAll("[?]+$", "").trim();
        String table = timesTable(t);
        if (table != null) return table;
        String spoken = spokenMath(t);
        if (spoken != null) return spoken;
        try {
            Matcher m;
            if ((m = Pattern.compile("^(?:solve|find x(?: in| for)?|root(?:s)? of)\\s*:?\\s*(.+)$").matcher(t)).find()) {
                return solve(m.group(1));
            }
            if ((m = Pattern.compile("^(?:derivative|differentiate|d/dx)(?: of)?\\s+(.+?)(?:\\s+at\\s+x\\s*=\\s*(.+))?$").matcher(t)).find()) {
                String f = m.group(1);
                if (m.group(2) == null) return "Numeric derivative needs a point, e.g. \"derivative of x^3 at x=2\".";
                double x0 = eval(m.group(2), 0);
                double d = derivative(f, x0);
                return "d/dx [" + f + "] at x = " + fmt(x0) + " ≈ " + fmt(d);
            }
            if ((m = Pattern.compile("^(?:integrate|integral(?: of)?)\\s+(.+?)\\s+from\\s+(.+?)\\s+to\\s+(.+)$").matcher(t)).find()) {
                double a = eval(m.group(2), 0), b = eval(m.group(3), 0);
                double r = integrate(m.group(1), a, b);
                return "∫ " + m.group(1) + " dx from " + fmt(a) + " to " + fmt(b) + " ≈ " + fmt(r);
            }
            if ((m = Pattern.compile("^(?:is\\s+)?(\\d+)\\s+(?:a\\s+)?prime$|^is\\s+(\\d+)\\s+prime$").matcher(t)).find()) {
                long n = Long.parseLong(m.group(1) != null ? m.group(1) : m.group(2));
                return isPrime(n) ? n + " is prime." : n + " is not prime (" + factorString(n) + ").";
            }
            if ((m = Pattern.compile("^(?:factor|factorize|prime factors of)\\s+(\\d+)$").matcher(t)).find()) {
                long n = Long.parseLong(m.group(1));
                return n + " = " + factorString(n);
            }
            if ((m = Pattern.compile("^(?:gcd|hcf)\\s*(?:of)?\\s*(\\d+)\\s*(?:,|and)\\s*(\\d+)$").matcher(t)).find()) {
                long a = Long.parseLong(m.group(1)), b = Long.parseLong(m.group(2));
                return "gcd(" + a + ", " + b + ") = " + gcd(a, b);
            }
            if ((m = Pattern.compile("^(?:lcm)\\s*(?:of)?\\s*(\\d+)\\s*(?:,|and)\\s*(\\d+)$").matcher(t)).find()) {
                long a = Long.parseLong(m.group(1)), b = Long.parseLong(m.group(2));
                return "lcm(" + a + ", " + b + ") = " + (a / gcd(a, b) * b);
            }
            if ((m = Pattern.compile("^(\\d+(?:\\.\\d+)?)\\s*%\\s*of\\s*(\\d+(?:\\.\\d+)?)$").matcher(t)).find()) {
                double p = Double.parseDouble(m.group(1)), v = Double.parseDouble(m.group(2));
                return fmt(p) + "% of " + fmt(v) + " = " + fmt(p * v / 100.0);
            }
            String e = t.replaceFirst("^(?:what(?:'s| is)|calculate|compute|evaluate|eval|calc|how much is)\\s+", "");
            if (e.contains("=") && e.contains("x")) return solve(e);
            if (looksLikeExpression(e)) {
                double r = eval(e, 0);
                return e + " = " + fmt(r);
            }
        } catch (MathException | NumberFormatException ex) {
            return null;
        }
        return null;
    }

    // ---------- conversational arithmetic (v1.6) ----------

    private static final Pattern LEAD = Pattern.compile("^(?:hey|hi|hello|yo|um+|uh+|erm|so|okay|ok|well|oh|awaken|waken|a wake in|awake in"
            + "|please|pls|plz|can you|could you|would you|will you|can u|tell me|do you know|quick question|i want to know|i wanna know"
            + "|help me|what(?:'s| is| are| does| do)?|whats|wat|how much(?: is| does| do)?|how many is|calculate|calc|compute|evaluate|eval"
            + "|work out|figure out|solve|find|answer|math|the answer (?:to|of|for)|the result of|result of)\\b[\\s,:!.]*");
    private static final Pattern TRAIL = Pattern.compile("[\\s,]*(?<![a-z])(?:equals?(?: to)?|equal to|is equal to|=+|is|are|makes?|gives?|what|please|pls"
            + "|then|the answer|answer|again|awaken|for me|now|right|huh|exactly|yeah|ok|okay)(?![a-z])[\\s?.!]*$");

    /**
     * Understands everyday arithmetic the way people say it out loud and answers it directly, so the
     * chat model can never get it wrong: "1+1", "2+2 equals?", "what's 2 + 2 =", "hey Awaken 7 times 8",
     * "is 2+2 equal to 4", "sum of 2 and 3", "subtract 3 from 10", "what's 15% of 200", "half of 90".
     * Returns a reply with an expression tag, or null when it isn't arithmetic.
     */
    public static String chat(String input) {
        if (input == null) return null;
        String t = prep(input);
        if (t.isEmpty() || !t.matches(".*\\d.*")) return null;

        // checking an answer: "is 2+2 equal to 4", "2+2=5?", "does 3 times 3 make 9"
        Matcher m = Pattern.compile("^(?:is|does|do|so)?\\s*(.+?)\\s*(?:=+|equals?(?: to)?|is equal to|equal to|is|makes?|gives?)\\s*(-?[\\d.]+)$").matcher(t);
        if (m.find()) {
            String lhs = toExpr(m.group(1));
            if (lhs != null) {
                try {
                    double v = eval(lhs, 0), claim = Double.parseDouble(m.group(2));
                    String shown = display(m.group(1), lhs) + " = " + fmt(v);
                    return Math.abs(v - claim) < 1e-9 * Math.max(1, Math.abs(v))
                            ? "[happy] Yep! " + shown + "."
                            : "[thinking] Hmm, not quite... " + shown + ", not " + fmt(claim) + ".";
                } catch (RuntimeException ignored) {}
            }
        }
        String e = toExpr(t);
        if (e == null) return null;
        double v;
        try { v = eval(e, 0); } catch (RuntimeException ex) { return null; }
        String shown = display(t, e) + " = " + fmt(v);
        if (Double.isNaN(v) || Double.isInfinite(v)) return "[thinking] Hmm, " + pretty(e) + " doesn't have an answer... you can't divide by zero.";
        String[] lead = {"", "Easy! ", "Mm, ", "That's ", "Okay, "};
        String l = lead[(int) (Math.random() * lead.length)];
        return "[happy] " + l + shown + ".";
    }

    /** Lower-case, unify symbols, spoken numbers to digits, strip wake words, fillers and "equals?" endings. */
    static String prep(String input) {
        String t = input.toLowerCase(Locale.ROOT).trim()
                .replace("×", "*").replace("✕", "*").replace("·", "*").replace("÷", "/").replace("−", "-").replace("–", "-")
                .replace("’", "'").replaceAll("[\"“”]", "");
        t = wordsToDigits(t.replaceAll("([a-z])([?!.,]+)(\\s|$)", "$1 $2$3")).replaceAll("\\s+([?!.,])", "$1");
        String prev;
        do {
            prev = t;
            t = LEAD.matcher(t).replaceFirst("").trim();
            t = TRAIL.matcher(t).replaceFirst("").trim();
            t = t.replaceAll("^[,.!?:\\s]+|[,.!?\\s]+$", "").trim();
        } while (!t.equals(prev) && !t.isEmpty());
        return t;
    }

    /** Turns a spoken arithmetic phrase into an evaluable expression, or null if anything isn't math. */
    static String toExpr(String s) {
        Matcher m;
        String n = "(-?\\d+(?:\\.\\d+)?)";
        if ((m = Pattern.compile("^(?:the )?sum of " + n + " (?:and|plus|\\+) " + n + "$").matcher(s)).find()) return m.group(1) + "+" + m.group(2);
        if ((m = Pattern.compile("^add " + n + " (?:and|to|plus|with|\\+) " + n + "$").matcher(s)).find()) return m.group(1) + "+" + m.group(2);
        if ((m = Pattern.compile("^subtract " + n + " from " + n + "$").matcher(s)).find()) return m.group(2) + "-" + m.group(1);
        if ((m = Pattern.compile("^take (?:away )?" + n + " from " + n + "$").matcher(s)).find()) return m.group(2) + "-" + m.group(1);
        if ((m = Pattern.compile("^(?:the )?difference (?:between|of) " + n + " and " + n + "$").matcher(s)).find()) return m.group(1) + "-" + m.group(2);
        if ((m = Pattern.compile("^(?:the )?product of " + n + " and " + n + "$").matcher(s)).find()) return m.group(1) + "*" + m.group(2);
        if ((m = Pattern.compile("^multiply " + n + " (?:by|and|with|times) " + n + "$").matcher(s)).find()) return m.group(1) + "*" + m.group(2);
        if ((m = Pattern.compile("^(?:the )?quotient of " + n + " and " + n + "$").matcher(s)).find()) return m.group(1) + "/" + m.group(2);
        if ((m = Pattern.compile("^divide " + n + " (?:by|into) " + n + "$").matcher(s)).find()) return m.group(1) + "/" + m.group(2);
        if ((m = Pattern.compile("^" + n + " ?(?:%|percent|per cent) of " + n + "$").matcher(s)).find()) return m.group(1) + "*" + m.group(2) + "/100";
        if ((m = Pattern.compile("^half (?:of )?" + n + "$").matcher(s)).find()) return m.group(1) + "/2";
        if ((m = Pattern.compile("^(?:double|twice) " + n + "$").matcher(s)).find()) return "2*" + m.group(1);
        if ((m = Pattern.compile("^(?:the )?square of " + n + "$").matcher(s)).find()) return m.group(1) + "^2";
        String e = s.replaceAll("\\b(?:the )?square root of (\\d+(?:\\.\\d+)?)", "sqrt($1)")
                .replaceAll("\\b(?:the )?cube root of (\\d+(?:\\.\\d+)?)", "cbrt($1)")
                .replaceAll("(\\d)\\s+squared\\b", "$1^2").replaceAll("(\\d)\\s+cubed\\b", "$1^3")
                .replaceAll("\\bto the power of\\b|\\bto the power\\b|\\bto the\\b|\\braised to(?: the power of)?\\b|\\bpower\\b", "^")
                .replaceAll("\\bmultiplied by\\b|\\btimes\\b|\\bmultiply\\b", "*")
                .replaceAll("(\\d|\\))\\s*x\\s*(\\d|\\()", "$1*$2").replaceAll("(\\d|\\))\\s*x\\s*(\\d|\\()", "$1*$2")
                .replaceAll("\\bdivided by\\b|\\bdivide by\\b|\\bover\\b", "/")
                .replaceAll("\\bplus\\b|\\badd\\b|\\band\\b", "+").replaceAll("\\bminus\\b|\\bless\\b|\\bsubtract\\b", "-")
                .replaceAll("\\bmod(?:ulo)?\\b", "%").replaceAll("\\bpercent\\b", "%")
                .replaceAll("\\s+", " ").trim();
        if (!e.matches(".*[+\\-*/^%]\\s*[\\d(].*|.*(sqrt|cbrt)\\(.*")) return null;      // needs a real operation
        if (e.matches("^-?\\d+(\\.\\d+)?$")) return null;
        String letters = e.replaceAll("(sqrt|cbrt|pi)", "");
        if (letters.matches(".*[a-z].*")) return null;                                  // words left: not arithmetic
        if (e.matches("^\\d{1,4}-\\d{1,2}(-\\d{1,4})?$") && !s.contains("minus")) return null; // a date like 12-25
        return e;
    }

    /** What to show for the question: "15% of 200", "half of 90", "√144", otherwise the tidied expression. */
    static String display(String said, String e) {
        Matcher m = Pattern.compile("^(-?[\\d.]+) ?(?:%|percent|per cent) of (-?[\\d.]+)$").matcher(said);
        if (m.find()) return m.group(1) + "% of " + m.group(2);
        if ((m = Pattern.compile("^half (?:of )?(-?[\\d.]+)$").matcher(said)).find()) return "half of " + m.group(1);
        if ((m = Pattern.compile("^(?:double|twice) (-?[\\d.]+)$").matcher(said)).find()) return "double " + m.group(1);
        return pretty(e).replaceAll("sqrt\\(([^()]*)\\)", "√$1").replaceAll("cbrt\\(([^()]*)\\)", "∛$1");
    }

    /** "1+1" -> "1 + 1", "7*8" -> "7 × 8", "100/4" -> "100 ÷ 4" (for the bubble; Voice reads symbols as words). */
    static String pretty(String e) {
        return e.replaceAll("\\s+", "").replaceAll("(?<=[\\d)])([+*/^%])", " $1 ").replaceAll("(?<=[\\d)])-", " - ")
                .replace("*", "×").replace("/", "÷").replaceAll("\\s+", " ").trim();
    }

    // ---------- multiplication & spoken math ----------
    private static final String[] ONES = {"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
            "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen"};
    private static final String[] TENS = {"", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"};

    /** "two hundred and fifty six" -> "256" inside a sentence. */
    public static String wordsToDigits(String t) {
        String[] w = t.replaceAll("(?<=[a-z])-(?=[a-z])", " ").trim().split("\\s+");
        StringBuilder out = new StringBuilder();
        long total = 0, cur = 0; boolean inNum = false;
        for (String x : w) {
            int v = -1;
            for (int i = 0; i < ONES.length; i++) if (ONES[i].equals(x)) v = i;
            for (int i = 2; i < TENS.length; i++) if (TENS[i].equals(x)) v = i * 10;
            if (v >= 0) { cur += v; inNum = true; continue; }
            if (inNum && x.equals("hundred")) { cur *= 100; continue; }
            if (inNum && (x.equals("thousand") || x.equals("million") || x.equals("billion"))) {
                long mul = x.equals("thousand") ? 1000L : x.equals("million") ? 1_000_000L : 1_000_000_000L;
                total += cur * mul; cur = 0; continue;
            }
            if (inNum && x.equals("and")) continue;
            if (inNum) { out.append(total + cur).append(' '); total = 0; cur = 0; inNum = false; }
            out.append(x).append(' ');
        }
        if (inNum) out.append(total + cur);
        return out.toString().trim();
    }

    /** "multiplication table of 7", "7 times table", "times table for 12 up to 20". */
    static String timesTable(String t) {
        Matcher m = Pattern.compile("(?:multiplication|times) table (?:of|for) (\\w+)(?: (?:up )?to (\\w+))?|(\\w+) times table(?: (?:up )?to (\\w+))?").matcher(wordsToDigits(t));
        if (!m.find()) return null;
        String ns = m.group(1) != null ? m.group(1) : m.group(3);
        String up = m.group(2) != null ? m.group(2) : m.group(4);
        if (ns == null || !ns.matches("\\d+")) return null;
        long n = Long.parseLong(ns);
        int to = up != null && up.matches("\\d+") ? Math.min(30, Integer.parseInt(up)) : 12;
        StringBuilder b = new StringBuilder("Times table of " + n + ":\n");
        for (int i = 1; i <= to; i++) b.append(n).append(" × ").append(i).append(" = ").append(n * i).append(i < to ? "\n" : "");
        return b.toString();
    }

    /** Natural spoken arithmetic: "what's twelve times seven", "multiply 23 by 4", "7 x 8", "100 divided by 8". */
    static String spokenMath(String t) {
        String s = wordsToDigits(t)
                .replaceFirst("^(?:hey |um |uh |so |okay |ok )*(?:awaken[, ]+)?", "")
                .replaceFirst("^(?:can you |could you |please |pls )*(?:tell me )?(?:what(?:'s| is)|whats|calculate|compute|how much is|solve)\\s+", "")
                .replaceAll("[?.!]+$", "").trim();
        Matcher m = Pattern.compile("^multiply (-?[\\d.]+) (?:by|and|with|times) (-?[\\d.]+)$").matcher(s);
        if (m.find()) return mulLine(m.group(1), m.group(2));
        m = Pattern.compile("^(?:the )?product of (-?[\\d.]+) and (-?[\\d.]+)$").matcher(s);
        if (m.find()) return mulLine(m.group(1), m.group(2));
        m = Pattern.compile("^(-?[\\d.]+)\\s*(?:times|multiplied by|x|\\*)\\s*(-?[\\d.]+)$").matcher(s);
        if (m.find()) return mulLine(m.group(1), m.group(2));
        if (!s.matches(".*\\d.*")) return null;
        String e = s.replaceAll("\\bsquare root of (\\d+(?:\\.\\d+)?)", "sqrt($1)")
                .replaceAll("\\bcube root of (\\d+(?:\\.\\d+)?)", "cbrt($1)")
                .replaceAll("(\\d)\\s+squared\\b", "$1^2").replaceAll("(\\d)\\s+cubed\\b", "$1^3")
                .replaceAll("\\bto the power of\\b|\\bto the\\b|\\braised to\\b", "^")
                .replaceAll("\\bmultiplied by\\b|\\btimes\\b", "*")
                .replaceAll("(\\d)\\s*x\\s*(\\d)", "$1*$2")
                .replaceAll("\\bdivided by\\b|\\bover\\b", "/")
                .replaceAll("\\bplus\\b|\\badd\\b", "+").replaceAll("\\bminus\\b|\\bsubtract\\b", "-")
                .replaceAll("\\bmod(?:ulo)?\\b", "%").trim();
        if (e.equals(s) || e.matches(".*[a-z]{3,}.*") && !e.matches(".*(sqrt|cbrt).*")) return null;
        try {
            if (!looksLikeExpression(e)) return null;
            return e + " = " + fmt(eval(e, 0));
        } catch (RuntimeException ex) { return null; }
    }

    private static String mulLine(String a, String b) {
        double x = Double.parseDouble(a), y = Double.parseDouble(b);
        return fmt(x) + " times " + fmt(y) + " is " + fmt(x * y) + ".";
    }

    static boolean looksLikeExpression(String e) {
        if (!e.matches(".*\\d.*") && !e.contains("pi")) return false;
        if (!e.matches(".*[+\\-*/^!%()].*") && !e.matches(".*(sqrt|sin|cos|tan|log|ln|exp|abs|fact).*")) return false;
        return e.replaceAll("(sqrt|cbrt|sin|cos|tan|asin|acos|atan|ln|log2|log|abs|exp|floor|ceil|round|pi|fact|mod)", "")
                .matches("[0-9x+\\-*/^%().,!\\s e]*");
    }

    // ---------- equation solving ----------
    public static String solve(String eq) {
        eq = eq.replace(" ", "");
        String lhs = eq, rhs = "0";
        if (eq.contains("=")) { String[] p = eq.split("=", 2); lhs = p[0]; rhs = p[1]; }
        final String f = "(" + lhs + ")-(" + rhs + ")";
        // Quadratic closed form if it is a polynomial of degree <= 2
        double c0 = eval(f, 0), c1p = eval(f, 1), c1m = eval(f, -1);
        double a = (c1p + c1m) / 2 - c0, b = (c1p - c1m) / 2, c = c0;
        boolean poly2 = Math.abs(eval(f, 2) - (4 * a + 2 * b + c)) < 1e-9 && Math.abs(eval(f, 3.5) - (a * 12.25 + b * 3.5 + c)) < 1e-9;
        if (poly2) {
            if (Math.abs(a) < 1e-12) {
                if (Math.abs(b) < 1e-12) return Math.abs(c) < 1e-12 ? "Every x is a solution." : "No solution.";
                return "Linear equation: " + fmt(b) + "x + " + fmt(c) + " = 0  →  x = " + fmt(-c / b);
            }
            double disc = b * b - 4 * a * c;
            String head = "Quadratic: " + fmt(a) + "x² + " + fmt(b) + "x + " + fmt(c) + " = 0, discriminant Δ = " + fmt(disc) + ". ";
            if (disc > 1e-12) {
                double s = Math.sqrt(disc);
                return head + "x₁ = " + fmt((-b + s) / (2 * a)) + ", x₂ = " + fmt((-b - s) / (2 * a));
            } else if (Math.abs(disc) <= 1e-12) {
                return head + "Double root x = " + fmt(-b / (2 * a));
            } else {
                double s = Math.sqrt(-disc);
                return head + "Complex roots x = " + fmt(-b / (2 * a)) + " ± " + fmt(s / (2 * a)) + "i";
            }
        }
        // General: scan for sign changes and refine with bisection
        List<Double> roots = new ArrayList<>();
        double prevX = -1000, prev = safe(f, prevX);
        int steps = 200000;
        double step = 2000.0 / steps;
        for (int i = 1; i <= steps && roots.size() < 8; i++) {
            double x = -1000 + i * step, y = safe(f, x);
            if (!Double.isNaN(prev) && !Double.isNaN(y)) {
                if (y == 0) addRoot(roots, x);
                else if (prev * y < 0) {
                    double r = bisect(f, prevX, x);
                    if (Math.abs(safe(f, r)) < 1e-6) addRoot(roots, r);
                }
            }
            prevX = x; prev = y;
        }
        if (roots.isEmpty()) return "I couldn't find a real root in [-1000, 1000].";
        StringBuilder sb = new StringBuilder("Real roots found: ");
        for (int i = 0; i < roots.size(); i++) { if (i > 0) sb.append(", "); sb.append("x ≈ ").append(fmt(roots.get(i))); }
        return sb.toString();
    }

    private static void addRoot(List<Double> roots, double r) {
        for (double x : roots) if (Math.abs(x - r) < 1e-6) return;
        roots.add(r);
    }

    private static double safe(String f, double x) {
        try { double v = eval(f, x); return Double.isInfinite(v) ? Double.NaN : v; } catch (MathException e) { return Double.NaN; }
    }

    private static double bisect(String f, double a, double b) {
        double fa = eval(f, a);
        for (int i = 0; i < 100; i++) {
            double m = (a + b) / 2, fm = eval(f, m);
            if (fa * fm <= 0) b = m; else { a = m; fa = fm; }
        }
        return (a + b) / 2;
    }

    public static double derivative(String f, double x) {
        double h = 1e-5 * Math.max(1, Math.abs(x));
        return (eval(f, x + h) - eval(f, x - h)) / (2 * h);
    }

    /** Composite Simpson's rule. */
    public static double integrate(String f, double a, double b) {
        int n = 2000;
        double h = (b - a) / n, s = eval(f, a) + eval(f, b);
        for (int i = 1; i < n; i++) s += eval(f, a + i * h) * (i % 2 == 0 ? 2 : 4);
        return s * h / 3;
    }

    // ---------- number theory ----------
    public static boolean isPrime(long n) {
        if (n < 2) return false;
        if (n % 2 == 0) return n == 2;
        for (long i = 3; i * i <= n; i += 2) if (n % i == 0) return false;
        return true;
    }
    public static long gcd(long a, long b) { return b == 0 ? Math.abs(a) : gcd(b, a % b); }
    public static String factorString(long n) {
        if (n < 2) return String.valueOf(n);
        StringBuilder sb = new StringBuilder();
        for (long p = 2; p * p <= n; p++) {
            int e = 0;
            while (n % p == 0) { n /= p; e++; }
            if (e > 0) { if (sb.length() > 0) sb.append(" × "); sb.append(p); if (e > 1) sb.append('^').append(e); }
        }
        if (n > 1) { if (sb.length() > 0) sb.append(" × "); sb.append(n); }
        return sb.toString();
    }

    public static String fmt(double d) {
        if (Double.isNaN(d)) return "undefined";
        if (Double.isInfinite(d)) return d > 0 ? "∞" : "-∞";
        if (Math.abs(d - Math.rint(d)) < 1e-10 && Math.abs(d) < 1e15) return String.valueOf((long) Math.rint(d));
        String s = String.format(Locale.US, "%.10g", d);
        if (s.contains("e")) return s;
        s = s.replaceAll("0+$", "");
        return s.endsWith(".") ? s.substring(0, s.length() - 1) : s;
    }

    // ---------- expression parser ----------
    public static double eval(String expr, double x) {
        Parser p = new Parser(expr.replace("π", "pi").replace(",", "").toLowerCase(Locale.ROOT), x);
        double v = p.parseExpr();
        p.skip();
        if (p.pos < p.s.length()) throw new MathException("Unexpected '" + p.s.charAt(p.pos) + "'");
        return v;
    }

    private static final class Parser {
        final String s; final double x; int pos = 0;
        Parser(String s, double x) { this.s = s; this.x = x; }
        void skip() { while (pos < s.length() && s.charAt(pos) == ' ') pos++; }
        boolean eat(char c) { skip(); if (pos < s.length() && s.charAt(pos) == c) { pos++; return true; } return false; }
        boolean eatWord(String w) {
            skip();
            if (s.startsWith(w, pos)) { pos += w.length(); return true; }
            return false;
        }

        double parseExpr() {
            double v = parseTerm();
            while (true) {
                if (eat('+')) v += parseTerm();
                else if (eat('-')) v -= parseTerm();
                else return v;
            }
        }
        double parseTerm() {
            double v = parseFactor();
            while (true) {
                skip();
                if (eat('*')) v *= parseFactor();
                else if (eat('/')) v /= parseFactor();
                else if (eatWord("mod")) v %= parseFactor();
                else if (pos < s.length() && s.charAt(pos) == '%' ) { pos++; v = v / 100.0; }
                else if (pos < s.length() && (s.charAt(pos) == '(' || s.charAt(pos) == 'x' || Character.isLetter(s.charAt(pos)))) v *= parseFactor(); // implicit multiplication
                else return v;
            }
        }
        double parseFactor() {
            if (eat('+')) return parseFactor();
            if (eat('-')) return -parseFactor();
            double base = parsePostfix();
            if (eat('^')) return Math.pow(base, parseFactor());
            return base;
        }
        double parsePostfix() {
            double v = parseAtom();
            while (eat('!')) v = factorial(v);
            return v;
        }
        double parseAtom() {
            skip();
            if (eat('(')) { double v = parseExpr(); if (!eat(')')) throw new MathException("Missing )"); return v; }
            int start = pos;
            if (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) {
                while (pos < s.length() && (Character.isDigit(s.charAt(pos)) || s.charAt(pos) == '.')) pos++;
                if (pos < s.length() && s.charAt(pos) == 'e' && pos + 1 < s.length() && (Character.isDigit(s.charAt(pos + 1)) || s.charAt(pos + 1) == '-')) {
                    pos++; if (s.charAt(pos) == '-') pos++;
                    while (pos < s.length() && Character.isDigit(s.charAt(pos))) pos++;
                }
                return Double.parseDouble(s.substring(start, pos));
            }
            if (pos < s.length() && Character.isLetter(s.charAt(pos))) {
                while (pos < s.length() && (Character.isLetterOrDigit(s.charAt(pos)))) pos++;
                String name = s.substring(start, pos);
                switch (name) {
                    case "x": return x;
                    case "pi": return Math.PI;
                    case "e": return Math.E;
                    case "tau": return Math.PI * 2;
                    case "phi": return (1 + Math.sqrt(5)) / 2;
                }
                double a = parseFactorArg();
                switch (name) {
                    case "sqrt": return Math.sqrt(a);
                    case "cbrt": return Math.cbrt(a);
                    case "sin": return Math.sin(a);
                    case "cos": return Math.cos(a);
                    case "tan": return Math.tan(a);
                    case "asin": return Math.asin(a);
                    case "acos": return Math.acos(a);
                    case "atan": return Math.atan(a);
                    case "sinh": return Math.sinh(a);
                    case "cosh": return Math.cosh(a);
                    case "tanh": return Math.tanh(a);
                    case "ln": return Math.log(a);
                    case "log": return Math.log10(a);
                    case "log2": return Math.log(a) / Math.log(2);
                    case "abs": return Math.abs(a);
                    case "exp": return Math.exp(a);
                    case "floor": return Math.floor(a);
                    case "ceil": return Math.ceil(a);
                    case "round": return Math.rint(a);
                    case "fact": return factorial(a);
                    case "deg": return Math.toDegrees(a);
                    case "rad": return Math.toRadians(a);
                    case "sind": return Math.sin(Math.toRadians(a));
                    case "cosd": return Math.cos(Math.toRadians(a));
                    case "tand": return Math.tan(Math.toRadians(a));
                }
                throw new MathException("Unknown function " + name);
            }
            throw new MathException("Unexpected input");
        }
        double parseFactorArg() {
            if (eat('(')) { double v = parseExpr(); if (!eat(')')) throw new MathException("Missing )"); return v; }
            return parseFactor();
        }
    }

    static double factorial(double v) {
        if (v < 0 || v != Math.floor(v)) throw new MathException("Factorial needs a non-negative integer");
        if (v > 170) return Double.POSITIVE_INFINITY;
        double r = 1; for (int i = 2; i <= v; i++) r *= i; return r;
    }
}
