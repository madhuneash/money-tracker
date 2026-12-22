package app.moneytracker.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import kotlinx.coroutines.launch
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moneytracker.core.*
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

private val DAY_HEAD = DateTimeFormatter.ofPattern("EEE d MMM", Locale.UK)
private val DM = DateTimeFormatter.ofPattern("dd/MM", Locale.UK)

@Composable
fun TransactionsScreen(entries: List<Entry>, onOpen: (Entry) -> Unit, onImport: () -> Unit, itemized: Set<String> = emptySet(),
                       openings: List<app.moneytracker.core.Opening> = emptyList(),
                       onDelete: (List<String>) -> Unit = {}, onShare: (List<String>) -> Unit = {}, onAdd: () -> Unit = {},
                       onDuplicate: (Entry) -> Unit = {}, onCategory: (Entry) -> Unit = {}, onRefresh: suspend () -> Unit = {}) {
    var period by rememberSaveable(saver = PeriodSaver) { mutableStateOf(Period(Mode.DAY, Ledger.lastActiveDay(entries, LocalDate.now()))) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var direction by remember { mutableIntStateOf(1) }
    // The view to go back to when the calendar is closed.
    var beforeCalendar by rememberSaveable { mutableStateOf(Mode.DAY) }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    val regular = remember(entries) { Quick.regularPayees(entries) }
    val matching = remember(entries, query, filter, regular) {
        entries.filter { e ->
            (query.isBlank() || (e.description + " " + e.category + " " + e.account + " " + e.note).contains(query, ignoreCase = true)) &&
                when (filter) {
                    Filter.ALL -> true
                    Filter.DEBITS -> e.pence < 0
                    Filter.CREDITS -> e.pence > 0
                    Filter.REGULAR -> Quick.payeeKey(e.description) in regular
                }
        }
    }
    // Day by day goes from one day with payments to the next, skipping the empty ones between.
    val earlier = remember(matching, period) { if (period.mode == Mode.DAY) Ledger.nextActiveDay(matching, period.anchor, -1) else null }
    val later = remember(matching, period) { if (period.mode == Mode.DAY) Ledger.nextActiveDay(matching, period.anchor, 1) else null }
    val step: (Long) -> Unit = { by ->
        direction = by.toInt()
        if (period.mode != Mode.DAY) period = period.step(by)
        else (if (by < 0) earlier else later)?.let { period = period.copy(anchor = it) }
    }
    // The whole month is on screen in the calendar, so the Add button would cover its last days.
    val calendar = period.mode == Mode.CALENDAR && LocalPageActive.current
    DisposableEffect(calendar) { Ui.hideAdd = calendar; onDispose { Ui.hideAdd = false } }
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val inPeriod = remember(matching, period) { Ledger.within(matching, period.from, period.to) }

    Column(Modifier.fillMaxSize()) {
        // Search and the calendar sit in the top bar while this tab is open.
        BarActions {
            IconButton(onClick = { searching = !searching; if (!searching) query = "" }) { Icon(if (searching) Icons.Rounded.Close else Icons.Rounded.Search, "Search") }
            // Opens the month on the calendar; tapped again, goes back to the list it came from.
            val open = period.mode == Mode.CALENDAR
            IconButton(onClick = {
                direction = 0
                if (open) period = period.copy(mode = beforeCalendar)
                else { beforeCalendar = period.mode; period = Period(Mode.CALENDAR, period.anchor) }
            }) { Icon(Icons.Rounded.CalendarMonth, "Calendar", tint = if (open) Palette.Accent else LocalContentColor.current) }
        }
        AnimatedVisibility(searching) {
            // Filters as you type; the list below follows straight away.
            InputField(query, { query = it }, singleLine = true, placeholder = { Text("Payee, category, account or note") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, shape = androidx.compose.foundation.shape.CircleShape,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
        }
        // The header swipes between periods; the rows below swipe on their own.
        Column(Modifier.swipeToStep(step)) {
            PeriodHeader(period, step, canGoBack = period.mode != Mode.DAY || earlier != null, canGoOn = period.mode != Mode.DAY || later != null)
            Pills(Mode.entries - Mode.CALENDAR, period.mode, { it.label },
                { period = period.copy(mode = it) })
            // The balance is of all the accounts, whatever the search shows, at the end of the period (or today).
            val balanceDay = minOf(period.to, maxOf(LocalDate.now(), entries.maxOfOrNull { it.date } ?: LocalDate.now()))
            val balance = remember(entries, openings, balanceDay) { Ledger.balanceAt(entries, balanceDay, openings) }
            SummaryStrip(Ledger.totals(inPeriod), balance)
        }
        FilterRow(filter) { filter = it }

        AnimatedContent(period, transitionSpec = {
            val sign = if (initialState.mode != targetState.mode) 0 else direction
            (slideInHorizontally(tween(260)) { it / 4 * sign } + fadeIn(tween(260))) togetherWith fadeOut(tween(120))
        }, label = "list", modifier = Modifier.weight(1f)) { p ->
            val list = Ledger.within(matching, p.from, p.to).filter { it.id !in Ui.hidden }
            when {
                entries.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                    Empty(Icons.Rounded.UploadFile, "No transactions yet", "Import a statement PDF from HSBC or Monzo, or add a payment with +.",
                        "Import a statement", onImport)
                }
                // A stretch opens its month on the calendar, where each day can be opened.
                p.mode == Mode.YEAR -> YearList(matching, p.anchor.year) { from, _ -> direction = 0; period = Period(Mode.CALENDAR, from) }
                p.mode == Mode.CALENDAR -> CalendarView(matching, YearMonth.from(p.anchor)) { day -> direction = 0; period = Period(Mode.DAY, day) }
                list.isEmpty() -> if (query.isBlank()) Empty(Icons.Rounded.EventBusy, "Nothing here", "No payments in this period. Swipe or use the arrows.", "Add a payment", onAdd)
                    else Empty(Icons.Rounded.SearchOff, "No matches", "No payments match \"$query\".")
                // Day, Week and Month list their own payments, day by day.
                else -> PullToRefreshBox(refreshing, { scope.launch { refreshing = true; onRefresh(); refreshing = false } }) {
                    DayList(list, showDayHeads = p.mode != Mode.DAY, itemized, onOpen, listOf(
                        BulkAction(Icons.Rounded.Share, "Share", onShare), BulkAction(Icons.Rounded.Delete, "Delete", onDelete)),
                        onDelete = { onDelete(listOf(it.id)) }, onDuplicate = onDuplicate, onCategory = onCategory)
                }
            }
        }
    }
}

@Composable
private fun DayList(list: List<Entry>, showDayHeads: Boolean, itemized: Set<String>, onOpen: (Entry) -> Unit, actions: List<BulkAction>,
                    onDelete: (Entry) -> Unit, onDuplicate: (Entry) -> Unit, onCategory: (Entry) -> Unit) {
    val all = remember(list) { list.map { it.id } }
    val today = LocalDate.now()
    val copy = SwipeAction(Icons.Rounded.ContentCopy, "Copy", Palette.Teal) {}
    val delete = SwipeAction(Icons.Rounded.Delete, "Delete", Palette.Red) {}
    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
        for ((day, items) in Ledger.byDay(list)) {
            // The day stays at the top while its payments scroll under it.
            if (showDayHeads) stickyHeader(key = "h$day") {
                val t = Ledger.totals(items)
                Row(Modifier.fillMaxWidth().background(Palette.Background).padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    MicroHeader(Quick.dayLabel(day, today), Modifier.weight(1f))
                    if (t.income > 0) Text(Money.format(t.income, true), color = Palette.Green, style = MaterialTheme.typography.labelMedium)
                    if (t.income > 0 && t.outcome != 0L) Spacer(Modifier.width(10.dp))
                    if (t.outcome != 0L) Text(Money.format(-t.outcome), color = Palette.Muted, style = MaterialTheme.typography.labelMedium)
                }
            }
            // Long-press a payment to pick it, then more, for sharing or deleting together. Swipe right
            // for a Copy button; left for Delete on one typed in here (statement payments stay). Both ask first.
            items(items, key = { it.id }) { e ->
                Box(Modifier.animateItem()) {
                    SwipeRow(e.id, startAction = SwipeAction(copy.icon, copy.label, copy.color) { onDuplicate(e) },
                        endAction = if (e.typedIn) SwipeAction(delete.icon, delete.label, delete.color) { onDelete(e) } else null) {
                        SelectableRow("payments", e.id, all, actions, onOpen = { onOpen(e) }) {
                            EntryContent(e, e.id in itemized, onBadge = { onCategory(e) })
                        }
                    }
                }
            }
        }
    }
}

/** Which payments the list shows: all, money out, money in, or the ones that come round every month. */
private enum class Filter(val label: String) { ALL("ALL"), DEBITS("DEBITS"), CREDITS("CREDITS"), REGULAR("RECURRING") }

@Composable
private fun FilterRow(chosen: Filter, onPick: (Filter) -> Unit) {
    val haptic = rememberHaptic()
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (f in Filter.entries) FilterChip(f == chosen, { haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick); onPick(f) },
            label = { Text(f.label, style = MaterialTheme.typography.labelSmall) },
            shape = RoundedCornerShape(50),
            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Palette.Platinum, selectedLabelColor = Palette.OnPlatinum,
                containerColor = androidx.compose.ui.graphics.Color.Transparent, labelColor = Palette.Muted),
            border = FilterChipDefaults.filterChipBorder(true, f == chosen, borderColor = Palette.Edge, selectedBorderColor = Palette.EdgeBright))
    }
}

/** The year, month by month, each split into numbered stretches as in the design. */
@Composable
private fun YearList(entries: List<Entry>, year: Int, onPick: (LocalDate, LocalDate) -> Unit) {
    val months = remember(entries, year) { Ledger.months(entries, year) }
    if (months.isEmpty()) { Empty(Icons.Rounded.EventBusy, "Nothing in $year", "Swipe or use the arrows to see another year."); return }
    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
        items(months, key = { it.month.toString() }) { m ->
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.month.month.getDisplayName(TextStyle.FULL, Locale.UK), fontWeight = FontWeight.SemiBold)
                        Text("${m.month.atDay(1).format(DM)} – ${m.month.atEndOfMonth().format(DM)}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Text(Money.format(m.totals.income), color = Palette.Green, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.width(14.dp))
                    Text(Money.format(-m.totals.outcome), color = Palette.Red, style = MaterialTheme.typography.bodyMedium)
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.height(IntrinsicSize.Min)) {
                    // The timeline down the side, as in the design, exactly as tall as the cards.
                    Box(Modifier.padding(start = 6.dp, end = 12.dp).width(2.dp).fillMaxHeight().background(Palette.Line))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (s in m.stretches) Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Card)
                                .clickable { onPick(s.from, s.to) }.padding(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(Modifier.size(34.dp).clip(RoundedCornerShape(8.dp)).border(1.dp, Palette.Line, RoundedCornerShape(8.dp)), Alignment.Center) {
                                Text("${s.number}", fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) {
                                Text("${s.from.format(DM)} – ${s.to.format(DM)}", style = MaterialTheme.typography.bodySmall)
                                Text("${s.count} transactions", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            Text(Money.format(s.income), color = Palette.Green, fontSize = 12.sp)
                            Spacer(Modifier.width(10.dp))
                            Text(Money.format(-s.outcome), color = Palette.Red, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CalendarView(entries: List<Entry>, month: YearMonth, onDay: (LocalDate) -> Unit) {
    val days = remember(entries, month) { Ledger.calendarDays(entries, month) }
    val today = LocalDate.now()
    val blank = month.atDay(1).dayOfWeek.value - 1
    val weeks = (blank + month.lengthOfMonth() + 6) / 7
    BoxWithConstraints(Modifier.fillMaxSize()) {
    // Every week fits on the screen where it can; on a short screen the month scrolls instead.
    val square = ((maxHeight - 46.dp) / weeks).coerceIn(50.dp, 64.dp)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 10.dp)) {
        Row {
            for (d in DayOfWeek.entries) Text(d.getDisplayName(TextStyle.SHORT, Locale.UK), color = Palette.Muted,
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
        for (week in 0 until weeks) Row(Modifier.fillMaxWidth()) {
            for (col in 0..6) {
                val n = week * 7 + col - blank + 1
                Box(Modifier.weight(1f).height(square).padding(2.dp)) {
                    if (n in 1..month.lengthOfMonth()) {
                        val date = month.atDay(n)
                        val t = days[n]
                        Column(
                            Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp))
                                .background(if (date == today) Palette.CardHigh else Palette.Surface)
                                .clickable { onDay(date) }.padding(4.dp),
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("$n", style = MaterialTheme.typography.bodySmall, color = if (date == today) Palette.AccentLight else Palette.Text,
                                    modifier = Modifier.weight(1f))
                                // How many payments, when more than one, so a busy day stands out.
                                if (t != null && t.count > 1) Text("${t.count}", fontSize = 9.sp, color = Palette.Text,
                                    modifier = Modifier.clip(RoundedCornerShape(50)).background(Palette.CardHigh).padding(horizontal = 4.dp))
                            }
                            Spacer(Modifier.weight(1f))
                            if (t != null && t.moneyIn > 0) Text(short(t.moneyIn), color = Palette.Green, fontSize = 9.sp, maxLines = 1)
                            if (t != null && t.moneyOut > 0) Text(short(-t.moneyOut), color = Palette.Red, fontSize = 9.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
    }
}

/** Whole pounds or rupees, to fit a calendar square. */
private fun short(pence: Long): String =
    if (Money.hidden) Money.DOTS.take(3) else app.moneytracker.core.Money.country.short(pence)

val PeriodSaver = androidx.compose.runtime.saveable.Saver<MutableState<Period>, String>(
    save = { "${it.value.mode}|${it.value.anchor}" },
    restore = { s -> s.split("|").let {
        mutableStateOf(Period(Mode.entries.firstOrNull { m -> m.name == it[0] } ?: Mode.DAY, LocalDate.parse(it[1])))
    } },
)
