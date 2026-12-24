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
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.moneytracker.core.Country
import app.moneytracker.core.Entry
import androidx.compose.ui.platform.testTag
import app.moneytracker.core.Ledger
import app.moneytracker.core.Money
import app.moneytracker.core.Opening
import app.moneytracker.data.Importer
import app.moneytracker.data.Repository
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Account names offered for each country; any other name can come from a statement or the laptop. */
fun accountsFor(country: Country): List<String> =
    if (country == Country.INDIA) listOf("HDFC savings", "CUB savings") else listOf("HSBC Rewards credit card", "HSBC debit", "Monzo")
private val D = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)
private val MONTH_NAME = DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK)
private val SHORT_MONTH = DateTimeFormatter.ofPattern("MMM yyyy", Locale.UK)
private val SHORT_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.UK)

/**
 * One account's payments, a month at a time, in a box that scrolls by itself. It opens on this month, or on the latest
 * month that has payments when this one's statement is not in yet. A tap on a payment opens it.
 */
@Composable
private fun MonthPayments(account: String, mine: List<Entry>, onOpen: (Entry) -> Unit) {
    val today = LocalDate.now()
    var shown by androidx.compose.runtime.saveable.rememberSaveable(account) { mutableStateOf(Ledger.lastActiveMonth(mine, today).toString()) }
    val month = YearMonth.parse(shown)
    val list = remember(mine, shown) { Ledger.within(mine, month.atDay(1), month.atEndOfMonth()).sortedByDescending { it.date } }
    val first = remember(mine) { YearMonth.from(mine.minOf { it.date }) }
    val last = remember(mine) { maxOf(YearMonth.from(today), YearMonth.from(mine.maxOf { it.date })) }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable fun arrow(by: Long, on: Boolean) = IconButton(onClick = { shown = month.plusMonths(by).toString() }, enabled = on) {
            Icon(if (by < 0) Icons.Rounded.ChevronLeft else Icons.Rounded.ChevronRight, if (by < 0) "Earlier month" else "Later month",
                tint = if (on) Palette.AccentLight else Palette.Edge)
        }
        arrow(-1, month > first)
        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
            FitText(month.format(MONTH_NAME), month.format(SHORT_MONTH), style = MaterialTheme.typography.titleSmall)
            Text(if (list.isEmpty()) "No payments" else "${list.size} ${if (list.size == 1) "payment" else "payments"}",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
        arrow(1, month < last)
    }
    // At most about half the screen, so the page around it can still be moved.
    val most = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.45f).coerceIn(150f, 360f).dp
    val state = remember(shown) { androidx.compose.foundation.lazy.LazyListState() }
    LazyColumn(Modifier.fillMaxWidth().heightIn(max = most).scrollBar(state, Palette.Muted).testTag("account payments"), state = state) {
        items(list, key = { it.id }) { e ->
            Row(Modifier.fillMaxWidth().clickable { onOpen(e) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(e.date.format(SHORT_DAY), color = Palette.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, modifier = Modifier.width(textColumn(52.dp)))
                Text(e.note.ifBlank { e.description }, maxLines = 1, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f),
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Spacer(Modifier.width(12.dp))
                Text(Money.format(e.pence, true), color = amountColour(e), maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** A bar beside a list that has more than fits, always there so it is plain that it scrolls. It sits in the card's margin. */
private fun Modifier.scrollBar(state: androidx.compose.foundation.lazy.LazyListState, colour: androidx.compose.ui.graphics.Color): Modifier = drawWithContent {
    drawContent()
    val info = state.layoutInfo
    val seen = info.visibleItemsInfo
    if (seen.isEmpty() || !(state.canScrollForward || state.canScrollBackward)) return@drawWithContent
    // The rows are all one height, so the whole length follows from those on screen.
    val row = seen.sumOf { it.size }.toFloat() / seen.size
    val whole = row * info.totalItemsCount
    val thumb = (size.height * size.height / whole).coerceIn(24.dp.toPx(), size.height)
    val gone = ((state.firstVisibleItemIndex * row + state.firstVisibleItemScrollOffset) / (whole - size.height)).coerceIn(0f, 1f)
    val wide = 4.dp.toPx()
    val round = androidx.compose.ui.geometry.CornerRadius(wide / 2)
    val x = size.width + 6.dp.toPx()
    drawRoundRect(colour.copy(alpha = 0.2f), androidx.compose.ui.geometry.Offset(x, 0f), androidx.compose.ui.geometry.Size(wide, size.height), round)
    drawRoundRect(colour, androidx.compose.ui.geometry.Offset(x, (size.height - thumb) * gone), androidx.compose.ui.geometry.Size(wide, thumb), round)
}

@Composable
fun AccountsScreen(
    entries: List<Entry>, imports: List<Repository.Import>, results: List<Importer.Result>, busy: Boolean,
    onPickStatements: () -> Unit, onPickCsv: (String) -> Unit,
    bills: List<BillOutcome> = emptyList(), pending: List<Repository.Pending> = emptyList(),
    onPickBills: () -> Unit = {}, onOpenBill: (Repository.Pending) -> Unit = {}, onTakeBill: () -> Unit = {},
    onPickBillPdfs: () -> Unit = {},
    queue: List<Staged> = emptyList(), openings: List<Opening> = emptyList(),
    /** The balance an account held at the end of a day, as its statement prints it. */
    onSetBalance: (String, LocalDate, Long) -> Unit = { _, _, _ -> },
    layouts: List<Repository.Layout> = emptyList(), onForgetLayout: (Repository.Layout) -> Unit = {},
    onUndoImport: (Importer.Result) -> Unit = {}, onOpen: (Entry) -> Unit = {},
) {
    var balanceFor by remember { mutableStateOf<String?>(null) }
    var csvFor by remember { mutableStateOf(false) }
    val month = YearMonth.now()
    var explain by remember { mutableStateOf(false) }
    val importCard: @Composable () -> Unit = {
        SectionCard {
            Text("Import", style = MaterialTheme.typography.titleMedium)
            Text("Read on this phone and then forgotten. Nothing is uploaded.",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp, bottom = 12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PopButton(onClick = onPickStatements, enabled = !busy, shape = RoundedCornerShape(12.dp), modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.PictureAsPdf, null); Spacer(Modifier.width(6.dp)); ButtonText("Statements", "PDFs")
                }
                GhostButton(onClick = { csvFor = true }, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.TableChart, null); Spacer(Modifier.width(6.dp)); ButtonText("Bank CSV", "CSV")
                }
            }
            Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GhostButton(onClick = onTakeBill, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Rounded.PhotoCamera, null); Spacer(Modifier.width(6.dp)); ButtonText("Take photo", "Photo")
                }
                GhostButton(onClick = onPickBills, enabled = !busy, modifier = Modifier.weight(1f)) {
                    Icon(Icons.AutoMirrored.Rounded.ReceiptLong, null); Spacer(Modifier.width(6.dp)); ButtonText("Bill photos", "Bills")
                }
            }
            GhostButton(onClick = onPickBillPdfs, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Icon(Icons.Rounded.PictureAsPdf, null); Spacer(Modifier.width(6.dp)); ButtonText("Bill PDFs, such as Amazon invoices", "Bill PDFs")
            }
            TextLink(if (explain) "Hide how files are read" else "How files are read", onClick = { explain = !explain })
            if (explain) {
                Text("Statements are read on this phone and then forgotten: only the transactions (date, description and amount) are kept. " +
                    "Password-protected statements ask for their password. The file, its password, and the name, address and account " +
                    "number printed on it are never saved. Nothing is uploaded.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                Text("Bills: read on this phone and not kept (a camera photo is deleted as soon as it is read). " +
                    "A bill is saved to its payment when the shop, total and date fit.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
                Text("Statement PDFs from any bank. The first one from a new bank is shown to you before it is imported. A statement is imported only if its payments agree with its balances.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
    val accounts = (accountsFor(Money.country) + entries.map { it.account }).distinct()
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    val scope = rememberCoroutineScope()
    // What is being read, and what came of it, stays at the top wherever the import was started from.
    val news = busy || queue.isNotEmpty() || results.isNotEmpty() || bills.isNotEmpty()
    LaunchedEffect(news) { if (news) state.scrollToItem(0) }
    LazyColumn(Modifier.testTag("accounts list"), state = state, contentPadding = PaddingValues(bottom = 96.dp)) {
        item { if (news) SectionCard {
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
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (r.importId != null && r.country != null) TextLink("Undo", onClick = { onUndoImport(r) })
                }
                BillOutcomes(bills)
        } }
        item { PendingBills(pending, onOpenBill) }
        // With nothing in yet, bringing something in is all there is to do here.
        if (entries.isEmpty()) item { importCard() }
        item {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                MicroHeader("Your accounts", Modifier.weight(1f))
                // Past the notes above, this heading and each account.
                if (entries.isNotEmpty()) TextLink("Add files", onClick = { scope.launch { state.animateScrollToItem(3 + accounts.size) } })
            }
        }
        items(accounts) { a ->
            val mine = entries.filter { it.account == a }
            val last = mine.filter { !it.typedIn }.maxOfOrNull { it.date }
            val spent = Ledger.totals(Ledger.within(mine, month.atDay(1), month.atEndOfMonth())).outcome
            // A statement is due about a month after the last imported transaction.
            val due = last != null && ChronoUnit.DAYS.between(last, LocalDate.now()) > 35
            // A brushed money card: tap it to see every payment of the month.
            var openCard by remember(a) { mutableStateOf(false) }
            val haptic = rememberHaptic()
            // With very large text the amount goes under the name, which would have no room beside it.
            val large = androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.5f
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).moneyCard()
                .animateContentSize(spring(Spring.DampingRatioLowBouncy, Spring.StiffnessMediumLow))) {
                // Only the top line opens and closes it, so scrolling or a tap below never closes it by accident.
                Row(Modifier.fillMaxWidth().clickable { haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.ContextClick); openCard = !openCard }
                    .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconTile(accountIcon(a), Palette.Platinum)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        FitText(a, style = MaterialTheme.typography.titleSmall)
                        val many = "${mine.size} ${if (mine.size == 1) "payment" else "payments"}"
                        FitText(when {
                            mine.isEmpty() -> "Nothing imported yet"
                            last == null -> "$many typed in"
                            else -> "Up to ${last.format(D)} · $many"
                        }, if (last == null) (if (mine.isEmpty()) "Nothing yet" else many) else "To ${last.format(SHORT_DAY)} · $many", color = if (due) Palette.Amber else Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        if (large) Text(Money.format(-spent) + " this month", color = if (spent > 0) Palette.Red else Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        if (due) Text("A new statement is probably ready", color = Palette.Amber, style = MaterialTheme.typography.bodySmall)
                    }
                    if (!large) Spacer(Modifier.width(12.dp))
                    if (!large) Column(horizontalAlignment = Alignment.End) {
                        Text(Money.format(-spent), color = if (spent > 0) Palette.Red else Palette.Muted, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text("this month", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Icon(if (openCard) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (openCard) "Hide $a payments" else "Show $a payments",
                        tint = Palette.Muted, modifier = Modifier.padding(start = 4.dp).size(20.dp))
                }
                if (openCard) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    HorizontalDivider(color = Palette.Edge)
                    if (mine.isNotEmpty() && a !in Ledger.NOT_BANK && a != Ledger.AWAITING) EdgeRow(Modifier.padding(top = 8.dp)) {
                        val card = Ledger.isCreditCard(a)
                        val held = Ledger.balanceAt(mine, LocalDate.now(), openings.filter { it.account == a })
                        Text(when {
                            !card -> "Balance ${Money.format(held)}"
                            held < 0 -> "You owe ${Money.format(-held)}"
                            held > 0 -> "Overpaid by ${Money.format(held)}"
                            else -> "Nothing owed"
                        }, style = MaterialTheme.typography.bodyMedium)
                        // Bank accounts count from 0, or from the balance their statement prints; only a card can start with a debt.
                        if (card) TextLink("Set amount owed", onClick = { balanceFor = a })
                    }
                    if (mine.isEmpty()) Text("No payments yet.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                    else MonthPayments(a, mine, onOpen)
                }
            }
        }
        if (entries.isNotEmpty()) item { importCard() }
        if (layouts.isNotEmpty()) {
            item { SectionHead("Kinds of statement learned") }
            items(layouts, key = { "layout " + it.key }) { l ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(l.account, style = MaterialTheme.typography.bodyMedium)
                        Text(l.key.substringBefore('|') + if (l.auto) " · imported without asking" else " · asks each time",
                            color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    TextLink("Forget", onClick = { onForgetLayout(l) })
                }
            }
        }
        if (imports.isNotEmpty()) {
            item { SectionHead("Recent imports") }
            items(imports.take(10)) { i ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(i.account, style = MaterialTheme.typography.bodyMedium)
                        val on = i.at.take(10).let { d -> runCatching { LocalDate.parse(d).format(D) }.getOrDefault(d) }
                        Text("${if (i.kind == "statement") "Statement" else "CSV"} · $on", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text("${i.added} new", style = MaterialTheme.typography.bodyMedium)
                        Text("of ${i.rows}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
    balanceFor?.let { a ->
        val day = entries.filter { it.account == a && !it.typedIn }.maxOfOrNull { it.date } ?: LocalDate.now()
        var text by remember(a) { mutableStateOf("") }
        // What it means for the day the records begin; a card cannot have started with money on it.
        val start = if (text.isBlank()) null else Ledger.openingFor(entries, openings, a, day, -Money.pence(text))
        FormSheet(onDismissRequest = { balanceFor = null }, title = { Text(a) },
            text = {
                Column {
                    Text("How much did you owe on this card at the end of ${day.format(D)}, the last day imported? It is the New Balance on that statement, not your credit limit or available credit.",
                        style = MaterialTheme.typography.bodyMedium)
                    InputField(text, { text = Money.typed(text, it, 12) }, singleLine = true, label = { Text("Amount owed") }, prefix = { Text(Money.symbol) },
                        modifier = Modifier.padding(top = 10.dp),
                        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                    Text(when {
                        start == null -> "Your credit limit is never counted as money. No payment is changed."
                        start.pence > 0 -> "Your imported payments already come to more than that. Check the amount, or import the missing statements."
                        else -> "So you owed ${Money.format(-start.pence)} before the first payment imported. If that looks wrong, check the amount."
                    }, color = if (start != null && start.pence > 0) Palette.Amber else Palette.Muted,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
                }
            },
            confirmButton = { PopButton(onClick = { onSetBalance(a, day, -Money.pence(text)); balanceFor = null },
                enabled = start != null && start.pence <= 0) { Text("Save") } },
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
    name.contains("gift", true) -> Icons.Rounded.CardGiftcard
    else -> Icons.Rounded.AccountBalance
}
