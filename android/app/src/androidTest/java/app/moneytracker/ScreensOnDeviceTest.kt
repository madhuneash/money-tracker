package app.moneytracker

import app.moneytracker.core.Money
import app.moneytracker.core.Trip
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.data.Repository
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Uses the app as a person would, from first start: choose a PIN, add a cash payment, look at every
 * tab, lock and unlock, then erase everything. Made-up data only.
 */
@RunWith(AndroidJUnit4::class)
class ScreensOnDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val app = context.applicationContext as MoneyTrackerApp
    private var scenario: ActivityScenario<MainActivity>? = null

    @Before fun freshStart() {
        reset()
        scenario = ActivityScenario.launch(MainActivity::class.java)
    }

    @After fun tidy() {
        scenario?.close()
        reset()
    }

    private fun reset() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync { app.session.lock() }
        Repository.delete(context)
        app.session.vault.destroy()
        File(context.filesDir, "test-fail-keys").delete()
    }

    private fun see(text: String, timeout: Long = 10_000) {
        compose.waitUntil(timeout) { compose.onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    }

    /** Brought and carried forward are at the end of the page, under the chart and the categories. */
    private fun monthFigures() {
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("spending list")
            .performScrollToNode(androidx.compose.ui.test.hasText("CARRIED FORWARD")) }.isSuccess }
        see("CARRIED FORWARD")
        compose.onNodeWithTag("spending list").performScrollToIndex(0)
        // Pulled down, as a person would: that is what brings the Add button back.
        compose.onNodeWithTag("spending list").performTouchInput { swipeDown() }
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    /** Save is beside the keypad, which waits while the phone's keyboard is open: closes that first. */
    private fun save() {
        compose.waitUntil(20_000) {
            scenario!!.onActivity { it.window.insetsController?.hide(android.view.WindowInsets.Type.ime()) }
            compose.onAllNodesWithText("Save").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitForIdle()
        tap("Save")
    }

    private fun tap(text: String) = compose.onAllNodesWithText(text).onFirst().performClick()

    // Only choosing a new PIN needs Next; typing it again, and unlocking, finish on the last digit.
    private fun pin(digits: String) {
        for (d in digits) tap(d.toString())
        if (compose.onAllNodesWithText("Next").fetchSemanticsNodes().isNotEmpty()) tap("Next")
    }

    @Test fun firstStartToErase() {
        // ---- choosing a PIN
        see("Choose a PIN")
        pin("123")
        see("Use at least 6 digits.")
        pin("135792")
        see("Enter it again")
        pin("654321")
        see("The PINs did not match")
        see("Choose a PIN")
        pin("135792")
        see("Enter it again")
        pin("135792")
        compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isNotEmpty() }

        see("Import your first statement")

        // ---- a cash payment typed in, during a trip
        val session = (androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>() as MoneyTrackerApp).session
        val main = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val today = java.time.LocalDate.now()
        val trip = session.repo!!.saveTrip(Trip("", "Madeup trip", today.minusDays(1), today.plusDays(1)))
        main.runOnMainSync { session.reload() }
        compose.onNodeWithContentDescription("Add a payment").performClick()
        see("Take bill photo"); see("Choose bill photos")
        see("Type it in"); tap("Type it in")
        see("Amount debited")
        for (k in listOf("1", "2", ".", "5", "0")) compose.onAllNodesWithText(k).onLast().performClick()
        tap("Save")
        see("Choose a category.")
        tap("Groceries")
        compose.onNodeWithText("e.g. Corner shop", substring = true).performTextInput("Market stall")
        save()
        see("Is this part of Madeup trip?")
        assertEquals("asked, not assumed", 0, session.trips.single().payments.size)
        tap("Yes, add it")
        compose.waitUntil(5_000) { session.trips.single().payments.size == 1 }
        // Opens on the chart; the typed payment is on the Transactions tab, on its day.
        compose.onNodeWithContentDescription("Transactions").performClick()
        see("Market stall")
        see("12.50")
        compose.onAllNodesWithText("Market stall").onFirst().performClick()
        see("Part of a trip")
        compose.onNodeWithTag("trip switch", useUnmergedTree = true).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.waitUntil(5_000) { session.trips.single().payments.isEmpty() }
        main.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK); compose.waitForIdle()
        session.repo!!.removeTrip(trip)
        main.runOnMainSync { session.reload() }

        // ---- swiping a payment only shows a button; the button asks; then Undo takes back either
        fun payments(n: Int) = compose.waitUntil(10_000) { compose.onAllNodesWithText("Market stall").fetchSemanticsNodes().size == n }
        fun slide(right: Boolean) = compose.onAllNodesWithText("Market stall").onFirst().performTouchInput {
            val far = 700f
            if (right) swipe(center, center + androidx.compose.ui.geometry.Offset(far, 0f), 300)
            else swipe(center, center - androidx.compose.ui.geometry.Offset(far, 0f), 300)
        }
        payments(1)
        slide(right = true)
        see("Copy")
        payments(1)
        tap("Copy")
        see("Copy this payment to today?")
        tap("Cancel")
        payments(1)
        slide(right = true)
        tap("Copy")
        tap("Yes, copy")
        see("Copied to today")
        payments(2)
        tap("Undo")
        payments(1)
        slide(right = false)
        see("Delete")
        payments(1)
        tap("Delete")
        see("Delete this payment?")
        tap("Yes, delete")
        payments(0)
        tap("Undo")
        payments(1)

        // ---- the calendar hides the Add button, so its last days can be reached
        compose.onNodeWithContentDescription("Calendar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithContentDescription("Calendar").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isNotEmpty() }

        // ---- every tab opens
        for (tab in listOf("Stats", "Accounts", "Ask", "Transactions")) {
            compose.onNodeWithContentDescription(tab).performClick()
            compose.waitForIdle()
        }
        // Settings is behind the gear, with a way back; the eye hides amounts and shows them again.
        compose.onNodeWithContentDescription("Settings").performClick()
        see("Change PIN")
        compose.onNodeWithContentDescription("Back").performClick()
        see("CREDITS")
        compose.onNodeWithContentDescription("Hide amounts").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(Money.DOTS, substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithContentDescription("Show amounts").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText(Money.DOTS, substring = true).fetchSemanticsNodes().isEmpty() }
        // The bell opens the notification centre.
        compose.onNodeWithContentDescription("Notifications").performClick()
        see("Notifications")
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Stats").performClick()
        monthFigures() // the credits and debits row is on Transactions now

        // ---- a category with two payments opens on the chart to list them
        compose.onNodeWithContentDescription("Add a payment").performClick()
        see("Type it in"); tap("Type it in")
        see("Amount debited")
        compose.onAllNodesWithText("3").onLast().performClick()
        tap("Save")
        see("Choose a category.")
        compose.onAllNodesWithText("Groceries").onLast().performClick() // the add screen is drawn over the chart
        compose.onNodeWithText("e.g. Corner shop", substring = true).performTextInput("Village shop")
        save()
        val groceries = androidx.compose.ui.test.hasContentDescription("Show Groceries payments")
        compose.waitUntil(10_000) { runCatching { compose.onNodeWithTag("spending list").performScrollToNode(groceries) }.isSuccess }
        // A little further, clear of the Add button, and once the Saved message above it has gone.
        compose.waitUntil(90_000) { compose.onAllNodesWithText("Saved.").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithTag("spending list").performTouchInput { swipe(center, center - androidx.compose.ui.geometry.Offset(0f, 300f), 400) }
        compose.waitForIdle()
        see("2 payments")
        compose.onNodeWithContentDescription("Show Groceries payments").performClick()
        see("Village shop")
        see("Market stall")
        compose.onNodeWithContentDescription("Hide Groceries payments").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Village shop").fetchSemanticsNodes().isEmpty() }

        // ---- swiping moves one month each time, as far as you like, both ways
        val now = java.time.YearMonth.now()
        fun name(m: java.time.YearMonth) = m.month.getDisplayName(java.time.format.TextStyle.FULL, java.util.Locale.UK)
        fun swipe(times: Int, back: Boolean) = repeat(times) {
            compose.onNodeWithTag("month swipe").performTouchInput { if (back) swipeRight() else swipeLeft() }
            compose.waitForIdle()
        }
        swipe(3, back = true)
        see(name(now.minusMonths(3)))
        swipe(5, back = false)
        see(name(now.plusMonths(2)))
        swipe(2, back = true)
        see(name(now))
        // ---- gift cards: none yet, and nothing about a laptop on a phone that has none
        compose.onAllNodesWithText("Gift cards").onFirst().performClick()
        see("No gift cards here yet")
        compose.onAllNodesWithText("Nothing waiting to sync").fetchSemanticsNodes().let { assertTrue("no sync without a laptop", it.isEmpty()) }
        compose.onAllNodesWithText("Ask").fetchSemanticsNodes().let { assertTrue("no Ask tab", it.isEmpty()) }
        // Back to Spending, the first of the Stats tab's own tabs.
        tap("Spending")
        monthFigures()
        compose.onNodeWithContentDescription("Accounts").performClick()
        see("Bill photos")
        compose.onNodeWithContentDescription("Settings").performClick()
        see("Change PIN")
        compose.onNodeWithContentDescription("Back").performClick()

        // ---- a new subcategory of Bills, made while adding a payment
        compose.onNodeWithContentDescription("Transactions").performClick()
        compose.onNodeWithContentDescription("Add a payment").performClick()
        see("Type it in"); tap("Type it in")
        see("Amount debited")
        compose.onAllNodesWithText("4").onLast().performClick()
        compose.onNodeWithTag("new category").performScrollTo().performTextInput("Gym membership")
        compose.onNodeWithText("On its own").performScrollTo().performClick()
        tap("Under Bills")
        compose.onNodeWithText("Add").performScrollTo().performClick()
        compose.onNodeWithText("e.g. Corner shop", substring = true).performScrollTo().performTextInput("Leisure centre")
        save()
        compose.onNodeWithContentDescription("Transactions").performClick()
        see("Leisure centre")
        tap("Leisure centre")
        see("Kinds of Bills") // its subcategories are listed under it: Electricity, Gas... and the new one
        see("Gym membership")
        // ---- the sheet closes when its handle is dragged down
        compose.onNodeWithTag("sheet handle", useUnmergedTree = true).performTouchInput { swipeDown(startY = centerY, endY = centerY + 700f) }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("Also move similar payments", substring = true).fetchSemanticsNodes().isEmpty() }

        // ---- deleting the typed payment
        compose.onNodeWithContentDescription("Transactions").performClick()
        tap("Market stall")
        see("Delete this payment")
        compose.onNodeWithText("Delete this payment").performScrollTo().performClick() // below the categories
        see("Delete this payment?")
        tap("Yes, delete")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Market stall").fetchSemanticsNodes().isEmpty() }

        // ---- locking and unlocking
        compose.onNodeWithContentDescription("Settings").performClick()
        tap("Lock now")
        see("Enter your PIN")
        pin("999999")
        see("Wrong PIN", 15_000)
        pin("135792")
        compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isNotEmpty() }

        // ---- after an update the PIN's length is not known yet: it still opens on the last digit, with no OK
        InstrumentationRegistry.getInstrumentation().runOnMainSync { app.session.lock() }
        context.getSharedPreferences("vault", android.content.Context.MODE_PRIVATE).edit().remove("pin_length").commit()
        see("Enter your PIN")
        scenario!!.recreate()
        see("Enter your PIN")
        check(compose.onAllNodesWithText("OK").fetchSemanticsNodes().isEmpty()) { "an OK button is back" }
        pin("135792")
        compose.waitUntil(20_000) { compose.onAllNodesWithContentDescription("Add a payment").fetchSemanticsNodes().isNotEmpty() }

        // ---- Settings offers a backup, and no longer a way to erase everything
        compose.onNodeWithContentDescription("Settings").performClick()
        compose.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Back up everything"))
        check(compose.onAllNodesWithText("Erase everything").fetchSemanticsNodes().isEmpty()) { "Erase everything is back" }
        tap("Back up everything")
        see("Choose where")
        tap("Cancel")
        InstrumentationRegistry.getInstrumentation().runOnMainSync { app.session.eraseAll() }
        see("Restore a backup")

        // ---- a longer PIN of unknown length: its digits count as one try, however many are checked
        val vault = app.session.vault
        val prefs = context.getSharedPreferences("vault", android.content.Context.MODE_PRIVATE)
        vault.create("12345678".toCharArray())
        prefs.edit().remove("pin_length").commit()
        fun left(r: app.moneytracker.security.Vault.PinResult) = (r as app.moneytracker.security.Vault.PinResult.Wrong).triesBeforeLockout
        check(left(vault.unlock("123456".toCharArray())) == 4)
        check(left(vault.unlock("1234567".toCharArray(), carriesOn = true)) == 4)
        check(vault.unlock("12345678".toCharArray(), carriesOn = true) is app.moneytracker.security.Vault.PinResult.Unlocked)
        check(vault.pinLength == 8)
    }
}
