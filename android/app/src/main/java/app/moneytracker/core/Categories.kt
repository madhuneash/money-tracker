package app.moneytracker.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Keyword rules, the same as the laptop app. Your own rules are checked first. */
object Categories {
    const val TRANSFER = "Transfer"
    const val INCOME = "Income"
    const val OTHER = "Uncategorised"
    const val INDIA = "Sent to India"
    /** Money moved into savings: not spent, but taken off what carries into next month. */
    const val SAVINGS = "Savings"
    const val GIFT_CARDS = "Gift cards"
    const val BILLS = "Bills"

    /** Subcategories of Bills that every database starts with, as on the laptop. More can be added under it. */
    fun billSubcategories(country: Country): List<String> {
        val all = listOf("Electricity", "Gas", "Water", "Rent", "Wifi & broadband", "Mobile", "Council tax", "Insurance", "TV licence")
        return if (country == Country.INDIA) all - listOf("Council tax", "TV licence") else all
    }

    /**
     * Categories in picking order: each top-level one followed by its subcategories. [parents] maps a
     * subcategory to the category it is under.
     */
    fun grouped(categories: List<String>, parents: Map<String, String>): List<Pair<String, List<String>>> {
        val known = categories.toSet()
        val children = categories.filter { parents[it] in known }.groupBy { parents.getValue(it) }
        return categories.filter { parents[it] !in known }.map { it to children[it].orEmpty().sorted() }
    }

    /** Not spending: left out of expense totals and budgets. */
    val NOT_SPENDING = setOf(TRANSFER, INCOME, INDIA, SAVINGS, GIFT_CARDS)

    val ALL = listOf(
        "Groceries", "Eating out", "Shopping", "Electronics & home", "Transport", "Bills",
        "Subscriptions", "Health", "Entertainment", "Travel", "Loans", "Cash", "Fees & interest", INDIA, SAVINGS, GIFT_CARDS,
        INCOME, TRANSFER, OTHER)

    private val BUILT_IN = linkedMapOf<String, Regex>()
    /** Indian payees and statement wording (UPI, NEFT, ATM codes), for the India database. */
    private val IN_INDIA = linkedMapOf<String, Regex>()

    private fun rule(category: String, words: String) {
        BUILT_IN[category] = Regex("\\b($words)", RegexOption.IGNORE_CASE)
    }

    private fun india(category: String, words: String) {
        IN_INDIA[category] = Regex("\\b($words)", RegexOption.IGNORE_CASE)
    }

    /** The categories a country's database starts with: India has no "Sent to India". */
    fun all(country: Country): List<String> = if (country == Country.UK) ALL else ALL - INDIA

    init {
        // Order matters: "amazon prime" and "uber eats" must win over "amazon" and "uber".
        rule(INDIA, "remitly|western union|taptap ?send|money2india|remit2india")
        rule(INCOME, "pwr thank you")
        rule(GIFT_CARDS, "voucherstore|perks ?at ?wor|gift ?cards?\\b|e-?gift|gift voucher")
        rule(SAVINGS, "(to|from|into) (my |the )?([\\p{L}]+ )?savings\\b|savings (pot|a/?c|account|goal|vault|space)") // before transfers: "transfer to savings"
        rule(TRANSFER, "payment received|payment - thank you|credit card payment|hsbc card pymt|pot transfer|transfer (to|from)")
        rule("Fees & interest", "interest\\b|late fee|overdraft|non-sterling|annual fee")
        rule("Subscriptions", "netflix|spotify|disney ?\\+|disney plus|amazon prime|prime video|apple\\.com/bill|youtube|icloud|google one|audible|puregym|the gym")
        rule("Travel", "booking\\.com|airbnb|expedia|hotels?\\.com|hotel\\b|hostel|premier inn|travelodge|hilton|marriott|easyjet|ryanair|british airways|jet2|wizz ?air|airlines?\\b|loveholidays|tui\\b|eurostar|eurotunnel") // before shops and food: "hotel restaurant"
        rule("Eating out", "uber ?\\*? ?eats|deliveroo|just ?eat|mcdonald|kfc\\b|greggs|costa|starbucks|pret\\b|nando|domino|pizza|restaurant|cafe\\b|subway\\b")
        rule("Groceries", "tesco|lidl|waitrose|iceland|sainsbury|asda|aldi|morrisons|co-?op\\b|m&s food|ocado")
        rule("Electronics & home", "argos|currys|ikea|b&q|screwfix|john lewis")
        rule("Shopping", "amazon|amzn|ebay|primark|next\\b|tk ?maxx|temu|shein")
        rule("Transport", "tfl\\b|trainline|uber\\b|bolt\\b|shell\\b|bp\\b|esso|petrol|parking|national rail|ringgo")
        // Bills, split into its subcategories; what fits none of them stays in Bills. The same as the laptop.
        rule("Council tax", "council tax")
        rule("TV licence", "tv licen")
        rule("Electricity", "octopus|edf\\b|e\\.on|ovo\\b|so energy|electric")
        rule("Gas", "british gas|gas\\b")
        rule("Water", "thames water|southern water|anglian water|severn trent|affinity water|water\\b")
        rule("Wifi & broadband", "virgin media|sky\\b|bt\\b|broadband|wi-?fi|fibre|plusnet|talktalk|hyperoptic")
        rule("Mobile", "vodafone|o2\\b|ee\\b|three\\b|giffgaff|lebara|smarty|voxi|lyca")
        rule("Insurance", "insurance|aviva|admiral|direct line")
        rule("Rent", "rent\\b|lettings?\\b")
        rule(BILLS, "mortgage")
        rule("Loans", "student loan|loans?\\b|car finance")
        rule("Health", "boots\\b|superdrug|pharmacy|dentist|optician|specsavers")
        rule("Entertainment", "cinema|odeon|vue\\b|cineworld|steam\\b|playstation|xbox|ticketmaster")
        rule("Cash", "atm\\b|cash withdrawal|cashpoint")

        // The same as the laptop. Order matters here too: interest paid to you is income, charges are fees.
        india(INCOME, "salary|int\\.? ?pd|credit interest|interest credit|interest paid|cashback")
        india(GIFT_CARDS, "gift ?cards?\\b|e-?gift|gift voucher")
        india(SAVINGS, "(to|from|into) (my |the )?([\\p{L}]+ )?savings\\b|savings (pot|a/?c|account|goal|vault|space)")
        india(TRANSFER, "credit card payment|cc payment|card bill pay|self transfer|own account|sweep")
        india("Fees & interest", "charges?\\b|chrg|chgs|annual fee|late fee|penal|interest|gst\\b|sms alert")
        india("Subscriptions", "netflix|hotstar|jiocinema|jio cinema|spotify|prime video|amazon prime|youtube|zee5|sonyliv|google one|icloud")
        india("Eating out", "swiggy(?! ?instamart)|zomato|domino|mcdonald|kfc\\b|starbucks|cafe\\b|restaurant|bakery|pizza|eatfit")
        india("Travel", "makemytrip|goibibo|cleartrip|yatra|oyo\\b|air ?india|indigo|booking\\.com|airbnb|airlines?\\b")
        india("Groceries", "bigbasket|big basket|blinkit|zepto|instamart|dmart|d mart|jiomart|reliance fresh|reliance smart|more retail|spencer|nilgiris|supermarket|kirana")
        india("Electronics & home", "croma|reliance digital|vijay sales|ikea|pepperfry|urban ?company")
        india("Shopping", "amazon|amzn|flipkart|myntra|ajio|meesho|nykaa|tata ?cliq|lifestyle|westside|trends")
        india("Transport", "ola\\b|olacabs|uber|rapido|irctc|redbus|metro|fastag|petrol|fuel|hpcl|bpcl|indian ?oil|iocl|parking")
        india("Electricity", "electricity|eb bill|tneb|tangedco|bescom|msedcl|bses|tata power")
        india("Wifi & broadband", "broadband|fibernet|wi-?fi")
        india("Mobile", "airtel|jio\\b|vodafone|vi prepaid|bsnl|recharge")
        india("Gas", "lpg|indane|bharat gas|hp gas")
        india("Water", "water tax|water bill")
        india("Insurance", "lic\\b|insurance|premium")
        india("Rent", "rent\\b")
        india(BILLS, "property tax|maintenance")
        india("Loans", "emi\\b|loan")
        india("Health", "apollo|pharmeasy|1mg|medplus|netmeds|pharmacy|medical|hospital|clinic|diagnostic|lab\\b")
        india("Entertainment", "bookmyshow|pvr|inox|cinema|steam\\b|playstation")
        india("Cash", "atm\\b|atw-|nwd-|cash wdl|cash withdrawal|cwdr")
    }

    private val GIFT_SHOPS = Regex("voucherstore|perks ?at")

    /** Only a gift card shop's payments are all gift cards. Anyone else's are marked one at a time. */
    fun giftShop(keyword: String) = GIFT_SHOPS.containsMatchIn(keyword)

    /** The category a payment has when it is not a gift card. */
    fun notGift(description: String, pence: Long, userRules: Map<String, String>, country: Country): String =
        categorise(description, pence, userRules.filterValues { it != GIFT_CARDS }, country).let { if (it == GIFT_CARDS) OTHER else it }

    fun categorise(description: String, pence: Long, userRules: Map<String, String>, country: Country = Country.UK): String {
        val d = description.lowercase(Locale.UK)
        // Longest of your keywords wins, so a specific rule beats a general one.
        userRules.keys.filter { d.contains(it) }.maxByOrNull { it.length }?.let { return userRules.getValue(it) }
        for ((category, pattern) in if (country == Country.INDIA) IN_INDIA else BUILT_IN)
            // A loan paid out to you is not a payment taken off it.
            if (pattern.containsMatchIn(d) && !(pence > 0 && category == "Loans")) return category
        return if (pence > 0) INCOME else OTHER
    }

    private val PAYEE = Regex("^[\\p{L}&'.*-]+(?: (?!gbr?\\b)[\\p{L}&'.*-]+)?")
    /** For these shops every branch and wording counts as the same place. */
    private val SHOPS = Regex("\\b(tesco|lidl|waitrose|iceland|sainsbury|asda|aldi|morrisons|argos|perks ?at ?wor|voucherstore)")

    /** The rule saved when "move similar payments" is on: the payee's first words, or the shop's name. */
    fun keyOf(description: String): String {
        val d = description.lowercase(Locale.UK)
        SHOPS.find(d)?.let { return it.groupValues[1] }
        val payee = PAYEE.find(d)?.value ?: return ""
        return if (payee.length >= 3) payee else ""
    }
}

/** A stored transaction, as the matcher needs it. */
class Txn(
    val id: String, val date: String, val account: String, val description: String, val pence: Long,
    var category: String, val manual: Boolean, var pairedWith: String? = null,
)

/** Finds money that left one of your accounts and arrived in another. */
object Transfers {
    private const val DAYS = 4L // covers a long weekend
    private val HINT = Regex("payment - thank you|transfer|monzo|hsbc|\\btfr\\b|card pymt|credit card|faster payment",
        RegexOption.IGNORE_CASE)

    fun match(all: Collection<Txn>) {
        pass(all, false)
        pass(all, true)
        cardRepayments(all)
    }

    /**
     * A payment out that names one of your own credit cards is a repayment, even before that card's
     * statement is imported: what was bought with the card is counted there. It pairs up as usual once it is.
     */
    private fun cardRepayments(all: Collection<Txn>) {
        // Each card and the words a bank statement calls it by. One word, such as a bank's name, says too little.
        val cards = all.map { it.account }.distinct().filter { it.endsWith(" credit card", ignoreCase = true) }
            .associateWith { it.lowercase(Locale.UK).removeSuffix(" credit card").trim() }.filterValues { ' ' in it }
        for (t in all) if (t.pence < 0 && !t.manual && t.pairedWith == null && t.category == Categories.OTHER && !t.description.contains("P2P") &&
            cards.any { (account, name) -> account != t.account && name in t.description.lowercase(Locale.UK) }) t.category = Categories.TRANSFER
    }

    private fun pass(all: Collection<Txn>, oneSideKnown: Boolean) {
        val arrivals = all.filter { it.pence > 0 && it.pairedWith == null && (if (oneSideKnown) changeable(it) else eligible(it, true)) }
            .groupBy { it.pence }
        val departures = all.filter { it.pence < 0 && it.pairedWith == null && (if (oneSideKnown) changeable(it) else eligible(it, false)) }
            .sortedWith(compareBy({ it.date }, { it.id }))
        for (out in departures) {
            var best: Txn? = null
            var bestGap = DAYS + 1
            for (inn in arrivals[-out.pence].orEmpty()) {
                if (inn.pairedWith != null || inn.account == out.account) continue
                val related = if (oneSideKnown) out.category == Categories.TRANSFER || inn.category == Categories.TRANSFER
                else looksLikeTransfer(out.description) || looksLikeTransfer(inn.description)
                if (!related) continue
                val gap = Math.abs(ChronoUnit.DAYS.between(LocalDate.parse(out.date), LocalDate.parse(inn.date)))
                if (gap < bestGap) { best = inn; bestGap = gap }
            }
            val found = best ?: continue
            out.pairedWith = found.id
            found.pairedWith = out.id
            out.category = Categories.TRANSFER
            found.category = Categories.TRANSFER
        }
    }

    private fun eligible(t: Txn, arriving: Boolean) = when {
        t.category == Categories.TRANSFER -> true
        t.manual -> false // a category you chose yourself is never changed
        else -> t.category == Categories.OTHER || (arriving && t.category == Categories.INCOME)
    }

    private fun changeable(t: Txn) = t.category == Categories.TRANSFER ||
        (!t.manual && t.category != Categories.INDIA && t.category != Categories.SAVINGS)

    fun looksLikeTransfer(description: String) =
        !description.contains("P2P") && !description.lowercase(Locale.UK).contains("pwr thank you") && HINT.containsMatchIn(description)
}
