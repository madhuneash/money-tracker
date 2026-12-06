package app.moneytracker

import app.moneytracker.core.Bills
import app.moneytracker.core.TextLine
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

/** The laptop's made-up bills, so both apps read them the same way. */
class BillsTest {
    private val today = LocalDate.parse("2026-12-05")
    private fun names(items: List<app.moneytracker.core.BillItem>) = items.map { "${it.name} ${it.quantity} ${it.pence}" }

    @Test fun quantityLine() {
        val b = Bills.parse(listOf(TextLine(10, 5, "Yoghurt"), TextLine(12, 300, "£3.OO"),
            TextLine(50, 5, "2 x 1.50"), TextLine(50, 300, "3.00"), TextLine(90, 5, "Subtotal"), TextLine(90, 300, "3.00")), today)
        assertEquals(1, b.items.size)
        assertEquals(2, b.items[0].quantity)
    }

    @Test fun tillWithBrokenPrices() {
        val pieces = listOf(listOf("415", "42", "Plums 0080111"), listOf("415", "597", "0.99 A"), listOf("448", "118", "Fruit Reward"),
            listOf("445", "614", "-0.99"), listOf("475", "41", "Frozen Prawns2"), listOf("477", "380", "x"), listOf("475", "411", "Q. 89"),
            listOf("475", "597", "5."), listOf("475", "628", "78 A"), listOf("505", "42", "Berry Mix"), listOf("505", "597", "2."),
            listOf("505", "628", "99 A"), listOf("535", "40", "Milk 4PT"), listOf("535", "598", "1."), listOf("535", "628", "55 A"),
            listOf("744", "41", "Garlic 0082999"), listOf("745", "350", "2"), listOf("747", "380", "x"), listOf("752", "446", ". 37"),
            listOf("745", "597", "0."), listOf("745", "628", "74 A"), listOf("775", "40", "Melon 0080222"), listOf("775", "597", "5."),
            listOf("775", "628", "72 A"), listOf("805", "72", "5.252 kg @ El .09/kg"), listOf("865", "40", "TOTAL"),
            listOf("865", "581", "16.78"), listOf("1046", "40", "TRNS NO: 05/02/78"), listOf("985", "41", "Date: 07/06/25"))
        val b = Bills.parse(pieces.map { TextLine(it[0].toInt(), it[1].toInt(), it[2]) }, today)
        assertEquals("2025-06-07", b.date)
        assertEquals(1678L, b.total)
        assertEquals(listOf("Plums 1 0", "Frozen Prawns 2 578", "Berry Mix 1 299", "Milk 4PT 1 155", "Garlic 2 74", "Melon 1 572"), names(b.items))
    }

    @Test fun tender() {
        assertEquals("card", Bills.parse(listOf(TextLine(10, 5, "TOTAL"), TextLine(10, 300, "5.00"), TextLine(50, 5, "Visa Debit")), today).tender)
        assertEquals("gift", Bills.parse(listOf(TextLine(10, 5, "TOTAL"), TextLine(10, 300, "5.00"),
            TextLine(50, 5, "Gift Card"), TextLine(50, 300, "5.00")), today).tender)
    }

    @Test fun pastedFromWebsite() {
        val b = Bills.fromText("""
            Lidl
            Plums 0080111	0.99 A
            Fruit Reward          -0.99
            Frozen Prawns 2 x £2.89   5.78 A
            Whole Milk
            1.55 A

            Melon 0080222 5.72 A
              5.252 kg @ £1.09/kg
            TOTAL   13.05
            CARD   13.05
            Date: 07/06/25   Time: 08:57:16
            Visa Debit
        """.trimIndent())
        assertEquals("Lidl", b.shop)
        assertEquals("2025-06-07", b.date)
        assertEquals(1305L, b.total)
        assertEquals("card", b.tender)
        assertEquals(listOf("Plums 1 0", "Frozen Prawns 2 578", "Whole Milk 1 155", "Melon 1 572"), names(b.items))
    }

    @Test fun statusBarCouponsAndQuantities() {
        val phone = Bills.fromText("22:59 Vo 4G vo R4G 1.38\nK/S 70 1.38\nSalmon Fillet E3.49 6.98 A\n15% off coupon -1.04\nTOTAL 5.94\n")
        assertEquals(1, phone.items.size)
        assertEquals("Salmon Fillet", phone.items[0].name)
        assertEquals(2, phone.items[0].quantity)
        assertEquals(594L, phone.items[0].pence)
        val merged = Bills.fromText("Oranges 008013 x El .39 4.17 A\nEasy Peelers3 x 2.97 A\nGyozas 2 X El .99 3.98 A\nTOTAL 11.12\n")
        assertEquals(listOf("Oranges 3", "Easy Peelers 3", "Gyozas 2"), merged.items.map { "${it.name} ${it.quantity}" })
    }

    @Test fun discounts() {
        val d = Bills.fromText("Lidl\nPizza 1.29 A\nFree Bakery Prize -1.29\nLoaf 1.09 A\nTOTAL 1.09\nDate: 24/02/26\nTOTAL DISCOUNT 1.29\n")
        assertEquals(109L, d.total)
        assertEquals(129L, d.items[0].saved)
        val ell = Bills.fromText("Lidl\nOranges 00804 x El .89 7.56 A\nGrapes 0080485 l. 89 A\nPrice Cut -0.50\nTOTAL 8.95\n23/02/26\n")
        assertEquals("Oranges", ell.items[0].name)
        assertEquals(4, ell.items[0].quantity)
        assertEquals(139L, ell.items[1].pence)
        assertEquals(50L, ell.items[1].saved)
    }
}
