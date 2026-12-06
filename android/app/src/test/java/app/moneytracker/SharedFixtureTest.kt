package app.moneytracker

import app.moneytracker.core.Bills
import app.moneytracker.core.Categories
import app.moneytracker.core.TextLine
import app.moneytracker.core.Csv
import app.moneytracker.core.idsFor
import app.moneytracker.core.mask
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * The phone must read a statement exactly as the laptop does: same ids (or a sync would count payments
 * twice), same dates, amounts, masking and categories. The expected lines come from the laptop's
 * ContractTest, in the project's test/fixtures folder.
 */
class SharedFixtureTest {
    private val fixtures = generateSequence(File("").absoluteFile) { it.parentFile }
        .map { File(it, "test/fixtures") }.first { File(it, "shared.csv").exists() }

    @Test fun readsLikeTheLaptop() {
        val rows = Csv.parse(File(fixtures, "shared.csv").readText())
        val ids = idsFor("Monzo", rows)
        val actual = rows.mapIndexed { i, r ->
            val description = mask(r.description)
            listOf(ids[i], r.date.toString(), r.pence.toString(), description,
                Categories.categorise(description, r.pence, emptyMap())).joinToString(" | ")
        }
        val expected = File(fixtures, "shared-expected.txt").readLines().filter { it.isNotBlank() }
        assertEquals(expected.size, actual.size)
        for (i in expected.indices) assertEquals("row ${i + 1}", expected[i], actual[i])
    }

    /** A made-up curled bill photo, as read: prices up to half a row above or below their names. */
    @Test fun curledBillLikeTheLaptop() {
        val lines = File(fixtures, "curled-bill.tsv").readLines().mapNotNull { l ->
            l.split("\t", limit = 3).takeIf { it.size == 3 }?.let { TextLine(it[0].toInt(), it[1].toInt(), it[2]) }
        }
        val bill = Bills.parse(Bills.level(lines))
        val actual = listOf("${bill.shop} | ${bill.date} | ${bill.total} | ${bill.tender}") +
            bill.items.map { "${it.name} | ${it.quantity} | ${it.pence} | ${it.saved}" }
        val expected = File(fixtures, "curled-bill-expected.txt").readLines().filter { it.isNotBlank() }
        assertEquals(expected, actual)
    }
}
