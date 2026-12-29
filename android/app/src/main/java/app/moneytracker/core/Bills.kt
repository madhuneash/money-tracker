package app.moneytracker.core

import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** One piece of text read from a photo and where it sits: [y] down the page, [x] across. */
data class TextLine(val y: Int, val x: Int, val text: String)

/** [pence] is what was paid; [saved] is the money off, so the full price is the two together. */
data class BillItem(val name: String, val quantity: Int, val pence: Long, val saved: Long = 0)

/**
 * [gift]: what a gift card paid of the total, when the rest was paid by bank card or cash ([tender]); otherwise 0.
 * [readBy]: the model that read it, when the app's own reader could not. [unsure]: why its answer is not proved, so it waits for you.
 */
data class BillDraft(val shop: String, val date: String, val total: Long, val tender: String, val items: List<BillItem>, val gift: Long = 0,
                     val readBy: String = "", val unsure: String = "") {
    val sum: Long get() = items.sumOf { it.pence }

    /** What the bank shows (or was paid in cash): the total less any part paid by gift card. */
    val due: Long get() = total - gift
}

/**
 * Reads a shop bill from text found on a photo, the same rules as the laptop app (Bill.java). The
 * result is a draft for you to check; the photo itself is never kept.
 */
object Bills {
    private val PRICE = Regex("(?:^|\\s)(-\\s?)?[£E]?\\s?([\\dOo]{1,4}\\s?[.,]\\s?[\\dOo]{2})\\s?(-)?(?:\\s?[A-D*])?$")
    private val TOTAL = Regex("\\b(total|balance d\\w{0,2}|to pay|amount due)\\b", RegexOption.IGNORE_CASE)
    private val NOT_AN_ITEM = Regex("\\b(sold it\\w*|sub\\s?total|total|balance|to pay|change|cash|visa|" +
        "mastercard|card|contactless|vat|savings?|you saved|points|auth|merchant|tender|amount)\\b", RegexOption.IGNORE_CASE)
    private val MANY = Regex("^(\\d{1,2})\\s?[xX@]\\s?[£E]?\\s?[\\d.,]+.*$")
    internal val PHONE_BAR = Regex("(\\bLTE\\b|\\b[KMB]/S\\b|\\bR?[45]G\\b.*\\bR?[45]G\\b|\\bVo\\b.*\\b(R?4G|5G)\\b|^\\d{1,2}:\\d{2}\\b)",
        RegexOption.IGNORE_CASE)
    private val UNIT = Regex("(?:\\s+[xX])?\\s+[£EQ]\\s?([\\dOolI]{1,3}\\s?[.,]\\s?[\\dOo]{2})$")
    private val EACH = Regex("(\\d{1,2})\\s?[xX]\\s+[£EQ]?\\s?[\\dOoQlI]{0,3}\\s?[.,]\\s?[\\dOo]{2}$")
    /** An order page puts how many beside the price, under the name: "Qty: 1  £9.99". */
    private val QTY_ROW = Regex("^[qo0][ti1l][yv]\\s?[:.]?\\s?(\\d{1,2}|[Il|])$", RegexOption.IGNORE_CASE)
    /** Rows of an order page that are not part of a product's name. */
    private val ORDER_WORDS = Regex("(:|\\b(deliver\\w*|arriv\\w*|collect\\w*|di?e?spatch\\w*|return\\w*|orders?|ordered|sold by|details)\\b)", RegexOption.IGNORE_CASE)
    private val SKIP_UNPRICED = Regex(".*(kg|/kg|@|coupon|reward|off|cut|plus).*", RegexOption.IGNORE_CASE)
    /** A product code alone beside the price, with how many; the name is on the row below. */
    private val CODE = Regex("^[A-Za-z]{0,2}\\d{2,}(?:-\\d{2,})+(?:\\s+(\\d{1,2}))?$")
    private val AFTER_CODE = Regex("[A-Za-z]{0,2}\\d{2,}(-\\d{2,})+\\s.*")
    /** What a product is like, under its name: "Colour : Blue". */
    private val TRAIT = Regex("^(style|colou?r|size|sku|product code|item (no|code))\\s*[:.#]", RegexOption.IGNORE_CASE)
    /** Columns "Item  Qty  Price": how many is the last figure before the price. */
    private val ITEM_QTY_PRICE = Regex("\\b(item|description|product)\\b.*\\bqty\\b.*\\b(price|total|amount)\\b", RegexOption.IGNORE_CASE)
    private val LAST_COUNT = Regex("(?<=\\S)\\s+(\\d{1,2})$")
    private val BARE_COUNT = Regex("(\\d)\\s?[xX]$")
    /** A column heading for the money off beside each price ("AMOUNT SAVING"), as on Iceland's bills. */
    private val SAVING_COLUMN = Regex("\\bamount\\b.*\\bsavings?\\b", RegexOption.IGNORE_CASE)
    /** A column heading for how many of each, before the names ("QTY DESCRIPTION"); faint print reads as "QIY". */
    private val QTY_COLUMN = Regex("^\\s*[qo0][ti1l][yv]\\b", RegexOption.IGNORE_CASE)
    private val LEADING_QTY = Regex("^(\\d{1,2}|[Il|])\\s+(?=\\p{L})")
    /** Money off a group of items ("Mix & Match 3 For £10.00"), not the name of one. */
    private val OFFER = Regex("\\b(mix|match|for|off|coupon|discount|reward|promo|deal)\\b", RegexOption.IGNORE_CASE)
    private val DUE = Regex("\\b(balance d\\w{0,2}|to pay|amount due)\\b", RegexOption.IGNORE_CASE)
    private val SHOPS = listOf("Tesco", "Iceland", "Argos", "Currys", "Amazon", "Asda", "Sainsbury's", "Morrisons", "Waitrose",
        "Lidl", "Aldi", "John Lewis", "Marks & Spencer", "M&S", "IKEA", "B&Q", "Boots", "Primark", "Costa", "Deliveroo", "B&M",
        "Co-op", "Ocado")

    private fun amount(s: String) = Money.pence(s.replace(" ", "").replace(',', '.').replace('O', '0').replace('o', '0')
        .replace('l', '1').replace('I', '1'))

    /** A receipt that is already text, such as one copied from a shop's website. */
    fun fromText(text: String): BillDraft {
        val lines = mutableListOf<TextLine>()
        var row = 0
        for (raw in text.replace(' ', ' ').lines()) {
            if (raw.isBlank()) continue
            val clean = raw.replace('\t', ' ').replace(Regex(" {2,}"), " ").trim()
            if (lines.isNotEmpty() && clean.matches(Regex("-?£?\\d{1,4}\\.\\d\\d-?(\\s?[A-D*])?"))) row--
            lines.add(TextLine(row * 30, lines.size, clean))
            row++
        }
        require(lines.size <= 1000) { "That is too long for one receipt." }
        return parse(lines)
    }

    fun parse(lines: List<TextLine>, today: LocalDate = LocalDate.now()): BillDraft {
        val rows = rows(lines)
        val items = mutableListOf<BillItem>()
        var total = 0L
        var pastItems = false
        val unpriced = mutableListOf<String>()
        val unpricedAt = mutableListOf<Int>()
        val unpricedSaved = mutableListOf<Long>() // money off read under each of them
        var savingColumn = false
        var qtyColumn = false
        val countLast = rows.any { ITEM_QTY_PRICE.containsMatchIn(it) }
        var taken = -1 // a row already used as the name of the code above it
        var due = 0L // what was left to pay after money off taken at the end
        // The heading is often faint, or its words sit at different heights, so it cannot be relied on. A row
        // that ends in a price and then 0.00 or money off shows the second column is there all the same.
        if (rows.any(::hasSavingColumn)) savingColumn = true
        for ((index, text) in rows.withIndex()) {
            // A leading 1 read apart ("1 0.50" is 10.50), or read as a small L or capital i ("l.89").
            var row = text.replace(Regex("(?<![\\p{L}\\d])([-£E]?)[lI]\\s?(?=[.,]\\s?\\d\\d(?!\\d))"), "$11")
            // After a product code, "1 9.00" is one at 9.00.
            if (!AFTER_CODE.matches(row)) row = row.replace(Regex("(?<![\\d.,])([-£E]?1) (?=\\d{1,2}[.,]\\d\\d)"), "$1")
            if (index == taken) continue
            if (PHONE_BAR.containsMatchIn(row)) continue
            val price = PRICE.find(row)
            if (price == null) {
                if (items.isEmpty() && SAVING_COLUMN.containsMatchIn(row)) savingColumn = true
                if (items.isEmpty() && QTY_COLUMN.containsMatchIn(row)) qtyColumn = true
                if (!pastItems && items.isNotEmpty() && !NOT_AN_ITEM.containsMatchIn(row) && !SKIP_UNPRICED.matches(row) && !TRAIT.containsMatchIn(row)
                    && row.count { it.isLetter() } >= 4) {
                    unpriced.add(row)
                    unpricedAt.add(items.size)
                    unpricedSaved.add(0L)
                }
                continue
            }
            var pence = amount(price.groupValues[2])
            var name = row.substring(0, price.range.first).trim()
            val lower = name.lowercase(Locale.UK)
            if (TOTAL.containsMatchIn(name) && "sub" !in lower && "saving" !in lower && "discount" !in lower) {
                total = maxOf(total, pence)
                if (DUE.containsMatchIn(name) && pence > 0) due = pence
            }
            var off = price.groupValues[1].isNotEmpty() || price.groupValues[3].isNotEmpty()
            // Under an "AMOUNT SAVING" heading each item has two prices: its price, then the money off it.
            var columnSaved = 0L
            val first = if (savingColumn && !pastItems) PRICE.find(name) else null
            if (first != null && first.groupValues[1].isEmpty() && first.groupValues[3].isEmpty()) {
                val full = amount(first.groupValues[2])
                columnSaved = minOf(pence, full)
                pence = full - columnSaved
                name = name.substring(0, first.range.first).trim()
                off = false
            }
            // Only the saving was read beside a name: it must never pass for the price.
            if (savingColumn && !pastItems && first == null && (off || pence == 0L) && name.count { it.isLetter() } >= 4
                && !NOT_AN_ITEM.containsMatchIn(name) && !OFFER.containsMatchIn(name)) {
                unpriced.add(if (qtyColumn) name.replace(LEADING_QTY, "") else name)
                unpricedAt.add(items.size)
                unpricedSaved.add(pence)
                continue
            }
            if (off && !pastItems && !TOTAL.containsMatchIn(name)) {
                // Money off belongs to the item above it; under a name whose own price was not read, to that item.
                if (unpriced.isNotEmpty() && unpricedAt.last() == items.size) {
                    unpricedSaved[unpricedSaved.lastIndex] += pence
                } else if (items.isNotEmpty()) {
                    val last = items.removeAt(items.lastIndex)
                    val taken = minOf(pence, last.pence)
                    items.add(last.copy(pence = last.pence - taken, saved = last.saved + taken))
                }
                continue
            }
            if (NOT_AN_ITEM.containsMatchIn(name)) {
                if (TOTAL.containsMatchIn(name) && "sub" !in lower) pastItems = true // the rest is how it was paid
                continue
            }
            if (pastItems) continue
            val many = MANY.matchEntire(name)
            if (many != null && items.isNotEmpty()) {
                val last = items.removeAt(items.lastIndex)
                items.add(BillItem(last.name, many.groupValues[1].toInt(), pence, last.saved))
                continue
            }
            var quantity = 1
            fun counted() {
                val last = (if (countLast) LAST_COUNT.find(name) else null) ?: return
                quantity = last.groupValues[1].toInt().coerceAtLeast(1)
                name = name.substring(0, last.range.first)
            }
            counted()
            // The price level with "Style" or "Colour": the name is the first row above that is neither.
            if (TRAIT.containsMatchIn(name)) {
                val up = rows.take(index).indexOfLast { !TRAIT.containsMatchIn(it) }
                if (up < 0 || PRICE.containsMatchIn(rows[up]) || !named(rows[up])) continue
                name = rows[up]
                counted()
                val k = unpriced.lastIndexOf(rows[up])
                if (k >= 0) { unpriced.removeAt(k); unpricedAt.removeAt(k); unpricedSaved.removeAt(k) }
            }
            CODE.matchEntire(name)?.let { code ->
                val below = rows.getOrNull(index + 1)?.takeIf { named(it) && !PRICE.containsMatchIn(it) } ?: return@let
                quantity = (code.groupValues[1].toIntOrNull() ?: 1).coerceAtLeast(1)
                taken = index + 1
                name = below
            }
            QTY_ROW.find(name)?.let {
                val above = nameAbove(rows, index)
                if (above.isNotEmpty()) {
                    quantity = (it.groupValues[1].toIntOrNull() ?: 1).coerceAtLeast(1)
                    name = above.joinToString(" ")
                    // Those rows were kept as names still looking for a price: this is it.
                    for (k in unpriced.indices.reversed()) if (unpriced[k] in above) { unpriced.removeAt(k); unpricedAt.removeAt(k); unpricedSaved.removeAt(k) }
                }
            }
            if (qtyColumn) LEADING_QTY.find(name)?.let {
                quantity = (it.groupValues[1].toIntOrNull() ?: 1).coerceAtLeast(1) // a faint 1 reads as I or l
                name = name.substring(it.range.last + 1)
            }
            val each = EACH.find(name)
            val unit = UNIT.find(name)
            val one = unit?.let { amount(it.groupValues[1]) } ?: 0L
            if (each != null) {
                quantity = each.groupValues[1].toInt()
                name = name.substring(0, each.range.first)
            } else if (one > 0) name = name.substring(0, unit!!.range.first)
            if (one > 0 && pence % one == 0L && pence / one in 1..99) quantity = (pence / one).toInt()
            BARE_COUNT.find(name.trim())?.let {
                quantity = it.groupValues[1].toInt()
                name = name.trim().substring(0, it.range.first)
            }
            // A 1 before a unit is often read as a capital i or small L ("Carrots Ikg"), and "Milk" as "Mi 1k".
            name = name.replace(Regex("(?<=\\s)[Il](?=(kg|g|ml|l|ltr|k)\\b)"), "1").replace(Regex("\\b([Mm])i\\s?[1lI]k\\b"), "\$1ilk")
            // Product codes mean nothing to a person.
            name = name.replace(Regex("\\s+\\d{4,}\\b"), "").replace(Regex("\\s+[xX]$"), "").replace(Regex("\\s+00\\d*$"), "").trim()
            if (name.count { it.isLetter() } >= 2) items.add(BillItem(mask(name.take(60)), quantity, pence, columnSaved))
        }
        // Money off taken at the end ("Mix & Match", then "Balance due"): what was paid is the balance.
        if (due in 1 until total) total = due
        // One item without a price can only be what is left of the total.
        val left = total - items.sumOf { it.pence }
        if (unpriced.size == 1 && left in 1 until 10_000) {
            var name = unpriced[0].replace(Regex("\\s+\\d{1,2}\\.?$"), "").replace(Regex("\\s+\\d{6,8}\\b"), "").trim()
            var count = 1
            Regex("(\\d)\\s?[xX]\\b.*$").find(name)?.let { count = it.groupValues[1].toInt(); name = name.substring(0, it.range.first).trim() }
            items.add(unpricedAt[0], BillItem(mask(name.take(60)), count, left, unpricedSaved[0]))
        }
        var tender = ""
        var after = false
        val byGift = mutableListOf<Long>()
        val others = mutableListOf<Long>()
        var cash = false
        for (r in rows) {
            val low = r.lowercase(Locale.UK)
            if (TOTAL.containsMatchIn(low) && "sub" !in low) after = true
            if (!after) continue
            val gifted = low.matches(Regex(".*(gift ?card|voucher).*"))
            val price = PRICE.find(r)
            if (price != null && price.groupValues[1].isEmpty() && price.groupValues[3].isEmpty()
                && !low.matches(Regex(".*(remaining|saving|change|sub ?total).*")) && !(gifted && "balance" in low)) {
                (if (gifted) byGift else others).add(amount(price.groupValues[2]))
                if (!gifted && low.contains(Regex("\\bcash\\b"))) cash = true
            }
            if (gifted) tender = "gift"
            else if (tender.isEmpty() && low.matches(Regex(".*(visa|mastercard|debit|contactless).*"))) tender = "card"
        }
        // An order page names the card above the total: "Visa Card ending 1234".
        if (tender.isEmpty() && rows.any { it.contains(Regex("\\b(visa|mastercard|amex|card)\\b.*\\bending\\b", RegexOption.IGNORE_CASE)) &&
                !it.contains(Regex("gift|voucher", RegexOption.IGNORE_CASE)) }) tender = "card"
        // Part gift card, part bank card or cash: only when the two amounts printed make up the total.
        val gift = listOf(byGift.sum(), byGift.firstOrNull() ?: 0L).firstOrNull { it in 1 until total && (total - it) in others } ?: 0L
        if (gift > 0) tender = if (cash) "cash" else "card"
        return BillDraft(ShopName.of(rows).ifEmpty { shopByPage(rows.joinToString("\n")) }, BillDate.find(rows, today), total, tender, items.take(100), gift)
    }

    /** A price, then a second one that is 0.00 or money off: "LARGE EGGS £2.50 £0.00". */
    private fun hasSavingColumn(row: String): Boolean {
        val second = PRICE.find(row) ?: return false
        val first = PRICE.find(row.substring(0, second.range.first)) ?: return false
        val off = second.groupValues[1].isNotEmpty() || second.groupValues[3].isNotEmpty()
        return first.groupValues[1].isEmpty() && first.groupValues[3].isEmpty() && (off || amount(second.groupValues[2]) == 0L) &&
            row.substring(0, first.range.first).count { it.isLetter() } >= 3 && !NOT_AN_ITEM.containsMatchIn(row)
    }

    /** I, l and 1 look alike in print, so "lceland" is Iceland. */
    private fun alike(s: String) = s.replace('i', 'l').replace('1', 'l')

    /** The product's name on an order page: up to three rows above its "Qty" row, past any product code. */
    private fun nameAbove(rows: List<String>, at: Int): List<String> {
        val name = mutableListOf<String>()
        for (j in at - 1 downTo 0) {
            val row = rows[j].trim()
            if (row.all { it.isDigit() || it == ' ' }) continue
            if (name.size == 3 || row.count { it.isLetter() } < 2 || PRICE.containsMatchIn(row) || NOT_AN_ITEM.containsMatchIn(row)
                || ORDER_WORDS.containsMatchIn(row) || PHONE_BAR.containsMatchIn(row)) break
            name.add(0, row)
        }
        return name
    }

    /** Argos's app never names itself on an order, but only it has both a Trolley and a Wishlist along the bottom. */
    private fun shopByPage(text: String): String =
        if (listOf("trolley", "wishlist").all { Regex("\\b$it\\b", RegexOption.IGNORE_CASE).containsMatchIn(text) }) "Argos" else ""

    /** Whether a row may be a product's name. */
    private fun named(row: String) = row.count { it.isLetter() } >= 3 && !NOT_AN_ITEM.containsMatchIn(row)

    /** Of the shops this app knows, the one named nearest the top. */
    fun known(text: String): String {
        val lower = alike(text.lowercase(Locale.UK))
        return SHOPS.mapNotNull { s ->
            Regex("(?<![\\p{L}])" + Regex.escape(alike(s.lowercase(Locale.UK).replace("'s", ""))) + "(?![\\p{L}])").find(lower)?.let { it.range.first to s }
        }.minByOrNull { it.first }?.second ?: ""
    }

    /** A line that is only a price, as in the price column: "4.49 B", "-0.65", "I .99 A". */
    private val PRICE_ONLY = Regex("^-?\\s?[£E]?\\s?[\\dOolI]{0,4}\\s?[.,]\\s?[\\dOo]{2}\\s?-?\\s?[A-D*]?$")
    /** Words of a line that takes money off the item above. */
    private val DISCOUNT_WORDS = Regex("(\\boff\\b|coupon|price ?cut|saving|discount|reward|\\bplus\\b|promo|multi ?buy|deal|clubcard|nectar)",
        RegexOption.IGNORE_CASE)

    /**
     * Lines a photo's price column up with the words beside it, as the laptop does (Bill.level). A tilted
     * or curled bill puts each price a little above or below its name, sometimes nearly half a row, and
     * by different amounts down the page as the paper waves. Going down the prices, each is paired with a
     * nearby line of words (or none) so that as many prices as possible have a partner, money off sits
     * beside words such as "off" or "coupon", and the shift changes little from one price to the next.
     * The meaning settles what geometry alone cannot: a shift of a whole row also lines everything up,
     * but pairs names with discounts.
     */
    fun level(lines: List<TextLine>): List<TextLine> {
        val loose = lines.filter { !PRICE_ONLY.matches(it.text.trim()) }
        if (loose.isEmpty()) return lines
        val middleX = loose.map { it.x }.sorted()[loose.size / 2]
        val all = lines.filter { PRICE_ONLY.matches(it.text.trim()) && it.x > middleX }.sortedBy { it.y }
        if (all.size < 3) return lines
        val words = lines.filter { it !in all }.sortedBy { it.y }
        if (words.size < 3) return lines
        val gaps = words.zipWithNext { a, b -> b.y - a.y }.filter { it > 4 }.sorted()
        if (gaps.isEmpty()) return lines
        val row = gaps[gaps.size / 2].toDouble()
        // A second price column (the money off beside each price) moves with the price to its left.
        val leadOf = all.associateWith { p ->
            all.filter { q -> q.x < p.x - 10 && abs(q.y - p.y) <= row * 0.4 }.minByOrNull { abs(it.y - p.y) }
        }
        val prices = all.filter { leadOf[it] == null }
        if (prices.size < 3) return lines

        // For each price, the lines of words it might sit beside (index into words), or -1 for none.
        val options = prices.map { p -> words.indices.filter { abs(words[it].y - p.y) <= row * 0.75 } + -1 }
        val n = prices.size
        val cost = Array(n) { DoubleArray(options[it].size) }
        val shiftOf = Array(n) { DoubleArray(options[it].size) } // the shift in force after price j
        val wordOf = Array(n) { IntArray(options[it].size) }
        val from = Array(n) { IntArray(options[it].size) }
        for (j in 0 until n) {
            val p = prices[j]
            for ((k, w) in options[j].withIndex()) {
                var reward = 0.0
                var shift = 0.0
                if (w >= 0) {
                    shift = (words[w].y - p.y).toDouble()
                    val price = p.text.trim()
                    val off = price.startsWith("-") || price.endsWith("-")
                    reward = 1.0 + if (off == DISCOUNT_WORDS.containsMatchIn(words[w].text)) 1.0 else 0.0
                }
                var best = Double.MAX_VALUE
                var bestFrom = -1
                var lastWord = w
                var carried = shift
                if (j == 0) best = -reward + if (w >= 0) abs(shift) / (row * 0.5) else 0.0
                else for (b in options[j - 1].indices) {
                    val last = wordOf[j - 1][b]
                    if (w >= 0 && last >= w) continue // pairs keep their order down the page
                    val c = cost[j - 1][b] - reward + if (w >= 0) abs(shift - shiftOf[j - 1][b]) / (row * 0.15) else 0.0
                    if (c < best) {
                        best = c; bestFrom = b
                        lastWord = if (w >= 0) w else last
                        carried = if (w >= 0) shift else shiftOf[j - 1][b]
                    }
                }
                cost[j][k] = best; shiftOf[j][k] = carried; wordOf[j][k] = lastWord; from[j][k] = bestFrom
            }
        }
        var k = cost[n - 1].indices.minBy { cost[n - 1][it] }
        val shifts = DoubleArray(n)
        for (j in n - 1 downTo 0) {
            shifts[j] = shiftOf[j][k]
            if (j > 0) k = from[j][k]
        }
        val shiftFor = prices.indices.associate { prices[it] to shifts[it] }
        return words + all.map { p -> p.copy(y = (p.y + (shiftFor[p] ?: shiftFor[leadOf[p]] ?: 0.0)).roundToInt()) }
    }

    /** Pieces at the same height joined into one row, left to right. */
    private fun rows(lines: List<TextLine>): List<String> {
        val sorted = lines.sortedBy { it.y }
        val gaps = sorted.zipWithNext { a, b -> b.y - a.y }.filter { it > 8 }.sorted()
        val near = if (gaps.isEmpty()) 12 else maxOf(8, gaps[gaps.size / 2] * 2 / 5)
        val out = mutableListOf<String>()
        val row = mutableListOf<TextLine>()
        for (l in sorted) {
            if (row.isNotEmpty() && l.y - row[0].y > near) { out.add(join(row)); row.clear() }
            row.add(l)
        }
        if (row.isNotEmpty()) out.add(join(row))
        return out
    }

    private fun join(row: List<TextLine>) = row.sortedBy { it.x }.joinToString(" ") { it.text.trim() }
}
