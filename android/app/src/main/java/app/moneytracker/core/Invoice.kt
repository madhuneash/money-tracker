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
    private val BEST_TOTAL = Regex("\\b(grand total|order total|invoice total|total payable|total( (price|cost|amount|value))? paid|amount paid|total charged|total amount payable|you paid|total for this order)\\b", I)
    private val GOOD_TOTAL = Regex("\\b(amount due|balance due|total due|total amount|total to pay|amount payable|total \\(?inc\\w*\\.? (vat|gst|tax)\\)?)", I)
    /** Any other wording, such as "Total price": taken only with its amount beside it, and when nothing above is there. */
    private val ANY_TOTAL = Regex("^\\W*total\\b", I)
    private val BY_CARD = Regex("^\\W*(?:\\w{1,2}\\W+|\\w)??(paid (by|with) )?((credit|debit|bank) )?(card( payment)?|visa|mastercard|amex|american express|paypal|apple pay|google pay|klarna|cash)\\b.*", I)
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

    private val GRAND_TOTAL = Regex("\\bgrand total\\b", I)
    private val SUBTOTAL = Regex("\\b(items?(\\(s\\))? )?sub ?-?total\\b", I)
    private val GIFT = Regex("\\b[a-z]?gift ?(card|certificate|voucher|balance)|\\b(one4all|love2shop)\\b|\\b(store|account) credit\\b", I)
    /** Money printed on a bill that is not the price of something bought. */
    private val NOT_A_PRICE = Regex("\\b(totals?|sub ?-?total|vat|gst|tax|visa|mastercard|amex|maestro|paypal|card|payments?|paid|ending|refund\\w*|transactions?" +
        "|points|balance|you saved?|rrp|was|import|fees?)\\b", I)
    /** Cards that are bought, not paid with. */
    private val CARD_BOUGHT = Regex("\\b(memory|sd|sdhc|sdxc|micro ?sd\\w*|graphics|video|sound|network|capture|sim|greetings?|birthday|christmas|playing|trading) cards?\\b", I)
    /** A new parcel: what comes before it is not the name of what is in it. */
    private val PARCEL = Regex("^\\W*(delivered|arriving|arrived|dispatched|shipped|not yet dispatched|out for delivery|collected|refunded|return (complete|received)|items? ordered|order (details|summary))\\b.*", I)
    /** Words an order page prints around an item. */
    private val PAGE_WORDS = Regex("^\\W*(your (package|parcel|order)|package was|parcel was|it was|handed|left (in|near|with|at|by)|signed|buy (it )?again|view |track |write a|leave |share |ask |get " +
        "|return|replace|problem|invoice|print|page \\d|https?:|www\\.|eligible|in stock|gift options|[qo]ty\\b|quantity\\b).*", I)
    private val COUNT = Regex("\\b(?:[qo]ty|quantity)\\s*:?\\s*(\\d{1,2})\\b|^(\\d{1,2})\\s?(?:x|of:?)\\s+(?=\\S)", I)

    /** An amount and the words that label it: those just before it, not an address printed further left. */
    private class Labelled(val row: Int, val label: String, val money: Amount)

    /** What the bill says about itself, apart from its items. off: money taken off; gift: paid by gift card. */
    private class Summary(val total: Long, val subtotal: Long, val delivery: Long, val off: Long, val gift: Long, val rows: Set<Int>)

    private class Line(var name: String = "", val named: Boolean = false, val quantity: Int = 1, val money: List<Amount> = emptyList()) {
        val more = mutableListOf<String>()
        var ended = false
    }

    private class Head(val x: Double, val end: Double, val kind: Regex)

    private fun Regex.within(s: String) = containsMatchIn(s)

    /**
     * A bill read from a picture. [till] is what the reader of till receipts made of it: it stands if it adds up,
     * then an order page or invoice read by its columns, and if neither adds up a printed grand total decides.
     */
    fun better(till: BillDraft, words: List<PdfWords.Box>, today: LocalDate = LocalDate.now()): BillDraft {
        fun BillDraft.addsUp() = items.isNotEmpty() && items.sumOf { it.pence } == total
        // An order page can seem to add up as a till receipt, but its dates and names need its columns.
        if (words.isEmpty() || (till.addsUp() && PdfWords.placed(words).none { ORDER_PAGE.within(it.text) })) return till
        // Of the ways the page may be laid out, the one whose figures agree.
        val (page, columns) = PdfWords.views(words).map { it to read(it, today) }.maxBy { (_, b) ->
            (if (b.total > 0 && b.addsUp()) 16 else 0) + (if (b.total > 0) 8 else 0) + (if (b.date.isEmpty()) 0 else 4) +
                (if (b.gift > 0) 2 else 0) + (if (b.shop.isEmpty()) 0 else 1)
        }
        if (columns.total > 0 && columns.addsUp()) return columns.copy(shop = columns.shop.ifEmpty { till.shop }, date = columns.date.ifEmpty { till.date })
        return if (!till.addsUp() && (summary(page).total > 0 || (till.total == 0L && columns.total > 0))) columns else till
    }

    private val ORDER_PAGE = Regex("\\border (number|summary|details|date|placed|information)\\b|\\bpayment information\\b", I)
    private val INVOICE_NUMBER = Regex("(?i)\\b(?:invoice|bill|receipt)\\s*(?:#|no\\b\\.?|number|id)\\s*[:.#]?\\s*((?=\\S*\\d)[A-Z0-9][\\w/-]{3,})")
    private val ORDER_NUMBER = Regex("(?i)\\border\\s*(?:#|no\\b\\.?|number|id)\\s*[:.#]?\\s*((?=\\S*\\d)[A-Z0-9][\\w/-]{3,})")
    private val PAYMENT = Regex("(?i)\\bpayment ref\\w*\\.?\\s*(?:id|no\\b\\.?|number|#)?\\s*[:.#]?\\s*((?=\\S*\\d)[\\w-]{6,})")
    private val FIRST_PAGE = Regex("(?i)\\bpage\\s*1\\s*(?:of|/)\\s*\\d+\\b")

    private fun number(rows: List<Row>, kind: Regex) = rows.firstNotNullOfOrNull { kind.find(it.text) }?.groupValues?.get(1)?.uppercase() ?: ""

    /**
     * Every bill in a file, which may hold several, each starting on a page of its own. Bills paid together (the
     * same payment reference or, where none is printed, the same order) are one, as they are to the bank; a second
     * copy of a bill is left out.
     */
    fun bills(page: List<Row>, today: LocalDate = LocalDate.now()): List<BillDraft> {
        val sheets = page.groupBy { it.page }.values.toList()
        if (sheets.size !in 2..60) return listOf(read(page, today))
        var parts: List<List<Row>> = sheets
        if (!sheets.all { FileKind.proved(read(it, today)) }) {
            // A page belongs to the bill before it unless it says it is a first page or has another number.
            val split = mutableListOf<MutableList<Row>>()
            var current = ""
            for (sheet in sheets) {
                val number = number(sheet, INVOICE_NUMBER)
                val other = number.isNotEmpty() && current.isNotEmpty() && number != current
                if (split.isEmpty() || other || sheet.any { FIRST_PAGE.containsMatchIn(it.text) }) { split += mutableListOf<Row>(); current = "" }
                split.last() += sheet
                if (number.isNotEmpty()) current = number
            }
            parts = split
        }
        if (parts.size == 1) return listOf(read(page, today))
        val bills = linkedMapOf<String, BillDraft>()
        val seen = mutableSetOf<Pair<String, BillDraft>>()
        var sure = true
        for ((i, part) in parts.withIndex()) {
            val bill = read(part, today)
            if (bill.total == 0L && bill.items.isEmpty()) continue // terms, or a blank back
            if (!seen.add(number(part, INVOICE_NUMBER) to bill)) continue
            sure = sure && FileKind.proved(bill)
            val paid = number(part, PAYMENT).ifEmpty { number(part, ORDER_NUMBER) }
            val key = if (paid.isEmpty()) "$i" else "${bill.shop}|${bill.date}|$paid"
            bills[key] = bills[key]?.let { a ->
                a.copy(total = a.total + bill.total, gift = a.gift + bill.gift, items = (a.items + bill.items).take(100),
                    tender = if (a.tender == bill.tender) a.tender else "")
            } ?: bill
        }
        if (!sure || bills.isEmpty()) {
            val whole = read(page, today)
            if (bills.isEmpty() || FileKind.proved(whole)) return listOf(whole)
        }
        return bills.values.toList()
    }

    fun read(page: List<Row>, today: LocalDate = LocalDate.now()): BillDraft {
        require(page.isNotEmpty()) { "No text found. This PDF may be a scan: take a photo of the bill instead." }
        var rows = page.map { it.copy(words = PdfWords.joined(it.words)) }
        // Where prices are written £12.99, "2,25" is a flat and a house number.
        if (rows.any { r -> r.words.any { it.text.matches(Regex("[£₹][\\d,]*\\d\\.\\d\\d")) } }) rows = rows.map { r ->
            r.copy(words = r.words.map { if (it.text.matches(Regex("\\d+,\\d\\d"))) it.copy(text = it.text.replace(",", ", ")) else it }) }
        val summary = summary(rows)
        var total = if (summary.total > 0) summary.total else total(rows)
        val lines = mutableListOf<Line>()
        val extras = LongArray(2) // delivery, money off
        val inTable = mutableSetOf<Int>()
        table(rows, lines, extras, inTable)
        var items = priced(lines, extras, total)
        if (items.sumOf { it.pence } != total) {
            // No table, or one that does not add up: an order page, where each item is a name with a price below it.
            val loose = loose(rows, summary, total)
            if (items.isEmpty() || loose.sumOf { it.pence } == total) items = loose
            // A payment line with a stray figure on it, such as the clock in a photo of a screen, is not an item.
            val bought = items.filterNot { GIFT.within(it.name) || BY_CARD.matches(it.name) }
            if (bought.isNotEmpty() && items.sumOf { it.pence } != total && bought.sumOf { it.pence } == total) items = bought
        }
        // A till receipt saved as a PDF has no table: the reader for photos knows those.
        val plain = runCatching { Bills.fromText(rows.joinToString("\n") { it.text }) }.getOrNull()
        if (total == 0L) total = plain?.total ?: 0
        // Postage alone is not what was bought.
        val theirs = plain?.items?.takeUnless { all -> all.all { DELIVERY.matches(it.name) } } ?: emptyList()
        val usePlain = items.isEmpty() || (items.sumOf { it.pence } != total && theirs.isNotEmpty() && theirs.sumOf { it.pence } == total)
        var gift = plain?.takeIf { it.total == total && it.gift < total }?.gift ?: 0
        var tender = plain?.tender ?: ""
        // Gift cards and a bank card, each with its amount: they are what was paid when they add up to the total.
        val said = labelled(rows)
        val byGift = said.filter { GIFT.within(it.label) }.sumOf { it.money.pence }
        val byCard = said.filter { !GIFT.within(it.label) && BY_CARD.matches(it.label) }.sumOf { it.money.pence }
        if (byGift > 0 && byCard > 0 && byGift + byCard == total) { gift = byGift; if (tender == "gift") tender = "" }
        // Several gift cards, proven by the amount the bank card paid, are more than the largest line.
        if (summary.gift > 0 && gift <= summary.gift) {
            gift = if (summary.gift < total) summary.gift else 0
            tender = if (gift == 0L) "gift" else if (tender == "gift") "" else tender
        }
        return BillDraft(shop(rows, inTable), date(rows, today), total, tender, if (usePlain) theirs else items.take(100), gift)
    }

    // ------------------------------------------------------------------ the summary: totals, delivery, money off

    private fun labelled(rows: List<Row>): List<Labelled> {
        val out = mutableListOf<Labelled>()
        for ((i, row) in rows.withIndex()) {
            var label = ""
            for (cell in cells(row)) {
                val words = mutableListOf<String>()
                for (w in cell) {
                    val m = PdfWords.money(w)
                    if (m == null) words += w.text else out += Labelled(i, if (words.isEmpty()) label else words.joinToString(" "), m)
                }
                if (words.isNotEmpty()) label = words.joinToString(" ")
            }
        }
        return out
    }

    private fun summary(rows: List<Row>): Summary {
        var grand = -1L
        var plain = 0L
        var subtotal = 0L
        var delivery = 0L
        var off = 0L
        var gift = 0L
        val at = mutableSetOf<Int>()
        for (l in labelled(rows)) {
            val p = l.money.pence
            var known = true
            when {
                GRAND_TOTAL.within(l.label) -> grand = maxOf(grand, p)
                SUBTOTAL.within(l.label) -> subtotal = maxOf(subtotal, p)
                GIFT.within(l.label) -> gift = maxOf(gift, p)
                PLAIN_TOTAL.matches(l.label) -> plain = maxOf(plain, p)
                l.money.sign < 0 || DISCOUNT.within(l.label) -> off += p
                DELIVERY.matches(l.label) -> delivery += p
                else -> known = NOT_A_PRICE.within(l.label.replace(CARD_BOUGHT, "")) || BEST_TOTAL.within(l.label) || GOOD_TOTAL.within(l.label)
            }
            if (known) at += l.row
        }
        if (delivery == off) { delivery = 0; off = 0 } // free delivery, printed as a charge and its refund
        // A grand total is what is left after a gift card; the bill itself came to both together. When the
        // printed sums say the gift card is already inside it, it stands as it is.
        var total = maxOf(grand, 0)
        if (grand >= 0 && gift > 0 && !(subtotal > 0 && subtotal + delivery - off == grand) &&
            (grand == 0L || plain == grand + gift || subtotal + delivery - off == grand + gift)) total = grand + gift
        else if (grand >= 0 && gift > grand) gift = 0
        return Summary(total, subtotal, delivery, off, if (grand >= 0) gift else 0, at)
    }

    /** Items without a table around them. Proven, like everything else, by adding up to the total. */
    private fun loose(rows: List<Row>, s: Summary, total: Long): List<BillItem> {
        val names = mutableListOf<String>()
        val prices = mutableListOf<Long>()
        val counts = mutableListOf<Int>()
        val name = mutableListOf<String>()
        var count = 1
        var ended = false
        var beside = false // the last price was on the line of its name
        fun next() { name.clear(); count = 1; ended = false }
        for ((i, row) in rows.withIndex()) {
            if (i in s.rows) { next(); continue }
            val money = row.words.mapNotNull(PdfWords::money)
            val text = mutableListOf<String>()
            for (cell in cells(row)) {
                val words = text(cell.filter { PdfWords.money(it) == null && it.text != "£" && it.text != "₹" })
                // How many, printed over the picture beside the name.
                if (words.matches(Regex("[1-9]\\d?"))) count = words.toInt() else if (words.isNotEmpty()) text += words
            }
            var words = text.joinToString(" ").trim()
            val m = COUNT.find(words)
            if (m != null) {
                count = maxOf(1, m.groupValues[1].ifEmpty { m.groupValues[2] }.toInt())
                words = words.removeRange(m.range).trim()
                if (beside && words.isEmpty() && money.isEmpty()) {
                    // Printed under an item that already has its price.
                    counts[counts.lastIndex] = count; count = 1; beside = false
                    continue
                }
            }
            if (PARCEL.matches(words)) { next(); if (money.isEmpty()) continue }
            val letters = words.count { it.isLetter() } >= 3
            if (money.isEmpty()) {
                if (ITEM_DETAILS.matches(words)) ended = name.isNotEmpty()
                else if (letters && !ended && name.size < 5 && !PAGE_WORDS.matches(words)) name += words
                continue
            }
            val own = letters && !PAGE_WORDS.matches(words) && !ITEM_DETAILS.matches(words)
            val full = if (own) words else name.joinToString(" ")
            if (full.isNotEmpty() && money.last().pence > 0) { beside = own; names += full; prices += money.last().pence; counts += count }
            next()
        }
        if (names.isEmpty()) return emptyList()
        // A price may be for one or for all of them, and delivery or money off may be inside the total or not.
        // Everything as printed is tried first; only then is a count worked out from what is missing.
        for (with in 0 until 8) {
            val d = if (with % 2 == 0) s.delivery else 0
            val o = if (with % 4 < 2) s.off else 0
            val goods = total - d + o
            var line: List<Long> = prices
            if (line.sum() != goods) line = prices.mapIndexed { i, p -> p * counts[i] }
            if (line.sum() != goods) {
                if (with < 4) continue
                // One count was not read: it is the only one that fills the gap exactly.
                val gap = goods - line.sum()
                val only = line.indices.filter { gap > 0 && counts[it] == 1 && gap % line[it] == 0L && gap / line[it] < 50 }.singleOrNull() ?: continue
                counts[only] = (gap / line[only]).toInt() + 1
                line = line.mapIndexed { i, p -> if (i == only) p + gap else p }
            }
            return items(names, counts, line, d, o)
        }
        return items(names, counts, prices, 0, 0)
    }

    private fun items(names: List<String>, counts: List<Int>, full: List<Long>, delivery: Long, off: Long): List<BillItem> {
        val paid = if (off > 0 && off < full.sum()) share(full, full.sum() - off) else full
        val out = names.mapIndexed { i, name ->
            var n = mask(name).replace(Regex("^\\W+|[\\s,;|-]+$"), "").take(60).trim()
            if (n.count { it.isLetter() } < 2) n = "Item ${i + 1}"
            BillItem(n, counts[i], paid[i], full[i] - paid[i])
        }
        return if (delivery > 0) out + BillItem("Delivery", 1, delivery) else out
    }

    // ------------------------------------------------------------------ the total

    private fun total(rows: List<Row>): Long {
        for (label in listOf(BEST_TOTAL, GOOD_TOTAL, PLAIN_TOTAL, ANY_TOTAL)) {
            var best = 0L
            for ((i, row) in rows.withIndex()) {
                val first = row.words.indexOfFirst { PdfWords.money(it) != null }
                val name = (if (first < 0) row.words else row.words.take(first)).joinToString(" ") { it.text }
                val found = label.find(name) ?: continue
                if (NOT_THE_TOTAL.within(name)) continue
                var last = row.words.mapNotNull(PdfWords::money).lastOrNull()
                if (last == null && label !== ANY_TOTAL && i + 1 < rows.size) {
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
            // A page that prints the headings again starts with its own letterhead, not more of the last item.
            if (table && row.page != rows[i - 1].page && rows.any { it.page == row.page && heads(it).isNotEmpty() }) table = false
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
    private fun priced(lines: List<Line>, printed: LongArray, total: Long): List<BillItem> {
        if (lines.isEmpty()) return emptyList()
        val extras = if (printed[0] == printed[1]) LongArray(2) else printed // free delivery, printed as a charge and its refund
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
        return items(lines.map { l -> (listOf(l.name) + if (l.named) l.more else emptyList()).joinToString(" ") }, lines.map { it.quantity }, full, delivery, off)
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
        // A column starts after a gap wider than a space, and a space is wider in larger type.
        val gap = maxOf(11.0, row.words.sumOf { it.end - it.x } / maxOf(1, row.words.sumOf { it.text.length }) * 1.7)
        for (w in row.words) {
            if (out.isEmpty() || w.x - out.last().last().end > gap) out += mutableListOf<Word>()
            out.last() += w
        }
        return out
    }

    private fun text(words: List<Word>) = words.joinToString(" ") { it.text }

    /** Order numbers only Amazon writes this way: its order page may name nothing but the sellers. */
    private val AMAZON_ORDER = Regex("(?i)\\border\\b.{0,20}?(?<![\\w-])(\\d{3}|D\\d\\d)\\s?-\\s?\\d{7}\\s?-\\s?\\d{7}(?![\\w-])")

    private fun shop(rows: List<Row>, inTable: Set<Int>): String {
        if (rows.any { AMAZON_ORDER.containsMatchIn(it.text) }) return "Amazon"
        // "Boots, size 9" inside the table is not the shop.
        val outside = rows.filterIndexed { i, _ -> i !in inTable }.joinToString("\n") { it.text }
        Bills.shop(outside).takeIf { it.isNotEmpty() }?.let { return it }
        val sellers = rows.mapNotNull { SELLER.find(it.text) }.map { company(it.groupValues[1]) }.distinct()
        if (sellers.size == 1) return sellers[0]
        // Several sellers on one bill sell through a shop, and none of them is it.
        if (sellers.isEmpty()) rows.flatMap(::cells).map(::text).firstOrNull { COMPANY.matches(it) && !BILL_TO.matches(it) }?.let { return company(it) }
        val sites = SITE.findAll(outside).map { it.groupValues[1].lowercase() }.filter { !NOT_A_SHOP.matches(it) }.groupingBy { it }.eachCount()
        return sites.maxByOrNull { it.value }?.key?.replaceFirstChar { it.uppercase() } ?: ""
    }

    private fun company(name: String) =
        mask(COMPANY.matchEntire(name)?.groupValues?.get(1) ?: name.split(Regex(" {2,}|[,|(]"))[0]).take(40).trim()
}
