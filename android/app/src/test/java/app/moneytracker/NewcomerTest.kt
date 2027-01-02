package app.moneytracker

import app.moneytracker.core.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File
import java.time.LocalDate

/** What somebody new to the app, with another bank, meets first. */
class NewcomerTest {
    /** The same cases as the laptop (ContractTest). */
    @Test fun builtInCategoriesAgreeWithTheLaptop() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/categories.txt") }.first { it.exists() }
        for (line in file.readLines().filterNot { it.startsWith("#") || it.isBlank() }) {
            val (country, pence, wording, category) = line.split('|')
            assertEquals(line, category, Categories.categorise(wording, pence.toLong(), emptyMap(), if (country == "in") Country.INDIA else Country.UK))
        }
    }

    @Test fun easyPinsAreRefused() {
        for (p in listOf("12345", "111111", "121212", "123456", "654321", "890123", "123123", "135135135")) assertNotNull(p, Pins.problem(p))
        for (p in listOf("135792", "204816", "135792468013")) assertNull(p, Pins.problem(p))
    }

    @Test fun fileNamesKeepTheirMonthAndLoseAccountNumbers() {
        assertEquals("northgate-2026-10.pdf", maskFile("northgate-2026-10.pdf"))
        assertEquals("card [number].pdf", maskFile("card 12345678.pdf"))
        assertEquals("[number]", maskFile("87654321"))
    }

    @Test fun aCardIsWorthItsPriceUntilSaid() {
        val bought = Entry("g", LocalDate.of(2026, 11, 27), "Current account", "AMAZON GIFT CARD", -5000, Categories.GIFT_CARDS)
        val card = GiftCards.view(emptyList(), emptyList(), listOf(bought)).single()
        assertEquals("5000 true", "${card.face} ${card.assumed}")
        val said = GiftCards.view(emptyList(), listOf(GiftAction("value", "g", label = "6000"), GiftAction("rename", "g", label = "Amazon")), listOf(bought)).single()
        assertEquals("without a laptop too", "6000 false Amazon", "${said.face} ${said.assumed} ${said.name}")
        val older = GiftCard("o", bought.date.minusDays(9), "VOUCHERSTORE", 8000, 10000, "", true, emptyList())
        assertEquals("as the laptop guessed before", 6250L, GiftCards.view(listOf(older), emptyList(), listOf(bought)).first { it.id == "g" }.face)
    }

    @Test fun payIsNotAFriendsMoney() {
        val pay = Entry("p", LocalDate.of(2026, 11, 28), "Current account", "SALARY EXAMPLE LTD", 8000, Categories.INCOME)
        assertEquals(emptyList<Received>(), GiftBack.received(listOf(pay), emptyList()))
    }
}
