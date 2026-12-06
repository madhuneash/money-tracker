package app.moneytracker

import app.moneytracker.core.Entry
import app.moneytracker.core.Ledger
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/** The app opens on a day and a month that have payments, not on an empty today. */
class OpeningViewTest {
    private val today = LocalDate.of(2026, 12, 5)
    private fun on(day: String) = Entry(day, LocalDate.parse(day), "Monzo", "X", -100, "Groceries")

    @Test fun day() {
        assertEquals(today, Ledger.lastActiveDay(emptyList(), today))
        assertEquals(today, Ledger.lastActiveDay(listOf(on("2026-11-02"), on("2026-12-05")), today))
        assertEquals(LocalDate.of(2026, 11, 28), Ledger.lastActiveDay(listOf(on("2026-11-02"), on("2026-11-28")), today))
        assertEquals(LocalDate.of(2026, 11, 2), Ledger.lastActiveDay(listOf(on("2026-11-02"), on("2027-01-10")), today))
    }

    @Test fun month() {
        assertEquals(YearMonth.of(2026, 12), Ledger.lastActiveMonth(emptyList(), today))
        assertEquals(YearMonth.of(2026, 12), Ledger.lastActiveMonth(listOf(on("2026-10-02"), on("2026-12-01")), today))
        assertEquals(YearMonth.of(2026, 10), Ledger.lastActiveMonth(listOf(on("2026-10-02")), today))
    }
}

/** Payments listed under a category on the chart. */
class PaymentsInTest {
    private fun e(id: String, day: String, pence: Long, category: String) =
        Entry(id, java.time.LocalDate.parse(day), "Monzo", id, pence, category)

    @Test fun newestFirstAndOnlyThatCategory() {
        val list = listOf(e("a", "2026-11-02", -500, "Groceries"), e("b", "2026-11-20", -250, "Groceries"),
            e("c", "2026-11-10", -900, "Eating out"), e("d", "2026-11-15", 120, "Groceries"))
        assertEquals(listOf("b", "d", "a"), Ledger.paymentsIn(list, "Groceries").map { it.id })
    }
}

/** Money left at a month's end carries into the next, until spent, saved or sent to India. */
class CarryForwardTest {
    private fun e(day: String, pence: Long, category: String) =
        Entry(day + pence, java.time.LocalDate.parse(day), "Monzo", "X", pence, category)

    @Test fun salaryOnThe28thCarriesOn() {
        val list = listOf(e("2026-10-28", 300000, "Income"), e("2026-10-29", -10000, "Groceries"),
            e("2026-10-30", -40000, "Sent to India"), e("2026-10-31", -50000, "Savings"),
            e("2026-10-31", -20000, "Transfer"), // between own accounts: not counted
            e("2026-11-05", -140000, "Groceries"), e("2026-11-06", 8000, "Income"))
        assertEquals(0L, Ledger.broughtForward(list, YearMonth.of(2026, 10)))
        val brought = Ledger.broughtForward(list, YearMonth.of(2026, 11))
        assertEquals(200000L, brought)
        val nov = Ledger.totals(Ledger.within(list, LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30)))
        assertEquals(68000L, brought + nov.total) // carried into December
        assertEquals(50000L, Ledger.totals(list).saved)
    }

    /** Money already in an account when its statements begin counts from that statement's month on. */
    @Test fun openingBalancesStartTheCount() {
        val list = listOf(e("2026-10-03", -500000, "Bills"), e("2026-11-04", -100000, "Groceries"))
        val openings = listOf(app.moneytracker.core.Opening("HDFC savings", LocalDate.of(2026, 10, 3), 2000000),
            app.moneytracker.core.Opening("CUB savings", LocalDate.of(2026, 11, 20), 300000))
        assertEquals(0L, Ledger.broughtForward(list, YearMonth.of(2026, 9), openings))
        assertEquals(2000000L, Ledger.broughtForward(list, YearMonth.of(2026, 10), openings))
        assertEquals(1500000L + 300000L, Ledger.broughtForward(list, YearMonth.of(2026, 11), openings))
        assertEquals(1700000L, Ledger.broughtForward(list, YearMonth.of(2026, 12), openings))
        // The Transactions tab's balance: the same money, at the end of a given day.
        assertEquals(1500000L, Ledger.balanceAt(list, LocalDate.of(2026, 10, 31), openings))
        assertEquals(1700000L, Ledger.balanceAt(list, LocalDate.of(2026, 11, 30), openings))
        assertEquals(Ledger.broughtForward(list, YearMonth.of(2026, 12), openings), Ledger.balanceAt(list, LocalDate.of(2026, 11, 30), openings))
    }
}
