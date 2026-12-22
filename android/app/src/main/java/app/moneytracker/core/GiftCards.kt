package app.moneytracker.core

import java.time.LocalDate

/** A gift card as the laptop keeps it, with the purchases made with it. */
data class GiftCard(
    val id: String, val date: LocalDate, val description: String, val paid: Long, val face: Long,
    val label: String, val assumed: Boolean, val uses: List<GiftUse>,
) {
    val name: String get() = label.ifBlank { description }
    val used: Long get() = uses.sumOf { it.value }
    val left: Long get() = face - used
}

/**
 * Something bought with a card. [cost] is your share of the card's price, null until the laptop has
 * worked it out. [canUnlink]: a payment from a bill or this phone, which goes back to waiting for a card.
 */
data class GiftUse(val paymentId: String, val date: LocalDate, val shop: String, val value: Long, val cost: Long?,
                   val canUnlink: Boolean, val pending: Boolean = false)

/**
 * A change made on the phone, sent to the laptop at the next sync. "category": the payment [card] is now in
 * the category [label], so it is, or no longer is, a gift card. "paid": the bill [payment] was not paid by
 * gift card but from the account [label].
 */
data class GiftAction(val kind: String, val card: String = "", val payment: String = "", val label: String = "")

/**
 * The phone shows the laptop's gift cards from the last sync, with the changes made here since then
 * on top. The laptop applies those changes at the next sync and works out what each purchase cost.
 */
object GiftCards {
    const val ACCOUNT = "Gift card"

    fun view(synced: List<GiftCard>, actions: List<GiftAction>, entries: List<Entry>): List<GiftCard> {
        val byId = entries.associateBy { it.id }
        var cards = synced
        for (a in actions) cards = cards.map { c ->
            when {
                a.kind == "rename" && c.id == a.card -> c.copy(label = a.label)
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
     * Bills paid part by gift card: the other payment's id, and its gift card part. The rules are the laptop's
     * (Store.giftParts): the bill's items, whose sums are [listed], add up to both parts.
     */
    fun parts(entries: List<Entry>, listed: Map<String, Long>, cards: List<GiftCard>): Map<String, GiftPart> {
        val uses = cards.flatMap { it.uses }.associateBy { it.paymentId }
        val mains = entries.filter { it.pence < 0 && it.id in listed && it.account != ACCOUNT && it.category !in Categories.NOT_SPENDING }
        val parts = linkedMapOf<String, GiftPart>()
        for (g in entries.filter { it.account == ACCOUNT && it.id !in listed }.sortedWith(compareBy({ it.date }, { it.id }))) {
            val use = uses[g.id]
            val value = use?.value ?: -g.pence
            if (value <= 0) continue
            val word = shopWord(g.description)
            val fit = mains.filter { it.id !in parts && it.date >= g.date.minusDays(1) && it.date <= g.date.plusDays(4) }.mapNotNull { m ->
                val rest = listed.getValue(m.id) + m.pence
                val off = kotlin.math.abs(rest - value)
                // Some lines misread: then the shop must be the same, and the part have come from a bill.
                if (off >= kotlin.math.abs(rest) || off > 0 && (word !in shopText(m.description) || use?.canUnlink == false)) null
                else Triple(m, off, kotlin.math.abs(java.time.temporal.ChronoUnit.DAYS.between(g.date, m.date)))
            }.sortedWith(compareBy({ it.second }, { it.third }))
            val best = fit.firstOrNull() ?: continue
            // Two fit equally: left as they are rather than guessed.
            if (fit.size > 1 && fit[1].second == best.second && fit[1].third == best.third) continue
            parts[best.first.id] = GiftPart(g.id, value, -g.pence)
        }
        return parts
    }

    /** The payments as the screens list them: both parts of a bill as one, for the whole amount. */
    fun join(entries: List<Entry>, parts: Map<String, GiftPart>): List<Entry> {
        if (parts.isEmpty()) return entries
        val inside = parts.values.map { it.id }.toSet()
        return entries.filter { it.id !in inside }.map { e -> parts[e.id]?.let { e.copy(pence = e.pence - it.cost, gift = it) } ?: e }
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
        val fit = cards.filter { it.uses.isEmpty() && !it.date.isAfter(date) && (it.face == value || it.assumed && it.paid == value) }.sortedBy { it.date }
        fit.firstOrNull { shopWord(shop) in it.label.lowercase() }?.let { return it }
        val plain = fit.filter { !it.assumed && it.label.lowercase().replace(Regex("unknown shop|e-?gift|gift|cards?|vouchers?|[^a-z]"), "").isEmpty() }
        return plain.firstOrNull()?.takeIf { plain.map { c -> c.paid }.distinct().size == 1 }
    }

    /** Payments made by gift card that no card is chosen for yet. */
    fun unlinked(cards: List<GiftCard>, entries: List<Entry>): List<Entry> {
        val linked = cards.flatMap { c -> c.uses.map { it.paymentId } }.toSet()
        return entries.filter { it.account == ACCOUNT && it.pence < 0 && it.id !in linked }
            .sortedByDescending { it.date }
    }

    /** Cards that can pay for [payment]: bought by then with enough left, the oldest first. */
    fun fitting(cards: List<GiftCard>, payment: Entry): List<GiftCard> =
        cards.filter { !it.date.isAfter(payment.date) && it.left >= -payment.pence }.sortedBy { it.date }

    /** The shop's own card if one fits, otherwise the oldest that does. */
    fun suggested(cards: List<GiftCard>, payment: Entry): GiftCard? {
        val fit = fitting(cards, payment)
        val word = payment.description.lowercase().split(Regex("[ '&-]")).first()
        return fit.firstOrNull { word.length > 2 && it.name.lowercase().contains(word) } ?: fit.firstOrNull()
    }

    /** Checks a link before it is queued; returns why not, or null when it can be made. */
    fun linkProblem(cards: List<GiftCard>, payment: Entry, cardId: String): String? {
        val card = cards.firstOrNull { it.id == cardId } ?: return "That card is not known yet. Sync with your laptop."
        if (payment.account != ACCOUNT) return "Only payments made by gift card can be linked to a card."
        if (cards.any { c -> c.uses.any { it.paymentId == payment.id } }) return "That payment is already linked to a card."
        if (payment.date.isBefore(card.date)) return "That payment is before the card was bought."
        if (card.left < -payment.pence) return "Only ${Money.format(card.left)} is left on this card."
        return null
    }

    fun nameProblem(label: String): String? =
        if (label.isBlank() || label.length > 40) "Give it a name of up to 40 characters." else null
}
