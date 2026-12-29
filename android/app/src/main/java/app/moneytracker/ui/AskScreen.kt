package app.moneytracker.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.moneytracker.core.Ask
import app.moneytracker.core.Money
import app.moneytracker.core.Said
import app.moneytracker.data.Cloud

private val EXAMPLES = listOf("How much did I spend this month?", "What were my five largest payments last month?", "How are my budgets doing?")
private val AMOUNT = Regex("[£₹]\\s?[\\d,]+(\\.\\d+)?")

/** Questions about your money, answered by the cloud model you turned on. [bottom]: the height of the bar under it. */
@Composable
fun AskScreen(cloud: Cloud, bottom: Dp, onSetUp: () -> Unit) {
    val choice = cloud.choice
    if (choice == null || !choice.questions || choice.model.isBlank()) {
        // On a small screen the button is below the fold, so the page scrolls to it.
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Empty(Icons.Rounded.Android, "Ask about your money", "Use your own key for Claude, OpenAI or Gemini. It is off until you turn it on, and never sees statements.",
                "Set it up", onSetUp)
        }
        return
    }
    var typed by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    val focus = LocalFocusManager.current
    // The keyboard goes away, so the answer has the screen.
    fun send() { val q = typed; if (q.isNotBlank() && !cloud.asking) { typed = ""; focus.clearFocus(true); cloud.ask(q) } }
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    LaunchedEffect(cloud.talk.size, cloud.asking, typing, cloud.words.length / 80) {
        val last = cloud.talk.size - 1 + if (cloud.asking) 1 else 0
        if (last > 0) list.animateScrollToItem(last, if (cloud.words.isEmpty()) 0 else 100_000) // the end of what has come so far
    }
    // The bar under the page is already clear of the keyboard's space, so only the rest is added.
    Column(Modifier.fillMaxSize().consumeWindowInsets(PaddingValues(bottom = bottom)).imePadding()) {
        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("ask list"), list, contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (cloud.talk.isEmpty()) item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    MicroHeader("TRY ASKING")
                    for (q in EXAMPLES) Surface({ cloud.ask(q) }, Modifier.fillMaxWidth(), shape = RoundedCornerShape(16.dp), color = Palette.Surface, contentColor = Palette.Text) {
                        Text(q, Modifier.padding(horizontal = 16.dp, vertical = 14.dp))
                    }
                }
            }
            itemsIndexed(cloud.talk) { _, s -> Bubble(s) }
            // The answer's words as they come; its own figures' check mark follows once it is whole.
            if (cloud.asking) item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (cloud.words.isNotEmpty()) Bubble(Said(false, cloud.words))
                Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Palette.Platinum, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text(if (cloud.words.isNotEmpty()) "Answering…" else cloud.doing.ifEmpty { "Thinking…" }, Modifier.weight(1f), color = Palette.Muted)
                    TextLink("Stop", { cloud.stop() })
                }
                }
            }
        }
        if (!typing || !isCramped()) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            FitText("${choice.provider.short} sees your question and what it looks up", "${choice.provider.short} sees what it looks up", "Sent to ${choice.provider.short}",
                modifier = Modifier.weight(1f), align = Alignment.CenterStart, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            if (cloud.talk.isNotEmpty()) TextLink("New chat", { cloud.clear() })
        }
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            InputField(typed, { typed = it.take(500) }, modifier = Modifier.weight(1f).testTag("ask box"), placeholder = { Text("Ask a question", maxLines = 1) }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }))
            IconButton({ send() }, enabled = typed.isNotBlank() && !cloud.asking) {
                Icon(Icons.AutoMirrored.Rounded.Send, "Send", tint = if (typed.isNotBlank() && !cloud.asking) Palette.Platinum else Palette.Muted)
            }
        }
    }
}

/** What was said: yours to the right. The eye hides the amounts in it, as everywhere. */
@Composable
private fun Bubble(s: Said) {
    fun shown(t: String) = if (Money.hidden) AMOUNT.replace(t, Money.DOTS) else t
    Box(Modifier.fillMaxWidth(), contentAlignment = if (s.mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(Modifier.widthIn(max = 520.dp).padding(start = if (s.mine) 40.dp else 0.dp, end = if (s.mine) 0.dp else 24.dp), shape = RoundedCornerShape(18.dp),
            color = if (s.mine) Palette.CardHigh else Palette.Surface, contentColor = Palette.Text) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(shown(s.text), color = if (s.trouble) Palette.Red else Palette.Text)
                if (s.looked.isNotEmpty()) Text("Looked at: " + Ask.looked(s.looked), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
