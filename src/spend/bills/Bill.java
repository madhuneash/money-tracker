package spend.bills;

import spend.money.*;
import spend.statements.*;

import java.io.IOException;
import java.time.LocalDate;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Reads a photo of a shop bill. The result is a draft for you to correct: nothing is saved here and
 * the photo is deleted once read.
 */
public final class Bill {
    /** pence is what was paid; saved is the money off, so the full price is the two together. */
    public record Item(String name, int quantity, long pence, long saved) {}

    /** A price at the end of a row. A minus before or after marks money off. */
    private static final Pattern PRICE = Pattern.compile(
            "(?:^|\\s)(-\\s?)?[£E]?\\s?([\\dOo]{1,4}\\s?[.,]\\s?[\\dOo]{2})\\s?(-)?(?:\\s?[A-D*])?$");
    private static final Pattern TOTAL = Pattern.compile("(?i)\\b(total|balance d\\w{0,2}|to pay|amount due)\\b");
    private static final Pattern NOT_AN_ITEM = Pattern.compile("(?i)\\b(sold it\\w*|sub\\s?total|total|balance|to pay|change|cash|visa|"
            + "mastercard|card|contactless|vat|savings?|you saved|points|auth|merchant|tender|amount)\\b");
    /** "2 x 1.50" under or before an item: how many were bought. */
    private static final Pattern MANY = Pattern.compile("^(\\d{1,2})\\s?[xX@]\\s?[£E]?\\s?[\\d.,]+.*$");
    /** A phone's status bar, caught in a screenshot: clock, signal and data speed such as "1.38 K/S". */
    public static final Pattern PHONE_BAR = Pattern.compile(
            "(?i)(\\bLTE\\b|\\b[KMB]/S\\b|\\bR?[45]G\\b.*\\bR?[45]G\\b|\\bVo\\b.*\\b(R?4G|5G)\\b|^\\d{1,2}:\\d{2}\\b)");
    /** A unit price left on the end of a name when the "2 x" before it was not read. */
    private static final Pattern UNIT = Pattern.compile(
            "(?:\\s+[xX])?\\s+[£EQ]\\s?([\\dOolI]{1,3}\\s?[.,]\\s?[\\dOo]{2})$");
    /** A quantity and unit price at the end of a name; the reader may see "£0" as "EO" or "Q". */
    private static final Pattern EACH = Pattern.compile(
            "(\\d{1,2})\\s?[xX]\\s+[£EQ]?\\s?[\\dOoQlI]{0,3}\\s?[.,]\\s?[\\dOo]{2}$");
    /** A column heading for the money off beside each price ("AMOUNT SAVING"), as on Iceland's bills. */
    private static final Pattern SAVING_COLUMN = Pattern.compile("(?i)\\bamount\\b.*\\bsavings?\\b");
    /** A column heading for how many of each, before the names ("QTY DESCRIPTION"); faint print reads as "QIY". */
    private static final Pattern QTY_COLUMN = Pattern.compile("(?i)^\\s*[qo0][ti1l][yv]\\b");
    private static final Pattern LEADING_QTY = Pattern.compile("^(\\d{1,2}|[Il|])\\s+(?=\\p{L})");
    /** Money off a group of items ("Mix & Match 3 For £10.00"), not the name of one. */
    private static final Pattern OFFER = Pattern.compile("(?i)\\b(mix|match|for|off|coupon|discount|reward|promo|deal)\\b");
    private static final Pattern DUE = Pattern.compile("(?i)\\b(balance d\\w{0,2}|to pay|amount due)\\b");
    /** An order page puts how many beside the price, under the name: "Qty: 1  £9.99". */
    private static final Pattern QTY_ROW = Pattern.compile("(?i)^[qo0][ti1l][yv]\\s?[:.]?\\s?(\\d{1,2}|[Il|])$");
    /** A product code alone beside the price, with how many; the name is on the row below. */
    private static final Pattern CODE = Pattern.compile("^[A-Za-z]{0,2}\\d{2,}(?:-\\d{2,})+(?:\\s+(\\d{1,2}))?$");
    /** What a product is like, under its name: "Colour : Blue". */
    private static final Pattern TRAIT = Pattern.compile("(?i)^(style|colou?r|size|sku|product code|item (no|code))\\s*[:.#]");
    /** Columns "Item  Qty  Price": how many is the last figure before the price. */
    private static final Pattern ITEM_QTY_PRICE = Pattern.compile("(?i)\\b(item|description|product)\\b.*\\bqty\\b.*\\b(price|total|amount)\\b");
    private static final Pattern LAST_COUNT = Pattern.compile("(?<=\\S)\\s+(\\d{1,2})$");
    /** Rows of an order page that are not part of a product's name. */
    private static final Pattern ORDER_WORDS = Pattern.compile(
            "(?i)(:|\\b(deliver\\w*|arriv\\w*|collect\\w*|di?e?spatch\\w*|return\\w*|orders?|ordered|sold by|details)\\b)");

    public static Map<String, Object> read(byte[] image) throws IOException {
        Screenshot.Reading reading = Screenshot.reading(image);
        List<Screenshot.Line> first = reading.lines();
        Map<String, Object> bill = parse(level(first));
        // A till receipt that adds up. An order page can seem to as well, but its dates and names need its columns.
        boolean order = Invoice.orderPage(reading.words());
        if (gap(bill) == 0 && !order) return bill;
        // An order page or invoice, rather than a till receipt: read by its columns, and kept if it adds up.
        Map<String, Object> page = Map.of();
        if (!reading.words().isEmpty()) {
            page = Invoice.photo(reading.words(), LocalDate.now());
            if (gap(page) == 0) {
                for (String key : List.of("shop", "date")) if ("".equals(page.get(key))) page.put(key, bill.get(key));
                return page;
            }
        }
        if (gap(bill) == 0) return bill;

        // The reader tends to drop half of a price now and then, and which half differs with the size
        // of the image. Read it again a few ways and take each price from whichever reading has it.
        var picture = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(image));
        List<List<Screenshot.Line>> readings = new ArrayList<>(List.of(first));
        // A photo of a bill on a table or in a hand has the prices wherever the paper is, not at the edge.
        double column = priceColumn(first, picture.getWidth());
        double[][] ways = {{column - 0.02, 2}, {0, 1.25}, {column - 0.02, 1.25}};
        for (double[] way : ways) {
            readings.add(Screenshot.linesOf(picture, way[0], way[1]));
            Map<String, Object> again = parse(level(stitch(readings, picture.getWidth(), column)));
            if (gap(again) < gap(bill)) bill = again;
            if (gap(bill) == 0) break;
        }
        // Neither adds up, so it waits to be checked; a printed grand total is still the better figure.
        if (gap(bill) != 0 && (Boolean.TRUE.equals(page.get("grand"))
                || (Long) bill.get("total") == 0 && page.get("total") instanceof Long t && t > 0)) return page;
        return bill;
    }

    /** Receipts put prices in the last quarter of their width. */
    private static final double PRICE_COLUMN = 0.75;
    private static final Pattern WHOLE_PRICE = Pattern.compile(
            "-?\\s?[\\dOo]{1,4}\\s?[.,]\\s?[\\dOo]{2}(?![\\dOo])");


    /** A line that is only a price, as in the price column: "4.49 B", "-0.65", "I .99 A". */
    private static final Pattern PRICE_ONLY = Pattern.compile(
            "^-?\\s?[£E]?\\s?[\\dOolI]{0,4}\\s?[.,]\\s?[\\dOo]{2}\\s?-?\\s?[A-D*]?$");
    /** Words of a line that takes money off the item above. */
    private static final Pattern DISCOUNT_WORDS = Pattern.compile(
            "(?i)(\\boff\\b|coupon|price ?cut|saving|discount|reward|\\bplus\\b|promo|multi ?buy|deal|clubcard|nectar)");

    /**
     * Where the price column starts, as a fraction of the picture's width: just left of the leftmost
     * price that stands on its own on the right. Three quarters across if none is found.
     */
    public static double priceColumn(List<Screenshot.Line> lines, int width) {
        List<Screenshot.Line> prices = rightPrices(lines);
        if (prices.size() < 3 || width <= 0) return PRICE_COLUMN;
        int left = prices.stream().mapToInt(Screenshot.Line::x).min().orElse(0);
        return Math.max(0.3, Math.min(PRICE_COLUMN, (double) left / width));
    }

    /** Prices standing alone to the right of the words. */
    private static List<Screenshot.Line> rightPrices(List<Screenshot.Line> lines) {
        List<Screenshot.Line> words = lines.stream().filter(l -> !PRICE_ONLY.matcher(l.text().strip()).matches()).toList();
        if (words.isEmpty()) return List.of();
        int[] xs = words.stream().mapToInt(Screenshot.Line::x).sorted().toArray();
        int middle = xs[xs.length / 2];
        return lines.stream().filter(l -> PRICE_ONLY.matcher(l.text().strip()).matches() && l.x() > middle).toList();
    }

    /**
     * Lines a photo's price column up with the words beside it. A tilted or curled bill puts each price
     * a little above or below its name, sometimes nearly half a row, and by different amounts down the
     * page as the paper waves. Going down the prices, each is paired with a nearby line of words (or
     * none) so that: as many prices as possible have a partner, money off sits beside words such as
     * "off" or "coupon", and the shift changes little from one price to the next. The meaning settles
     * what the geometry alone cannot: a shift of a whole row also lines everything up, but pairs names
     * with discounts.
     */
    public static List<Screenshot.Line> level(List<Screenshot.Line> lines) {
        List<Screenshot.Line> all = rightPrices(lines).stream().sorted(Comparator.comparingInt(Screenshot.Line::y)).toList();
        if (all.size() < 3) return lines;
        List<Screenshot.Line> words = lines.stream().filter(l -> !all.contains(l))
                .sorted(Comparator.comparingInt(Screenshot.Line::y)).toList();
        if (words.size() < 3) return lines;
        List<Integer> gaps = new ArrayList<>();
        for (int i = 1; i < words.size(); i++) {
            int gap = words.get(i).y() - words.get(i - 1).y();
            if (gap > 4) gaps.add(gap);
        }
        if (gaps.isEmpty()) return lines;
        Collections.sort(gaps);
        double row = gaps.get(gaps.size() / 2);
        // A second price column (the money off beside each price) moves with the price to its left.
        Map<Screenshot.Line, Screenshot.Line> leadOf = new HashMap<>();
        for (Screenshot.Line p : all)
            all.stream().filter(q -> q.x() < p.x() - 10 && Math.abs(q.y() - p.y()) <= row * 0.4)
                    .min(Comparator.comparingInt(q -> Math.abs(q.y() - p.y()))).ifPresent(q -> leadOf.put(p, q));
        List<Screenshot.Line> prices = all.stream().filter(p -> !leadOf.containsKey(p)).toList();
        if (prices.size() < 3) return lines;

        // For each price: the lines of words it might sit beside (index into words), or -1 for none.
        int n = prices.size();
        List<int[]> options = new ArrayList<>();
        for (Screenshot.Line p : prices) {
            List<Integer> near = new ArrayList<>();
            for (int i = 0; i < words.size(); i++)
                if (Math.abs(words.get(i).y() - p.y()) <= row * 0.75) near.add(i);
            near.add(-1);
            options.add(near.stream().mapToInt(Integer::intValue).toArray());
        }
        // cost[j][k]: best total cost with price j paired as options[j][k]; lower is better.
        double[][] cost = new double[n][];
        double[][] shiftOf = new double[n][]; // the shift in force after price j (carried over a "none")
        int[][] wordOf = new int[n][], from = new int[n][];
        for (int j = 0; j < n; j++) {
            int[] o = options.get(j);
            cost[j] = new double[o.length];
            shiftOf[j] = new double[o.length];
            wordOf[j] = new int[o.length];
            from[j] = new int[o.length];
            Screenshot.Line p = prices.get(j);
            for (int k = 0; k < o.length; k++) {
                double reward = 0, shift = 0;
                if (o[k] >= 0) {
                    Screenshot.Line w = words.get(o[k]);
                    shift = w.y() - p.y();
                    String price = p.text().strip();
                    boolean off = price.startsWith("-") || price.endsWith("-");
                    reward = 1 + (off == DISCOUNT_WORDS.matcher(w.text()).find() ? 1 : 0);
                }
                double best = Double.MAX_VALUE;
                int bestFrom = -1, lastWord = -1;
                double carried = shift;
                if (j == 0) {
                    best = -reward + (o[k] >= 0 ? Math.abs(shift) / (row * 0.5) : 0);
                    lastWord = o[k];
                } else {
                    int[] before = options.get(j - 1);
                    for (int b = 0; b < before.length; b++) {
                        int last = wordOf[j - 1][b];
                        if (o[k] >= 0 && last >= o[k]) continue; // pairs keep their order down the page
                        double c = cost[j - 1][b] - reward
                                + (o[k] >= 0 ? Math.abs(shift - shiftOf[j - 1][b]) / (row * 0.15) : 0);
                        if (c < best) {
                            best = c;
                            bestFrom = b;
                            lastWord = o[k] >= 0 ? o[k] : last;
                            carried = o[k] >= 0 ? shift : shiftOf[j - 1][b];
                        }
                    }
                }
                cost[j][k] = best;
                shiftOf[j][k] = carried;
                wordOf[j][k] = lastWord;
                from[j][k] = bestFrom;
            }
        }
        int k = 0;
        for (int i = 1; i < cost[n - 1].length; i++) if (cost[n - 1][i] < cost[n - 1][k]) k = i;
        double[] shifts = new double[n];
        for (int j = n - 1; j >= 0; j--) {
            shifts[j] = shiftOf[j][k];
            k = j > 0 ? from[j][k] : k;
        }
        Map<Screenshot.Line, Double> shiftFor = new HashMap<>();
        for (int j = 0; j < n; j++) shiftFor.put(prices.get(j), shifts[j]);
        List<Screenshot.Line> out = new ArrayList<>(words);
        for (Screenshot.Line p : all) {
            double shift = shiftFor.getOrDefault(p, shiftFor.getOrDefault(leadOf.get(p), 0.0));
            out.add(new Screenshot.Line((int) Math.round(p.y() + shift), p.x(), p.text()));
        }
        return out;
    }

    /** How far the items are from the total; very far when there is no total. */
    private static long gap(Map<String, Object> bill) {
        long total = (Long) bill.get("total"), sum = 0;
        for (Object o : (List<?>) bill.get("items")) sum += (Long) ((Map<?, ?>) o).get("pence");
        // Nothing to pay and nothing charged: everything was free with rewards.
        if (total == 0) return sum == 0 && !((List<?>) bill.get("items")).isEmpty() ? 0 : Long.MAX_VALUE;
        return Math.abs(total - sum);
    }

    /** Names from the first reading, and for each row the first complete price any reading found. */
    public static List<Screenshot.Line> stitch(List<List<Screenshot.Line>> readings, int width) {
        return stitch(readings, width, PRICE_COLUMN);
    }

    public static List<Screenshot.Line> stitch(List<List<Screenshot.Line>> readings, int width, double from) {
        int column = (int) (width * from), wide = Math.max(8, width / 60);
        List<Screenshot.Line> out = new ArrayList<>(readings.get(0).stream().filter(l -> l.x() < column).toList());
        // In a large photo a sixtieth of the width can be more than a row: two prices would merge.
        List<Integer> gaps = new ArrayList<>();
        List<Integer> ys = out.stream().map(Screenshot.Line::y).sorted().toList();
        for (int i = 1; i < ys.size(); i++) if (ys.get(i) - ys.get(i - 1) > 4) gaps.add(ys.get(i) - ys.get(i - 1));
        int near = gaps.size() < 3 ? wide : Math.min(wide, Math.max(6, gaps.stream().sorted().toList().get(gaps.size() / 2) * 2 / 5));
        List<Integer> priced = new ArrayList<>();
        for (var reading : readings) {
            List<Screenshot.Line> right = reading.stream().filter(l -> l.x() >= column)
                    .sorted(Comparator.comparingInt(Screenshot.Line::y)).toList();
            for (int i = 0; i < right.size(); ) {
                int y = right.get(i).y(), end = i;
                while (end < right.size() && right.get(end).y() - y <= near) end++;
                List<Screenshot.Line> row = new ArrayList<>(right.subList(i, end));
                i = end;
                String text = join(row);
                if (WHOLE_PRICE.matcher(text).find() && priced.stream().noneMatch(p -> Math.abs(p - y) <= near)) {
                    priced.add(y);
                    out.add(new Screenshot.Line(y, column, text));
                }
            }
        }
        return out;
    }

    /** A receipt that is already text: copied from a web page, or taken from a PDF. */
    public static Map<String, Object> fromText(String text) {
        List<Screenshot.Line> lines = new ArrayList<>();
        int row = 0;
        for (String line : text.replace(' ', ' ').split("\\R")) {
            if (line.isBlank()) continue;
            // Copied tables separate columns with tabs; a price may also land on a line of its own.
            String clean = line.replace('\t', ' ').replaceAll(" {2,}", " ").strip();
            if (!lines.isEmpty() && clean.matches("-?£?\\d{1,4}\\.\\d\\d-?(\\s?[A-D*])?")) row--;
            lines.add(new Screenshot.Line(row * 30, lines.size(), clean));
            row++;
        }
        if (lines.size() > 1000) throw new IllegalArgumentException("That is too long for one receipt.");
        return parse(lines);
    }

    public static Map<String, Object> parse(List<Screenshot.Line> lines) {
        List<String> rows = rows(lines);
        List<Item> items = new ArrayList<>();
        long total = 0;
        boolean pastItems = false;
        List<String> unpriced = new ArrayList<>(); // names among the items whose price was not read
        List<Integer> unpricedAt = new ArrayList<>();
        List<Long> unpricedSaved = new ArrayList<>(); // money off read under each of them
        boolean savingColumn = false, qtyColumn = false, countLast = rows.stream().anyMatch(r -> ITEM_QTY_PRICE.matcher(r).find());
        int used = -1; // a row already used as the name of the code above it
        long due = 0; // what was left to pay after money off taken at the end
        // The heading is often faint, or its words sit at different heights, so it cannot be relied on. A row
        // that ends in a price and then 0.00 or money off shows the second column is there all the same.
        if (rows.stream().anyMatch(Bill::hasSavingColumn)) savingColumn = true;
        for (int index = 0; index < rows.size(); index++) {
            String text = rows.get(index);
            // A leading 1 is often read apart from the rest of its number: "1 0.50" is 10.50.
            // It may also come out as a small L or capital i: "l.89" is 1.89.
            String row = text.replaceAll("(?<![\\p{L}\\d])([-£E]?)[lI]\\s?(?=[.,]\\s?\\d\\d(?!\\d))", "$11");
            // After a product code, "1 9.00" is one at 9.00.
            if (!row.matches("[A-Za-z]{0,2}\\d{2,}(-\\d{2,})+\\s.*")) row = row.replaceAll("(?<![\\d.,])([-£E]?1) (?=\\d{1,2}[.,]\\d\\d)", "$1");
            if (index == used) continue;
            if (PHONE_BAR.matcher(row).find()) continue;
            Matcher price = PRICE.matcher(row);
            if (!price.find()) {
                if (items.isEmpty() && SAVING_COLUMN.matcher(row).find()) savingColumn = true;
                if (items.isEmpty() && QTY_COLUMN.matcher(row).find()) qtyColumn = true;
                if (!pastItems && !items.isEmpty() && !NOT_AN_ITEM.matcher(row).find() && !TRAIT.matcher(row).find()
                        && !row.matches("(?i).*(kg|/kg|@|coupon|reward|off|cut|plus).*")
                        && row.chars().filter(Character::isLetter).count() >= 4) {
                    unpriced.add(row);
                    unpricedAt.add(items.size());
                    unpricedSaved.add(0L);
                }
                continue;
            }
            long pence = Csv.pence(price.group(2).replace(" ", "").replace(',', '.').replace('O', '0').replace('o', '0'));
            String name = row.substring(0, price.start()).strip();
            if (TOTAL.matcher(name).find() && !name.toLowerCase(Locale.UK).contains("sub")
                    && !name.toLowerCase(Locale.UK).contains("saving")
                    && !name.toLowerCase(Locale.UK).contains("discount")) {
                total = Math.max(total, pence);
                if (DUE.matcher(name).find() && pence > 0) due = pence;
            }
            boolean off = price.group(1) != null || price.group(3) != null;
            // Under an "AMOUNT SAVING" heading each item has two prices: its price, then the money off it.
            long columnSaved = 0;
            Matcher first = savingColumn && !pastItems ? PRICE.matcher(name) : null;
            boolean both = first != null && first.find();
            if (both && first.group(1) == null && first.group(3) == null) {
                long full = Csv.pence(first.group(2).replace(" ", "").replace(',', '.').replace('O', '0').replace('o', '0'));
                columnSaved = Math.min(pence, full);
                pence = full - columnSaved;
                name = name.substring(0, first.start()).strip();
                off = false;
            }
            // Only the saving was read beside a name: it must never pass for the price.
            if (savingColumn && !pastItems && !both && (off || pence == 0) && name.chars().filter(Character::isLetter).count() >= 4
                    && !NOT_AN_ITEM.matcher(name).find() && !OFFER.matcher(name).find()) {
                unpriced.add(qtyColumn ? LEADING_QTY.matcher(name).replaceFirst("") : name);
                unpricedAt.add(items.size());
                unpricedSaved.add(pence);
                continue;
            }
            if (off && !pastItems && !TOTAL.matcher(name).find()) {
                // Money off, such as a loyalty saving, belongs to the item above it.
                // Under a name whose own price was not read, it is that item's, not the one before.
                if (!unpriced.isEmpty() && unpricedAt.getLast() == items.size()) {
                    unpricedSaved.set(unpricedSaved.size() - 1, unpricedSaved.getLast() + pence);
                } else if (!items.isEmpty()) {
                    Item last = items.removeLast();
                    long taken = Math.min(pence, last.pence());
                    items.add(new Item(last.name(), last.quantity(), last.pence() - taken, last.saved() + taken));
                }
                continue;
            }
            if (NOT_AN_ITEM.matcher(name).find()) {
                // Everything after the total is about how it was paid.
                if (TOTAL.matcher(name).find() && !name.toLowerCase(Locale.UK).contains("sub")) pastItems = true;
                continue;
            }
            if (pastItems) continue;
            Matcher many = MANY.matcher(name);
            if (many.matches() && !items.isEmpty()) {
                Item last = items.removeLast();
                items.add(new Item(last.name(), Integer.parseInt(many.group(1)), pence, last.saved()));
                continue;
            }
            // "2 x £2.89" on the same row as the item gives the quantity. The line's price divided by the
            // unit price is more reliable than the count read, which can merge with a product code.
            int quantity = 1;
            Matcher last = countLast ? LAST_COUNT.matcher(name) : null;
            if (last != null && last.find()) {
                quantity = Math.max(1, Integer.parseInt(last.group(1)));
                name = name.substring(0, last.start());
            }
            // The price level with "Style" or "Colour": the name is the first row above that is neither.
            if (TRAIT.matcher(name).find()) {
                int up = index - 1;
                while (up >= 0 && TRAIT.matcher(rows.get(up)).find()) up--;
                if (up < 0 || PRICE.matcher(rows.get(up)).find() || !named(rows.get(up))) continue;
                name = rows.get(up);
                Matcher many2 = countLast ? LAST_COUNT.matcher(name) : null;
                if (many2 != null && many2.find()) {
                    quantity = Math.max(1, Integer.parseInt(many2.group(1)));
                    name = name.substring(0, many2.start());
                }
                int k = unpriced.lastIndexOf(rows.get(up));
                if (k >= 0) {
                    unpriced.remove(k);
                    unpricedAt.remove(k);
                    unpricedSaved.remove(k);
                }
            }
            Matcher code = CODE.matcher(name);
            if (code.matches() && index + 1 < rows.size() && named(rows.get(index + 1)) && !PRICE.matcher(rows.get(index + 1)).find()) {
                if (code.group(1) != null) quantity = Math.max(1, Integer.parseInt(code.group(1)));
                used = index + 1;
                name = rows.get(used);
            }
            Matcher ordered = QTY_ROW.matcher(name);
            List<String> above = ordered.find() ? nameAbove(rows, index) : List.of();
            if (!above.isEmpty()) {
                quantity = ordered.group(1).matches("\\d+") ? Math.max(1, Integer.parseInt(ordered.group(1))) : 1;
                name = String.join(" ", above);
                // Those rows were kept as names still looking for a price: this is it.
                for (int k = unpriced.size() - 1; k >= 0; k--)
                    if (above.contains(unpriced.get(k))) {
                        unpriced.remove(k);
                        unpricedAt.remove(k);
                        unpricedSaved.remove(k);
                    }
            }
            Matcher counted = qtyColumn ? LEADING_QTY.matcher(name) : null;
            if (counted != null && counted.find()) {
                // A faint 1 reads as I or l.
                quantity = counted.group(1).matches("\\d+") ? Math.max(1, Integer.parseInt(counted.group(1))) : 1;
                name = name.substring(counted.end());
            }
            Matcher each = EACH.matcher(name), unit = UNIT.matcher(name);
            long one = 0;
            if (unit.find())
                one = Csv.pence(unit.group(1).replace(" ", "").replace(',', '.')
                        .replace('O', '0').replace('o', '0').replace('l', '1').replace('I', '1'));
            if (each.find()) {
                quantity = Integer.parseInt(each.group(1));
                name = name.substring(0, each.start());
            } else if (one > 0) name = name.substring(0, unit.start(0));
            if (one > 0 && pence % one == 0 && pence / one >= 1 && pence / one <= 99) quantity = (int) (pence / one);
            // A count whose unit price was not read at all: "Peelers3 x".
            Matcher bare = Pattern.compile("(\\d)\\s?[xX]$").matcher(name.strip());
            if (bare.find()) {
                quantity = Integer.parseInt(bare.group(1));
                name = name.strip().substring(0, bare.start());
            }
            // Product codes after a name mean nothing to a person.
            // A code starting 00 may have lost its last digits to the count that followed it.
            // A 1 before a unit is often read as a capital i or small L: "Carrots Ikg".
            name = name.replaceAll("(?<=\\s)[Il](?=(kg|g|ml|l|ltr|k)\\b)", "1")
                    .replaceAll("\\b([Mm])i\\s?[1lI]k\\b", "$1ilk"); // "Milk" read as "Mi 1k"
            name = name.replaceAll("\\s+\\d{4,}\\b", "").replaceAll("\\s+[xX]$", "")
                    .replaceAll("\\s+00\\d*$", "").strip();
            if (name.chars().filter(Character::isLetter).count() >= 2)
                items.add(new Item(Store.mask(name.length() > 60 ? name.substring(0, 60) : name), quantity, pence, columnSaved));
        }
        // Money off taken at the end ("Mix & Match", then "Balance due"): what was paid is the balance.
        if (due > 0 && due < total) total = due;
        // One item without a price can only be what is left of the total.
        long left = total - items.stream().mapToLong(Item::pence).sum();
        if (unpriced.size() == 1 && left > 0 && left < 10_000) {
            String name = unpriced.get(0).replaceAll("\\s+\\d{1,2}\\.?$", "").replaceAll("\\s+\\d{6,8}\\b", "").strip();
            int count = 1;
            Matcher counted = Pattern.compile("(\\d)\\s?[xX]\\b.*$").matcher(name);
            if (counted.find()) {
                count = Integer.parseInt(counted.group(1));
                name = name.substring(0, counted.start()).strip();
            }
            items.add(unpricedAt.get(0),
                    new Item(Store.mask(name.length() > 60 ? name.substring(0, 60) : name), count, left, unpricedSaved.get(0)));
        }
        // How it was paid, judged only from the lines after the total.
        String tender = "";
        boolean after = false;
        List<Long> byGift = new ArrayList<>(), others = new ArrayList<>();
        boolean cash = false;
        for (String row : rows) {
            String low = row.toLowerCase(Locale.UK);
            if (TOTAL.matcher(low).find() && !low.contains("sub")) after = true;
            if (!after) continue;
            boolean gifted = low.matches(".*(gift ?card|voucher).*");
            Matcher price = PRICE.matcher(row);
            if (price.find() && price.group(1) == null && price.group(3) == null
                    && !low.matches(".*(remaining|saving|change|sub ?total).*") && !(gifted && low.contains("balance"))) {
                long amount = Csv.pence(price.group(2).replace(" ", "").replace(',', '.').replace('O', '0').replace('o', '0'));
                (gifted ? byGift : others).add(amount);
                cash |= !gifted && low.matches(".*\\bcash\\b.*");
            }
            if (gifted) tender = "gift";
            else if (tender.isEmpty() && low.matches(".*(visa|mastercard|debit|contactless).*")) tender = "card";
        }
        // An order page names the card above the total: "Visa Card ending 1234".
        if (tender.isEmpty() && rows.stream().anyMatch(r -> r.matches("(?i).*\\b(visa|mastercard|amex|card)\\b.*\\bending\\b.*")
                && !r.matches("(?i).*(gift|voucher).*"))) tender = "card";
        // Part gift card, part bank card or cash: only when the two amounts printed make up the total.
        long gift = 0;
        for (long part : new long[] {byGift.stream().mapToLong(Long::longValue).sum(), byGift.isEmpty() ? 0 : byGift.get(0)})
            if (gift == 0 && part > 0 && part < total && others.contains(total - part)) gift = part;
        if (gift > 0) tender = cash ? "cash" : "card";
        String all = String.join("\n", rows), shop = ShopName.of(rows);
        // Argos's app never names itself on an order, but only it has both a Trolley and a Wishlist along the bottom.
        if (shop.isEmpty() && all.matches("(?is).*\\btrolley\\b.*") && all.matches("(?is).*\\bwishlist\\b.*")) shop = "Argos";
        return Store.map("shop", shop, "date", BillDate.find(rows, LocalDate.now()), "total", total, "tender", tender, "gift", gift,
                "items", items.stream().limit(100)
                        .map(i -> Store.map("name", i.name(), "quantity", i.quantity(), "pence", i.pence(),
                                "saved", i.saved())).toList());
    }

    /** Whether a row may be a product's name. */
    private static boolean named(String row) {
        return row.chars().filter(Character::isLetter).count() >= 3 && !NOT_AN_ITEM.matcher(row).find();
    }

    /** The product's name on an order page: up to three rows above its "Qty" row, past any product code. */
    private static List<String> nameAbove(List<String> rows, int at) {
        List<String> name = new ArrayList<>();
        for (int j = at - 1; j >= 0; j--) {
            String row = rows.get(j).strip();
            if (row.matches("[\\d ]*")) continue;
            if (name.size() == 3 || row.chars().filter(Character::isLetter).count() < 2 || PRICE.matcher(row).find()
                    || NOT_AN_ITEM.matcher(row).find() || ORDER_WORDS.matcher(row).find() || PHONE_BAR.matcher(row).find()) break;
            name.addFirst(row);
        }
        return name;
    }

    /** A price, then a second one that is 0.00 or money off: "LARGE EGGS £2.50 £0.00". */
    private static boolean hasSavingColumn(String row) {
        Matcher second = PRICE.matcher(row);
        if (!second.find()) return false;
        Matcher first = PRICE.matcher(row.substring(0, second.start()));
        if (!first.find() || first.group(1) != null || first.group(3) != null) return false;
        boolean off = second.group(1) != null || second.group(3) != null;
        return (off || second.group(2).replaceAll("[^\\dOo]", "").matches("[0Oo]+"))
                && row.substring(0, first.start()).chars().filter(Character::isLetter).count() >= 3
                && !NOT_AN_ITEM.matcher(row).find();
    }

    /** Puts the pieces the reader found on the same height back into one row, left to right. */
    private static List<String> rows(List<Screenshot.Line> lines) {
        List<Screenshot.Line> sorted = lines.stream().sorted(Comparator.comparingInt(Screenshot.Line::y)).toList();
        // Pieces of one row sit within a few pixels of each other; rows are much further apart. The
        // usual row spacing is the middle one of the larger steps down the page.
        List<Integer> gaps = new ArrayList<>();
        for (int i = 1; i < sorted.size(); i++) {
            int gap = sorted.get(i).y() - sorted.get(i - 1).y();
            if (gap > 8) gaps.add(gap);
        }
        Collections.sort(gaps);
        int near = gaps.isEmpty() ? 12 : Math.max(8, gaps.get(gaps.size() / 2) * 2 / 5);

        List<String> rows = new ArrayList<>();
        List<Screenshot.Line> row = new ArrayList<>();
        for (var line : sorted) {
            if (!row.isEmpty() && line.y() - row.get(0).y() > near) {
                rows.add(join(row));
                row.clear();
            }
            row.add(line);
        }
        if (!row.isEmpty()) rows.add(join(row));
        return rows;
    }

    private static String join(List<Screenshot.Line> row) {
        return String.join(" ", row.stream().sorted(Comparator.comparingInt(Screenshot.Line::x))
                .map(l -> l.text().strip()).toList());
    }
}
