package spend.statements;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads the text of an HSBC UK credit card statement. */
public final class HsbcCard {
    private static final String DATE = "\\d\\d [A-Z][a-z]{2,3} \\d\\d";
    /** Received-by-us date, transaction date, then the rest of the row. */
    private static final Pattern START = Pattern.compile("^(" + DATE + ")\\s+(" + DATE + ")\\s+(.*)$");
    private static final Pattern AMOUNT = Pattern.compile("^(.*?)\\s*£?([\\d,]+\\.\\d\\d)(CR)?$");
    private static final DateTimeFormatter FORMAT = new DateTimeFormatterBuilder()
            .parseCaseInsensitive().appendPattern("dd MMM uu").toFormatter(Locale.US)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);

    public static List<Csv.Row> parse(String text) {
        List<Csv.Row> rows = new ArrayList<>();
        LocalDate date = null;       // set while a row is still waiting for its amount
        StringBuilder details = new StringBuilder();
        int waiting = 0;
        for (String line : text.split("\\R")) {
            line = line.strip();
            Matcher start = START.matcher(line);
            if (start.matches()) {
                if (date != null) throw unreadable("a row has no amount");
                date = LocalDate.parse(start.group(2).replace("Sept", "Sep"), FORMAT);
                details.setLength(0);
                waiting = 0;
                line = start.group(3);
            } else if (date == null) continue;

            Matcher amount = AMOUNT.matcher(line);
            if (!amount.matches()) {
                // Long rows, such as foreign purchases, put the amount on a later line.
                if (++waiting > 4) throw unreadable("a row has no amount");
                details.append(line).append(' ');
                continue;
            }
            details.append(amount.group(1));
            long pence = Csv.pence(amount.group(2));
            String description = details.toString().replace(")))", "").replaceAll("\\s+", " ").strip();
            // CR is money back onto the card; everything else is spending.
            rows.add(new Csv.Row(date, description, amount.group(3) == null ? -pence : pence, ""));
            date = null;
        }
        if (date != null) throw unreadable("a row has no amount");
        if (rows.isEmpty()) throw unreadable("no transactions found. Supported statements: HSBC credit card, HSBC current account, Monzo, HDFC and CUB");

        // Proof that nothing was missed or misread.
        long previous = balance(text, "Previous Balance"), current = balance(text, "New Balance");
        long expected = previous;
        for (Csv.Row r : rows) expected -= r.pence();
        if (expected != current)
            throw unreadable("the rows do not add up to the new balance (out by £"
                    + String.format(Locale.UK, "%.2f", Math.abs(expected - current) / 100.0) + ")");
        return rows;
    }

    /** Amount owed; a balance marked CR is money the bank owes you. */
    /** The balance before the first row, as money: what was owed on the card is negative. */
    public static long opening(String text) {
        return -balance(text, "Previous Balance");
    }

    private static long balance(String text, String label) {
        Matcher m = Pattern.compile("(?m)^\\s*" + label + "\\s+£?\\s*([\\d,]+\\.\\d\\d)\\s*(CR)?").matcher(text);
        if (!m.find()) throw unreadable("could not find the " + label.toLowerCase(Locale.UK));
        long pence = Csv.pence(m.group(1));
        return m.group(2) == null ? pence : -pence;
    }

    private static IllegalArgumentException unreadable(String why) {
        return new IllegalArgumentException("Statement not imported: " + why + ".");
    }
}
