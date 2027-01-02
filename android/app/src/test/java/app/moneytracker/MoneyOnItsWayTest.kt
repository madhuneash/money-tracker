package app.moneytracker.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoneyOnItsWayTest {
    @Test fun endsOnTheExactFigure() {
        for (pence in longArrayOf(0, 1, 16_777_217, 25_000_001, 123_456_789, -999_999_999_900, 999_999_999_900))
            assertEquals(pence, moneyBetween(0, pence, 1f))
    }

    @Test fun staysBetweenTheTwo() {
        for (part in listOf(0f, 0.1f, 0.5f, 0.999f)) assertTrue(moneyBetween(500, 123_456_789, part) in 500..123_456_789)
        assertEquals(500L, moneyBetween(500, 123_456_789, 0f))
    }
}
