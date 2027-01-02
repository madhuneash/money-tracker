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
import androidx.compose.ui.focus.focusRequester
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
                       onDuplicate: (Entry) -> Unit = {}, onCategory: (Entry) -> Unit = {}, onRefresh: suspend () -> Unit = {},
                       accounts: List<Entry> = entries, savingsStart: Long = 0) {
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
            (query.isBlank() || (refundMark(e) + e.description + " " + e.category + " " + e.paidWith + " " + e.note + app.moneytracker.core.Orders.words(e.ordered) +
                " " + Money.plain(kotlin.math.abs(e.pence))).contains(query.trim(), ignoreCase = true)) &&
                when (filter) {
                    Filter.ALL -> true
                    // Savings are neither money spent nor money earned, so they are listed on their own.
                    Filter.DEBITS -> e.pence < 0 && !Ledger.isSaving(e)
                    Filter.CREDITS -> e.pence > 0 && !Ledger.isSaving(e)
                    Filter.SAVINGS -> Ledger.isSaving(e)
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
    // A search looks through every payment there is, whatever period was on screen.
    val everywhere = query.isNotBlank()
    val calendar = period.mode == Mode.CALENDAR && !everywhere && LocalPageActive.current
    LaunchedEffect(period, everywhere) { Ui.readingDown = false }
    DisposableEffect(calendar) { Ui.hideAdd = calendar; onDispose { Ui.hideAdd = false } }
    val scope = rememberCoroutineScope()
    var refreshing by remember { mutableStateOf(false) }
    val inPeriod = remember(matching, period) { Ledger.within(matching, period.from, period.to) }

    // On a phone held sideways the period and filters stand beside the list, which would have no height under them.
    val short = isShort()
    val controls: @Composable () -> Unit = {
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
        val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
        // A tap on Search is a wish to type: the box takes the keyboard straight away.
        LaunchedEffect(searching) { if (searching) { androidx.compose.runtime.withFrameNanos { }; runCatching { searchFocus.requestFocus() } } }
        AnimatedVisibility(searching) {
            // Filters as you type; the list below follows straight away.
            InputField(query, { query = it }, singleLine = true, placeholder = { Text("Search all payments") },
                leadingIcon = { Icon(Icons.Rounded.Search, null) }, shape = androidx.compose.foundation.shape.CircleShape,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).focusRequester(searchFocus))
        }
        // The header swipes between periods; the rows below swipe on their own.
        if (everywhere) Text(if (matching.size == 1) "1 payment found, in all dates" else "${matching.size} payments found, in all dates", color = Palette.Muted,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
        else Column(Modifier.swipeToStep(step)) {
            PeriodHeader(period, step, canGoBack = period.mode != Mode.DAY || earlier != null, canGoOn = period.mode != Mode.DAY || later != null)
            Pills(Mode.entries - Mode.CALENDAR, period.mode, { it.label },
                { period = period.copy(mode = it) })
            // The balance is of all the accounts, whatever the search shows, at the end of the period (or today).
            val balanceDay = minOf(period.to, maxOf(LocalDate.now(), entries.maxOfOrNull { it.date } ?: LocalDate.now()))
            val balance = remember(accounts, openings, balanceDay) { Ledger.balanceAt(accounts, balanceDay, openings) }
            val pot = remember(accounts, balanceDay, savingsStart) { Ledger.savings(accounts, balanceDay, savingsStart) }
            val saves = remember(accounts) { accounts.any(Ledger::isSaving) }
            SummaryStrip(Ledger.totals(inPeriod), balance, if (saves || savingsStart > 0) pot.held else null)
        }
        FilterRow(filter) { filter = it }
    }
    val bulk = listOf(BulkAction(Icons.Rounded.Share, "Share", onShare), BulkAction(Icons.Rounded.Delete, "Delete", onDelete))
    val list: @Composable (Modifier) -> Unit = { place ->
        if (everywhere) Box(place.fillMaxSize()) {
            val found = matching.filter { it.id !in Ui.hidden }
            if (found.isEmpty()) Empty(Icons.Rounded.SearchOff, "No matches", "No payments match \"${query.trim()}\".")
            else DayList(found, showDayHeads = true, itemized, onOpen, bulk, onDelete = { onDelete(listOf(it.id)) }, onDuplicate = onDuplicate, onCategory = onCategory)
        }
        else AnimatedContent(period, transitionSpec = {
            val sign = if (initialState.mode != targetState.mode) 0 else direction
            (slideInHorizontally(tween(260)) { it / 4 * sign } + fadeIn(tween(260))) togetherWith fadeOut(tween(120))
        }, label = "list", modifier = place) { p ->
            val list = Ledger.within(matching, p.from, p.to).filter { it.id !in Ui.hidden }
            when {
                entries.isEmpty() -> Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
                    Empty(Icons.Rounded.UploadFile, "No transactions yet", "Import a statement PDF from your bank, or add a payment with +.",
                        "Import a statement", onImport, short = "Import")
                }
                // A stretch opens its month on the calendar, where each day can be opened.
                p.mode == Mode.YEAR -> YearList(matching, p.anchor.year) { from, _ -> direction = 0; period = Period(Mode.CALENDAR, from) }
                p.mode == Mode.CALENDAR -> CalendarView(matching, YearMonth.from(p.anchor)) { day -> direction = 0; period = Period(Mode.DAY, day) }
                list.isEmpty() -> Empty(Icons.Rounded.EventBusy, "Nothing here", "No payments in this period. Swipe or use the arrows.", "Add a payment", onAdd)
                // Day, Week and Month list their own payments, day by day.
                else -> PullToRefreshBox(refreshing, { scope.launch { refreshing = true; onRefresh(); refreshing = false } }) {
                    DayList(list, showDayHeads = p.mode != Mode.DAY, itemized, onOpen, bulk,
                        onDelete = { onDelete(listOf(it.id)) }, onDuplicate = onDuplicate, onCategory = onCategory)
                }
            }
        }
    }
    if (short) Row(Modifier.fillMaxSize()) {
        Column(Modifier.weight(0.9f).fillMaxHeight().verticalScroll(rememberScrollState())) { controls() }
        list(Modifier.weight(1f).fillMaxHeight())
    } else HeadAndList({ Column { controls() } }, list)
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
                EdgeRow(Modifier.background(Palette.Background).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
                    MicroHeader(Quick.dayLabel(day, today))
                    // Wraps when a day has income, spending and savings and the text is large.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) { if (t.income > 0) Text(Money.format(t.income, true), color = Palette.Green, style = MaterialTheme.typography.labelMedium)
                    if (t.outcome != 0L) Text(Money.format(-t.outcome), color = Palette.Muted, style = MaterialTheme.typography.labelMedium)
                    if (t.saved != 0L) Text(Money.format(-t.saved), color = Palette.Savings, style = MaterialTheme.typography.labelMedium) }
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

/** Which payments the list shows: all, money out, money in, savings, or the ones that come round every month. */
private enum class Filter(val label: String, val short: String, val shortest: String) {
    ALL("ALL", "ALL", "ALL"), DEBITS("DEBITS", "DEBITS", "OUT"), CREDITS("CREDITS", "CREDITS", "IN"),
    SAVINGS("SAVINGS", "SAVINGS", "SAVED"), REGULAR("RECURRING", "REPEAT", "REPEAT")
}

@Composable
private fun FilterRow(chosen: Filter, onPick: (Filter) -> Unit) {
    val haptic = rememberHaptic()
    ChoiceChips(Filter.entries, chosen, listOf({ it.label }, { it.short }, { it.shortest }),
        { haptic(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick); onPick(it) },
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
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
                    // Ends where the amounts in the cards below it end.
                    Box(Modifier.padding(end = 12.dp)) { InOut(m.totals.income, m.totals.outcome, MaterialTheme.typography.labelLarge, m.totals.saved) }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.height(IntrinsicSize.Min)) {
                    // The timeline down the side, as in the design, exactly as tall as the cards.
                    Box(Modifier.padding(start = 6.dp, end = 12.dp).width(2.dp).fillMaxHeight().background(Palette.Line))
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (s in m.stretches) Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Palette.Card)
                                .clickable { onPick(s.from, s.to) }.padding(12.dp),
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
                            InOut(s.income, s.outcome, MaterialTheme.typography.labelMedium, s.saved)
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
    val wide = maxWidth
    // Every week fits on the screen where it can; on a short screen the month scrolls instead.
    // A day with money in, money out and savings needs room for all three.
    val full = days.values.any { it.moneyIn > 0 && it.moneyOut > 0 && it.savings != 0L }
    val least = textColumn(if (full) 72.dp else 50.dp)
    val square = ((maxHeight - 46.dp) / weeks).coerceIn(least, maxOf(least, 88.dp))
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 10.dp)) {
        val names = listOf(TextStyle.SHORT, TextStyle.NARROW).map { long -> DayOfWeek.entries.map { it.getDisplayName(long, Locale.UK) } }
        val fit = rememberEqualFit(names, MaterialTheme.typography.bodySmall, wide - 28.dp, 4.dp)
        Row {
            for (d in names[fit.form]) Text(d, color = Palette.Muted, maxLines = 1, softWrap = false,
                style = MaterialTheme.typography.bodySmall.scaled(fit.scale), textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
        for (week in 0 until weeks) Row(Modifier.fillMaxWidth()) {
            for (col in 0..6) {
                val n = week * 7 + col - blank + 1
                Box(Modifier.weight(1f).height(square).padding(2.dp)) {
                    if (n in 1..month.lengthOfMonth()) {
                        val date = month.atDay(n)
                        val t = days[n]
                        // The day at the top and its money at the foot, both under the weekday's name.
                        Box(
                            Modifier.fillMaxSize().clip(RoundedCornerShape(10.dp))
                                .background(if (date == today) Palette.CardHigh else Palette.Surface)
                                .clickable { onDay(date) }.padding(horizontal = 2.dp, vertical = 5.dp),
                        ) {
                            Text("$n", style = MaterialTheme.typography.labelMedium, color = if (t == null && date != today) Palette.Muted else Palette.Text,
                                modifier = Modifier.align(Alignment.TopCenter))
                            // How many payments, when more than one, so a busy day stands out.
                            if (t != null && t.count > 1 && fit.form == 0) Text("${t.count}", style = Tiny, color = Palette.Muted,
                                modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp))
                            Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                                if (t != null && t.moneyIn > 0) FitText(short(t.moneyIn), brief(t.moneyIn), color = Palette.Green, style = Tiny)
                                if (t != null && t.moneyOut > 0) FitText(short(-t.moneyOut), brief(-t.moneyOut), color = Palette.Red, style = Tiny)
                                if (t != null && t.savings != 0L) FitText(short(t.savings), brief(t.savings), color = Palette.Savings, style = Tiny)
                            }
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

/** Thousands as "£12.8k", for a square too narrow for the whole amount. */
private fun brief(pence: Long): String {
    val whole = kotlin.math.abs(pence) / 100
    if (Money.hidden || whole < 1000) return short(pence)
    val k = if (whole < 100_000) String.format(Locale.UK, "%.1f", whole / 100 / 10.0).removeSuffix(".0") else "${whole / 1000}"
    return (if (pence < 0) "-" else "") + Money.symbol + k + "k"
}

val PeriodSaver = androidx.compose.runtime.saveable.Saver<MutableState<Period>, String>(
    save = { "${it.value.mode}|${it.value.anchor}" },
    restore = { s -> s.split("|").let {
        mutableStateOf(Period(Mode.entries.firstOrNull { m -> m.name == it[0] } ?: Mode.DAY, LocalDate.parse(it[1])))
    } },
)
