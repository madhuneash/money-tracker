package app.moneytracker

import app.moneytracker.core.AnyStatement
import app.moneytracker.core.PdfWords
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** Statements from any bank. The laptop's LayoutTest reads the same made-up samples and must give the same answers. */
class AnyStatementTest {
    private val today = LocalDate.of(2026, 12, 20)
    private val samples = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/any-statements.txt") }
        .first { it.exists() }.readText().split(Regex("(?m)^== ")).filter { it.isNotBlank() }.map { it.split(Regex("\\r?\\n"), 3) }

    private fun read(text: String, typed: Pair<Long, Long>? = null) = AnyStatement.read(PdfWords.laidOut(text), typed, today)

    private fun answer(text: String, typed: Pair<Long, Long>? = null) = try {
        val f = read(text, typed)
        "${f.key} | ${f.suggestedAccount} | ${f.country.code} | ${f.opening} to ${f.closing} | " +
            f.rows.joinToString("; ") { "${it.date} ${it.description} ${it.pence}" }
    } catch (e: IllegalArgumentException) {
        "refused: ${e.message}"
    }

    @Test fun samplesReadAsOnTheLaptop() {
        assertEquals(14, samples.size)
        for ((name, expected, page) in samples) assertEquals(name, expected, answer(page))
    }

    /** Every figure in a payment's row matters: change any one and nothing is read. */
    @Test fun anyChangedFigureIsRefused() {
        var tried = 0
        for ((name, expected, page) in samples) {
            if (expected.startsWith("refused")) continue
            val table = Regex("(?m)^(?=.*[Dd]ate).*(Description|Transaction|Details|Narration).*$").find(page)!!.range.last
            for (m in Regex("(?m)^ *\\d{1,2}[ /-].*$").findAll(page, table)) for (a in Regex("\\d[\\d,]*\\.\\d\\d").findAll(m.value)) {
                if (Regex("(?i)(opening|closing) balance").containsMatchIn(m.value)) continue
                val at = m.range.first + a.range.last
                val changed = page.replaceRange(at, at + 1, if (page[at] == '9') "8" else "9")
                if (changed == page) continue
                tried++
                assertTrue("$name, ${a.value} changed", answer(changed).startsWith("refused"))
            }
        }
        assertTrue("$tried figures tried", tried > 25)
    }

    @Test fun typedBalancesAreCheckedToo() {
        val page = samples.first { it[0].startsWith("No balances") }[2]
        assertEquals(3, read(page, 10000L to 11900L).rows.size)
        assertTrue(answer(page, 10000L to 11901L).startsWith("refused: The payments read do not add up"))
        assertTrue(answer("").startsWith("refused: No text found"))
    }
}
