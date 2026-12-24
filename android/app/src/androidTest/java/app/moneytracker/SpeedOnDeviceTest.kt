package app.moneytracker

import android.util.Log
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.core.Csv
import app.moneytracker.data.Repository
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.time.LocalDate

/**
 * How long the app takes with years of payments, invented ones. Skipped unless run with the argument speed=true; the
 * times are written to the log under "Speed". Like every device test it erases the app's data: emulator only.
 */
@RunWith(AndroidJUnit4::class)
class SpeedOnDeviceTest {
    @get:org.junit.Rule val compose = createEmptyComposeRule()
    private val tools = InstrumentationRegistry.getInstrumentation()
    private val app = tools.targetContext.applicationContext as MoneyTrackerApp

    private fun reset() {
        tools.runOnMainSync { app.session.lock() }
        Repository.delete(tools.targetContext)
        app.session.vault.destroy()
    }

    /** The middle of five goes, in milliseconds. */
    private fun time(what: String, work: () -> Unit) {
        val ms = List(5) { val t = System.nanoTime(); work(); (System.nanoTime() - t) / 1_000_000 }
        Log.i("Speed", "$what: ${ms.sorted()[2]} ms (${ms.joinToString()})")
    }

    @Test fun yearsOfPayments() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("speed") == "true")
        reset()
        val scenario = ActivityScenario.launch(MainActivity::class.java)
        try {
            compose.waitUntil(10_000) { compose.onAllNodesWithText("Choose a PIN").fetchSemanticsNodes().isNotEmpty() }
            repeat(2) {
                for (d in "123456") compose.onAllNodesWithText(d.toString()).onFirst().performClick()
                if (it == 0) compose.onNodeWithText("Next").performClick()
                compose.waitForIdle()
            }
            compose.waitUntil(20_000) { app.session.repo != null }
            val repo = app.session.repo!!
            val today = LocalDate.now()
            val shops = listOf("TESCO STORES", "COSTA COFFEE", "TFL TRAVEL CH", "AMAZON.CO.UK", "CORNER CAFFE", "BOOTS", "SHELL", "A PERSON")
            for ((n, account) in listOf("Monzo", "HSBC Rewards credit card").withIndex())
                repo.add(account, Csv.parse("Date,Description,Amount\n" + (0 until 1000).joinToString("\n") {
                    "${today.minusDays(it * 2L / 3)},${shops[(it + n) % shops.size]} ${it % 40},-${1 + it % 90}.${10 + it % 80}" }), "statement")
            repo.mergeFromLaptop(org.json.JSONObject().put("transactions", org.json.JSONArray((0 until 60).map {
                org.json.JSONObject().put("id", "%024x".format(it + 5000)).put("date", today.minusDays(it * 9L).toString()).put("account", Repository.GIFT_ACCOUNT)
                    .put("description", "Boots").put("pence", -(500L + it)).put("category", "Health").put("manual", true) }))
                .put("giftCards", org.json.JSONArray((0 until 140).map {
                    org.json.JSONObject().put("id", "%024x".format(it + 1)).put("date", today.minusDays(it * 4L).toString()).put("description", "VOUCHERSTORE").put("paid", 8000L)
                        .put("face", 10000L).put("label", "").put("assumed", true).put("uses", org.json.JSONArray()) })))
            Log.i("Speed", "payments: ${repo.entries().size}, gift cards: ${repo.giftCards().size}")

            time("read payments") { repo.entries() }
            time("read gift cards") { repo.giftCards() }
            time("work out bills paid two ways") { repo.giftParts() }
            time("everything read again after a change") { tools.runOnMainSync { app.session.reload() } }
            compose.waitForIdle()
            fun tab(name: String) { compose.onNodeWithContentDescription(name).performClick(); compose.waitForIdle() }
            time("Stats and back to Transactions") { tab("Stats"); tab("Transactions") }
            compose.onNodeWithContentDescription("Search").performClick()
            compose.onNodeWithText("Search all payments").performTextInput("c")
            time("one more letter in the search") {
                compose.onNode(hasSetTextAction()).performTextReplacement("caf"); compose.waitForIdle()
                compose.onNode(hasSetTextAction()).performTextReplacement("ca"); compose.waitForIdle()
            }
            compose.onNodeWithContentDescription("Search").performClick()
            tab("Stats")
            time("open Gift cards") {
                compose.onAllNodesWithText("Gift cards").onFirst().performClick(); compose.waitForIdle()
                compose.onAllNodesWithText("Spending").onFirst().performClick(); compose.waitForIdle()
            }
            compose.onAllNodesWithText("Gift cards").onFirst().performClick(); compose.waitForIdle()
            time("scroll through the cards") { compose.onAllNodes(hasScrollAction()).onLast().performTouchInput { swipeUp() }; compose.waitForIdle() }
        } finally {
            scenario.close()
            reset()
        }
    }
}
