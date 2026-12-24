package app.moneytracker.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.moneytracker.core.Categories
import app.moneytracker.core.Entry
import app.moneytracker.core.Money
import app.moneytracker.core.Quick
import java.time.format.DateTimeFormatter
import java.util.Locale

private val ON = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.UK)

/** One slim line that suggests something, with the word that does it. With [onLater] it can be put off. */
@Composable
fun Nudge(icon: ImageVector, text: String, action: String, onClick: () -> Unit, onLater: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp)).background(Palette.Card)
        .clickable(onClick = onClick).padding(start = 14.dp, end = if (onLater == null) 14.dp else 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = Palette.AccentLight, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f).padding(vertical = 14.dp))
        Spacer(Modifier.width(10.dp))
        Text(action, color = Palette.AccentLight, style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
        if (onLater != null) IconButton(onLater) { Icon(Icons.Rounded.Close, "Remind me later", tint = Palette.Muted, modifier = Modifier.size(18.dp)) }
    }
}

/**
 * Payments without a category, one line per payee. Tapping a payee lists its payments and the categories;
 * nothing is changed until Save. Only the payments listed are filed, unless new ones are asked for too.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SortSheet(groups: List<Quick.Unsorted>, entries: List<Entry>, categories: List<String>, onDismiss: () -> Unit,
              onFile: (Quick.Unsorted, String, Boolean) -> Unit) {
    val list = androidx.compose.foundation.lazy.rememberLazyListState() // back where it was after each payee
    var picked by remember { mutableStateOf<Quick.Unsorted?>(null) }
    // The categories used most come first.
    val choices = remember(categories, entries) {
        val used = entries.groupingBy { it.category }.eachCount()
        (categories - Categories.OTHER).sortedByDescending { used[it] ?: 0 }
    }
    // One sheet at a time: with two open, Back did not always reach the one on top.
    if (picked == null) TypingSheet(onDismiss) { Column {
        Column(Modifier.padding(horizontal = 20.dp)) {
            MicroHeader("Payments with no category")
            Text(if (groups.isEmpty()) "All sorted" else "Tap a payee to choose where its payments go", style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp))
            if (groups.isEmpty()) {
                Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = Palette.Green)
                    Spacer(Modifier.width(10.dp))
                    Text("Every payment has a category.")
                }
                PopButton(onClick = onDismiss, modifier = Modifier.align(Alignment.End).padding(bottom = 28.dp)) { Text("Done") }
            }
        }
        if (groups.isNotEmpty()) LazyColumn(Modifier.weight(1f, fill = false).testTag("unsorted list"), state = list, contentPadding = PaddingValues(bottom = 28.dp)) {
            items(groups, key = { it.payments.first().id }) { g ->
                Row(Modifier.fillMaxWidth().clickable { picked = g }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(g.name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                        Text(if (g.payments.size == 1) g.payments[0].date.format(ON) else "${g.payments.size} payments", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(Money.format(g.pence, true), maxLines = 1, softWrap = false, style = MaterialTheme.typography.bodyMedium)
                    Icon(Icons.Rounded.ChevronRight, null, tint = Palette.Muted, modifier = Modifier.padding(start = 4.dp).size(20.dp))
                }
            }
        }
    } }
    picked?.let { g ->
        var category by remember(g) { mutableStateOf<String?>(null) }
        var always by remember(g) { mutableStateOf(false) }
        FormSheet(onDismissRequest = { picked = null }, title = { Text(g.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column {
                    for (e in g.payments.take(4)) EdgeRow(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                        Text(e.date.format(ON) + " · " + e.paidWith, color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                        Text(Money.format(e.pence, true), style = MaterialTheme.typography.bodySmall)
                    }
                    if (g.payments.size > 4) Text("and ${g.payments.size - 4} more", color = Palette.Muted, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(12.dp))
                    FlowRow(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (c in choices) FilterChip(c == category, { category = c }, label = { Text(c, maxLines = 1, softWrap = false) })
                    }
                    // Off to start with: one payment to someone does not say what the next is for.
                    if (g.key.length >= 3 && (category != Categories.GIFT_CARDS || Categories.giftShop(g.key))) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Do the same for new payments to them", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width(12.dp))
                        Switch(always, { always = it })
                    }
                }
            },
            confirmButton = {
                PopButton(onClick = { onFile(g, category!!, always); picked = null }, enabled = category != null) {
                    Text(if (g.payments.size == 1) "Save" else "Save all ${g.payments.size}", maxLines = 1, softWrap = false)
                }
            },
            dismissButton = { TextButton(onClick = { picked = null }) { Text("Cancel") } })
    }
}
