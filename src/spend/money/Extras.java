package spend.money;

import spend.bills.*;

import java.io.IOException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * Cards waiting for their statement, upload reminders, and grocery items typed from memory. Works
 * on the same database as Store, under Store's lock.
 */
public final class Extras {
    private final Store store;
    private final Database db;

    public Extras(Store store, Database db) {
        this.store = store;
        this.db = db;
    }

    public static void createTables(Database db) {
        db.run("CREATE TABLE IF NOT EXISTS gift_pending (key TEXT PRIMARY KEY, date TEXT NOT NULL, "
                + "shop TEXT NOT NULL, pence INTEGER NOT NULL, ref TEXT NOT NULL)");
        db.run("CREATE TABLE IF NOT EXISTS no_bill (transaction_id TEXT PRIMARY KEY)");
        db.run("CREATE TABLE IF NOT EXISTS reminders (name TEXT PRIMARY KEY, done TEXT NOT NULL)");
    }

    // ---------------------------------------------------------------- cards awaiting a statement

    /** The date up to which every account that pays for cards has been imported. */
    private String covered() {
        String earliest = null;
        // The accounts gift cards have been bought from before; until there is one, any may be.
        List<String> payers = db.rows("SELECT DISTINCT account FROM spend_lines WHERE category = 'Gift cards' AND pence < 0 AND account <> 'Cash' "
                + "AND lower(description) LIKE '%perks%at%wor%'").stream().map(r -> (String) r.get("account")).toList();
        for (String account : payers.isEmpty() ? store.accountNames() : payers) {
            if (db.value("SELECT MAX(date) FROM spend_lines WHERE account = ?", account) instanceof String last
                    && (earliest == null || last.compareTo(earliest) < 0)) earliest = last;
        }
        return earliest == null ? "" : earliest;
    }

    /** Remembers cards that have no payment only because their statement is not in yet. */
    public void hold(List<Map<String, Object>> entries) throws IOException {
        String upTo = covered();
        Map<String, Integer> seen = new HashMap<>();
        for (var e : entries) {
            long pence = (Long) e.get("pence");
            if (e.containsKey("card") || e.containsKey("saved") || pence <= 0
                    || ((String) e.get("date")).compareTo(upTo) <= 0) continue;
            String ref = (String) e.get("ref"), shop = (String) e.get("shop");
            String same = e.get("date") + "|" + pence + "|" + shop;
            String key = ref.isEmpty() ? same + "|" + seen.merge(same, 1, Integer::sum) : ref;
            db.run("INSERT OR REPLACE INTO gift_pending (key, date, shop, pence, ref) VALUES (?, ?, ?, ?, ?)",
                    key, e.get("date"), Store.mask(shop), pence, ref);
            e.put("pending", true);
        }
    }

    /** Saves any waiting card whose full-price payment has now been imported. */
    public int matchPending() throws IOException {
        List<Map<String, Object>> waiting = db.rows("SELECT key, date, shop, pence, ref FROM gift_pending ORDER BY date");
        if (waiting.isEmpty()) return 0;
        List<Map<String, Object>> tries = new ArrayList<>();
        for (var row : waiting) tries.add(new LinkedHashMap<>(row));
        store.matchGiftEntries(tries);
        int saved = 0;
        for (var e : tries) {
            // Estimates and part payments need your eye, so they stay waiting.
            boolean exact = e.containsKey("card") && !e.containsKey("estimated") && !e.containsKey("partPoints");
            if (exact) {
                String shop = ((String) e.get("shop")).isEmpty() ? "Unknown shop" : (String) e.get("shop");
                store.setGiftCard((String) e.get("card"), (Long) e.get("pence"), shop + " gift card",
                        (String) e.get("ref"));
                saved++;
            }
            if (exact || e.containsKey("saved")) db.run("DELETE FROM gift_pending WHERE key = ?", e.get("key"));
        }
        return saved;
    }

    public List<Map<String, Object>> pending() {
        String upTo = covered();
        List<Map<String, Object>> out = db.rows("SELECT key, date, shop, pence, ref FROM gift_pending ORDER BY date");
        // Once the statements pass its date and it is still unmatched, it needs a decision.
        for (var p : out) p.put("covered", ((String) p.get("date")).compareTo(upTo) <= 0);
        return out;
    }

    public void dropPending(String key) {
        if (db.run("DELETE FROM gift_pending WHERE key = ?", key) == 0)
            throw new IllegalArgumentException("Unknown card.");
    }

    // ---------------------------------------------------------------- reminders

    /**
     * A statement is due a month after the last transaction imported for the account. Bills and
     * gift cards are asked for once a week.
     */
    public List<Map<String, Object>> reminders(LocalDate today) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (String account : store.accountNames()) {
            if (!(db.value("SELECT MAX(date) FROM spend_lines WHERE account = ?", account) instanceof String last))
                continue;
            LocalDate due = LocalDate.parse(last).plusMonths(1);
            // One not added to for half a year is probably closed.
            if (!today.isBefore(due) && today.isBefore(LocalDate.parse(last).plusMonths(6)))
                out.add(Store.map("kind", "statement", "text", "Upload the latest " + account
                        + " statement. The last one ends " + last + " and the next was due " + due + "."));
        }
        Object done = db.value("SELECT done FROM reminders WHERE name = 'weekly'");
        if (!(done instanceof String d) || ChronoUnit.DAYS.between(LocalDate.parse(d), today) >= 7)
            out.add(Store.map("kind", "weekly",
                    "text", "This week: upload your bills and any gift cards you bought, or add grocery items below."));
        return out;
    }

    public void weeklyDone(LocalDate today) {
        db.run("INSERT OR REPLACE INTO reminders (name, done) VALUES ('weekly', ?)", today.toString());
    }

    // ---------------------------------------------------------------- grocery items from memory

    /** Grocery payments of the month, with whatever items are recorded against each. */
    public List<Map<String, Object>> groceries(String month) {
        List<Map<String, Object>> out = db.rows("SELECT s.id, s.date, s.description, s.account, -s.pence AS pence, "
                + "EXISTS (SELECT 1 FROM no_bill n WHERE n.transaction_id = s.id) AS unknown FROM spend_lines s "
                + "WHERE s.category = 'Groceries' AND s.pence <= 0 AND s.month = ? ORDER BY s.date DESC, s.id", month);
        for (var t : out) {
            t.put("unknown", (Long) t.get("unknown") != 0);
            t.put("items", db.rows("SELECT p.name, i.quantity, i.pence, i.saved FROM receipt_items i "
                    + "JOIN receipts r ON r.id = i.receipt_id JOIN products p ON p.id = i.product_id "
                    + "WHERE r.transaction_id = ? ORDER BY i.rowid", t.get("id")));
        }
        return out;
    }

    /**
     * Payments a bill could belong to: within a few days of its date, closest in amount first. With
     * no date on the bill, the last two months.
     */
    public List<Map<String, Object>> paymentsFor(String date, long total) {
        LocalDate day = date.isEmpty() ? LocalDate.now() : LocalDate.parse(date);
        List<Map<String, Object>> out = db.rows("SELECT s.id, s.date, s.description, s.account, -s.pence AS pence, "
                        + "EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = s.id) AS has_items "
                        + "FROM spend_lines s WHERE s.kind = 'spend' AND s.pence <= 0 AND s.date BETWEEN ? AND ? "
                        + "ORDER BY abs(-s.pence - ?), abs(julianday(s.date) - julianday(?)) LIMIT 25",
                day.minusDays(date.isEmpty() ? 60 : 3).toString(), day.plusDays(date.isEmpty() ? 0 : 6).toString(),
                total, day.toString());
        for (var p : out) p.put("has_items", (Long) p.get("has_items") != 0);
        return out;
    }

    /**
     * Replaces the items recorded for a payment. A price of zero means "not remembered". An empty list
     * with unknown set keeps the payment as spending with the items unknown.
     */
    public void setItems(String id, List<Receipts.Line> lines, boolean unknown) {
        setItems(id, lines, unknown, false);
    }

    /** @param asRead keeps a bill's lines even if misreading makes them exceed the payment */
    public void setItems(String id, List<Receipts.Line> lines, boolean unknown, boolean asRead) {
        List<Map<String, Object>> found = db.rows("SELECT date, pence, merchant_id FROM transactions WHERE id = ?", id);
        if (found.isEmpty()) throw new IllegalArgumentException("Unknown payment.");
        var payment = found.get(0);
        // Gift cards bought with points leave payments of zero, which have no limit to check.
        long paid = -(Long) payment.get("pence"), listed = 0;
        if (db.value("SELECT SUM(value) FROM gift_uses WHERE transaction_id = ?", id) instanceof Number used)
            paid = used.longValue();
        // A bill partly paid by gift card lists more than its bank payment; it can still be corrected.
        paid = Math.max(paid, db.number("SELECT SUM(i.pence) FROM receipt_items i JOIN receipts r ON r.id = i.receipt_id "
                + "WHERE r.transaction_id = ?", id));
        for (var line : lines) {
            if (line.name().isBlank() || line.name().length() > 60 || line.quantity() < 1 || line.quantity() > 999
                    || line.pence() < 0) throw new IllegalArgumentException("Check the item name, quantity and price.");
            listed += line.pence();
        }
        if (!asRead && paid > 0 && listed > paid)
            throw new IllegalArgumentException("The items add up to more than the " + store.money(paid) + " paid.");

        String receipt = "manual|" + id;
        db.run("DELETE FROM receipts WHERE id = ?", receipt);
        db.run("DELETE FROM no_bill WHERE transaction_id = ?", id);
        if (lines.isEmpty()) {
            if (unknown) db.run("INSERT INTO no_bill (transaction_id) VALUES (?)", id);
            return;
        }
        db.run("INSERT INTO receipts (id, merchant_id, date, transaction_id) VALUES (?, ?, ?, ?)",
                receipt, payment.get("merchant_id"), payment.get("date"), id);
        int n = 0;
        for (var line : lines) {
            String name = Store.mask(line.name()), key = name.toLowerCase(Locale.UK);
            db.run("INSERT OR IGNORE INTO products (merchant_id, key, name) VALUES (?, ?, ?)",
                    payment.get("merchant_id"), key, name);
            long product = db.number("SELECT id FROM products WHERE merchant_id = ? AND key = ?",
                    payment.get("merchant_id"), key);
            db.run("INSERT INTO receipt_items (id, receipt_id, product_id, quantity, pence, saved) VALUES (?, ?, ?, ?, ?, ?)",
                    receipt + "|" + n++, receipt, product, line.quantity(), line.pence(), line.saved());
        }
    }
}
