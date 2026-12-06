package app.moneytracker.core

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.TemporalAdjusters

/** A stored transaction as the screens see it. Money out is negative. */
data class Entry(
    val id: String,
    val date: LocalDate,
    val account: String,
    val description: String,
    val pence: Long,
    val category: String,
    val note: String = "",
    val manual: Boolean = false,
    val matched: Boolean = false,
    /** Typed in on this phone, rather than read from a statement. */
    val typedIn: Boolean = false,
)

/** The views of the Transactions tab, in the order their tabs show. */
enum class Mode(val label: String) { DAY("Day"), WEEK("Week"), MONTH("Month"), YEAR("Year"), CALENDAR("Calendar") }

/** The stretch of time a screen shows: a day, a week (Monday to Sunday), a month or a year. */
data class Period(val mode: Mode, val anchor: LocalDate) {
    val from: LocalDate get() = when (mode) {
        Mode.DAY -> anchor
        Mode.WEEK -> anchor.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        Mode.MONTH -> anchor.withDayOfMonth(1)
        Mode.YEAR -> anchor.withDayOfYear(1) // the year view lists it month by month
        Mode.CALENDAR -> anchor.withDayOfMonth(1)
    }
    val to: LocalDate get() = when (mode) {
        Mode.DAY -> anchor
        Mode.WEEK -> from.plusDays(6)
        Mode.MONTH -> anchor.with(TemporalAdjusters.lastDayOfMonth())
        Mode.YEAR -> anchor.with(TemporalAdjusters.lastDayOfYear())
        Mode.CALENDAR -> anchor.with(TemporalAdjusters.lastDayOfMonth())
    }

    fun step(by: Long): Period = copy(anchor = when (mode) {
        Mode.DAY -> anchor.plusDays(by)
        Mode.WEEK -> anchor.plusWeeks(by)
        Mode.MONTH -> anchor.plusMonths(by)
        Mode.YEAR -> anchor.plusYears(by)
        Mode.CALENDAR -> anchor.plusMonths(by)
    })

    operator fun contains(date: LocalDate) = !date.isBefore(from) && !date.isAfter(to)
}

data class Totals(val income: Long, val outcome: Long, val india: Long, val saved: Long = 0) {
    /** What is left: income less UK spending, money sent to India and money moved into savings. */
    val total: Long get() = income - outcome - india - saved
}

data class CategoryShare(val name: String, val pence: Long, val share: Double, val accounts: List<String>, val count: Int)

/** A run of days inside a month, as the monthly view shows them. */
data class Stretch(val number: Int, val from: LocalDate, val to: LocalDate, val count: Int, val income: Long, val outcome: Long)

data class MonthBlock(val month: YearMonth, val totals: Totals, val stretches: List<Stretch>)

/** An account's balance before its earliest imported statement that prints one (statement starting [date]). */
data class Opening(val account: String, val date: LocalDate, val pence: Long)

object Ledger {
    fun isSpending(e: Entry) = e.category !in Categories.NOT_SPENDING

    /** Refunds in a shop's category reduce its spending, as on the laptop. */
    fun totals(entries: List<Entry>): Totals = Totals(
        income = entries.filter { it.category == Categories.INCOME }.sumOf { it.pence },
        outcome = -entries.filter(::isSpending).sumOf { it.pence },
        india = -entries.filter { it.category == Categories.INDIA }.sumOf { it.pence },
        saved = -entries.filter { it.category == Categories.SAVINGS }.sumOf { it.pence },
    )

    /** The day to open on: today if it has payments, else the latest day that has any (never a future one). */
    fun lastActiveDay(entries: List<Entry>, today: LocalDate): LocalDate =
        if (entries.any { it.date == today }) today
        else entries.map { it.date }.filter { !it.isAfter(today) }.maxOrNull() ?: today

    /** The month to open on: this month if it has payments, else the latest month that has any. */
    fun lastActiveMonth(entries: List<Entry>, today: LocalDate): java.time.YearMonth =
        java.time.YearMonth.from(
            if (entries.any { java.time.YearMonth.from(it.date) == java.time.YearMonth.from(today) }) today
            else lastActiveDay(entries, today))

    /**
     * What was left from every month before [month]: income less spending, India and savings. Money is
     * not lost at a month's end; a salary on the 28th is still there to spend the next month.
     */
    fun broughtForward(entries: List<Entry>, month: java.time.YearMonth, openings: List<Opening> = emptyList()): Long =
        totals(entries.filter { it.date.isBefore(month.atDay(1)) }).total +
            // Money already in an account when its statements begin, from that statement's month on.
            openings.filter { !java.time.YearMonth.from(it.date).isAfter(month) }.sumOf { it.pence }

    /**
     * The money in the accounts at the end of [day]: every account's opening balance (from its statement's
     * month on) plus what came in less what went out, up to that day. The same as the Stats tab's carried
     * forward at a month's end.
     */
    fun balanceAt(entries: List<Entry>, day: LocalDate, openings: List<Opening> = emptyList()): Long =
        totals(entries.filter { !it.date.isAfter(day) }).total +
            openings.filter { !java.time.YearMonth.from(it.date).isAfter(java.time.YearMonth.from(day)) }.sumOf { it.pence }

    fun within(entries: List<Entry>, from: LocalDate, to: LocalDate) =
        entries.filter { !it.date.isBefore(from) && !it.date.isAfter(to) }

    /** The payments counted in a category's spending, newest first, as listed under it on the chart. */
    fun paymentsIn(entries: List<Entry>, category: String): List<Entry> =
        entries.filter { it.category == category && isSpending(it) }.sortedWith(compareByDescending<Entry> { it.date }.thenBy { it.pence })

    fun byCategory(entries: List<Entry>): List<CategoryShare> {
        val spending = entries.filter(::isSpending).groupBy { it.category }
            .mapValues { (_, list) -> list }
            .filter { (_, list) -> -list.sumOf { it.pence } > 0 }
        val total = spending.values.sumOf { list -> -list.sumOf { it.pence } }
        return spending.map { (name, list) ->
            val pence = -list.sumOf { it.pence }
            CategoryShare(name, pence, if (total > 0) pence.toDouble() / total else 0.0,
                list.map { it.account }.distinct().sorted(), list.size)
        }.sortedByDescending { it.pence }
    }

    fun byDay(entries: List<Entry>): List<Pair<LocalDate, List<Entry>>> =
        entries.groupBy { it.date }.toSortedMap(reverseOrder()).map { (day, list) -> day to list.sortedBy { it.description } }

    /** Each month of the year, newest first, split into stretches of up to ten days (1–10, 11–20, 21–end). */
    fun months(entries: List<Entry>, year: Int, today: LocalDate = LocalDate.now()): List<MonthBlock> {
        val last = if (today.year == year) today.monthValue else 12
        return (last downTo 1).map { m ->
            val month = YearMonth.of(year, m)
            val inMonth = entries.filter { YearMonth.from(it.date) == month }
            val cuts = listOf(1 to 10, 11 to 20, 21 to month.lengthOfMonth())
            val stretches = cuts.mapIndexedNotNull { i, (a, b) ->
                val list = inMonth.filter { it.date.dayOfMonth in a..b }
                if (list.isEmpty()) null
                else {
                    val t = totals(list)
                    Stretch(i + 1, month.atDay(a), month.atDay(b), list.size, t.income, t.outcome)
                }
            }
            MonthBlock(month, totals(inMonth), stretches)
        }.filter { it.stretches.isNotEmpty() }
    }

    /** Net money for each day of the month: positive days in green, spending days in red. */
    fun calendar(entries: List<Entry>, month: YearMonth): Map<Int, Totals> =
        entries.filter { YearMonth.from(it.date) == month }.groupBy { it.date.dayOfMonth }.mapValues { totals(it.value) }

    /** Budget use per category for a month; a parent's total includes its children. */
    fun budgetUse(entries: List<Entry>, month: YearMonth, budgets: List<Budget>): List<BudgetUse> {
        val spent = byCategory(entries.filter { YearMonth.from(it.date) == month }).associate { it.name to it.pence }
        return budgets.filter { it.covers(month) }.map { BudgetUse(it.category, spent[it.category] ?: 0L, it.pence, it.last) }
            .sortedByDescending { it.spent.toDouble() / it.budget }
    }
}
