package app.moneytracker

import app.moneytracker.core.Money
import org.junit.Assert.assertEquals
import org.junit.Test

/** Chart shares: a small spend is never shown as 0%. */
class PercentTest {
    @Test fun shares() {
        assertEquals("0%", Money.percent(0.0))
        assertEquals("<1%", Money.percent(0.0012))
        assertEquals("<1%", Money.percent(0.0049))
        assertEquals("1%", Money.percent(0.006))
        assertEquals("13%", Money.percent(0.1271))
        assertEquals("100%", Money.percent(1.0))
    }
}
