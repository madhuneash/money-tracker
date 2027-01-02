package app.moneytracker.core

import java.time.LocalDate

/** What a gift card is for. [words]: its name, longest first. */
enum class CardKind(val key: String, vararg val words: String) {
    GROCERIES("groceries", "Groceries", "Food"), SHOPPING("shopping", "Shopping & electronics", "Shopping", "Shops");

    companion object {
        private val GROCERS = Regex("tesco|lidl|waitrose|iceland|sainsbury|asda|aldi|morrisons|co-?op\\b|m&s food|ocado|farmfoods|costco|\\bspar\\b|budgens|booths|grocer|supermarket")
        private val OTHERS = Regex("amazon|argos|currys|one ?4 ?all|oneforall|love ?2 ?shop|john lewis|ikea|apple|ebay|boots|primark|asos|h&m|b&q|screwfix|halfords|decathlon|tk ?maxx|sports direct|electronic|shopping")

        /** The kind a shop's name says, or null when it says neither. */
        fun of(name: String): CardKind? = name.lowercase().let {
            if (GROCERS.containsMatchIn(it)) GROCERIES else if (OTHERS.containsMatchIn(it)) SHOPPING else null
        }
    }
}

/** A gift card as the laptop keeps it, with the purchases made with it. */
data class GiftCard(
    val id: String, val date: LocalDate, val description: String, val paid: Long, val face: Long,
    val label: String, val assumed: Boolean, val uses: List<GiftUse>,
    /** Chosen by hand; null works it out. */
    val kind: CardKind? = null,
    /** You said it is used up: the last day a bill can still have been paid with it. */
    val closed: LocalDate? = null,
    /** A friend paid you back for it, so nothing on it is yours to spend. */
    val back: GiftReturn? = null,
) {
    /** The laptop's rule (Store.cardGroup): your choice, the shop in its name, where it was used, then where it was bought. */
    val group: CardKind get() = kind ?: CardKind.of(label) ?: uses.firstNotNullOfOrNull { CardKind.of(it.shop) }
        ?: if (GiftCards.PERKS.containsMatchIn(description.lowercase())) CardKind.GROCERIES else CardKind.SHOPPING
    val name: String get() = label.ifBlank { description }
    val used: Long get() = uses.sumOf { it.value }
    /** Not accounted for by its purchases, though nothing is left on a card marked as used up. */
    val rest: Long get() = if (back != null) 0 else face - used
    val left: Long get() = if (closed == null) rest else 0
    /** Out of the way: used up, or passed on to a friend. */
    val done: Boolean get() = closed != null || back != null
    fun leftOn(day: LocalDate): Long = if (closed == null || !day.isAfter(closed)) rest else 0
}

/**
 * Something bought with a card. [cost] is your share of the card's price, null until the laptop has
 * worked it out. [canUnlink]: a payment from a bill or this phone, which goes back to waiting for a card.
 */
data class GiftUse(val paymentId: String, val date: LocalDate, val shop: String, val value: Long, val cost: Long?,
                   val canUnlink: Boolean, val pending: Boolean = false)

/**
 * A change made on the phone, sent to the laptop at the next sync. "value": what [card] is worth, in pence. "kind": what it is for. "category": the payment [card] is now in
 * the category [label], so it is, or no longer is, a gift card. "back": a friend paid you back for [card] with [payment], whose day and amount are [label], or nobody did when empty.
 * "notback": [payment] was not for a gift card. "used": [card] is used up since the day [label], or not after all when empty. "paid": the bill [payment] was not paid by
 * gift card but from the account [label].
 */
data class GiftAction(val kind: String, val card: String = "", val payment: String = "", val label: String = "")

/**
 * The phone shows the laptop's gift cards from the last sync, with the changes made here since then
 * on top. The laptop applies those changes at the next sync and works out what each purchase cost.
 */
object GiftCards {
    const val ACCOUNT = "Gift card"
    val PERKS = Regex("perks ?at ?wor")

    /** What a payment made by gift card, its card not known, was for. */
    fun kindOf(p: Entry): CardKind = if (p.category == "Groceries" || CardKind.of(p.description) == CardKind.GROCERIES) CardKind.GROCERIES else CardKind.SHOPPING

    fun view(synced: List<GiftCard>, actions: List<GiftAction>, entries: List<Entry>): List<GiftCard> {
        val byId = entries.associateBy { it.id }
        val here = here(synced, entries)
        var cards = if (here.isEmpty()) synced else (synced + here).sortedByDescending { it.date }
        for (a in actions) cards = cards.map { c ->
            when {
                a.kind == "rename" && c.id == a.card -> c.copy(label = a.label)
                a.kind == "kind" && c.id == a.card -> c.copy(kind = CardKind.entries.firstOrNull { it.key == a.label })
                a.kind == "used" && c.id == a.card -> c.copy(closed = runCatching { LocalDate.parse(a.label) }.getOrNull())
                a.kind == "back" && c.id == a.card -> c.copy(back = byId[a.payment]?.let { GiftReturn(it.id, it.date, it.description, it.pence) })
                a.kind == "value" && c.id == a.card -> c.copy(face = a.label.toLongOrNull() ?: c.face, assumed = false)
                a.kind == "link" && c.id == a.card -> byId[a.payment]?.let { p ->
                    c.copy(uses = c.uses + GiftUse(p.id, p.date, p.description, -p.pence, null, canUnlink = true, pending = true))
                } ?: c
                a.kind == "unlink" -> c.copy(uses = c.uses.filter { it.paymentId != a.payment })
                else -> c
            }
        }
        // Your last word on each: a payment said not to be a gift card leaves the list at once.
        val said = actions.filter { it.kind == "category" }.associate { it.card to it.label }
        cards = cards.filter { (said[it.id] ?: Categories.GIFT_CARDS) == Categories.GIFT_CARDS }
        return cards
    }

    /**
     * Cards bought by payments here that the laptop has not sent yet. It may know one by another statement's id, so
     * one of the same day and price is taken as the same card. Their worth is guessed as the laptop does, going by
     * what it sent: it only guesses for somebody whose cards it guessed before. Otherwise a card is worth its price.
     */
    private fun here(synced: List<GiftCard>, entries: List<Entry>): List<GiftCard> {
        val ids = synced.map { it.id }.toSet()
        val bought = entries.filter { it.category == Categories.GIFT_CARDS && it.pence < 0 }
        val others = synced.filter { c -> bought.none { it.id == c.id } }.map { it.date to it.paid }.toMutableList()
        val guesses = synced.any { it.assumed && it.face > it.paid }
        return bought.filter { it.id !in ids && !others.remove(it.date to -it.pence) }.map {
            val full = PERKS.containsMatchIn(it.description.lowercase()) // sold at face value
            GiftCard(it.id, it.date, it.description, -it.pence, if (full || !guesses) -it.pence else Math.round(-it.pence / 0.8), "", !full, emptyList())
        }
    }

    /**
     * Bills paid part by gift card: the other payment's id, and its gift card part. The rules are the laptop's
     * (Store.giftParts). [noted]: said when the bill was read, main payment to gift card payment. Otherwise the
     * bill's items, whose sums are [listed], add up to both parts, or it is the shop's only payment of those days.
     */
    fun parts(entries: List<Entry>, listed: Map<String, Long>, cards: List<GiftCard>, noted: Map<String, String> = emptyMap()): Map<String, GiftPart> {
        // One payment may have come off several cards.
        val uses = cards.flatMap { it.uses }.groupBy { it.paymentId }
        fun worth(g: Entry) = uses[g.id]?.sumOf { it.value } ?: -g.pence
        fun cost(g: Entry) = uses[g.id]?.sumOf { it.cost ?: it.value } ?: -g.pence
        val mains = entries.filter { it.pence < 0 && it.id in listed && it.account != ACCOUNT && it.category !in Categories.NOT_SPENDING }
        val parts = linkedMapOf<String, GiftPart>()
        val byId = entries.associateBy { it.id }
        val done = mutableSetOf<String>()
        for ((main, gift) in noted) {
            val g = byId[gift]?.takeIf { it.account == ACCOUNT } ?: continue
            // The other part may be a gift card's as well, said by you.
            if (main != gift && byId[main]?.let { it.pence < 0 } == true && done.add(gift)) parts[main] = GiftPart(gift, worth(g), cost(g))
        }
        val alone = mutableListOf<Entry>()
        for (g in entries.filter { it.account == ACCOUNT && it.id !in listed && it.id !in done && it.id !in parts }.sortedWith(compareBy({ it.date }, { it.id }))) {
            val read = uses[g.id]?.all { it.canUnlink } ?: true
            val value = worth(g)
            if (value <= 0) continue
            val word = shopWord(g.description)
            val fit = mains.filter { it.id !in parts && it.date >= g.date.minusDays(1) && it.date <= g.date.plusDays(4) }.mapNotNull { m ->
                val rest = listed.getValue(m.id) + m.pence
                val off = kotlin.math.abs(rest - value)
                // Some lines misread: then the shop must be the same, and the part have come from a bill.
                if (off >= kotlin.math.abs(rest) || off > 0 && (word !in shopText(m.description) || !read)) null
                else Triple(m, off, kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(g.date, m.date)))
            }.sortedWith(compareBy({ it.second }, { it.third }))
            val best = fit.firstOrNull()
            if (best == null) { if (read) alone += g; continue }
            // Two fit equally: left as they are rather than guessed.
            if (fit.size > 1 && fit[1].second == best.second && fit[1].third == best.third) continue
            parts[best.first.id] = GiftPart(g.id, value, cost(g))
        }
        for (g in alone) {
            val same = entries.filter { it.pence < 0 && it.account != ACCOUNT && it.category !in Categories.NOT_SPENDING &&
                it.date >= g.date.minusDays(1) && it.date <= g.date.plusDays(4) && shopWord(g.description) in shopText(it.description) }
            same.singleOrNull()?.let { if (it.id !in parts) parts[it.id] = GiftPart(g.id, worth(g), cost(g)) }
        }
        return parts
    }

    /**
     * The payments as the screens list them: a bill once, at its full value, both parts of it together. Payments that
     * bought a gift card are listed with the cards instead; what is bought with one is listed when it is used.
     */
    fun join(entries: List<Entry>, parts: Map<String, GiftPart>): List<Entry> {
        val listed = entries.filter { it.pence >= 0 || it.category != Categories.GIFT_CARDS }
        if (parts.isEmpty()) return listed
        val inside = parts.values.map { it.id }.toSet()
        return listed.filter { it.id !in inside }.map { e -> parts[e.id]?.let { e.copy(pence = e.pence - it.value, gift = it) } ?: e }
    }

    /** The word a shop is recognised by in the bank's wording: its first, or the whole of a short name. */
    fun shopWord(shop: String): String = shop.lowercase().let { s -> s.split(Regex("[ '&-]")).first().takeIf { it.length > 2 } ?: s }

    /** Banks print Amazon as "AMZN". */
    fun shopText(description: String): String = description.lowercase().replace("amzn", "amazon")

    /**
     * The unused card of exactly [value] that paid the gift card part of a bill: the shop's own, or one with no
     * shop's name. The oldest where several are alike; null when there is none, or their prices differ.
     */
    fun exact(cards: List<GiftCard>, shop: String, date: LocalDate, value: Long): GiftCard? {
        val fit = cards.filter { it.uses.isEmpty() && !it.date.isAfter(date) && it.leftOn(date) > 0 && (it.face == value || it.assumed && it.paid == value) }.sortedBy { it.date }
        fit.firstOrNull { shopWord(shop) in it.label.lowercase() }?.let { return it }
        val plain = fit.filter { !it.assumed && it.label.lowercase().replace(Regex("unknown shop|e-?gift|gift|cards?|vouchers?|[^a-z]"), "").isEmpty() }
        return plain.firstOrNull()?.takeIf { plain.map { c -> c.paid }.distinct().size == 1 }
    }

    /** All gift cards together: what you [paid] for them, what they are [worth], and what has been [spent] with them. */
    data class Tally(val count: Int, val paid: Long, val worth: Long, val spent: Long, val gone: Long = 0, /** Worth of the cards passed on. */ val back: Long = 0) {
        val left: Long get() = worth - spent - gone - back
        operator fun plus(o: Tally) = Tally(count + o.count, paid + o.paid, worth + o.worth, spent + o.spent, gone + o.gone, back + o.back)
    }

    /**
     * Every payment made by gift card counts, whether or not it is known which card paid it. What went on cards marked
     * as used up is [Tally.gone], less the bills of those days whose card is not known: they must have come off them.
     */
    fun tally(cards: List<GiftCard>, entries: List<Entry>): Tally {
        val unlinked = unlinked(cards, entries)
        val until = cards.mapNotNull { it.closed }.maxOrNull()
        val gone = if (until == null) 0 else maxOf(0, cards.filter { it.closed != null }.sumOf { it.rest } + unlinked.filter { !it.date.isAfter(until) }.sumOf { it.pence })
        return Tally(cards.size, cards.sumOf { it.paid }, cards.sumOf { it.face }, cards.sumOf { it.used } - unlinked.sumOf { it.pence }, gone, cards.filter { it.back != null }.sumOf { it.face })
    }

    /** Cards bought before [day] with something left on them. */
    fun old(cards: List<GiftCard>, day: LocalDate): List<GiftCard> = cards.filter { it.left > 0 && it.date.isBefore(day) }

    /** Payments made by gift card that no card is chosen for yet. */
    fun unlinked(cards: List<GiftCard>, entries: List<Entry>): List<Entry> {
        val linked = cards.flatMap { c -> c.uses.map { it.paymentId } }.toSet()
        return entries.filter { it.account == ACCOUNT && it.pence < 0 && it.id !in linked }
            .sortedByDescending { it.date }
    }

    /** Cards that can pay for [payment]: bought by then with enough left, the oldest first. */
    fun fitting(cards: List<GiftCard>, payment: Entry): List<GiftCard> =
        cards.filter { !it.date.isAfter(payment.date) && it.leftOn(payment.date) >= -payment.pence }.sortedBy { it.date }

    /** The shop's own card if one fits, otherwise the oldest that does. */
    fun suggested(cards: List<GiftCard>, payment: Entry): GiftCard? {
        val fit = fitting(cards, payment)
        val word = payment.description.lowercase().split(Regex("[ '&-]")).first()
        return fit.firstOrNull { word.length > 2 && it.name.lowercase().contains(word) } ?: fit.firstOrNull()
    }

    /** Checks a link before it is queued; returns why not, or null when it can be made. */
    fun linkProblem(cards: List<GiftCard>, payment: Entry, cardId: String): String? {
        val card = cards.firstOrNull { it.id == cardId } ?: return "That card is not known yet."
        if (payment.account != ACCOUNT) return "Only payments made by gift card can be linked to a card."
        if (cards.any { c -> c.uses.any { it.paymentId == payment.id } }) return "That payment is already linked to a card."
        if (payment.date.isBefore(card.date)) return "That payment is before the card was bought."
        if (card.leftOn(payment.date) < -payment.pence) return if (card.rest >= -payment.pence) "This card was marked as used up by then. Put it back first."
            else "Only ${Money.format(card.leftOn(payment.date))} is left on this card."
        return null
    }

    /** Checks what a card is worth; it cannot be less than was already bought with it. */
    fun valueProblem(card: GiftCard?, face: Long): String? = when {
        face !in 1..9_999_999 -> "Enter what the card is worth."
        card != null && face < card.used -> "${Money.format(card.used)} has already been spent with this card."
        else -> null
    }

    fun nameProblem(label: String): String? =
        if (label.isBlank() || label.length > 40) "Give it a name of up to 40 characters." else null
}
