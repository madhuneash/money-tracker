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
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/uu", Locale.UK).withResolverStyle(java.time.format.ResolverStyle.STRICT)

    fun matches(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return ("hdfcbank" in lower || "hdfc bank" in lower) && "Narration" in text && "Chq./Ref.No." in text && "STATEMENT SUMMARY" in text
    }

    fun parse(text: String): List<Row> = read(text).rows

    /** The rows, and the balance before the first of them (the statement's opening balance). */
    /** The STATEMENT SUMMARY line, which the monthly and yearly HDFC statements both print. */
    internal class Summary(val opening: Long, val debitCount: Int, val creditCount: Int, val debits: Long, val credits: Long, val closing: Long) {
        /** Refuses the statement unless the rows read add up to this summary. */
        fun check(balance: Long, out: Long, inn: Long, outs: Int, ins: Int) {
            if (balance != closing || out != debits || inn != credits || outs != debitCount || ins != creditCount)
                throw unreadable("the rows do not agree with the statement summary ($outs debits of ${rupees(out)} and $ins credits of ${rupees(inn)} read; " +
                    "the summary says $debitCount of ${rupees(debits)} and $creditCount of ${rupees(credits)})")
        }

        companion object {
            fun of(text: String): Summary {
                val at = text.indexOf("STATEMENT SUMMARY")
                val s = (if (at >= 0) SUMMARY.find(text.substring(at)) else null)
                    ?: throw unreadable("its summary (opening balance and totals) could not be found")
                return Summary(Money.pence(s.groupValues[1]), s.groupValues[2].toInt(), s.groupValues[3].toInt(),
                    Money.pence(s.groupValues[4]), Money.pence(s.groupValues[5]), Money.pence(s.groupValues[6]))
            }
        }
    }

    fun read(text: String): Parsed {
        val summary = Summary.of(text)
        val opening = summary.opening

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
        summary.check(balance, out, inn, outs, ins)
        return Parsed(rows, opening)
    }
}

/**
 * HDFC Bank savings account statement in the layout NetBanking gives for a long period such as a year,
 * read as the laptop reads it (HdfcYearlyStatement): "Page 1 of 9" headers, four-digit years, separate
 * withdrawal and deposit columns, and narrations cut every 40 characters with the date on the middle
 * line, so a narration's first line comes above its date and its last may come below.
 */
object HdfcYearly {
    private val ROW = Regex("^(\\d\\d/\\d\\d/\\d{4})\\s+(.*?)\\s*(\\d\\d/\\d\\d/\\d{4})\\s+([\\d,]+\\.\\d\\d)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)$")
    private val PAGE = Regex("^Page \\d+ of \\d+$")
    private val PERIOD = Regex("^Statement \\S+\\s*:\\s*\\d\\d/\\d\\d/\\d{2,4}")
    private val GENERATED = Regex("\\bDate\\s*:\\s*\\d\\d-[A-Za-z]{3}-\\d\\d\\b")
    private val HEADINGS = Regex("Chq\\.\\s*/\\s*Ref\\.?\\s*No\\.")
    private val REF = Regex("\\s+(?=[A-Za-z0-9]*\\d)[A-Za-z0-9]{8,}$")
    private const val WIDTH = 40
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.UK).withResolverStyle(java.time.format.ResolverStyle.STRICT)

    private class Line(val date: LocalDate, val text: StringBuilder, val out: Long, val inn: Long, val balance: Long) {
        fun add(more: String) { val joined = join(text.toString(), more); text.setLength(0); text.append(joined) }
    }

    fun matches(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return ("hdfcbank" in lower || "hdfc bank" in lower) && "Narration" in text && HEADINGS.containsMatchIn(text) &&
            "Withdrawal Amount" in text && "Deposit Amount" in text && "STATEMENT SUMMARY" in text
    }

    fun parse(text: String): List<Row> = read(text).rows

    /** The rows, and the balance before the first of them (the statement's opening balance). */
    fun read(text: String): Parsed {
        val summary = Hdfc.Summary.of(text)
        val lines = mutableListOf<Line>()
        // Lines read since the last row: the end of its narration, then the start of the next one's.
        val pending = mutableListOf<String>()
        fun finish() { lines.lastOrNull()?.let { last -> pending.forEach(last::add) }; pending.clear() }
        var header = false
        var footer = false
        for (raw in text.lines()) {
            val line = raw.trim()
            if (PAGE.matches(line)) { finish(); header = true; footer = false; continue }
            if (line.startsWith("STATEMENT SUMMARY")) { finish(); break }
            val m = ROW.matchEntire(line)
            if (header) {
                // The account details repeat at the top of every page, down to the statement's period.
                if (PERIOD.containsMatchIn(line)) header = false
                if (m == null) continue
                header = false
            }
            if (line.startsWith("Date ") && "Narration" in line) continue
            if (GENERATED.containsMatchIn(line) || line.equals("HDFC BANK LIMITED", ignoreCase = true) ||
                line.startsWith("*Closing Balance") || line.startsWith("**END OF STATEMENT")) { finish(); footer = true; continue }
            if (footer || line.isEmpty()) continue
            if (m == null) { pending += line; continue }

            // The first full-width line starts this row's narration; any before it end the last row's.
            var start = 0
            lines.lastOrNull()?.let { last ->
                while (start < pending.size && pending[start].length < WIDTH) start++
                pending.subList(0, start).forEach(last::add)
            }
            var narration = ""
            for (before in pending.subList(start, pending.size)) narration = join(narration, before)
            narration = join(narration, REF.replaceFirst(m.groupValues[2], ""))
            pending.clear()
            lines += Line(LocalDate.parse(m.groupValues[1], DATE), StringBuilder(narration),
                Money.pence(m.groupValues[4]), Money.pence(m.groupValues[5]), Money.pence(m.groupValues[6]))
        }
        if (lines.isEmpty()) throw unreadable("no transactions found")

        val rows = mutableListOf<Row>()
        var balance = summary.opening
        var out = 0L; var inn = 0L; var outs = 0; var ins = 0
        for (l in lines) {
            if (balance - l.out + l.inn != l.balance)
                throw unreadable("the balance after the payment on ${l.date} does not follow from the one before (${rupees(balance)} then ${rupees(l.balance)})")
            if (l.out > 0) { out += l.out; outs++ }
            if (l.inn > 0) { inn += l.inn; ins++ }
            balance = l.balance
            rows += Row(l.date, Narration.clean(l.text.toString()), l.inn - l.out)
        }
        summary.check(balance, out, inn, outs, ins)
        return Parsed(rows, summary.opening)
    }

    /** A full line was cut mid-word, so the next one joins it without a space. */
    private fun join(first: String, next: String): String = when {
        next.isEmpty() -> first
        first.length >= WIDTH -> first + next
        else -> Narration.join(first, next)
    }
}

/** City Union Bank (CUB) statement or mPassbook, read as the laptop reads it (CubStatement). */
object Cub {
    private val ROW = Regex("^(\\d\\d/\\d\\d/\\d{4})\\s+(.+?)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)$")
    private val TOTAL = Regex("(?m)^\\s*TOTAL\\s+([\\d,]+\\.\\d\\d)\\s+([\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)\\s*$")
    private val CODE = Regex(":+\\d{3,6}$")
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/uuuu", Locale.UK).withResolverStyle(java.time.format.ResolverStyle.STRICT)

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
