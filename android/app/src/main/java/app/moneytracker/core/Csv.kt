package app.moneytracker.core

import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.DateTimeParseException
import java.util.Locale

/** One transaction as read from a statement or file, before it is stored. Money out is negative. */
data class Row(val date: LocalDate, val description: String, val pence: Long, val externalId: String = "")

/** Thrown with a message that can be shown to you as it is. */
class Unreadable(message: String) : IllegalArgumentException(message)

object Money {
    /** A share (0 to 1) as a percentage; small but real amounts show as <1% rather than 0%. */
    fun percent(share: Double): String = when {
        share <= 0.0 -> "0%"
        share < 0.005 -> "<1%"
        else -> "${Math.round(share * 100)}%"
    }

    private val AMOUNT = Regex("[+-]?\\d{1,12}(\\.\\d{0,4})?")

    /** "£1,234.50" to 123450. Rejects forms such as 1e999999999, which are very expensive to convert. */
    fun pence(s: String): Long {
        val clean = s.replace("£", "").replace(",", "").trim()
        if (clean.isEmpty()) return 0
        if (!AMOUNT.matches(clean)) throw NumberFormatException("Not an amount")
        return BigDecimal(clean).movePointRight(2).longValueExact()
    }

    fun format(pence: Long, sign: Boolean = false): String {
        val abs = Math.abs(pence)
        val text = "£" + String.format(Locale.UK, "%,d.%02d", abs / 100, abs % 100)
        return when {
            pence < 0 -> "-$text"
            sign && pence > 0 -> "+$text"
            else -> text
        }
    }
}

/** Card and account numbers are never stored: runs of six or more digits are replaced. */
fun mask(s: String): String = s.replace(Regex("\\d(?:[ -]?\\d){5,}"), "[number]").replace(Regex("\\s+"), " ").trim()

fun sha(s: String, bytes: Int = 12): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(bytes).joinToString("") { "%02x".format(it) }

/** Reads bank CSV exports: files with a header row (Monzo) and headerless date,description,amount (HSBC). */
object Csv {
    private val DATES = listOf("d/M/uuuu", "uuuu-MM-dd", "d MMM uuuu", "d-MMM-uuuu").map {
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(it).toFormatter(Locale.US)
    }

    fun records(text: String): List<List<String>> {
        val out = mutableListOf<List<String>>()
        var row = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (quoted) {
                if (c != '"') cell.append(c)
                else if (i + 1 < text.length && text[i + 1] == '"') { cell.append('"'); i++ }
                else quoted = false
            } else when (c) {
                '"' -> quoted = true
                ',' -> { row.add(cell.toString()); cell.setLength(0) }
                '\n' -> { row.add(cell.toString()); cell.setLength(0); out.add(row); row = mutableListOf() }
                '\r' -> {}
                else -> cell.append(c)
            }
            i++
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) { row.add(cell.toString()); out.add(row) }
        return out.filterNot { r -> r.all { it.isBlank() } }
    }

    /** @param flipSign for card exports that list purchases as positive numbers */
    fun parse(input: String, flipSign: Boolean = false): List<Row> {
        val text = input.removePrefix("﻿")
        val records = records(text)
        if (records.isEmpty()) throw Unreadable("The file is empty.")

        var date = 0; var desc = 1; var amount = 2; var id = -1; var out = -1; var inn = -1; var first = 0
        if (date(records[0][0]) == null) {
            val h = records[0].map { it.trim().lowercase(Locale.UK) }
            date = column(h, "date", "transaction date")
            desc = column(h, "name", "description", "merchant", "details")
            amount = column(h, "amount")
            out = column(h, "money out", "paid out", "debit")
            inn = column(h, "money in", "paid in", "credit")
            id = column(h, "transaction id")
            first = 1
            if (date < 0 || desc < 0 || (amount < 0 && out < 0))
                throw Unreadable("Could not find date, description and amount columns.")
        }
        val rows = mutableListOf<Row>()
        for (n in first until records.size) {
            val r = records[n]
            val d = date(cell(r, date)) ?: throw Unreadable("Row ${n + 1}: unrecognised date.")
            val pence = try {
                if (amount >= 0) Money.pence(cell(r, amount))
                else Math.abs(Money.pence(cell(r, inn))) - Math.abs(Money.pence(cell(r, out)))
            } catch (e: NumberFormatException) {
                throw Unreadable("Row ${n + 1}: unrecognised amount.")
            } catch (e: ArithmeticException) {
                throw Unreadable("Row ${n + 1}: unrecognised amount.")
            }
            if (pence == 0L) continue // card checks and declined payments
            rows.add(Row(d, cell(r, desc), if (flipSign) -pence else pence, cell(r, id)))
        }
        return rows
    }

    private fun column(header: List<String>, vararg names: String): Int =
        names.map { header.indexOf(it) }.firstOrNull { it >= 0 } ?: -1

    private fun cell(row: List<String>, i: Int) = if (i >= 0 && i < row.size) row[i].trim() else ""

    fun date(s: String): LocalDate? {
        for (f in DATES) {
            try { return LocalDate.parse(s.trim(), f) } catch (_: DateTimeParseException) { }
        }
        return null
    }
}

internal val STATEMENT_DATE: DateTimeFormatter =
    DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd MMM yy").toFormatter(Locale.US)

internal fun unreadable(why: String) = Unreadable("Statement not imported: $why.")

internal fun pounds(pence: Long) = String.format(Locale.UK, "%.2f", Math.abs(pence) / 100.0)

/**
 * The id each imported row is stored under. The laptop gives the same ids (Store.idsFor), so a statement
 * imported on both is counted once when they sync. Two identical purchases on one day are both real, so
 * they are numbered.
 */
fun idsFor(account: String, rows: List<Row>): List<String> {
    val seen = HashMap<String, Int>()
    return rows.map { r ->
        val key = "$account|${r.date}|${r.pence}|${mask(r.description)}"
        if (r.externalId.isEmpty()) sha("$key|${seen.merge(key, 1, Int::plus)}") else sha("$account|${r.externalId}")
    }
}
