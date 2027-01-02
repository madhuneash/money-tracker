package app.moneytracker.core

import java.time.LocalDate

/** The payment a friend made for a gift card you passed on to them. [pence]: all of it, of which the card's price is a part. */
data class GiftReturn(val paymentId: String, val date: LocalDate, val from: String, val pence: Long)

/** Money received. [free]: what of it is not matched to a card yet. */
data class Received(val id: String, val date: LocalDate, val free: Long)

/**
 * Gift cards passed on to a friend who paid you back. Only suggests: nothing is matched until you say so, and never by
 * a person's name. The laptop has the same rules (GiftBack.java), and both are held to test/fixtures/gift-back.txt.
 */
object GiftBack {
    private const val SUGGEST_DAYS = 90L
    private const val CHOOSE_DAYS = 180L
    /** Several small cards add up to almost any amount, so only dearer ones are suggested together. */
    private const val TOGETHER = 5000L
    private const val MOST_TOGETHER = 5
    /** A friend may send the price with other shared costs, up to this much more, or three times the price. */
    private const val OTHER_COSTS = 15000L
    /** Your pay and the like, which no friend sent. */
    private val PAY = Regex("\\b(salary|payroll|wages?|pension|hmrc|dividend|interest)\\b", RegexOption.IGNORE_CASE)

    data class Card(val id: String, val date: LocalDate, val paid: Long)

    /** Cards that can be matched: nothing bought with them, and not matched already. Used up or not makes no difference. */
    fun open(cards: List<GiftCard>): List<Card> = cards.filter { it.back == null && it.uses.isEmpty() && it.paid > 0 }.map { Card(it.id, it.date, it.paid) }

    /** Money received that could be a friend's, with what is left of each after the cards matched to it. */
    fun received(entries: List<Entry>, cards: List<GiftCard>, not: Set<String> = emptySet()): List<Received> {
        val back = cards.filter { it.back != null }
        val ids = entries.map { it.id }.toSet()
        return entries.filter { it.pence > 0 && it.id !in not && !PAY.containsMatchIn(it.description) && it.category !in NOT_A_FRIEND && !Ledger.isCreditCard(it.account) && it.account != GiftCards.ACCOUNT }.map { e ->
            // The laptop may know the payment by another statement's id.
            val taken = back.filter { c -> c.back!!.let { b -> b.paymentId == e.id || b.paymentId !in ids && b.date == e.date && b.pence == e.pence } }
            Received(e.id, e.date, (if (e.pence > 0) e.counted else e.pence) - taken.sumOf { it.paid })
        }.filter { it.free > 0 }
    }

    private val NOT_A_FRIEND = setOf(Categories.TRANSFER, Categories.SAVINGS, Categories.INDIA, Categories.GIFT_CARDS)

    /**
     * Card to payment, where the amount is exactly the card's price, or that of two to five cards of one price.
     * The newest cards bought by then are taken: friends pay soon after.
     */
    fun likely(cards: List<Card>, received: List<Received>): Map<String, String> {
        val open = cards.filter { it.paid > 0 }.sortedWith(compareByDescending<Card> { it.date }.thenBy { it.id }).toMutableList()
        val found = linkedMapOf<String, String>()
        for (p in received.sortedWith(compareBy({ it.date }, { it.id }))) {
            val fit = open.filter { within(it, p, SUGGEST_DAYS) }
            for (n in 1..MOST_TOGETHER) {
                if (p.free <= 0 || p.free % n != 0L) continue
                val price = p.free / n
                if (n > 1 && price < TOGETHER) break
                val same = fit.filter { it.paid == price }.take(n)
                if (same.size < n) continue
                for (c in same) found[c.id] = p.id
                open.removeAll(same)
                break
            }
        }
        return found
    }

    /** What could have paid for this card: at least its price and not far beyond it, received since. The closest amount first. */
    fun options(card: Card, received: List<Received>): List<Received> =
        received.filter { card.paid > 0 && it.free >= card.paid &&
            it.free <= maxOf(3 * card.paid, card.paid + OTHER_COSTS) && within(card, it, CHOOSE_DAYS) }.sortedWith(compareBy({ it.free }, { it.date }, { it.id }))

    private fun within(c: Card, p: Received, days: Long) = !p.date.isBefore(c.date) && !p.date.isAfter(c.date.plusDays(days))
}
