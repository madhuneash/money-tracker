package app.moneytracker

import app.moneytracker.core.CardKind
import app.moneytracker.core.Entry
import app.moneytracker.core.GiftAction
import app.moneytracker.core.GiftCard
import app.moneytracker.core.GiftCards
import app.moneytracker.core.GiftUse
import app.moneytracker.ui.Calculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class UiLogicTest {
    @Test fun keypadSums() {
        assertEquals(1250L, Calculator.evaluate("12.5"))
        assertEquals(1500L, Calculator.evaluate("10+5"))
        assertEquals(2050L, Calculator.evaluate("3×5+5.5"))
        assertEquals(500L, Calculator.evaluate("10-2.5×2"))
        assertNull(Calculator.evaluate(""))
        // No double operators, one decimal point, two decimal places.
        assertEquals("10+", Calculator.press("10+", "×"))
        assertEquals("1.5", Calculator.press("1.5", "."))
        assertEquals("1.55", Calculator.press("1.55", "9"))
        assertEquals("", Calculator.press("", "+"))
    }

    @Test fun oldGiftCardsAreMarkedAsUsedUp() {
        val day = { d: String -> LocalDate.parse(d) }
        fun card(id: String, bought: String) = GiftCard(id, day(bought), "VOUCHERSTORE", 8000, 10000, "one4all", false, emptyList())
        fun paid(id: String, on: String, pence: Long) = Entry(id, day(on), GiftCards.ACCOUNT, "Boots", -pence, "Health")
        val cards = listOf(card("new", "2026-11-05"), card("b", "2026-10-05"), card("a", "2026-09-05"))
        val old = GiftCards.old(cards, day("2026-11-01"))
        assertEquals(listOf("b", "a"), old.map { it.id })
        val closed = GiftCards.view(cards, old.map { GiftAction("used", card = it.id, label = "2026-10-31") }, emptyList())
        assertEquals(listOf(10000L, 0L, 0L), closed.map { it.left })
        // A bill from before then came off the old cards; a later one off the new card.
        val bills = listOf(paid("p1", "2026-10-20", 3000), paid("p2", "2026-11-20", 2000))
        val t = GiftCards.tally(closed, bills)
        assertEquals("worth, spent, used up, left", listOf(30000L, 5000L, 17000L, 8000L), listOf(t.worth, t.spent, t.gone, t.left))
        assertEquals("an old bill can still be put on one", listOf("a", "b"), GiftCards.fitting(closed, bills[0]).map { it.id })
        assertEquals(listOf("new"), GiftCards.fitting(closed, bills[1]).map { it.id })
        assertEquals("This card was marked as used up by then. Put it back first.", GiftCards.linkProblem(closed, bills[1], "a"))
        val back = GiftCards.view(closed, listOf(GiftAction("used", card = "a")), emptyList())
        assertEquals("put back", listOf(10000L, 0L, 10000L), back.map { it.left })
    }

    @Test fun giftCardsWithChangesMadeOnThePhone() {
        val day = { d: String -> LocalDate.parse(d) }
        val argos = GiftCard("c1", day("2026-10-01"), "VOUCHERSTORE", 4000, 5000, "Argos card", false,
            listOf(GiftUse("u1", day("2026-10-05"), "Argos", 1000, 800, canUnlink = false)))
        val morrisons = GiftCard("c2", day("2026-11-01"), "VOUCHERSTORE", 800, 1000, "", true, emptyList())
        fun e(id: String, d: String, desc: String, pence: Long, account: String = GiftCards.ACCOUNT) =
            Entry(id, day(d), account, desc, pence, "Groceries")
        val entries = listOf(e("p1", "2026-11-08", "Morrisons", -600), e("p2", "2026-09-20", "Argos", -500),
            e("p3", "2026-11-09", "TESCO", -900, "Monzo"))

        assertEquals("4000 left on the Argos card", 4000L, argos.left)
        assertEquals("no name: the statement wording", "VOUCHERSTORE", morrisons.name)
        val waiting = GiftCards.unlinked(listOf(argos, morrisons), entries)
        assertEquals("only gift card payments wait for a card", listOf("p1", "p2"), waiting.map { it.id })
        val tally = GiftCards.tally(listOf(argos, morrisons), entries)
        assertEquals("every payment counts, its card known or not", GiftCards.Tally(2, 4800, 6000, 1000 + 600 + 500), tally)
        assertEquals(3900L, tally.left)

        // Groceries and shopping apart: the shop named, else where it was used, else where it was bought.
        fun kind(label: String, bought: String, used: String = "") = GiftCard("k", day("2026-10-01"), bought, 800, 1000, label, false,
            if (used.isEmpty()) emptyList() else listOf(GiftUse("u", day("2026-10-02"), used, 100, 80, true))).group.key.take(1)
        assertEquals("gsgssgs", kind("", "PERKSATWORK") + kind("Amazon gift card", "PERKSATWORK") + kind("Tesco gift card", "FRIEND") +
            kind("one4all", "FRIEND") + kind("", "PERKSATWORK", "Argos") + kind("B&M gift card", "PERKSATWORK") + kind("", "VOUCHERSTORE"))
        assertEquals(CardKind.GROCERIES, GiftCards.view(listOf(argos), listOf(GiftAction("kind", card = "c1", label = "groceries")), entries).first().group)

        // The shop's own card is suggested once it has a name; a card bought later cannot pay.
        val renamed = GiftCards.view(listOf(argos, morrisons), listOf(GiftAction("rename", card = "c2", label = "Morrisons card")), entries)
        assertEquals("Morrisons card", renamed[1].name)
        assertEquals("c2", GiftCards.suggested(renamed, entries[0])?.id)
        assertEquals("both cards bought after the payment", emptyList<String>(), GiftCards.fitting(renamed, entries[1]).map { it.id })
        assertNotNull(GiftCards.linkProblem(renamed, entries[1], "c2"))
        assertNotNull("a bank payment is not a gift card payment", GiftCards.linkProblem(renamed, entries[2], "c1"))
        assertNull(GiftCards.linkProblem(renamed, entries[0], "c2"))

        // Linked here: on the card at once, cost worked out by the laptop at the next sync.
        val linked = GiftCards.view(listOf(argos, morrisons), listOf(GiftAction("link", card = "c2", payment = "p1")), entries)
        assertEquals(400L, linked[1].left)
        assertNull(linked[1].uses.single().cost)
        assertEquals(listOf("p2"), GiftCards.unlinked(linked, entries).map { it.id })
        assertNotNull("not linked twice", GiftCards.linkProblem(linked, entries[0], "c1"))
        assertNotNull("more than is left", GiftCards.linkProblem(linked, e("p4", "2026-11-10", "Morrisons", -700), "c2"))

        val unlinked = GiftCards.view(linked, listOf(GiftAction("unlink", payment = "p1")), entries)
        assertEquals(1000L, unlinked[1].left)
        // Said not to be a gift card: off the list at once, and back if you change your mind.
        val no = GiftAction("category", card = "c2", label = "Uncategorised")
        assertEquals(listOf("c1"), GiftCards.view(linked, listOf(no), entries).map { it.id })
        assertEquals(listOf("c1", "c2"), GiftCards.view(linked, listOf(no, no.copy(label = "Gift cards")), entries).map { it.id })
        assertNotNull(GiftCards.nameProblem(""))
        assertNotNull(GiftCards.nameProblem("x".repeat(41)))
        assertNull(GiftCards.nameProblem("Argos card"))
    }
}
