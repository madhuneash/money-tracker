package spend.bills;

import spend.money.Store;
import spend.statements.AnyStatement;
import spend.statements.Csv;
import spend.statements.PdfWords;
import spend.statements.PdfWords.Money;
import spend.statements.PdfWords.Row;
import spend.statements.PdfWords.Word;

import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a bill, invoice or order confirmation that is a PDF, from any shop: what was bought, how many, what
 * was paid, when, and from whom. The table of items is found by its headings, and of its price columns the
 * one that adds up to the printed total is used. The same rules as the phone (Invoice.kt).
 */
public final class Invoice {
    private static final Pattern NAME_HEAD = Pattern.compile("(item |product |service )?(description|name|details)|items?|products?|articles?|particulars"
            + "|items? ordered|description of (goods|services)|services?");
    private static final Pattern QTY_HEAD = Pattern.compile("qty|quantity|units|no of items|pcs|nos");
    private static final Pattern PRICE_HEAD = Pattern.compile("((unit|item|net|total|gross|line) )?(price|amount|total|cost|rate|subtotal|value)|mrp|charges?");
    private static final Pattern NUMBER_HEAD = Pattern.compile("(sl|sr|s) ?(no)?|no|#|line");
    /** The second line of a heading such as "Unit price / (excl. VAT)". */
    private static final Pattern HEADING_WORDS = Pattern.compile("(?i)[(£₹)]*(excl?|incl?|ex|inc|vat|gst|tax|unit|price|item|items|sub ?total|rate|amount|total|net|gross|type|no|of|per|each|qty|£|₹|%)?[.:)£₹]*");
    private static final Pattern BEST_TOTAL = Pattern.compile("(?i)\\b(grand total|order total|invoice total|total payable|total paid|amount paid|total charged|total amount payable|you paid|total for this order)\\b");
    private static final Pattern GOOD_TOTAL = Pattern.compile("(?i)\\b(amount due|balance due|total due|total amount|total to pay|amount payable|total \\(?inc\\w*\\.? (vat|gst|tax)\\)?)");
    private static final Pattern PLAIN_TOTAL = Pattern.compile("(?i)^\\W*total( ?\\(?(£|₹|gbp|inr)\\)?)?\\W*$");
    private static final Pattern NOT_THE_TOTAL = Pattern.compile("(?i)\\b(sub ?-?total|before|excl\\w*|ex|net|savings?|discount|total (vat|tax|gst|items|qty|quantity))\\b");
    private static final Pattern DELIVERY = Pattern.compile("(?i)^\\W*(shipping|postage|delivery|p ?& ?p|carriage|packaging)\\b.*");
    private static final Pattern DISCOUNT = Pattern.compile("(?i)\\b(discount|promotions?( applied)?|voucher|coupon|money off|you saved)\\b");
    /** Details printed under an item that are not part of its name. */
    private static final Pattern ITEM_DETAILS = Pattern.compile("(?i)^\\W*(asin|sku|hsn|sac|sold by|seller|condition|product code|item code|item no|serial|imei|barcode|ean|vat|gst|igst|cgst|sgst|dispatched|delivered|returns?)\\b.*|^[A-Z0-9]{8,}$");
    private static final Pattern SELLER = Pattern.compile("(?i)\\b(?:sold by|seller|supplied by|supplier|retailer)\\s*:?\\s+(.{2,60})");
    private static final Pattern COMPANY = Pattern.compile("(?i)^\\W*(.{2,45}?),?\\s+(?:ltd|limited|plc|llp|inc|gmbh|pvt\\.? ltd|private limited|s\\.?a\\.?r\\.?l|b\\.?v)\\b.*");

    /** A line of the table being read. */
    private static final class Line {
        String name = "";
        final List<String> more = new ArrayList<>();
        boolean named, ended;
        int quantity = 1;
        List<Money> money = List.of();
    }

    private Invoice() {}

    /** A PDF as uploaded. One that is only a picture (a scan) is drawn and read like a photo. */
    public static Map<String, Object> read(byte[] pdf, String password) throws java.io.IOException {
        List<Row> rows = PdfWords.read(pdf, password);
        if (!rows.isEmpty()) return read(rows, LocalDate.now());
        try (var document = org.apache.pdfbox.Loader.loadPDF(pdf, password); var png = new java.io.ByteArrayOutputStream()) {
            if (document.getNumberOfPages() == 0) throw new IllegalArgumentException("This PDF has no pages.");
            var box = document.getPage(0).getCropBox();
            // A page is drawn about 1,600 dots wide, whatever size it claims to be.
            float scale = Math.min(1600 / Math.max(1, box.getWidth()), 4000 / Math.max(1, box.getHeight()));
            javax.imageio.ImageIO.write(new org.apache.pdfbox.rendering.PDFRenderer(document).renderImage(0, scale), "png", png);
            return Bill.read(png.toByteArray());
        }
    }

    /** The same shape as Bill.parse, so everything after reading is shared. */
    public static Map<String, Object> read(List<Row> page, LocalDate today) {
        if (page.isEmpty()) throw new IllegalArgumentException("No text found. This PDF may be a scan: take a photo of the bill instead.");
        List<Row> rows = page.stream().map(r -> new Row(r.page(), r.y(), PdfWords.joined(r.words()))).toList();
        long total = total(rows);
        List<Line> lines = new ArrayList<>();
        long[] extras = new long[2]; // delivery, money off
        Set<Integer> inTable = new HashSet<>();
        table(rows, lines, extras, inTable);
        List<Bill.Item> items = priced(lines, extras, total);

        // A till receipt saved as a PDF has no table: the reader for photos knows those.
        Map<String, Object> plain = Map.of();
        try {
            plain = Bill.fromText(String.join("\n", rows.stream().map(Row::text).toList()));
        } catch (IllegalArgumentException tooLong) {
            // the table is all there is
        }
        if (total == 0 && plain.get("total") instanceof Long t) total = t;
        long sum = items.stream().mapToLong(Bill.Item::pence).sum();
        List<?> theirs = plain.get("items") instanceof List<?> l ? l : List.of();
        long theirSum = theirs.stream().mapToLong(i -> (Long) ((Map<?, ?>) i).get("pence")).sum();
        boolean usePlain = items.isEmpty() || (sum != total && theirSum == total && !theirs.isEmpty());

        String date = date(rows, today);
        long gift = plain.get("gift") instanceof Long g && g < total && plain.get("total").equals(total) ? g : 0;
        return Store.map("shop", shop(rows, inTable), "date", date, "total", total,
                "tender", plain.getOrDefault("tender", ""), "gift", gift,
                "items", usePlain ? theirs : items.stream().limit(100).map(i -> Store.map("name", i.name(), "quantity", i.quantity(),
                        "pence", i.pence(), "saved", i.saved())).toList());
    }

    // ------------------------------------------------------------------ the total

    private static long total(List<Row> rows) {
        for (Pattern label : List.of(BEST_TOTAL, GOOD_TOTAL, PLAIN_TOTAL)) {
            long best = 0;
            for (int i = 0; i < rows.size(); i++) {
                List<Word> words = rows.get(i).words();
                StringBuilder before = new StringBuilder();
                Money last = null;
                for (Word w : words) {
                    Money m = PdfWords.money(w);
                    if (m != null) last = m;
                    else if (last == null) before.append(before.isEmpty() ? "" : " ").append(w.text());
                }
                String name = before.toString();
                if (!label.matcher(name).find() || NOT_THE_TOTAL.matcher(name).find()) continue;
                if (last == null && i + 1 < rows.size()) {
                    // The label may be a heading with its figure below it.
                    int at = 0;
                    Word under = words.getLast();
                    Matcher m = label.matcher(name);
                    if (m.find())
                        for (Word w : words) {
                            if (at <= m.start()) under = w;
                            at += w.text().length() + 1;
                        }
                    double x = under.x();
                    last = rows.get(i + 1).words().stream().map(PdfWords::money).filter(Objects::nonNull)
                            .min(Comparator.comparingDouble(v -> Math.abs(v.x() - x))).filter(v -> Math.abs(v.x() - x) < 60).orElse(null);
                }
                if (last != null && last.sign() >= 0) best = Math.max(best, last.pence());
            }
            if (best > 0) return best;
        }
        return 0;
    }

    // ------------------------------------------------------------------ the items

    private record Head(double x, double end, Pattern kind) {}

    /** The headings of an items table, or nothing: it names the item and at least one price or count. */
    private static List<Head> heads(Row row) {
        List<Word> words = row.words().stream().filter(w -> !clean(w.text()).isEmpty()).toList();
        if (words.stream().anyMatch(w -> PdfWords.money(w) != null)) return List.of();
        List<Head> out = new ArrayList<>();
        for (int i = 0; i < words.size(); ) {
            int used = 0;
            for (int n = Math.min(3, words.size() - i); n > 0 && used == 0; n--) {
                String phrase = clean(String.join(" ", words.subList(i, i + n).stream().map(Word::text).toList()));
                for (Pattern kind : List.of(NAME_HEAD, QTY_HEAD, PRICE_HEAD, NUMBER_HEAD))
                    if (used == 0 && kind.matcher(phrase).matches()) {
                        out.add(new Head(words.get(i).x(), words.get(i + n - 1).end(), kind));
                        used = n;
                    }
            }
            i += Math.max(1, used);
        }
        boolean named = out.stream().anyMatch(h -> h.kind() == NAME_HEAD);
        boolean priced = out.stream().anyMatch(h -> h.kind() == PRICE_HEAD || h.kind() == QTY_HEAD);
        return named && priced && out.size() * 3 >= words.size() ? out : List.of();
    }

    private static String clean(String s) {
        return Csv.heading(s).replaceAll("[£₹:()]", "").strip();
    }

    private static void table(List<Row> rows, List<Line> lines, long[] extras, Set<Integer> inTable) {
        List<Head> heads = List.of();
        boolean table = false, finished = false;
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            List<Head> found = heads(row);
            if (!found.isEmpty() && !finished) {
                heads = found;
                table = true;
                inTable.add(i);
                continue;
            }
            List<Money> money = row.words().stream().map(PdfWords::money).filter(Objects::nonNull).toList();
            String label = String.join(" ", row.words().stream().filter(w -> PdfWords.money(w) == null).map(Word::text).toList());
            boolean totals = BEST_TOTAL.matcher(label).find() || GOOD_TOTAL.matcher(label).find()
                    || label.matches("(?i)^\\W*(items?(\\(s\\))? )?(sub ?-?)?total\\b.*");
            if (!money.isEmpty() && !lines.isEmpty() && !finished) {
                // Delivery and money off are printed in the table or between it and the total.
                if (DELIVERY.matcher(label).matches()) {
                    extras[0] += money.getLast().pence();
                    if (table) inTable.add(i);
                    continue;
                }
                if (DISCOUNT.matcher(label).find() && !totals) {
                    extras[1] += money.getLast().pence();
                    continue;
                }
            }
            if (totals && !lines.isEmpty()) {
                table = false;
                if (!NOT_THE_TOTAL.matcher(label).find() && !money.isEmpty()) finished = true;
                continue;
            }
            if (!table) continue;
            if (money.isEmpty() && row.words().stream().allMatch(w -> HEADING_WORDS.matcher(w.text()).matches())) continue;
            inTable.add(i);
            item(row, heads, money, lines);
        }
        // Where the name is printed above its prices, the lines collected under one item name the next.
        for (int i = 0; i < lines.size(); i++) {
            Line l = lines.get(i);
            if (!l.name.isEmpty() || i == 0 || lines.get(i - 1).more.isEmpty()) continue;
            l.name = String.join(" ", lines.get(i - 1).more);
            lines.get(i - 1).more.clear();
        }
        lines.removeIf(l -> l.money.isEmpty());
    }

    private static void item(Row row, List<Head> heads, List<Money> money, List<Line> lines) {
        Head name = heads.stream().filter(h -> h.kind() == NAME_HEAD).findFirst().orElseThrow();
        Head qty = heads.stream().filter(h -> h.kind() == QTY_HEAD).findFirst().orElse(null);
        // Other columns printed before the name, such as a line number or the quantity.
        double left = heads.stream().filter(h -> h.end() < name.x()).mapToDouble(Head::end).max().orElse(-1);
        int quantity = 0;
        double right = money.isEmpty() ? Double.MAX_VALUE : money.getFirst().x();
        for (Word w : row.words())
            if (qty != null && quantity == 0 && w.text().matches("\\d{1,3}(\\.0+)?") && w.x() < qty.end() + 12 && w.end() > qty.x() - 12) {
                quantity = Math.max(1, (int) Double.parseDouble(w.text()));
                if (w.x() > name.x()) right = Math.min(right, w.x());
            }
        StringBuilder text = new StringBuilder();
        for (Word w : row.words())
            if (w.x() > left && w.end() <= right && PdfWords.money(w) == null && !w.text().matches("[£₹]|\\d+(\\.\\d+)?%"))
                text.append(text.isEmpty() ? "" : " ").append(w.text());
        String words = text.toString().strip();
        Matcher many = Pattern.compile("(?i)^(\\d{1,3})\\s?(?:x|of:?)\\s+(?=\\S)").matcher(words);
        if (many.find()) {
            if (quantity == 0) quantity = Math.max(1, Integer.parseInt(many.group(1)));
            words = words.substring(many.end());
        }
        if (!money.isEmpty()) {
            Line l = new Line();
            l.name = words;
            l.named = !words.isEmpty();
            l.quantity = Math.max(1, quantity);
            l.money = money;
            lines.add(l);
            return;
        }
        if (words.isEmpty()) return;
        if (lines.isEmpty()) lines.add(new Line()); // words before the first price
        Line last = lines.getLast();
        if (ITEM_DETAILS.matcher(words).matches()) last.ended = true;
        else if (!last.ended && last.more.size() < 4) last.more.add(words);
    }

    /** Settles which column holds what was paid: the one that adds up, once delivery and money off are counted. */
    private static List<Bill.Item> priced(List<Line> lines, long[] extras, long total) {
        if (lines.isEmpty()) return List.of();
        int columns = lines.stream().mapToInt(l -> l.money.size()).max().orElse(0);
        long[] best = null;
        long delivery = 0, off = 0;
        search:
        for (int c = 0; c < columns; c++)
            for (int with = 0; with < 4; with++) {
                long d = with % 2 == 0 ? extras[0] : 0, o = with < 2 ? extras[1] : 0;
                long[] pence = column(lines, c);
                if (Arrays.stream(pence).sum() + d - o != total) continue;
                best = pence;
                delivery = d;
                off = o;
                break search;
            }
        if (best == null) {
            best = column(lines, 0);
            // Prices before VAT: shared out over the items so they add up to what was paid.
            long sum = Arrays.stream(best).sum(), goods = total - extras[0];
            if (sum > 0 && goods > sum && goods <= sum * 130 / 100 && extras[1] == 0) {
                best = share(best, goods);
                delivery = extras[0];
            }
        }
        long[] paid = off > 0 && off < Arrays.stream(best).sum() ? share(best, Arrays.stream(best).sum() - off) : best;
        List<Bill.Item> items = new ArrayList<>();
        for (int i = 0; i < best.length; i++) {
            Line l = lines.get(i);
            List<String> name = new ArrayList<>(List.of(l.name));
            if (l.named) name.addAll(l.more);
            String n = Store.mask(String.join(" ", name)).replaceAll("^\\W+|[\\s,;|-]+$", "");
            if (n.length() > 60) n = n.substring(0, 60).strip();
            if (n.chars().filter(Character::isLetter).count() < 2) n = "Item " + (i + 1);
            items.add(new Bill.Item(n, l.quantity, paid[i], best[i] - paid[i]));
        }
        if (delivery > 0) items.add(new Bill.Item("Delivery", 1, delivery, 0));
        return items;
    }

    /** Each line's amount, counting columns from the right. */
    private static long[] column(List<Line> lines, int fromRight) {
        return lines.stream().mapToLong(l -> l.money.get(Math.max(0, l.money.size() - 1 - fromRight)).pence()).toArray();
    }

    /** Scales amounts to a new total, to the penny. */
    private static long[] share(long[] pence, long total) {
        long sum = Arrays.stream(pence).sum(), before = 0, given = 0;
        long[] out = new long[pence.length];
        for (int i = 0; i < pence.length; i++) {
            before += pence[i];
            long upTo = Math.round((double) before * total / sum);
            out[i] = upTo - given;
            given = upTo;
        }
        return out;
    }

    // ------------------------------------------------------------------ when and where

    /** Each date with the words printed before it, or above it when it stands alone under a heading. */
    private static String date(List<Row> rows, LocalDate today) {
        List<String> labelled = new ArrayList<>();
        List<List<Word>> above = List.of();
        for (Row row : rows) {
            List<List<Word>> cells = cells(row);
            for (int c = 0; c < cells.size(); c++) {
                String cell = text(cells.get(c));
                if (BillDate.find(List.of("Date " + cell), today).isEmpty()) continue;
                String label = "";
                if (!cell.matches(".*[A-Za-z]{4,}.*") || cell.matches("(?i)[\\d\\s,]*[a-z]{3,9}[\\d\\s,]*")) {
                    double x = cells.get(c).getFirst().x();
                    label = c > 0 && !text(cells.get(c - 1)).matches(".*\\d.*") ? text(cells.get(c - 1))
                            : above.stream().filter(a -> a.getFirst().x() < x + 40 && a.getLast().end() > x - 5).map(Invoice::text).findFirst().orElse("");
                }
                labelled.add((label + " " + cell).strip());
                labelled.add("-");
            }
            above = cells;
        }
        return BillDate.find(labelled, today);
    }

    private static List<List<Word>> cells(Row row) {
        List<List<Word>> out = new ArrayList<>();
        for (Word w : row.words()) {
            if (out.isEmpty() || w.x() - out.getLast().getLast().end() > 11) out.add(new ArrayList<>());
            out.getLast().add(w);
        }
        return out;
    }

    private static String text(List<Word> words) {
        return String.join(" ", words.stream().map(Word::text).toList());
    }

    private static String shop(List<Row> rows, Set<Integer> inTable) {
        StringBuilder outside = new StringBuilder();
        // "Boots, size 9" inside the table is not the shop.
        for (int i = 0; i < rows.size(); i++) if (!inTable.contains(i)) outside.append(rows.get(i).text()).append('\n');
        String known = (String) Screenshot.details(outside.toString()).get("shop");
        if (!known.isEmpty()) return known;
        for (Row row : rows) {
            Matcher m = SELLER.matcher(row.text());
            if (m.find()) return company(m.group(1));
        }
        for (Row row : rows)
            for (List<Word> cell : cells(row))
                if (COMPANY.matcher(text(cell)).matches() && !text(cell).matches("(?i).*\\b(bill(ed)?|ship|deliver(ed)?) to\\b.*")) return company(text(cell));
        String site = AnyStatement.site(outside.toString());
        return site.isEmpty() ? "" : Character.toUpperCase(site.charAt(0)) + site.substring(1);
    }

    private static String company(String name) {
        Matcher m = COMPANY.matcher(name);
        String s = Store.mask(m.matches() ? m.group(1) : name.split(" {2,}|[,|(]")[0]);
        return s.length() > 40 ? s.substring(0, 40).strip() : s.strip();
    }
}
