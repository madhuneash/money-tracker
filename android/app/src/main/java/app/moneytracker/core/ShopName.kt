package app.moneytracker.core

/** Finds the shop's own name on a bill, whether or not it is one this app knows (ShopName.java on the laptop). */
object ShopName {
    private val I = RegexOption.IGNORE_CASE
    private val THANKS = Regex("\\bthank(?:s| you) for (?:(?:shopping|ordering|buying|your \\w+) (?:at|with|from|to)|visiting) (.{2,60}?)\\s*(?:[!,|]|\\.(?!\\w)|$)", I)
    /** Said of another company, which is not the shop: "brought to you by", "a concession in". */
    private val ABOUT_ANOTHER = Regex("\\b(brought to|exclusively by|operated by|on behalf of|in partnership|part of the|concession|franchise|powered by)\\b", I)
    /** What follows the name at the top of a bill: a phone number, a date, a till's details. */
    private val DETAIL = Regex("\\b(tel|telephone|phone|vat|date|till|cashier|operator|store (no|number)|receipt (no|number))\\b" +
        "|\\b\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4}\\b|\\b\\d{1,2} (jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)\\w* \\d{2,4}\\b" +
        "|\\b[a-z]{1,2}\\d[a-z\\d]? ?\\d[a-z]{2}\\b|\\b0\\d{2,4} ?\\d{3,4} ?\\d{3,4}\\b", I)
    private val NOT_A_NAME = Regex("\\b(receipt|e-?receipt|invoice|orders?|bill|statement|copy|welcome|hello|hi|dear|your|you|we|our|us" +
        "|thanks?|summary|details|payment|paid|purchased?|basket|trolley|checkout|deliver\\w*|confirmation|page|menu|search|account|total|items?|qty|price" +
        "|every little helps|live well for less|card|visa|mastercard|sold|collect\\w*)\\b|[:@/£$|]", I)
    private val PRICED = Regex("\\d[.,]\\s?\\d{2}\\b")
    private val LETTER = Regex("\\b(invoice|bill(ing|ed)? (to|address)|dear)\\b", I)
    private val SITE = Regex("(?<![@\\w.-])(?:https?://)?(?:www\\.)?([a-z0-9-]{2,40})\\.(?:com|co\\.uk|co\\.in|bank\\.in|bank|in|uk|net|org)\\b", I)
    private val NOT_A_SHOP = Regex("fscs|fca|visa|mastercard|financial-ombudsman|gov|rbi|google|apple")

    /** The shop a till receipt or e-mailed receipt is from, or "". */
    fun of(rows: List<String>): String {
        thanked(rows).takeIf { it.isNotEmpty() }?.let { return it }
        val own = own(rows)
        val top = own.filter { !Bills.PHONE_BAR.containsMatchIn(it) }.take(3).filter { !PRICED.containsMatchIn(it) }
        Bills.known(top.joinToString("\n")).takeIf { it.isNotEmpty() }?.let { return it }
        val site = site(own)
        Bills.known(site).takeIf { it.isNotEmpty() }?.let { return it }
        return heading(rows).ifEmpty { Bills.known(own.joinToString("\n")) }.ifEmpty { titled(site) }
    }

    fun titled(site: String) = site.replaceFirstChar { it.uppercase() }

    /** The web address named most often, without its ending; "" when there is none. */
    fun site(rows: List<String>): String = SITE.findAll(rows.joinToString("\n")).map { it.groupValues[1].lowercase() }
        .filter { !NOT_A_SHOP.matches(it) }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: ""

    /** "Thank you for shopping at ...". */
    fun thanked(rows: List<String>): String {
        for (row in rows) {
            val name = (THANKS.find(row) ?: continue).groupValues[1].replace(Regex("\\s+(today|online|again|and we|we|on|in store)\\b.*$", I), "").trim()
            if (Regex("(us|our|your|this|the (app|store|shop))\\b.*", I).matches(name) || name.count { it.isLetter() } < 2) continue
            // "at www.exampleshop.co.uk"
            return Bills.known(name).ifEmpty { SITE.find(name)?.takeIf { it.range.first == 0 }?.let { titled(it.groupValues[1].lowercase()) } ?: tidy(name) }
        }
        return ""
    }

    /** The rows that are not about another company; such a sentence may run on for some rows. */
    fun own(rows: List<String>): List<String> {
        val out = mutableListOf<String>()
        var until = -1
        for ((i, row) in rows.withIndex()) {
            if (ABOUT_ANOTHER.containsMatchIn(row)) {
                until = i + 5
                // Its first words may be on the row above: "Shop A is" / "brought to you by B".
                if (out.isNotEmpty() && i > 3) out.removeAt(out.lastIndex)
            }
            if (i > until) out.add(row)
        }
        return out
    }

    /** A letter or invoice begins with whose it is, not always the shop. */
    fun letter(rows: List<String>) = rows.any { LETTER.containsMatchIn(it) }

    /** The first words on the paper, when the shop's phone number, address or the date come soon after. */
    fun heading(rows: List<String>): String {
        fun letters(s: String) = s.count { it.isLetter() }
        fun digits(s: String) = s.count { it.isDigit() }
        val top = rows.filter { !Bills.PHONE_BAR.containsMatchIn(it) && letters(it) + digits(it) >= 2 }.take(8)
        var at = 0
        while (at < top.size && at < 2 && letters(top[at]) < 3 && digits(top[at]) == 0) at++
        if (at >= top.size) return ""
        var name = top[at].trim()
        // A name on two rows: "Salt &" / "Pepper Stores".
        if (Regex(".*(&|\\band)$", I).matches(name) && at + 1 < top.size) name += " " + top[++at].trim()
        if (letters(name) < 3 || digits(name) > 2 || name.length > 40 || name.split(Regex("\\s+")).size > 6 ||
            NOT_A_NAME.containsMatchIn(name) || DETAIL.containsMatchIn(name)) return ""
        for (i in at + 1..minOf(top.lastIndex, at + 5)) {
            if (DETAIL.containsMatchIn(top[i])) return tidy(name)
            if (PRICED.containsMatchIn(top[i])) return ""
        }
        return ""
    }

    // In a logo's letters a last "s" looks like a capital: "StoreS".
    private fun tidy(name: String) = mask(name.replace(Regex("^[^\\p{L}\\p{N}]+|[^\\p{L}\\p{N})!]+$"), "")).replace(Regex("(?<=\\p{Ll}{2})S\\b"), "s").trim().take(40).trim()
}
