package spend.bills;

import spend.money.*;

import java.io.IOException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Saves a bill's items against the payment or gift card that paid for it, but only when there is no
 * real doubt: the items add up to the total and exactly one candidate fits.
 */
public final class BillMatch {
    private final Store store;
    private final Database db;

    public BillMatch(Store store, Database db) {
        this.store = store;
        this.db = db;
    }

    /** Matches the bill; whatever happens, its content is stored. */
    public Map<String, Object> save(Map<String, Object> bill, Purchases purchases) throws IOException {
        Map<String, Object> result = match(bill);
        // Not proved: it waits for you, with the reason, however complete it looks.
        if (bill.get("unsure") instanceof String why && "review".equals(result.get("status")))
            result.put("note", "Read by " + bill.get("readBy") + ", but " + why + ". Please check it.");
        long sum = ((List<?>) bill.get("items")).stream()
                .mapToLong(i -> (Long) ((Map<?, ?>) i).get("pence")).sum();
        // A complete bill replaces earlier poor readings of it that are still waiting.
        if ("saved".equals(result.get("status")) && sum == (Long) bill.get("total"))
            for (var old : db.rows("SELECT receipt_id FROM bills WHERE date = ? AND lower(shop) = lower(?) "
                    + "AND (total IN (?, 0) OR (SELECT SUM(pence) FROM receipt_items i "
                    + "WHERE i.receipt_id = bills.receipt_id) = ?)",
                    bill.get("date"), bill.get("shop"), bill.get("total"), bill.get("total")))
                purchases.drop((String) old.get("receipt_id"));
        // A bill already waiting keeps its id; a new one is named from its content.
        boolean waiting = bill.get("id") instanceof String;
        String id = waiting ? (String) bill.get("id") : Purchases.idOf(bill);
        // No bank payment for it yet: it becomes a payment of its own so the spending is counted now,
        // and is swapped for the bank's payment when the statement is imported.
        // Paid by gift card with no card recorded for it: it is a payment straight away, linked to its card later.
        if ("review".equals(result.get("status")) && !bill.containsKey("unsure") && awaitable(bill, (String) result.get("note"))) {
            String tender = (String) bill.getOrDefault("tender", "");
            String date = (String) bill.get("date"), shop = (String) bill.get("shop");
            long total = (Long) bill.get("total"), gift = gift(bill);
            String awaiting = "";
            if (tender.equals("gift")) store.addGiftPayment(date, shop, total, lines(bill));
            else awaiting = store.addAwaiting(date, shop, total - gift, lines(bill), tender.equals("cash"), gift);
            purchases.drop(id);
            // With other waiting bills it may add up to a payment the bank already has.
            var joined = store.swappedFor(awaiting);
            long covered = store.coveredByGift(awaiting);
            Map<String, Object> added = saved(covered > 0 ? "Matched to the " + joined.orElseThrow() + ". The other " + store.money(covered)
                    + " is counted as paid by gift card." : joined.isPresent() ? "Matched, with your other " + shop + " bills, to the " + joined.get() + "." : switch (tender) {
                case "cash" -> "Added to your payments as cash.";
                case "gift" -> "Added to your payments as paid by \"" + Store.GIFT_ACCOUNT
                        + "\". Link it to its card under Gift cards when the card is recorded.";
                default -> "Added to your payments as \"" + Store.AWAITING
                        + "\". It is matched to the bank's payment when the statement is imported.";
            });
            added.put("note", added.get("note") + giftPart(date, shop, gift, store.swappedId(awaiting)));
            added.put("id", id);
            return added;
        }
        // Read again, a bill whose two parts were not joined before is joined now.
        Object paid = "already".equals(result.get("status")) && gift(bill) > 0 ? paidWith(bill) : result.remove("payment");
        if (paid != null && gift(bill) > 0)
            result.put("note", result.get("note") + giftPart((String) bill.get("date"), (String) bill.get("shop"), gift(bill), (String) paid));
        // A matched bill now lives with its payment; otherwise it is kept on its own.
        if (!"review".equals(result.get("status"))) purchases.drop(id);
        else if (!waiting)
            db.transaction(() -> {
                purchases.keep(bill, (String) result.get("note"));
                return null;
            });
        // A bill with nothing to pay has no payment to live with, so it is stored on its own.
        if (result.containsKey("free"))
            db.transaction(() -> {
                purchases.keepFree(bill);
                return null;
            });
        result.put("id", id);
        return result;
    }

    /** What a gift card paid of a bill whose rest was paid by bank card or cash; 0 when one thing paid it all. */
    public static long gift(Map<String, Object> bill) {
        return bill.get("gift") instanceof Long gift && bill.get("total") instanceof Long total && gift > 0 && gift < total ? gift : 0;
    }

    /**
     * Records the part of a bill paid by gift card: taken from the card of that value, or that shop's card where
     * one fits, otherwise waiting to be linked to its card. The bill's items stay with the other part, and the
     * two are shown as one payment (Store.giftParts).
     * [main]: the payment for the rest of the bill, noted as belonging to it, or "".
     * Returns a sentence saying so, or nothing when there is no such part.
     */
    public String giftPart(String date, String shop, long gift, String main) throws IOException {
        if (gift <= 0) return "";
        String first = shop.toLowerCase(Locale.UK).split("[ '&]")[0];
        String word = first.length() > 2 ? first : shop.toLowerCase(Locale.UK);
        // Already there, from an earlier reading of this bill here or on the phone.
        String here = store.giftPayment(date, word, gift);
        if (!here.isEmpty()) {
            boolean apart = !main.isEmpty() && !store.giftParts().containsKey(main);
            if (!main.isEmpty()) store.putPart(main, here);
            return apart ? " The " + store.money(gift) + " paid by gift card is now part of it." : "";
        }
        String said = " " + store.money(gift) + " of it was paid by gift card";
        // A card of exactly this value is what was used; it is put on that card as it is added.
        if (store.hasExactCard(shop, date, gift)) {
            join(main, store.addGiftPayment(date, shop, gift, List.of()));
            return said + ", taken from your card of that value.";
        }
        // Otherwise that shop's oldest card with enough left.
        var own = store.giftCards().stream().filter(c -> ((String) c.get("label")).toLowerCase(Locale.UK).contains(word)
                        && ((String) c.get("date")).compareTo(date) <= 0 && Store.leftOn(c, date) >= gift)
                .min(Comparator.comparing((Map<String, Object> c) -> (String) c.get("date")));
        if (own.isPresent()) {
            String part = store.addGiftPayment(date, shop, gift, List.of());
            store.linkGiftPayment(part, (String) own.get().get("id"));
            join(main, part);
            return said + ", taken from the card bought on " + own.get().get("date") + ".";
        }
        Map<String, Object> card = giftCard(date, word, gift, List.of());
        if ("saved".equals(card.get("status"))) {
            join(main, store.giftPayment(date, word, gift));
            return said + ". " + card.get("note");
        }
        // Cards for many shops, as many as it takes, once it is known to be part of a bill.
        String part = store.addGiftPayment(date, shop, gift, List.of());
        join(main, part);
        long cards = store.cardsOf(part);
        return said + (cards == 0 ? ". It is counted in your gift card total."
                : ", taken from " + (cards == 1 ? "one of your cards." : cards + " of your cards."));
    }

    private void join(String main, String part) throws IOException {
        if (!main.isEmpty() && !part.isEmpty()) store.putPart(main, part);
    }

    /** The payment that has this bill already. */
    private Object paidWith(Map<String, Object> bill) {
        String date = (String) bill.get("date"), word = Store.shopWord((String) bill.get("shop"));
        return db.value("SELECT s.id FROM spend_lines s WHERE s.pence = ? AND s.account <> ? AND julianday(s.date) - julianday(?) BETWEEN -1 AND 4 "
                + "AND instr(" + Store.shopText("s.description") + ", ?) > 0 AND EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = s.id) "
                + "ORDER BY abs(julianday(s.date) - julianday(?))", gift(bill) - (Long) bill.get("total"), Store.GIFT_ACCOUNT, date, word, date);
    }

    /** Returns "status" (saved, already or review) and "note", a sentence saying what happened. */
    private Map<String, Object> match(Map<String, Object> bill) throws IOException {
        String date = (String) bill.get("date"), shop = ((String) bill.get("shop")).toLowerCase(Locale.UK);
        String tender = (String) bill.getOrDefault("tender", "");
        long total = (Long) bill.get("total"), gift = gift(bill), due = total - gift; // due: what the bank shows
        List<Receipts.Line> lines = new ArrayList<>();
        long sum = 0;
        for (Object o : (List<?>) bill.get("items")) {
            Map<?, ?> item = (Map<?, ?>) o;
            long pence = (Long) item.get("pence");
            sum += pence;
            lines.add(new Receipts.Line(LocalDate.now(), "", (String) item.get("name"),
                    (Integer) item.get("quantity"), pence, "",
                    item.get("saved") instanceof Long off ? off : 0));
        }
        if (date.isEmpty()) return review("The date could not be read.");
        if (shop.isEmpty()) return review("The shop could not be read.");
        // A total that agrees with a payment is good evidence even when some lines were misread, so only
        // gift cards, where items decide what is taken from a balance, insist that everything adds up.
        boolean addsUp = sum == total;
        if (!lines.isEmpty() && total == 0 && sum == 0)
            return Store.map("status", "saved", "free", true,
                    "note", "Free with rewards: nothing to pay, items recorded.");
        if (lines.isEmpty() || total <= 0)
            return review("No total could be read." + (total <= 0 && sum > 0 ? " The items add up to " + store.money(sum) + "." : ""));
        String word = shop.split("[ '&]")[0].length() > 2 ? shop.split("[ '&]")[0] : shop;

        // A bill saved before its discounts were kept gains them when it is uploaded again.
        long off = lines.stream().mapToLong(Receipts.Line::saved).sum();
        Object earlier = db.value("SELECT r.id FROM receipts r JOIN merchants m ON m.id = r.merchant_id "
                + "WHERE r.id LIKE 'manual|%' AND instr(lower(m.name), ?) > 0 "
                + "AND abs(julianday(r.date) - julianday(?)) <= 4 "
                + "AND (SELECT SUM(pence) FROM receipt_items i WHERE i.receipt_id = r.id) = ? "
                + "AND (SELECT COUNT(*) FROM receipt_items i WHERE i.receipt_id = r.id) = ? "
                + "AND (SELECT SUM(saved) FROM receipt_items i WHERE i.receipt_id = r.id) < ?",
                word, date, sum, lines.size(), off);
        if (earlier != null && store.addSavings((String) earlier, lines))
            return Store.map("status", "already",
                    "note", "This bill was already saved; its discounts of " + store.money(off) + " are now kept too.");

        if (db.number("SELECT COUNT(*) FROM receipts r JOIN merchants m ON m.id = r.merchant_id "
                + "WHERE r.id LIKE 'manual|%' AND instr(lower(m.name), ?) > 0 "
                + "AND abs(julianday(r.date) - julianday(?)) <= 4 "
                + "AND (SELECT SUM(pence) FROM receipt_items i WHERE i.receipt_id = r.id) = ? "
                + "AND (SELECT COUNT(*) FROM receipt_items i WHERE i.receipt_id = r.id) = ?",
                word, date, total, lines.size()) > 0)
            return Store.map("status", "already", "note", "This bill is already saved.");

        if (store.joinedWith(word, date, lines).isPresent())
            return Store.map("status", "already", "note", "This bill is already saved.");

        if (!tender.equals("gift")) {
            List<Map<String, Object>> paid = db.rows("SELECT s.id, s.date, s.description, s.account, "
                    + "abs(julianday(s.date) - julianday(?)) AS gap FROM spend_lines s "
                    + "WHERE s.pence = ? AND s.kind = 'spend' AND s.account <> ? "
                    + "AND julianday(s.date) - julianday(?) BETWEEN -1 AND 4 "
                    + "AND instr(" + Store.shopText("s.description") + ", ?) > 0 "
                    // A payment keeps the bill it has unless this reading is closer to adding up.
                    + "AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = s.id AND abs((SELECT "
                    + "COALESCE(SUM(pence), 0) FROM receipt_items i WHERE i.receipt_id = r.id) + s.pence) <= ?) "
                    + "ORDER BY gap",
                    date, -due, Store.GIFT_ACCOUNT, date, word, Math.abs(sum - due));
            if (paid.size() > 1 && paid.get(0).get("gap").equals(paid.get(1).get("gap")))
                return review("More than one payment of " + store.money(due) + " fits.");
            if (!paid.isEmpty()) {
                var p = paid.get(0);
                store.attachBill((String) p.get("id"), lines, date);
                Map<String, Object> matched = saved("Matched to the " + p.get("account") + " payment on " + p.get("date") + "."
                        + (date.equals(p.get("date")) ? "" : " It is listed on that date, marked as ordered on " + date + ".")
                        + (addsUp ? "" : " Check the items: they add up to " + store.money(sum) + ", not "
                        + store.money(total) + "."));
                matched.put("payment", p.get("id"));
                return matched;
            }
            // One figure misread: the items add up to just what the bank took, so the total printed was read wrong.
            if (!addsUp && sum > gift && onlyPayment(sum - gift, date, word)) {
                Map<String, Object> right = new LinkedHashMap<>(bill);
                right.put("total", sum);
                Map<String, Object> result = match(right);
                if ("saved".equals(result.get("status")))
                    result.put("note", result.get("note") + " Its total was read as " + store.money(total) + ", but its items and the bank both say " + store.money(sum) + ".");
                if (!"review".equals(result.get("status"))) return result;
            }
            // A second copy of a bill already linked would count its items twice.
            if (db.number("SELECT COUNT(*) FROM spend_lines s WHERE s.pence = ? AND instr(" + Store.shopText("s.description") + ", ?) > 0 "
                    + "AND julianday(s.date) - julianday(?) BETWEEN -1 AND 4 "
                    + "AND EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = s.id)", -due, word, date) > 0)
                return Store.map("status", "already", "note", "That payment already has a bill.");
            if (tender.equals("card") || gift > 0)
                return review("It was paid by bank card, but no matching payment is imported.");
        }
        if (!addsUp)
            return review("The items add up to " + store.money(sum) + " but the total read is "
                    + store.money(total) + ".");
        // Without a gift card line on the bill, only assume a gift card once the statements are in.
        if (tender.isEmpty() && db.number("SELECT COUNT(*) FROM spend_lines WHERE account <> ? AND date >= ?",
                Store.GIFT_ACCOUNT, LocalDate.parse(date).plusDays(4).toString()) == 0)
            return review("No payment matches yet. Upload it again after the next statement.");
        return giftCard(date, word, total, lines);
    }

    /** Whether the bank took exactly this much at the shop in those days, once, for a payment with no bill yet. */
    private boolean onlyPayment(long pence, String date, String word) {
        return db.number("SELECT COUNT(*) FROM spend_lines s WHERE s.pence = ? AND s.kind = 'spend' AND s.account NOT IN (?, ?) "
                + "AND julianday(s.date) - julianday(?) BETWEEN -1 AND 4 AND instr(" + Store.shopText("s.description") + ", ?) > 0 "
                + "AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = s.id)", -pence, Store.GIFT_ACCOUNT, Store.AWAITING, date, word) == 1;
    }

    private Map<String, Object> giftCard(String date, String word, long total, List<Receipts.Line> lines)
            throws IOException {
        // A purchase you already recorded from a card.
        List<Map<String, Object>> uses = db.rows("SELECT u.transaction_id AS id, s.date FROM gift_uses u "
                + "JOIN spend_lines s ON s.id = u.transaction_id WHERE u.value = ? AND instr(lower(u.shop), ?) > 0 "
                + "AND abs(julianday(s.date) - julianday(?)) <= 2 "
                + "AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = u.transaction_id)",
                total, word, date);
        if (!uses.isEmpty()) {
            store.setItems((String) uses.get(0).get("id"), lines, false);
            return saved("Matched to the gift card purchase recorded on " + uses.get(0).get("date") + ".");
        }

        List<Map<String, Object>> cards = store.giftCards().stream()
                .filter(c -> ((String) c.get("label")).toLowerCase(Locale.UK).contains(word)
                        && ((String) c.get("date")).compareTo(date) <= 0)
                // One of exactly this value first, then the oldest.
                .sorted(Comparator.comparing((Map<String, Object> c) -> Store.leftOn(c, date) != total)
                        .thenComparing(c -> (String) c.get("date")))
                .toList();
        // Oldest card with enough money left on it.
        for (var card : cards) {
            if (Store.leftOn(card, date) >= total) {
                String use = record(card, date, word, total);
                store.setItems(use, lines, false);
                return saved("Paid from the gift card bought on " + card.get("date") + ".");
            }
        }
        // A card marked as fully used before the bill arrived: give the bill its share of that entry.
        for (var card : cards) {
            for (Object o : (List<?>) card.get("uses")) {
                Map<?, ?> whole = (Map<?, ?>) o;
                long value = (Long) whole.get("value");
                boolean markedWhole = value == (Long) card.get("face") && whole.get("date").equals(card.get("date"));
                if (!markedWhole || value < total) continue;
                store.undoGiftUse((String) whole.get("id"));
                String use = record(card, date, word, total);
                if (value > total)
                    store.useGiftCard((String) card.get("id"), (String) card.get("date"), (String) whole.get("shop"),
                            value - total, (String) whole.get("category"));
                store.setItems(use, lines, false);
                return saved("Taken from the gift card bought on " + card.get("date") + ".");
            }
        }
        return review("No payment or gift card of " + store.money(total) + " matches.");
    }

    private String record(Map<String, Object> card, String date, String word, long total) throws IOException {
        String name = Character.toUpperCase(word.charAt(0)) + word.substring(1);
        store.useGiftCard((String) card.get("id"), date, name, total, "Groceries");
        return (String) db.value("SELECT transaction_id FROM gift_uses WHERE card_id = ? ORDER BY rowid DESC LIMIT 1",
                card.get("id"));
    }

    /**
     * A bill that can stand as a payment of its own: date, shop and total read, and not one where
     * several bank payments fit (you choose). Paid by gift card, it is a gift card payment waiting to
     * be linked to its card; otherwise it waits for its statement.
     */
    private static boolean awaitable(Map<String, Object> bill, String note) {
        return !((String) bill.get("date")).isEmpty() && !((String) bill.get("shop")).isBlank()
                && bill.get("total") instanceof Long total && total > 0
                && (note == null || !note.startsWith("More than one"));
    }

    private static List<Receipts.Line> lines(Map<String, Object> bill) {
        List<Receipts.Line> lines = new ArrayList<>();
        for (Object o : (List<?>) bill.get("items")) {
            Map<?, ?> item = (Map<?, ?>) o;
            lines.add(new Receipts.Line(LocalDate.now(), "", Store.mask((String) item.get("name")),
                    ((Number) item.get("quantity")).intValue(), (Long) item.get("pence"), "",
                    item.get("saved") instanceof Long off ? off : 0));
        }
        return lines;
    }

    private static Map<String, Object> saved(String note) {
        return Store.map("status", "saved", "note", note);
    }

    private static Map<String, Object> review(String note) {
        return Store.map("status", "review", "note", note);
    }
}
