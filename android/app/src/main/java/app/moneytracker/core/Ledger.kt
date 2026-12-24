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
    /** The part of the same bill paid by gift card, counted in [pence]. Only on the payments the screens list. */
    val gift: GiftPart? = null,
    /** The days its bills were ordered, where that is not the bank's date. */
    val ordered: List<LocalDate> = emptyList(),
    /** Its other half, when it was given back or gave a payment back. */
    val refund: Refund? = null,
) {
    /** What it counts for in spending and income: less what was given back. The bank's own figure stays [pence]. */
    val counted: Long get() = pence - (refund?.let { if (pence > 0) it.pence else -it.pence } ?: 0)
    val paidWith: String get() = if (gift == null || account == GiftCards.ACCOUNT) account else "$account + ${Money.format(gift.value)} by gift card"
    /** No bank statement gave it its date, so that may be corrected: it is from a bill, or typed in here. */
    val ownDate: Boolean get() = pence <= 0 && (typedIn || account in listOf("Awaiting statement", GiftCards.ACCOUNT, "Cash"))
    /** What the bank took of it. */
    val paid: Long get() = pence + (gift?.value ?: 0)
}

/** [value]: what came off the card. [cost]: what that cost you, which is less for a card bought at a discount. */
data class GiftPart(val id: String, val value: Long, val cost: Long)

/** The views of the Transactions tab, in the order their tabs show; the calendar opens from the icon at the top. */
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

/** [parts]: for a category with subcategories, what each of them (and the category itself) adds up to. */
data class CategoryShare(val name: String, val pence: Long, val share: Double, val accounts: List<String>, val count: Int,
                         val parts: List<CategoryShare> = emptyList())

/** A run of days inside a month, as the monthly view shows them. */
data class Stretch(val number: Int, val from: LocalDate, val to: LocalDate, val count: Int, val income: Long, val outcome: Long, val saved: Long = 0)

/**
 * Money put into savings and taken back out, up to a day. [start] is what was there before the first statement, if you
 * said so (0: not used). [held] is what should be there now, before any interest.
 */
data class SavingsPot(val putIn: Long, val takenOut: Long, val payments: List<Entry>, val start: Long = 0) {
    val held: Long get() = start + putIn - takenOut
}

data class MonthBlock(val month: YearMonth, val totals: Totals, val stretches: List<Stretch>)

/** An account's balance before its earliest imported statement that prints one (statement starting [date]). */
data class Opening(val account: String, val date: LocalDate, val pence: Long)

object Ledger {
    fun isSpending(e: Entry) = e.category !in Categories.NOT_SPENDING

    /** Refunds in a shop's category reduce its spending, as on the laptop. */
    fun totals(entries: List<Entry>): Totals = Totals(
        income = entries.filter { it.category == Categories.INCOME }.sumOf { it.counted },
        outcome = -entries.filter(::isSpending).sumOf { it.counted },
        india = -entries.filter { it.category == Categories.INDIA }.sumOf { it.pence },
        saved = -entries.filter { it.category == Categories.SAVINGS }.sumOf { it.pence },
    )

    fun isSaving(e: Entry) = e.category == Categories.SAVINGS

    /** Every payment in the Savings category up to the end of [day], newest first, and what they add up to. */
    fun savings(entries: List<Entry>, day: LocalDate = LocalDate.MAX, start: Long = 0): SavingsPot {
        val mine = entries.filter { isSaving(it) && !it.date.isAfter(day) }.sortedWith(compareByDescending<Entry> { it.date }.thenBy { it.pence })
        return SavingsPot(-mine.filter { it.pence < 0 }.sumOf { it.pence }, mine.filter { it.pence > 0 }.sumOf { it.pence }, mine, start)
    }

    /** The day to open on: today if it has payments, else the latest day that has any (never a future one). */
    fun lastActiveDay(entries: List<Entry>, today: LocalDate): LocalDate =
        if (entries.any { it.date == today }) today
        else entries.map { it.date }.filter { !it.isAfter(today) }.maxOrNull() ?: today

    /** The nearest day before ([by] < 0) or after [from] that has payments, or null when there is none. */
    fun nextActiveDay(entries: List<Entry>, from: LocalDate, by: Int): LocalDate? =
        if (by < 0) entries.map { it.date }.filter { it.isBefore(from) }.maxOrNull()
        else entries.map { it.date }.filter { it.isAfter(from) }.minOrNull()

    /** The month to open on: this month if it has payments, else the latest month that has any. */
    fun lastActiveMonth(entries: List<Entry>, today: LocalDate): java.time.YearMonth =
        java.time.YearMonth.from(
            if (entries.any { java.time.YearMonth.from(it.date) == java.time.YearMonth.from(today) }) today
            else lastActiveDay(entries, today))

    /**
     * Accounts that hold no bank money: cash typed in, gift cards and points. Their payments are counted
     * as spending, but they don't change what is in the bank (the cash was withdrawn, the card was bought).
     */
    val NOT_BANK = setOf("Cash", "Gift card", "WOW points")

    fun inBank(e: Entry) = e.account !in NOT_BANK

    /**
     * A credit card holds no money of yours: its balance is what you owe. Buying adds to it, repaying from
     * a bank account (or a refund) takes it down, and the credit limit is the bank's money, never counted.
     */
    fun isCreditCard(account: String) = account.contains("credit card", ignoreCase = true)

    /** A card can begin with a debt, never with money: a figure above zero is its limit typed in by mistake. */
    fun counts(o: Opening) = !isCreditCard(o.account) || o.pence <= 0

    /** Money already in the accounts when their statements begin, counted from that statement's month on. */
    private fun opened(openings: List<Opening>, month: java.time.YearMonth) =
        openings.filter { counts(it) && !java.time.YearMonth.from(it.date).isAfter(month) }.sumOf { it.pence }

    /**
     * The money in the bank and card accounts as [month] begins: each account's opening balance plus every
     * payment on them before the month. Everything that left counts (spending, savings, money sent abroad,
     * gift cards bought); a move between two of your own accounts cancels out. A salary on the 28th is
     * still there to spend the next month.
     */
    fun broughtForward(entries: List<Entry>, month: java.time.YearMonth, openings: List<Opening> = emptyList()): Long =
        entries.filter { inBank(it) && it.date.isBefore(month.atDay(1)) }.sumOf { it.pence } + opened(openings, month)

    /**
     * The money in the bank and card accounts at the end of [day], worked out as [broughtForward]. At a
     * month's end it is the Stats tab's carried forward. It matches the banks' own figures when every
     * account's statements are imported from the first one with an opening balance.
     */
    fun balanceAt(entries: List<Entry>, day: LocalDate, openings: List<Opening> = emptyList()): Long =
        entries.filter { inBank(it) && !it.date.isAfter(day) }.sumOf { it.pence } + opened(openings, java.time.YearMonth.from(day))

    /** Bills paid by card whose bank payment has not arrived yet: spent, but no account of its own. */
    const val AWAITING = "Awaiting statement"

    /** What makes up [balanceAt]: [bank] + [cards] + [waiting]. Owed on cards is negative, as are bills awaiting a statement. */
    data class Standing(val bank: Long, val cards: Long, val waiting: Long)

    fun standing(entries: List<Entry>, day: LocalDate, openings: List<Opening> = emptyList()): Standing {
        val (cards, others) = entries.partition { isCreditCard(it.account) }
        val (waiting, bank) = others.partition { it.account == AWAITING }
        val (owed, held) = openings.partition { isCreditCard(it.account) }
        return Standing(balanceAt(bank, day, held), balanceAt(cards, day, owed), balanceAt(waiting, day))
    }

    /**
     * The opening balance that makes [account] hold [held] at the end of [day]. It is dated from the first
     * payment, and before any opening already known, so that it takes that one's place here and on the laptop.
     */
    fun openingFor(entries: List<Entry>, openings: List<Opening>, account: String, day: LocalDate, held: Long): Opening {
        val mine = entries.filter { it.account == account }
        val first = mine.minOfOrNull { it.date } ?: day
        val known = openings.firstOrNull { it.account == account && counts(it) }?.date?.minusDays(1)
        return Opening(account, if (known != null && known.isBefore(first)) known else first, held - mine.filter { !it.date.isAfter(day) }.sumOf { it.pence })
    }

    /** One calendar day: all money in, all money out (less refunds), how many payments, and savings apart (below zero when put in). */
    data class Day(val moneyIn: Long, val moneyOut: Long, val count: Int, val savings: Long = 0)

    /** Every payment counts on the calendar, transfers included, so no payment is hidden. */
    fun calendarDays(entries: List<Entry>, month: YearMonth): Map<Int, Day> =
        entries.filter { YearMonth.from(it.date) == month }.groupBy { it.date.dayOfMonth }.mapValues { (_, list) ->
            val (saving, other) = list.partition(::isSaving)
            Day(other.filter { it.pence > 0 }.sumOf { it.counted }, -other.filter { it.pence < 0 }.sumOf { it.counted }, list.size, saving.sumOf { it.pence })
        }

    fun within(entries: List<Entry>, from: LocalDate, to: LocalDate) =
        entries.filter { !it.date.isBefore(from) && !it.date.isAfter(to) }

    /** The payments counted in a category's spending, newest first, as listed under it on the chart. */
    /** A category's payments, its subcategories' included ([parents]: subcategory to the category it is under). */
    fun paymentsIn(entries: List<Entry>, category: String, parents: Map<String, String> = emptyMap()): List<Entry> =
        entries.filter { (it.category == category || parents[it.category] == category) && isSpending(it) }.sortedWith(compareByDescending<Entry> { it.date }.thenBy { it.pence })

    /**
     * Spending per category, biggest first. With [parents], a subcategory counts towards the category it is
     * under, and is listed in that category's [CategoryShare.parts].
     */
    fun byCategory(entries: List<Entry>, parents: Map<String, String> = emptyMap()): List<CategoryShare> {
        if (parents.isEmpty()) return flat(entries)
        val own = flat(entries)
        val total = own.sumOf { it.pence }
        val spending = entries.filter(::isSpending).groupBy { parents[it.category] ?: it.category }
            .filter { (_, list) -> -list.sumOf { it.counted } > 0 }
        return spending.map { (name, list) ->
            val pence = -list.sumOf { it.counted }
            val parts = own.filter { it.name == name || parents[it.name] == name }
            CategoryShare(name, pence, if (total > 0) pence.toDouble() / total else 0.0, list.map { it.account }.distinct().sorted(),
                list.size, if (parts.any { it.name != name }) parts else emptyList())
        }.sortedByDescending { it.pence }
    }

    private fun flat(entries: List<Entry>): List<CategoryShare> {
        val spending = entries.filter(::isSpending).groupBy { it.category }
            .mapValues { (_, list) -> list }
            .filter { (_, list) -> -list.sumOf { it.counted } > 0 }
        val total = spending.values.sumOf { list -> -list.sumOf { it.counted } }
        return spending.map { (name, list) ->
            val pence = -list.sumOf { it.counted }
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
                    Stretch(i + 1, month.atDay(a), month.atDay(b), list.size, t.income, t.outcome, t.saved)
                }
            }
            MonthBlock(month, totals(inMonth), stretches)
        }.filter { it.stretches.isNotEmpty() }
    }

    /** Budget use per category for a month; a parent's total includes its children. */
    fun budgetUse(entries: List<Entry>, month: YearMonth, budgets: List<Budget>, parents: Map<String, String> = emptyMap()): List<BudgetUse> {
        val inMonth = entries.filter { YearMonth.from(it.date) == month }
        // A subcategory's budget counts its own spending; a parent's counts its subcategories too.
        val spent = flat(inMonth).associate { it.name to it.pence } + byCategory(inMonth, parents).associate { it.name to it.pence }
        return budgets.filter { it.covers(month) }.map { BudgetUse(it.category, spent[it.category] ?: 0L, it.pence, it.last) }
            .sortedByDescending { it.spent.toDouble() / it.budget }
    }
}
