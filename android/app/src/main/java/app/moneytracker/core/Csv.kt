package app.moneytracker.core

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import java.math.BigDecimal
import java.security.MessageDigest
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.format.ResolverStyle
import java.time.format.DateTimeParseException
import java.util.Locale

/**
 * One transaction as read from a statement or file, before it is stored. Money out is negative. [foreign]: what a
 * shop abroad charged, where the statement prints it apart from the payee.
 */
data class Row(val date: LocalDate, val description: String, val pence: Long, val externalId: String = "", val foreign: Foreign? = null)

/** Thrown with a message that can be shown to you as it is. */
class Unreadable(message: String) : IllegalArgumentException(message)

object Money {
    /** The country on screen; amounts are shown in its currency. Set when the country is switched. */
    @Volatile var country: Country = Country.UK
    val symbol: String get() = country.symbol

    /** A share (0 to 1) as a percentage; small but real amounts show as <1% rather than 0%. */
    fun percent(share: Double): String = when {
        share <= 0.0 -> "0%"
        share < 0.005 -> "<1%"
        else -> "${Math.round(share * 100)}%"
    }

    private val AMOUNT = Regex("[+-]?\\d{1,12}(\\.\\d{0,4})?")

    /** An amount as you would type it: "2.50", with no sign, currency or commas, whatever the eye hides. */
    fun plain(pence: Long): String = BigDecimal.valueOf(pence, 2).toPlainString()

    /**
     * What an amount box holds after an edit from [old] to [new]: digits, and one point. A point typed while
     * there is already one takes its place, so "12.50" with a point typed after the 1 becomes "1.25".
     */
    fun typed(old: String, new: String, max: Int = 9): String {
        val s = new.replace(',', '.').filter { it.isDigit() || it == '.' }
        if (s.count { it == '.' } == 0) return s.take(max)
        val changed = s.commonPrefixWith(old).length
        val point = if (s.getOrNull(changed) == '.') changed else s.lastIndexOf('.')
        val whole = s.substring(0, point).replace(".", "")
        return (whole.ifEmpty { "0" } + "." + s.substring(point + 1).replace(".", "").take(2)).take(max)
    }

    /** "£1,234.50" to 123450. Rejects forms such as 1e999999999, which are very expensive to convert. */
    fun pence(s: String): Long {
        val clean = s.replace("£", "").replace("₹", "").replaceFirst(Regex("(?i)^\\s*(inr|rs\\.?)"), "").replace(",", "").trim()
        if (clean.isEmpty()) return 0
        if (!AMOUNT.matches(clean)) throw NumberFormatException("Not an amount")
        return BigDecimal(clean).movePointRight(2).longValueExact()
    }

    /** An amount money in or out may end in Dr (out) or Cr (in), as Indian statements write them. */
    fun signed(s: String): Long {
        val t = s.trim()
        val lower = t.lowercase(Locale.ROOT)
        return when {
            lower.endsWith("dr") -> -Math.abs(pence(t.dropLast(2)))
            lower.endsWith("cr") -> Math.abs(pence(t.dropLast(2)))
            else -> pence(t)
        }
    }

    /**
     * Privacy: while on, every amount on screen shows as dots. It is snapshot state, so screens that show an
     * amount redraw by themselves when it changes. Text that leaves the app (sharing) passes reveal = true.
     */
    var hidden by androidx.compose.runtime.mutableStateOf(false)
    const val DOTS = "••••••"

    fun format(pence: Long, sign: Boolean = false, reveal: Boolean = false): String {
        if (hidden && !reveal) return country.symbol + DOTS
        val text = country.format(pence)
        return when {
            pence < 0 -> "-$text"
            sign && pence > 0 -> "+$text"
            else -> text
        }
    }
}

/** Characters nobody can see, which can disguise a name or hide words in it for a model. Joiners stay for Indian scripts. The laptop drops the same ones. */
private val HIDDEN = Regex("(?![\\s\u200C\u200D])[\\p{Cf}\\p{Cc}]")

/** Card and account numbers are never stored: runs of six or more digits are replaced. Nor are characters that cannot be seen. */
fun mask(s: String): String = s.replace(HIDDEN, "").replace(Regex("\\d(?:[ -]?\\d){5,}"), "[number]").replace(Regex("\\s+"), " ").trim()

/** A file's name without account numbers; a date such as 2026-10 or 2026-10-31 stays. */
fun maskFile(name: String): String = name.replace(Regex("\\d(?:[ -]?\\d){5,}")) {
    if (FILE_DATE.matches(it.value)) it.value else "[number]"
}.replace(Regex("\\s+"), " ").trim()
private val FILE_DATE = Regex("20\\d\\d[ -](0[1-9]|1[0-2])([ -](0[1-9]|[12]\\d|3[01]))?")

fun sha(s: String, bytes: Int = 12): String =
    MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).take(bytes).joinToString("") { "%02x".format(it) }

/**
 * Reads bank CSV exports, the same way as the laptop: files with a header row (Monzo, most Indian banks)
 * and headerless date,description,amount (HSBC). Lines above the header and a summary below the last
 * transaction are skipped.
 */
object Csv {
    private val DATES = listOf("d/M/uuuu", "uuuu-MM-dd", "d MMM uuuu", "d-MMM-uuuu",
        "d-M-uuuu", "d.M.uuuu", "d/M/uu", "d-M-uu", "d MMM uu", "d-MMM-uu").map {
        DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern(it).toFormatter(Locale.US).withResolverStyle(ResolverStyle.STRICT)
    }

    private val DATE = listOf("date", "transaction date", "txn date", "tran date", "value date", "value dt")
    private val DESCRIPTION = listOf("name", "description", "merchant", "details", "narration", "particulars",
        "transaction details", "remarks", "transaction remarks")
    private val AMOUNT = listOf("amount", "transaction amount")
    private val OUT = listOf("money out", "paid out", "debit", "withdrawal amt", "withdrawal amount", "withdrawal", "withdrawals", "debit amount", "dr")
    private val IN = listOf("money in", "paid in", "credit", "deposit amt", "deposit amount", "deposit", "deposits", "credit amount", "cr")

    /** "Withdrawal Amt. (INR)" and "withdrawal amt" are the same heading. */
    fun heading(s: String): String = s.lowercase(Locale.ROOT).replace(Regex("\\(.*?\\)"), " ").replace(".", " ").replace("*", " ")
        .replace(Regex("\\s+"), " ").trim()

    fun records(text: String): List<List<String>> {
        // Some banks export tab-separated text; the first line with either tells which.
        val first = text.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        val separator = if (first.count { it == '\t' } > first.count { it == ',' }) '\t' else ','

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
                separator -> { row.add(cell.toString()); cell.setLength(0) }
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
        val text = input.removePrefix("\uFEFF")
        val records = records(text)
        if (records.isEmpty()) throw Unreadable("The file is empty.")

        var date = 0; var desc = 1; var amount = 2; var id = -1; var out = -1; var inn = -1; var first = 0
        if (date(records[0][0]) == null) {
            // The header is the first of the opening lines that names a date, a description and an amount.
            var header = -1
            for (n in 0 until minOf(records.size, 40)) {
                val h = records[n].map { heading(it) }
                date = column(h, DATE); desc = column(h, DESCRIPTION); amount = column(h, AMOUNT)
                out = column(h, OUT); inn = column(h, IN); id = column(h, listOf("transaction id"))
                if (date >= 0 && desc >= 0 && (amount >= 0 || out >= 0)) { header = n; break }
            }
            if (header < 0) throw Unreadable("Could not find date, description and amount columns.")
            first = header + 1
        }
        // A summary may follow the last transaction: from there on, no line starts with a date.
        var end = records.size
        while (end > first && date(cell(records[end - 1], date)) == null) end--
        val rows = mutableListOf<Row>()
        for (n in first until end) {
            val r = records[n]
            val d = date(cell(r, date))
            if (d == null) {
                // A separator line (such as ****) between the header and the first transaction.
                if (rows.isEmpty() && cell(r, date).matches(Regex("[*=\\-\\s]*"))) continue
                throw Unreadable("Row ${n + 1}: unrecognised date.")
            }
            // One wrong year would open the app on a month decades away.
            if (!likely(d, LocalDate.now())) throw Unreadable("Row ${n + 1}: the year in ${cell(r, date)} looks wrong.")
            val pence = try {
                if (amount >= 0) Money.signed(cell(r, amount))
                else Math.abs(Money.signed(cell(r, inn))) - Math.abs(Money.signed(cell(r, out)))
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

    private fun column(header: List<String>, names: List<String>): Int =
        names.map { header.indexOf(it) }.firstOrNull { it >= 0 } ?: -1

    private fun cell(row: List<String>, i: Int) = if (i >= 0 && i < row.size) row[i].trim() else ""

    /** A bank lists what has happened, and at most a little of what is about to. */
    internal fun likely(d: LocalDate, today: LocalDate) = d.year >= 2000 && !d.isAfter(today.plusDays(31))

    /** Null for anything that is not a date, such as 31/02/2026. */
    fun date(s: String): LocalDate? {
        for (f in DATES) {
            try { return LocalDate.parse(s.trim(), f) } catch (_: DateTimeParseException) { }
        }
        return null
    }
}

internal val STATEMENT_DATE: DateTimeFormatter =
    DateTimeFormatterBuilder().parseCaseInsensitive().appendPattern("dd MMM uu").toFormatter(Locale.US).withResolverStyle(ResolverStyle.STRICT)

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

/** What [repeats] groups payments by: account, date and amount. */
fun paymentKey(account: String, date: String, pence: Long) = "$account|$date|$pence"

/**
 * Which of the rows offered (their [keys], from [paymentKey], and [ids]) repeat bank payments already
 * [held], and so are left out. The same payment read from two layouts of a statement gets two ids when
 * the layouts wrap its description differently, so ids alone do not catch it. For each account, date and
 * amount, only the rows beyond those already held are added: two real payments of the same amount on the
 * same day both count, and a yearly statement does not add January again after January's monthly one.
 * The laptop keeps to the same rule (Store.repeats).
 */
fun repeats(held: Map<String, Set<String>>, keys: List<String>, ids: List<String>): Set<String> {
    val offered = LinkedHashMap<String, MutableList<String>>()
    keys.forEachIndexed { i, k -> offered.getOrPut(k) { mutableListOf() } += ids[i] }
    val out = HashSet<String>()
    for ((key, group) in offered) {
        val have = held[key].orEmpty()
        var room = maxOf(0, group.size - have.size)
        for (id in group) {
            if (id in have) continue
            if (room > 0) room-- else out += id
        }
    }
    return out
}
