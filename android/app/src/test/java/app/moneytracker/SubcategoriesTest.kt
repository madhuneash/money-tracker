package app.moneytracker

import app.moneytracker.core.Budget
import app.moneytracker.core.Categories
import app.moneytracker.core.Country
import app.moneytracker.core.Entry
import app.moneytracker.core.Ledger
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth

/** Bills split into electricity, gas, water...: the same rules as the laptop, and totals that roll up. */
class SubcategoriesTest {
    private val parents = Categories.billSubcategories(Country.UK).associateWith { Categories.BILLS } + ("Gym membership" to "Bills")
    private fun e(day: String, pence: Long, category: String, what: String = category) =
        Entry(what + day + pence, LocalDate.parse(day), "Monzo", what, pence, category, "", false, false, false)

    @Test fun billPayeesGoToTheirSubcategory() {
        fun uk(d: String) = Categories.categorise(d, -1000, emptyMap())
        assertEquals("Electricity", uk("OCTOPUS ENERGY"))
        assertEquals("Gas", uk("BRITISH GAS"))
        assertEquals("Water", uk("THAMES WATER"))
        assertEquals("Wifi & broadband", uk("VIRGIN MEDIA"))
        assertEquals("Mobile", uk("EE LIMITED"))
        assertEquals("Council tax", uk("MID SUSSEX COUNCIL TAX"))
        assertEquals("Rent", uk("RENT JUNE FLAT 2"))
        assertEquals("Bills", uk("HALIFAX MORTGAGE"))
        assertEquals("Uncategorised", uk("CURRENT ACCOUNT FEE CREDIT"), ) // "rent" inside a word is not rent
        fun india(d: String) = Categories.categorise(d, -1000, emptyMap(), Country.INDIA)
        assertEquals("Electricity", india("TANGEDCO ELECTRICITY BILL"))
        assertEquals("Mobile", india("AIRTEL PREPAID RECHARGE"))
        assertEquals("Gas", india("INDANE LPG"))
        assertEquals(listOf("Electricity", "Gas", "Water", "Rent", "Wifi & broadband", "Mobile", "Insurance"),
            Categories.billSubcategories(Country.INDIA))
    }

    @Test fun pickerListsSubcategoriesUnderTheirParent() {
        val grouped = Categories.grouped(listOf("Groceries", "Bills", "Water", "Electricity", "Gym membership", "Shopping"), parents)
        assertEquals(listOf("Groceries", "Bills", "Shopping"), grouped.map { it.first })
        assertEquals(listOf("Electricity", "Gym membership", "Water"), grouped.first { it.first == "Bills" }.second)
        // A subcategory whose parent is unknown here stands on its own.
        assertEquals(listOf("Water"), Categories.grouped(listOf("Water"), parents).map { it.first })
    }

    @Test fun totalsRollUpIntoTheParent() {
        val list = listOf(e("2026-12-01", -6000, "Electricity"), e("2026-12-02", -3000, "Water"),
            e("2026-12-03", -1000, "Bills", "Mortgage fee"), e("2026-12-04", -2500, "Groceries"))
        val shares = Ledger.byCategory(list, parents)
        assertEquals(listOf("Bills 10000", "Groceries 2500"), shares.map { "${it.name} ${it.pence}" })
        assertEquals(listOf("Electricity 6000", "Water 3000", "Bills 1000"), shares[0].parts.map { "${it.name} ${it.pence}" })
        assertEquals(0.8, shares[0].share, 1e-9)
        assertEquals(emptyList<Any>(), shares[1].parts)
        assertEquals(3, Ledger.paymentsIn(list, "Bills", parents).size)
        // Without subcategories the list is as before.
        assertEquals(4, Ledger.byCategory(list).size)
        // A budget on Bills counts its subcategories; one on Water counts only water.
        val use = Ledger.budgetUse(list, YearMonth.of(2026, 12), listOf(Budget("Bills", 9000L), Budget("Water", 5000L)), parents)
            .associate { it.category to it.spent }
        assertEquals(10000L, use["Bills"])
        assertEquals(3000L, use["Water"])
    }
}
