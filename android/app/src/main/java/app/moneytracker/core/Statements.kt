package app.moneytracker.core

import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * Statement readers, the same rules as the laptop app. A statement is accepted only when its rows
 * agree with the balances or totals it prints, so a misread row rejects the whole file.
 */
object Statements {
    /** Follows an amount printed in the "Paid in" column (see PdfReader). */
    const val PAID_IN = "‡"

    /**
     * What a statement held: only its transactions, and the account and country they belong to.
     * [opening]: the balance before the first row, when the statement prints its balances.
     */
    data class Read(val account: String, val rows: List<Row>, val country: Country = Country.UK, val opening: Long? = null)

    /** Works out the bank from the text. [withPaidIn] gives the text with paid-in amounts marked. */
    fun read(text: String, withPaidIn: () -> String): Read = when {
        Hdfc.matches(text) -> Hdfc.read(text).let { Read("HDFC savings", it.rows, Country.INDIA, it.opening) }
        HdfcYearly.matches(text) -> HdfcYearly.read(text).let { Read("HDFC savings", it.rows, Country.INDIA, it.opening) }
        Cub.matches(text) -> Cub.read(text).let { Read("CUB savings", it.rows, Country.INDIA, it.opening) }
        Monzo.matches(text) -> Monzo.read(text).let { Read("Monzo", it.rows, Country.UK, it.opening) }
        HsbcCurrent.matches(text) -> Read("HSBC debit", HsbcCurrent.parse(withPaidIn()), Country.UK, HsbcCurrent.opening(text))
        else -> Read("HSBC Rewards credit card", HsbcCard.parse(text), Country.UK, HsbcCard.opening(text))
    }
}

/** Which reader a statement goes to: the app's own first, then [AnyStatement]. Exactly one of the two is set. */
class Opened(val known: Statements.Read?, val found: AnyStatement.Found?) {
    companion object {
        /** [words]: the page with its positions, read only when it is needed. [typed]: balances you typed, or null. */
        fun open(text: String, withPaidIn: () -> String, words: () -> List<PdfWords.Row>, typed: Pair<Long, Long>? = null,
                 today: LocalDate = LocalDate.now(), /** Kinds worked out before. */ shapes: List<String> = emptyList(),
                 /** The cloud model, when you let it: shown a hidden copy when nothing else can read the file. */ helper: ((String) -> Any?)? = null): Opened {
            var why: IllegalArgumentException? = null
            try {
                val read = Statements.read(text, withPaidIn)
                if (!anotherBanks(read.account, text)) return Opened(read, null)
            } catch (e: IllegalArgumentException) {
                why = e
            }
            val page = words()
            try {
                return Opened(null, AnyStatement.read(page, typed, today))
            } catch (e: IllegalArgumentException) {
                var help = ""
                try {
                    Shape.read(page, typed, today, shapes, helper)?.let { return Opened(null, it) }
                } catch (better: AnyStatement.NeedsBalances) {
                    throw better
                } catch (off: IllegalArgumentException) {
                    help = " A model could not help with it either: ${off.message}"
                }
                // A statement from a bank the app knows is better explained by that bank's own reader.
                if (why != null && e !is AnyStatement.NeedsBalances && ownBank(text)) throw why
                if (help.isEmpty() || e is AnyStatement.NeedsBalances) throw e
                throw Unreadable(e.message + help)
            }
        }

        private fun ownBank(text: String) = Hdfc.matches(text) || HdfcYearly.matches(text) || Cub.matches(text) || Monzo.matches(text) ||
            text.contains("hsbc", ignoreCase = true)

        /** Banks of the same group print the same layout as HSBC; their accounts must not be filed as HSBC's. */
        private fun anotherBanks(account: String, text: String) = account.startsWith("HSBC") && !text.contains("hsbc", ignoreCase = true) &&
            AnyStatement.bank(text, "").isNotEmpty()
    }
}

/** HSBC UK credit card statement. */
object HsbcCard {
    private const val DATE = "\\d\\d [A-Z][a-z]{2,3} \\d\\d"
    private val START = Regex("^($DATE)\\s+($DATE)\\s+(.*)$")
    private val AMOUNT = Regex("^(.*?)\\s*£?([\\d,]+\\.\\d\\d)(CR)?$")

    fun parse(text: String): List<Row> {
        val rows = mutableListOf<Row>()
        var date: LocalDate? = null // set while a row is still waiting for its amount
        val details = StringBuilder()
        var waiting = 0
        for (raw in text.lines()) {
            var line = raw.trim()
            val start = START.matchEntire(line)
            if (start != null) {
                if (date != null) throw unreadable("a row has no amount")
                date = LocalDate.parse(start.groupValues[2].replace("Sept", "Sep"), STATEMENT_DATE)
                details.setLength(0)
                waiting = 0
                line = start.groupValues[3]
            } else if (date == null) continue

            val amount = AMOUNT.matchEntire(line)
            if (amount == null) {
                // Long rows, such as foreign purchases, put the amount on a later line.
                if (++waiting > 4) throw unreadable("a row has no amount")
                details.append(line).append(' ')
                continue
            }
            details.append(amount.groupValues[1])
            val pence = Money.pence(amount.groupValues[2])
            val description = details.toString().replace(")))", "").replace(Regex("\\s+"), " ").trim()
            // CR is money back onto the card; everything else is spending.
            rows.add(Row(date!!, description, if (amount.groupValues[3].isEmpty()) -pence else pence))
            date = null
        }
        if (date != null) throw unreadable("a row has no amount")
        if (rows.isEmpty()) throw unreadable("no transactions found. Supported statements: HSBC credit card, HSBC current account, Monzo, HDFC and CUB")

        val previous = balance(text, "Previous Balance")
        val current = balance(text, "New Balance")
        val expected = previous - rows.sumOf { it.pence }
        if (expected != current)
            throw unreadable("the rows do not add up to the new balance (out by £${pounds(expected - current)})")
        return rows
    }

    /** The balance before the first row, as money: what was owed on the card is negative. */
    fun opening(text: String): Long = -balance(text, "Previous Balance")

    /** Amount owed; a balance marked CR is money the bank owes you. */
    private fun balance(text: String, label: String): Long {
        val m = Regex("(?m)^\\s*$label\\s+£?\\s*([\\d,]+\\.\\d\\d)\\s*(CR)?").find(text)
            ?: throw unreadable("could not find the ${label.lowercase()}")
        val pence = Money.pence(m.groupValues[1])
        return if (m.groupValues[2].isEmpty()) pence else -pence
    }
}

/** HSBC UK current account statement. Every printed balance is checked. */
object HsbcCurrent {
    private val DATED = Regex("^(\\d\\d [A-Z][a-z]{2,3} \\d\\d)\\b\\s*(.*)$")
    private val CODE = Regex("^(\\)\\)\\)|CR|DD|SO|BP|VIS|ATM|OBP|TFR|DR|CHQ|DRN)\\s+(.*)$")
    private val AMOUNT = Regex("^(.*?)\\s*(?<![\\d.,])([\\d,]+\\.\\d\\d)(?:\\s+([\\d,]+\\.\\d\\d)(\\s?D)?)?$")
    private val FORWARD = Regex("BALANCE\\s*(BROUGHT|CARRIED)\\s*FORWARD\\s+([\\d,]+\\.\\d\\d)(\\s?D)?")

    fun matches(text: String) = text.contains("CARRIED FORWARD")

    fun parse(text: String): List<Row> {
        val columns = text.contains(Statements.PAID_IN)
        val rows = mutableListOf<Row>()
        var running = opening(text)
        var table = false
        var closed = false
        var date: LocalDate? = null
        var code: String? = null // set while a row is still waiting for its amount
        val details = StringBuilder()
        var waiting = 0
        for (raw in text.lines()) {
            var line = raw.trim()
            if (line.contains("Paid out") && line.contains("Paid in")) { table = true; continue }
            if (!table) continue

            val forward = FORWARD.find(line)
            if (forward != null) {
                if (code != null) throw unreadable("a row has no amount")
                check(running, signed(forward.groupValues[2], forward.groupValues[3]), date)
                if (forward.groupValues[1] == "CARRIED") { table = false; closed = true }
                continue
            }
            if (code == null) {
                DATED.matchEntire(line)?.let {
                    date = LocalDate.parse(it.groupValues[1].replace("Sept", "Sep"), STATEMENT_DATE)
                    line = it.groupValues[2]
                }
                val start = CODE.matchEntire(line) ?: continue
                code = start.groupValues[1]
                line = start.groupValues[2]
                details.setLength(0)
                waiting = 0
                closed = false
            }
            val marked = line.contains(Statements.PAID_IN)
            if (marked) line = line.replace(Regex("\\s*" + Statements.PAID_IN), "").trim()
            val amount = AMOUNT.matchEntire(line)
            if (amount == null) {
                if (++waiting > 5) throw unreadable("a row has no amount")
                details.append(line).append(' ')
                continue
            }
            val day = date ?: throw unreadable("a row has no date")
            details.append(amount.groupValues[1])
            var pence = Money.pence(amount.groupValues[2])
            if (!(if (columns) marked else code == "CR")) pence = -pence
            running += pence
            if (amount.groupValues[3].isNotEmpty()) check(running, signed(amount.groupValues[3], amount.groupValues[4]), day)
            var description = details.toString().replace(Regex("\\s+"), " ").trim()
            if (code == "ATM") description = "ATM $description"
            rows.add(Row(day, description, pence))
            code = null
        }
        if (code != null) throw unreadable("a row has no amount")
        if (rows.isEmpty()) throw unreadable("no transactions found")
        if (!closed) throw unreadable("the closing balance was not found")
        return rows
    }

    /** The statement's printed opening balance (negative when overdrawn). */
    fun opening(text: String): Long {
        // The text layer sometimes puts a stray space inside this figure.
        val m = Regex("(?m)^\\s*Opening Balance\\s+£?([\\d,. ]+?)(\\s?D)?\\s*$").find(text)
            ?: throw unreadable("could not find the opening balance")
        return signed(m.groupValues[1].replace(" ", ""), m.groupValues[2])
    }

    private fun signed(amount: String, overdrawn: String): Long {
        val pence = Money.pence(amount)
        return if (overdrawn.isEmpty()) pence else -pence
    }

    private fun check(ours: Long, printed: Long, date: LocalDate?) {
        if (ours != printed)
            throw unreadable("the rows do not match the printed balance" +
                (if (date == null) "" else " around $date") + " (out by £${pounds(ours - printed)})")
    }
}

/** Monzo statement. Rows run newest first; a description sits on the lines around its amount. */
object Monzo {
    private val ROW = Regex("^(\\d\\d/\\d\\d/\\d{4})\\s+(?:(.*?)\\s+)?(-?[\\d,]+\\.\\d\\d)\\s+(-?[\\d,]+\\.\\d\\d)$")
    private val NOISE = Regex("^(Amount: .*|[\\d.,-]+\\.?|This relates to a previous transaction)$")
    private val FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("dd/MM/uuuu").withResolverStyle(java.time.format.ResolverStyle.STRICT)

    /** What a shop abroad charged: "Amount: EUR -45.00. Conversion rate: 1.17". */
    private val FOREIGN = Regex("Amount: (?!GBP)([A-Z]{3}) -?([\\d,]+(?:\\.\\d\\d)?)(?![\\d,])")

    private class Line(val date: LocalDate, val description: StringBuilder, val pence: Long, val balance: Long, val foreign: Foreign?)

    fun matches(text: String) = text.contains("monzo.com")

    fun parse(text: String): List<Row> = read(text).rows

    /** The rows, and the balance before the oldest of them (rows run newest first). */
    fun read(text: String): Parsed {
        val found = mutableListOf<Line>()
        val before = mutableListOf<String>()
        var table = false
        var open: Line? = null // a row whose description continues underneath
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("Date Description")) { table = true; before.clear(); continue }
            if (line.contains("monzo.com")) table = false
            if (!table || line.isEmpty()) continue

            val row = ROW.matchEntire(line)
            if (row != null) {
                val middle = row.groupValues[2].replace(Regex("Amount: [A-Z]{3}.*$"), "")
                val parts = before.subList(maxOf(0, before.size - 3), before.size).toMutableList()
                parts.add(middle)
                val r = Line(LocalDate.parse(row.groupValues[1], FORMAT), StringBuilder(parts.joinToString(" ")),
                    Money.pence(row.groupValues[3]), Money.pence(row.groupValues[4]),
                    FOREIGN.find(line)?.let { Foreign(it.groupValues[1], Money.pence(it.groupValues[2])) })
                found.add(r)
                before.clear()
                open = if (unfinished(r.description)) r else null
            } else if (!NOISE.matches(line)) {
                val o = open
                if (o != null) {
                    o.description.append(' ').append(line)
                    if (!unfinished(o.description)) open = null
                } else before.add(line)
            }
        }
        if (found.isEmpty()) throw unreadable("no transactions found")
        check(text, found)
        val oldest = found.last()
        return Parsed(found.map { Row(it.date, it.description.toString().replace(Regex("\\s+"), " ").trim(), it.pence, foreign = it.foreign) },
            oldest.balance - oldest.pence)
    }

    private fun unfinished(description: CharSequence): Boolean {
        val d = description.toString().trim()
        return d.endsWith("Reference:") || d.count { it == '(' } > d.count { it == ')' }
    }

    private fun check(text: String, found: List<Line>) {
        var inn = 0L
        var out = 0L
        found.forEachIndexed { i, r ->
            if (r.pence > 0) inn += r.pence else out -= r.pence
            if (i + 1 < found.size && r.balance - r.pence != found[i + 1].balance)
                throw unreadable("the balances do not follow on around ${r.date}")
        }
        val summary = text.substring(0, maxOf(0, text.indexOf("Date Description")))
        compare(summary, "-", out, "money out")
        compare(summary, "\\+", inn, "money in")
    }

    private fun compare(summary: String, sign: String, ours: Long, label: String) {
        val m = Regex("$sign£([\\d,]+\\.\\d\\d)").find(summary) ?: throw unreadable("could not find the total $label")
        val printed = Money.pence(m.groupValues[1])
        if (printed != ours) throw unreadable("the rows do not add up to the total $label (out by £${pounds(ours - printed)})")
    }
}
