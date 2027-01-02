package app.moneytracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moneytracker.core.Country
import app.moneytracker.core.Ledger
import app.moneytracker.core.Money
import app.moneytracker.core.mask
import app.moneytracker.data.Importer
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)
private val SHORT = DateTimeFormatter.ofPattern("d MMM", Locale.UK)

/** The first statement of its kind: what was read, whose account it is, and whether to ask again. Null: skip the file. */
@Composable
fun LearnSheet(file: String, found: Importer.Learn, onAnswer: (Importer.Answer?) -> Unit) {
    var account by remember(found) { mutableStateOf(found.account) }
    var country by remember(found) { mutableStateOf(found.country) }
    var auto by remember(found) { mutableStateOf(true) }
    fun money(pence: Long) = if (Money.hidden) Money.DOTS else (if (pence < 0) "-" else "") + country.format(kotlin.math.abs(pence))
    FormSheet(onDismissRequest = { onAnswer(null) }, title = { Text("New kind of statement") },
        text = {
            Column {
                val rows = found.rows
                Text("$file: ${rows.size} ${if (rows.size == 1) "payment" else "payments"}, ${rows.minOf { it.date }.format(DAY)} to ${rows.maxOf { it.date }.format(DAY)}. " +
                    "${money(rows.filter { it.pence > 0 }.sumOf { it.pence })} in, ${money(rows.filter { it.pence < 0 }.sumOf { -it.pence })} out. " +
                    "They agree with the statement's own figures.", style = MaterialTheme.typography.bodyMedium)
                val large = LocalDensity.current.fontScale > 1.5f // no room for the name beside the amount: it goes above
                for (r in rows.take(5)) {
                  if (large) Text(mask(r.description), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(top = 8.dp))
                  Row(Modifier.fillMaxWidth().padding(top = if (large) 0.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(r.date.format(SHORT), color = Palette.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, modifier = Modifier.width(textColumn(52.dp)))
                    Text(if (large) "" else mask(r.description), maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    Text(money(r.pence), maxLines = 1, style = MaterialTheme.typography.bodyMedium)
                  }
                }
                InputField(account, { account = it.take(40) }, singleLine = true, label = { Text("Account name") },
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp).testTag("account name"))
                if (found.card && !Ledger.isCreditCard(account))
                    Text("This looks like a credit card. Keep \"credit card\" in the name, so what you owe is not counted as your money.",
                        color = Palette.Amber, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                else Text("Use the same name as on your laptop if the account is there too.", color = Palette.Muted,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                ChoiceChips(Country.entries, country, listOf({ if (it == Country.UK) "UK · £" else "India · ₹" }, { if (it == Country.UK) "UK" else "India" }),
                    { country = it }, Modifier.padding(top = 12.dp), MaterialTheme.typography.labelLarge)
                if (found.remember) Row(Modifier.fillMaxWidth().padding(top = 12.dp).clickable { auto = !auto }, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Don't ask next time", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                        Text("Turn off if you have two accounts with this bank", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.width(12.dp))
                    Switch(auto, { auto = it })
                } else Text("This statement does not print the name of its bank, so you will be asked each time.", color = Palette.Muted,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
            }
        },
        confirmButton = { PopButton(onClick = { onAnswer(Importer.Answer(account.trim(), country, auto && found.remember)) }, enabled = account.isNotBlank()) { Text("Import") } },
        dismissButton = { TextButton(onClick = { onAnswer(null) }) { Text("Skip this file") } })
}

/** The statement prints no balances to check its payments with; [why] says so, or that the ones typed do not fit. */
@Composable
fun BalancesSheet(file: String, why: String, onAnswer: (Pair<Long, Long>?) -> Unit) {
    var opening by remember(why) { mutableStateOf("") }
    var closing by remember(why) { mutableStateOf("") }
    // An overdrawn balance starts with a minus.
    fun typed(old: String, new: String) = (if (new.trim().startsWith("-")) "-" else "") + Money.typed(old.removePrefix("-"), new.trim().removePrefix("-"), 12)
    fun pence(s: String): Long? = runCatching { Money.pence(s.removePrefix("-")).let { if (s.startsWith("-")) -it else it } }.getOrNull().takeIf { s.any(Char::isDigit) }
    FormSheet(onDismissRequest = { onAnswer(null) }, title = { Text("Check this statement") },
        text = {
            Column {
                Text("$file: $why", style = MaterialTheme.typography.bodyMedium)
                for ((label, value, set) in listOf(Triple("Opening balance", opening) { s: String -> opening = typed(opening, s) },
                        Triple("Closing balance", closing) { s: String -> closing = typed(closing, s) }))
                    InputField(value, set, singleLine = true, label = { Text(label) }, modifier = Modifier.fillMaxWidth().padding(top = 10.dp).testTag(label),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            }
        },
        confirmButton = { PopButton(onClick = { onAnswer(pence(opening)!! to pence(closing)!!) }, enabled = pence(opening) != null && pence(closing) != null) { Text("Check") } },
        dismissButton = { TextButton(onClick = { onAnswer(null) }) { Text("Skip this file") } })
}
