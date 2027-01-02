package spend.statements;

import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads the text of an HSBC UK current account statement. Money in is recognised by the column it
 * is printed in (see PdfText.textWithPaidIn), or failing that by the CR code. Every balance the
 * statement prints is then checked, which rejects the file if any row was read wrongly.
 */
public final class HsbcCurrent {
    private static final Pattern DATED = Pattern.compile("^(\\d\\d [A-Z][a-z]{2,3} \\d\\d)\\b\\s*(.*)$");
    private static final Pattern CODE = Pattern.compile("^(\\)\\)\\)|CR|DD|SO|BP|VIS|ATM|OBP|TFR|DR|CHQ|DRN)\\s+(.*)$");
    /** Amount, then the balance if this row prints one; D marks an overdrawn balance. */
    private static final Pattern AMOUNT = Pattern.compile(
            "^(.*?)\\s*(?<![\\d.,])([\\d,]+\\.\\d\\d)(?:\\s+([\\d,]+\\.\\d\\d)(\\s?D)?)?$");
    private static final Pattern FORWARD = Pattern.compile(
            "BALANCE\\s*(BROUGHT|CARRIED)\\s*FORWARD\\s+([\\d,]+\\.\\d\\d)(\\s?D)?");
    private static final DateTimeFormatter FORMAT = new DateTimeFormatterBuilder()
            .parseCaseInsensitive().appendPattern("dd MMM uu").toFormatter(Locale.US)
            .withResolverStyle(java.time.format.ResolverStyle.STRICT);

    public static boolean matches(String text) {
        return text.contains("CARRIED FORWARD");
    }

    public static List<Csv.Row> parse(String text) {
        // With columns marked, they decide; refunds and some transfers in carry no CR code.
        boolean columns = text.contains(PdfText.PAID_IN);
        List<Csv.Row> rows = new ArrayList<>();
        long running = opening(text);
        boolean table = false, closed = false;
        LocalDate date = null;
        String code = null;                       // set while a row is still waiting for its amount
        StringBuilder details = new StringBuilder();
        int waiting = 0;
        for (String line : text.split("\\R")) {
            line = line.strip();
            if (line.contains("Paid out") && line.contains("Paid in")) {
                table = true;
                continue;
            }
            if (!table) continue;

            Matcher forward = FORWARD.matcher(line);
            if (forward.find()) {
                if (code != null) throw unreadable("a row has no amount");
                check(running, signed(forward.group(2), forward.group(3)), date);
                if (forward.group(1).equals("CARRIED")) {
                    table = false;
                    closed = true;
                }
                continue;
            }
            if (code == null) {
                Matcher dated = DATED.matcher(line);
                if (dated.matches()) {
                    date = LocalDate.parse(dated.group(1).replace("Sept", "Sep"), FORMAT);
                    line = dated.group(2);
                }
                Matcher start = CODE.matcher(line);
                if (!start.matches()) continue;
                code = start.group(1);
                line = start.group(2);
                details.setLength(0);
                waiting = 0;
                closed = false;
            }
            boolean marked = line.contains(PdfText.PAID_IN);
            if (marked) line = line.replaceAll("\\s*" + PdfText.PAID_IN, "").strip();
            Matcher amount = AMOUNT.matcher(line);
            if (!amount.matches()) {
                if (++waiting > 5) throw unreadable("a row has no amount");
                details.append(line).append(' ');
                continue;
            }
            if (date == null) throw unreadable("a row has no date");
            details.append(amount.group(1));
            long pence = Csv.pence(amount.group(2));
            if (!(columns ? marked : code.equals("CR"))) pence = -pence;
            running += pence;
            if (amount.group(3) != null) check(running, signed(amount.group(3), amount.group(4)), date);
            String description = details.toString().replaceAll("\\s+", " ").strip();
            if (code.equals("ATM")) description = "ATM " + description;
            rows.add(new Csv.Row(date, description, pence, ""));
            code = null;
        }
        if (code != null) throw unreadable("a row has no amount");
        if (rows.isEmpty()) throw unreadable("no transactions found");
        if (!closed) throw unreadable("the closing balance was not found");
        return rows;
    }

    /** The statement's printed opening balance (negative when overdrawn). */
    public static long opening(String text) {
        // The text layer sometimes puts a stray space inside this figure.
        Matcher m = Pattern.compile("(?m)^\\s*Opening Balance\\s+£?([\\d,. ]+?)(\\s?D)?\\s*$").matcher(text);
        if (!m.find()) throw unreadable("could not find the opening balance");
        return signed(m.group(1).replace(" ", ""), m.group(2));
    }

    private static long signed(String amount, String overdrawn) {
        long pence = Csv.pence(amount);
        return overdrawn == null ? pence : -pence;
    }

    private static void check(long ours, long printed, LocalDate date) {
        if (ours != printed)
            throw unreadable("the rows do not match the printed balance"
                    + (date == null ? "" : " around " + date) + " (out by £"
                    + String.format(Locale.UK, "%.2f", Math.abs(ours - printed) / 100.0) + ")");
    }

    private static IllegalArgumentException unreadable(String why) {
        return new IllegalArgumentException("Statement not imported: " + why + ".");
    }
}
