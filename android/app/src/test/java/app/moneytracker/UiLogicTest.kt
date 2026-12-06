package app.moneytracker

import app.moneytracker.core.Entry
import app.moneytracker.ui.Calculator
import app.moneytracker.ui.laptop.Filter
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class UiLogicTest {
    @Test fun keypadSums() {
        assertEquals(1250L, Calculator.evaluate("12.5"))
        assertEquals(1500L, Calculator.evaluate("10+5"))
        assertEquals(2050L, Calculator.evaluate("3×5+5.5"))
        assertEquals(500L, Calculator.evaluate("10-2.5×2"))
        assertNull(Calculator.evaluate(""))
        // No double operators, one decimal point, two decimal places.
        assertEquals("10+", Calculator.press("10+", "×"))
        assertEquals("1.5", Calculator.press("1.5", "."))
        assertEquals("1.55", Calculator.press("1.55", "9"))
        assertEquals("", Calculator.press("", "+"))
    }

    @Test fun filterAppliedOnPhone() {
        fun e(day: String, desc: String, pence: Long, cat: String) = Entry(desc + day, LocalDate.parse(day), "Monzo", desc, pence, cat)
        val all = listOf(
            e("2026-11-02", "TESCO STORES", -4430, "Groceries"),
            e("2026-11-19", "ICELAND", -1275, "Groceries"),
            e("2026-10-03", "TESCO STORES", -1000, "Groceries"),
            e("2026-11-12", "DELIVEROO", -2450, "Eating out"),
            e("2026-11-01", "MADEUP EMPLOYER", 320000, "Income"),
            e("2026-11-20", "TRANSFER TO SAVER", -15000, "Transfer"),
        )
        // Org.json is part of Android; in plain unit tests the stub may not parse, so build the filter directly.
        val groceries = Filter(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"), listOf("Groceries"), emptyList(), emptyList(), false, "none")
        assertEquals(5705L, groceries.apply(all).total)
        val tesco = Filter(null, null, emptyList(), listOf("tesco"), emptyList(), false, "month")
        val a = tesco.apply(all)
        assertEquals(5430L, a.total)
        assertEquals(listOf("October 2026" to 1000L, "November 2026" to 4430L), a.groups)
        val income = Filter(LocalDate.parse("2026-11-01"), null, emptyList(), emptyList(), emptyList(), true, "none")
        assertEquals(320000L, income.apply(all).total)
        val spending = Filter(LocalDate.parse("2026-11-01"), LocalDate.parse("2026-11-30"), emptyList(), emptyList(), emptyList(), false, "category")
        assertEquals(listOf("Groceries" to 5705L, "Eating out" to 2450L), spending.apply(all).groups) // transfers left out
        @Suppress("UNUSED_VARIABLE") val unused = JSONObject::class
    }
}
