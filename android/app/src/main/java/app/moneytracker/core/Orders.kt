package app.moneytracker.core

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Bills and the bank payments they were charged in, where that is not one for one. As on the laptop (Store.joinWaiting). */
object Orders {
    data class Paid(val id: String, val date: LocalDate, val pence: Long)

    /**
     * Several waiting bills a shop charged as one: they add up exactly to one of its payments, each paid from a day
     * before to four days after. Only where nothing else fits any of them.
     */
    fun joined(waiting: List<Paid>, payments: List<Paid>): List<Pair<Paid, List<Paid>>> {
        val fits = mutableListOf<Pair<Paid, List<Paid>>>()
        for (p in payments) {
            val near = waiting.filter { ChronoUnit.DAYS.between(it.date, p.date) in -1..4 }
            if (near.size !in 2..12) continue // more have too many ways to add up: left waiting
            for (mask in 3 until (1 shl near.size)) {
                if (Integer.bitCount(mask) < 2) continue
                val some = near.filterIndexed { i, _ -> mask shr i and 1 == 1 }
                if (some.sumOf { it.pence } == p.pence) fits += p to some
            }
        }
        return fits.filter { fit -> fits.none { it !== fit && (it.first == fit.first || it.second.any(fit.second::contains)) } }
    }

    /**
     * The payment for a [bill] whose gift card line could not be read, as on the laptop (Store.coverByGift): its shop's
     * only one ([payments]) of those days, smaller by a whole number of pounds. The rest is what gift cards paid.
     */
    fun covered(bill: Paid, waiting: List<Paid>, payments: List<Paid>): Paid? =
        if (waiting.any { it != bill && kotlin.math.abs(ChronoUnit.DAYS.between(it.date, bill.date)) <= 5 }) null
        else payments.filter { ChronoUnit.DAYS.between(bill.date, it.date) in -1..4 }.singleOrNull()
            ?.takeIf { it.pence > bill.pence && (it.pence - bill.pence) % 100 == 0L }

    /** Whether every line of a bill is among [there]. */
    fun holds(there: List<BillItem>, bill: List<BillItem>): Boolean {
        val left = there.mapTo(mutableListOf()) { it.pence to it.name.lowercase() }
        return bill.isNotEmpty() && bill.all { left.remove(it.pence to it.name.lowercase()) }
    }

    private val short = DateTimeFormatter.ofPattern("d MMM", Locale.UK)
    private val long = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.UK)

    fun short(days: List<LocalDate>) = "ordered " + days.joinToString(" and ") { it.format(short) }
    fun day(day: LocalDate): String = day.format(long)
    fun long(days: List<LocalDate>) = "Ordered " + days.joinToString(" and ") { it.format(long) }

    /** What a search for a payment's order date may be typed as: 31 July 2026, 31 Jul or 2026-07-31. */
    fun words(days: List<LocalDate>) = days.joinToString("") { " " + it.format(long) + " " + it.format(short) + " " + it }
}
