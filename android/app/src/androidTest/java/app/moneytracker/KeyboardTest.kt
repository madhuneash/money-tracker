package app.moneytracker

import android.view.WindowInsets
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.platform.app.InstrumentationRegistry
import app.moneytracker.core.*
import app.moneytracker.ui.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate

/** With the phone's own keyboard: what is typed in stays where it is, and nothing but a text box opens the keyboard. */
class KeyboardTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val tools = InstrumentationRegistry.getInstrumentation()
    private fun shell(c: String) = android.os.ParcelFileDescriptor.AutoCloseInputStream(tools.uiAutomation.executeShellCommand(c)).bufferedReader().readText().trim()
    private var before = ""
    @Before fun realKeyboard() { before = shell("settings get secure show_ime_with_hard_keyboard"); shell("settings put secure show_ime_with_hard_keyboard 1") }
    @After fun asItWas() { shell("settings put secure show_ime_with_hard_keyboard " + if (before == "1") "1" else "0") }

    private fun keyboard() = shell("dumpsys input_method").contains("mInputShown=true")
    private fun settle() { rule.waitForIdle(); Thread.sleep(900); rule.waitForIdle() }
    private fun top(tag: String) = rule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().positionInWindow.y
    private fun click(text: String) { rule.onAllNodesWithText(text, useUnmergedTree = true).onFirst(); rule.onAllNodesWithText(text).onLast().performClick() }
    private val categories = listOf("Groceries", "Eating out", "Transport", "Bills", "Rent", "Shopping", "Clothes", "Health", "Travel", "Gifts", "Fees & interest", "Uncategorised")
    private val entry = Entry("a", LocalDate.of(2026, 12, 1), "Monzo", "MADEUP SHOP", -1200, "Uncategorised")

    @Test fun aNewCategoryIsTypedWithoutTheSheetMoving() {
        var picked = ""
        rule.setContent { MoneyTheme { var e by remember { mutableStateOf(entry) }; var all by remember { mutableStateOf(categories) }
            EntrySheet(e, all, {}, { c, _ -> picked = c; e = e.copy(category = c) }, {}, {}, onNewCategory = { n, _ -> all = all + n; n }) } }
        settle(); assertFalse("opening a payment opens no keyboard", keyboard())
        rule.onNodeWithTag("new category").performScrollTo().performClick(); settle()
        assertTrue("the text box opens it", keyboard())
        val seen = mutableListOf(top("new category"))
        for (c in "holiday") { tools.sendStringSync(c.toString()); repeat(6) { Thread.sleep(16); seen += top("new category") } }
        settle(); click("Add"); settle()
        assertEquals("holiday", picked)
        assertTrue("it stayed put: ${seen.distinct()}", seen.max() - seen.min() <= 2f)
        assertFalse("no keyboard once it is added", keyboard())
    }

    @Test fun closingASheetOpensNoKeyboard() {
        var open by mutableStateOf(false)
        rule.setContent { MoneyTheme { androidx.compose.foundation.layout.Column {
            var q by remember { mutableStateOf("") }
            InputField(q, { q = it }, singleLine = true); androidx.compose.material3.Button({ open = true }) { androidx.compose.material3.Text("Open") }
            if (open) AmountDialog("Monthly budget", 1200, { open = false }) { open = false }
        } } }
        settle(); assertFalse("nothing is typed yet", keyboard())
        click("Open"); settle(); assertFalse("an amount sheet waits for a tap", keyboard())
        rule.onAllNodes(hasSetTextAction()).onLast().performClick(); settle(); assertTrue(keyboard())
        click("Save"); settle()
        assertFalse("saving opens no keyboard", keyboard())
    }

    @Test fun aSearchLeftOpenDoesNotBringTheKeyboardBack() {
        var open by mutableStateOf(false); var dating by mutableStateOf(false)
        rule.setContent { MoneyTheme { androidx.compose.foundation.layout.Column {
            var q by remember { mutableStateOf("") }
            InputField(q, { q = it }, singleLine = true, modifier = Modifier.testTag("under"))
            androidx.compose.material3.Button({ open = true }) { androidx.compose.material3.Text("Open") }
            androidx.compose.material3.Button({ dating = true }) { androidx.compose.material3.Text("Day") }
            if (open) FormSheet({ open = false }, { androidx.compose.material3.Button({ open = false }) { androidx.compose.material3.Text("Yes") } }, title = { androidx.compose.material3.Text("Sure?") })
            if (dating) DateDialog(LocalDate.of(2026, 12, 1), { dating = false }) { dating = false }
        } } }
        settle()
        for ((opens, closes) in listOf("Open" to "Yes", "Day" to "OK")) {
            rule.onNodeWithTag("under").performClick(); settle(); assertTrue("the search box opens it", keyboard())
            click(opens); settle(); assertFalse("$opens hides it", keyboard())
            click(closes); settle(); assertFalse("$closes does not bring it back", keyboard())
        }
    }

    @Test fun aPayeeIsTypedWithoutTheFormMoving() {
        rule.setContent { MoneyTheme { AddScreen(categories, listOf("Monzo"), onClose = {}, payees = listOf("Corner shop", "Bakery")) { _, _, _, _, _, _ -> } } }
        settle(); assertFalse("adding a payment opens no keyboard", keyboard())
        val box = { rule.onAllNodes(hasSetTextAction()).onFirst() }
        val y = { box().fetchSemanticsNode().positionInWindow.y }
        box().performScrollTo().performClick(); settle(); assertTrue(keyboard())
        rule.onAllNodesWithText("Reset").assertCountEquals(0) // the number keys make room for the keyboard
        val seen = mutableListOf(y())
        for (c in "zebra") { tools.sendStringSync(c.toString()); repeat(6) { Thread.sleep(16); seen += y() } }
        assertTrue("it stayed put: ${seen.distinct()}", seen.max() - seen.min() <= 2f)
        val root = rule.onRoot().fetchSemanticsNode().size.height
        val ime = rule.activity.window.decorView.rootWindowInsets.getInsets(WindowInsets.Type.ime()).bottom
        val n = box().fetchSemanticsNode()
        assertTrue("above the keyboard: ${n.positionInWindow.y + n.size.height} of ${root - ime}", ime > 0 && n.positionInWindow.y + n.size.height <= root - ime + 2)
    }
}
