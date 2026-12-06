package app.moneytracker.ui.laptop

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.moneytracker.Session
import app.moneytracker.core.Country
import app.moneytracker.data.Repository
import app.moneytracker.core.Money
import app.moneytracker.ui.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

private const val HOST = "laptop.host"
private const val PORT = "laptop.port"
private const val PIN = "laptop.pin"
private const val TOKEN = "laptop.token"

/** The pairing details live inside the encrypted UK database, which is open whenever the app is. */
private fun Session.link(): LaptopLink? {
    val r = main ?: return null
    val host = r.setting(HOST) ?: return null
    return LaptopLink(host, r.setting(PORT)?.toIntOrNull() ?: 8443, r.setting(PIN), r.setting(TOKEN))
}

/**
 * Two-way sync with the laptop. Returns a line to show, or null when the laptop is simply not
 * reachable (away from home), which is not worth mentioning after an automatic try.
 */
suspend fun syncWithLaptop(session: Session, quiet: Boolean): String? {
    val link = session.link() ?: return if (quiet) null else "Pair your laptop first."
    if (session.repo == null) return null
    return try {
        // Each country syncs with the same country on the laptop. The UK goes first; its reply says which
        // other countries the laptop keeps apart (a laptop older than 1.7 keeps only one, so only the UK syncs).
        val apart = mutableSetOf(Country.UK.code)
        var done = Repository.Synced(0, 0, 0, 0)
        for (c in Country.entries) {
            if (c.code !in apart) continue
            val one = withContext(Dispatchers.IO) {
                session.withRepo(c) { r ->
                    val reply = link.sync(r.syncPayload())
                    reply.optJSONArray("countries")?.let { a -> for (i in 0 until a.length()) apart += a.optString(i) }
                    r.mergeFromLaptop(reply).also { r.retryBills() }
                }
            }
            done = Repository.Synced(done.added + one.added, done.changed + one.changed,
                done.sentAdded + one.sentAdded, done.conflicts + one.conflicts)
        }
        session.reload()
        val parts = listOfNotNull(
            done.added.takeIf { it > 0 }?.let { "$it from the laptop" },
            done.sentAdded.takeIf { it > 0 }?.let { "$it sent to the laptop" },
            done.changed.takeIf { it > 0 }?.let { "$it categories updated" },
            done.conflicts.takeIf { it > 0 }?.let { "$it set differently on both: the laptop's kept" })
        if (parts.isEmpty()) (if (quiet) null else "Synced: already the same.") else "Synced: " + parts.joinToString(", ") + "."
    } catch (e: LaptopLink.Failure) {
        if (quiet && e.message?.startsWith("Could not reach") == true) null else e.message
    } catch (e: Exception) {
        "Sync failed: the laptop's reply could not be read."
    }
}

@Composable
fun LaptopCard(session: Session) {
    val scope = rememberCoroutineScope()
    var paired by remember { mutableStateOf(session.main?.setting(TOKEN) != null) }
    var host by remember { mutableStateOf(session.main?.setting(HOST) ?: "") }
    var seen by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    fun run(work: suspend () -> Unit) = scope.launch {
        busy = true; status = ""
        try { work() } catch (e: LaptopLink.Failure) { status = e.message ?: "" } catch (e: Exception) { status = "Something went wrong." }
        busy = false
    }

    var found by remember { mutableStateOf<List<String>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    fun search() = scope.launch {
        searching = true
        found = runCatching { LaptopFinder.find() }.getOrDefault(emptyList())
        // Fills the box in, keeping the address already there if it is one of those found.
        if (found.isNotEmpty() && (host.isBlank() || host !in found)) host = found.first()
        searching = false; searched = true
    }
    // Not paired yet: look straight away, so the address is ready to check.
    LaunchedEffect(paired) { if (!paired && host.isBlank()) search() }

    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Computer, null, tint = Palette.AccentLight)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(if (paired) "Paired with your laptop" else "Ask questions with your laptop's model")
                Text(if (paired) "At $host. Questions work when both are on the same Wi-Fi (or Tailscale)."
                    else "Optional. Everything else works without it.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        Spacer(Modifier.height(10.dp))
        if (paired) {
            Text("Syncs by itself when you unlock the app and the laptop's phone link is running. " +
                session.main?.setting("laptop.lastSync")?.let { "Last sync: ${it.replace('T', ' ')}." }.orEmpty(),
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { run { status = syncWithLaptop(session, quiet = false) ?: "" } }, enabled = !busy) { Text("Sync now") }
                OutlinedButton(onClick = { run { withContext(Dispatchers.IO) { session.link()!!.hello() }; status = "The laptop answered." } }, enabled = !busy) { Text("Test") }
                TextButton(onClick = {
                    session.main?.let { r -> listOf(HOST, PORT, PIN, TOKEN).forEach { r.setSetting(it, null) } }
                    paired = false; seen = null; code = ""; status = "Forgotten on this phone. On the laptop, run phone-link --forget too."
                }) { Text("Unpair", color = Palette.Red) }
            }
        } else {
            Text("1. On the laptop, double-click \"Phone link\" in the Money tracker folder. Keep the phone on the same Wi-Fi.",
                style = MaterialTheme.typography.bodySmall)
            Text(when {
                searching -> "2. Looking for your laptop on this Wi-Fi…"
                found.isNotEmpty() -> "2. Found your laptop. Check the address matches the one on the laptop's screen:"
                searched -> "2. Laptop not found. Is the phone link running? Search again, or type the address it shows:"
                else -> "2. Laptop address:"
            }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            // Fixed once connected: the certificate checked below belongs to this address.
            OutlinedTextField(host, { host = it.trim().take(60) }, singleLine = true, placeholder = { Text("e.g. 192.168.1.20") },
                readOnly = seen != null, enabled = seen == null,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp))
            if (seen == null && found.size > 1) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (a in found) FilterChip(selected = a == host, onClick = { host = a }, label = { Text(a) })
            }
            if (seen == null) TextButton(onClick = { search() }, enabled = !searching) { Text("Search again") }
            if (seen != null) TextButton(onClick = { seen = null; code = "" }) { Text("Change address") }
            if (seen == null) Button(onClick = { run { seen = withContext(Dispatchers.IO) { LaptopLink(host, 8443, null, null).certificate() } } },
                enabled = host.isNotBlank() && !busy, modifier = Modifier.padding(top = 8.dp)) { Text("Connect") }
            AnimatedVisibility(seen != null) {
                Column(Modifier.padding(top = 10.dp)) {
                    Text("3. Check this matches \"Certificate check\" on the laptop:", style = MaterialTheme.typography.bodySmall)
                    Text(seen ?: "", fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold, color = Palette.AccentLight,
                        modifier = Modifier.padding(vertical = 6.dp))
                    Text("If it does not match, stop: something else is answering.", color = Palette.Amber, style = MaterialTheme.typography.bodySmall)
                    Text("4. Type the pairing code from the laptop:", style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    OutlinedTextField(code, { code = it.filter(Char::isDigit).take(8) }, singleLine = true, placeholder = { Text("8 digits") },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.NumberPassword))
                    Button(onClick = {
                        val pin = seen!!
                        run {
                            val token = withContext(Dispatchers.IO) { LaptopLink(host, 8443, pin, null).pair(code) }
                            session.main!!.apply { setSetting(HOST, host); setSetting(PORT, "8443"); setSetting(PIN, pin); setSetting(TOKEN, token) }
                            paired = true; status = "Paired."
                        }
                    }, enabled = code.length == 8 && !busy, modifier = Modifier.padding(top = 8.dp)) { Text("Pair") }
                }
            }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
        if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
    }
}

@Composable
fun AskPanel(session: Session) {
    val scope = rememberCoroutineScope()
    var question by rememberSaveable { mutableStateOf("") }
    var answer by remember { mutableStateOf<Filter.Answer?>(null) }
    var error by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    val link = remember(session.repo) { session.link() }

    fun ask(q: String) {
        val l = link ?: return
        question = q
        scope.launch {
            busy = true; error = ""; answer = null
            try {
                val filter = withContext(Dispatchers.IO) { l.ask(q, session.categories, LocalDate.now()) }
                answer = filter.apply(session.entries) // worked out here, on the phone
            } catch (e: LaptopLink.Failure) { error = e.message ?: "" } catch (e: Exception) { error = "The answer could not be read." }
            busy = false
        }
    }

    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
        if (link == null) {
            item { Empty(Icons.Rounded.Computer, "Pair your laptop first", "Questions use the model on your laptop. Pair it under Settings → Laptop. Your transactions stay on this phone.") }
            return@LazyColumn
        }
        item {
            SectionCard {
                OutlinedTextField(question, { question = it.take(300) }, placeholder = { Text("How much did I spend on groceries last month?") },
                    shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth(),
                    trailingIcon = { IconButton(onClick = { if (question.isNotBlank()) ask(question) }, enabled = !busy) { Icon(Icons.AutoMirrored.Rounded.Send, "Ask") } })
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 8.dp)) {
                    for (q in listOf("Groceries by month this year", "Eating out last month", "Amazon this year", "Money in last month"))
                        AssistChip(onClick = { ask(q) }, label = { Text(q) }, enabled = !busy)
                }
                Text("Only the question and category names go to your laptop. The answer is worked out on this phone.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 10.dp))
                if (error.isNotEmpty()) Text(error, color = Palette.Red, modifier = Modifier.padding(top = 8.dp))
            }
        }
        answer?.let { a ->
            item {
                SectionCard {
                    AnimatedMoney(a.total, Palette.Text, 30)
                    Text("${a.matches.size} payments · ${a.reading}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    for ((name, pence) in a.groups) Row(Modifier.padding(top = 8.dp)) {
                        Text(name, modifier = Modifier.weight(1f)); Text(Money.format(pence))
                    }
                }
            }
            items(a.matches.take(100), key = { it.id }) { e -> EntryRow(e) {} }
        }
    }
}
