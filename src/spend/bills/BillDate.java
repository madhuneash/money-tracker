package spend.bills;

import java.time.DateTimeException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The day something was bought, from the rows of a bill or an order page. The same rules as the phone
 * (BillDate.kt). Order pages show several dates: the one beside "Purchased" or "Ordered" wins, a delivery
 * date is only used when there is nothing better, and "return by" or "valid until" never is.
 */
public final class BillDate {
    private static final String MONTH = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?"
            + "|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)(?![a-z])";
    private static final String YEAR = "(?:[\\s,./'-]{1,3}(20\\d ?\\d|\\d\\d)(?![\\d:]))?";
    /** The reader sometimes adds spaces inside a date, as in "10/1 1 / 2026". */
    private static final Pattern NUMBERS = Pattern.compile(
            "(?<!\\d)(\\d ?\\d?) ?[/.-] ?(\\d ?\\d?) ?[/.-] ?(20 ?\\d ?\\d|\\d\\d)(?!\\d)");
    private static final Pattern YEAR_FIRST = Pattern.compile("(?<!\\d)(20\\d\\d)-(\\d\\d)-(\\d\\d)(?!\\d)");
    private static final Pattern DAY_MONTH = Pattern.compile(
            "(?i)(?<![\\da-z])([\\dOo]{1,2}) ?(?:st|nd|rd|th)?[\\s,./-]{0,2}(?:of )?" + MONTH + "\\.?" + YEAR);
    private static final Pattern MONTH_DAY = Pattern.compile(
            "(?i)(?<![a-z])" + MONTH + "\\.? ([\\dOo]{1,2})(?:st|nd|rd|th)?(?![\\d:/.])" + YEAR);
    private static final Pattern BOUGHT = Pattern.compile(
            "(?i)\\b(purchased?|ordered|order (placed|date)|placed|bought)\\b");
    private static final Pattern DATED = Pattern.compile("(?i)\\b(paid|date|dated|invoiced?)\\b");
    private static final Pattern DELIVERED = Pattern.compile(
            "(?i)\\b(deliver\\w*|arriv\\w*|collect\\w*|di?e?spatch\\w*|estimated)\\b");
    private static final Pattern NOT_BOUGHT = Pattern.compile("(?i)\\b(returns?|returned|refund\\w*|expir\\w*|valid"
            + "|until|due|before|by|warranty|guarantee\\w*|since)\\b");
    private static final String MONTHS = "janfebmaraprmayjunjulaugsepoctnovdec";

    /** A year of 0 means none was printed. */
    private record Found(int at, int end, int year, int month, int day) {}

    private BillDate() {}

    public static String find(List<String> rows, LocalDate today) {
        LocalDate best = null;
        int bestRank = 9;
        for (int i = 0; i < rows.size(); i++) {
            String row = rows.get(i);
            int from = 0;
            for (Found f : found(row)) {
                if (f.at() < from) continue;
                String before = row.substring(from, f.at());
                from = f.end();
                String above = before.chars().anyMatch(Character::isLetter) || i == 0 ? "" : rows.get(i - 1);
                // A label on the row above counts, but not a whole sentence that happens to end there.
                String label = above.isBlank() || above.trim().split("\\s+").length > 3 ? before : above;
                if (NOT_BOUGHT.matcher(label).find()) continue;
                boolean delivered = DELIVERED.matcher(label).find();
                boolean bought = !delivered && BOUGHT.matcher(label).find(), dated = !delivered && DATED.matcher(label).find();
                if (f.year() == 0 && !bought && !dated) continue;
                int rank = delivered ? 5 : (bought ? 0 : dated ? 2 : 4) + (f.year() > 0 || !(bought || dated) ? 0 : 1);
                LocalDate day = day(f, today);
                if (day != null && rank < bestRank) {
                    best = day;
                    bestRank = rank;
                }
            }
        }
        return best == null ? "" : best.toString();
    }

    private static List<Found> found(String row) {
        List<Found> out = new ArrayList<>();
        for (Matcher m = NUMBERS.matcher(row); m.find();)
            out.add(new Found(m.start(), m.end(), year(m.group(3)), number(m.group(2)), number(m.group(1))));
        for (Matcher m = YEAR_FIRST.matcher(row); m.find();)
            out.add(new Found(m.start(), m.end(), number(m.group(1)), number(m.group(2)), number(m.group(3))));
        for (Matcher m = DAY_MONTH.matcher(row); m.find();)
            out.add(new Found(m.start(), m.end(), year(m.group(3)), month(m.group(2)), number(m.group(1))));
        for (Matcher m = MONTH_DAY.matcher(row); m.find();)
            out.add(new Found(m.start(), m.end(), year(m.group(3)), month(m.group(1)), number(m.group(2))));
        out.sort(Comparator.comparingInt(Found::at));
        return out;
    }

    private static int number(String s) {
        return Integer.parseInt(s.replace(" ", "").replace('O', '0').replace('o', '0'));
    }

    private static int year(String s) {
        if (s == null) return 0;
        int year = number(s);
        return year < 100 ? 2000 + year : year;
    }

    private static int month(String name) {
        return MONTHS.indexOf(name.toLowerCase(Locale.UK).substring(0, 3)) / 3 + 1;
    }

    /** Reference numbers can look like dates, so only believable ones count. With no year, it is the last such day. */
    private static LocalDate day(Found f, LocalDate today) {
        LocalDate last = today.plusDays(1);
        try {
            if (f.year() > 0) {
                LocalDate day = LocalDate.of(f.year(), f.month(), f.day());
                return day.getYear() >= 2015 && !day.isAfter(last) ? day : null;
            }
            LocalDate day = LocalDate.of(last.getYear(), f.month(), f.day());
            return day.isAfter(last) ? LocalDate.of(last.getYear() - 1, f.month(), f.day()) : day;
        } catch (DateTimeException notADate) {
            return null;
        }
    }
}
