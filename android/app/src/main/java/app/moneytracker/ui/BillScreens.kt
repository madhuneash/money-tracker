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
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.moneytracker.core.BillDraft
import app.moneytracker.core.BillItem
import app.moneytracker.core.Money
import app.moneytracker.data.Repository
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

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

/**
 * Check a waiting bill: its shop, date, total and items. Then add it as a payment of its own, or put it on one the
 * bank already has. [candidates]: the payments near a date and amount.
 */
@Composable
fun BillSheet(bill: Repository.Pending, candidates: (String, Long) -> List<Repository.Candidate>, onDismiss: () -> Unit,
              onAdd: (BillDraft) -> Unit, onSave: (String, BillDraft) -> Unit, onDelete: () -> Unit) {
    var shop by remember { mutableStateOf(bill.draft.shop) }
    var date by remember { mutableStateOf(bill.draft.date) }
    var paid by remember { mutableStateOf(if (bill.draft.total > 0) Money.plain(bill.draft.total) else "") }
    var dating by remember { mutableStateOf(false) }
    val total = runCatching { Money.pence(paid.ifBlank { "0" }) }.getOrDefault(0L)
    // The gift card part only stands with the total it was read with.
    val gift = if (total == bill.draft.total) bill.draft.gift else 0L
    if (dating) DateDialog(runCatching { LocalDate.parse(date) }.getOrDefault(LocalDate.now()), onDismiss = { dating = false }) { dating = false; date = it.toString() }
    val near = remember(date, total) { candidates(date, total - gift) }
    val items = remember { mutableStateListOf(*bill.draft.items.toTypedArray()) }
    var chosen by remember(near, total) { mutableStateOf(near.firstOrNull { total > 0 && -it.pence == total - gift }?.id) }
    val sum = items.sumOf { it.pence }
    TypingSheet(onDismiss = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 28.dp).verticalScroll(rememberScrollState())) {
            Text("Check this bill", style = MaterialTheme.typography.titleMedium)
            Text(bill.note, color = Palette.Amber, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 2.dp))
            InputField(shop, { shop = it.take(60) }, label = { Text("Shop name") }, singleLine = true, isError = shop.isBlank(),
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words))
            InputField(paid, { s -> paid = Money.typed(paid, s, 8) }, label = { Text("Total paid") }, singleLine = true, isError = total <= 0,
                prefix = { Text(Money.symbol) }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            TextLink(runCatching { "Bought on " + LocalDate.parse(date).format(DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)) }.getOrDefault("Choose the date"),
                { dating = true }, Modifier.padding(top = 4.dp), icon = Icons.Rounded.CalendarMonth)
            Spacer(Modifier.height(12.dp))
            Text("Items (check each line)", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            items.forEachIndexed { i, item -> ItemEditor(item, onChange = { items[i] = it }, onRemove = { items.removeAt(i) }) }
            TextLink("Add a line", onClick = { items.add(BillItem("", 1, 0)) }, icon = Icons.Rounded.Add)
            Text("Items add up to ${Money.format(sum)}" + if (total > 0) " · total ${Money.format(total)}" else "",
                color = if (sum == total) Palette.Green else Palette.Amber, style = MaterialTheme.typography.bodySmall)
            if (gift > 0) Text("${Money.format(gift)} by gift card, ${Money.format(total - gift)} by ${if (bill.draft.tender == "cash") "cash" else "bank card"}. " +
                "Choose the ${Money.format(total - gift)} payment if it is listed; the gift card part is added for you.",
                color = Palette.Muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 4.dp))
            Spacer(Modifier.height(14.dp))
            Text("Which payment was it?", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { chosen = null }
                .background(if (chosen == null) Palette.CardHigh else Palette.Surface).padding(end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(chosen == null, { chosen = null })
                Column(Modifier.weight(1f)) {
                    Text("Not here yet: add it as a new payment", style = MaterialTheme.typography.bodySmall)
                    Text(if (bill.draft.tender == "cash") "Paid in cash" else "Matched to the bank's payment when its statement is imported", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
            }
            for (c in near) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { chosen = c.id }
                .background(if (chosen == c.id) Palette.CardHigh else Palette.Surface).padding(start = 0.dp, end = 12.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                RadioButton(chosen == c.id, { chosen = c.id })
                Column(Modifier.weight(1f)) {
                    Text(c.description, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    Text("${c.date} · ${c.account}", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                }
                Text(Money.format(c.pence), color = if (-c.pence == total - gift) Palette.Green else Palette.Text,
                    style = MaterialTheme.typography.bodySmall)
            }
            val missing = listOfNotNull("the shop name".takeIf { shop.isBlank() }, "the date".takeIf { date.isBlank() }, "the total".takeIf { total <= 0 })
            if (chosen == null && missing.isNotEmpty()) Text("To add it, fill in " + missing.joinToString(" and ") + ".", color = Palette.Amber,
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 10.dp))
            EdgeRow(Modifier.padding(top = 14.dp)) {
                val checked = bill.draft.copy(shop = shop.trim(), date = date, total = total, gift = gift, items = items.filter { it.name.isNotBlank() })
                val to = chosen
                if (to == null) PopButton(onClick = { onAdd(checked) }, enabled = missing.isEmpty()) { ButtonText("Add to payments", "Add") }
                else PopButton(onClick = { onSave(to, checked) }, enabled = checked.items.isNotEmpty()) { ButtonText("Save to this payment", "Save to payment") }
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
    val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
    val name: @Composable (Modifier) -> Unit = { m ->
        InputField(item.name, { onChange(item.copy(name = it.take(60))) }, singleLine = true, placeholder = { Text("Item") },
            modifier = m, textStyle = MaterialTheme.typography.bodySmall)
    }
    val rest: @Composable RowScope.() -> Unit = {
        InputField(item.quantity.toString(), { s -> s.filter(Char::isDigit).take(3).toIntOrNull()?.let { onChange(item.copy(quantity = it.coerceAtLeast(1))) } },
            singleLine = true, clearable = false, modifier = Modifier.width((40 + 16 * scale).dp), textStyle = MaterialTheme.typography.bodySmall,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
        Spacer(Modifier.width(6.dp))
        InputField(price, { s ->
            price = Money.typed(price, s, 8)
            worth(price)?.let { onChange(item.copy(pence = it)) }
        }, singleLine = true, clearable = false, prefix = { Text(app.moneytracker.core.Money.symbol) }, modifier = Modifier.width((36 + 60 * scale).dp), textStyle = MaterialTheme.typography.bodySmall,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
        IconButton(onClick = onRemove) { Icon(Icons.Rounded.Close, "Remove line", tint = Palette.Muted) }
    }
    // Beside the count and price only where the name still has room to be read; otherwise on a line of its own.
    if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp / scale >= 420)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) { name(Modifier.weight(1f)); Spacer(Modifier.width(6.dp)); rest() }
    else Column(Modifier.padding(top = 4.dp, bottom = 8.dp)) {
        name(Modifier.fillMaxWidth())
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) { rest() }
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
    EdgeRow {
        TextLink("Edit items", onClick = { editing = true }, icon = Icons.Rounded.Edit)
        TextLink("Remove these items", onRemove, color = Palette.Muted)
    }
}
