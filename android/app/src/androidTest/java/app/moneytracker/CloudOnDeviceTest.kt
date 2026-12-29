package app.moneytracker

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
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
                200 to if (address.endsWith("models?limit=100")) Json.write(mapOf("data" to (1..49).map { mapOf("id" to "claude-number-$it") } + mapOf("id" to "claude-last"))) else replies.removeFirst()
            }
        }
        val m = LocalDate.now().withDayOfMonth(1)
        session.repo!!.add("Hill Bank", Csv.parse("Date,Description,Amount\n$m,TESCO STORES,-45.50\n$m,MADEUP LTD SALARY,2500.00"), "statement")
        ui { session.reload() }
    }

    @After fun clear() { ui { if (Money.hidden) Privacy.toggle(context); session.lock(); session.cloud.post = Https::post }; Repository.delete(context); session.vault.destroy() }

    private fun see(text: String) = try { compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() } }
        catch (t: Throwable) { throw AssertionError("Never saw \"$text\"", t) }
    /** A finger on the glass, not a call into the app: from low in the list to its top. */
    private fun drag(tag: String) {
        val b = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let { n -> n.positionOnScreen.let { p -> androidx.compose.ui.geometry.Rect(p, androidx.compose.ui.geometry.Size(n.size.width.toFloat(), n.size.height.toFloat())) } }
        val low = minOf(b.bottom - 20, context.resources.displayMetrics.heightPixels * 0.8f) // clear of the phone's own swipe up from the edge
        android.os.ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand("input swipe ${b.center.x.toInt()} ${low.toInt()} ${b.center.x.toInt()} ${(b.top + 10).toInt()} 250")).use { it.readBytes() }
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

    @Test fun fromAKeyToAnAnswer() {
        val before = session.entries
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitForIdle(); ui { if (!session.unlocked) unlock() } // opening the app afresh locks it
            compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Ask").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithContentDescription("Ask").performClick(); see("Ask about your money")
            compose.onNodeWithText("Set it up").performClick(); see("Change PIN")
            compose.onAllNodes(hasScrollToIndexAction()).onLast().performScrollToNode(hasText("Statements are never sent", substring = true))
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
            compose.onNodeWithContentDescription("Key added. Change it").assertExists() // now green
            session.cloud.choice!!.let { assertTrue("both start off", it.model == "claude-last" && !it.bills && !it.questions) }
            compose.onNodeWithContentDescription("Answer questions").performScrollTo().performClick()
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
            // The eye hides the amounts here too, and locking forgets the conversation.
            compose.onNodeWithContentDescription("Hide amounts").performClick()
            compose.onNodeWithTag("ask list").performScrollToNode(hasText("You spent " + Money.DOTS + "."))
            compose.onNodeWithContentDescription("Show amounts").performClick()
            ui { session.lock() }
            assertTrue(session.cloud.talk.isEmpty())
        } finally { scenario.close() }
    }
}
