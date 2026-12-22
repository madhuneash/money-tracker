package app.moneytracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moneytracker.core.BillItem
import app.moneytracker.core.Money
import app.moneytracker.data.Repository

/** What happened to each photo read: saved to a payment, already there, or waiting for you. */
data class BillOutcome(val title: String, val status: String, val note: String)

@Composable
fun BillOutcomes(list: List<BillOutcome>) {
    for (b in list) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.Top) {
        val (icon, tint) = when (b.status) {
            "saved" -> Icons.Rounded.CheckCircle to Palette.Green
            "already" -> Icons.Rounded.Info to Palette.Muted
            "review" -> Icons.AutoMirrored.Rounded.HelpOutline to Palette.Amber
            else -> Icons.Rounded.Error to Palette.Red
        }
        Icon(icon, null, tint = tint, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column {
            Text(b.title, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
            Text(b.note, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

/** Bills that are waiting for their payment, for you to check. */
@Composable
fun PendingBills(pending: List<Repository.Pending>, onOpen: (Repository.Pending) -> Unit) {
    if (pending.isEmpty()) return
    SectionHead("Bills to check", Palette.Amber)
    for (p in pending) SectionCard(Modifier.clickable { onOpen(p) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            CategoryBadge("Groceries", Palette.Amber)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(listOf(p.draft.shop.ifBlank { "Unknown shop" }, p.draft.date.ifBlank { "no date" }).joinToString(" · "),
                    fontWeight = FontWeight.SemiBold)
                Text("${p.draft.items.size} items · ${p.note}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            }
            Text(Money.format(p.draft.total), fontWeight = FontWeight.SemiBold)
        }
    }
}

/** Check a waiting bill: correct the items, pick its payment, or delete it. */
@Composable
fun BillSheet(bill: Repository.Pending, candidates: List<Repository.Candidate>, onDismiss: () -> Unit,
              onSave: (String, List<BillItem>) -> Unit, onDelete: () -> Unit) {
    val items = remember { mutableStateListOf(*bill.draft.items.toTypedArray()) }
    var chosen by remember { mutableStateOf(candidates.firstOrNull { -it.pence == bill.draft.due }?.id) }
    val sum = items.sumOf { it.pence }
    TypingSheet(onDismiss = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState())) {
            Text("${bill.draft.shop.ifBlank { "Bill" }} · ${bill.draft.date.ifBlank { "no date read" }}", style = MaterialTheme.typography.titleMedium)
            Text(bill.note, color = Palette.Amber, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
            Spacer(Modifier.height(12.dp))
            Text("Items (check each line)", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            items.forEachIndexed { i, item -> ItemEditor(item, onChange = { items[i] = it }, onRemove = { items.removeAt(i) }) }
            TextLink("Add a line", onClick = { items.add(BillItem("", 1, 0)) }, icon = Icons.Rounded.Add)
            Text("Items add up to ${Money.format(sum)}" + if (bill.draft.total > 0) " · total read ${Money.format(bill.draft.total)}" else "",
                color = if (sum == bill.draft.total) Palette.Green else Palette.Amber, style = MaterialTheme.typography.bodySmall)
            if (bill.draft.gift > 0) Text("${Money.format(bill.draft.gift)} by gift card, ${Money.format(bill.draft.due)} by ${if (bill.draft.tender == "cash") "cash" else "bank card"}. " +
                "Choose the ${Money.format(bill.draft.due)} payment; the gift card part is added for you.",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(14.dp))
            Text("Which payment was it?", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            if (candidates.isEmpty()) Text("No payments near that date yet. Import the statement, then come back.",
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(vertical = 6.dp))
            for (c in candidates) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { chosen = c.id }
                .background(if (chosen == c.id) Palette.CardHigh else Palette.Surface).padding(start = 0.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(chosen == c.id, { chosen = c.id })
                Column(Modifier.weight(1f)) {
                    Text(c.description, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    Text("${c.date} · ${c.account}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Text(Money.format(c.pence), color = if (-c.pence == bill.draft.due) Palette.Green else Palette.Text,
                    style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                PopButton(onClick = { chosen?.let { onSave(it, items.filter { i -> i.name.isNotBlank() }) } },
                    enabled = chosen != null && items.any { it.name.isNotBlank() }) { Text("Save to this payment") }
                TextButton(onClick = onDelete) { Text("Delete bill", color = Palette.Red) }
            }
        }
    }
}

@Composable
private fun ItemEditor(item: BillItem, onChange: (BillItem) -> Unit, onRemove: () -> Unit) {
    // What is typed stays as typed; it is only written afresh when the item's price changes some other way
    // (a line above was removed). Never the eye's dots: this box is for editing.
    fun written(p: Long) = if (p > 0) Money.plain(p) else ""
    fun worth(s: String) = runCatching { Money.pence(s.ifBlank { "0" }) }.getOrNull()
    var price by remember { mutableStateOf(written(item.pence)) }
    if (worth(price) != item.pence) price = written(item.pence)
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        InputField(item.name, { onChange(item.copy(name = it.take(60))) }, singleLine = true, placeholder = { Text("Item") },
            modifier = Modifier.weight(1f), textStyle = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.width(6.dp))
        InputField(item.quantity.toString(), { s -> s.filter(Char::isDigit).take(3).toIntOrNull()?.let { onChange(item.copy(quantity = it.coerceAtLeast(1))) } },
            singleLine = true, clearable = false, modifier = Modifier.width(56.dp), textStyle = MaterialTheme.typography.bodySmall,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        Spacer(Modifier.width(6.dp))
        InputField(price, { s ->
            price = Money.typed(price, s, 8)
            worth(price)?.let { onChange(item.copy(pence = it)) }
        }, singleLine = true, clearable = false, prefix = { Text(app.moneytracker.core.Money.symbol) }, modifier = Modifier.width(96.dp), textStyle = MaterialTheme.typography.bodySmall,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, "Remove line", tint = Palette.Muted) }
    }
}

/**
 * What was bought, shown on a payment that has a bill. "Edit items" lets you correct a name, how many
 * or the price paid of any line, for when the bill was read wrongly.
 */
@Composable
fun ItemsList(items: List<BillItem>, onRemove: () -> Unit, onSave: (List<BillItem>) -> Unit = {}, paid: Long = 0) {
    if (items.isEmpty()) return
    var editing by remember(items) { mutableStateOf(false) }
    Spacer(Modifier.height(14.dp))
    Text("What you bought", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
    if (editing) {
        val draft = remember(items) { mutableStateListOf(*items.toTypedArray()) }
        draft.forEachIndexed { i, item -> ItemEditor(item, onChange = { draft[i] = it }, onRemove = { draft.removeAt(i) }) }
        TextLink("Add a line", onClick = { draft.add(BillItem("", 1, 0)) }, icon = Icons.Rounded.Add)
        val sum = draft.sumOf { it.pence }
        Text("Items add up to ${Money.format(sum)}" + if (paid > 0) " · payment ${Money.format(paid)}" else "",
            color = if (paid <= 0 || sum == paid) Palette.Green else Palette.Amber, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.padding(top = 6.dp)) {
            PopButton(onClick = { onSave(draft.filter { it.name.isNotBlank() }.toList()); editing = false },
                enabled = draft.any { it.name.isNotBlank() }) { Text("Save items") }
            TextButton(onClick = { editing = false }) { Text("Cancel") }
        }
        return
    }
    for (i in items) Row(Modifier.padding(vertical = 3.dp)) {
        // How many, what, and the price at the right edge; a saving goes under the name.
        Text("${i.quantity} ×", color = Palette.Muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(32.dp))
        Column(Modifier.weight(1f)) {
            Text(i.name, style = MaterialTheme.typography.bodyMedium)
            if (i.saved > 0) Text("saved ${Money.format(i.saved)}", color = Palette.Green, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(12.dp))
        Text(Money.format(i.pence), style = MaterialTheme.typography.bodyMedium)
    }
    Row(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        TextLink("Edit items", onClick = { editing = true }, icon = Icons.Rounded.Edit)
        TextLink("Remove these items", onRemove, color = Palette.Muted)
    }
}
