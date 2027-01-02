package app.moneytracker

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.clickable
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import app.moneytracker.ui.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SheetMessageTest {
    @get:Rule val rule = createComposeRule()

    /** Refused inside a form, the reason is shown in the form, once, not on the page behind it. */
    @Test fun aMessageIsShownInTheOpenSheet() {
        rule.setContent { MoneyTheme {
            val bar = remember { SnackbarHostState() }
            Messages.From(bar)
            Box(Modifier.fillMaxSize()) { if (Messages.sheets == 0) Messages.Bar(bar) }
            LaunchedEffect(Unit) { bar.say("That budget is too large.") }
            TypingSheet({}) { Text("The form") }
        } }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("That budget is too large.").fetchSemanticsNodes().isNotEmpty() }
        rule.onNode(hasText("That budget is too large.") and hasAnyAncestor(isDialog())).assertIsDisplayed()
        rule.onAllNodesWithText("That budget is too large.").assertCountEquals(1)
    }

    /** Between the keys of the payment form, a touch stays in the form. */
    @Test fun touchesDoNotReachThePageBehind() {
        var behind = 0
        rule.setContent { MoneyTheme { Box(Modifier.fillMaxSize()) {
            Box(Modifier.fillMaxSize().clickable { behind++ })
            AddScreen(listOf("Groceries"), listOf("Monzo"), onClose = {}) { _, _, _, _, _, _ -> }
        } } }
        val key = rule.onNodeWithText("8").fetchSemanticsNode().boundsInRoot
        val next = rule.onNodeWithText("9").fetchSemanticsNode().boundsInRoot
        for (y in listOf(key.center.y, key.bottom + 2f)) rule.onRoot().performTouchInput { click(Offset((key.right + next.left) / 2, y)) }
        rule.waitForIdle()
        assertEquals(0, behind)
    }
}
