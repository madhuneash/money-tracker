package spend.bills;

import spend.*;
import spend.money.*;

import java.time.LocalDate;
import java.util.*;

/**
 * Everything bought, from every bill and receipt, whether or not it is matched to a payment. Also
 * the bills still waiting for a payment. Used only under Store's lock.
 */
public final class Purchases {
    private final Store store;
    private final Database db;

    public Purchases(Store store, Database db) {
        this.store = store;
        this.db = db;
    }

    public static void createTables(Database db) {
        db.run("CREATE TABLE IF NOT EXISTS bills (receipt_id TEXT PRIMARY KEY, shop TEXT NOT NULL, "
                + "date TEXT NOT NULL, total INTEGER NOT NULL, tender TEXT NOT NULL, note TEXT NOT NULL)");
        // What a gift card paid, when the rest was paid another way; databases from before this gain it here.
        if (db.number("SELECT COUNT(*) FROM pragma_table_info('bills') WHERE name = 'gift'") == 0)
            db.run("ALTER TABLE bills ADD COLUMN gift INTEGER NOT NULL DEFAULT 0");
        // Which model read it and why that is not proved, so trying it again never adds it without you.
        for (String column : List.of("read_by", "unsure"))
            if (db.number("SELECT COUNT(*) FROM pragma_table_info('bills') WHERE name = '" + column + "'") == 0)
                db.run("ALTER TABLE bills ADD COLUMN " + column + " TEXT NOT NULL DEFAULT ''");
        db.run("CREATE TABLE IF NOT EXISTS product_names (key TEXT PRIMARY KEY, name TEXT NOT NULL)");
        // Food types the owner set for a product (by its shown name), instead of those its words suggest
        db.run("CREATE TABLE IF NOT EXISTS product_types (key TEXT PRIMARY KEY, types TEXT NOT NULL)");
        db.run("CREATE TABLE IF NOT EXISTS product_checks (key TEXT PRIMARY KEY, name TEXT NOT NULL, "
                + "status TEXT NOT NULL, chosen TEXT NOT NULL, suggestions TEXT NOT NULL)");
        // Money off each item; databases from before discounts were kept gain the column here.
        if (db.number("SELECT COUNT(*) FROM pragma_table_info('receipt_items')") > 0
                && db.number("SELECT COUNT(*) FROM pragma_table_info('receipt_items') WHERE name = 'saved'") == 0)
            db.run("ALTER TABLE receipt_items ADD COLUMN saved INTEGER NOT NULL DEFAULT 0");
    }

    // ---------------------------------------------------------------- bills not yet matched

    public static String idOf(Map<String, Object> bill) {
        StringBuilder text = new StringBuilder(bill.get("shop") + "|" + bill.get("date") + "|" + bill.get("total"));
        for (Object o : (List<?>) bill.get("items")) {
            Map<?, ?> i = (Map<?, ?>) o;
            text.append('|').append(i.get("name")).append(':').append(i.get("quantity")).append(':').append(i.get("pence"));
        }
        return "bill|" + Store.hash(text.toString());
    }

    /** Stores the bill's content so its items count as bought while it waits for a payment. */
    public void keep(Map<String, Object> bill, String note) {
        String id = idOf(bill);
        drop(id);
        if (!store(id, bill)) return;
        db.run("INSERT INTO bills (receipt_id, shop, date, total, tender, note, gift, read_by, unsure) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                id, bill.get("shop"), bill.get("date"), bill.get("total"), bill.getOrDefault("tender", ""), note, BillMatch.gift(bill),
                Objects.requireNonNullElse(bill.get("readBy"), ""), Objects.requireNonNullElse(bill.get("unsure"), ""));
    }

    /** A bill with nothing to pay: its items count, and it never waits for a payment. */
    public void keepFree(Map<String, Object> bill) {
        String id = "free|" + idOf(bill).substring("bill|".length());
        db.run("DELETE FROM receipts WHERE id = ?", id);
        store(id, bill);
    }

    private boolean store(String id, Map<String, Object> bill) {
        List<?> items = (List<?>) bill.get("items");
        if (items.isEmpty()) return false;
        String shop = (String) bill.get("shop"), date = (String) bill.get("date");
        long merchant = store.merchant(shop.isEmpty() ? "Unknown shop" : shop);
        // A bill whose date could not be read is listed under the day it was added.
        db.run("INSERT INTO receipts (id, merchant_id, date) VALUES (?, ?, ?)", id, merchant,
                date.isEmpty() ? LocalDate.now().toString() : date);
        int n = 0;
        for (Object o : items) {
            Map<?, ?> item = (Map<?, ?>) o;
            String name = Store.mask((String) item.get("name")), key = name.toLowerCase(Locale.UK);
            db.run("INSERT OR IGNORE INTO products (merchant_id, key, name) VALUES (?, ?, ?)", merchant, key, name);
            long product = db.number("SELECT id FROM products WHERE merchant_id = ? AND key = ?", merchant, key);
            db.run("INSERT INTO receipt_items (id, receipt_id, product_id, quantity, pence, saved) VALUES (?, ?, ?, ?, ?, ?)",
                    id + "|" + n++, id, product, item.get("quantity"), item.get("pence"),
                    item.get("saved") == null ? 0L : item.get("saved"));
        }
        return true;
    }

    public void drop(String id) {
        if (!id.startsWith("bill|")) return;
        db.run("DELETE FROM receipts WHERE id = ?", id);
        db.run("DELETE FROM bills WHERE receipt_id = ?", id);
    }

    /** Waiting bills, in the same shape as a freshly read one. */
    public List<Map<String, Object>> unmatched() {
        List<Map<String, Object>> out = db.rows(
                "SELECT receipt_id AS id, shop, date, total, tender, note, gift, read_by, unsure FROM bills ORDER BY date DESC, receipt_id");
        for (var bill : out) {
            Object by = bill.remove("read_by");
            if (!"".equals(by)) bill.put("readBy", by);
            if ("".equals(bill.get("unsure"))) bill.remove("unsure");
            List<Object> items = new ArrayList<>();
            for (var r : db.rows("SELECT p.name, i.quantity, i.pence, i.saved FROM receipt_items i "
                    + "JOIN products p ON p.id = i.product_id WHERE i.receipt_id = ? ORDER BY i.rowid", bill.get("id")))
                items.add(Store.map("name", r.get("name"), "quantity", (int) (long) (Long) r.get("quantity"),
                        "pence", r.get("pence"), "saved", r.get("saved")));
            bill.put("items", items);
        }
        return out;
    }

    // ---------------------------------------------------------------- what was bought

    /** Names that differ only in capitals, punctuation or product codes are the same product. */
    public static String plain(String name) {
        return name.toLowerCase(Locale.UK).replaceAll("\\[number]|\\b\\d{6,}\\b", " ")
                .replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
    }

    /** Short forms seen on till receipts. Only ones with one likely meaning belong here. */
    private static final Map<String, String> SHORT_FORMS = new LinkedHashMap<>();

    static {
        SHORT_FORMS.put("w\\.? ?coun(try)?", "West Country");
        SHORT_FORMS.put("semi[ -]?skim(med)?", "Semi Skimmed");
        SHORT_FORMS.put("wht", "White");
        SHORT_FORMS.put("brwn", "Brown");
        SHORT_FORMS.put("choc", "Chocolate");
        SHORT_FORMS.put("org", "Organic");
        SHORT_FORMS.put("yog", "Yoghurt");
        SHORT_FORMS.put("chkn", "Chicken");
        SHORT_FORMS.put("veg", "Vegetable");
        SHORT_FORMS.put("(\\d+) ?pt", "$1 Pint");
    }

    /** Mends common misreadings and short forms. The stored name is left as it was read. */
    public static String tidy(String name) {
        String out = name.replaceAll("\\[number]|\\b\\d{6,}\\b", " ")
                // A 1 or 0 in the middle of a word is a misread l or o: "Mi1k".
                .replaceAll("(?<=\\p{L})1(?=\\p{L})", "l").replaceAll("(?<=\\p{L})0(?=\\p{L})", "o")
                // Words run together: "WholeMilk". Names such as McVitie's are left.
                .replaceAll("(?<!\\bMc|\\bMac)(?<=\\p{Ll}\\p{Ll})(?=\\p{Lu}\\p{Ll})", " ");
        for (var form : SHORT_FORMS.entrySet())
            out = out.replaceAll("(?i)(?<![\\p{L}\\p{N}])" + form.getKey() + "(?![\\p{L}\\p{N}])", form.getValue());
        return out.replaceAll("\\s+", " ").strip();
    }

    /**
     * Pairs of names so close that they are probably one product. They are only suggested: a
     * different size or flavour can differ by very little.
     */
    public List<Map<String, Object>> alike() {
        List<String> names = all().stream().map(Bought::product).distinct().sorted().toList();
        List<Map<String, Object>> out = new ArrayList<>();
        for (int i = 0; i < names.size() && out.size() < 20; i++)
            for (int j = i + 1; j < names.size() && out.size() < 20; j++) {
                String a = plain(names.get(i)).replace(" ", ""), b = plain(names.get(j)).replace(" ", "");
                if (Math.min(a.length(), b.length()) < 6 || !a.replaceAll("\\D", "").equals(b.replaceAll("\\D", "")))
                    continue;
                if (distance(a, b) <= (Math.min(a.length(), b.length()) < 10 ? 1 : 2))
                    out.add(Store.map("a", names.get(i), "b", names.get(j)));
            }
        return out;
    }

    /** How many single-letter changes turn one text into the other. */
    private static int distance(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 2) return 3;
        int[] row = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) row[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int corner = row[0];
            row[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int above = row[j];
                row[j] = Math.min(Math.min(row[j] + 1, row[j - 1] + 1),
                        corner + (a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1));
                corner = above;
            }
        }
        return row[b.length()];
    }

    private record Bought(String date, String shop, String product, String receipt, long quantity, long pence,
            long saved) {}

    /**
     * Each line of each bill, for questions such as "what chocolate did I buy at Lidl today": newest first.
     * A shop matches when its name contains any of shopWords; an item when any of itemWords is in its name,
     * as shown or as read from the bill. Till short forms count too: "choc" matches "chocolate". With food
     * types, only items of any of those types (FoodTypes), and a count and spend for each type found.
     */
    public Map<String, Object> billLines(LocalDate from, LocalDate to, List<String> shopWords, List<String> itemWords,
            List<String> typesWanted, int limit) {
        Map<String, String> renamed = new HashMap<>();
        for (var r : db.rows("SELECT key, name FROM product_names"))
            renamed.put((String) r.get("key"), (String) r.get("name"));
        Map<String, List<String>> typesSet = typesSet();
        List<String> shopsWanted = shopWords.stream().map(Purchases::plain).filter(s -> !s.isEmpty()).toList();
        List<String> itemsWanted = itemWords.stream().map(Purchases::plain).filter(s -> !s.isEmpty()).toList();
        List<String> types = FoodTypes.clean(typesWanted);
        boolean other = typesWanted.stream().anyMatch(t -> t != null && t.strip().equalsIgnoreCase("other"));
        List<Map<String, Object>> lines = new ArrayList<>();
        long quantity = 0, pence = 0, saved = 0;
        int matched = 0;
        Set<String> bills = new HashSet<>();
        Map<String, long[]> byType = new LinkedHashMap<>(); // lines, quantity, pence
        String first = from == null ? "0000-01-01" : from.toString(), last = to == null ? "9999-12-31" : to.toString();
        for (var r : db.rows("SELECT r.id, r.date, m.name AS shop, p.name, i.quantity, i.pence, i.saved, "
                + "t.description AS payment, a.name AS account, o.dates AS ordered FROM receipt_items i "
                + "JOIN receipts r ON r.id = i.receipt_id JOIN products p ON p.id = i.product_id "
                + "JOIN merchants m ON m.id = r.merchant_id LEFT JOIN transactions t ON t.id = r.transaction_id "
                + "LEFT JOIN accounts a ON a.id = t.account_id "
                + "LEFT JOIN bill_orders o ON o.transaction_id = r.transaction_id AND o.dates <> '' "
                + "WHERE (r.date >= ? AND r.date <= ?) OR o.dates IS NOT NULL ORDER BY r.date DESC, r.id, i.id", first, last)) {
            // Something ordered on 31 July and paid on 2 August is found by either date.
            List<String> days = new ArrayList<>(List.of((String) r.get("date")));
            if (r.get("ordered") instanceof String ordered) days.addAll(List.of(ordered.split(",")));
            if (days.stream().noneMatch(d -> d.compareTo(first) >= 0 && d.compareTo(last) <= 0)) continue;
            String shop = (String) r.get("shop"), raw = (String) r.get("name"), tidied = tidy(raw);
            String name = renamed.getOrDefault(plain(tidied), renamed.getOrDefault(plain(raw), tidied));
            if (!shopsWanted.isEmpty() && shopsWanted.stream().noneMatch(plain(shop)::contains)) continue;
            if (!itemsWanted.isEmpty() && itemsWanted.stream().noneMatch(w -> names(w, name) || names(w, raw))) continue;
            List<String> itemTypes = typesOf(name, typesSet);
            if ((!types.isEmpty() || other) && itemTypes.stream().noneMatch(types::contains)
                    && !(other && itemTypes.isEmpty())) continue;
            long q = (Long) r.get("quantity"), p = (Long) r.get("pence"), s = (Long) r.get("saved");
            matched++;
            quantity += q;
            pence += p;
            saved += s;
            bills.add((String) r.get("id"));
            for (String t : itemTypes.isEmpty() ? List.of("other") : itemTypes) {
                long[] sum = byType.computeIfAbsent(t, k -> new long[3]);
                sum[0]++;
                sum[1] += q;
                sum[2] += p;
            }
            if (lines.size() >= limit) continue;
            Map<String, Object> line = new LinkedHashMap<>();
            line.put("date", r.get("date"));
            if (r.get("ordered") instanceof String ordered) line.put("ordered", ordered.replace(",", ", "));
            line.put("shop", shop);
            line.put("item", name);
            if (!plain(raw).equals(plain(name))) line.put("as_printed", raw);
            line.put("types", itemTypes.isEmpty() ? List.of("other") : itemTypes);
            line.put("quantity", q);
            line.put("paid", store.money(p));
            if (q > 1) line.put("each", store.money(Math.round((double) p / q)));
            if (s > 0) line.put("money_off", store.money(s));
            if (r.get("payment") != null) line.put("payment", r.get("payment") + " (" + r.get("account") + ")");
            lines.add(line);
        }
        List<Map<String, Object>> typeTotals = new ArrayList<>();
        for (String t : sortedTypes(byType.keySet())) {
            long[] sum = byType.get(t);
            typeTotals.add(Store.map("type", t, "lines", sum[0], "quantity", sum[1], "paid", store.money(sum[2])));
        }
        return Store.map("lines", lines, "lines_found", matched, "shown", lines.size(), "bills", bills.size(),
                "total_quantity", quantity, "total_paid", store.money(pence), "total_money_off", store.money(saved),
                "by_type", typeTotals);
    }

    // ---------------------------------------------------------------- food types

    /** The food types the owner set, by product key. */
    private Map<String, List<String>> typesSet() {
        Map<String, List<String>> out = new HashMap<>();
        for (var r : db.rows("SELECT key, types FROM product_types")) {
            String t = (String) r.get("types");
            out.put((String) r.get("key"), t.isEmpty() ? List.of() : List.of(t.split(",")));
        }
        return out;
    }

    /** What the owner set for this product, or else what its words suggest. Empty: other. */
    private static List<String> typesOf(String shownName, Map<String, List<String>> typesSet) {
        List<String> set = typesSet.get(plain(shownName));
        return set != null ? set : FoodTypes.of(shownName);
    }

    private static List<String> sortedTypes(Collection<String> types) {
        List<String> out = new ArrayList<>(FoodTypes.ALL.stream().filter(types::contains).toList());
        if (types.contains("other")) out.add("other");
        return out;
    }

    /** Sets a product's food types; an empty list is "other". Null goes back to what its words suggest. */
    public void setTypes(String shownName, List<String> types) {
        String key = plain(shownName == null ? "" : shownName);
        if (key.isEmpty()) throw new IllegalArgumentException("Which product?");
        if (types == null) db.run("DELETE FROM product_types WHERE key = ?", key);
        else db.run("INSERT OR REPLACE INTO product_types (key, types) VALUES (?, ?)", key,
                String.join(",", FoodTypes.clean(types)));
    }

    /** Whether a searched word is in a product name: whole word, plural, or a till short form of it. */
    private static boolean names(String wanted, String productName) {
        String name = plain(productName);
        if ((" " + name + " ").contains(" " + wanted + " ") || name.contains(wanted)) return true;
        for (String w : wanted.split(" "))
            for (String word : name.split(" "))
                if (single(word).equals(single(w)) || word.length() >= 3 && w.length() > word.length() && w.startsWith(word)
                        && word.length() * 2 >= Math.min(w.length(), 8)) return true;
        return false;
    }

    private List<Bought> all() {
        Map<String, String> renamed = new HashMap<>();
        for (var r : db.rows("SELECT key, name FROM product_names"))
            renamed.put((String) r.get("key"), (String) r.get("name"));
        Map<String, String> shown = new HashMap<>();
        List<Bought> out = new ArrayList<>();
        for (var r : db.rows("SELECT r.date, m.name AS shop, p.name, r.id, i.quantity, i.pence, i.saved FROM receipt_items i "
                + "JOIN receipts r ON r.id = i.receipt_id JOIN products p ON p.id = i.product_id "
                + "JOIN merchants m ON m.id = r.merchant_id ORDER BY r.date")) {
            String raw = (String) r.get("name"), tidied = tidy(raw);
            // Your own renaming wins, whether you gave it for the name as read or as shown.
            String name = renamed.getOrDefault(plain(tidied), renamed.getOrDefault(plain(raw), tidied));
            // One spelling is shown for each product: the first one met.
            String product = shown.computeIfAbsent(plain(name).replace(" ", ""), k -> name);
            out.add(new Bought((String) r.get("date"), (String) r.get("shop"), product, (String) r.get("id"),
                    (Long) r.get("quantity"), (Long) r.get("pence"), (Long) r.get("saved")));
        }
        return out;
    }

    private static final class Sum {
        public long quantity, pence, saved;
        public final Set<String> bills = new HashSet<>(), shops = new TreeSet<>();

        public void add(Bought b) {
            quantity += b.quantity();
            pence += b.pence();
            saved += b.saved();
            bills.add(b.receipt());
            shops.add(b.shop());
        }

        public Map<String, Object> view(String key, String value) {
            return Store.map(key, value, "quantity", quantity, "pence", pence, "saved", saved, "bills", bills.size(),
                    "shops", new ArrayList<>(shops));
        }
    }

    /** Items bought between two dates (inclusive), in all shops or only those named, of one food type or any. */
    public Map<String, Object> bought(LocalDate from, LocalDate to, Set<String> shops, String text, String type) {
        String wanted = plain(text);
        String typeWanted = type == null || type.isBlank() ? "" : type.strip().toLowerCase(Locale.UK);
        if (!typeWanted.isEmpty() && !typeWanted.equals("other")) FoodTypes.clean(List.of(typeWanted));
        Map<String, List<String>> typesSet = typesSet();
        Map<String, List<String>> typesByProduct = new HashMap<>();
        Set<String> known = new TreeSet<>();
        Map<String, Sum> byProduct = new HashMap<>(), byShop = new TreeMap<>(), byType = new HashMap<>();
        Sum total = new Sum();
        for (Bought b : all()) {
            known.add(b.shop());
            if (b.date().compareTo(from.toString()) < 0 || b.date().compareTo(to.toString()) > 0) continue;
            if (!shops.isEmpty() && !shops.contains(b.shop())) continue;
            if (!plain(b.product()).contains(wanted)) continue;
            List<String> types = typesByProduct.computeIfAbsent(b.product(), p -> {
                List<String> t = typesOf(p, typesSet);
                return t.isEmpty() ? List.of("other") : t;
            });
            for (String t : types) byType.computeIfAbsent(t, k -> new Sum()).add(b); // before the type filter
            if (!typeWanted.isEmpty() && !types.contains(typeWanted)) continue;
            byProduct.computeIfAbsent(b.product(), k -> new Sum()).add(b);
            byShop.computeIfAbsent(b.shop(), k -> new Sum()).add(b);
            total.add(b);
        }
        List<Map<String, Object>> items = new ArrayList<>();
        byProduct.forEach((name, sum) -> {
            Map<String, Object> item = sum.view("name", name);
            item.put("types", typesByProduct.get(name));
            items.add(item);
        });
        List<Map<String, Object>> typeTotals = new ArrayList<>();
        for (String t : sortedTypes(byType.keySet())) typeTotals.add(byType.get(t).view("type", t));
        items.sort(Comparator.comparing((Map<String, Object> m) -> (Long) m.get("pence")).reversed()
                .thenComparing(m -> (String) m.get("name")));
        return Store.map("from", from.toString(), "to", to.toString(), "allShops", new ArrayList<>(known), "alike", alike(),
                "items", items, "shops", byShop.entrySet().stream()
                        .map(e -> e.getValue().view("name", e.getKey())).toList(),
                "pence", total.pence, "saved", total.saved, "bills", total.bills.size(), "types", typeTotals, "type", typeWanted);
    }

    /** One product through a year, month by month, plus its totals for every year. */
    public Map<String, Object> product(String name, int year) {
        String wanted = plain(name);
        Sum[] months = new Sum[12];
        for (int m = 0; m < 12; m++) months[m] = new Sum();
        Sum total = new Sum();
        Map<String, Sum> years = new TreeMap<>(Comparator.reverseOrder()), shops = new TreeMap<>();
        for (Bought b : all()) {
            if (!plain(b.product()).replace(" ", "").equals(wanted.replace(" ", ""))) continue;
            LocalDate day = LocalDate.parse(b.date());
            years.computeIfAbsent(String.valueOf(day.getYear()), k -> new Sum()).add(b);
            if (day.getYear() != year) continue;
            months[day.getMonthValue() - 1].add(b);
            shops.computeIfAbsent(b.shop(), k -> new Sum()).add(b);
            total.add(b);
        }
        List<Object> monthly = new ArrayList<>();
        for (int m = 0; m < 12; m++)
            monthly.add(months[m].view("month", String.format(Locale.UK, "%d-%02d", year, m + 1)));
        return Store.map("name", name, "year", year, "months", monthly, "total", total.view("year", String.valueOf(year)),
                "years", years.entrySet().stream().map(e -> e.getValue().view("year", e.getKey())).toList(),
                "shops", shops.entrySet().stream().map(e -> e.getValue().view("name", e.getKey())).toList(),
                "types", typesOf(name, typesSet()), "typesSetByYou", typesSet().containsKey(plain(name)),
                "typesSuggested", FoodTypes.of(name));
    }

    // ---------------------------------------------------------------- online identification

    /** Only these shops' products are looked up: the database covers food, and other buys stay private. */
    private static final Set<String> GROCERS = Set.of(
            "tesco", "lidl", "waitrose", "iceland", "asda", "sainsbury", "aldi", "morrisons");

    /** Everyday grocery words. A name containing one is understood well enough to stay offline. */
    private static final String EVERYDAY = "milk bread egg butter cheese yoghurt yogurt cream rice flour sugar "
            + "salt oil pasta noodle sauce soup bean lentil chickpea cereal oat honey jam coffee tea juice water "
            + "cola squash wine beer biscuit cake cookie chocolate crisp nut crackers pizza bagel roll wrap "
            + "chicken beef pork lamb turkey ham bacon sausage mince fish salmon tuna cod prawn "
            + "apple banana orange lemon lime grape pear plum peach mango melon watermelon pineapple avocado "
            + "berry strawberry raspberry blueberry kiwi date coconut tomato potato onion garlic ginger carrot "
            + "pepper chilli cucumber lettuce spinach cabbage cauliflower broccoli mushroom courgette aubergine "
            + "pea corn leek celery coriander mint herb spice curry paneer tofu hummus salad vegetable fruit "
            + "frozen organic detergent soap shampoo toothpaste tissue towel foil bleach nappy";

    /** Words that mean nothing on their own, so they cannot make a name familiar. */
    private static final Set<String> FILLER = Set.of("pint", "pack", "large", "small", "medium", "extra", "free",
            "range", "fresh", "value", "white", "whole", "mixed", "original", "with", "country", "west");

    /** Everyday words plus every word in a name you or the app have already settled. */
    private Set<String> familiar() {
        Set<String> out = new HashSet<>(Arrays.asList(EVERYDAY.split(" ")));
        for (var r : db.rows("SELECT name FROM product_names UNION SELECT name FROM product_checks "
                + "WHERE status IN ('you', 'auto') UNION SELECT chosen FROM product_checks WHERE chosen <> ''"))
            for (String word : plain((String) r.values().iterator().next()).split(" "))
                if (word.length() >= 4 && !FILLER.contains(word)) out.add(single(word));
        return out;
    }

    /** Plurals count as the same word. */
    static String single(String word) {
        if (word.endsWith("ies") && word.length() > 4) return word.substring(0, word.length() - 3) + "y";
        if (word.endsWith("oes")) return word.substring(0, word.length() - 2);
        return word.endsWith("s") && word.length() > 3 ? word.substring(0, word.length() - 1) : word;
    }

    /** True if any word matches a familiar one, allowing one misread letter in longer words. */
    private static boolean isFamiliar(String name, Set<String> familiar) {
        for (String raw : plain(name).split(" ")) {
            String word = single(raw);
            if (FILLER.contains(word)) continue;
            if (familiar.contains(word)) return true;
            if (word.length() >= 5 && familiar.stream().anyMatch(k -> k.length() >= 5 && distance(word, k) <= 1))
                return true;
        }
        return false;
    }

    /** A grocery product with nothing familiar in its name, not yet looked up; or null. */
    public String nextToCheck() {
        Set<String> done = new HashSet<>();
        for (var r : db.rows("SELECT key FROM product_checks")) done.add((String) r.get("key"));
        for (var r : db.rows("SELECT name FROM product_names")) done.add(plain((String) r.get("name")));
        Set<String> familiar = familiar();
        for (Bought b : all())
            if (GROCERS.contains(b.shop().toLowerCase(Locale.UK)) && plain(b.product()).length() >= 3
                    && !done.contains(plain(b.product())) && !isFamiliar(b.product(), familiar)) return b.product();
        return null;
    }

    /**
     * Records what was found. A name is changed without asking only when it has at least three
     * words and exactly one result contains all of them; anything less certain is put to you.
     */
    public void checked(String name, List<String> suggestions) {
        Set<String> words = words(name);
        boolean same = suggestions.stream().anyMatch(s -> plain(s).equals(plain(name)));
        List<String> containing = suggestions.stream().filter(s -> words(s).containsAll(words)).distinct().toList();
        String chosen = "", status = same ? "auto" : "ask";
        if (!same && words.size() >= 3 && containing.size() == 1) {
            chosen = containing.get(0);
            status = "auto";
            rename(name, chosen);
        }
        db.run("INSERT OR REPLACE INTO product_checks (key, name, status, chosen, suggestions) VALUES (?, ?, ?, ?, ?)",
                plain(name), name, status, chosen, Json.write(suggestions));
    }

    private static Set<String> words(String name) {
        return new HashSet<>(Arrays.asList(plain(name).split(" ")));
    }

    /** Products still waiting for you to say what they are. */
    public List<Map<String, Object>> toConfirm() {
        List<Map<String, Object>> out = db.rows(
                "SELECT name, suggestions FROM product_checks WHERE status = 'ask' ORDER BY name LIMIT 100");
        // Anything that has since become familiar is no longer asked about.
        Set<String> familiar = familiar();
        out.removeIf(row -> isFamiliar((String) row.get("name"), familiar));
        for (var row : out) row.put("suggestions", Json.parse((String) row.get("suggestions")));
        return out;
    }

    public List<Map<String, Object>> autoNamed() {
        return db.rows("SELECT name, chosen FROM product_checks WHERE status = 'auto' AND chosen <> '' ORDER BY name");
    }

    /** Your answer: the exact product, or the same name to keep it as it is. */
    public void confirm(String name, String exact) {
        if (!plain(name).equals(plain(exact))) rename(name, exact);
        db.run("UPDATE product_checks SET status = 'you' WHERE key = ?", plain(name));
    }

    public void undoAuto(String name) {
        db.run("DELETE FROM product_names WHERE key = ?", plain(name));
        db.run("UPDATE product_checks SET status = 'ask', chosen = '' WHERE key = ?", plain(name));
    }

    /** Treats one product name as another, for spelling differences and misread letters. */
    public void rename(String from, String to) {
        String target = Store.mask(to == null ? "" : to);
        if (plain(from).isEmpty() || plain(target).isEmpty() || target.length() > 60)
            throw new IllegalArgumentException("Give a name of up to 60 characters.");
        // Anything already pointing at the old name follows it.
        for (var r : db.rows("SELECT key, name FROM product_names"))
            if (plain((String) r.get("name")).equals(plain(from)))
                db.run("UPDATE product_names SET name = ? WHERE key = ?", target, r.get("key"));
        db.run("INSERT OR REPLACE INTO product_names (key, name) VALUES (?, ?)", plain(from), target);
        // Food types you set follow the new name, unless it already has its own
        db.run("INSERT OR IGNORE INTO product_types (key, types) SELECT ?, types FROM product_types WHERE key = ?",
                plain(target), plain(from));
    }
}
