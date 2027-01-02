package app.moneytracker

import app.moneytracker.core.*
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** Statements the app cannot make out alone. The laptop's ShapeTest wrote these made-up samples and must agree on every answer. */
class ShapeTest {
    private val today = LocalDate.of(2026, 12, 20)
    private class Sample(val name: String, val form: Any?, val expected: String, val seen: String, val page: List<PdfWords.Row>)
    private val samples = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/new-statements.txt") }.first { it.exists() }
        .readText().split(Regex("(?m)^== ")).filter { it.isNotBlank() }.map { it.split(Regex("\\r?\\n"), 5) }.map { Sample(it[0], Json.parse(it[1]), it[2], it[3], PdfWords.laidOut(it[4])) }

    private val hard = samples.filter { it.form != null }

    private fun answer(f: AnyStatement.Found) = "${f.key} | " + f.rows.joinToString("; ") { "${it.date} ${it.description} ${it.pence}" } + " | ${f.opening} to ${f.closing}"
    private fun open(s: Sample, kept: List<String> = emptyList(), helper: ((String) -> Any?)?) = Opened.open(s.page.joinToString("\n") { it.text }, { "" }, { s.page }, null, today, kept, helper).found!!
    private fun fails(use: () -> Unit) = try { use(); false } catch (e: IllegalArgumentException) { true }

    @Test fun workedOutAsOnTheLaptop() {
        assertEquals(8, samples.size)
        val kept = mutableListOf<String>()
        for (s in samples) {
            if (s.form == null) { assertEquals(s.name, s.expected, answer(open(s) { throw AssertionError("asked about ${s.name}") })); continue }
            assertTrue(s.name, fails { open(s, helper = null) })
            val f = open(s) { page ->
                assertEquals("shown the same as on the laptop", s.seen, Integer.toHexString(page.hashCode()))
                assertFalse(page, Regex("(?m)^\\d+: |^Hint: .*$").replace(page, "").any { it in '0'..'8' })
                for (word in listOf("ERIKA", "SUPERMARKT", "CORNER", "GROCER", "BOULANGERIE")) assertFalse(word in page)
                s.form
            }
            assertEquals(s.name, s.expected, answer(f))
            assertTrue(f.known)
            kept += f.shape
        }
        for (s in hard) assertEquals(s.expected, answer(open(s, kept) { throw AssertionError("asked again") }))
    }

    @Test fun aWrongAnswerImportsNothing() {
        val s = hard.first()
        for (bad in listOf(null, "text", emptyMap<String, Any>(), mapOf("date_word" to 99L), (s.form as Map<*, *>) + ("date_order" to "x"), s.form + ("not_payment_lines" to listOf(1L)), s.form + ("not_payment_lines" to listOf(5L))))
            assertTrue("$bad", fails { open(s) { bad } })
        // Wrong about what the page itself shows, but right about the line that is no payment: put right, not taken over.
        assertEquals(s.expected, answer(open(s) { s.form + ("opening_lines" to listOf(1L)) + ("date_word" to 2L) }).let { it.replace(Regex("shape\\|[0-9a-f]+"), "shape|" + Regex("shape\\|([0-9a-f]+)").find(s.expected)!!.groupValues[1]) })
        val changed = Sample(s.name, s.form, "", "", s.page.map { r -> r.copy(words = r.words.map { it.copy(text = it.text.replace("2.954,50", "2.954,51")) }) })
        assertTrue(fails { open(changed) { s.form } })
        assertTrue(fails { Shape.parse("{\"dateWord\":0,\"order\":\"day_month_year\",\"amounts\":\"plain\",\"opening\":[\"<b>1\"],\"closing\":[],\"skip\":[]}") })
        var asked = 0
        assertTrue(fails { Opened.open("A letter", { "" }, { PdfWords.laidOut("Dear reader\nThis costs 12.50\nGoodbye") }, null, today, emptyList()) { asked++ } })
        assertEquals(0, asked)
    }

    /** Each service is sent the outline as it is asked to fill in a form, and nothing else. */
    @Test fun eachServiceSeesOnlyTheOutline() {
        val s = hard.first()
        for (p in Provider.entries) {
            val sent = mutableListOf<String>()
            val said = Json.write(s.form)
            val model = CloudModel(CloudChoice(p, "made-up-key-0123456789", "m", layouts = true), { _, _, body, _, _ ->
                sent += body!!
                200 to Json.write(if (p == Provider.ANTHROPIC) mapOf("content" to listOf(mapOf("type" to "text", "text" to said))) else mapOf("choices" to listOf(mapOf("message" to mapOf("content" to said)))))
            }, listOf(0, 0))
            assertEquals(s.expected, answer(open(s) { page -> model.fill(Shape.SYSTEM, page, emptyList(), Shape.FORM).first }))
            assertEquals(1, sent.size)
            for (word in listOf("ERIKA", "12345678", "954,50", "SUPERMARKT", "usterbank")) assertFalse(word in sent[0])
        }
    }
}
