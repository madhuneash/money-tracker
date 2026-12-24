package app.moneytracker.core

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale

/** One half of a refund as the other half shows it. */
data class RefundPart(val id: String, val date: LocalDate, val description: String, val pence: Long)

/** On a payment: what was given back of it. On money received: the payment it gave back. [pence] is how much, above zero. */
data class Refund(val pence: Long, val others: List<RefundPart>)

/**
 * Which money received gave back which payment. A payment counts as spending less what was given back of it, in the
 * month it was made, and money given back is not income; what the accounts hold is not touched. A shop's refund is
 * matched by itself, a person's money only by hand. The laptop's copy is Refunds.java; test/fixtures/refunds.txt holds both.
 */
object Refunds {
    /** [auto]: may be matched by itself, as money moved between accounts or into savings may not. */
    data class Pay(val id: String, val date: LocalDate, val pence: Long, val account: String, val description: String, val auto: Boolean)
    data class Link(val payment: String, val pence: Long)

    private const val DAYS = 120L
    private const val CHOOSE_DAYS = 365L

    private val PERSON = Regex("p2p payment|faster payment|standing order|bank transfer|\\bbacs\\b", RegexOption.IGNORE_CASE)
    private val NOT_REFUND = Regex("thank you|payment received|cashback|\\breward|\\binterest\\b|direct debit payment", RegexOption.IGNORE_CASE)
    /** How a card payment ends, or a web address or reference in it: a transfer from a person has none of these. */
    private val SHOP = Regex("(?i)\\w\\.(com|co\\.uk|org|net|io|eu|de|fr|in)\\b|www\\.|\\w\\*|" +
        "(?-i:\\b(GBR|ENG|USA|IRL|DEU|FRA|NLD|BEL|ESP|ITA|LUX|CHE|AUT|PRT|SWE|DNK|NOR|POL|IND)$)")

    /** A shop's payment, as far as the wording shows: anything bought on a credit card, or a card payment. */
    fun isShop(account: String, description: String) = !PERSON.containsMatchIn(description) && !NOT_REFUND.containsMatchIn(description) &&
        (Ledger.isCreditCard(account) || SHOP.containsMatchIn(description.trim()))

    /** A shop's name without the numbers and references that change from one payment to the next. */
    fun key(description: String): String {
        val text = description.uppercase(Locale.UK).replace(Regex("\\[[^\\]]*\\]"), " ")
        if ("AMAZON" in text || "AMZN" in text) return "AMAZON"
        return text.split(Regex("[^\\p{L}\\p{N}]+")).filter { w -> w.isNotEmpty() && w.none(Char::isDigit) }.joinToString(" ")
    }

    /**
     * Money received to the payment it gave back, and how much of it. [said]: by hand, refund to payment, or to ""
     * where it is not a refund. A choice about a payment no longer here is left out.
     */
    fun links(all: List<Pay>, said: Map<String, String>): Map<String, Link> {
        val byId = all.associateBy { it.id }
        val left = HashMap<String, Long>()
        val out = LinkedHashMap<String, Link>()
        val received = all.filter { it.pence > 0 }.sortedWith(compareBy({ it.date }, { it.id }))
        val settled = HashSet<String>()
        fun take(r: Pay, p: Pay, pence: Long) {
            out[r.id] = Link(p.id, pence)
            left[p.id] = (left[p.id] ?: -p.pence) - pence
        }
        for (r in received) {
            val to = said[r.id] ?: continue
            if (to.isEmpty()) { settled += r.id; continue }
            val p = byId[to]?.takeIf { it.pence < 0 } ?: continue
            settled += r.id
            val pence = minOf(r.pence, left[to] ?: -p.pence)
            if (pence > 0) take(r, p, pence)
        }
        val bought = all.filter { it.auto && it.pence < 0 && isShop(it.account, it.description) }.groupBy { it.account + "|" + key(it.description) }
            .mapValues { (_, l) -> l.sortedWith(compareByDescending<Pay> { it.date }.thenBy { it.id }) }
        // Everything given back in full is matched before any part of a payment is.
        for (whole in listOf(true, false)) for (r in received) {
            if (!r.auto || r.id in settled || r.id in out || !isShop(r.account, r.description) || key(r.description).length < 3) continue
            val p = bought[r.account + "|" + key(r.description)].orEmpty().firstOrNull { p ->
                val rest = left[p.id] ?: -p.pence
                !p.date.isAfter(r.date) && !p.date.isBefore(r.date.minusDays(DAYS)) && if (whole) rest == r.pence && rest == -p.pence else rest >= r.pence
            } ?: continue
            take(r, p, r.pence)
        }
        return out
    }

    /** What could be the other half of [one], to choose from: the same shop first, then the closest amount and day. */
    fun options(one: Pay, all: List<Pay>, links: Map<String, Link>): List<Pay> {
        val back = links.values.groupBy { it.payment }.mapValues { (_, l) -> l.sumOf { it.pence } }
        val shop = key(one.description)
        return all.filter { p ->
            if (p.pence > 0 == one.pence > 0 || p.pence == 0L) return@filter false
            val paid = if (one.pence < 0) one else p
            val money = if (one.pence < 0) p else one
            money.id !in links && (back[paid.id] ?: 0) < -paid.pence && !paid.date.isAfter(money.date) && !money.date.isAfter(paid.date.plusDays(CHOOSE_DAYS))
        }.sortedWith(compareBy({ key(it.description) != shop }, { kotlin.math.abs(it.pence + one.pence) },
            { kotlin.math.abs(ChronoUnit.DAYS.between(it.date, one.date)) }, { it.id }))
    }

    /** Spending and income only. [friends]: money already matched to a gift card passed on. */
    fun payable(entries: List<Entry>, friends: Set<String> = emptySet()): List<Pay> =
        entries.filter { (Ledger.isSpending(it) || it.category == Categories.INCOME) && it.account != "WOW points" }
            .map { Pay(it.id, it.date, it.pence, it.account, it.description, it.id !in friends) }

    /** The payments with both halves of every refund marked. */
    fun mark(entries: List<Entry>, said: Map<String, String>, friends: Set<String> = emptySet()): List<Entry> {
        val links = links(payable(entries, friends), said)
        if (links.isEmpty()) return entries
        val byId = entries.associateBy { it.id }
        fun part(id: String, pence: Long) = byId.getValue(id).let { RefundPart(id, it.date, it.description, pence) }
        val back = links.entries.groupBy({ it.value.payment }, { part(it.key, it.value.pence) })
        return entries.map { e ->
            links[e.id]?.let { e.copy(refund = Refund(it.pence, listOf(part(it.payment, it.pence)))) }
                ?: back[e.id]?.let { l -> e.copy(refund = Refund(l.sumOf { it.pence }, l)) } ?: e
        }
    }
}
