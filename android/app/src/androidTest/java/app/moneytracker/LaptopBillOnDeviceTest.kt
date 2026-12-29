package app.moneytracker

import app.moneytracker.core.FileKind
import app.moneytracker.ui.laptop.LaptopLink
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The laptop's reading of a bill, as the phone takes it in. Invented bills only. */
@org.junit.runner.RunWith(androidx.test.ext.junit.runners.AndroidJUnit4::class)
class LaptopBillOnDeviceTest {
    private fun bill(more: String = "") = JSONObject("""{"shop":"Hill Shop","date":"2026-11-05","total":3050,"tender":"card","gift":0,
        "items":[{"name":"Copper kettle","quantity":1,"pence":2450,"saved":0},{"name":"Tea towel","quantity":2,"pence":600,"saved":0}]$more}""")

    @Test fun aProvedBill() {
        val b = LaptopLink.draft(bill())
        assertTrue(FileKind.proved(b))
        assertEquals("the laptop's model", b.readBy)
        assertEquals("", b.unsure)
    }

    @Test fun oneToCheckKeepsItsReason() = assertEquals("the date could not be read", LaptopLink.draft(bill(""","unsure":"the date could not be read"""")).unsure)

    @Test fun oddValuesAreHeldBack() {
        val b = LaptopLink.draft(JSONObject("""{"shop":"${"x".repeat(90)}","date":"soon","total":500,"tender":"magic","gift":900,"items":[{"name":"Soap","quantity":0,"pence":-5}]}"""))
        assertEquals("40,,,500,1,0", "${b.shop.length},${b.date},${b.tender},${b.gift},${b.items[0].quantity},${b.items[0].pence}")
    }
}
