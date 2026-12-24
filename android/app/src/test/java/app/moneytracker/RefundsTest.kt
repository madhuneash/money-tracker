package app.moneytracker

import app.moneytracker.core.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.YearMonth

class RefundsTest {
    /** The cases the laptop is held to as well (ContractTest). */
    @Test fun agreesWithTheLaptop() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/refunds.txt") }.first { it.exists() }
        for (line in file.readLines().filterNot { it.startsWith("#") }) {
            val f = line.split('|')
            val all = f[1].split(';').map { it.split(',', limit = 5) }
                .map { Refunds.Pay(it[0].removePrefix("!"), LocalDate.parse(it[1]), it[2].toLong(), it[3], it[4], !it[0].startsWith("!")) }
            val links = Refunds.links(all, f[2].split(',').filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') })
            assertEquals(line, f.last(), if (f[0] == "links") links.map { "${it.key}=${it.value.payment}:${it.value.pence}" }.sorted().joinToString(" ")
                else Refunds.options(all.first { it.id == f[3] }, all, links).joinToString(" ") { it.id })
        }
    }

    private fun e(id: String, day: String, what: String, pence: Long, category: String = "Shopping") = Entry(id, LocalDate.parse(day), "Made up credit card", what, pence, category)

    /** As SpendTest.refundsLeftOut has it on the laptop. */
    @Test fun whatCameBackCountsNowhereButInTheAccount() {
        val raw = listOf(e("p", "2026-10-05", "STREAMCO.COM IRL", -9000), e("s", "2026-10-08", "SHOPPO.COM", -5000), e("t", "2026-10-12", "SHOPPO.COM", 1500),
            e("r", "2026-11-10", "STREAMCO.COM IRL", 9000, Categories.INCOME), e("g", "2026-10-09", "SHOPPO.COM", -8000, Categories.GIFT_CARDS), e("h", "2026-10-11", "SHOPPO.COM", 8000))
        val all = Refunds.mark(raw, emptyMap())
        val october = Ledger.within(all, LocalDate.parse("2026-10-01"), LocalDate.parse("2026-10-31"))
        assertEquals("the money back that fits no payment stays in its category", 3500L - 8000, Ledger.totals(october).outcome)
        assertEquals(0L, Ledger.totals(all - october.toSet()).income)
        assertEquals(Ledger.balanceAt(raw, LocalDate.parse("2026-11-30")), Ledger.balanceAt(all, LocalDate.parse("2026-11-30")))
        assertEquals(listOf(RefundPart("r", LocalDate.parse("2026-11-10"), "STREAMCO.COM IRL", 9000)), all.first { it.id == "p" }.refund!!.others)
        val plain = Refunds.mark(raw.filter { it.id != "h" }, emptyMap())
        assertEquals(listOf(BudgetUse("Shopping", 3500, 10000, null)), Ledger.budgetUse(plain, YearMonth.of(2026, 10), listOf(Budget("Shopping", 10000))))
        assertEquals(listOf(0L, 9000L), listOf(all, raw).map { Ledger.calendarDays(it, YearMonth.of(2026, 11)).getValue(10).moneyIn })
        assertEquals("nothing left of it for a friend's gift card", emptyList<Received>(), GiftBack.received(plain, emptyList()))
        val apart = Refunds.mark(plain.map { it.copy(refund = null) }, mapOf("r" to ""))
        assertEquals(9000L, Ledger.totals(apart).income)
    }

    @Test fun aRefundComesOffTheFirstPartOfASplit() {
        assertEquals(mapOf("hotel" to 0L, "flights" to 15000L), Trips.less(mapOf("hotel" to 30000L, "flights" to 20000L), 35000))
        assertEquals(mapOf("other" to 0L), Trips.less(mapOf("other" to -500L), -500))
    }
}
