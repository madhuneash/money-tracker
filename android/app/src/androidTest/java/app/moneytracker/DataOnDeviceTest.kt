package app.moneytracker

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.core.Backup
import app.moneytracker.core.BillDraft
import app.moneytracker.core.BillItem
import app.moneytracker.core.Shape
import app.moneytracker.core.Country
import app.moneytracker.core.Csv
import app.moneytracker.core.Foreign
import app.moneytracker.core.Trip
import app.moneytracker.core.Trips
import app.moneytracker.core.GiftBack
import app.moneytracker.core.GiftCards
import app.moneytracker.core.Row
import app.moneytracker.data.Importer
import app.moneytracker.data.Repository
import app.moneytracker.security.KeyStoreProblem
import app.moneytracker.security.Vault
import app.moneytracker.ui.read as readBackup
import app.moneytracker.ui.write as writeBackup
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/**
 * The encrypted database and the PIN lock, on a real Android key store (run on the emulator).
 * Only made-up payments are used. Each test starts from nothing and leaves nothing behind.
 */
@RunWith(AndroidJUnit4::class)
class DataOnDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = context.applicationContext as MoneyTrackerApp
    private val vault get() = app.session.vault
    private var repo: Repository? = null

    private val statement = """
        Date,Description,Amount
        01/11/2026,TESCO STORES 1234,-45.20
        01/11/2026,TESCO STORES 1234,-45.20
        03/11/2026,ACME LTD SALARY,2500.00
        08/11/2026,EE LIMITED,-20.00
        10/11/2026,COSTA COFFEE,-3.10
        12/11/2026,MYSTERY PAYEE,-7.00
    """.trimIndent()

    /** Read by the laptop's model but not proved: only you can add it, however often it is tried again. */
    /** One figure of a till receipt's total misread: its items and the bank agree, so it is the same payment. */
    @Test fun aMisreadTotalIsNotASecondPayment() {
        val r = open()
        val items = listOf(BillItem("Madeup milk", 1, 820), BillItem("Madeup rice", 1, 3000))
        r.add("Northgate current", listOf(Row(LocalDate.of(2026, 12, 16), "TESCO STORES LEEDS", -3820)), "statement")
        val done = r.saveBill(BillDraft("Tesco", "2026-12-16", 3829, "card", items))
        assertEquals("saved", done.status)
        assertTrue(done.note, "£38.20" in done.note)
        // The bill first, its statement later.
        r.saveBill(BillDraft("Lidl", "2026-12-20", 3829, "card", items))
        assertEquals(1, r.entries().count { it.account == Repository.AWAITING })
        r.add("Northgate current", listOf(Row(LocalDate.of(2026, 12, 21), "LIDL GB LEEDS", -3820)), "statement")
        r.retryBills()
        assertEquals(listOf(-3820L, -3820L), r.entries().map { it.pence })
    }

    /** A gift card can be named, valued and used up with no laptop at all. */
    @Test fun giftCardsWithoutALaptop() {
        val r = open()
        r.add("Northgate current", listOf(Row(LocalDate.of(2026, 11, 27), "AMAZON GIFT CARD", -5000)), "statement")
        val card = r.giftCards().single()
        assertEquals("nobody's discount is guessed", "5000 true", "${card.face} ${card.assumed}")
        r.setGiftValue(card.id, 6000); r.renameGiftCard(card.id, "Amazon card")
        assertEquals("6000 Amazon card", r.giftCards().single().let { "${it.face} ${it.name}" })
    }

    @Test fun anUnprovedReadingWaits() {
        val r = open()
        val bill = BillDraft("Hill Shop", "2026-11-05", 3050, "card", listOf(BillItem("Copper kettle", 1, 3050)), readBy = "the laptop's model", unsure = "the payments do not add up to the total")
        assertEquals("review", r.saveBill(bill).status)
        repeat(2) { r.retryBills() }
        val waiting = r.pendingBills().single()
        assertEquals("the payments do not add up to the total", waiting.draft.unsure)
        assertTrue(waiting.note, waiting.note.endsWith("Please check it."))
        assertEquals(0, r.entries().size)
        assertEquals("saved", r.addChecked(waiting.id, waiting.draft).status)
        assertEquals("1 0", "${r.entries().size} ${r.pendingBills().size}")
    }

    /** A bank the app has no reader for, as a real PDF: asked about once, then known; undone; forgotten; shared with the laptop. */
    @Test fun anyBanksStatement() {
        val page = """
            Madeup Building Society                      www.madeupsociety.co.uk
            Date         Description                     Money out    Money in     Balance
            1 Nov 2026   Opening balance                                            100.00
            2 Nov 2026   CORNER SHOP                         12.50                   87.50
            3 Nov 2026   SALARY EXAMPLE LTD                             1,000.00   1,087.50
            30 Nov 2026  Closing balance                                          1,087.50
        """.trimIndent()
        val session = app.session
        session.open(vault.create("246824".toCharArray()))
        val importer = Importer(context)
        fun import(text: String, typed: Pair<Long, Long>? = null, answer: Importer.Answer? = null) =
            importer.import(session, pdf(text), null, null, typed, answer)

        val shown = import(page)
        assertEquals("Madeupsociety 2 true", "${shown.learn?.account} ${shown.learn?.rows?.size} ${shown.learn?.remember}")
        assertEquals("nothing is kept until you say so", 0, session.repo!!.entries().size)
        val answer = Importer.Answer("Example savings", Country.UK, true)
        val done = import(page, answer = answer)
        assertEquals("2 Example savings", "${done.added} ${done.account}")
        assertEquals(listOf(-1250L, 100000L), session.repo!!.entries().map { it.pence }.sorted())
        assertEquals(10000L, session.repo!!.openings().single().pence)
        val again = import(page)
        assertEquals("known now, and nothing twice", "0 Example savings null", "${again.added} ${again.account} ${again.learn}")

        session.repo!!.removeImport(done.importId!!)
        assertEquals("undone, with its starting balance", 0, session.repo!!.entries().size + session.repo!!.openings().size)
        assertTrue(import(page.replace("12.50 ", "13.50 ")).error!!.startsWith("The payments read do not add up"))

        // No balances printed: asked for, and checked.
        val bare = page.lines().filterNot { "balance " in it }.joinToString("\n")
        assertTrue(import(bare).needsBalances)
        assertTrue(import(bare, 10000L to 5L).error!!.startsWith("The payments read do not add up"))
        assertEquals(2, import(bare, 10000L to 108750L).added)

        val r = session.repo!!
        val key = r.layouts().single().key
        val sent = r.syncPayload().getJSONArray("layouts").getJSONObject(0)
        assertEquals("Example savings", sent.getString("account"))
        val last = r.lastImport()
        r.mergeFromLaptop(JSONObject().put("transactions", JSONArray()).put("layouts", JSONArray()
            .put(JSONObject().put("key", key).put("account", "Older").put("auto", 1).put("changed", "2026-01-01T00:00:00.000Z"))
            .put(JSONObject().put("key", "other|date,details,amount").put("account", "Other").put("auto", 0).put("changed", "2026-01-02T00:00:00.000Z"))))
        assertEquals(listOf("Example savings", "Other"), r.layouts().map { it.account })
        assertThrows("the laptop has them now", IllegalArgumentException::class.java) { r.removeImport(last) }
        r.forgetLayout(key)
        r.mergeFromLaptop(JSONObject().put("transactions", JSONArray()).put("layouts", JSONArray().put(sent)))
        assertEquals("forgotten stays forgotten", listOf("Other"), r.layouts().map { it.account })
    }

    private fun pdf(text: String): android.net.Uri {
        val paint = android.graphics.Paint().apply { typeface = android.graphics.Typeface.MONOSPACE; textSize = 10f }
        val document = android.graphics.pdf.PdfDocument()
        val page = document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(700, 400, 1).create())
        text.lines().forEachIndexed { n, line -> page.canvas.drawText(line, 24f, 40f + n * 14f, paint) }
        document.finishPage(page)
        val file = File(context.cacheDir, "statement-test.pdf")
        file.outputStream().use(document::writeTo)
        document.close()
        return android.net.Uri.fromFile(file)
    }

    @Before fun clean() = reset()
    @After fun tidy() = reset()

    private fun reset() {
        app.session.lock()
        repo?.close()
        repo = null
        Repository.delete(context)
        vault.destroy()
        File(context.filesDir, "test-fail-keys").delete()
        File(context.cacheDir, "statement-test.pdf").delete()
    }

    private fun open(): Repository = Repository.open(context, ByteArray(32) { it.toByte() }).also { repo = it }

    // ------------------------------------------------------------ the database

    /** The database file itself, as an older version of the app left it. */
    private fun <T> raw(use: (net.zetetic.database.sqlcipher.SQLiteDatabase) -> T): T {
        repo?.close(); repo = null
        val db = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(File(context.noBackupFilesDir, Country.UK.file).path, ByteArray(32) { it.toByte() },
            null, net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE, null, null)
        try { return use(db) } finally { db.close() }
    }

    @Test fun anOlderDatabaseIsBroughtUpToDate() {
        open().add("Monzo", Csv.parse(statement), "statement")
        raw { db -> for (t in listOf("rule_changes", "trips", "trip_payments", "foreign_amounts", "payment_shops", "chats")) db.execSQL("DROP TABLE $t")
            for (c in listOf("read_by", "unsure")) db.execSQL("ALTER TABLE bills DROP COLUMN $c")
            db.execSQL("ALTER TABLE layouts DROP COLUMN shape")
            db.execSQL("INSERT INTO layouts (key, account, auto, changed) VALUES ('madeupbank|date', 'Made-up savings', 1, '2026-10-01T00:00:00.000Z')")
            db.execSQL("INSERT INTO bills (id, shop, date, total, tender, items, note) VALUES ('old', 'Tea Room', '', 450, 'card', '[]', 'No date')")
            db.version = 10 }
        val r = open()
        assertEquals("nothing lost", 6, r.entries().size)
        assertEquals("a bill already waiting still waits", "Tea Room 450 ", r.pendingBills().single().draft.let { "${it.shop} ${it.total} ${it.unsure}" })
        // A bank learned before is still known, and how to read a new kind can now be kept and shared; a damaged one cannot.
        assertEquals("Made-up savings true", r.layout("madeupbank|date")!!.let { "${it.account} ${it.auto}" })
        assertEquals(emptyList<String>(), r.shapes())
        val shape = Shape(1, "day_month_year", "plain", listOf("anfangssaldo"), listOf("endsaldo"), emptyList()).json()
        r.saveLayout("otherbank|shape|1", "Other", true, shape)
        fun layout(key: String, shape: String) = JSONObject().put("key", key).put("account", "Synced").put("auto", 1).put("changed", "2099-01-01T00:00:00.000Z").put("shape", shape)
        val sentShapes = r.syncPayload().getJSONArray("layouts").let { l -> (0 until l.length()).map { l.getJSONObject(it).getString("shape") } }
        assertEquals(listOf("", shape), sentShapes.sorted())
        r.mergeFromLaptop(JSONObject().put("transactions", JSONArray()).put("layouts", JSONArray().put(layout("b|shape|2", "{\"dateWord\":99}")).put(layout("madeupbank|date", ""))))
        assertEquals("a damaged one is dropped", listOf(shape), r.shapes())
        r.forgetLayout("otherbank|shape|1")
        assertEquals("forgotten with its bank", emptyList<String>(), r.shapes())
        assertEquals("changes since the last sync can be read", 0, r.syncPayload().getJSONArray("ruleChanges").length())
        val e = r.entries().first { it.description == "TESCO STORES 1234" }
        r.setCategory(e.id, "Shopping", similar = true)
        assertEquals(1, r.syncPayload().getJSONArray("ruleChanges").length())
        r.saveTrip(Trip("", "Goa", LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 9)))
        assertEquals("Goa", r.trips().single().name)
        r.saveBill(BillDraft("Acme", "2026-10-14", 700, "card", listOf(BillItem("Tea", 1, 700))))
        r.setShop(r.entries().single { it.description == "Acme" }.id, "Corner Shop")
        assertEquals("the shop can be corrected", 1, r.syncPayload().getJSONArray("shops").length())
    }

    private fun Repository.views() = Trips.views(trips(), entries(), tripChoices(), foreignAmounts(), Country.UK)

    @Test fun tripsAreKeptAndSynced() {
        val r = open()
        r.add("Monzo", listOf(Row(LocalDate.of(2026, 6, 1), "MADEUP CAFE INNSBRUCK AUT", -2000, foreign = Foreign("EUR", 2340)),
            Row(LocalDate.of(2026, 3, 1), "MADEUP AIRWAYS", -20000), Row(LocalDate.of(2026, 6, 2), "MADEUP GROCER LEEDS GBR", -1500)), "statement")
        val id = r.saveTrip(Trip("", "Tyrol", LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 5), 50000, "hotel:10000"))
        assertThrows(IllegalArgumentException::class.java) { r.saveTrip(Trip("", "tyrol", LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 5))) }
        assertEquals("abroad in its dates; the one at home is only asked about", "2000 1", r.views().single().let { "${it.spent} ${it.maybe.size}" })
        val flight = r.entries().first { it.description == "MADEUP AIRWAYS" }.id
        r.setTripPayments(listOf(flight), id, "flights:15000,hotel:5000")
        assertThrows(IllegalArgumentException::class.java) { r.setTripPayments(listOf(flight), id, "flights:1,hotel:1") }
        assertEquals("a booking for two things", listOf(15000L, 5000L, 2000L), r.views().single().kinds.filter { it.pence > 0 }.map { it.pence })
        val typed = r.addOnTrip(id, LocalDate.of(2026, 6, 3), "Madeup market", 855, "food", Foreign("EUR", 1000))
        assertEquals("a cash payment in the month too", "Cash Eating out -855", r.entries().first { it.id == typed }.let { "${it.account} ${it.category} ${it.pence}" })
        assertEquals("EUR 10.00", r.views().single().payments.first { it.entry.id == typed }.foreign.toString())

        // The laptop's newer change wins, an older or odd one does not, and a removed trip stays removed.
        val sent = r.syncPayload().getJSONObject("trips")
        assertEquals("1 2 2", listOf("trips", "payments", "foreign").joinToString(" ") { sent.getJSONArray(it).length().toString() })
        fun reply(trips: JSONArray = JSONArray(), payments: JSONArray = JSONArray()) = r.mergeFromLaptop(JSONObject().put("transactions", JSONArray())
            .put("trips", JSONObject().put("trips", trips).put("payments", payments)))
        reply(payments = JSONArray().put(JSONObject().put("id", flight).put("trip", "").put("kind", "").put("changed", "2020-01-01T00:00:00Z")).put(5))
        assertEquals(22855L, r.views().single().spent)
        reply(payments = JSONArray().put(JSONObject().put("id", flight).put("trip", "").put("kind", "").put("changed", "2099-01-01T00:00:00Z"))
            .put(JSONObject().put("id", typed).put("trip", "").put("kind", "rent").put("changed", "2099-01-01T00:00:00Z")))
        assertEquals("the flight taken off on the laptop", 2855L, r.views().single().spent)
        r.removeTrip(id)
        reply(JSONArray().put(sent.getJSONArray("trips").getJSONObject(0)))
        assertEquals("removed stays removed; its payments stay", "0 4", "${r.trips().size} ${r.entries().size}")
        r.deleteManual(typed)
        assertEquals("nothing left behind", "1 1", "${r.tripChoices().size} ${r.foreignAmounts().size}")
    }

    /**
     * People who already have the app only get new tables and columns when the version goes up. If this fails, raise
     * Repository's VERSION, extend the test above, and only then write the new list here.
     */
    @Test fun newTablesComeWithANewVersion() {
        open()
        val tables = raw { db ->
            fun column(sql: String, n: Int) = db.rawQuery(sql, emptyArray<String>()).use { c -> buildList { while (c.moveToNext()) add(c.getString(n)) } }
            column("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name <> 'android_metadata' ORDER BY name", 0)
                .joinToString(" ") { it + ":" + column("PRAGMA table_info($it)", 1).size }
        }
        assertEquals("16 bill_orders:5 bills:10 budgets:6 categories:2 chats:4 deleted:1 foreign_amounts:3 imports:6 items:6 layouts:5 openings:3 payment_dates:3 payment_shops:3 rule_changes:2 rules:2 settings:2 transactions:11 trip_payments:4 trips:8",
            "${Repository.version} $tables")
    }

    @Test fun importIsCountedOnce() {
        val r = open()
        assertEquals(6, r.add("Monzo", Csv.parse(statement), "statement"))
        assertEquals("the same statement again adds nothing", 0, r.add("Monzo", Csv.parse(statement), "statement"))
        val entries = r.entries()
        assertEquals(6, entries.size)
        assertEquals("two identical purchases are both kept", 2, entries.count { it.description == "TESCO STORES 1234" })
        assertEquals("Groceries", entries.first { it.description.startsWith("TESCO") }.category)
        assertEquals("Income", entries.first { it.description.startsWith("ACME") }.category)
        assertEquals("both tries are in the history", listOf(0, 6), r.imports().map { it.added })
    }

    /** A backup made on one phone opens on another behind a new PIN, with everything in it, for both countries. */
    @Test fun backupMovesToANewPhone() {
        val s = app.session
        val file = File(context.cacheDir, "test.mtbackup")
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            s.open(vault.create("123456".toCharArray()))
            s.main!!.add("Monzo", Csv.parse(statement), "statement")
            s.main!!.setSetting("laptop.host", "laptop.example")
            s.withRepo(Country.INDIA) { it.add("HDFC", Csv.parse("Date,Description,Amount\n02/11/2026,CHAI SHOP,-40.00"), "statement") }
            val uri = android.net.Uri.fromFile(file)
            writeBackup(context, uri, Backup.seal(s.backup(context), "correct horse 7"))
            assertEquals("still open after the backup", 6, s.main!!.entries().size)
            assertFalse("locked", String(file.readBytes(), Charsets.ISO_8859_1).contains("TESCO"))
            // The new phone: nothing set up, and different hardware keys.
            s.eraseAll()
            assertFalse(vault.isSetUp)
            try { Backup.open(readBackup(context, uri), "wrong horse 77"); fail("opened with the wrong password") } catch (e: Backup.WrongPassword) { }
            s.restore(Backup.open(readBackup(context, uri), "correct horse 7"), "987654".toCharArray())
            assertEquals(6, s.main!!.entries().size)
            assertEquals("laptop.example", s.main!!.setting("laptop.host"))
            assertEquals(1, s.withRepo(Country.INDIA) { it.entries().size })
            s.lock()
            assertTrue("the old PIN is not in the backup", vault.unlock("123456".toCharArray()) is Vault.PinResult.Wrong)
            s.open((vault.unlock("987654".toCharArray()) as Vault.PinResult.Unlocked).key)
            assertEquals(6, s.main!!.entries().size)
        }
        file.delete()
    }

    /** An update must keep everything a phone already holds: payments, items and bills left to check. */
    @Test fun olderDatabaseKeepsItsData() {
        val r = open()
        r.add("Monzo", Csv.parse(statement), "statement")
        val tesco = r.entries().first { it.description.startsWith("TESCO") }
        r.setItems(tesco.id, listOf(BillItem("Bread", 1, 150)))
        r.saveBill(BillDraft("Boots", "", 700, "gift", listOf(BillItem("Soap", 1, 700))))
        val before = r.entries()
        r.close(); repo = null
        // As version 6 left it: no gift column on waiting bills.
        val file = File(context.noBackupFilesDir, Country.UK.file)
        val old = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(file.path, ByteArray(32) { it.toByte() }, null,
            net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE, null, null)
        old.execSQL("ALTER TABLE bills DROP COLUMN gift")
        old.execSQL("DROP TABLE bill_orders")
        old.execSQL("DROP TABLE payment_dates")
        old.version = 6
        old.close()
        val after = open()
        assertEquals(before, after.entries())
        assertEquals(listOf(BillItem("Bread", 1, 150)), after.itemsOf(tesco.id))
        val bill = after.pendingBills().single().draft
        assertEquals(BillDraft("Boots", "", 700, "gift", listOf(BillItem("Soap", 1, 700))), bill)
    }

    @Test fun startingSavingsAreOptionalAndSync() {
        val r = open()
        val laptop = { pence: Long, changed: String -> JSONObject().put("transactions", JSONArray())
            .put("savingsStart", JSONObject().put("pence", pence).put("changed", changed)) }
        assertEquals("not used unless added", 0L, r.savingsStart())
        assertFalse("and not sent", r.syncPayload().has("savingsStart"))
        r.mergeFromLaptop(JSONObject().put("transactions", JSONArray()).put("savingsStart", JSONObject.NULL))
        assertEquals("nor on the laptop", 0L, r.savingsStart())
        r.setSavingsStart(250000)
        assertEquals(250000L, r.syncPayload().getJSONObject("savingsStart").getLong("pence"))
        r.mergeFromLaptop(laptop(100, "2026-01-01T00:00:00Z"))
        assertEquals("an older change does not win", 250000L, r.savingsStart())
        r.mergeFromLaptop(laptop(-5, "2098-01-01T00:00:00Z"))
        assertEquals("nor an odd one", 250000L, r.savingsStart())
        r.mergeFromLaptop(laptop(300000, "2097-01-01T00:00:00Z"))
        assertEquals("a newer one does", 300000L, r.savingsStart())
        r.mergeFromLaptop(laptop(0, "2098-01-01T00:00:00Z"))
        assertEquals("removed on the laptop", 0L, r.savingsStart())
    }

    @Test fun creditLimitIsNeverAnOpeningBalance() {
        val r = open()
        val card = "HSBC Rewards credit card"
        val day = LocalDate.of(2026, 11, 5)
        r.opening(card, day, 600000)
        assertEquals("not taken", 0, r.openings().size)
        r.close(); repo = null
        // One saved by an earlier version is ignored, not sent to the laptop, and gives way to a real figure.
        val old = net.zetetic.database.sqlcipher.SQLiteDatabase.openDatabase(File(context.noBackupFilesDir, Country.UK.file).path,
            ByteArray(32) { it.toByte() }, null, net.zetetic.database.sqlcipher.SQLiteDatabase.OPEN_READWRITE, null, null)
        old.execSQL("INSERT INTO openings (account, date, pence) VALUES ('$card', '2026-11-05', 600000)")
        old.close()
        val again = open()
        assertEquals(0, again.openings().size)
        assertEquals(0, again.syncPayload().getJSONArray("openings").length())
        again.opening(card, day, -5000)
        assertEquals(-5000L, again.openings().single().pence)
        again.opening("HSBC debit", day, 12000)
        assertEquals("a bank account can start with money", 2, again.openings().size)
    }

    @Test fun dataIsEncryptedAtRest() {
        open().add("Monzo", Csv.parse(statement), "statement")
        repo!!.close(); repo = null
        val bytes = File(context.noBackupFilesDir, "money.db").readBytes()
        val text = String(bytes, Charsets.ISO_8859_1)
        assertFalse("payee names are not readable in the file", text.contains("TESCO") || text.contains("SQLite format"))
        val wrong = runCatching { Repository.open(context, ByteArray(32) { 7 }).entries() }
        assertTrue("a wrong key cannot open it", wrong.isFailure)
        assertEquals("the right key still can", 6, open().entries().size)
    }

    @Test fun categoriesRulesAndBudgets() {
        val r = open()
        r.add("Monzo", Csv.parse(statement), "statement")
        val mystery = r.entries().first { it.description == "MYSTERY PAYEE" }
        val moved = r.setCategory(mystery.id, "Hobbies", similar = true)
        assertEquals("Hobbies", moved.category)
        assertEquals("mystery payee", moved.keyword)
        assertTrue("new category offered", "Hobbies" in r.categories())
        assertEquals("Hobbies", r.rules()["mystery payee"])
        // A later import follows the rule.
        r.add("Monzo", Csv.parse("Date,Description,Amount\n20/11/2026,MYSTERY PAYEE,-9.00"), "statement")
        assertEquals(2, r.entries().count { it.category == "Hobbies" })
        r.removeRule("mystery payee")
        assertTrue(r.rules().isEmpty())
        // Filing a payee's payments files those and no others; new ones follow only when asked to.
        r.add("Monzo", Csv.parse("Date,Description,Amount\n21/11/2026,CORNER CAFFE,-3.00\n22/11/2026,CORNER CAFFE,-4.00\n23/11/2026,CORNER CAFFE,-5.00"), "statement")
        fun caffe() = r.entries().filter { it.description == "CORNER CAFFE" }.sortedBy { it.date }.map { it.category }
        val three = r.entries().filter { it.description == "CORNER CAFFE" }.sortedBy { it.date }.map { it.id }
        assertEquals(1, r.file(three.take(1), "Health"))
        assertEquals(listOf("Health", "Uncategorised", "Uncategorised"), caffe())
        assertTrue(r.rules().isEmpty())
        assertEquals(1, r.file(three.drop(1).take(1), "Eating out", "corner caffe"))
        assertEquals("the one filed by hand stays", listOf("Health", "Eating out", "Eating out"), caffe())
        r.file(three, "Gift cards", "corner caffe")
        assertEquals("only a gift card shop's rule covers what it sells", "Eating out", r.rules()["corner caffe"])
        r.removeRule("corner caffe")
        assertThrows(IllegalArgumentException::class.java) { r.setCategory(mystery.id, "x", false) }
        assertThrows(IllegalArgumentException::class.java) { r.setCategory("nope", "Hobbies", false) }
        r.setBudget("Groceries", 20000)
        assertEquals(20000L, r.budgets()["Groceries"])
        r.setBudget("Groceries", 0)
        assertNull(r.budgets()["Groceries"])
        assertThrows(IllegalArgumentException::class.java) { r.setBudget("Groceries", -1) }
        // The removal is sent to the laptop, so the laptop's copy goes too instead of coming back.
        val sent = r.syncPayload().getJSONArray("budgetList").getJSONObject(0)
        assertEquals("Groceries", sent.getString("category"))
        assertEquals(0L, sent.getLong("pence"))
        assertTrue(sent.getString("changed").isNotEmpty())
    }

    @Test fun budgetMonthsFromTheLaptop() {
        val r = open()
        val now = java.time.YearMonth.now()
        r.mergeFromLaptop(JSONObject().put("transactions", JSONArray()).put("budgetList", JSONArray()
            .put(JSONObject().put("category", "Groceries").put("pence", 30000).put("first", now.toString())
                .put("last", now.plusMonths(11).toString()).put("recurring", 1).put("changed", "2026-12-05T10:00:00Z"))
            .put(JSONObject().put("category", "Shopping").put("pence", 0).put("first", JSONObject.NULL)
                .put("last", JSONObject.NULL).put("recurring", 1).put("changed", "2026-12-05T10:00:00Z"))
            .put(JSONObject().put("category", "Eating out").put("pence", 5000).put("first", now.minusMonths(12).toString())
                .put("last", now.minusMonths(1).toString()).put("recurring", 1).put("changed", "2026-12-05T10:00:00Z"))))
        assertEquals(mapOf("Groceries" to 30000L), r.budgets())
        assertEquals(now.plusMonths(11), r.budgetList().first { it.category == "Groceries" }.last)
        // Changing the amount here keeps the personal agent's twelve months.
        r.setBudget("Groceries", 25000)
        assertEquals(now.plusMonths(11), r.budgetList().first { it.category == "Groceries" }.last)
        assertEquals(25000L, r.budgets()["Groceries"])
    }

    @Test fun typedPaymentsAndDeleting() {
        val r = open()
        r.add("Monzo", Csv.parse(statement), "statement")
        val id = r.addManual(LocalDate.of(2026, 11, 15), "Cash", "Market stall card 4929123456789012", -550, "Groceries", "apples")
        val typed = r.entries().first { it.id == id }
        assertEquals(-550L, typed.pence)
        assertFalse("card numbers are never stored", typed.description.contains("4929"))
        r.deleteManual(id)
        assertNull(r.entries().firstOrNull { it.id == id })
        assertEquals("the laptop is told it was deleted", listOf(id), r.syncPayload().getJSONArray("deleted").let { a -> (0 until a.length()).map { a.getString(it) } })
        val fromStatement = r.entries().first().id
        r.deleteManual(fromStatement)
        assertNotNull("statement payments cannot be deleted", r.entries().firstOrNull { it.id == fromStatement })
        assertEquals("and are not reported as deleted", 1, r.syncPayload().getJSONArray("deleted").length())
    }

    @Test fun billSubcategories() {
        val r = open()
        assertEquals("Bills", r.parents()["Electricity"])
        assertTrue("subcategories can be picked", "Wifi & broadband" in r.categories())
        assertEquals("Gym membership", r.addCategory(" Gym  membership ", "Bills"))
        assertEquals("Bills", r.parents()["Gym membership"])
        assertEquals("an existing name is reused", "Gym membership", r.addCategory("gym membership", null))
        val nested = runCatching { r.addCategory("Hot water", "Electricity") }.exceptionOrNull()?.message
        assertEquals("Only one level of subcategories is allowed.", nested)
        assertEquals("Bills", r.syncPayload().getJSONObject("categoryParents").getString("Gym membership"))
        // The laptop's grouping is the answer: here it moved Water out of Bills.
        r.mergeFromLaptop(JSONObject().put("transactions", JSONArray()).put("categoryParents",
            JSONObject().put("Electricity", "Bills").put("Gym membership", "Bills").put("Groceries", "Food")))
        assertNull(r.parents()["Water"])
        assertEquals("Food", r.parents()["Groceries"])
        assertEquals("Bills", r.parents()["Gym membership"])
    }

    @Test fun itemsCorrectedByHand() {
        val r = open()
        r.add("Monzo", Csv.parse(statement), "statement")
        val id = r.entries().first().id
        r.setItems(id, listOf(BillItem("Eggs", 1, 0)))
        assertEquals("items read from a bill are not marked as corrected", 0, r.syncPayload().getJSONArray("itemsEdited").length())
        r.editItems(id, listOf(BillItem("Eggs", 1, 250)))
        assertEquals(250L, r.itemsOf(id).single().pence)
        assertEquals("the laptop is told to take this list", id, r.syncPayload().getJSONArray("itemsEdited").getString(0))
        r.mergeFromLaptop(JSONObject().put("transactions", JSONArray()).put("items", JSONArray().put(JSONObject()
            .put("transaction_id", id).put("name", "Eggs").put("quantity", 1).put("pence", 250).put("saved", 0))))
        assertEquals("sent once", 0, r.syncPayload().getJSONArray("itemsEdited").length())
        assertEquals(250L, r.itemsOf(id).single().pence)
    }

    @Test fun mergingTheLaptopsReply() {
        val r = open()
        r.add("Monzo", Csv.parse(statement), "statement")
        val tesco = r.entries().first { it.description.startsWith("TESCO") }
        val typed = r.addManual(LocalDate.of(2026, 11, 2), "Cash", "Bakery", -300, "Groceries", "")
        r.deleteManual(typed)
        val reply = JSONObject()
            .put("transactions", JSONArray()
                .put(JSONObject().put("id", tesco.id).put("date", "2026-11-01").put("account", "Monzo")
                    .put("description", "TESCO STORES 1234").put("pence", -4520).put("category", "Household").put("manual", true))
                .put(JSONObject().put("id", "aaaaaaaaaaaaaaaaaaaaaaaa").put("date", "2026-10-30").put("account", "HSBC debit")
                    .put("description", "NETFLIX.COM").put("pence", -1099).put("category", "Subscriptions").put("manual", false))
                .put(JSONObject().put("id", typed).put("date", "2026-11-02").put("account", "Cash")
                    .put("description", "Bakery").put("pence", -300).put("category", "Groceries").put("manual", true))
                .put(JSONObject().put("id", "not-an-id").put("date", "2026-11-02").put("account", "Cash")
                    .put("description", "Junk").put("pence", -1).put("category", "Groceries").put("manual", true)))
            .put("rules", JSONArray().put(JSONObject().put("keyword", "netflix").put("category", "Fun")))
            .put("budgets", JSONArray().put(JSONObject().put("category", "Groceries").put("pence", 15000)))
            .put("items", JSONArray().put(JSONObject().put("transaction_id", tesco.id).put("name", "Milk").put("quantity", 2).put("pence", 250)))
        val s = r.mergeFromLaptop(reply)
        assertEquals("only the new laptop payment is added", 1, s.added)
        assertEquals("the laptop's hand-set category wins", "Household", r.entries().first { it.id == tesco.id }.category)
        assertEquals("the laptop's rule applies", "Fun", r.entries().first { it.description == "NETFLIX.COM" }.category)
        assertNull("a payment deleted here stays deleted", r.entries().firstOrNull { it.id == typed })
        assertNull("bad ids are ignored", r.entries().firstOrNull { it.description == "Junk" })
        assertEquals(15000L, r.budgets()["Groceries"])
        assertEquals(listOf(BillItem("Milk", 2, 250)), r.itemsOf(tesco.id))
        assertEquals("merging twice changes nothing", 0, r.mergeFromLaptop(reply).added)
        assertNotNull(r.setting("laptop.lastSync"))
    }

    @Test fun ordersKeepTheirDateAndMayBePaidTogether() {
        val r = open()
        fun csv(rows: String) = r.add("Monzo", Csv.parse("Date,Description,Amount\n" + rows), "statement")
        fun bill(date: String, pence: Long) = BillDraft("Amazon", date, pence, "", listOf(BillItem("Thing $pence", 1, pence)))
        fun waiting() = r.entries().filter { it.account == Repository.AWAITING }.map { it.pence }.sorted()
        csv("02/08/2026,AMAZON* AB1,-41.00")
        assertTrue(r.saveBill(bill("2026-07-31", 4100)).note.endsWith("marked as ordered on 2026-07-31."))
        assertEquals(listOf(LocalDate.of(2026, 7, 31)), r.entries().single().ordered)
        r.saveBill(bill("2026-08-09", 4200)); r.saveBill(bill("2026-08-10", 3500))
        assertEquals(listOf(-4200L, -3500L), waiting())
        val held = r.entries().filter { it.account == Repository.AWAITING }.map { it.id }.toSet()
        csv("11/08/2026,AMAZON* CD2,-77.00")
        assertEquals("one payment for both", emptyList<Long>(), waiting())
        val paid = r.entries().single { it.pence == -7700L }
        assertEquals(listOf(LocalDate.of(2026, 8, 9), LocalDate.of(2026, 8, 10)), paid.ordered)
        assertEquals(7700L, r.itemsOf(paid.id).sumOf { it.pence })
        assertEquals("not counted again", "already", r.saveBill(bill("2026-08-09", 4200)).status)
        val sent = r.syncPayload()
        assertEquals(2, sent.getJSONArray("orders").length())
        assertEquals("the laptop drops its copies", held, sent.getJSONArray("deleted").let { d -> (0 until d.length()).map { d.getString(it) }.toSet() })
        // The payment is there already when the second bill is read.
        csv("14/08/2026,AMZN MKTP,-14.00")
        r.saveBill(bill("2026-08-13", 900))
        assertTrue(r.saveBill(bill("2026-08-13", 500)).note.startsWith("Matched, with your other Amazon bills, to the Monzo payment on 2026-08-14"))
        assertEquals(emptyList<Long>(), waiting())
        // The laptop's newer note wins.
        r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("orders", org.json.JSONArray()
            .put(org.json.JSONObject().put("transaction_id", paid.id).put("dates", "2026-08-08").put("bills", 1).put("changed", "2099-01-01T00:00:00Z"))
            .put(org.json.JSONObject().put("transaction_id", paid.id).put("dates", "soon").put("bills", 1).put("changed", "2099-02-01T00:00:00Z"))))
        assertEquals(listOf(LocalDate.of(2026, 8, 8)), r.entries().single { it.id == paid.id }.ordered)
    }

    @Test fun removedRulesStayRemoved() {
        val r = open()
        r.add("Monzo", Csv.parse("Date,Description,Amount\n2026-03-05,CORNER CAFFE,-3.00"), "statement")
        r.setCategory(r.entries().single().id, "Eating out", similar = true)
        val keyword = r.rules().keys.single()
        fun sent() = r.syncPayload().getJSONArray("ruleChanges").toString()
        assertEquals("""[{"keyword":"$keyword","removed":false}]""", sent())
        fun reply(gone: String?) = org.json.JSONObject().put("transactions", org.json.JSONArray()).put("rules", org.json.JSONArray())
            .also { if (gone != null) it.put("rulesRemoved", org.json.JSONArray(if (gone.isEmpty()) emptyList<String>() else listOf(gone))) }
        r.mergeFromLaptop(reply(null))
        assertEquals("a laptop that has not been updated: tell it again", 1, r.syncPayload().getJSONArray("ruleChanges").length())
        r.mergeFromLaptop(reply(""))
        assertEquals("told", "[]", sent())
        assertEquals(setOf(keyword), r.rules().keys)
        r.mergeFromLaptop(reply(keyword))
        assertTrue("removed on the laptop", r.rules().isEmpty())
        r.removeRule(keyword)
        assertEquals("""[{"keyword":"$keyword","removed":true}]""", sent())
    }

    @Test fun oldCardsAreMarkedAsUsedUp() {
        val r = open()
        fun card(n: Int, closed: String = "") = org.json.JSONObject().put("id", "$n".repeat(24)).put("date", "2026-0$n-05").put("description", "VOUCHERSTORE")
            .put("paid", 8000L).put("face", 10000L).put("label", "").put("assumed", false).put("closed", closed).put("uses", org.json.JSONArray())
        r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("giftCards", org.json.JSONArray().put(card(3, "2026-03-31")).put(card(2)).put(card(1))))
        assertEquals("closed on the laptop", listOf(0L, 10000L, 10000L), r.giftCards().map { it.left })
        val ids = r.giftCards().map { it.id }
        r.setCardsUsed(ids.drop(1), LocalDate.parse("2026-02-28"))
        r.setCardsUsed(ids.take(2), null)
        assertEquals(listOf(10000L, 10000L, 0L), r.giftCards().map { it.left })
        assertEquals("one change for each card is sent", listOf("", "", "2026-02-28"), r.giftActions().filter { it.kind == "used" }.sortedByDescending { it.card }.map { it.label })
        assertEquals("nothing is spent", 0, r.entries().size)
    }

    /** Money that went out and came back, matched by itself or by hand, and agreed with the laptop. */
    @Test fun aRefundIsLeftOutOfTheTotals() {
        val repo = open()
        repo.add("Made up credit card", Csv.parse("Date,Description,Amount\n05/10/2026,STREAMCO.COM IRL,-90.00\n10/11/2026,STREAMCO.COM IRL,90.00\n12/11/2026,SOMEWHERE,-20.00\n14/11/2026,SOMEONE ELSE,20.00\n"), "statement")
        fun of(what: String, pence: Long) = repo.marked().first { it.description == what && it.pence == pence }
        assertEquals(0L, of("STREAMCO.COM IRL", -9000).counted)
        assertEquals("not guessed from the amount alone", -2000L, of("SOMEWHERE", -2000).counted)
        val paid = of("SOMEWHERE", -2000).id; val back = of("SOMEONE ELSE", 2000).id
        assertEquals(listOf(back), repo.refundOptions(paid).map { it.id })
        repo.setRefund(back, paid)
        repo.setRefund(of("STREAMCO.COM IRL", 9000).id, null)
        assertEquals(listOf(0L, -9000L), listOf(of("SOMEWHERE", -2000).counted, of("STREAMCO.COM IRL", -9000).counted))
        assertEquals("Choose a payment you made.", runCatching { repo.setRefund(back, back) }.exceptionOrNull()?.message)
        val sent = repo.syncPayload().getJSONArray("refunds")
        assertEquals(2, sent.length())
        // The laptop's newer choice wins, though it knows the payment by another id; an older one does not.
        fun said(id: String, known: String, to: String, at: String) = org.json.JSONObject().put("refund", id).put("refundIs", known).put("payment", to).put("paymentIs", "").put("changed", at)
        repo.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("refunds", org.json.JSONArray()
            .put(said("0".repeat(24), "2026-11-14|2000", "", "2099-01-01T00:00:00.000Z"))
            .put(said(of("STREAMCO.COM IRL", 9000).id, "", of("STREAMCO.COM IRL", -9000).id, "2001-01-01T00:00:00.000Z"))))
        assertEquals(listOf(-2000L, -9000L), listOf(of("SOMEWHERE", -2000).counted, of("STREAMCO.COM IRL", -9000).counted))
    }

    @Test fun aFriendPaysYouBackForACard() {
        val r = open()
        r.add("Monzo", Csv.parse("Date,Description,Amount\n10/02/2026,MADEUP FRIEND,175.00"), "statement")
        val friend = r.entries().single().id
        fun card(n: Int, back: org.json.JSONObject? = null) = org.json.JSONObject().put("id", "$n".repeat(24)).put("date", "2026-0$n-05").put("description", "VOUCHERSTORE")
            .put("paid", 8000L).put("face", 10000L).put("label", "").put("assumed", false).put("closed", "").put("back", back ?: org.json.JSONObject.NULL).put("uses", org.json.JSONArray())
        fun sync(vararg cards: org.json.JSONObject, done: Int = 0, not: List<String> = emptyList()) = r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray())
            .put("giftCards", org.json.JSONArray(cards.toList())).put("giftActionsDone", done).put("giftNotBack", org.json.JSONArray(not)))
        sync(card(3), card(2), card(1))
        val (third, second, first) = r.giftCards().map { it.id }
        fun refused(ids: List<String>) = runCatching { r.setCardsBack(ids, friend) }.exceptionOrNull()?.message
        assertEquals("That was received before the card was bought.", refused(listOf(third)))
        r.setCardsBack(listOf(first), friend)
        r.setCardsBack(listOf(first, second), friend)
        assertEquals(listOf(10000L, 0L, 0L), r.giftCards().map { it.left })
        assertEquals("one change for each card, with its day and amount", listOf("2026-02-10|17500", "2026-02-10|17500"), r.giftActions().map { it.label })
        assertEquals(1500L, GiftBack.received(r.entries(), r.giftCards()).single().free)
        r.setCardsBack(listOf(second), null)
        assertEquals(listOf(10000L, 10000L, 0L), r.giftCards().map { it.left })
        // The laptop took both, and knows the payment by another id.
        sync(card(2), card(1, org.json.JSONObject().put("id", "f".repeat(24)).put("date", "2026-02-10").put("description", "MADEUP FRIEND").put("pence", 17500L)), done = 2, not = listOf("x"))
        assertEquals(0, r.giftActions().size)
        assertEquals(9500L, GiftBack.received(r.entries(), r.giftCards()).single().free)
        r.notCardBack(friend)
        assertEquals(setOf("x", friend), r.notCardBacks())
        assertEquals("no payment is changed", listOf(17500L), r.entries().map { it.pence })
    }

    @Test fun giftCardPartIsJoinedThoughItemsAreMisread() {
        val r = open()
        r.add("Monzo", Csv.parse("Date,Description,Amount\n21/11/2026,GADGETSHOP ONLINE,-4.50"), "statement")
        val bill = BillDraft("Gadgetshop", "2026-11-20", 30450, "", listOf(BillItem("Monitor", 1, 450)), 30000)
        assertEquals("saved", r.saveBill(bill).status)
        val main = r.entries().single { it.account == "Monzo" }
        val part = r.giftParts().getValue(main.id)
        assertEquals(30000L, part.value)
        assertEquals("already", r.saveBill(bill).status)
        assertEquals("not added twice", 2, r.entries().size)
        assertEquals(part.id, r.syncPayload().getJSONArray("orders").getJSONObject(0).getString("part"))
        // The laptop took it off three cards.
        fun card(n: Int) = org.json.JSONObject().put("id", "$n".repeat(24)).put("date", "2026-11-0$n").put("description", "FRIEND").put("paid", 8000L)
            .put("face", 10000L).put("label", "one4all").put("assumed", false).put("uses", org.json.JSONArray().put(org.json.JSONObject().put("id", part.id)
                .put("date", "2026-11-20").put("shop", "Gadgetshop").put("value", 10000L).put("cost", 8000L).put("unlink", true)))
        r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray().put(org.json.JSONObject().put("id", part.id).put("date", "2026-11-20")
            .put("account", Repository.GIFT_ACCOUNT).put("description", "Gadgetshop").put("pence", -30000L).put("category", "Shopping").put("manual", false)))
            .put("giftCards", org.json.JSONArray().put(card(1)).put(card(2)).put(card(3))))
        assertEquals("worth the three cards, at what they cost", part.copy(value = 30000, cost = 24000), r.giftParts()[main.id])
        val row = GiftCards.join(r.entries(), r.giftParts()).single { it.account == "Monzo" }
        assertEquals("the row is the whole bill; the bank took its part", -30450L to -450L, row.pence to row.paid)
        r.saveBill(bill)
        assertEquals("nor after the sync", 2, r.entries().size)
        r.unlinkGiftPayment(part.id)
        assertEquals("unlinked from all three", -30000L, r.entries().single { it.id == part.id }.pence)
    }

    /** The year was read wrongly, and the "Visa" that paid the rest was a gift card as well. */
    @Test fun correctedBill() {
        val r = open()
        r.add("Monzo", Csv.parse("Date,Description,Amount\n02/11/2026,TESCO STORES,-5.00\n03/11/2026,GADGETSHOP,-7.00"), "statement")
        fun bill(date: String) = BillDraft("Gadgetshop", date, 30000, "", listOf(BillItem("Monitor", 1, 30000)), 25000)
        r.saveBill(bill("2026-11-20"))
        val main = r.entries().single { it.account == Repository.AWAITING }
        val part = r.giftParts().getValue(main.id)
        r.setDate(main.id, LocalDate.of(2025, 11, 20))
        fun both() = r.entries().filter { it.id == main.id || it.id == part.id }
        assertEquals("both parts are moved", setOf("2025-11-20"), both().map { it.date.toString() }.toSet())
        r.paidByGiftCard(main.id)
        fun row() = GiftCards.join(r.entries(), r.giftParts()).single { it.description == "Gadgetshop" }
        assertEquals("one payment, all by gift card", "Gift card -30000 25000", "${row().paidWith} ${row().pence} ${row().gift?.value}")
        assertEquals(30000L, GiftCards.unlinked(r.giftCards(), r.entries()).sumOf { -it.pence })
        val count = r.entries().size
        r.saveBill(bill("2025-11-20")); r.saveBill(bill("2026-11-20"))
        assertEquals("read again, with either date: still once", count, r.entries().size)
        // The laptop is told both, and an old date from it does not win.
        val sent = r.syncPayload()
        assertEquals(2, sent.getJSONArray("dates").length())
        assertEquals("Gift card", sent.getJSONArray("giftActions").getJSONObject(0).getString("label"))
        fun date(day: String, changed: String) = org.json.JSONObject().put("transactions", org.json.JSONArray()).put("dates", org.json.JSONArray()
            .put(org.json.JSONObject().put("transaction_id", main.id).put("date", day).put("changed", changed)))
        r.mergeFromLaptop(date("2024-01-01", "2026-01-01T00:00:00Z"))
        assertEquals("2025-11-20", row().date.toString())
        r.mergeFromLaptop(date("2025-11-19", "2099-01-01T00:00:00Z"))
        assertEquals("2025-11-19", row().date.toString())
        r.notByGiftCard(main.id, cash = false)
        assertEquals(Repository.AWAITING, r.entries().single { it.id == main.id }.account)
        // Said on the laptop instead.
        r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("giftMoved", org.json.JSONObject().put(main.id, "Gift card")))
        assertEquals("Gift card", row().paidWith)
        // The bank's own payment keeps its date and account.
        val tesco = r.entries().single { it.description.startsWith("TESCO") }
        assertThrows(IllegalArgumentException::class.java) { r.setDate(tesco.id, LocalDate.of(2026, 11, 1)) }
        assertThrows(IllegalArgumentException::class.java) { r.paidByGiftCard(tesco.id) }
        r.setItems(tesco.id, listOf(BillItem("Milk", 1, 500)))
        r.setDate(tesco.id, LocalDate.of(2026, 11, 1))
        assertEquals("2026-11-02 [2026-11-01]", r.entries().single { it.id == tesco.id }.let { "${it.date} ${it.ordered}" })
        // Moved to the days of the bank's payment, a waiting bill finds it.
        r.saveBill(BillDraft("Gadgetshop", "2026-08-03", 700, "card", listOf(BillItem("Cable", 1, 700))))
        r.setDate(r.entries().single { it.account == Repository.AWAITING }.id, LocalDate.of(2026, 11, 3))
        assertEquals(0, r.entries().count { it.account == Repository.AWAITING })
    }

    /** A shop read wrongly is corrected, here or on the laptop, and a bill with none is added once you type it. */
    @Test fun correctedShop() {
        val r = open()
        r.add("Monzo", Csv.parse("Date,Description,Amount\n15/11/2026,LAMP AND CANDLE EXAMPLETOWN,-7.00\n02/11/2026,TESCO STORES,-5.00"), "statement")
        fun bill(shop: String, date: String) = BillDraft(shop, date, 700, "card", listOf(BillItem("Tea Light", 1, 700)))
        fun waiting() = r.entries().filter { it.account == Repository.AWAITING }
        r.saveBill(bill("Acme", "2026-10-14"))
        val id = waiting().single().id
        assertEquals("Shop changed to Salt & Pepper.", r.setShop(id, "  Salt &  Pepper "))
        assertEquals("Salt & Pepper", waiting().single().description)
        r.saveBill(bill("Acme", "2026-10-14")); r.saveBill(bill("Salt & Pepper", "2026-10-14"))
        assertEquals("read again, by either name: still once", 1, waiting().size)
        assertEquals("Salt & Pepper", r.syncPayload().getJSONArray("shops").getJSONObject(0).getString("shop"))
        fun shop(name: String, changed: String) = org.json.JSONObject().put("transactions", org.json.JSONArray()).put("shops", org.json.JSONArray()
            .put(org.json.JSONObject().put("transaction_id", id).put("shop", name).put("changed", changed)))
        r.mergeFromLaptop(shop("Old", "2020-01-01T00:00:00Z"))
        assertEquals("Salt & Pepper", waiting().single().description)
        r.mergeFromLaptop(shop("Newer", "2099-01-01T00:00:00Z"))
        assertEquals("Newer", waiting().single().description)
        assertThrows(IllegalArgumentException::class.java) { r.setShop(r.entries().single { it.description.startsWith("TESCO") }.id, "Lidl") }
        assertThrows(IllegalArgumentException::class.java) { r.setShop(id, " ") }
        // Given the right name, a waiting bill finds the bank's payment.
        r.saveBill(bill("Acme", "2026-11-14"))
        r.setShop(waiting().single { it.description == "Acme" }.id, "Lamp & Candle Co")
        assertEquals(1, waiting().size)
        assertEquals("Tea Light", r.itemsOf(r.entries().single { it.description.startsWith("LAMP") }.id).single().name)
        // No shop read: it is kept to be checked, then added with the one you type. So is one whose prices are too faint.
        for (b in listOf(bill("", "2026-09-14"), BillDraft("Faint", "2026-09-15", 0, "card", emptyList()))) {
            val held = r.saveBill(b)
            assertEquals("review", held.status)
            assertEquals(held.waiting, r.pendingBills().single().id)
            assertThrows(IllegalArgumentException::class.java) { r.addChecked(held.waiting, b.copy(shop = "")) }
            assertEquals("saved", r.addChecked(held.waiting, b.copy(shop = b.shop.ifEmpty { "Corner Shop" }, total = 700)).status)
            assertEquals(0, r.pendingBills().size)
        }
        assertEquals(setOf("Corner Shop", "Faint", "Newer"), waiting().map { it.description }.toSet())
    }

    @Test fun unreadGiftCardLineIsWorkedOut() {
        val r = open()
        val bill = BillDraft("Gadgetshop", "2026-11-20", 13450, "", listOf(BillItem("Monitor", 1, 13450)))
        r.saveBill(bill)
        r.add("Monzo", Csv.parse("Date,Description,Amount\n21/11/2026,GADGETSHOP ONLINE,-4.50"), "statement")
        r.retryBills()
        assertEquals("the full amount may still come", 1, r.entries().count { it.account == Repository.AWAITING })
        r.add("Monzo", Csv.parse("Date,Description,Amount\n28/11/2026,TESCO,-5.00"), "statement")
        r.retryBills()
        assertEquals(0, r.entries().count { it.account == Repository.AWAITING })
        val row = GiftCards.join(r.entries(), r.giftParts()).single { it.description.contains("GADGET") }
        assertEquals(-13450L to 13000L, row.pence to row.gift?.value)
        assertEquals("already", r.saveBill(bill).status)
        assertEquals("nothing added", 3, r.entries().size)
    }

    @Test fun billsFindTheirPayment() {
        val r = open()
        r.add("Monzo", Csv.parse("Date,Description,Amount\n01/11/2026,TESCO STORES 1234,-4.50"), "statement")
        val bill = BillDraft("Tesco", "2026-11-01", 450, "card", listOf(BillItem("Bread", 1, 150), BillItem("Cheese", 1, 300)))
        assertEquals("saved", r.saveBill(bill).status)
        assertEquals(2, r.itemsOf(r.entries().first().id).size)
        assertEquals("already", r.saveBill(bill).status)
        val lidl = BillDraft("Lidl", "2026-11-05", 999, "card", listOf(BillItem("Fruit", 1, 999)))
        // No statement yet: the bill is a payment now, so its spending shows, and nothing waits to check.
        val waiting = r.saveBill(lidl)
        assertEquals("saved", waiting.status)
        assertTrue(waiting.note.contains(Repository.AWAITING))
        assertEquals(0, r.pendingBills().size)
        val held = r.entries().single { it.account == Repository.AWAITING }
        assertEquals(-999L, held.pence)
        assertEquals("Groceries", held.category)
        assertEquals(listOf(BillItem("Fruit", 1, 999)), r.itemsOf(held.id))
        assertEquals("the same bill again is not counted twice", "already", r.saveBill(lidl).status)
        assertEquals(1, r.entries().count { it.account == Repository.AWAITING })
        r.add("Monzo", Csv.parse("Date,Description,Amount\n06/11/2026,LIDL GB LONDON,-9.99"), "statement")
        assertNull("swapped for the bank's payment when the statement arrives", r.entries().firstOrNull { it.account == Repository.AWAITING })
        val bank = r.entries().single { it.description.startsWith("LIDL") }
        assertEquals("the bill's items move across", listOf(BillItem("Fruit", 1, 999)), r.itemsOf(bank.id))
        assertEquals("the laptop is told to drop its copy", held.id,
            r.syncPayload().getJSONArray("deleted").getString(0))
        // Paid in cash: final straight away.
        assertEquals("saved", r.saveBill(BillDraft("Market", "2026-11-07", 300, "cash", listOf(BillItem("Apples", 1, 300)))).status)
        assertEquals("Cash", r.entries().single { it.description == "Market" }.account)
        // Paid by gift card: a "Gift card" payment at full value, not a bill left to check.
        val gift = r.saveBill(BillDraft("Morrisons", "2026-11-08", 600, "gift", listOf(BillItem("Milk", 1, 600))))
        assertEquals("saved", gift.status)
        assertTrue(gift.note.contains(Repository.GIFT_ACCOUNT))
        val paid = r.entries().single { it.description == "Morrisons" }
        assertEquals(Repository.GIFT_ACCOUNT, paid.account)
        assertEquals(-600L, paid.pence)
        assertEquals(0, r.pendingBills().size)
        // An older laptop sent what it cost; the full value replaces that at the next sync.
        val reply = org.json.JSONObject().put("transactions", org.json.JSONArray().put(org.json.JSONObject()
            .put("id", paid.id).put("date", paid.date.toString()).put("account", Repository.GIFT_ACCOUNT)
            .put("description", "Morrisons").put("pence", -480L).put("category", paid.category).put("manual", false)))
        r.mergeFromLaptop(reply)
        assertEquals(-480L, r.entries().single { it.id == paid.id }.pence)
        reply.getJSONArray("transactions").getJSONObject(0).put("pence", -600L)
        r.mergeFromLaptop(reply)
        assertEquals(-600L, r.entries().single { it.id == paid.id }.pence)
        // Cards come from the laptop; a name and a link set here wait for the next sync.
        val second = r.saveBill(BillDraft("Iceland", "2026-11-09", 300, "gift", listOf(BillItem("Peas", 1, 300))))
        assertEquals("saved", second.status)
        val iceland = r.entries().single { it.description == "Iceland" }
        val cards = org.json.JSONArray().put(org.json.JSONObject().put("id", "c".repeat(24)).put("date", "2026-11-01")
            .put("description", "VOUCHERSTORE").put("paid", 800L).put("face", 1000L).put("label", "").put("assumed", true)
            .put("uses", org.json.JSONArray().put(org.json.JSONObject().put("id", paid.id).put("date", "2026-11-08")
                .put("shop", "Morrisons").put("value", 600L).put("cost", 480L).put("unlink", true))))
        r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("giftCards", cards))
        assertEquals(400L, r.giftCards().single().left)
        assertEquals(listOf(iceland.id), GiftCards.unlinked(r.giftCards(), r.entries()).map { it.id })
        r.renameGiftCard("c".repeat(24), "Iceland card")
        r.linkGiftPayment(iceland.id, "c".repeat(24))
        assertEquals("Iceland card", r.giftCards().single().name)
        assertEquals(100L, r.giftCards().single().left)
        assertEquals(2, r.syncPayload().getJSONArray("giftActions").length())
        r.setGiftValue("c".repeat(24), 5000)
        assertEquals("worth more than was paid", 4100L, r.giftCards().single().left)
        assertEquals(5000L, r.giftValue("c".repeat(24)))
        assertTrue("not less than was spent", runCatching { r.setGiftValue("c".repeat(24), 100) }.isFailure)
        // The laptop made both: the queue empties and its cards are taken.
        r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("giftCards", cards).put("giftActionsDone", 3))
        assertEquals(0, r.giftActions().size)
        // Part gift card, part bank card: kept as two amounts, listed as one payment, and only the bank's part waits for the statement.
        val split = BillDraft("Asda", "2026-11-10", 1000, "card", listOf(BillItem("Eggs", 1, 400), BillItem("Rice", 1, 600)), 400)
        assertEquals("saved", r.saveBill(split).status)
        val parts = { r.entries().filter { it.description.contains("asda", true) }.associate { it.account to it.pence } }
        assertEquals(mapOf(Repository.AWAITING to -600L, Repository.GIFT_ACCOUNT to -400L), parts())
        assertEquals("already", r.saveBill(split).status)
        r.add("Monzo", Csv.parse("Date,Description,Amount\n11/11/2026,ASDA STORES,-6.00"), "statement")
        assertEquals("the bank's payment takes the card part only", mapOf("Monzo" to -600L, Repository.GIFT_ACCOUNT to -400L), parts())
        val bankPart = r.entries().single { it.account == "Monzo" && it.pence == -600L }
        assertEquals(2, r.itemsOf(bankPart.id).size)
        val onScreen = GiftCards.join(r.entries(), r.giftParts())
        assertEquals("one payment, at the full value of the bill", listOf(-1000L to "Monzo + £4.00 by gift card"),
            onScreen.filter { it.description.contains("asda", true) }.map { it.pence to it.paidWith })
        r.setCategory(bankPart.id, "Shopping", false)
        assertEquals("its category is for both parts", setOf("Shopping"), r.entries().filter { it.description.contains("asda", true) }.map { it.category }.toSet())
        // No date read: it waits to be checked, still knowing its gift card part, until you choose the payment.
        r.add("Monzo", Csv.parse("Date,Description,Amount\n13/11/2026,BOOTS,-7.00"), "statement")
        assertEquals("review", r.saveBill(BillDraft("Boots", "", 1250, "card", listOf(BillItem("Soap", 1, 1250)), 550)).status)
        val held2 = r.pendingBills().single()
        assertEquals(550L, held2.draft.gift)
        r.attachBill(held2.id, r.entries().single { it.description == "BOOTS" }.id, held2.draft.items)
        assertEquals(-550L, r.entries().single { it.description == "Boots" && it.account == Repository.GIFT_ACCOUNT }.pence)
        assertEquals(0, r.pendingBills().size)
        val nothing = r.saveBill(BillDraft("", "", 0, "", emptyList()))
        assertEquals("an unreadable photo is not kept", "error", nothing.status)
        assertEquals(0, r.pendingBills().size)
    }

    /** One gift card bought from a friend must not turn the friend's tickets and dinners into gift cards. */
    @Test fun aGiftCardFromAFriendIsOnePayment() {
        val r = open()
        r.add("Monzo", Csv.parse("Date,Description,Amount\n01/11/2026,ALEX EXAMPLE card,-40.00\n02/11/2026,ALEX EXAMPLE train,-25.00\n" +
            "03/11/2026,ALEX EXAMPLE dinner,-15.00\n04/11/2026,VOUCHERSTORE,-8.00"), "statement")
        fun of(word: String) = r.entries().single { it.description.contains(word) }
        // Even with "move similar payments" on, which is how it used to spread.
        assertEquals("", r.setCategory(of("card").id, "Gift cards", similar = true).keyword)
        assertEquals("Gift cards", of("card").category)
        assertEquals("Uncategorised", of("train").category)
        assertEquals("a gift card shop is still filed by itself", "Gift cards", of("VOUCHERSTORE").category)
        // Listed with the gift cards, with its date and before any sync; not among the payments.
        assertEquals(setOf("ALEX EXAMPLE train", "ALEX EXAMPLE dinner"), GiftCards.join(r.entries(), r.giftParts()).map { it.description }.toSet())
        assertEquals("worth their price until said", listOf("2026-11-04" to 800L, "2026-11-01" to 4000L), r.giftCards().map { it.date.toString() to it.face })
        // Moving the rest somewhere else leaves the marked one alone.
        r.setCategory(of("train").id, "Transport", similar = true)
        assertEquals(listOf("Gift cards", "Transport", "Transport"), listOf("card", "train", "dinner").map { of(it).category })
        // A rule saved by an earlier version, here or on the laptop, is dropped and its payments go back.
        r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("rules", org.json.JSONArray()
            .put(org.json.JSONObject().put("keyword", "alex example dinner").put("category", "Gift cards"))))
        assertEquals("Transport", of("dinner").category)
        assertTrue(r.rules().values.none { it == "Gift cards" })
        // The switch, both ways, for one payment; each is sent to the laptop as a change of its own.
        val sent = r.giftActions().size
        assertEquals("Gift cards", r.markGift(of("dinner").id, true))
        assertEquals("Transport", r.markGift(of("dinner").id, false))
        assertEquals("Uncategorised", r.markGift(of("VOUCHERSTORE").id, false))
        assertEquals("Uncategorised", of("VOUCHERSTORE").category)
        assertEquals("Gift cards", of("card").category)
        assertEquals(listOf("Gift cards", "Transport", "Uncategorised"), r.giftActions().drop(sent).map { it.label })
        // A card with purchases on it cannot be switched off under them.
        val used = org.json.JSONArray().put(org.json.JSONObject().put("id", of("card").id).put("date", "2026-11-01").put("description", "ALEX EXAMPLE card")
            .put("paid", 4000L).put("face", 5000L).put("label", "").put("assumed", true).put("uses", org.json.JSONArray().put(org.json.JSONObject()
                .put("id", "d".repeat(24)).put("date", "2026-11-05").put("shop", "Argos").put("value", 1000L).put("cost", 800L).put("unlink", false))))
        r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("giftCards", used).put("giftActionsDone", r.giftActions().size))
        assertTrue(runCatching { r.markGift(of("card").id, false) }.exceptionOrNull() is IllegalArgumentException)
        assertEquals("Gift cards", of("card").category)

        // A bill misread as paid by gift card: cash is final; a bank card takes the bank's payment, here already.
        r.saveBill(BillDraft("Iceland", "2026-11-09", 300, "gift", listOf(BillItem("Peas", 1, 300))))
        r.add("Monzo", Csv.parse("Date,Description,Amount\n09/11/2026,ICELAND FOODS,-3.00"), "statement")
        r.saveBill(BillDraft("Tesco", "2026-11-10", 700, "gift", listOf(BillItem("Rice", 1, 700))))
        r.saveBill(BillDraft("Lidl", "2026-11-11", 900, "gift", listOf(BillItem("Tea", 1, 900))))
        r.notByGiftCard(r.entries().single { it.description == "Iceland" }.id, cash = false)
        assertEquals("counted once", listOf(-300L), r.entries().filter { it.description.contains("iceland", true) }.map { it.pence })
        r.notByGiftCard(r.entries().single { it.description == "Tesco" }.id, cash = true)
        assertEquals("Cash", r.entries().single { it.description == "Tesco" }.account)
        // Said on the laptop instead: the phone's copy follows.
        val lidl = r.entries().single { it.description == "Lidl" }
        r.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray())
            .put("giftMoved", org.json.JSONObject().put(lidl.id, Repository.AWAITING)))
        assertEquals(Repository.AWAITING, r.entries().single { it.id == lidl.id }.account)
    }

    // ------------------------------------------------------------ the PIN lock

    @Test fun pinLock() {
        assertFalse(vault.isSetUp)
        val key = vault.create("123456".toCharArray())
        assertTrue(vault.isSetUp)
        assertTrue("a key kind was chosen", vault.keyKind.isNotEmpty())
        val ok = vault.unlock("123456".toCharArray())
        assertTrue(ok is Vault.PinResult.Unlocked)
        assertArrayEquals("the same database key comes back", key, (ok as Vault.PinResult.Unlocked).key)
        val wrong = vault.unlock("000000".toCharArray())
        assertTrue(wrong is Vault.PinResult.Wrong)
        vault.changePin(key, "654321".toCharArray())
        assertTrue("old PIN no longer works", vault.unlock("123456".toCharArray()) !is Vault.PinResult.Unlocked)
        assertTrue("new PIN works", vault.unlock("654321".toCharArray()) is Vault.PinResult.Unlocked)
        vault.destroy()
        assertFalse(vault.isSetUp)
    }

    @Test fun wrongPinsLockOut() {
        vault.create("123456".toCharArray())
        var last: Vault.PinResult? = null
        repeat(5) { last = vault.unlock("111111".toCharArray()) }
        assertTrue("locked out after five wrong tries", last is Vault.PinResult.LockedOut)
        assertTrue(vault.lockedOutUntil() > System.currentTimeMillis() + 20_000)
        assertTrue("even the right PIN waits", vault.unlock("123456".toCharArray()) is Vault.PinResult.LockedOut)
    }

    @Test fun keyStoreFallbacks() {
        // As on phones whose key store refuses the stricter kinds of key (the 0.4 crash).
        File(context.filesDir, "test-fail-keys").writeText("2")
        val key = vault.create("123456".toCharArray())
        assertEquals("secure hardware", vault.keyKind)
        assertArrayEquals(key, (vault.unlock("123456".toCharArray()) as Vault.PinResult.Unlocked).key)
        vault.destroy()
        File(context.filesDir, "test-fail-keys").writeText("3")
        assertThrows(KeyStoreProblem::class.java) { vault.create("123456".toCharArray()) }
        assertFalse("nothing half set up is left", vault.isSetUp)
    }
}
