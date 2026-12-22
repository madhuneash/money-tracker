package app.moneytracker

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
        assertEquals(6, parts.size)
        for (part in parts) {
            val (name, expected, page) = part.split(Regex("\\r?\\n"), 3)
            val b = Invoice.read(PdfWords.laidOut(page), LocalDate.of(2026, 12, 20))
            assertEquals(name, expected, "shop ${b.shop} | date ${b.date} | total ${b.total}" +
                b.items.joinToString("") { " | ${it.quantity} x ${it.name} ${it.pence}" })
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

    @Test fun nothingToRead() {
        assertThrows(IllegalArgumentException::class.java) { Invoice.read(emptyList()) }
    }
}
