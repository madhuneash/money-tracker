package app.moneytracker

import app.moneytracker.core.Categories
import app.moneytracker.core.Entry
import app.moneytracker.core.Money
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
    }

    @Test fun regularPayeesComeRoundInThreeMonths() {
        fun e(id: String, d: String, what: String, p: Long, c: String = "Bills") = Entry(id, LocalDate.parse(d), "Monzo", what, p, c)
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
