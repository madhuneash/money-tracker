package app.moneytracker

import app.moneytracker.core.*
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDate

class TripsTest {
    /** The cases the laptop is held to as well (ContractTest). */
    @Test fun agreesWithTheLaptop() {
        val file = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, "test/fixtures/trips.txt") }.first { it.exists() }
        for (line in file.readLines().filterNot { it.startsWith("#") }) {
            val f = line.split('|')
            when (f[0]) {
                "guess" -> assertEquals(line, f[3], Trips.guess(f[1], f[2]))
                "abroad" -> assertEquals(line, f[3] + " " + f[4], (if (Trips.abroad(f[1], f[2], Country.UK)) "yes " else "no ") +
                    (Trips.foreignIn(f[2], Country.UK)?.let { it.currency + " " + it.amount } ?: "-"))
                else -> assertEquals(line, f[3], Trips.parts(f[1], f[2].toLong()).entries.joinToString(" ") { "${it.key}=${it.value}" })
            }
        }
    }

    private val june = LocalDate.of(2026, 6, 1)
    private fun e(id: String, day: Long, what: String, pence: Long, category: String = "Uncategorised", account: String = "Monzo") =
        Entry(id, june.plusDays(day), account, what, pence, category)

    @Test fun onlyPaymentsAbroadAreAddedByThemselves() {
        val trip = Trip("t", "Tyrol", june, june.plusDays(4), 60000, "hotel:25000")
        val entries = listOf(e("cafe", 0, "MADEUP CAFE WIEN AUT", -2000), e("refund", 1, "MADEUP CAFE WIEN AUT", 500), e("home", 2, "MADEUP GROCER LEEDS GBR", -1500),
            e("rent", 2, "MADEUP LANDLORD", -90000), e("late", 6, "MADEUP TAXI WIEN AUT", -1200), e("after", 9, "MADEUP CAFE PARIS FRA", -900),
            e("flight", -80, "MADEUP AIRWAYS", -20000), e("moved", 1, "TO SAVINGS AUT", -5000, "Transfer"))
        fun view(said: Map<String, TripChoice> = emptyMap()) = Trips.views(listOf(trip), entries, said, emptyMap(), Country.UK) { it.id == "rent" }.single()
        assertEquals(listOf("cafe", "refund", "late"), view().payments.map { it.entry.id })
        assertEquals("rent is not asked about", listOf("home"), view().maybe.map { it.entry.id })
        assertEquals("a refund comes off", 2700L, view().spent)
        val said = mapOf("flight" to TripChoice("t", ""), "home" to TripChoice("", ""), "cafe" to TripChoice("", ""), "late" to TripChoice("gone", ""), "refund" to TripChoice(Trips.AUTO, "shopping"))
        assertEquals("what you said is kept; a trip since removed leaves it to the app", "[refund, late, flight] []", view(said).let { v -> "${v.payments.map { it.entry.id }} ${v.maybe}" })
        assertEquals(listOf("flights 20000", "transport 1200", "shopping -500"), view(said).kinds.filter { it.payments > 0 }.map { "${it.key} ${it.pence}" })
    }

    @Test fun cashIsNotCountedTwiceUnnoticed() {
        val trip = Trip("t", "Tyrol", june, june.plusDays(4))
        val out = e("a", 0, "CASHPOINT WIEN AUT", -5000, "Cash"); val typed = e("b", 1, "Market", -1000, "Eating out", "Cash")
        fun twice(vararg l: Entry) = Trips.views(listOf(trip), l.toList(), mapOf("b" to TripChoice("t", "food")), emptyMap(), Country.UK).single().cashTwice
        assertEquals("true false false", "${twice(out, typed)} ${twice(out)} ${twice(typed)}")
    }

    @Test fun foreignMoneyAtTheRateYouGot() {
        assertEquals(2000L, Trips.converted("23.40", "1.17"))
        assertEquals(1000L, Trips.converted("1,085.5", "108.55"))
        for ((a, r) in listOf("" to "1", "5" to "", "5" to "0", "0" to "1", "x" to "1")) assertEquals("$a $r", null, Trips.converted(a, r))
    }

    @Test fun monzoKeepsWhatTheShopCharged() {
        val text = """
            Total outgoings
            -£10.00
            Total deposits +£0.00
            Date Description (GBP) Amount (GBP) Balance
            MADEUP CAFE WIEN AUT
            04/03/2026 Amount: EUR -1,011.50. Conversion rate: -10.00 20.00
            1.17.
            Monzo Bank Limited (https://monzo.com) is a company
        """.trimIndent()
        assertEquals("MADEUP CAFE WIEN AUT EUR 1,011.50", Monzo.parse(text).single().let { "${it.description} ${it.foreign}" })
    }
}
