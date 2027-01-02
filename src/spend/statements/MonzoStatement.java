package spend.statements;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the text of a Monzo statement PDF. Rows run newest first, and a row's description sits
 * on the lines around the line holding its date, amount and balance.
 */
public final class MonzoStatement {
    private static final Pattern ROW = Pattern.compile(
            "^(\\d\\d/\\d\\d/\\d{4})\\s+(?:(.*?)\\s+)?(-?[\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)$");
    /** Foreign currency notes and similar, which are not part of the payee's name. */
    private static final Pattern NOISE = Pattern.compile(
            "^(Amount: .*|[\\d.,-]+\\.?|This relates to a previous transaction)$");
    private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(java.time.format.ResolverStyle.STRICT);

    /** What a shop abroad charged: "Amount: EUR -45.00. Conversion rate: 1.17". */
    private static final Pattern FOREIGN = Pattern.compile("Amount: (?!GBP)([A-Z]{3}) -?([\\d,]+(?:\\.\\d\\d)?)(?![\\d,])");

    private record Line(LocalDate date, StringBuilder description, long pence, long balance, spend.money.Trips.Money foreign) {}

    public static boolean matches(String text) {
        return text.contains("monzo.com");
    }

    public static List<Csv.Row> parse(String text) {
        return read(text).rows();
    }

    /** The rows, and the balance before the oldest of them (rows run newest first). */
    public static Statements.Parsed read(String text) {
        List<Line> found = new ArrayList<>();
        List<String> before = new ArrayList<>();
        boolean table = false;
        Line open = null;                    // a row whose description continues underneath
        for (String line : text.split("\\R")) {
            line = line.strip();
            if (line.startsWith("Date Description")) {
                table = true;
                before.clear();
                continue;
            }
            if (line.contains("monzo.com")) table = false;
            if (!table || line.isEmpty()) continue;

            Matcher row = ROW.matcher(line);
            if (row.matches()) {
                String middle = row.group(2) == null ? "" : row.group(2).replaceAll("Amount: [A-Z]{3}.*$", "");
                List<String> parts = new ArrayList<>(before.subList(Math.max(0, before.size() - 3), before.size()));
                parts.add(middle);
                Line r = new Line(LocalDate.parse(row.group(1), FORMAT),
                        new StringBuilder(String.join(" ", parts)),
                        Csv.pence(row.group(3)), Csv.pence(row.group(4)), foreign(line));
                found.add(r);
                before.clear();
                open = unfinished(r.description()) ? r : null;
            } else if (!NOISE.matcher(line).matches()) {
                if (open != null) {
                    open.description().append(' ').append(line);
                    if (!unfinished(open.description())) open = null;
                } else before.add(line);
            }
        }
        if (found.isEmpty()) throw unreadable("no transactions found");
        check(text, found);

        Line oldest = found.get(found.size() - 1);
        return new Statements.Parsed(found.stream().map(r -> new Csv.Row(r.date(),
                r.description().toString().replaceAll("\\s+", " ").strip(), r.pence(), "", r.foreign())).toList(),
                oldest.balance() - oldest.pence());
    }

    private static spend.money.Trips.Money foreign(String line) {
        Matcher m = FOREIGN.matcher(line);
        return m.find() ? new spend.money.Trips.Money(m.group(1), Math.round(Double.parseDouble(m.group(2).replace(",", "")) * 100)) : null;
    }

    private static boolean unfinished(CharSequence description) {
        String d = description.toString().strip();
        return d.endsWith("Reference:")
                || d.chars().filter(c -> c == '(').count() > d.chars().filter(c -> c == ')').count();
    }

    /** Each balance must follow from the one before, and the rows must add up to the stated totals. */
    private static void check(String text, List<Line> found) {
        long in = 0, out = 0;
        for (int i = 0; i < found.size(); i++) {
            Line r = found.get(i);
            if (r.pence() > 0) in += r.pence();
            else out -= r.pence();
            if (i + 1 < found.size() && r.balance() - r.pence() != found.get(i + 1).balance())
                throw unreadable("the balances do not follow on around " + r.date());
        }
        int table = text.indexOf("Date Description");
        String summary = text.substring(0, Math.max(0, table));
        compare(summary, "-", out, "money out");
        compare(summary, "\\+", in, "money in");
    }

    private static void compare(String summary, String sign, long ours, String label) {
        Matcher m = Pattern.compile(sign + "£([\\d,]+\\.\\d\\d)").matcher(summary);
        if (!m.find()) throw unreadable("could not find the total " + label);
        long printed = Csv.pence(m.group(1));
        if (printed != ours)
            throw unreadable("the rows do not add up to the total " + label + " (out by £"
                    + String.format(Locale.UK, "%.2f", Math.abs(ours - printed) / 100.0) + ")");
    }

    private static IllegalArgumentException unreadable(String why) {
        return new IllegalArgumentException("Statement not imported: " + why + ".");
    }
}
