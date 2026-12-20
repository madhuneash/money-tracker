package app.moneytracker.ui

import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
                       onDelete: (List<String>) -> Unit = {}, onShare: (List<String>) -> Unit = {}, onAdd: () -> Unit = {}) {
    var period by rememberSaveable(saver = PeriodSaver) { mutableStateOf(Period(Mode.DAY, Ledger.lastActiveDay(entries, LocalDate.now()))) }
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var direction by remember { mutableIntStateOf(1) }
    // The view to go back to when the calendar is closed.
    var beforeCalendar by rememberSaveable { mutableStateOf(Mode.DAY) }
    val step: (Long) -> Unit = { by -> direction = by.toInt(); period = period.step(by) }

    val matching = remember(entries, query) {
        if (query.isBlank()) entries
        else entries.filter { (it.description + " " + it.category + " " + it.account + " " + it.note).contains(query, ignoreCase = true) }
    }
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
        PeriodHeader(period, step)
        Pills(Mode.entries - Mode.CALENDAR, period.mode, { it.label },
            { period = period.copy(mode = it) })
        // The balance is of all the accounts, whatever the search shows, at the end of the period (or today).
        val balanceDay = minOf(period.to, maxOf(LocalDate.now(), entries.maxOfOrNull { it.date } ?: LocalDate.now()))
        val balance = remember(entries, openings, balanceDay) { Ledger.balanceAt(entries, balanceDay, openings) }
        SummaryStrip(Ledger.totals(inPeriod), balance)

        AnimatedContent(period, transitionSpec = {
            val sign = if (initialState.mode != targetState.mode) 0 else direction
            (slideInHorizontally(tween(260)) { it / 4 * sign } + fadeIn(tween(260))) togetherWith fadeOut(tween(120))
        }, label = "list", modifier = Modifier.weight(1f).swipeToStep(step)) { p ->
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
                else -> DayList(list, showDayHeads = p.mode != Mode.DAY, itemized, onOpen, listOf(
                    BulkAction(Icons.Rounded.Share, "Share", onShare), BulkAction(Icons.Rounded.Delete, "Delete", onDelete)))
            }
        }
    }
}

@Composable
private fun DayList(list: List<Entry>, showDayHeads: Boolean, itemized: Set<String>, onOpen: (Entry) -> Unit, actions: List<BulkAction>) {
    val all = remember(list) { list.map { it.id } }
    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
        for ((day, items) in Ledger.byDay(list)) {
            if (showDayHeads) item(key = "h$day") {
                val t = Ledger.totals(items)
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp)) {
                    Text(day.format(DAY_HEAD), color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (t.income > 0) Text(Money.format(t.income, true), color = Palette.Green, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(10.dp))
                    if (t.outcome != 0L) Text(Money.format(-t.outcome), color = Palette.Red, style = MaterialTheme.typography.bodySmall)
                }
            }
            // Long-press a payment to pick it, then more, for sharing or deleting together.
            items(items, key = { it.id }) { e ->
                Box(Modifier.animateItem()) {
                    SelectableRow("payments", e.id, all, actions, onOpen = { onOpen(e) }) { EntryContent(e, e.id in itemized) }
                }
            }
        }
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
    Column(Modifier.fillMaxSize().padding(horizontal = 10.dp, vertical = 10.dp)) {
        Row {
            for (d in DayOfWeek.entries) Text(d.getDisplayName(TextStyle.SHORT, Locale.UK), color = Palette.Muted,
                style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(6.dp))
        val cells = blank + month.lengthOfMonth()
        for (week in 0 until (cells + 6) / 7) Row(Modifier.fillMaxWidth()) {
            for (col in 0..6) {
                val n = week * 7 + col - blank + 1
                Box(Modifier.weight(1f).height(64.dp).padding(2.dp)) {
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

/** Whole pounds or rupees, to fit a calendar square. */
private fun short(pence: Long): String = app.moneytracker.core.Money.country.short(pence)

val PeriodSaver = androidx.compose.runtime.saveable.Saver<MutableState<Period>, String>(
    save = { "${it.value.mode}|${it.value.anchor}" },
    restore = { s -> s.split("|").let {
        mutableStateOf(Period(Mode.entries.firstOrNull { m -> m.name == it[0] } ?: Mode.DAY, LocalDate.parse(it[1])))
    } },
)
