package spend.money;

import java.time.Instant;
import java.time.YearMonth;
import java.util.*;

/**
 * Monthly spending limits per category. A budget covers a run of months: one month, twelve when it
 * repeats, or no end at all when set on the dashboard or phone. Removing one keeps a "removed" mark
 * with the time, so the phone's older copy does not bring it back at the next sync.
 */
public final class Budgets {
    public static final int REPEAT_MONTHS = 12;
    private static final String MONTH = "\\d{4}-(0[1-9]|1[0-2])";

    private final Database db;
    private final Country country;

    public Budgets(Database db, Country country) {
        this.country = country;
        this.db = db;
    }

    /** Columns added after the first layout. A new database gets them from the schema. */
    public static void addColumns(Database db) {
        List<Map<String, Object>> columns = db.rows("PRAGMA table_info(budgets)");
        if (columns.isEmpty()) return; // created later with the full layout
        for (String column : List.of("first_month TEXT", "last_month TEXT", "recurring INTEGER NOT NULL DEFAULT 1",
                "changed TEXT NOT NULL DEFAULT ''")) {
            String name = column.split(" ")[0];
            if (columns.stream().noneMatch(c -> name.equals(c.get("name"))))
                db.run("ALTER TABLE budgets ADD COLUMN " + column);
        }
    }

    /** SQL for "budget b applies in the month given twice as parameters". */
    public static String activeIn(String b) {
        return b + ".pence > 0 AND (" + b + ".first_month IS NULL OR " + b + ".first_month <= ?) AND ("
                + b + ".last_month IS NULL OR " + b + ".last_month >= ?)";
    }

    // ------------------------------------------------------------ changes

    /** From the dashboard or phone: a new budget has no end; an existing one keeps its months. */
    public void setStanding(long categoryId, long pence, YearMonth now) {
        if (pence < 0) throw new IllegalArgumentException("A budget cannot be negative.");
        Map<String, Object> current = current(categoryId, now);
        if (pence == 0) {
            if (current != null) write(categoryId, 0, null, null, true);
        } else if (current != null) {
            db.run("UPDATE budgets SET pence = ?, changed = ? WHERE category_id = ?", pence, stamp(), categoryId);
        } else {
            write(categoryId, pence, null, null, true);
        }
    }

    public Map<String, Object> add(long categoryId, String category, long pence, boolean recurring, YearMonth start, YearMonth now) {
        positive(pence);
        if (start.isBefore(now)) throw new IllegalArgumentException("A budget cannot start in a month that has passed.");
        Map<String, Object> current = current(categoryId, start);
        if (current != null || upcoming(categoryId, start) != null)
            throw new IllegalArgumentException(category + " already has a budget. Use update_budget to change it, or remove_budget first.");
        YearMonth last = recurring ? start.plusMonths(REPEAT_MONTHS - 1) : start;
        write(categoryId, pence, start.toString(), last.toString(), recurring);
        return describe(category, row(categoryId), now);
    }

    public Map<String, Object> update(long categoryId, String category, long pence, YearMonth now) {
        positive(pence);
        if (current(categoryId, now) == null && upcoming(categoryId, now) == null)
            throw new IllegalArgumentException(category + " has no budget to update. Use add_budget.");
        db.run("UPDATE budgets SET pence = ?, changed = ? WHERE category_id = ?", pence, stamp(), categoryId);
        return describe(category, row(categoryId), now);
    }

    /** Adds months after the last one. A budget that has already ended starts again this month. */
    public Map<String, Object> extend(long categoryId, String category, int months, YearMonth now) {
        if (months < 1 || months > 24) throw new IllegalArgumentException("Extend by 1 to 24 months.");
        Map<String, Object> b = row(categoryId);
        if (b == null || (Long) b.get("pence") == 0) throw new IllegalArgumentException(category + " has no budget to extend.");
        if (b.get("last_month") == null) throw new IllegalArgumentException(category + "'s budget has no end date, so it needs no extending.");
        YearMonth last = YearMonth.parse((String) b.get("last_month"));
        String first = (String) b.get("first_month");
        if (last.isBefore(now)) {
            first = now.toString();
            last = now.plusMonths(months - 1);
        } else {
            last = last.plusMonths(months);
        }
        db.run("UPDATE budgets SET first_month = ?, last_month = ?, recurring = 1, changed = ? WHERE category_id = ?",
                first, last.toString(), stamp(), categoryId);
        return describe(category, row(categoryId), now);
    }

    public void remove(long categoryId, String category, YearMonth now) {
        if (current(categoryId, now) == null && upcoming(categoryId, now) == null)
            throw new IllegalArgumentException(category + " has no budget to remove.");
        write(categoryId, 0, null, null, true);
    }

    private void write(long categoryId, long pence, String first, String last, boolean recurring) {
        db.run("INSERT OR REPLACE INTO budgets (category_id, pence, first_month, last_month, recurring, changed) "
                + "VALUES (?, ?, ?, ?, ?, ?)", categoryId, pence, first, last, recurring ? 1 : 0, stamp());
    }

    private static void positive(long pence) {
        if (pence <= 0) throw new IllegalArgumentException("A budget must be more than £0. To stop one, remove it.");
        if (pence > 100_000_000) throw new IllegalArgumentException("That budget is too large.");
    }

    private static String stamp() {
        return Instant.now().toString();
    }

    // ------------------------------------------------------------ reading

    private Map<String, Object> row(long categoryId) {
        List<Map<String, Object>> r = db.rows("SELECT * FROM budgets WHERE category_id = ?", categoryId);
        return r.isEmpty() ? null : r.getFirst();
    }

    private Map<String, Object> current(long categoryId, YearMonth month) {
        List<Map<String, Object>> r = db.rows("SELECT * FROM budgets b WHERE b.category_id = ? AND " + activeIn("b"),
                categoryId, month.toString(), month.toString());
        return r.isEmpty() ? null : r.getFirst();
    }

    private Map<String, Object> upcoming(long categoryId, YearMonth month) {
        List<Map<String, Object>> r = db.rows("SELECT * FROM budgets WHERE category_id = ? AND pence > 0 AND first_month > ?",
                categoryId, month.toString());
        return r.isEmpty() ? null : r.getFirst();
    }

    /** Spending in a month for a category and its subcategories, refunds taken off. */
    public long spent(String category, YearMonth month) {
        return -db.number("SELECT SUM(counted) FROM spend_lines WHERE month = ? AND kind = 'spend' "
                + "AND (category = ? OR parent = ?)", month.toString(), category, category);
    }

    /** Budgets that are running or still to start, with this month's use. */
    public List<Map<String, Object>> list(YearMonth now) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (var b : db.rows("SELECT c.name, b.* FROM budgets b JOIN categories c ON c.id = b.category_id "
                + "WHERE b.pence > 0 AND (b.last_month IS NULL OR b.last_month >= ?) ORDER BY c.name", now.toString()))
            out.add(describe((String) b.get("name"), b, now));
        return out;
    }

    private Map<String, Object> describe(String category, Map<String, Object> b, YearMonth now) {
        long pence = (Long) b.get("pence"), spent = spent(category, now);
        String first = (String) b.get("first_month"), last = (String) b.get("last_month");
        boolean running = (first == null || first.compareTo(now.toString()) <= 0) && (last == null || last.compareTo(now.toString()) >= 0);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("category", category);
        out.put("per_month", country.money(pence));
        out.put("from", first == null ? "no start" : first);
        out.put("to", last == null ? "no end" : last);
        out.put("repeats_monthly", last == null || !last.equals(first));
        if (running) {
            out.put("spent_this_month", country.money(spent));
            out.put(spent > pence ? "over_by" : "left_this_month", country.money(Math.abs(pence - spent)));
        }
        return out;
    }

    /**
     * What the owner should hear about: budgets gone over this month, ones close to their limit, and
     * repeating ones ending this month or next (or that ended last month), to ask about extending.
     */
    public List<String> notices(YearMonth now) {
        List<String> out = new ArrayList<>();
        String m = now.toString();
        for (var b : db.rows("SELECT c.name, b.* FROM budgets b JOIN categories c ON c.id = b.category_id "
                + "WHERE " + activeIn("b") + " ORDER BY c.name", m, m)) {
            String name = (String) b.get("name");
            long pence = (Long) b.get("pence"), spent = spent(name, now);
            if (spent > pence)
                out.add(name + " is over budget this month: " + country.money(spent) + " spent against " + country.money(pence)
                        + ", over by " + country.money(spent - pence) + ".");
            else if (spent * 10 >= pence * 9)
                out.add(name + " has used " + Math.round(100.0 * spent / pence) + "% of its " + country.money(pence)
                        + " budget this month; " + country.money(pence - spent) + " left.");
        }
        for (var b : db.rows("SELECT c.name, b.* FROM budgets b JOIN categories c ON c.id = b.category_id "
                + "WHERE b.pence > 0 AND b.recurring = 1 AND b.last_month IS NOT NULL AND b.last_month <> b.first_month "
                + "AND b.last_month BETWEEN ? AND ? ORDER BY c.name", now.minusMonths(1).toString(), now.plusMonths(1).toString())) {
            String name = (String) b.get("name"), last = (String) b.get("last_month");
            String when = last.equals(m) ? "ends this month" : last.compareTo(m) < 0 ? "ended last month" : "ends next month";
            out.add(name + "'s " + country.money((Long) b.get("pence")) + " monthly budget " + when + " (" + last
                    + "). Ask the owner whether to extend it.");
        }
        return out;
    }

    // ------------------------------------------------------------ phone sync

    /** Every budget, removed ones included, for the phone to copy. */
    public List<Map<String, Object>> all() {
        return db.rows("SELECT c.name AS category, b.pence, b.first_month AS \"first\", b.last_month AS \"last\", "
                + "b.recurring, b.changed FROM budgets b JOIN categories c ON c.id = b.category_id ORDER BY c.name");
    }

    /** The phone's budgets: the one changed last wins. */
    public void merge(long categoryId, Map<?, ?> phone) {
        if (!(phone.get("pence") instanceof Long pence) || pence < 0 || pence > 100_000_000
                || !(phone.get("changed") instanceof String changed) || changed.length() > 40) return;
        String first = month(phone.get("first")), last = month(phone.get("last"));
        Map<String, Object> mine = row(categoryId);
        if (mine != null && changed.compareTo((String) mine.get("changed")) <= 0) return;
        db.run("INSERT OR REPLACE INTO budgets (category_id, pence, first_month, last_month, recurring, changed) "
                + "VALUES (?, ?, ?, ?, ?, ?)", categoryId, pence, first, last,
                Boolean.FALSE.equals(phone.get("recurring")) || Long.valueOf(0).equals(phone.get("recurring")) ? 0 : 1, changed);
    }

    /** A budget from a phone without months: added only if this category never had one. */
    public void mergeOld(long categoryId, long pence) {
        db.run("INSERT OR IGNORE INTO budgets (category_id, pence) VALUES (?, ?)", categoryId, pence);
    }

    private static String month(Object o) {
        return o instanceof String s && s.matches(MONTH) ? s : null;
    }
}
