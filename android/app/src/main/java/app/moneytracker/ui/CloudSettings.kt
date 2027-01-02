package app.moneytracker.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import app.moneytracker.core.CloudChoice
import app.moneytracker.core.Provider
import app.moneytracker.data.Cloud
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val BILLS = "bills"
private const val QUESTIONS = "questions"
private const val LAYOUTS = "layouts"

/** "Reading and answers" in Settings: your own key for a cloud model, and what it may do. Everything starts off. */
@Composable
fun CloudCard(cloud: Cloud, toast: (String) -> Unit) {
    var adding by remember { mutableStateOf(false) }
    var picking by remember { mutableStateOf(false) }
    var agreeing by remember { mutableStateOf("") }
    var forgetting by remember { mutableStateOf(false) }
    val c = cloud.choice
    fun save(n: CloudChoice?) = runCatching { cloud.save(n) }.onFailure { toast("This phone could not keep that. Try again.") }.isSuccess
    SectionCard {
        if (c == null) {
            NameAndLight("Cloud model", "No key yet", false) { adding = true }
            Text("With your own key, Claude, OpenAI or Gemini can read bills this phone can't, and answer questions on the Ask tab.",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            Spacer(Modifier.height(10.dp))
            GhostButton({ adding = true }, Modifier.fillMaxWidth()) { ButtonText("Add an API key", "Add a key") }
        } else {
            NameAndLight(c.provider.label, c.model, true) { picking = true }
            Choice(Icons.Rounded.ReceiptLong, "Read unclear bills", "Sends a picture of a bill this phone could not finish", c.bills) { if (it) agreeing = BILLS else save(c.copy(bills = false)) }
            Choice(Icons.Rounded.Android, "Answer questions", "Sends your question and what it looks up through the app's MCP server. It can only read, never change anything", c.questions) {
                if (it) agreeing = QUESTIONS else if (save(c.copy(questions = false))) cloud.stop()
            }
            Choice(Icons.Rounded.Description, "Work out new statements", "Sends the outline of a statement this phone can't read, with every letter as x and every digit as 9", c.layouts) {
                if (it) agreeing = LAYOUTS else save(c.copy(layouts = false))
            }
            val used = remember(c, cloud.talk.size) { cloud.used() }
            Text("This month: ${used.questions} ${if (used.questions == 1L) "question" else "questions"}, ${used.bills} ${if (used.bills == 1L) "bill" else "bills"}, " +
                String.format(java.util.Locale.UK, "%,d", used.tokens) + " tokens. The service may charge you.",
                Modifier.padding(top = 10.dp), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            EdgeRow(Modifier.fillMaxWidth().padding(top = 6.dp)) {
                TextLink("Change model", { picking = true })
                TextLink("Change key", { adding = true })
                TextLink("Forget key", { forgetting = true }, color = Palette.Red)
            }
        }
        Text("A statement itself is never sent. The key is locked on this phone, and is in no backup or sync.",
            Modifier.padding(top = 8.dp), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
    }
    if (adding || picking) KeySheet(cloud, picking, onDismiss = { adding = false; picking = false }) { chosen ->
        if (save(chosen)) { toast(if (picking) "Model changed." else "Key saved. Now choose what it may do."); adding = false; picking = false }
    }
    // Nothing goes to a service before you have read what does, and agreed.
    if (agreeing.isNotEmpty() && c != null) FormSheet(onDismissRequest = { agreeing = "" }, title = { Text("Send to ${c.provider.label}?") },
        text = { Text((if (agreeing == BILLS) "When this phone can't finish reading a bill, Money tracker sends a picture of it to ${c.provider.label} to read. Anything printed on the bill can be seen, such as your name or address."
            else if (agreeing == LAYOUTS) "When this phone can't read a bank's statement, Money tracker sends ${c.provider.label} its outline: every letter becomes x and every digit becomes 9, except common words such as balance and date. No name, number or amount can be read from it."
            else "When you ask a question, Money tracker sends it to ${c.provider.label}, with the last few messages of the chat and what it looks up to answer: dates, shops and people paid, amounts, accounts, bill items, budgets and trips.") +
            " It uses your own key, and their terms decide how long they keep it. A statement itself is never sent. You can turn this off at any time.") },
        confirmButton = { PopButton({ save(when (agreeing) { BILLS -> c.copy(bills = true); LAYOUTS -> c.copy(layouts = true); else -> c.copy(questions = true) }); agreeing = "" }) { ButtonText("I agree") } },
        dismissButton = { TextButton({ agreeing = "" }) { Text("Not now") } })
    if (forgetting) FormSheet(onDismissRequest = { forgetting = false }, title = { Text("Forget this key?") },
        text = { Text("Nothing more goes to ${c?.provider?.label}. The key still works elsewhere until you delete it on their website.") },
        confirmButton = { TextButton({ forgetting = false; if (save(null)) { cloud.stop(); toast("Key forgotten.") } }) { Text("Yes, forget it", color = Palette.Red) } },
        dismissButton = { TextButton({ forgetting = false }) { Text("Cancel") } })
}

/** The model's name, and a light: green with a tick once a key is added, red with a cross until then. Tap it to add a key, or change the model. */
@Composable
private fun NameAndLight(name: String, detail: String, added: Boolean, onTap: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, fontWeight = FontWeight.SemiBold)
            Text(detail, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
        IconButton(onTap) {
            Icon(if (added) Icons.Rounded.CheckCircle else Icons.Rounded.Cancel, if (added) "Key added. Change the model" else "No key added. Add one",
                Modifier.size(28.dp), tint = if (added) Palette.Green else Palette.Red)
        }
    }
}

@Composable
private fun Choice(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, says: String, on: Boolean, onChange: (Boolean) -> Unit) {
    HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(vertical = 10.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Palette.AccentLight)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(says, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Switch(on, onChange, Modifier.semantics { contentDescription = title })
    }
}

/** Every model, in a box of its own that is dragged up and down, with a bar that shows how far. Save stays in sight below it. */
@Composable
private fun ModelList(models: List<String>, chosen: String, onPick: (String) -> Unit) {
    val list = rememberLazyListState(models.indexOf(chosen).coerceAtLeast(0))
    LaunchedEffect(models) { if (chosen !in models) list.scrollToItem(0) }
    // What is left once the title, the search box and the buttons have their room.
    val tall = (LocalConfiguration.current.screenHeightDp - 400 * LocalDensity.current.fontScale).coerceIn(150f, 400f).dp
    val bar = Palette.Muted
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = tall).testTag("model list").drawWithContent {
        drawContent()
        val seen = list.layoutInfo.visibleItemsInfo
        val all = list.layoutInfo.totalItemsCount
        if (seen.isNotEmpty() && (list.canScrollForward || list.canScrollBackward)) {
            val each = seen.sumOf { it.size }.toFloat() / seen.size
            val high = (size.height * size.height / (each * all)).coerceIn(24.dp.toPx(), size.height)
            val gone = seen.first().index * each - seen.first().offset
            val top = if (!list.canScrollForward) size.height - high else (gone / (each * all - size.height).coerceAtLeast(1f)).coerceIn(0f, 1f) * (size.height - high)
            drawRoundRect(bar, Offset(size.width - 4.dp.toPx(), top), Size(4.dp.toPx(), high), CornerRadius(2.dp.toPx()))
        }
    }, list) {
        items(models, key = { it }) { m ->
            Row(Modifier.fillMaxWidth().selectable(m == chosen, role = Role.RadioButton) { onPick(m) }.heightIn(min = 48.dp).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(m == chosen, null, Modifier.padding(horizontal = 12.dp))
                // Names can differ only at the end, so a long one takes a second line: it is never shortened or cut.
                Text(m, Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** The service, your key, then which of its models; with [modelOnly], straight to the models of the saved key. The key is checked with the service, and kept only at the end. */
@Composable
private fun KeySheet(cloud: Cloud, modelOnly: Boolean, onDismiss: () -> Unit, onSave: (CloudChoice) -> Unit) {
    val now = cloud.choice
    var provider by remember { mutableStateOf(now?.provider ?: Provider.ANTHROPIC) }
    var key by remember { mutableStateOf("") }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var model by remember { mutableStateOf("") }
    var find by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var wrong by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    // The saved key is never shown again, but another of its models can be chosen without typing it.
    fun used() = key.trim().ifEmpty { now?.takeIf { it.provider == provider }?.key.orEmpty() }
    fun check() {
        checking = true; wrong = ""
        scope.launch {
            try { models = withContext(Dispatchers.IO) { cloud.models(provider, used()).distinct() }; model = now?.model?.takeIf { it in models } ?: "" }
            catch (e: IllegalArgumentException) { wrong = e.message ?: "That did not work." }
            checking = false
        }
    }
    if (modelOnly) LaunchedEffect(Unit) { check() }
    FormSheet(onDismissRequest = onDismiss, title = { Text(if (models.isEmpty() && !modelOnly) "Your API key" else "Choose a model") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (models.isEmpty() && modelOnly) {
                    if (checking) Text("Getting ${provider.short}'s models…", color = Palette.Muted)
                } else if (models.isEmpty()) {
                    Segments(Provider.entries, provider, listOf({ it.short }), { provider = it; wrong = "" })
                    InputField(key, { key = it.trim().take(300); wrong = "" }, modifier = Modifier.fillMaxWidth().testTag("cloud key"), singleLine = true,
                        label = { Text(if (now?.provider == provider) "New key (or keep the saved one)" else "API key") }, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
                    Text("Make a key on ${provider.label}'s own website. It is sent only to them.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                } else {
                    val fit = models.filter { find.isBlank() || find.trim().lowercase() in it.lowercase() }
                    if (models.size > 8) InputField(find, { find = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Find a model") })
                    ModelList(fit, model) { model = it }
                    if (fit.isEmpty()) Text("No model has that in its name.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    Text("Quickest: names with ${provider.quick}. Bills need one that sees pictures.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
                if (wrong.isNotEmpty()) Text(wrong, color = Palette.Red, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (models.isEmpty()) PopButton({ check() }, enabled = !checking && used().isNotEmpty()) { ButtonText(if (checking) "Checking…" else if (modelOnly) "Try again" else "Check key") }
            // A new service or model starts with both uses off, unless only the model changed.
            else PopButton({ onSave(now?.takeIf { it.provider == provider }?.copy(key = used(), model = model) ?: CloudChoice(provider, used(), model)) }, enabled = model.isNotEmpty()) { Text("Save") }
        },
        dismissButton = { TextButton(onDismiss) { Text("Cancel") } })
}
