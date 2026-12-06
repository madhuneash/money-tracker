package spend.statements;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Indian bank narrations carry UPI IDs, IFSC codes and reference numbers around the payee's name, such
 * as "UPI-SWIGGY-swiggy@icici-ICIC0000001-512345678901-ORDER". Only the words that say who was paid
 * and why are kept: UPI IDs (often a phone number or email) and bank codes are dropped, and long
 * numbers are masked later as everywhere else.
 */
public final class Narration {
    private static final Pattern PARTS = Pattern.compile("[-:/]+");
    private static final Pattern IFSC = Pattern.compile("[A-Z]{4}0[A-Z0-9]{6}");
    private static final Pattern NUMBERISH = Pattern.compile("[A-Za-z]{0,6}\\d{6,}[A-Za-z0-9]*");

    private Narration() { }

    public static String clean(String narration) {
        List<String> kept = new ArrayList<>();
        for (String part : PARTS.split(narration.strip())) {
            String p = part.strip();
            if (p.isEmpty() || p.contains("@") || p.contains("*") || IFSC.matcher(p).matches()
                    || NUMBERISH.matcher(p).matches()) continue;
            kept.add(p);
        }
        String out = String.join("-", kept).replaceAll("\\s+", " ").strip();
        return out.isEmpty() ? narration.strip() : out;
    }

    /**
     * Joins a narration that the statement wrapped over several lines. Lines are cut at a fixed width,
     * so a cut next to a separator joins without a space and any other cut joins with one.
     */
    public static String join(String first, String next) {
        if (first.isEmpty()) return next;
        boolean tight = first.matches(".*[-@./:]$") || next.matches("^[-@./:].*");
        return first + (tight ? "" : " ") + next;
    }
}
