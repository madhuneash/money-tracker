package app.moneytracker.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moneytracker.core.*
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

private val DAY = java.time.format.DateTimeFormatter.ofPattern("d MMM", Locale.UK)

private enum class StatsTab(val label: String) { STATS("Spending"), BUDGET("Budget"), GIFTS("Gift cards"), SAVINGS("Savings") }

@Composable
fun StatsScreen(
    entries: List<Entry>, budgets: List<Budget>, categories: List<String>,
    onSetBudget: (String, Long) -> Unit, gifts: @Composable () -> Unit, onOpen: (Entry) -> Unit = {},
    openings: List<app.moneytracker.core.Opening> = emptyList(), parents: Map<String, String> = emptyMap(), shown: List<Entry> = entries,
    savingsStart: Long = 0, onSavingsStart: (Long) -> Unit = {},
    /** How many payments have no category yet, and what opens the page to file them. */
    unsorted: Int = 0, onSort: () -> Unit = {},
    /** Chooses statements to import, offered while there is nothing here yet. */
    onImport: () -> Unit = {},
    /** Something to say above the chart, such as that a backup is due. */
    notice: @Composable () -> Unit = {},
) {
    var tab by rememberSaveable { mutableStateOf(StatsTab.STATS) }
    var month by rememberSaveable { mutableStateOf(Ledger.lastActiveMonth(entries, LocalDate.now()).toString()) }
    val ym = YearMonth.parse(month)
    val step: (Long) -> Unit = { month = ym.plusMonths(it).toString() }
    val inMonth = remember(entries, month) { Ledger.within(entries, ym.atDay(1), ym.atEndOfMonth()) }
    LaunchedEffect(tab, month) { Ui.readingDown = false }

    Column(Modifier.fillMaxSize()) {
        // Spending, Budget, Gift cards and Savings: Material tabs under the title.
        BoxWithConstraints {
        val style = MaterialTheme.typography.titleSmall
        val words = listOf(listOf("Spending", "Budget", "Gift cards", "Savings"), listOf("Spend", "Budget", "Gifts", "Savings"), listOf("Spend", "Budget", "Gifts", "Saved"))
        val fit = rememberEqualFit(words, style, maxWidth, 34.dp)
        SecondaryTabRow(tab.ordinal, containerColor = Palette.Background, contentColor = Palette.Text, divider = { HorizontalDivider(color = Palette.Line) }) {
            for (t in StatsTab.entries) Tab(t == tab, { tab = t }, text = { val shown = words[fit.form][t.ordinal]; Text(shown, Modifier.spoken(shown, t.label), style = style.scaled(fit.scale), maxLines = 1, softWrap = false) },
                selectedContentColor = MaterialTheme.colorScheme.primary, unselectedContentColor = Palette.Muted)
        }
        }
        if (tab == StatsTab.GIFTS) { gifts(); return@Column }
        if (tab == StatsTab.SAVINGS) { SavingsPage(entries, savingsStart, onSavingsStart, onOpen); return@Column }
        PeriodHeader(Period(Mode.CALENDAR, ym.atDay(1)), step)
        val totals = Ledger.totals(inMonth)
        // Money left at the end of each month carries on, until it is spent, saved or sent to India. It
        // starts from the money already in accounts whose statements print their balance.
        val brought = remember(entries, month, openings) { Ledger.broughtForward(entries, ym, openings) }
        val carried = remember(entries, month, openings) { Ledger.balanceAt(entries, ym.atEndOfMonth(), openings) }
        // Money in is income on the bank accounts; money out is everything else that left them this month.
        val moneyIn = Ledger.totals(inMonth.filter(Ledger::inBank)).income
        // Where the carried forward is: money in the bank, less what is owed on credit cards.
        val now = remember(entries, month, openings) { Ledger.standing(entries, ym.atEndOfMonth(), openings) }
        val details = buildList {
            if (now.cards != 0L || now.waiting != 0L) {
                add("In the bank" to Money.format(now.bank))
                if (now.cards != 0L) add((if (now.cards < 0) "Owed on credit cards" else "Credit cards overpaid by") to Money.format(kotlin.math.abs(now.cards)))
                if (now.waiting != 0L) add("Awaiting statement" to Money.format(-now.waiting))
            }
            if (totals.india > 0) add("Sent to India this month" to Money.format(totals.india))
        }
        val warnings = remember(entries, month, budgets) { BudgetCheck.warnings(Ledger.budgetUse(entries, ym, budgets, parents)) }
        // The chart comes first; how the month flows on from the last is at the end of the page.
        // Savings left the accounts too, but were not spent: they have their own line.
        val saved = Ledger.totals(inMonth.filter(Ledger::inBank)).saved
        val foot: @Composable () -> Unit = { MonthFlow(brought, moneyIn, brought + moneyIn - carried - saved, saved, carried, details) }
        val head: @Composable () -> Unit = {
            // Never quite empty: the list would settle past nothing, and hide what comes to be said here later.
            Column(Modifier.fillMaxWidth().heightIn(min = 1.dp)) {
                notice()
                // A reminder when a category has gone over its budget this month; tap to see the budgets.
                if (warnings.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp))
                    .clickable { tab = StatsTab.BUDGET }.background(Palette.Red.copy(alpha = 0.15f)).padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Warning, null, tint = Palette.Red, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(warnings.take(2).joinToString("\n") + if (warnings.size > 2) "\nand ${warnings.size - 2} more" else "",
                        color = Palette.Red, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Box(Modifier.weight(1f).swipeToStep(step).testTag("month swipe")) {
            when (tab) {
                StatsTab.STATS -> Breakdown(head, foot, remember(shown, month) { Ledger.within(shown, ym.atDay(1), ym.atEndOfMonth()) }, ym, onOpen, available = brought + totals.income, parents = parents, unsorted = unsorted, onSort = onSort,
                    onFirst = if (entries.isEmpty()) onImport else null)
                StatsTab.BUDGET -> Budgets(head, foot, entries, ym, budgets, categories, onSetBudget, parents, shown, onOpen)
                StatsTab.GIFTS, StatsTab.SAVINGS -> {}
            }
        }
    }
}

@Composable
private fun Breakdown(head: @Composable () -> Unit, foot: @Composable () -> Unit, inMonth: List<Entry>, month: YearMonth, onOpen: (Entry) -> Unit, available: Long = 0,
                      parents: Map<String, String> = emptyMap(), unsorted: Int = 0, onSort: () -> Unit = {}, onFirst: (() -> Unit)? = null) {
    val shares = remember(inMonth, parents) { Ledger.byCategory(inMonth, parents) }
    var ascending by rememberSaveable { mutableStateOf(false) }
    // Closed again when the month changes.
    val expanded = remember(month) { mutableStateListOf<String>() }
    val total = shares.sumOf { it.pence }
    LazyColumn(Modifier.testTag("spending list"), contentPadding = PaddingValues(bottom = 96.dp)) {
        item { head() }
        item {
            if (onFirst != null) Empty(Icons.Rounded.UploadFile, "Start with a bank statement",
                "Download a statement PDF from your bank's website or app, then import it here. Your spending, income and balance fill in by themselves.",
                "Import your first statement", onFirst, short = "Import a statement")
            else if (shares.isEmpty()) Empty(Icons.Rounded.DonutLarge, "No spending this month", "Swipe sideways to see another month.")
            else Ring(shares, total, month, available)
        }
        if (unsorted > 0) item {
            Nudge(Icons.Rounded.Category, if (unsorted == 1) "1 payment has no category" else "$unsorted payments have no category", "Sort", onClick = onSort)
        }
        if (shares.isNotEmpty()) item {
            Pills(listOf(true, false), ascending, { if (it) "Ascending" else "Descending" }, { ascending = it },
                Modifier.padding(vertical = 8.dp), short = { if (it) "Lowest" else "Highest" })
        }
        items(if (ascending) shares.reversed() else shares, key = { it.name }) { s ->
            val colour = Palette.Slices[shares.indexOf(s).coerceAtMost(Palette.Slices.size - 1)]
            // Every category opens to list its payments, even a single one; tap again to close.
            val open = s.name in expanded
            Column(Modifier.animateContentSize()) {
                Row(Modifier.fillMaxWidth()
                    .clickable { if (open) expanded.remove(s.name) else expanded.add(s.name) }
                    .padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    // One width for every share, so the names beside them start in a line.
                    Text(Money.percent(s.share), color = Color.Black, style = Tiny, fontSize = 11.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        modifier = Modifier.width(textColumn(44.dp)).clip(RoundedCornerShape(50)).background(colour).padding(vertical = 4.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(s.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                        // The count first: a long list of accounts is cut short, never the count.
                        Text("${s.count} " + (if (s.count == 1) "payment" else "payments") + " · " + s.accounts.joinToString(", "), color = Palette.Muted,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(8.dp))
                    Text("-" + Money.format(s.pence), maxLines = 1, softWrap = false, color = Palette.Red, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                    Box(Modifier.width(24.dp), Alignment.CenterEnd) { Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        if (open) "Hide ${s.name} payments" else "Show ${s.name} payments", tint = Palette.Muted,
                        modifier = Modifier.size(20.dp)) }
                }
                // Subcategories (Electricity, Gas... under Bills), each with what it adds up to.
                if (open && s.parts.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(start = 72.dp, end = 40.dp, bottom = 6.dp)) {
                    for (p in s.parts) Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(categoryIcon(p.name), null, tint = Palette.Muted, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (p.name == s.name) "Other ${s.name.lowercase()}" else p.name, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f))
                        Text("-" + Money.format(p.pence), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (open) PaymentLines(remember(inMonth, s.name, parents) { Ledger.paymentsIn(inMonth, s.name, parents) }, onOpen,
                    Modifier.padding(start = 60.dp, end = 28.dp, bottom = 8.dp).clip(RoundedCornerShape(12.dp)).background(Palette.Card), 12.dp)
            }
        }
        item { Spacer(Modifier.height(12.dp)); foot() }
    }
}

/** The payments behind a figure, each opening its details. */
@Composable
private fun PaymentLines(payments: List<Entry>, onOpen: (Entry) -> Unit, modifier: Modifier = Modifier, side: androidx.compose.ui.unit.Dp = 0.dp) {
    Column(modifier.fillMaxWidth()) {
        for (e in payments) Row(Modifier.fillMaxWidth().clickable { onOpen(e) }.padding(horizontal = side, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(e.date.format(DAY), color = Palette.Muted, style = MaterialTheme.typography.bodySmall, maxLines = 1, softWrap = false, modifier = Modifier.width(textColumn(48.dp)))
            Column(Modifier.weight(1f)) {
                Text(e.description, style = MaterialTheme.typography.bodySmall, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                Text(refundMark(e) + e.paidWith, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
            // A refund in the category shows as money back.
            Text(Money.format(e.pence, sign = true), color = if (e.refund != null && e.counted == 0L) Palette.Muted else if (e.pence > 0) Palette.Green else Palette.Text,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The glowing ring from the design, drawn in segments that sweep in. */
@Composable
private fun Ring(shares: List<CategoryShare>, total: Long, month: YearMonth, available: Long = 0) {
    val sweep = remember(shares) { Animatable(0f) }
    LaunchedEffect(shares) { sweep.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) }
    val density = LocalDensity.current
    Box(Modifier.fillMaxWidth().height(290.dp), Alignment.Center) {
        // Soft glow behind the ring (a gradient, so it looks the same on every Android version).
        Box(Modifier.size(260.dp).background(Brush.radialGradient(listOf(Palette.Steel.copy(alpha = if (SchemeIsDark) 0.28f else 0.14f), Color.Transparent))))
        Canvas(Modifier.size(230.dp)) {
            val stroke = with(density) { 18.dp.toPx() }
            val radius = (size.width - stroke) / 2
            // Rounded ends reach past the arc by half the stroke each side; leave room so the gaps show.
            val capDegrees = Math.toDegrees((stroke / 2 / radius).toDouble()).toFloat()
            val gap = 4f
            var start = -90f
            val inset = stroke / 2
            for ((i, s) in shares.withIndex()) {
                val slice = 360f * s.share.toFloat()
                val round = slice > 2 * capDegrees + gap + 1
                val angle = (if (round) slice - 2 * capDegrees - gap else (slice - 1.5f).coerceAtLeast(0.8f)) * sweep.value
                val from = if (round) start + capDegrees + gap / 2 else start + 0.75f
                drawArc(Palette.Slices[i.coerceAtMost(Palette.Slices.size - 1)], from, angle, false,
                    topLeft = Offset(inset, inset), size = Size(size.width - stroke, size.height - stroke),
                    style = Stroke(stroke, cap = if (round) StrokeCap.Round else StrokeCap.Butt))
                start += slice
            }
        }
        // Percentage tags around the ring for the larger slices.
        var start = -90f
        for ((i, s) in shares.withIndex()) {
            val mid = Math.toRadians((start + 180f * s.share).toDouble())
            start += 360f * s.share.toFloat()
            if (s.share < 0.06) continue
            val r = 133
            Text(Money.percent(s.share), style = Tiny, color = Palette.Text,
                modifier = Modifier.offset((r * cos(mid)).dp, (r * sin(mid)).dp).clip(RoundedCornerShape(50))
                    .background(Palette.CardHigh).padding(horizontal = 6.dp, vertical = 2.dp))
        }
        // Inside the ring, whatever the size of the text.
        Column(Modifier.width(176.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            FitText("Spend this ${month.month.getDisplayName(TextStyle.FULL, Locale.UK)}", month.month.getDisplayName(TextStyle.FULL, Locale.UK), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            BoxWithConstraints(contentAlignment = Alignment.Center) {
                val big = MaterialTheme.typography.headlineMedium
                AnimatedMoney(-total, Palette.Text, 26f * rememberEqualFit(listOf(listOf(Money.format(-total))), big, maxWidth, 4.dp).scale)
            }
            // The month flows on from the last: what came in this month plus what was brought forward.
            if (available > 0) FitText("of ${Money.format(available)} available", "of ${Money.format(available)}", color = Palette.Muted,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Budgets(head: @Composable () -> Unit, foot: @Composable () -> Unit, entries: List<Entry>, month: YearMonth, budgets: List<Budget>, categories: List<String>, onSet: (String, Long) -> Unit,
                    parents: Map<String, String> = emptyMap(), shown: List<Entry> = entries, onOpen: (Entry) -> Unit = {}) {
    // The budgets opened to list their payments; closed again when the month changes.
    val expanded = remember(month) { mutableStateListOf<String>() }
    val use = remember(entries, month, budgets, parents) { Ledger.budgetUse(entries, month, budgets, parents) }
    var editing by remember { mutableStateOf<String?>(null) }
    LazyColumn(contentPadding = PaddingValues(bottom = 96.dp)) {
        item { head() }
        if (use.isEmpty()) item { Empty(Icons.Rounded.Savings, "No budgets yet", "Set a monthly limit for a category below.") }
        items(use, key = { it.category }) { (name, spent, budget, last) ->
            val fraction = spent.toFloat() / budget
            val filled by animateFloatAsState(fraction.coerceIn(0f, 1f), tween(700), label = "budget")
            // The bar's colour follows the pace: emerald on pace, silver-blue a little ahead, coral over.
            val pace = remember(spent, budget, month) { Quick.velocity(spent, budget, month, java.time.LocalDate.now()) }
            val target = when (pace.pace) { Quick.Pace.ON_PACE -> Palette.Green; Quick.Pace.A_LITTLE_OVER -> Palette.Steel; Quick.Pace.OVER -> Palette.Red }
            val colour by androidx.compose.animation.animateColorAsState(target, tween(500), label = "pace")
            val expectedShare = (pace.expected.toFloat() / budget).coerceIn(0f, 1f)
            val open = name in expanded
            SectionCard(Modifier.clickable { if (open) expanded.remove(name) else expanded.add(name) }.animateContentSize()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CategoryBadge(name)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(name, fontWeight = FontWeight.SemiBold)
                        Text(if (fraction > 1) "Over by ${Money.format(spent - budget)}" else "${Money.format(budget - spent)} left",
                            color = if (fraction > 1) Palette.Red else Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        if (last != null) Text("Until ${last.month.getDisplayName(TextStyle.SHORT, Locale.UK)} ${last.year}",
                            color = if (last <= month.plusMonths(1)) Palette.Amber else Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(horizontalAlignment = Alignment.End) {
                        Text(Money.format(spent), fontWeight = FontWeight.SemiBold)
                        Text("of ${Money.format(budget)}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (open) "Hide $name budget payments" else "Show $name budget payments",
                        tint = Palette.Muted, modifier = Modifier.padding(start = 4.dp).size(20.dp))
                }
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Palette.CardHigh)) {
                    Box(Modifier.fillMaxWidth(filled).fillMaxHeight().clip(RoundedCornerShape(4.dp)).background(colour))
                    // A thin mark where spending would be at an even pace today.
                    if (expectedShare in 0.01f..0.99f) Box(Modifier.fillMaxWidth(expectedShare).fillMaxHeight()) {
                        Box(Modifier.align(Alignment.CenterEnd).width(2.dp).fillMaxHeight().background(Palette.Platinum))
                    }
                }
                Spacer(Modifier.height(6.dp))
                MicroHeader(when (pace.pace) {
                    Quick.Pace.ON_PACE -> if (pace.difference < 0) "On pace · ${Money.format(-pace.difference)} under" else "On pace"
                    Quick.Pace.A_LITTLE_OVER -> "Ahead of pace by ${Money.format(pace.difference)}"
                    Quick.Pace.OVER -> if (spent > budget) "Over budget" else "Over pace by ${Money.format(pace.difference)}"
                }, color = colour)
                if (open) {
                    HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(top = 10.dp))
                    val payments = remember(shown, name, month, parents) { Ledger.paymentsIn(Ledger.within(shown, month.atDay(1), month.atEndOfMonth()), name, parents) }
                    if (payments.isEmpty()) Text("No payments this month.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
                    else PaymentLines(payments, onOpen)
                    TextLink("Change budget", onClick = { editing = name })
                }
            }
        }
        item {
            val choices = categories.filter { it !in Categories.NOT_SPENDING }
            Text(if (use.isEmpty()) "Add a budget:" else "Tap a budget to see its payments or change it. Add another:", color = Palette.Muted, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(16.dp))
            ChipFlow(Modifier.padding(horizontal = 16.dp)) {
                for (c in choices.filter { c -> use.none { it.category == c } }) AssistChip(onClick = { editing = c }, label = { Text(c) },
                    leadingIcon = { Icon(Icons.Rounded.Add, null, Modifier.size(16.dp)) })
            }
        }
        item { Spacer(Modifier.height(12.dp)); foot() }
    }
    editing?.let { name ->
        AmountDialog("Monthly budget for $name", use.firstOrNull { it.category == name }?.budget ?: 0, onDismiss = { editing = null }) { pence -> onSet(name, pence); editing = null }
    }
}

@Composable
fun AmountDialog(title: String, initial: Long, onDismiss: () -> Unit, onSave: (Long) -> Unit) {
    var text by remember { mutableStateOf(if (initial > 0) Money.plain(initial).removeSuffix(".00") else "") }
    FormSheet(onDismissRequest = onDismiss, title = { Text(title) },
        text = {
            Column {
                InputField(text, { text = Money.typed(text, it) }, singleLine = true,
                    prefix = { Text(app.moneytracker.core.Money.symbol) }, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                Text("0 or empty removes it.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = { PopButton(onClick = { onSave(runCatching { Money.pence(text.ifBlank { "0" }) }.getOrDefault(0)) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Suppress("unused") private val today: LocalDate get() = LocalDate.now()

/**
 * One month as part of a continuous flow: what was in the accounts as it began, plus income, less everything
 * that left them (spending, money sent abroad, gift cards bought) and what moved into savings, is what they
 * hold at its end, which the next month starts from. [saved] is below zero when savings were taken out.
 */
@Composable
private fun MonthFlow(brought: Long, moneyIn: Long, out: Long, saved: Long, carried: Long, details: List<Pair<String, String>>) {
    val available = brought + moneyIn + maxOf(0, -saved)
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).moneyCard().padding(horizontal = 16.dp, vertical = 12.dp)) {
        LedgerLine("Brought forward", Money.format(brought), if (brought < 0) Palette.Red else Palette.Text)
        LedgerLine("In", Money.format(moneyIn, sign = true), Palette.Green)
        LedgerLine("Out", Money.format(-out), Palette.Red)
        if (saved != 0L) LedgerLine(if (saved > 0) "To savings" else "From savings", Money.format(-saved, sign = true), Palette.Savings)
        HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(vertical = 6.dp))
        LedgerLine("Carried forward", Money.format(carried), if (carried < 0) Palette.Red else Palette.Green)
        // How much of the money there was this month went out, and how much is carried on.
        if (available > 0) {
            val spent = (out.toDouble() / available).coerceIn(0.0, 1.0).toFloat()
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(50)).background(Palette.Green.copy(alpha = 0.35f))) {
                val kept = (maxOf(0, saved).toDouble() / available).coerceIn(0.0, 1.0 - spent).toFloat()
                if (spent > 0f) Box(Modifier.fillMaxHeight().weight(spent).background(Palette.Red))
                if (kept > 0f) Box(Modifier.fillMaxHeight().weight(kept).background(Palette.Savings))
                if (1f - spent - kept > 0.001f) Spacer(Modifier.weight(1f - spent - kept))
            }
            Spacer(Modifier.height(6.dp))
            Text("${Money.percent(spent.toDouble())} of ${Money.format(available)} went out" + if (saved > 0) ", ${Money.percent(saved.toDouble() / available)} to savings" else "",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
        if (details.isNotEmpty()) {
            HorizontalDivider(color = Palette.Line, modifier = Modifier.padding(top = 10.dp, bottom = 6.dp))
            for ((label, amount) in details) LedgerLine(label, amount, strong = false)
        }
    }
}

/** What is in savings now, what went in and came out, and every payment behind it, month by month. */
@Composable
private fun StartingSavings(start: Long, onClose: () -> Unit, onStart: (Long) -> Unit) {
    var text by remember { mutableStateOf("") }
    FormSheet(onDismissRequest = onClose, title = { Text("Starting amount") },
        text = {
            Column {
                Text("Optional. Only for savings you already had before your first statement here. Everything since is added up from your statements.",
                    style = MaterialTheme.typography.bodyMedium)
                InputField(text, { text = Money.typed(text, it, 12) }, singleLine = true, label = { Text("Savings you already had") }, prefix = { Text(Money.symbol) },
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp).testTag("Starting amount"),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
                if (start > 0) EdgeRow(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    Text("Now " + Money.format(start), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    TextLink("Remove it", onClick = { onStart(0); onClose() })
                } else Text("Leave this out if your statements cover all your savings.", color = Palette.Muted,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
        },
        confirmButton = { PopButton(onClick = { onStart(Money.pence(text)); onClose() }, enabled = text.any { it in '1'..'9' }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onClose) { Text("Cancel") } })
}

@Composable
private fun SavingsPage(entries: List<Entry>, start: Long, onStart: (Long) -> Unit, onOpen: (Entry) -> Unit) {
    val pot = remember(entries, start) { Ledger.savings(entries, start = start) }
    var asking by remember { mutableStateOf(false) }
    if (asking) StartingSavings(start, { asking = false }, onStart)
    val months = remember(pot) { pot.payments.groupBy { YearMonth.from(it.date) }.toList() }
    LazyColumn(Modifier.testTag("savings list"), contentPadding = PaddingValues(bottom = 96.dp)) {
        if (pot.payments.isEmpty() && start == 0L) item {
            Empty(Icons.Rounded.Savings, "No savings yet", "Open a payment to your savings account and choose the Savings category. It is then added up here.")
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), Alignment.Center) { TextLink("I already have savings", onClick = { asking = true }) }
        } else item {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).moneyCard().padding(16.dp)) {
                MicroHeader("Current savings", color = Palette.Savings)
                Spacer(Modifier.height(4.dp))
                FitText(Money.format(pot.held), Money.format(pot.held), color = Palette.Savings, style = MaterialTheme.typography.displaySmall)
                Spacer(Modifier.height(8.dp))
                if (start > 0) LedgerLine("Already had", Money.format(start), Palette.Savings)
                LedgerLine("Put in", Money.format(pot.putIn, sign = true), Palette.Savings)
                LedgerLine("Taken out", Money.format(-pot.takenOut), Palette.Text)
                Text("Added up from the payments in your statements that are in the Savings category" +
                    (if (start > 0) ", and the starting amount you added." else ".") + " Interest is not included.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                TextLink(if (start > 0) "Change starting amount" else "Add a starting amount (optional)", onClick = { asking = true }, modifier = Modifier.padding(top = 4.dp))
            }
        }
        for ((month, payments) in months) {
            item(key = "m$month") {
                val net = -payments.sumOf { it.pence }
                EdgeRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp)) {
                    MicroHeader(month.month.getDisplayName(TextStyle.FULL, Locale.UK) + " " + month.year)
                    Text(Money.format(net, sign = true), color = Palette.Savings, style = MaterialTheme.typography.labelMedium)
                }
            }
            items(payments, key = { it.id }) { e ->
                Row(Modifier.fillMaxWidth().clickable { onOpen(e) }.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    CategoryBadge(e.category)
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(e.note.ifBlank { e.description }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Text((if (e.pence < 0) "Put in" else "Taken out") + " · " + e.date.format(DAY) + " · " + e.account, color = Palette.Muted,
                            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Spacer(Modifier.width(12.dp))
                    // Seen from the savings: a payment into them adds.
                    Text(Money.format(-e.pence, sign = true), color = if (e.pence < 0) Palette.Savings else Palette.Text, maxLines = 1, softWrap = false,
                        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
