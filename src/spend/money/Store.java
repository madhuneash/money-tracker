package spend.money;

import spend.*;
import spend.statements.*;
import spend.bills.*;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** All data, kept in one SQLite file on this machine. */
public final class Store {
    /** A transaction as the rules and transfer matching see it. */
    public static final class Txn {
        public String id, date, account, description, category;
        public long pence;
        public boolean manual; // category set by hand; rules never overwrite it
        public String pairedWith; // other side of a matched transfer
    }

    /** Subcategories created on a new database; they can be changed on the dashboard. */
    private static final Map<String, String> FIRST_PARENTS = Map.of("Groceries", "Food", "Eating out", "Food");

    private static final Pattern PAYEE = Pattern.compile("^[\\p{L}&'.*-]+(?: (?!gbr?\\b)[\\p{L}&'.*-]+)?");

    /** Shops whose descriptions vary, grouped under one name. */
    private static final Pattern BRANDS = Pattern.compile(
            "\\b(tesco|lidl|waitrose|iceland|amazon|amzn|argos|sainsbury|asda|aldi|morrisons)");

    /** The columns the dashboard shows for a transaction. */
    /** A payment no bank statement gave its date to, so the date may be corrected: from a bill, or typed in on the phone. */
    private static final String OWN_DATE = "(s.pence <= 0 AND (s.account IN ('Awaiting statement', 'Gift card', 'Cash') OR EXISTS (SELECT 1 FROM "
            + "transactions t JOIN imports i ON i.id = t.import_id WHERE t.id = s.id AND i.kind IN ('phone', 'bill'))))";
    private static final String VIEW = "SELECT s.id, s.date, s.account, s.description, s.pence, s.counted, s.category, "
            + "s.categorised_by = 'user' AS manual, "
            + "EXISTS (SELECT 1 FROM transfers x WHERE s.id IN (x.out_id, x.in_id)) AS matched, "
            + "EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = s.id) AS listed, " + OWN_DATE + " AS dated FROM spend_lines s ";

    private final Database db;
    private final Extras extras;
    private final Trips trips;
    private final Purchases purchases;
    private final Budgets budgets;
    /** Whose money this database holds; its currency and built-in rules follow from it. */
    public final Country country;

    public Store(Path file) throws IOException {
        this(file, Country.UK);
    }

    /**
     * @param file the database. Data from an older version (the first SQLite layout, or a .json file
     *             of the same name) is moved in once; a copy of the old data is kept.
     */
    public Store(Path file, Country country) throws IOException {
        this.country = country;
        db = new Database(file);
        // Added after the main layout; creating them if missing needs no migration.
        db.run("CREATE TABLE IF NOT EXISTS balances (name TEXT PRIMARY KEY COLLATE NOCASE, "
                + "kind TEXT NOT NULL CHECK (kind IN ('asset', 'liability')), pence INTEGER NOT NULL, "
                + "updated TEXT NOT NULL)");
        // The balance each account had before its earliest imported statement (only banks that print it).
        db.run("CREATE TABLE IF NOT EXISTS openings (account TEXT PRIMARY KEY COLLATE NOCASE, "
                + "date TEXT NOT NULL, pence INTEGER NOT NULL)");
        // Statement layouts learned from files: which account each belongs to, and nothing about its contents.
        db.run("CREATE TABLE IF NOT EXISTS layouts (key TEXT PRIMARY KEY, account TEXT NOT NULL, auto INTEGER NOT NULL, added TEXT NOT NULL)");
        // When it last changed, so the newer of the phone's and laptop's copies wins. One forgotten stays without an account.
        if (db.rows("PRAGMA table_info(layouts)").stream().noneMatch(c -> "changed".equals(c.get("name"))))
            db.run("ALTER TABLE layouts ADD COLUMN changed TEXT NOT NULL DEFAULT '2026-01-01T00:00:00.000Z'");
        if (db.rows("PRAGMA table_info(layouts)").stream().noneMatch(c -> "shape".equals(c.get("name"))))
            db.run("ALTER TABLE layouts ADD COLUMN shape TEXT NOT NULL DEFAULT ''");
        // Savings from before the first statement: optional, so usually empty. One taken away stays as 0, so a sync
        // does not bring it back; the newer of the phone's and laptop's changes wins.
        db.run("CREATE TABLE IF NOT EXISTS savings_start (id INTEGER PRIMARY KEY CHECK (id = 1), pence INTEGER NOT NULL, changed TEXT NOT NULL)");
        db.run("CREATE TABLE IF NOT EXISTS goals (name TEXT PRIMARY KEY COLLATE NOCASE, "
                + "target INTEGER NOT NULL, saved INTEGER NOT NULL, due TEXT)");
        db.run("CREATE TABLE IF NOT EXISTS gift_cards (transaction_id TEXT PRIMARY KEY, "
                + "face INTEGER NOT NULL, label TEXT NOT NULL)");
        // A payment may be taken off several cards; [cost] is what each one's share cost you.
        String uses = "gift_uses (transaction_id TEXT NOT NULL, card_id TEXT NOT NULL, value INTEGER NOT NULL, shop TEXT NOT NULL, "
                + "cost INTEGER NOT NULL, PRIMARY KEY (transaction_id, card_id))";
        db.run("CREATE TABLE IF NOT EXISTS " + uses);
        if (db.number("SELECT COUNT(*) FROM pragma_table_info('gift_uses') WHERE name = 'cost'") == 0) {
            // Before this, one card each.
            db.transaction(() -> {
                db.run("ALTER TABLE gift_uses RENAME TO gift_uses_old");
                db.run("CREATE TABLE " + uses);
                db.run("INSERT INTO gift_uses SELECT u.transaction_id, u.card_id, u.value, u.shop, "
                        + "COALESCE((SELECT -t.pence FROM transactions t WHERE t.id = u.transaction_id), u.value) FROM gift_uses_old u ORDER BY u.rowid");
                db.run("DROP TABLE gift_uses_old");
                return null;
            });
        }
        db.run("CREATE TABLE IF NOT EXISTS gift_refs (ref TEXT PRIMARY KEY, transaction_id TEXT NOT NULL)");
        // Cards you moved by hand to the grocery cards or the shopping ones.
        db.run("CREATE TABLE IF NOT EXISTS gift_kinds (transaction_id TEXT PRIMARY KEY, kind TEXT NOT NULL)");
        // Cards you said are used up, and the last day a bill can still have been paid with them.
        db.run("CREATE TABLE IF NOT EXISTS gift_closed (transaction_id TEXT PRIMARY KEY, until TEXT NOT NULL)");
        // Cards passed on to a friend, and the payment they paid you back with, which may cover several cards.
        // Without a card: a payment you said was not for one, so it is not suggested again.
        db.run("CREATE TABLE IF NOT EXISTS gift_returns (card_id TEXT NOT NULL, transaction_id TEXT NOT NULL, PRIMARY KEY (card_id, transaction_id))");
        // What was given back of a payment, worked out by Refunds after every change; [pence] is as the bank has it, [counted]
        // in spend_lines is less this. The choices are yours: a refund with no payment is "not a refund".
        db.run("CREATE TABLE IF NOT EXISTS refunds (refund_id TEXT PRIMARY KEY, payment_id TEXT NOT NULL, pence INTEGER NOT NULL)");
        db.run("CREATE INDEX IF NOT EXISTS refunds_by_payment ON refunds (payment_id)");
        db.run("CREATE TABLE IF NOT EXISTS refund_choices (refund_id TEXT PRIMARY KEY, payment_id TEXT NOT NULL, changed TEXT NOT NULL)");
        // Rules that were removed, so that a phone still holding one does not bring it back at the next sync.
        db.run("CREATE TABLE IF NOT EXISTS removed_rules (keyword TEXT PRIMARY KEY)");

        // Bills read as paid by gift card that you said were not, so a phone still holding the old reading is corrected.
        db.run("CREATE TABLE IF NOT EXISTS gift_moved (transaction_id TEXT PRIMARY KEY, account TEXT NOT NULL)");
        // Payments taken off their card by hand: never put on one again by themselves.
        db.run("CREATE TABLE IF NOT EXISTS gift_kept (transaction_id TEXT PRIMARY KEY)");
        // When the bills on a payment were ordered, where that is not the bank's date, how many bills it paid, and
        // the gift card payment ("part") that paid the rest of the bill.
        db.run("CREATE TABLE IF NOT EXISTS bill_orders (transaction_id TEXT PRIMARY KEY, dates TEXT NOT NULL, "
                + "bills INTEGER NOT NULL, part TEXT NOT NULL, changed TEXT NOT NULL)");
        // Dates you corrected, and when, so the newer of the phone's and this laptop's wins.
        db.run("CREATE TABLE IF NOT EXISTS payment_dates (transaction_id TEXT PRIMARY KEY, date TEXT NOT NULL, changed TEXT NOT NULL)");
        // Shops you corrected, kept in step with the phone in the same way.
        db.run("CREATE TABLE IF NOT EXISTS payment_shops (transaction_id TEXT PRIMARY KEY, shop TEXT NOT NULL, changed TEXT NOT NULL)");
        db.run("CREATE TABLE IF NOT EXISTS done_once (name TEXT PRIMARY KEY)");
        // Bills' payments you removed, so a phone that still has one does not bring it back.
        db.run("CREATE TABLE IF NOT EXISTS removed_payments (transaction_id TEXT PRIMARY KEY)");
        Purchases.createTables(db);
        Extras.createTables(db);
        Trips.createTables(db);
        Budgets.addColumns(db);
        budgets = new Budgets(db, country);
        extras = new Extras(this, db);
        trips = new Trips(this, db);
        purchases = new Purchases(this, db);
        if (db.version() == Database.VERSION) {
            db.renewViews();
            // Something bought with a card counts at its full value; earlier versions kept what it cost you instead.
            db.run("UPDATE transactions SET pence = -(SELECT SUM(value) FROM gift_uses WHERE transaction_id = transactions.id) "
                    + "WHERE id IN (SELECT transaction_id FROM gift_uses GROUP BY transaction_id HAVING SUM(value) > 0)");
            noteRemovedRules();
            separateCategories();
            if (country == Country.UK) mergeIndiaNames();
            splitBills();
            returnPerksToGiftCards();
            keepGiftGuess();
            refresh();
            matchRefunds();
            return;
        }
        Path json = file.resolveSibling(file.getFileName().toString().replaceFirst("\\.db$", "") + ".json");
        Old old = db.version() == 1 ? readFirstLayout() : Files.exists(json) ? readJson(json) : new Old();
        if (db.version() == 1) db.backup(".v1.bak");
        db.transaction(() -> {
            if (db.version() == 1)
                for (String table : List.of("transactions", "items", "rules", "budgets"))
                    db.run("DROP TABLE " + table);
            db.createSchema();
            noteRemovedRules();
            seed();
            separateCategories();
            migrate(old);
            return null;
        });
        splitBills();
        keepGiftGuess();
    }

    // ---------------------------------------------------------------- imports

    public synchronized int add(String account, List<Csv.Row> rows) throws IOException {
        return add(account, rows, "csv", "");
    }

    /**
     * Returns how many rows were new. Importing the same or an overlapping file again adds nothing, and
     * neither does a statement in another layout (say a yearly one after the monthly ones) for payments
     * already imported: see [repeats].
     */
    public synchronized int add(String account, List<Csv.Row> rows, String kind, String file) throws IOException {
        int result = change(() -> {
            long accountId = account(account);
            long importId = newImport(kind, accountId, file);
            List<String> ids = idsFor(account, rows);
            Set<String> repeats = repeats(bankRows(accountId), rows.stream().map(r -> key(account, r.date().toString(), r.pence())).toList(), ids);
            int added = 0;
            for (int i = 0; i < rows.size(); i++) {
                Csv.Row r = rows.get(i);
                String id = ids.get(i), description = mask(r.description());
                if (repeats.contains(id)) continue;
                // Also for one already held, so importing an old statement again fills these in.
                if (r.foreign() != null) trips.putForeign(id, r.foreign().currency(), r.foreign().amount());
                added += insert(id, r.date().toString(), r.pence(), description, accountId,
                        categoryId(Categories.OTHER), importId, "prediction"); // category set by refresh
            }
            finishImport(importId, added);
            refresh();
            return added;
        });
        extras.matchPending();
        retryBills();
        return result;
    }

    private static String key(String account, String date, long pence) {
        return account + "|" + date + "|" + pence;
    }

    /**
     * The bank's payments already held, by account, date and amount: rows from statements, CSVs and the
     * phone's statements, but not payments typed in on the phone or bills waiting for a statement.
     * [accountId] limits it to one account; null means all.
     */
    private Map<String, Set<String>> bankRows(Long accountId) {
        Map<String, Set<String>> held = new HashMap<>();
        for (Map<String, Object> r : db.rows("SELECT t.id, a.name AS account, t.date, t.pence FROM transactions t "
                + "JOIN accounts a ON a.id = t.account_id LEFT JOIN imports i ON i.id = t.import_id "
                + "WHERE (i.kind IS NULL OR i.kind NOT IN ('phone', 'bill')) AND (? IS NULL OR t.account_id = ?)", accountId, accountId))
            held.computeIfAbsent(key((String) r.get("account"), (String) r.get("date"), ((Number) r.get("pence")).longValue()),
                    k -> new HashSet<>()).add((String) r.get("id"));
        return held;
    }

    /**
     * Which of the rows offered (their [keys], account|date|amount, and [ids]) repeat payments already
     * held, and so are left out. The same payment read from two layouts of a statement gets two ids when
     * the layouts wrap its description differently, so ids alone do not catch it. For each account, date
     * and amount, only the rows beyond those already held are added: two real payments of the same amount
     * on the same day both count, and the January rows of a yearly statement are not added again after
     * January's monthly statement. The phone keeps to the same rule (core/Csv.kt).
     */
    public static Set<String> repeats(Map<String, Set<String>> held, List<String> keys, List<String> ids) {
        Map<String, List<String>> offered = new LinkedHashMap<>();
        for (int i = 0; i < keys.size(); i++) offered.computeIfAbsent(keys.get(i), k -> new ArrayList<>()).add(ids.get(i));
        Set<String> out = new HashSet<>();
        for (var e : offered.entrySet()) {
            Set<String> have = held.getOrDefault(e.getKey(), Set.of());
            int room = Math.max(0, e.getValue().size() - have.size());
            for (String id : e.getValue()) {
                if (have.contains(id)) continue;
                if (room > 0) room--;
                else out.add(id);
            }
        }
        return out;
    }

    public synchronized int addItems(List<Receipts.Line> lines) throws IOException {
        return addItems(lines, "");
    }

    /** Items are kept apart from bank payments, so nothing is counted twice in the totals. */
    public synchronized int addItems(List<Receipts.Line> lines, String file) throws IOException {
        return change(() -> {
            long importId = newImport("receipts", null, file);
            Map<String, Integer> seen = new HashMap<>();
            int added = 0;
            for (Receipts.Line l : lines) {
                String store = mask(l.store()), name = mask(l.name());
                String key = store + "|" + l.ref() + "|" + l.date() + "|" + name + "|" + l.quantity() + "|" + l.pence();
                String id = hash(key + "|" + seen.merge(key, 1, Integer::sum));
                added += insertItem(id, l.date().toString(), store, l.ref(), name, l.quantity(), l.pence(), importId);
            }
            finishImport(importId, added);
            return added;
        });
    }

    /** Statement layouts learned so far. auto: the next statement like it is imported without asking. */
    public synchronized List<Map<String, Object>> layouts() {
        return db.rows("SELECT key, account, auto, added FROM layouts WHERE account <> '' ORDER BY account, key");
    }

    public synchronized Optional<Map<String, Object>> layout(String key) {
        return key.isEmpty() ? Optional.empty() : db.rows("SELECT key, account, auto, added FROM layouts WHERE key = ? AND account <> ''", key).stream().findFirst();
    }

    public synchronized void saveLayout(String key, String account, boolean auto) throws IOException {
        if (key.isEmpty()) return;
        putLayout(key, label(account), auto, now());
    }

    static String now() {
        return java.time.Instant.now().truncatedTo(ChronoUnit.MILLIS).toString();
    }

    private void putLayout(String key, String account, boolean auto, String changed) throws IOException {
        change(() -> db.run("INSERT INTO layouts (key, account, auto, added, changed) VALUES (?, ?, ?, ?, ?) ON CONFLICT (key) DO UPDATE SET "
                + "account = excluded.account, auto = excluded.auto, changed = excluded.changed WHERE excluded.changed > layouts.changed",
                key, account, auto ? 1 : 0, LocalDate.now().toString(), changed));
    }

    /** How to read a kind the app could not make out alone. Shared with the phone, like the rest of what was learned. */
    public synchronized void saveShape(String key, String shape) throws IOException {
        if (!shape.isEmpty()) change(() -> db.run("UPDATE layouts SET shape = ? WHERE key = ?", shape, key));
    }

    /** The shapes worked out so far and not forgotten, newest first. */
    public synchronized List<String> shapes() {
        return db.rows("SELECT DISTINCT shape FROM layouts WHERE shape <> '' AND account <> '' ORDER BY changed DESC LIMIT 100").stream().map(r -> (String) r.get("shape")).toList();
    }

    /** Every kind of statement learned, forgotten ones too, for the phone. */
    public synchronized List<Map<String, Object>> layoutsForPhone() {
        return db.rows("SELECT key, account, auto, changed, shape FROM layouts");
    }

    /** Takes the phone's; the newer change to each wins. */
    public synchronized void mergeLayouts(List<?> list) throws IOException {
        if (list.size() > 200) throw new IllegalArgumentException("Too much to sync at once.");
        for (Object o : list)
            if (o instanceof Map<?, ?> m && m.get("key") instanceof String key && !key.isEmpty() && key.length() <= 400
                    && m.get("account") instanceof String a && a.length() <= 40 && m.get("changed") instanceof String changed
                    && changed.matches("20\\d\\d-[0-9T:.Z-]{6,30}"))
            {
                putLayout(key, mask(a), m.get("auto") instanceof Number n && n.intValue() == 1, changed);
                try {
                    if (m.get("shape") instanceof String shape && !shape.isEmpty()) saveShape(key, spend.statements.Shape.parse(shape).json());
                } catch (IllegalArgumentException damaged) {
                    // the kind is still known by its account
                }
            }
    }

    public synchronized void forgetLayout(String key) throws IOException {
        putLayout(key, "", false, now());
    }

    public synchronized long lastImport() {
        return db.number("SELECT COALESCE(MAX(id), 0) FROM imports");
    }

    /** Removes everything one file added. */
    public synchronized void removeImport(long id) throws IOException {
        change(() -> {
            if (db.number("SELECT COUNT(*) FROM imports WHERE id = ?", id) == 0)
                throw new IllegalArgumentException("Unknown import.");
            Object account = db.rows("SELECT account_id FROM imports WHERE id = ?", id).getFirst().get("account_id");
            db.run("DELETE FROM transactions WHERE import_id = ?", id);
            db.run("DELETE FROM receipts WHERE import_id = ?", id);
            db.run("DELETE FROM imports WHERE id = ?", id);
            // With none of its payments left, the account's starting balance must not count as money either.
            if (account != null) db.run("DELETE FROM openings WHERE account = (SELECT name FROM accounts WHERE id = ?1) "
                    + "AND NOT EXISTS (SELECT 1 FROM transactions WHERE account_id = ?1)", account);
            refresh();
            return null;
        });
    }

    private long newImport(String kind, Long accountId, String file) {
        String name = maskFile(file == null ? "" : file);
        db.run("INSERT INTO imports (kind, account_id, file, imported_at, row_count) VALUES (?, ?, ?, ?, 0)",
                kind, accountId, name, LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString());
        return db.number("SELECT last_insert_rowid()");
    }

    private void finishImport(long id, int added) {
        if (added == 0) db.run("DELETE FROM imports WHERE id = ?", id);
        else db.run("UPDATE imports SET row_count = ? WHERE id = ?", added, id);
    }

    /** As on the phone. */
    private static final int LONGEST_NAME = 300;

    private int insert(String id, String date, long pence, String description, long account, long category,
                       Long importId, String by) {
        if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ?", id) > 0) return 0;
        // No bank writes a longer name; one of megabytes would be sent with every page.
        if (description.length() > LONGEST_NAME) description = description.substring(0, LONGEST_NAME).strip();
        return db.run("INSERT INTO transactions (id, date, pence, description, account_id, merchant_id, "
                        + "category_id, import_id, categorised_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, date, pence, description, account, merchant(description), category, importId, by);
    }

    private int insertItem(String id, String date, String store, String ref, String name, long quantity,
                           long pence, Long importId) {
        if (db.number("SELECT COUNT(*) FROM receipt_items WHERE id = ?", id) > 0) return 0;
        long merchant = merchant(store);
        String receipt = hash(importId + "|" + store + "|" + ref + "|" + date);
        db.run("INSERT OR IGNORE INTO receipts (id, merchant_id, date, import_id) VALUES (?, ?, ?, ?)",
                receipt, merchant, date, importId);
        String key = name.toLowerCase(Locale.UK);
        db.run("INSERT OR IGNORE INTO products (merchant_id, key, name) VALUES (?, ?, ?)", merchant, key, name);
        long product = db.number("SELECT id FROM products WHERE merchant_id = ? AND key = ?", merchant, key);
        return db.run("INSERT INTO receipt_items (id, receipt_id, product_id, quantity, pence) VALUES (?, ?, ?, ?, ?)",
                id, receipt, product, quantity, pence);
    }

    private long account(String name) {
        db.run("INSERT OR IGNORE INTO accounts (name) VALUES (?)", name);
        return db.number("SELECT id FROM accounts WHERE name = ?", name);
    }

    public long merchant(String description) {
        Matcher brand = BRANDS.matcher(description.toLowerCase(Locale.UK));
        String key = brand.find() ? brand.group(1).replace("amzn", "amazon") : merchantKey(description);
        if (key.isEmpty()) key = description.toLowerCase(Locale.UK);
        String name = key.isEmpty() ? "Unknown" : Character.toUpperCase(key.charAt(0)) + key.substring(1);
        db.run("INSERT OR IGNORE INTO merchants (key, name) VALUES (?, ?)", key, name);
        return db.number("SELECT id FROM merchants WHERE key = ?", key);
    }

    // ---------------------------------------------------------------- categories

    /** Built-in categories first, then yours. */
    public synchronized List<String> categories() {
        List<String> all = new ArrayList<>(Categories.ALL);
        for (var r : db.rows("SELECT name FROM categories ORDER BY name COLLATE NOCASE"))
            if (!all.contains((String) r.get("name"))) all.add((String) r.get("name"));
        return all;
    }

    /** The payee part of a description: its first two words, stopping at numbers and punctuation. */
    public static String merchantKey(String description) {
        Matcher m = PAYEE.matcher(description.toLowerCase(Locale.UK));
        return m.find() && m.group().length() >= 3 ? m.group() : "";
    }

    public synchronized String merchantKeyOf(String id) {
        if (!(db.value("SELECT description FROM transactions WHERE id = ?", id) instanceof String d)) return "";
        // For these shops every branch and wording counts as the same place.
        Matcher shop = SHOPS.matcher(d.toLowerCase(Locale.UK));
        return shop.find() ? shop.group(1) : merchantKey(d);
    }

    private static final Pattern SHOPS = Pattern.compile(
            "\\b(tesco|lidl|waitrose|iceland|sainsbury|asda|aldi|morrisons|argos|perks ?at ?wor|voucherstore)");

    /**
     * Grouping similar payments is your latest word on them: it also replaces earlier hand-set
     * categories and narrower rules that would otherwise win. Gift cards in use, and payments marked as
     * gift cards one by one, are left alone.
     */
    private void release(String keyword, String except) {
        List<String> matching = new ArrayList<>();
        for (var r : db.rows("SELECT id, description FROM transactions WHERE id <> ? "
                + "AND id NOT IN (SELECT card_id FROM gift_uses) "
                + "AND id NOT IN (SELECT transaction_id FROM gift_uses) AND NOT (categorised_by = 'user' "
                + "AND category_id IN (SELECT id FROM categories WHERE name = ?))", except, GIFT_CARDS)) {
            String description = ((String) r.get("description")).toLowerCase(Locale.UK);
            if (!description.contains(keyword)) continue;
            matching.add(description);
            db.run("UPDATE transactions SET categorised_by = 'prediction' WHERE id = ?", r.get("id"));
        }
        for (var r : db.rows("SELECT keyword FROM category_rules WHERE keyword <> ?", keyword)) {
            String other = (String) r.get("keyword");
            boolean wouldWin = other.length() >= keyword.length() && matching.stream().anyMatch(d -> d.contains(other));
            if (other.contains(keyword) || wouldWin) db.run("DELETE FROM category_rules WHERE keyword = ?", other);
        }
    }

    /**
     * Sets one payment to a category, which may be a new one. With a keyword, a rule is saved so
     * that matching payments, now and in later imports, join the same category. Gift cards are the
     * exception: a payee is not a gift card shop because one payment to them bought a card.
     */
    public synchronized Map<String, Object> setCategory(String id, String category, String keyword)
            throws IOException {
        String typed = keyword == null ? "" : keyword.trim().toLowerCase(Locale.UK);
        String k = GIFT_CARDS.equalsIgnoreCase(category.trim()) && !Categories.giftShop(typed) ? "" : typed;
        if (!k.isEmpty() && k.length() < 3)
            throw new IllegalArgumentException("A rule needs at least 3 characters.");
        return change(() -> {
            long categoryId = named(category);
            if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ?", id) == 0)
                throw new IllegalArgumentException("Unknown transaction.");
            boolean gift = db.number("SELECT COUNT(*) FROM categories WHERE id = ? AND name = ?",
                    categoryId, GIFT_CARDS) > 0;
            if (!gift && db.number("SELECT COUNT(*) FROM gift_uses WHERE card_id = ?", id) > 0)
                throw new IllegalArgumentException("This gift card has purchases against it. Undo those first.");
            if (gift && db.number("SELECT COUNT(*) FROM gift_uses WHERE transaction_id = ?", id) > 0)
                throw new IllegalArgumentException("A purchase made with a gift card cannot be a gift card.");
            Map<String, Object> before = new HashMap<>();
            for (var r : db.rows("SELECT id, category_id FROM transactions"))
                before.put((String) r.get("id"), r.get("category_id"));
            db.run("UPDATE transactions SET category_id = ?, categorised_by = 'user' WHERE id = ?", categoryId, id);
            if (!k.isEmpty()) {
                db.run("INSERT OR REPLACE INTO category_rules (keyword, category_id) VALUES (?, ?)", k, categoryId);
                release(k, id);
            }
            refresh();
            long others = db.rows("SELECT id, category_id FROM transactions").stream()
                    .filter(r -> !r.get("id").equals(id) && !r.get("category_id").equals(before.get(r.get("id"))))
                    .count();
            return map("category", db.value("SELECT name FROM categories WHERE id = ?", categoryId),
                    "keyword", k, "others", others);
        });
    }

    /** Changes a rule's matching text, category or both. */
    public synchronized void changeRule(String old, String keyword, String category) throws IOException {
        String k = keyword == null ? "" : keyword.trim().toLowerCase(Locale.UK);
        if (k.length() < 3) throw new IllegalArgumentException("A rule needs at least 3 characters.");
        if (GIFT_CARDS.equalsIgnoreCase(category.trim()) && !Categories.giftShop(k))
            throw new IllegalArgumentException("Mark gift cards one payment at a time.");
        change(() -> {
            if (db.run("DELETE FROM category_rules WHERE keyword = ?", old) == 0)
                throw new IllegalArgumentException("Unknown rule.");
            db.run("INSERT OR REPLACE INTO category_rules (keyword, category_id) VALUES (?, ?)", k, named(category));
            refresh();
            return null;
        });
    }

    public synchronized void removeRule(String keyword) throws IOException {
        change(() -> {
            if (db.run("DELETE FROM category_rules WHERE keyword = ?", keyword) == 0)
                throw new IllegalArgumentException("Unknown rule.");
            refresh();
            return null;
        });
    }

    /** Puts a category under another, one level deep. A blank parent takes it back out. */
    public synchronized void setParent(String category, String parent) throws IOException {
        change(() -> {
            long child = existing(category);
            if (parent == null || parent.isBlank()) {
                db.run("UPDATE categories SET parent_id = NULL WHERE id = ?", child);
                return null;
            }
            long top = named(parent);
            if (top == child) throw new IllegalArgumentException("A category cannot be under itself.");
            if (db.number("SELECT COUNT(*) FROM categories WHERE id IN (?, ?) AND kind <> 'spend'", child, top) > 0)
                throw new IllegalArgumentException("Only spending categories can be grouped.");
            if (db.number("SELECT COUNT(*) FROM categories WHERE parent_id = ?", child) > 0
                    || db.number("SELECT COUNT(*) FROM categories WHERE id = ? AND parent_id IS NOT NULL", top) > 0)
                throw new IllegalArgumentException("Only one level of subcategories is allowed.");
            db.run("UPDATE categories SET parent_id = ? WHERE id = ?", top, child);
            return null;
        });
    }

    /** A limit of zero removes the budget. A new one has no end; an existing one keeps its months. */
    public synchronized void setBudget(String category, long pence) throws IOException {
        if (pence < 0) throw new IllegalArgumentException("A budget cannot be negative.");
        change(() -> {
            budgets.setStanding(existing(category), pence, YearMonth.now());
            return null;
        });
    }

    // ---------------------------------------------------------------- budgets for the personal agent

    /**
     * A spending category by name, whatever the capitals. Otherwise the error names close matches,
     * so the assistant can check with the owner ("grocery" → Groceries).
     */
    public synchronized String budgetCategory(String typed) {
        String name = typed == null ? "" : typed.strip();
        List<String> spend = db.rows("SELECT name FROM categories WHERE kind = 'spend' ORDER BY name").stream()
                .map(r -> (String) r.get("name")).toList();
        for (String c : spend) if (c.equalsIgnoreCase(name)) return c;
        String stem = name.toLowerCase(Locale.UK).replaceAll("(ies|es|s|y)$", "");
        List<String> close = stem.length() < 3 ? List.of() : spend.stream()
                .filter(c -> c.toLowerCase(Locale.UK).contains(stem) || stem.contains(c.toLowerCase(Locale.UK).replaceAll("(ies|es|s|y)$", "")))
                .toList();
        throw new IllegalArgumentException("There is no spending category called \"" + name + "\"."
                + (close.isEmpty() ? " Call list_categories for the names." : " Did the owner mean " + String.join(" or ", close) + "? Check with them."));
    }

    public synchronized Map<String, Object> addBudget(String category, long pence, boolean recurring, YearMonth start) throws IOException {
        return change(() -> budgets.add(existing(category), category, pence, recurring, start, YearMonth.now()));
    }

    public synchronized Map<String, Object> updateBudget(String category, long pence) throws IOException {
        return change(() -> budgets.update(existing(category), category, pence, YearMonth.now()));
    }

    public synchronized Map<String, Object> extendBudget(String category, int months) throws IOException {
        return change(() -> budgets.extend(existing(category), category, months, YearMonth.now()));
    }

    public synchronized void removeBudget(String category) throws IOException {
        change(() -> {
            budgets.remove(existing(category), category, YearMonth.now());
            return null;
        });
    }

    public synchronized List<Map<String, Object>> budgetList(YearMonth now) {
        return budgets.list(now);
    }

    public synchronized List<String> budgetNotices(YearMonth now) {
        return budgets.notices(now);
    }

    private long existing(String category) {
        if (category != null && db.value("SELECT id FROM categories WHERE name = ?", category) instanceof Long id)
            return id;
        throw new IllegalArgumentException("Unknown category.");
    }

    /** Reuses an existing category whatever the capitals, otherwise checks and creates the new one. */
    private long named(String category) {
        String typed = category == null ? "" : category.replaceAll("\\s+", " ").trim();
        String name = INDIA_NAMES.matcher(typed).matches() ? SENT_TO_INDIA : typed;
        if (db.value("SELECT id FROM categories WHERE name = ?", name) instanceof Long id) return id;
        if (!name.matches("[\\p{L}\\p{N}][\\p{L}\\p{N} &'/-]{1,39}"))
            throw new IllegalArgumentException("A category name needs 2 to 40 letters or numbers.");
        return createCategory(name, "spend", false);
    }

    private long createCategory(String name, String kind, boolean builtIn) {
        db.run("INSERT INTO categories (name, kind, built_in) VALUES (?, ?, ?)", name, kind, builtIn ? 1 : 0);
        return db.number("SELECT last_insert_rowid()");
    }

    private long categoryId(String name) {
        return db.value("SELECT id FROM categories WHERE name = ?", name) instanceof Long id
                ? id : createCategory(name, "spend", false);
    }

    private void seed() {
        for (String c : Categories.ALL)
            createCategory(c, c.equals(Categories.INCOME) ? "income"
                    : c.equals(Categories.TRANSFER) ? "transfer" : "spend", true);
        FIRST_PARENTS.forEach((child, parent) -> {
            long top = db.value("SELECT id FROM categories WHERE name = ?", parent) instanceof Long id
                    ? id : createCategory(parent, "spend", true);
            db.run("UPDATE categories SET parent_id = ? WHERE name = ?", top, child);
        });
    }

    // ---------------------------------------------------------------- net worth and goals (typed in by you)

    private static final long LARGEST = 100_000_000_000L; // one thousand million pounds, in pence

    public synchronized void setBalance(String name, String kind, long pence) throws IOException {
        String n = label(name);
        if (!"asset".equals(kind) && !"liability".equals(kind))
            throw new IllegalArgumentException("Choose asset or debt.");
        amountInRange(pence, 0);
        change(() -> db.run("INSERT OR REPLACE INTO balances (name, kind, pence, updated) VALUES (?, ?, ?, ?)",
                n, kind, pence, LocalDate.now().toString()));
    }

    /** @param due a date as yyyy-MM-dd, or blank for none */
    public synchronized void setGoal(String name, long target, long saved, String due) throws IOException {
        String n = label(name);
        amountInRange(target, 1);
        amountInRange(saved, 0);
        String date = due == null || due.isBlank() ? null : LocalDate.parse(due).toString();
        change(() -> db.run("INSERT OR REPLACE INTO goals (name, target, saved, due) VALUES (?, ?, ?, ?)",
                n, target, saved, date));
    }

    /**
     * Remembers an account's balance before a statement that starts on [date]. An earlier statement
     * replaces a later one's, so brought forward always starts from the oldest money known.
     * A credit card holds no money of yours: it can start with a debt, never with money. A figure above
     * zero is its credit limit typed in by mistake, so it is not taken, and one already here gives way.
     */
    public synchronized void opening(String account, LocalDate date, long pence) throws IOException {
        String a = label(account);
        if (Math.abs(pence) > LARGEST) throw new IllegalArgumentException("That balance is too large.");
        if (pence > 0 && a.toLowerCase(Locale.UK).contains("credit card")) return;
        change(() -> db.run("INSERT INTO openings (account, date, pence) VALUES (?, ?, ?) ON CONFLICT (account) "
                + "DO UPDATE SET date = excluded.date, pence = excluded.pence WHERE excluded.date < openings.date "
                + "OR NOT " + OPENING_COUNTS,
                a, date.toString(), pence));
    }

    private static final String OPENING_COUNTS = "(openings.pence <= 0 OR openings.account NOT LIKE '%credit card%')";

    public synchronized List<Map<String, Object>> openings() {
        return db.rows("SELECT account, date, pence FROM openings WHERE " + OPENING_COUNTS + " ORDER BY account");
    }

    /** The phone's opening balances; the earlier one wins for each account. Odd entries are skipped. */
    public synchronized void mergeOpenings(List<?> list) throws IOException {
        if (list.size() > 100) throw new IllegalArgumentException("Too much to sync at once.");
        for (Object o : list)
            if (o instanceof Map<?, ?> m && m.get("account") instanceof String a && m.get("date") instanceof String d
                    && m.get("pence") instanceof Number p)
                try {
                    opening(a, LocalDate.parse(d), p.longValue());
                } catch (IllegalArgumentException | java.time.DateTimeException e) {
                    // Skipped: not something this laptop would have stored.
                }
    }

    public synchronized void removeBalance(String name) throws IOException {
        change(() -> {
            if (db.run("DELETE FROM balances WHERE name = ?", label(name)) == 0)
                throw new IllegalArgumentException("Unknown balance.");
            return null;
        });
    }

    public synchronized void removeGoal(String name) throws IOException {
        change(() -> {
            if (db.run("DELETE FROM goals WHERE name = ?", label(name)) == 0)
                throw new IllegalArgumentException("Unknown goal.");
            return null;
        });
    }

    private static String label(String name) {
        String n = mask(name == null ? "" : name);
        if (n.isEmpty() || n.length() > 40) throw new IllegalArgumentException("Give it a name of up to 40 characters.");
        return n;
    }

    private static void amountInRange(long pence, long smallest) {
        if (pence < smallest || pence > LARGEST) throw new IllegalArgumentException("Enter a sensible amount.");
    }

    // ---------------------------------------------------------------- gift cards

    public static final String GIFT_CARDS = "Gift cards";
    public static final String SENT_TO_INDIA = "Sent to India";
    /** Money moved into savings: not spent, but no longer part of what is left to spend. */
    public static final String SAVINGS = "Savings";
    public static final String GIFT_ACCOUNT = "Gift card";
    /** Assumed until you enter a card's real value: bought at 20% off. */
    /** All of this country's data, for a backup. */
    public synchronized byte[] snapshot() throws IOException {
        return db.snapshot();
    }

    /**
     * Puts back a backup in place of everything here. It is opened first, which checks it and brings one from an
     * older version up to date, and what is here now is kept beside it.
     */
    public synchronized void restore(byte[] saved) throws IOException {
        if (saved.length < 100 || !new String(saved, 0, 15, java.nio.charset.StandardCharsets.US_ASCII).equals("SQLite format 3"))
            throw new IllegalArgumentException("That backup holds no data this app can read.");
        Path folder = java.nio.file.Files.createTempDirectory("money-tracker-restore"), copy = folder.resolve("restore.db");
        try {
            java.nio.file.Files.write(copy, saved);
            Store check = new Store(copy, country);
            check.summary("");
            check.db.close();
            db.backup(".before-restore.bak");
            db.replaceFrom(copy);
        } catch (IllegalStateException e) {
            throw new IllegalArgumentException("That backup could not be read, so nothing was changed.");
        } finally {
            try (var files = java.nio.file.Files.list(folder)) {
                for (Path f : files.toList()) java.nio.file.Files.deleteIfExists(f);
            }
            java.nio.file.Files.deleteIfExists(folder);
        }
    }

    private static final double USUAL_DISCOUNT = 0.20;

    /**
     * Cards from before this was asked keep the value they were given: a fifth more than their price. For
     * anyone else a card is worth what it cost until its value is said, as nobody's discount is known.
     */
    private void keepGiftGuess() throws IOException {
        if (db.number("SELECT COUNT(*) FROM done_once WHERE name = 'gift-values-asked'") > 0) return;
        db.transaction(() -> {
            if (db.number("SELECT COUNT(*) FROM transactions t JOIN categories c ON c.id = t.category_id WHERE c.name = ?", GIFT_CARDS) > 0)
                db.run("INSERT OR IGNORE INTO done_once (name) VALUES ('gift-discount')");
            db.run("INSERT INTO done_once (name) VALUES ('gift-values-asked')");
            return null;
        });
    }

    /*
     * Buying a card is money moved into a balance, not spending. What you buy with it counts as
     * spending later, at its full value.
     */
    /** Other ways of naming the same thing, which would otherwise split the India total. */
    private static final Pattern INDIA_NAMES = Pattern.compile(
            "(?i)((sent?|money|money sent|transfer(red)?) )?(to )?india( transfer)?");

    /** Moves any such category into the one the totals use. A copy of the database is kept first. */
    private void mergeIndiaNames() throws IOException {
        List<Map<String, Object>> others = db.rows("SELECT id, name FROM categories").stream()
                .filter(c -> !c.get("name").equals(SENT_TO_INDIA)
                        && INDIA_NAMES.matcher((String) c.get("name")).matches())
                .toList();
        if (others.isEmpty()) return;
        db.backup(".before-india-merge.bak");
        long india = categoryId(SENT_TO_INDIA);
        db.transaction(() -> {
            for (var c : others) {
                db.run("UPDATE transactions SET category_id = ? WHERE category_id = ?", india, c.get("id"));
                db.run("UPDATE category_rules SET category_id = ? WHERE category_id = ?", india, c.get("id"));
                db.run("UPDATE receipt_items SET category_id = ? WHERE category_id = ?", india, c.get("id"));
                db.run("DELETE FROM budgets WHERE category_id = ?", c.get("id"));
                db.run("UPDATE categories SET parent_id = NULL WHERE parent_id = ?", c.get("id"));
                db.run("DELETE FROM categories WHERE id = ?", c.get("id"));
            }
            return null;
        });
    }

    /**
     * Once per database: puts Bills' subcategories (electricity, gas, water, rent...) under Bills. A
     * category of the same name that already exists keeps any parent it has; later changes are yours.
     */
    private void splitBills() throws IOException {
        if (db.number("SELECT COUNT(*) FROM done_once WHERE name = 'bill-subcategories'") > 0) return;
        db.transaction(() -> {
            long bills = categoryId(Categories.BILLS);
            if (db.number("SELECT COUNT(*) FROM categories WHERE id = ? AND parent_id IS NULL AND kind = 'spend'", bills) > 0)
                for (String name : Categories.billSubcategories(country)) {
                    if (!(db.value("SELECT id FROM categories WHERE name = ?", name) instanceof Long))
                        createCategory(name, "spend", true);
                    db.run("UPDATE categories SET parent_id = ? WHERE name = ? AND parent_id IS NULL AND kind = 'spend' "
                            + "AND id NOT IN (SELECT parent_id FROM categories WHERE parent_id IS NOT NULL)", bills, name);
                }
            db.run("INSERT INTO done_once (name) VALUES ('bill-subcategories')");
            return null;
        });
    }

    /**
     * Once: PerksAtWork payments that an earlier rule filed as ordinary spending go back to Gift
     * cards. Payments you set one by one are left alone. A copy of the database is kept first.
     */
    private void returnPerksToGiftCards() throws IOException {
        if (db.number("SELECT COUNT(*) FROM done_once WHERE name = 'perks'") > 0) return;
        // A rule may hold only part of the wording ("perks at"), so compare it with the payments.
        List<String> payments = db.rows("SELECT description FROM transactions").stream()
                .map(r -> ((String) r.get("description")).toLowerCase(Locale.UK))
                .filter(Store::isPerks).toList();
        List<Object> rules = db.rows("SELECT r.keyword, c.name FROM category_rules r "
                        + "JOIN categories c ON c.id = r.category_id").stream()
                .filter(r -> !r.get("name").equals(GIFT_CARDS)
                        && payments.stream().anyMatch(d -> d.contains((String) r.get("keyword"))))
                .map(r -> r.get("keyword")).toList();
        if (!rules.isEmpty()) db.backup(".before-perks.bak");
        db.transaction(() -> {
            for (Object keyword : rules) db.run("DELETE FROM category_rules WHERE keyword = ?", keyword);
            db.run("INSERT INTO done_once (name) VALUES ('perks')");
            return null;
        });
    }

    /** However a rule is removed or made, [removed_rules] follows. */
    private void noteRemovedRules() {
        db.run("CREATE TRIGGER IF NOT EXISTS rule_removed AFTER DELETE ON category_rules BEGIN "
                + "INSERT OR IGNORE INTO removed_rules (keyword) VALUES (OLD.keyword); END");
        db.run("CREATE TRIGGER IF NOT EXISTS rule_added AFTER INSERT ON category_rules BEGIN "
                + "DELETE FROM removed_rules WHERE keyword = NEW.keyword; END");
    }

    private void separateCategories() {
        // Money sent to India is tracked on its own, apart from UK spending.
        if (country == Country.UK) {
            db.run("INSERT OR IGNORE INTO categories (name, kind, built_in) VALUES (?, 'transfer', 0)", SENT_TO_INDIA);
            db.run("UPDATE categories SET kind = 'transfer', parent_id = NULL WHERE name = ?", SENT_TO_INDIA);
            db.run("DELETE FROM budgets WHERE category_id IN (SELECT id FROM categories WHERE name = ?)", SENT_TO_INDIA);
        }
        // Savings works like India: kept apart from spending, and taken off what is carried to next month.
        db.run("INSERT OR IGNORE INTO categories (name, kind, built_in) VALUES (?, 'transfer', 0)", SAVINGS);
        db.run("UPDATE categories SET kind = 'transfer', parent_id = NULL WHERE name = ?", SAVINGS);
        db.run("DELETE FROM budgets WHERE category_id IN (SELECT id FROM categories WHERE name = ?)", SAVINGS);
        db.run("INSERT OR IGNORE INTO categories (name, kind, built_in) VALUES (?, 'transfer', 0)", GIFT_CARDS);
        db.run("UPDATE categories SET kind = 'transfer', parent_id = NULL WHERE name = ?", GIFT_CARDS);
        db.run("DELETE FROM budgets WHERE category_id IN (SELECT id FROM categories WHERE name = ?)", GIFT_CARDS);
    }

    /**
     * Removes rules that make every payment to a person or an ordinary shop a gift card (earlier versions
     * and phones saved them). Payments marked by hand, or whose card has details, stay gift cards.
     */
    private void dropGiftRules() {
        List<Object> wrong = new ArrayList<>();
        for (var r : db.rows("SELECT r.keyword FROM category_rules r JOIN categories c ON c.id = r.category_id WHERE c.name = ?", GIFT_CARDS))
            if (!Categories.giftShop((String) r.get("keyword"))) wrong.add(r.get("keyword"));
        if (wrong.isEmpty()) return;
        db.run("UPDATE transactions SET categorised_by = 'user' WHERE category_id IN (SELECT id FROM categories WHERE name = ?) "
                + "AND (id IN (SELECT transaction_id FROM gift_cards) OR id IN (SELECT card_id FROM gift_uses))", GIFT_CARDS);
        for (Object keyword : wrong) db.run("DELETE FROM category_rules WHERE keyword = ?", keyword);
    }

    /** Says whether this one payment bought a gift card. If not, it goes back to its usual category. */
    public synchronized Map<String, Object> markGift(String id, boolean gift) throws IOException {
        if (gift) return setCategory(id, GIFT_CARDS, "");
        var t = db.rows("SELECT description, pence FROM transactions WHERE id = ?", id).stream().findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown transaction."));
        Map<String, String> rules = new TreeMap<>();
        for (var r : rulesForPhone()) if (!GIFT_CARDS.equals(r.get("category"))) rules.put((String) r.get("keyword"), (String) r.get("category"));
        String usual = Categories.categorise(country, (String) t.get("description"), (Long) t.get("pence"), rules);
        return setCategory(id, usual.equals(GIFT_CARDS) ? Categories.OTHER : usual, "");
    }

    private static final Pattern PERKS = Pattern.compile("(?i)perks ?at ?wor");

    private static boolean isPerks(String description) {
        return PERKS.matcher(description).find();
    }

    /** The two kinds of gift card, told apart on the Gift cards page. */
    public static final String GROCERY_CARDS = "groceries", SHOPPING_CARDS = "shopping";
    private static final Pattern GROCERS = Pattern.compile("tesco|lidl|waitrose|iceland|sainsbury|asda|aldi|morrisons|co-?op\\b|m&s food|ocado|farmfoods|costco|\\bspar\\b|budgens|booths|grocer|supermarket");
    private static final Pattern OTHER_SHOPS = Pattern.compile("amazon|argos|currys|one ?4 ?all|oneforall|love ?2 ?shop|john lewis|ikea|apple|ebay|boots|primark|asos|h&m|b&q|screwfix|halfords|decathlon|tk ?maxx|sports direct|electronic|shopping");

    /**
     * What a card is for. Your own choice first, then the shop in its name, then where it was used; a PerksAtWork
     * card that says nothing else is for groceries, and any other for shopping. The phone has the same rule.
     */
    private static String cardGroup(String chosen, String label, boolean perks, List<Map<String, Object>> uses) {
        if (!chosen.isEmpty()) return chosen;
        String name = label.toLowerCase(Locale.UK);
        if (GROCERS.matcher(name).find()) return GROCERY_CARDS;
        if (OTHER_SHOPS.matcher(name).find()) return SHOPPING_CARDS;
        for (var u : uses) {
            String shop = ((String) u.get("shop")).toLowerCase(Locale.UK);
            if (GROCERS.matcher(shop).find()) return GROCERY_CARDS;
            if (OTHER_SHOPS.matcher(shop).find()) return SHOPPING_CARDS;
        }
        return perks ? GROCERY_CARDS : SHOPPING_CARDS;
    }

    /** Moves a card to the grocery cards or the shopping ones; empty goes back to working it out. */
    public synchronized void setCardKind(String id, String kind) throws IOException {
        if (!List.of("", GROCERY_CARDS, SHOPPING_CARDS).contains(kind)) throw new IllegalArgumentException("Choose groceries or shopping.");
        change(() -> {
            card(id);
            db.run("DELETE FROM gift_kinds WHERE transaction_id = ?", id);
            if (!kind.isEmpty()) db.run("INSERT INTO gift_kinds (transaction_id, kind) VALUES (?, ?)", id, kind);
            return null;
        });
    }

    /**
     * Says cards are used up without saying on what: nothing more is left on them, and no spending is added.
     * Bills up to the day [until] can still be put on them. Empty puts what is left back.
     */
    public synchronized void setCardsUsed(List<?> ids, String until) throws IOException {
        if (ids.isEmpty() || ids.size() > 2000) throw new IllegalArgumentException("Choose some cards.");
        change(() -> {
            for (Object id : ids) closeCard(id instanceof String s ? s : "", until);
            return null;
        });
    }

    private void closeCard(String id, String until) {
        if (db.number("SELECT COUNT(*) FROM spend_lines WHERE id = ? AND category = ?", id, GIFT_CARDS) == 0)
            throw new IllegalArgumentException("Unknown gift card.");
        db.run("DELETE FROM gift_closed WHERE transaction_id = ?", id);
        if (!until.isEmpty())
            db.run("INSERT INTO gift_closed (transaction_id, until) VALUES (?, ?)", id, LocalDate.parse(until).toString());
    }

    /**
     * Says a friend paid you back for a card with this payment, or, when it is empty, that nobody did. Only the card's
     * price is taken from the payment: the rest of it can cover other cards, or be for something else.
     */
    public synchronized void setCardBack(String id, String payment) throws IOException {
        change(() -> {
            cardBack(id, payment);
            return null;
        });
    }

    private void cardBack(String id, String payment) {
        Map<String, Object> card = card(id);
        db.run("DELETE FROM gift_returns WHERE card_id = ?", id);
        if (payment.isEmpty()) return;
        if (!((List<?>) card.get("uses")).isEmpty())
            throw new IllegalArgumentException("Something was bought with this card. Undo that first.");
        long paid = (Long) card.get("paid");
        Map<String, Object> in = received(true).stream().filter(p -> p.get("id").equals(payment)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Choose money you received."));
        if (paid <= 0) throw new IllegalArgumentException("This card cost you nothing.");
        if (((String) in.get("date")).compareTo((String) card.get("date")) < 0)
            throw new IllegalArgumentException("That was received before the card was bought.");
        if ((Long) in.get("free") < paid) throw new IllegalArgumentException("Only " + money((Long) in.get("free")) + " of that payment is left to match.");
        db.run("DELETE FROM gift_returns WHERE card_id = '' AND transaction_id = ?", payment);
        db.run("INSERT INTO gift_returns (card_id, transaction_id) VALUES (?, ?)", id, payment);
    }

    /** Says a payment was not for a gift card, so it is not suggested again. It can still be chosen on a card. */
    public synchronized void notCardBack(String payment) throws IOException {
        change(() -> {
            if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ?", payment) == 0) throw new IllegalArgumentException("Unknown payment.");
            db.run("INSERT OR IGNORE INTO gift_returns (card_id, transaction_id) VALUES ('', ?)", payment);
            return null;
        });
    }

    /** Payments you said were not for a gift card. */
    public synchronized List<String> notCardBacks() {
        return db.rows("SELECT transaction_id AS id FROM gift_returns WHERE card_id = ''").stream().map(r -> (String) r.get("id")).toList();
    }

    /** Money received that could be a friend's, with what is not matched to a card yet ("free"). [all]: also what you said was not for one. */
    private List<Map<String, Object>> received(boolean all) {
        Map<String, Long> taken = new HashMap<>();
        for (var c : giftCards())
            if (c.get("back") instanceof Map<?, ?> b) taken.merge((String) b.get("id"), (Long) c.get("paid"), Long::sum);
        Set<String> not = all ? Set.of() : Set.copyOf(notCardBacks());
        List<Map<String, Object>> in = new ArrayList<>();
        for (var r : db.rows("SELECT id, date, description, pence, counted FROM spend_lines WHERE counted > 0 AND kind IN ('income', 'spend') "
                + "AND category NOT IN (?, ?, ?) AND lower(account) NOT LIKE '%credit card%' AND account NOT IN (?, ?) ORDER BY date, id",
                GIFT_CARDS, SAVINGS, SENT_TO_INDIA, GIFT_ACCOUNT, POINTS_ACCOUNT)) {
            long free = (Long) r.remove("counted") - taken.getOrDefault((String) r.get("id"), 0L);
            if (free <= 0 || not.contains((String) r.get("id")) || GiftBack.isPay((String) r.get("description"))) continue;
            r.put("free", free);
            in.add(r);
        }
        return in;
    }

    /**
     * For the dashboard: "likely", card to payment, for you to confirm; "options", per card the payments to choose
     * from, the closest amount first; and those payments.
     */
    private Map<String, Object> cardBacks() {
        List<GiftBack.Card> open = giftCards().stream()
                .filter(c -> c.get("back") == null && ((List<?>) c.get("uses")).isEmpty() && (Long) c.get("paid") > 0)
                .map(c -> new GiftBack.Card((String) c.get("id"), LocalDate.parse((String) c.get("date")), (Long) c.get("paid"))).toList();
        Set<String> not = Set.copyOf(notCardBacks()), wanted = new HashSet<>();
        List<Map<String, Object>> received = received(true);
        List<GiftBack.In> in = received.stream().map(r -> new GiftBack.In((String) r.get("id"), LocalDate.parse((String) r.get("date")), (Long) r.get("free"))).toList();
        Map<String, String> likely = GiftBack.likely(open, in.stream().filter(p -> !not.contains(p.id())).toList());
        Map<String, Object> options = new LinkedHashMap<>();
        for (var c : open) {
            List<String> ids = GiftBack.options(c, in).stream().limit(12).map(GiftBack.In::id).toList();
            if (!ids.isEmpty()) options.put(c.id(), ids);
            wanted.addAll(ids);
        }
        wanted.addAll(likely.values());
        return map("likely", likely, "options", options, "payments", received.stream().filter(r -> wanted.contains((String) r.get("id"))).toList());
    }

    /** What a card can still pay on [day]: one marked as used up only pays for what was bought by then. */
    public static long leftOn(Map<String, Object> card, String day) {
        String until = (String) card.get("closed");
        return until.isEmpty() || day.compareTo(until) <= 0 ? (Long) card.get("rest") : 0;
    }

    public synchronized List<Map<String, Object>> giftCards() {
        List<Map<String, Object>> cards = db.rows("SELECT s.id, s.date, s.description, -s.pence AS paid, "
                + "g.face, g.label, COALESCE((SELECT kind FROM gift_kinds k WHERE k.transaction_id = s.id), '') AS kind, "
                + "COALESCE((SELECT until FROM gift_closed x WHERE x.transaction_id = s.id), '') AS closed "
                + "FROM spend_lines s LEFT JOIN gift_cards g ON g.transaction_id = s.id "
                + "WHERE s.category = ? AND (s.pence < 0 OR s.account = ?) ORDER BY s.date DESC, s.id",
                GIFT_CARDS, POINTS_ACCOUNT);
        boolean discounted = db.number("SELECT COUNT(*) FROM done_once WHERE name = 'gift-discount'") > 0;
        Map<Object, Map<String, Object>> backs = new HashMap<>();
        for (var b : db.rows("SELECT r.card_id AS card, s.id, s.date, s.description, s.pence FROM gift_returns r "
                + "JOIN spend_lines s ON s.id = r.transaction_id WHERE r.card_id <> ''")) backs.put(b.remove("card"), b);
        for (var card : cards) {
            long paid = (Long) card.get("paid");
            // PerksAtWork charges the full value (rewards come as points), so there is nothing to assume.
            boolean perks = isPerks((String) card.get("description"));
            boolean assumed = !perks && card.get("face") == null;
            long face = card.get("face") != null ? (Long) card.get("face")
                    : perks || !discounted ? paid : Math.round(paid / (1 - USUAL_DISCOUNT));
            card.put("perks", perks);
            card.put("points", paid == 0);
            // "unlink": a payment from a bill or the phone, which undoing sends back to waiting for a card.
            List<Map<String, Object>> uses = db.rows("SELECT u.transaction_id AS id, s.date, u.shop, u.value, "
                    + "u.cost, s.category, t.import_id IS NOT NULL AS unlink FROM gift_uses u "
                    + "JOIN spend_lines s ON s.id = u.transaction_id JOIN transactions t ON t.id = u.transaction_id "
                    + "WHERE u.card_id = ? ORDER BY s.date, s.id", card.get("id"));
            for (var u : uses) u.put("unlink", ((Number) u.get("unlink")).intValue() == 1);
            long used = uses.stream().mapToLong(u -> (Long) u.get("value")).sum();
            long cost = uses.stream().mapToLong(u -> (Long) u.get("cost")).sum();
            card.put("face", face);
            card.put("assumed", assumed);
            card.put("label", card.get("label") == null ? "" : card.get("label"));
            card.put("used", used);
            // The payment a friend paid you back with, or null. The card is theirs then: nothing on it is yours to spend.
            var back = backs.get(card.get("id"));
            card.put("back", back);
            card.put("rest", back != null ? 0L : face - used); // not accounted for, though nothing is left on one marked as used up
            card.put("left", back == null && "".equals(card.get("closed")) ? face - used : 0L);
            card.put("saved", used - cost);
            card.put("uses", uses);
            card.put("group", cardGroup((String) card.get("kind"), (String) card.get("label"), perks, uses));
        }
        return cards;
    }

    private Map<String, Object> card(String id) {
        return giftCards().stream().filter(c -> c.get("id").equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown gift card."));
    }

    /**
     * Pairs cards read from screenshots with the PerksAtWork payments that bought them. The date
     * leads: a payment is taken on or shortly after the card's date. A value that is missing or does
     * not fit the price (a misreading) is replaced by an estimate, marked for you to check.
     */
    public synchronized void matchGiftEntries(List<Map<String, Object>> entries) {
        List<Map<String, Object>> cards = giftCards().stream()
                .filter(c -> (Boolean) c.get("perks"))
                .toList();
        List<Map<String, Object>> free = cards.stream()
                .filter(c -> ((String) c.get("label")).isEmpty()) // not yet named from a screenshot
                .collect(java.util.stream.Collectors.toList());
        // Cards already saved, so a card is recognised even when its order number could not be read.
        List<Map<String, Object>> saved = cards.stream()
                .filter(c -> !((String) c.get("label")).isEmpty())
                .collect(java.util.stream.Collectors.toList());
        List<Map<String, Object>> open = new ArrayList<>();
        for (var e : entries) {
            String ref = (String) e.get("ref");
            if (!ref.isEmpty() && db.number("SELECT COUNT(*) FROM gift_refs WHERE ref = ?", ref) > 0) {
                e.put("saved", true);
                continue;
            }
            long face = (Long) e.get("pence");
            String shop = ((String) e.getOrDefault("shop", "")).toLowerCase(Locale.UK);
            var known = saved.stream().filter(c -> {
                long days = daysAfter(e, c);
                // A saved card with its own order number is a different card from one with another.
                boolean numbered = db.number("SELECT COUNT(*) FROM gift_refs WHERE transaction_id = ?", c.get("id")) > 0;
                return days >= -1 && days <= 5 && face == (Long) c.get("face") && (ref.isEmpty() || !numbered)
                        && ((String) c.get("label")).toLowerCase(Locale.UK).contains(shop);
            }).findFirst();
            if (known.isPresent()) {
                saved.remove(known.get());
                e.put("saved", true);
            } else open.add(e);
        }

        // First, cards whose value is the price paid.
        assign(open, free, true, (e, c) -> {
            e.put("card", c.get("id"));
            e.put("paid", c.get("paid"));
        });
        // Then the rest by date alone: the value was misread, so take what was paid.
        assign(open, free, false, (e, c) -> {
            long paid = (Long) c.get("paid");
            e.put("card", c.get("id"));
            e.put("paid", paid);
            long read = (Long) e.get("pence");
            if (read > paid && read <= paid * 2) e.put("partPoints", true);
            else e.put("pence", paid);
            e.put("estimated", true);
        });
    }

    private static long daysAfter(Map<String, Object> entry, Map<String, Object> card) {
        return ChronoUnit.DAYS.between(LocalDate.parse((String) entry.get("date")),
                LocalDate.parse((String) card.get("date")));
    }

    /** Takes the closest pairs first across all cards, so one card cannot grab another's payment. */
    private static void assign(List<Map<String, Object>> open, List<Map<String, Object>> free, boolean valueMustFit,
                               java.util.function.BiConsumer<Map<String, Object>, Map<String, Object>> take) {
        record Pair(Map<String, Object> entry, Map<String, Object> card, long days) {}
        List<Pair> pairs = new ArrayList<>();
        for (var e : open) {
            if (e.containsKey("card")) continue;
            long face = (Long) e.get("pence");
            for (var c : free) {
                long days = daysAfter(e, c), paid = (Long) c.get("paid");
                if (days < -1 || days > 5) continue;
                if (valueMustFit && paid != face) continue;
                pairs.add(new Pair(e, c, Math.abs(days)));
            }
        }
        pairs.sort(Comparator.comparingLong(Pair::days));
        for (Pair p : pairs) {
            if (p.entry().containsKey("card") || !free.contains(p.card())) continue;
            free.remove(p.card());
            take.accept(p.entry(), p.card());
        }
    }


    /** Saves a card's details, remembering the order number so the same one is not added twice. */
    public synchronized void setGiftCard(String id, long face, String label, String ref) throws IOException {
        String order = ref == null ? "" : ref.strip();
        if (!order.isEmpty() && !order.matches("IOC-\\d{4,6}-\\d{6,10}"))
            throw new IllegalArgumentException("Unrecognised order number.");
        setGiftCard(id, face, label);
        if (!order.isEmpty())
            change(() -> db.run("INSERT OR REPLACE INTO gift_refs (ref, transaction_id) VALUES (?, ?)", order, id));
    }

    /**
     * The value on the card, which with a discount is more than you paid. Bills come off this value. Changing it
     * shares the price out again over what was already bought with the card.
     */
    public synchronized void setGiftCard(String id, long face, String label) throws IOException {
        amountInRange(face, 1);
        String text = mask(label == null ? "" : label);
        if (text.length() > 40) throw new IllegalArgumentException("Keep the name under 40 characters.");
        change(() -> {
            Map<String, Object> card = card(id);
            if (face < (Long) card.get("used"))
                throw new IllegalArgumentException(money((Long) card.get("used")) + " has already been spent with this card.");
            db.run("INSERT OR REPLACE INTO gift_cards (transaction_id, face, label) VALUES (?, ?, ?)", id, face, text);
            if (face != (Long) card.get("face")) {
                long paid = (Long) card.get("paid"), sofar = 0, shared = 0;
                for (Object o : (List<?>) card.get("uses")) {
                    Map<?, ?> use = (Map<?, ?>) o;
                    sofar += (Long) use.get("value");
                    long upTo = Math.round((double) sofar * paid / face);
                    db.run("UPDATE gift_uses SET cost = ? WHERE transaction_id = ? AND card_id = ?", upTo - shared, use.get("id"), id);
                    shared = upTo;
                }
            }
            return null;
        });
    }

    public static final String POINTS_ACCOUNT = "WOW points";

    /** A card bought entirely with PerksAtWork points: it has a value but cost no money. */
    public synchronized void addPointsCard(String date, long face, String label, String ref) throws IOException {
        amountInRange(face, 1);
        String day = LocalDate.parse(date).toString();
        String name = label(label);
        String order = ref == null ? "" : ref.strip();
        if (!order.isEmpty() && !order.matches("IOC-\\d{4,6}-\\d{6,10}"))
            throw new IllegalArgumentException("Unrecognised order number.");
        change(() -> {
            if (!order.isEmpty() && db.number("SELECT COUNT(*) FROM gift_refs WHERE ref = ?", order) > 0)
                throw new IllegalArgumentException("That card is already saved.");
            String id = hash("wow|" + day + "|" + face + "|" + name + "|" + order + "|" + System.nanoTime());
            insert(id, day, 0, "PERKSATWORK WOW points", account(POINTS_ACCOUNT), categoryId(GIFT_CARDS), null, "user");
            db.run("INSERT INTO gift_cards (transaction_id, face, label) VALUES (?, ?, ?)", id, face, name);
            if (!order.isEmpty()) db.run("INSERT INTO gift_refs (ref, transaction_id) VALUES (?, ?)", order, id);
            return null;
        });
    }

    /** Only points cards can be removed: the others are lines on your bank statements. */
    public synchronized void removePointsCard(String id) throws IOException {
        change(() -> {
            if (db.number("SELECT COUNT(*) FROM gift_uses WHERE card_id = ?", id) > 0)
                throw new IllegalArgumentException("Undo this card's purchases first.");
            if (db.run("DELETE FROM transactions WHERE id = ? AND account_id IN "
                    + "(SELECT id FROM accounts WHERE name = ?)", id, POINTS_ACCOUNT) == 0)
                throw new IllegalArgumentException("Unknown points card.");
            db.run("DELETE FROM gift_cards WHERE transaction_id = ?", id);
            db.run("DELETE FROM gift_refs WHERE transaction_id = ?", id);
            db.run("DELETE FROM gift_closed WHERE transaction_id = ?", id);
            return null;
        });
    }

    /** Records something bought with a card. It counts as spending on that date, at its full value. */
    public synchronized void useGiftCard(String id, String date, String shop, long value, String category)
            throws IOException {
        amountInRange(value, 1);
        String day = LocalDate.parse(date).toString();
        String where = label(shop);
        change(() -> {
            Map<String, Object> card = card(id);
            long categoryId = named(category);
            if (db.number("SELECT COUNT(*) FROM categories WHERE id = ? AND kind = 'spend'", categoryId) == 0)
                throw new IllegalArgumentException("Choose a spending category.");
            long cost = takeFromCard(card, day, value);
            String use = hash("gift|" + id + "|" + day + "|" + where + "|" + value + "|" + System.nanoTime());
            insert(use, day, -value, where, account(GIFT_ACCOUNT), categoryId, null, "user");
            db.run("INSERT INTO gift_uses (transaction_id, card_id, value, shop, cost) VALUES (?, ?, ?, ?, ?)",
                    use, id, value, where, cost);
            return null;
        });
    }

    /**
     * Checks that [value] can come off the card on [day] and returns what it cost you: the card's
     * price shared out by value. The last purchase takes whatever is left of the price, so rounding
     * never loses a penny. The card is fixed as it stands, so later rules cannot move it or change its value.
     */
    private long takeFromCard(Map<String, Object> card, String day, long value) {
        long face = (Long) card.get("face"), paid = (Long) card.get("paid"), left = leftOn(card, day);
        if (value > left && left < (Long) card.get("rest"))
            throw new IllegalArgumentException("This card was marked as used up by then. Put it back first.");
        if (value > left)
            throw new IllegalArgumentException("Only " + money(left) + " is left on this card.");
        if (day.compareTo((String) card.get("date")) < 0)
            throw new IllegalArgumentException("That is before the card was bought.");
        long already = (Long) card.get("used") - (Long) card.get("saved");
        long cost = value == left ? paid - already : Math.round((double) value * paid / face);
        db.run("INSERT OR REPLACE INTO gift_cards (transaction_id, face, label) VALUES (?, ?, ?)",
                card.get("id"), face, card.get("label"));
        db.run("UPDATE transactions SET categorised_by = 'user' WHERE id = ?", card.get("id"));
        return cost;
    }

    /**
     * Payments made with a gift card whose card is not chosen yet, such as a bill paid by gift card.
     * They count as spending at their full value, as they do once linked to a card.
     */
    public synchronized List<Map<String, Object>> unlinkedGiftPayments() {
        var rows = db.rows("SELECT s.id, s.date, s.description AS shop, -s.pence AS value, s.category FROM spend_lines s "
                + "WHERE s.account = ? AND s.pence < 0 AND s.id NOT IN (SELECT transaction_id FROM gift_uses) "
                + "ORDER BY s.date DESC, s.id", GIFT_ACCOUNT);
        for (var p : rows) p.put("group", "Groceries".equals(p.get("category"))
                || GROCERS.matcher(((String) p.get("shop")).toLowerCase(Locale.UK)).find() ? GROCERY_CARDS : SHOPPING_CARDS);
        return rows;
    }

    /** A payment made by gift card becomes one of that card's purchases. */
    public synchronized void linkGiftPayment(String paymentId, String cardId) throws IOException {
        change(() -> {
            link(paymentId, cardId);
            return null;
        });
    }

    private void link(String paymentId, String cardId) {
        var payment = unlinkedGiftPayments().stream().filter(p -> p.get("id").equals(paymentId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown gift card payment."));
        long value = (Long) payment.get("value");
        Map<String, Object> card = card(cardId);
        // Its value was only a guess, and this payment is exactly what it was bought for: that is its value.
        if ((Boolean) card.get("assumed") && ((List<?>) card.get("uses")).isEmpty() && value == (Long) card.get("paid")) {
            card.put("face", value);
            card.put("rest", value);
        }
        long cost = takeFromCard(card, (String) payment.get("date"), value);
        use(payment, card, value, cost);
    }

    private void use(Map<String, Object> payment, Map<String, Object> card, long value, long cost) {
        String shop = mask((String) payment.get("shop")).strip();
        db.run("INSERT INTO gift_uses (transaction_id, card_id, value, shop, cost) VALUES (?, ?, ?, ?, ?)",
                payment.get("id"), card.get("id"), value, shop.substring(0, Math.min(40, shop.length())), cost);
    }

    /** Cards sold for many shops, by their name. */
    private static final Pattern ANY_SHOP = Pattern.compile("one4all|oneforall|love2shop");
    /** The value of one such card: a payment of more takes several, so last month's are looked at too. */
    private static final long ONE_CARD = 10_000;

    /**
     * Takes the gift card part of a bill off as many cards as it needs: the shop's own first, then ones for many
     * shops, bought in the bill's month and, for more than one card's worth, the month before. This month's come
     * first, the oldest first. Does nothing when they do not cover it.
     */
    private void spread(Map<String, Object> payment) {
        String word = shopWord((String) payment.get("shop")), day = (String) payment.get("date");
        long value = (Long) payment.get("value");
        YearMonth month = YearMonth.from(LocalDate.parse(day));
        String from = (value > ONE_CARD ? month.minusMonths(1) : month).atDay(1).toString(), start = month.atDay(1).toString();
        java.util.function.Predicate<Map<String, Object>> own = c -> ((String) c.get("label")).toLowerCase(Locale.UK).contains(word);
        List<Map<String, Object>> cards = giftCards().stream()
                .filter(c -> leftOn(c, day) > 0 && ((String) c.get("date")).compareTo(day) <= 0 && ((String) c.get("date")).compareTo(from) >= 0
                        && (own.test(c) || ANY_SHOP.matcher(((String) c.get("label")).toLowerCase(Locale.UK).replaceAll("[^a-z0-9]", "")).find()))
                .sorted(java.util.Comparator.comparing((Map<String, Object> c) -> !own.test(c))
                        .thenComparing(c -> ((String) c.get("date")).compareTo(start) < 0)
                        .thenComparing(c -> (String) c.get("date")).thenComparing(c -> (String) c.get("id"))).toList();
        if (cards.stream().mapToLong(c -> leftOn(c, day)).sum() < value) return;
        long rest = value;
        for (var card : cards) {
            if (rest == 0) break;
            long take = Math.min(rest, leftOn(card, day)), share = takeFromCard(card, day, take);
            use(payment, card, take, share);
            rest -= take;
        }
    }

    /** The word a shop is recognised by in the bank's wording: its first, or the whole of a short name. */
    public static String shopWord(String shop) {
        String name = shop.toLowerCase(Locale.UK), first = name.split("[ '&-]")[0];
        return first.length() > 2 ? first : name;
    }

    /** A description as shops are looked for in it: banks print Amazon as "AMZN". */
    public static String shopText(String column) {
        return "replace(lower(" + column + "), 'amzn', 'amazon')";
    }

    /**
     * The unused card of exactly this value that paid [value] at [shop]: the shop's own, or, for the gift card
     * [part] of a bill, one that has no shop's name. The oldest, where several are alike; null when there is none.
     */
    private Map<String, Object> exactCard(List<Map<String, Object>> cards, String shop, String date, long value, boolean part) {
        String word = shopWord(shop);
        List<Map<String, Object>> fit = cards.stream()
                .filter(c -> ((List<?>) c.get("uses")).isEmpty() && ((String) c.get("date")).compareTo(date) <= 0
                        && leftOn(c, date) > 0
                        && (value == (Long) c.get("face") || (Boolean) c.get("assumed") && value == (Long) c.get("paid")))
                .sorted(java.util.Comparator.comparing((Map<String, Object> c) -> (String) c.get("date"))).toList();
        for (var c : fit) if (((String) c.get("label")).toLowerCase(Locale.UK).contains(word)) return c;
        if (!part) return null;
        List<Map<String, Object>> plain = fit.stream().filter(c -> !(Boolean) c.get("assumed") && ((String) c.get("label"))
                .toLowerCase(Locale.UK).replaceAll("unknown shop|e-?gift|gift|cards?|vouchers?|[^a-z]", "").isEmpty()).toList();
        // Alike but for their dates, it makes no difference which; bought at different prices, you choose.
        return plain.stream().map(c -> c.get("paid")).distinct().count() == 1 ? plain.get(0) : null;
    }

    public synchronized boolean hasExactCard(String shop, String date, long value) {
        return exactCard(giftCards(), shop, date, value, true) != null;
    }

    /** Puts gift card payments on the card of exactly their value, except those you took off one. */
    private void linkExact() {
        Set<Object> kept = new HashSet<>();
        for (var r : db.rows("SELECT transaction_id FROM gift_kept")) kept.add(r.get("transaction_id"));
        var waiting = unlinkedGiftPayments().stream().filter(p -> !kept.contains(p.get("id"))).toList();
        if (waiting.isEmpty()) return;
        Set<Object> parts = new HashSet<>();
        giftParts().forEach((main, p) -> {
            parts.add(main); // what was left of a bill, when that was a gift card too
            parts.add(p.get("id"));
        });
        for (var p : waiting) {
            var card = exactCard(giftCards(), (String) p.get("shop"), (String) p.get("date"), (Long) p.get("value"), parts.contains(p.get("id")));
            if (card != null) link((String) p.get("id"), (String) card.get("id"));
            else if (parts.contains(p.get("id"))) spread(p);
        }
    }

    /**
     * Bills paid part by gift card: the other payment's id, and its gift card part ("id", "value" off the card,
     * "cost" to you, "card" name). Each part keeps its own line, since the bank's must equal the statement;
     * they are shown as one payment. Which belong together is noted when the bill is read ([putPart]). For bills
     * from before that, it is where the items add up to both, or the shop's only payment of those days.
     */
    public synchronized Map<String, Map<String, Object>> giftParts() {
        Map<String, Map<String, Object>> parts = new LinkedHashMap<>();
        String listed = "(SELECT SUM(i.pence) FROM receipt_items i JOIN receipts r ON r.id = i.receipt_id WHERE r.transaction_id = s.id)";
        String gifts = "SELECT s.id, s.date, s.description, COALESCE((SELECT SUM(value) FROM gift_uses u WHERE u.transaction_id = s.id), "
                + "-s.pence) AS value, COALESCE((SELECT SUM(cost) FROM gift_uses u WHERE u.transaction_id = s.id), -s.pence) AS cost, t.import_id IS NOT NULL AS read FROM spend_lines s JOIN transactions t ON t.id = s.id WHERE s.account = ? ";
        Set<Object> noted = new HashSet<>();
        for (var o : db.rows("SELECT o.transaction_id AS main, o.part FROM bill_orders o JOIN spend_lines s ON s.id = o.transaction_id "
                + "WHERE o.part <> '' AND s.pence < 0 AND s.id <> o.part"))
            for (var g : db.rows(gifts + "AND s.id = ?", GIFT_ACCOUNT, o.get("part")))
                if (noted.add(g.get("id"))) parts.put((String) o.get("main"), part(g));
        List<Map<String, Object>> alone = new ArrayList<>();
        for (var g : db.rows(gifts + "AND " + listed + " IS NULL ORDER BY s.date, s.id", GIFT_ACCOUNT)) {
            long value = (Long) g.get("value");
            if (value <= 0 || noted.contains(g.get("id")) || parts.containsKey((String) g.get("id"))) continue;
            String word = shopWord((String) g.get("description"));
            LocalDate day = LocalDate.parse((String) g.get("date"));
            Object best = null;
            long bestOff = Long.MAX_VALUE, bestGap = 0;
            boolean two = false;
            for (var m : db.rows("SELECT s.id, s.date, -s.pence AS paid, instr(" + shopText("s.description") + ", ?) > 0 AS same, " + listed
                    + " AS listed FROM spend_lines s WHERE s.pence < 0 AND s.kind = 'spend' AND s.account NOT IN (?, ?) AND s.date BETWEEN ? AND ? AND "
                    + listed + " IS NOT NULL", word, GIFT_ACCOUNT, POINTS_ACCOUNT, day.minusDays(1).toString(), day.plusDays(4).toString())) {
                if (parts.containsKey((String) m.get("id"))) continue;
                long sum = (Long) m.get("listed"), paid = (Long) m.get("paid"), off = Math.abs(sum - paid - value);
                if (off >= Math.abs(sum - paid)) continue;
                // Some lines misread: then the shop must be the same, and the part have come from a bill.
                if (off > 0 && ((Long) m.get("same") == 0 || (Long) g.get("read") == 0)) continue;
                long gap = Math.abs(ChronoUnit.DAYS.between(day, LocalDate.parse((String) m.get("date"))));
                if (off == bestOff && gap == bestGap) two = true;
                else if (off < bestOff || off == bestOff && gap < bestGap) {
                    best = m.get("id");
                    bestOff = off;
                    bestGap = gap;
                    two = false;
                }
            }
            if (best == null && (Long) g.get("read") == 1) alone.add(g);
            if (best == null || two) continue; // two fit equally: left as they are rather than guessed
            parts.put((String) best, part(g));
        }
        // Items misread altogether: the only payment to that shop in those days is the other part.
        for (var g : alone) {
            LocalDate day = LocalDate.parse((String) g.get("date"));
            var same = db.rows("SELECT s.id FROM spend_lines s WHERE s.pence < 0 AND s.kind = 'spend' AND s.account NOT IN (?, ?) AND s.date BETWEEN ? AND ? "
                    + "AND instr(" + shopText("s.description") + ", ?) > 0", GIFT_ACCOUNT, POINTS_ACCOUNT,
                    day.minusDays(1).toString(), day.plusDays(4).toString(), shopWord((String) g.get("description")));
            if (same.size() == 1) parts.putIfAbsent((String) same.getFirst().get("id"), part(g));
        }
        return parts;
    }

    private Map<String, Object> part(Map<String, Object> g) {
        var cards = db.rows("SELECT COALESCE(c.label, '') AS label, COUNT(*) AS n FROM gift_uses u LEFT JOIN gift_cards c ON c.transaction_id = u.card_id "
                + "WHERE u.transaction_id = ? GROUP BY 1 ORDER BY 1", g.get("id"));
        String names = String.join(" + ", cards.stream().map(c -> ((Long) c.get("n") > 1 ? c.get("n") + " × " : "") + c.get("label")).toList());
        return map("id", g.get("id"), "value", g.get("value"), "cost", g.get("cost"), "linked", !cards.isEmpty(), "card", names);
    }

    /** Notes that a gift card payment paid the rest of the bill on [payment], and puts it on its cards. */
    public synchronized void putPart(String payment, String gift) throws IOException {
        change(() -> {
            var row = db.rows("SELECT dates, bills, part FROM bill_orders WHERE transaction_id = ?", payment).stream().findFirst().orElse(null);
            if (row == null || !gift.equals(row.get("part")))
                putOrder(payment, row == null ? "" : (String) row.get("dates"), row == null ? 1 : (Long) row.get("bills"), gift, now());
            refresh();
            return null;
        });
    }

    /** The gift card payment already here for this part of a bill, or "". */
    public synchronized String giftPayment(String date, String word, long value) {
        return db.rows("SELECT s.id FROM spend_lines s WHERE s.account = ? AND s.date = ? AND instr(lower(s.description), ?) > 0 "
                + "AND COALESCE((SELECT SUM(value) FROM gift_uses u WHERE u.transaction_id = s.id), -s.pence) = ?", GIFT_ACCOUNT, date, word, value)
                .stream().findFirst().map(r -> (String) r.get("id")).orElse("");
    }

    /** How many cards a gift card payment has been taken off. */
    public synchronized long cardsOf(String gift) {
        return db.number("SELECT COUNT(*) FROM gift_uses WHERE transaction_id = ?", gift);
    }

    /** Both parts of a bill are the same kind of spending: the gift card's follows the other's. */
    private void alignParts() {
        for (var p : giftParts().entrySet())
            db.run("UPDATE transactions SET category_id = (SELECT category_id FROM transactions WHERE id = ?1), categorised_by = 'user' "
                    + "WHERE id = ?2 AND category_id <> (SELECT category_id FROM transactions WHERE id = ?1)", p.getKey(), p.getValue().get("id"));
    }

    /**
     * A bill read as paid by gift card that was not: paid in cash it is final, otherwise it waits for the
     * bank's payment like any other bill (and is swapped for it at once if that is already here).
     */
    public synchronized void notByGiftCard(String paymentId, boolean cash) throws IOException {
        change(() -> {
            if (db.number("SELECT COUNT(*) FROM gift_uses WHERE transaction_id = ?", paymentId) > 0)
                throw new IllegalArgumentException("That payment is linked to a gift card. Undo that first.");
            String account = cash ? "Cash" : AWAITING;
            if (db.run("UPDATE transactions SET account_id = ? WHERE id = ? AND account_id IN "
                    + "(SELECT id FROM accounts WHERE name = ?)", account(account), paymentId, GIFT_ACCOUNT) == 0)
                throw new IllegalArgumentException("Unknown gift card payment.");
            db.run("INSERT OR REPLACE INTO gift_moved (transaction_id, account) VALUES (?, ?)", paymentId, account);
            refresh();
            return null;
        });
    }

    /**
     * What a bill calls a card was a gift card, such as a one4all Visa: no bank statement will show it, so it no longer
     * waits for one. With a part already paid by gift card it stays one payment, all of it by gift card.
     */
    public synchronized void paidByGiftCard(String paymentId) throws IOException {
        change(() -> {
            var p = db.rows("SELECT account FROM spend_lines WHERE id = ? AND pence < 0", paymentId).stream().findFirst()
                    .orElseThrow(() -> new IllegalArgumentException("Unknown payment."));
            if (GIFT_ACCOUNT.equals(p.get("account"))) return null;
            if (!AWAITING.equals(p.get("account")) && !"Cash".equals(p.get("account")))
                throw new IllegalArgumentException("This payment is on a bank statement, so your bank paid it, not a gift card.");
            db.run("UPDATE transactions SET account_id = ? WHERE id = ?", account(GIFT_ACCOUNT), paymentId);
            db.run("INSERT OR REPLACE INTO gift_moved (transaction_id, account) VALUES (?, ?)", paymentId, GIFT_ACCOUNT);
            refresh();
            return null;
        });
    }

    /**
     * Corrects the date of a payment. One from a bill, or typed in, is moved to it with its gift card part. The bank's
     * own payment stays on the bank's date, and the date its bill was ordered is corrected. Returns what was done.
     */
    public synchronized String setDate(String paymentId, String date) throws IOException {
        LocalDate day = LocalDate.parse(date);
        if (day.isAfter(LocalDate.now().plusDays(1)) || day.getYear() < 2015) throw new IllegalArgumentException("Choose a date up to today.");
        return change(() -> {
            var p = db.rows(VIEW + "WHERE s.id = ?", paymentId).stream().findFirst().map(Store::view)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown payment."));
            if ((Boolean) p.get("dated")) {
                var part = giftParts().get(paymentId);
                for (String id : part == null ? List.of(paymentId) : List.of(paymentId, (String) part.get("id"))) {
                    db.run("INSERT OR REPLACE INTO payment_dates (transaction_id, date, changed) VALUES (?, ?, ?)", id, day.toString(), now());
                    moveDate(id, day.toString());
                }
                refresh();
                return "Moved to " + day + ".";
            }
            if (!(Boolean) p.get("listed")) throw new IllegalArgumentException("This date is from your bank's statement.");
            if (db.number("SELECT COALESCE(MAX(bills), 1) FROM bill_orders WHERE transaction_id = ?", paymentId) > 1)
                throw new IllegalArgumentException("This payment covers several bills, each with its own date.");
            putOrder(paymentId, List.of(day.toString()), 1);
            return "Marked as ordered on " + day + ". It stays on the day the bank took the money.";
        });
    }

    private void moveDate(String id, String date) {
        if (db.run("UPDATE transactions SET date = ? WHERE id = ? AND date <> ?", date, id, date) == 0) return;
        db.run("UPDATE receipts SET date = ? WHERE transaction_id = ?", date, id);
        // Put on cards by itself, and one of them was bought later than this: it is put on others.
        if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ? AND import_id IS NOT NULL", id) > 0
                && db.number("SELECT COUNT(*) FROM gift_uses u JOIN transactions c ON c.id = u.card_id WHERE u.transaction_id = ? AND c.date > ?", id, date) > 0)
            db.run("DELETE FROM gift_uses WHERE transaction_id = ?", id);
    }

    /**
     * Corrects the shop of a payment that came from a bill, or was typed in, with its gift card part. The bank's own
     * payment keeps the bank's words. It may be the name the bank's payment was waiting for, so that is tried again.
     */
    public synchronized String setShop(String paymentId, String shop) throws IOException {
        String name = shopName(shop);
        return change(() -> {
            var p = db.rows(VIEW + "WHERE s.id = ?", paymentId).stream().findFirst().map(Store::view)
                    .orElseThrow(() -> new IllegalArgumentException("Unknown payment."));
            if (!(Boolean) p.get("dated")) throw new IllegalArgumentException("This name is from your bank's statement.");
            var part = giftParts().get(paymentId);
            for (String id : part == null ? List.of(paymentId) : List.of(paymentId, (String) part.get("id"))) {
                db.run("INSERT OR REPLACE INTO payment_shops (transaction_id, shop, changed) VALUES (?, ?, ?)", id, name, now());
                moveShop(id, name);
            }
            refresh();
            return "Shop changed to " + name + ".";
        });
    }

    /** A shop's name as it is kept: tidy, without long numbers, and with a letter in it. */
    private static String shopName(String shop) {
        String name = mask(shop.replaceAll("[\\p{Cntrl}\\s]+", " ").strip());
        if (name.length() > 60 || name.chars().filter(Character::isLetterOrDigit).count() < 2)
            throw new IllegalArgumentException("Type the shop's name, up to 60 characters.");
        return name;
    }

    /** What was bought there moves to the shop with it. */
    private void moveShop(String id, String shop) {
        if (db.run("UPDATE transactions SET description = ?, merchant_id = ? WHERE id = ? AND description <> ?", shop, merchant(shop), id, shop) == 0) return;
        long merchant = merchant(shop);
        db.run("UPDATE receipts SET merchant_id = ? WHERE transaction_id = ?", merchant, id);
        for (var i : db.rows("SELECT i.id, p.key, p.name FROM receipt_items i JOIN receipts r ON r.id = i.receipt_id JOIN products p ON p.id = i.product_id "
                + "WHERE r.transaction_id = ?", id)) {
            db.run("INSERT OR IGNORE INTO products (merchant_id, key, name) VALUES (?, ?, ?)", merchant, i.get("key"), i.get("name"));
            db.run("UPDATE receipt_items SET product_id = (SELECT id FROM products WHERE merchant_id = ? AND key = ?) WHERE id = ?", merchant, i.get("key"), i.get("id"));
        }
    }

    public synchronized List<Map<String, Object>> shopsForPhone() {
        return db.rows("SELECT transaction_id, shop, changed FROM payment_shops");
    }

    /** Takes the phone's corrected shops; the newer change to each payment wins. */
    public synchronized void mergeShops(List<?> list) throws IOException {
        if (list.size() > 20_000) throw new IllegalArgumentException("Too much to sync at once.");
        change(() -> {
            for (Object o : list)
                if (o instanceof Map<?, ?> m && m.get("transaction_id") instanceof String id && SYNC_ID.matcher(id).matches()
                        && m.get("shop") instanceof String shop && !shop.isBlank() && shop.length() <= 60
                        && m.get("changed") instanceof String changed && changed.matches("20\\d\\d-[0-9T:.Z-]{6,30}"))
                    db.run("INSERT INTO payment_shops (transaction_id, shop, changed) VALUES (?, ?, ?) ON CONFLICT (transaction_id) DO UPDATE SET "
                            + "shop = excluded.shop, changed = excluded.changed WHERE excluded.changed > payment_shops.changed", id, mask(shop), changed);
            applyShops();
            return null;
        });
    }

    private void applyShops() {
        for (var s : db.rows("SELECT c.transaction_id AS id, c.shop FROM payment_shops c JOIN transactions t ON t.id = c.transaction_id WHERE t.description <> c.shop"))
            moveShop((String) s.get("id"), (String) s.get("shop"));
    }

    /**
     * A bill you checked, with the shop, date, total or items you corrected: matched to its payment, or added as one.
     * It takes the place of the waiting bill [id], if there is one.
     */
    public synchronized Map<String, Object> addChecked(String id, Map<String, Object> bill) throws IOException {
        bill.put("shop", shopName((String) bill.get("shop")));
        LocalDate day = LocalDate.parse((String) bill.get("date"));
        if (day.isAfter(LocalDate.now().plusDays(1)) || day.getYear() < 2015) throw new IllegalArgumentException("Choose a date up to today.");
        long total = (Long) bill.get("total");
        if (total <= 0 || total > 100_000_000) throw new IllegalArgumentException("Enter the total that was paid.");
        Map<String, Object> result = saveBill(bill);
        if (!id.isEmpty() && !id.equals(result.get("id"))) dropBill(id);
        return result;
    }

    public synchronized List<Map<String, Object>> datesForPhone() {
        return db.rows("SELECT transaction_id, date, changed FROM payment_dates");
    }

    /** Takes the phone's corrected dates; the newer change to each payment wins. */
    public synchronized void mergeDates(List<?> list) throws IOException {
        if (list.size() > 20_000) throw new IllegalArgumentException("Too much to sync at once.");
        change(() -> {
            for (Object o : list)
                if (o instanceof Map<?, ?> m && m.get("transaction_id") instanceof String id && SYNC_ID.matcher(id).matches()
                        && m.get("date") instanceof String date && date.matches("20\\d\\d-\\d\\d-\\d\\d")
                        && m.get("changed") instanceof String changed && changed.matches("20\\d\\d-[0-9T:.Z-]{6,30}")) {
                    LocalDate.parse(date);
                    db.run("INSERT INTO payment_dates (transaction_id, date, changed) VALUES (?, ?, ?) ON CONFLICT (transaction_id) DO UPDATE SET "
                            + "date = excluded.date, changed = excluded.changed WHERE excluded.changed > payment_dates.changed", id, date, changed);
                }
            applyDates();
            return null;
        });
    }

    private void applyDates() {
        for (var d : db.rows("SELECT d.transaction_id AS id, d.date FROM payment_dates d JOIN transactions t ON t.id = d.transaction_id WHERE t.date <> d.date"))
            moveDate((String) d.get("id"), (String) d.get("date"));
    }

    /** Bills said to be, or not to be, paid by gift card, for the phone: payment id to the account they moved to. */
    public synchronized Map<String, Object> giftMoved() {
        Map<String, Object> moved = new LinkedHashMap<>();
        for (var r : db.rows("SELECT transaction_id, account FROM gift_moved"))
            moved.put((String) r.get("transaction_id"), r.get("account"));
        return moved;
    }

    public synchronized List<Map<String, Object>> rulesForPhone() {
        return db.rows("SELECT r.keyword, c.name AS category FROM category_rules r JOIN categories c ON c.id = r.category_id");
    }

    /**
     * Changes to gift cards made on the phone, in the order they were made: "rename" (card, label), "value" (card, label: its worth in pence),
     * "link" (payment, card), "unlink" (payment), "category" (card, label: this one payment is, or is not,
     * a gift card) and "paid" (payment, label: what a bill was paid with: cash, a bank card or a gift card). One that can no longer be
     * made is skipped, and the reason is returned for the phone to show.
     */
    public synchronized List<String> applyGiftActions(List<?> actions) throws IOException {
        if (actions.size() > 500) throw new IllegalArgumentException("Too much to sync at once.");
        List<String> failed = new ArrayList<>();
        for (Object o : actions) {
            if (!(o instanceof Map<?, ?> a)) continue;
            String kind = a.get("kind") instanceof String k ? k : "";
            String card = a.get("card") instanceof String c ? c : "", payment = a.get("payment") instanceof String p ? p : "";
            try {
                switch (kind) {
                    case "rename" -> setGiftCard(card, (Long) card(card).get("face"),
                            a.get("label") instanceof String l ? l : "");
                    case "kind" -> setCardKind(card, a.get("label") instanceof String l ? l : "");
                    // Used up by the day in "label", or not after all when that is empty.
                    case "used" -> {
                        String until = a.get("label") instanceof String l ? l : "";
                        if (!until.isEmpty() && !until.matches("\\d{4}-\\d\\d-\\d\\d")) throw new IllegalArgumentException("Unknown date.");
                        closeCard(card, until);
                    }
                    // A friend paid you back for it with "payment", which this laptop may know by another id: "label" is its day and amount.
                    case "back" -> {
                        String label = a.get("label") instanceof String l ? l : "";
                        if (!payment.isEmpty() && db.number("SELECT COUNT(*) FROM transactions WHERE id = ?", payment) == 0 && label.matches("\\d{4}-\\d\\d-\\d\\d\\|\\d{1,11}")) {
                            var same = db.rows("SELECT id FROM transactions WHERE date = ? AND pence = ?", label.substring(0, 10), Long.parseLong(label.substring(11)));
                            if (same.size() == 1) payment = (String) same.getFirst().get("id");
                        }
                        setCardBack(card, payment);
                    }
                    case "notback" -> notCardBack(payment);
                    // What the card is worth, in pence.
                    case "value" -> setGiftCard(card, a.get("label") instanceof String l && l.matches("\\d{1,9}") ? Long.parseLong(l) : 0,
                            (String) card(card).get("label"));
                    case "link" -> {
                        // Already put on a card of its exact value here: the phone's choice wins.
                        var now = db.rows("SELECT card_id FROM gift_uses WHERE transaction_id = ?", payment).stream().map(r -> r.get("card_id")).toList();
                        if (now.contains(card)) continue;
                        if (!now.isEmpty()) undoGiftUse(payment);
                        linkGiftPayment(payment, card);
                    }
                    case "unlink" -> {
                        if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ? AND import_id IS NOT NULL", payment) == 0)
                            throw new IllegalArgumentException("A purchase recorded on the laptop is undone there.");
                        undoGiftUse(payment);
                    }
                    // Said by hand on the phone since the last sync, so it replaces what was chosen here before.
                    case "category" -> {
                        String category = a.get("label") instanceof String l ? l : "";
                        validCategory(category);
                        if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ?", card) > 0) setCategory(card, category, "");
                    }
                    case "paid" -> {
                        // Already gone or moved: the bank's payment has taken its place, or it arrived corrected.
                        if (GIFT_ACCOUNT.equals(a.get("label"))) {
                            if (db.number("SELECT COUNT(*) FROM spend_lines WHERE id = ? AND account IN (?, 'Cash')", payment, AWAITING) > 0) paidByGiftCard(payment);
                            else if (db.number("SELECT COUNT(*) FROM spend_lines WHERE id = ? AND account = ?", payment, GIFT_ACCOUNT) > 0)
                                db.run("INSERT OR REPLACE INTO gift_moved (transaction_id, account) VALUES (?, ?)", payment, GIFT_ACCOUNT);
                        } else if (db.number("SELECT COUNT(*) FROM spend_lines WHERE id = ? AND account = ?", payment, GIFT_ACCOUNT) > 0)
                            notByGiftCard(payment, "Cash".equals(a.get("label")));
                    }
                    default -> throw new IllegalArgumentException("Unknown change.");
                }
            } catch (IllegalArgumentException e) {
                failed.add("Gift card: " + e.getMessage());
            }
        }
        return failed;
    }

    /** Every payment as the phone gets it at a sync (points cards stay on the laptop). */
    public synchronized List<Map<String, Object>> linesForPhone() {
        return db.rows("SELECT id, date, account, description, pence, category, "
                        + "categorised_by = 'user' AS manual FROM spend_lines WHERE account <> ? ORDER BY date", POINTS_ACCOUNT)
                .stream().peek(r -> r.put("manual", ((Number) r.get("manual")).intValue() == 1)).toList();
    }

    /**
     * Undoes a purchase recorded from a card. A payment that came from a bill or the phone stays a
     * payment, at its full value, waiting to be linked again; one typed in here is removed.
     */
    public synchronized void undoGiftUse(String useId) throws IOException {
        change(() -> {
            Object value = db.value("SELECT SUM(value) FROM gift_uses WHERE transaction_id = ?", useId);
            if (!(value instanceof Long v)) throw new IllegalArgumentException("Unknown purchase.");
            db.run("DELETE FROM gift_uses WHERE transaction_id = ?", useId);
            if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ? AND import_id IS NOT NULL", useId) > 0) {
                db.run("UPDATE transactions SET pence = ? WHERE id = ?", -v, useId);
                db.run("INSERT OR IGNORE INTO gift_kept (transaction_id) VALUES (?)", useId);
            } else db.run("DELETE FROM transactions WHERE id = ?", useId);
            return null;
        });
    }

    // ---------------------------------------------------------------- waiting cards, reminders, items

    public synchronized void holdPending(List<Map<String, Object>> entries) throws IOException {
        extras.hold(entries);
    }

    public synchronized void dropPending(String key) throws IOException {
        change(() -> {
            extras.dropPending(key);
            return null;
        });
    }

    public synchronized void weeklyDone() throws IOException {
        change(() -> {
            extras.weeklyDone(LocalDate.now());
            return null;
        });
    }

    public synchronized List<Map<String, Object>> remindersOn(LocalDate day) {
        return extras.reminders(day);
    }

    /**
     * Payments from bills whose bank payment is not imported yet. They count as spending straight away
     * and are swapped for the bank's payment when its statement arrives (see resolveAwaiting).
     */
    public static final String AWAITING = "Awaiting statement";

    /** A bill as a payment of its own: in cash it is final; otherwise it waits for the statement. */
    public synchronized String addAwaiting(String date, String shop, long total, List<Receipts.Line> lines, boolean cash) throws IOException {
        return addBillPayment(date, shop, total, lines, cash ? "Cash" : AWAITING);
    }

    /**
     * A bill paid by gift card as a payment of its own, so it counts straight away at its full value.
     * Linking it to its card later ([linkGiftPayment]) takes it off the card's balance.
     */
    public synchronized String addGiftPayment(String date, String shop, long total, List<Receipts.Line> lines) throws IOException {
        return addBillPayment(date, shop, total, lines, GIFT_ACCOUNT);
    }

    private String addBillPayment(String date, String shop, long total, List<Receipts.Line> lines, String account) throws IOException {
        LocalDate.parse(date);
        if (total <= 0 || total > 100_000_000) throw new IllegalArgumentException("The bill's total could not be read.");
        return change(() -> {
            String id = hash("bill-payment|" + shop + "|" + date + "|" + total + "|" + lines.size());
            // Read again after its date or shop was corrected to this one: it is the same bill.
            if (db.value("SELECT s.id FROM (SELECT transaction_id FROM payment_dates UNION SELECT transaction_id FROM payment_shops) d "
                    + "JOIN spend_lines s ON s.id = d.transaction_id WHERE s.date = ? AND s.description = ? "
                    + "AND COALESCE((SELECT SUM(value) FROM gift_uses u WHERE u.transaction_id = s.id), -s.pence) = ?", date, mask(shop), total) instanceof String here) return here;
            long importId = newImport("bill", null, "bill");
            finishImport(importId, insert(id, date, -total, mask(shop), account(account),
                    categoryId(Categories.OTHER), importId, "prediction"));
            if (!lines.isEmpty() && db.number("SELECT COUNT(*) FROM receipts WHERE transaction_id = ?", id) == 0)
                extras.setItems(id, lines, false, true);
            refresh();
            return id;
        });
    }

    /**
     * Swaps a waiting bill's payment for the bank's: same amount, paid from a day before to four days
     * after, the shop's name in the bank's wording, and only one such payment. The bill's items and a
     * category you chose move across; the waiting payment goes, so nothing is counted twice.
     */
    private void resolveAwaiting() {
        for (var p : db.rows("SELECT t.id, t.date, t.pence, t.description, t.categorised_by, t.category_id FROM transactions t "
                + "JOIN accounts a ON a.id = t.account_id WHERE a.name = ?", AWAITING)) {
            String word = shopWord((String) p.get("description"));
            List<Map<String, Object>> found = db.rows("SELECT t.id, t.categorised_by, "
                    + "abs(julianday(t.date) - julianday(?)) AS gap, "
                    + "EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = t.id) AS listed "
                    + "FROM transactions t JOIN accounts a ON a.id = t.account_id "
                    + "WHERE a.name NOT IN (?, ?, ?, 'Cash') AND t.pence = ? "
                    + "AND julianday(t.date) - julianday(?) BETWEEN -1 AND 4 AND instr(" + shopText("t.description") + ", ?) > 0 "
                    + "ORDER BY listed, gap", p.get("date"), AWAITING, GIFT_ACCOUNT, POINTS_ACCOUNT, p.get("pence"), p.get("date"), word);
            if (found.isEmpty()) found = bySum(p, word);
            if (found.isEmpty()) continue;
            var best = found.getFirst();
            if (found.size() > 1 && found.get(1).get("gap").equals(best.get("gap")) && found.get(1).get("listed").equals(best.get("listed")))
                continue; // two payments fit equally: left waiting rather than guessed
            String real = (String) best.get("id");
            if ((Long) best.get("listed") == 0) {
                List<Receipts.Line> lines = billOf((String) p.get("id"));
                if (!lines.isEmpty()) extras.setItems(real, lines, false, true);
                putOrder(real, List.of((String) p.get("date")), 1);
            }
            keepPart((String) p.get("id"), real);
            if ("user".equals(p.get("categorised_by")) && !"user".equals(best.get("categorised_by")))
                db.run("UPDATE transactions SET category_id = ?, categorised_by = 'user' WHERE id = ?", p.get("category_id"), real);
            dropWaiting((String) p.get("id"), real);
        }
        joinWaiting();
        coverByGift();
    }

    /** A waiting bill whose total was misread: its items add up to what the bank took from that shop in those days. */
    private List<Map<String, Object>> bySum(Map<String, Object> waiting, String word) {
        long sum = billOf((String) waiting.get("id")).stream().mapToLong(Receipts.Line::pence).sum();
        if (sum <= 0 || sum == -(Long) waiting.get("pence") || db.number("SELECT COUNT(*) FROM bill_orders WHERE transaction_id = ? AND part <> ''", waiting.get("id")) > 0)
            return List.of();
        return db.rows("SELECT t.id, t.categorised_by, abs(julianday(t.date) - julianday(?)) AS gap, 0 AS listed "
                + "FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE a.name NOT IN (?, ?, ?, 'Cash') AND t.pence = ? "
                + "AND julianday(t.date) - julianday(?) BETWEEN -1 AND 4 AND instr(" + shopText("t.description") + ", ?) > 0 "
                + "AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = t.id) ORDER BY gap",
                waiting.get("date"), AWAITING, GIFT_ACCOUNT, POINTS_ACCOUNT, -sum, waiting.get("date"), word);
    }

    /**
     * A waiting bill whose gift card line could not be read: its shop took one smaller payment in those days, a whole
     * number of pounds short, and the statements that would show the full amount are in. The payment takes the bill,
     * and the rest is what gift cards paid. Left waiting where any other bill or payment could be meant.
     */
    private void coverByGift() {
        if (giftRead) return;
        var waiting = db.rows("SELECT t.id, t.date, t.pence, t.description, t.categorised_by, t.category_id FROM transactions t "
                + "JOIN accounts a ON a.id = t.account_id WHERE a.name = ? AND t.id NOT IN (SELECT transaction_id FROM bill_orders WHERE part <> '')", AWAITING);
        for (var b : waiting) {
            String word = shopWord((String) b.get("description")), day = (String) b.get("date");
            LocalDate date = LocalDate.parse(day);
            if (waiting.stream().anyMatch(o -> o != b && shopWord((String) o.get("description")).equals(word)
                    && Math.abs(ChronoUnit.DAYS.between(date, LocalDate.parse((String) o.get("date")))) <= 5)) continue;
            var paid = db.rows("SELECT t.id, t.pence, t.account_id, t.categorised_by, EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = t.id) AS listed "
                    + "FROM transactions t JOIN accounts a ON a.id = t.account_id WHERE a.name NOT IN (?, ?, ?) AND t.pence < 0 "
                    + "AND t.date BETWEEN ? AND ? AND instr(" + shopText("t.description") + ", ?) > 0", AWAITING, GIFT_ACCOUNT, POINTS_ACCOUNT,
                    date.minusDays(1).toString(), date.plusDays(4).toString(), word);
            if (paid.size() != 1) continue;
            var p = paid.getFirst();
            long gift = (Long) p.get("pence") - (Long) b.get("pence");
            if ((Long) p.get("listed") == 1 || gift <= 0 || gift % 100 != 0
                    || db.number("SELECT COUNT(*) FROM transactions WHERE account_id = ? AND date >= ?", p.get("account_id"), date.plusDays(4).toString()) == 0) continue;
            String real = (String) p.get("id"), waited = (String) b.get("id"), shop = (String) b.get("description");
            var lines = billOf(waited);
            if (!lines.isEmpty()) extras.setItems(real, lines, false, true);
            putOrder(real, List.of(day), 1);
            if ("user".equals(b.get("categorised_by")) && !"user".equals(p.get("categorised_by")))
                db.run("UPDATE transactions SET category_id = ?, categorised_by = 'user' WHERE id = ?", b.get("category_id"), real);
            String part = hash("bill-payment|" + shop + "|" + day + "|" + gift + "|0");
            if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ?", part) == 0) {
                long importId = newImport("bill", null, "bill");
                finishImport(importId, insert(part, day, -gift, shop, account(GIFT_ACCOUNT), categoryId(Categories.OTHER), importId, "prediction"));
            }
            var row = db.rows("SELECT dates, bills FROM bill_orders WHERE transaction_id = ?", real).stream().findFirst().orElse(null);
            putOrder(real, row == null ? "" : (String) row.get("dates"), 1, part, now());
            dropWaiting(waited, real);
            covered.put(waited, gift);
        }
    }

    /** Set while a bill is added whose gift card part was read, so that it is not worked out as well. */
    private boolean giftRead;

    /** As [addAwaiting]; [gift]: its gift card part as read, which is added next and noted here already. */
    public synchronized String addAwaiting(String date, String shop, long total, List<Receipts.Line> lines, boolean cash, long gift) throws IOException {
        giftRead = gift > 0;
        try {
            String id = addAwaiting(date, shop, total, lines, cash);
            if (gift > 0) putPart(swappedId(id), hash("bill-payment|" + shop + "|" + date + "|" + gift + "|0"));
            return id;
        } finally {
            giftRead = false;
        }
    }

    /** What gift cards were found to have paid of a bill just swapped for the bank's payment, by its waiting id. */
    private final Map<String, Long> covered = new HashMap<>();

    public synchronized long coveredByGift(String waiting) {
        return covered.getOrDefault(waiting, 0L);
    }

    private List<Receipts.Line> billOf(String payment) {
        List<Receipts.Line> lines = new ArrayList<>();
        for (var i : db.rows("SELECT pr.name, i.quantity, i.pence, i.saved FROM receipt_items i JOIN receipts r ON r.id = i.receipt_id "
                + "JOIN products pr ON pr.id = i.product_id WHERE r.transaction_id = ? ORDER BY i.rowid", payment))
            lines.add(new Receipts.Line(LocalDate.now(), "", (String) i.get("name"), (int) (long) (Long) i.get("quantity"),
                    (Long) i.get("pence"), "", (Long) i.get("saved")));
        return lines;
    }

    /** The gift card part of a waiting bill stays with the payment it is swapped for. */
    private void keepPart(String waiting, String real) {
        if (!(db.value("SELECT part FROM bill_orders WHERE transaction_id = ? AND part <> ''", waiting) instanceof String part)) return;
        var row = db.rows("SELECT dates, bills, part FROM bill_orders WHERE transaction_id = ?", real).stream().findFirst().orElse(null);
        if (row == null || "".equals(row.get("part")))
            putOrder(real, row == null ? "" : (String) row.get("dates"), row == null ? 1 : (Long) row.get("bills"), part, now());
    }

    private void dropWaiting(String id, String real) {
        trips.moved(id, real);
        for (String side : List.of("refund_id", "payment_id"))
            db.run("UPDATE OR IGNORE refund_choices SET " + side + " = ? WHERE " + side + " = ?", real, id);
        db.run("DELETE FROM payment_dates WHERE transaction_id = ?", id);
        db.run("DELETE FROM payment_shops WHERE transaction_id = ?", id);
        db.run("DELETE FROM bill_orders WHERE transaction_id = ?", id);
        db.run("DELETE FROM receipts WHERE transaction_id = ?", id);
        db.run("DELETE FROM transactions WHERE id = ?", id);
        swapped.put(id, real);
    }

    /** Waiting bills swapped for a bank payment since the program started, for telling you which. */
    private final Map<String, String> swapped = new HashMap<>();

    /** The payment a waiting bill has just been swapped for, or the waiting one itself. */
    public synchronized String swappedId(String waiting) {
        return swapped.getOrDefault(waiting, waiting);
    }

    /** "HSBC debit payment on 2026-08-11", if this waiting bill has just been swapped for it. */
    public synchronized Optional<String> swappedFor(String waiting) {
        return db.rows("SELECT account, date FROM spend_lines WHERE id = ?", swapped.getOrDefault(waiting, "")).stream().findFirst()
                .map(r -> r.get("account") + " payment on " + r.get("date"));
    }

    /**
     * Several waiting bills the shop charged as one: they add up exactly to one of its bank payments that has no
     * items, each paid from a day before to four days after. Only where nothing else fits any of them. One sent
     * again by the phone after it was joined is dropped.
     */
    private void joinWaiting() {
        Map<String, List<Map<String, Object>>> shops = new LinkedHashMap<>();
        for (var p : db.rows("SELECT t.id, t.date, t.pence, t.description, t.categorised_by, t.category_id FROM transactions t "
                + "JOIN accounts a ON a.id = t.account_id WHERE a.name = ? ORDER BY t.date, t.id", AWAITING)) {
            String word = shopWord((String) p.get("description"));
            var in = joinedWith(word, (String) p.get("date"), billOf((String) p.get("id")));
            if (in.isPresent()) dropWaiting((String) p.get("id"), in.get());
            else shops.computeIfAbsent(word, k -> new ArrayList<>()).add(p);
        }
        for (var shop : shops.entrySet()) {
            if (shop.getValue().size() < 2) continue;
            List<Map.Entry<Map<String, Object>, List<Map<String, Object>>>> fits = new ArrayList<>();
            for (var pay : db.rows("SELECT t.id, t.date, t.pence, t.categorised_by FROM transactions t JOIN accounts a ON a.id = t.account_id "
                    + "WHERE a.name NOT IN (?, ?, ?, 'Cash') AND t.pence < 0 AND instr(" + shopText("t.description") + ", ?) > 0 "
                    + "AND NOT EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = t.id)",
                    AWAITING, GIFT_ACCOUNT, POINTS_ACCOUNT, shop.getKey())) {
                LocalDate day = LocalDate.parse((String) pay.get("date"));
                var near = shop.getValue().stream().filter(b -> {
                    long gap = ChronoUnit.DAYS.between(LocalDate.parse((String) b.get("date")), day);
                    return gap >= -1 && gap <= 4;
                }).toList();
                if (near.size() > 12) continue; // too many ways to add up: left waiting
                for (int mask = 3; mask < 1 << near.size(); mask++) {
                    if (Integer.bitCount(mask) < 2) continue;
                    List<Map<String, Object>> some = new ArrayList<>();
                    long sum = 0;
                    for (int i = 0; i < near.size(); i++)
                        if ((mask >> i & 1) == 1) {
                            some.add(near.get(i));
                            sum += (Long) near.get(i).get("pence");
                        }
                    if (sum == (Long) pay.get("pence")) fits.add(Map.entry(pay, some));
                }
            }
            for (var fit : fits) {
                if (fits.stream().anyMatch(o -> o != fit && (o.getKey() == fit.getKey()
                        || o.getValue().stream().anyMatch(fit.getValue()::contains)))) continue;
                String real = (String) fit.getKey().get("id");
                List<Receipts.Line> lines = new ArrayList<>();
                for (var b : fit.getValue()) lines.addAll(billOf((String) b.get("id")));
                if (!lines.isEmpty()) extras.setItems(real, lines, false, true);
                putOrder(real, fit.getValue().stream().map(b -> (String) b.get("date")).toList(), fit.getValue().size());
                var chosen = fit.getValue().stream().filter(b -> "user".equals(b.get("categorised_by"))).map(b -> b.get("category_id")).distinct().toList();
                if (chosen.size() == 1 && !"user".equals(fit.getKey().get("categorised_by")))
                    db.run("UPDATE transactions SET category_id = ?, categorised_by = 'user' WHERE id = ?", chosen.getFirst(), real);
                for (var b : fit.getValue()) {
                    keepPart((String) b.get("id"), real);
                    dropWaiting((String) b.get("id"), real);
                }
            }
        }
    }

    /** The payment for several bills, or a bill part paid by gift card, that this one is already part of. */
    public synchronized Optional<String> joinedWith(String word, String date, List<Receipts.Line> lines) {
        if (lines.isEmpty()) return Optional.empty();
        for (var p : db.rows("SELECT t.id FROM bill_orders o JOIN transactions t ON t.id = o.transaction_id "
                + "WHERE t.account_id NOT IN (SELECT id FROM accounts WHERE name = ?) AND (o.bills > 1 OR o.part <> '') AND (instr(o.dates, ?) > 0 OR o.dates = '' AND t.date = ?) AND instr("
                + shopText("t.description") + ", ?) > 0", AWAITING, date, date, word)) {
            List<String> there = new ArrayList<>(billOf((String) p.get("id")).stream().map(l -> l.pence() + "|" + l.name().toLowerCase(Locale.UK)).toList());
            if (lines.stream().allMatch(l -> there.remove(l.pence() + "|" + mask(l.name()).toLowerCase(Locale.UK)))) return Optional.of((String) p.get("id"));
        }
        return Optional.empty();
    }

    // ---------------------------------------------------------------- when the bills on a payment were ordered

    private static final Pattern ORDER_DATES = Pattern.compile("(20\\d\\d-\\d\\d-\\d\\d(,20\\d\\d-\\d\\d-\\d\\d){0,30})?");

    /** One bill ordered on the bank's own date needs no note of it. */
    private void putOrder(String payment, List<String> dates, int bills) {
        String all = String.join(",", new TreeSet<>(dates));
        Object part = db.value("SELECT part FROM bill_orders WHERE transaction_id = ?", payment);
        if (bills == 1 && all.equals(db.value("SELECT date FROM transactions WHERE id = ?", payment))) {
            if (part == null) return;
            all = "";
        }
        putOrder(payment, all, bills, part == null ? "" : (String) part, now());
    }

    private void putOrder(String payment, String dates, long bills, String part, String changed) {
        db.run("INSERT INTO bill_orders (transaction_id, dates, bills, part, changed) VALUES (?, ?, ?, ?, ?) ON CONFLICT (transaction_id) DO UPDATE SET "
                + "dates = excluded.dates, bills = excluded.bills, part = excluded.part, changed = excluded.changed WHERE excluded.changed >= bill_orders.changed",
                payment, dates, bills, part, changed);
    }

    public synchronized List<Map<String, Object>> ordersForPhone() {
        return db.rows("SELECT transaction_id, dates, bills, part, changed FROM bill_orders");
    }

    /** Takes the phone's; the newer change to each payment wins. */
    public synchronized void mergeOrders(List<?> list) throws IOException {
        if (list.size() > 20_000) throw new IllegalArgumentException("Too much to sync at once.");
        change(() -> {
            for (Object o : list)
                if (o instanceof Map<?, ?> m && m.get("transaction_id") instanceof String id && SYNC_ID.matcher(id).matches()
                        && m.get("dates") instanceof String dates && ORDER_DATES.matcher(dates).matches()
                        && m.get("bills") instanceof Long bills && bills >= 1 && bills <= 99
                        && m.get("changed") instanceof String changed && changed.matches("20\\d\\d-[0-9T:.Z-]{6,30}"))
                    putOrder(id, dates, bills, m.get("part") instanceof String p && SYNC_ID.matcher(p).matches() ? p : "", changed);
            return null;
        });
    }

    private static final String ORDERED = "FROM bill_orders o JOIN spend_lines s ON s.id = o.transaction_id "
            + "WHERE o.dates <> '' AND EXISTS (SELECT 1 FROM receipts r WHERE r.transaction_id = s.id)";

    /** Payment id to the days its bills were ordered. */
    private Map<String, Object> orders() {
        Map<String, Object> out = new LinkedHashMap<>();
        for (var r : db.rows("SELECT s.id, o.dates " + ORDERED)) out.put((String) r.get("id"), List.of(((String) r.get("dates")).split(",")));
        return out;
    }

    /** Ordered in [month] but paid in another, so not among its payments. */
    private List<Map<String, Object>> orderedIn(String month) {
        return db.rows("SELECT s.id, s.date, s.month, s.description, s.pence, o.dates " + ORDERED
                + " AND instr(o.dates, ?) > 0 AND s.month <> ? ORDER BY s.date", month + "-", month);
    }

    public synchronized Map<String, Object> saveBill(Map<String, Object> bill) throws IOException {
        return new BillMatch(this, db).save(bill, purchases);
    }

    /** [ordered]: the bill's own date, or "" if it has none. */
    public synchronized void attachBill(String id, List<Receipts.Line> lines, String ordered) throws IOException {
        change(() -> {
            extras.setItems(id, lines, false, true);
            if (!ordered.isEmpty()) putOrder(id, List.of(ordered), 1);
            return null;
        });
    }

    /** A waiting bill whose payment you chose. A part paid by gift card becomes a payment of its own. */
    public synchronized void attachWaiting(String bill, String payment, List<Receipts.Line> lines) throws IOException {
        var waiting = purchases.unmatched().stream().filter(b -> bill.equals(b.get("id"))).findFirst().orElse(Map.of());
        var chosen = db.rows("SELECT date, description, pence, account FROM spend_lines WHERE id = ?", payment);
        long gift = BillMatch.gift(waiting);
        // The payment you chose covers the whole bill after all, or is the gift card's own.
        if (gift > 0 && !chosen.isEmpty() && (-(Long) chosen.getFirst().get("pence") >= (Long) waiting.get("total")
                || GIFT_ACCOUNT.equals(chosen.getFirst().get("account")))) gift = 0;
        String ordered = (String) waiting.getOrDefault("date", "");
        if (gift > 0) attachBill(payment, lines, ordered);
        else {
            setItems(payment, lines, false);
            if (!ordered.isEmpty()) attachBill(payment, lines, ordered);
        }
        if (gift > 0) {
            String shop = (String) waiting.get("shop"), date = (String) waiting.get("date");
            new BillMatch(this, db).giftPart(date.isEmpty() ? (String) chosen.getFirst().get("date") : date,
                    shop.isBlank() ? (String) chosen.getFirst().get("description") : shop, gift, payment);
        }
        dropBill(bill);
    }

    /** Notes the money off against items already saved, only where every price is the same. */
    public synchronized boolean addSavings(String receipt, List<Receipts.Line> lines) throws IOException {
        List<Map<String, Object>> items = db.rows(
                "SELECT id, pence FROM receipt_items WHERE receipt_id = ? ORDER BY rowid", receipt);
        for (int i = 0; i < lines.size(); i++)
            if (items.size() != lines.size() || (Long) items.get(i).get("pence") != lines.get(i).pence()) return false;
        change(() -> {
            for (int i = 0; i < lines.size(); i++)
                db.run("UPDATE receipt_items SET saved = ? WHERE id = ?", lines.get(i).saved(), items.get(i).get("id"));
            return null;
        });
        return true;
    }

    /** Once: removes "items" that earlier readings made out of a phone's status bar. */
    private void removePhoneBarItems() throws IOException {
        if (db.number("SELECT COUNT(*) FROM done_once WHERE name = 'phone-bar'") > 0) return;
        List<Object> junk = db.rows("SELECT i.id, p.name FROM receipt_items i JOIN products p ON p.id = i.product_id "
                        + "WHERE i.receipt_id LIKE 'manual|%' OR i.receipt_id LIKE 'bill|%'").stream()
                .filter(r -> Bill.PHONE_BAR.matcher((String) r.get("name")).find())
                .map(r -> r.get("id")).toList();
        if (!junk.isEmpty()) db.backup(".before-bill-cleanup.bak");
        db.transaction(() -> {
            for (Object id : junk) db.run("DELETE FROM receipt_items WHERE id = ?", id);
            for (var r : db.rows("SELECT key, name FROM product_checks"))
                if (Bill.PHONE_BAR.matcher((String) r.get("name")).find())
                    db.run("DELETE FROM product_checks WHERE key = ?", r.get("key"));
            db.run("INSERT INTO done_once (name) VALUES ('phone-bar')");
            return null;
        });
    }

    /** Tries waiting bills again: after a statement arrives, and when the app starts. */
    public synchronized void retryBills() throws IOException {
        removePhoneBarItems();
        if (purchases.unmatched().isEmpty()) return;
        db.backup(".before-bill-match.bak");
        for (var bill : purchases.unmatched()) saveBill(bill);
    }

    public synchronized void dropBill(String id) throws IOException {
        change(() -> {
            purchases.drop(id);
            return null;
        });
    }

    public synchronized Map<String, Object> bought(LocalDate from, LocalDate to, Set<String> shops, String text) {
        return bought(from, to, shops, text, "");
    }

    /** As above, of one food type (see FoodTypes) or "other"; empty for every type. */
    public synchronized Map<String, Object> bought(LocalDate from, LocalDate to, Set<String> shops, String text, String type) {
        return purchases.bought(from, to, shops, text, type);
    }

    /** Bill lines for the personal agent, newest first; see Purchases.billLines. */
    public synchronized Map<String, Object> billLines(LocalDate from, LocalDate to, List<String> shops, List<String> items, int limit) {
        return billLines(from, to, shops, items, List.of(), limit);
    }

    public synchronized Map<String, Object> billLines(LocalDate from, LocalDate to, List<String> shops, List<String> items,
            List<String> types, int limit) {
        return purchases.billLines(from, to, shops, items, types, limit);
    }

    /** The owner's food types for a product; null goes back to those its name suggests. */
    public synchronized void setFoodTypes(String product, List<String> types) throws IOException {
        change(() -> {
            purchases.setTypes(product, types);
            return null;
        });
    }

    public synchronized Map<String, Object> product(String name, int year) {
        return purchases.product(name, year);
    }

    public synchronized void renameProduct(String from, String to) throws IOException {
        change(() -> {
            purchases.confirm(from, to);
            return null;
        });
    }

    public synchronized String nextProductToCheck() {
        return purchases.nextToCheck();
    }

    /** The lookup itself happens outside this lock, so the app never waits on the internet. */
    public synchronized void productChecked(String name, List<String> suggestions) throws IOException {
        change(() -> {
            purchases.checked(name, suggestions);
            return null;
        });
    }

    public synchronized void undoAutoName(String name) throws IOException {
        change(() -> {
            purchases.undoAuto(name);
            return null;
        });
    }

    public synchronized List<Map<String, Object>> paymentsFor(String date, long total) {
        return extras.paymentsFor(date, total);
    }

    public synchronized void setItems(String id, List<Receipts.Line> lines, boolean unknown) throws IOException {
        change(() -> {
            extras.setItems(id, lines, unknown);
            return null;
        });
    }

    // ---------------------------------------------------------------- rules and transfers

    /** Applies rules to everything not set by hand, then matches transfers. Only changes are written. */
    private void refresh() {
        dropGiftRules();
        resolveAwaiting();
        Map<String, String> rules = new TreeMap<>();
        for (var r : db.rows("SELECT r.keyword, c.name FROM category_rules r JOIN categories c ON c.id = r.category_id"))
            rules.put((String) r.get("keyword"), (String) r.get("name"));

        List<Txn> all = new ArrayList<>();
        Map<String, String> stored = new HashMap<>(), byRule = new HashMap<>();
        for (var r : db.rows("SELECT id, date, account, description, pence, category, categorised_by FROM spend_lines")) {
            Txn t = new Txn();
            t.id = (String) r.get("id");
            t.date = (String) r.get("date");
            t.account = (String) r.get("account");
            t.description = (String) r.get("description");
            t.pence = (Long) r.get("pence");
            t.category = (String) r.get("category");
            t.manual = "user".equals(r.get("categorised_by"));
            stored.put(t.id, t.category + "|" + r.get("categorised_by"));
            if (!t.manual) {
                t.category = Categories.categorise(country, t.description, t.pence, rules);
                String d = t.description.toLowerCase(Locale.UK);
                byRule.put(t.id, rules.keySet().stream().anyMatch(d::contains) ? "rule" : "prediction");
            }
            all.add(t);
        }
        Transfers.match(all);

        db.run("DELETE FROM transfers");
        for (Txn t : all) {
            String by = t.manual ? "user" : t.pairedWith != null ? "transfer" : byRule.get(t.id);
            if (!stored.get(t.id).equals(t.category + "|" + by))
                db.run("UPDATE transactions SET category_id = ?, categorised_by = ? WHERE id = ?",
                        categoryId(t.category), by, t.id);
            if (t.pence < 0 && t.pairedWith != null)
                db.run("INSERT INTO transfers (out_id, in_id) VALUES (?, ?)", t.id, t.pairedWith);
        }
        linkExact();
        alignParts();
    }

    // ---------------------------------------------------------------- reading

    public synchronized Map<String, Object> summary(String month) {
        List<String> months = db.rows("SELECT substr(date, 1, 7) AS m FROM transactions UNION "
                        + "SELECT substr(date, 1, 7) FROM receipts ORDER BY m DESC").stream()
                .map(r -> (String) r.get("m")).toList();
        if (month == null || month.isEmpty())
            month = months.isEmpty() ? YearMonth.now().toString() : months.get(0);
        String previous = YearMonth.parse(month).minusMonths(1).toString();

        String total = "SELECT -SUM(counted) FROM spend_lines WHERE kind = 'spend' AND month = ?";
        return map("month", month, "months", months, "overview", overview(), "savings", savings(LocalDate.now()), "savingsPot", savingsPot(),
                "suspects", suspects(), "giftCards", giftCards(), "giftBack", cardBacks(), "giftUnlinked", unlinkedGiftPayments(), "giftParts", giftParts(),
                "orders", orders(), "orderedIn", orderedIn(month), "refunds", refunds(),
                // Refunds of another month's payments, or arriving in another month: why the month's flow and its totals differ.
                "refundTiming", db.number("SELECT SUM(pence - counted) FROM spend_lines WHERE month = ? AND account NOT IN (?, 'Cash')", month, GIFT_ACCOUNT),
                "pendingCards", extras.pending(), "unmatchedBills", purchases.unmatched(), "toConfirm", purchases.toConfirm(), "autoNamed", purchases.autoNamed(), "reminders", extras.reminders(LocalDate.now()),
                "groceries", extras.groceries(month),
                "balances", db.rows("SELECT name, kind, pence, updated FROM balances ORDER BY kind, pence DESC"),
                "goals", db.rows("SELECT name, target, saved, due FROM goals ORDER BY due IS NULL, due, name"),
                "incomeSources", db.rows("SELECT merchant AS name, "
                        + "SUM(CASE WHEN month = ? THEN counted ELSE 0 END) AS pence, "
                        + "SUM(CASE WHEN month = ? THEN counted ELSE 0 END) AS previous FROM spend_lines "
                        + "WHERE kind = 'income' AND counted <> 0 AND month IN (?, ?) GROUP BY merchant ORDER BY pence DESC, previous DESC "
                        + "LIMIT 8", month, previous, month, previous),
                "previousIncome", db.number("SELECT SUM(counted) FROM spend_lines WHERE kind = 'income' AND month = ?",
                        previous),
                "total", db.number(total, month), "previousTotal", db.number(total, previous),
                "income", db.number("SELECT SUM(counted) FROM spend_lines WHERE kind = 'income' AND month = ?", month),
                "saved", -db.number("SELECT SUM(pence) FROM spend_lines WHERE category = ? AND month = ?", SAVINGS, month),
                // Transfers whose other side is not here, such as repayments to a card with no statements.
                "unpairedTransfers", db.number("SELECT SUM(pence) FROM spend_lines WHERE category = ? AND month = ? AND account NOT IN (?, 'Cash')",
                        Categories.TRANSFER, month, GIFT_ACCOUNT),
                "worth", worth(), "accountNames", accountNames(),
                "broughtForward", broughtForward(month), "carriedForward", carriedForward(month),
                "giftCardsBought", -db.number("SELECT SUM(pence) FROM spend_lines WHERE category = ? AND month = ?", GIFT_CARDS, month),
                "categories", categoryTotals(month, previous),
                "budgetNotices", budgets.notices(YearMonth.now()), "budgetPlans", budgets.list(YearMonth.now()),
                "merchants", db.rows("SELECT merchant AS name, -SUM(counted) AS pence FROM spend_lines "
                        + "WHERE kind = 'spend' AND counted < 0 AND month = ? GROUP BY merchant "
                        + "ORDER BY pence DESC LIMIT 8", month),
                "recurring", recurring(), "regular", regular(LocalDate.now()), "unusual", unusual(), "taxYears", taxYears(), "items", bought(month),
                "transfers", db.rows("SELECT o.date, -o.pence AS pence, o.account AS \"from\", i.account AS \"to\", "
                        + "o.description AS \"out\", i.description AS \"in\" FROM transfers x "
                        + "JOIN spend_lines o ON o.id = x.out_id JOIN spend_lines i ON i.id = x.in_id "
                        + "WHERE o.month = ? ORDER BY o.date DESC", month),
                "allCategories", categories(),
                "spendCategories", db.rows("SELECT c.name, p.name AS parent FROM categories c "
                        + "LEFT JOIN categories p ON p.id = c.parent_id WHERE c.kind = 'spend' ORDER BY c.name"),
                "rules", db.rows("SELECT r.keyword, c.name AS category FROM category_rules r "
                        + "JOIN categories c ON c.id = r.category_id ORDER BY r.keyword"),
                "imports", db.rows("SELECT i.id, i.kind, i.file, i.imported_at AS at, i.row_count AS rows, "
                        + "a.name AS account FROM imports i LEFT JOIN accounts a ON a.id = i.account_id "
                        + "ORDER BY i.id DESC LIMIT 100"),
                "transactions", db.rows(VIEW + "WHERE s.month = ? ORDER BY s.date DESC, s.id", month).stream()
                        .map(Store::view).toList());
    }

    /** Every payment there is, as [summary] gives one month's, for searching. */
    public synchronized Map<String, Object> payments() {
        return map("transactions", db.rows(VIEW + "ORDER BY s.date DESC, s.id").stream().map(Store::view).toList(),
                "giftParts", giftParts(), "orders", orders(), "refunds", refunds());
    }

    // ---------------------------------------------------------------- refunds

    /** Every payment that can be, or be given back by, a refund. */
    private List<Refunds.Pay> refundable() {
        Set<Object> friends = new HashSet<>();
        for (var r : db.rows("SELECT transaction_id AS id FROM gift_returns WHERE card_id <> ''")) friends.add(r.get("id"));
        return db.rows("SELECT id, date, pence, account, description FROM spend_lines WHERE kind IN ('income', 'spend') AND account <> ?", POINTS_ACCOUNT)
                .stream().map(r -> new Refunds.Pay((String) r.get("id"), LocalDate.parse((String) r.get("date")), (Long) r.get("pence"),
                        (String) r.get("account"), (String) r.get("description"), !friends.contains(r.get("id")))).toList();
    }

    private Map<String, String> refundChoices() {
        Map<String, String> said = new HashMap<>();
        for (var r : db.rows("SELECT refund_id, payment_id FROM refund_choices")) said.put((String) r.get("refund_id"), (String) r.get("payment_id"));
        return said;
    }

    /** Works out again what was given back of each payment. Only a change is written. */
    private void matchRefunds() {
        Map<String, Refunds.Link> now = Refunds.links(refundable(), refundChoices()), before = refundLinks();
        if (now.equals(before)) return;
        db.run("DELETE FROM refunds");
        now.forEach((id, l) -> db.run("INSERT INTO refunds (refund_id, payment_id, pence) VALUES (?, ?, ?)", id, l.payment(), l.pence()));
    }

    private Map<String, Refunds.Link> refundLinks() {
        Map<String, Refunds.Link> out = new HashMap<>();
        for (var r : db.rows("SELECT refund_id, payment_id, pence FROM refunds"))
            out.put((String) r.get("refund_id"), new Refunds.Link((String) r.get("payment_id"), (Long) r.get("pence")));
        return out;
    }

    /**
     * Says that the money received as [refund] gave back [payment], whatever its name or amount, or when that is
     * empty, that it is not a refund.
     */
    public synchronized void setRefund(String refund, String payment) throws IOException {
        change(() -> {
            Map<String, Refunds.Pay> all = new HashMap<>();
            for (var p : refundable()) all.put(p.id(), p);
            Refunds.Pay in = all.get(refund), paid = all.get(payment);
            if (in == null || in.pence() <= 0) throw new IllegalArgumentException("Choose money you received.");
            if (!payment.isEmpty()) {
                if (paid == null || paid.pence() >= 0) throw new IllegalArgumentException("Choose a payment you made.");
                if (paid.date().isAfter(in.date())) throw new IllegalArgumentException("That was received before the payment was made.");
                if (!in.auto()) throw new IllegalArgumentException("That money is matched to a gift card. Undo that first.");
                long back = refundLinks().entrySet().stream().filter(e -> !e.getKey().equals(refund) && refundChoices().getOrDefault(e.getKey(), "").equals(payment)
                        && e.getValue().payment().equals(payment)).mapToLong(e -> e.getValue().pence()).sum();
                if (back >= -paid.pence()) throw new IllegalArgumentException("All of that payment was given back already.");
            }
            putRefund(refund, payment, now());
            return null;
        });
    }

    private void putRefund(String refund, String payment, String changed) {
        db.run("INSERT INTO refund_choices (refund_id, payment_id, changed) VALUES (?, ?, ?) ON CONFLICT (refund_id) DO UPDATE SET "
                + "payment_id = excluded.payment_id, changed = excluded.changed WHERE excluded.changed > refund_choices.changed", refund, payment, changed);
    }

    /** What could be the other half of a payment, for you to choose from. */
    public synchronized List<Map<String, Object>> refundOptions(String id) {
        List<Refunds.Pay> all = refundable();
        Refunds.Pay one = all.stream().filter(p -> p.id().equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Only spending and income can be a refund."));
        return Refunds.options(one, all.stream().filter(p -> p.pence() < 0 || p.auto()).toList(), refundLinks()).stream().limit(20)
                .map(p -> map("id", p.id(), "date", p.date().toString(), "description", p.description(), "account", p.account(), "pence", p.pence())).toList();
    }

    /** Both halves of every refund, for the dashboard to mark. "byYou": linked by hand. */
    private List<Map<String, Object>> refunds() {
        return db.rows("SELECT r.refund_id AS refund, r.payment_id AS payment, r.pence, i.date AS received, i.description AS \"from\", i.pence AS whole, "
                + "p.date AS paid, p.description AS \"for\", -p.pence AS cost, EXISTS (SELECT 1 FROM refund_choices c WHERE c.refund_id = r.refund_id "
                + "AND c.payment_id = r.payment_id) AS byYou FROM refunds r JOIN transactions i ON i.id = r.refund_id "
                + "JOIN transactions p ON p.id = r.payment_id ORDER BY i.date, r.refund_id");
    }

    /** Your choices for the phone. Day and amount tell which payment is meant where the two know it by another id. */
    public synchronized List<Map<String, Object>> refundsForPhone() {
        return db.rows("SELECT c.refund_id AS refund, c.payment_id AS payment, c.changed, "
                + "COALESCE((SELECT date || '|' || pence FROM transactions WHERE id = c.refund_id), '') AS refundIs, "
                + "COALESCE((SELECT date || '|' || pence FROM transactions WHERE id = c.payment_id), '') AS paymentIs FROM refund_choices c");
    }

    /** The phone's choices; the newer of the two wins. An odd one, or one about payments not here, is skipped. */
    public synchronized void mergeRefunds(Object sent) throws IOException {
        if (!(sent instanceof List<?> list) || list.isEmpty() || list.size() > 5000) return;
        change(() -> {
            for (Object o : list) {
                if (!(o instanceof Map<?, ?> m) || !(m.get("changed") instanceof String changed) || !changed.matches("20\\d\\d-[0-9T:.Z-]{6,30}")) continue;
                String refund = here(m.get("refund"), m.get("refundIs")), payment = "".equals(m.get("payment")) ? "" : here(m.get("payment"), m.get("paymentIs"));
                if (refund != null && payment != null) putRefund(refund, payment, changed);
            }
            return null;
        });
    }

    /** The payment with this id, or the only one of its day and amount ("2026-09-12|8000"); null when neither is here. */
    private String here(Object id, Object is) {
        if (!(id instanceof String s)) return null;
        if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ?", s) > 0) return s;
        if (!(is instanceof String t) || !t.matches("\\d{4}-\\d\\d-\\d\\d\\|-?\\d{1,11}")) return null;
        var same = db.rows("SELECT id FROM transactions WHERE date = ? AND pence = ?", t.substring(0, 10), Long.parseLong(t.substring(11)));
        return same.size() == 1 ? (String) same.getFirst().get("id") : null;
    }

    // ---------------------------------------------------------------- trips

    public synchronized Map<String, Object> trips() {
        return map("trips", trips.list(), "kinds", Trips.KINDS.entrySet().stream().map(k -> map("key", k.getKey(), "name", k.getValue())).toList());
    }

    public synchronized String saveTrip(String id, String name, String first, String last, long budget, String limits) throws IOException {
        return change(() -> trips.save(id, name, first, last, budget, limits));
    }

    public synchronized void removeTrip(String id) throws IOException {
        change(() -> { trips.remove(id); return null; });
    }

    /** Puts payments on a trip, leaves them out of every trip ("") or leaves them to the app (null). */
    public synchronized void setTripPayments(List<?> ids, String trip, String kind) throws IOException {
        change(() -> { trips.setPayments(ids, trip, kind); return null; });
    }

    public synchronized Map<String, Object> tripAnswer(String name, String kind) {
        return trips.answer(name, kind);
    }

    public synchronized void mergeTrips(Object sent) throws IOException {
        if (sent instanceof Map<?, ?> m) change(() -> { trips.merge(m); return null; });
    }

    public synchronized Map<String, Object> tripsForPhone() {
        return trips.forPhone();
    }

    static boolean syncId(String id) {
        return SYNC_ID.matcher(id).matches();
    }

    // ---------------------------------------------------------------- phone sync

    private static final java.util.regex.Pattern SYNC_ID = java.util.regex.Pattern.compile("[0-9a-f]{24}");

    /**
     * Two-way exchange with the phone app. The phone's payments, hand-set categories, rules and budgets
     * are merged in; then everything the phone should hold is returned. The same statement imported on
     * both gives the same ids, so nothing is counted twice. A category set by hand on both, differently,
     * keeps the laptop's. Only payments typed in on the phone can be deleted from it.
     */
    public synchronized Map<String, Object> syncWithPhone(List<?> transactions, Map<?, ?> rules, Map<?, ?> budgets,
                                                          List<?> deleted) throws IOException {
        return syncWithPhone(transactions, rules, budgets, deleted, List.of());
    }

    /**
     * Rules made or removed on the phone since its last sync, taken before the rest: a removed one goes here
     * too, and one made again there may come back.
     */
    public synchronized void mergeRuleChanges(List<?> changes) throws IOException {
        if (changes.size() > 2_000) throw new IllegalArgumentException("Too much to sync at once.");
        if (changes.isEmpty()) return;
        change(() -> {
            for (Object o : changes)
                if (o instanceof Map<?, ?> c && c.get("keyword") instanceof String keyword)
                    if (Boolean.TRUE.equals(c.get("removed"))) db.run("DELETE FROM category_rules WHERE keyword = ?", keyword);
                    else db.run("DELETE FROM removed_rules WHERE keyword = ?", keyword);
            return null;
        });
    }

    /** [items]: what was bought, per payment, read from bills on the phone. A payment with items here keeps them. */
    public synchronized Map<String, Object> syncWithPhone(List<?> transactions, Map<?, ?> rules, Map<?, ?> budgets,
                                                          List<?> deleted, List<?> items) throws IOException {
        return syncWithPhone(transactions, rules, budgets, deleted, items, List.of());
    }

    /**
     * [budgetList]: the phone's budgets with their months and when each was changed, removed ones
     * included; the one changed last wins. [oldBudgets] is how phones before 1.4 send them.
     */
    public synchronized Map<String, Object> syncWithPhone(List<?> transactions, Map<?, ?> rules, Map<?, ?> oldBudgets,
                                                          List<?> deleted, List<?> items, List<?> budgetList) throws IOException {
        return syncWithPhone(transactions, rules, oldBudgets, deleted, items, budgetList, List.of(), Map.of());
    }

    /**
     * [itemsEdited]: payments whose items were corrected (or removed) by hand on the phone since its last
     * sync. For those the phone's list replaces this laptop's, so a correction is not undone by the sync.
     * [categoryParents]: the phone's subcategories (name to parent). A subcategory made on the phone is
     * put under its parent here; for categories this laptop already had, its own grouping stays.
     */
    public synchronized Map<String, Object> syncWithPhone(List<?> transactions, Map<?, ?> rules, Map<?, ?> oldBudgets,
                                                          List<?> deleted, List<?> items, List<?> budgetList,
                                                          List<?> itemsEdited, Map<?, ?> categoryParents) throws IOException {
        if (budgetList.size() > 500 || itemsEdited.size() > 10_000 || categoryParents.size() > 500)
            throw new IllegalArgumentException("Too much to sync at once.");
        Set<String> knownCategories = new HashSet<>();
        for (var r : db.rows("SELECT name FROM categories")) knownCategories.add(((String) r.get("name")).toLowerCase(Locale.UK));
        Set<String> edited = new HashSet<>();
        for (Object o : itemsEdited) if (o instanceof String id && SYNC_ID.matcher(id).matches()) edited.add(id);
        if (items.size() > 20_000) throw new IllegalArgumentException("Too much to sync at once.");
        if (transactions.size() > 100_000 || rules.size() > 2_000 || oldBudgets.size() > 500 || deleted.size() > 10_000)
            throw new IllegalArgumentException("Too much to sync at once.");
        int[] counts = new int[5]; // added, recategorised, conflicts, removed, bills
        change(() -> {
            for (Object o : deleted)
                if (o instanceof String id && SYNC_ID.matcher(id).matches())
                    counts[3] += db.run("DELETE FROM transactions WHERE id = ? AND import_id IN "
                            + "(SELECT id FROM imports WHERE kind = 'phone')", id);
            // A gift card payment removed on the phone gives its card's value back.
            db.run("DELETE FROM gift_uses WHERE transaction_id NOT IN (SELECT id FROM transactions)");
            // Typed in on the phone ("phone": may be deleted from there) or read from a statement there.
            long typedImport = newImport("phone", null, "phone sync"), statementImport = newImport("phone-statement", null, "phone sync");
            int typed = 0;
            // The phone's statement rows for payments this laptop already read from another statement layout.
            List<String> keys = new ArrayList<>(), offered = new ArrayList<>();
            for (Object o : transactions)
                if (o instanceof Map<?, ?> t && t.get("id") instanceof String id && t.get("account") instanceof String account
                        && t.get("date") instanceof String date && t.get("pence") instanceof Long pence && !"manual".equals(t.get("source"))) {
                    keys.add(key(account, date, pence));
                    offered.add(id);
                }
            Set<String> repeats = repeats(bankRows(null), keys, offered), gone = new HashSet<>();
            for (var r : db.rows("SELECT transaction_id AS id FROM removed_payments")) gone.add((String) r.get("id"));
            for (Object o : transactions) {
                if (!(o instanceof Map<?, ?> t) || !(t.get("id") instanceof String id) || !SYNC_ID.matcher(id).matches()
                        || !(t.get("date") instanceof String date) || !(t.get("pence") instanceof Long pence)
                        || !(t.get("description") instanceof String description) || !(t.get("account") instanceof String account)
                        || !(t.get("category") instanceof String category))
                    throw new IllegalArgumentException("A payment from the phone could not be read.");
                if (gone.contains(id)) continue; // removed here
                LocalDate.parse(date);
                if (account.isBlank() || account.length() > 40 || description.length() > 300 || Math.abs(pence) > 100_000_000_00L)
                    throw new IllegalArgumentException("A payment from the phone could not be read.");
                boolean manual = Boolean.TRUE.equals(t.get("manual"));
                if (manual) validCategory(category);
                Map<String, Object> mine = db.rows("SELECT category, categorised_by FROM spend_lines WHERE id = ?", id)
                        .stream().findFirst().orElse(null);
                if (mine == null) {
                    boolean byHand = "manual".equals(t.get("source"));
                    if (!byHand && repeats.contains(id)) continue;
                    if (List.of(GIFT_ACCOUNT, AWAITING, "Cash").contains(account) && db.value("SELECT account FROM gift_moved WHERE transaction_id = ?", id)
                            instanceof String moved) account = moved;
                    int n = insert(id, date, pence, mask(description), account(account),
                            categoryId(manual ? category : Categories.OTHER), byHand ? typedImport : statementImport,
                            manual ? "user" : "prediction");
                    counts[0] += n;
                    if (byHand) typed += n;
                } else if (manual && !category.equals(mine.get("category"))) {
                    if ("user".equals(mine.get("categorised_by"))) counts[2]++; // set by hand here too: the laptop's stays
                    else {
                        db.run("UPDATE transactions SET category_id = ?, categorised_by = 'user' WHERE id = ?", categoryId(category), id);
                        counts[1]++;
                    }
                }
            }
            applyDates();
            applyShops();
            finishImport(typedImport, typed);
            finishImport(statementImport, counts[0] - typed);
            for (var e : rules.entrySet())
                if (e.getKey() instanceof String keyword && e.getValue() instanceof String category
                        && keyword.length() >= 3 && keyword.length() <= 40
                        && db.number("SELECT COUNT(*) FROM removed_rules WHERE keyword = ?", keyword.toLowerCase(Locale.UK)) == 0) {
                    validCategory(category);
                    db.run("INSERT OR IGNORE INTO category_rules (keyword, category_id) VALUES (?, ?)",
                            keyword.toLowerCase(Locale.UK), categoryId(category));
                }
            for (var e : oldBudgets.entrySet())
                if (e.getKey() instanceof String category && e.getValue() instanceof Long pence && pence > 0) {
                    validCategory(category);
                    budgets.mergeOld(categoryId(category), pence);
                }
            for (Object o : budgetList)
                if (o instanceof Map<?, ?> b && b.get("category") instanceof String category) {
                    validCategory(category);
                    budgets.merge(categoryId(category), b);
                }
            Map<String, List<Receipts.Line>> bills = new LinkedHashMap<>();
            for (Object o : items) {
                if (!(o instanceof Map<?, ?> i) || !(i.get("transaction_id") instanceof String id) || !(i.get("name") instanceof String name)
                        || !(i.get("quantity") instanceof Long quantity) || !(i.get("pence") instanceof Long pence)) continue;
                long saved = i.get("saved") instanceof Long s ? Math.max(0, s) : 0;
                bills.computeIfAbsent(id, k -> new ArrayList<>()).add(new Receipts.Line(LocalDate.now(), "", mask(name),
                        (int) Math.max(1, Math.min(999, quantity)), Math.max(0, pence), "", saved));
            }
            // Corrected on the phone: its list (or none, if it removed them) replaces whatever is here.
            for (String id : edited)
                if (db.number("SELECT COUNT(*) FROM transactions WHERE id = ?", id) > 0) {
                    if (bills.containsKey(id)) {
                        try {
                            extras.setItems(id, bills.get(id), false, true); // checked before anything is removed
                        } catch (IllegalArgumentException bad) {
                            continue; // an unreadable line: this laptop keeps what it has
                        }
                    }
                    db.run("DELETE FROM receipts WHERE transaction_id = ? AND id <> ?", id, "manual|" + id);
                    if (!bills.containsKey(id)) db.run("DELETE FROM receipts WHERE transaction_id = ?", id);
                    else counts[4]++;
                }
            for (var e : bills.entrySet())
                if (!edited.contains(e.getKey()) && db.number("SELECT COUNT(*) FROM transactions WHERE id = ?", e.getKey()) > 0
                        && db.number("SELECT COUNT(*) FROM receipts WHERE transaction_id = ?", e.getKey()) == 0) {
                    try {
                        extras.setItems(e.getKey(), e.getValue(), false, true);
                        counts[4]++;
                    } catch (IllegalArgumentException bad) {
                        // An unreadable line: that bill is left on the phone only.
                    }
                }
            // Subcategories made on the phone, one level deep and spending only, as on the dashboard.
            for (var e : categoryParents.entrySet()) {
                if (!(e.getKey() instanceof String child) || !(e.getValue() instanceof String parent)
                        || knownCategories.contains(child.trim().toLowerCase(Locale.UK))) continue;
                try {
                    long c = named(child), p = named(parent);
                    if (c != p && db.number("SELECT COUNT(*) FROM categories WHERE id IN (?, ?) AND kind <> 'spend'", c, p) == 0
                            && db.number("SELECT COUNT(*) FROM categories WHERE parent_id = ?", c) == 0
                            && db.number("SELECT COUNT(*) FROM categories WHERE id = ? AND parent_id IS NOT NULL", p) == 0)
                        db.run("UPDATE categories SET parent_id = ? WHERE id = ?", p, c);
                } catch (IllegalArgumentException bad) {
                    // a name that is not allowed: left as it is
                }
            }
            refresh();
            return null;
        });
        return map("added", counts[0], "recategorised", counts[1], "conflicts", counts[2], "removed", counts[3],
                "transactions", linesForPhone(),
                "rules", rulesForPhone(),
                "rulesRemoved", db.rows("SELECT keyword FROM removed_rules").stream().map(r -> r.get("keyword")).toList(),
                // Phones before 1.4 read "budgets": only the ones running this month.
                "budgets", db.rows("SELECT c.name AS category, b.pence FROM budgets b JOIN categories c ON c.id = b.category_id "
                        + "WHERE " + Budgets.activeIn("b"), YearMonth.now().toString(), YearMonth.now().toString()),
                "budgetList", budgets.all(),
                "bills", counts[4],
                "categoryParents", categoryParents(),
                "items", db.rows("SELECT r.transaction_id, p.name, i.quantity, i.pence, i.saved FROM receipts r "
                        + "JOIN receipt_items i ON i.receipt_id = r.id JOIN products p ON p.id = i.product_id "
                        + "WHERE r.transaction_id IS NOT NULL ORDER BY r.transaction_id, i.rowid"));
    }

    /** Every subcategory and the category it is under. */
    public synchronized Map<String, Object> categoryParents() {
        Map<String, Object> out = new TreeMap<>();
        for (var r : db.rows("SELECT c.name, p.name AS parent FROM categories c JOIN categories p ON p.id = c.parent_id"))
            out.put((String) r.get("name"), r.get("parent"));
        return out;
    }

    private static void validCategory(String name) {
        if (!name.matches("[\\p{L}\\p{N}][\\p{L}\\p{N} &'/-]{1,39}"))
            throw new IllegalArgumentException("A category from the phone has an odd name.");
    }

    /**
     * What was left over from every month before [month]: everything that reached the accounts less everything
     * that left them. A move between two of your accounts cancels out; a repayment to a card whose statement is
     * not here does not, as what it paid for is not counted either. A salary paid on the 28th is still there to spend
     * next month. It follows the bank's money, as on the phone: what a gift card or withdrawn cash later
     * pays for is spending, but that money left the bank when the card was bought or the cash taken out.
     * It starts from the first imported month, plus the opening balance of each account whose statements
     * print one, from that statement's month on (money already in the account when the records begin).
     */
    public synchronized long broughtForward(String month) {
        return inBank(month, month);
    }

    /** What is left at the end of [month], worked out as [broughtForward]. */
    public synchronized long carriedForward(String month) {
        return inBank(YearMonth.parse(month).plusMonths(1).toString(), month);
    }

    /**
     * What net worth counts without anything typed in: the money in the accounts imported (less what is owed on
     * cards) and the savings tracked. Savings, or bank accounts and cards, typed in take the place of the ones worked out.
     */
    private Map<String, Object> worth() {
        boolean typed = db.number("SELECT COUNT(*) FROM balances WHERE kind = 'asset' AND name LIKE '%saving%'") > 0;
        boolean banks = db.rows("SELECT name FROM balances").stream().map(r -> ((String) r.get("name")).toLowerCase(Locale.UK))
                .anyMatch(n -> n.matches(".*\\b(current account|bank|credit card)\\b.*") || accountNames().stream().anyMatch(a -> a.equalsIgnoreCase(n)));
        return map("accountsTyped", banks, "accounts", banks ? 0L : carriedForward(YearMonth.now().toString()), "savings", typed ? 0L : savingsPot().get("held"), "savingsTyped", typed);
    }

    /** The accounts with statements or files here, for lists to choose from. */
    public synchronized List<String> accountNames() {
        return statementRange().stream().map(r -> (String) r.get("account")).toList();
    }

    /** Takes away a payment that only a bill made, such as one read twice. A bank's own payment always stays. */
    public synchronized void removeBillPayment(String id) throws IOException {
        change(() -> {
            if (db.number("SELECT COUNT(*) FROM spend_lines WHERE id = ? AND account IN (?, 'Cash')", id, AWAITING) == 0)
                throw new IllegalArgumentException("Only a payment added from a bill can be removed. This one is on a statement.");
            // What a gift card paid of the same bill goes with it.
            Object part = db.value("SELECT part FROM bill_orders WHERE transaction_id = ? AND part <> ''", id);
            for (Object each : part == null ? List.of(id) : List.of(id, part)) {
                db.run("INSERT OR IGNORE INTO removed_payments (transaction_id) VALUES (?)", each);
                for (String t : List.of("gift_uses", "payment_dates", "payment_shops", "bill_orders", "trip_payments", "receipts"))
                    db.run("DELETE FROM " + t + " WHERE transaction_id = ?", each);
                db.run("DELETE FROM refund_choices WHERE refund_id = ? OR payment_id = ?", each, each);
                db.run("DELETE FROM transactions WHERE id = ?", each);
            }
            refresh();
            return null;
        });
    }

    private long inBank(String before, String openedBy) {
        return db.number("SELECT SUM(pence) FROM spend_lines WHERE month < ? AND account NOT IN (?, 'Cash')",
                before, GIFT_ACCOUNT)
                + db.number("SELECT SUM(pence) FROM openings WHERE substr(date, 1, 7) <= ? AND " + OPENING_COUNTS, openedBy);
    }

    /** Every bank line with its category, for the read-only personal agent tools. */
    public synchronized List<Map<String, Object>> allLines() {
        return db.rows("SELECT date, month, counted AS pence, pence AS bank, description, account, merchant, category, kind, parent "
                + "FROM spend_lines WHERE account NOT IN (?) ORDER BY date", POINTS_ACCOUNT);
    }

    public synchronized List<Map<String, Object>> categoryList() {
        return db.rows("SELECT c.name, c.kind, p.name AS parent FROM categories c "
                + "LEFT JOIN categories p ON p.id = c.parent_id ORDER BY c.name");
    }

    public synchronized List<Map<String, Object>> importedRange() {
        return statementRange();
    }

    /** First and last day of each account from statements and files: typed-in payments say nothing about that. */
    private List<Map<String, Object>> statementRange() {
        return db.rows("SELECT a.name AS account, MIN(t.date) AS first, MAX(t.date) AS last FROM transactions t "
                + "JOIN accounts a ON a.id = t.account_id LEFT JOIN imports i ON i.id = t.import_id "
                + "WHERE a.name NOT IN (?, ?, ?) AND (i.kind IS NULL OR i.kind NOT IN ('phone', 'bill')) GROUP BY a.name ORDER BY a.name",
                GIFT_ACCOUNT, POINTS_ACCOUNT, AWAITING);
    }

    /**
     * What is in savings now: every payment in the Savings category, put in less taken out, newest month
     * first with what was held at its end. It starts from what you said you already had, if you did.
     * The phone's Savings tab works it out the same way.
     */
    public synchronized Map<String, Object> savingsPot() {
        long in = 0, out = 0, start = db.number("SELECT COALESCE(SUM(pence), 0) FROM savings_start");
        List<Object> months = new ArrayList<>();
        for (var r : db.rows("SELECT month, SUM(CASE WHEN pence < 0 THEN -pence ELSE 0 END) AS putIn, "
                + "SUM(CASE WHEN pence > 0 THEN pence ELSE 0 END) AS takenOut FROM spend_lines WHERE category = ? "
                + "GROUP BY month ORDER BY month", SAVINGS)) {
            in += (Long) r.get("putIn");
            out += (Long) r.get("takenOut");
            r.put("held", start + in - out);
            months.add(0, r);
        }
        return map("held", start + in - out, "start", start, "putIn", in, "takenOut", out, "months", months);
    }

    /** Savings you already had before your first statement; 0 takes it away again. */
    public synchronized void setSavingsStart(long pence) throws IOException {
        putSavingsStart(pence, now());
    }

    private void putSavingsStart(long pence, String changed) throws IOException {
        if (pence < 0) throw new IllegalArgumentException("Enter an amount of zero or more.");
        if (pence > LARGEST) throw new IllegalArgumentException("That amount is too large.");
        change(() -> db.run("INSERT INTO savings_start (id, pence, changed) VALUES (1, ?, ?) ON CONFLICT (id) DO UPDATE SET "
                + "pence = excluded.pence, changed = excluded.changed WHERE excluded.changed > savings_start.changed", pence, changed));
    }

    /** The phone's starting amount, if it has one. An odd one is skipped. */
    public synchronized void mergeSavingsStart(Object sent) throws IOException {
        if (sent instanceof Map<?, ?> m && m.get("pence") instanceof Long p && p >= 0 && p <= LARGEST
                && m.get("changed") instanceof String changed && changed.matches("20\\d\\d-[0-9T:.Z-]{6,30}"))
            putSavingsStart(p, changed);
    }

    /** For the phone: the starting amount and when it changed, or null when never set. */
    public synchronized Map<String, Object> savingsStartForPhone() {
        var rows = db.rows("SELECT pence, changed FROM savings_start");
        return rows.isEmpty() ? null : rows.getFirst();
    }

    /**
     * Money left over: income less UK spending, money sent to India and gift card money not yet used.
     *
     * Counted only up to the last day every account in use is imported to. Otherwise a salary on an
     * account imported to 1 December would count while the card's December spending, not imported yet,
     * would not. An account with nothing in the 60 days before the newest import is taken as not in
     * use and does not hold the date back.
     */
    public synchronized Map<String, Object> savings(LocalDate today) {
        List<Map<String, Object>> accounts = statementRange();
        if (accounts.isEmpty()) return map("to", null, "income", 0L, "spent", 0L, "india", 0L, "onCards", 0L, "back", 0L, "discount", 0L,
                "total", 0L, "behind", List.of(), "ahead", 0L);
        LocalDate newest = accounts.stream().map(a -> LocalDate.parse((String) a.get("last")))
                .max(LocalDate::compareTo).orElse(today);
        List<Map<String, Object>> inUse = accounts.stream()
                .filter(a -> !LocalDate.parse((String) a.get("last")).isBefore(newest.minusDays(60))).toList();
        LocalDate to = inUse.stream().map(a -> LocalDate.parse((String) a.get("last")))
                .min(LocalDate::compareTo).orElse(newest);
        String end = to.toString();
        long income = db.number("SELECT SUM(counted) FROM spend_lines WHERE kind = 'income' AND date <= ?", end);
        long spent = -db.number("SELECT SUM(counted) FROM spend_lines WHERE kind = 'spend' AND date <= ?", end);
        long india = -db.number("SELECT SUM(pence) FROM spend_lines WHERE category = ? AND date <= ?", SENT_TO_INDIA, end);
        // Cards a friend had paid you back for by then: that part of the money received was yours to begin with.
        java.util.function.Predicate<Map<String, Object>> returned = c -> c.get("back") instanceof Map<?, ?> b && ((String) b.get("date")).compareTo(end) <= 0;
        long back = giftCards().stream().filter(returned).mapToLong(c -> (Long) c.get("paid")).sum();
        // Paid for cards bought by then, less the part of their price already counted as spending.
        long onCards = giftCards().stream().filter(c -> ((String) c.get("date")).compareTo(end) <= 0 && !returned.test(c))
                .mapToLong(c -> (Long) c.get("paid") - ((Long) c.get("used") - (Long) c.get("saved"))).sum();
        // Those purchases count as spending at their full value; what the cards were discounted by was never paid.
        long discount = giftCards().stream().flatMap(c -> ((List<?>) c.get("uses")).stream()).map(u -> (Map<?, ?>) u)
                .filter(u -> ((String) u.get("date")).compareTo(end) <= 0).mapToLong(u -> (Long) u.get("value") - (Long) u.get("cost")).sum();
        // Given back only after the cut-off: not yours again by then.
        long later = db.number("SELECT SUM(r.pence) FROM refunds r JOIN transactions i ON i.id = r.refund_id JOIN transactions p ON p.id = r.payment_id "
                + "WHERE i.date > ? AND p.date <= ?", end, end);
        // Income after the cut-off, shown so it is clear why the figure stops there.
        long ahead = db.number("SELECT SUM(counted) FROM spend_lines WHERE kind = 'income' AND date > ?", end);
        List<String> behind = inUse.stream().filter(a -> a.get("last").equals(end)).map(a -> (String) a.get("account")).toList();
        return map("to", end, "income", income, "spent", spent, "india", india, "onCards", onCards, "back", back, "discount", discount,
                "total", income - spent - india - onCards - back + discount - later, "behind", behind, "ahead", ahead);
    }

    /**
     * Every month with all accounts combined. An account's figure is null when nothing at all is
     * imported for it that month, which shows where statements are missing.
     */
    private List<Object> overview() {
        Map<String, Map<String, Object>> spend = new HashMap<>();
        for (var r : db.rows("SELECT month, account, SUM(CASE WHEN kind = 'spend' THEN -counted ELSE 0 END) AS pence "
                + "FROM spend_lines GROUP BY month, account"))
            spend.computeIfAbsent((String) r.get("month"), k -> new LinkedHashMap<>())
                    .put((String) r.get("account"), r.get("pence"));
        List<Object> out = new ArrayList<>();
        for (var r : db.rows("""
                SELECT month,
                  SUM(CASE WHEN kind = 'spend' THEN -counted ELSE 0 END) AS spent,
                  SUM(CASE WHEN kind = 'income' THEN counted ELSE 0 END) AS income,
                  SUM(CASE WHEN kind = 'transfer' AND category NOT IN ('Gift cards', 'Sent to India') AND pence < 0 THEN -pence ELSE 0 END) AS moved,
                  SUM(CASE WHEN category = 'Sent to India' THEN -pence ELSE 0 END) AS india,
                  SUM(CASE WHEN category = 'Gift cards' THEN -pence ELSE 0 END) AS gifts
                FROM spend_lines GROUP BY month ORDER BY month DESC""")) {
            r.put("accounts", spend.get((String) r.get("month")));
            out.add(r);
        }
        return out;
    }

    /**
     * Payments still counted as spending or income that may be your own money moving: the wording
     * suggests it, or another account has the opposite amount (50 pounds or more) within a week.
     */
    private List<Object> suspects() {
        Set<Object> mirrored = new HashSet<>();
        for (var r : db.rows("""
                SELECT a.id FROM transactions a JOIN transactions b
                  ON b.pence = -a.pence AND b.account_id <> a.account_id
                  AND abs(julianday(a.date) - julianday(b.date)) <= 7
                WHERE abs(a.pence) >= 5000"""))
            mirrored.add(r.get("id"));
        // Anything you have already decided, by hand or by one of your rules, is not asked about again.
        return db.rows(VIEW + "WHERE s.kind <> 'transfer' AND s.counted <> 0 AND s.categorised_by = 'prediction' "
                        + "ORDER BY abs(s.pence) DESC, s.date DESC").stream()
                .filter(r -> mirrored.contains(r.get("id"))
                        || Transfers.looksLikeTransfer((String) r.get("description"))
                        || (Long) r.get("pence") < 0 && REMITTANCE.matcher((String) r.get("description")).find())
                .limit(50)
                .map(r -> {
                    r.put("match", matchText((String) r.get("description")));
                    return (Object) view(r);
                })
                .toList();
    }

    /** Wording that often means money going abroad; listed for you to confirm, never assumed. */
    private static final Pattern REMITTANCE = Pattern.compile(
            "(?i)\\b(remit\\w*|(transfer)?wise|western union|taptap|money2india|aspora|vance|icici|xe|india)\\b");

    /** The wording before any number or bracket: narrower than the payee's first two words. */
    public static String matchText(String description) {
        String text = description.toLowerCase(Locale.UK).split("[0-9\\[(]", 2)[0].strip();
        return text.length() >= 3 ? text : "";
    }

    /** A parent's figures include its subcategories, which are listed under it. */
    private List<Object> categoryTotals(String month, String previous) {
        List<Map<String, Object>> all = db.rows(("""
                SELECT c.id, c.name, c.parent_id, b.pence AS budget,
                  (SELECT -SUM(counted) FROM spend_lines t WHERE t.category = c.name AND t.month = ?) AS now,
                  (SELECT -SUM(counted) FROM spend_lines t WHERE t.category = c.name AND t.month = ?) AS before
                FROM categories c LEFT JOIN budgets b ON b.category_id = c.id AND %s
                WHERE c.kind = 'spend' ORDER BY c.built_in DESC, c.id""").formatted(Budgets.activeIn("b")), month, previous, month, month);
        List<Object> out = new ArrayList<>();
        for (var top : all) {
            if (top.get("parent_id") != null) continue;
            long now = amount(top.get("now")), before = amount(top.get("before"));
            List<Map<String, Object>> children = new ArrayList<>();
            for (var c : all) {
                if (!top.get("id").equals(c.get("parent_id"))) continue;
                now += amount(c.get("now"));
                before += amount(c.get("before"));
                if (c.get("now") != null || c.get("before") != null || c.get("budget") != null)
                    children.add(map("name", c.get("name"), "pence", amount(c.get("now")),
                            "previous", amount(c.get("before")), "budget", c.get("budget"), "child", true));
            }
            if (top.get("now") == null && top.get("before") == null && top.get("budget") == null
                    && children.isEmpty()) continue;
            out.add(map("name", top.get("name"), "pence", now, "previous", before,
                    "budget", top.get("budget"), "child", false));
            out.addAll(children);
        }
        return out;
    }

    private static long amount(Object o) {
        return o == null ? 0 : (Long) o;
    }

    /** What was bought in the month, with the unit price last paid before that. */
    private List<Object> bought(String month) {
        Map<Object, List<Map<String, Object>>> byProduct = new LinkedHashMap<>();
        for (var r : db.rows("SELECT p.id AS product, p.name, m.name AS store, r.date, i.quantity, i.pence, s.category, s.parent "
                + "FROM receipt_items i JOIN receipts r ON r.id = i.receipt_id "
                + "JOIN products p ON p.id = i.product_id JOIN merchants m ON m.id = r.merchant_id "
                + "LEFT JOIN spend_lines s ON s.id = r.transaction_id WHERE substr(r.date, 1, 7) <= ? ORDER BY r.date, i.rowid", month))
            byProduct.computeIfAbsent(r.get("product"), k -> new ArrayList<>()).add(r);

        List<Map<String, Object>> out = new ArrayList<>();
        for (var history : byProduct.values()) {
            long quantity = 0, pence = 0;
            boolean grocery = false;
            Long previous = null, unit = null;
            for (var i : history) {
                if ((Long) i.get("pence") > 0) previous = unit;
                if ((Long) i.get("pence") > 0) unit = Math.round((double) (Long) i.get("pence") / (Long) i.get("quantity"));
                if (((String) i.get("date")).startsWith(month)) {
                    quantity += (Long) i.get("quantity");
                    pence += (Long) i.get("pence");
                    grocery |= grocery(i);
                }
            }
            var latest = history.get(history.size() - 1);
            if (quantity > 0)
                out.add(map("store", latest.get("store"), "name", latest.get("name"), "quantity", quantity,
                        "pence", pence, "unit", unit == null ? 0L : unit, "previousUnit", previous, "grocery", grocery));
        }
        out.sort(Comparator.comparing((Map<String, Object> m) -> (Long) m.get("pence")).reversed());
        return new ArrayList<>(out);
    }

    /** By its payment's category; a receipt from a file has no payment, so by its shop. */
    private static boolean grocery(Map<String, Object> item) {
        if (item.get("category") != null) return "Groceries".equals(item.get("category")) || "Groceries".equals(item.get("parent"));
        String store = (String) item.get("store");
        return GROCERS.matcher(store.toLowerCase(Locale.UK)).find() || "Groceries".equals(Categories.categorise(store, -1, Map.of()));
    }

    /**
     * Places to look for savings in a month. Every figure and sentence here is worked out by the app;
     * the model only suggests what to do about them.
     */
    public synchronized List<Map<String, Object>> facts(String month) {
        YearMonth chosen = YearMonth.parse(month);
        String from = chosen.minusMonths(3).toString(), to = chosen.minusMonths(1).toString();
        long earlier = db.number("SELECT COUNT(DISTINCT month) FROM spend_lines WHERE month BETWEEN ? AND ?", from, to);
        List<Map<String, Object>> out = new ArrayList<>();

        for (var r : db.rows("SELECT c.name, b.pence AS budget, (SELECT -SUM(s.counted) FROM spend_lines s "
                + "WHERE s.month = ? AND (s.category = c.name OR s.parent = c.name)) AS spent "
                + "FROM budgets b JOIN categories c ON c.id = b.category_id WHERE " + Budgets.activeIn("b"), month, month, month)) {
            long over = amount(r.get("spent")) - (Long) r.get("budget");
            if (over > 0) fact(out, r.get("name") + " is over budget: " + money(amount(r.get("spent")))
                    + " against " + money((Long) r.get("budget")) + ".", over);
        }

        if (earlier > 0)
            for (var r : db.rows("SELECT category, -SUM(CASE WHEN month = ? THEN counted ELSE 0 END) AS now, "
                    + "-SUM(CASE WHEN month <> ? THEN counted ELSE 0 END) AS before FROM spend_lines "
                    + "WHERE kind = 'spend' AND (month = ? OR month BETWEEN ? AND ?) GROUP BY category "
                    + "ORDER BY now DESC", month, month, month, from, to)) {
                long now = (Long) r.get("now"), usual = (Long) r.get("before") / earlier, extra = now - usual;
                // Only differences worth acting on: at least 20 pounds and a fifth more than usual.
                if (extra >= 2000 && extra * 5 >= usual)
                    fact(out, r.get("category") + " was " + money(now) + ", above your recent monthly average of "
                            + money(usual) + ".", extra);
            }

        long fees = db.number("SELECT -SUM(counted) FROM spend_lines WHERE month = ? AND category = 'Fees & interest'", month);
        if (fees > 0) fact(out, "You paid " + money(fees) + " in fees and interest.", fees);

        for (var r : db.rows("SELECT merchant, COUNT(*) AS times, -SUM(counted) AS total FROM spend_lines "
                + "WHERE month = ? AND kind = 'spend' AND counted < 0 GROUP BY merchant HAVING times >= 5 "
                + "AND total >= 3000 ORDER BY total DESC LIMIT 4", month))
            fact(out, "You paid " + r.get("merchant") + " " + r.get("times") + " times, "
                    + money((Long) r.get("total")) + " in all.", null);

        for (Object o : recurring()) {
            Map<?, ?> r = (Map<?, ?>) o;
            if (!((String) r.get("last")).startsWith(month)) continue;
            long pence = (Long) r.get("pence"), previous = (Long) r.get("previous");
            String category = (String) db.value("SELECT category FROM spend_lines WHERE description = ? "
                    + "ORDER BY date DESC LIMIT 1", r.get("name"));
            if (pence > previous)
                fact(out, "Regular payment " + r.get("name") + " rose from " + money(previous) + " to "
                        + money(pence) + ".", pence - previous);
            else if ("Subscriptions".equals(category))
                fact(out, "Subscription " + r.get("name") + " costs " + money(pence) + " a month, "
                        + money(pence * 12) + " a year.", null);
        }
        return out.size() > 12 ? out.subList(0, 12) : out;
    }

    private static void fact(List<Map<String, Object>> out, String text, Long extra) {
        out.add(map("id", out.size() + 1, "text", text, "extra", extra));
    }

    /** An amount in this database's currency, e.g. £12.50 or ₹1,250.00. */
    public String money(long pence) {
        return country.money(pence);
    }

    /**
     * Regular payments with what each costs a year, and the ones still to come this month.
     *
     * Statements arrive late, so "still to come" is judged from the last day every account in use is
     * imported to, not from today: a bill due after that day may already be paid, it just isn't here yet.
     * A payment whose next date is more than a week before that day and never came is taken as stopped.
     */
    public synchronized Map<String, Object> regular(LocalDate today) {
        Object cut = savings(today).get("to");
        LocalDate importedTo = cut == null ? today : LocalDate.parse((String) cut);
        LocalDate first = today.withDayOfMonth(1), monthEnd = YearMonth.from(today).atEndOfMonth();
        List<Map<String, Object>> all = new ArrayList<>(), due = new ArrayList<>();
        long monthly = 0, subscriptions = 0, dueTotal = 0;
        for (Object o : recurring()) {
            Map<?, ?> r = (Map<?, ?>) o;
            long pence = (Long) r.get("pence"), previous = (Long) r.get("previous");
            LocalDate next = LocalDate.parse((String) r.get("last")).plusMonths(1);
            Map<String, Object> kind = db.rows("SELECT category, parent FROM spend_lines WHERE description = ? "
                    + "ORDER BY date DESC LIMIT 1", r.get("name")).stream().findFirst().orElse(Map.of());
            boolean subscription = "Subscriptions".equals(kind.get("category")) || "Subscriptions".equals(kind.get("parent"));
            boolean stopped = next.isBefore(importedTo.minusDays(7));
            // Dates between the last import and the start of this month are unknown: assume those were paid.
            while (!stopped && next.isAfter(importedTo) && next.isBefore(first)) next = next.plusMonths(1);
            boolean late = !stopped && !next.isAfter(importedTo);
            Map<String, Object> item = map("name", r.get("name"), "category", kind.get("category"),
                    "subscription", subscription, "pence", pence, "previous", previous, "rose", pence > previous,
                    "yearly", pence * 12, "last", r.get("last"), "next", next.toString(), "stopped", stopped, "late", late);
            all.add(item);
            if (stopped) continue;
            monthly += pence;
            if (subscription) subscriptions += pence;
            if (!next.isAfter(monthEnd) && (late || !next.isBefore(first))) {
                due.add(item);
                dueTotal += pence;
            }
        }
        all.sort(Comparator.comparing((Map<String, Object> m) -> (Boolean) m.get("stopped"))
                .thenComparing(m -> -(Long) m.get("pence")));
        due.sort(Comparator.comparing(m -> (String) m.get("next")));
        Long leftOver = cut == null ? null : (Long) savings(today).get("total");
        return map("importedTo", cut, "payments", all, "monthly", monthly, "yearly", monthly * 12,
                "subscriptionsMonthly", subscriptions, "subscriptionsYearly", subscriptions * 12,
                "due", due, "dueTotal", dueTotal, "leftAfterBills", leftOver == null ? null : leftOver - dueTotal);
    }

    /**
     * Payments worth a second look, in the 60 days up to the newest imported payment: the same amount to the
     * same payee from the same account twice within two days (10 pounds or more), and a payment at least three
     * times what you usually pay that payee (the median of three or more earlier payments) and 20 pounds above it.
     */
    public synchronized Map<String, Object> unusual() {
        String newest = (String) db.value("SELECT MAX(date) FROM spend_lines WHERE kind = 'spend' AND account NOT IN (?)",
                POINTS_ACCOUNT);
        if (newest == null) return map("from", null, "to", null, "repeats", List.of(), "large", List.of());
        String from = LocalDate.parse(newest).minusDays(60).toString();
        List<Map<String, Object>> repeats = db.rows("SELECT a.date, b.date AS again, a.account, a.description, "
                + "-a.pence AS pence FROM spend_lines a JOIN spend_lines b ON b.account = a.account "
                + "AND b.description = a.description AND b.pence = a.pence "
                + "AND (b.date > a.date OR (b.date = a.date AND b.id > a.id)) "
                + "AND julianday(b.date) - julianday(a.date) BETWEEN 0 AND 2 "
                + "WHERE a.kind = 'spend' AND b.kind = 'spend' AND a.counted < 0 AND b.counted < 0 AND a.pence <= -1000 AND a.date >= ? "
                + "ORDER BY a.date DESC LIMIT 20", from);

        Map<String, List<Long>> earlier = new HashMap<>();
        List<Map<String, Object>> large = new ArrayList<>();
        for (var r : db.rows("SELECT date, account, description, merchant, -pence AS pence FROM spend_lines "
                + "WHERE kind = 'spend' AND counted < 0 AND account NOT IN (?) ORDER BY date, id", POINTS_ACCOUNT)) {
            String payee = String.valueOf(r.get("merchant")).toLowerCase(Locale.UK);
            List<Long> before = earlier.computeIfAbsent(payee, k -> new ArrayList<>());
            long pence = (Long) r.get("pence");
            if (before.size() >= 3 && ((String) r.get("date")).compareTo(from) >= 0) {
                List<Long> sorted = before.stream().sorted().toList();
                long usual = sorted.get(sorted.size() / 2);
                if (pence >= usual * 3 && pence - usual >= 2000)
                    large.add(map("date", r.get("date"), "account", r.get("account"), "description", r.get("description"),
                            "pence", pence, "usual", usual, "times", (long) before.size()));
            }
            before.add(pence);
        }
        large.sort(Comparator.comparing((Map<String, Object> m) -> (String) m.get("date")).reversed());
        return map("from", from, "to", newest, "repeats", repeats, "large", large.size() > 20 ? large.subList(0, 20) : large);
    }

    /**
     * Totals for each tax year: 6 April to 5 April in the UK, 1 April to 31 March (the financial year) in India.
     * "first" and "last" show which days of the year are imported, so a part year is clear.
     */
    public synchronized List<Map<String, Object>> taxYears() {
        boolean india = country == Country.INDIA;
        String start = india ? "04-01" : "04-06", end = india ? "03-31" : "04-05";
        String year = "(CAST(substr(date, 1, 4) AS INTEGER) - (substr(date, 6, 5) < '" + start + "'))";
        List<Map<String, Object>> out = new ArrayList<>();
        for (var r : db.rows("SELECT " + year + " AS y, "
                + "SUM(CASE WHEN kind = 'income' THEN counted ELSE 0 END) AS income, "
                + "-SUM(CASE WHEN kind = 'spend' THEN counted ELSE 0 END) AS spent, "
                + "-SUM(CASE WHEN category = ? THEN pence ELSE 0 END) AS india, "
                + "-SUM(CASE WHEN category = ? THEN pence ELSE 0 END) AS saved, "
                + "MIN(date) AS first, MAX(date) AS last FROM spend_lines WHERE account NOT IN (?) "
                + "GROUP BY y ORDER BY y DESC", SENT_TO_INDIA, SAVINGS, POINTS_ACCOUNT)) {
            long y = ((Number) r.get("y")).longValue();
            out.add(map("year", y + "-" + String.format("%02d", (y + 1) % 100), "from", y + "-" + start,
                    "to", (y + 1) + "-" + end, "income", r.get("income"), "spent", r.get("spent"),
                    "india", r.get("india"), "saved", r.get("saved"), "first", r.get("first"), "last", r.get("last")));
        }
        return out;
    }

    /** Same payee, similar amount, roughly monthly, at least three times. */
    List<Object> recurring() {
        Map<String, List<Map<String, Object>>> byPayee = new TreeMap<>();
        for (var r : db.rows("SELECT date, pence, description FROM spend_lines "
                + "WHERE kind <> 'transfer' AND pence < 0 ORDER BY date"))
            byPayee.computeIfAbsent(((String) r.get("description")).toLowerCase(Locale.UK), k -> new ArrayList<>())
                    .add(r);

        List<Object> out = new ArrayList<>();
        for (var l : byPayee.values()) {
            if (l.size() < 3) continue;
            boolean regular = true;
            for (int i = l.size() - 2; i < l.size(); i++) {
                long days = ChronoUnit.DAYS.between(LocalDate.parse((String) l.get(i - 1).get("date")),
                        LocalDate.parse((String) l.get(i).get("date")));
                long a = -(Long) l.get(i - 1).get("pence"), b = -(Long) l.get(i).get("pence");
                if (days < 26 || days > 35 || Math.abs(a - b) * 5 > a) regular = false;
            }
            if (!regular) continue;
            var last = l.get(l.size() - 1);
            out.add(map("name", last.get("description"), "pence", -(Long) last.get("pence"),
                    "previous", -(Long) l.get(l.size() - 2).get("pence"), "last", last.get("date")));
        }
        return out;
    }

    /** Adds up the transactions (and receipt items) that a question asks about. Transfers never count. */
    public synchronized Map<String, Object> find(Query q) {
        List<Object> args = new ArrayList<>();
        // Money sent to India is not UK spending, so it is only counted when asked for by name.
        boolean india = !q.received() && q.categories().contains(SENT_TO_INDIA);
        StringBuilder where = new StringBuilder(india ? "WHERE (s.kind = ? OR s.category = ?)" : "WHERE s.kind = ?");
        if (india) {
            args.add("none");
            args.add(SENT_TO_INDIA);
        } else args.add(q.received() ? "income" : "spend");
        dates(q, "s.date", where, args);
        if (!q.categories().isEmpty()) {
            String marks = marks(q.categories().size());
            // Naming a parent category includes its subcategories.
            where.append(" AND (s.category IN (").append(marks).append(") OR s.parent IN (").append(marks).append("))");
            args.addAll(q.categories());
            args.addAll(q.categories());
        }
        if (!q.accounts().isEmpty()) {
            where.append(" AND s.account IN (").append(marks(q.accounts().size())).append(")");
            args.addAll(q.accounts());
        }
        words(q, "s.description", where, args);

        String sum = q.received() ? "SUM(s.counted)" : "-SUM(s.counted)";
        String column = switch (q.groupBy()) {
            case "category" -> "s.category";
            case "merchant" -> "s.merchant";
            case "month" -> "s.month";
            case "account" -> "s.account";
            default -> null;
        };
        Object[] a = args.toArray();
        List<Map<String, Object>> groups = column == null ? List.of() : db.rows("SELECT " + column + " AS name, "
                + sum + " AS pence FROM spend_lines s " + where + " GROUP BY " + column + " ORDER BY "
                + (q.groupBy().equals("month") ? "name" : "pence DESC") + " LIMIT 36", a);

        List<Map<String, Object>> items = List.of();
        if (!q.words().isEmpty() && !q.received()) {
            List<Object> itemArgs = new ArrayList<>();
            StringBuilder itemWhere = new StringBuilder("WHERE 1 = 1");
            dates(q, "r.date", itemWhere, itemArgs);
            words(q, "p.name || ' ' || m.name", itemWhere, itemArgs);
            items = db.rows("SELECT r.date, m.name AS store, p.name, i.quantity, i.pence FROM receipt_items i "
                    + "JOIN receipts r ON r.id = i.receipt_id JOIN products p ON p.id = i.product_id "
                    + "JOIN merchants m ON m.id = r.merchant_id " + itemWhere + " ORDER BY r.date DESC LIMIT 100",
                    itemArgs.toArray());
        }
        return map("total", db.number("SELECT " + sum + " FROM spend_lines s " + where, a),
                "count", db.number("SELECT COUNT(*) FROM spend_lines s " + where, a),
                "groups", groups,
                "transactions", db.rows(VIEW + where + " ORDER BY s.date DESC, s.id LIMIT 100", a).stream()
                        .map(Store::view).toList(),
                "items", items);
    }

    private static void dates(Query q, String column, StringBuilder where, List<Object> args) {
        if (q.from() != null) {
            where.append(" AND ").append(column).append(" >= ?");
            args.add(q.from().toString());
        }
        if (q.to() != null) {
            where.append(" AND ").append(column).append(" <= ?");
            args.add(q.to().toString());
        }
    }

    private static void words(Query q, String column, StringBuilder where, List<Object> args) {
        if (q.words().isEmpty()) return;
        where.append(" AND (").append(String.join(" OR ",
                Collections.nCopies(q.words().size(), "instr(lower(" + column + "), ?) > 0"))).append(")");
        args.addAll(q.words());
    }

    private static String marks(int n) {
        return String.join(", ", Collections.nCopies(n, "?"));
    }

    private static Map<String, Object> view(Map<String, Object> row) {
        row.put("manual", (Long) row.get("manual") != 0);
        row.put("matched", (Long) row.get("matched") != 0);
        row.put("listed", (Long) row.get("listed") != 0);
        row.put("dated", (Long) row.get("dated") != 0);
        return row;
    }

    // ---------------------------------------------------------------- shared helpers

    /** Backs the file up, then makes a change in one database transaction. */
    private <T> T change(Database.Work<T> work) throws IOException {
        db.backup(".bak");
        return db.transaction(() -> {
            T result = work.run();
            matchRefunds();
            return result;
        });
    }

    /**
     * The id each imported row is stored under. The phone gives the same ids (idsFor in Csv.kt), so a
     * statement imported on both is counted once when they sync. Two identical purchases on one day are
     * both real, so they are numbered.
     */
    public static List<String> idsFor(String account, List<Csv.Row> rows) {
        Map<String, Integer> seen = new HashMap<>();
        List<String> ids = new ArrayList<>();
        for (Csv.Row r : rows) {
            String key = account + "|" + r.date() + "|" + r.pence() + "|" + mask(r.description());
            ids.add(r.externalId().isEmpty() ? hash(key + "|" + seen.merge(key, 1, Integer::sum))
                    : hash(account + "|" + r.externalId()));
        }
        return ids;
    }

    /** Characters nobody can see: text direction marks that disguise a name, and tags that can hide words in it for a model. Joiners stay, as Indian scripts need them. */
    private static final Pattern HIDDEN = Pattern.compile("[\\p{Cf}\\p{Cc}&&[^\\s\u200C\u200D]]");

    /** Card and account numbers are never stored, nor characters that cannot be seen. */
    public static String mask(String s) {
        return HIDDEN.matcher(s).replaceAll("").replaceAll("\\d(?:[ -]?\\d){5,}", "[number]").replaceAll("\\s+", " ").trim();
    }

    private static final Pattern NUMBER = Pattern.compile("\\d(?:[ -]?\\d){5,}");

    /** A file's name without account numbers; a date such as 2026-10 or 2026-10-31 stays. */
    public static String maskFile(String name) {
        return NUMBER.matcher(name).replaceAll(m -> m.group().matches("20\\d\\d[ -](0[1-9]|1[0-2])([ -](0[1-9]|[12]\\d|3[01]))?") ? m.group() : "[number]")
                .replaceAll("\\s+", " ").trim();
    }

    public static Map<String, Object> map(Object... pairs) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) m.put((String) pairs[i], pairs[i + 1]);
        return m;
    }

    public static String hash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 12);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ---------------------------------------------------------------- moving older data in

    /** Data from an earlier version, as rows of plain values. */
    private static final class Old {
        public final List<Object[]> transactions = new ArrayList<>(); // id, date, account, description, pence, category, manual
        public final List<Object[]> items = new ArrayList<>();        // id, date, store, name, quantity, pence
        public final Map<String, String> rules = new LinkedHashMap<>();
        public final Map<String, Long> budgets = new LinkedHashMap<>();
    }

    private Old readFirstLayout() {
        Old old = new Old();
        for (var r : db.rows("SELECT id, date, account, description, pence, category, manual "
                + "FROM transactions ORDER BY rowid"))
            old.transactions.add(r.values().toArray());
        for (var r : db.rows("SELECT id, date, store, name, quantity, pence FROM items ORDER BY rowid"))
            old.items.add(r.values().toArray());
        for (var r : db.rows("SELECT keyword, category FROM rules"))
            old.rules.put((String) r.get("keyword"), (String) r.get("category"));
        for (var r : db.rows("SELECT category, pence FROM budgets"))
            old.budgets.put((String) r.get("category"), (Long) r.get("pence"));
        return old;
    }

    @SuppressWarnings("unchecked")
    private static Old readJson(Path file) throws IOException {
        Map<String, Object> root = (Map<String, Object>) Json.parse(Files.readString(file));
        Old old = new Old();
        for (Object o : (List<Object>) root.get("transactions")) {
            Map<String, Object> m = (Map<String, Object>) o;
            old.transactions.add(new Object[]{m.get("id"), m.get("date"), m.get("account"), m.get("description"),
                    m.get("pence"), m.get("category"), (Boolean) m.get("manual") ? 1L : 0L});
        }
        // Files saved before receipts existed have no items.
        for (Object o : (List<Object>) root.getOrDefault("items", List.of())) {
            Map<String, Object> m = (Map<String, Object>) o;
            old.items.add(new Object[]{m.get("id"), m.get("date"), m.get("store"), m.get("name"),
                    m.get("quantity"), m.get("pence")});
        }
        ((Map<String, Object>) root.get("rules")).forEach((k, v) -> old.rules.put(k, (String) v));
        ((Map<String, Object>) root.get("budgets")).forEach((k, v) -> old.budgets.put(k, (Long) v));
        return old;
    }

    /** Runs inside a transaction: if anything does not add up, nothing is changed. */
    private void migrate(Old old) throws IOException {
        long total = 0;
        for (Object[] r : old.transactions) {
            long pence = (Long) r[4];
            total += pence;
            insert((String) r[0], (String) r[1], pence, (String) r[3], account((String) r[2]),
                    categoryId((String) r[5]), null, (Long) r[6] != 0 ? "user" : "prediction");
        }
        for (Object[] r : old.items)
            insertItem((String) r[0], (String) r[1], (String) r[2], "", (String) r[3],
                    (Long) r[4], (Long) r[5], null);
        old.rules.forEach((k, v) -> db.run(
                "INSERT INTO category_rules (keyword, category_id) VALUES (?, ?)", k, categoryId(v)));
        old.budgets.forEach((k, v) -> db.run(
                "INSERT INTO budgets (category_id, pence) VALUES (?, ?)", categoryId(k), v));
        refresh();
        if (db.number("SELECT COUNT(*) FROM transactions") != old.transactions.size()
                || db.number("SELECT SUM(pence) FROM transactions") != total
                || db.number("SELECT COUNT(*) FROM receipt_items") != old.items.size())
            throw new IOException("Moving the old data failed a check, so nothing was changed.");
    }
}
