package app.moneytracker

import app.moneytracker.core.Bills
import app.moneytracker.core.Categories
import app.moneytracker.core.Country
import app.moneytracker.core.TextLine
import app.moneytracker.core.Csv
import app.moneytracker.core.Statements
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

    /** A made-up Indian bank export, read with the India rules, exactly as the laptop reads it. */
    @Test fun readsIndiaLikeTheLaptop() {
        val rows = Csv.parse(File(fixtures, "shared-india.csv").readText())
        val ids = idsFor("HDFC savings", rows)
        val actual = rows.mapIndexed { i, r ->
            val description = mask(r.description)
            listOf(ids[i], r.date.toString(), r.pence.toString(), description,
                Categories.categorise(description, r.pence, emptyMap(), Country.INDIA)).joinToString(" | ")
        }
        val expected = File(fixtures, "shared-india-expected.txt").readLines().filter { it.isNotBlank() }
        assertEquals(expected, actual)
    }

    /** Made-up HDFC and CUB statements, as text from their PDFs, read exactly as the laptop reads them. */
    @Test fun indiaStatementsLikeTheLaptop() {
        for ((name, account) in listOf("hdfc" to "HDFC savings", "cub" to "CUB savings")) {
            val text = File(fixtures, "$name-statement.txt").readText()
            val read = Statements.read(text) { text }
            assertEquals(account, read.account)
            assertEquals(Country.INDIA, read.country)
            assertEquals(if (name == "hdfc") 100000L else 5000000L, read.opening)
            val ids = idsFor(account, read.rows)
            val actual = read.rows.mapIndexed { i, r ->
                val description = mask(r.description)
                listOf(ids[i], r.date.toString(), r.pence.toString(), description,
                    Categories.categorise(description, r.pence, emptyMap(), Country.INDIA)).joinToString(" | ")
            }
            assertEquals(File(fixtures, "$name-statement-expected.txt").readLines().filter { it.isNotBlank() }, actual)
        }
    }

    @Test fun moneyInEachCountry() {
        assertEquals("£1,234.50", Country.UK.format(123450))
        assertEquals("₹1,23,456.78", Country.INDIA.format(12345678))
        assertEquals("₹12,34,56,789.00", Country.INDIA.format(12345678900))
        assertEquals("-₹1,500", Country.INDIA.short(-150000))
        assertEquals(-124050L, Csv.parse("Txn Date\tDescription\tAmount (INR)\n05-10-2026\tX\t1,240.50 Dr\n")[0].pence)
        assertEquals(listOf("Groceries", "Eating out"), listOf("UPI-SWIGGY INSTAMART", "UPI-ZOMATO").map { Categories.categorise(it, -1, emptyMap(), Country.INDIA) })
        assertEquals(false, Categories.all(Country.INDIA).contains(Categories.INDIA))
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
