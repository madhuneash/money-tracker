package app.moneytracker

import app.moneytracker.core.Categories
import app.moneytracker.core.Entry
import app.moneytracker.core.Ledger
import app.moneytracker.core.Money
import app.moneytracker.core.Opening
import app.moneytracker.core.Quick
import app.moneytracker.ui.Calculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

class QuickTest {
    @Test fun shorthandFindsTheAmountAtEitherEnd() {
        assertEquals(Quick.Typed(45000, "Dinner"), Quick.parse("450 Dinner"))
        assertEquals(Quick.Typed(450, "Dinner out"), Quick.parse("Dinner out 4.50"))
        assertEquals(Quick.Typed(1250, "coffee"), Quick.parse("£12.50 coffee"))
        assertEquals(Quick.Typed(1250, "chai"), Quick.parse("12,50 chai"))
        assertEquals(Quick.Typed(null, "Corner shop"), Quick.parse("  Corner   shop "))
        // A shop with a number in its name is left alone.
        assertEquals(Quick.Typed(null, "7-Eleven"), Quick.parse("7-Eleven"))
        assertEquals(Quick.Typed(null, ""), Quick.parse(""))
        assertEquals(Quick.Typed(300, ""), Quick.parse("3"))
    }

    @Test fun paymentsWithoutACategoryAreGroupedByPayee() {
        fun e(id: String, day: Int, what: String, pence: Long, category: String = Categories.OTHER) =
            Entry(id, LocalDate.of(2026, 5, day), "Monzo", what, pence, category)
        val groups = Quick.unsorted(listOf(e("1", 2, "CORNER CAFFE 0123 BATH", -500), e("2", 9, "CORNER CAFFE 0456 YORK", -700),
            e("3", 3, "BIG TICKET", -9000), e("4", 4, "TESCO STORES", -100, "Groceries"), e("5", 5, "12345", -50)))
        assertEquals("the most money first", listOf(-9000L, -1200L, -50L), groups.map { it.pence })
        assertEquals("newest first", listOf("2", "1"), groups[1].payments.map { it.id })
        assertEquals("corner caffe", groups[1].key)
        assertEquals("nothing a rule could look for", "", groups[2].key)
    }

    @Test fun aBackupIsSuggestedMonthlyAndCanBePutOff() {
        val today = LocalDate.of(2026, 12, 24)
        assertTrue(Quick.backupDue(200, null, null, today))
        assertTrue("too little to lose yet", !Quick.backupDue(5, null, null, today))
        assertTrue(!Quick.backupDue(200, today.minusDays(30), null, today))
        assertTrue(Quick.backupDue(200, today.minusDays(31), null, today))
        assertTrue(!Quick.backupDue(200, null, today.plusDays(1), today))
        assertTrue(Quick.backupDue(200, null, today, today))
    }

    @Test fun paceComparesSpendingWithTheMonthGone() {
        val dec = YearMonth.of(2026, 12) // 31 days
        val day10 = LocalDate.of(2026, 12, 10)
        // £310 budget: £100 expected by the 10th.
        assertEquals(Quick.Pace.ON_PACE, Quick.velocity(9_000, 31_000, dec, day10).pace)
        assertEquals(-1_000L, Quick.velocity(9_000, 31_000, dec, day10).difference)
        assertEquals(Quick.Pace.A_LITTLE_OVER, Quick.velocity(11_000, 31_000, dec, day10).pace)
        assertEquals(Quick.Pace.OVER, Quick.velocity(12_000, 31_000, dec, day10).pace)
        // Over the budget itself is over, whatever the day.
        assertEquals(Quick.Pace.OVER, Quick.velocity(31_001, 31_000, dec, LocalDate.of(2026, 12, 31)).pace)
        // A past month counts in full; a future one has nothing expected yet.
        assertEquals(31_000L, Quick.velocity(20_000, 31_000, dec, LocalDate.of(2027, 1, 5)).expected)
        assertEquals(0L, Quick.velocity(0, 31_000, dec, LocalDate.of(2026, 11, 5)).expected)
    }

    @Test fun ledgerHeadersNameTodayAndYesterday() {
        val today = LocalDate.of(2026, 12, 21)
        assertEquals("TODAY", Quick.dayLabel(today, today))
        assertEquals("YESTERDAY", Quick.dayLabel(today.minusDays(1), today))
        assertEquals("MON 14 DEC", Quick.dayLabel(LocalDate.of(2026, 12, 14), today))
        assertEquals("another year is named", "SUN 14 DEC 2025", Quick.dayLabel(LocalDate.of(2025, 12, 14), today))
    }

    private fun e(id: String, d: String, what: String, p: Long, c: String = "Bills") = Entry(id, LocalDate.parse(d), "Monzo", what, p, c)

    @Test fun regularPayeesComeRoundInThreeMonths() {
        val list = listOf(
            e("1", "2026-09-01", "NETFLIX 1234", -1099), e("2", "2026-10-01", "NETFLIX 5678", -1099), e("3", "2026-11-01", "NETFLIX", -1299),
            e("4", "2026-10-03", "CORNER SHOP", -500), e("5", "2026-11-03", "CORNER SHOP", -700),
            e("6", "2026-09-05", "TO SAVINGS", -10000, Categories.TRANSFER), e("7", "2026-10-05", "TO SAVINGS", -10000, Categories.TRANSFER),
            e("8", "2026-11-05", "TO SAVINGS", -10000, Categories.TRANSFER),
            e("9", "2026-09-25", "ACME SALARY", 250000, Categories.INCOME), e("10", "2026-10-25", "ACME SALARY", 250000, Categories.INCOME),
            e("11", "2026-11-25", "ACME SALARY", 250000, Categories.INCOME))
        assertEquals(setOf("NETFLIX"), Quick.regularPayees(list))
    }

    @Test fun privacyMasksAmountsButNotWhatIsShared() {
        try {
            Money.hidden = true
            assertTrue(Money.format(1250).endsWith(Money.DOTS))
            assertEquals("£12.50", Money.format(1250, reveal = true))
        } finally { Money.hidden = false }
        assertEquals("£12.50", Money.format(1250))
    }

    /** A point typed into an amount takes the place of the one already there. */
    @Test fun oneDecimalPointInAnAmount() {
        assertEquals("1.25", Money.typed("12.50", "1.2.50"))
        assertEquals("2.50", Money.typed("2.50", "2..50"))
        assertEquals("250.", Money.typed("2.50", "2.50."))
        assertEquals("3.5", Money.typed("3.", "3.5"))
        assertEquals("3.45", Money.typed("3.45", "3.456"))
        assertEquals("0.", Money.typed("", "."))
        assertEquals("4.99", Money.typed("4", "4,99"))
        assertEquals("", Money.typed("4", ""))
        assertEquals("1234.50", Money.plain(123450))
    }

    /** Day by day skips the days with no payments, and stops at the first and last. */
    @Test fun dayViewSkipsEmptyDays() {
        val list = listOf(e("a", "2026-12-01", "X", -100, "Bills"), e("b", "2026-12-09", "Y", -100, "Bills"))
        val first = LocalDate.of(2026, 12, 1)
        assertEquals(LocalDate.of(2026, 12, 9), Ledger.nextActiveDay(list, first, 1))
        assertEquals(first, Ledger.nextActiveDay(list, LocalDate.of(2026, 12, 9), -1))
        assertEquals(first, Ledger.nextActiveDay(list, LocalDate.of(2026, 12, 5), -1))
        assertNull(Ledger.nextActiveDay(list, first, -1))
        assertNull(Ledger.nextActiveDay(list, LocalDate.of(2026, 12, 9), 1))
    }

    /** A card's balance is what is owed: buying adds to it, repaying takes it down, and its limit is never money. */
    @Test fun creditCardIsADebtAndItsLimitIsNotMoney() {
        val card = "HSBC Rewards credit card"
        val list = listOf(e("a", "2026-10-01", "SALARY", 100000, "Income"),
            e("b", "2026-10-05", "SHOP", -30000, "Groceries").copy(account = card),
            e("c", "2026-10-20", "HSBC CARD PYMT", -20000, "Transfer"),
            e("d", "2026-10-21", "PAYMENT RECEIVED", 20000, "Transfer").copy(account = card))
        val end = LocalDate.of(2026, 10, 31)
        assertEquals(Ledger.Standing(80000, -10000, 0), Ledger.standing(list, end))
        assertEquals("the repayment only moves money: income less what was bought", 70000L, Ledger.balanceAt(list, end))
        val limit = Opening(card, LocalDate.of(2026, 10, 5), 600000)
        assertEquals("a credit limit adds nothing", 70000L, Ledger.balanceAt(list, end, listOf(limit)))
        assertEquals(70000L, Ledger.broughtForward(list, java.time.YearMonth.of(2026, 11), listOf(limit)))
        // The statement says 150.00 is owed: 50.00 was owed before the first payment imported.
        val owed = Ledger.openingFor(list, listOf(limit), card, end, -15000)
        assertEquals(Opening(card, LocalDate.of(2026, 10, 5), -5000), owed)
        assertEquals(Ledger.Standing(80000, -15000, 0), Ledger.standing(list, end, listOf(owed)))
        assertEquals(65000L, Ledger.balanceAt(list, end, listOf(owed)))
    }

    /** An account with no starting balance counts from zero; giving its balance on a day puts that right. */
    @Test fun settingABalanceCorrectsBroughtForward() {
        val list = listOf(e("a", "2026-10-05", "SALARY", 200000, "Income"), e("b", "2026-10-20", "RENT", -150000, "Bills"),
            e("c", "2026-11-10", "SHOP", -10000, "Groceries"))
        val account = list[0].account
        val nov = java.time.YearMonth.of(2026, 11)
        assertEquals(50000L, Ledger.broughtForward(list, nov))
        val held = LocalDate.of(2026, 11, 10)
        val o = Ledger.openingFor(list, emptyList(), account, held, 120000) // the bank said 1,200.00 that day
        assertEquals(Opening(account, LocalDate.of(2026, 10, 5), 80000), o)
        assertEquals(120000L, Ledger.balanceAt(list, held, listOf(o)))
        assertEquals(130000L, Ledger.broughtForward(list, nov, listOf(o)))
        // Set again: dated earlier, so it wins over the first on both devices.
        val again = Ledger.openingFor(list, listOf(o), account, held, 100000)
        assertEquals(Opening(account, LocalDate.of(2026, 10, 4), 60000), again)
    }

    @Test fun calculatorDivides() {
        assertEquals(1250L, Calculator.evaluate("50÷4"))
        assertEquals(1000L, Calculator.evaluate("30÷3"))
        assertEquals(1500L, Calculator.evaluate("10+20÷4"))
        assertEquals(333L, Calculator.evaluate("10÷3"))
        assertNull(Calculator.evaluate("5÷0"))
        assertEquals("10÷", Calculator.press("10÷", "×"))
        assertEquals("10÷", Calculator.press("10", "÷"))
    }
}
