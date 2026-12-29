package app.moneytracker

import app.moneytracker.core.CloudChoice
import app.moneytracker.core.Provider
import app.moneytracker.core.Said
import app.moneytracker.core.Trip
import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.core.BillDraft
import app.moneytracker.core.BillItem
import app.moneytracker.core.Csv
import app.moneytracker.data.Repository
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import kotlin.random.Random

/**
 * Takes the phone pictures in docs/images, from invented data. Skipped unless run with the argument
 * pictures=true (see scripts\screenshots.ps1), and like every device test it erases the app's data, so it is
 * only ever run on the emulator.
 */
@RunWith(AndroidJUnit4::class)
class DocsPicturesTest {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = context.applicationContext as MoneyTrackerApp

    private fun reset() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { app.session.lock() }
        Repository.delete(context)
        app.session.vault.destroy()
    }

    private fun see(text: String) = try {
        compose.waitUntil(10_000) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    } catch (t: Throwable) { shot("stopped-here"); throw AssertionError("Never saw $text", t) }

    private fun tap(text: String) = compose.onAllNodesWithText(text).onFirst().performClick()

    private fun tab(name: String) {
        compose.onNodeWithContentDescription(name).performClick()
        compose.waitForIdle()
    }

    /** [having]: words on a sheet, which is a window of its own. */
    private fun shot(name: String, top: Boolean = false, having: String? = null) {
        compose.waitForIdle()
        Thread.sleep(700)
        val bitmap = if (having == null) compose.onAllNodes(isRoot()).let { if (top) it.onLast() else it.onFirst() }.captureToImage().asAndroidBitmap()
            else {
                // Capturing a node photographs the main window, so a sheet's own window is drawn instead.
                val words = compose.onAllNodesWithText(having, substring = true).onLast().fetchSemanticsNode()
                val view = (words.root as androidx.compose.ui.node.RootForTest as androidx.compose.ui.platform.ViewRootForTest).view.rootView
                Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { b ->
                    InstrumentationRegistry.getInstrumentation().runOnMainSync { view.draw(android.graphics.Canvas(b)) }
                }
            }
        val dir = File(context.getExternalFilesDir(null), "docs-pictures").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun pictures() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("pictures") == "true")
        reset()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            see("Choose a PIN")
            shot("phone-pin")
            for (d in "123456") tap(d.toString())
            tap("Next")
            see("Enter it again")
            for (d in "123456") tap(d.toString())
            compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isNotEmpty() }

            val repo = app.session.repo!!
            repo.add("Monzo", Csv.parse(current()), "statement")
            repo.add("HSBC Rewards credit card", Csv.parse(card()), "statement")
            for (e in repo.entries().filter { it.description == "TO SAVINGS ACCOUNT" }) repo.setCategory(e.id, "Savings", similar = false)
            repo.setBudget("Groceries", 30000)
            repo.setBudget("Eating out", 12000)
            repo.setBudget("Transport", 8000)
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.session.reload() }
            scenario.recreate() // opens on the latest month with payments

            tab("Stats"); see("Budget")
            if (YearMonth.now() > months.last()) { // show the last invented month
                repeat(YearMonth.now().monthValue - months.last().monthValue + 12 * (YearMonth.now().year - months.last().year)) {
                    compose.onNodeWithTag("month swipe").performTouchInput { swipeRight() }
                    compose.waitForIdle()
                }
            }
            see("November")
            shot("phone-stats")
            compose.onNodeWithTag("spending list").performScrollToNode(androidx.compose.ui.test.hasContentDescription("Show Groceries payments"))
            compose.onNodeWithContentDescription("Show Groceries payments").performClick()
            compose.onNodeWithTag("spending list").performTouchInput { swipeUp() }
            shot("phone-breakdown")
            compose.onNodeWithTag("spending list").performScrollToNode(androidx.compose.ui.test.hasText("CARRIED FORWARD"))
            compose.onNodeWithTag("spending list").performTouchInput { swipeUp() }
            shot("phone-month")
            // An invented trip, opened from its line on Stats.
            val away = java.time.LocalDate.of(2026, 10, 19)
            repo.add("Monzo", Csv.parse("Date,Description,Amount\n08/07/2026,MADEUP AIRWAYS,-218.40\n19/10/2026,ALPENBLICK HOTEL INNSBRUCK AUT,-386.00\n" +
                "19/10/2026,CAFE EDELWEISS INNSBRUCK AUT,-24.15\n20/10/2026,NORDKETTE CABLE CAR INNSBRUCK AUT,-44.80\n22/10/2026,TAXI TIROL INNSBRUCK AUT,-16.50\n"), "statement")
            val tyrol = repo.saveTrip(Trip("", "Tyrol 2026", away, away.plusDays(4), 100000, "hotel:45000,food:15000"))
            repo.setTripPayments(listOf(repo.entries().first { it.description == "MADEUP AIRWAYS" }.id), tyrol, "")
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.session.reload() }
            compose.onNodeWithTag("spending list").performScrollToNode(androidx.compose.ui.test.hasText("1 trip"))
            compose.onNodeWithText("1 trip").performClick(); see("Tap a trip")
            compose.onAllNodesWithText("Tyrol 2026").onLast().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); see("WHAT IT WENT ON")
            shot("phone-trip", having = "WHAT IT WENT ON")
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); see("Tap a trip")
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); compose.waitForIdle()
            tap("Savings"); see("CURRENT SAVINGS")
            shot("phone-savings")
            tap("Budget"); see("OVER BUDGET") // the pace line under an over-spent budget
            shot("phone-budget")
            repo.add("Monzo", Csv.parse("Date,Description,Amount\n09/11/2026,SAM SAMPLE,24.00"), "statement") // a friend, for one of the cards
            // Invented gift cards, as a sync would bring them, and a bill paid by gift card waiting for its card.
            repo.saveBill(BillDraft("Morrisons", "2026-11-08", 1840, "gift",
                listOf(BillItem("Groceries", 1, 1840))))
            fun card(id: Char, date: String, desc: String, paid: Long, face: Long, label: String, uses: org.json.JSONArray) =
                org.json.JSONObject().put("id", id.toString().repeat(24)).put("date", date).put("description", desc)
                    .put("paid", paid).put("face", face).put("label", label).put("assumed", false).put("uses", uses)
            val argosUse = org.json.JSONObject().put("id", "e".repeat(24)).put("date", "2026-10-12").put("shop", "Kettle, Argos")
                .put("value", 2500L).put("cost", 2000L).put("unlink", false)
            repo.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray()).put("giftCards", org.json.JSONArray()
                .put(card('a', "2026-10-03", "VOUCHERSTORE", 4000, 5000, "Argos card", org.json.JSONArray().put(argosUse)))
                .put(card('b', "2026-11-02", "VOUCHERSTORE", 2400, 3000, "Morrisons card", org.json.JSONArray()))))
            InstrumentationRegistry.getInstrumentation().runOnMainSync { app.session.reload() }
            see("Gift cards"); compose.waitForIdle(); tap("Gift cards"); see("Yes, paid back")
            shot("phone-paid-back")
            compose.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText("Morrisons card"))
            compose.onAllNodes(hasScrollAction()).onLast().performTouchInput { swipeUp() }
            shot("phone-gifts")
            compose.onAllNodes(hasScrollAction()).onLast().performScrollToNode(hasText("Morrisons card"))
            compose.onAllNodesWithText("Not a gift card").onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick) // the Add button may cover it
            shot("phone-notgift", having = "Not a gift card?")
            tap("Cancel")
            compose.onAllNodesWithText("Morrisons", substring = false).onFirst().performClick()
            shot("phone-paidby", having = "Which card paid?")
            tap("Cancel")
            tab("Transactions")
            tap("Year")
            shot("phone-year")
            tap("Week")
            shot("phone-transactions")
            // A swiped row waits on its button.
            compose.onAllNodesWithText("COSTA COFFEE", substring = true).onFirst().performTouchInput {
                swipe(center, center + androidx.compose.ui.geometry.Offset(600f, 0f), 300) }
            compose.waitForIdle()
            shot("phone-swipe")
            compose.onAllNodesWithText("TFL", substring = true).onFirst().performClick()
            see("This is a gift card")
            shot("phone-payment", having = "This is a gift card")
            androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Calendar").performClick()
            shot("phone-calendar")
            compose.onNodeWithContentDescription("Calendar").performClick() // Add is hidden while it is open
            compose.waitForIdle()
            compose.onNodeWithContentDescription("Add a payment").performClick()
            see("Take bill photo"); shot("phone-add-choice", having = "Take bill photo"); tap("Type it in")
            see("Amount debited")
            for (k in listOf("1", "2", ".", "5", "0")) compose.onAllNodesWithText(k).onLast().performClick()
            shot("phone-add")
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            tab("Accounts")
            shot("phone-accounts")
            // An opened credit card, and the box for what is owed on it.
            compose.onNodeWithTag("accounts list").performScrollToNode(hasText("HSBC Rewards credit card"))
            compose.onAllNodesWithText("HSBC Rewards credit card").onFirst().performClick()
            compose.waitForIdle()
            compose.onNodeWithTag("accounts list").performScrollToNode(hasText("HSBC Rewards credit card"))
            shot("phone-card-open")
            tap("Set amount owed"); see("Amount owed")
            shot("phone-card-owed", having = "owed")
            tap("Cancel")
            // An invented conversation, with no service behind it.
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                app.session.cloud.save(CloudChoice(Provider.ANTHROPIC, "made-up-key-0123456789", "claude-example", true, true))
                app.session.cloud.talk += listOf(Said(true, "What did I spend on groceries in November?"),
                    Said(false, "You spent £312.40 on groceries in November, across nine payments.", listOf("spending_total")),
                    Said(true, "Set a groceries budget of £300, every month"),
                    Said(false, "Done. Your groceries budget is £300 a month.", listOf("add_budget"), listOf("Groceries budget: £300.00 a month, Dec 2026 to Nov 2027")))
            }
            tab("Ask"); see("Saved. Groceries"); shot("phone-ask")
            tab("Settings")
            shot("phone-settings")
            compose.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToNode(hasText("Statements are never sent", substring = true)); shot("phone-cloud")
        } finally {
            scenario.close()
            reset()
        }
    }

    private val day = DateTimeFormatter.ofPattern("dd/MM/yyyy")
    private fun line(b: StringBuilder, d: LocalDate, what: String, pence: Long) {
        b.append(d.format(day)).append(',').append(what).append(',')
            .append(if (pence < 0) "-" else "").append(kotlin.math.abs(pence) / 100).append('.')
            .append(String.format(java.util.Locale.UK, "%02d", kotlin.math.abs(pence) % 100)).append('\n')
    }

    private val months = listOf(YearMonth.of(2026, 9), YearMonth.of(2026, 10), YearMonth.of(2026, 11))

    private fun current() = StringBuilder("Date,Description,Amount\n").also { b ->
        val r = Random(3)
        for (m in months) {
            line(b, m.atDay(25), "ACME LTD SALARY", 285000)
            line(b, m.atDay(1), "RENT LANDLORD SO", -95000)
            line(b, m.atDay(2), "COUNCIL TAX", -15400)
            line(b, m.atDay(3), "OCTOPUS ENERGY", -(7800L + r.nextInt(2500)))
            line(b, m.atDay(5), "EE LIMITED", -2000)
            line(b, m.atDay(8), "NETFLIX.COM", -1099)
            line(b, m.atDay(9), "TO SAVINGS ACCOUNT", if (m.monthValue == 9) 15000L else -(20000L + 2500 * m.monthValue % 10000))
            line(b, m.atDay(12), "PUREGYM", -2499)
        }
    }.toString()

    private fun card() = StringBuilder("Date,Description,Amount\n").also { b ->
        val r = Random(5)
        val shops = listOf("TESCO STORES", "SAINSBURYS S/MKTS", "LIDL GB", "ALDI STORES")
        val eating = listOf("DELIVEROO", "PRET A MANGER", "NANDOS", "COSTA COFFEE")
        for (m in months) for (week in 0 until 4) {
            val d = m.atDay(3 + week * 7)
            line(b, d, shops[r.nextInt(shops.size)], -(1800L + r.nextInt(4200)))
            line(b, d.plusDays(2), eating[r.nextInt(eating.size)], -(1900L + r.nextInt(3200)))
            line(b, d.plusDays(4), "TFL TRAVEL CH", -(280L + r.nextInt(900)))
            if (week == 2) line(b, d.plusDays(1), "AMAZON.CO.UK MARKETPLACE", -(1500L + r.nextInt(5000)))
        }
    }.toString()
}
