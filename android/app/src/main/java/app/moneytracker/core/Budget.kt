package app.moneytracker.core

import java.time.YearMonth

/**
 * A monthly spending limit for a category over a run of months: one month, twelve when it repeats
 * (set through the personal agent on the laptop), or no end when set here or on the dashboard.
 */
data class Budget(val category: String, val pence: Long, val first: YearMonth? = null, val last: YearMonth? = null) {
    fun covers(month: YearMonth) = pence > 0 && (first == null || first <= month) && (last == null || last >= month)
}

/** How a budget stands in a month. */
data class BudgetUse(val category: String, val spent: Long, val budget: Long, val last: YearMonth?) {
    val over get() = spent > budget
}

object BudgetCheck {
    /** Over-budget categories in a month, worst first, as short sentences for a warning. */
    fun warnings(use: List<BudgetUse>): List<String> = use.filter { it.over }
        .sortedByDescending { it.spent - it.budget }
        .map { "${it.category} is over budget by ${Money.format(it.spent - it.budget)}" }
}
