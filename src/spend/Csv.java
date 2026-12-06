package spend;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.DateTimeFormatterBuilder;
import java.util.*;

/** Reads bank CSV exports: files with a header row (Monzo) and headerless date,description,amount (HSBC). */
public final class Csv {
    public record Row(LocalDate date, String description, long pence, String externalId) {}

    private static final List<DateTimeFormatter> DATES = List.of(
            format("d/M/uuuu"), format("uuuu-MM-dd"), format("d MMM uuuu"), format("d-MMM-uuuu"));

    private static DateTimeFormatter format(String pattern) {
        return new DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(pattern).toFormatter(Locale.US); // UK data expects "Sept", banks write "Sep"
    }

    public static List<List<String>> records(String text) {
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
            else if (c == ',') { row.add(cell.toString()); cell.setLength(0); }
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
            List<String> h = records.get(0).stream().map(s -> s.trim().toLowerCase(Locale.UK)).toList();
            date = column(h, "date", "transaction date");
            desc = column(h, "name", "description", "merchant", "details");
            amount = column(h, "amount");
            out = column(h, "money out", "paid out", "debit");
            in = column(h, "money in", "paid in", "credit");
            id = column(h, "transaction id");
            first = 1;
            if (date < 0 || desc < 0 || (amount < 0 && out < 0))
                throw new IllegalArgumentException("Could not find date, description and amount columns.");
        }

        List<Row> rows = new ArrayList<>();
        for (int n = first; n < records.size(); n++) {
            List<String> r = records.get(n);
            LocalDate d = date(cell(r, date));
            if (d == null) throw new IllegalArgumentException("Row " + (n + 1) + ": unrecognised date.");
            long pence;
            try {
                if (amount >= 0) pence = pence(cell(r, amount));
                else pence = Math.abs(pence(cell(r, in))) - Math.abs(pence(cell(r, out)));
            } catch (NumberFormatException | ArithmeticException e) {
                throw new IllegalArgumentException("Row " + (n + 1) + ": unrecognised amount.");
            }
            if (pence == 0) continue; // card checks and declined payments
            rows.add(new Row(d, cell(r, desc), flipSign ? -pence : pence, cell(r, id)));
        }
        return rows;
    }

    private static int column(List<String> header, String... names) {
        for (String n : names) {
            int i = header.indexOf(n);
            if (i >= 0) return i;
        }
        return -1;
    }

    private static String cell(List<String> row, int i) {
        return i >= 0 && i < row.size() ? row.get(i).trim() : "";
    }

    static long pence(String s) {
        String clean = s.replace("£", "").replace(",", "").trim();
        if (clean.isEmpty()) return 0;
        // Rejects forms such as 1e999999999, which are very expensive to convert.
        if (!clean.matches("[+-]?\\d{1,12}(\\.\\d{0,4})?")) throw new NumberFormatException("Not an amount");
        return new BigDecimal(clean).movePointRight(2).longValueExact();
    }

    static LocalDate date(String s) {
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
