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
    private static final Pattern BEST_TOTAL = Pattern.compile("(?i)\\b(grand total|order total|invoice total|total payable|total( (price|cost|amount|value))? paid|amount paid|total charged|total amount payable|you paid|total for this order)\\b");
    private static final Pattern GOOD_TOTAL = Pattern.compile("(?i)\\b(amount due|balance due|total due|total amount|total to pay|amount payable|total \\(?inc\\w*\\.? (vat|gst|tax)\\)?)");
    private static final Pattern PLAIN_TOTAL = Pattern.compile("(?i)^\\W*total( ?\\(?(£|₹|gbp|inr)\\)?)?\\W*$");
    /** Any other wording, such as "Total price": taken only with its amount beside it, and when nothing above is there. */
    private static final Pattern ANY_TOTAL = Pattern.compile("(?i)^\\W*total\\b");
    private static final Pattern BY_CARD = Pattern.compile("(?i)^\\W*(?:\\w{1,2}\\W+|\\w)??(paid (by|with) )?((credit|debit|bank) )?(card( payment)?|visa|mastercard|amex|american express|paypal|apple pay|google pay|klarna|cash)\\b.*");
    private static final Pattern NOT_THE_TOTAL = Pattern.compile("(?i)\\b(sub ?-?total|before|excl\\w*|ex|net|savings?|discount|total (vat|tax|gst|items|qty|quantity))\\b");
    private static final Pattern DELIVERY = Pattern.compile("(?i)^\\W*(shipping|postage|delivery|p ?& ?p|carriage|packaging)\\b.*");
    private static final Pattern DISCOUNT = Pattern.compile("(?i)\\b(discount|promotions?( applied)?|voucher|coupon|money off|you saved)\\b");
    /** Details printed under an item that are not part of its name. */
    private static final Pattern ITEM_DETAILS = Pattern.compile("(?i)^\\W*(asin|sku|hsn|sac|sold by|seller|condition|product code|item code|item no|serial|imei|barcode|ean|vat|gst|igst|cgst|sgst|dispatched|delivered|returns?)\\b.*|^[A-Z0-9]{8,}$");
    private static final Pattern SELLER = Pattern.compile("(?i)\\b(?:sold by|seller|supplied by|supplier|retailer)\\s*:?\\s+(.{2,60})");
    private static final Pattern COMPANY = Pattern.compile("(?i)^\\W*(.{2,45}?),?\\s+(?:ltd|limited|plc|llp|inc|gmbh|pvt\\.? ltd|private limited|s\\.?a\\.?r\\.?l|b\\.?v)\\b.*");

    private static final Pattern GRAND_TOTAL = Pattern.compile("(?i)\\bgrand total\\b");
    private static final Pattern SUBTOTAL = Pattern.compile("(?i)\\b(items?(\\(s\\))? )?sub ?-?total\\b");
    private static final Pattern GIFT = Pattern.compile("(?i)\\b[a-z]?gift ?(card|certificate|voucher|balance)|\\b(one4all|love2shop)\\b|\\b(store|account) credit\\b");
    /** Money printed on a bill that is not the price of something bought. */
    private static final Pattern NOT_A_PRICE = Pattern.compile("(?i)\\b(totals?|sub ?-?total|vat|gst|tax|visa|mastercard|amex|maestro|paypal|card|payments?|paid|ending|refund\\w*|transactions?"
            + "|points|balance|you saved?|rrp|was|import|fees?)\\b");
    /** Cards that are bought, not paid with. */
    private static final Pattern CARD_BOUGHT = Pattern.compile("(?i)\\b(memory|sd|sdhc|sdxc|micro ?sd\\w*|graphics|video|sound|network|capture|sim|greetings?|birthday|christmas|playing|trading) cards?\\b");
    /** A new parcel: what comes before it is not the name of what is in it. */
    private static final Pattern PARCEL = Pattern.compile("(?i)^\\W*(delivered|arriving|arrived|dispatched|shipped|not yet dispatched|out for delivery|collected|refunded|return (complete|received)|items? ordered|order (details|summary))\\b.*");
    /** Words an order page prints around an item. */
    private static final Pattern PAGE_WORDS = Pattern.compile("(?i)^\\W*(your (package|parcel|order)|package was|parcel was|it was|handed|left (in|near|with|at|by)|signed|buy (it )?again|view |track |write a|leave |share |ask |get "
            + "|return|replace|problem|invoice|print|page \\d|https?:|www\\.|eligible|in stock|gift options|[qo]ty\\b|quantity\\b).*");

    /** An amount and the words that label it: those just before it, not an address printed further left. */
    private record Labelled(int row, String label, Money money) {}

    /** What the bill says about itself, apart from its items. off: money taken off; gift: paid by gift card. */
    private record Summary(long total, long subtotal, long delivery, long off, long gift, Set<Integer> rows) {}

    /** A line of the table being read. */
    private static final class Line {
        String name = "";
        final List<String> more = new ArrayList<>();
        boolean named, ended;
        int quantity = 1;
        List<Money> money = List.of();
    }

    private Invoice() {}

    private static final Pattern INVOICE_NUMBER = Pattern.compile("(?i)\\b(?:invoice|bill|receipt)\\s*(?:#|no\\b\\.?|number|id)\\s*[:.#]?\\s*((?=\\S*\\d)[A-Z0-9][\\w/-]{3,})");
    private static final Pattern ORDER_NUMBER = Pattern.compile("(?i)\\border\\s*(?:#|no\\b\\.?|number|id)\\s*[:.#]?\\s*((?=\\S*\\d)[A-Z0-9][\\w/-]{3,})");
    private static final Pattern PAYMENT = Pattern.compile("(?i)\\bpayment ref\\w*\\.?\\s*(?:id|no\\b\\.?|number|#)?\\s*[:.#]?\\s*((?=\\S*\\d)[\\w-]{6,})");
    private static final Pattern FIRST_PAGE = Pattern.compile("(?i)\\bpage\\s*1\\s*(?:of|/)\\s*\\d+\\b");

    private static String number(List<Row> rows, Pattern kind) {
        for (Row r : rows) {
            Matcher m = kind.matcher(r.text());
            if (m.find()) return m.group(1).toUpperCase(Locale.UK);
        }
        return "";
    }

    /**
     * Every bill in a file, which may hold several, each starting on a page of its own. Bills paid together (the
     * same payment reference or, where none is printed, the same order) are one, as they are to the bank; a second
     * copy of a bill is left out.
     */
    public static List<Map<String, Object>> bills(List<Row> page, LocalDate today) {
        List<List<Row>> sheets = new ArrayList<>();
        for (Row r : page) {
            if (sheets.isEmpty() || sheets.getLast().getLast().page() != r.page()) sheets.add(new ArrayList<>());
            sheets.getLast().add(r);
        }
        if (sheets.size() < 2 || sheets.size() > 60) return List.of(read(page, today));
        List<List<Row>> parts = sheets;
        if (!sheets.stream().allMatch(s -> proved(read(s, today)))) {
            // A page belongs to the bill before it unless it says it is a first page or has another number.
            parts = new ArrayList<>();
            String current = "";
            for (List<Row> sheet : sheets) {
                String number = number(sheet, INVOICE_NUMBER);
                boolean other = !number.isEmpty() && !current.isEmpty() && !number.equals(current);
                if (parts.isEmpty() || other || sheet.stream().anyMatch(r -> FIRST_PAGE.matcher(r.text()).find())) {
                    parts.add(new ArrayList<>());
                    current = "";
                }
                parts.getLast().addAll(sheet);
                if (!number.isEmpty()) current = number;
            }
        }
        if (parts.size() == 1) return List.of(read(page, today));
        Map<String, Map<String, Object>> bills = new java.util.LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        boolean sure = true;
        for (int i = 0; i < parts.size(); i++) {
            Map<String, Object> bill = read(parts.get(i), today);
            if ((Long) bill.get("total") == 0 && ((List<?>) bill.get("items")).isEmpty()) continue; // terms, or a blank back
            if (!seen.add(number(parts.get(i), INVOICE_NUMBER) + bill)) continue;
            sure &= proved(bill);
            String paid = number(parts.get(i), PAYMENT), order = number(parts.get(i), ORDER_NUMBER);
            String key = paid.isEmpty() && order.isEmpty() ? "" + i : bill.get("shop") + "|" + bill.get("date") + "|" + (paid.isEmpty() ? order : paid);
            bills.merge(key, bill, Invoice::together);
        }
        if (!sure || bills.isEmpty()) {
            Map<String, Object> whole = read(page, today);
            if (bills.isEmpty() || proved(whole)) return List.of(whole);
        }
        return List.copyOf(bills.values());
    }

    private static Map<String, Object> together(Map<String, Object> a, Map<String, Object> b) {
        Map<String, Object> both = new java.util.LinkedHashMap<>(a);
        for (String sum : List.of("total", "gift")) both.put(sum, (Long) a.get(sum) + (Long) b.get(sum));
        List<Object> items = new ArrayList<>((List<?>) a.get("items"));
        items.addAll((List<?>) b.get("items"));
        both.put("items", items.stream().limit(100).toList());
        if (!a.get("tender").equals(b.get("tender"))) both.put("tender", "");
        return both;
    }

    /** Its products add up to its total. */
    private static boolean proved(Map<String, Object> bill) {
        List<?> items = (List<?>) bill.get("items");
        return !"".equals(bill.get("date")) && (Long) bill.get("total") > 0 && !items.isEmpty()
                && bill.get("total").equals(items.stream().mapToLong(i -> (Long) ((Map<?, ?>) i).get("pence")).sum());
    }

    private static final Pattern ORDER_PAGE = Pattern.compile("(?i)\\border (number|summary|details|date|placed|information)\\b|\\bpayment information\\b");

    /** Whether a photo is of a shop's order page rather than a till receipt. */
    static boolean orderPage(List<PdfWords.Box> words) {
        return PdfWords.placed(words).stream().anyMatch(r -> ORDER_PAGE.matcher(r.text()).find());
    }

    /** An order page or invoice from a photo or screenshot: of the ways it may be laid out, the one whose figures agree. */
    public static Map<String, Object> photo(List<PdfWords.Box> words, LocalDate today) {
        Map<String, Object> best = null;
        int most = -1;
        for (List<Row> view : PdfWords.views(words)) {
            Map<String, Object> bill = read(view, today);
            long total = (Long) bill.get("total"), sum = ((List<?>) bill.get("items")).stream().mapToLong(i -> (Long) ((Map<?, ?>) i).get("pence")).sum();
            int score = (total > 0 && sum == total ? 16 : 0) + (total > 0 ? 8 : 0) + ("".equals(bill.get("date")) ? 0 : 4)
                    + ((Long) bill.get("gift") > 0 ? 2 : 0) + ("".equals(bill.get("shop")) ? 0 : 1);
            if (score > most) {
                most = score;
                best = bill;
            }
        }
        return best;
    }

    /** Every bill in a PDF as uploaded. */
    public static List<Map<String, Object>> readAll(byte[] pdf, String password) throws java.io.IOException {
        List<Row> rows = PdfWords.read(pdf, password);
        if (!rows.isEmpty()) return bills(rows, LocalDate.now());
        // A scan of several bills: each page read on its own, and taken only if every bill adds up.
        try (var document = org.apache.pdfbox.Loader.loadPDF(pdf, password)) {
            int pages = document.getNumberOfPages();
            if (pages > 1 && pages <= 10) {
                var renderer = new org.apache.pdfbox.rendering.PDFRenderer(document);
                for (int i = 0; i < pages; i++) {
                    var box = document.getPage(i).getCropBox();
                    var png = new java.io.ByteArrayOutputStream();
                    javax.imageio.ImageIO.write(renderer.renderImage(i, Math.min(1600 / Math.max(1, box.getWidth()), 2900 / Math.max(1, box.getHeight()))), "png", png);
                    for (Row r : PdfWords.placed(Screenshot.reading(png.toByteArray()).words())) rows.add(new Row(i + 1, r.y(), r.words()));
                }
                List<Map<String, Object>> bills = rows.isEmpty() ? List.of() : bills(rows, LocalDate.now());
                if (!bills.isEmpty() && bills.stream().allMatch(Invoice::proved)) return bills;
            }
        }
        return List.of(read(pdf, password));
    }

    /** A PDF of one bill. One that is only a picture (a scan) is drawn and read like a photo. */
    public static Map<String, Object> read(byte[] pdf, String password) throws java.io.IOException {
        List<Row> rows = PdfWords.read(pdf, password);
        if (!rows.isEmpty()) return read(rows, LocalDate.now());
        try (var document = org.apache.pdfbox.Loader.loadPDF(pdf, password); var png = new java.io.ByteArrayOutputStream()) {
            if (document.getNumberOfPages() == 0) throw new IllegalArgumentException("This PDF has no pages.");
            // Up to three pages, one below the other, each drawn about 1,600 dots wide whatever size it claims to be.
            var renderer = new org.apache.pdfbox.rendering.PDFRenderer(document);
            List<java.awt.image.BufferedImage> pages = new ArrayList<>();
            for (int i = 0; i < Math.min(3, document.getNumberOfPages()); i++) {
                var box = document.getPage(i).getCropBox();
                pages.add(renderer.renderImage(i, Math.min(1600 / Math.max(1, box.getWidth()), 2900 / Math.max(1, box.getHeight()))));
            }
            var all = new java.awt.image.BufferedImage(pages.stream().mapToInt(java.awt.image.BufferedImage::getWidth).max().orElse(1),
                    pages.stream().mapToInt(java.awt.image.BufferedImage::getHeight).sum(), java.awt.image.BufferedImage.TYPE_INT_RGB);
            var g = all.createGraphics();
            g.setColor(java.awt.Color.WHITE);
            g.fillRect(0, 0, all.getWidth(), all.getHeight());
            int top = 0;
            for (var p : pages) {
                g.drawImage(p, 0, top, null);
                top += p.getHeight();
            }
            g.dispose();
            javax.imageio.ImageIO.write(all, "png", png);
            return Bill.read(png.toByteArray());
        }
    }

    /** The same shape as Bill.parse, so everything after reading is shared. */
    public static Map<String, Object> read(List<Row> page, LocalDate today) {
        if (page.isEmpty()) throw new IllegalArgumentException("No text found. This PDF may be a scan: take a photo of the bill instead.");
        List<Row> rows = page.stream().map(r -> new Row(r.page(), r.y(), PdfWords.joined(r.words()))).toList();
        // Where prices are written £12.99, "2,25" is a flat and a house number.
        if (rows.stream().flatMap(r -> r.words().stream()).anyMatch(w -> w.text().matches("[£₹][\\d,]*\\d\\.\\d\\d")))
            rows = rows.stream().map(r -> new Row(r.page(), r.y(), r.words().stream()
                    .map(w -> w.text().matches("\\d+,\\d\\d") ? new Word(w.x(), w.end(), w.text().replace(",", ", ")) : w).toList())).toList();
        Summary summary = summary(rows);
        long total = summary.total() > 0 ? summary.total() : total(rows);
        List<Line> lines = new ArrayList<>();
        long[] extras = new long[2]; // delivery, money off
        Set<Integer> inTable = new HashSet<>();
        table(rows, lines, extras, inTable);
        List<Bill.Item> items = priced(lines, extras, total);
        if (items.stream().mapToLong(Bill.Item::pence).sum() != total) {
            // No table, or one that does not add up: an order page, where each item is a name with a price below it.
            List<Bill.Item> loose = loose(rows, summary, total);
            if (items.isEmpty() || loose.stream().mapToLong(Bill.Item::pence).sum() == total) items = loose;
            // A payment line with a stray figure on it, such as the clock in a photo of a screen, is not an item.
            List<Bill.Item> bought = items.stream().filter(i -> !GIFT.matcher(i.name()).find() && !BY_CARD.matcher(i.name()).matches()).toList();
            if (!bought.isEmpty() && items.stream().mapToLong(Bill.Item::pence).sum() != total
                    && bought.stream().mapToLong(Bill.Item::pence).sum() == total) items = bought;
        }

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
        // Postage alone is not what was bought.
        if (theirs.stream().allMatch(i -> DELIVERY.matcher(String.valueOf(((Map<?, ?>) i).get("name"))).matches())) theirs = List.of();
        long theirSum = theirs.stream().mapToLong(i -> (Long) ((Map<?, ?>) i).get("pence")).sum();
        boolean usePlain = items.isEmpty() || (sum != total && theirSum == total && !theirs.isEmpty());

        String date = date(rows, today);
        long gift = plain.get("gift") instanceof Long g && g < total && plain.get("total").equals(total) ? g : 0;
        String tender = String.valueOf(plain.getOrDefault("tender", ""));
        // Gift cards and a bank card, each with its amount: they are what was paid when they add up to the total.
        long byGift = 0, byCard = 0;
        for (Labelled l : labelled(rows)) {
            if (GIFT.matcher(l.label()).find()) byGift += l.money().pence();
            else if (BY_CARD.matcher(l.label()).matches()) byCard += l.money().pence();
        }
        if (byGift > 0 && byCard > 0 && byGift + byCard == total) {
            gift = byGift;
            if (tender.equals("gift")) tender = "";
        }
        // Several gift cards, proven by the amount the bank card paid, are more than the largest line.
        if (summary.gift() > 0 && gift <= summary.gift()) {
            gift = summary.gift() < total ? summary.gift() : 0;
            tender = gift == 0 ? "gift" : tender.equals("gift") ? "" : tender;
        }
        return Store.map("shop", shop(rows, inTable), "date", date, "total", total,
                "tender", tender, "gift", gift, "grand", summary.total() > 0,
                "items", usePlain ? theirs : items.stream().limit(100).map(i -> Store.map("name", i.name(), "quantity", i.quantity(),
                        "pence", i.pence(), "saved", i.saved())).toList());
    }

    // ------------------------------------------------------------------ the summary: totals, delivery, money off

    private static List<Labelled> labelled(List<Row> rows) {
        List<Labelled> out = new ArrayList<>();
        for (int i = 0; i < rows.size(); i++) {
            String label = "";
            for (List<Word> cell : cells(rows.get(i))) {
                StringBuilder words = new StringBuilder();
                for (Word w : cell) {
                    Money m = PdfWords.money(w);
                    if (m == null) words.append(words.isEmpty() ? "" : " ").append(w.text());
                    else out.add(new Labelled(i, words.isEmpty() ? label : words.toString(), m));
                }
                if (!words.isEmpty()) label = words.toString();
            }
        }
        return out;
    }

    private static Summary summary(List<Row> rows) {
        long grand = -1, plain = 0, subtotal = 0, delivery = 0, off = 0, gift = 0;
        Set<Integer> at = new HashSet<>();
        for (Labelled l : labelled(rows)) {
            String label = l.label();
            long p = l.money().pence();
            boolean known = true;
            if (GRAND_TOTAL.matcher(label).find()) grand = Math.max(grand, p);
            else if (SUBTOTAL.matcher(label).find()) subtotal = Math.max(subtotal, p);
            else if (GIFT.matcher(label).find()) gift = Math.max(gift, p);
            else if (PLAIN_TOTAL.matcher(label).matches()) plain = Math.max(plain, p);
            else if (l.money().sign() < 0 || DISCOUNT.matcher(label).find()) off += p;
            else if (DELIVERY.matcher(label).matches()) delivery += p;
            else known = NOT_A_PRICE.matcher(CARD_BOUGHT.matcher(label).replaceAll("")).find() || BEST_TOTAL.matcher(label).find() || GOOD_TOTAL.matcher(label).find();
            if (known) at.add(l.row());
        }
        if (delivery == off) delivery = off = 0; // free delivery, printed as a charge and its refund
        // A grand total is what is left after a gift card; the bill itself came to both together. When the
        // printed sums say the gift card is already inside it, it stands as it is.
        long total = Math.max(grand, 0);
        if (grand >= 0 && gift > 0 && !(subtotal > 0 && subtotal + delivery - off == grand)
                && (grand == 0 || plain == grand + gift || subtotal + delivery - off == grand + gift)) total = grand + gift;
        else if (grand >= 0 && gift > grand) gift = 0;
        return new Summary(total, subtotal, delivery, off, grand >= 0 ? gift : 0, at);
    }

    /** Items without a table around them. Proven, like everything else, by adding up to the total. */
    private static List<Bill.Item> loose(List<Row> rows, Summary s, long total) {
        List<String> names = new ArrayList<>();
        List<Long> prices = new ArrayList<>();
        List<Integer> counts = new ArrayList<>();
        List<String> name = new ArrayList<>();
        int count = 1;
        boolean ended = false, beside = false; // beside: the last price was on the line of its name
        for (int i = 0; i < rows.size(); i++) {
            Row row = rows.get(i);
            if (s.rows().contains(i)) {
                name.clear();
                count = 1;
                ended = false;
                continue;
            }
            List<Money> money = row.words().stream().map(PdfWords::money).filter(Objects::nonNull).toList();
            StringBuilder text = new StringBuilder();
            for (List<Word> cell : cells(row)) {
                String words = text(cell.stream().filter(w -> PdfWords.money(w) == null && !w.text().matches("[£₹]")).toList());
                // How many, printed over the picture beside the name.
                if (words.matches("[1-9]\\d?")) count = Integer.parseInt(words);
                else if (!words.isEmpty()) text.append(text.isEmpty() ? "" : " ").append(words);
            }
            String words = text.toString().strip();
            Matcher many = Pattern.compile("(?i)\\b(?:[qo]ty|quantity)\\s*:?\\s*(\\d{1,2})\\b|^(\\d{1,2})\\s?(?:x|of:?)\\s+(?=\\S)").matcher(words);
            if (many.find()) {
                count = Math.max(1, Integer.parseInt(many.group(1) != null ? many.group(1) : many.group(2)));
                words = (words.substring(0, many.start()) + words.substring(many.end())).strip();
                if (beside && words.isEmpty() && money.isEmpty()) {
                    // Printed under an item that already has its price.
                    counts.set(counts.size() - 1, count);
                    count = 1;
                    beside = false;
                    continue;
                }
            }
            if (PARCEL.matcher(words).matches()) {
                name.clear();
                count = 1;
                ended = false;
                if (money.isEmpty()) continue;
            }
            boolean letters = words.chars().filter(Character::isLetter).count() >= 3;
            if (money.isEmpty()) {
                if (ITEM_DETAILS.matcher(words).matches()) ended = !name.isEmpty();
                else if (letters && !ended && name.size() < 5 && !PAGE_WORDS.matcher(words).matches()) name.add(words);
                continue;
            }
            boolean own = letters && !PAGE_WORDS.matcher(words).matches() && !ITEM_DETAILS.matcher(words).matches();
            String full = own ? words : String.join(" ", name);
            if (!full.isEmpty() && money.getLast().pence() > 0) {
                beside = own;
                names.add(full);
                prices.add(money.getLast().pence());
                counts.add(count);
            }
            name.clear();
            count = 1;
            ended = false;
        }
        if (names.isEmpty()) return List.of();
        // A price may be for one or for all of them, and delivery or money off may be inside the total or not.
        // Everything as printed is tried first; only then is a count worked out from what is missing.
        for (int with = 0; with < 8; with++) {
            long d = with % 2 == 0 ? s.delivery() : 0, o = with % 4 < 2 ? s.off() : 0, goods = total - d + o;
            long[] line = prices.stream().mapToLong(p -> p).toArray();
            if (Arrays.stream(line).sum() != goods) for (int i = 0; i < line.length; i++) line[i] *= counts.get(i);
            if (Arrays.stream(line).sum() != goods) {
                if (with < 4) continue;
                // One count was not read: it is the only one that fills the gap exactly.
                long gap = goods - Arrays.stream(line).sum();
                int only = -1, fits = 0;
                for (int i = 0; i < line.length; i++)
                    if (gap > 0 && counts.get(i) == 1 && gap % line[i] == 0 && gap / line[i] < 50) {
                        only = i;
                        fits++;
                    }
                if (fits != 1) continue;
                counts.set(only, (int) (gap / line[only]) + 1);
                line[only] += gap;
            }
            return items(names, counts, line, d, o);
        }
        return items(names, counts, prices.stream().mapToLong(p -> p).toArray(), 0, 0);
    }

    private static List<Bill.Item> items(List<String> names, List<Integer> counts, long[] full, long delivery, long off) {
        long sum = Arrays.stream(full).sum();
        long[] paid = off > 0 && off < sum ? share(full, sum - off) : full;
        List<Bill.Item> out = new ArrayList<>();
        for (int i = 0; i < full.length; i++) {
            String n = Store.mask(names.get(i)).replaceAll("^\\W+|[\\s,;|-]+$", "");
            if (n.length() > 60) n = n.substring(0, 60).strip();
            if (n.chars().filter(Character::isLetter).count() < 2) n = "Item " + (i + 1);
            out.add(new Bill.Item(n, counts.get(i), paid[i], full[i] - paid[i]));
        }
        if (delivery > 0) out.add(new Bill.Item("Delivery", 1, delivery, 0));
        return out;
    }

    // ------------------------------------------------------------------ the total

    private static long total(List<Row> rows) {
        for (Pattern label : List.of(BEST_TOTAL, GOOD_TOTAL, PLAIN_TOTAL, ANY_TOTAL)) {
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
                if (last == null && label != ANY_TOTAL && i + 1 < rows.size()) {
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
            // A page that prints the headings again starts with its own letterhead, not more of the last item.
            if (table && row.page() != rows.get(i - 1).page()
                    && rows.stream().anyMatch(r -> r.page() == row.page() && !heads(r).isEmpty())) table = false;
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
        if (extras[0] == extras[1]) extras = new long[2]; // free delivery, printed as a charge and its refund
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
        return items(lines.stream().map(l -> l.named ? String.join(" ", l.name, String.join(" ", l.more)) : l.name).toList(),
                lines.stream().map(l -> l.quantity).toList(), best, delivery, off);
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
        // A column starts after a gap wider than a space, and a space is wider in larger type.
        double letter = row.words().stream().mapToDouble(w -> w.end() - w.x()).sum() / Math.max(1, row.words().stream().mapToInt(w -> w.text().length()).sum());
        double gap = Math.max(11, letter * 1.7);
        for (Word w : row.words()) {
            if (out.isEmpty() || w.x() - out.getLast().getLast().end() > gap) out.add(new ArrayList<>());
            out.getLast().add(w);
        }
        return out;
    }

    private static String text(List<Word> words) {
        return String.join(" ", words.stream().map(Word::text).toList());
    }

    /** Order numbers only Amazon writes this way: its order page may name nothing but the sellers. */
    private static final Pattern AMAZON_ORDER = Pattern.compile("(?i)\\border\\b.{0,20}?(?<![\\w-])(\\d{3}|D\\d\\d)\\s?-\\s?\\d{7}\\s?-\\s?\\d{7}(?![\\w-])");

    private static String shop(List<Row> rows, Set<Integer> inTable) {
        for (Row row : rows) if (AMAZON_ORDER.matcher(row.text()).find()) return "Amazon";
        List<String> outside = new ArrayList<>();
        // "Boots, size 9" inside the table is not the shop.
        for (int i = 0; i < rows.size(); i++) if (!inTable.contains(i)) outside.add(rows.get(i).text());
        String thanked = ShopName.thanked(outside);
        if (!thanked.isEmpty()) return thanked;
        outside = ShopName.own(outside);
        String known = ShopName.known(String.join("\n", outside));
        if (!known.isEmpty()) return known;
        Set<String> sellers = new java.util.LinkedHashSet<>();
        for (Row row : rows) {
            Matcher m = SELLER.matcher(row.text());
            if (m.find()) sellers.add(company(m.group(1)));
        }
        if (sellers.size() == 1) return sellers.iterator().next();
        // Several sellers on one bill sell through a shop, and none of them is it.
        if (sellers.isEmpty()) for (Row row : rows)
            for (List<Word> cell : cells(row))
                if (COMPANY.matcher(text(cell)).matches() && !text(cell).matches("(?i).*\\b(bill(ed)?|ship|deliver(ed)?) to\\b.*")) return company(text(cell));
        String site = ShopName.titled(AnyStatement.site(String.join("\n", outside))), heading = ShopName.heading(outside);
        return heading.isEmpty() || ShopName.letter(outside) ? site : heading;
    }

    private static String company(String name) {
        Matcher m = COMPANY.matcher(name);
        String s = Store.mask(m.matches() ? m.group(1) : name.split(" {2,}|[,|(]")[0]);
        return s.length() > 40 ? s.substring(0, 40).strip() : s.strip();
    }
}
