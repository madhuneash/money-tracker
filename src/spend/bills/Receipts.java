package spend.bills;

import spend.statements.*;

import java.time.LocalDate;
import java.util.*;

/** Reads item-level purchase files. Only the columns named here are kept; addresses and the like are dropped. */
public final class Receipts {
    /** @param pence total paid for the line; @param ref order number, used only to spot duplicates */
    public record Line(LocalDate date, String store, String name, int quantity, long pence, String ref, long saved) {
        public Line(LocalDate date, String store, String name, int quantity, long pence, String ref) {
            this(date, store, name, quantity, pence, ref, 0);
        }
    }

    /** Amazon "Request your data" order history CSV. */
    public static List<Line> amazon(String text) {
        Table t = new Table(text);
        int date = t.need("order date"), name = t.need("product name"), qty = t.need("quantity");
        int total = t.need("total owed", "total amount");
        int currency = t.find("currency"), status = t.find("order status"), order = t.find("order id");
        List<Line> out = new ArrayList<>();
        for (int n = 0; n < t.rows.size(); n++) {
            if (t.get(n, status).equalsIgnoreCase("Cancelled")) continue;
            if (currency >= 0 && !t.get(n, currency).equals("GBP")) continue;
            add(out, n, t.get(n, date), "Amazon", t.get(n, name), t.get(n, qty), t.get(n, total), t.get(n, order));
        }
        return out;
    }

    /** Our own simple layout, for any shop: date,store,item,quantity,total */
    public static List<Line> simple(String text) {
        Table t = new Table(text);
        int date = t.need("date"), store = t.need("store"), name = t.need("item");
        int qty = t.need("quantity"), total = t.need("total");
        List<Line> out = new ArrayList<>();
        for (int n = 0; n < t.rows.size(); n++)
            add(out, n, t.get(n, date), t.get(n, store), t.get(n, name), t.get(n, qty), t.get(n, total), "");
        return out;
    }

    private static void add(List<Line> out, int n, String date, String store, String name,
                            String quantity, String total, String ref) {
        try {
            // Accepts 2026-11-03, 2026-11-03T10:15:00Z and 03/11/2026.
            LocalDate d = date.matches("\\d{4}-\\d\\d-\\d\\d.*")
                    ? LocalDate.parse(date.substring(0, 10))
                    : Csv.date(date);
            int q = Integer.parseInt(quantity);
            long pence = Csv.pence(total);
            if (d == null || name.isBlank() || store.isBlank()) throw new IllegalArgumentException();
            if (q <= 0 || pence <= 0) return; // free or returned lines
            out.add(new Line(d, store, name, q, pence, ref));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Row " + (n + 2) + " could not be read.");
        }
    }

    private static final class Table {
        public final List<String> header;
        public final List<List<String>> rows;

        public Table(String text) {
            if (text.startsWith("﻿")) text = text.substring(1);
            List<List<String>> all = Csv.records(text);
            if (all.isEmpty()) throw new IllegalArgumentException("The file is empty.");
            header = all.get(0).stream().map(s -> s.trim().toLowerCase(Locale.UK)).toList();
            rows = all.subList(1, all.size());
        }

        public int find(String... names) {
            for (String n : names)
                if (header.contains(n)) return header.indexOf(n);
            return -1;
        }

        public int need(String... names) {
            int i = find(names);
            if (i < 0) throw new IllegalArgumentException("Missing column: " + names[0]);
            return i;
        }

        public String get(int row, int column) {
            List<String> r = rows.get(row);
            return column >= 0 && column < r.size() ? r.get(column).trim() : "";
        }
    }
}
