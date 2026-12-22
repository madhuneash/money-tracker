package app.moneytracker

import app.moneytracker.core.FileKind
import app.moneytracker.core.PdfWords
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** Every made-up bill and statement the readers are tested with is told apart without asking; doubtful ones are asked about. */
class FileKindTest {
    private fun samples(file: String) = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/$file") }
        .first { it.exists() }.readText().split(Regex("(?m)^== ")).filter { it.isNotBlank() }.map { it.split(Regex("\\r?\\n"), 3) }

    private fun kind(page: String) = FileKind.ofPdf(page, { page }, { PdfWords.laidOut(page) }, LocalDate.of(2026, 12, 20))

    @Test fun bills() {
        for ((name, _, page) in samples("pdf-bills.txt")) assertEquals(name, FileKind.BILL, kind(page))
    }

    @Test fun statements() {
        for ((name, expected, page) in samples("any-statements.txt")) when {
            !expected.startsWith("refused") -> assertEquals(name, FileKind.STATEMENT, kind(page))
            // An invoice may be known as a bill; an altered statement, one without balances or a payslip is never filed by itself.
            name == "An invoice" -> assert(kind(page) != FileKind.STATEMENT)
            else -> assertEquals(name, FileKind.UNSURE, kind(page))
        }
    }

    @Test fun doubtfulFilesAreAskedAbout() {
        assertEquals(FileKind.UNSURE, kind("Dear customer\nYour visit is on 4 November 2026\nTotal 12.50"))
        assertEquals("products that do not add up", FileKind.UNSURE,
            kind("Order placed 12 February 2026\nExample Kettle\n£20.00\nGrand Total:           £35.00\nwww.amazon.co.uk"))
        assertEquals(FileKind.UNSURE, FileKind.of(statement = true, bill = true))
    }
}
