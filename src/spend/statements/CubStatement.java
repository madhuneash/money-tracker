package spend.statements;

import spend.money.*;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the text of a City Union Bank (CUB) account statement or mPassbook PDF. Each transaction is a
 * line with its date, description, amount and balance; descriptions start with BY (money in) or TO
 * (money out). Every row is checked against the balances, and the whole statement against its TOTAL line.
 */
public final class CubStatement {
    private static final Pattern ROW = Pattern.compile(
            "^(\\d\\d/\\d\\d/\\d{4})\\s+(.+?)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)$");
    private static final Pattern TOTAL = Pattern.compile(
            "(?m)^\\s*TOTAL\\s+([\\d,]+\\.\\d\\d)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)\\s*$");
    /** The code the bank puts at the end of each description (":12345"). */
    private static final Pattern CODE = Pattern.compile(":+\\d{3,6}$");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.UK).withResolverStyle(java.time.format.ResolverStyle.STRICT);

    private CubStatement() { }

    public static boolean matches(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return (lower.contains("cityunionbank") || lower.contains("city union bank"))
                && text.contains("DATE DESCRIPTION CHEQUE NO DEBIT CREDIT BALANCE");
    }

    private record Line(LocalDate date, StringBuilder description, long amount, long balance) {}

    public static List<Csv.Row> parse(String text) {
        return read(text).rows();
    }

    /** The rows, and the balance before the first of them. */
    public static Statements.Parsed read(String text) {
        Matcher total = TOTAL.matcher(text);
        if (!total.find())
            throw new IllegalArgumentException("Statement not imported: its TOTAL line (debits, credits and balance) could not be found.");
        long debits = Csv.pence(total.group(1)), credits = Csv.pence(total.group(2)), closing = Csv.pence(total.group(3));

        List<Line> lines = new ArrayList<>();
        boolean table = false;
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.startsWith("DATE DESCRIPTION")) { table = true; continue; }
            if (TOTAL.matcher(line).matches()) break;
            if (!table || line.isEmpty()) continue;
            Matcher m = ROW.matcher(line);
            if (m.matches()) lines.add(new Line(LocalDate.parse(m.group(1), DATE), new StringBuilder(m.group(2)),
                    Csv.pence(m.group(3)), Csv.pence(m.group(4))));
            else if (!lines.isEmpty()) {
                Line last = lines.getLast();
                String joined = Narration.join(last.description().toString(), line);
                last.description().setLength(0);
                last.description().append(joined);
            }
        }
        if (lines.isEmpty()) throw new IllegalArgumentException("Statement not imported: no transactions found.");

        // The opening balance is the first balance less the first row's money in, or plus its money out.
        Line first = lines.getFirst();
        long balance = first.balance() + (moneyIn(first) ? -first.amount() : first.amount()), opening = balance;
        long out = 0, in = 0;
        List<Csv.Row> rows = new ArrayList<>();
        for (Line l : lines) {
            // The balance says which way the money went; BY and TO only settle the first row.
            boolean credit = balance + l.amount() == l.balance() && (balance - l.amount() != l.balance() || moneyIn(l));
            long after = credit ? balance + l.amount() : balance - l.amount();
            if (after != l.balance())
                throw new IllegalArgumentException("Statement not imported: the balance after the payment on " + l.date()
                        + " does not follow from the one before (" + Country.INDIA.money(balance) + " then " + Country.INDIA.money(l.balance()) + ").");
            balance = after;
            if (credit) in += l.amount(); else out += l.amount();
            String description = CODE.matcher(l.description().toString().strip()).replaceFirst("");
            rows.add(new Csv.Row(l.date(), Narration.clean(description), credit ? l.amount() : -l.amount(), ""));
        }
        if (balance != closing || out != debits || in != credits)
            throw new IllegalArgumentException("Statement not imported: the rows do not agree with the TOTAL line ("
                    + Country.INDIA.money(out) + " out and " + Country.INDIA.money(in) + " in read; the statement says "
                    + Country.INDIA.money(debits) + " and " + Country.INDIA.money(credits) + ").");
        return new Statements.Parsed(rows, opening);
    }

    /** BY is money in, TO is money out. */
    private static boolean moneyIn(Line l) {
        return l.description().toString().startsWith("BY ");
    }
}
