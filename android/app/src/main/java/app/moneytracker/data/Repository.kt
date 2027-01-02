package app.moneytracker.data

import android.content.ContentValues
import android.content.Context
import app.moneytracker.core.*
import net.zetetic.database.sqlcipher.SQLiteDatabase
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * The encrypted database. Opened only with the key from [app.moneytracker.security.Vault], and closed
 * when the app locks. Holds transactions and your settings; never statements, photos or screenshots.
 */
/** One country's data. The UK file also holds the app's own settings, such as the laptop pairing. */
class Repository private constructor(private val db: SQLiteDatabase, val country: Country) {

    companion object {
        const val AWAITING = "Awaiting statement" // a bill's payment until its statement is imported
        const val GIFT_ACCOUNT = GiftCards.ACCOUNT // paid with a gift card; linked to its card
        private const val GIFT_CARDS = "gift.cards" // the laptop's gift cards at the last sync (JSON)
        private const val REFUNDS = "refunds" // what you said gave back what: refund to payment, when, and each one's day and amount (JSON)
        private const val GIFT_NOT_BACK = "gift.notBack" // payments the laptop was told were not for a gift card (JSON)
        private const val GIFT_ACTIONS = "gift.actions" // changes made here, sent at the next sync (JSON)
        private const val SYNCED_IMPORT = "import.synced" // the last import the laptop has taken
        private const val ITEMS_EDITED = "items.edited" // payments whose items were corrected here since the last sync (JSON)
        private const val SAVINGS_START = "savings.start" // savings from before the first statement: "pence changed"; optional
        // Raise it with every new table or column: without that, only new installs get them.
        private const val VERSION = 16 // 16: shapes of statements; 15: chats; 2: deleted (for sync); 3: bills and money off per item; 4: budget months; 5: openings; 6: subcategories; 7: part gift card; 8: layouts; 9: order dates; 10: corrected dates; 11: rule changes (for sync); 12: trips

        fun open(context: Context, key: ByteArray, country: Country = Country.UK): Repository {
            System.loadLibrary("sqlcipher")
            val file = File(context.noBackupFilesDir, country.file)
            val db = SQLiteDatabase.openDatabase(file.path, key, null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.CREATE_IF_NECESSARY, null, null)
            // Deleted rows are overwritten, not just marked free.
            db.rawQuery("PRAGMA secure_delete = ON", emptyArray<String>()).close()
            db.rawQuery("PRAGMA cipher_memory_security = ON", emptyArray<String>()).close()
            return Repository(db, country).also { it.migrate() }
        }

        /** Whether the database was ever created; a PIN without one is a setup that stopped part-way. */
        fun exists(context: Context, country: Country = Country.UK) = File(context.noBackupFilesDir, country.file).exists()

        /** The database layout this app writes; a backup from a newer app is refused. */
        val version: Int get() = VERSION

        /** Puts a country's database from a backup in place, as it was. */
        fun restore(context: Context, country: Country, bytes: ByteArray) {
            for (end in listOf("", "-journal", "-wal", "-shm")) File(context.noBackupFilesDir, country.file + end).delete()
            File(context.noBackupFilesDir, country.file).writeBytes(bytes)
        }

        /** Erases every country's data. */
        fun delete(context: Context) {
            for (c in Country.entries) for (end in listOf("", "-journal", "-wal", "-shm"))
                File(context.noBackupFilesDir, c.file + end).delete()
        }
    }

    fun close() = db.close()

    /** The database file as it stands, still encrypted. Nothing can be written while it is read. */
    fun copy(context: Context): ByteArray {
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", emptyArray<String>()).use { it.moveToFirst() }
        db.beginTransaction()
        try { return File(context.noBackupFilesDir, country.file).readBytes() } finally { db.endTransaction() }
    }

    private fun migrate() {
        if (db.version >= VERSION) return
        val before = db.version
        db.beginTransaction()
        try {
            db.execSQL("""CREATE TABLE IF NOT EXISTS transactions (
                id TEXT PRIMARY KEY, date TEXT NOT NULL, account TEXT NOT NULL, description TEXT NOT NULL,
                pence INTEGER NOT NULL, category TEXT NOT NULL, note TEXT NOT NULL DEFAULT '',
                manual INTEGER NOT NULL DEFAULT 0, paired TEXT, source TEXT NOT NULL, import_id INTEGER)""")
            db.execSQL("CREATE INDEX IF NOT EXISTS transactions_date ON transactions(date)")
            db.execSQL("CREATE TABLE IF NOT EXISTS rules (keyword TEXT PRIMARY KEY, category TEXT NOT NULL)")

            db.execSQL("CREATE TABLE IF NOT EXISTS budgets (category TEXT PRIMARY KEY, pence INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS categories (name TEXT PRIMARY KEY)")
            // File names are not kept: they often contain account numbers.
            db.execSQL("""CREATE TABLE IF NOT EXISTS imports (id INTEGER PRIMARY KEY AUTOINCREMENT, at TEXT NOT NULL,
                kind TEXT NOT NULL, account TEXT NOT NULL, rows INTEGER NOT NULL, added INTEGER NOT NULL)""")
            db.execSQL("""CREATE TABLE IF NOT EXISTS items (id INTEGER PRIMARY KEY AUTOINCREMENT,
                transaction_id TEXT NOT NULL, name TEXT NOT NULL, quantity INTEGER NOT NULL, pence INTEGER NOT NULL)""")
            db.execSQL("CREATE TABLE IF NOT EXISTS settings (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
            // Payments typed in here and deleted, so the laptop deletes its copy at the next sync.
            db.execSQL("CREATE TABLE IF NOT EXISTS deleted (id TEXT PRIMARY KEY)")
            // 3: money off per item, and bills read from photos that still need a payment. Photos are not kept.
            val hasSaved = db.rawQuery("PRAGMA table_info(items)", emptyArray<String>()).use { c ->
                var found = false
                while (c.moveToNext()) if (c.getString(1) == "saved") found = true
                found
            }
            if (!hasSaved) db.execSQL("ALTER TABLE items ADD COLUMN saved INTEGER NOT NULL DEFAULT 0")
            db.execSQL("""CREATE TABLE IF NOT EXISTS bills (id TEXT PRIMARY KEY, shop TEXT NOT NULL, date TEXT NOT NULL,
                total INTEGER NOT NULL, tender TEXT NOT NULL, items TEXT NOT NULL, note TEXT NOT NULL)""")
            // 4: the months a budget covers, and when it was last changed so the newer of the phone's and
            // laptop's copies wins. A removed budget stays as 0 so it is not brought back by the other side.
            val budgetColumns = db.rawQuery("PRAGMA table_info(budgets)", emptyArray<String>()).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(1)) }
            }
            for ((name, type) in listOf("first_month" to "TEXT", "last_month" to "TEXT",
                    "recurring" to "INTEGER NOT NULL DEFAULT 1", "changed" to "TEXT NOT NULL DEFAULT ''"))
                if (name !in budgetColumns) db.execSQL("ALTER TABLE budgets ADD COLUMN $name $type")
            // 5: each account's balance before its earliest statement that prints one.
            db.execSQL("CREATE TABLE IF NOT EXISTS openings (account TEXT PRIMARY KEY, date TEXT NOT NULL, pence INTEGER NOT NULL)")
            // 6: subcategories, one level deep as on the laptop; Bills starts with electricity, gas, water...
            val categoryColumns = db.rawQuery("PRAGMA table_info(categories)", emptyArray<String>()).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(1)) }
            }
            if ("parent" !in categoryColumns) db.execSQL("ALTER TABLE categories ADD COLUMN parent TEXT")
            for (name in Categories.billSubcategories(country))
                db.execSQL("INSERT OR IGNORE INTO categories (name, parent) VALUES (?, ?)", arrayOf<Any>(name, Categories.BILLS))
            // 7: what a gift card paid of a waiting bill, when the rest was paid another way.
            val billColumns = db.rawQuery("PRAGMA table_info(bills)", emptyArray<String>()).use { c ->
                buildSet { while (c.moveToNext()) add(c.getString(1)) }
            }
            if ("gift" !in billColumns) db.execSQL("ALTER TABLE bills ADD COLUMN gift INTEGER NOT NULL DEFAULT 0")
            // 8: kinds of statement learned: whose account each is, and nothing about its contents. One forgotten
            // stays without an account, so a sync does not bring it back; the newer change wins.
            db.execSQL("CREATE TABLE IF NOT EXISTS layouts (key TEXT PRIMARY KEY, account TEXT NOT NULL, auto INTEGER NOT NULL, changed TEXT NOT NULL)")
            // 16: how to read a kind the app cannot make out alone (core/Shape.kt).
            if (db.rawQuery("PRAGMA table_info(layouts)", emptyArray<String>()).use { c -> generateSequence { if (c.moveToNext()) c.getString(1) else null }.none { it == "shape" } })
                db.execSQL("ALTER TABLE layouts ADD COLUMN shape TEXT NOT NULL DEFAULT ''")
            // 9: when the bills on a payment were ordered, if not on the bank's date, how many bills it paid, and
            // the gift card payment ("part") that paid the rest of the bill.
            db.execSQL("CREATE TABLE IF NOT EXISTS bill_orders (transaction_id TEXT PRIMARY KEY, dates TEXT NOT NULL, bills INTEGER NOT NULL, part TEXT NOT NULL, changed TEXT NOT NULL)")
            // 10: dates you corrected, and when, so the newer of the laptop's and this phone's wins.
            db.execSQL("CREATE TABLE IF NOT EXISTS payment_dates (transaction_id TEXT PRIMARY KEY, date TEXT NOT NULL, changed TEXT NOT NULL)")
            // 11: rules made or removed here since the last sync.
            db.execSQL("CREATE TABLE IF NOT EXISTS rule_changes (keyword TEXT PRIMARY KEY, removed INTEGER NOT NULL)")
            // 12: trips; what was said about a payment (its trip, "" for none, and what it was for); and what a shop
            // abroad charged. A trip taken away stays, marked as removed, so a sync does not bring it back.
            db.execSQL("CREATE TABLE IF NOT EXISTS trips (id TEXT PRIMARY KEY, name TEXT NOT NULL, first TEXT NOT NULL, last TEXT NOT NULL, " +
                "budget INTEGER NOT NULL, limits TEXT NOT NULL, removed INTEGER NOT NULL, changed TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS trip_payments (transaction_id TEXT PRIMARY KEY, trip TEXT NOT NULL, kind TEXT NOT NULL, changed TEXT NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS foreign_amounts (transaction_id TEXT PRIMARY KEY, currency TEXT NOT NULL, amount INTEGER NOT NULL)")
            // 13: shops you corrected, as for dates.
            db.execSQL("CREATE TABLE IF NOT EXISTS payment_shops (transaction_id TEXT PRIMARY KEY, shop TEXT NOT NULL, changed TEXT NOT NULL)")
            // 14: which model read a waiting bill, and why that is not proved, so trying it again never adds it without you.
            for (column in listOf("read_by", "unsure"))
                if (column !in billColumns) db.execSQL("ALTER TABLE bills ADD COLUMN $column TEXT NOT NULL DEFAULT ''")
            // 15: conversations on the Ask tab.
            db.execSQL("CREATE TABLE IF NOT EXISTS chats (id TEXT PRIMARY KEY, title TEXT NOT NULL, changed TEXT NOT NULL, said TEXT NOT NULL)")
            db.version = VERSION
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        // Payments filed under Bills by the built-in rules move to its new subcategories.
        // So do payments to people that a rule from an earlier version made gift cards.
        if (before in 1 until 6 || giftRules().isNotEmpty()) transaction { refresh() }
    }

    private inline fun <T> transaction(work: () -> T): T {
        db.beginTransaction()
        try {
            return work().also { db.setTransactionSuccessful() }
        } finally {
            db.endTransaction()
        }
    }

    // ------------------------------------------------------------ reading

    fun entries(): List<Entry> = db.rawQuery(
        """SELECT id, date, account, description, pence, category, note, manual, paired, source,
            (SELECT dates FROM bill_orders o WHERE o.transaction_id = t.id AND EXISTS (SELECT 1 FROM items i WHERE i.transaction_id = t.id))
            FROM transactions t ORDER BY date DESC, id""",
        emptyArray<String>()).use { c ->
        buildList {
            while (c.moveToNext()) add(Entry(c.getString(0), LocalDate.parse(c.getString(1)), c.getString(2), c.getString(3),
                c.getLong(4), c.getString(5), c.getString(6), c.getInt(7) == 1, !c.isNull(8), c.getString(9) == "manual",
                ordered = c.getString(10).orEmpty().split(",").filter { it.isNotEmpty() }.map(LocalDate::parse)))
        }
    }

    /** One bill ordered on the bank's own date needs no note of it. */
    private fun putOrder(payment: String, dates: List<String>, bills: Int) {
        val paid = db.rawQuery("SELECT date FROM transactions WHERE id = ?", arrayOf(payment)).use { if (it.moveToFirst()) it.getString(0) else "" }
        var all = dates.toSortedSet().joinToString(",")
        val before = order(payment)
        if (bills == 1 && all == paid) {
            if (before == null) return
            all = ""
        }
        putOrder(payment, all, bills, before?.third.orEmpty(), now())
    }

    private fun now() = java.time.Instant.now().truncatedTo(ChronoUnit.MILLIS).toString()

    /** Dates, number of bills and gift card part noted for a payment. */
    private fun order(payment: String): Triple<String, Int, String>? =
        db.rawQuery("SELECT dates, bills, part FROM bill_orders WHERE transaction_id = ?", arrayOf(payment))
            .use { if (it.moveToFirst()) Triple(it.getString(0), it.getInt(1), it.getString(2)) else null }

    /** Notes that the gift card payment [gift] paid the rest of the bill on [payment]. */
    /** Whether part of this bill was noted as paid by gift card. */
    private fun partOf(payment: String): Boolean = order(payment)?.third.orEmpty().isNotEmpty()

    private fun putPart(payment: String, gift: String) {
        val before = order(payment)
        if (payment.isNotEmpty() && before?.third != gift) putOrder(payment, before?.first.orEmpty(), before?.second ?: 1, gift, now())
    }

    private fun putOrder(payment: String, dates: String, bills: Int, part: String, changed: String) =
        db.execSQL("INSERT INTO bill_orders (transaction_id, dates, bills, part, changed) VALUES (?, ?, ?, ?, ?) ON CONFLICT (transaction_id) DO UPDATE SET " +
            "dates = excluded.dates, bills = excluded.bills, part = excluded.part, changed = excluded.changed WHERE excluded.changed >= bill_orders.changed",
            arrayOf<Any>(payment, dates, bills, part, changed))

    private fun ordersJson() = org.json.JSONArray().also { list ->
        db.rawQuery("SELECT transaction_id, dates, bills, part, changed FROM bill_orders", emptyArray<String>()).use { c ->
            while (c.moveToNext()) list.put(org.json.JSONObject().put("transaction_id", c.getString(0)).put("dates", c.getString(1))
                .put("bills", c.getInt(2)).put("part", c.getString(3)).put("changed", c.getString(4)))
        }
    }

    /** The payment for several bills, or a bill part paid by gift card, that this one is already part of. */
    private fun joinedWith(shop: String, date: String, items: List<BillItem>): String? =
        db.rawQuery("""SELECT t.id FROM bill_orders o JOIN transactions t ON t.id = o.transaction_id
            WHERE t.account <> ? AND (o.bills > 1 OR o.part <> '') AND (instr(o.dates, ?) > 0 OR o.dates = '' AND t.date = ?)
              AND instr(replace(lower(t.description), 'amzn', 'amazon'), ?) > 0""",
            arrayOf(AWAITING, date, date, GiftCards.shopWord(shop))).use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            .firstOrNull { Orders.holds(itemsOf(it), items.map { i -> i.copy(name = mask(i.name).take(60)) }) }

    fun categories(): List<String> {
        val own = db.rawQuery("SELECT name FROM categories ORDER BY name", emptyArray<String>()).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        return (Categories.all(country) + own).distinct()
    }

    /** Each subcategory and the category it is under. */
    fun parents(): Map<String, String> = db.rawQuery("SELECT name, parent FROM categories WHERE parent IS NOT NULL", emptyArray<String>())
        .use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }

    /**
     * A new category made here, under [parent] if one is given (one level deep, spending only). An
     * existing one is left as it is. It reaches the laptop at the next sync.
     */
    fun addCategory(name: String, parent: String?): String = transaction {
        val clean = name.trim().replace(Regex("\\s+"), " ")
        require(clean.length in 2..40 && clean.any { it.isLetterOrDigit() }) { "A category name needs 2 to 40 letters or numbers." }
        val existing = categories().firstOrNull { it.equals(clean, ignoreCase = true) }
        if (existing != null) return@transaction existing
        val top = parent?.takeIf { it.isNotBlank() }
        if (top != null) {
            require(top in categories() && top !in Categories.NOT_SPENDING && top != Categories.OTHER) { "Choose a spending category to put it under." }
            require(top !in parents()) { "Only one level of subcategories is allowed." }
        }
        db.execSQL("INSERT INTO categories (name, parent) VALUES (?, ?)", arrayOf<Any?>(clean, top))
        clean
    }

    /** Rules that make every payment to a person or an ordinary shop a gift card. */
    private fun giftRules() = rules().filter { (keyword, category) -> category == Categories.GIFT_CARDS && !Categories.giftShop(keyword) }.keys

    fun rules(): Map<String, String> = db.rawQuery("SELECT keyword, category FROM rules ORDER BY keyword", emptyArray<String>())
        .use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }

    /** Budgets running or still to start; removed ones are left out. */
    fun budgetList(): List<Budget> = db.rawQuery(
        "SELECT category, pence, first_month, last_month FROM budgets WHERE pence > 0 ORDER BY category", emptyArray<String>()
    ).use { c ->
        buildList {
            while (c.moveToNext()) add(Budget(c.getString(0), c.getLong(1), month(c.getString(2)), month(c.getString(3))))
        }
    }

    /** The budgets that apply this month. */
    fun budgets(): Map<String, Long> = YearMonth.now().let { now ->
        budgetList().filter { it.covers(now) }.associate { it.category to it.pence }
    }

    private fun month(s: String?): YearMonth? = s?.let { runCatching { YearMonth.parse(it) }.getOrNull() }

    data class Import(val at: String, val kind: String, val account: String, val rows: Int, val added: Int)

    fun imports(): List<Import> = db.rawQuery("SELECT at, kind, account, rows, added FROM imports ORDER BY id DESC LIMIT 50",
        emptyArray<String>()).use { c ->
        buildList { while (c.moveToNext()) add(Import(c.getString(0), c.getString(1), c.getString(2), c.getInt(3), c.getInt(4))) }
    }

    /** The latest transaction date per account, for statement reminders. */
    fun lastDates(): Map<String, LocalDate> = db.rawQuery(
        "SELECT account, MAX(date) FROM transactions WHERE source <> 'manual' GROUP BY account", emptyArray<String>())
        .use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), LocalDate.parse(c.getString(1))) } }

    /**
     * Remembers an account's balance before a statement starting on [date]; an earlier statement's wins.
     * A credit card never starts with money, so such a figure is not taken, and one already here gives way.
     */
    fun opening(account: String, date: LocalDate, pence: Long) {
        if (!Ledger.counts(app.moneytracker.core.Opening(account, date, pence))) return
        db.execSQL("INSERT INTO openings (account, date, pence) VALUES (?, ?, ?) ON CONFLICT (account) " +
            "DO UPDATE SET date = excluded.date, pence = excluded.pence WHERE excluded.date < openings.date " +
            "OR (openings.pence > 0 AND openings.account LIKE '%credit card%')",
            arrayOf<Any>(account.take(40), date.toString(), pence))
    }

    fun openings(): List<app.moneytracker.core.Opening> =
        db.rawQuery("SELECT account, date, pence FROM openings ORDER BY account", emptyArray<String>()).use { c ->
            buildList { while (c.moveToNext()) add(app.moneytracker.core.Opening(c.getString(0), LocalDate.parse(c.getString(1)), c.getLong(2))) }
        }.filter(Ledger::counts)

    /** A kind of statement learned. [auto]: the next one is imported without asking. */
    data class Layout(val key: String, val account: String, val auto: Boolean)

    fun layouts(): List<Layout> = db.rawQuery("SELECT key, account, auto FROM layouts WHERE account <> '' ORDER BY account, key", emptyArray<String>())
        .use { c -> buildList { while (c.moveToNext()) add(Layout(c.getString(0), c.getString(1), c.getInt(2) == 1)) } }

    fun layout(key: String): Layout? = if (key.isEmpty()) null else layouts().firstOrNull { it.key == key }

    /** The shapes worked out so far and not forgotten, newest first. */
    fun shapes(): List<String> = db.rawQuery("SELECT DISTINCT shape FROM layouts WHERE shape <> '' AND account <> '' ORDER BY changed DESC LIMIT 100", emptyArray<String>())
        .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }

    fun saveLayout(key: String, account: String, auto: Boolean, shape: String = "") {
        if (key.isNotEmpty()) putLayout(key, accountName(account), auto, java.time.Instant.now().truncatedTo(ChronoUnit.MILLIS).toString(), shape)
    }

    private fun accountName(name: String): String = mask(name).also { require(it.length in 1..40) { "Give the account a name of up to 40 characters." } }

    fun forgetLayout(key: String) = putLayout(key, "", false, java.time.Instant.now().truncatedTo(ChronoUnit.MILLIS).toString())

    private fun putLayout(key: String, account: String, auto: Boolean, changed: String, shape: String = "") =
        db.execSQL("INSERT INTO layouts (key, account, auto, changed, shape) VALUES (?, ?, ?, ?, ?) ON CONFLICT (key) DO UPDATE SET " +
            "account = excluded.account, auto = excluded.auto, changed = excluded.changed, " +
            "shape = CASE WHEN excluded.shape = '' THEN layouts.shape ELSE excluded.shape END WHERE excluded.changed > layouts.changed",
            arrayOf<Any>(key, account, if (auto) 1 else 0, changed, shape))

    private fun layoutsJson() = org.json.JSONArray().also { list ->
        db.rawQuery("SELECT key, account, auto, changed, shape FROM layouts", emptyArray<String>()).use { c ->
            while (c.moveToNext()) list.put(org.json.JSONObject().put("key", c.getString(0)).put("account", c.getString(1))
                .put("auto", c.getInt(2)).put("changed", c.getString(3)).put("shape", c.getString(4)))
        }
    }

    fun lastImport(): Long = db.rawQuery("SELECT COALESCE(MAX(id), 0) FROM imports", emptyArray<String>()).use { it.moveToFirst(); it.getLong(0) }

    /** Takes out everything one file added. Once the laptop has the payments too, it would only send them back. */
    fun removeImport(id: Long): Int = transaction {
        require(id > (setting(SYNCED_IMPORT)?.toLongOrNull() ?: 0)) { "Your laptop already has these payments, so they can't be undone here." }
        val account = db.rawQuery("SELECT account FROM imports WHERE id = ?", arrayOf(id.toString())).use { if (it.moveToFirst()) it.getString(0) else null }
        requireNotNull(account) { "That import has already been undone." }
        db.execSQL("DELETE FROM items WHERE transaction_id IN (SELECT id FROM transactions WHERE import_id = ?)", arrayOf<Any>(id))
        val gone = db.delete("transactions", "import_id = ?", arrayOf(id.toString()))
        db.execSQL("DELETE FROM imports WHERE id = ?", arrayOf<Any>(id))
        // With none of its payments left, the account's starting balance must not count as money either.
        db.execSQL("DELETE FROM openings WHERE account = ? AND NOT EXISTS (SELECT 1 FROM transactions WHERE account = ?)", arrayOf<Any>(account, account))
        refresh()
        gone
    }

    fun setting(key: String): String? = db.rawQuery("SELECT value FROM settings WHERE key = ?", arrayOf(key))
        .use { c -> if (c.moveToFirst()) c.getString(0) else null }

    fun setSetting(key: String, value: String?) {
        if (value == null) db.execSQL("DELETE FROM settings WHERE key = ?", arrayOf<Any>(key))
        else db.execSQL("INSERT OR REPLACE INTO settings (key, value) VALUES (?, ?)", arrayOf<Any>(key, value))
    }

    /** Savings you already had before your first statement; 0 when you have not said, which is the usual case. */
    fun savingsStart(): Long = savingsStartParts()?.first ?: 0

    private fun savingsStartParts(): Pair<Long, String>? = setting(SAVINGS_START)?.split(' ')
        ?.let { p -> p.getOrNull(0)?.toLongOrNull()?.let { it to p.getOrElse(1) { "" } } }

    /** 0 takes it away again. It is kept as 0, with when, so a sync does not bring the old one back. */
    fun setSavingsStart(pence: Long) = putSavingsStart(pence, java.time.Instant.now().toString())

    private fun putSavingsStart(pence: Long, changed: String) {
        require(pence >= 0) { "Enter an amount of zero or more." }
        require(pence <= 100_000_000_000L) { "That amount is too large." }
        if (changed > (savingsStartParts()?.second ?: "")) setSetting(SAVINGS_START, "$pence $changed")
    }

    // ------------------------------------------------------------ changing

    /**
     * The bank's payments already held, by [paymentKey]: rows from statements, CSVs and the laptop, but not
     * payments typed in here or bills waiting for a statement. [account] limits it to one account.
     */
    private fun bankRows(account: String?): Map<String, Set<String>> {
        val held = HashMap<String, MutableSet<String>>()
        db.rawQuery("SELECT id, account, date, pence FROM transactions WHERE source <> 'manual'" + (if (account == null) "" else " AND account = ?"),
            if (account == null) emptyArray() else arrayOf(account)).use { c ->
            while (c.moveToNext()) held.getOrPut(paymentKey(c.getString(1), c.getString(2), c.getLong(3))) { HashSet() } += c.getString(0)
        }
        return held
    }

    /**
     * Returns how many rows were new. Importing the same or an overlapping statement again adds nothing, and
     * neither does a statement in another layout for payments already imported (see [repeats]).
     */
    fun add(account: String, rows: List<Row>, kind: String): Int = transaction {
        val ids = idsFor(account, rows)
        val repeats = repeats(bankRows(account), rows.map { paymentKey(account, it.date.toString(), it.pence) }, ids)
        var added = 0
        db.execSQL("INSERT INTO imports (at, kind, account, rows, added) VALUES (?, ?, ?, ?, 0)",
            arrayOf<Any>(LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS).toString(), kind, account, rows.size))
        val importId = db.rawQuery("SELECT last_insert_rowid()", emptyArray<String>()).use { it.moveToFirst(); it.getLong(0) }
        for ((r, id) in rows.zip(ids)) {
            if (id in repeats) continue
            // Also for one already held, so importing an old statement again fills these in.
            r.foreign?.let { putForeign(id, it) }
            val description = mask(r.description).take(300)
            val values = ContentValues().apply {
                put("id", id); put("date", r.date.toString()); put("account", account); put("description", description)
                put("pence", r.pence); put("category", Categories.OTHER); put("source", kind); put("import_id", importId)
            }
            if (db.insertWithOnConflict("transactions", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE) != -1L) added++
        }
        db.execSQL("UPDATE imports SET added = ? WHERE id = ?", arrayOf<Any>(added, importId))
        refresh()
        retryBills() // a new statement may hold the payment a waiting bill needs
        added
    }

    /** A payment you typed in yourself, such as cash. */
    fun addManual(date: LocalDate, account: String, description: String, pence: Long, category: String, note: String): String =
        transaction {
            val id = sha("manual|${System.nanoTime()}|$description|$pence")
            val values = ContentValues().apply {
                put("id", id); put("date", date.toString()); put("account", account.ifBlank { "Cash" })
                put("description", mask(description.ifBlank { category }).take(300)); put("pence", pence); put("category", category)
                put("note", mask(note)); put("manual", 1); put("source", "manual")
            }
            db.insertOrThrow("transactions", null, values)
            ensureCategory(category)
            id
        }

    /** Only payments you typed in can be deleted; statement rows would come back on the next import. */
    fun deleteManual(id: String) = transaction {
        // Only a payment typed in here is removed, and only then is the laptop told to forget it.
        if (db.delete("transactions", "id = ? AND source = 'manual'", arrayOf(id)) > 0) {
            forgetTrip(id)
            db.execSQL("DELETE FROM items WHERE transaction_id = ?", arrayOf<Any>(id))
            db.execSQL("INSERT OR IGNORE INTO deleted (id) VALUES (?)", arrayOf<Any>(id))
        }
    }

    // ------------------------------------------------------------ bills and items

    /** [status]: saved, already or review. [payment]: the one it is on. */
    /** [waiting]: the id of a bill kept for you to check. */
    data class BillResult(val status: String, val note: String, val payment: String = "", val waiting: String = "")

    data class Pending(val id: String, val draft: BillDraft, val note: String)

    data class Candidate(val id: String, val date: String, val account: String, val description: String, val pence: Long)

    fun itemsOf(transactionId: String): List<BillItem> =
        db.rawQuery("SELECT name, quantity, pence, saved FROM items WHERE transaction_id = ? ORDER BY id", arrayOf(transactionId)).use { c ->
            buildList { while (c.moveToNext()) add(BillItem(c.getString(0), c.getInt(1), c.getLong(2), c.getLong(3))) }
        }

    /** Bills paid part by gift card, by the id of the other part. */
    fun giftParts(): Map<String, GiftPart> {
        val listed = db.rawQuery("SELECT transaction_id, SUM(pence) FROM items GROUP BY transaction_id", emptyArray<String>())
            .use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getLong(1)) } }
        val noted = db.rawQuery("SELECT transaction_id, part FROM bill_orders WHERE part <> ''", emptyArray<String>())
            .use { c -> buildMap { while (c.moveToNext()) put(c.getString(0), c.getString(1)) } }
        val all = entries()
        return if (all.none { it.account == GIFT_ACCOUNT }) emptyMap() else GiftCards.parts(all, listed, giftCards(), noted)
    }

    /** Ids of payments that have items, for showing a mark on them. */
    fun withItems(): Set<String> = db.rawQuery("SELECT DISTINCT transaction_id FROM items", emptyArray<String>())
        .use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }

    fun setItems(transactionId: String, items: List<BillItem>) = transaction { replaceItems(transactionId, items) }

    /**
     * Items corrected or removed by hand. The payment is remembered until the next sync, which tells the
     * laptop to take this list in place of its own, so the correction is not undone.
     */
    fun editItems(transactionId: String, items: List<BillItem>) = transaction {
        replaceItems(transactionId, items)
        setSetting(ITEMS_EDITED, org.json.JSONArray((editedItems() + transactionId).distinct()).toString())
    }

    private fun editedItems(): List<String> = runCatching {
        org.json.JSONArray(setting(ITEMS_EDITED) ?: "[]").let { a -> (0 until a.length()).map { a.getString(it) } }
    }.getOrDefault(emptyList())

    private fun replaceItems(transactionId: String, items: List<BillItem>) {
        db.execSQL("DELETE FROM items WHERE transaction_id = ?", arrayOf<Any>(transactionId))
        for (i in items.take(100)) db.execSQL("INSERT INTO items (transaction_id, name, quantity, pence, saved) VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any>(transactionId, mask(i.name).take(60), i.quantity.coerceIn(1, 999), i.pence, i.saved.coerceAtLeast(0)))
    }

    /**
     * Saves a bill against its payment only when there is no doubt: same shop, the bill's total paid
     * from a day before to four days after, and exactly one such payment. Otherwise it waits for you
     * to check, and is tried again after each import or sync. Paid by gift card, it is added as a "Gift card"
     * payment, which is linked to its card on the laptop.
     */
    fun saveBill(draft: BillDraft): BillResult = transaction {
        // Nothing priced and no total: not a receipt. Keeping it would only leave an empty bill to check.
        // One whose prices are too faint can still be filled in by you, when its shop, date and payment were read.
        if (draft.items.isEmpty() && draft.total <= 0 && (draft.shop.isEmpty() || draft.date.isEmpty() || draft.tender.isEmpty()))
            return@transaction BillResult("error", "No receipt could be read. Try again with the whole bill flat, in focus and well lit.")
        val result = match(draft)
        when {
            // Read again, a bill whose two parts were not joined before is joined now.
            result.payment.isNotEmpty() -> result.copy(note = result.note + giftPart(draft, result.payment))
            result.status != "review" -> result
            // Not proved: it waits for you, with the reason, however complete it looks.
            draft.unsure.isNotEmpty() -> ("Read by ${draft.readBy}, but ${draft.unsure}. Please check it.").let { result.copy(note = it, waiting = keepBill(draft, it)) }
            awaitable(draft, result.note) -> {
                val id = addAwaiting(draft)
                // With other waiting bills it may add up to a payment the bank already has.
                val waits = draft.tender !in listOf("cash", "gift")
                val together = if (waits) joinWaiting()[id] else null
                val covered = if (waits && together == null && draft.gift == 0L) coverByGift()[id] else null
                val joined = together ?: covered
                if (joined != null) refresh()
                val to = joined?.let { real -> entries().firstOrNull { it.id == real } }
                BillResult("saved", when {
                    to != null && covered != null -> "Matched to the ${to.account} payment on ${to.date}. The other ${Money.format(draft.total + to.pence)} is counted as paid by gift card."
                    to != null -> "Matched, with your other ${draft.shop} bills, to the ${to.account} payment on ${to.date}."
                    draft.tender == "cash" -> "Added to your payments as cash."
                    draft.tender == "gift" -> "Added to your payments as paid by \"$GIFT_ACCOUNT\". Link it to its card on the laptop, under Gift cards."
                    else -> "Added to your payments as \"$AWAITING\". It is matched to the bank's payment when the statement is imported."
                } + giftPart(draft, joined ?: id))
            }
            else -> result.copy(waiting = keepBill(draft, result.note))
        }
    }

    /**
     * A bill that can stand as a payment of its own: date, shop and total read, and not one where several
     * bank payments fit (you choose).
     */
    private fun awaitable(b: BillDraft, note: String) = b.date.isNotEmpty() && b.shop.isNotBlank() && b.total > 0
        && !note.startsWith("More than one") && runCatching { LocalDate.parse(b.date) }.isSuccess

    /**
     * The part of a bill paid by gift card, put on the card of exactly its value if there is one. The bill's items
     * stay with the other part, and the two are listed as one payment ([giftParts]). They are kept apart because
     * the bank's statement has only its own part. Returns a sentence saying so, or nothing without such a part.
     */
    private fun giftPart(b: BillDraft, main: String): String {
        if (b.gift <= 0) return ""
        val day = LocalDate.parse(b.date)
        val worth = giftCards().flatMap { it.uses }.groupBy { it.paymentId }.mapValues { (_, uses) -> uses.sumOf { it.value } }
        entries().firstOrNull { it.account == GIFT_ACCOUNT && it.date == day && (worth[it.id] ?: -it.pence) == b.gift && it.description == mask(b.shop).take(300) }?.let {
            val apart = main !in giftParts()
            putPart(main, it.id)
            refresh()
            return if (apart) " The ${Money.format(b.gift)} paid by gift card is now part of it." else ""
        }
        // The laptop gives the same id, so a bill read on both is counted once.
        val id = sha("bill-payment|${b.shop}|${b.date}|${b.gift}|0")
        // The same, with its shop corrected since.
        if (id == main || db.rawQuery("SELECT 1 FROM payment_shops WHERE transaction_id = ?", arrayOf(id)).use { it.moveToFirst() }) return ""
        val values = ContentValues().apply {
            put("id", id); put("date", day.toString())
            put("account", GIFT_ACCOUNT); put("description", mask(b.shop).take(300))
            put("pence", -b.gift); put("category", Categories.OTHER); put("manual", 0); put("source", "manual")
        }
        db.execSQL("DELETE FROM deleted WHERE id = ?", arrayOf<Any>(id)) // removed before, and now read again
        db.insertWithOnConflict("transactions", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        putPart(main, id)
        val card = GiftCards.exact(giftCards(), b.shop, day, b.gift)
        if (card != null) queue(GiftAction("link", card = card.id, payment = id))
        refresh()
        return " ${Money.format(b.gift)} of it was paid by gift card" + if (card != null) ", taken from your card of that value." else ". It is counted in your gift card total."
    }

    /**
     * The bill as a payment of its own, so the spending shows now. Paid in cash it is final. Paid by gift
     * card it is a "Gift card" payment at its full value, until the laptop links it to its card. Otherwise
     * it is "Awaiting statement" and is swapped for the bank's payment when that arrives ([resolveAwaiting]).
     */
    private fun addAwaiting(b: BillDraft): String {
        // Read again after its date or shop was corrected to this one: it is the same bill.
        db.rawQuery("SELECT t.id FROM (SELECT transaction_id FROM payment_dates UNION SELECT transaction_id FROM payment_shops) d JOIN transactions t ON t.id = d.transaction_id WHERE t.date = ? AND t.description = ? AND t.pence = ?",
            arrayOf(b.date, mask(b.shop).take(300), (-b.due).toString())).use { if (it.moveToFirst()) return it.getString(0) }
        val id = sha("bill-payment|${b.shop}|${b.date}|${b.total}|${b.items.size}")
        val values = ContentValues().apply {
            put("id", id); put("date", LocalDate.parse(b.date).toString())
            put("account", when (b.tender) { "cash" -> "Cash"; "gift" -> GIFT_ACCOUNT; else -> AWAITING })
            put("description", mask(b.shop).take(300))
            put("pence", -b.due); put("category", Categories.OTHER); put("manual", 0); put("source", "manual")
        }
        db.insertWithOnConflict("transactions", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE)
        db.execSQL("DELETE FROM deleted WHERE id = ?", arrayOf<Any>(id))
        if (b.items.isNotEmpty()) replaceItems(id, b.items)
        refresh()
        return id
    }

    /**
     * Swaps each waiting payment for the bank's: same amount, paid from a day before to four days after,
     * the shop's name in the bank's wording, and only one such payment. The bill's items and a category
     * you chose move across; the waiting one is removed (and the laptop told), so nothing counts twice.
     */
    private fun resolveAwaiting(): Int {
        var swapped = 0
        val waiting = db.rawQuery("SELECT id, date, pence, description, category, manual, source FROM transactions WHERE account = ?",
            arrayOf(AWAITING)).use { c ->
            buildList { while (c.moveToNext()) add(listOf(c.getString(0), c.getString(1), c.getLong(2), c.getString(3), c.getString(4), c.getInt(5), c.getString(6))) }
        }
        for (p in waiting) {
            val shop = (p[3] as String).lowercase(Locale.UK)
            val word = shop.split(Regex("[ '&-]")).first().takeIf { it.length > 2 } ?: shop
            var found: List<List<Any>> = db.rawQuery("""SELECT id, manual, abs(julianday(date) - julianday(?)) AS gap,
                    EXISTS (SELECT 1 FROM items i WHERE i.transaction_id = t.id) AS listed
                FROM transactions t WHERE account NOT IN (?, 'Gift card', 'Cash') AND pence = ?
                  AND julianday(date) - julianday(?) BETWEEN -1 AND 4 AND instr(replace(lower(description), 'amzn', 'amazon'), ?) > 0 ORDER BY listed, gap""",
                arrayOf(p[1] as String, AWAITING, (p[2] as Long).toString(), p[1] as String, word)).use { c ->
                buildList { while (c.moveToNext()) add(listOf(c.getString(0), c.getInt(1), c.getDouble(2), c.getInt(3))) }
            }
            if (found.isEmpty()) found = bySum(p[0] as String, p[1] as String, p[2] as Long, word)
            if (found.isEmpty()) continue
            val best = found[0]
            if (found.size > 1 && found[1][2] == best[2] && found[1][3] == best[3]) continue // two fit: left waiting
            val real = best[0] as String
            val id = p[0] as String
            if (best[3] == 0) {
                itemsOf(id).takeIf { it.isNotEmpty() }?.let { replaceItems(real, it) }
                putOrder(real, listOf(p[1] as String), 1)
            }
            if (p[5] == 1 && best[1] == 0)
                db.execSQL("UPDATE transactions SET category = ?, manual = 1 WHERE id = ?", arrayOf<Any>(p[4] as String, real))
            keepPart(id, real)
            dropWaiting(id, p[6] == "manual")
            swapped++
        }
        return swapped + joinWaiting().size + coverByGift().size
    }

    /** A waiting bill whose total was misread: its items add up to what the bank took from that shop in those days. */
    private fun bySum(id: String, date: String, pence: Long, word: String): List<List<Any>> {
        val sum = itemsOf(id).sumOf { it.pence }
        if (sum <= 0 || sum == -pence || partOf(id)) return emptyList()
        return db.rawQuery("""SELECT id, manual, abs(julianday(date) - julianday(?)) AS gap, 0 AS listed FROM transactions t
            WHERE account NOT IN (?, 'Gift card', 'Cash') AND pence = ? AND julianday(date) - julianday(?) BETWEEN -1 AND 4
              AND instr(replace(lower(description), 'amzn', 'amazon'), ?) > 0 AND NOT EXISTS (SELECT 1 FROM items i WHERE i.transaction_id = t.id) ORDER BY gap""",
            arrayOf(date, AWAITING, (-sum).toString(), date, word)).use { c ->
            buildList { while (c.moveToNext()) add(listOf<Any>(c.getString(0), c.getInt(1), c.getDouble(2), c.getInt(3))) }
        }
    }

    /**
     * Waiting bills whose gift card line could not be read ([Orders.covered]), once the statements that would show the
     * full amount are in: the bank's payment takes the bill, and the rest is a gift card payment.
     */
    private fun coverByGift(): Map<String, String> {
        val swapped = mutableMapOf<String, String>()
        val all = entries()
        val held = all.filter { it.account == AWAITING }
        if (held.isEmpty()) return swapped
        val listed = withItems()
        fun paid(e: Entry) = Orders.Paid(e.id, e.date, e.pence)
        for (bill in held) {
            if (order(bill.id)?.third.orEmpty().isNotEmpty()) continue
            val word = GiftCards.shopWord(bill.description)
            val bank = all.filter { it.pence < 0 && it.account !in listOf(AWAITING, GIFT_ACCOUNT) && word in GiftCards.shopText(it.description) }
            val fit = Orders.covered(paid(bill), held.filter { GiftCards.shopWord(it.description) == word }.map(::paid), bank.map(::paid)) ?: continue
            val real = bank.first { it.id == fit.id }
            if (real.id in listed || all.none { it.account == real.account && !it.date.isBefore(bill.date.plusDays(4)) }) continue
            itemsOf(bill.id).takeIf { it.isNotEmpty() }?.let { replaceItems(real.id, it) }
            putOrder(real.id, listOf(bill.date.toString()), 1)
            if (bill.manual && !real.manual)
                db.execSQL("UPDATE transactions SET category = ?, manual = 1 WHERE id = ?", arrayOf<Any>(bill.category, real.id))
            keepTrip(bill.id, real.id)
            dropWaiting(bill.id, bill.typedIn)
            giftPart(BillDraft(bill.description, bill.date.toString(), -bill.pence, "", emptyList(), real.pence - bill.pence), real.id)
            swapped[bill.id] = real.id
        }
        return swapped
    }

    /** The gift card part of a waiting bill stays with the payment it is swapped for. */
    private fun keepPart(waiting: String, real: String) {
        keepTrip(waiting, real)
        val part = order(waiting)?.third.orEmpty()
        if (part.isNotEmpty() && order(real)?.third.isNullOrEmpty()) putPart(real, part)
    }

    private fun dropWaiting(id: String, manual: Boolean) {
        forgetTrip(id)
        db.execSQL("DELETE FROM payment_dates WHERE transaction_id = ?", arrayOf<Any>(id))
        db.execSQL("DELETE FROM payment_shops WHERE transaction_id = ?", arrayOf<Any>(id))
        db.execSQL("DELETE FROM bill_orders WHERE transaction_id = ?", arrayOf<Any>(id))
        db.execSQL("DELETE FROM items WHERE transaction_id = ?", arrayOf<Any>(id))
        db.execSQL("DELETE FROM transactions WHERE id = ?", arrayOf<Any>(id))
        if (manual) db.execSQL("INSERT OR IGNORE INTO deleted (id) VALUES (?)", arrayOf<Any>(id))
    }

    /**
     * Several waiting bills the shop charged as one ([Orders.joined]) go together to the bank's payment, if it has no
     * items; one that is already part of such a payment is dropped. Returns what each waiting bill was swapped for.
     */
    private fun joinWaiting(): Map<String, String> {
        val swapped = mutableMapOf<String, String>()
        val held = entries().filter { it.account == AWAITING }
        for (e in held) joinedWith(e.description, e.date.toString(), itemsOf(e.id))?.let { keepTrip(e.id, it); dropWaiting(e.id, e.typedIn); swapped[e.id] = it }
        fun paid(e: Entry) = Orders.Paid(e.id, e.date, e.pence)
        val shops = held.filter { it.id !in swapped }.groupBy { GiftCards.shopWord(it.description) }.filter { it.value.size > 1 }
        if (shops.isEmpty()) return swapped
        val listed = withItems()
        val bank = entries().filter { it.pence < 0 && it.id !in listed && it.account !in listOf(AWAITING, GIFT_ACCOUNT, "Cash") }
        for ((word, bills) in shops)
            for ((payment, some) in Orders.joined(bills.map(::paid), bank.filter { word in GiftCards.shopText(it.description) }.map(::paid))) {
                val own = some.map { s -> bills.first { it.id == s.id } }
                own.flatMap { itemsOf(it.id) }.takeIf { it.isNotEmpty() }?.let { replaceItems(payment.id, it) }
                putOrder(payment.id, own.map { it.date.toString() }, own.size)
                val chosen = own.filter { it.manual }.map { it.category }.distinct().singleOrNull()
                if (chosen != null && !bank.first { it.id == payment.id }.manual)
                    db.execSQL("UPDATE transactions SET category = ?, manual = 1 WHERE id = ?", arrayOf<Any>(chosen, payment.id))
                for (b in own) { keepPart(b.id, payment.id); dropWaiting(b.id, b.typedIn); swapped[b.id] = payment.id }
            }
        return swapped
    }

    private fun match(b: BillDraft): BillResult {
        if (b.date.isEmpty()) return BillResult("review", "The date could not be read.")
        if (b.shop.isEmpty()) return BillResult("review", "The shop could not be read.")
        if (b.items.isEmpty() || b.total <= 0) return BillResult("review", "No total could be read.")
        val shop = b.shop.lowercase(Locale.UK)
        val word = shop.split(Regex("[ '&-]")).first().takeIf { it.length > 2 } ?: shop
        if (joinedWith(b.shop, b.date, b.items) != null) return BillResult("already", "This bill is already saved.")
        val notSpending = Categories.NOT_SPENDING.joinToString(",") { "'" + it.replace("'", "''") + "'" }
        val found = db.rawQuery("""SELECT id, date, account, abs(julianday(date) - julianday(?)) AS gap,
                (SELECT COALESCE(SUM(pence), -1) FROM items WHERE transaction_id = t.id) AS listed
            FROM transactions t WHERE pence = ? AND category NOT IN ($notSpending) AND account <> 'Gift card'
              AND julianday(date) - julianday(?) BETWEEN -1 AND 4 AND instr(replace(lower(description), 'amzn', 'amazon'), ?) > 0 ORDER BY gap""",
            arrayOf(b.date, (-b.due).toString(), b.date, word)).use { c ->
            buildList { while (c.moveToNext()) add(listOf(c.getString(0), c.getString(1), c.getString(2), c.getDouble(3), c.getLong(4))) }
        }
        // A payment keeps the items it has unless this reading adds up better.
        val open = found.filter { (it[4] as Long) < 0 || Math.abs((it[4] as Long) - b.total) > Math.abs(b.sum - b.total) }
        if (open.isEmpty() && found.isNotEmpty()) return BillResult("already", "That payment already has this bill.", found[0][0] as String)
        if (open.size > 1 && open[0][3] == open[1][3]) return BillResult("review", "More than one payment of ${Money.format(b.due)} fits.")
        if (open.isNotEmpty()) {
            val p = open[0]
            replaceItems(p[0] as String, b.items)
            putOrder(p[0] as String, listOf(b.date), 1)
            return BillResult("saved", "Matched to the ${p[2]} payment on ${p[1]}." +
                (if (b.date == p[1]) "" else " It is listed on that date, marked as ordered on ${b.date}.") +
                if (b.sum == b.total) "" else " Check the items: they add up to ${Money.format(b.sum)}, not ${Money.format(b.total)}.", p[0] as String)
        }
        // One figure misread: the items add up to just what the bank took, so the total printed was read wrong.
        if (b.sum != b.total && b.sum > b.gift && b.tender != "gift" && onlyPayment(b.sum - b.gift, b.date, word)) {
            val r = match(b.copy(total = b.sum))
            if (r.status == "saved") return r.copy(note = r.note + " Its total was read as ${Money.format(b.total)}, but its items and the bank both say ${Money.format(b.sum)}.")
            if (r.status != "review") return r
        }
        if (b.tender == "gift") return BillResult("review", "Paid with a gift card.")
        return BillResult("review", "No payment of ${Money.format(b.due)} at ${b.shop} yet. It is tried again after each import or sync.")
    }

    /** Whether the bank took exactly this much at the shop in those days, once, for a payment with no bill yet. */
    private fun onlyPayment(pence: Long, date: String, word: String): Boolean = db.rawQuery("""SELECT COUNT(*) FROM transactions t
        WHERE pence = ? AND account NOT IN (?, 'Gift card') AND julianday(date) - julianday(?) BETWEEN -1 AND 4
          AND instr(replace(lower(description), 'amzn', 'amazon'), ?) > 0 AND NOT EXISTS (SELECT 1 FROM items i WHERE i.transaction_id = t.id)""",
        arrayOf((-pence).toString(), AWAITING, date, word)).use { it.moveToFirst() && it.getInt(0) == 1 }

    private fun keepBill(b: BillDraft, note: String): String {
        val id = sha("bill|${b.shop}|${b.date}|${b.total}|" + b.items.joinToString("|") { "${it.name}:${it.pence}" })
        val items = org.json.JSONArray(b.items.map { org.json.JSONObject().put("name", it.name).put("quantity", it.quantity)
            .put("pence", it.pence).put("saved", it.saved) })
        db.execSQL("INSERT OR REPLACE INTO bills (id, shop, date, total, tender, items, note, gift, read_by, unsure) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(id, b.shop, b.date, b.total, b.tender, items.toString(), note, b.gift, b.readBy, b.unsure))
        return id
    }

    fun pendingBills(): List<Pending> = db.rawQuery("SELECT id, shop, date, total, tender, items, note, gift, read_by, unsure FROM bills ORDER BY date DESC",
        emptyArray<String>()).use { c ->
        buildList {
            while (c.moveToNext()) {
                val a = org.json.JSONArray(c.getString(5))
                val items = (0 until a.length()).map { a.getJSONObject(it).let { o ->
                    BillItem(o.getString("name"), o.getInt("quantity"), o.getLong("pence"), o.optLong("saved")) } }
                add(Pending(c.getString(0), BillDraft(c.getString(1), c.getString(2), c.getLong(3), c.getString(4), items, c.getLong(7), c.getString(8), c.getString(9)), c.getString(6)))
            }
        }
    }

    /** Waiting bills, tried again: a statement or sync may have brought their payment. */
    fun retryBills(): Int = transaction {
        var matched = resolveAwaiting()
        for (p in pendingBills()) {
            val r = match(p.draft)
            if (r.payment.isNotEmpty()) giftPart(p.draft, r.payment)
            if (r.status != "review") { db.execSQL("DELETE FROM bills WHERE id = ?", arrayOf<Any>(p.id)); matched++ }
            else if (p.draft.unsure.isNotEmpty()) continue // waits for you, with its reason
            // Bills left waiting by earlier versions become payments now, so their spending shows.
            else if (awaitable(p.draft, r.note)) { giftPart(p.draft, addAwaiting(p.draft)); db.execSQL("DELETE FROM bills WHERE id = ?", arrayOf<Any>(p.id)) }
            else db.execSQL("UPDATE bills SET note = ? WHERE id = ?", arrayOf<Any>(r.note, p.id))
        }
        if (matched > 0) refresh()
        matched
    }

    /** Payments a waiting bill might belong to, closest in amount and date first. */
    fun candidatesFor(date: String, total: Long): List<Candidate> {
        val day = runCatching { LocalDate.parse(date) }.getOrNull() ?: LocalDate.now()
        return db.rawQuery("""SELECT id, date, account, description, pence FROM transactions
            WHERE pence < 0 AND date BETWEEN ? AND ? ORDER BY abs(pence + ?), abs(julianday(date) - julianday(?)) LIMIT 15""",
            arrayOf(day.minusDays(3).toString(), day.plusDays(7).toString(), total.toString(), day.toString())).use { c ->
            buildList { while (c.moveToNext()) add(Candidate(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4))) }
        }
    }

    /** You chose the payment (and perhaps corrected the items). */
    fun attachBill(billId: String, transactionId: String, items: List<BillItem>, checked: BillDraft? = null) = transaction {
        replaceItems(transactionId, items)
        val bill = checked ?: pendingBills().firstOrNull { it.id == billId }?.draft
        if (!bill?.date.isNullOrEmpty()) putOrder(transactionId, listOf(bill!!.date), 1)
        val paid = entries().firstOrNull { it.id == transactionId }
        // A part paid by gift card is a payment of its own, unless the one you chose covers the whole bill.
        if (bill != null && bill.gift > 0 && paid != null && -paid.pence < bill.total && paid.account != GIFT_ACCOUNT)
            giftPart(bill.copy(date = bill.date.ifEmpty { paid.date.toString() }, shop = bill.shop.ifBlank { paid.description }), transactionId)
        db.execSQL("DELETE FROM bills WHERE id = ?", arrayOf<Any>(billId))
    }

    /**
     * A waiting bill you checked, with the shop, date, total or items you corrected: matched to its payment, or added as one.
     */
    fun addChecked(billId: String, bill: BillDraft): BillResult = transaction {
        val name = shopName(bill.shop)
        val day = runCatching { LocalDate.parse(bill.date) }.getOrNull() ?: throw IllegalArgumentException("Choose the date on the bill.")
        checkDay(day)
        require(bill.total in 1..100_000_000L) { "Enter the total that was paid." }
        val result = saveBill(bill.copy(shop = name, unsure = "")) // checked by you
        if (result.waiting != billId) dropBill(billId)
        result
    }

    /** A shop's name as it is kept: tidy, without long numbers, and with a letter in it. */
    private fun shopName(shop: String): String {
        val name = mask(shop.replace(Regex("[\\p{Cntrl}\\s]+"), " ").trim())
        require(name.length <= 60 && name.count { it.isLetterOrDigit() } >= 2) { "Type the shop's name, up to 60 characters." }
        return name
    }

    /**
     * Corrects the shop of a payment that came from a bill, or was typed in, with its gift card part. The bank's own payment
     * keeps the bank's words. It may be the name the bank's payment was waiting for, so that is tried again.
     */
    fun setShop(id: String, shop: String): String = transaction {
        val name = shopName(shop)
        val entry = entries().firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown payment.")
        require(entry.ownDate) { "This name is from your bank's statement." }
        for (moved in listOfNotNull(id, giftParts()[id]?.id)) putShop(moved, name, now())
        applyShops()
        retryBills()
        refresh()
        "Shop changed to $name."
    }

    private fun putShop(id: String, shop: String, changed: String) =
        db.execSQL("INSERT INTO payment_shops (transaction_id, shop, changed) VALUES (?, ?, ?) ON CONFLICT (transaction_id) DO UPDATE SET " +
            "shop = excluded.shop, changed = excluded.changed WHERE excluded.changed >= payment_shops.changed", arrayOf<Any>(id, shop, changed))

    private fun applyShops() = db.execSQL("UPDATE transactions SET description = (SELECT s.shop FROM payment_shops s WHERE s.transaction_id = transactions.id) " +
        "WHERE id IN (SELECT transaction_id FROM payment_shops)")

    private fun shopsJson() = org.json.JSONArray().also { list ->
        db.rawQuery("SELECT transaction_id, shop, changed FROM payment_shops", emptyArray<String>()).use { c ->
            while (c.moveToNext()) list.put(org.json.JSONObject().put("transaction_id", c.getString(0)).put("shop", c.getString(1)).put("changed", c.getString(2)))
        }
    }

    private fun checkDay(date: LocalDate) {
        if (date.isAfter(LocalDate.now().plusDays(1)) || date.year < 2015) throw IllegalArgumentException("Choose a date up to today.")
    }

    fun dropBill(billId: String) = db.execSQL("DELETE FROM bills WHERE id = ?", arrayOf<Any>(billId))

    /**
     * Corrects the date of a payment. One from a bill, or typed in, is moved to it with its gift card part. The bank's
     * own payment stays on the bank's date, and the date its bill was ordered is corrected. Returns what was done.
     */
    fun setDate(id: String, date: LocalDate): String = transaction {
        checkDay(date)
        val entry = entries().firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown payment.")
        if (entry.ownDate) {
            for (moved in listOfNotNull(id, giftParts()[id]?.id)) putDate(moved, date.toString(), now())
            applyDates()
            retryBills() // the bank's payment may be here, near the right date
            refresh()
            return@transaction "Moved to ${app.moneytracker.core.Orders.day(date)}."
        }
        if (itemsOf(id).isEmpty()) throw IllegalArgumentException("This date is from your bank's statement.")
        if ((order(id)?.second ?: 1) > 1) throw IllegalArgumentException("This payment covers several bills, each with its own date.")
        putOrder(id, listOf(date.toString()), 1)
        "Order date saved. It stays on the day the bank took the money."
    }

    private fun putDate(id: String, date: String, changed: String) =
        db.execSQL("INSERT INTO payment_dates (transaction_id, date, changed) VALUES (?, ?, ?) ON CONFLICT (transaction_id) DO UPDATE SET " +
            "date = excluded.date, changed = excluded.changed WHERE excluded.changed >= payment_dates.changed", arrayOf<Any>(id, date, changed))

    private fun applyDates() = db.execSQL("UPDATE transactions SET date = (SELECT d.date FROM payment_dates d WHERE d.transaction_id = transactions.id) " +
        "WHERE id IN (SELECT transaction_id FROM payment_dates)")

    private fun datesJson() = org.json.JSONArray().also { list ->
        db.rawQuery("SELECT transaction_id, date, changed FROM payment_dates", emptyArray<String>()).use { c ->
            while (c.moveToNext()) list.put(org.json.JSONObject().put("transaction_id", c.getString(0)).put("date", c.getString(1)).put("changed", c.getString(2)))
        }
    }

    // ------------------------------------------------------------ trips

    /** Conversations on the Ask tab, the latest first, without what was said. They are in no sync. */
    fun chats(): List<Chat> = db.rawQuery("SELECT id, title, changed FROM chats ORDER BY changed DESC, rowid DESC", emptyArray<String>()).use { c ->
        buildList { while (c.moveToNext()) add(Chat(c.getString(0), c.getString(1), c.getString(2))) }
    }

    fun chat(id: String): Chat? = db.rawQuery("SELECT id, title, changed, said FROM chats WHERE id = ?", arrayOf(id)).use { c ->
        if (c.moveToFirst()) Chat(c.getString(0), c.getString(1), c.getString(2), Chat.read(c.getString(3))) else null
    }

    /** Keeps the newest fifty. */
    fun saveChat(id: String, said: List<Said>) = transaction {
        val title = said.firstOrNull { it.mine }?.text.orEmpty().take(120)
        db.execSQL("INSERT OR REPLACE INTO chats (id, title, changed, said) VALUES (?, ?, ?, ?)", arrayOf<Any>(id, title, now(), Chat.write(said)))
        db.execSQL("DELETE FROM chats WHERE id NOT IN (SELECT id FROM chats ORDER BY changed DESC, rowid DESC LIMIT 50)")
    }

    fun deleteChat(id: String) = db.execSQL("DELETE FROM chats WHERE id = ?", arrayOf<Any>(id))

    fun trips(): List<Trip> = db.rawQuery("SELECT id, name, first, last, budget, limits FROM trips WHERE removed = 0 ORDER BY first DESC, name", emptyArray<String>()).use { c ->
        buildList { while (c.moveToNext()) add(Trip(c.getString(0), c.getString(1), LocalDate.parse(c.getString(2)), LocalDate.parse(c.getString(3)), c.getLong(4), c.getString(5))) }
    }

    fun tripChoices(): Map<String, TripChoice> = db.rawQuery("SELECT transaction_id, trip, kind FROM trip_payments", emptyArray<String>()).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0), TripChoice(c.getString(1), c.getString(2))) }
    }

    fun foreignAmounts(): Map<String, Foreign> = db.rawQuery("SELECT transaction_id, currency, amount FROM foreign_amounts", emptyArray<String>()).use { c ->
        buildMap { while (c.moveToNext()) put(c.getString(0), Foreign(c.getString(1), c.getLong(2))) }
    }

    /** Saves a trip, a new one when its id is empty, and returns its id. */
    fun saveTrip(t: Trip): String = transaction {
        val name = mask(t.name.trim().replace(Regex("\\s+"), " "))
        require(name.length in 1..40) { "Give the trip a name of up to 40 letters." }
        require(t.last >= t.first) { "The last day is before the first." }
        require(t.last <= t.first.plusYears(1)) { "A trip can be up to a year long." }
        require(t.budget <= 100_000_000_00L) { "That budget is too large." }
        require(t.budget >= 0 && Trips.fits(t.limits)) { "Enter a budget of zero or more." }
        require(trips().none { it.id != t.id && it.name.equals(name, ignoreCase = true) }) { "You already have a trip called $name." }
        val id = t.id.ifEmpty { sha("trip|$name|${System.nanoTime()}") }
        putTrip(id, name, t.first.toString(), t.last.toString(), t.budget, t.limits, false, now())
        id
    }

    /** Its payments stay; only the trip goes. */
    fun removeTrip(id: String) = transaction {
        trips().firstOrNull { it.id == id }?.let { putTrip(id, it.name, it.first.toString(), it.last.toString(), 0, "", true, now()) }
    }

    /** [trip]: an id, "" for none, or [Trips.AUTO]. [kind]: what it was for, "" as suggested, or a split that adds up. */
    fun setTripPayments(ids: List<String>, trip: String, kind: String = "") = transaction {
        require(trip.isEmpty() || trip == Trips.AUTO || trips().any { it.id == trip }) { "That trip is no longer here." }
        require(Trips.fits(kind)) { "Choose what it was for." }
        for (id in ids) {
            if (':' in kind) {
                val pence = db.rawQuery("SELECT pence FROM transactions WHERE id = ?", arrayOf(id)).use { if (it.moveToFirst()) it.getLong(0) else 0 }
                require(kind.split(',').sumOf { it.substringAfter(':').toLong() } == kotlin.math.abs(pence)) { "The amounts do not add up to the payment." }
            }
            putChoice(id, trip, kind, now())
        }
    }

    /** Something bought on a trip and typed in: a cash payment in your own money, with what was charged beside it. */
    fun addOnTrip(trip: String, date: LocalDate, payee: String, pence: Long, kind: String, foreign: Foreign?): String {
        val id = addManual(date, "Cash", payee.ifBlank { Trips.KINDS.getValue(kind) }, -pence, Trips.categoryFor(kind), "")
        transaction { foreign?.let { putForeign(id, it) }; putChoice(id, trip, kind, now()) }
        return id
    }

    private fun putTrip(id: String, name: String, first: String, last: String, budget: Long, limits: String, removed: Boolean, changed: String) =
        db.execSQL("INSERT INTO trips (id, name, first, last, budget, limits, removed, changed) VALUES (?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (id) DO UPDATE SET " +
            "name = excluded.name, first = excluded.first, last = excluded.last, budget = excluded.budget, limits = excluded.limits, " +
            "removed = excluded.removed, changed = excluded.changed WHERE excluded.changed > trips.changed",
            arrayOf<Any>(id, name, first, last, budget, limits, if (removed) 1 else 0, changed))

    private fun putChoice(id: String, trip: String, kind: String, changed: String) =
        db.execSQL("INSERT INTO trip_payments (transaction_id, trip, kind, changed) VALUES (?, ?, ?, ?) ON CONFLICT (transaction_id) DO UPDATE SET " +
            "trip = excluded.trip, kind = excluded.kind, changed = excluded.changed WHERE excluded.changed > trip_payments.changed", arrayOf<Any>(id, trip, kind, changed))

    private fun putForeign(id: String, f: Foreign) =
        db.execSQL("INSERT OR IGNORE INTO foreign_amounts (transaction_id, currency, amount) VALUES (?, ?, ?)", arrayOf<Any>(id, f.currency, f.amount))

    private fun forgetTrip(id: String) {
        db.execSQL("DELETE FROM trip_payments WHERE transaction_id = ?", arrayOf<Any>(id))
        db.execSQL("DELETE FROM foreign_amounts WHERE transaction_id = ?", arrayOf<Any>(id))
    }

    /** What was said about a waiting bill stays with the bank payment it is swapped for. */
    private fun keepTrip(waiting: String, real: String) {
        val all = tripChoices()
        all[waiting]?.let { if (real !in all) putChoice(real, it.trip, it.kind, now()) }
        val said = refundRows()
        if (said.any { it.refund == waiting || it.payment == waiting })
            saveRefunds(said.map { it.copy(refund = if (it.refund == waiting) real else it.refund, payment = if (it.payment == waiting) real else it.payment) })
    }

    // ------------------------------------------------------------ refunds

    private data class RefundChoice(val refund: String, val payment: String, val changed: String)

    private fun refundRows(): List<RefundChoice> = runCatching { org.json.JSONArray(setting(REFUNDS) ?: "[]") }.getOrDefault(org.json.JSONArray()).let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map { RefundChoice(it.getString("refund"), it.getString("payment"), it.getString("changed")) }
    }

    private fun saveRefunds(rows: List<RefundChoice>) = setSetting(REFUNDS, org.json.JSONArray(rows.map {
        org.json.JSONObject().put("refund", it.refund).put("payment", it.payment).put("changed", it.changed)
    }).toString())

    private fun friendsMoney(): Set<String> {
        val all = entries()
        return GiftCards.view(syncedGiftCards(), giftActions(), all).mapNotNull { it.back }.flatMap { b ->
            listOf(b.paymentId) + all.filter { it.date == b.date && it.pence == b.pence }.map { it.id }
        }.toSet()
    }

    /** Every payment, with what was given back of it marked. */
    fun marked(): List<Entry> = Refunds.mark(entries(), refundRows().associate { it.refund to it.payment }, friendsMoney())

    /** What could be the other half of a payment, for you to choose from. */
    fun refundOptions(id: String): List<Entry> {
        val all = entries()
        val pays = Refunds.payable(all, friendsMoney())
        val one = pays.firstOrNull { it.id == id } ?: return emptyList()
        val byId = all.associateBy { it.id }
        return Refunds.options(one, pays.filter { it.pence < 0 || it.auto }, Refunds.links(pays, refundRows().associate { it.refund to it.payment })).take(20).map { byId.getValue(it.id) }
    }

    /** Says that the money received as [refund] gave back [payment], or when that is null, that it is not a refund. */
    fun setRefund(refund: String, payment: String?) = transaction {
        val all = entries().associateBy { it.id }
        val money = all[refund]?.takeIf { it.pence > 0 } ?: throw IllegalArgumentException("Choose money you received.")
        if (payment != null) {
            val paid = all[payment]?.takeIf { it.pence < 0 } ?: throw IllegalArgumentException("Choose a payment you made.")
            if (paid.date.isAfter(money.date)) throw IllegalArgumentException("That was received before the payment was made.")
            if (refund in friendsMoney()) throw IllegalArgumentException("That money is matched to a gift card. Undo that first.")
        }
        saveRefunds(refundRows().filterNot { it.refund == refund } + RefundChoice(refund, payment.orEmpty(), now()))
    }

    /** Your choices, with the day and amount of each payment, as the laptop may know it by another id. */
    private fun refundsJson(): org.json.JSONArray {
        val rows = refundRows()
        if (rows.isEmpty()) return org.json.JSONArray()
        val all = entries().associateBy { it.id }
        fun known(id: String) = all[id]?.let { "${it.date}|${it.pence}" }.orEmpty()
        return org.json.JSONArray(rows.map {
            org.json.JSONObject().put("refund", it.refund).put("payment", it.payment).put("changed", it.changed).put("refundIs", known(it.refund)).put("paymentIs", known(it.payment))
        })
    }

    /** The laptop's choices; the newer of the two wins. One about payments not here is skipped. */
    private fun mergeRefunds(list: org.json.JSONArray) {
        val all = entries()
        val ids = all.map { it.id }.toSet()
        fun here(id: String, known: String) = id.takeIf { it in ids } ?: all.filter { "${it.date}|${it.pence}" == known }.singleOrNull()?.id
        val rows = refundRows().associateBy { it.refund }.toMutableMap()
        for (i in 0 until list.length()) {
            val o = list.optJSONObject(i) ?: continue
            val changed = o.optString("changed")
            if (!Regex("20\\d\\d-[0-9T:.Z-]{6,30}").matches(changed)) continue
            val refund = here(o.optString("refund"), o.optString("refundIs")) ?: continue
            val payment = if (o.optString("payment").isEmpty()) "" else here(o.optString("payment"), o.optString("paymentIs")) ?: continue
            if (changed > rows[refund]?.changed.orEmpty()) rows[refund] = RefundChoice(refund, payment, changed)
        }
        if (rows.isNotEmpty()) saveRefunds(rows.values.toList())
    }

    private fun tripsJson(): org.json.JSONObject {
        fun list(sql: String, vararg names: String) = org.json.JSONArray().also { out ->
            db.rawQuery(sql, emptyArray<String>()).use { c ->
                while (c.moveToNext()) out.put(org.json.JSONObject().also { o ->
                    names.forEachIndexed { i, n -> o.put(n, when (n) { "budget", "amount" -> c.getLong(i); "removed" -> c.getInt(i) == 1; else -> c.getString(i) }) }
                })
            }
        }
        return org.json.JSONObject()
            .put("trips", list("SELECT id, name, first, last, budget, limits, removed, changed FROM trips", "id", "name", "first", "last", "budget", "limits", "removed", "changed"))
            .put("payments", list("SELECT transaction_id, trip, kind, changed FROM trip_payments", "id", "trip", "kind", "changed"))
            .put("foreign", list("SELECT transaction_id, currency, amount FROM foreign_amounts", "id", "currency", "amount"))
    }

    /** The laptop's trips and choices, the newer change winning. An odd one is skipped. */
    private fun mergeTrips(sent: org.json.JSONObject) {
        fun each(name: String, use: (org.json.JSONObject) -> Unit) = sent.optJSONArray(name)?.let { l ->
            for (i in 0 until l.length()) l.optJSONObject(i)?.let { o -> if (Regex("[0-9a-f]{24}").matches(o.optString("id"))) runCatching { use(o) } }
        }
        fun stamp(o: org.json.JSONObject) = o.getString("changed").also { require(Regex("20\\d\\d-[0-9T:.Z-]{6,30}").matches(it)) }
        each("trips") { o ->
            val first = LocalDate.parse(o.getString("first")); val last = LocalDate.parse(o.getString("last"))
            require(last >= first && o.getString("name").length in 1..40 && o.getLong("budget") >= 0 && Trips.fits(o.getString("limits")))
            putTrip(o.getString("id"), mask(o.getString("name")), first.toString(), last.toString(), o.getLong("budget"), o.getString("limits"), o.getBoolean("removed"), stamp(o))
        }
        each("payments") { o ->
            require(Trips.fits(o.getString("kind")))
            putChoice(o.getString("id"), o.getString("trip"), o.getString("kind"), stamp(o))
        }
        each("foreign") { o ->
            require(Regex("[A-Z]{3}").matches(o.getString("currency")) && o.getLong("amount") > 0)
            putForeign(o.getString("id"), Foreign(o.getString("currency"), o.getLong("amount")))
        }
    }

    // ------------------------------------------------------------ sync with the laptop

    /** Everything the laptop should know: payments, hand-set categories, rules, budgets and deletions. */
    fun syncPayload(): org.json.JSONObject {
        val transactions = org.json.JSONArray()
        db.rawQuery("SELECT id, date, account, description, pence, category, manual, source FROM transactions", emptyArray<String>())
            .use { c ->
                while (c.moveToNext()) transactions.put(org.json.JSONObject()
                    .put("id", c.getString(0)).put("date", c.getString(1)).put("account", c.getString(2))
                    .put("description", c.getString(3)).put("pence", c.getLong(4)).put("category", c.getString(5))
                    .put("manual", c.getInt(6) == 1).put("source", c.getString(7)))
            }
        val deleted = org.json.JSONArray()
        db.rawQuery("SELECT id FROM deleted", emptyArray<String>()).use { c -> while (c.moveToNext()) deleted.put(c.getString(0)) }
        val items = org.json.JSONArray()
        db.rawQuery("SELECT transaction_id, name, quantity, pence, saved FROM items ORDER BY transaction_id, id", emptyArray<String>())
            .use { c ->
                while (c.moveToNext()) items.put(org.json.JSONObject().put("transaction_id", c.getString(0)).put("name", c.getString(1))
                    .put("quantity", c.getInt(2)).put("pence", c.getLong(3)).put("saved", c.getLong(4)))
            }
        // Every budget, removed ones too, with its months and when it changed; "budgets" is for laptops before 1.4.
        val budgetList = org.json.JSONArray()
        db.rawQuery("SELECT category, pence, first_month, last_month, recurring, changed FROM budgets", emptyArray<String>()).use { c ->
            while (c.moveToNext()) budgetList.put(org.json.JSONObject().put("category", c.getString(0)).put("pence", c.getLong(1))
                .put("first", c.getString(2) ?: org.json.JSONObject.NULL).put("last", c.getString(3) ?: org.json.JSONObject.NULL)
                .put("recurring", c.getInt(4)).put("changed", c.getString(5)))
        }
        return org.json.JSONObject().put("transactions", transactions).put("rules", org.json.JSONObject(rules() as Map<*, *>))
            .put("ruleChanges", ruleChangesJson())
            .put("budgets", org.json.JSONObject(budgets() as Map<*, *>)).put("budgetList", budgetList)
            .put("deleted", deleted).put("items", items).put("country", country.code).put("giftActions", giftActionsJson())
            .put("itemsEdited", org.json.JSONArray(editedItems()))
            .put("categoryParents", org.json.JSONObject(parents() as Map<*, *>))
            .put("openings", org.json.JSONArray(openings().map {
                org.json.JSONObject().put("account", it.account).put("date", it.date.toString()).put("pence", it.pence)
            })).put("layouts", layoutsJson()).put("orders", ordersJson()).put("dates", datesJson()).put("shops", shopsJson()).put("trips", tripsJson()).put("refunds", refundsJson())
            .also { sent -> savingsStartParts()?.let { (pence, changed) -> sent.put("savingsStart", org.json.JSONObject().put("pence", pence).put("changed", changed)) } }
    }

    /** [giftNotes]: changes to gift cards made here that the laptop could not make, with why. */
    data class Synced(val added: Int, val changed: Int, val sentAdded: Int, val conflicts: Int, val giftNotes: List<String> = emptyList())

    /**
     * Takes the laptop's reply. The laptop has already merged this phone's data, keeping its own category
     * where both were set by hand, so taking its hand-set categories makes the two agree.
     */
    fun mergeFromLaptop(reply: org.json.JSONObject): Synced = transaction {
        val deleted = db.rawQuery("SELECT id FROM deleted", emptyArray<String>()).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(0)) }
        }
        var added = 0
        var changed = 0
        val list = reply.getJSONArray("transactions")
        // The laptop's rows for payments this phone already read from another statement layout.
        val offered = (0 until list.length()).map { list.getJSONObject(it) }
            .filter { it.optString("id") !in deleted && it.has("account") && it.has("date") && it.has("pence") }
        val repeats = repeats(bankRows(null), offered.map { paymentKey(it.getString("account").take(40), it.getString("date"), it.getLong("pence")) },
            offered.map { it.getString("id") })
        for (i in 0 until list.length()) {
            val t = list.getJSONObject(i)
            val id = t.getString("id")
            if (id in deleted || !Regex("[0-9a-f]{24}").matches(id)) continue
            if (id in repeats) continue
            val manual = t.optBoolean("manual")
            val category = t.getString("category")
            val values = ContentValues().apply {
                put("id", id); put("date", LocalDate.parse(t.getString("date")).toString()); put("account", t.getString("account").take(40))
                put("description", mask(t.getString("description")).take(300)); put("pence", t.getLong("pence"))
                put("category", if (manual) category else Categories.OTHER); put("manual", if (manual) 1 else 0); put("source", "laptop")
            }
            if (db.insertWithOnConflict("transactions", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE) != -1L) {
                added++
                if (manual) ensureCategory(category)
                continue
            }
            // A gift card payment counts at the value that came off the card, as the laptop has it.
            if (t.getString("account") == GIFT_ACCOUNT)
                db.execSQL("UPDATE transactions SET pence = ? WHERE id = ? AND account = ?",
                    arrayOf<Any>(t.getLong("pence"), id, GIFT_ACCOUNT))
            if (manual) {
                val mine = db.rawQuery("SELECT category, manual FROM transactions WHERE id = ?", arrayOf(id))
                    .use { if (it.moveToFirst()) it.getString(0) to (it.getInt(1) == 1) else null }
                if (mine != null && (mine.first != category || !mine.second)) {
                    db.execSQL("UPDATE transactions SET category = ?, manual = 1 WHERE id = ?", arrayOf<Any>(category, id))
                    ensureCategory(category)
                    changed++
                }
            }
        }
        // Rules removed on the laptop go here too. One without this list has not heard of this phone's changes.
        reply.optJSONArray("rulesRemoved")?.let { gone ->
            for (i in 0 until gone.length()) db.execSQL("DELETE FROM rules WHERE keyword = ?", arrayOf<Any>(gone.getString(i)))
            db.execSQL("DELETE FROM rule_changes")
        }
        // The laptop's rules and budgets win where both have one.
        reply.optJSONArray("rules")?.let { r ->
            for (i in 0 until r.length()) r.getJSONObject(i).let {
                db.execSQL("INSERT OR REPLACE INTO rules (keyword, category) VALUES (?, ?)", arrayOf<Any>(it.getString("keyword"), it.getString("category")))
                ensureCategory(it.getString("category"))
            }
        }
        // The laptop has merged this phone's budgets (the newer change wins), so its full list is the answer.
        val budgetList = reply.optJSONArray("budgetList")
        if (budgetList != null) {
            db.execSQL("DELETE FROM budgets")
            for (i in 0 until budgetList.length()) budgetList.getJSONObject(i).let {
                fun text(key: String) = if (it.isNull(key)) null else it.optString(key).takeIf { s -> Regex("\\d{4}-\\d{2}").matches(s) }
                db.execSQL("INSERT OR REPLACE INTO budgets (category, pence, first_month, last_month, recurring, changed) VALUES (?, ?, ?, ?, ?, ?)",
                    arrayOf<Any?>(it.getString("category"), it.getLong("pence").coerceAtLeast(0), text("first"), text("last"),
                        it.optInt("recurring", 1), it.optString("changed", "")))
            }
        } else reply.optJSONArray("budgets")?.let { b ->
            for (i in 0 until b.length()) b.getJSONObject(i).let {
                db.execSQL("INSERT OR REPLACE INTO budgets (category, pence) VALUES (?, ?)", arrayOf<Any>(it.getString("category"), it.getLong("pence")))
            }
        }
        // Opening balances: the laptop has merged this phone's, so the earlier one per account is in its list.
        reply.optJSONArray("openings")?.let { list ->
            for (i in 0 until list.length()) list.getJSONObject(i).let {
                runCatching { opening(it.getString("account"), LocalDate.parse(it.getString("date")), it.getLong("pence")) }
            }
        }
        // Savings from before the first statement, if either side was told: the newer change wins.
        reply.optJSONObject("savingsStart")?.let {
            val changedAt = it.optString("changed")
            if (Regex("20\\d\\d-[0-9T:.Z-]{6,30}").matches(changedAt)) runCatching { putSavingsStart(it.getLong("pence"), changedAt) }
        }
        reply.optJSONArray("refunds")?.let(::mergeRefunds)
        reply.optJSONObject("trips")?.let(::mergeTrips)
        // Kinds of statement learned on either side, so each bank is asked about only once.
        reply.optJSONArray("layouts")?.let { list ->
            for (i in 0 until list.length()) list.optJSONObject(i)?.let {
                val key = it.optString("key")
                val changedAt = it.optString("changed")
                if (key.length in 1..400 && Regex("20\\d\\d-[0-9T:.Z-]{6,30}").matches(changedAt)) putLayout(key, it.optString("account").take(40), it.optInt("auto") == 1, changedAt,
                    it.optString("shape").let { s -> runCatching { app.moneytracker.core.Shape.parse(s).json() }.getOrDefault("") })
            }
        }
        // When bills were ordered, and which were paid together: before waiting bills are tried again below.
        reply.optJSONArray("orders")?.let { list ->
            for (i in 0 until list.length()) list.optJSONObject(i)?.let {
                val dates = it.optString("dates")
                val changedAt = it.optString("changed")
                if (Regex("[0-9a-f]{24}").matches(it.optString("transaction_id")) && Regex("20\\d\\d-[0-9T:.Z-]{6,30}").matches(changedAt) &&
                    dates.length <= 400 && dates.split(",").all { d -> d.isEmpty() || runCatching { LocalDate.parse(d) }.isSuccess })
                    putOrder(it.optString("transaction_id"), dates, it.optInt("bills", 1).coerceIn(1, 99),
                        it.optString("part").takeIf { p -> Regex("[0-9a-f]{24}").matches(p) }.orEmpty(), changedAt)
            }
        }
        // Dates corrected on either side: the newer correction of each payment.
        reply.optJSONArray("dates")?.let { list ->
            for (i in 0 until list.length()) list.optJSONObject(i)?.let {
                val date = it.optString("date")
                val changedAt = it.optString("changed")
                if (Regex("[0-9a-f]{24}").matches(it.optString("transaction_id")) && Regex("20\\d\\d-[0-9T:.Z-]{6,30}").matches(changedAt) &&
                    runCatching { LocalDate.parse(date) }.isSuccess) putDate(it.optString("transaction_id"), date, changedAt)
            }
            applyDates()
        }
        reply.optJSONArray("shops")?.let { list ->
            for (i in 0 until list.length()) list.optJSONObject(i)?.let {
                val shop = it.optString("shop")
                val changedAt = it.optString("changed")
                if (Regex("[0-9a-f]{24}").matches(it.optString("transaction_id")) && Regex("20\\d\\d-[0-9T:.Z-]{6,30}").matches(changedAt) &&
                    shop.isNotBlank() && shop.length <= 60) putShop(it.optString("transaction_id"), mask(shop), changedAt)
            }
            applyShops()
        }
        setSetting(SYNCED_IMPORT, lastImport().toString())
        // Subcategories as the laptop now has them (it has taken any made here).
        reply.optJSONObject("categoryParents")?.let { map ->
            db.execSQL("UPDATE categories SET parent = NULL")
            for (child in map.keys()) {
                val parent = map.optString(child).takeIf { it.isNotBlank() } ?: continue
                db.execSQL("INSERT OR IGNORE INTO categories (name) VALUES (?)", arrayOf<Any>(child))
                db.execSQL("UPDATE categories SET parent = ? WHERE name = ?", arrayOf<Any>(parent, child))
            }
        }
        // What was bought, per payment: the laptop's list wins where both have one. It has already taken
        // the lists corrected here, so those need not be sent again.
        setSetting(ITEMS_EDITED, null)
        reply.optJSONArray("items")?.let { list ->
            val byPayment = linkedMapOf<String, MutableList<BillItem>>()
            for (i in 0 until list.length()) list.getJSONObject(i).let {
                byPayment.getOrPut(it.getString("transaction_id")) { mutableListOf() }
                    .add(BillItem(it.getString("name"), it.optInt("quantity", 1), it.getLong("pence"), it.optLong("saved")))
            }
            val known = db.rawQuery("SELECT id FROM transactions", emptyArray<String>()).use { c -> buildSet { while (c.moveToNext()) add(c.getString(0)) } }
            for ((id, items) in byPayment) if (id in known && itemsOf(id) != items) replaceItems(id, items)
        }
        // Gift cards as the laptop now has them, with this phone's changes applied: those are done.
        val giftNotes = mutableListOf<String>()
        reply.optJSONArray("giftCards")?.let { cards ->
            setSetting(GIFT_CARDS, cards.toString())
            setSetting(GIFT_NOT_BACK, (reply.optJSONArray("giftNotBack") ?: org.json.JSONArray()).toString())
            val done = reply.optInt("giftActionsDone")
            setSetting(GIFT_ACTIONS, org.json.JSONArray(giftActionsJson().let { a -> (done until a.length()).map { a.get(it) } }).toString())
            reply.optJSONArray("giftFailed")?.let { f -> for (i in 0 until f.length()) giftNotes += f.getString(i) }
        }
        // Bills the laptop was told were, or were not, paid by gift card.
        reply.optJSONObject("giftMoved")?.let { moved ->
            for (id in moved.keys()) if (moved.optString(id) == GIFT_ACCOUNT)
                db.execSQL("UPDATE transactions SET account = ? WHERE id = ? AND account IN (?, 'Cash')", arrayOf<Any>(GIFT_ACCOUNT, id, AWAITING))
            for (id in moved.keys()) moved.optString(id).takeIf { it == "Cash" || it == AWAITING }?.let {
                db.execSQL("UPDATE transactions SET account = ? WHERE id = ? AND account = ?", arrayOf<Any>(it, id, GIFT_ACCOUNT))
            }
        }
        refresh()
        retryBills() // the laptop may have sent the bank payment a waiting bill needs
        setSetting("laptop.lastSync", LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES).toString())
        Synced(added, changed, reply.optInt("added"), reply.optInt("conflicts"), giftNotes)
    }

    // ------------------------------------------------------------ gift cards (kept by the laptop)

    private fun giftActionsJson() = runCatching { org.json.JSONArray(setting(GIFT_ACTIONS) ?: "[]") }.getOrDefault(org.json.JSONArray())

    fun giftActions(): List<GiftAction> = giftActionsJson().let { a ->
        (0 until a.length()).map { a.getJSONObject(it) }.map {
            GiftAction(it.optString("kind"), it.optString("card"), it.optString("payment"), it.optString("label"))
        }
    }

    private fun queue(vararg actions: GiftAction) {
        val a = giftActionsJson()
        for (action in actions)
            a.put(org.json.JSONObject().put("kind", action.kind).put("card", action.card).put("payment", action.payment).put("label", action.label))
        setSetting(GIFT_ACTIONS, a.toString())
    }

    /** The laptop's gift cards from the last sync. */
    private fun syncedGiftCards(): List<GiftCard> {
        val a = runCatching { org.json.JSONArray(setting(GIFT_CARDS) ?: "[]") }.getOrDefault(org.json.JSONArray())
        return (0 until a.length()).mapNotNull { i ->
            runCatching {
                val c = a.getJSONObject(i)
                val uses = c.optJSONArray("uses") ?: org.json.JSONArray()
                GiftCard(c.getString("id"), LocalDate.parse(c.getString("date")), c.optString("description"), c.optLong("paid"),
                    c.getLong("face"), c.optString("label"), c.optBoolean("assumed"),
                    (0 until uses.length()).map { uses.getJSONObject(it) }.map { u ->
                        GiftUse(u.getString("id"), LocalDate.parse(u.getString("date")), u.optString("shop"), u.getLong("value"),
                            u.optLong("cost"), u.optBoolean("unlink"))
                    }, CardKind.entries.firstOrNull { it.key == c.optString("kind") },
                    runCatching { LocalDate.parse(c.optString("closed")) }.getOrNull(),
                    c.optJSONObject("back")?.let { b -> GiftReturn(b.getString("id"), LocalDate.parse(b.getString("date")), b.optString("description"), b.getLong("pence")) })
            }.getOrNull()
        }
    }

    /** The cards with the changes made on this phone since the last sync. */
    fun giftCards(): List<GiftCard> = GiftCards.view(syncedGiftCards(), giftActions(), entries())

    /** Gives the card a name of your own; the laptop takes it at the next sync. */
    fun renameGiftCard(cardId: String, label: String) = transaction {
        val name = mask(label).trim()
        GiftCards.nameProblem(name)?.let { throw IllegalArgumentException(it) }
        if (giftCards().none { it.id == cardId }) throw IllegalArgumentException("That card is not known yet.")
        queue(GiftAction("rename", card = cardId, label = name))
    }

    /** The card bought by payment [id]: the laptop may know it by another statement's id. */
    private fun cardOf(id: String): GiftCard? {
        val cards = giftCards()
        val entry by lazy { entries().firstOrNull { it.id == id } }
        return cards.firstOrNull { it.id == id } ?: cards.singleOrNull { it.date == entry?.date && it.paid == -(entry?.pence ?: 0) }
    }

    /** What the gift card bought by payment [id] is worth, or null while that is not known. */
    fun giftValue(id: String): Long? = cardOf(id)?.takeIf { !it.assumed }?.face
        ?: giftActions().lastOrNull { it.kind == "value" && it.card == id }?.label?.toLongOrNull()

    /**
     * Says cards are used up, without saying on what: no spending is added. Bills up to [until] can still be put on
     * them; null puts back what is left. The laptop takes it at the next sync.
     */
    fun setCardsUsed(ids: List<String>, until: LocalDate?) = transaction {
        val known = giftCards().map { it.id }.toSet()
        if (ids.isEmpty() || !known.containsAll(ids)) throw IllegalArgumentException("Unknown gift card.")
        // Your last word on each is enough, and a sync takes only so many changes.
        val left = giftActionsJson().let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .filterNot { it.optString("kind") == "used" && it.optString("card") in ids }
        setSetting(GIFT_ACTIONS, org.json.JSONArray(left).toString())
        queue(*ids.map { GiftAction("used", card = it, label = until?.toString().orEmpty()) }.toTypedArray())
    }

    /** Payments you said were not for a gift card, so they are not suggested again. */
    fun notCardBacks(): Set<String> {
        val a = runCatching { org.json.JSONArray(setting(GIFT_NOT_BACK) ?: "[]") }.getOrDefault(org.json.JSONArray())
        val said = (0 until a.length()).map { a.getString(it) }.toMutableSet()
        for (g in giftActions()) if (g.kind == "notback") said += g.payment
        return said
    }

    /**
     * Says a friend paid you back for these cards with one payment, or, when it is null, that nobody did. Only the
     * cards' price is taken from it: the rest can cover other cards, or be for something else.
     */
    fun setCardsBack(ids: List<String>, paymentId: String?) = transaction {
        val cards = giftCards()
        val own = ids.map { id -> cards.firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown gift card.") }
        val payment = paymentId?.let { id -> entries().firstOrNull { it.id == id } ?: throw IllegalArgumentException("Unknown payment.") }
        if (payment != null) {
            if (own.any { it.uses.isNotEmpty() }) throw IllegalArgumentException("Something was bought with this card. Unlink that first.")
            if (own.any { it.date.isAfter(payment.date) }) throw IllegalArgumentException("That was received before the card was bought.")
            val free = GiftBack.received(marked(), cards.filter { it.id !in ids }).firstOrNull { it.id == payment.id }?.free ?: 0
            if (own.sumOf { it.paid } > free) throw IllegalArgumentException("Only ${Money.format(free)} of that payment is left to match.")
        }
        // Your last word on each card is enough.
        val left = giftActionsJson().let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .filterNot { it.optString("kind") == "back" && it.optString("card") in ids }
        setSetting(GIFT_ACTIONS, org.json.JSONArray(left).toString())
        queue(*ids.map { GiftAction("back", card = it, payment = payment?.id.orEmpty(), label = payment?.let { p -> "${p.date}|${p.pence}" }.orEmpty()) }.toTypedArray())
    }

    /** Says a payment was not for a gift card, so it is not suggested again. */
    fun notCardBack(paymentId: String) = transaction { queue(GiftAction("notback", payment = paymentId)) }

    /** Moves a card to the grocery cards or the shopping ones. */
    fun setCardKind(id: String, kind: CardKind) = transaction {
        if (giftCards().none { it.id == id }) throw IllegalArgumentException("Unknown gift card.")
        queue(GiftAction("kind", card = id, label = kind.key))
    }

    /** What a gift card is worth, often more than you paid. Bills come off this. The laptop takes it at the next sync. */
    fun setGiftValue(id: String, face: Long) = transaction {
        val card = cardOf(id)
        GiftCards.valueProblem(card, face)?.let { throw IllegalArgumentException(it) }
        if (card == null && entries().none { it.id == id && it.category == Categories.GIFT_CARDS }) throw IllegalArgumentException("Unknown gift card.")
        queue(GiftAction("value", card = card?.id ?: id, label = face.toString()))
    }

    /** Says which card paid for a gift card payment. The laptop works out what it cost you at the next sync. */
    fun linkGiftPayment(paymentId: String, cardId: String) = transaction {
        val payment = entries().firstOrNull { it.id == paymentId } ?: throw IllegalArgumentException("Unknown payment.")
        GiftCards.linkProblem(giftCards(), payment, cardId)?.let { throw IllegalArgumentException(it) }
        queue(GiftAction("link", card = cardId, payment = paymentId))
    }

    /** Takes a payment off its card again, at its full value, waiting for a card. */
    fun unlinkGiftPayment(paymentId: String) = transaction {
        val actions = giftActions()
        // Linked here and not sent yet: the link is simply dropped.
        if (actions.any { it.kind == "link" && it.payment == paymentId }) {
            setSetting(GIFT_ACTIONS, org.json.JSONArray(giftActionsJson().let { a -> (0 until a.length()).map { a.getJSONObject(it) }
                .filterNot { it.optString("kind") == "link" && it.optString("payment") == paymentId } }).toString())
            return@transaction
        }
        val uses = syncedGiftCards().flatMap { it.uses }.filter { it.paymentId == paymentId }
        if (uses.isEmpty()) throw IllegalArgumentException("That payment is not linked to a card.")
        if (uses.any { !it.canUnlink }) throw IllegalArgumentException("A purchase recorded on the laptop is undone there.")
        db.execSQL("UPDATE transactions SET pence = ? WHERE id = ? AND account = ?", arrayOf<Any>(-uses.sumOf { it.value }, paymentId, GIFT_ACCOUNT))
        queue(GiftAction("unlink", payment = paymentId))
    }

    /**
     * Says whether this one payment bought a gift card. If not, it goes back to its usual category. Other
     * payments to the same person or shop are never touched. Returns the category it is now in.
     */
    fun markGift(id: String, gift: Boolean): String = transaction {
        // A card from the laptop can be a payment this phone read from another statement, with its own id.
        val card = syncedGiftCards().firstOrNull { it.id == id }
        val all = entries()
        val entry = all.firstOrNull { it.id == id }
            ?: card?.let { c -> all.singleOrNull { it.date == c.date && it.pence == -c.paid && it.category == Categories.GIFT_CARDS } }
        val description = entry?.description ?: card?.description ?: throw IllegalArgumentException("Unknown payment.")
        val category = if (gift) Categories.GIFT_CARDS
            else Categories.notGift(description, entry?.pence ?: -(card?.paid ?: 0), rules(), country)
        // Otherwise setCategory sends it: the payment is here, under this id, and changes category.
        if (entry?.id != id || entry.category == category) { checkNotUsed(id, category); queue(GiftAction("category", card = id, label = category)) }
        if (entry != null) setCategory(entry.id, category, similar = false)
        category
    }

    private fun checkNotUsed(cardId: String, category: String) {
        if (category != Categories.GIFT_CARDS && giftCards().any { it.id == cardId && it.uses.isNotEmpty() })
            throw IllegalArgumentException("This gift card has purchases against it. Unlink those first; ones recorded on the laptop are undone there.")
    }

    /** A bill read as paid by gift card that was not: cash is final, a bank card waits for its statement. */
    fun notByGiftCard(paymentId: String, cash: Boolean) = transaction {
        if (giftCards().any { c -> c.uses.any { it.paymentId == paymentId } })
            throw IllegalArgumentException("That payment is linked to a gift card. Unlink it first.")
        val payment = entries().firstOrNull { it.id == paymentId && it.account == GIFT_ACCOUNT }
            ?: throw IllegalArgumentException("Unknown gift card payment.")
        val account = if (cash) "Cash" else AWAITING
        db.execSQL("UPDATE transactions SET account = ? WHERE id = ?", arrayOf<Any>(account, payment.id))
        queue(GiftAction("paid", payment = payment.id, label = account))
        retryBills() // the bank's payment may be here already
        refresh()
    }

    /**
     * What a bill calls a card was a gift card, such as a one4all Visa: no bank statement will show it, so it no longer
     * waits for one. With a part already paid by gift card it stays one payment, all of it by gift card.
     */
    fun paidByGiftCard(paymentId: String) = transaction {
        val payment = entries().firstOrNull { it.id == paymentId } ?: throw IllegalArgumentException("Unknown payment.")
        if (payment.account == GIFT_ACCOUNT) return@transaction
        if (payment.account != AWAITING && payment.account != "Cash")
            throw IllegalArgumentException("This payment is on a bank statement, so your bank paid it, not a gift card.")
        db.execSQL("UPDATE transactions SET account = ? WHERE id = ?", arrayOf<Any>(GIFT_ACCOUNT, paymentId))
        queue(GiftAction("paid", payment = paymentId, label = GIFT_ACCOUNT))
        refresh()
    }

    fun setNote(id: String, note: String) =
        db.execSQL("UPDATE transactions SET note = ? WHERE id = ?", arrayOf<Any>(mask(note).take(200), id))

    data class Moved(val category: String, val keyword: String, val others: Int)

    /**
     * Files these payments, and only these, under a category. With a [keyword], later payments that have it
     * and no category of their own follow; ones you filed by hand are never moved.
     */
    fun file(ids: List<String>, category: String, keyword: String = ""): Int = transaction {
        val name = category.trim().replace(Regex("\\s+"), " ")
        require(name.length in 2..40 && name.any { it.isLetterOrDigit() }) { "A category name needs 2 to 40 letters or numbers." }
        val gift = name == Categories.GIFT_CARDS
        ensureCategory(name)
        for (id in ids) {
            if (gift) { checkNotUsed(id, name); queue(GiftAction("category", card = id, label = name)) }
            db.execSQL("UPDATE transactions SET category = ?, manual = 1, paired = NULL WHERE id = ?", arrayOf<Any>(name, id))
        }
        if (keyword.length >= 3 && (!gift || Categories.giftShop(keyword))) putRule(keyword, name)
        refresh()
        ids.size
    }

    /** With [similar], the payee's first words become a rule that moves matching payments now and later. */
    fun setCategory(id: String, category: String, similar: Boolean): Moved = transaction {
        val name = category.trim().replace(Regex("\\s+"), " ")
        require(name.length in 2..40 && name.any { it.isLetterOrDigit() }) { "A category name needs 2 to 40 letters or numbers." }
        val (description, before) = db.rawQuery("SELECT description, category FROM transactions WHERE id = ?", arrayOf(id))
            .use { if (it.moveToFirst()) it.getString(0) to it.getString(1) else null } ?: throw IllegalArgumentException("Unknown transaction.")
        val gift = name == Categories.GIFT_CARDS
        if (gift || before == Categories.GIFT_CARDS) {
            checkNotUsed(id, name)
            // Sent as a change of its own: at a sync the laptop's older choice would otherwise win.
            if (name != before) queue(GiftAction("category", card = id, label = name))
        }
        ensureCategory(name)
        db.execSQL("UPDATE transactions SET category = ?, manual = 1, paired = NULL WHERE id = ?", arrayOf<Any>(name, id))
        // One payment to someone buying a gift card does not make the rest gift cards.
        val keyword = if (similar) Categories.keyOf(description).takeUnless { gift && !Categories.giftShop(it) }.orEmpty() else ""
        var others = 0
        if (keyword.isNotEmpty()) {
            putRule(keyword, name)
            // The rule is your latest word on these payments, so it also replaces earlier hand-set ones,
            // except those marked as gift cards one by one.
            db.rawQuery("SELECT id, description FROM transactions WHERE id <> ? AND NOT (manual = 1 AND category = ?)",
                arrayOf(id, Categories.GIFT_CARDS)).use { c ->
                while (c.moveToNext()) if (c.getString(1).lowercase(Locale.UK).contains(keyword)) {
                    db.execSQL("UPDATE transactions SET manual = 0 WHERE id = ?", arrayOf<Any>(c.getString(0)))
                    others++
                }
            }
        }
        refresh()
        Moved(name, keyword, others)
    }

    private fun putRule(keyword: String, category: String) {
        db.execSQL("INSERT OR REPLACE INTO rules (keyword, category) VALUES (?, ?)", arrayOf<Any>(keyword, category))
        db.execSQL("INSERT OR REPLACE INTO rule_changes (keyword, removed) VALUES (?, 0)", arrayOf<Any>(keyword))
    }

    private fun ruleChangesJson() = org.json.JSONArray().also { a ->
        db.rawQuery("SELECT keyword, removed FROM rule_changes", emptyArray<String>()).use { c ->
            while (c.moveToNext()) a.put(org.json.JSONObject().put("keyword", c.getString(0)).put("removed", c.getInt(1) == 1))
        }
    }

    fun removeRule(keyword: String) = transaction {
        db.execSQL("DELETE FROM rules WHERE keyword = ?", arrayOf<Any>(keyword))
        // The laptop has it too, and would send it back.
        db.execSQL("INSERT OR REPLACE INTO rule_changes (keyword, removed) VALUES (?, 1)", arrayOf<Any>(keyword))
        refresh()
    }

    /** 0 removes it. A new budget has no end; changing one keeps the months it covers. */
    fun setBudget(category: String, pence: Long) {
        require(pence >= 0) { "A budget cannot be negative." }
        val now = java.time.Instant.now().toString()
        val running = budgetList().any { it.category == category && (it.covers(YearMonth.now()) || (it.first ?: YearMonth.now()) > YearMonth.now()) }
        when {
            pence == 0L -> if (running) db.execSQL(
                "UPDATE budgets SET pence = 0, first_month = NULL, last_month = NULL, changed = ? WHERE category = ?", arrayOf<Any>(now, category))
            running -> db.execSQL("UPDATE budgets SET pence = ?, changed = ? WHERE category = ?", arrayOf<Any>(pence, now, category))
            else -> db.execSQL("INSERT OR REPLACE INTO budgets (category, pence, first_month, last_month, recurring, changed) "
                + "VALUES (?, ?, NULL, NULL, 1, ?)", arrayOf<Any>(category, pence, now))
        }
    }

    private fun ensureCategory(name: String) {
        if (name !in Categories.all(country)) db.execSQL("INSERT OR IGNORE INTO categories (name) VALUES (?)", arrayOf<Any>(name))
    }

    /** Re-applies rules to every payment not set by hand, then pairs transfers between your accounts. */
    private fun refresh() {
        for (keyword in giftRules()) db.execSQL("DELETE FROM rules WHERE keyword = ?", arrayOf<Any>(keyword))
        val rules = rules()
        val all = db.rawQuery("SELECT id, date, account, description, pence, category, manual FROM transactions", emptyArray<String>())
            .use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val manual = c.getInt(6) == 1
                        val category = if (manual) c.getString(5) else Categories.categorise(c.getString(3), c.getLong(4), rules, country)
                        add(Txn(c.getString(0), c.getString(1), c.getString(2), c.getString(3), c.getLong(4), category, manual))
                    }
                }
            }
        Transfers.match(all)
        for (t in all) db.execSQL("UPDATE transactions SET category = ?, paired = ? WHERE id = ?",
            arrayOf<Any?>(t.category, t.pairedWith, t.id))
        // Both parts of a bill are the same kind of spending.
        for ((main, part) in giftParts())
            db.execSQL("UPDATE transactions SET category = (SELECT category FROM transactions WHERE id = ?) WHERE id = ?", arrayOf<Any>(main, part.id))
    }
}
