package app.moneytracker.ui

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.moneytracker.core.Country
import app.moneytracker.core.Entry
import app.moneytracker.core.Ledger
import app.moneytracker.core.Money
import app.moneytracker.core.Opening
import app.moneytracker.data.Importer
import app.moneytracker.data.Repository
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Account names offered for each country; any other name can come from a statement or the laptop. */
fun accountsFor(country: Country): List<String> =
    if (country == Country.INDIA) listOf("HDFC savings", "CUB savings") else listOf("HSBC Rewards credit card", "HSBC debit", "Monzo")
private val D = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)

@Composable
fun AccountsScreen(
    entries: List<Entry>, imports: List<Repository.Import>, results: List<Importer.Result>, busy: Boolean,
    onPickStatements: () -> Unit, onPickCsv: (String) -> Unit,
    bills: List<BillOutcome> = emptyList(), pending: List<Repository.Pending> = emptyList(),
    onPickBills: () -> Unit = {}, onOpenBill: (Repository.Pending) -> Unit = {}, onTakeBill: () -> Unit = {},
    queue: List<Staged> = emptyList(), openings: List<Opening> = emptyList(),
    /** The balance an account held at the end of a day, as its statement prints it. */
    onSetBalance: (String, LocalDate, Long) -> Unit = { _, _, _ -> },
) {
    var balanceFor by remember { mutableStateOf<String?>(null) }
    var csvFor by remember { mutableStateOf(false) }
    val month = YearMonth.now()
    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {

        item {
            SectionCard {
                Text("Import", style = MaterialTheme.typography.titleMedium)
                Text("Statements are read on this phone and then forgotten: only the transactions (date, description and amount) are kept. " +
                    "Password-protected statements ask for their password. The file, its password, and the name, address and account " +
                    "number printed on it are never saved. Nothing is uploaded.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PopButton(onClick = onPickStatements, enabled = !busy, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.PictureAsPdf, null); Spacer(Modifier.width(6.dp)); Text("Statements")
                    }
                    GhostButton(onClick = { csvFor = true }, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.TableChart, null); Spacer(Modifier.width(6.dp)); Text("Bank CSV")
                    }
                }
                Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    GhostButton(onClick = onTakeBill, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Rounded.PhotoCamera, null); Spacer(Modifier.width(6.dp)); Text("Take photo")
                    }
                    GhostButton(onClick = onPickBills, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Icon(Icons.AutoMirrored.Rounded.ReceiptLong, null); Spacer(Modifier.width(6.dp)); Text("Bill photos")
                    }
                }
                Text("Bills: read on this phone and not kept (a camera photo is deleted as soon as it is read). " +
                    "A bill is saved to its payment when the shop, total and date fit.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
                Text("HSBC credit card, HSBC current account, Monzo, HDFC and City Union Bank PDFs. A statement is imported only if its rows agree with its printed totals.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
                if (busy) {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp), strokeCap = androidx.compose.ui.graphics.StrokeCap.Round)
                    // Rows to come, while the statement or photo is read.
                    Loading(rows = 3)
                }
                ImportQueue(queue)
                for (r in results) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Top) {
                    Icon(if (r.error == null) Icons.Rounded.CheckCircle else Icons.Rounded.Error, null,
                        tint = if (r.error == null) Palette.Green else Palette.Red, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    val where = if (r.country != null && r.country != Money.country) ", ${r.country.label}" else ""
                    Text(r.error?.let { "${r.name}: $it" } ?: "${r.name} (${r.account}$where): read ${r.read}, added ${r.added} new.",
                        style = MaterialTheme.typography.bodySmall)
                }
                BillOutcomes(bills)
            }
        }
        item { PendingBills(pending, onOpenBill) }
        item { Text("YOUR ACCOUNTS", color = Palette.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp)) }
        val accounts = (accountsFor(Money.country) + entries.map { it.account }).distinct()
        items(accounts) { a ->
            val mine = entries.filter { it.account == a }
            val last = mine.filter { !it.typedIn }.maxOfOrNull { it.date }
            val spent = Ledger.totals(Ledger.within(mine, month.atDay(1), month.atEndOfMonth())).outcome
            // A statement is due about a month after the last imported transaction.
            val due = last != null && ChronoUnit.DAYS.between(last, LocalDate.now()) > 35
            // A brushed money card: tap it to see its latest payments.
            var openCard by remember(a) { mutableStateOf(false) }
            val haptic = rememberHaptic()
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).moneyCard()
                .clickable { haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); openCard = !openCard }
                .animateContentSize(spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow)).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconTile(accountIcon(a), Palette.Platinum)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        MicroHeader(a)
                        Text(when {
                            mine.isEmpty() -> "Nothing imported yet"
                            last == null -> "${mine.size} payments typed in"
                            else -> "Up to ${last.format(D)} · ${mine.size} payments"
                        }, color = if (due) Palette.Amber else Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        if (due) Text("A new statement is probably ready", color = Palette.Amber, style = MaterialTheme.typography.bodySmall)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(Money.format(-spent), color = if (spent > 0) Palette.Red else Palette.Muted, style = MaterialTheme.typography.titleLarge)
                        MicroHeader("this month")
                    }
                }
                if (openCard) {
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = Palette.Edge)
                    if (mine.isNotEmpty() && a !in Ledger.NOT_BANK && a != Ledger.AWAITING) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val known = openings.any { it.account == a }
                        Text(if (known) "Balance ${Money.format(Ledger.balanceAt(mine, LocalDate.now(), openings.filter { it.account == a }))}" else "Starting balance not known",
                            color = if (known) Palette.Text else Palette.Amber, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { balanceFor = a }) { Text("Set balance") }
                    }
                    val latest = mine.sortedByDescending { it.date }.take(5)
                    if (latest.isEmpty()) Text("No payments yet.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    for (e in latest) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(e.date.format(D), color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.width(84.dp))
                        Text(e.note.ifBlank { e.description }, maxLines = 1, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text(Money.format(e.pence, true), color = amountColour(e), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        if (imports.isNotEmpty()) {
            item { Text("RECENT IMPORTS", color = Palette.Muted, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(start = 20.dp, top = 14.dp, bottom = 4.dp)) }
            items(imports.take(10)) { i ->
                Row(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                    Text("${i.account} · ${if (i.kind == "statement") "statement" else "CSV"}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    Text("${i.added} new of ${i.rows} · ${i.at.take(10)}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
    balanceFor?.let { a ->
        val card = a.contains("credit", ignoreCase = true)
        val day = entries.filter { it.account == a && !it.typedIn }.maxOfOrNull { it.date } ?: LocalDate.now()
        var text by remember(a) { mutableStateOf("") }
        var minus by remember(a) { mutableStateOf(card) }
        FormSheet(onDismissRequest = { balanceFor = null }, title = { Text(a) },
            text = {
                Column {
                    Text("What was the balance at the end of ${day.format(D)}, the last day imported? Use the closing balance on that statement.",
                        style = MaterialTheme.typography.bodyMedium)
                    Row(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(!minus, { minus = false }, label = { Text("In credit") })
                        FilterChip(minus, { minus = true }, label = { Text(if (card) "I owed this" else "Overdrawn") })
                    }
                    InputField(text, { text = Money.typed(text, it, 12) }, singleLine = true, label = { Text("Balance") }, prefix = { Text(Money.symbol) },
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    Text("Brought forward and carried forward are worked out from this. No payment is changed.", color = Palette.Muted,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = { PopButton(onClick = {
                val pence = Money.pence(text)
                onSetBalance(a, day, if (minus) -pence else pence); balanceFor = null
            }, enabled = text.isNotBlank()) { Text("Save") } },
            dismissButton = { TextButton(onClick = { balanceFor = null }) { Text("Cancel") } })
    }
    if (csvFor) FormSheet(onDismissRequest = { csvFor = false }, title = { Text("Which account is this CSV from?") },
        text = {
            Column {
                for (a in accountsFor(Money.country)) Text(a, modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .clickable { csvFor = false; onPickCsv(a) }.padding(vertical = 12.dp, horizontal = 8.dp))
            }
        }, confirmButton = {}, dismissButton = { TextButton(onClick = { csvFor = false }) { Text("Cancel") } })
}

private fun accountIcon(name: String): ImageVector = when {
    name.contains("credit", true) -> Icons.Rounded.CreditCard
    name == "Cash" -> Icons.Rounded.Payments
    else -> Icons.Rounded.AccountBalance
}
