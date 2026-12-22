package app.moneytracker

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import app.moneytracker.ui.*
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The shared gestures and components on screen, with made-up rows only: long-press selection and bulk
 * delete with Undo, swipe-to-remove, the clear button, payee type-ahead, bottom sheets and empty states.
 * Touches no data of the app's own, so it is safe anywhere; like every device test it is run on the emulator.
 */
@RunWith(AndroidJUnit4::class)
class GestureTest {
    @get:Rule val rule = createComposeRule()

    @After fun reset() { Ui.clearSelection(); Ui.hidden.clear(); Ui.snack = null; Ui.scope = null }

    private val rows = mutableStateListOf("p1" to "Corner shop", "p2" to "Bus fare", "p3" to "Window cleaner")
    private val deleted = mutableListOf<String>()

    private fun count(t: String) = rule.onAllNodes(hasText(t)).fetchSemanticsNodes().size

    private fun showList() = rule.setContent {
        MoneyTheme {
            val host = remember { SnackbarHostState() }
            val sc = rememberCoroutineScope()
            Ui.snack = host; Ui.scope = sc
            val all = rows.map { it.first }
            val bulk = listOf(BulkAction(Icons.Rounded.Delete, "Delete") { ids -> Ui.undoable(ids, "${ids.size} payments deleted") { deleted += ids; rows.removeAll { it.first in ids } } })
            Scaffold(snackbarHost = { SnackbarHost(host) }) { pad ->
                Column(Modifier.padding(pad)) {
                    if (Ui.selecting) Text("${Ui.selected.size} selected")
                    if (Ui.selecting) Ui.bulk.forEach { a -> TextButton({ val ids = Ui.selected.toList(); Ui.clearSelection(); a.run(ids) }) { Text(a.label) } }
                    rows.filter { it.first !in Ui.hidden }.forEach { (id, name) ->
                        SwipeRow(id, startAction = null,
                            endAction = SwipeAction(Icons.Rounded.Delete, "Remove", Color(0xFFB3261E)) { Ui.undoable(listOf(id), "Removed $name") { deleted += id; rows.removeAll { it.first == id } } }) {
                            SelectableRow("payments", id, all, bulk, onOpen = {}) { Text(name) }
                        }
                    }
                }
            }
        }
    }

    @Test fun longPressPicksAndUndoKeepsBulkDeleteFromHappening() {
        showList()
        rule.onNodeWithText("Corner shop").performTouchInput { longClick() }
        rule.onNodeWithText("1 selected").assertIsDisplayed()
        rule.onNodeWithText("Bus fare").performClick() // while picking, a tap adds the row
        rule.onNodeWithText("2 selected").assertIsDisplayed()
        rule.onNodeWithText("Delete").performClick()
        rule.waitUntil(3000) { count("Corner shop") == 0 && count("Bus fare") == 0 } // hidden at once
        rule.onNodeWithText("Undo").performClick()
        rule.waitUntil(3000) { count("Corner shop") == 1 && count("Bus fare") == 1 }
        assertTrue("Undo must stop the delete", deleted.isEmpty())
    }

    @Test fun bulkDeleteHappensWhenUndoGoesUntapped() {
        showList()
        rule.onNodeWithText("Window cleaner").performTouchInput { longClick() }
        rule.onNodeWithText("Delete").performClick()
        rule.waitUntil(10_000) { deleted.isNotEmpty() }
        assertEquals(listOf("p3"), deleted)
    }

    @Test fun swipeLeftRemovesWithUndo() {
        showList()
        rule.onNodeWithText("Bus fare").performTouchInput { swipeLeft() }
        rule.waitForIdle()
        assertEquals("a swipe alone removes nothing", 0, count("Removed Bus fare"))
        rule.onNodeWithText("Remove").performClick()
        rule.onNodeWithText("Removed Bus fare").assertExists()
        rule.onNodeWithText("Undo").performClick()
        rule.waitUntil(3000) { count("Bus fare") == 1 }
        assertTrue(deleted.isEmpty())
    }

    @Test fun clearButtonEmptiesTheBox() {
        var text by mutableStateOf("Corner shop")
        rule.setContent { MoneyTheme { InputField(text, { text = it }, label = { Text("Payee") }) } }
        rule.onNodeWithContentDescription("Clear").performClick()
        rule.waitForIdle()
        assertEquals("", text)
        assertEquals(0, rule.onAllNodes(androidx.compose.ui.test.hasContentDescription("Clear")).fetchSemanticsNodes().size)
    }

    @Test fun payeeTypeAheadSuggestsAndFills() {
        var payee by mutableStateOf("")
        rule.setContent { MoneyTheme { AutoField(payee, { payee = it }, listOf("Corner shop", "Co-op", "Bus fare", "Cornwall Water"), label = { Text("Payee") }) } }
        rule.onNodeWithText("Payee").performTextInput("cor")
        rule.waitUntil(3000) { count("Corner shop") == 1 }
        assertEquals(1, count("Cornwall Water"))
        assertEquals(0, count("Bus fare"))
        rule.onNodeWithText("Corner shop").performClick()
        rule.waitForIdle()
        assertEquals("Corner shop", payee)
    }

    @Test fun bottomSheetShowsItsTitleAndSaves() {
        var saved = false
        rule.setContent { MoneyTheme { FormSheet({}, confirmButton = { TextButton({ saved = true }) { Text("Save") } }, title = { Text("New PIN") }) } }
        rule.onNodeWithText("New PIN").assertIsDisplayed()
        rule.onNodeWithText("Save").performClick()
        assertTrue(saved)
    }

    @Test fun emptyStateButtonLeadsOn() {
        var tapped = false
        rule.setContent { MoneyTheme { EmptyState(Icons.Rounded.Inbox, "No transactions yet", "Import a statement.", "Import a statement") { tapped = true } } }
        rule.onNodeWithText("No transactions yet").assertIsDisplayed()
        rule.onAllNodes(hasText("Import a statement") and androidx.compose.ui.test.hasClickAction()).fetchSemanticsNodes().let { assertEquals(1, it.size) }
        rule.onNode(hasText("Import a statement") and androidx.compose.ui.test.hasClickAction()).performClick()
        assertTrue(tapped)
    }
}
