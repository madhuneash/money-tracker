package app.moneytracker

import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.core.CloudChoice
import app.moneytracker.core.Provider
import app.moneytracker.core.Said
import app.moneytracker.core.Json
import app.moneytracker.data.Https
import app.moneytracker.core.BillDraft
import app.moneytracker.core.BillItem
import app.moneytracker.core.Country
import app.moneytracker.core.Csv
import app.moneytracker.core.Entry
import app.moneytracker.core.Foreign
import app.moneytracker.core.Trip
import app.moneytracker.core.Trips
import app.moneytracker.core.Refunds
import app.moneytracker.core.Row
import app.moneytracker.data.Importer
import app.moneytracker.data.Repository
import app.moneytracker.data.Shared
import app.moneytracker.ui.BalancesSheet
import app.moneytracker.ui.BillSheet
import app.moneytracker.ui.LearnSheet
import app.moneytracker.ui.MoneyTheme
import app.moneytracker.ui.ShareSheet
import app.moneytracker.ui.EntrySheet
import app.moneytracker.ui.TripActions
import app.moneytracker.ui.TripsSheet
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/**
 * Walks the app on the shapes of screen people have: small, narrow and large phones, one on its side, a tablet,
 * and large text. On each, no button, tab or chip may wrap or cut its words, no amount may be cut, and nothing
 * may run off the side. It changes the display's size, so it runs only on an emulator, and with invented data.
 */
@RunWith(AndroidJUnit4::class)
class FitsEveryScreenTest {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val context = tools.targetContext
    private val app = context.applicationContext as MoneyTrackerApp
    private val problems = mutableListOf<String>()
    private val pictures = InstrumentationRegistry.getArguments().getString("pictures") == "true"

    private data class Shape(val name: String, val wide: Int, val high: Int, val text: Float = 1f)

    @Test(timeout = 540_000) fun smallPhone() = fits(Shape("small", 320, 568))
    @Test(timeout = 540_000) fun narrowPhone() = fits(Shape("narrow", 360, 800))
    @Test(timeout = 540_000) fun largePhone() = fits(Shape("large", 430, 932))
    @Test(timeout = 540_000) fun bigText() = fits(Shape("big-text", 360, 800, 1.3f))
    @Test(timeout = 540_000) fun hugeTextOnASmallPhone() = fits(Shape("huge-text", 320, 640, 2f))
    @Test(timeout = 540_000) fun sideways() = fits(Shape("sideways", 800, 360))
    @Test(timeout = 540_000) fun tablet() = fits(Shape("tablet", 800, 1280))

    private fun shell(command: String) =
        ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(command)).use { it.readBytes().decodeToString().trim() }

    private fun see(text: String) = compose.waitUntil(15_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun has(text: String) = compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
    private fun tap(text: String) { compose.onAllNodesWithText(text).onFirst().performClick(); compose.waitForIdle() }
    private fun press(name: String) { compose.onAllNodesWithContentDescription(name).onFirst().performClick(); compose.waitForIdle() }
    /** On screen, not only prepared by a list for later: a tap on such a row would land somewhere else. */
    private fun shown(text: String) = compose.onAllNodesWithText(text, substring = true).let { all -> all.fetchSemanticsNodes().indices.any { all[it].isDisplayed() } }
    /** Swipes a list up until [text] shows, at most thirty times. */
    private fun SemanticsNodeInteraction.swipeTo(text: String) {
        repeat(30) { if (shown(text)) return; val far = if (has(text)) 160f else 400f; performTouchInput { swipe(Offset(centerX, height * 0.7f), Offset(centerX, height * 0.7f - far), 400) }; compose.waitForIdle() }
        assertTrue("$text never showed", shown(text))
    }
    /** A finger on the glass, not a call into the app: from low in the list to its top. */
    private fun drag(tag: String) {
        val b = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().let { n -> n.positionOnScreen.let { p -> androidx.compose.ui.geometry.Rect(p, androidx.compose.ui.geometry.Size(n.size.width.toFloat(), n.size.height.toFloat())) } }
        val low = minOf(b.bottom - 20, context.resources.displayMetrics.heightPixels * 0.8f) // clear of the phone's own swipe up from the edge
        android.os.ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand("input swipe ${b.center.x.toInt()} ${low.toInt()} ${b.center.x.toInt()} ${(b.top + 10).toInt()} 250")).use { it.readBytes() }
        compose.waitForIdle(); Thread.sleep(300)
    }

    private fun back() { tools.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); compose.waitForIdle() }

    private fun SemanticsNode.buttonAbove(): Boolean = generateSequence(this) { it.parent }.any {
        it.config.getOrNull(SemanticsActions.OnClick) != null &&
            (it.config.getOrNull(SemanticsProperties.Role) in listOf(Role.Button, Role.Tab, Role.Checkbox, Role.RadioButton)) }

    /** Every line of text now showing, checked against the rules above. */
    private fun check(place: String) {
        compose.waitForIdle()
        for (node in compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true).fetchSemanticsNodes()) {
            if (!node.layoutInfo.isPlaced) continue // a row the list has prepared for later: it is nowhere yet
            val words = node.config[SemanticsProperties.Text].joinToString { it.text }
            val button = node.buttonAbove()
            val money = Regex("[+-]?[£₹][\\d,.]+").matches(words)
            if (!button && !money) continue
            val laid = mutableListOf<TextLayoutResult>()
            tools.runOnMainSync { node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(laid) }
            val t = laid.firstOrNull() ?: continue
            // A model's name may take more lines, as it has to be read to its end, but none of it may be hidden.
            if (generateSequence(node) { it.parent }.any { it.config.getOrNull(SemanticsProperties.TestTag) == "model list" }) {
                if (t.hasVisualOverflow || t.isLineEllipsized(t.lineCount - 1)) problems += "$place: \"$words\" is cut off"
            } else if (t.lineCount > 1) problems += "$place: \"$words\" takes ${t.lineCount} lines"
            else if (t.isLineEllipsized(0) || t.multiParagraph.intrinsics.maxIntrinsicWidth > node.size.width + 2) problems += "$place: \"$words\" is cut off"
            val root = node.root!!.semanticsOwner.rootSemanticsNode.size.width
            if (node.positionInRoot.x < -1 || node.positionInRoot.x + node.size.width > root + 1) problems += "$place: \"$words\" runs off the side (from ${node.positionInRoot.x.toInt()}, ${node.positionInRoot.y.toInt()}, wide ${node.size.width} of $root)"
        }
        if (pictures) tools.uiAutomation.takeScreenshot()?.let { b ->
            val dir = File(context.getExternalFilesDir(null), "fit-pictures").apply { mkdirs() }
            File(dir, place.replace(' ', '_') + ".png").outputStream().use { b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        }
    }

    private fun reset() {
        tools.runOnMainSync { app.session.lock(); app.session.cloud.post = Https::post }
        Repository.delete(context)
        app.session.vault.destroy()
    }

    private fun fits(s: Shape) {
        assumeTrue("emulator only", Build.HARDWARE in listOf("ranchu", "goldfish"))
        val text = shell("settings get system font_scale")
        try {
            walk(s)
        } finally {
            shell("wm size reset"); shell("wm density reset") // its own size, even if an earlier run was cut short
            shell("settings put system font_scale ${text.toFloatOrNull() ?: 1f}")
            reset()
        }
        assertTrue(problems.distinct().joinToString("\n", prefix = "\n"), problems.isEmpty())
    }

    private fun walk(s: Shape) {
        reset()
        shell("wm size ${s.wide * 2}x${s.high * 2}"); shell("wm density 320"); shell("settings put system font_scale ${s.text}")
        Thread.sleep(1200)
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        fun at(page: String) = check("${s.name} $page")
        try {
            see("Choose a PIN"); at("pin")
            // A stray digit, then the clear key: if it were left in, the two PINs below would not match.
            compose.onAllNodesWithText("3").onLast().performScrollTo().performClick()
            compose.onNodeWithContentDescription("Clear the PIN").performScrollTo().performClick()
            repeat(2) { round ->
                for (d in "135792468013") compose.onAllNodesWithText(d.toString()).onLast().performScrollTo().performClick()
                if (round == 0) { at("long pin"); compose.onNodeWithText("Next").performScrollTo().performClick(); see("Enter it again") }
            }
            compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isNotEmpty() }
            see("Start with a bank statement"); at("first statement")
            val repo = app.session.repo!!
            val m = LocalDate.now().withDayOfMonth(1)
            repo.add("Monzo", Csv.parse("Date,Description,Amount\n$m,ACME LTD SALARY,12850.00\n$m,RENT LANDLORD SO,-1950.00\n$m,NETFLIX.COM,-10.99\n$m,COUNCIL TAX,-154.00\n$m,TO SAVINGS ACCOUNT,-10500.00\n$m,A FRIEND WITH A RATHER LONG NAME,40.00"), "statement")
            repo.setCategory(repo.entries().first { it.description == "TO SAVINGS ACCOUNT" }.id, "Savings", similar = false)
            repo.add("HSBC Rewards credit card", Csv.parse("Date,Description,Amount\n$m,TESCO STORES,-1234.56\n$m,A SHOP WITH A VERY LONG NAME INDEED LTD,-19.99"), "statement")
            repo.setBudget("Groceries", 30000); repo.setBudget("Bills", 500000)
            repo.saveBill(BillDraft("Morrisons", m.toString(), 1840, "gift", listOf(BillItem("Groceries", 1, 1840))))
            repo.saveBill(BillDraft("Bookshop", m.toString(), 134599, "", listOf(BillItem("Encyclopedia", 1, 134599)), 2500)) // part by gift card
            repo.saveBill(BillDraft("Netflix", m.minusDays(1).toString(), 1099, "", listOf(BillItem("A month", 1, 1099)))) // ordered the day before
            repo.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("giftCards", org.json.JSONArray().put(
                org.json.JSONObject().put("id", "a".repeat(24)).put("date", m.toString()).put("description", "VOUCHERSTORE").put("paid", 4000L)
                    .put("face", 5000L).put("label", "").put("assumed", false).put("uses", org.json.JSONArray()))))
            tools.runOnMainSync { app.session.reload() }
            scenario.recreate(); compose.waitForIdle()

            press("Stats"); at("spending")
            fun adding() = compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isNotEmpty()
            fun pullBack() { compose.onAllNodes(hasScrollAction()).onLast().performTouchInput { swipe(Offset(centerX, height * 0.4f), Offset(centerX, height * 0.4f + 120f), 300) }; compose.waitUntil(5_000) { adding() } }
            // The Add button covers nothing while the page is read, and is back when it is pulled down.
            compose.onNodeWithTag("spending list").swipeTo("CARRIED FORWARD"); at("month figures")
            compose.onNodeWithTag("spending list").performTouchInput { swipeDown() }; compose.waitForIdle()
            compose.onNodeWithTag("spending list").performTouchInput { swipeUp() }; compose.waitUntil(5_000) { !adding() }
            pullBack()
            compose.onNodeWithTag("spending list").performScrollToNode(hasText("no category", substring = true)); compose.onAllNodesWithText("no category", substring = true).onFirst().performClick()
            see("Tap a payee to choose"); Thread.sleep(400); at("no category")
            compose.onAllNodesWithText("A SHOP WITH A VERY", substring = true).onLast().performClick(); see("Do the same for new payments"); Thread.sleep(400); at("file payments")
            back(); compose.waitUntil(5_000) { !has("Do the same for new payments") }; Thread.sleep(400)
            back(); compose.waitUntil(5_000) { !has("Tap a payee to choose") }
            tap(if (has("Budget")) "Budget" else "Budgets"); at("budget")
            press("Show Groceries budget payments"); at("budget open")
            compose.onAllNodes(hasText("Gift cards") or hasContentDescription("Gift cards")).onFirst().performClick(); compose.waitForIdle(); at("gifts")
            compose.onAllNodes(hasScrollAction()).onLast().performTouchInput { swipeUp() }; compose.waitForIdle(); at("gifts lower")
            compose.onAllNodes(hasText("Savings") or hasContentDescription("Savings")).onFirst().performClick(); see("CURRENT SAVINGS"); at("savings")
            fun link(text: String) = compose.onAllNodesWithText(text).onFirst().performScrollTo().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            link("Add a starting amount (optional)"); see("Savings you already had"); at("starting amount")
            compose.onNodeWithTag("Starting amount").performTextInput("12345.67")
            compose.onAllNodesWithText("Save").onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            see("ALREADY HAD"); at("savings started")
            link("Change starting amount"); see("Remove it"); at("change starting amount")
            link("Remove it"); see("Add a starting amount (optional)")
            // The short message covers the rows tapped next on a small screen.
            see("Starting amount removed"); compose.waitUntil(90_000) { !has("Starting amount removed") } // its time runs slower on a busy test phone
            compose.onAllNodes(hasText("Gift cards") or hasContentDescription("Gift cards")).onFirst().performClick(); compose.waitForIdle()
            compose.onAllNodes(hasScrollAction()).onLast().performTouchInput { swipeUp() }; compose.waitForIdle()
            compose.onAllNodes(hasScrollAction()).onLast().swipeTo("Not a gift card"); compose.onAllNodesWithText("Not a gift card").onFirst().performClick(); see("Not a gift card?"); at("not a gift")
            back()
            compose.onAllNodesWithText("Edit card").onFirst().performClick(); see("What the card is worth"); at("edit gift card")
            back(); compose.waitUntil(5_000) { !has("What the card is worth") }
            compose.onAllNodesWithText("Friend paid me").onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); see("Who paid you back?"); Thread.sleep(400); at("who paid back")
            back(); compose.waitUntil(5_000) { !has("Who paid you back?") }
            compose.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText("Yes, paid back")); compose.waitForIdle(); at("friend paid back")
            compose.onAllNodesWithText("Yes, paid back").onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitUntil(5_000) { !has("Yes, paid back") }
            compose.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText("1 used up or paid back"))
            compose.onAllNodesWithText("1 used up or paid back").onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText("Not paid back")); compose.waitForIdle(); at("paid back card")
            compose.onAllNodesWithText("Not paid back").onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitUntil(5_000) { !has("Not paid back") }
            compose.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText("Used up")); compose.waitForIdle()
            compose.onAllNodesWithText("Used up").onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); compose.waitForIdle()
            compose.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText("Put all back")) // the list is still open from the card paid back
            see("Put all back"); at("used up cards")
            compose.onAllNodesWithText("Put all back").onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            compose.waitUntil(5_000) { !has("Put all back") }
            compose.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText("Mark old cards as used up"))
            compose.onAllNodesWithText("Mark old cards as used up").onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
            see("Cards bought before"); at("old cards")
            back(); compose.waitUntil(5_000) { !has("Cards bought before") }
            press("Transactions"); at("day")
            press("Search"); compose.onNodeWithText("Search all payments").performTextInput("e"); see("in all dates"); Thread.sleep(400); at("search")
            press("Search"); compose.waitForIdle()
            for (mode in listOf("Week", "Month", "Year")) { tap(mode); at(mode.lowercase()) }
            press("Calendar"); at("calendar"); press("Calendar")
            tap("Month")
            compose.waitForIdle(); Thread.sleep(300)
            if (!has("NETFLIX"))
                compose.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().swipeTo("NETFLIX")
            compose.onAllNodesWithText("NETFLIX", substring = true).onFirst().performTouchInput { longClick() }; compose.waitForIdle(); at("selecting")
            back()
            Thread.sleep(400); compose.onAllNodesWithText("NETFLIX", substring = true).onFirst().performScrollTo().performClick(); see("This is a gift card"); at("payment")
            back()
            Thread.sleep(400)
            // It may be above or below what shows now; then a little lower, clear of the day's heading.
            compose.onAllNodes(hasScrollToIndexAction() and SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)).onFirst().let {
                it.performScrollToNode(hasText("Bookshop")); it.performTouchInput { swipe(Offset(centerX, height * 0.4f), Offset(centerX, height * 0.4f + 120f), 400) }
            }
            compose.waitForIdle()
            at("joined row"); compose.onAllNodesWithText("Bookshop").onFirst().performScrollTo().performClick(); see("by gift card +"); at("joined payment")
            compose.onNodeWithTag("paid by gift switch").performScrollTo(); at("paid by gift")
            compose.onNodeWithText("Change date").performScrollTo().performClick(); see("Cancel"); Thread.sleep(400); at("change date")
            compose.onNodeWithText("Cancel").performClick(); compose.waitForIdle()
            back()
            if (!adding()) pullBack()
            press("Add a payment"); see("Take bill photo"); Thread.sleep(400); at("add choice")
            compose.onNodeWithText("Type it in").performScrollTo().performClick(); see("Amount debited"); at("add")
            for (k in "1234567.89") compose.onAllNodesWithText(k.toString()).onLast().performClick()
            at("add typed")
            compose.onNodeWithText("Save").performClick(); see("Choose a category."); at("add no category"); back()
            press("Accounts"); at("accounts")
            compose.onNodeWithTag("accounts list").swipeTo("HSBC Rewards credit card")
            compose.onAllNodesWithText("HSBC Rewards credit card").onFirst().performScrollTo().performClick(); compose.waitForIdle()
            compose.onNodeWithTag("accounts list").performTouchInput { swipe(center, center - Offset(0f, height / 3f), 600) }; at("card open")
            // Ask: before it is set up, then with a pretend service, whose answers are made up here.
            press("Ask"); see("Ask about your money"); at("ask off")
            fun service(used: Boolean) = CloudChoice(Provider.ANTHROPIC, "made-up-key-0123456789", "claude-with-a-rather-long-name-20261101", used, used)
            tools.runOnMainSync {
                app.session.cloud.post = { address, _, _, _, _ -> 200 to Json.write(if ("models" in address) mapOf("data" to (1..12).map { mapOf("id" to "claude-with-a-rather-long-name-202611$it") })
                    else mapOf("content" to listOf(mapOf("type" to "thinking", "thinking" to "They want this month against the last. I should total both, £12,345,678.90 and £11,111,111.11."), mapOf("type" to "text", "text" to "You spent £12,345,678.90 this month, most of it on rent and bills. That is £1,234.56 more than last month.")))) }
                app.session.cloud.save(service(true))
            }
            see("TRY ASKING"); at("ask")
            compose.onNodeWithTag("ask box").performTextInput("How much did I spend this month, and is it more than the month before?"); Thread.sleep(600); at("ask typing")
            compose.onNodeWithTag("ask box").getBoundsInRoot().let { b -> if ((b.bottom - b.top).value < 44) problems += "${s.name} ask typing: the box is squashed to ${b.bottom - b.top}" }
            press("Send"); see("You spent"); Thread.sleep(700); at("ask answered")
            assertTrue("thinking starts folded away", !has("They want this month")); tap("Show thinking"); see("They want this month"); Thread.sleep(300); at("ask thinking"); tap("Hide thinking")
            compose.onNodeWithTag("ask list").performScrollToNode(hasText("You spent", substring = true)); compose.onAllNodesWithText("Report this answer").onLast().performScrollTo().performSemanticsAction(SemanticsActions.OnClick); see("Offensive or harmful"); Thread.sleep(500); at("ask report"); compose.onAllNodesWithText("Cancel").onLast().performSemanticsAction(SemanticsActions.OnClick); compose.waitUntil(5_000) { !has("Offensive or harmful") }
            press("Past chats"); see("Close"); Thread.sleep(500); at("past chats"); tap("Close"); compose.waitUntil(5_000) { !has("Close") }
            press("Settings"); at("settings")
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("A statement itself is never sent", substring = true)); compose.waitForIdle(); at("cloud settings")
            link("Change key"); see("Your API key"); Thread.sleep(500); at("cloud key")
            compose.onNodeWithText("Check key").performSemanticsAction(SemanticsActions.OnClick); see("Choose a model"); Thread.sleep(500); at("cloud models")
            drag("model list"); at("cloud models lower")
            assertTrue("the list was dragged", compose.onNodeWithTag("model list", useUnmergedTree = true).fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange].value() > 0)
            if (s.name in listOf("small", "narrow", "large", "tablet")) compose.onNodeWithText("Save").assertIsDisplayed()
            compose.onAllNodesWithText("Cancel").onLast().performSemanticsAction(SemanticsActions.OnClick); compose.waitUntil(5_000) { !has("Choose a model") }
            for (use in listOf("Answer questions", "Answer questions")) compose.onNodeWithContentDescription(use).performScrollTo().performSemanticsAction(SemanticsActions.OnClick).also { compose.waitForIdle() }
            see("I agree"); Thread.sleep(500); at("cloud agree"); compose.onAllNodesWithText("Not now").onLast().performSemanticsAction(SemanticsActions.OnClick); compose.waitUntil(5_000) { !has("I agree") }
            compose.onNodeWithContentDescription("Work out new statements").performScrollTo().performSemanticsAction(SemanticsActions.OnClick); see("I agree"); Thread.sleep(500); at("cloud agree statements"); compose.onAllNodesWithText("Not now").onLast().performSemanticsAction(SemanticsActions.OnClick); compose.waitUntil(5_000) { !has("I agree") }
            link("Forget key"); see("Forget this key?"); Thread.sleep(400); at("cloud forget")
            compose.onAllNodesWithText("Yes, forget it").onLast().performSemanticsAction(SemanticsActions.OnClick); see("No key yet"); at("cloud off")
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToIndex(0)
            repeat(3) { compose.onAllNodes(hasScrollAction()).onFirst().performTouchInput { swipeUp() }; compose.waitForIdle(); at("settings ${it + 2}") }
            compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Privacy policy")); at("about")
            compose.onNodeWithText("Back up everything").performScrollTo().performClick(); see("Backup password"); Thread.sleep(500); at("backup")
        } catch (t: Throwable) {
            at("stopped here")
            throw AssertionError("On ${s.name}: ${t.message}\nFound so far:\n" + problems.distinct().joinToString("\n"), t)
        } finally { scenario.close() }
        statements(s)
        trips(s)
    }

    /** The trips' pages, with invented payments, by themselves. */
    private fun trips(s: Shape) {
        val first = LocalDate.of(2026, 6, 1)
        val trip = Trip("t1", "Three weeks in the mountains with everyone", first, first.plusDays(20), 1000000, "hotel:600000,food:100000")
        fun e(id: String, day: Long, what: String, pence: Long, category: String = "Travel") = Entry(id, first.plusDays(day), "Monzo", what, pence, category)
        val entries = listOf(e("a", 1, "GRAND HOTEL WITH A VERY LONG NAME INNSBRUCK AUT", -734599), e("b", 2, "MADEUP CAFE WIEN AUT", -101250, "Eating out"),
            e("c", 3, "MADEUP GROCER LEEDS GBR", -1234, "Groceries"), e("d", 4, "MADEUP SHOP LEEDS GBR", -999999, "Shopping"))
        val trips = Trips.views(listOf(trip, Trip("t2", "Goa", first.plusYears(1), first.plusYears(1).plusDays(6))), entries, emptyMap(), mapOf("a" to Foreign("EUR", 859481)), Country.UK)
        val at = androidx.compose.runtime.mutableStateOf("")
        val paying = androidx.compose.runtime.mutableStateOf(false)
        // A payment partly given back, and one still to be matched.
        val refunding = androidx.compose.runtime.mutableStateOf<Entry?>(null)
        val back = Entry("r", first.plusDays(30), "Monzo", "MADEUP SHOP WITH A VERY LONG NAME ONLINE LEEDS GBR", 499999, "Income")
        val partly = Refunds.mark(entries + back, mapOf("r" to "d")).first { it.id == "d" }
        var given = ""
        var saved: Trip? = null
        var spent = ""
        val scenario = ActivityScenario.launch(androidx.activity.ComponentActivity::class.java)
        fun press(text: String) { compose.onAllNodesWithText(text).onLast().performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle() }
        fun list(text: String) = compose.onNodeWithTag("trips list", useUnmergedTree = true).performScrollToNode(hasText(text, substring = true))
        try {
            scenario.onActivity { a -> a.setContent { MoneyTheme {
                val shop = refunding.value
                if (shop != null) androidx.compose.runtime.key(shop) { EntrySheet(shop, listOf("Shopping"), {}, { _, _ -> }, {}, {}, refundOptions = { listOf(back) },
                    onRefund = { refund, payment -> given = "$refund $payment" }) }
                else if (paying.value) EntrySheet(entries[0], listOf("Travel"), {}, { _, _ -> }, {}, {}, trips = trips, onTrip = { _, kind -> spent = kind })
                else TripsSheet(trips, at.value, { at.value = it }, {}, TripActions(onSave = { saved = it; true },
                    onSpend = { _, _, payee, pence, kind, foreign, rate -> spent = "$payee $pence $kind $foreign $rate"; true }), lastRate = "EUR" to "1.17")
            } } }
            see("Tap a trip"); Thread.sleep(400); check("${s.name} trips")
            press("Add a trip"); see("Budget (optional)"); Thread.sleep(500); check("${s.name} add trip")
            compose.onNodeWithTag("trip name").performScrollTo().performTextInput("Rome")
            compose.onNodeWithTag("trip budget").performScrollTo().performTextInput("1500")
            press("Set limits for hotels, food..."); see("Hotels limit"); compose.onNodeWithText("Cancel").performScrollTo(); Thread.sleep(400); check("${s.name} trip limits")
            compose.onAllNodes(hasText("Save trip") or hasText("Save")).onLast().performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle()
            assertTrue("$saved", saved?.name == "Rome" && saved!!.budget == 150000L)
            tools.runOnMainSync { at.value = "t1" }; see("WHAT IT WENT ON"); Thread.sleep(400); check("${s.name} trip")
            list("Is this part of the trip?".uppercase()); check("${s.name} trip maybe")
            list("Remove this trip"); check("${s.name} trip lower")
            compose.onNodeWithTag("trips list", useUnmergedTree = true).performScrollToIndex(0)
            compose.onAllNodes(hasText("Add spending") or hasText("Spending")).onLast().performSemanticsAction(SemanticsActions.OnClick); see("What or where"); Thread.sleep(500); check("${s.name} trip spending")
            compose.onNodeWithTag("trip payee").performScrollTo().performTextInput("Museum")
            compose.onNodeWithTag("trip amount").performScrollTo().performTextInput("23.40")
            see("= £20.00"); compose.onNodeWithText("Cancel").performScrollTo(); Thread.sleep(400); check("${s.name} trip spending lower")
            press("Save"); assertTrue(spent, spent == "Museum 2000 activities EUR 23.40 1.17")
            tools.runOnMainSync { paying.value = true }; see("Part of a trip"); compose.onNodeWithTag("trip switch").performScrollTo(); Thread.sleep(400); check("${s.name} payment on a trip")
            compose.onNodeWithText("Part of it was something else").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
            compose.onNodeWithTag("trip part").performScrollTo().performTextInput("100"); Thread.sleep(600); check("${s.name} trip split")
            // Not left under the keyboard; on its side a phone has only a strip left above it, so there it is scrolled to.
            compose.onNodeWithText("Other").let { if (s.name == "sideways") it.performScrollTo().performSemanticsAction(SemanticsActions.OnClick) else it.assertIsDisplayed().performClick() }; compose.waitForIdle()
            assertTrue(spent, spent == "hotel:724599,other:10000")
            tools.runOnMainSync { refunding.value = partly }; see("you did not get back"); compose.onNodeWithText("Not a refund").performScrollTo(); Thread.sleep(500); check("${s.name} refunded in part")
            compose.onNodeWithText("Not a refund").performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle(); assertTrue(given, given == "r null")
            tools.runOnMainSync { refunding.value = entries[3] }; compose.waitForIdle()
            compose.onNodeWithText("This was refunded").performScrollTo().performSemanticsAction(SemanticsActions.OnClick); see("Which money came back?"); Thread.sleep(500); check("${s.name} which refund")
            compose.onAllNodesWithText("MADEUP SHOP WITH", substring = true).onLast().performScrollTo().performClick(); compose.waitForIdle()
            compose.onAllNodes(hasText("Mark as refunded") or hasText("Refunded")).onLast().performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle()
            assertTrue(given, given == "r d")
        } catch (t: Throwable) {
            check("${s.name} trips stopped here")
            throw AssertionError("On ${s.name}, trips: ${t.message}\nFound so far:\n" + problems.distinct().joinToString("\n"), t)
        } finally { scenario.close() }
    }

    /** What is asked about a statement from a new bank; Android's file picker cannot be driven here, so it is shown by itself. */
    private fun statements(s: Shape) {
        val rows = listOf(Row(java.time.LocalDate.of(2026, 11, 2), "A SHOP WITH QUITE A LONG NAME IN A LONG STREET", -123456789),
            Row(java.time.LocalDate.of(2026, 11, 30), "SALARY", 987654321))
        val found = Importer.Learn("Madeup Building Society", Country.UK, true, rows, true)
        var learned: Importer.Answer? = null
        var typed: Pair<Long, Long>? = null
        val asking = androidx.compose.runtime.mutableStateOf(true)
        val sharing = androidx.compose.runtime.mutableStateOf(true)
        fun file(name: String, kind: Shared.Kind) = Shared.File(android.net.Uri.EMPTY, name, kind)
        val shared = Shared(listOf(file("an_invoice_with_quite_a_long_name_2026-11-02.pdf", Shared.Kind.PDF),
            file("photo.jpg", Shared.Kind.PHOTO)))
        // Until the button has stopped moving: the keyboard takes longer on a busy machine, and a tap on the way misses.
        fun still(button: String) {
            var last = compose.onNodeWithText(button).fetchSemanticsNode().boundsInWindow
            var since = System.currentTimeMillis()
            val end = since + 10_000
            while (System.currentTimeMillis() - since < 700 && System.currentTimeMillis() < end) {
                Thread.sleep(50)
                val now = compose.onNodeWithText(button).fetchSemanticsNode().boundsInWindow
                if (now != last) { last = now; since = System.currentTimeMillis() }
            }
        }
        // A bill whose shop and total could not be read.
        val unread = Repository.Pending("x", BillDraft("", "2026-11-14", 0, "card",
            listOf(BillItem("A product with quite a long name in it", 12, 123456))), "The shop could not be read.")
        val near = listOf(Repository.Candidate("p", "2026-11-15", "Madeup Building Society", "A SHOP WITH QUITE A LONG NAME IN A LONG STREET", -123456))
        val billing = androidx.compose.runtime.mutableStateOf(true)
        var added: BillDraft? = null
        val scenario = ActivityScenario.launch(androidx.activity.ComponentActivity::class.java)
        try {
            scenario.onActivity { a -> a.setContent { MoneyTheme {
                if (billing.value) BillSheet(unread, { _, _ -> near }, {}, onAdd = { added = it; billing.value = false }, onSave = { _, _ -> }) {}
                else if (sharing.value) ShareSheet(shared, listOf("Example savings"), {}, { _, _ -> sharing.value = false }) {}
                else if (asking.value) LearnSheet("statement_november.pdf", found) { learned = it; asking.value = false }
                else BalancesSheet("statement_november.pdf", "Found 3 payments, but not its balances.") { typed = it }
            } } }
            see("Check this bill"); Thread.sleep(500); check("${s.name} bill")
            compose.onNodeWithText("Shop name").performScrollTo().performTextReplacement("Lamp & Candle Co")
            compose.onNodeWithText("Total paid").performScrollTo().performTextReplacement("1234.56")
            Thread.sleep(800); check("${s.name} bill typed")
            // The bank's payment of that amount is chosen by itself; this bill is added as a new one instead.
            see("Save"); compose.onNodeWithText("Not here yet: add it as a new payment").performScrollTo().performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle()
            fun adds() = compose.onAllNodesWithText("Add").fetchSemanticsNodes().isNotEmpty()
            val button = if (adds()) "Add" else "Add to payments"
            compose.onNodeWithText(button).performScrollTo(); still(button); check("${s.name} bill button")
            compose.onNodeWithText(button).performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle()
            assertTrue("$added", added?.shop == "Lamp & Candle Co" && added!!.total == 123456L)
            see("What are these files?"); Thread.sleep(500); check("${s.name} share")
            compose.onNodeWithText("Bank statement").performScrollTo(); Thread.sleep(300); compose.onNodeWithText("Bank statement").performClick()
            see("New kind of statement"); see("Keep \"credit card\""); Thread.sleep(500); check("${s.name} new statement")
            compose.onNodeWithTag("account name").performScrollTo().performTextReplacement("Madeup credit card")
            Thread.sleep(800) // the keyboard slides up and moves the sheet: a tap before it settles lands beside the button
            compose.onNodeWithText("Import").performScrollTo(); still("Import"); check("${s.name} new statement button")
            compose.onNodeWithText("Import").performSemanticsAction(SemanticsActions.OnClick) // a slow keyboard may still move it from under a tap
            see("Check this statement"); assertTrue("$learned", learned?.account == "Madeup credit card" && learned!!.auto)
            compose.onNodeWithTag("Opening balance").performScrollTo().performTextReplacement("-12.50")
            compose.onNodeWithTag("Closing balance").performScrollTo().performTextReplacement("100")
            Thread.sleep(800); check("${s.name} balances")
            compose.onNodeWithText("Check").performScrollTo(); still("Check"); check("${s.name} balances button")
            compose.onNodeWithText("Check").performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle()
            assertTrue("$typed", typed == -1250L to 10000L)
        } finally { scenario.close() }
    }
}
