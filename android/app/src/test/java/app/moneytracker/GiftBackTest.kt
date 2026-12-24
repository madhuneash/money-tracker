package app.moneytracker

import app.moneytracker.core.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDate

class GiftBackTest {
    /** The cases the laptop is held to as well (ContractTest). */
    @Test fun agreesWithTheLaptop() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/gift-back.txt") }.first { it.exists() }
        for (line in file.readLines().filterNot { it.startsWith("#") }) {
            val f = line.split('|')
            val cards = f[1].split(',').map { it.split(' ') }.map { GiftBack.Card(it[0], LocalDate.parse(it[1]), it[2].toLong()) }
            val received = f[2].split(',').map { it.split(' ') }.map { Received(it[0], LocalDate.parse(it[1]), it[2].toLong()) }
            assertEquals(line, f[3], if (f[0] == "likely") GiftBack.likely(cards, received).entries.joinToString(" ") { "${it.key}=${it.value}" }
                else GiftBack.options(cards[0], received).joinToString(" ") { it.id })
        }
    }

    private val june = LocalDate.of(2026, 6, 1)
    private fun card(id: String, day: Long) = GiftCard(id, june.plusDays(day), "VOUCHERSTORE", 8000, 10000, "", false, emptyList())
    private fun e(id: String, pence: Long, category: String = "Income", account: String = "Monzo") = Entry(id, june.plusDays(20), account, "MADEUP FRIEND", pence, category)

    @Test fun aCardPaidBackIsNoLongerYours() {
        val entries = listOf(e("friend", 19550), e("own", 8000, "Transfer"), e("refund", 8000, account = "Some credit card"), e("shop", -8000, "Shopping"))
        val cards = GiftCards.view(listOf(card("a", 0), card("b", 3), card("c", 5)), listOf(GiftAction("back", "a", "friend"), GiftAction("used", "b", label = "2026-06-30")), entries)
        assertEquals("paid back, used up, still yours", listOf(0L, 0L, 10000L), cards.map { it.left })
        val t = GiftCards.tally(cards, entries)
        assertEquals(listOf(30000L, 0L, 10000L, 10000L, 10000L), listOf(t.worth, t.spent, t.gone, t.back, t.left))
        assertEquals("only a friend's money, less the card it paid for", listOf(Received("friend", june.plusDays(20), 11550)), GiftBack.received(entries, cards))
        assertEquals("a used up card can still be paid back", listOf("b", "c"), GiftBack.open(cards).map { it.id })
        assertEquals("nothing can be bought with it", emptyList<GiftCard>(), GiftCards.fitting(cards.take(1), e("bill", -100, "Health", GiftCards.ACCOUNT)))
        val undone = GiftCards.view(cards, listOf(GiftAction("back", "a")), entries)
        assertEquals(10000L, undone[0].left)
        // The laptop knows the payment by another statement's id.
        val other = cards.map { c -> c.copy(back = c.back?.copy(paymentId = "laptop's")) }
        assertEquals(11550L, GiftBack.received(entries, other).single().free)
    }
}
