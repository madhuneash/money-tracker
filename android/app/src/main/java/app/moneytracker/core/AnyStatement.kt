package app.moneytracker.core

import app.moneytracker.core.PdfWords.Amount
import app.moneytracker.core.PdfWords.Row as Line
import app.moneytracker.core.PdfWords.Word
import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

/**
 * Reads a statement from a bank the app has no reader for, by the same rules as the laptop's AnyStatement;
 * both read test/fixtures/any-statements.txt to the same answers. Rows are lines that start with a date, amounts
 * line up in columns, and every way of naming those columns is tried. One is accepted only when the figures the
 * statement prints prove it: each balance follows from the one before, and the rows lead from the opening balance
 * to the closing one or add up to the printed totals. Anything else is refused.
 *
 * What is remembered about a layout is a key made of its column headings and the bank's web address, never code
 * and never anything about the person. The proof is done afresh for every file.
 */
object AnyStatement {
    /**
     * [key] names this layout, or is "" when it has no headings to know it by. [opening]: the balance before the
     * first row (what is owed on a card is negative), or null.
     */
    data class Found(val key: String, val bank: String, val card: Boolean, val country: Country, val rows: List<Row>,
                     val opening: Long?, val closing: Long?, /** The [Shape] it was read with, or "". */ val shape: String = "") {
        /** Whether the next one like it may be imported without asking: only when the statement says whose it is. */
        val known: Boolean get() = key.isNotEmpty() && (shape.isEmpty() || bank.isNotEmpty())
        val suggestedAccount: String get() = if (bank.isEmpty()) "" else bank + if (card) " credit card" else ""
    }

    /** The rows were found, but not the opening and closing balances to prove them with. */
    class NeedsBalances(val rows: Int) : IllegalArgumentException("Found $rows ${if (rows == 1) "payment" else "payments"}, " +
        "but not the statement's opening and closing balance. Type them as printed, so the payments can be checked.")

    private enum class Role { OUT, IN, AMOUNT, BALANCE }

    /** A payment in the table: its date, its words, and the amounts by column. */
    private class Entry(val date: LocalDate) {
        val text = mutableListOf<String>()
        val money = mutableMapOf<Role, Amount>()
        val priced: Boolean get() = Role.OUT in money || Role.IN in money || Role.AMOUNT in money
    }

    /** A line of the page, looked at once: its date (and how many words that took) and its amounts. */
    private class Seen(val row: Line, val date: LocalDate?, val dateWords: Int, val money: List<Amount>, val column: List<Int>, val skip: Boolean)

    private class Proof(val rows: List<Row>, val opening: Long?, val closing: Long?, val signature: String, val lost: Int = 0)

    /** What trying to prove one reading gave: a proof, or how many rows follow on although their ends are not printed. */
    private class Tried(val proof: Proof?, val follows: Int)

    private const val MAX_COLUMNS = 6
    private const val MAX_ROWS = 20_000

    private val DATE_HEAD = Regex("(transaction |txn |tran |trans |posting |posted |value )?(date|dt)|posted|when|received by us")
    private val TEXT_HEAD = Regex("(transaction )?(description|details|remarks|particulars)|transactions?|narration|payee" +
        "|merchant|payment type and details|type|reference|(chq|cheque)( ?/ ?ref)?( no)?|chq/refno")
    private val OUT_HEAD = Regex("(paid|money|payments) out|(withdrawals?|debits?)( amt| amount)?|dr|out|spent")
    private val IN_HEAD = Regex("(paid|money|payments) in|(deposits?|credits?)( amt| amount)?|cr|in|received")
    private val AMOUNT_HEAD = Regex("(transaction )?amount( in)?|amt")
    private val BALANCE_HEAD = Regex("((closing|running|account|available) )?(balance|bal)")

    private val OPENING = Regex("(?i)\\b(opening bal(ance)?|previous (statement )?balance|start(ing)? balance" +
        "|(balance )?brought forward|balance b/f|last statement balance|balance (from|on) (your )?(last|previous) statement|balance (on|at|as of|as at)\\b)")
    private val CLOSING = Regex("(?i)\\b(closing bal(ance)?|new balance|end(ing)? balance|(balance )?carried forward" +
        "|balance c/f|statement balance|total balance|current balance|balance (on|at|as of|as at)\\b)")
    private val ALL_OUT = Regex("(?i)\\b((total )?(money|paid|payments) out|(total )?(withdrawals|debits)|total (outgoings|spent|purchases))\\b")
    private val ALL_IN = Regex("(?i)\\b((total )?(money|paid|payments) in|(total )?(deposits|credits)|total (income|received|payments received))\\b")
    /** Lines inside the table that state a figure and are not payments. */
    private val NOT_A_PAYMENT = Regex("(?i)^\\W*(total\\b(?!\\s+(fitness|energies|wine))|sub ?total|opening bal|closing bal|previous (statement )?balance" +
        "|new balance|start(ing)? balance|end(ing)? balance|(balance )?(brought|carried) forward|balance [bc]/f|statement balance|page \\d).*")
    private val CARD = Regex("(?i)\\b(credit limit|minimum payment|credit card statement|card statement)\\b")
    private val SITE = Regex("(?i)(?<![@\\w.-])(?:https?://)?(?:www\\.)?([a-z0-9-]{2,40})\\.(?:com|co\\.uk|co\\.in|bank\\.in|bank|in|uk|net|org)\\b")
    private val RUPEES = Regex("(?i)₹|\\bINR\\b|\\bIFSC\\b|\\bRs\\.")

    /** As people write them; the first found on the statement, outside its payments, names the account. */
    private val BANKS = listOf("American Express", "Amex", "Barclaycard", "Barclays", "Lloyds", "Halifax", "Bank of Scotland",
        "NatWest", "Royal Bank of Scotland", "Santander", "Starling", "Revolut", "Nationwide", "First Direct", "Chase", "TSB", "Metro Bank",
        "Co-operative Bank", "Virgin Money", "M&S Bank", "Tesco Bank", "Sainsbury's Bank", "Wise", "Zopa", "Capital One", "Vanquis", "Monzo", "HSBC",
        "State Bank of India", "ICICI", "Axis Bank", "Kotak", "HDFC", "Canara Bank", "Indian Overseas Bank", "Indian Bank", "Punjab National Bank",
        "Bank of Baroda", "Union Bank of India", "City Union Bank", "IDFC First", "IndusInd", "Yes Bank", "Federal Bank", "Karur Vysya", "South Indian Bank")

    /** [typed]: the opening and closing balance as the person typed them, or null. */
    fun read(page: List<Line>, typed: Pair<Long, Long>? = null, today: LocalDate = LocalDate.now()): Found {
        if (page.isEmpty()) throw Unreadable("No text found. This PDF may be a scanned image.")
        if (page.size > MAX_ROWS) throw Unreadable("This PDF is too long to be a statement.")
        val rows = page.map { Line(it.page, it.y, PdfWords.joined(it.words)) }
        val all = rows.joinToString("\n") { it.text }
        val card = CARD.containsMatchIn(all)
        val end = lastFullDate(rows, today)

        val head = rows.indexOfFirst { headings(it).isNotEmpty() }
        val start = head + 1
        val headings = if (head < 0) "" else headings(rows[head])
        // Some print the day the bank received it first, then the day it was made: the second is the one to keep.
        val dates = headings.split(",").filter { DATE_HEAD.matches(it) }
        val second = dates.size > 1 && dates[1] == "transaction date"
        val seen = look(rows, start, second, end, today)
        val payments = seen.filter { it.date != null && !it.skip }
        val columns = seen.flatMap { it.column }.maxOfOrNull { it + 1 } ?: 0
        if (payments.isEmpty() || columns == 0)
            throw Unreadable("This does not look like a bank statement: no table of dates and amounts was found.")

        val openings = typed?.let { setOf(if (card) -it.first else it.first) } ?: beside(rows, OPENING).map { balance(it, card) }.toSet()
        val closings = typed?.let { setOf(if (card) -it.second else it.second) } ?: beside(rows, CLOSING).map { balance(it, card) }.toSet()
        val outs = beside(rows, ALL_OUT).map { it.pence }.toSet()
        val ins = beside(rows, ALL_IN).map { it.pence }.toSet()

        // A column may only be left out when few rows use it (an amount inside a description): leaving out a
        // balance column would hide that its figures disagree.
        val balanceHeading = headings.split(",").any { BALANCE_HEAD.matches(it) }
        val filled = IntArray(columns)
        for (s in payments) for (c in s.column.filter { it >= 0 }.distinct()) filled[c]++

        val proofs = mutableListOf<Proof>()
        var unproved = 0 // most rows found by a reading whose balances follow on, but whose ends are not stated
        for (roles in assignments(columns)) {
            if (balanceHeading && Role.BALANCE !in roles) continue
            if (roles.indices.any { roles[it] == null && filled[it] * 2 >= payments.size }) continue
            val lost = payments.sumOf { s -> s.column.count { it >= 0 && roles[it] == null } }
            for (undated in listOf(false, true)) {
                val lines = lines(seen, roles, undated)
                if (lines.isEmpty()) continue
                // The dates say which way the list runs; only a list within one day is tried both ways.
                val runs = lines.first().date.compareTo(lines.last().date)
                for (newestFirst in if (runs == 0) listOf(false, true) else listOf(runs > 0))
                    for (sense in if (Role.AMOUNT in roles) listOf(1, -1) else listOf(1)) {
                        val r = prove(if (newestFirst) lines.asReversed() else lines, sense, card, openings, closings, outs, ins)
                        if (r.proof != null) proofs += r.proof.let { Proof(it.rows, it.opening, it.closing, it.signature, lost) }
                        else if (lost == 0) unproved = maxOf(unproved, r.follows)
                    }
            }
        }
        if (proofs.isEmpty()) {
            val nothingToCheck = (openings.isEmpty() || closings.isEmpty()) && (outs.isEmpty() || ins.isEmpty())
            if (typed == null && nothingToCheck) throw NeedsBalances(if (unproved > 0) unproved else payments.size)
            throw Unreadable("The payments read do not add up to the balances on this statement, so nothing was imported.")
        }
        val least = proofs.minOf { it.lost }
        val best = proofs.filter { it.lost == least }
        if (best.distinctBy { it.signature }.size > 1)
            throw Unreadable("This statement can be read in more than one way, so nothing was imported.")

        val outside = outside(rows, seen, start)
        val country = if (RUPEES.containsMatchIn(all)) Country.INDIA else Country.UK
        val site = site(outside)
        val bank = bank(outside, site).ifEmpty { named(rows, start) }
        val key = if (headings.isEmpty() || (site.isEmpty() && bank.isEmpty())) ""
            else site.ifEmpty { bank.lowercase(Locale.ROOT) } + "|" + headings + if (card) "|card" else ""
        val p = best.first()
        val read = if (country == Country.INDIA) p.rows.map { it.copy(description = Narration.clean(it.description)) } else p.rows
        return Found(key, bank, card, country, read, p.opening, p.closing)
    }

    // ------------------------------------------------------------------ the page

    /** The known headings of a table's heading line, in order, or "" for any other line. */
    internal fun headings(row: Line): String {
        if (row.words.any { PdfWords.money(it) != null }) return ""
        val words = row.words.map { Csv.heading(it.text).replace(Regex("[£₹$€:]"), "").trim() }.filter { it.isNotEmpty() }
        val found = mutableListOf<String>()
        var date = false
        var money = false
        var i = 0
        while (i < words.size) {
            var used = 0
            for (n in minOf(5, words.size - i) downTo 1) {
                val phrase = words.subList(i, i + n).joinToString(" ")
                val isDate = DATE_HEAD.matches(phrase)
                val isMoney = OUT_HEAD.matches(phrase) || IN_HEAD.matches(phrase) || AMOUNT_HEAD.matches(phrase)
                if (!isDate && !isMoney && !BALANCE_HEAD.matches(phrase) && !TEXT_HEAD.matches(phrase)) continue
                date = date || isDate
                money = money || isMoney
                found += phrase
                used = n
                break
            }
            i += maxOf(1, used)
        }
        return if (date && money && found.size >= 3) found.joinToString(",") else ""
    }

    private class Span(val from: Double, val to: Double, val count: Int)

    /** Finds each line's date and amounts, and groups the amounts that sit under each other into columns. */
    private val YEAR_ALONE = Regex("20\\d\\d")

    /** Adds an amount to the column it touches, or starts one. */
    private fun widen(spans: MutableList<Span>, m: PdfWords.Amount) {
        val (touching, apart) = spans.partition { it.from < m.end && it.to > m.x }
        spans.clear()
        spans += apart
        spans += Span(minOf(m.x, touching.minOfOrNull { it.from } ?: m.x), maxOf(m.end, touching.maxOfOrNull { it.to } ?: m.end), 1 + touching.sumOf { it.count })
    }

    private val NAMED_BANK = Regex("(?m)^\\W*((?:[A-Z][\\p{L}&'-]+ ){1,3}(?:Bank|BANK|Building Society|BUILDING SOCIETY|Credit Union|CREDIT UNION))\\b")
    private val NOT_ITS_NAME = Regex("(?i)(your|the|this|our|my|any|another|dear|to|from|with|by) .*")

    /** A bank not in the list that prints no web address: a line above the payments that starts with its name. */
    private fun named(rows: List<Line>, start: Int): String =
        NAMED_BANK.findAll(rows.take(minOf(start, 15)).joinToString("\n") { it.text }).map { it.groupValues[1] }.firstOrNull { !NOT_ITS_NAME.matches(it) }?.let(::mask).orEmpty()

    private fun look(rows: List<Line>, start: Int, second: Boolean, end: LocalDate?, today: LocalDate): List<Seen> {
        val spans = mutableListOf<Span>()
        val first = mutableListOf<Seen>()
        var begun = false
        var yearless = -1 // the last line that began with a date without its year
        for (row in rows.drop(start)) {
            // A narrow date column prints the year under the day: "01 Oct", then "2026" in front of the next line.
            val above = first.getOrNull(yearless)
            val year = row.words.first()
            if (above?.date != null && YEAR_ALONE.matches(year.text) && row.page == above.row.page && row.y - above.row.y < 30 &&
                year.x < above.row.words[above.dateWords - 1].end) {
                val printed = runCatching { above.date.withYear(year.text.toInt()) }.getOrNull()?.takeIf { !it.isAfter(today.plusDays(2)) }
                first[yearless] = Seen(above.row, printed ?: above.date, above.dateWords, above.money, above.column, above.skip)
                val more = row.words.drop(1).mapNotNull(PdfWords::money)
                for (m in more) widen(spans, m)
                first += Seen(row, null, 1, more, emptyList(), false)
                yearless = -1
                continue
            }
            var d = dateAt(row.words, 0, end, today)
            if (second && d != null) dateAt(row.words, d.words, end, today)?.let { d = Dated(it.date, d!!.words + it.words, it.year) }
            val used = d?.words ?: 0
            val rest = row.words.drop(used).joinToString(" ") { it.text }
            val skip = headings(row).isNotEmpty() || NOT_A_PAYMENT.matches(rest)
            begun = begun || (d != null && !skip)
            val money = if (skip || !begun) emptyList() else row.words.mapNotNull(PdfWords::money)
            for (m in money) widen(spans, m)
            // The amounts may stand on a line of their own between the day and its year.
            d?.let { yearless = if (it.year) -1 else first.size }
            first += Seen(row, d?.date, used, money, emptyList(), skip)
        }
        // Amounts inside descriptions make columns too. The real ones are the fullest.
        val kept = spans.sortedWith(compareBy({ -it.count }, { -it.from })).take(MAX_COLUMNS).sortedBy { it.from }
        return first.map { s -> Seen(s.row, s.date, s.dateWords, s.money, s.money.map { m -> kept.indexOfFirst { m.x < it.to && m.end > it.from } }, s.skip) }
    }

    /** Every way to name the columns: an amount column, or money out and in, each with or without a balance. */
    private fun assignments(columns: Int): List<Array<Role?>> {
        val out = mutableListOf<Array<Role?>>()
        fun place(set: List<Role>, at: Int, roles: Array<Role?>) {
            if (at == set.size) { out += roles.copyOf(); return }
            for (c in roles.indices) if (roles[c] == null) {
                roles[c] = set[at]
                place(set, at + 1, roles)
                roles[c] = null
            }
        }
        for (set in listOf(listOf(Role.OUT, Role.IN, Role.BALANCE), listOf(Role.AMOUNT, Role.BALANCE), listOf(Role.OUT, Role.IN),
                listOf(Role.AMOUNT), listOf(Role.OUT, Role.BALANCE), listOf(Role.IN, Role.BALANCE))) place(set, 0, arrayOfNulls(columns))
        return out
    }

    /** The payments, with the columns named. [undated]: a date is printed once for several payments below it. */
    private fun lines(seen: List<Seen>, roles: Array<Role?>, undated: Boolean): List<Entry> {
        val out = mutableListOf<Entry>()
        var open: Entry? = null
        var date: LocalDate? = null
        var last: Line? = null
        var extra = 0
        for (s in seen) {
            if (s.skip || (last != null && last.page != s.row.page)) open = null
            if (s.skip) continue
            val money = mutableMapOf<Role, Amount>()
            val used = mutableSetOf<Double>()
            for ((i, m) in s.money.withIndex()) {
                val role = s.column[i].takeIf { it >= 0 }?.let { roles[it] } ?: continue
                if (role in money) continue
                money[role] = m
                used += m.x
            }
            val priced = Role.OUT in money || Role.IN in money || Role.AMOUNT in money
            val text = s.row.words.drop(s.dateWords).filter { it.x !in used }.joinToString(" ") { it.text }
            val now = open
            if (s.date != null || (undated && priced && date != null && (now == null || now.priced))) {
                if (s.date != null) date = s.date
                open = Entry(date!!)
                out += open
                extra = 0
            } else if (now == null || (now.priced && money.isNotEmpty()) || (now.priced && (++extra > 3 || s.row.y - last!!.y > 24))) {
                last = s.row
                if (now != null && now.priced) open = null
                continue
            }
            if (text.isNotBlank()) open!!.text += text
            open!!.money += money
            last = s.row
        }
        return out.filter { it.priced }
    }

    // ------------------------------------------------------------------ the proof

    private fun prove(lines: List<Entry>, sense: Int, card: Boolean, openings: Set<Long>, closings: Set<Long>, outs: Set<Long>, ins: Set<Long>): Tried {
        val balances = lines.any { Role.BALANCE in it.money }
        val amounts = lines.mapNotNull { it.money[Role.AMOUNT] }
        val signs = amounts.any { it.sign != 0 }
        val minus = amounts.any { it.sign < 0 }
        // With no signs printed, the balance says which way each payment went; without one, all are spending.
        val byBalance = amounts.isNotEmpty() && !signs && balances
        if (byBalance && (sense < 0 || lines.any { Role.BALANCE !in it.money || Role.AMOUNT !in it.money })) return Tried(null, 0)

        var follows = 0
        for (start in openings.toList<Long?>() + if (balances) listOf(null) else emptyList()) // null: work it out from the first balance
            for (firstWay in if (byBalance && start == null) listOf(-1, 1) else listOf(-1)) {
                val pence = LongArray(lines.size)
                var running = start
                var opening = start
                var since = 0L
                var agrees = true
                for ((i, l) in lines.withIndex()) {
                    val balance = l.money[Role.BALANCE]?.let { balance(it, card) }
                    pence[i] = if (byBalance) {
                        val a = l.money.getValue(Role.AMOUNT).pence
                        if (running == null) { running = balance!! - firstWay * a; opening = running }
                        if (running + a == balance) a else -a
                    } else pence(l, sense, signs, minus)
                    since += pence[i]
                    if (running == null) {
                        if (balance != null) { opening = balance - since; running = balance }
                    } else {
                        running += pence[i]
                        agrees = balance == null || running == balance
                    }
                    if (!agrees) break
                }
                if (!agrees) continue
                val ends = opening != null && opening in openings && running in closings
                val sums = pence.filter { it <= 0 }.sumOf { -it } in outs && pence.filter { it > 0 }.sum() in ins
                if (ends || sums) {
                    val rows = lines.indices.filter { pence[it] != 0L }.map { Row(lines[it].date, describe(lines[it].text), pence[it]) }
                    if (rows.isNotEmpty())
                        return Tried(Proof(rows, opening, running, lines.indices.map { "${lines[it].date} ${pence[it]}" }.sorted().joinToString(";")), 0)
                }
                if (balances && lines.size > 1) follows = lines.size
            }
        return Tried(null, follows)
    }

    private fun pence(l: Entry, sense: Int, signs: Boolean, minus: Boolean): Long {
        val amount = l.money[Role.AMOUNT] ?: return (l.money[Role.IN]?.pence ?: 0) - (l.money[Role.OUT]?.pence ?: 0)
        // Where some amounts carry a sign, those without one go the other way.
        val way = when { !signs -> -1; amount.sign != 0 -> amount.sign; minus -> 1; else -> -1 }
        return sense * way * amount.pence
    }

    /** A bank balance is yours unless marked overdrawn; a card's is owed unless marked as credit. */
    private fun balance(m: Amount, card: Boolean): Long = when {
        card -> if (m.sign == 0) -m.pence else m.pence
        m.sign < 0 -> -m.pence
        else -> m.pence
    }

    /** The figures printed beside or under a label. */
    private fun beside(rows: List<Line>, label: Regex): List<Amount> {
        val out = mutableListOf<Amount>()
        for ((i, row) in rows.withIndex()) {
            if (headings(row).isNotEmpty()) continue
            for (m in label.findAll(row.text)) {
                var at = 0
                var from = -1 // the label's words
                var to = -1
                for ((w, word) in row.words.withIndex()) {
                    val next = at + word.text.length
                    if (next > m.range.first && at < m.range.last + 1) { if (from < 0) from = w; to = w }
                    at = next + 1
                }
                if (from < 0) continue
                val right = row.words.drop(to + 1).firstNotNullOfOrNull(PdfWords::money)
                if (right != null) { out += right; continue }
                // A summary may print its labels in one line and the figures in the next.
                val middle = (row.words[from].x + row.words[to].end) / 2
                fun apart(a: Amount) = abs((a.x + a.end) / 2 - middle)
                for (below in i + 1..minOf(i + 2, rows.size - 1)) {
                    val nearest = rows[below].words.mapNotNull(PdfWords::money).minByOrNull(::apart)
                    if (nearest == null || apart(nearest) > 60) continue
                    out += nearest
                    break
                }
            }
        }
        return out
    }

    // ------------------------------------------------------------------ words

    private const val MONTHS = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*"
    private val REFERENCE = Regex("(?=.*\\d)[A-Za-z0-9]{10,}")
    private val SECOND_DATE = Regex("\\d{1,2}[/.-](\\d{1,2}|[A-Za-z]{3})[/.-]\\d{2,4}|[|•·-]+")
    private val MONTH = Regex("(?i)$MONTHS")

    private fun describe(text: List<String>): String {
        // A second date (posted, or value date) and bare references say nothing about who was paid.
        var words = text.joinToString(" ").trim().split(Regex("\\s+")).filterNot { SECOND_DATE.matches(it) || REFERENCE.matches(it) }
        while (words.size > 3 && Regex("\\d{1,2}").matches(words[0]) && MONTH.matches(words[1]))
            words = words.drop(if (Regex("\\d{2}|20\\d\\d").matches(words[2])) 3 else 2)
        return words.joinToString(" ").trim().take(200).trim().ifEmpty { "Payment" }
    }

    private val NUMERIC = Regex("(\\d{1,2})[/.-](\\d{1,2})(?:[/.-](\\d{4}|\\d\\d))?")
    private val ISO = Regex("(20\\d\\d)-(\\d\\d)-(\\d\\d)")
    private val NAMED = Regex("(?i)(\\d{1,2})(?:st|nd|rd|th)?[ -]?$MONTHS\\.?(?:[ ,'-]{1,2}(20\\d\\d|\\d\\d))?")
    private val NAMED_FIRST = Regex("(?i)$MONTHS\\.? (\\d{1,2})(?:st|nd|rd|th)?(?:,? (20\\d\\d))?")

    private class Dated(val date: LocalDate, val words: Int, val year: Boolean)

    /** The date that starts at a word, taking as many words as it can. [end]: the statement's last full date, for years left out. */
    private fun dateAt(words: List<Word>, at: Int, end: LocalDate?, today: LocalDate): Dated? {
        for (n in minOf(3, words.size - at) downTo 1) {
            val s = words.subList(at, at + n).joinToString(" ") { it.text }
            fun g(m: MatchResult, i: Int) = m.groupValues[i].ifEmpty { "0" }.toInt()
            val iso = ISO.matchEntire(s)
            val numeric = NUMERIC.matchEntire(s)
            val named = NAMED.matchEntire(s)
            val namedFirst = NAMED_FIRST.matchEntire(s)
            var (year, month, day) = when {
                iso != null -> Triple(g(iso, 1), g(iso, 2), g(iso, 3))
                // "12.50" is an amount far more often than the 12th of a month that does not exist.
                numeric != null -> if (numeric.groupValues[3].isEmpty() && '.' in s) continue else Triple(g(numeric, 3), g(numeric, 2), g(numeric, 1))
                named != null -> Triple(g(named, 3), month(named.groupValues[2]), g(named, 1))
                namedFirst != null -> Triple(g(namedFirst, 3), month(namedFirst.groupValues[1]), g(namedFirst, 2))
                else -> continue
            }
            val printed = year > 0
            if (year in 1..99) year += 2000
            try {
                if (!printed) {
                    if (end == null) continue
                    val d = LocalDate.of(end.year, month, day)
                    return Dated(if (d.isAfter(end.plusDays(3))) LocalDate.of(end.year - 1, month, day) else d, n, false)
                }
                val d = LocalDate.of(year, month, day)
                if (d.year >= 2000 && !d.isAfter(today.plusDays(2))) return Dated(d, n, true)
            } catch (_: DateTimeException) {
                // Not a date: try fewer words.
            }
        }
        return null
    }

    private fun month(name: String) = "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(name.lowercase(Locale.ROOT).take(3)) / 3 + 1

    /** The latest date printed with its year, which ends the period of a statement that leaves years out. */
    private fun lastFullDate(rows: List<Line>, today: LocalDate): LocalDate? =
        rows.flatMap { row -> row.words.indices.mapNotNull { dateAt(row.words, it, null, today)?.takeIf(Dated::year)?.date } }.maxOrNull()

    // ------------------------------------------------------------------ whose statement

    /** The text around the payments: a shop's name or web address inside one must not name the bank. */
    private fun outside(rows: List<Line>, seen: List<Seen>, start: Int): String {
        val out = StringBuilder()
        for (row in rows.take(start)) out.append(row.text).append('\n')
        var inside = false
        var since = 0
        for (s in seen) {
            if (s.skip) inside = false
            if (s.date != null && !s.skip) { inside = true; since = 0 }
            if (!inside || ++since > 5) out.append(s.row.text).append('\n')
        }
        return out.toString()
    }

    /** The web address named most often, without its ending; "" when there is none. */
    internal fun site(text: String): String {
        // Regulators and card schemes are on many banks' statements.
        val names = SITE.findAll(text).map { it.groupValues[1].lowercase(Locale.ROOT) }
            .filterNot { it in setOf("fscs", "fca", "visa", "mastercard", "financial-ombudsman", "gov", "rbi", "google", "apple") }
        return names.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: ""
    }

    internal fun bank(text: String, site: String): String {
        val named = BANKS.mapNotNull { b -> Regex("(?i)(?<!\\p{L})${Regex.escape(b)}(?!\\p{L})").find(text)?.let { b to it.range.first } }.minByOrNull { it.second }
        if (named != null || site.isEmpty()) return named?.first ?: ""
        return BANKS.firstOrNull { it.lowercase(Locale.ROOT).replace(Regex("[^a-z]"), "") in site.replace("-", "") }
            ?: mask(site.replaceFirstChar { it.uppercase(Locale.ROOT) })
    }
}
