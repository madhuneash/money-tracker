package app.moneytracker

import app.moneytracker.core.BillDraft
import app.moneytracker.core.Invoice
import app.moneytracker.core.PdfWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** PDF bills. The laptop's LayoutTest reads the same made-up samples and must give the same answers. */
class InvoiceTest {
    @Test fun samplesReadAsOnTheLaptop() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/pdf-bills.txt") }.first { it.exists() }
        val parts = file.readText().split(Regex("(?m)^== ")).filter { it.isNotBlank() }
        assertEquals(15, parts.size)
        for (part in parts) {
            val (name, expected, page) = part.split(Regex("\\r?\\n"), 3)
            assertEquals(name, expected, Invoice.bills(PdfWords.laidOut(page), LocalDate.of(2026, 12, 20)).joinToString(" || ") { b ->
                "shop ${b.shop} | date ${b.date} | total ${b.total}" + (if (b.gift > 0) " | gift ${b.gift}" else "") +
                    b.items.joinToString("") { " | ${it.quantity} x ${it.name} ${it.pence}" } })
        }
    }

    /** Till receipts and e-mailed ones: whose they are, and a name printed under its product code. */
    @Test fun tillReceiptsReadAsOnTheLaptop() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/till-bills.txt") }.first { it.exists() }
        val parts = file.readText().split(Regex("(?m)^== ")).filter { it.isNotBlank() }
        assertEquals(7, parts.size)
        for (part in parts) {
            val (name, expected, page) = part.split(Regex("\\r?\\n"), 3)
            val b = app.moneytracker.core.Bills.fromText(page)
            assertEquals(name, expected, "shop ${b.shop} | date ${b.date} | total ${b.total}" + b.items.joinToString("") { " | ${it.quantity} x ${it.name} ${it.pence}" })
        }
    }

    @Test fun charactersBecomeWordsAndRows() {
        fun glyphs(text: String, x: Double, y: Double) = text.mapIndexed { i, c -> PdfWords.Glyph(1, x + i * 6, x + i * 6 + 5.5, y, 7.0, c.toString()) }
            .filter { it.text != " " }
        val rows = PdfWords.rows(glyphs("9.99", 200.0, 100.5) + glyphs("Desk lamp", 20.0, 100.0) + glyphs("Total", 20.0, 120.0))
        assertEquals(listOf("Desk lamp 9.99", "Total"), rows.map { it.text })
        assertEquals(-1250L, PdfWords.money(PdfWords.Word(0.0, 1.0, "-£12.50"))!!.let { it.pence * it.sign })
        assertEquals(123456L, PdfWords.money(PdfWords.Word(0.0, 1.0, "1.234,56"))!!.pence)
    }

    @Test fun giftCardBeforeTheGrandTotal() {
        fun bill(gift: String, grand: String) = Invoice.read(PdfWords.laidOut("Order placed 12 February 2026\nItem(s) Subtotal:      £20.00\nPostage & Packing:     £0.00\n" +
            "Total:                 £20.00\nGift Card:            -£$gift\nGrand Total:           £$grand\nDelivered 14 February\nExample Kettle\n£20.00\nwww.amazon.co.uk"),
            LocalDate.of(2026, 12, 20)).let { "${it.total} ${it.tender} ${it.gift} ${it.items.map { i -> i.name }}" }
        assertEquals("2000 gift 0 [Example Kettle]", bill("20.00", "0.00"))
        assertEquals("2000  500 [Example Kettle]", bill("5.00", "15.00"))
    }

    @Test fun postageAloneIsNoItem() {
        val b = Invoice.read(PdfWords.laidOut("Order placed 12 February 2026\nPostage & Packing:   £3.00\nGrand Total:   £12.00"), LocalDate.of(2026, 12, 20))
        assertEquals("1200 []", "${b.total} ${b.items}")
    }

    @Test fun misreadPricesAreRepaired() {
        val seen = listOf(Triple(40, 10, "Example"), Triple(130, 12, "Lamp"), Triple(800, 9, "El"), Triple(826, 11, "2.99"),
            Triple(40, 50, "Example"), Triple(130, 50, "Mug"), Triple(800, 52, "E69.oo"), Triple(1000, 50, "end"))
        val rows = PdfWords.placed(seen.map { (x, y, t) -> PdfWords.Box(x.toDouble(), x + t.length * 11.0, y.toDouble(), y + 20.0, t) })
        assertEquals(listOf("Example Lamp £12.99", "Example Mug £69.00 end"), rows.map { it.text })
    }

    /** An order beside its summary, photographed at an angle: the order date, the product, and how it was paid. */
    @Test fun photoOfAnOrderPage() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/photo-of-order.txt") }.first { it.exists() }
        val words = file.readLines().map { it.split("\t") }.map { PdfWords.Box(it[0].toDouble(), it[1].toDouble(), it[2].toDouble(), it[3].toDouble(), it[4]) }
        val b = Invoice.better(BillDraft("", "", 0, "", emptyList()), words, LocalDate.of(2026, 12, 1))
        assertEquals("Argos 2026-11-03 149999 50000 [Example Gaming Laptop 16in 1TB 1 149999]",
            "${b.shop} ${b.date} ${b.total} ${b.gift} ${b.items.map { "${it.name} ${it.quantity} ${it.pence}" }}")
    }

    /** Its lines slope one way at the top and the other at the foot; the weekday tells the year. */
    @Test fun photoAtAnAngle() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/photo-at-an-angle.txt") }.first { it.exists() }
        val words = file.readLines().map { it.split("\t") }.map { PdfWords.Box(it[0].toDouble(), it[1].toDouble(), it[2].toDouble(), it[3].toDouble(), it[4]) }
        val b = Invoice.better(BillDraft("", "", 0, "", emptyList()), words, LocalDate.of(2026, 12, 1))
        assertEquals("Argos 2025-11-13 61500 55000 [Example Lamp Base with Shade - Clear 2500, Example Oven 5L 1200W Kitchen - Blue 55000, Example Stepladder Set - 20cm 4000]",
            "${b.shop} ${b.date} ${b.total} ${b.gift} ${b.items.map { "${it.name} ${it.pence}" }}")
    }

    @Test fun nothingToRead() {
        assertThrows(IllegalArgumentException::class.java) { Invoice.read(emptyList()) }
    }
}
