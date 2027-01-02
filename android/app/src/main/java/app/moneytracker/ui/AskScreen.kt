package app.moneytracker.ui

import android.content.Context
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.text.style.TextOverflow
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

/** Questions about your money, answered by the cloud model you turned on. [bottom]: the height of the bar under it; [onLeave]: told before another app is opened. */
@Composable
fun AskScreen(cloud: Cloud, bottom: Dp, onLeave: () -> Unit, onSetUp: () -> Unit) {
    val choice = cloud.choice
    if (choice == null || !choice.questions || choice.model.isBlank()) {
        // On a small screen the button is below the fold, so the page scrolls to it.
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
            Empty(Icons.Rounded.Android, "Ask about your money", "Use your own key for Claude, OpenAI or Gemini. It is off until you turn it on, and never sees your statements.",
                "Set it up", onSetUp)
        }
        return
    }
    var typed by rememberSaveable { mutableStateOf("") }
    val list = rememberLazyListState()
    var reporting by remember { mutableStateOf<Int?>(null) }
    reporting?.let { n -> ReportSheet("${choice.provider.label}, ${choice.model}", onLeave, { reporting = null }) { cloud.report(n, it); reporting = null } }
    var past by remember { mutableStateOf(false) }
    if (past) PastChats(cloud) { past = false }
    val focus = LocalFocusManager.current
    // The keyboard goes away, so the answer has the screen.
    fun send() { val q = typed; if (q.isNotBlank() && !cloud.asking) { typed = ""; focus.clearFocus(true); cloud.ask(q) } }
    // Google's voice typing, on its own screen. What it heard goes in the box to be checked, and is sent only by you.
    val context = LocalContext.current
    val voice = remember { voiceTyping(context) }
    val listen = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val heard = r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim().orEmpty()
        if (heard.isNotEmpty()) typed = listOf(typed.trim(), heard).filter { it.isNotEmpty() }.joinToString(" ").take(500)
    }
    fun speak() { val v = voice ?: return; focus.clearFocus(true); onLeave(); runCatching { listen.launch(v) } }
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
            itemsIndexed(cloud.talk) { n, s -> Bubble(s) { reporting = n } }
            // The answer's words as they come; its own figures' check mark follows once it is whole.
            if (cloud.asking) item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (cloud.words.isNotEmpty()) Bubble(Said(false, cloud.words))
                Row(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), color = Palette.Platinum, strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    // Counts up, so a slow service does not look like a stuck app.
                    var waited by remember { mutableIntStateOf(0) }
                    LaunchedEffect(Unit) { while (true) { kotlinx.coroutines.delay(1000); waited++ } }
                    Text(if (cloud.words.isNotEmpty()) "Answering…" else cloud.doing.ifEmpty { "Thinking…" } + if (waited < 3) "" else " $waited s", Modifier.weight(1f), color = Palette.Muted)
                }
                }
            }
        }
        if (!typing || !isCramped()) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            FitText("${choice.provider.short} sees your question and what it looks up", "${choice.provider.short} sees what it looks up", "Sent to ${choice.provider.short}",
                modifier = Modifier.weight(1f), align = Alignment.CenterStart, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            if (cloud.chats.isNotEmpty()) IconButton({ past = true }) { Icon(Icons.Rounded.History, "Past chats", tint = Palette.Platinum) }
            if (cloud.talk.isNotEmpty()) TextLink("New chat", { cloud.fresh() })
        }
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            InputField(typed, { typed = it.take(500) }, modifier = Modifier.weight(1f).testTag("ask box"), placeholder = { Text("Ask a question", maxLines = 1) }, singleLine = true,
                trailingIcon = if (voice == null || typed.isNotEmpty()) null else ({ IconButton({ speak() }) { Icon(Icons.Rounded.Mic, "Speak your question", tint = Palette.Platinum) } }),
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send), keyboardActions = KeyboardActions(onSend = { send() }))
            // One button: it sends, and while an answer is on its way it stops it.
            if (cloud.asking) IconButton({ cloud.stop() }) { Icon(Icons.Rounded.StopCircle, "Stop", Modifier.size(30.dp), tint = Palette.Red) }
            else IconButton({ send() }, enabled = typed.isNotBlank()) {
                Icon(Icons.AutoMirrored.Rounded.Send, "Send", tint = if (typed.isNotBlank()) Palette.Platinum else Palette.Muted)
            }
        }
    }
}

/** The saved conversations: tap one to go on with it, or delete it. */
@Composable
private fun PastChats(cloud: Cloud, onDismiss: () -> Unit) {
    var deleting by remember { mutableStateOf<String?>(null) }
    FormSheet(onDismissRequest = onDismiss, title = { Text("Past chats") },
        text = {
            Column {
                if (cloud.chats.isEmpty()) Text("No chats are saved.", color = Palette.Muted)
                for (c in cloud.chats) Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (deleting == c.id) {
                        Text("Delete this chat?", Modifier.weight(1f))
                        TextButton({ cloud.deleteChat(c.id); deleting = null }) { Text("Yes", color = Palette.Red) }
                        TextButton({ deleting = null }) { Text("No") }
                    } else {
                        Column(Modifier.weight(1f).clickable(onClickLabel = "Open chat") { cloud.openChat(c.id); onDismiss() }.padding(vertical = 8.dp)) {
                            Text(hidden(c.title), maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(day(c.changed), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        IconButton({ deleting = c.id }) { Icon(Icons.Rounded.DeleteOutline, "Delete chat", tint = Palette.Muted) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text("Close") } })
}

private fun day(changed: String): String = runCatching {
    java.time.Instant.parse(changed).atZone(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", java.util.Locale.UK))
}.getOrDefault("")

/** The privacy eye hides amounts in words too. */
private fun hidden(t: String) = if (Money.hidden) AMOUNT.replace(t, Money.DOTS) else t

/** Google's voice typing if the phone has it, else the phone's own; null when there is none. */
private fun voiceTyping(context: Context): Intent? {
    val ask = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_PROMPT, "Ask about your money").putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    val found = context.packageManager.queryIntentActivities(ask, 0).map { it.activityInfo }
    val best = found.firstOrNull { it.packageName == "com.google.android.googlequicksearchbox" } ?: found.firstOrNull { it.packageName.startsWith("com.google.android.") }
    return if (found.isEmpty()) null else ask.apply { best?.let { setClassName(it.packageName, it.name) } }
}

/** What was said: yours to the right. The eye hides the amounts in it, as everywhere. */
@Composable
private fun Bubble(s: Said, onReport: (() -> Unit)? = null) {
    if (s.reported.isNotEmpty()) { Text("You reported this answer, so it is hidden.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall); return }
    Box(Modifier.fillMaxWidth(), contentAlignment = if (s.mine) Alignment.CenterEnd else Alignment.CenterStart) {
        Surface(Modifier.widthIn(max = 520.dp).padding(start = if (s.mine) 40.dp else 0.dp, end = if (s.mine) 0.dp else 24.dp), shape = RoundedCornerShape(18.dp),
            color = if (s.mine) Palette.CardHigh else Palette.Surface, contentColor = Palette.Text) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (s.thoughts.isNotEmpty()) {
                    var open by rememberSaveable { mutableStateOf(false) }
                    TextLink(if (open) "Hide thinking" else "Show thinking", { open = !open }, color = Palette.Muted, trailing = if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore)
                    if (open) Text(hidden(s.thoughts), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Text(hidden(s.text), color = if (s.trouble) Palette.Red else Palette.Text)
                if (s.looked.isNotEmpty()) Text("Looked at: " + Ask.looked(s.looked), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                if (s.took.isNotEmpty()) Text(s.took, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                if (!s.mine && !s.trouble && onReport != null) TextLink("Report this answer", onReport, color = Palette.Muted, icon = Icons.Rounded.OutlinedFlag)
            }
        }
    }
}
