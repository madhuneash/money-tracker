package spend.money;

import java.io.IOException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Holidays: what each one cost, by kind, against an optional budget. A payment abroad during a trip is part of it by
 * itself; one at home never is unless you say so, and what you say about a payment is never changed. Nothing here
 * alters the payments, their categories or the monthly figures. The phone keeps to the same rules (core/Trips.kt).
 */
public final class Trips {
    /** What a payment on a trip was for: its key and its name. */
    public static final Map<String, String> KINDS = new LinkedHashMap<>();
    static {
        KINDS.put("flights", "Flights");
        KINDS.put("hotel", "Hotels");
        KINDS.put("food", "Food & drink");
        KINDS.put("transport", "Local transport");
        KINDS.put("activities", "Activities");
        KINDS.put("shopping", "Shopping");
        KINDS.put("other", "Other");
    }

    /** Looked for in this order: "hotel restaurant" is a hotel, "uber eats" food. */
    private static final Map<String, Pattern> WORDS = new LinkedHashMap<>();
    static {
        word("food", "uber ?\\*? ?eats");
        word("flights", "airlines?|airways|ryanair|easyjet|jet2|wizz ?air|lufthansa|emirates|klm|air india|indigo|vueling|flights?|skyscanner");
        word("hotel", "hotels?|hostel|booking\\.com|airbnb|agoda|expedia|marriott|hilton|ibis|novotel|premier inn|travelodge|resort|guest ?house|vrbo|oyo");
        word("transport", "uber|bolt|taxi|cab|lyft|grab|ola|metro|bus|coach|tram|rail|railway|train|trainline|ferry|car hire|car rental|rent ?a ?car|hertz|avis|europcar|sixt|parking|petrol|fuel|shell|esso|bp|airport express");
        word("activities", "museum|gallery|tours?|zoo|aquarium|theme park|disneyland|getyourguide|viator|cinema|theatre|castle|cathedral|cable car|ski|diving|safari|attractions?");
        word("food", "restaurant|ristorante|cafe|caf[eéÉ]|coffee|bar|pub|pizza|pizzeria|trattoria|bakery|boulangerie|bistro|grill|kitchen|mcdonald'?s?|burger|kfc|starbucks|costa|supermarket|spar|carrefour|lidl|aldi|billa");
        word("shopping", "duty ?free|souvenirs?|gifts?|outlet|mall|zara|h&m|primark|ikea|market");
    }
    /** The currency amount HSBC prints for a payment abroad: "EUR 110.00 @ 1.1000". */
    private static final Pattern RATE = Pattern.compile("\\b([A-Z]{3}) ([\\d,]+\\.\\d\\d) ?@");
    private static final Pattern LAST_WORD = Pattern.compile("\\b([A-Z]{3})$");
    private static final Set<String> COUNTRIES = new HashSet<>(), CURRENCIES = new HashSet<>();
    static {
        for (String c : Locale.getISOCountries()) COUNTRIES.add(Locale.of("", c).getISO3Country());
        for (Currency c : Currency.getAvailableCurrencies()) CURRENCIES.add(c.getCurrencyCode());
    }
    private static final int LATE = 3; // days a bank may take to date a payment made on the last day
    private static final long LARGEST = 100_000_000_00L;

    private final Store store;
    private final Database db;

    Trips(Store store, Database db) {
        this.store = store;
        this.db = db;
    }

    private static void word(String kind, String words) {
        WORDS.merge(kind + WORDS.size(), Pattern.compile("(?<![a-z])(" + words + ")(?![a-z])", Pattern.CASE_INSENSITIVE), (a, b) -> a);
    }

    public static void createTables(Database db) {
        // One taken away stays, marked as removed, so a sync does not bring it back; the newer change wins.
        db.run("CREATE TABLE IF NOT EXISTS trips (id TEXT PRIMARY KEY, name TEXT NOT NULL, first TEXT NOT NULL, last TEXT NOT NULL, "
                + "budget INTEGER NOT NULL, limits TEXT NOT NULL, removed INTEGER NOT NULL, changed TEXT NOT NULL)");
        // What you said about a payment: the trip it is part of ('' = none) and what it was for ('' = as suggested).
        db.run("CREATE TABLE IF NOT EXISTS trip_payments (transaction_id TEXT PRIMARY KEY, trip TEXT NOT NULL, kind TEXT NOT NULL, changed TEXT NOT NULL)");
        // What the shop charged, in hundredths, where the statement prints it apart from the payee.
        db.run("CREATE TABLE IF NOT EXISTS foreign_amounts (transaction_id TEXT PRIMARY KEY, currency TEXT NOT NULL, amount INTEGER NOT NULL)");
    }

    // ---------------------------------------------------------------- rules shared with the phone

    /** An amount in another currency, in hundredths. */
    public record Money(String currency, long amount) {}

    /** The foreign amount a payee's line holds, or null. */
    public static Money foreignIn(String description, Country home) {
        Matcher m = RATE.matcher(description);
        while (m.find())
            if (CURRENCIES.contains(m.group(1)) && !m.group(1).equals(home.currency))
                return new Money(m.group(1), Math.round(Double.parseDouble(m.group(2).replace(",", "")) * 100));
        return null;
    }

    /** Monzo ends a card payment's line with the shop's country: "CAFE INNSBRUCK AUT". */
    public static boolean abroad(String account, String description, Country home) {
        if (foreignIn(description, home) != null) return true;
        Matcher m = LAST_WORD.matcher(description);
        // Not a bank transfer, whose line ends with whatever its sender wrote.
        return account.equals("Monzo") && home == Country.UK && !description.contains("Reference:") && m.find() && COUNTRIES.contains(m.group(1)) && !m.group(1).equals("GBR");
    }

    /** What a payment was probably for, from its payee, then from its category. */
    public static String guess(String description, String category) {
        for (var w : WORDS.entrySet()) if (w.getValue().matcher(description).find()) return w.getKey().replaceAll("\\d+$", "");
        return switch (category) {
            case "Eating out", "Groceries", "Food" -> "food";
            case "Transport" -> "transport";
            case "Entertainment" -> "activities";
            case "Shopping", "Electronics & home", "Beauty" -> "shopping";
            default -> "other";
        };
    }

    /**
     * How a payment of [pence] divides: "hotel" is all one kind, "hotel:30000,flights:20000" a booking for both.
     * If the amount has changed since, the first kind takes the difference.
     */
    public static Map<String, Long> parts(String kind, long pence) {
        Map<String, Long> out = new LinkedHashMap<>();
        if (!kind.contains(":")) {
            out.put(KINDS.containsKey(kind) ? kind : "other", pence);
            return out;
        }
        long sum = 0;
        for (String part : kind.split(",")) {
            String[] p = part.split(":");
            long share = Long.parseLong(p[1]);
            out.merge(p[0], share, Long::sum);
            sum += share;
        }
        out.merge(out.keySet().iterator().next(), pence - sum, Long::sum);
        return out;
    }

    private static final Pattern SPLIT = Pattern.compile("[a-z]+:\\d{1,11}(,[a-z]+:\\d{1,11})*");

    /** "" or one kind, or a split into kinds. Also how a trip's limits are written. */
    private static String checked(String kind) {
        if (kind.isEmpty() || KINDS.containsKey(kind)) return kind;
        if (!SPLIT.matcher(kind).matches()) throw new IllegalArgumentException("Choose what it was for.");
        for (String part : kind.split(","))
            if (!KINDS.containsKey(part.split(":")[0])) throw new IllegalArgumentException("Choose what it was for.");
        return kind;
    }

    // ---------------------------------------------------------------- changing

    /** [id] empty makes a new trip. [budget] 0 is none; [limits] such as "hotel:60000,food:30000", or empty. */
    String save(String id, String name, String first, String last, long budget, String limits) {
        String clean = Store.mask(name == null ? "" : name);
        if (clean.isEmpty() || clean.length() > 40) throw new IllegalArgumentException("Give the trip a name of up to 40 letters.");
        LocalDate from = LocalDate.parse(first), to = LocalDate.parse(last);
        if (to.isBefore(from)) throw new IllegalArgumentException("The last day is before the first.");
        if (from.plusYears(1).isBefore(to)) throw new IllegalArgumentException("A trip can be up to a year long.");
        if (budget < 0) throw new IllegalArgumentException("A budget cannot be negative.");
        if (budget > LARGEST) throw new IllegalArgumentException("That budget is too large.");
        if (!limits.isEmpty() && !limits.contains(":")) throw new IllegalArgumentException("Enter an amount for each limit.");
        for (var t : live())
            if (!t.get("id").equals(id) && ((String) t.get("name")).equalsIgnoreCase(clean)) throw new IllegalArgumentException("You already have a trip called " + clean + ".");
        if (!id.isEmpty() && live().stream().noneMatch(t -> t.get("id").equals(id))) throw new IllegalArgumentException("Unknown trip.");
        String key = id.isEmpty() ? Store.hash("trip|" + clean + "|" + System.nanoTime()) : id;
        put(key, clean, from.toString(), to.toString(), budget, checked(limits), false, Store.now());
        return key;
    }

    void remove(String id) {
        var t = live().stream().filter(x -> x.get("id").equals(id)).findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown trip."));
        put(id, (String) t.get("name"), (String) t.get("first"), (String) t.get("last"), 0, "", true, Store.now());
    }

    /** [trip]: an id, "" for no trip, or null to leave it to the app again. */
    void setPayments(List<?> ids, String trip, String kind) {
        if (ids.isEmpty() || ids.size() > 500) throw new IllegalArgumentException("Choose some payments.");
        if (trip != null && !trip.isEmpty() && live().stream().noneMatch(t -> t.get("id").equals(trip))) throw new IllegalArgumentException("Unknown trip.");
        String what = checked(kind);
        for (Object o : ids) {
            if (!(o instanceof String id) || !(db.value("SELECT pence FROM transactions WHERE id = ?", id) instanceof Long pence))
                throw new IllegalArgumentException("Unknown payment.");
            if (what.contains(":") && sum(what) != Math.abs(pence))
                throw new IllegalArgumentException("The amounts do not add up to " + store.money(Math.abs(pence)) + ".");
            putPayment(id, trip == null ? AUTO : trip, what, Store.now());
        }
    }

    /** Left to the app again; kept as a row so that a sync carries it. */
    private static final String AUTO = "auto";

    private static long sum(String split) {
        long n = 0;
        for (String part : split.split(",")) n += Long.parseLong(part.split(":")[1]);
        return n;
    }

    private void put(String id, String name, String first, String last, long budget, String limits, boolean removed, String changed) {
        db.run("INSERT INTO trips (id, name, first, last, budget, limits, removed, changed) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET "
                + "name = excluded.name, first = excluded.first, last = excluded.last, budget = excluded.budget, limits = excluded.limits, "
                + "removed = excluded.removed, changed = excluded.changed WHERE excluded.changed > trips.changed",
                id, name, first, last, budget, limits, removed ? 1 : 0, changed);
    }

    private void putPayment(String id, String trip, String kind, String changed) {
        db.run("INSERT INTO trip_payments (transaction_id, trip, kind, changed) VALUES (?, ?, ?, ?) ON CONFLICT (transaction_id) DO UPDATE SET "
                + "trip = excluded.trip, kind = excluded.kind, changed = excluded.changed WHERE excluded.changed > trip_payments.changed", id, trip, kind, changed);
    }

    void putForeign(String id, String currency, long amount) {
        db.run("INSERT OR IGNORE INTO foreign_amounts (transaction_id, currency, amount) VALUES (?, ?, ?)", id, currency, amount);
    }

    /** A waiting bill swapped for its bank payment hands over what was said about it. */
    void moved(String from, String to) {
        for (var p : db.rows("SELECT trip, kind FROM trip_payments WHERE transaction_id = ?", from))
            if (db.number("SELECT COUNT(*) FROM trip_payments WHERE transaction_id = ?", to) == 0)
                putPayment(to, (String) p.get("trip"), (String) p.get("kind"), Store.now());
        db.run("DELETE FROM trip_payments WHERE transaction_id = ?", from);
        db.run("DELETE FROM foreign_amounts WHERE transaction_id = ?", from);
    }

    // ---------------------------------------------------------------- reading

    private List<Map<String, Object>> live() {
        return db.rows("SELECT id, name, first, last, budget, limits FROM trips WHERE removed = 0 ORDER BY first DESC, name");
    }

    /** The trip a payment abroad on this day belongs to: one it falls in, else one that ended just before. */
    static String tripOn(List<Map<String, Object>> trips, LocalDate day) {
        String late = null;
        for (var t : trips) {
            LocalDate first = LocalDate.parse((String) t.get("first")), last = LocalDate.parse((String) t.get("last"));
            if (!day.isBefore(first) && !day.isAfter(last)) return (String) t.get("id");
            if (late == null && day.isAfter(last) && !day.isAfter(last.plusDays(LATE))) late = (String) t.get("id");
        }
        return late;
    }

    /** Every trip, newest first, with its payments, what they add up to by kind, and payments to ask about. */
    List<Map<String, Object>> list() {
        List<Map<String, Object>> trips = live();
        if (trips.isEmpty()) return trips;
        Map<String, Map<String, Object>> said = new HashMap<>(), abroad = new HashMap<>();
        for (var r : db.rows("SELECT transaction_id AS id, trip, kind FROM trip_payments")) said.put((String) r.get("id"), r);
        for (var r : db.rows("SELECT transaction_id AS id, currency, amount FROM foreign_amounts")) abroad.put((String) r.get("id"), r);
        Set<Object> regular = new HashSet<>();
        for (Object o : store.recurring()) regular.add(((Map<?, ?>) o).get("name"));
        Set<Object> known = new HashSet<>();
        for (var t : trips) {
            known.add(t.get("id"));
            t.put("payments", new ArrayList<>());
            t.put("maybe", new ArrayList<>());
        }
        for (var p : db.rows("SELECT id, date, description, account, category, pence, pence - counted AS refunded FROM spend_lines WHERE kind = 'spend' ORDER BY date DESC, id")) {
            String description = (String) p.get("description");
            LocalDate day = LocalDate.parse((String) p.get("date"));
            Map<String, Object> s = said.get(p.get("id")), f = abroad.get(p.get("id"));
            Money printed = f == null ? foreignIn(description, store.country) : new Money((String) f.get("currency"), (Long) f.get("amount"));
            boolean away = printed != null || abroad((String) p.get("account"), description, store.country);
            // A payment put on a trip since removed is left to the app again.
            boolean mine = s != null && !AUTO.equals(s.get("trip")) && ("".equals(s.get("trip")) || known.contains(s.get("trip")));
            String here = tripOn(trips, day), trip = mine ? (String) s.get("trip") : away ? here : null;
            if (trip == null || trip.isEmpty()) {
                if (mine || here == null || away || (Long) p.get("pence") >= 0 || regular.contains(description)) continue;
                var t = byId(trips, here);
                if (day.isAfter(LocalDate.parse((String) t.get("last")))) continue;
                list(t, "maybe").add(p);
            } else list(byId(trips, trip), "payments").add(p);
            String kind = s == null ? "" : (String) s.get("kind");
            p.put("kind", kind.isEmpty() ? guess(description, (String) p.get("category")) : kind);
            p.put("guessed", kind.isEmpty());
            p.put("byYou", mine);
            if (printed != null) p.put("foreign", Store.map("currency", printed.currency(), "amount", printed.amount()));
        }
        for (var t : trips) total(t);
        return trips;
    }

    /** How a payment on a trip divides, less what was given back of it. */
    private static Map<String, Long> kept(Map<String, Object> p) {
        return less(parts((String) p.get("kind"), -(Long) p.get("pence")), -(Long) p.get("refunded"));
    }

    /** Takes [back] off the parts, the first of them first. */
    public static Map<String, Long> less(Map<String, Long> parts, long back) {
        Map<String, Long> out = new LinkedHashMap<>();
        for (var e : parts.entrySet()) {
            long off = back > 0 ? Math.min(back, e.getValue()) : back;
            back -= off;
            out.put(e.getKey(), e.getValue() - off);
        }
        return out;
    }

    private void total(Map<String, Object> t) {
        Map<String, long[]> sums = new LinkedHashMap<>();
        for (String k : KINDS.keySet()) sums.put(k, new long[2]);
        long spent = 0, withdrawn = 0, typed = 0;
        for (var p : list(t, "payments")) {
            long pence = (Long) p.get("refunded") - (Long) p.get("pence");
            spent += pence;
            if ("Cash".equals(p.get("category"))) withdrawn += pence;
            else if ("Cash".equals(p.get("account"))) typed += pence;
            for (var part : kept(p).entrySet()) {
                sums.get(part.getKey())[0] += part.getValue();
                sums.get(part.getKey())[1]++;
            }
        }
        Map<String, Long> limits = ((String) t.get("limits")).isEmpty() ? Map.of() : parts((String) t.get("limits"), sum((String) t.get("limits")));
        t.put("spent", spent);
        t.put("kinds", KINDS.entrySet().stream().map(k -> Store.map("key", k.getKey(), "name", k.getValue(), "pence", sums.get(k.getKey())[0],
                "payments", sums.get(k.getKey())[1], "limit", limits.getOrDefault(k.getKey(), 0L))).toList());
        // Cash taken out and what it was spent on would count twice.
        t.put("cashTwice", withdrawn > 0 && typed > 0);
    }

    private static Map<String, Object> byId(List<Map<String, Object>> trips, String id) {
        return trips.stream().filter(t -> t.get("id").equals(id)).findFirst().orElseThrow();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> t, String key) {
        return (List<Map<String, Object>>) t.get(key);
    }

    // ---------------------------------------------------------------- the assistant

    /** Words of a question that do not name a trip. */
    private static final Set<String> FILLER = Set.of("my", "the", "our", "trip", "holiday", "vacation", "to", "in", "of", "a");

    /** For the assistant: every trip in short, or one by its name, or only what it cost for one kind. */
    Map<String, Object> answer(String name, String kind) {
        List<Map<String, Object>> trips = list();
        if (trips.isEmpty()) return Store.map("trips", trips, "note", "No trips have been added. The owner adds them on the Trips page.");
        if (name.isBlank()) return Store.map("trips", trips.stream().map(this::brief).toList());
        List<String> words = Arrays.stream(name.toLowerCase(Locale.UK).split("[^\\p{L}\\d]+")).filter(w -> !w.isEmpty() && !FILLER.contains(w)).toList();
        List<Map<String, Object>> found = trips.stream().filter(t -> ((String) t.get("name")).equalsIgnoreCase(name.strip())).toList();
        if (found.isEmpty()) found = trips.stream().filter(t -> !words.isEmpty() && words.stream().allMatch(((String) t.get("name")).toLowerCase(Locale.UK)::contains)).toList();
        if (found.size() != 1) return Store.map("note", found.isEmpty() ? "No trip has that name. Ask the owner which of these they mean."
                : "More than one trip fits. Ask the owner which they mean.", "trips", (found.isEmpty() ? trips : found).stream().map(this::brief).toList());
        Map<String, Object> t = found.getFirst(), out = brief(t);
        List<Map<String, Object>> shown = new ArrayList<>();
        long total = 0;
        for (var p : list(t, "payments")) {
            Map<String, Long> parts = kept(p);
            if (!kind.isEmpty() && !parts.containsKey(kind)) continue;
            long part = kind.isEmpty() ? (Long) p.get("refunded") - (Long) p.get("pence") : parts.get(kind);
            total += part;
            Map<String, Object> line = Store.map("date", p.get("date"), "payee", p.get("description"), "amount", store.money(part),
                    "for", String.join(" and ", parts.keySet().stream().map(KINDS::get).toList()));
            if (p.get("foreign") instanceof Map<?, ?> f && parts.size() == 1) line.put("charged_abroad", f.get("currency") + String.format(Locale.UK, " %,.2f", (Long) f.get("amount") / 100.0));
            shown.add(line);
        }
        if (!kind.isEmpty()) {
            out.put("asked_for", KINDS.get(kind));
            out.put("total_for_it", store.money(total));
            if (shown.isEmpty()) out.put("note", "Nothing on this trip is marked as " + KINDS.get(kind) + ". Say so; do not guess an amount.");
        }
        out.put("payments", shown.stream().limit(50).toList());
        if (shown.size() > 50) out.put("more_payments", shown.size() - 50);
        return out;
    }

    private Map<String, Object> brief(Map<String, Object> t) {
        long spent = (Long) t.get("spent"), budget = (Long) t.get("budget");
        Map<String, Object> out = Store.map("trip", t.get("name"), "from", t.get("first"), "to", t.get("last"),
                "days", ChronoUnit.DAYS.between(LocalDate.parse((String) t.get("first")), LocalDate.parse((String) t.get("last"))) + 1, "spent", store.money(spent));
        if (budget > 0) {
            out.put("budget", store.money(budget));
            out.put(spent > budget ? "over_budget_by" : "left_in_budget", store.money(Math.abs(budget - spent)));
        }
        List<Object> kinds = new ArrayList<>();
        for (Object o : (List<?>) t.get("kinds")) {
            Map<?, ?> k = (Map<?, ?>) o;
            if ((Long) k.get("pence") == 0 && (Long) k.get("limit") == 0) continue;
            Map<String, Object> line = Store.map("for", k.get("name"), "spent", store.money((Long) k.get("pence")));
            if ((Long) k.get("limit") > 0) line.put("limit", store.money((Long) k.get("limit")));
            kinds.add(line);
        }
        out.put("by_kind", kinds);
        int maybe = list(t, "maybe").size();
        if (maybe > 0) out.put("not_counted", maybe + " payments made at home in those dates are not counted; the owner can add any that belong on the Trips page.");
        return out;
    }

    // ---------------------------------------------------------------- phone sync

    /** Takes the phone's trips and choices, the newer change winning. An odd one is skipped. */
    void merge(Map<?, ?> sent) {
        for (Object o : rows(sent, "trips"))
            if (o instanceof Map<?, ?> t && t.get("id") instanceof String id && Store.syncId(id) && t.get("name") instanceof String name && !name.isBlank() && name.length() <= 40
                    && t.get("first") instanceof String first && day(first) && t.get("last") instanceof String last && day(last) && last.compareTo(first) >= 0
                    && t.get("budget") instanceof Long budget && budget >= 0 && budget <= LARGEST && t.get("limits") instanceof String limits && fits(limits)
                    && stamp(t.get("changed")))
                put(id, Store.mask(name), first, last, budget, limits, Boolean.TRUE.equals(t.get("removed")), (String) t.get("changed"));
        for (Object o : rows(sent, "payments"))
            if (o instanceof Map<?, ?> p && p.get("id") instanceof String id && Store.syncId(id) && p.get("trip") instanceof String trip
                    && (trip.isEmpty() || trip.equals(AUTO) || Store.syncId(trip)) && p.get("kind") instanceof String kind && fits(kind) && stamp(p.get("changed")))
                putPayment(id, trip, kind, (String) p.get("changed"));
        for (Object o : rows(sent, "foreign"))
            if (o instanceof Map<?, ?> f && f.get("id") instanceof String id && Store.syncId(id) && f.get("currency") instanceof String currency
                    && currency.matches("[A-Z]{3}") && f.get("amount") instanceof Long amount && amount > 0 && amount <= LARGEST * 100)
                putForeign(id, currency, amount);
    }

    private static List<?> rows(Map<?, ?> sent, String key) {
        List<?> l = sent.get(key) instanceof List<?> x ? x : List.of();
        if (l.size() > 20_000) throw new IllegalArgumentException("Too much to sync at once.");
        return l;
    }

    private static boolean day(String s) {
        try { LocalDate.parse(s); return true; } catch (java.time.DateTimeException e) { return false; }
    }

    private static boolean fits(String kind) {
        try { checked(kind); return true; } catch (IllegalArgumentException e) { return false; }
    }

    private static boolean stamp(Object s) {
        return s instanceof String x && x.matches("20\\d\\d-[0-9T:.Z-]{6,30}");
    }

    Map<String, Object> forPhone() {
        return Store.map("trips", db.rows("SELECT id, name, first, last, budget, limits, removed, changed FROM trips").stream()
                        .peek(t -> t.put("removed", (Long) t.get("removed") != 0)).toList(),
                "payments", db.rows("SELECT transaction_id AS id, trip, kind, changed FROM trip_payments"),
                "foreign", db.rows("SELECT transaction_id AS id, currency, amount FROM foreign_amounts"));
    }
}
