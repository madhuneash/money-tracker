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

    /** A word read from a picture, in the picture's own dots. */
    data class Box(val x: Double, val end: Double, val top: Double, val bottom: Double, val text: String) {
        val middle: Double get() = (top + bottom) / 2
    }

    /** A price as a picture reader gives it: £ read as E, 1 as l, 0 as o. */
    private val READ_PRICE = Regex("([-+−–]?)([£EF]?)([\\dOolI][\\dOolI,]*)[.,]([\\dOolI]{2})")
    /** The front of a price read apart from the rest of it: "E" of "E 3.74", or "El" of "El 2.99", which is £12.99. */
    private val PRICE_FRONT = Regex("[-+−–]?[£EF][1lI]?")

    /** Words read from a picture as rows, on a page 600 points wide like any other. */
    fun placed(boxes: List<Box>): List<Row> {
        if (boxes.isEmpty()) return emptyList()
        val scale = 600 / maxOf(1.0, boxes.maxOf { it.end })
        val near = boxes.map { it.bottom - it.top }.sorted()[boxes.size / 2] * 0.55
        val lines = mutableListOf<MutableList<Box>>()
        for (b in boxes.sortedBy { it.middle }) {
            if (lines.isEmpty() || b.middle - lines.last().map { it.middle }.average() > near) lines += mutableListOf<Box>()
            lines.last() += b
        }
        return lines.map { line -> Row(1, line.first().middle * scale, repaired(line.sortedBy { it.x }.map { Word(it.x * scale, it.end * scale, it.text) })) }
    }

    /**
     * The ways a photo of a page may be laid out, likeliest first: as it stands, levelled, and levelled with what is
     * printed side by side (an order beside its summary) read one after the other. The figures decide which is right.
     */
    fun views(boxes: List<Box>): List<List<Row>> {
        val levelled = level(boxes)
        // Each side by its own slope, or by the whole page's where a side has too few words to tell.
        return listOf(placed(boxes), placed(levelled)) + gutters(boxes).flatMap { at ->
            val (left, right) = boxes.partition { (it.x + it.end) / 2 < at }
            val (l, r) = levelled.partition { (it.x + it.end) / 2 < at }
            listOf(sides(level(left), level(right)), sides(l, r))
        }
    }

    private fun sides(left: List<Box>, right: List<Box>): List<Row> {
        val down = (left.maxOfOrNull { it.bottom } ?: 0.0) - (right.minOfOrNull { it.top } ?: 0.0) + 100
        return placed(left + right.map { it.copy(top = it.top + down, bottom = it.bottom + down) })
    }

    private fun height(boxes: List<Box>) = maxOf(1.0, boxes.map { it.bottom - it.top }.sorted()[boxes.size / 2])

    /**
     * Turned by the slope that puts most words level with the one before them, up to about three degrees. Taken at an
     * angle, a page slopes one way at its top and the other at its foot, so the slope may change down the page.
     */
    private fun level(boxes: List<Box>): List<Box> {
        if (boxes.size < 2) return boxes
        val top = boxes.minOf { it.middle }
        val tall = boxes.maxOf { it.middle } - top
        var slope = steepest(boxes, 0.0, 0.0, false, top, tall)
        var turn = 0.0
        if (tall > 0 && boxes.size <= 600) repeat(2) {
            turn = steepest(boxes, slope, turn, true, top, tall)
            slope = steepest(boxes, slope, turn, false, top, tall)
        }
        return boxes.map { b -> (lean(b, slope, turn, top, tall) * b.x).let { b.copy(top = b.top - it, bottom = b.bottom - it) } }
    }

    private fun lean(b: Box, slope: Double, turn: Double, top: Double, tall: Double) =
        if (tall <= 0) slope else slope + turn * ((b.middle - top) / tall - 0.5)

    /** The best slope for the turn given or, with [turning], the best turn for the slope given. The least that will do. */
    private fun steepest(boxes: List<Box>, slope: Double, turn: Double, turning: Boolean, top: Double, tall: Double): Double {
        val near = height(boxes) * 0.55
        val reach = height(boxes) * 15
        var best = Double.MAX_VALUE
        var found = 0.0
        val x = DoubleArray(boxes.size) { boxes[it].x + 2 }
        val end = DoubleArray(boxes.size) { boxes[it].end }
        val y = DoubleArray(boxes.size)
        for (step in 0..48) {
            val tried = (if (step % 2 == 0) 1 else -1) * ((step + 1) / 2) * (if (turning) 0.005 else 0.0025)
            for ((i, b) in boxes.withIndex()) y[i] = b.middle - lean(b, if (turning) slope else tried, if (turning) tried else turn, top, tall) * b.x
            var cost = 0.0
            for (i in y.indices) {
                // Only words nearby: a price far to the right could as well belong to the line above or below.
                var off = near
                for (j in y.indices) if (end[j] <= x[i] && x[i] - end[j] < reach) off = minOf(off, kotlin.math.abs(y[i] - y[j]))
                cost += off
            }
            if (cost < best - 1e-6) { best = cost; found = tried }
        }
        return found
    }

    /**
     * The middles of the widest blank strips running down the page, which at most one stray word crosses. In a photo of
     * a screen the browser's own tabs and bookmarks run right across, so there a few words more are allowed as well.
     */
    private fun gutters(boxes: List<Box>): List<Double> {
        if (boxes.size !in 6..2000) return emptyList()
        val out = gutters(boxes, 1).toMutableList()
        if (boxes.size >= 60) for (at in gutters(boxes, minOf(5, boxes.size / 30)))
            if (out.none { kotlin.math.abs(it - at) < height(boxes) }) out += at
        return out
    }

    private fun gutters(boxes: List<Box>, stray: Int): List<Double> {
        val wide = height(boxes) * 1.5
        val strips = boxes.map { it.end }.sorted().mapNotNull { from ->
            // Up to the first word too many that is over this point or starts after it.
            val next = boxes.filter { it.end > from }.map { maxOf(from, it.x) }.sorted()
            if (next.size >= stray + 2 && next[stray] - from > wide) from to next[stray] else null
        }.sortedBy { it.first - it.second }
        val out = mutableListOf<Pair<Double, Double>>()
        for (s in strips) if (out.size < 4 && out.none { s.first < it.second && it.first < s.second }) out += s
        return out.map { (it.first + it.second) / 2 }
    }

    private fun repaired(words: List<Word>): List<Word> {
        val out = mutableListOf<Word>()
        for (read in words) {
            var w = read
            var m = READ_PRICE.matchEntire(w.text)
            val before = out.lastOrNull()
            if (before != null && m != null && m.groupValues[1].isEmpty() && m.groupValues[2].isEmpty() && w.x - before.end < 9 && PRICE_FRONT.matches(before.text)) {
                out.removeAt(out.size - 1)
                w = Word(before.x, w.end, before.text + w.text)
                m = READ_PRICE.matchEntire(w.text)
            }
            if (m != null && w.text.any { it.isDigit() }) w = Word(w.x, w.end, m.groupValues[1].replace('–', '-') + "£" +
                (m.groupValues[3] + "." + m.groupValues[4]).replace(Regex("[Oo]"), "0").replace(Regex("[lI]"), "1"))
            out += w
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
    fun laidOut(text: String): List<Row> = text.split('\u000c').flatMapIndexed { page, sheet ->
        sheet.split(Regex("\\r?\\n")).mapIndexedNotNull { n, line ->
            val words = Regex("\\S+").findAll(line).map { Word(it.range.first * 6.0, (it.range.last + 1) * 6.0, it.value) }.toList()
            if (words.isEmpty()) null else Row(page + 1, (n + 1) * 12.0, words)
        }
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
