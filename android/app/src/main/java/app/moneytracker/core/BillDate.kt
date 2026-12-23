package app.moneytracker.core

import java.time.DateTimeException
import java.time.LocalDate
import java.time.YearMonth

/**
 * The day something was bought, from the rows of a bill or an order page. The same rules as the laptop
 * (BillDate.java). Order pages show several dates: the one beside "Purchased" or "Ordered" wins, a delivery
 * date is only used when there is nothing better, and "return by" or "valid until" never is.
 */
object BillDate {
    private const val MONTH = "(jan(?:uary)?|feb(?:ruary)?|mar(?:ch)?|apr(?:il)?|may|june?|july?|aug(?:ust)?|sept?(?:ember)?|oct(?:ober)?|nov(?:ember)?|dec(?:ember)?)(?![a-z])"
    private const val YEAR = "(?:[\\s,./'-]{1,3}(20\\d ?\\d|\\d\\d)(?![\\d:]))?"
    /** The reader sometimes adds spaces inside a date, as in "10/1 1 / 2026". */
    private val NUMBERS = Regex("(?<!\\d)(\\d ?\\d?) ?[/.-] ?(\\d ?\\d?) ?[/.-] ?(20 ?\\d ?\\d|\\d\\d)(?!\\d)")
    private val YEAR_FIRST = Regex("(?<!\\d)(20\\d\\d)-(\\d\\d)-(\\d\\d)(?!\\d)")
    private val DAY_MONTH = Regex("(?i)(?<![\\da-z])([\\dOo]{1,2}) ?(?:st|nd|rd|th)?[\\s,./-]{0,2}(?:of )?$MONTH\\.?$YEAR")
    private val MONTH_DAY = Regex("(?i)(?<![a-z])$MONTH\\.? ([\\dOo]{1,2})(?:st|nd|rd|th)?(?![\\d:/.])$YEAR")
    private val BOUGHT = Regex("(?i)\\b(purchased?|ordered|order (placed|date)|placed|bought)\\b")
    private val DATED = Regex("(?i)\\b(paid|date|dated|invoiced?)\\b")
    private val DELIVERED = Regex("(?i)\\b(deliver\\w*|arriv\\w*|collect\\w*|di?e?spatch\\w*|estimated)\\b")
    private val NOT_BOUGHT = Regex("(?i)\\b(returns?|returned|refund\\w*|expir\\w*|valid|until|due|before|by|warranty|guarantee\\w*|since)\\b")
    /** The day of the week just before a date, as in "Tue 2 Dec". */
    private val WEEKDAY = Regex("(?i)\\b(mon|tue|wed|thu|fri|sat|sun)[a-z]{0,6}[\\s,.]*$")
    private const val MONTHS = "janfebmaraprmayjunjulaugsepoctnovdec"

    private class Found(val at: Int, val end: Int, val year: Int?, val month: Int, val day: Int)

    fun find(rows: List<String>, today: LocalDate): String {
        var best: LocalDate? = null
        var bestRank = 9
        for ((i, row) in rows.withIndex()) {
            var from = 0
            for (f in found(row)) {
                if (f.at < from) continue
                val before = row.substring(from, f.at)
                from = f.end
                val above = if (before.any { it.isLetter() } || i == 0) "" else rows[i - 1]
                // A label on the row above counts, but not a whole sentence that happens to end there.
                val label = if (above.isBlank() || above.trim().split(Regex("\\s+")).size > 3) before else above
                if (NOT_BOUGHT.containsMatchIn(label)) continue
                val delivered = DELIVERED.containsMatchIn(label)
                val bought = !delivered && BOUGHT.containsMatchIn(label)
                val dated = !delivered && DATED.containsMatchIn(label)
                if (f.year == null && !bought && !dated) continue
                val rank = when { delivered -> 5; bought -> 0; dated -> 2; else -> 4 } + if (f.year == null && (bought || dated)) 1 else 0
                val day = day(f, today, weekday(row.substring(0, f.at))) ?: continue
                if (rank < bestRank) { best = day; bestRank = rank }
            }
        }
        return best?.toString() ?: ""
    }

    private fun found(row: String): List<Found> {
        fun n(s: String) = s.replace(" ", "").replace('O', '0').replace('o', '0').toInt()
        fun y(s: String) = s.takeIf { it.isNotEmpty() }?.let { n(it) }?.let { if (it < 100) 2000 + it else it }
        fun m(s: String) = MONTHS.indexOf(s.lowercase().take(3)) / 3 + 1
        val out = mutableListOf<Found>()
        for (x in NUMBERS.findAll(row)) out += Found(x.range.first, x.range.last + 1, y(x.groupValues[3]), n(x.groupValues[2]), n(x.groupValues[1]))
        for (x in YEAR_FIRST.findAll(row)) out += Found(x.range.first, x.range.last + 1, n(x.groupValues[1]), n(x.groupValues[2]), n(x.groupValues[3]))
        for (x in DAY_MONTH.findAll(row)) out += Found(x.range.first, x.range.last + 1, y(x.groupValues[3]), m(x.groupValues[2]), n(x.groupValues[1]))
        for (x in MONTH_DAY.findAll(row)) out += Found(x.range.first, x.range.last + 1, y(x.groupValues[3]), m(x.groupValues[1]), n(x.groupValues[2]))
        return out.sortedBy { it.at }
    }

    /** 1 for Monday to 7 for Sunday, or 0 when none is printed. */
    private fun weekday(before: String) = WEEKDAY.find(before)?.let { "montuewedthufrisatsun".indexOf(it.groupValues[1].lowercase()) / 3 + 1 } ?: 0

    /**
     * Reference numbers can look like dates, so only believable ones count. With no year, it is the last such day, or
     * the last that fell on the [weekday] printed with it: "Tue 2 Dec" was in 2025, not 2026.
     */
    private fun day(f: Found, today: LocalDate, weekday: Int): LocalDate? = try {
        val last = today.plusDays(1)
        if (f.year != null) LocalDate.of(f.year, f.month, f.day).takeIf { it.year >= 2015 && !it.isAfter(last) }
        else (last.year downTo last.year - 5).takeIf { weekday > 0 }?.filter { YearMonth.of(it, f.month).isValidDay(f.day) }
            ?.map { LocalDate.of(it, f.month, f.day) }?.firstOrNull { !it.isAfter(last) && it.dayOfWeek.value == weekday }
            ?: LocalDate.of(last.year, f.month, f.day).let { if (it.isAfter(last)) LocalDate.of(last.year - 1, f.month, f.day) else it }
    } catch (_: DateTimeException) { null }
}
