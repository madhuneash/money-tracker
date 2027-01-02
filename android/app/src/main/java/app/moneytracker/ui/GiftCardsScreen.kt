package app.moneytracker.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.moneytracker.Session
import app.moneytracker.core.CardKind
import app.moneytracker.core.Entry
import app.moneytracker.core.GiftBack
import app.moneytracker.core.GiftCard
import app.moneytracker.core.GiftCards
import app.moneytracker.core.Money
import kotlinx.coroutines.launch
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)

/**
 * Gift cards as the laptop keeps them, from the last sync. Here you can name a card and say which card
 * paid for a gift card payment; the laptop makes those changes at the next sync and works out the costs.
 */
@Composable
fun GiftCardsPanel(session: Session, sync: suspend () -> String?) {
    val scope = rememberCoroutineScope()
    var version by remember { mutableIntStateOf(0) } // read again after each change
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<GiftCard?>(null) }
    var linking by remember { mutableStateOf<Entry?>(null) }
    var notGift by remember { mutableStateOf<GiftCard?>(null) }
    var closing by remember { mutableStateOf(false) }
    var returning by remember { mutableStateOf<GiftCard?>(null) }
    var showDone by remember { mutableStateOf(false) }
    val repo = session.repo
    val paired = remember(version) { app.moneytracker.ui.laptop.isPaired(session) }
    val cards = remember(session.entries, version, repo) { runCatching { repo?.giftCards() }.getOrNull() ?: emptyList() }
    val waiting = remember(cards, session.entries) { GiftCards.unlinked(cards, session.entries) }
    val received = remember(cards, session.entries) { GiftBack.received(session.entries, cards) }
    // Money received that is exactly what one or more cards cost, by payment, for you to confirm.
    val likely = remember(cards, received) {
        val not = runCatching { repo?.notCardBacks() }.getOrNull() ?: emptySet()
        GiftBack.likely(GiftBack.open(cards), received.filter { it.id !in not }).entries.groupBy({ it.value }, { e -> cards.first { it.id == e.key } })
    }
    val queued = remember(version, repo, session.entries) { runCatching { repo?.giftActions()?.size }.getOrNull() ?: 0 }

    fun change(work: () -> Unit) {
        status = runCatching { work(); session.reload(); version++; if (paired) "Saved. It reaches the laptop at the next sync." else "Saved." }
            .getOrElse { it.message ?: "That could not be changed." }
    }

    LazyColumn(contentPadding = PaddingValues(top = 6.dp, bottom = 96.dp)) {
        // All cards against everything paid with them: which card paid what makes no difference here.
        if (cards.isNotEmpty() || waiting.isNotEmpty()) item {
            val left = remember(cards, waiting) { CardKind.entries.associateWith { k -> GiftCards.tally(cards.filter { it.group == k }, waiting.filter { GiftCards.kindOf(it) == k }) } }
            val t = left.values.reduce { a, b -> a + b }
            SectionCard {
                TallyRow(if (t.count == 1) "1 gift card bought, worth" else "${t.count} gift cards bought, worth", Money.format(t.worth))
                TallyRow("Paid by gift card", "-" + Money.format(t.spent))
                if (t.gone > 0) TallyRow("Marked as used up", "-" + Money.format(t.gone))
                if (t.back > 0) TallyRow("Passed on, paid back", "-" + Money.format(t.back))
                HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Palette.Line)
                TallyRow(if (t.left < 0) "Spent beyond the cards here" else "Left on your cards", Money.format(kotlin.math.abs(t.left)), bold = true)
                for ((k, own) in left) if (own.count > 0 || own.spent > 0)
                    TallyRow(k.words[0] + if (own.left < 0) ", overspent" else "", Money.format(kotlin.math.abs(own.left)))
                Text("The cards cost you ${Money.format(t.paid)}.", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                if (cards.any { it.left > 0 }) TextLink("Mark old cards as used up", onClick = { closing = true })
            }
        }
        if (!paired && status.isNotEmpty()) item { Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) }
        if (paired) item {
            SectionCard {
                Text("Kept by your laptop and copied here at each sync. Names and links you set here are sent at the next sync.",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                    Text(if (queued > 0) "$queued changes waiting to sync" else "Nothing waiting to sync",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    TextLink("Sync now", enabled = !busy, onClick = {
                        scope.launch { busy = true; status = sync() ?: "Synced."; version++; busy = false }
                    })
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 6.dp))
                if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 6.dp))
            }
        }
        if (likely.isNotEmpty()) {
            item { SectionHead("Did a friend pay you back?") }
            item { Text("Money you received that is exactly what one or more cards cost you. Say yes and those cards no longer count as yours to spend.",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp)) }
            items(likely.entries.toList(), key = { "b" + it.key }) { (id, own) ->
                val p = session.entries.firstOrNull { it.id == id } ?: return@items
                SectionCard {
                    Row(verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(p.description, fontWeight = FontWeight.Medium)
                            Text(p.date.format(DAY), color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(Modifier.width(12.dp))
                        Text(Money.format(own.sumOf { it.paid }), color = Palette.Green, fontWeight = FontWeight.SemiBold, maxLines = 1)
                    }
                    Text((if (own.size == 1) "For the card bought " else "For ${own.size} cards bought ") + own.joinToString(" and ") { it.date.format(DAY) },
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
                    EdgeRow {
                        TextLink("Yes, paid back", onClick = { change { repo?.setCardsBack(own.map { it.id }, id) } })
                        TextLink("No", onClick = { change { repo?.notCardBack(id) } }, color = Palette.Muted)
                    }
                }
            }
        }
        if (waiting.isNotEmpty()) {
            item { SectionHead("Card not known (optional)") }
            item { Text("Already counted above. Link one to its card if you want to.", color = Palette.Muted,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp)) }
            items(waiting, key = { "w" + it.id }) { p ->
                Row(Modifier.fillMaxWidth().clickable { linking = p }.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.Top) {
                    Column(Modifier.weight(1f)) {
                        Text(p.description, fontWeight = FontWeight.Medium)
                        Text(p.date.format(DAY) + " · " + p.category, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(Money.format(-p.pence), fontWeight = FontWeight.SemiBold)
                        TextLink("Link", onClick = { linking = p }, minHeight = 20.dp) // the whole row opens it too
                    }
                }
            }
        }
        if (cards.isEmpty()) item {
            Empty(Icons.Rounded.CardGiftcard, "No gift cards here yet",
                "A payment for a gift card shows here by itself when its name says so. For any other, open the payment and turn on \"This is a gift card\".")
        }
        val cardRow: @Composable (GiftCard) -> Unit = { c ->
            CardRow(c, onRename = { renaming = c }, onNotGift = { notGift = c }, onUnlink = { id -> change { repo?.unlinkGiftPayment(id) } },
                onUsed = { change { repo?.setCardsUsed(listOf(c.id), if (c.closed == null) java.time.LocalDate.now() else null) } },
                onBack = { if (c.back != null) change { repo?.setCardsBack(listOf(c.id), null) } else returning = c })
        }
        for (kind in CardKind.entries) {
            val mine = cards.filter { it.group == kind && !it.done }
            if (mine.isEmpty()) continue
            item(key = kind.key) { SectionHead("Your cards: ${kind.words[0]}") }
            items(mine, key = { "c" + it.id }) { cardRow(it) }
        }
        // Out of the way, but there to be put back.
        val done = cards.filter { it.done }
        val used = done.filter { it.back == null }
        if (done.isNotEmpty()) {
            item(key = "used up") {
                EdgeRow(Modifier.padding(horizontal = 16.dp, vertical = 6.dp)) {
                    TextLink(if (used.size == done.size) "${done.size} used up" else "${done.size} used up or paid back", onClick = { showDone = !showDone },
                        trailing = if (showDone) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore)
                    if (showDone && used.isNotEmpty()) TextLink("Put all back", onClick = { change { repo?.setCardsUsed(used.map { it.id }, null) } }, color = Palette.Muted)
                }
            }
            if (showDone) items(done, key = { "c" + it.id }) { cardRow(it) }
        }
    }

    if (closing) {
        var first by remember { mutableStateOf(java.time.LocalDate.now().withDayOfMonth(1)) }
        val old = remember(first, cards) { GiftCards.old(cards, first) }
        FormSheet(onDismissRequest = { closing = false },
            title = { Text("Mark old cards as used up") },
            text = {
                Column {
                    Text("Cards bought before", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { first = first.minusMonths(1) }) { Icon(Icons.Rounded.ChevronLeft, "Earlier") }
                        FitText(first.format(DAY), modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        IconButton(enabled = first.isBefore(java.time.LocalDate.now().withDayOfMonth(1)), onClick = { first = first.plusMonths(1) }) { Icon(Icons.Rounded.ChevronRight, "Later") }
                    }
                    Text(when (old.size) {
                        0 -> "No cards from before then have anything left."
                        1 -> "1 card with ${Money.format(old[0].left)} left on it."
                        else -> "${old.size} cards with ${Money.format(old.sumOf { it.left })} left on them."
                    }, fontWeight = FontWeight.Medium, modifier = Modifier.padding(top = 8.dp))
                    Text("Nothing is added to your spending. Bills from before then can still be put on them, and you can put the cards back.",
                        color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { PopButton(enabled = old.isNotEmpty(), onClick = {
                change { repo?.setCardsUsed(old.map { it.id }, first.minusDays(1)) }
                closing = false
            }) { ButtonText("Mark as used up", "Used up") } },
            dismissButton = { TextButton(onClick = { closing = false }) { Text("Cancel") } })
    }

    returning?.let { c ->
        val byId = remember(session.entries) { session.entries.associateBy { it.id } }
        val fit = remember(c, received) { GiftBack.options(GiftBack.Card(c.id, c.date, c.paid), received).take(12) }
        // Chosen for you only when it is exactly the card's price.
        var chosen by remember(c) { mutableStateOf(fit.firstOrNull()?.takeIf { it.free == c.paid }?.id) }
        FormSheet(onDismissRequest = { returning = null },
            title = { Text("Who paid you back?") },
            text = {
                Column {
                    Text("${c.name} · bought ${c.date.format(DAY)} · paid ${Money.format(c.paid)}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    Text(if (fit.isEmpty()) "No money of ${Money.format(c.paid)} or more came in after you bought it. If it did, import that statement first."
                        else "Only ${Money.format(c.paid)} of the payment goes to this card. The rest can cover another card, or be for something else.",
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 8.dp))
                    for (r in fit) byId[r.id]?.let { p ->
                        Row(Modifier.fillMaxWidth().clickable { chosen = r.id }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = chosen == r.id, onClick = { chosen = r.id })
                            Column(Modifier.weight(1f)) {
                                Text(p.description)
                                Text(p.date.format(DAY) + when {
                                    r.free > c.paid -> " · ${Money.format(r.free - c.paid)} more than the card"
                                    else -> " · exactly the card's price"
                                }, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(Money.format(r.free), maxLines = 1)
                        }
                    }
                }
            },
            confirmButton = { if (fit.isNotEmpty()) PopButton(enabled = chosen != null, onClick = {
                chosen?.let { id -> change { repo?.setCardsBack(listOf(c.id), id) } }
                returning = null
            }) { ButtonText("Paid back", "Paid") } },
            dismissButton = { TextButton(onClick = { returning = null }) { Text(if (fit.isEmpty()) "Close" else "Cancel") } })
    }

    notGift?.let { c ->
        val used = c.uses.isNotEmpty()
        FormSheet(onDismissRequest = { notGift = null },
            title = { Text("Not a gift card?") },
            text = {
                Column {
                    Text("${c.description} · ${c.date.format(DAY)} · ${Money.format(c.paid)}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    Text(if (used) "Purchases are recorded on this card. Unlink them first; ones recorded on the laptop are undone there."
                        else "It becomes a normal payment and counts as spending. Only this payment changes. You can switch it back from Transactions.",
                        modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = { if (!used) PopButton(onClick = {
                status = runCatching { val to = repo?.markGift(c.id, false); session.reload(); version++; "Now a normal payment, under $to." }
                    .getOrElse { it.message ?: "That could not be changed." }
                notGift = null
            }) { ButtonText("Make it a normal payment", "Make it normal", "Normal") } },
            dismissButton = { TextButton(onClick = { notGift = null }) { Text(if (used) "Close" else "Cancel") } })
    }

    renaming?.let { c ->
        var name by remember(c) { mutableStateOf(c.label) }
        var kind by remember(c) { mutableStateOf(c.group) }
        var worth by remember(c) { mutableStateOf(Money.plain(c.face)) }
        val face = runCatching { Money.pence(worth) }.getOrDefault(0)
        val problem = GiftCards.valueProblem(c, face)
        FormSheet(onDismissRequest = { renaming = null },
            title = { Text("Edit card") },
            text = {
                Column {
                    Text("${c.description} · bought ${c.date.format(DAY)}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    InputField(name, { name = it.take(40) }, singleLine = true, label = { Text("Name") }, placeholder = { Text("e.g. Argos card") },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                    CardValueField(c.paid, worth, { worth = it })
                    Text("What it is for", color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp))
                    ChoiceChips(CardKind.entries, kind, listOf({ it.words[0] }, { it.words.last() }), { kind = it })
                    if (problem != null) Text(problem, color = Palette.Amber, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(enabled = problem == null, onClick = {
                change {
                    if (name.trim() != c.label) repo?.renameGiftCard(c.id, name)
                    if (kind != c.group) repo?.setCardKind(c.id, kind)
                    if (face != c.face || c.assumed) repo?.setGiftValue(c.id, face)
                }
                renaming = null
            }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("Cancel") } })
    }

    linking?.let { p ->
        val fit = remember(p, cards) { GiftCards.fitting(cards, p) }
        var chosen by remember(p) { mutableStateOf(GiftCards.suggested(cards, p)?.id) }
        FormSheet(onDismissRequest = { linking = null },
            title = { Text("Which card paid?") },
            text = {
                Column {
                    Text("${p.description} · ${p.date.format(DAY)} · ${Money.format(-p.pence)}", color = Palette.Muted,
                        style = MaterialTheme.typography.bodySmall)
                    if (fit.isEmpty()) Text("No card bought by then has ${Money.format(-p.pence)} left." + if (paired) " Sync to get new cards from the laptop." else "",
                        modifier = Modifier.padding(top = 8.dp))
                    for (c in fit) Row(Modifier.fillMaxWidth().clickable { chosen = c.id }.padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = chosen == c.id, onClick = { chosen = c.id })
                        Column {
                            Text(c.name)
                            Text("bought ${c.date.format(DAY)} · " + if (c.closed == null) "${Money.format(c.left)} left" else "used up", color = Palette.Muted,
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    Text("Not paid by gift card?", color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 12.dp))
                    ChipFlow(Modifier.padding(top = 4.dp)) {
                        for ((name, cash) in listOf("Paid by bank card" to false, "Paid in cash" to true))
                            FilterChip(false, { change { repo?.notByGiftCard(p.id, cash) }; linking = null }, { ChipText(name) })
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = chosen != null, onClick = {
                    chosen?.let { id -> change { repo?.linkGiftPayment(p.id, id) } }; linking = null
                }) { Text("Link") }
            },
            dismissButton = { TextButton(onClick = { linking = null }) { Text("Cancel") } })
    }
}

@Composable
private fun CardRow(c: GiftCard, onRename: () -> Unit, onNotGift: () -> Unit, onUnlink: (String) -> Unit, onUsed: () -> Unit, onBack: () -> Unit) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(c.name, fontWeight = FontWeight.Medium)
                Text("bought ${c.date.format(DAY)}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                Text((if (c.paid == 0L) "points" else "paid ${Money.format(c.paid)}") +
                    " · worth ${Money.format(c.face)}" + if (!c.assumed) "" else if (c.face == c.paid) ", tap Edit card if it is worth more" else " (a guess)",
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                c.back?.let { Text("${it.from} paid you back on ${it.date.format(DAY)}", style = MaterialTheme.typography.bodySmall) }
            }
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(Money.format(if (c.back != null) c.paid else c.left), fontWeight = FontWeight.SemiBold)
                Text(if (c.back != null) "paid back" else if (c.closed == null) "left" else "used up", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
        }
        EdgeRow {
            TextLink("Edit card", onRename)
            if (c.back != null) TextLink("Not paid back", onBack)
            else {
                if (c.closed != null) TextLink("Put back", onUsed) else if (c.left > 0) TextLink("Used up", onUsed)
                if (c.paid > 0 && c.uses.isEmpty()) TextLink("Friend paid me", onBack)
            }
            if (c.paid > 0) TextLink("Not a gift card", onNotGift, color = Palette.Muted) // points cards are not payments
        }
        for (u in c.uses) Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(u.shop, style = MaterialTheme.typography.bodyMedium)
                Text(u.date.format(DAY) + " · " + (u.cost?.let { "cost you ${Money.format(it)}" } ?: "cost worked out at the next sync"),
                    color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(Money.format(u.value), style = MaterialTheme.typography.bodyMedium)
                if (u.canUnlink) TextLink("Unlink", onClick = { onUnlink(u.paymentId) })
            }
        }
    }
}

/** What the card is worth, beside what was paid for it. Used wherever a gift card is edited. */
@Composable
fun CardValueField(paid: Long, worth: String, onWorth: (String) -> Unit) {
    InputField(worth, { onWorth(Money.typed(worth, it, 8)) }, singleLine = true, label = { Text("What the card is worth") }, prefix = { Text(Money.symbol) },
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
    Text((if (paid > 0) "You paid ${Money.format(paid)}. " else "") + "Bills are taken off what it is worth.", color = Palette.Muted,
        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun TallyRow(label: String, amount: String, bold: Boolean = false) {
    val weight = if (bold) FontWeight.SemiBold else FontWeight.Normal
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, fontWeight = weight)
        Spacer(Modifier.width(12.dp))
        Text(amount, style = MaterialTheme.typography.bodyMedium, fontWeight = weight, maxLines = 1, softWrap = false)
    }
}
