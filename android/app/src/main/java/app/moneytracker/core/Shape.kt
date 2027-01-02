package app.moneytracker.core

import app.moneytracker.core.PdfWords.Row as Line
import app.moneytracker.core.PdfWords.Word
import java.time.DateTimeException
import java.time.LocalDate
import java.util.Locale

/**
 * How to read a kind of statement that [AnyStatement] cannot make out alone: where the date stands and how it is
 * written, how amounts are written, and what the bank calls its opening and closing balance. The same as the laptop's
 * Shape.java, whose samples it is tested with. The app first tries what the page itself suggests. What that leaves
 * unclear, a model works out from a copy with every letter an x and every digit
 * a 9, and only fills in a form. The shape rewrites the page into words AnyStatement knows, whose proof then decides; a
 * wrong one imports nothing. It is kept, so the next statement like it needs no model.
 */
data class Shape(val dateWord: Int, val order: String, val amounts: String, val opening: List<String>, val closing: List<String>, val skip: List<String>) {
    fun json(): String = Json.write(mapOf("dateWord" to dateWord, "order" to order, "amounts" to amounts, "opening" to opening, "closing" to closing, "skip" to skip))

    /** The page in words AnyStatement knows: dates first and as 2026-11-03, amounts as 1234.56, and balances by their English names. */
    fun apply(page: List<Line>): List<Line> = page.map { r ->
        var words = r.words.toMutableList()
        val d = date(words, dateWord, order)
        if (d != null) {
            val x = words.first().x
            val rest = words.take(dateWord).filterNot { Regex("[\\d.)#]+").matches(it.text) } + words.drop(dateWord + d.words) // not a row number
            words = (listOf(Word(x - 2, x - 1, d.text)) + rest).toMutableList()
        }
        for (i in (if (d == null) 0 else 1) until words.size) {
            val other = date(words, i, order) ?: continue // the period, or a second date
            if (other.words == 1 && other.year && !Regex("\\d+").matches(words[i].text)) words[i] = words[i].copy(text = other.text)
        }
        var out = amounts(words, if (d == null) 0 else 1)
        for (l in opening) out = named(out, l, if (l in closing) "Balance on" else "Opening balance", false)
        for (l in closing) if (l !in opening) out = named(out, l, "Closing balance", false)
        for (l in skip) if (l !in opening && l !in closing) out = named(out, l, "Sub total", true)
        Line(r.page, r.y, out)
    }

    private fun named(words: List<Word>, label: String, name: String, atStart: Boolean): List<Word> {
        val wanted = label.split(" ")
        val from = if (atStart && words.isNotEmpty() && Regex("\\d{4}-\\d\\d-\\d\\d").matches(words.first().text)) 1 else 0
        var i = from
        while (i + wanted.size <= words.size && (!atStart || i == from)) {
            if (words.subList(i, i + wanted.size).map(::plain) == wanted)
                return words.take(i) + Word(words[i].x, words[i + wanted.size - 1].end, name) + words.drop(i + wanted.size)
            i++
        }
        return words
    }

    private fun amounts(words: List<Word>, from: Int): List<Word> {
        if (amounts == "plain") return words
        val out = words.toMutableList()
        if (amounts == "apostrophes") out.replaceAll { if (Regex("[-+−]?\\d{1,3}(['’]\\d{3})+[.,]\\d\\d\\S{0,2}").matches(it.text)) it.copy(text = it.text.replace(Regex("['’]"), "")) else it }
        if (amounts == "spaces") for (i in out.size - 1 downTo from + 1) {
            val w = out[i]
            val before = out[i - 1]
            if (Regex("\\d{3}(\\d{3})*[.,]\\d\\d\\S{0,2}").matches(w.text) && Regex("[-+−]?\\d{1,3}").matches(before.text) && w.x - before.end < 9) {
                out.removeAt(i)
                out[i - 1] = Word(before.x, w.end, before.text + w.text.replace(',', '.'))
            }
        }
        if (amounts == "whole") for (i in out.size - 1 downTo from) { // only figures in columns of their own at the end of a line
            val w = out[i]
            val g = WHOLE.matchEntire(w.text)?.groupValues ?: break
            if (i > 0 && w.x - out[i - 1].end <= 12) break // "GROCER 24"
            out[i] = w.copy(text = g[1] + g[2] + g[3].replace(Regex("[,.']"), "") + ".00" + g[4] + g[5])
        }
        return out
    }

    private fun found(page: List<Line>, typed: Pair<Long, Long>?, today: LocalDate): AnyStatement.Found {
        require(span(page, dateWord, order) != Long.MAX_VALUE) { "Some dates on this statement could not be read." }
        val f = AnyStatement.read(apply(page), typed, today)
        val site = AnyStatement.site(page.joinToString("\n") { it.text })
        // The bank is part of the key: two banks may share a shape, and must not share an account.
        val who = if (f.bank.isEmpty()) "Bank not named" else site.ifEmpty { f.bank.lowercase(Locale.ROOT) }
        val said = listOf(dateWord, order, amounts, opening.joinToString(","), closing.joinToString(","), skip.joinToString(",")).joinToString(";")
        return f.copy(key = who + "|shape|" + Integer.toHexString(said.hashCode()) + if (f.card) "|card" else "", shape = json())
    }

    private class Dated(val text: String, val words: Int, val year: Boolean)

    companion object {
        val ORDERS = listOf("day_month_year", "month_day_year", "year_month_day")
        val AMOUNTS = listOf("plain", "spaces", "apostrophes", "whole")
        private const val MOST_LABELS = 12

        const val SYSTEM = """You work out how a bank statement is laid out. In the copy you get, every letter is x or X and every digit is 9, except for a few common banking words. Each line starts with its number and a colon. Two spaces or more separate columns.
A payment line holds a date, a description and one or more amounts. Fill in the form:
date_word: how many words stand before the date on a payment line (0 when the date is first, 1 after a row number).
date_order: the order the date is written in. Use the hint about its parts.
amounts: "plain" for 9,999.99 or 9.999,99; "spaces" for 9 999,99; "apostrophes" for 9'999.99; "whole" for amounts with no decimals.
opening_lines: numbers of up to 3 lines that may state the balance before the first payment, likeliest first.
closing_lines: numbers of up to 3 lines that may state the balance after the last payment, likeliest first.
not_payment_lines: numbers of lines among the payments that state a total or a balance and are not payments.
Use an empty list where there is none. Most statements state both balances above or below the payments."""

        private val LINES = mapOf("type" to "array", "items" to mapOf("type" to "integer"))
        val FORM: Map<String, Any?> = mapOf("type" to "object", "additionalProperties" to false,
            "properties" to mapOf("date_word" to mapOf("type" to "integer"), "date_order" to mapOf("type" to "string", "enum" to ORDERS),
                "amounts" to mapOf("type" to "string", "enum" to AMOUNTS), "opening_lines" to LINES, "closing_lines" to LINES, "not_payment_lines" to LINES),
            "required" to listOf("date_word", "date_order", "amounts", "opening_lines", "closing_lines", "not_payment_lines"))

        /** Common banking words and months, which say how a page is laid out and nothing about anyone. */
        private val KEEP = ("date description details amount paid in out money balance type payment transaction received by us statement brought carried forward " +
            "opening closing previous new cr dr narration particulars remarks withdrawal withdrawals deposit deposits debit credit txn tran value dt chq cheque ref no " +
            "inr rs upi neft imps rtgs nach ach atm pos nwd atw int pd total summary page of jan feb mar apr may jun jul aug sep oct nov dec").split(" ").toSet()

        private fun hidden(text: String) = Regex("\\p{L}+").replace(text.replace(Regex("\\p{N}"), "9")) { m ->
            if (m.value.lowercase(Locale.UK) in KEEP) m.value else m.value.replace(Regex("\\p{Lu}"), "X").replace(Regex("[^X]"), "x")
        }

        /** Whether the page has enough dated lines with figures to be worth asking about. */
        fun likely(page: List<Line>) = page.asSequence().filter { r -> dated(r) >= 0 && r.words.count { w -> w.text.any(Char::isDigit) } >= 2 }.take(3).count() == 3

        private fun dated(r: Line) = (0 until minOf(5, r.words.size)).firstOrNull { i -> ORDERS.any { date(r.words, i, it) != null } } ?: -1

        /** The page with every letter and digit hidden: all a model is shown. */
        fun masked(page: List<Line>): String {
            val out = StringBuilder()
            val most = IntArray(3)
            page.forEachIndexed { i, row ->
                val at = dated(row)
                if (at >= 0) PARTS.matchEntire(row.words[at].text)?.let { m -> for (p in 0..2) m.groupValues[p + 1].toIntOrNull()?.let { most[p] = maxOf(most[p], it) } }
                if (i >= 70 && i < page.size - 15) return@forEachIndexed
                val line = StringBuilder()
                var end = 0.0
                for (w in row.words) {
                    if (line.isNotEmpty()) line.append(if (w.x - end > 12) "   " else " ")
                    line.append(w.text)
                    end = w.end
                }
                out.append(i + 1).append(": ").append(hidden(line.toString()).take(180)).append('\n')
            }
            fun size(n: Int) = if (n > 31) "a year" else if (n > 12) "sometimes over 12, so a day" else "never over 12"
            return (if (most[0] == 0) "" else "Hint: in dates of three numbers, the first is ${size(most[0])}, the second ${size(most[1])}.\n") + out
        }

        /** The shape a model sees in a page. Its line numbers become the words printed there, which the next statement will have too. */
        private fun from(reply: Any?, page: List<Line>, where: Int, written: String): Shape {
            val m = reply as? Map<*, *>
            val at = (m?.get("date_word") as? Number)?.toInt()
            val order = m?.get("date_order")?.toString()
            val amounts = m?.get("amounts")?.toString()
            require(m != null && at != null && at in 0..4 && order in ORDERS && amounts in AMOUNTS) { "The model's answer could not be read." }
            // Where the date stands and how amounts are written can be tried out here, so the model's word on them is not needed.
            val s = Shape(where, order!!, written, emptyList(), emptyList(), emptyList())
            val rows = s.apply(page)
            return s.copy(opening = labels(m["opening_lines"], rows, true, 3), closing = labels(m["closing_lines"], rows, false, 3), skip = labels(m["not_payment_lines"], rows, true, MOST_LABELS))
        }

        private fun labels(numbers: Any?, rows: List<Line>, first: Boolean, most: Int): List<String> = (numbers as? List<*>).orEmpty().asSequence()
            .mapNotNull { (it as? Number)?.toInt() }.filter { it in 1..rows.size }.map { label(rows[it - 1].words, first) }.filter { it.isNotEmpty() }.distinct().take(most).toList()

        /** The words just before a line's first (or last) amount. A line of labels alone, its figures printed below: its first (or last) label. */
        private fun label(words: List<Word>, first: Boolean): String {
            val money = words.any { PdfWords.money(it) != null }
            val groups = mutableListOf(mutableListOf<Word>())
            for (w in words) {
                val now = groups.last()
                val amount = PdfWords.money(w) != null
                if (if (money) amount else now.isNotEmpty() && w.x - now.last().end > 12) groups += mutableListOf<Word>()
                if (!amount) groups.last() += w
            }
            if (money) groups.removeAt(groups.size - 1) // what follows the last amount
            val kept = groups.map { g -> g.dropWhile { plain(it).isEmpty() }.takeWhile { plain(it).isNotEmpty() } }.filter { it.isNotEmpty() } // a date inside it changes every month
            return (if (first) kept.firstOrNull() else kept.lastOrNull()).orEmpty().take(5).joinToString(" ", transform = ::plain)
        }

        /** A word's letters, in small ones; "" for a word with a digit in it or with none. */
        private fun plain(w: Word) = if (w.text.any(Char::isDigit)) "" else w.text.replace(Regex("[^\\p{L}\\p{M}]"), "").lowercase(Locale.ROOT)

        /** A shape as it was kept or synced: anything out of the ordinary is refused. */
        fun parse(json: String): Shape {
            require(json.length <= 4000) { UNKNOWN }
            val m = Json.parse(json) as? Map<*, *>
            fun words(k: String): List<String> = (m?.get(k) as? List<*>).let { l ->
                require(l != null && l.size <= MOST_LABELS && l.all { it is String && it.length <= 200 && Regex("[\\p{L}\\p{M} ]+").matches(it) }) { UNKNOWN }
                l.map { it as String }
            }
            val at = (m?.get("dateWord") as? Number)?.toInt()
            require(at != null && at in 0..4 && m["order"] in ORDERS && m["amounts"] in AMOUNTS) { UNKNOWN }
            return Shape(at, m["order"] as String, m["amounts"] as String, words("opening"), words("closing"), words("skip"))
        }

        private const val UNKNOWN = "That kind of statement is not known."
        private val WHOLE = Regex("([-+−(]?)([£€$₹]?)(\\d{1,3}(?:[,.']\\d{2,3})*[,.']\\d{3}|\\d{1,8})(\\)?)(-|cr|dr)?", RegexOption.IGNORE_CASE)
        private val PARTS = Regex("(\\d{1,4})[/.-](\\d{1,2})(?:[/.-](\\d{2,4}))?[.,]?")
        private val TOGETHER = Regex("(\\d{2})(\\d{2})(\\d{2})(\\d{2})?")
        private const val MONTHS = "(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)"
        private val NAMED = Regex("(\\d{1,4})[ /.-]*$MONTHS[a-z]*[ ,/.-]*(\\d{1,4})", RegexOption.IGNORE_CASE)
        private val NAMED_FIRST = Regex("$MONTHS[a-z]*[ ,/.-]*(\\d{1,2})[ ,/.-]+(\\d{2,4})", RegexOption.IGNORE_CASE)

        /** The date at a word. One with no year stays as day/month, for AnyStatement to work the year out. */
        private fun date(words: List<Word>, at: Int, order: String): Dated? {
            for (n in minOf(3, words.size - at) downTo 1) {
                val s = words.subList(at, at + n).joinToString(" ") { it.text }
                var p: List<String>? = null
                if (n == 1) {
                    val parts = PARTS.matchEntire(s)?.groupValues
                    val together = TOGETHER.matchEntire(s)?.groupValues
                    if (parts != null) {
                        if (parts[3].isEmpty() && "." in s && !s.endsWith(".")) return null // an amount
                        p = parts.drop(1)
                    } else if (together != null) p = if (together[4].isEmpty()) together.subList(1, 4)
                        else if (order.startsWith("year")) listOf(together[1] + together[2], together[3], together[4]) else listOf(together[1], together[2], together[3] + together[4])
                }
                if (p != null) {
                    val (y, m, d) = when (order) {
                        "month_day_year" -> listOf(p[2], p[0], p[1])
                        "year_month_day" -> if (p[2].isEmpty()) listOf("", p[0], p[1]) else p
                        else -> listOf(p[2], p[1], p[0])
                    }
                    return made(y, m.toInt(), d.toInt(), n)
                }
                NAMED_FIRST.matchEntire(s)?.groupValues?.let { return made(it[3], month(it[1]), it[2].toInt(), n) }
                NAMED.matchEntire(s)?.groupValues?.let {
                    val year = it[1].length == 4 || order.startsWith("year")
                    return made(it[if (year) 1 else 3], month(it[2]), it[if (year) 3 else 1].toInt(), n)
                }
            }
            return null
        }

        private fun month(name: String) = "janfebmaraprmayjunjulaugsepoctnovdec".indexOf(name.lowercase(Locale.ROOT)) / 3 + 1

        private fun made(year: String, month: Int, day: Int, words: Int): Dated? = try {
            if (year.isEmpty()) Dated(String.format(Locale.ROOT, "%02d/%02d", LocalDate.of(2024, month, day).dayOfMonth, month), words, false)
            else (year.toInt() + if (year.length == 2) 2000 else 0).let { y -> if (y !in 2000..2100) null else Dated(LocalDate.of(y, month, day).toString(), words, true) }
        } catch (notADate: DateTimeException) { null }

        /** The days from the first date to the last in this order; the most there is when a dated line makes no date in it. */
        private fun span(page: List<Line>, at: Int, order: String): Long {
            var first = Long.MAX_VALUE
            var last = Long.MIN_VALUE
            for (r in page) {
                if (at >= r.words.size || ORDERS.all { date(r.words, at, it) == null }) continue
                val d = date(r.words, at, order) ?: return Long.MAX_VALUE
                if (!d.year) continue
                val day = LocalDate.parse(d.text).toEpochDay()
                first = minOf(first, day)
                last = maxOf(last, day)
            }
            return if (first > last) 0 else last - first
        }

        /**
         * Reads a page AnyStatement refused: with the shapes already [kept], then with a new one from [helper], which fills in
         * [FORM] for a masked page. Null when none is proved by the statement's own figures.
         */
        fun read(page: List<Line>, typed: Pair<Long, Long>?, today: LocalDate, kept: List<String>, helper: ((String) -> Any?)?): AnyStatement.Found? {
            if (!likely(page)) return null
            for (json in kept) try { return parse(json).found(page, typed, today) } catch (notThisOne: IllegalArgumentException) { } catch (notThisOne: ArithmeticException) { }
            val joined = page.map { Line(it.page, it.y, PdfWords.joined(it.words)) }
            val tries = Tries(joined, typed, today)
            tries.alone(emptyList())?.let { return it }
            if (helper != null) try {
                tries.helped(helper(masked(joined)))?.let { return it }
            } catch (off: IllegalArgumentException) {
                if (tries.ends == null) throw off // typing two balances is more use than hearing about the model
            }
            tries.ends?.let { if (typed == null) throw it }
            return null
        }

        private class Tries(val page: List<Line>, val typed: Pair<Long, Long>?, val today: LocalDate) {
            var ends: AnyStatement.NeedsBalances? = null
            /** Where most dated lines have their date. */
            val at = IntArray(5).also { seen -> for (r in page) dated(r).let { if (it >= 0) seen[it]++ } }.let { seen -> seen.indices.maxByOrNull { seen[it] } ?: 0 }

            private fun tried(s: Shape): AnyStatement.Found? = try { s.found(page, typed, today) }
                catch (e: AnyStatement.NeedsBalances) { if (ends == null) ends = e; null }
                catch (notProved: IllegalArgumentException) { null } catch (notProved: ArithmeticException) { null }

            fun helped(reply: Any?): AnyStatement.Found? {
                var skip = emptyList<String>()
                // Sums say nothing about dates, so the order is not left to the model: the one that keeps the payments closest
                // together comes first, and its own choice only settles a tie.
                for (amounts in AMOUNTS) {
                    val s = from(reply, page, at, amounts)
                    if (skip.isEmpty()) skip = s.skip
                    for (order in (listOf(s.order) + ORDERS).distinct().sortedBy { span(page, at, it) }) tried(s.copy(order = order))?.let { return it }
                }
                return if (skip.isEmpty()) null else alone(skip)
            }

            private fun agree(all: List<AnyStatement.Found>) = all.all { it.rows == all[0].rows && it.opening == all[0].opening && it.closing == all[0].closing }

            /** Whether every payment has the plus or minus it is printed with. A card's may mean the opposite, so they settle nothing there. */
            private fun asPrinted(f: AnyStatement.Found): Boolean {
                val printed = parse(f.shape).apply(page).filter(::isoDated).mapNotNull { r -> r.words.firstNotNullOfOrNull { PdfWords.money(it) } }
                return !f.card && f.rows.all { r -> printed.any { kotlin.math.abs(it.pence) == kotlin.math.abs(r.pence) && it.sign != 0 && it.sign == java.lang.Long.signum(r.pence) } }
            }

            /**
             * What the page itself suggests: every way its dates and amounts could be written, with the figures named near the
             * payments as its balances. Many are tried, so one is taken only when all that are proved say the same.
             */
            fun alone(skip: List<String>): AnyStatement.Found? {
                for ((span, orders) in ORDERS.groupBy { span(page, at, it) }.toSortedMap()) {
                    if (span == Long.MAX_VALUE) continue
                    val proved = mutableListOf<AnyStatement.Found>()
                    for (order in orders) {
                        var plain: List<Line>? = null
                        for (amounts in AMOUNTS) {
                            val rows = Shape(at, order, amounts, emptyList(), emptyList(), emptyList()).apply(page)
                            if (plain == null) plain = rows else if (rows == plain) continue
                            val names = if (typed == null) near(rows) else emptyList()
                            val pairs = listOf(emptyList<String>() to emptyList<String>()) + names.flatMap { o -> names.filter { it != o }.map { listOf(o) to listOf(it) } }
                            for ((o, c) in pairs) tried(Shape(at, order, amounts, o, c, skip))?.let { proved += it }
                        }
                    }
                    if (proved.isEmpty()) continue
                    if (agree(proved)) return proved.first()
                    // Opening and closing balance swapped add up too, with money in and out swapped: then the printed signs decide.
                    return proved.filter(::asPrinted).takeIf { it.isNotEmpty() && agree(it) }?.first()
                }
                return null
            }
        }

        private fun isoDated(r: Line) = r.words.isNotEmpty() && Regex("\\d{4}-\\d\\d-\\d\\d|\\d\\d/\\d\\d").matches(r.words.first().text)

        /** The names of figures on lines without a date, those nearest the payments first. */
        private fun near(rows: List<Line>): List<String> {
            val table = rows.indices.filter { isoDated(rows[it]) }
            return rows.indices.filter { i -> !isoDated(rows[i]) && rows[i].words.any { PdfWords.money(it) != null } }
                .sortedBy { i -> table.minOfOrNull { kotlin.math.abs(it - i) } ?: 0 }
                .flatMap { listOf(label(rows[it].words, true), label(rows[it].words, false)) }.filter { it.isNotEmpty() }.distinct().take(6)
        }
    }
}
