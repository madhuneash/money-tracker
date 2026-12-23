package app.moneytracker

import app.moneytracker.core.BillItem
import app.moneytracker.core.Orders
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDate

class OrdersTest {
    private fun paid(id: String, day: Int, pence: Long) = Orders.Paid(id, LocalDate.of(2026, 8, day), -pence)
    private fun joined(bills: List<Orders.Paid>, payments: List<Orders.Paid>) =
        Orders.joined(bills, payments).map { (p, b) -> p.id + "=" + b.joinToString("+") { it.id } }

    @Test fun billsChargedTogether() {
        val a = paid("a", 9, 4200); val b = paid("b", 9, 3500); val c = paid("c", 10, 900)
        assertEquals(listOf("p=a+b"), joined(listOf(a, b, c), listOf(paid("p", 11, 7700))))
        assertEquals(listOf("p=a+b+c"), joined(listOf(a, b, c), listOf(paid("p", 11, 8600))))
        assertEquals("too long after", emptyList<String>(), joined(listOf(a, b), listOf(paid("p", 14, 7700))))
        assertEquals("one bill alone is not several", emptyList<String>(), joined(listOf(a, b), listOf(paid("p", 11, 4200))))
        assertEquals("two payments fit", emptyList<String>(), joined(listOf(a, b), listOf(paid("p", 11, 7700), paid("q", 12, 7700))))
        assertEquals("two ways to add up", emptyList<String>(), joined(listOf(a, b, paid("d", 9, 3500)), listOf(paid("p", 11, 7700))))
    }

    @Test fun aBillAlreadyInside() {
        val there = listOf(BillItem("Lamp", 1, 500), BillItem("Bulb", 1, 200), BillItem("Bulb", 1, 200))
        assertTrue(Orders.holds(there, listOf(BillItem("BULB", 1, 200), BillItem("Bulb", 1, 200))))
        assertFalse(Orders.holds(there, listOf(BillItem("Lamp", 1, 500), BillItem("Lamp", 1, 500))))
        assertFalse(Orders.holds(there, emptyList()))
    }

    @Test fun datesInWords() {
        val days = listOf(LocalDate.of(2026, 7, 31), LocalDate.of(2026, 8, 1))
        assertEquals("ordered 31 Jul and 1 Aug", Orders.short(days))
        assertEquals("Ordered 31 July 2026 and 1 August 2026", Orders.long(days))
        for (typed in listOf("31 July", "31 jul", "2026-07-31")) assertTrue(typed, Orders.words(days).contains(typed, ignoreCase = true))
    }
}
