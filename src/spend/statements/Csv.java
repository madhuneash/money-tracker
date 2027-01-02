package spend.statements;

import spend.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.util.*;

/**
 * Reads bank CSV exports: files with a header row (Monzo, most Indian banks) and headerless
 * date,description,amount (HSBC). Lines above the header (account details some banks print first) and a
 * summary below the last transaction are skipped. Column names a bank uses can be added in the settings
 * file (csv.date, csv.description, csv.amount, csv.out, csv.in), so any bank's export can be read.
 */
public final class Csv {
    /** [foreign]: what a shop abroad charged, where the statement prints it apart from the payee; else null. */
    public record Row(LocalDate date, String description, long pence, String externalId, spend.money.Trips.Money foreign) {
        public Row(LocalDate date, String description, long pence, String externalId) {
            this(date, description, pence, externalId, null);
        }
    }

    private static final List<DateTimeFormatter> DATES = List.of(
            format("d/M/uuuu"), format("uuuu-MM-dd"), format("d MMM uuuu"), format("d-MMM-uuuu"),
            format("d-M-uuuu"), format("d.M.uuuu"), format("d/M/uu"), format("d-M-uu"), format("d MMM uu"), format("d-MMM-uu"));

    /** Column names banks use, lower case, without dots, brackets or currency. More can be set per bank. */
    private static final List<String> DATE = names("csv.date", "date", "transaction date", "txn date", "tran date", "value date", "value dt");
    private static final List<String> DESCRIPTION = names("csv.description", "name", "description", "merchant", "details",
            "narration", "particulars", "transaction details", "remarks", "transaction remarks");
    private static final List<String> AMOUNT = names("csv.amount", "amount", "transaction amount");
    private static final List<String> OUT = names("csv.out", "money out", "paid out", "debit", "withdrawal amt", "withdrawal amount",
            "withdrawal", "withdrawals", "debit amount", "dr");
    private static final List<String> IN = names("csv.in", "money in", "paid in", "credit", "deposit amt", "deposit amount",
            "deposit", "deposits", "credit amount", "cr");

    /** The built-in names, then any the settings file adds (comma separated). */
    private static List<String> names(String setting, String... builtIn) {
        List<String> all = new ArrayList<>(List.of(builtIn));
        for (String extra : Settings.get(setting, "").split(","))
            if (!extra.isBlank()) all.add(heading(extra));
        return List.copyOf(all);
    }

    /** "Withdrawal Amt. (INR)" and "withdrawal amt" are the same heading. */
    public static String heading(String s) {
        return s.toLowerCase(Locale.ROOT).replaceAll("\\(.*?\\)", " ").replace(".", " ").replace("*", " ")
                .replaceAll("\\s+", " ").strip();
    }

    private static DateTimeFormatter format(String pattern) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.US)
                .withResolverStyle(ResolverStyle.STRICT); // UK data expects "Sept", banks write "Sep"
    }

    public static List<List<String>> records(String text) {
        // Some banks export tab-separated text; the first line with either tells which.
        String first = text.lines().filter(l -> !l.isBlank()).findFirst().orElse("");
        char separator = first.chars().filter(c -> c == '\t').count() > first.chars().filter(c -> c == ',').count() ? '\t' : ',';
        List<List<String>> out = new ArrayList<>();
        List<String> row = new ArrayList<>();
        StringBuilder cell = new StringBuilder();
        boolean quoted = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c != '"') cell.append(c);
                else if (i + 1 < text.length() && text.charAt(i + 1) == '"') { cell.append('"'); i++; }
                else quoted = false;
            } else if (c == '"') quoted = true;
            else if (c == separator) { row.add(cell.toString()); cell.setLength(0); }
            else if (c == '\n') {
                row.add(cell.toString());
                cell.setLength(0);
                out.add(row);
                row = new ArrayList<>();
            } else if (c != '\r') cell.append(c);
        }
        if (cell.length() > 0 || !row.isEmpty()) {
            row.add(cell.toString());
            out.add(row);
        }
        out.removeIf(r -> r.stream().allMatch(String::isBlank));
        return out;
    }

    /** @param flipSign for card exports that list purchases as positive numbers */
    public static List<Row> parse(String text, boolean flipSign) {
        if (text.startsWith("﻿")) text = text.substring(1);
        List<List<String>> records = records(text);
        if (records.isEmpty()) throw new IllegalArgumentException("The file is empty.");

        int date = 0, desc = 1, amount = 2, id = -1, out = -1, in = -1, first = 0;
        if (date(records.get(0).get(0)) == null) {
            // The header is the first of the opening lines that names a date, a description and an amount.
            int header = -1;
            for (int n = 0; n < Math.min(records.size(), 40) && header < 0; n++) {
                List<String> h = records.get(n).stream().map(Csv::heading).toList();
                date = column(h, DATE);
                desc = column(h, DESCRIPTION);
                amount = column(h, AMOUNT);
                out = column(h, OUT);
                in = column(h, IN);
                id = column(h, List.of("transaction id"));
                if (date >= 0 && desc >= 0 && (amount >= 0 || out >= 0)) header = n;
            }
            if (header < 0) throw new IllegalArgumentException("Could not find date, description and amount columns.");
            first = header + 1;
        }
        // A summary may follow the last transaction: from there on, no line starts with a date.
        int end = records.size();
        while (end > first && date(cell(records.get(end - 1), date)) == null) end--;

        List<Row> rows = new ArrayList<>();
        for (int n = first; n < end; n++) {
            List<String> r = records.get(n);
            LocalDate d = date(cell(r, date));
            if (d == null) {
                // A separator line (such as ****) between the header and the first transaction.
                if (rows.isEmpty() && cell(r, date).matches("[*=\\-\\s]*")) continue;
                throw new IllegalArgumentException("Row " + (n + 1) + ": unrecognised date.");
            }
            // One wrong year would open the app on a month decades away.
            if (!likely(d, LocalDate.now())) throw new IllegalArgumentException("Row " + (n + 1) + ": the year in " + cell(r, date) + " looks wrong.");
            long pence;
            try {
                if (amount >= 0) pence = signed(cell(r, amount));
                else pence = Math.abs(signed(cell(r, in))) - Math.abs(signed(cell(r, out)));
            } catch (NumberFormatException | ArithmeticException e) {
                throw new IllegalArgumentException("Row " + (n + 1) + ": unrecognised amount.");
            }
            if (pence == 0) continue; // card checks and declined payments
            rows.add(new Row(d, cell(r, desc), flipSign ? -pence : pence, cell(r, id)));
        }
        return rows;
    }

    private static int column(List<String> header, List<String> names) {
        for (String n : names) {
            int i = header.indexOf(n);
            if (i >= 0) return i;
        }
        return -1;
    }

    private static String cell(List<String> row, int i) {
        return i >= 0 && i < row.size() ? row.get(i).trim() : "";
    }

    /** An amount that may end in Dr (money out) or Cr (money in), as Indian statements write them. */
    public static long signed(String s) {
        String t = s.strip();
        String lower = t.toLowerCase(Locale.ROOT);
        if (lower.endsWith("dr")) return -Math.abs(pence(t.substring(0, t.length() - 2)));
        if (lower.endsWith("cr")) return Math.abs(pence(t.substring(0, t.length() - 2)));
        return pence(t);
    }

    public static long pence(String s) {
        String clean = s.replace("£", "").replace("₹", "").replaceFirst("(?i)^\\s*(inr|rs\\.?)", "").replace(",", "").trim();
        if (clean.isEmpty()) return 0;
        // Rejects forms such as 1e999999999, which are very expensive to convert.
        if (!clean.matches("[+-]?\\d{1,12}(\\.\\d{0,4})?")) throw new NumberFormatException("Not an amount");
        return new BigDecimal(clean).movePointRight(2).longValueExact();
    }

    /** A bank lists what has happened, and at most a little of what is about to. */
    static boolean likely(LocalDate d, LocalDate today) {
        return d.getYear() >= 2000 && !d.isAfter(today.plusDays(31));
    }

    /** Null for anything that is not a date, such as 31/02/2026. */
    public static LocalDate date(String s) {
        for (DateTimeFormatter f : DATES) {
            try {
                return LocalDate.parse(s.trim(), f);
            } catch (DateTimeParseException ignored) {
                // try the next format
            }
        }
        return null;
    }
}
