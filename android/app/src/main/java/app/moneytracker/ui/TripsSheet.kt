package app.moneytracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CardTravel
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moneytracker.core.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("d MMM", Locale.UK)
private val FULL = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)
private val AMOUNTS = KeyboardOptions(keyboardType = KeyboardType.Decimal)

/** The currency and rate used last, "EUR 1.17". */
const val TRIP_RATE = "trip.rate"

private fun Trip.dates() = first.format(if (first.year == last.year) DAY else FULL) + " to " + last.format(FULL)

/** What the trips' page can change. */
class TripActions(
    val onSave: (Trip) -> Boolean = { true }, val onRemove: (String) -> Unit = {},
    /** Puts payments on a trip, or on none (""). */
    val onSet: (List<String>, String) -> Unit = { _, _ -> },
    /** The last of them is the rate, offered again next time. */
    val onSpend: (Trip, LocalDate, String, Long, String, Foreign?, String) -> Boolean = { _, _, _, _, _, _, _ -> true },
    val onOpen: (Entry) -> Unit = {},
)

/** Green, then amber from nine tenths of the budget, then red. */
@Composable
private fun Used(spent: Long, budget: Long) {
    val colour = if (spent > budget) Palette.Red else if (spent * 10 >= budget * 9) Palette.Amber else Palette.Green
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(Palette.CardHigh)) {
        Box(Modifier.fillMaxWidth((spent.toFloat() / budget).coerceIn(0f, 1f)).fillMaxHeight().background(colour))
    }
}

private fun left(spent: Long, budget: Long) = if (spent > budget) "Over by ${Money.format(spent - budget)}" else
    (if (spent * 10 >= budget * 9) "Nearly used up: " else "") + "${Money.format(budget - spent)} left"

/** One line on Stats: the trip you are on, or the last one, and the way to them all. */
@Composable
fun TripsLine(trips: List<TripView>, today: LocalDate, onClick: () -> Unit) {
    val now = trips.firstOrNull { today in it.trip }
    Nudge(Icons.Rounded.CardTravel, when {
        now == null -> if (trips.isEmpty()) "Track what a holiday costs" else if (trips.size == 1) "1 trip" else "${trips.size} trips"
        now.trip.budget > 0 -> "${now.trip.name}: ${left(now.spent, now.trip.budget)}"
        else -> "${now.trip.name}: ${Money.format(now.spent)} spent"
    }, "Trips", onClick)
}

/** Every trip, or one ([at], its id) with its budget, kinds and payments. */
@Composable
fun TripsSheet(trips: List<TripView>, at: String, onAt: (String) -> Unit, onDismiss: () -> Unit, actions: TripActions, home: Country = Country.UK,
               lastRate: Pair<String, String> = "" to "") {
    var editing by remember { mutableStateOf<Trip?>(null) }
    var spending by remember { mutableStateOf<Trip?>(null) }
    var removing by remember { mutableStateOf<Trip?>(null) }
    val view = trips.firstOrNull { it.trip.id == at }
    // One sheet at a time: with two open, Back did not always reach the one on top.
    when {
        editing != null -> TripForm(editing!!, { editing = null }) { if (actions.onSave(it)) editing = null }
        spending != null -> SpendForm(spending!!, home, lastRate, { spending = null }) { day, payee, pence, kind, foreign, rate ->
            if (actions.onSpend(spending!!, day, payee, pence, kind, foreign, rate)) spending = null
        }
        removing != null -> FormSheet({ removing = null }, title = { Text("Remove this trip?") }, text = { Text("${removing!!.name} goes. Its payments stay.") },
            confirmButton = { TextButton({ actions.onRemove(removing!!.id); removing = null; onAt("") }) { Text("Yes, remove", color = Palette.Red) } },
            dismissButton = { TextButton({ removing = null }) { Text("Cancel") } })
        else -> TypingSheet(if (view != null) ({ onAt("") }) else onDismiss) {
            LazyColumn(Modifier.testTag("trips list"), contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 28.dp)) {
                if (view != null) trip(view, actions, { editing = view.trip }, { spending = view.trip }, { removing = view.trip })
                else {
                    item {
                        MicroHeader("Trips")
                        Text(if (trips.isEmpty()) "See what a holiday cost, and what is left of its budget" else "Tap a trip to see what it cost",
                            style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
                    }
                    items(trips, key = { it.trip.id }) { t ->
                        Column(Modifier.fillMaxWidth().clickable { onAt(t.trip.id) }.padding(vertical = 12.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(t.trip.name, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(t.trip.dates(), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                                }
                                Spacer(Modifier.width(12.dp))
                                Text(Money.format(t.spent), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                                Icon(Icons.Rounded.ChevronRight, null, tint = Palette.Muted, modifier = Modifier.padding(start = 4.dp).size(20.dp))
                            }
                            if (t.trip.budget > 0) { Used(t.spent, t.trip.budget); Text(left(t.spent, t.trip.budget), color = if (t.spent > t.trip.budget) Palette.Red else Palette.Muted, style = MaterialTheme.typography.bodySmall) }
                        }
                    }
                    item {
                        PopButton({ editing = LocalDate.now().let { Trip("", "", it, it.plusDays(7)) } }, Modifier.padding(top = 12.dp)) {
                            Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); ButtonText("Add a trip")
                        }
                    }
                }
            }
        }
    }
}

private fun LazyListScope.trip(t: TripView, actions: TripActions, onEdit: () -> Unit, onSpend: () -> Unit, onRemove: () -> Unit) {
    val budget = t.trip.budget
    item {
        MicroHeader(t.trip.dates())
        Text(t.trip.name, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 4.dp))
        FitText(Money.format(t.spent), style = MaterialTheme.typography.displaySmall, align = Alignment.CenterStart)
        if (budget > 0) {
            Used(t.spent, budget)
            EdgeRow {
                Text(left(t.spent, budget), color = if (t.spent > budget) Palette.Red else Palette.Text, style = MaterialTheme.typography.bodyMedium)
                Text("of ${Money.format(budget)}", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (t.cashTwice) Text("Cash you took out and cash payments you typed in are both counted. Take one of them off the trip.",
            color = Palette.Amber, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        FlowRow(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PopButton(onSpend) { Icon(Icons.Rounded.Add, null, Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); ButtonText("Add spending", "Spending") }
            GhostButton(onEdit) { ButtonText("Edit") }
        }
        MicroHeader("What it went on", Modifier.padding(top = 20.dp, bottom = 4.dp))
    }
    items(t.kinds.filter { it.payments > 0 || it.limit > 0 }, key = { "kind " + it.key }) { k ->
        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            EdgeRow { Text(k.name); Text(Money.format(k.pence), fontWeight = FontWeight.SemiBold) }
            if (k.limit > 0) { Used(k.pence, k.limit); Text(left(k.pence, k.limit) + " of ${Money.format(k.limit)}".takeIf { k.pence <= k.limit }.orEmpty(),
                color = if (k.pence > k.limit) Palette.Red else Palette.Muted, style = MaterialTheme.typography.bodySmall) }
        }
    }
    if (t.payments.isEmpty()) item { Text("Nothing yet. Card payments made abroad in these dates are added by themselves.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall) }
    if (t.maybe.isNotEmpty()) {
        item {
            MicroHeader("Is this part of the trip?", Modifier.padding(top = 20.dp))
            Text("Paid at home in these dates, so not counted.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
        items(t.maybe, key = { "maybe " + it.entry.id }) { p ->
            Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
                Payment(p) { actions.onOpen(p.entry) }
                Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                    TextLink("Add to trip", { actions.onSet(listOf(p.entry.id), t.trip.id) }, color = Palette.AccentLight)
                    TextLink("Not this", { actions.onSet(listOf(p.entry.id), "") }, color = Palette.Muted)
                }
            }
        }
        if (t.maybe.size > 1) item { TextLink("None of these", { actions.onSet(t.maybe.map { it.entry.id }, "") }, Modifier.padding(top = 4.dp)) }
    }
    if (t.payments.isNotEmpty()) {
        item { MicroHeader("Payments", Modifier.padding(top = 20.dp)); Text("Tap one to change what it was for, or take it off.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall) }
        items(t.payments, key = { it.entry.id }) { p -> Payment(p, Modifier.padding(vertical = 8.dp)) { actions.onOpen(p.entry) } }
    }
    item {
        Text("Paid for a flight or hotel earlier? Open that payment in Transactions and switch on Part of a trip.", color = Palette.Muted,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 16.dp))
        TextLink("Remove this trip", onRemove, Modifier.padding(top = 8.dp), color = Palette.Red)
    }
}

@Composable
private fun Payment(p: TripPayment, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).then(modifier), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(p.entry.note.ifBlank { p.entry.description }, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
            Text(Trips.names(p.kind) + " · " + p.entry.date.format(DAY), maxLines = 1, overflow = TextOverflow.Ellipsis, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.End) {
            Text(Money.format(-p.entry.counted), maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodyMedium)
            if (p.foreign != null && !Money.hidden) Text(p.foreign.toString(), maxLines = 1, softWrap = false, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** The kinds as chips, all of them on screen. */
@Composable
private fun Kinds(chosen: String, onPick: (String) -> Unit) = ChipFlow {
    for ((key, name) in Trips.KINDS) FilterChip(key == chosen, { onPick(key) }, { ChipText(name) })
}

@Composable
private fun DayLink(label: String, day: LocalDate, onPick: (LocalDate) -> Unit) {
    var picking by remember { mutableStateOf(false) }
    TextLink("$label ${day.format(FULL)}", { picking = true }, icon = Icons.Rounded.CalendarMonth)
    if (picking) DateDialog(day, { picking = false }, past = false) { picking = false; onPick(it) }
}

private fun pence(text: String) = runCatching { Money.pence(text.ifBlank { "0" }) }.getOrDefault(0)
private fun shown(pence: Long) = if (pence > 0) Money.plain(pence).removeSuffix(".00") else ""

@Composable
private fun TripForm(t: Trip, onClose: () -> Unit, onSave: (Trip) -> Unit) {
    var name by remember { mutableStateOf(t.name) }
    var first by remember { mutableStateOf(t.first) }
    var last by remember { mutableStateOf(t.last) }
    var budget by remember { mutableStateOf(shown(t.budget)) }
    val before = remember { if (t.limits.isEmpty()) emptyMap() else t.limits.split(',').associate { it.substringBefore(':') to it.substringAfter(':').toLong() } }
    val limits = remember { mutableStateMapOf<String, String>().apply { before.forEach { (k, v) -> put(k, shown(v)) } } }
    var more by remember { mutableStateOf(before.isNotEmpty()) }
    FormSheet(onClose, title = { Text(if (t.id.isEmpty()) "Add a trip" else "Change this trip") }, text = {
        Column {
            InputField(name, { name = it.take(40) }, Modifier.fillMaxWidth().testTag("trip name"), label = { Text("Name") }, placeholder = { Text("e.g. Goa 2027") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            DayLink("From", first) { d -> last = maxOf(last, d); first = d }
            DayLink("To", last) { d -> first = minOf(first, d); last = d }
            InputField(budget, { budget = Money.typed(budget, it) }, Modifier.fillMaxWidth().testTag("trip budget"), label = { Text("Budget (optional)") }, prefix = { Text(Money.symbol) },
                singleLine = true, keyboardOptions = AMOUNTS)
            Text("For the whole trip, with bookings paid earlier. Your monthly budgets don't change.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            if (!more) TextLink("Set limits for hotels, food...", { more = true }) else for ((key, label) in Trips.KINDS) {
                Spacer(Modifier.height(8.dp))
                val v = limits[key].orEmpty()
                InputField(v, { limits[key] = Money.typed(v, it) }, Modifier.fillMaxWidth(), label = { Text("$label limit") }, prefix = { Text(Money.symbol) }, singleLine = true, keyboardOptions = AMOUNTS)
            }
        }
    }, confirmButton = {
        PopButton({
            onSave(t.copy(name = name, first = first, last = last, budget = pence(budget),
                limits = Trips.KINDS.keys.map { it to pence(limits[it].orEmpty()) }.filter { it.second > 0 }.joinToString(",") { "${it.first}:${it.second}" }))
        }, enabled = name.isNotBlank()) { ButtonText("Save trip", "Save") }
    }, dismissButton = { TextButton(onClose) { Text("Cancel") } })
}

/** Something bought on a trip, in its own currency and turned into yours at the rate given, or straight in yours. */
@Composable
private fun SpendForm(t: Trip, home: Country, lastRate: Pair<String, String>, onClose: () -> Unit, onSave: (LocalDate, String, Long, String, Foreign?, String) -> Unit) {
    var payee by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf(lastRate.first) }
    var rate by remember { mutableStateOf(lastRate.second) }
    var kind by remember { mutableStateOf<String?>(null) }
    var day by remember { mutableStateOf(LocalDate.now().coerceIn(t.first, t.last)) }
    val abroad = currency.isNotBlank() && currency != home.currency
    val cost = if (abroad) currency.length.takeIf { it == 3 }?.let { Trips.converted(amount, rate) } else pence(amount).takeIf { it > 0 }
    val what = kind ?: Trips.guess(payee, "")
    FormSheet(onClose, title = { Text("Add spending") }, text = {
        Column {
            InputField(payee, { payee = it.take(60) }, Modifier.fillMaxWidth().testTag("trip payee"), label = { Text("What or where") }, singleLine = true)
            Spacer(Modifier.height(8.dp))
            InputField(amount, { amount = Money.typed(amount, it) }, Modifier.fillMaxWidth().testTag("trip amount"), label = { Text("Amount") }, singleLine = true, keyboardOptions = AMOUNTS)
            Spacer(Modifier.height(8.dp))
            InputField(currency, { currency = it.uppercase(Locale.UK).filter { c -> c in 'A'..'Z' }.take(3) }, Modifier.fillMaxWidth().testTag("trip currency"),
                label = { Text("Currency") }, placeholder = { Text(home.currency) }, singleLine = true)
            if (abroad) {
                Spacer(Modifier.height(8.dp))
                // Not Money.typed: a rate can have more than two decimals.
                InputField(rate, { v -> if (v.count { it == '.' } <= 1 && v.length <= 12 && v.all { it.isDigit() || it == '.' }) rate = v }, Modifier.fillMaxWidth().testTag("trip rate"),
                    label = { Text("$currency for ${Money.symbol}1") }, singleLine = true, keyboardOptions = AMOUNTS)
                Text(cost?.let { "= ${Money.format(it)}" } ?: "Enter the rate you got, such as 1.17.", color = if (cost == null) Palette.Muted else Palette.Text,
                    style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 6.dp))
            }
            DayLink("On", day) { day = it }
            MicroHeader("What it was for", Modifier.padding(top = 8.dp, bottom = 4.dp))
            Kinds(what) { kind = it }
            Text("Saved as a cash payment. Card payments come from your statement.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }
    }, confirmButton = {
        PopButton({ onSave(day, payee.trim(), cost!!, what, if (abroad) Foreign(currency, pence(amount)) else null, rate) }, enabled = cost != null) { ButtonText("Save") }
    }, dismissButton = { TextButton(onClose) { Text("Cancel") } })
}

/** On a payment: whether it is part of a trip, which one, and what it was for. It changes only this payment. */
@Composable
fun TripChoiceRows(entry: Entry, trips: List<TripView>, onSet: (String, String) -> Unit) {
    val on = trips.firstOrNull { t -> t.payments.any { it.entry.id == entry.id } }
    val now = on?.payments?.first { it.entry.id == entry.id }
    // The trip it falls in, or the nearest one that starts after it: flights are paid for first.
    val likely = remember(trips, entry) {
        trips.firstOrNull { entry.date in it.trip } ?: trips.filter { it.trip.first > entry.date }.minByOrNull { it.trip.first } ?: trips.first()
    }
    val flip = { onSet(if (on == null) likely.trip.id else "", "") }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).clickable(onClick = flip), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Part of a trip", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text((on ?: likely).trip.name + if (now?.foreign != null && !Money.hidden) " · ${now.foreign}" else "", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Switch(on != null, { flip() }, Modifier.testTag("trip switch"))
    }
    if (on == null || now == null) return
    if (trips.size > 1) ChipFlow { for (t in trips) FilterChip(t === on, { onSet(t.trip.id, if (now.guessed) "" else now.kind) }, { ChipText(t.trip.name) }) }
    MicroHeader("What it was for", Modifier.padding(top = 8.dp, bottom = 4.dp))
    val split = ':' in now.kind
    val cost = -now.entry.pence // what this payment itself was, without a gift card's part of the bill
    var parting by remember(now.kind) { mutableStateOf(false) }
    if (split) for ((key, part) in Trips.parts(now.kind, cost)) LedgerLine(Trips.KINDS.getValue(key), Money.format(part))
    if (split) TextLink("Make it all one thing", { onSet(on.trip.id, "") })
    else if (parting) LedgerLine(Trips.names(now.kind), Money.format(cost))
    else {
        Kinds(now.kind) { onSet(on.trip.id, it) }
        if (cost > 0) TextLink("Part of it was something else", { parting = true })
    }
    if (parting) {
        var part by remember { mutableStateOf("") }
        val some = pence(part)
        // Above the box: what is below it ends up under the keyboard.
        Text("Type how much was for something else, then tap what.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        ChipFlow {
            for ((key, name) in Trips.KINDS) if (key != now.kind)
                FilterChip(false, { onSet(on.trip.id, "${now.kind}:${cost - some},$key:$some") }, { ChipText(name) }, enabled = some in 1 until cost)
        }
        InputField(part, { part = Money.typed(part, it) }, Modifier.fillMaxWidth().testTag("trip part"), label = { Text("The other part") },
            prefix = { Text(Money.symbol) }, singleLine = true, keyboardOptions = AMOUNTS)
        TextLink("Don't split it", { parting = false })
    }
}
