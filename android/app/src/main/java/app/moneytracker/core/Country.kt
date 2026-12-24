package app.moneytracker.core

import java.util.Locale

/**
 * Each country's money is kept in its own encrypted database, so totals, budgets and categories never
 * mix currencies. Amounts are whole units of the smallest coin (pence, paise). Matches the laptop's Country.
 */
enum class Country(val code: String, val label: String, val symbol: String, val file: String) {
    UK("uk", "UK", "£", "money.db"),
    INDIA("in", "India", "₹", "money-in.db");

    /** The three letters banks write for its money. */
    val currency: String get() = if (this == INDIA) "INR" else "GBP"

    /** An amount the way people in the country write it: £1,234.50 or ₹1,23,456.50. */
    fun format(minor: Long): String {
        val abs = Math.abs(minor)
        val whole = abs / 100
        val grouped = if (this == INDIA) indian(whole) else String.format(Locale.UK, "%,d", whole)
        return symbol + grouped + String.format(Locale.ROOT, ".%02d", abs % 100)
    }

    /** Whole amount only, for chart labels: £1,234 or ₹1,23,456. */
    fun short(minor: Long): String {
        val whole = Math.abs(minor) / 100
        return (if (minor < 0) "-" else "") + symbol + if (this == INDIA) indian(whole) else String.format(Locale.UK, "%,d", whole)
    }

    companion object {
        fun of(code: String?): Country = entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: UK

        /** The last three digits form one group; the rest are grouped in twos (lakh, crore). */
        private fun indian(n: Long): String {
            val digits = n.toString()
            if (digits.length <= 3) return digits
            val head = digits.substring(0, digits.length - 3)
            val out = StringBuilder()
            for (i in head.indices) {
                if (i > 0 && (head.length - i) % 2 == 0) out.append(',')
                out.append(head[i])
            }
            return out.append(',').append(digits.takeLast(3)).toString()
        }
    }
}
