package app.moneytracker

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.data.Importer
import app.moneytracker.data.Https
import app.moneytracker.core.*
import app.moneytracker.data.Repository
import app.moneytracker.ui.Privacy
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.time.LocalDate

/** The cloud model on the phone, with a pretend service and a made-up key: nothing here reaches the internet. */
@RunWith(AndroidJUnit4::class)
class CloudOnDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val context = tools.targetContext
    private val app = context.applicationContext as MoneyTrackerApp
    private val session get() = app.session
    private val key = "made-up-key-0123456789"
    private val sent = mutableListOf<String>()
    private val replies = ArrayDeque<String>()

    private fun words(s: String) = Json.write(mapOf("content" to listOf(mapOf("type" to "text", "text" to s)), "usage" to mapOf("input_tokens" to 1000, "output_tokens" to 234)))
    private fun wants(name: String, a: Map<String, Any?>) = Json.write(mapOf("content" to listOf(mapOf("type" to "tool_use", "id" to "t", "name" to name, "input" to a))))
    private fun ui(use: () -> Unit) = tools.runOnMainSync(use)

    @Before fun fresh() {
        clear()
        ui {
            session.open(session.vault.create("246824".toCharArray()))
            session.cloud.post = { address, headers, body, _, _ ->
                assertTrue(address, address.startsWith(Provider.ANTHROPIC.address)); assertEquals(key, headers["x-api-key"])
                synchronized(sent) { sent += body.orEmpty() }
                slow?.await(20, java.util.concurrent.TimeUnit.SECONDS)
                200 to if (address.endsWith("models?limit=100")) Json.write(mapOf("data" to (1..49).map { mapOf("id" to "claude-number-$it") } + mapOf("id" to "claude-last"))) else replies.removeFirst()
            }
        }
        val m = LocalDate.now().withDayOfMonth(1)
        session.repo!!.add("Hill Bank", Csv.parse("Date,Description,Amount\n$m,TESCO STORES,-45.50\n$m,MADEUP LTD SALARY,2500.00"), "statement")
        ui { session.reload() }
    }

    /** Holds the pretend service back until let go. */
    @Volatile private var slow: java.util.concurrent.CountDownLatch? = null

    @After fun clear() { ui { if (Money.hidden) Privacy.toggle(context); session.lock(); session.cloud.post = Https::post }; Repository.delete(context); session.vault.destroy() }

    private fun see(text: String) = try { compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
        catch (t: Throwable) { throw AssertionError("Never saw \"$text\"", t) }
    /** A finger on the glass, not a call into the app: from low in the list to its top. */
    private fun drag(tag: String, back: Boolean = false) {
        val b = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let { n -> n.positionOnScreen.let { p -> androidx.compose.ui.geometry.Rect(p, androidx.compose.ui.geometry.Size(n.size.width.toFloat(), n.size.height.toFloat())) } }
        val low = minOf(b.bottom - 20, context.resources.displayMetrics.heightPixels * 0.8f) // clear of the phone's own swipe up from the edge
        android.os.ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand("input swipe ${b.center.x.toInt()} ${(if (back) b.top + 10 else low).toInt()} ${b.center.x.toInt()} ${(if (back) low else b.top + 10).toInt()} 250")).use { it.readBytes() }
        compose.waitForIdle(); Thread.sleep(300)
    }

    private fun choice(bills: Boolean, questions: Boolean) = CloudChoice(Provider.ANTHROPIC, key, "claude-first", bills, questions)

    @Test fun theKeyIsLockedAwayAndInNoBackup() {
        assertNull("off at first", session.cloud.choice)
        ui { session.cloud.save(choice(bills = true, questions = false)) }
        val kept = context.getSharedPreferences("vault", 0).all.toString()
        assertTrue("secret_cloud" in kept && key !in kept)
        ui { session.lock() }
        assertNull(session.cloud.choice)
        ui { unlock() }
        assertTrue(session.cloud.choice!!.let { it.key == key && it.bills && !it.questions })
        // Everything moved to a new phone, as a backup does it: the money comes, the key does not.
        val backup = session.backup(context)
        assertFalse(backup.toString().contains(key)); assertFalse(backup.look.toString().contains(key))
        clear()
        ui { session.restore(backup, "135791".toCharArray()) }
        assertEquals(2, session.entries.size)
        assertNull("no key on the new phone", session.cloud.choice)
    }

    private fun unlock() = session.open((session.vault.unlock("246824".toCharArray()) as app.moneytracker.security.Vault.PinResult.Unlocked).key)

    private fun photo() = ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(600, 1200, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.JPEG, 80, it) }.toByteArray()
    private val bill = listOf("HILLSHOP LEEDS", "12/11/2026", "Lamp 20.00", "TOTAL 20.00")

    @Test fun billsButNeverStatements() {
        val c = session.cloud
        fun read(seen: List<String> = bill, own: BillDraft? = null, statement: Boolean = false) = c.bill(own, { listOf(photo()) }, seen) { statement }
        assertNull("nothing is sent before a key", read())
        ui { c.save(choice(bills = false, questions = true)) }
        assertNull("nor while this use is off", read())
        ui { c.save(choice(bills = true, questions = false)) }
        assertNull(read(listOf("Sort code and more", "Opening balance 12.00", "1 Nov SHOP 20.00")))
        assertNull(read(statement = true))
        assertNull("no words to check", read(emptyList()))
        assertNull("read well already", read(own = BillDraft("Hillshop", "2026-11-12", 2000, "card", listOf(BillItem("Lamp", 1, 2000)))))
        assertTrue("$sent", sent.isEmpty())
        replies += words(Json.write(mapOf("is_bill" to true, "shop" to "Hillshop", "date_printed" to "12/11/2026", "items" to listOf(mapOf("name" to "Lamp", "quantity" to 1, "price" to "20.00")),
            "delivery" to null, "discount" to null, "total" to "20.00", "payments" to listOf(mapOf("method" to "card", "amount" to "20.00")))))
        val b = read()!!
        assertEquals("Hillshop 2026-11-12 2000 Anthropic (Claude) ", "${b.shop} ${b.date} ${b.total} ${b.readBy} ${b.unsure}")
        assertTrue("the picture and its halves", sent.single().split("\"image/jpeg\"").size == 4 && "TESCO" !in sent.single())
        assertEquals(1L, c.used().bills); assertEquals(1234L, c.used().tokens)
    }

    /** A bank's statement the app cannot make out: only its hidden outline goes, once, and only with that switch on. */
    @Test fun aNewKindOfStatementIsWorkedOutOnce() {
        val page = """
            Musterbank Beispielstadt                       www.musterbank.com
            Kontoinhaber ERIKA BEISPIEL                    Konto 12345678
            Anfangssaldo                                                1.000,00
            Nr   Buchung      Text                         Betrag       Saldo
            1    03.11.2026   SUPERMARKT HAUPTSTRASSE      -45,50       954,50
            2    09.11.2026   GEHALT MUSTER GMBH           +2.000,00    2.954,50
            2    09.11.2026   PROVISIONAL                       9,99
            3    17.11.2026   MIETE                        -800,00      2.154,50
            Endsaldo                                                    2.154,50""".trimIndent()
        val paint = android.graphics.Paint().apply { typeface = android.graphics.Typeface.MONOSPACE; textSize = 10f }
        val document = android.graphics.pdf.PdfDocument()
        val sheet = document.startPage(android.graphics.pdf.PdfDocument.PageInfo.Builder(700, 400, 1).create())
        page.lines().forEachIndexed { n, line -> sheet.canvas.drawText(line, 24f, 40f + n * 14f, paint) }
        document.finishPage(sheet)
        val file = java.io.File(context.cacheDir, "new-kind-test.pdf").also { f -> f.outputStream().use(document::writeTo) }
        document.close()
        try {
            val importer = Importer(context)
            fun read(answer: Importer.Answer? = null) = importer.import(session, android.net.Uri.fromFile(file), null, answer = answer)
            ui { session.cloud.save(choice(bills = true, questions = true)) }
            assertTrue("not read while this use is off", read().let { it.learn == null && it.added == 0 && it.error != null })
            assertTrue(sent.isEmpty())
            ui { session.cloud.save(session.cloud.choice!!.copy(layouts = true)) }
            replies += words(Json.write(mapOf("date_word" to 1, "date_order" to "day_month_year", "amounts" to "plain", "opening_lines" to listOf(3), "closing_lines" to listOf(9), "not_payment_lines" to listOf(7))))
            val shown = read()
            assertEquals("3 true null", "${shown.learn?.rows?.size} ${shown.learn?.remember} ${shown.error}")
            for (word in listOf("ERIKA", "12345678", "SUPERMARKT", "954,50", "usterbank")) assertFalse(word, word in sent.single())
            assertEquals(3, read(Importer.Answer("German bank", Country.UK, true)).added)
            // The next one, and after the switch is off again: no model is asked.
            ui { session.cloud.save(session.cloud.choice!!.copy(layouts = false)) }
            Importer(context).import(session, android.net.Uri.fromFile(file), null).let { assertEquals("German bank 3 0 null", "${it.account} ${it.read} ${it.added} ${it.error}") }
            assertEquals(1, sent.size)
            assertEquals(100000L, session.repo!!.openings().single { it.account == "German bank" }.pence)
        } finally { file.delete() }
    }

    @Test fun fromAKeyToAnAnswer() {
        val before = session.entries
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitForIdle(); ui { if (!session.unlocked) unlock() } // opening the app afresh locks it
            compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Ask").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Ask").performClick(); see("Ask about your money")
            compose.onNodeWithText("Set it up").performClick(); see("Change PIN")
            compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText("A statement itself is never sent", substring = true))
            compose.onNodeWithContentDescription("No key added. Add one").performScrollTo().performClick(); see("Your API key") // the red light
            compose.onNodeWithTag("cloud key").performTextInput(key)
            compose.onNodeWithText("Check key").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); see("Choose a model"); Thread.sleep(600)
            assertNull("not kept until a model is chosen", session.cloud.choice)
            // Fifty models: the list is dragged to the last, with a finger, and Save stays in sight.
            var drags = 0
            while (compose.onAllNodesWithText("claude-last").fetchSemanticsNodes().isEmpty() && drags++ < 40) drag("model list")
            compose.onNodeWithText("Save").assertIsDisplayed()
            compose.onNodeWithText("claude-last").assertIsDisplayed().performClick()
            compose.onNodeWithText("Save").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); see("Read unclear bills")
            compose.onNodeWithContentDescription("Key added. Change the model").assertExists() // now green
            // Another model, without the key again. The message that the key was saved covers that button at first.
            compose.waitUntil(15_000) { compose.onAllNodesWithText("Key saved", substring = true).fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithText("Change model").performScrollTo().performClick(); see("Find a model"); Thread.sleep(600)
            compose.onNodeWithTag("cloud key").assertDoesNotExist()
            compose.onAllNodesWithText("claude-last").onLast().assertIsDisplayed() // opened at the one in use, and dragged back from there
            fun far() = compose.onNodeWithTag("model list", useUnmergedTree = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.VerticalScrollAxisRange].value()
            val end = far(); drag("model list", back = true); assertTrue("$end ${far()}", far() < end)
            compose.onNodeWithText("Find a model").performTextInput("number-2"); compose.waitForIdle()
            compose.onNodeWithText("claude-number-2").performClick()
            compose.onNodeWithText("Save").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.waitUntil(5_000) { session.cloud.choice!!.model == "claude-number-2" }
            assertEquals(key, session.cloud.choice!!.key)
            ui { session.cloud.save(session.cloud.choice!!.copy(model = "claude-last")) }
            session.cloud.choice!!.let { assertTrue("both start off", it.model == "claude-last" && !it.bills && !it.questions && !it.layouts) }
            compose.onNodeWithContentDescription("Answer questions").performScrollTo().performClick(); see("Send to Anthropic (Claude)?")
            assertFalse("not before you agree", session.cloud.choice!!.questions)
            compose.onNodeWithText("Not now").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle(); Thread.sleep(500)
            assertFalse(session.cloud.choice!!.questions)
            compose.onNodeWithContentDescription("Answer questions").performClick(); see("I agree")
            compose.onNodeWithText("I agree").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.waitUntil(5_000) { session.cloud.choice!!.questions }
            assertFalse(session.cloud.choice!!.bills)
            compose.onNodeWithContentDescription("Back").performClick()
            see("TRY ASKING")

            replies += wants("spending_total", emptyMap()); replies += words("You spent £45.50.")
            compose.onNodeWithTag("ask box").performTextInput("What did I spend?")
            compose.onNodeWithContentDescription("Send").performClick(); see("You spent £45.50."); see("Looked at: totals")
            replies += wants("add_budget", mapOf("category" to "Groceries", "amount" to 300, "recurring" to false)); replies += words("I can only look things up. You can set it under Budget.")
            compose.onNodeWithTag("ask box").performTextInput("Budget £300 for groceries, just this month")
            compose.onNodeWithContentDescription("Send").performClick(); see("I can only look things up. You can set it under Budget.")
            assertTrue("that tool is not available" in sent.last())
            assertTrue(session.budgets.none { it.category == "Groceries" && it.pence == 30000L })
            // Asked to do more than it may: refused, and nothing is different.
            replies += wants("delete_payment", mapOf("payee" to "TESCO")); replies += words("I can't delete payments.")
            compose.onNodeWithTag("ask box").performTextInput("Delete Tesco from my budget")
            compose.onNodeWithContentDescription("Send").performClick(); see("I can't delete payments.")
            assertTrue("that tool is not available" in sent.last())
            assertEquals(before, session.entries)
            assertTrue(sent.none { key in it })
            // An answer is reported: gone from the screen and from what the model is told next; the report holds nothing of yours.
            var report: android.content.Intent? = null
            val outside = object : android.app.Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: android.content.Intent): android.app.Instrumentation.ActivityResult? =
                    if (intent.action !in listOf(android.content.Intent.ACTION_VIEW, android.content.Intent.ACTION_SENDTO)) null
                    else android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, null).also { report = intent }
            }
            tools.addMonitor(outside)
            compose.onNodeWithTag("ask list").performScrollToNode(hasText("I can't delete payments."))
            compose.onAllNodesWithText("Report this answer").onLast().performScrollTo().performClick(); see("Offensive or harmful"); Thread.sleep(500)
            compose.onNodeWithText("Offensive or harmful").performClick()
            compose.onNodeWithText("Report").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); see("You reported this answer")
            compose.waitUntil(5_000) { report != null }
            tools.removeMonitor(outside)
            val told = android.net.Uri.decode(report!!.dataString)
            assertTrue(told, "Offensive or harmful" in told && "claude-last" in told && "delete" !in told && "Tesco" !in told && key !in told)
            compose.onAllNodesWithText("I can't delete payments.").assertCountEquals(0)
            // Spoken instead of typed, with a stand-in for Google's screen: the words wait in the box until sent.
            val voice = object : android.app.Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: android.content.Intent): android.app.Instrumentation.ActivityResult? =
                    if (intent.action != android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH) null
                    else android.app.Instrumentation.ActivityResult(android.app.Activity.RESULT_OK, android.content.Intent().putStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS, arrayListOf("how much on groceries")))
            }
            tools.addMonitor(voice)
            val asked = sent.size
            compose.onNodeWithContentDescription("Speak your question").performClick(); see("how much on groceries")
            tools.removeMonitor(voice)
            assertEquals("nothing is sent by speaking", asked, sent.size)
            replies += words("£45.50 on groceries.")
            compose.onNodeWithContentDescription("Send").performClick(); see("£45.50 on groceries.")
            assertTrue("how much on groceries" in sent.last() && "I can't delete payments." !in sent.last())
            // The eye hides the amounts here too, and the conversation is kept, but only behind the lock.
            compose.onNodeWithContentDescription("Hide amounts").performClick()
            compose.onNodeWithTag("ask list").performScrollToNode(hasText("You spent " + Money.DOTS + "."))
            compose.onNodeWithContentDescription("Show amounts").performClick()
            // While it waits, Send is Stop. A stopped question gets no answer, even when one comes later.
            val gate = java.util.concurrent.CountDownLatch(1).also { slow = it }
            replies += words("Too late.")
            compose.onNodeWithTag("ask box").performTextInput("Slow one")
            compose.onNodeWithContentDescription("Send").performClick()
            compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Stop").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Send").assertDoesNotExist()
            compose.onNodeWithContentDescription("Stop").performClick()
            compose.onNodeWithContentDescription("Send").assertExists()
            slow = null; gate.countDown(); Thread.sleep(500)
            assertEquals("Slow one", session.cloud.talk.last().text)
            val said = session.cloud.talk.toList()
            ui { session.lock() }
            assertTrue("nothing left in memory", session.cloud.talk.isEmpty() && session.cloud.chats.isEmpty())
            ui { unlock() }
            assertEquals("the whole conversation is back", said, session.cloud.talk.toList())
            compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Ask").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Ask").performClick(); see("New chat")
            // A second one; the first is opened again, then deleted.
            compose.onNodeWithText("New chat").performClick(); see("TRY ASKING")
            replies += words("Your rent is not in there.")
            compose.onNodeWithTag("ask box").performTextInput("And my rent?")
            compose.onNodeWithContentDescription("Send").performClick(); see("Your rent is not in there.")
            assertTrue("a new chat sends nothing of the old one", "What did I spend?" !in sent.last())
            assertEquals(listOf("And my rent?", "What did I spend?"), session.cloud.chats.map { it.title })
            compose.onNodeWithContentDescription("Past chats").performClick(); Thread.sleep(600)
            compose.onAllNodesWithText("What did I spend?").onLast().performClick()
            compose.waitUntil(5_000) { session.cloud.talk.toList() == said }
            compose.onNodeWithContentDescription("Past chats").performClick(); Thread.sleep(600)
            compose.onAllNodesWithContentDescription("Delete chat").onLast().performClick(); see("Delete this chat?")
            assertEquals("asked first", 2, session.cloud.chats.size)
            compose.onNodeWithText("Yes").performClick()
            compose.waitUntil(5_000) { session.cloud.chats.map { it.title } == listOf("And my rent?") }
            assertTrue(session.cloud.talk.isEmpty())
            // The other country has its own.
            ui { session.switchCountry(Country.INDIA) }
            assertTrue(session.cloud.chats.isEmpty() && session.cloud.talk.isEmpty())
            ui { session.switchCountry(Country.UK) }
            assertEquals(1, session.cloud.chats.size)
        } finally { scenario.close() }
    }
}
