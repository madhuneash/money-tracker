package app.moneytracker.core

import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Small pure helpers for the screens: typing shorthand, how a budget is pacing, the names of days in the
 * ledger, and which payees come round every month. No storage and no Android, so they are unit-tested.
 */
object Quick {
    private val NUMBER = Regex("^[£₹]?(\\d{1,9}(?:[.,]\\d{1,2})?)$")

    /** What "450 Dinner", "Dinner 450" or "£12.50 coffee" mean: an amount in pence and the payee. */
    data class Typed(val pence: Long?, val payee: String)

    fun parse(text: String): Typed {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return Typed(null, "")
        fun amount(w: String) = NUMBER.matchEntire(w)?.groupValues?.get(1)?.replace(',', '.')
            ?.let { runCatching { java.math.BigDecimal(it).movePointRight(2).longValueExact() }.getOrNull() }
        amount(words.first())?.let { return Typed(it, words.drop(1).joinToString(" ")) }
        if (words.size > 1) amount(words.last())?.let { return Typed(it, words.dropLast(1).joinToString(" ")) }
        return Typed(null, words.joinToString(" "))
    }

    /** How a month's spending in a budget compares with the share of the month gone. */
    enum class Pace { ON_PACE, A_LITTLE_OVER, OVER }

    data class Velocity(val pace: Pace, val expected: Long, val difference: Long)

    /**
     * On pace when spending is at or under the even share of the budget for the days gone; a little over
     * within 15% above it; over beyond that, or once the budget itself is spent. A past month counts in full.
     */
    fun velocity(spent: Long, budget: Long, month: YearMonth, today: LocalDate): Velocity {
        val days = month.lengthOfMonth()
        val gone = when {
            today.isBefore(month.atDay(1)) -> 0
            today.isAfter(month.atEndOfMonth()) -> days
            else -> today.dayOfMonth
        }
        val expected = if (budget <= 0) 0 else budget * gone / days
        val pace = when {
            budget > 0 && spent > budget -> Pace.OVER
            spent <= expected -> Pace.ON_PACE
            spent <= expected + expected * 15 / 100 -> Pace.A_LITTLE_OVER
            else -> Pace.OVER
        }
        return Velocity(pace, expected, spent - expected)
    }

    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)

    /** TODAY, YESTERDAY, or the day itself (MON 14 DEC), for the ledger's headers. */
    fun dayLabel(day: LocalDate, today: LocalDate): String = when (day) {
        today -> "TODAY"
        today.minusDays(1) -> "YESTERDAY"
        else -> day.format(DAY).uppercase(Locale.UK)
    }

    /** A payee name without numbers and spacing that change from month to month. */
    fun payeeKey(description: String): String =
        description.uppercase(Locale.UK).replace(Regex("[^A-Z ]"), " ").replace(Regex("\\s+"), " ").trim()

    /** Payees paid in at least three different months: rent, bills and subscriptions. */
    fun regularPayees(entries: List<Entry>): Set<String> =
        entries.asSequence().filter { it.pence < 0 && it.category != Categories.TRANSFER }
            .groupBy { payeeKey(it.description) }
            .filter { (key, list) -> key.length >= 3 && list.map { YearMonth.from(it.date) }.toSet().size >= 3 }
            .keys
}
