package app.moneytracker.core

import java.math.BigDecimal

/**
 * A PDF as rows of words that know where they sit on the page, the same as the laptop's PdfWords. The phone's
 * PDF library fills it in (data/PdfRows.kt); everything here is plain Kotlin, so it is tested without a phone.
 */
object PdfWords {
    /** A word and where it starts and ends across the page, in points. */
    data class Word(val x: Double, val end: Double, val text: String)

    /** The words printed at one height, left to right. */
    data class Row(val page: Int, val y: Double, val words: List<Word>) {
        val text: String get() = words.joinToString(" ") { it.text }
    }

    /** One character as the PDF places it. */
    data class Glyph(val page: Int, val x: Double, val end: Double, val y: Double, val height: Double, val text: String)

    /** Puts characters back into words and rows. */
    fun rows(glyphs: List<Glyph>): List<Row> {
        val sorted = glyphs.sortedWith(compareBy({ it.page }, { it.y }))
        val out = mutableListOf<Row>()
        var i = 0
        while (i < sorted.size) {
            val first = sorted[i]
            var end = i
            while (end < sorted.size && sorted[end].page == first.page && sorted[end].y - first.y < first.height * 0.6) end++
            out += Row(first.page, first.y, words(sorted.subList(i, end).sortedBy { it.x }))
            i = end
        }
        return out
    }

    private fun words(line: List<Glyph>): List<Word> {
        val out = mutableListOf<Word>()
        val text = StringBuilder()
        var x = 0.0
        var end = 0.0
        for (g in line) {
            // A capital's height is about 0.7 of the type size, and a space about a quarter of the size.
            if (text.isNotEmpty() && g.x - end > g.height * 0.22) { out += Word(x, end, text.toString()); text.setLength(0) }
            if (text.isEmpty()) { x = g.x; end = g.end }
            text.append(g.text)
            end = maxOf(end, g.end)
        }
        if (text.isNotEmpty()) out += Word(x, end, text.toString())
        return out
    }

    /** Rows from text laid out with spaces, for the samples shared with the laptop's tests. */
    fun laidOut(text: String): List<Row> = text.split(Regex("\\r?\\n")).mapIndexedNotNull { n, line ->
        val words = Regex("\\S+").findAll(line).map { Word(it.range.first * 6.0, (it.range.last + 1) * 6.0, it.value) }.toList()
        if (words.isEmpty()) null else Row(1, (n + 1) * 12.0, words)
    }

    /** An amount with pence: "1,234.56", "£12.00", "-5.00", "(5.00)", "12.00CR", "1.234,56". */
    private val MONEY = Regex("([-+−(])?(?:£|€|\\$|₹|rs\\.?|inr|gbp)?([-+−])?(\\d[\\d,]*\\.\\d\\d|\\d{1,3}(?:\\.\\d{3})*,\\d\\d)(\\))?(-|cr|dr|c|d)?",
        RegexOption.IGNORE_CASE)

    /** An amount on the page. [sign]: -1 or 1 when printed, otherwise 0. */
    data class Amount(val x: Double, val end: Double, val pence: Long, val sign: Int)

    fun money(w: Word): Amount? {
        val g = MONEY.matchEntire(w.text)?.groupValues ?: return null
        var digits = g[3]
        digits = if (digits[digits.length - 3] == ',') digits.replace(".", "").replace(',', '.') else digits.replace(",", "")
        if (digits.length > 14) return null
        val before = g[1] + g[2]
        val after = g[5].lowercase()
        val sign = when {
            before.any { it in "-−(" } || after.startsWith("d") || after == "-" -> -1
            '+' in before || after.startsWith("c") -> 1
            else -> 0
        }
        return Amount(w.x, w.end, BigDecimal(digits).movePointRight(2).longValueExact(), sign)
    }

    /** The row with an amount's loose parts joined to it: "£ 12.00", "- 12.00" and "12.00 Dr" become one word. */
    fun joined(words: List<Word>): List<Word> {
        val out = mutableListOf<Word>()
        for (w in words) {
            val last = out.lastOrNull()
            if (last != null && w.x - last.end < 9) {
                val suffix = w.text.lowercase() in listOf("cr", "dr", "d") && money(last)?.sign == 0
                val prefix = PREFIX.matches(last.text) && money(w) != null
                if (suffix || prefix) { out[out.size - 1] = Word(last.x, w.end, last.text + w.text); continue }
            }
            out += w
        }
        return out
    }

    private val PREFIX = Regex("[-+−]|[-+−]?(£|€|\\$|₹|rs\\.?|inr|gbp)", RegexOption.IGNORE_CASE)
}
