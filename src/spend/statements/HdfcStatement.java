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
 * Reads the text of an HDFC Bank savings account statement PDF. Each transaction starts on a line with
 * its date, narration, reference, value date, amount and closing balance; the narration may continue on
 * the lines below. Only one amount is printed, so whether it is money in or out comes from the change in
 * balance. Every row is checked against the balances, and the whole statement against its summary.
 */
public final class HdfcStatement {
    private static final Pattern ROW = Pattern.compile(
            "^(\\d\\d/\\d\\d/\\d\\d)\\s+(.+?)\\s+(\\d\\d/\\d\\d/\\d\\d)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)$");
    /** The reference printed after the narration: a run of letters and digits with at least one digit. */
    static final Pattern REF = Pattern.compile("\\s+(?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{8,}$");
    private static final Pattern SUMMARY = Pattern.compile(
            "(?m)^\\s*(-?[\\d,]+\\.\\d\\d)\\s+(\\d+)\\s+(\\d+)\\s+([\\d,]+\\.\\d\\d)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)\\s*$");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/uu", Locale.UK).withResolverStyle(java.time.format.ResolverStyle.STRICT);

    private HdfcStatement() { }

    public static boolean matches(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        return (lower.contains("hdfcbank") || lower.contains("hdfc bank"))
                && text.contains("Narration") && text.contains("Chq./Ref.No.") && text.contains("STATEMENT SUMMARY");
    }

    private record Line(LocalDate date, StringBuilder narration, long amount, long balance) {}

    public static List<Csv.Row> parse(String text) {
        return read(text).rows();
    }

    /** The STATEMENT SUMMARY line, which the monthly and yearly HDFC statements both print. */
    record Summary(long opening, int debitCount, int creditCount, long debits, long credits, long closing) {
        static Summary of(String text) {
            Matcher m = SUMMARY.matcher(text.substring(Math.max(0, text.indexOf("STATEMENT SUMMARY"))));
            if (!text.contains("STATEMENT SUMMARY") || !m.find())
                throw new IllegalArgumentException("Statement not imported: its summary (opening balance and totals) could not be found.");
            return new Summary(Csv.pence(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3)),
                    Csv.pence(m.group(4)), Csv.pence(m.group(5)), Csv.pence(m.group(6)));
        }

        /** Refuses the statement unless the rows read add up to this summary. */
        void check(long balance, long out, long in, int outs, int ins) {
            if (balance != closing || out != debits || in != credits || outs != debitCount || ins != creditCount)
                throw new IllegalArgumentException("Statement not imported: the rows do not agree with the statement summary ("
                        + outs + " debits of " + Country.INDIA.money(out) + " and " + ins + " credits of " + Country.INDIA.money(in)
                        + " read; the summary says " + debitCount + " of " + Country.INDIA.money(debits) + " and "
                        + creditCount + " of " + Country.INDIA.money(credits) + ").");
        }
    }

    /** The rows, and the balance before the first of them (the statement's opening balance). */
    public static Statements.Parsed read(String text) {
        Summary summary = Summary.of(text);
        long opening = summary.opening();

        List<Line> lines = new ArrayList<>();
        boolean header = false, footer = false;
        for (String raw : text.split("\\R")) {
            String line = raw.strip();
            if (line.startsWith("Page No")) { header = true; footer = false; continue; }
            if (line.startsWith("STATEMENT SUMMARY")) break;
            if (header) {
                // The account details repeat at the top of every page, down to the "Statement of" line.
                if (line.contains("Statement of")) header = false;
                continue;
            }
            if (line.startsWith("Date ") && line.contains("Narration")) continue;
            if (line.equalsIgnoreCase("HDFC BANK LIMITED") || line.startsWith("*Closing balance")) { footer = true; continue; }
            if (footer || line.isEmpty()) continue;
            Matcher m = ROW.matcher(line);
            if (m.matches()) {
                String narration = REF.matcher(m.group(2)).replaceFirst("");
                lines.add(new Line(LocalDate.parse(m.group(1), DATE), new StringBuilder(narration),
                        Csv.pence(m.group(4)), Csv.pence(m.group(5))));
            } else if (!lines.isEmpty()) {
                // The narration carries on, even over a page break.
                Line last = lines.getLast();
                String joined = Narration.join(last.narration().toString(), line);
                last.narration().setLength(0);
                last.narration().append(joined);
            }
        }
        if (lines.isEmpty()) throw new IllegalArgumentException("Statement not imported: no transactions found.");

        List<Csv.Row> rows = new ArrayList<>();
        long balance = opening, out = 0, in = 0;
        int outs = 0, ins = 0;
        for (Line l : lines) {
            long pence;
            if (balance - l.amount() == l.balance()) { pence = -l.amount(); out += l.amount(); outs++; }
            else if (balance + l.amount() == l.balance()) { pence = l.amount(); in += l.amount(); ins++; }
            else throw new IllegalArgumentException("Statement not imported: the balance after the payment on " + l.date()
                    + " does not follow from the one before (" + Country.INDIA.money(balance) + " then " + Country.INDIA.money(l.balance()) + ").");
            balance = l.balance();
            rows.add(new Csv.Row(l.date(), Narration.clean(l.narration().toString()), pence, ""));
        }
        summary.check(balance, out, in, outs, ins);
        return new Statements.Parsed(rows, opening);
    }
}
