package app.moneytracker.core

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Indian bank narrations carry UPI IDs, IFSC codes and reference numbers around the payee's name. Only
 * the words that say who was paid and why are kept, the same as the laptop's Narration.
 */
object Narration {
    private val PARTS = Regex("[-:/]+")
    private val IFSC = Regex("[A-Z]{4}0[A-Z0-9]{6}")
    private val NUMBERISH = Regex("[A-Za-z]{0,6}\\d{6,}[A-Za-z0-9]*")

    fun clean(narration: String): String {
        val kept = narration.trim().split(PARTS).map { it.trim() }.filter { p ->
            p.isNotEmpty() && '@' !in p && '*' !in p && !IFSC.matches(p) && !NUMBERISH.matches(p)
        }
        val out = kept.joinToString("-").replace(Regex("\\s+"), " ").trim()
        return out.ifEmpty { narration.trim() }
    }

    /** Lines are cut at a fixed width: a cut next to a separator joins without a space, any other with one. */
    fun join(first: String, next: String): String {
        if (first.isEmpty()) return next
        val tight = first.matches(Regex(".*[-@./:]$")) || next.matches(Regex("^[-@./:].*"))
        return first + (if (tight) "" else " ") + next
    }
}

/** What a reader that knows the balances returns: the rows, and the balance before the first of them. */
data class Parsed(val rows: List<Row>, val opening: Long)

private class IndiaLine(val date: LocalDate, val text: StringBuilder, val amount: Long, val balance: Long)

private fun rupees(paise: Long) = Country.INDIA.format(paise)

/** HDFC Bank savings account statement, read as the laptop reads it (HdfcStatement). */
object Hdfc {
    private val ROW = Regex("^(\\d\\d/\\d\\d/\\d\\d)\\s+(.+?)\\s+(\\d\\d/\\d\\d/\\d\\d)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)$")
    private val REF = Regex("\\s+(?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{8,}$")
    private val SUMMARY = Regex("(?m)^\\s*(-?[\\d,]+\\.\\d\\d)\\s+(\\d+)\\s+(\\d+)\\s+([\\d,]+\\.\\d\\d)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)\\s*$")
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/uu", Locale.UK)

    fun matches(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return ("hdfcbank" in lower || "hdfc bank" in lower) && "Narration" in text && "Chq./Ref.No." in text && "STATEMENT SUMMARY" in text
    }

    fun parse(text: String): List<Row> = read(text).rows

    /** The rows, and the balance before the first of them (the statement's opening balance). */
    fun read(text: String): Parsed {
        val at = text.indexOf("STATEMENT SUMMARY")
        val s = (if (at >= 0) SUMMARY.find(text.substring(at)) else null)
            ?: throw unreadable("its summary (opening balance and totals) could not be found")
        val opening = Money.pence(s.groupValues[1]); val debits = Money.pence(s.groupValues[4])
        val credits = Money.pence(s.groupValues[5]); val closing = Money.pence(s.groupValues[6])
        val debitCount = s.groupValues[2].toInt(); val creditCount = s.groupValues[3].toInt()

        val lines = mutableListOf<IndiaLine>()
        var header = false
        var footer = false
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("Page No")) { header = true; footer = false; continue }
            if (line.startsWith("STATEMENT SUMMARY")) break
            if (header) { if ("Statement of" in line) header = false; continue }
            if (line.startsWith("Date ") && "Narration" in line) continue
            if (line.equals("HDFC BANK LIMITED", ignoreCase = true) || line.startsWith("*Closing balance")) { footer = true; continue }
            if (footer || line.isEmpty()) continue
            val m = ROW.matchEntire(line)
            if (m != null) lines += IndiaLine(LocalDate.parse(m.groupValues[1], DATE), StringBuilder(REF.replaceFirst(m.groupValues[2], "")),
                Money.pence(m.groupValues[4]), Money.pence(m.groupValues[5]))
            else lines.lastOrNull()?.let { last ->
                val joined = Narration.join(last.text.toString(), line)
                last.text.setLength(0); last.text.append(joined)
            }
        }
        if (lines.isEmpty()) throw unreadable("no transactions found")

        val rows = mutableListOf<Row>()
        var balance = opening
        var out = 0L; var inn = 0L; var outs = 0; var ins = 0
        for (l in lines) {
            val pence = when {
                balance - l.amount == l.balance -> { out += l.amount; outs++; -l.amount }
                balance + l.amount == l.balance -> { inn += l.amount; ins++; l.amount }
                else -> throw unreadable("the balance after the payment on ${l.date} does not follow from the one before (${rupees(balance)} then ${rupees(l.balance)})")
            }
            balance = l.balance
            rows += Row(l.date, Narration.clean(l.text.toString()), pence)
        }
        if (balance != closing || out != debits || inn != credits || outs != debitCount || ins != creditCount)
            throw unreadable("the rows do not agree with the statement summary ($outs debits of ${rupees(out)} and $ins credits of ${rupees(inn)} read; " +
                "the summary says $debitCount of ${rupees(debits)} and $creditCount of ${rupees(credits)})")
        return Parsed(rows, opening)
    }
}

/** City Union Bank (CUB) statement or mPassbook, read as the laptop reads it (CubStatement). */
object Cub {
    private val ROW = Regex("^(\\d\\d/\\d\\d/\\d{4})\\s+(.+?)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)$")
    private val TOTAL = Regex("(?m)^\\s*TOTAL\\s+([\\d,]+\\.\\d\\d)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)\\s*$")
    private val CODE = Regex(":+\\d{3,6}$")
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.UK)

    fun matches(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return ("cityunionbank" in lower || "city union bank" in lower) && "DATE DESCRIPTION CHEQUE NO DEBIT CREDIT BALANCE" in text
    }

    fun parse(text: String): List<Row> = read(text).rows

    /** The rows, and the balance before the first of them. */
    fun read(text: String): Parsed {
        val t = TOTAL.find(text) ?: throw unreadable("its TOTAL line (debits, credits and balance) could not be found")
        val debits = Money.pence(t.groupValues[1]); val credits = Money.pence(t.groupValues[2]); val closing = Money.pence(t.groupValues[3])

        val lines = mutableListOf<IndiaLine>()
        var table = false
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("DATE DESCRIPTION")) { table = true; continue }
            if (TOTAL.matches(line)) break
            if (!table || line.isEmpty()) continue
            val m = ROW.matchEntire(line)
            if (m != null) lines += IndiaLine(LocalDate.parse(m.groupValues[1], DATE), StringBuilder(m.groupValues[2]),
                Money.pence(m.groupValues[3]), Money.pence(m.groupValues[4]))
            else lines.lastOrNull()?.let { last ->
                val joined = Narration.join(last.text.toString(), line)
                last.text.setLength(0); last.text.append(joined)
            }
        }
        if (lines.isEmpty()) throw unreadable("no transactions found")

        fun moneyIn(l: IndiaLine) = l.text.startsWith("BY ")
        val first = lines.first()
        var balance = first.balance + if (moneyIn(first)) -first.amount else first.amount
        val opening = balance
        var out = 0L; var inn = 0L
        val rows = mutableListOf<Row>()
        for (l in lines) {
            // The balance says which way the money went; BY and TO only settle the first row.
            val credit = balance + l.amount == l.balance && (balance - l.amount != l.balance || moneyIn(l))
            val after = if (credit) balance + l.amount else balance - l.amount
            if (after != l.balance)
                throw unreadable("the balance after the payment on ${l.date} does not follow from the one before (${rupees(balance)} then ${rupees(l.balance)})")
            balance = after
            if (credit) inn += l.amount else out += l.amount
            rows += Row(l.date, Narration.clean(CODE.replaceFirst(l.text.toString().trim(), "")), if (credit) l.amount else -l.amount)
        }
        if (balance != closing || out != debits || inn != credits)
            throw unreadable("the rows do not agree with the TOTAL line (${rupees(out)} out and ${rupees(inn)} in read; " +
                "the statement says ${rupees(debits)} and ${rupees(credits)})")
        return Parsed(rows, opening)
    }
}
