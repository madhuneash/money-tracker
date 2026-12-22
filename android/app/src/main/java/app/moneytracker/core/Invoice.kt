package app.moneytracker.core

import app.moneytracker.core.PdfWords.Amount
import app.moneytracker.core.PdfWords.Row
import app.moneytracker.core.PdfWords.Word
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Reads a bill, invoice or order confirmation that is a PDF, from any shop. The same rules as the laptop
 * (Invoice.java): the table of items is found by its headings, and of its price columns the one that adds up
 * to the printed total is used.
 */
object Invoice {
    private val I = RegexOption.IGNORE_CASE
    private val NAME_HEAD = Regex("(item |product |service )?(description|name|details)|items?|products?|articles?|particulars|items? ordered|description of (goods|services)|services?")
    private val QTY_HEAD = Regex("qty|quantity|units|no of items|pcs|nos")
    private val PRICE_HEAD = Regex("((unit|item|net|total|gross|line) )?(price|amount|total|cost|rate|subtotal|value)|mrp|charges?")
    private val NUMBER_HEAD = Regex("(sl|sr|s) ?(no)?|no|#|line")
    private val HEADING_WORDS = Regex("[(£₹)]*(excl?|incl?|ex|inc|vat|gst|tax|unit|price|item|items|sub ?total|rate|amount|total|net|gross|type|no|of|per|each|qty|£|₹|%)?[.:)£₹]*", I)
    private val BEST_TOTAL = Regex("\\b(grand total|order total|invoice total|total payable|total paid|amount paid|total charged|total amount payable|you paid|total for this order)\\b", I)
    private val GOOD_TOTAL = Regex("\\b(amount due|balance due|total due|total amount|total to pay|amount payable|total \\(?inc\\w*\\.? (vat|gst|tax)\\)?)", I)
    private val PLAIN_TOTAL = Regex("^\\W*total( ?\\(?(£|₹|gbp|inr)\\)?)?\\W*$", I)
    private val NOT_THE_TOTAL = Regex("\\b(sub ?-?total|before|excl\\w*|ex|net|savings?|discount|total (vat|tax|gst|items|qty|quantity))\\b", I)
    private val TOTAL_ROW = Regex("^\\W*(items?(\\(s\\))? )?(sub ?-?)?total\\b.*", I)
    private val DELIVERY = Regex("^\\W*(shipping|postage|delivery|p ?& ?p|carriage|packaging)\\b.*", I)
    private val DISCOUNT = Regex("\\b(discount|promotions?( applied)?|voucher|coupon|money off|you saved)\\b", I)
    private val ITEM_DETAILS = Regex("(?i)^\\W*(asin|sku|hsn|sac|sold by|seller|condition|product code|item code|item no|serial|imei|barcode|ean|vat|gst|igst|cgst|sgst|dispatched|delivered|returns?)\\b.*|(?-i)^[A-Z0-9]{8,}$")
    private val SELLER = Regex("\\b(?:sold by|seller|supplied by|supplier|retailer)\\s*:?\\s+(.{2,60})", I)
    private val COMPANY = Regex("^\\W*(.{2,45}?),?\\s+(?:ltd|limited|plc|llp|inc|gmbh|pvt\\.? ltd|private limited|s\\.?a\\.?r\\.?l|b\\.?v)\\b.*", I)
    private val BILL_TO = Regex(".*\\b(bill(ed)?|ship|deliver(ed)?) to\\b.*", I)
    private val MANY = Regex("^(\\d{1,3})\\s?(?:x|of:?)\\s+(?=\\S)", I)
    private val SITE = Regex("(?<![@\\w.-])(?:https?://)?(?:www\\.)?([a-z0-9-]{2,40})\\.(?:com|co\\.uk|co\\.in|bank\\.in|bank|in|uk|net|org)\\b", I)
    private val NOT_A_SHOP = Regex("fscs|fca|visa|mastercard|financial-ombudsman|gov|rbi|google|apple")

    private class Line(var name: String = "", val named: Boolean = false, val quantity: Int = 1, val money: List<Amount> = emptyList()) {
        val more = mutableListOf<String>()
        var ended = false
    }

    private class Head(val x: Double, val end: Double, val kind: Regex)

    private fun Regex.within(s: String) = containsMatchIn(s)

    fun read(page: List<Row>, today: LocalDate = LocalDate.now()): BillDraft {
        require(page.isNotEmpty()) { "No text found. This PDF may be a scan: take a photo of the bill instead." }
        val rows = page.map { it.copy(words = PdfWords.joined(it.words)) }
        var total = total(rows)
        val lines = mutableListOf<Line>()
        val extras = LongArray(2) // delivery, money off
        val inTable = mutableSetOf<Int>()
        table(rows, lines, extras, inTable)
        val items = priced(lines, extras, total)
        // A till receipt saved as a PDF has no table: the reader for photos knows those.
        val plain = runCatching { Bills.fromText(rows.joinToString("\n") { it.text }) }.getOrNull()
        if (total == 0L) total = plain?.total ?: 0
        val theirs = plain?.items ?: emptyList()
        val usePlain = items.isEmpty() || (items.sumOf { it.pence } != total && theirs.isNotEmpty() && theirs.sumOf { it.pence } == total)
        val gift = plain?.takeIf { it.total == total && it.gift < total }?.gift ?: 0
        return BillDraft(shop(rows, inTable), date(rows, today), total, plain?.tender ?: "", if (usePlain) theirs else items.take(100), gift)
    }

    // ------------------------------------------------------------------ the total

    private fun total(rows: List<Row>): Long {
        for (label in listOf(BEST_TOTAL, GOOD_TOTAL, PLAIN_TOTAL)) {
            var best = 0L
            for ((i, row) in rows.withIndex()) {
                val first = row.words.indexOfFirst { PdfWords.money(it) != null }
                val name = (if (first < 0) row.words else row.words.take(first)).joinToString(" ") { it.text }
                val found = label.find(name) ?: continue
                if (NOT_THE_TOTAL.within(name)) continue
                var last = row.words.mapNotNull(PdfWords::money).lastOrNull()
                if (last == null && i + 1 < rows.size) {
                    // The label may be a heading with its figure below it.
                    var at = 0
                    var under = row.words.last()
                    for (w in row.words) { if (at <= found.range.first) under = w; at += w.text.length + 1 }
                    last = rows[i + 1].words.mapNotNull(PdfWords::money).minByOrNull { abs(it.x - under.x) }?.takeIf { abs(it.x - under.x) < 60 }
                }
                if (last != null && last.sign >= 0) best = maxOf(best, last.pence)
            }
            if (best > 0) return best
        }
        return 0
    }

    // ------------------------------------------------------------------ the items

    private fun clean(s: String) = s.lowercase().replace(Regex("\\(.*?\\)"), " ").replace(".", " ").replace("*", " ")
        .replace(Regex("\\s+"), " ").trim().replace(Regex("[£₹:()]"), "").trim()

    private fun heads(row: Row): List<Head> {
        val words = row.words.filter { clean(it.text).isNotEmpty() }
        if (words.any { PdfWords.money(it) != null }) return emptyList()
        val out = mutableListOf<Head>()
        var i = 0
        while (i < words.size) {
            var used = 0
            for (n in minOf(3, words.size - i) downTo 1) {
                val phrase = clean(words.subList(i, i + n).joinToString(" ") { it.text })
                val kind = listOf(NAME_HEAD, QTY_HEAD, PRICE_HEAD, NUMBER_HEAD).firstOrNull { it.matches(phrase) } ?: continue
                out += Head(words[i].x, words[i + n - 1].end, kind)
                used = n
                break
            }
            i += maxOf(1, used)
        }
        val named = out.any { it.kind == NAME_HEAD }
        val priced = out.any { it.kind == PRICE_HEAD || it.kind == QTY_HEAD }
        return if (named && priced && out.size * 3 >= words.size) out else emptyList()
    }

    private fun table(rows: List<Row>, lines: MutableList<Line>, extras: LongArray, inTable: MutableSet<Int>) {
        var heads = emptyList<Head>()
        var table = false
        var finished = false
        for ((i, row) in rows.withIndex()) {
            val found = heads(row)
            if (found.isNotEmpty() && !finished) { heads = found; table = true; inTable += i; continue }
            val money = row.words.mapNotNull(PdfWords::money)
            val label = row.words.filter { PdfWords.money(it) == null }.joinToString(" ") { it.text }
            val totals = BEST_TOTAL.within(label) || GOOD_TOTAL.within(label) || TOTAL_ROW.matches(label)
            if (money.isNotEmpty() && lines.isNotEmpty() && !finished) {
                // Delivery and money off are printed in the table or between it and the total.
                if (DELIVERY.matches(label)) { extras[0] += money.last().pence; if (table) inTable += i; continue }
                if (DISCOUNT.within(label) && !totals) { extras[1] += money.last().pence; continue }
            }
            if (totals && lines.isNotEmpty()) {
                table = false
                if (!NOT_THE_TOTAL.within(label) && money.isNotEmpty()) finished = true
                continue
            }
            if (!table) continue
            if (money.isEmpty() && row.words.all { HEADING_WORDS.matches(it.text) }) continue
            inTable += i
            item(row, heads, money, lines)
        }
        // Where the name is printed above its prices, the lines collected under one item name the next.
        for (i in 1 until lines.size) {
            val before = lines[i - 1]
            if (lines[i].name.isNotEmpty() || before.more.isEmpty()) continue
            lines[i].name = before.more.joinToString(" ")
            before.more.clear()
        }
        lines.removeAll { it.money.isEmpty() }
    }

    private fun item(row: Row, heads: List<Head>, money: List<Amount>, lines: MutableList<Line>) {
        val name = heads.first { it.kind == NAME_HEAD }
        val qty = heads.firstOrNull { it.kind == QTY_HEAD }
        // Other columns printed before the name, such as a line number or the quantity.
        val left = heads.filter { it.end < name.x }.maxOfOrNull { it.end } ?: -1.0
        var quantity = 0
        var right = money.firstOrNull()?.x ?: Double.MAX_VALUE
        if (qty != null) for (w in row.words)
            if (quantity == 0 && w.text.matches(Regex("\\d{1,3}(\\.0+)?")) && w.x < qty.end + 12 && w.end > qty.x - 12) {
                quantity = maxOf(1, w.text.toDouble().toInt())
                if (w.x > name.x) right = minOf(right, w.x)
            }
        var words = row.words.filter { it.x > left && it.end <= right && PdfWords.money(it) == null && !it.text.matches(Regex("[£₹]|\\d+(\\.\\d+)?%")) }
            .joinToString(" ") { it.text }.trim()
        MANY.find(words)?.let { m ->
            if (quantity == 0) quantity = maxOf(1, m.groupValues[1].toInt())
            words = words.substring(m.range.last + 1)
        }
        if (money.isNotEmpty()) { lines += Line(words, words.isNotEmpty(), maxOf(1, quantity), money); return }
        if (words.isEmpty()) return
        if (lines.isEmpty()) lines += Line() // words before the first price
        val last = lines.last()
        if (ITEM_DETAILS.matches(words)) last.ended = true
        else if (!last.ended && last.more.size < 4) last.more += words
    }

    /** Settles which column holds what was paid: the one that adds up, once delivery and money off are counted. */
    private fun priced(lines: List<Line>, extras: LongArray, total: Long): List<BillItem> {
        if (lines.isEmpty()) return emptyList()
        // Each line's amount, counting columns from the right.
        fun column(fromRight: Int) = lines.map { it.money[maxOf(0, it.money.size - 1 - fromRight)].pence }
        var best: List<Long>? = null
        var delivery = 0L
        var off = 0L
        search@ for (c in 0 until lines.maxOf { it.money.size }) for (with in 0 until 4) {
            val d = if (with % 2 == 0) extras[0] else 0
            val o = if (with < 2) extras[1] else 0
            if (column(c).sum() + d - o != total) continue
            best = column(c); delivery = d; off = o
            break@search
        }
        var full = best ?: column(0)
        if (best == null) {
            // Prices before VAT: shared out over the items so they add up to what was paid.
            val sum = full.sum()
            val goods = total - extras[0]
            if (sum > 0 && goods > sum && goods <= sum * 130 / 100 && extras[1] == 0L) { full = share(full, goods); delivery = extras[0] }
        }
        val paid = if (off > 0 && off < full.sum()) share(full, full.sum() - off) else full
        val items = lines.mapIndexed { i, l ->
            var n = mask((listOf(l.name) + if (l.named) l.more else emptyList()).joinToString(" ")).replace(Regex("^\\W+|[\\s,;|-]+$"), "")
            n = n.take(60).trim()
            if (n.count { it.isLetter() } < 2) n = "Item ${i + 1}"
            BillItem(n, l.quantity, paid[i], full[i] - paid[i])
        }
        return if (delivery > 0) items + BillItem("Delivery", 1, delivery) else items
    }

    /** Scales amounts to a new total, to the penny. */
    private fun share(pence: List<Long>, total: Long): List<Long> {
        val sum = pence.sum()
        var before = 0L
        var given = 0L
        return pence.map { p ->
            before += p
            val upTo = (before.toDouble() * total / sum).roundToLong()
            (upTo - given).also { given = upTo }
        }
    }

    // ------------------------------------------------------------------ when and where

    /** Each date with the words printed before it, or above it when it stands alone under a heading. */
    private fun date(rows: List<Row>, today: LocalDate): String {
        val labelled = mutableListOf<String>()
        var above = emptyList<List<Word>>()
        for (row in rows) {
            val cells = cells(row)
            for ((c, words) in cells.withIndex()) {
                val cell = text(words)
                if (BillDate.find(listOf("Date $cell"), today).isEmpty()) continue
                var label = ""
                if (!cell.contains(Regex("[A-Za-z]{4,}")) || cell.matches(Regex("(?i)[\\d\\s,]*[a-z]{3,9}[\\d\\s,]*"))) {
                    val x = words.first().x
                    label = if (c > 0 && text(cells[c - 1]).none { it.isDigit() }) text(cells[c - 1])
                        else above.firstOrNull { it.first().x < x + 40 && it.last().end > x - 5 }?.let(::text) ?: ""
                }
                labelled += "$label $cell".trim()
                labelled += "-"
            }
            above = cells
        }
        return BillDate.find(labelled, today)
    }

    private fun cells(row: Row): List<List<Word>> {
        val out = mutableListOf<MutableList<Word>>()
        for (w in row.words) {
            if (out.isEmpty() || w.x - out.last().last().end > 11) out += mutableListOf<Word>()
            out.last() += w
        }
        return out
    }

    private fun text(words: List<Word>) = words.joinToString(" ") { it.text }

    private fun shop(rows: List<Row>, inTable: Set<Int>): String {
        // "Boots, size 9" inside the table is not the shop.
        val outside = rows.filterIndexed { i, _ -> i !in inTable }.joinToString("\n") { it.text }
        Bills.shop(outside).takeIf { it.isNotEmpty() }?.let { return it }
        rows.firstNotNullOfOrNull { SELLER.find(it.text) }?.let { return company(it.groupValues[1]) }
        rows.flatMap(::cells).map(::text).firstOrNull { COMPANY.matches(it) && !BILL_TO.matches(it) }?.let { return company(it) }
        val sites = SITE.findAll(outside).map { it.groupValues[1].lowercase() }.filter { !NOT_A_SHOP.matches(it) }.groupingBy { it }.eachCount()
        return sites.maxByOrNull { it.value }?.key?.replaceFirstChar { it.uppercase() } ?: ""
    }

    private fun company(name: String) =
        mask(COMPANY.matchEntire(name)?.groupValues?.get(1) ?: name.split(Regex(" {2,}|[,|(]"))[0]).take(40).trim()
}
