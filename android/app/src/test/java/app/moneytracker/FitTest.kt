package app.moneytracker

import app.moneytracker.ui.SMALLEST
import app.moneytracker.ui.chooseFit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Words give way in order: full, full a touch smaller, short, then smaller letters. Never more than half. */
class FitTest {
    private val words = listOf("RECURRING", "REPEAT")
    private fun fit(room: Int) = chooseFit(words.size) { form, scale -> words[form].length * 10 * scale <= room }

    @Test fun fullWordsWhereTheyFit() { assertEquals(0, fit(90).form); assertEquals(1f, fit(90).scale) }
    @Test fun aTouchSmallerBeforeShortening() { assertEquals(0, fit(84).form); assertEquals(0.92f, fit(84).scale) }
    @Test fun thenTheShortWord() { assertEquals(1, fit(60).form); assertEquals(1f, fit(60).scale) }
    @Test fun thenSmallerLetters() { val f = fit(45); assertEquals(1, f.form); assertTrue(f.scale in SMALLEST..0.75f) }
    @Test fun neverSmallerThanTheLimit() { assertEquals(SMALLEST, fit(1).scale) }
}
